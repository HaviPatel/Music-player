/*
  MusicLink — NowPlayingTFT  (NodeMCU-32S + red 2.8" ILI9341, TFT_eSPI)

  A minimalist Apple-Music-style "now playing" screen: a big rounded cover, song title and
  artist on a background tinted with the cover's colour. Pausing shrinks the cover, playing
  springs it back. "Waiting for phone…" / "Not Playing" screens in the same style.

  Libraries (Tools > Manage Libraries):  NimBLE-Arduino 2.x, TFT_eSPI (Bodmer) 2.5.43,
  JPEGDEC (Larry Bank) 1.8.x. Board: "NodeMCU-32S" (esp32 by Espressif, 3.x).

  Display driver and wiring: build_opt.h (no need to touch TFT_eSPI's User_Setup.h).
  Orientation, backlight, colours, buttons: config.h.

  BOOT button: short press = play/pause, long press = next, double press = previous.

  Serial Monitor (115200 baud, "Newline" or "Both NL & CR"): live tuning, type "help".
    b <0-255>   brightness              p <0|1|2>  panel tuning preset
    c <x>       contrast (1.10)         k <x>      black level (0.03)
    g <x>       gamma (1.05)            s <x>      saturation (1.10)
    t           test pattern on / off   save       keep in flash + print #defines for config.h
    reset       back to config.h        mem        heap numbers
*/
// Include order matters: JPEGDEC (via NowPlayingTFTUI.h) must come before TFT_eSPI.h, which
// includes <FS.h> with FS_NO_GLOBALS and would hide the `File` type JPEGDEC.h expects.
#include "NowPlayingTFTUI.h"
#include "config.h"
#include "Tuning.h"

#include <Preferences.h>

#if !defined(CONFIG_IDF_TARGET_ESP32)
#error "NowPlayingTFT is set up for a classic ESP32 (NodeMCU-32S, GPIO 13/14/25-27/33). For another chip, change the pins in build_opt.h / config.h and remove this check."
#endif
#if !defined(MUSICLINK_TFT_SETUP)
#error "build_opt.h was not applied (it must sit next to NowPlayingTFT.ino; needs esp32 core 2.0.x or 3.x)"
#endif

TFT_eSPI tft;
NowPlayingTFTUI ui(tft);
MusicLink musicLink;  // (not "link": that name is taken by POSIX link())

// ---------------------------------------------------------------------------
// Settings that can be changed over Serial (defaults from config.h); panel presets: Tuning.h
// ---------------------------------------------------------------------------
static const Settings kDefaults = {BACKLIGHT_LEVEL, PANEL_TUNING, {CONTRAST, BLACK_LEVEL, GAMMA, SATURATION}};
static Settings settings = kDefaults;

// TFT_eSPI init + orientation + panel tuning. Used at start-up and for every re-init.
static void initPanel() {
  tft.init();
  tft.setRotation(DISPLAY_ROTATION);
  applyPanelTuning(tft, settings.panel);
#if defined(TFT_INVERSION_ON)
  tft.invertDisplay(true);  // (the init already did; keeps the panel state explicit)
#endif
}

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
// Play/pause feedback: animate at once, but only if the player allows that action, and fall
// back to the reported state if the phone doesn't confirm within 1.5 s.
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
// Backlight (LEDC PWM on TFT_BACKLIGHT_PIN): settings.backlight while something happens,
// BACKLIGHT_DIM after a while of waiting / not playing / paused. Changes fade smoothly.
// ---------------------------------------------------------------------------
static uint32_t lastActivity = 0;
static void activity() { lastActivity = millis(); }
#if TFT_BACKLIGHT_PIN >= 0
static int backlightNow = -1;
static uint32_t lastFadeStep = 0;
#endif

