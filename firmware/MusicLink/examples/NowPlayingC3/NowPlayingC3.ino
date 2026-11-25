/*
  MusicLink — NowPlayingC3  (ESP32-C3 SuperMini + 2.0" GMT020-02 ST7789V 240x320, LovyanGFX)

  The same minimalist "now playing" screen as NowPlayingTFT (shared library code
  ui/NowPlayingUI.h): a big rounded cover, song title and artist on a background tinted with
  the cover's colour; pausing shrinks the cover, playing springs it back.

  Libraries (Tools > Manage Libraries):  NimBLE-Arduino 2.x, LovyanGFX 1.2.x,
  JPEGDEC (Larry Bank) 1.8.x.
  Board: "ESP32C3 Dev Module" (esp32 by Espressif, 3.x), Tools > USB CDC On Boot: "Enabled".

  Wiring, panel options, backlight, colours, buttons: config.h.

  BOOT button (GPIO9): short press = play/pause, long press = next, double press = previous,
  hold 3 s = switch off, press again = switch on (BOOT_HOLD_OFF_MS in config.h).
  Battery straight to the 5V pin (no booster): when a nearly empty battery makes it restart, it
  shows "Battery low" and switches off; charge it, then press BOOT.
  Updates over Wi-Fi (no USB cable, ota_c3.h): switch off, hold BOOT 3 s again = update mode,
  then upload to the "MusicLink-XXXX" network port. Partition Scheme: "Minimal SPIFFS (1.9MB APP
  with OTA/190KB SPIFFS)".

  Serial Monitor (115200 baud, "Newline"): live tuning, type "help".
    b <0-255>  brightness          c / k / g / s <x>  contrast / black level / gamma / saturation
    r <0-3>    rotation            m <0|1>            mode: now playing / full-screen lyrics
    f <0-3>    flags: 1 = lyrics beside the cover in landscape, 2 = progress line
    t          test pattern        save               keep in flash + print #defines for config.h
    reset      back to config.h    mem                heap numbers
*/
#include <MusicLink.h>
#include <ui/NowPlayingApp.h>  // JPEGDEC + the shared UI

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
#ifndef BOOT_HOLD_OFF_MS
#define BOOT_HOLD_OFF_MS 3000
#endif
#ifndef OTA_UPDATES  // over-the-air updates (ota_c3.h); needs the "Minimal SPIFFS" partition scheme
#define OTA_UPDATES 1
#endif
#ifndef OTA_WIFI_SSID
#define OTA_WIFI_SSID ""
#endif
#ifndef OTA_WIFI_PASSWORD
#define OTA_WIFI_PASSWORD ""
#endif
#ifndef OTA_AP_PASSWORD
#define OTA_AP_PASSWORD "musiclink"
#endif
#ifndef OTA_PASSWORD
#define OTA_PASSWORD ""
#endif
#include "display_c3.h"
#if OTA_UPDATES
#include "ota_c3.h"
#endif

#if !defined(CONFIG_IDF_TARGET_ESP32C3)
#error "NowPlayingC3 is set up for an ESP32-C3 (SuperMini). For the NodeMCU-32S + ILI9341 use NowPlayingTFT."
#endif

using UI = NowPlayingUI<LGFX, LGFX_Sprite>;

static const nptui::AppConfig kAppConfig = {
    {BACKLIGHT_LEVEL, 0, {CONTRAST, BLACK_LEVEL, GAMMA, SATURATION}, DISPLAY_ROTATION, DISPLAY_MODE,
     (LANDSCAPE_LYRICS ? 1 : 0) | (SHOW_PROGRESS ? 2 : 0)},
    TFT_BACKLIGHT_PIN, BACKLIGHT_PWM_HZ, BACKLIGHT_DIM, BACKLIGHT_DIM_AFTER_S,
    BOOT_BUTTON_PIN, BUTTON_PREV_PIN, BUTTON_PLAY_PIN, BUTTON_NEXT_PIN,
    DEVICE_NAME,
    24 * 1024,  // per artwork buffer, two buffers; a 220 px JPEG is ~10-20 KB
    MAX_LYRICS_BYTES,
    0, "",      // no panel presets for the ST7789 (Serial "p" is not offered)
    "npc3",
};

LGFX display;
UI ui(display);
MusicLink musicLink;  // (not "link": that name is taken by POSIX link())
NowPlayingApp<UI> app(ui, musicLink, kAppConfig);

void setup() {
  Serial.begin(115200);
  delay(300);  // USB CDC: give the PC a moment to open the port
  Serial.println("\n=== MusicLink NowPlayingC3 ===");
  nptui::printMemory("boot");
  app.loadSettings();

  display.init();
  display.setRotation(app.settings().rotation);
  display.fillScreen(0);
  app.beginBacklight();

#if OTA_UPDATES
  // Asked for with "hold BOOT while off": Wi-Fi update mode instead of the normal start.
  if (BOOT_BUTTON_PIN >= 0 && ota::takeRequest()) ota::run(display, DEVICE_NAME, BOOT_BUTTON_PIN);
  // hold BOOT = off (before begin); while off, hold BOOT again = update mode
  app.enablePowerOff(BOOT_HOLD_OFF_MS, [] { display.sleep(); }, [] { ota::request(display); });
#else
  app.enablePowerOff(BOOT_HOLD_OFF_MS, [] { display.sleep(); });  // hold BOOT = off (before begin)
#endif
  app.begin();  // UI buffers (before BLE), MusicLink, waiting screen
  Serial.printf("%dx%d, rotation %d, SPI %lu MHz%s\n", (int)display.width(), (int)display.height(),
                app.settings().rotation, (unsigned long)(TFT_SPI_FREQ / 1000000), TFT_CS_PIN < 0 ? " (no CS, mode 3)" : "");
}

void loop() { app.loop(); }
