// NowPlayingApp.h — everything the NowPlayingTFT / NowPlayingC3 sketches share besides the
// display set-up: MusicLink callbacks -> NowPlayingUI, BOOT-button gestures (optionally also
// on/off) and optional extra buttons, optimistic play/pause, backlight PWM with idle dimming,
// the v1.3 screensaver (a show from the phone after a minute without music),
// `[mem]` logging and the live Serial tuning (b / p / c / k / g / s / t / save / reset / mem /
// help, kept in NVS).
//
// ESP32 Arduino only (LEDC, Preferences). Used as:
//
//   NowPlayingUI<Gfx, Sprite> ui(display);
//   NowPlayingApp<NowPlayingUI<Gfx, Sprite>> app(ui, musicLink, appConfig);
//   setup(): app.loadSettings(); <init the panel>; app.begin();     loop(): app.loop();
#pragma once

#include <Arduino.h>
#include <MusicLink.h>
#include <NimBLEDevice.h>  // deinit before sleeping (enablePowerOff)
#include <Preferences.h>
#include <driver/gpio.h>
#include <esp_sleep.h>
#include <esp_system.h>  // esp_reset_reason (low-battery guard)
#include <math.h>
#include <string.h>

#include <functional>

#include "EyesScreen.h"
#include "NowPlayingUI.h"

namespace nptui {

// What can be changed over Serial (defaults come from the sketch's config.h).
struct Settings {
  uint8_t backlight;  // 0..255
  uint8_t panel;      // panel tuning preset (only displays that have presets)
  Tone tone;
  uint8_t rotation;   // 0-3 (v1.1, also settable from the phone)
  uint8_t mode;       // 0 now playing, 1 full-screen lyrics
  uint8_t flags;      // bit0 lyrics beside the cover in landscape, bit1 progress line
};

inline bool sameSettings(const Settings& a, const Settings& b) {
  return a.backlight == b.backlight && a.panel == b.panel && a.tone.contrast == b.tone.contrast &&
         a.tone.black == b.tone.black && a.tone.gamma == b.tone.gamma && a.tone.saturation == b.tone.saturation &&
         a.rotation == b.rotation && a.mode == b.mode && a.flags == b.flags;
}

// Settings <-> the phone's DisplaySettings (PROTOCOL.md §9.2).
inline uint16_t milli(float v) { return static_cast<uint16_t>(v * 1000.0f + 0.5f); }
inline MusicLinkDisplaySettings toDisplay(const Settings& s) {
  MusicLinkDisplaySettings d;
  d.brightness = s.backlight;
  d.contrast = milli(s.tone.contrast);
  d.blackLevel = milli(s.tone.black);
  d.gamma = milli(s.tone.gamma);
  d.saturation = milli(s.tone.saturation);
  d.rotation = s.rotation;
  d.mode = s.mode;
  d.flags = s.flags;
  d.clamp();
  return d;
}
inline Settings fromDisplay(const MusicLinkDisplaySettings& d, uint8_t panel) {
  Settings s;
  s.backlight = d.brightness;
  s.panel = panel;
  s.tone.contrast = d.contrast / 1000.0f;
  s.tone.black = d.blackLevel / 1000.0f;
  s.tone.gamma = d.gamma / 1000.0f;
  s.tone.saturation = d.saturation / 1000.0f;
  s.rotation = d.rotation;
  s.mode = d.mode;
  s.flags = d.flags;
  return s;
}

// MusicLink's lyrics as the UI's lyrics source.
class MusicLinkLyricsSource : public LyricsSource {
 public:
  explicit MusicLinkLyricsSource(MusicLink& link) : link_(link) {}
  MusicLinkLyricsInfo info() const override { return link_.lyricsInfo(); }
  int lineAt(uint32_t positionMs) const override { return link_.lyricsLineAt(positionMs); }
  bool line(int index, char* buf, size_t cap) const override { return link_.lyricsLine(index, buf, cap); }
  uint32_t startMs(int index) const override {
    char b[2];
    uint32_t st = 0xFFFFFFFFu;
    link_.lyricsLine(index, b, sizeof b, &st);
    return st;
  }
  void lendArtMemory(uint8_t* p, size_t n) override { link_.setLineArtMemory(p, n); }
  bool lineArt(uint32_t trackId, int index, uint32_t textCrc, int width, int height, MusicLinkLineArt& out,
               const uint8_t*& pixels) const override {
    if (index < 0 || index > 0xFFFF || width <= 0 || height <= 0) return false;
    return link_.lineArt(trackId, static_cast<uint16_t>(index), textCrc, static_cast<uint16_t>(width),
                         static_cast<uint16_t>(height), out, pixels);
  }
  uint32_t lineArtVersion() const override { return link_.lineArtVersion(); }