static void writeBacklight(int level) {
#if TFT_BACKLIGHT_PIN >= 0
  backlightNow = level;
#if defined(ESP_ARDUINO_VERSION_MAJOR) && ESP_ARDUINO_VERSION_MAJOR >= 3
  ledcWrite(TFT_BACKLIGHT_PIN, static_cast<uint32_t>(level));
#else
  ledcWrite(7, static_cast<uint32_t>(level));
#endif
#else
  (void)level;
#endif
}

static void beginBacklight() {
#if TFT_BACKLIGHT_PIN >= 0
#if defined(ESP_ARDUINO_VERSION_MAJOR) && ESP_ARDUINO_VERSION_MAJOR >= 3
  ledcAttach(TFT_BACKLIGHT_PIN, BACKLIGHT_PWM_HZ, 8);
#else
  ledcSetup(7, BACKLIGHT_PWM_HZ, 8);
  ledcAttachPin(TFT_BACKLIGHT_PIN, 7);
#endif
  writeBacklight(settings.backlight);
#endif
}

static void updateBacklight() {
#if TFT_BACKLIGHT_PIN >= 0
  const bool quiet = ui.idle() || ui.paused();
  const bool dim = BACKLIGHT_DIM_AFTER_S > 0 && quiet && !ui.testPattern() &&
                   millis() - lastActivity >= static_cast<uint32_t>(BACKLIGHT_DIM_AFTER_S) * 1000u;
  const int target = dim ? BACKLIGHT_DIM : settings.backlight;
  if (target == backlightNow || millis() - lastFadeStep < 10) return;
  lastFadeStep = millis();
  const int diff = target - backlightNow;
  int step = diff / 6;
  if (step == 0) step = diff > 0 ? 1 : -1;
  writeBacklight(backlightNow + step);
#endif
}

// ---------------------------------------------------------------------------
// TFT_eSPI is compiled with the flags from build_opt.h. Arduino doesn't rebuild the library
// when that file changes, so compare what the library was built with (getSetup) to what
// this sketch sees, and say so instead of showing garbage. (getSetup can't tell ILI9341 from
// ILI9341_2 or show inversion; the SPI clock catches a stale build from an older build_opt.h.)
// ---------------------------------------------------------------------------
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

static void printMemory(const char* when) {
  Serial.printf("[mem] %s: free heap %lu bytes, largest block %lu, lowest ever %lu\n", when,
                (unsigned long)ESP.getFreeHeap(), (unsigned long)ESP.getMaxAllocHeap(),
                (unsigned long)ESP.getMinFreeHeap());
}

// ---------------------------------------------------------------------------
// Serial tuning
// ---------------------------------------------------------------------------
static const char* kPrefsNamespace = "nptft";

struct SavedSettings {
  uint32_t magic;
  Settings saved;
  Settings defaultsAtSave;  // config.h at the time of "save": edited since? then config.h wins
};
static const uint32_t kSavedMagic = 0x4E505432;  // "NPT2"

static void loadSettings() {
  Preferences prefs;
  if (!prefs.begin(kPrefsNamespace, true)) return;  // nothing saved yet
  SavedSettings s;
  const bool found = prefs.getBytesLength("s") == sizeof s && prefs.getBytes("s", &s, sizeof s) == sizeof s &&
                     s.magic == kSavedMagic;
  prefs.end();
  if (!found) return;
  if (!sameSettings(s.defaultsAtSave, kDefaults)) {
    Serial.println("tuning: config.h changed since 'save', using config.h");
    return;
  }
  settings = s.saved;
  if (settings.panel > 2) settings.panel = kDefaults.panel;
  Serial.println("tuning: using the values saved with 'save' (type 'reset' for config.h)");
}

static void saveSettings(bool clear) {
  Preferences prefs;
  if (!prefs.begin(kPrefsNamespace, false)) {
    Serial.println("save failed (NVS)");
    return;
  }
  if (clear) {
    prefs.clear();
  } else {
    SavedSettings s;
    memset(&s, 0, sizeof s);
    s.magic = kSavedMagic;
    s.saved = settings;
    s.defaultsAtSave = kDefaults;
    prefs.putBytes("s", &s, sizeof s);
  }
  prefs.end();
}

