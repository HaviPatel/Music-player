/*
  MusicLink — SerialMonitor

  No extra hardware needed: prints what your phone is playing to the Serial Monitor
  (115200 baud) and lets you control playback.

  1. Flash this sketch, open the Serial Monitor at 115200 baud.
  2. Open the Music Link app on your Android phone, tap the device ("MusicLink-XXXX").
  3. Play something in Apple Music.

  BOOT button (GPIO0 on ESP32 / ESP32-S3, GPIO9 on ESP32-C3 / C6):
    short press  -> play / pause
    long press   -> next track
    double press -> previous track

  Serial commands (type and press Enter):
    p        play / pause            n   next          b   previous
    s<ms>    seek, e.g. s90000       i   status        r   request full resync
    d        disconnect              h   help
*/
#include <MusicLink.h>

#ifndef BOOT_BUTTON_PIN  // the on-board BOOT button (a strapping pin, safe to read after boot)
#if defined(CONFIG_IDF_TARGET_ESP32C3) || defined(CONFIG_IDF_TARGET_ESP32C6) || defined(CONFIG_IDF_TARGET_ESP32H2)
#define BOOT_BUTTON_PIN 9
#elif defined(CONFIG_IDF_TARGET_ESP32) || defined(CONFIG_IDF_TARGET_ESP32S3)
#define BOOT_BUTTON_PIN 0
#else
#error "Unknown chip: #define BOOT_BUTTON_PIN to your board's BOOT button GPIO above this line"
#endif
#endif

MusicLink musicLink;  // (not "link": that name is taken by POSIX link() in <unistd.h>)

// ---------------------------------------------------------------------------
// Button gestures: debounced short / long / double press.
// ---------------------------------------------------------------------------
class GestureButton {
 public:
  enum Gesture { NONE, SHORT_PRESS, DOUBLE_PRESS, LONG_PRESS };

  explicit GestureButton(int pin) : pin_(pin) {}
  void begin() { pinMode(pin_, INPUT_PULLUP); }

