/*
  MusicLink — NowPlayingDisplay

  An Apple-Music-style "now playing" screen on an SPI TFT: album art, title, artist,
  progress bar with elapsed / remaining time, play state. The background is tinted
  with the artwork's dominant colour.

  Needs the LovyanGFX library (Library Manager: "LovyanGFX" by lovyan03).

  1. Open display_config.h and pick your display (one line) and check the wiring.
  2. Flash. The screen shows "Waiting for phone…".
  3. Open the Music Link app on your Android phone and pick this device.

  Buttons (optional, see display_config.h): play/pause = BOOT button by default.
*/
#include <MusicLink.h>

#include "NowPlayingUI.h"
#include "display_config.h"

LGFX lcd;
NowPlayingUI ui(lcd, PANEL_ROUND != 0);
MusicLink musicLink;  // (not "link": that name is taken by POSIX link())

// Debounced push button between a GPIO and GND. pin < 0 = disabled.
class Button {
 public:
  explicit Button(int pin) : pin_(pin) {}
  void begin() {
    if (pin_ >= 0) pinMode(pin_, INPUT_PULLUP);
  }
  // true once per press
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

Button playButton(BUTTON_PLAY_PIN);
Button nextButton(BUTTON_NEXT_PIN);
Button prevButton(BUTTON_PREV_PIN);

void setup() {
  Serial.begin(115200);
#ifdef TDS3_POWER_ON_PIN
  pinMode(TDS3_POWER_ON_PIN, OUTPUT);  // T-Display-S3: LCD power when on battery
  digitalWrite(TDS3_POWER_ON_PIN, HIGH);
#endif
  lcd.init();
  lcd.setRotation(PANEL_ROTATION);
  lcd.setBrightness(255);
  lcd.fillScreen(lcd.color565(0, 0, 0));

  // The layout decides the artwork size; the phone scales the cover to exactly that.
  const uint16_t artSize = ui.begin();

  playButton.begin();
  nextButton.begin();
  prevButton.begin();

  musicLink.onConnectionChanged([](bool connected) {
    if (connected) {
      ui.showConnected();
    } else {
      ui.showWaiting();
    }
  });
  musicLink.onTrackChanged([](const MusicLinkTrack& t) { ui.setTrack(t); });
  musicLink.onPlaybackChanged([](const MusicLinkPlayback& p) {
    ui.setPlaying(p.state == MusicLinkPlayState::Playing || p.state == MusicLinkPlayState::Buffering);
  });
  musicLink.onArtwork([](const MusicLinkArtwork& a) { ui.setArtwork(a); });
  musicLink.onArtworkCleared([](uint32_t trackId) { ui.clearArtwork(trackId); });
  musicLink.onSessionCleared([]() { ui.showIdle(); });

  MusicLinkConfig cfg;  // name: "MusicLink-XXXX"
  cfg.artFormat = MusicLinkArtFormat::JPEG;
  cfg.artWidth = artSize;
  cfg.artHeight = artSize;
  cfg.maxArtBytes = psramFound() ? 64 * 1024 : 32 * 1024;
  cfg.jpegQuality = 0;  // phone picks the best quality that fits
  cfg.hasDisplay = true;
  cfg.hasControls = BUTTON_PLAY_PIN >= 0 || BUTTON_NEXT_PIN >= 0 || BUTTON_PREV_PIN >= 0;
  if (!musicLink.begin(cfg)) Serial.println("MusicLink: BLE init failed");

  ui.setDeviceName(musicLink.deviceName());
  ui.showWaiting();
  Serial.printf("NowPlayingDisplay: %dx%d, art %ux%u, advertising as \"%s\"\n", (int)lcd.width(), (int)lcd.height(), artSize,
                artSize, musicLink.deviceName());
}

void loop() {
  musicLink.loop();  // runs the callbacks above

  if (playButton.pressed() && musicLink.togglePlayPause()) {
    ui.setPlaying(!ui.playing());  // optimistic; the phone confirms with PLAYBACK
  }
  if (nextButton.pressed()) musicLink.next();
  if (prevButton.pressed()) musicLink.previous();

  ui.update(musicLink.positionMs(), musicLink.durationMs());
  delay(2);
}
