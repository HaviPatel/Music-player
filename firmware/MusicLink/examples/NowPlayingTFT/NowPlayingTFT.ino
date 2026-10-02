/*
  MusicLink — NowPlayingTFT  (NodeMCU-32S + red 2.8" ILI9341, TFT_eSPI)

  The Apple-Music-style "now playing" screen for TFT_eSPI displays: big rounded cover,
  title / artist, progress bar with elapsed / -remaining time, play/pause, a background
  tinted with the cover's colour, "Waiting for phone…" / "Not Playing" screens.

  Libraries (Tools > Manage Libraries):  NimBLE-Arduino 2.x, TFT_eSPI (Bodmer) 2.5.43,
  JPEGDEC (Larry Bank) 1.8.x. Board: "NodeMCU-32S" (esp32 by Espressif, 3.x).

  Display wiring and driver: build_opt.h (no need to touch TFT_eSPI's User_Setup.h).
  Orientation, buttons, backlight: config.h.

  BOOT button: short press = play/pause, long press = next, double press = previous.
*/
// Include order matters: JPEGDEC (via NowPlayingTFTUI.h) must come before TFT_eSPI.h, which
// includes <FS.h> with FS_NO_GLOBALS and would hide the `File` type JPEGDEC.h expects.
#include "NowPlayingTFTUI.h"
#include "config.h"

#if !defined(CONFIG_IDF_TARGET_ESP32)
#error "NowPlayingTFT is set up for a classic ESP32 (NodeMCU-32S, GPIO 13/14/25-27). For another chip, change the pins in build_opt.h and remove this check."
#endif
#if !defined(MUSICLINK_TFT_SETUP)
#error "build_opt.h was not applied (it must sit next to NowPlayingTFT.ino; needs esp32 core 2.0.x or 3.x)"
#endif

TFT_eSPI tft;
NowPlayingTFTUI ui(tft);
MusicLink musicLink;  // (not "link": that name is taken by POSIX link())

// ---------------------------------------------------------------------------
// Buttons
// ---------------------------------------------------------------------------
// BOOT button gestures: debounced short / long / double press.
class GestureButton {
 public:
  enum Gesture { NONE, SHORT_PRESS, DOUBLE_PRESS, LONG_PRESS };
  explicit GestureButton(int pin) : pin_(pin) {}
  void begin() {
    if (pin_ >= 0) pinMode(pin_, INPUT_PULLUP);
  }
  Gesture poll() {
    if (pin_ < 0) return NONE;
    const uint32_t now = millis();
    const bool raw = digitalRead(pin_) == LOW;  // active low
    if (raw != lastRaw_) {
      lastRaw_ = raw;
      changedAt_ = now;
    }
    if (now - changedAt_ >= kDebounceMs && raw != pressed_) {
      pressed_ = raw;
      if (pressed_) {
        downAt_ = now;
        longFired_ = false;
      } else if (!longFired_) {
        ++clicks_;
        upAt_ = now;
        if (clicks_ >= 2) {
          clicks_ = 0;
          return DOUBLE_PRESS;
        }
      }
    }
    if (pressed_ && !longFired_ && now - downAt_ >= kLongPressMs) {
      longFired_ = true;
      clicks_ = 0;
      return LONG_PRESS;
    }
    if (!pressed_ && clicks_ == 1 && now - upAt_ >= kDoubleGapMs) {
      clicks_ = 0;
      return SHORT_PRESS;
    }
    return NONE;
  }

 private:
  static const uint32_t kDebounceMs = 25;
  static const uint32_t kLongPressMs = 600;
  static const uint32_t kDoubleGapMs = 300;
  int pin_;
  bool lastRaw_ = false, pressed_ = false, longFired_ = false;
  uint32_t changedAt_ = 0, downAt_ = 0, upAt_ = 0;
  uint8_t clicks_ = 0;
};

// Optional extra buttons: one action per press.
class Button {
 public:
  explicit Button(int pin) : pin_(pin) {}
  void begin() {
    if (pin_ >= 0) pinMode(pin_, INPUT_PULLUP);
  }
  bool pressed() {
    if (pin_ < 0) return false;
    const bool down = digitalRead(pin_) == LOW;
    const uint32_t now = millis();
    if (down != raw_) {
      raw_ = down;
      changedAt_ = now;
    }
    if (now - changedAt_ >= 30 && down != stable_) {
      stable_ = down;
      return stable_;
    }
    return false;
  }