  Gesture poll() {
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

GestureButton bootButton(BOOT_BUTTON_PIN);

// ---------------------------------------------------------------------------
// Helpers
// ---------------------------------------------------------------------------
static String formatTime(uint32_t ms) {
  const uint32_t s = ms / 1000;
  char buf[16];
  if (s >= 3600) {
    snprintf(buf, sizeof buf, "%lu:%02lu:%02lu", (unsigned long)(s / 3600), (unsigned long)(s / 60 % 60),
             (unsigned long)(s % 60));
  } else {
    snprintf(buf, sizeof buf, "%lu:%02lu", (unsigned long)(s / 60), (unsigned long)(s % 60));
  }
  return String(buf);
}

static const char* stateName(MusicLinkPlayState s) {
  switch (s) {
    case MusicLinkPlayState::Playing: return "playing";
    case MusicLinkPlayState::Paused: return "paused";
    case MusicLinkPlayState::Buffering: return "buffering";
    default: return "stopped";
  }
}

static void printStatus() {
  Serial.printf("Device \"%s\", %s, MTU %u\n", musicLink.deviceName(), musicLink.isConnected() ? "connected" : "advertising",
                musicLink.mtu());
  if (musicLink.hasTrack()) {
    const MusicLinkTrack& t = musicLink.track();
    Serial.printf("  %s - %s [%s]\n", t.title, t.artist, t.album);
    Serial.printf("  %s %s / %s\n", stateName(musicLink.playState()), formatTime(musicLink.positionMs()).c_str(),
                  formatTime(musicLink.durationMs()).c_str());
  } else {
    Serial.println("  nothing playing");
  }
  const MusicLinkArtwork& a = musicLink.artwork();
  if (a.valid()) Serial.printf("  artwork: %u bytes %ux%u\n", (unsigned)a.length, a.width, a.height);
  const MusicLinkStats s = musicLink.stats();
  Serial.printf("  stats: %lu packets, %lu frames, %lu seq gaps, %lu art ok, %lu art failed, %lu commands\n",
                (unsigned long)s.packetsReceived, (unsigned long)s.framesReceived, (unsigned long)s.sequenceGaps,
                (unsigned long)s.artworkReceived, (unsigned long)s.artworkFailed, (unsigned long)s.commandsSent);
  Serial.printf("  free heap %lu bytes, art buffers %u x %lu bytes (%s)\n", (unsigned long)ESP.getFreeHeap(),
                musicLink.artBufferCount(), (unsigned long)musicLink.artBufferSize(), musicLink.artInPsram() ? "PSRAM" : "internal");
}

static void printHelp() {
  Serial.println("Commands: p=play/pause  n=next  b=previous  s<ms>=seek  i=status  r=resync  d=disconnect  h=help");
  Serial.printf("BOOT button (GPIO%d): short=play/pause, long=next, double=previous\n", BOOT_BUTTON_PIN);
}

static void report(const char* what, bool ok) {
  Serial.printf("-> %s%s\n", what, ok ? "" : " (not connected)");
}

static void handleSerial() {
  static char line[24];
  static size_t len = 0;
  while (Serial.available() > 0) {
    const char c = static_cast<char>(Serial.read());
    if (c != '\n' && c != '\r') {
      if (len < sizeof(line) - 1) line[len++] = c;
      continue;
    }
    line[len] = '\0';
    len = 0;
    switch (line[0]) {
      case 'p': report("play/pause", musicLink.togglePlayPause()); break;
      case 'n': report("next", musicLink.next()); break;
      case 'b': report("previous", musicLink.previous()); break;
      case 's': {
        const long ms = atol(line + 1);
        if (ms < 0) {
          Serial.println("usage: s<milliseconds>, e.g. s90000");
          break;
        }
        Serial.printf("-> seek to %s", formatTime(static_cast<uint32_t>(ms)).c_str());
        Serial.println(musicLink.seekTo(static_cast<uint32_t>(ms)) ? "" : " (not connected)");
        break;
      }
      case 'i': printStatus(); break;
      case 'r': report("sync request", musicLink.requestSync()); break;
      case 'd': musicLink.disconnect(); Serial.println("-> disconnect"); break;
      case 'h': case '?': printHelp(); break;
      case '\0': break;
      default: Serial.printf("unknown command '%s' (h = help)\n", line); break;
    }
  }
}

// ---------------------------------------------------------------------------
void setup() {
  Serial.begin(115200);
  delay(500);
  Serial.println("\n=== MusicLink SerialMonitor ===");
  bootButton.begin();

  musicLink.onConnectionChanged([](bool connected) {
    Serial.println(connected ? "[link] phone connected" : "[link] phone disconnected, advertising again");
  });

  musicLink.onTrackChanged([](const MusicLinkTrack& t) {
    Serial.printf("[track] %s\n        by %s\n        on %s\n", t.title, t.artist, t.album);
    Serial.printf("        length %s, source \"%s\", id %08lx\n", t.durationMs ? formatTime(t.durationMs).c_str() : "?",
                  t.source, (unsigned long)t.id);
  });

  musicLink.onPlaybackChanged([](const MusicLinkPlayback& p) {
    Serial.printf("[playback] %s at %s (rate %.2fx) actions:%s%s%s%s%s\n", stateName(p.state),
                  formatTime(p.positionMs).c_str(), p.rate / 1000.0, p.can(musiclink::kActionPlay) ? " play" : "",
                  p.can(musiclink::kActionPause) ? " pause" : "", p.can(musiclink::kActionNext) ? " next" : "",
                  p.can(musiclink::kActionPrevious) ? " prev" : "", p.can(musiclink::kActionSeek) ? " seek" : "");
  });

  musicLink.onArtwork([](const MusicLinkArtwork& a) {
    // The library already verified size + CRC-32 before calling us; double-check here
    // to demonstrate the data is intact.
    const bool crcOk = musiclink::crc32(a.data, a.length) == a.crc32;
    const bool isJpeg = a.length > 3 && a.data[0] == 0xFF && a.data[1] == 0xD8;
    const bool forCurrent = musicLink.hasTrack() && musicLink.track().id == a.trackId;
    Serial.printf("[artwork] %u bytes, %ux%u %s, CRC %s%s%s\n", (unsigned)a.length, a.width, a.height,
                  a.format == MusicLinkArtFormat::JPEG ? "JPEG" : "RGB565", crcOk ? "OK" : "BAD",
                  a.format == MusicLinkArtFormat::JPEG ? (isJpeg ? ", JPEG header OK" : ", NOT a JPEG?") : "",
                  forCurrent ? "" : " (for another track)");
  });

  musicLink.onArtworkCleared([](uint32_t) { Serial.println("[artwork] none for this track (placeholder)"); });
  musicLink.onSessionCleared([]() { Serial.println("[session] nothing playing on the phone"); });
  // v1.1 lyrics: how many lines arrived (the current line is printed from loop()).
  musicLink.onLyricsChanged([](const MusicLinkLyricsInfo& l) {
    if (l.state == MusicLinkLyricsInfo::State::NoLyrics) {
      Serial.println("[lyrics] none for this track");
    } else {
      Serial.printf("[lyrics] %u/%u lines, %s\n", l.lineCount, l.announced, l.synced ? "synced" : "unsynced");
    }
  });
  musicLink.onLyricsCleared([]() { Serial.println("[lyrics] cleared"); });

  MusicLinkConfig cfg;  // deviceName left empty -> "MusicLink-XXXX"
  cfg.artFormat = MusicLinkArtFormat::JPEG;
  cfg.artWidth = 120;  // small art: we only report it
  cfg.artHeight = 120;
  cfg.maxArtBytes = 16 * 1024;
  cfg.jpegQuality = 0;  // let the phone pick
  cfg.hasDisplay = false;
  cfg.hasControls = true;
  cfg.debug = false;  // true = library protocol log
  if (!musicLink.begin(cfg)) Serial.println("BLE init FAILED");

  Serial.printf("Advertising as \"%s\". Open the Music Link app and pick this device.\n", musicLink.deviceName());
  printHelp();
}

// v1.1: print each synced lyrics line as it comes up.
static void printLyricsLine() {
  static int shown = -2;
  static uint32_t version = 0;
  const MusicLinkLyricsInfo info = musicLink.lyricsInfo();
  if (info.version != version) {
    version = info.version;
    shown = -2;
  }
  if (!info.synced || info.lineCount == 0) return;
  const int i = musicLink.lyricsLineAt(musicLink.positionMs());
  if (i == shown || i < 0) return;
  shown = i;
  char line[128];
  if (musicLink.lyricsLine(i, line, sizeof line)) Serial.printf("[lyric %d] %s\n", i, line[0] ? line : "(instrumental)");
}

void loop() {
  musicLink.loop();  // dispatches the callbacks above
  printLyricsLine();
  handleSerial();

  switch (bootButton.poll()) {
    case GestureButton::SHORT_PRESS: report("play/pause (button)", musicLink.togglePlayPause()); break;
    case GestureButton::LONG_PRESS: report("next (button)", musicLink.next()); break;
    case GestureButton::DOUBLE_PRESS: report("previous (button)", musicLink.previous()); break;
    default: break;
  }

  // A progress line every 5 s while playing.
  static uint32_t lastTick = 0;
  if (musicLink.isPlaying() && millis() - lastTick >= 5000) {
    lastTick = millis();
    Serial.printf("  > %s / %s\n", formatTime(musicLink.positionMs()).c_str(), formatTime(musicLink.durationMs()).c_str());
  }
  delay(5);
}
