// NowPlayingApp.h — everything the NowPlayingTFT / NowPlayingC3 sketches share besides the
// display set-up: MusicLink callbacks -> NowPlayingUI, BOOT-button gestures and optional extra
// buttons, optimistic play/pause, backlight PWM with idle dimming, `[mem]` logging and the live
// Serial tuning (b / p / c / k / g / s / t / save / reset / mem / help, kept in NVS).
//
// ESP32 Arduino only (LEDC, Preferences). Used as:
//
//   NowPlayingUI<Gfx, Sprite> ui(display);
//   NowPlayingApp<NowPlayingUI<Gfx, Sprite>> app(ui, musicLink, appConfig);
//   setup(): app.loadSettings(); <init the panel>; app.begin();     loop(): app.loop();
#pragma once

#include <Arduino.h>
#include <MusicLink.h>
#include <Preferences.h>
#include <string.h>

#include <functional>

#include "NowPlayingUI.h"

namespace nptui {

// What can be changed over Serial (defaults come from the sketch's config.h).
struct Settings {
  uint8_t backlight;  // 0..255
  uint8_t panel;      // panel tuning preset (only displays that have presets)
  Tone tone;
};

inline bool sameSettings(const Settings& a, const Settings& b) {
  return a.backlight == b.backlight && a.panel == b.panel && a.tone.contrast == b.tone.contrast &&
         a.tone.black == b.tone.black && a.tone.gamma == b.tone.gamma && a.tone.saturation == b.tone.saturation;
}

struct AppConfig {
  Settings defaults;
  int backlightPin;        // -1 = none
  uint32_t backlightHz;    // LEDC PWM frequency
  uint8_t backlightDim;    // level after dimAfterS of waiting / not playing / paused
  uint32_t dimAfterS;      // 0 = never dim
  int bootPin, prevPin, playPin, nextPin;  // buttons to GND, -1 = none
  const char* deviceName;  // nullptr = "MusicLink-XXXX"
  bool showProgress;
  uint32_t maxArtBytes;    // per artwork buffer (two buffers)
  uint8_t panelPresets;    // number of 'p' presets (0 = command not available)
  const char* panelHelp;   // e.g. "0 library, 1 standard, 2 deep blacks"
  const char* prefsNamespace;
};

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

inline void printMemory(const char* when) {
  Serial.printf("[mem] %s: free heap %lu bytes, largest block %lu, lowest ever %lu\n", when,
                static_cast<unsigned long>(ESP.getFreeHeap()), static_cast<unsigned long>(ESP.getMaxAllocHeap()),
                static_cast<unsigned long>(ESP.getMinFreeHeap()));
}

}  // namespace nptui

template <class UI>
class NowPlayingApp {
 public:
  using Settings = nptui::Settings;
  // Re-initialises the panel with a tuning preset (Serial "p", "reset"); may be empty.
  using PanelHook = std::function<void(uint8_t preset)>;

  NowPlayingApp(UI& ui, MusicLink& link, const nptui::AppConfig& cfg)
      : ui_(ui), link_(link), cfg_(cfg), settings_(cfg.defaults), boot_(cfg.bootPin), prev_(cfg.prevPin),
        play_(cfg.playPin), next_(cfg.nextPin) {}

  void setPanelHook(PanelHook hook) { panelHook_ = std::move(hook); }
  const Settings& settings() const { return settings_; }

  // Settings saved with "save" (unless config.h changed since). Call first in setup().
  void loadSettings() {
    Preferences prefs;
    if (!prefs.begin(cfg_.prefsNamespace, true)) return;  // nothing saved yet
    Saved s;
    const bool found = prefs.getBytesLength("s") == sizeof s && prefs.getBytes("s", &s, sizeof s) == sizeof s &&
                       s.magic == kSavedMagic;
    prefs.end();
    if (!found) return;
    if (!nptui::sameSettings(s.defaultsAtSave, cfg_.defaults)) {
      Serial.println("tuning: config.h changed since 'save', using config.h");
      return;
    }
    settings_ = s.saved;
    if (settings_.panel >= cfg_.panelPresets) settings_.panel = cfg_.defaults.panel;
    Serial.println("tuning: using the values saved with 'save' (type 'reset' for config.h)");
  }

  // Backlight on (call right after the panel shows black, so no power-up garbage is visible).
  void beginBacklight() {
    if (cfg_.backlightPin < 0) return;
#if defined(ESP_ARDUINO_VERSION_MAJOR) && ESP_ARDUINO_VERSION_MAJOR >= 3
    ledcAttach(cfg_.backlightPin, cfg_.backlightHz, 8);
#else
    ledcSetup(kLedcChannel, cfg_.backlightHz, 8);
    ledcAttachPin(cfg_.backlightPin, kLedcChannel);
#endif
    writeBacklight(settings_.backlight);
  }