 private:
  int pin_;
  bool raw_ = false, stable_ = false;
  uint32_t changedAt_ = 0;
};

GestureButton bootButton(BOOT_BUTTON_PIN);
Button prevButton(BUTTON_PREV_PIN);
Button playButton(BUTTON_PLAY_PIN);
Button nextButton(BUTTON_NEXT_PIN);

// ---------------------------------------------------------------------------
// Play/pause feedback: flip the glyph at once, but only if the player allows that action,
// and fall back to the reported state if the phone doesn't confirm within 1.5 s.
// ---------------------------------------------------------------------------
static bool optimistic = false;
static uint32_t optimisticSince = 0;
static const uint32_t kOptimisticTimeoutMs = 1500;

static bool shownAsPlaying(const MusicLinkPlayback& p) {
  return p.state == MusicLinkPlayState::Playing || p.state == MusicLinkPlayState::Buffering;
}

static void togglePlayPause() {
  const MusicLinkPlayback& p = musicLink.playback();
  const bool playing = shownAsPlaying(p);
  const bool allowed = p.can(playing ? musiclink::kActionPause : musiclink::kActionPlay);
  if (musicLink.togglePlayPause() && allowed) {
    ui.setPlaying(!playing);  // optimistic; the phone confirms with PLAYBACK
    optimistic = true;
    optimisticSince = millis();
  }
}

// ---------------------------------------------------------------------------
// Backlight (only if TFT_BACKLIGHT_PIN is set): full while something happens, dimmed
// after 30 s on the waiting / idle screen.
// ---------------------------------------------------------------------------
static const uint32_t kDimAfterMs = 30000;
static uint32_t lastActivity = 0;
static void activity() { lastActivity = millis(); }
#if TFT_BACKLIGHT_PIN >= 0
static int backlight = -1;
#endif

static void setBacklight(uint8_t level) {
#if TFT_BACKLIGHT_PIN >= 0
  if (backlight == level) return;
  backlight = level;
#if defined(ESP_ARDUINO_VERSION_MAJOR) && ESP_ARDUINO_VERSION_MAJOR >= 3
  ledcWrite(TFT_BACKLIGHT_PIN, level);
#else
  ledcWrite(7, level);
#endif
#else
  (void)level;
#endif
}

static void beginBacklight() {
#if TFT_BACKLIGHT_PIN >= 0
#if defined(ESP_ARDUINO_VERSION_MAJOR) && ESP_ARDUINO_VERSION_MAJOR >= 3
  ledcAttach(TFT_BACKLIGHT_PIN, 5000, 8);
#else
  ledcSetup(7, 5000, 8);
  ledcAttachPin(TFT_BACKLIGHT_PIN, 7);
#endif
  setBacklight(BACKLIGHT_FULL);
#endif
}

// ---------------------------------------------------------------------------
// TFT_eSPI is compiled with the flags from build_opt.h. Arduino doesn't rebuild the library
// when that file changes, so compare what the library was built with (getSetup) to what
// this sketch sees, and say so instead of showing garbage.
// ---------------------------------------------------------------------------
static bool tftSetupMatches() {
  setup_t s;
  tft.getSetup(s);
  bool ok = s.tft_driver == TFT_DRIVER && s.pin_tft_mosi == TFT_MOSI && s.pin_tft_clk == TFT_SCLK &&
            s.pin_tft_cs == TFT_CS && s.pin_tft_dc == TFT_DC && s.tft_spi_freq == SPI_FREQUENCY / 100000;
#if defined(TFT_RST)
  ok = ok && s.pin_tft_rst == TFT_RST;
#endif
  Serial.printf("TFT_eSPI %s: driver 0x%04x, MOSI %d SCLK %d CS %d DC %d RST %d, %d.%d MHz%s\n", s.version.c_str(),
                s.tft_driver, s.pin_tft_mosi, s.pin_tft_clk, s.pin_tft_cs, s.pin_tft_dc, s.pin_tft_rst,
                s.tft_spi_freq / 10, s.tft_spi_freq % 10, ok ? "" : "  <-- does NOT match build_opt.h");
  return ok;
}