static void caption(char* out, size_t n) {
  snprintf(out, n, "b%u p%u c%.2f k%.2f g%.2f s%.2f", settings.backlight, settings.panel, settings.tone.contrast,
           settings.tone.black, settings.tone.gamma, settings.tone.saturation);
}

static void printSettings() {
  char buf[64];
  caption(buf, sizeof buf);
  Serial.printf("now: %s\n", buf);
}

static void printHelp() {
  Serial.println(
      "commands:\n"
      "  b <0-255>   brightness             p <0|1|2>  panel preset (0 library, 1 standard, 2 deep blacks)\n"
      "  c <x>       contrast  0.5..2       k <x>      black level 0..0.3\n"
      "  g <x>       gamma     0.5..2       s <x>      saturation  0..2\n"
      "  t           test pattern on/off    save       keep in flash + print #defines for config.h\n"
      "  reset       back to config.h       mem        heap numbers");
  printSettings();
}

static float clampf(float v, float lo, float hi) { return v < lo ? lo : (v > hi ? hi : v); }

static void applyTone() {
  const bool test = ui.testPattern();
  ui.setTone(settings.tone, !test);
  if (test) {
    char buf[64];
    caption(buf, sizeof buf);
    ui.showTestPattern(true, buf);
  }
}

static void applyPanel() {
  initPanel();
  ui.redraw();
}

static void handleCommand(char* line) {
  while (*line == ' ') ++line;
  char* arg = line;
  while (*arg && *arg != ' ') ++arg;
  if (*arg) *arg++ = '\0';
  const bool hasArg = *arg != '\0';
  const float v = hasArg ? static_cast<float>(atof(arg)) : 0.0f;
  activity();

  if (strcmp(line, "b") == 0 && hasArg) {
    settings.backlight = static_cast<uint8_t>(clampf(v, 0, 255));
#if TFT_BACKLIGHT_PIN < 0
    Serial.println("(no backlight pin in config.h: TFT_BACKLIGHT_PIN is -1)");
#else
    writeBacklight(settings.backlight);
#endif
    if (ui.testPattern()) applyTone();  // refresh the caption
  } else if (strcmp(line, "p") == 0 && hasArg) {
    settings.panel = static_cast<uint8_t>(clampf(v, 0, 2));
    if (ui.testPattern()) {
      initPanel();
      applyTone();
    } else {
      applyPanel();
    }
  } else if (strcmp(line, "c") == 0 && hasArg) {
    settings.tone.contrast = clampf(v, 0.5f, 2.0f);
    applyTone();
  } else if (strcmp(line, "k") == 0 && hasArg) {
    settings.tone.black = clampf(v, 0.0f, 0.3f);
    applyTone();
  } else if (strcmp(line, "g") == 0 && hasArg) {
    settings.tone.gamma = clampf(v, 0.5f, 2.0f);
    applyTone();
  } else if (strcmp(line, "s") == 0 && hasArg) {
    settings.tone.saturation = clampf(v, 0.0f, 2.0f);
    applyTone();
  } else if (strcmp(line, "t") == 0) {
    char buf[64];
    caption(buf, sizeof buf);
    ui.showTestPattern(!ui.testPattern(), buf);
  } else if (strcmp(line, "save") == 0) {
    saveSettings(false);
    Serial.println("saved. To make these the defaults, put this in config.h:");
    Serial.printf("#define BACKLIGHT_LEVEL %u\n#define PANEL_TUNING %u\n", settings.backlight, settings.panel);
    Serial.printf("#define CONTRAST %.2f\n#define BLACK_LEVEL %.2f\n#define GAMMA %.2f\n#define SATURATION %.2f\n",
                  settings.tone.contrast, settings.tone.black, settings.tone.gamma, settings.tone.saturation);
    return;
  } else if (strcmp(line, "reset") == 0) {
    saveSettings(true);
    settings = kDefaults;
    writeBacklight(settings.backlight);
    initPanel();
    applyTone();
    Serial.println("back to config.h (saved values cleared)");
  } else if (strcmp(line, "mem") == 0) {
    printMemory("now");
    return;
  } else if (strcmp(line, "help") == 0 || strcmp(line, "?") == 0) {
    printHelp();
    return;
  } else {
    if (*line) Serial.printf("unknown command \"%s\" (type help)\n", line);
    return;
  }
  printSettings();
}