  // UI buffers (before BLE: they want big contiguous blocks), MusicLink, the waiting screen.
  bool begin() {
    const uint16_t artSize = ui_.begin(cfg_.showProgress);  // the phone scales the cover to this
    ui_.setTone(settings_.tone, false);
    if (!ui_.spritesOk()) Serial.println("WARNING: not enough RAM for the text sprites");
    if (!ui_.decoderOk()) Serial.println("WARNING: not enough RAM for the JPEG decoder (no covers)");
    Serial.printf("[mem] ui: cover copy %lu bytes (%ux%u), decoder %lu bytes\n",
                  static_cast<unsigned long>(ui_.coverCopyBytes()), ui_.pausedSize(), ui_.pausedSize(),
                  static_cast<unsigned long>(ui_.decoderBytes()));
    nptui::printMemory("ui ready");
    // BLE (~50-60 KB) + 2 art buffers + 40 KB headroom must still fit; else drop the copy.
    if (ESP.getFreeHeap() < 2u * cfg_.maxArtBytes + 100u * 1024u && ui_.coverCopyOk()) {
      ui_.releaseCoverCopy();
      Serial.println("low RAM: no cover copy (the pause animation decodes each frame instead)");
    }

    boot_.begin();
    prev_.begin();
    play_.begin();
    next_.begin();

    link_.onConnectionChanged([this](bool connected) {
      activity();
      optimistic_ = false;
      if (connected) {
        ui_.showConnected();
      } else {
        ui_.showWaiting();
      }
      nptui::printMemory(connected ? "connected" : "disconnected");
    });
    link_.onTrackChanged([this](const MusicLinkTrack& t) {
      activity();
      ui_.setTrack(t);
    });
    link_.onPlaybackChanged([this](const MusicLinkPlayback& p) {
      activity();
      optimistic_ = false;  // the phone has spoken
      ui_.setPlaying(shownAsPlaying(p));
    });
    link_.onArtwork([this](const MusicLinkArtwork& a) {
      activity();
      ui_.setArtwork(a);
      Serial.printf("[art] %u bytes %ux%u, drawn in %lu ms\n", static_cast<unsigned>(a.length), a.width, a.height,
                    static_cast<unsigned long>(ui_.lastJpegMs()));
      nptui::printMemory("art");
    });
    link_.onArtworkCleared([this](uint32_t trackId) { ui_.clearArtwork(trackId); });
    link_.onSessionCleared([this]() {
      activity();
      ui_.showIdle();
    });

    MusicLinkConfig lc;
    lc.deviceName = cfg_.deviceName;
    lc.artFormat = MusicLinkArtFormat::JPEG;
    lc.artWidth = artSize;
    lc.artHeight = artSize;
    lc.maxArtBytes = cfg_.maxArtBytes;
    lc.jpegQuality = 0;  // phone picks the best quality that fits
    lc.hasDisplay = true;
    lc.hasControls = cfg_.bootPin >= 0 || cfg_.playPin >= 0;
    const bool ok = link_.begin(lc);
    if (!ok) Serial.println("MusicLink: BLE init failed");

    // Keep >= 40 KB free for BLE at run time; without the copy the animation decodes every frame.
    if (ESP.getFreeHeap() < 40u * 1024u && ui_.coverCopyOk()) {
      ui_.releaseCoverCopy();
      Serial.println("low RAM: released the cover copy (the pause animation decodes each frame instead)");
    }

    ui_.setDeviceName(link_.deviceName());
    ui_.showWaiting();
    activity();
    Serial.printf("cover %ux%u, advertising as \"%s\"\n", artSize, artSize, link_.deviceName());
    nptui::printMemory("ready");
    Serial.println("type \"help\" for live colour / brightness tuning");
    return ok;
  }

  void loop() {
    link_.loop();  // runs the callbacks
    pollSerial();

    switch (boot_.poll()) {
      case nptui::GestureButton::SHORT_PRESS: activity(); togglePlayPause(); break;
      case nptui::GestureButton::LONG_PRESS: activity(); link_.next(); break;
      case nptui::GestureButton::DOUBLE_PRESS: activity(); link_.previous(); break;
      default: break;
    }
    if (play_.pressed()) {
      activity();
      togglePlayPause();
    }
    if (next_.pressed()) {
      activity();
      link_.next();
    }
    if (prev_.pressed()) {
      activity();
      link_.previous();
    }
    if (optimistic_ && millis() - optimisticSince_ >= kOptimisticTimeoutMs) {
      optimistic_ = false;  // no confirmation: show what the phone last reported
      ui_.setPlaying(shownAsPlaying(link_.playback()));
    }

    updateBacklight();
    ui_.update(link_.positionMs(), link_.durationMs());
    if (!ui_.animating()) delay(2);
  }