static void printMemory(const char* when) {
  Serial.printf("[mem] %s: free heap %lu bytes, largest block %lu, lowest ever %lu\n", when,
                (unsigned long)ESP.getFreeHeap(), (unsigned long)ESP.getMaxAllocHeap(),
                (unsigned long)ESP.getMinFreeHeap());
}

// ---------------------------------------------------------------------------
void setup() {
  Serial.begin(115200);
  delay(200);
  Serial.println("\n=== MusicLink NowPlayingTFT ===");
  printMemory("boot");

  tft.init();
  tft.setRotation(DISPLAY_ROTATION);
  tft.fillScreen(TFT_BLACK);
  beginBacklight();

  if (!tftSetupMatches()) {
    ui.begin();
    ui.showError("Rebuild needed", "build_opt.h changed: Tools > Core Debug Level, upload again");
    for (;;) delay(1000);
  }

  const uint16_t artSize = ui.begin();  // the phone scales the cover to exactly this
  if (!ui.spritesOk()) Serial.println("WARNING: not enough RAM for the text sprites");

  bootButton.begin();
  prevButton.begin();
  playButton.begin();
  nextButton.begin();

  musicLink.onConnectionChanged([](bool connected) {
    activity();
    optimistic = false;
    if (connected) {
      ui.showConnected();
    } else {
      ui.showWaiting();
    }
    printMemory(connected ? "connected" : "disconnected");
  });
  musicLink.onTrackChanged([](const MusicLinkTrack& t) {
    activity();
    ui.setTrack(t);
  });
  musicLink.onPlaybackChanged([](const MusicLinkPlayback& p) {
    activity();
    optimistic = false;  // the phone has spoken
    ui.setPlaying(shownAsPlaying(p));
  });
  musicLink.onArtwork([](const MusicLinkArtwork& a) {
    activity();
    ui.setArtwork(a);
    Serial.printf("[art] %u bytes %ux%u, drawn in %lu ms\n", (unsigned)a.length, a.width, a.height,
                  (unsigned long)ui.lastJpegMs());
  });
  musicLink.onArtworkCleared([](uint32_t trackId) { ui.clearArtwork(trackId); });
  musicLink.onSessionCleared([]() {
    activity();
    ui.showIdle();
  });

  MusicLinkConfig cfg;
  cfg.deviceName = DEVICE_NAME;
  cfg.artFormat = MusicLinkArtFormat::JPEG;
  cfg.artWidth = artSize;
  cfg.artHeight = artSize;
  cfg.maxArtBytes = 32 * 1024;  // per buffer, two buffers; plenty for a ~184 px JPEG
  cfg.jpegQuality = 0;          // phone picks the best quality that fits
  cfg.hasDisplay = true;
  cfg.hasControls = true;       // BOOT button
  if (!musicLink.begin(cfg)) Serial.println("MusicLink: BLE init failed");

  ui.setDeviceName(musicLink.deviceName());
  ui.showWaiting();
  activity();
  Serial.printf("%dx%d (rotation %d), cover %ux%u, advertising as \"%s\"\n", (int)tft.width(), (int)tft.height(),
                DISPLAY_ROTATION, artSize, artSize, musicLink.deviceName());
  printMemory("ready");
}

void loop() {
  musicLink.loop();  // runs the callbacks above

  switch (bootButton.poll()) {
    case GestureButton::SHORT_PRESS: activity(); togglePlayPause(); break;
    case GestureButton::LONG_PRESS: activity(); musicLink.next(); break;
    case GestureButton::DOUBLE_PRESS: activity(); musicLink.previous(); break;
    default: break;
  }
  if (playButton.pressed()) {
    activity();
    togglePlayPause();
  }
  if (nextButton.pressed()) {
    activity();
    musicLink.next();
  }
  if (prevButton.pressed()) {
    activity();
    musicLink.previous();
  }
  if (optimistic && millis() - optimisticSince >= kOptimisticTimeoutMs) {
    optimistic = false;  // no confirmation: show what the phone last reported
    ui.setPlaying(shownAsPlaying(musicLink.playback()));
  }

  setBacklight((ui.idle() && millis() - lastActivity >= kDimAfterMs) ? BACKLIGHT_DIM : BACKLIGHT_FULL);
  ui.update(musicLink.positionMs(), musicLink.durationMs());
  delay(2);
}
