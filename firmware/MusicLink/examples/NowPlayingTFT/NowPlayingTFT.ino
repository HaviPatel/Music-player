/*
  MusicLink — NowPlayingTFT  (NodeMCU-32S + red 2.8" ILI9341, TFT_eSPI)

  A minimalist Apple-Music-style "now playing" screen: a big rounded cover, song title and
  artist on a background tinted with the cover's colour. Pausing shrinks the cover, playing
  springs it back. "Waiting for phone…" / "Not Playing" screens in the same style.
  (The screen itself is the library's ui/NowPlayingUI.h, shared with NowPlayingC3.)

  Libraries (Tools > Manage Libraries):  NimBLE-Arduino 2.x, TFT_eSPI (Bodmer) 2.5.43,
  JPEGDEC (Larry Bank) 1.8.x. Board: "NodeMCU-32S" (esp32 by Espressif, 3.x).

  Display driver and wiring: build_opt.h (no need to touch TFT_eSPI's User_Setup.h).
  Orientation, backlight, colours, buttons: config.h. Panel presets: PanelTuning.h.

  BOOT button: short press = play/pause, long press = next, double press = previous.

  Serial Monitor (115200 baud, "Newline" or "Both NL & CR"): live tuning, type "help".
    b <0-255>   brightness              p <0|1|2>  panel tuning preset
    c <x>       contrast (1.10)         k <x>      black level (0.03)
    g <x>       gamma (1.05)            s <x>      saturation (1.10)
    t           test pattern on / off   save       keep in flash + print #defines for config.h
    reset       back to config.h        mem        heap numbers
*/
// Include order matters: JPEGDEC (via ui/NowPlayingApp.h) must come before TFT_eSPI.h, which
// includes <FS.h> with FS_NO_GLOBALS and would hide the `File` type JPEGDEC.h expects.
#include <MusicLink.h>
#include <ui/NowPlayingApp.h>

#include <TFT_eSPI.h>

#include "PanelTuning.h"
#include "config.h"

// Defaults for options added in v1.1, so a config.h from an older version still compiles.
#ifndef DISPLAY_ROTATION
#define DISPLAY_ROTATION 0
#endif
#ifndef SHOW_PROGRESS
#define SHOW_PROGRESS 0
#endif
#ifndef DISPLAY_MODE
#define DISPLAY_MODE 0
#endif
#ifndef LANDSCAPE_LYRICS
#define LANDSCAPE_LYRICS 1
#endif
#ifndef MAX_LYRICS_BYTES
#define MAX_LYRICS_BYTES 6144
#endif

#if !defined(CONFIG_IDF_TARGET_ESP32)
#error "NowPlayingTFT is set up for a classic ESP32 (NodeMCU-32S). For an ESP32-C3 SuperMini use the NowPlayingC3 example."
#endif
#if !defined(MUSICLINK_TFT_SETUP)
#error "build_opt.h was not applied (it must sit next to NowPlayingTFT.ino; needs esp32 core 2.0.x or 3.x)"
#endif

using UI = NowPlayingUI<TFT_eSPI, TFT_eSprite>;

static const nptui::AppConfig kAppConfig = {
    {BACKLIGHT_LEVEL, PANEL_TUNING, {CONTRAST, BLACK_LEVEL, GAMMA, SATURATION}, DISPLAY_ROTATION, DISPLAY_MODE,
     (LANDSCAPE_LYRICS ? 1 : 0) | (SHOW_PROGRESS ? 2 : 0)},
    TFT_BACKLIGHT_PIN, BACKLIGHT_PWM_HZ, BACKLIGHT_DIM, BACKLIGHT_DIM_AFTER_S,
    BOOT_BUTTON_PIN, BUTTON_PREV_PIN, BUTTON_PLAY_PIN, BUTTON_NEXT_PIN,
    DEVICE_NAME,
    24 * 1024,  // per artwork buffer, two buffers; a 220 px JPEG is ~10-20 KB
    MAX_LYRICS_BYTES,
    3, "0 library, 1 standard, 2 deep blacks",
    "nptft",
};

TFT_eSPI tft;
UI ui(tft);
MusicLink musicLink;  // (not "link": that name is taken by POSIX link())
NowPlayingApp<UI> app(ui, musicLink, kAppConfig);

// TFT_eSPI init + orientation + panel tuning. Used at start-up and for every re-init.
static void initPanel(uint8_t preset, uint8_t rotation) {
  tft.init();
  tft.setRotation(rotation);
  applyPanelTuning(tft, preset);
#if defined(TFT_INVERSION_ON)
  tft.invertDisplay(true);  // (the init already did; keeps the panel state explicit)
#endif
}

// TFT_eSPI is compiled with the flags from build_opt.h. Arduino doesn't rebuild the library
// when that file changes, so compare what the library was built with (getSetup) to what
// this sketch sees, and say so instead of showing garbage. (getSetup can't tell ILI9341 from
// ILI9341_2 or show inversion; the SPI clock catches a stale build from an older build_opt.h.)
static bool tftSetupMatches() {
  setup_t s;
  tft.getSetup(s);
  bool ok = s.tft_driver == TFT_DRIVER && s.pin_tft_mosi == TFT_MOSI && s.pin_tft_miso == TFT_MISO &&
            s.pin_tft_clk == TFT_SCLK && s.pin_tft_cs == TFT_CS && s.pin_tft_dc == TFT_DC &&
            s.tft_spi_freq == SPI_FREQUENCY / 100000;
#if defined(TFT_RST)
  ok = ok && s.pin_tft_rst == TFT_RST;
#endif
  Serial.printf("TFT_eSPI %s: driver 0x%04x, MOSI %d MISO %d SCLK %d CS %d DC %d RST %d, %d.%d MHz%s\n",
                s.version.c_str(), s.tft_driver, s.pin_tft_mosi, s.pin_tft_miso, s.pin_tft_clk, s.pin_tft_cs,
                s.pin_tft_dc, s.pin_tft_rst, s.tft_spi_freq / 10, s.tft_spi_freq % 10,
                ok ? "" : "  <-- does NOT match build_opt.h");
  return ok;
}

void setup() {
  Serial.begin(115200);
  delay(200);
  Serial.println("\n=== MusicLink NowPlayingTFT ===");
  nptui::printMemory("boot");
  app.loadSettings();

  initPanel(app.settings().panel, app.settings().rotation);
  tft.fillScreen(TFT_BLACK);
  app.beginBacklight();
  app.setPanelHook(initPanel);

  if (!tftSetupMatches()) {
    ui.begin();
    ui.showError("Rebuild needed", "Tools > Core Debug Level, upload");
    for (;;) delay(1000);
  }

  app.enableEyes();  // the "Eyes" display mode (PROTOCOL.md §12)
  app.begin();  // UI buffers (before BLE), MusicLink, waiting screen
  Serial.printf("%dx%d, rotation %d\n", (int)tft.width(), (int)tft.height(), app.settings().rotation);
}

void loop() { app.loop(); }
