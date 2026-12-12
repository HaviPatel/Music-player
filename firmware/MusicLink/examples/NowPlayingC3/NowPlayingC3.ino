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
  Updates over Wi-Fi (no USB cable): switch off, hold BOOT 3 s again = update mode, then upload
  to the "MusicLink-XXXX" network port. Or install from the Music Link app's Library: the phone
  does all of that by itself. This needs the C3Updater example on the board too (it lives in the
  second program slot, so this sketch has no Wi-Fi and keeps its RAM); see firmware/README.md.
  Partition Scheme: "Default". A newly installed version is on trial: if it doesn't run properly
  for 15 s three starts in a row, the board goes back to the updater (MusicLinkUpdater.h).

  Serial Monitor (115200 baud, "Newline"): live tuning, type "help".
    b <0-255>  brightness          c / k / g / s <x>  contrast / black level / gamma / saturation
    r <0-3>    rotation            m <0|1>            mode: now playing / full-screen lyrics
    f <0-3>    flags: 1 = lyrics beside the cover in landscape, 2 = progress line
    t          test pattern        save               keep in flash + print #defines for config.h
    reset      back to config.h    mem                heap numbers
*/
#include <MusicLink.h>
#include <MusicLinkUpdater.h>  // trial starts after an install
#include <ui/NowPlayingApp.h>  // JPEGDEC + the shared UI

#include "config.h"

#define NOWPLAYING_C3_VERSION "1.9.1"
// The Library's "Music player + Picture" (id picture-c3) is this same sketch built with
// LIBRARY_PICTURE_MODE: everything above plus Picture mode (PROTOCOL.md §17). It has its own version.
#define PICTURE_C3_VERSION "1.1.1"
#ifdef LIBRARY_PICTURE_MODE
#define SKETCH_ID "picture-c3"
#define SKETCH_VERSION PICTURE_C3_VERSION
#else
#define SKETCH_ID "nowplaying-c3"
#define SKETCH_VERSION NOWPLAYING_C3_VERSION
#endif
// The exact build, sent to the phone (its Library compares it with the list on GitHub). The
// library builds set it (firmware/scripts/build-library.sh); a build from the IDE is "+local".
#ifndef LIBRARY_BUILD_ID
#define LIBRARY_BUILD_ID SKETCH_ID "@" SKETCH_VERSION "+local"
#endif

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
#ifndef OTA_UPDATES  // "hold BOOT while off" = update mode (starts C3Updater, updater_c3.h)
#define OTA_UPDATES 1
#endif
#include "display_c3.h"
#include <ui/LgfxFonts.h>  // fonts built once and shared by the UI (no heap churn on font switches)
#if OTA_UPDATES
#include "updater_c3.h"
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

static bool started = false;  // app.begin() worked (Bluetooth is up)

void setup() {
  Serial.begin(115200);
  delay(300);  // USB CDC: give the PC a moment to open the port
  Serial.println("\n=== MusicLink NowPlayingC3 " SKETCH_VERSION " (" SKETCH_ID ") ===");
  // Newly installed? Count this start (3 without running properly -> updater). Not a restart from
  // a nearly empty battery: that says nothing about the program (it only shows "Battery low").
  if (esp_reset_reason() != ESP_RST_BROWNOUT) mlupdater::trialBegin();
  nptui::printMemory("boot");
  app.loadSettings();

  display.init();
  display.setRotation(app.settings().rotation);
  display.fillScreen(0);
  app.beginBacklight();

  // Switching off on purpose means this version works (ends its trial, if any).
#if OTA_UPDATES
  // hold BOOT = off (before begin); while off, hold BOOT again = update mode (C3Updater)
  app.enablePowerOff(
      BOOT_HOLD_OFF_MS,
      [] {
        mlupdater::trialConfirm();
        display.sleep();
      },
      [] { updater::request(display); });
  // the Music Link app's Library installs programs (PROTOCOL.md §10)
  app.enableUpdateRequests([](const char* secret) { updater::fromPhone(display, musicLink, secret); });
#else
  app.enablePowerOff(BOOT_HOLD_OFF_MS, [] {  // hold BOOT = off (before begin)
    mlupdater::trialConfirm();
    display.sleep();
  });
#endif
  app.setBuildId(LIBRARY_BUILD_ID);
  app.enableEyes();   // the "Eyes" display mode: eyes that live with the music (PROTOCOL.md §12).
                      // Never remove: Music player always keeps Album, Lyrics and Eyes (1.8.0 to 1.9.0 lost this line).
  app.enableShows();  // animations from the phone's Library, played as the screensaver (PROTOCOL.md §11)
#ifdef LIBRARY_PICTURE_MODE
  // v1.9 picture mode: your pictures and GIFs or pixel song art from the app, full screen
  // (PROTOCOL.md §17), as a fourth mode beside Album, Lyrics and Eyes.
  app.enablePictures();
#endif
  started = app.begin();  // UI buffers (before BLE), MusicLink, waiting screen
  Serial.printf("%dx%d, rotation %d, SPI %lu MHz%s\n", (int)display.width(), (int)display.height(),
                app.settings().rotation, (unsigned long)(TFT_SPI_FREQ / 1000000), TFT_CS_PIN < 0 ? " (no CS, mode 3)" : "");
}

void loop() {
  app.loop();
  // A new version confirms itself after 15 s of running, but not if its Bluetooth didn't start:
  // on trial, the watchdog then sends it back to the updater (the phone can't reach it otherwise).
  if (started) mlupdater::trialLoop();
}