static void pollSerial() {
  static char buf[48];
  static size_t len = 0;
  while (Serial.available() > 0) {
    const int c = Serial.read();
    if (c == '\n' || c == '\r') {
      buf[len] = '\0';
      if (len > 0) handleCommand(buf);
      len = 0;
    } else if (len + 1 < sizeof buf) {
      buf[len++] = static_cast<char>(c);
    }
  }
}

// ---------------------------------------------------------------------------
void setup() {
  Serial.begin(115200);
  delay(200);
  Serial.println("\n=== MusicLink NowPlayingTFT ===");
  printMemory("boot");
  loadSettings();

  initPanel();
  tft.fillScreen(TFT_BLACK);
  beginBacklight();

  if (!tftSetupMatches()) {
    ui.begin();
    ui.showError("Rebuild needed", "build_opt.h changed: Tools > Core Debug Level, upload again");
    for (;;) delay(1000);
  }

  // Before BLE: the cover copy (~62 KB) needs one big block of RAM.
  const uint16_t artSize = ui.begin(SHOW_PROGRESS != 0);  // the phone scales the cover to exactly this
  ui.setTone(settings.tone, false);
  if (!ui.spritesOk()) Serial.println("WARNING: not enough RAM for the text sprites");
  if (!ui.decoderOk()) Serial.println("WARNING: not enough RAM for the JPEG decoder (no covers)");
  Serial.printf("[mem] ui: cover copy %lu bytes (%ux%u), decoder %lu bytes\n", (unsigned long)ui.coverCopyBytes(),
                ui.pausedSize(), ui.pausedSize(), (unsigned long)ui.decoderBytes());
  printMemory("ui ready");
  // BLE (~50-60 KB) + 2 art buffers (48 KB) + 40 KB headroom must still fit; else drop the copy.
  if (ESP.getFreeHeap() < 150u * 1024u && ui.coverCopyOk()) {
    ui.releaseCoverCopy();
    Serial.println("low RAM: no cover copy (the pause animation decodes each frame instead)");
  }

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
    printMemory("art");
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
  cfg.maxArtBytes = 24 * 1024;  // per buffer, two buffers; a 220 px JPEG is ~10-20 KB
  cfg.jpegQuality = 0;          // phone picks the best quality that fits
  cfg.hasDisplay = true;
  cfg.hasControls = true;       // BOOT button
  if (!musicLink.begin(cfg)) Serial.println("MusicLink: BLE init failed");

  // Keep >= 40 KB free for BLE at run time; without the copy the animation decodes every frame.
  if (ESP.getFreeHeap() < 40u * 1024u && ui.coverCopyOk()) {
    ui.releaseCoverCopy();
    Serial.println("low RAM: released the cover copy (the pause animation decodes each frame instead)");
  }

  ui.setDeviceName(musicLink.deviceName());
  ui.showWaiting();
  activity();
  Serial.printf("%dx%d (rotation %d), cover %ux%u, advertising as \"%s\"\n", (int)tft.width(), (int)tft.height(),
                DISPLAY_ROTATION, artSize, artSize, musicLink.deviceName());
  printMemory("ready");
  Serial.println("type \"help\" for live colour / brightness tuning");
}

void loop() {
  musicLink.loop();  // runs the callbacks above
  pollSerial();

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

  updateBacklight();
  ui.update(musicLink.positionMs(), musicLink.durationMs());
  if (!ui.animating()) delay(2);
}