 private:
  static const uint32_t kOptimisticTimeoutMs = 1500;
  static const uint8_t kLedcChannel = 1;  // core 2.x only (C3 has channels 0-5)
  static const uint32_t kSavedMagic = 0x4E505432;  // "NPT2"

  struct Saved {
    uint32_t magic;
    Settings saved;
    Settings defaultsAtSave;  // config.h at the time of "save": edited since? then config.h wins
  };

  static bool shownAsPlaying(const MusicLinkPlayback& p) {
    return p.state == MusicLinkPlayState::Playing || p.state == MusicLinkPlayState::Buffering;
  }

  // Animate at once, but only if the player allows that action; fall back to the reported
  // state if the phone doesn't confirm within 1.5 s.
  void togglePlayPause() {
    const MusicLinkPlayback& p = link_.playback();
    const bool playing = shownAsPlaying(p);
    const bool allowed = p.can(playing ? musiclink::kActionPause : musiclink::kActionPlay);
    if (link_.togglePlayPause() && allowed) {
      ui_.setPlaying(!playing);  // optimistic; the phone confirms with PLAYBACK
      optimistic_ = true;
      optimisticSince_ = millis();
    }
  }

  // ---- backlight: settings.backlight while something happens, dimmed after a quiet while,
  // changes fade smoothly ----
  void activity() { lastActivity_ = millis(); }

  void writeBacklight(int level) {
    if (cfg_.backlightPin < 0) return;
    backlightNow_ = level;
#if defined(ESP_ARDUINO_VERSION_MAJOR) && ESP_ARDUINO_VERSION_MAJOR >= 3
    ledcWrite(cfg_.backlightPin, static_cast<uint32_t>(level));
#else
    ledcWrite(kLedcChannel, static_cast<uint32_t>(level));
#endif
  }

  void updateBacklight() {
    if (cfg_.backlightPin < 0) return;
    const bool quiet = ui_.idle() || ui_.paused();
    const bool dim = cfg_.dimAfterS > 0 && quiet && !ui_.testPattern() &&
                     millis() - lastActivity_ >= cfg_.dimAfterS * 1000u;
    const int target = dim ? cfg_.backlightDim : settings_.backlight;
    if (target == backlightNow_ || millis() - lastFadeStep_ < 10) return;
    lastFadeStep_ = millis();
    const int diff = target - backlightNow_;
    int step = diff / 6;
    if (step == 0) step = diff > 0 ? 1 : -1;
    writeBacklight(backlightNow_ + step);
  }

  // ---- Serial tuning ----
  void saveSettings(bool clear) {
    Preferences prefs;
    if (!prefs.begin(cfg_.prefsNamespace, false)) {
      Serial.println("save failed (NVS)");
      return;
    }
    if (clear) {
      prefs.clear();
    } else {
      Saved s;
      memset(&s, 0, sizeof s);
      s.magic = kSavedMagic;
      s.saved = settings_;
      s.defaultsAtSave = cfg_.defaults;
      prefs.putBytes("s", &s, sizeof s);
    }
    prefs.end();
  }

  void caption(char* out, size_t n) const {
    if (cfg_.panelPresets > 0) {
      snprintf(out, n, "b%u p%u c%.2f k%.2f g%.2f s%.2f", settings_.backlight, settings_.panel,
               settings_.tone.contrast, settings_.tone.black, settings_.tone.gamma, settings_.tone.saturation);
    } else {
      snprintf(out, n, "b%u c%.2f k%.2f g%.2f s%.2f", settings_.backlight, settings_.tone.contrast,
               settings_.tone.black, settings_.tone.gamma, settings_.tone.saturation);
    }
  }

  void printSettings() const {
    char buf[64];
    caption(buf, sizeof buf);
    Serial.printf("now: %s\n", buf);
  }

  void printHelp() const {
    Serial.println("commands:");
    Serial.println("  b <0-255>   brightness");
    if (cfg_.panelPresets > 0) Serial.printf("  p <0-%u>     panel preset (%s)\n", static_cast<unsigned>(cfg_.panelPresets - 1), cfg_.panelHelp);
    Serial.println("  c <x>       contrast 0.5..2      k <x>  black level 0..0.3");
    Serial.println("  g <x>       gamma 0.5..2         s <x>  saturation 0..2");
    Serial.println("  t           test pattern on/off");
    Serial.println("  save        keep in flash + print #defines for config.h");
    Serial.println("  reset       back to config.h     mem    heap numbers");
    printSettings();
  }