 private:
  MusicLink& link_;
};

struct AppConfig {
  Settings defaults;
  int backlightPin;        // -1 = none
  uint32_t backlightHz;    // LEDC PWM frequency
  uint8_t backlightDim;    // level after dimAfterS of waiting / not playing / paused
  uint32_t dimAfterS;      // 0 = never dim
  int bootPin, prevPin, playPin, nextPin;  // buttons to GND, -1 = none
  const char* deviceName;  // nullptr = "MusicLink-XXXX"
  uint32_t maxArtBytes;    // per artwork buffer (two buffers)
  uint16_t maxLyricsBytes; // lyrics text budget (0 = no lyrics)
  uint8_t panelPresets;    // number of 'p' presets (0 = command not available)
  const char* panelHelp;   // e.g. "0 library, 1 standard, 2 deep blacks"
  const char* prefsNamespace;
};

// BOOT button gestures: debounced short / long / double press, and optionally a hold.
class GestureButton {
 public:
  enum Gesture { NONE, SHORT_PRESS, DOUBLE_PRESS, LONG_PRESS, HOLD };
  explicit GestureButton(int pin) : pin_(pin) {}
  void begin() {
    if (pin_ >= 0) pinMode(pin_, INPUT_PULLUP);
  }
  // holdMs > 0: holding the button that long fires HOLD, and a long press then fires when the
  // button is let go (so it doesn't fire on the way to a hold). 0 (default): no HOLD, a long
  // press fires while the button is still down.
  void setHold(uint32_t holdMs) { holdMs_ = holdMs; }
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
        if (holdMs_ > 0 && now - downAt_ >= kLongPressMs) {
          clicks_ = 0;
          return LONG_PRESS;  // let go after a long press, before the hold time
        }
        ++clicks_;
        upAt_ = now;
        if (clicks_ >= 2) {
          clicks_ = 0;
          return DOUBLE_PRESS;
        }
      }
    }
    if (pressed_ && !longFired_) {
      const uint32_t held = now - downAt_;
      if (holdMs_ == 0 && held >= kLongPressMs) {
        longFired_ = true;
        clicks_ = 0;
        return LONG_PRESS;
      }
      if (holdMs_ > 0 && held >= holdMs_) {
        longFired_ = true;
        clicks_ = 0;
        return HOLD;
      }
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
  uint32_t holdMs_ = 0;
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
  // Re-initialises the panel with a tuning preset and rotation (Serial "p", "reset"); may be
  // empty. The UI redraws afterwards.
  using PanelHook = std::function<void(uint8_t preset, uint8_t rotation)>;

  NowPlayingApp(UI& ui, MusicLink& link, const nptui::AppConfig& cfg)
      : ui_(ui), link_(link), cfg_(cfg), settings_(cfg.defaults), lyricsSource_(link), boot_(cfg.bootPin),
        prev_(cfg.prevPin), play_(cfg.playPin), next_(cfg.nextPin), eyes_(ui.gfx()) {}

  void setPanelHook(PanelHook hook) { panelHook_ = std::move(hook); }
  const Settings& settings() const { return settings_; }

  // BOOT as an on/off button: holding it holdMs switches off (backlight off, sleepDisplay() puts
  // the panel to sleep, Bluetooth off, light sleep, which uses very little), pressing it again
  // switches on (a fresh start). A long press (next) then fires when the button is let go.
  // 0 = not used (the default). Light sleep, not deep sleep: the C3 can only wake from deep sleep
  // on GPIO 0-5, and BOOT is GPIO9.
  // Also a low-battery guard (for boards fed straight from a Li-ion, no booster): after a
  // brownout restart begin() shows "Battery low" and switches off instead of starting, so a nearly
  // empty battery doesn't make it restart over and over. Call before begin().
  // holdWhileOff (optional): runs if the press that wakes it is held for holdMs too (e.g. the
  // sketch asks for its update mode); the backlight comes on so whatever it drew shows. It still
  // restarts when BOOT is let go.
  void enablePowerOff(uint32_t holdMs, std::function<void()> sleepDisplay = nullptr,
                      std::function<void()> holdWhileOff = nullptr) {
    sleepDisplay_ = std::move(sleepDisplay);
    holdWhileOff_ = std::move(holdWhileOff);
    powerOffMs_ = cfg_.bootPin >= 0 ? holdMs : 0;
    boot_.setHold(powerOffMs_);
  }

  // v1.2: the exact program build, sent in INFO so the phone can tell what is installed
  // (e.g. "nowplaying-c3@1.2.0+3f2a1b0"). Call before begin().
  void setBuildId(const char* buildId) { buildId_ = buildId; }

  // v1.2: installs from the phone (PROTOCOL.md §10). handler(secret) runs (from loop()) when the
  // phone asks; it answers with MusicLink::replyUpdate() and, after Ready, restarts into the
  // updater. Call before begin().
  void enableUpdateRequests(std::function<void(const char* secret)> handler) { updateHandler_ = std::move(handler); }

  // v1.3: keep shows from the phone (PROTOCOL.md §11, in the "spiffs" partition) and play the
  // screensaver: once the music has been stopped (paused, nothing playing, no phone) for the
  // delay the phone set (60 s by default), full screen at normal brightness for up to 10 minutes,
  // then the usual dimming. Music, a button, the phone's settings or a new track end it.
  // Call before begin().
  void enableShows() { showsWanted_ = true; }

  // v1.4: the "Eyes" display mode (mode 2, from the app's Display tab or Serial "m 2"): two eyes
  // that live with the music: bobbing on the beat while it plays (the phone sends each song's
  // tempo), surprised by a new song, calm when it stops, bored after a minute, asleep after three.
  // Call before begin().
  void enableEyes() { eyesWanted_ = true; }

  // v1.9: the "Picture" display mode (mode 3, PROTOCOL.md §17): a picture or GIF from the phone,
  // full screen, kept in the show storage (so it needs enableShows() too). onlyAlbumAndPicture:
  // this display offers just Album (now playing) and Picture; Lyrics and Eyes are switched off.
  // Call before begin().
  void enablePictures(bool onlyAlbumAndPicture = false) {
    picturesWanted_ = true;
    twoModes_ = onlyAlbumAndPicture;
  }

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
    settings_.rotation &= 3;
    settings_.mode = settings_.mode > 3 ? 0 : settings_.mode;  // (2 = eyes, 3 = picture: checked in begin())
    settings_.flags &= 3;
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
    const uint16_t artSize = ui_.begin();  // the phone scales the cover to this
    settings_.mode = allowedMode(settings_.mode);
    ui_.setTone(settings_.tone, false);
    ui_.setView(settings_.rotation, uiMode(settings_.mode), settings_.flags);
    ui_.setLyricsSource(&lyricsSource_);
    if (powerOffMs_ > 0 && esp_reset_reason() == ESP_RST_BROWNOUT) {
      // Restarted because the supply sagged: a nearly empty battery (without a booster the
      // regulator drops out near empty). Say so and switch off; charge it, then press BOOT.
      Serial.println("power: brownout restart (battery low), switching off");
      writeBacklight(40);  // dim, so the message itself doesn't sag the battery again
      ui_.showError("Battery low", "Charge it, then press BOOT");
      delay(2500);
      powerOff();  // Bluetooth isn't started yet; returns only through a restart
    }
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
      wake(false);  // (the screen is redrawn right below)
      optimistic_ = false;
      if (connected) {
        ui_.showConnected();
      } else {
        ui_.showWaiting();
      }
      nptui::printMemory(connected ? "connected" : "disconnected");
    });
    link_.onTrackChanged([this](const MusicLinkTrack& t) {
      ui_.setTrack(t);
      wake();  // (after setTrack: ending a show redraws with the new track)
      nptui::printMemory("track");  // (should stay level song after song)
    });
    link_.onPlaybackChanged([this](const MusicLinkPlayback& p) {
      activity();
      optimistic_ = false;  // the phone has spoken
      ui_.setPlaying(shownAsPlaying(p));
    });
    link_.onArtwork([this](const MusicLinkArtwork& a) {
      activity();
      // a new cover repaints the whole screen (its colour is the background): drawn in the dark
      const bool dip = coverDipWanted(a);
      if (dip) fadeOutNow(kCoverOutMs);
      ui_.setArtwork(a);
      if (dip) {
        dip_ = Dip::Hold;  // tickDip brings the light back up
        dipAt_ = millis();
      }
      Serial.printf("[art] %u bytes %ux%u, drawn in %lu ms\n", static_cast<unsigned>(a.length), a.width, a.height,
                    static_cast<unsigned long>(ui_.lastJpegMs()));
      nptui::printMemory("art");
    });
    link_.onArtworkCleared([this](uint32_t trackId) { ui_.clearArtwork(trackId); });
    link_.onSessionCleared([this]() {
      activity();
      ui_.showIdle();
    });
    link_.onDisplaySettings([this](const MusicLinkDisplaySettings& wanted) {
      applySettings(nptui::fromDisplay(wanted, settings_.panel));
      wake();
      Serial.println("display settings from the phone");
      printSettings();
    });
    link_.onLyricsChanged([this](const MusicLinkLyricsInfo& li) {
      ui_.lyricsChanged();
      Serial.printf("[lyrics] %u/%u lines%s\n", li.lineCount, li.announced,
                    li.state == MusicLinkLyricsInfo::State::NoLyrics ? " (none for this track)" : "");
    });
    link_.onLyricsCleared([this]() { ui_.lyricsChanged(); });
    if (updateHandler_) {
      link_.onUpdateRequest([this](const char* secret) {
        wake(false);
        const bool hadEyes = eyes_.running();
        if (hadEyes) {  // the update screen must stay on (the eyes would draw over it)
          eyes_.stop();
          ui_.returnMemory();
        }
        updateHandler_(secret);
        if (hadEyes) syncEyes(true);  // still here: no update after all
      });
    }
    link_.onShowsChanged([this]() { showsChanged(); });

    MusicLinkConfig lc;
    lc.deviceName = cfg_.deviceName;
    lc.artFormat = MusicLinkArtFormat::JPEG;
    lc.artWidth = artSize;
    lc.artHeight = artSize;
    lc.maxArtBytes = cfg_.maxArtBytes;
    lc.jpegQuality = 0;  // phone picks the best quality that fits
    lc.hasDisplay = true;
    lc.hasControls = cfg_.bootPin >= 0 || cfg_.playPin >= 0;
    // Album + Picture only: no lyrics come (no lyrics screen), which keeps their RAM and their
    // Bluetooth traffic free.
    lc.maxLyricsBytes = twoModes_ ? 0 : cfg_.maxLyricsBytes;
    lc.displaySettings = true;
    lc.buildId = buildId_;
    lc.updateMode = static_cast<bool>(updateHandler_);
    lc.shows = showsWanted_;
    lc.eyes = eyesWanted_ && !twoModes_;
    lc.pictures = picturesWanted_ && showsWanted_;
    lc.twoModes = twoModes_;
    lc.colors = true;  // v1.5: cover colours (eyes, lyrics) and the feelings in the lyrics (eyes)
    lc.powerOff = powerOffMs_ > 0;  // v1.6: the phone can switch it off (the same as holding BOOT)
    // v1.6 drawn lyrics: the phone draws the lyric lines; they live in the paused-cover copy,
    // which the full-screen lyrics don't use.
    if (lc.maxLyricsBytes > 0) {
      lc.lineArtBytes = ui_.lineArtSlotBytes();
      lc.screenWidth = static_cast<uint16_t>(ui_.width0());
      lc.screenHeight = static_cast<uint16_t>(ui_.height0());
    }
    // v1.10 living covers: the phone may send which parts of the cover move and how; the screen
    // moves them from the paused-cover copy, so only when there is one.
    lc.coverMotion = true;  // 1.9.2: with or without the copy (else the parts get a block of their own)
    if (lc.pictures) {  // v1.9: the phone makes pictures at exactly this size
      lc.screenWidth = static_cast<uint16_t>(ui_.width0());
      lc.screenHeight = static_cast<uint16_t>(ui_.height0());
    }
    const bool ok = link_.begin(lc);
    bleStarted_ = true;  // (even if it failed half way: powerOff() then still shuts it down)
    if (!ok) Serial.println("MusicLink: BLE init failed");
    ui_.relendLineArt();  // (a lend before Bluetooth started went nowhere)
    link_.reportDisplay(nptui::toDisplay(settings_));  // DISPLAY_STATE after the phone's HELLO
    Serial.printf("[mem] lyrics store %lu bytes\n", static_cast<unsigned long>(link_.lyricsMemoryBytes()));
    refreshScreensaver();
    if (ssId_[0] != '\0') Serial.printf("[show] screensaver \"%s\" after %u s\n", ssId_, ssDelayS_);

    // Keep >= 40 KB free for BLE at run time; without the copy the animation decodes every frame.
    if (ESP.getFreeHeap() < 40u * 1024u && ui_.coverCopyOk()) {
      ui_.releaseCoverCopy();
      link_.dropLineArt();  // (the drawn lyrics lived in the copy)
      Serial.println("low RAM: released the cover copy (the pause animation decodes each frame instead)");
    }

    ui_.setDeviceName(link_.deviceName());
    ui_.showWaiting();
    activity();
    syncEyes(false);
    syncPicture(false);  // (a photo frame works before the phone connects too)
    Serial.printf("cover %ux%u, advertising as \"%s\"\n", artSize, artSize, link_.deviceName());
    Serial.printf("[mem] screen strips %lu bytes (one block), fonts %lu bytes\n",
                  static_cast<unsigned long>(ui_.arenaBytes()), static_cast<unsigned long>(ui_.fontBytes()));
    nptui::printMemory("ready");
    Serial.println("type \"help\" for live colour / brightness tuning");
    return ok;
  }

  void loop() {
    link_.loop();  // runs the callbacks
    pollSerial();

    switch (boot_.poll()) {
      case nptui::GestureButton::SHORT_PRESS: wake(); togglePlayPause(); break;
      case nptui::GestureButton::LONG_PRESS: wake(); link_.next(); break;
      case nptui::GestureButton::DOUBLE_PRESS: wake(); link_.previous(); break;
      case nptui::GestureButton::HOLD: powerOff(); break;  // returns only through a restart
      default: break;
    }
    // v1.6: "Turn off display" in the app: the same as holding BOOT (BOOT switches it back on)
    if (link_.takePowerOffRequest() && powerOffMs_ > 0) powerOff();
    if (play_.pressed()) {
      wake();
      togglePlayPause();
    }
    if (next_.pressed()) {
      wake();
      link_.next();
    }
    if (prev_.pressed()) {
      wake();
      link_.previous();
    }
    if (optimistic_ && millis() - optimisticSince_ >= kOptimisticTimeoutMs) {
      optimistic_ = false;  // no confirmation: show what the phone last reported
      ui_.setPlaying(shownAsPlaying(link_.playback()));
    }

    updateScreensaver();
    updatePicture();
    tickDip();
    updateBacklight();
    if (saveDue_ && millis() - changedAt_ >= kSaveDelayMs) {  // debounced: slider drags write once
      saveDue_ = false;
      saveSettings(false);
    }
    syncCoverColors();
    memoryTick();
    if (eyes_.running()) {
      eyesFrame();
      return;
    }
    motionTick();
    ui_.update(link_.positionMs(), link_.durationMs());
    if (!ui_.animating() && !ui_.motionOn()) delay(2);
  }

 private:
  static const uint32_t kOptimisticTimeoutMs = 1500;
  static const uint32_t kMemReportMs = 5000;
  static const uint32_t kMotionHeadroom = 48u * 1024u;  // free heap left for Bluetooth while parts move
  static const uint32_t kMotionMinBlock = 12u * 1024u;

  // v1.10 living covers: when the screen can move this cover and the phone has sent its moving
  // parts (or new ones), hand them over. The frame is fetched straight into the screen's copy.
  void motionTick() {
    const uint32_t ver = link_.coverMotionVersion();
    if (!ui_.wantsMotion(ver)) return;
    if (!ui_.hasCoverCopy()) {
      // No paused-cover copy (given back at start for RAM): borrow a block only while the parts
      // move, never below kMotionHeadroom free for Bluetooth. Too little: they just don't move.
      const uint32_t freeHeap = ESP.getFreeHeap();
      const uint32_t largest = ESP.getMaxAllocHeap();
      uint32_t n = ui_.pausedCopyBytes();
      if (freeHeap < kMotionHeadroom + kMotionMinBlock) n = 0;
      else if (n > freeHeap - kMotionHeadroom) n = freeHeap - kMotionHeadroom;
      if (n > largest) n = largest & ~3u;
      if (n < kMotionMinBlock || !ui_.giveMotionBlock(n)) {
        ui_.markMotionTried(ver);
        Serial.printf("[motion] not used: %lu bytes free, largest %lu (keeps %lu for Bluetooth)\n",
                      static_cast<unsigned long>(freeHeap), static_cast<unsigned long>(largest),
                      static_cast<unsigned long>(kMotionHeadroom));
        return;
      }
    }
    size_t cap = 0;
    uint8_t* inbox = ui_.motionInbox(cap);
    const size_t len = inbox != nullptr ? link_.coverMotion(inbox, cap) : 0;
    const bool on = ui_.startMotion(inbox, len, ver);
    const nptui::CoverMotion& m = ui_.motion();
    if (on) {
      Serial.printf("[motion] on: %d parts, %d patches, %lu pixels move (%lu redrawn a frame), %lu bytes\n",
                    m.regions(), m.patches(), static_cast<unsigned long>(m.movingPixels()),
                    static_cast<unsigned long>(m.boxPixels()), static_cast<unsigned long>(m.bytesUsed()));
    } else {
      Serial.printf("[motion] not used (%u bytes: another cover, or too big for the copy)\n",
                    static_cast<unsigned>(len));
    }
  }

  // v1.8 memory. If the full-screen lyrics found no memory for their strip (only possible when
  // the sprites have no shared block, and the heap is in pieces), try again; if that fails, give
  // up the paused-cover copy (and the phone's drawn lyrics, which live in it) and try once more,
  // instead of leaving "Not enough memory for lyrics" on screen. And every 5 s while connected:
  // the heap numbers to the phone (MEMORY, the app's Display tab).
  void memoryTick() {
    const uint32_t now = millis();
    if (ui_.lyricsStarved() && now - memRetryAt_ >= 1000) {
      memRetryAt_ = now;
      if (!ui_.retryLyricsStrip() && ui_.coverCopyOk()) {
        ui_.releaseCoverCopy();
        link_.dropLineArt();
        memRecovered_ = true;
        Serial.println("[mem] low: gave up the cover copy so the lyrics can draw");
        ui_.retryLyricsStrip();
      }
      nptui::printMemory("lyrics strip");
    }
    if (!link_.isConnected() || now - memReportAt_ < kMemReportMs) return;
    memReportAt_ = now;
    MusicLinkMemoryReport m;
    m.freeHeap = ESP.getFreeHeap();
    m.largestBlock = ESP.getMaxAllocHeap();
    m.lowestFree = ESP.getMinFreeHeap();
    m.flags = static_cast<uint8_t>((ui_.lyricsStripOk() ? musiclink::kMemLyricsStrip : 0) |
                                   (ui_.coverCopyOk() ? musiclink::kMemCoverCopy : 0) |
                                   (memRecovered_ ? musiclink::kMemRecovered : 0));
    link_.reportMemory(m);
  }
  static const uint8_t kLedcChannel = 1;  // core 2.x only (C3 has channels 0-5)
  static const uint32_t kSavedMagic = 0x4E505433;  // "NPT3" (v1.1 layout)
  static const uint32_t kSaveDelayMs = 2000;
  static const uint32_t kShowMaxMs = 10u * 60u * 1000u;  // the screensaver runs this long, then dimming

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
    // (buffering: a toggle may start playback rather than pause it, so wait for the phone)
    if (link_.togglePlayPause() && allowed && p.state != MusicLinkPlayState::Buffering) {
      ui_.setPlaying(!playing);  // optimistic; the phone confirms with PLAYBACK
      optimistic_ = true;
      optimisticSince_ = millis();
    }
  }

  // ---- on/off (enablePowerOff) ----
  void powerOff() {
    if (saveDue_) {  // a setting changed in the last moments: keep it (not after a brownout: none due)
      saveDue_ = false;
      saveSettings(false);
    }
    Serial.println("power: off (press BOOT to switch on)");
    writeBacklight(0);
    if (sleepDisplay_) sleepDisplay_();
    if (bleStarted_) NimBLEDevice::deinit(true);
    pinMode(cfg_.bootPin, INPUT_PULLUP);  // (the low-battery guard runs before the buttons' begin())
    waitBootReleased();  // a held button would wake it straight away
    Serial.flush();
    const gpio_num_t pin = static_cast<gpio_num_t>(cfg_.bootPin);
    gpio_wakeup_enable(pin, GPIO_INTR_LOW_LEVEL);
    esp_sleep_enable_gpio_wakeup();
    esp_light_sleep_start();
    // Woken by BOOT. Held as long again? Then the sketch's holdWhileOff runs (once).
    const uint32_t wokeAt = millis();
    bool held = false;
    while (digitalRead(cfg_.bootPin) == LOW) {
      if (!held && holdWhileOff_ && millis() - wokeAt >= powerOffMs_) {
        held = true;
        holdWhileOff_();
        writeBacklight(settings_.backlight);
      }
      delay(5);
    }
    // Wait until it is let go: it is a strapping pin, and held low through a restart it could
    // start the chip in download mode.
    waitBootReleased();
    esp_restart();
  }

  void waitBootReleased() {
    uint32_t upSince = millis();
    for (;;) {
      if (digitalRead(cfg_.bootPin) == LOW) upSince = millis();
      else if (millis() - upSince >= 50) return;
      delay(5);
    }
  }

  // ---- v1.3 screensaver ----
  // Something the user did (a button, the phone's settings, a new track, a connection): ends a
  // running show and starts the screensaver delay again.
  // redraw = false: the caller draws the whole screen itself right after.
  void wake(bool redraw = true) {
    activity();
    wakeAt_ = millis();
    ssDone_ = false;
    closeShow(redraw);
  }

  void refreshScreensaver() {
    char id[musiclink::kMaxShowIdBytes + 1];
    uint16_t delayS = 0;
    link_.screensaver(id, delayS);  // "" when there is none (or shows are off)
    memcpy(ssId_, id, sizeof ssId_);
    ssDelayS_ = delayS != 0 ? delayS : 60;
  }

  // Installed / deleted / another screensaver: a running show switches over in place.
  void showsChanged() {
    refreshScreensaver();
    Serial.printf("[show] screensaver \"%s\", %u s\n", ssId_, ssDelayS_);
    if (pictureUp_) {  // v1.9: another picture chosen (or this one deleted): fade through dark to it
      char id[musiclink::kMaxShowIdBytes + 1];
      link_.picture(id);
      if (strcmp(id, picId_) == 0) return;  // (another show came or went; a replaced one reopens after it)
      pictureSwap_ = true;
      if (!startDip(false)) {
        pictureSwap_ = false;
        syncPicture(true);
      }
      return;
    }
    if (!showOpen_) return;
    showOpen_ = false;
    link_.showClose();
    if (ssId_[0] == '\0' || !openShow()) ui_.endShow(true);
  }

  bool openShow() { return openShow(ssId_); }
  bool openShow(const char* id) {
    uint32_t size = 0;
    const uint8_t* d = link_.showOpen(id, size);
    musiclink::ShowHeader h;
    if (d == nullptr || !musiclink::parseShowHeader(d, size, h)) {
      link_.showClose();
      Serial.printf("[show] \"%s\" could not be opened\n", id);
      return false;
    }
    showData_ = d;
    showSize_ = size;
    showHdr_ = h;
    showStart_ = millis();
    showFrame_ = -1;
    showOpen_ = true;
    Serial.printf("[show] \"%s\": %ux%u, %u frames of %u ms\n", id, h.width, h.height, h.frameCount, h.frameMs);
    return true;
  }

  // Lets go of the show's flash (what it drew stays on the screen).
  void dropShow() {
    if (!showOpen_) return;
    showOpen_ = false;
    showData_ = nullptr;
    link_.showClose();
  }

  // Ends the screensaver (the picture mode's show isn't the screensaver's to end).
  void closeShow(bool redraw = true) {
    if (!showOpen_ || pictureUp_) return;
    dropShow();
    ui_.endShow(redraw);
  }

  // The current frame of the open show: one JPEG decode when it's time for the next frame.
  void drawShowFrame(uint32_t now) {
    uint32_t idx = (now - showStart_) / showHdr_.frameMs;
    if (idx >= showHdr_.frameCount) {
      idx = (showHdr_.flags & 1u) != 0 ? idx % showHdr_.frameCount : showHdr_.frameCount - 1u;
    }
    if (static_cast<int32_t>(idx) == showFrame_) return;
    showFrame_ = static_cast<int32_t>(idx);
    const uint8_t* jpeg = nullptr;
    uint32_t n = 0;
    if (musiclink::showFrame(showData_, showSize_, static_cast<uint16_t>(idx), jpeg, n)) {
      ui_.drawShowFrame(jpeg, n, (showHdr_.flags & musiclink::kShowFlagPixels) != 0);
    }
  }

  void updateScreensaver() {
    if (eyes_.running() || pictureUp_) return;  // the eyes have their own idle life; a picture stays
    const uint32_t now = millis();
    // stopped music: paused, connected with nothing playing, or no phone
    const bool quiet = (ui_.idle() || ui_.paused()) && !ui_.testPattern() && !link_.showReceiving();
    if (!quiet) {
      quiet_ = false;
      ssDone_ = false;
      closeShow();  // (a show arriving: its flash writes would stall every frame anyway)
      return;
    }
    if (!quiet_) {
      quiet_ = true;
      quietSince_ = now;
    }
    if (!showOpen_) {
      if (ssDone_ || ssId_[0] == '\0') return;
      const uint32_t from = static_cast<int32_t>(wakeAt_ - quietSince_) > 0 ? wakeAt_ : quietSince_;
      if (now - from < ssDelayS_ * 1000u) return;
      if (!openShow()) {
        ssDone_ = true;  // (don't retry every loop; the next wake or change tries again)
        return;
      }
      activity();  // full brightness while it plays
      ui_.beginShow();
    }
    if (now - showStart_ >= kShowMaxMs) {
      closeShow();
      ssDone_ = true;  // now the usual dimming
      return;
    }
    drawShowFrame(now);
  }

  // ---- v1.9 picture mode ----
  // Mode 3 puts the chosen picture (a show from the phone, made at the screen's size) on the
  // whole screen until another mode is picked; the music keeps playing underneath, and buttons
  // still work. A GIF plays its frames; a still picture is decoded once.
  bool pictureWanted() const { return picturesWanted_ && settings_.mode == 3 && !ui_.testPattern(); }

  // The modes this display offers (anything else shows Album).
  uint8_t allowedMode(uint8_t mode) const {
    if (mode == 3) return picturesWanted_ && showsWanted_ ? 3 : 0;
    if (twoModes_ && (mode == 1 || mode == 2)) return 0;
    if (mode == 2 && !eyesWanted_) return 0;
    return mode > 3 ? 0 : mode;
  }

  // Into / out of the picture, or the picture changed; restart = draw it again (turned, new picture).
  void syncPicture(bool restart) {
    const bool want = pictureWanted();
    if (!want) {
      if (!pictureUp_) return;
      pictureUp_ = false;
      dropShow();
      ui_.endShow(!(eyesWanted_ && settings_.mode == 2));  // (straight into the eyes: they take the screen)
      Serial.println("[picture] off");
      return;
    }
    if (pictureUp_ && !restart) return;
    pictureUp_ = false;
    dropShow();
    ui_.endShow(false);  // (beginShow() then starts from black at the screen's current size)
    ssDone_ = false;
    ui_.beginShow();
    pictureUp_ = true;
    pictureHeld_ = false;
    pictureNote_ = false;
    link_.picture(picId_);
    if (picId_[0] == '\0') {
      ui_.drawShowNote("No picture yet", "Add one in the Display tab");
      pictureNote_ = true;
      Serial.println("[picture] on, none chosen yet");
      return;
    }
    if (!openShow(picId_)) {
      ui_.drawShowNote("Picture didn't open", "Send it again from the app");
      pictureNote_ = true;
      return;
    }
    activity();
    Serial.printf("[picture] on: \"%s\"\n", picId_);
  }

  void updatePicture() {
    if (!pictureUp_ || pictureNote_) return;
    if (link_.showReceiving()) {
      // a picture arriving: its flash writes would stall every frame, so the last one stays put
      if (showOpen_) {
        dropShow();
        pictureHeld_ = true;
      }
      return;
    }
    if (pictureHeld_) {  // (the transfer failed: nothing changed, so carry on where it was)
      pictureHeld_ = false;
      if (!openShow(picId_)) {  // (it was deleted meanwhile)
        syncPicture(true);
        return;
      }
    }
    if (showOpen_) drawShowFrame(millis());
  }

  // ---- v1.4 eyes ----
  static uint8_t uiMode(uint8_t mode) { return mode >= 2 ? 0 : mode; }  // under the eyes / picture: now playing

  // Starts or stops the eyes to match the settings; restart = the screen turned (new size).
  void syncEyes(bool restart) {
    const bool want = eyesWanted_ && settings_.mode == 2 && !ui_.testPattern();
    if (want == eyes_.running() && !(want && restart)) return;
    if (eyes_.running()) {
      eyes_.stop();
      ui_.returnMemory();  // (after stop(): the decoder is rebuilt in that memory)
      if (!want) {
        ui_.endShow(true);
        Serial.println("[eyes] off");
        return;
      }
    }
    closeShow(false);  // (a screensaver show, if one was playing)
    ui_.beginShow();   // the UI keeps taking the music's state but draws nothing
    // The eyes live in the cover decoder's memory meanwhile (nothing is decoded while they're up),
    // so they cost no RAM: Bluetooth keeps its headroom. Only what doesn't fit comes from the heap.
    const auto lent = ui_.lendMemory();
    typename decltype(eyes_)::Block blocks[3];
    for (int i = 0; i < 3; ++i) blocks[i] = {lent.p[i], lent.n[i]};
    if (!eyes_.start(blocks, 3, static_cast<uint32_t>(ESP.getEfuseMac()) ^ micros())) {
      Serial.printf("[eyes] not enough memory (%u bytes needed, %u lent, largest free block %u): back to now playing\n",
                    static_cast<unsigned>(eyes_.bytes()), static_cast<unsigned>(lent.total()),
                    static_cast<unsigned>(ESP.getMaxAllocHeap()));
      ui_.returnMemory();
      settings_.mode = 0;
      ui_.endShow(true);
      settingsChanged();
      return;
    }
    Serial.printf("[eyes] on: %u bytes, %u of them new (%u lent by the cover decoder); free heap %u\n",
                  static_cast<unsigned>(eyes_.bytes()), static_cast<unsigned>(eyes_.heapBytes()),
                  static_cast<unsigned>(lent.total()), static_cast<unsigned>(ESP.getFreeHeap()));
    eyesLog_ = millis();
    eyesLyricLine_ = -2;
  }

  // One eyes frame (about 60 a second): the music decides the mood.
  void eyesFrame() {
    const uint32_t nowUs = micros();
    if (nowUs - eyesLastUs_ < kEyesFrameUs) {
      delay(1);
      return;
    }
    eyesLastUs_ = nowUs;
    eyes::MusicState m;
    m.hasTrack = link_.hasTrack();
    m.trackId = link_.track().id;
    m.playing = ui_.playing();  // (what the screen shows: includes the button's instant feedback)
    m.positionMs = link_.positionMs();
    m.bpmX100 = link_.tempoX100();
    // v1.5: the cover's colour (feelings keep their own: love pink, sad blue, angry red...)
    if (colors_.valid) {
      eyes_.face().setTint(eyes::RGB{colors_.main[0] / 255.0f, colors_.main[1] / 255.0f, colors_.main[2] / 255.0f},
                           eyes::RGB{colors_.second[0] / 255.0f, colors_.second[1] / 255.0f, colors_.second[2] / 255.0f},
                           eyes::Face::Tint::CalmOnly);
    } else {
      eyes_.face().setTint(eyes::RGB{}, eyes::Face::Tint::Off);
    }
    // v1.5: a lyric line with a feeling in it: shown while it's sung
    const int line = m.hasTrack ? lyricsSource_.lineAt(m.positionMs) : -1;
    if (line != eyesLyricLine_) {
      eyesLyricLine_ = line;
      const uint8_t mood = line >= 0 && m.playing ? link_.lyricMood(line) : 0;
      if (mood != 0) {
        uint32_t len = 2500;
        const uint32_t a = lyricsSource_.startMs(line), b = lyricsSource_.startMs(line + 1);
        if (a != 0xFFFFFFFFu && b != 0xFFFFFFFFu && b > a) len = b - a;
        len = len < 1200 ? 1200 : (len > 4000 ? 4000 : len);
        eyes_.director().cue(eyesMoodFor(mood), len / 1000.0f, millis() / 1000.0f);
        Serial.printf("[eyes] lyric line %d: %s for %.1f s\n", line, eyes::moodName(eyesMoodFor(mood)), len / 1000.0f);
      }
    }
    eyes_.director().update(eyes_.face(), m, millis() / 1000.0f);
    eyes_.frame(nowUs);
    if (millis() - eyesLog_ >= 10000) {  // every 10 s: how smooth it is
      const auto& s = eyes_.stats();
      const uint32_t sent = s.frames - s.skipped;
      const float secs = (millis() - eyesLog_) / 1000.0f;
      Serial.printf("[eyes] %s: %.0f frames/s, %lu of %lu unchanged; a sent frame: %.1f ms draw + %.1f ms send, "
                    "%lu px; worst %.1f ms; tempo %.1f BPM\n",
                    eyes::moodName(eyes_.face().mood()), s.frames / secs, static_cast<unsigned long>(s.skipped),
                    static_cast<unsigned long>(s.frames), sent ? s.drawUs / 1000.0f / sent : 0.0f,
                    sent ? s.sendUs / 1000.0f / sent : 0.0f, static_cast<unsigned long>(sent ? s.pixels / sent : 0),
                    s.worstUs / 1000.0f, m.bpmX100 / 100.0f);
      eyes_.resetStats();
      eyesLog_ = millis();
    }
  }

  // v1.5: the current cover's colours (from the phone) for the lyrics screen and the eyes;
  // checked a few times a second.
  void syncCoverColors() {
    if (millis() - colorsCheckedAt_ < 100) return;
    colorsCheckedAt_ = millis();
    const MusicLinkCoverColors c = link_.coverColors();
    if (c.valid == colors_.valid && memcmp(c.main, colors_.main, 3) == 0 && memcmp(c.second, colors_.second, 3) == 0) return;
    colors_ = c;
    ui_.setLyricColors(c.valid, c.main, c.second);
  }
  static eyes::Mood eyesMoodFor(uint8_t mood) {
    switch (static_cast<musiclink::LyricMood>(mood)) {
      case musiclink::LyricMood::Love: return eyes::Mood::Love;
      case musiclink::LyricMood::Sad: return eyes::Mood::Sad;
      case musiclink::LyricMood::Happy: return eyes::Mood::Happy;
      case musiclink::LyricMood::Party: return eyes::Mood::Laugh;
      case musiclink::LyricMood::Shine: return eyes::Mood::Sparkle;
      case musiclink::LyricMood::Angry: return eyes::Mood::Angry;
      case musiclink::LyricMood::Dizzy: return eyes::Mood::Dizzy;
      case musiclink::LyricMood::Sleepy: return eyes::Mood::Sleepy;
      default: return eyes::Mood::Neutral;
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

  // The level the backlight heads for now: the setting, or dimmed after a quiet while.
  int backlightTarget() {
    const bool quiet = ui_.idle() || ui_.paused();
    // a screensaver still to come (or playing) keeps the backlight up; it dims after it
    const bool screensaverDue = ssId_[0] != '\0' && !ssDone_;
    if (pictureUp_) return settings_.backlight;  // v1.9: a picture frame stays lit (Turn Off Display turns it off)
    bool dim = cfg_.dimAfterS > 0 && quiet && !ui_.testPattern() && !screensaverDue &&
               millis() - lastActivity_ >= cfg_.dimAfterS * 1000u;
    if (eyes_.running()) dim = cfg_.dimAfterS > 0 && eyes_.face().mood() == eyes::Mood::Sleepy;  // asleep: dim
    return dim ? cfg_.backlightDim : settings_.backlight;
  }

  void updateBacklight() {
    if (cfg_.backlightPin < 0 || dip_ != Dip::None) return;  // (a view change runs its own fade)
    const int target = backlightTarget();
    if (target == backlightNow_ || millis() - lastFadeStep_ < 10) return;
    lastFadeStep_ = millis();
    const int diff = target - backlightNow_;
    int step = diff / 6;
    if (step == 0) step = diff > 0 ? 1 : -1;
    writeBacklight(backlightNow_ + step);
  }

  // ---- v1.6.5 view changes: Album / Lyrics / Eyes (and turning the screen) dip the backlight
  // to dark, draw the new view while it's dark, and bring the light back up. The strip-by-strip
  // redraw and the eyes' first frames are never seen, so a change reads as one soft cut instead
  // of a wipe. The fade is shaped for the eye (perceived lightness, then gamma 2.2 to PWM):
  // out eases in (gentle start, quick finish), in eases out (quick start, soft landing).
  // Without a backlight pin the new view is drawn at once, as before.
  enum class Dip : uint8_t { None, Out, Hold, In };
  static constexpr uint32_t kDipOutMs = 120;  // to dark
  static constexpr uint32_t kDipHoldMs = 20;  // dark, after the new view is drawn (an eyes frame lands)
  static constexpr uint32_t kDipInMs = 240;   // back up

  static int dipLevel(int peak, float lightness) {
    if (lightness <= 0.0f || peak <= 0) return 0;
    if (lightness >= 1.0f) return peak;
    const int v = static_cast<int>(peak * powf(lightness, 2.2f) + 0.5f);
    return v < 0 ? 0 : (v > peak ? peak : v);
  }

  // Does this change show? (Album <-> Eyes on a display without the eyes, say, doesn't.)
  bool viewShows(const Settings& a, const Settings& b) const {
    const bool eyesA = eyesWanted_ && a.mode == 2, eyesB = eyesWanted_ && b.mode == 2;
    const bool picA = picturesWanted_ && a.mode == 3, picB = picturesWanted_ && b.mode == 3;
    return a.rotation != b.rotation || a.flags != b.flags || uiMode(a.mode) != uiMode(b.mode) || eyesA != eyesB ||
           picA != picB;
  }

  // Starts (or keeps running) a dip for a view change; false = draw it now instead.
  bool startDip(bool turned) {
    if (cfg_.backlightPin < 0 || ui_.testPattern()) return false;
    dipTurned_ = dipTurned_ || turned;
    if (dip_ == Dip::Out) return true;  // already going dark: the newest view is drawn then
    if (dip_ == Dip::Hold || backlightNow_ <= 0) {  // dark now (or just switched on): draw, then come up
      applyDipView();
      return true;
    }
    dip_ = Dip::Out;  // (also from half way up: it turns round from where it is)
    dipFrom_ = backlightNow_;
    dipAt_ = millis();
    return true;
  }

  // A new cover on the now playing screen (not under the lyrics or the eyes, which don't redraw
  // for it): the same dip, so the repaint isn't seen as a wipe.
  static constexpr uint32_t kCoverOutMs = 100;
  bool coverDipWanted(const MusicLinkArtwork& a) {
    return cfg_.backlightPin >= 0 && dip_ == Dip::None && backlightNow_ > 0 && !eyes_.running() &&
           ui_.mode() == 0 && !ui_.showing() && !ui_.testPattern() && !ui_.idle() && a.valid() &&
           link_.hasTrack() && a.trackId == link_.track().id;
  }

  // Fades to dark now (blocking for ms; Bluetooth runs in its own task meanwhile).
  void fadeOutNow(uint32_t ms) {
    const int from = backlightNow_;
    const uint32_t start = millis();
    for (uint32_t t = 0; t < ms; t = millis() - start) {
      const float u = static_cast<float>(t) / ms;
      writeBacklight(dipLevel(from, 1.0f - u * u));
      delay(4);
    }
    writeBacklight(0);
  }

  void applyDipView() {
    writeBacklight(0);
    ui_.setView(settings_.rotation, uiMode(settings_.mode), settings_.flags);
    syncPicture(dipTurned_ || pictureSwap_);  // (first: out of the picture before into the eyes)
    pictureSwap_ = false;
    syncEyes(dipTurned_);
    dipTurned_ = false;
    dip_ = Dip::Hold;
    dipAt_ = millis();
  }

  void tickDip() {
    if (dip_ == Dip::None) return;
    const uint32_t t = millis() - dipAt_;
    switch (dip_) {
      case Dip::Out: {
        const float u = t >= kDipOutMs ? 1.0f : static_cast<float>(t) / kDipOutMs;
        if (u < 1.0f) {
          writeBacklight(dipLevel(dipFrom_, 1.0f - u * u));
          return;
        }
        applyDipView();
        return;
      }
      case Dip::Hold:
        if (t >= kDipHoldMs) {
          dip_ = Dip::In;
          dipAt_ = millis();
        }
        return;
      case Dip::In: {
        const float u = t >= kDipInMs ? 1.0f : static_cast<float>(t) / kDipInMs;
        const float v = 1.0f - u;
        writeBacklight(dipLevel(backlightTarget(), 1.0f - v * v * v));
        if (u >= 1.0f) dip_ = Dip::None;
        return;
      }
      default: return;
    }
  }

  // ---- Serial tuning ----
  bool saveSettings(bool clear) {
    Preferences prefs;
    if (!prefs.begin(cfg_.prefsNamespace, false)) {
      Serial.println("save failed (NVS)");
      return false;
    }
    bool ok = true;
    if (clear) {
      ok = prefs.clear();
    } else {
      Saved s;
      memset(&s, 0, sizeof s);
      s.magic = kSavedMagic;
      s.saved = settings_;
      s.defaultsAtSave = cfg_.defaults;
      ok = prefs.putBytes("s", &s, sizeof s) == sizeof s;
    }
    prefs.end();
    if (!ok) Serial.println("save failed (NVS write)");
    return ok;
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

  void printView() const {
    Serial.printf("view: rotation %u, mode %s, lyrics in landscape %s, progress %s\n", settings_.rotation,
                  settings_.mode == 1 ? "lyrics" : settings_.mode == 2 ? "eyes" : settings_.mode == 3 ? "picture" : "now playing", (settings_.flags & 1) ? "on" : "off",
                  (settings_.flags & 2) ? "on" : "off");
  }

  void printSettings() const {
    char buf[64];
    caption(buf, sizeof buf);
    Serial.printf("now: %s\n", buf);
    printView();
  }

  void printHelp() const {
    Serial.println("commands:");
    Serial.println("  b <0-255>   brightness           r <0-3>  rotation (0 portrait, 1 landscape, 2/3 flipped)");
    Serial.println("  m <0|1|2>   mode (0 now playing, 1 lyrics, 2 eyes)   f <0-3>  flags (1 lyrics in landscape, 2 progress)");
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
    if (panelHook_) panelHook_(settings_.panel, settings_.rotation);
  }

  // Applies new settings (from the phone or Serial), reports them, saves them a bit later.
  void applySettings(const Settings& next) {
    const Settings prev = settings_;
    settings_ = next;
    // A new brightness glides there (updateBacklight, ~150 ms) so the phone's slider steps don't
    // show; a dip comes up to it by itself. Only a dark or unset backlight jumps straight to it.
    if (next.backlight != prev.backlight && dip_ == Dip::None && backlightNow_ <= 0) writeBacklight(next.backlight);
    const bool toneChanged = next.tone.contrast != prev.tone.contrast || next.tone.black != prev.tone.black ||
                             next.tone.gamma != prev.tone.gamma || next.tone.saturation != prev.tone.saturation;
    const bool viewChanged = next.rotation != prev.rotation || next.mode != prev.mode || next.flags != prev.flags;
    const bool test = ui_.testPattern();
    // a change that shows dips to dark and is drawn there (tickDip); otherwise it's drawn now
    const bool goingDark = dip_ == Dip::Out || dip_ == Dip::Hold;  // (then the newest view is the one drawn)
    const bool dipping = viewChanged && (viewShows(prev, next) || goingDark) && startDip(next.rotation != prev.rotation);
    if (toneChanged) ui_.setTone(next.tone, !viewChanged && !test);
    if (viewChanged && !dipping) ui_.setView(next.rotation, uiMode(next.mode), next.flags);  // redraws (unless the eyes are up)
    if (test && (toneChanged || next.backlight != prev.backlight)) {
      char buf[64];
      caption(buf, sizeof buf);
      ui_.showTestPattern(true, buf);
    }
    if (viewChanged && !dipping) syncPicture(next.rotation != prev.rotation);  // into / out of the picture
    if (viewChanged && !dipping) syncEyes(next.rotation != prev.rotation);  // into / out of the eyes, or turned
    settingsChanged();
  }

  void settingsChanged() {
    link_.reportDisplay(nptui::toDisplay(settings_));
    saveDue_ = true;
    changedAt_ = millis();
  }

  void handleCommand(char* line) {
    while (*line == ' ') ++line;
    char* arg = line;
    while (*arg && *arg != ' ') ++arg;
    if (*arg) *arg++ = '\0';
    const bool hasArg = *arg != '\0';
    const float v = hasArg ? static_cast<float>(atof(arg)) : 0.0f;
    wake();

    Settings next = settings_;
    if (strcmp(line, "b") == 0 && hasArg) {
      next.backlight = static_cast<uint8_t>(clampf(v, 0, 255));
      if (cfg_.backlightPin < 0) Serial.println("(no backlight pin in config.h)");
      applySettings(next);
    } else if (strcmp(line, "r") == 0 && hasArg) {
      next.rotation = static_cast<uint8_t>(clampf(v, 0, 3));
      applySettings(next);
    } else if (strcmp(line, "m") == 0 && hasArg) {
      next.mode = allowedMode(static_cast<uint8_t>(clampf(v, 0, 3)));
      applySettings(next);
    } else if (strcmp(line, "f") == 0 && hasArg) {
      next.flags = static_cast<uint8_t>(clampf(v, 0, 3));
      applySettings(next);
    } else if (strcmp(line, "p") == 0 && hasArg && cfg_.panelPresets > 0) {
      settings_.panel = static_cast<uint8_t>(clampf(v, 0, cfg_.panelPresets - 1));
      reinitPanel();
      if (ui_.testPattern()) {
        applyTone();
      } else {
        ui_.redraw();
      }
      settingsChanged();
    } else if (strcmp(line, "c") == 0 && hasArg) {
      next.tone.contrast = clampf(v, 0.5f, 2.0f);
      applySettings(next);
    } else if (strcmp(line, "k") == 0 && hasArg) {
      next.tone.black = clampf(v, 0.0f, 0.3f);
      applySettings(next);
    } else if (strcmp(line, "g") == 0 && hasArg) {
      next.tone.gamma = clampf(v, 0.5f, 2.0f);
      applySettings(next);
    } else if (strcmp(line, "s") == 0 && hasArg) {
      next.tone.saturation = clampf(v, 0.0f, 2.0f);
      applySettings(next);
    } else if (strcmp(line, "t") == 0) {
      char buf[64];
      caption(buf, sizeof buf);
      ui_.showTestPattern(!ui_.testPattern(), buf);
      syncPicture(false);
      syncEyes(false);  // the pattern takes the screen from the eyes (and gives it back)
    } else if (strcmp(line, "save") == 0) {
      if (!saveSettings(false)) return;  // (it said why; the settings stay unsaved)
      saveDue_ = false;
      Serial.println("saved. To make these the defaults, put this in config.h:");
      Serial.printf("#define BACKLIGHT_LEVEL %u\n", settings_.backlight);
      if (cfg_.panelPresets > 0) Serial.printf("#define PANEL_TUNING %u\n", settings_.panel);
      Serial.printf("#define CONTRAST %.2f\n#define BLACK_LEVEL %.2f\n#define GAMMA %.2f\n#define SATURATION %.2f\n",
                    settings_.tone.contrast, settings_.tone.black, settings_.tone.gamma, settings_.tone.saturation);
      Serial.printf("#define DISPLAY_ROTATION %u\n#define DISPLAY_MODE %u\n#define LANDSCAPE_LYRICS %u\n"
                    "#define SHOW_PROGRESS %u\n",
                    settings_.rotation, settings_.mode, settings_.flags & 1u, (settings_.flags >> 1) & 1u);
      return;
    } else if (strcmp(line, "reset") == 0) {
      saveSettings(true);
      settings_.panel = cfg_.defaults.panel;
      reinitPanel();
      applySettings(cfg_.defaults);
      saveDue_ = false;  // nothing saved: config.h is the default again
      if (!ui_.testPattern()) ui_.redraw();
      Serial.println("back to config.h (saved values cleared)");
    } else if (strcmp(line, "mem") == 0) {
      nptui::printMemory("now");
      Serial.printf("[mem] screen strips %lu bytes (one block), fonts %lu bytes, lyrics store %lu bytes%s\n",
                    static_cast<unsigned long>(ui_.arenaBytes()), static_cast<unsigned long>(ui_.fontBytes()),
                    static_cast<unsigned long>(link_.lyricsMemoryBytes()),
                    memRecovered_ ? ", cover copy given up for the lyrics" : "");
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
  nptui::MusicLinkLyricsSource lyricsSource_;
  PanelHook panelHook_;
  std::function<void()> sleepDisplay_;
  std::function<void()> holdWhileOff_;
  std::function<void(const char*)> updateHandler_;
  const char* buildId_ = nullptr;
  uint32_t powerOffMs_ = 0;  // enablePowerOff(): BOOT hold time, 0 = off
  bool bleStarted_ = false;
  uint32_t memRetryAt_ = 0, memReportAt_ = 0;
  bool memRecovered_ = false;  // the cover copy was given up for the lyrics strip
  bool saveDue_ = false;
  uint32_t changedAt_ = 0;
  nptui::GestureButton boot_;
  nptui::Button prev_, play_, next_;
  bool optimistic_ = false;
  uint32_t optimisticSince_ = 0;
  uint32_t lastActivity_ = 0;
  int backlightNow_ = -1;
  uint32_t lastFadeStep_ = 0;
  Dip dip_ = Dip::None;
  uint32_t dipAt_ = 0;
  int dipFrom_ = 0;
  bool dipTurned_ = false;  // the pending view also turned the screen (the eyes restart at the new size)
  char lineBuf_[48] = {};
  size_t lineLen_ = 0;
  // v1.3 screensaver
  bool showsWanted_ = false;
  // v1.9 picture mode
  bool picturesWanted_ = false, twoModes_ = false;
  bool pictureUp_ = false;    // the picture has the screen
  bool pictureHeld_ = false;  // its flash let go while a show arrives (the last frame stays)
  bool pictureNote_ = false;  // no picture (or it didn't open): a note instead
  bool pictureSwap_ = false;  // another picture: the dip in progress draws it when dark
  char picId_[musiclink::kMaxShowIdBytes + 1] = {};
  // v1.4 eyes
  static constexpr uint32_t kEyesFrameUs = 16000;  // at most ~60 frames a second
  bool eyesWanted_ = false;
  eyes::EyesScreen<typename UI::GfxType> eyes_;
  uint32_t eyesLastUs_ = 0, eyesLog_ = 0;
  int eyesLyricLine_ = -2;  // the lyric line the eyes last looked at (a new one may carry a feeling)
  // v1.5 cover colours
  MusicLinkCoverColors colors_;
  uint32_t colorsCheckedAt_ = 0;
  char ssId_[musiclink::kMaxShowIdBytes + 1] = {};  // "" = none
  uint16_t ssDelayS_ = 60;
  bool ssDone_ = false;     // it ran its 10 minutes (or failed) in this quiet stretch
  bool quiet_ = false;
  uint32_t quietSince_ = 0, wakeAt_ = 0;
  bool showOpen_ = false;
  const uint8_t* showData_ = nullptr;
  uint32_t showSize_ = 0;
  musiclink::ShowHeader showHdr_;
  uint32_t showStart_ = 0;
  int32_t showFrame_ = -1;
};