  static float clampf(float v, float lo, float hi) { return v < lo ? lo : (v > hi ? hi : v); }

  void applyTone() {
    const bool test = ui_.testPattern();
    ui_.setTone(settings_.tone, !test);
    if (test) {
      char buf[64];
      caption(buf, sizeof buf);
      ui_.showTestPattern(true, buf);
    }
  }

  void reinitPanel() {
    if (panelHook_) panelHook_(settings_.panel);
  }

  void handleCommand(char* line) {
    while (*line == ' ') ++line;
    char* arg = line;
    while (*arg && *arg != ' ') ++arg;
    if (*arg) *arg++ = '\0';
    const bool hasArg = *arg != '\0';
    const float v = hasArg ? static_cast<float>(atof(arg)) : 0.0f;
    activity();

    if (strcmp(line, "b") == 0 && hasArg) {
      settings_.backlight = static_cast<uint8_t>(clampf(v, 0, 255));
      if (cfg_.backlightPin < 0) Serial.println("(no backlight pin in config.h)");
      writeBacklight(settings_.backlight);
      if (ui_.testPattern()) applyTone();  // refresh the caption
    } else if (strcmp(line, "p") == 0 && hasArg && cfg_.panelPresets > 0) {
      settings_.panel = static_cast<uint8_t>(clampf(v, 0, cfg_.panelPresets - 1));
      reinitPanel();
      if (ui_.testPattern()) {
        applyTone();
      } else {
        ui_.redraw();
      }
    } else if (strcmp(line, "c") == 0 && hasArg) {
      settings_.tone.contrast = clampf(v, 0.5f, 2.0f);
      applyTone();
    } else if (strcmp(line, "k") == 0 && hasArg) {
      settings_.tone.black = clampf(v, 0.0f, 0.3f);
      applyTone();
    } else if (strcmp(line, "g") == 0 && hasArg) {
      settings_.tone.gamma = clampf(v, 0.5f, 2.0f);
      applyTone();
    } else if (strcmp(line, "s") == 0 && hasArg) {
      settings_.tone.saturation = clampf(v, 0.0f, 2.0f);
      applyTone();
    } else if (strcmp(line, "t") == 0) {
      char buf[64];
      caption(buf, sizeof buf);
      ui_.showTestPattern(!ui_.testPattern(), buf);
    } else if (strcmp(line, "save") == 0) {
      saveSettings(false);
      Serial.println("saved. To make these the defaults, put this in config.h:");
      Serial.printf("#define BACKLIGHT_LEVEL %u\n", settings_.backlight);
      if (cfg_.panelPresets > 0) Serial.printf("#define PANEL_TUNING %u\n", settings_.panel);
      Serial.printf("#define CONTRAST %.2f\n#define BLACK_LEVEL %.2f\n#define GAMMA %.2f\n#define SATURATION %.2f\n",
                    settings_.tone.contrast, settings_.tone.black, settings_.tone.gamma, settings_.tone.saturation);
      return;
    } else if (strcmp(line, "reset") == 0) {
      saveSettings(true);
      settings_ = cfg_.defaults;
      writeBacklight(settings_.backlight);
      reinitPanel();
      applyTone();
      Serial.println("back to config.h (saved values cleared)");
    } else if (strcmp(line, "mem") == 0) {
      nptui::printMemory("now");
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

  void pollSerial() {
    while (Serial.available() > 0) {
      const int c = Serial.read();
      if (c == '\n' || c == '\r') {
        lineBuf_[lineLen_] = '\0';
        if (lineLen_ > 0) handleCommand(lineBuf_);
        lineLen_ = 0;
      } else if (lineLen_ + 1 < sizeof lineBuf_) {
        lineBuf_[lineLen_++] = static_cast<char>(c);
      }
    }
  }

  UI& ui_;
  MusicLink& link_;
  nptui::AppConfig cfg_;
  Settings settings_;
  PanelHook panelHook_;
  nptui::GestureButton boot_;
  nptui::Button prev_, play_, next_;
  bool optimistic_ = false;
  uint32_t optimisticSince_ = 0;
  uint32_t lastActivity_ = 0;
  int backlightNow_ = -1;
  uint32_t lastFadeStep_ = 0;
  char lineBuf_[48] = {};
  size_t lineLen_ = 0;
};
