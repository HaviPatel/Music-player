// MusicLink — show what Apple Music is playing on your phone on an ESP32, and control it.
//
// BLE peripheral side of the MusicLink protocol (docs/PROTOCOL.md). The Android
// "Music Link" app connects, streams title / artist / album / artwork / play state, and
// receives play / pause / next / previous / seek commands.
//
//   #include <MusicLink.h>
//   MusicLink musicLink;               // not "link": POSIX link() exists
//   void setup() {
//     MusicLinkConfig cfg;               // defaults: JPEG 240x240, 32 KB, name MusicLink-XXXX
//     musicLink.onTrackChanged([](const MusicLinkTrack& t) { Serial.println(t.title); });
//     musicLink.begin(cfg);
//   }
//   void loop() { musicLink.loop(); }   // all callbacks run from here
//
// Threading: NimBLE delivers GATT writes on its own FreeRTOS task. The library does the
// cheap work there (reassembly, parsing, copying artwork bytes into a buffer, replying
// ART_STATUS) and hands results to loop() through a mutex-protected event queue, so your
// callbacks always run on the Arduino loop task and may take as long as they like
// (drawing a JPEG, etc.) without stalling Bluetooth.
#pragma once

#include <Arduino.h>

#include <functional>

#include "MusicLinkProtocol.h"

#define MUSICLINK_VERSION "1.6.0"
#define MUSICLINK_VERSION_MAJOR 1
#define MUSICLINK_VERSION_MINOR 6
#define MUSICLINK_VERSION_PATCH 0

enum class MusicLinkArtFormat : uint8_t {
  None = 0,    // no artwork wanted (the phone never sends any)
  JPEG = 1,    // baseline JPEG, decode with e.g. LovyanGFX drawJpg / TJpg_Decoder
  RGB565 = 2,  // raw little-endian RGB565, width*height*2 bytes (needs lots of RAM)
};

using MusicLinkPlayState = musiclink::PlayState;  // Stopped, Playing, Paused, Buffering
using MusicLinkCommand = musiclink::Command;

// Track metadata. Strings are NUL-terminated UTF-8, at most 255 bytes.
//   id, durationMs (0 = unknown), title, artist, album, source ("Apple Music").
using MusicLinkTrack = musiclink::TrackInfo;

// Play state as last reported by the phone.
//   state, positionMs (at receivedAtMs), rate (x1000), actions (musiclink::kAction* bits)
struct MusicLinkPlayback : musiclink::PlaybackInfo {
  uint32_t receivedAtMs = 0;  // millis() when this PLAYBACK arrived
};

// A complete, CRC-verified image.
struct MusicLinkArtwork {
  const uint8_t* data = nullptr;
  size_t length = 0;
  uint16_t width = 0;
  uint16_t height = 0;
  MusicLinkArtFormat format = MusicLinkArtFormat::None;
  uint32_t trackId = 0;  // compare with MusicLinkTrack::id
  uint32_t artId = 0;
  uint32_t crc32 = 0;
  bool valid() const { return data != nullptr && length > 0; }
};

// v1.1 display settings (PROTOCOL.md §9.2): brightness, contrast/blackLevel/gamma/saturation
// (x1000), rotation 0-3, mode (0 now playing, 1 lyrics), flags (musiclink::kDisplay* bits).
using MusicLinkDisplaySettings = musiclink::DisplaySettings;
using MusicLinkDisplayMode = musiclink::DisplayMode;
using MusicLinkMemoryReport = musiclink::MemoryReport;  // v1.8 MEMORY (heap numbers for the phone)

// v1.2 installs from the phone (PROTOCOL.md §10): Ready, NoUpdater, UpdaterTooOld, BadSecret.
using MusicLinkUpdateStatus = musiclink::UpdateStatus;

// v1.1 lyrics (§9.3) for the current track. The lines themselves are read with
// MusicLink::lyricsLine() / lyricsLineAt().
struct MusicLinkLyricsInfo {
  using State = musiclink::LyricsStore::State;  // None, Loading, Ready, NoLyrics
  State state = State::None;
  uint32_t trackId = 0;
  bool synced = false;     // lines have start times
  uint16_t lineCount = 0;  // lines stored so far
  uint16_t announced = 0;  // lines the phone announced
  uint32_t version = 0;    // changes whenever the lyrics change
};

struct MusicLinkConfig {
  // Advertised name (max 29 bytes). nullptr/"" -> "MusicLink-XXXX" (last 2 MAC bytes).
  const char* deviceName = nullptr;
  // Artwork the phone should send. The phone center-crops and scales to exactly
  // artWidth x artHeight, so ask for the size you will draw.
  MusicLinkArtFormat artFormat = MusicLinkArtFormat::JPEG;
  uint16_t artWidth = 240;
  uint16_t artHeight = 240;
  // Per-buffer capacity. Two buffers are allocated (PSRAM if present). For RGB565 it is
  // raised to at least artWidth*artHeight*2.
  uint32_t maxArtBytes = 32 * 1024;
  uint8_t jpegQuality = 0;   // 1..100, 0 = phone decides (fits maxArtBytes)
  bool hasDisplay = true;    // INFO feature bits (informational for the phone)
  bool hasControls = true;
  bool debug = false;        // log protocol events to Serial (from loop())
  const char* firmwareName = nullptr;  // INFO string; nullptr -> "MusicLink ESP32 <version>"
  bool usePsram = true;      // prefer PSRAM for artwork buffers when available
  // v1.1: lyrics text budget in bytes (one fixed pool + ~6 bytes per line for 400 lines,
  // allocated in begin()). 0 = no lyrics (INFO bit 3 off).
  uint16_t maxLyricsBytes = 8192;
  // v1.1: the sketch applies SET_DISPLAY (onDisplaySettings) and reports what is in effect
  // with reportDisplay(). Sets INFO bit 2.
  bool displaySettings = false;
  // v1.2: the exact program build, sent in INFO so the phone can tell what is installed
  // (e.g. "nowplaying-c3@1.2.0+3f2a1b0", max 63 bytes). nullptr/"" = not sent.
  const char* buildId = nullptr;
  // v1.2: the sketch takes UPDATE_MODE (onUpdateRequest) and answers with replyUpdate().
  // Sets INFO bit 4.
  bool updateMode = false;
  // v1.3: keep shows (animations, §11) in the default partition scheme's "spiffs" partition,
  // used as raw storage (so no SPIFFS/LittleFS in the same sketch). The phone installs them;
  // the sketch plays them (screensaver(), showOpen()). Sets INFO bit 5 when the partition exists.
  bool shows = false;
  // v1.4: the sketch has an eyes screen (SET_DISPLAY mode 2) and wants each song's tempo (TEMPO,
  // §12): sets INFO bit 6. Without it a mode 2 from the phone becomes 0.
  bool eyes = false;
  // v1.5: the sketch wants the cover's colours and the feelings in the lyrics (COVER_COLORS,
  // LYRICS_MOODS, §13): sets INFO bit 7.
  bool colors = false;
  // v1.6: the phone may switch the device off (POWER_OFF, §14.2): takePowerOffRequest() tells
  // the sketch, which switches off its own way. Sets INFO features2 bit 0.
  bool powerOff = false;
  // v1.6: drawn lyrics (LINE_ART_*, §14.3): the phone draws each lyric line's words as small
  // pictures. lineArtBytes = each of the three line slots' size; the sketch lends the memory
  // (setLineArtMemory) while it shows full-screen lyrics. 0 = off. screenWidth / screenHeight:
  // the panel in rotation 0 (the phone lays the lines out for it). Sets INFO features2 bit 1.
  uint16_t lineArtBytes = 0;
  uint16_t screenWidth = 0;
  uint16_t screenHeight = 0;
  // v1.9 §17: picture mode (needs shows). The phone sends pictures and GIFs as shows ("pic-" ids)
  // and picks one with SET_PICTURE; the sketch shows it full screen in SET_DISPLAY mode 3
  // (picture()). Sets INFO features2 bit 2 when the store is up; SHOWS then carries the picture.
  bool pictures = false;
  // v1.9 §17: the sketch offers only Now Playing (0) and Picture (3): INFO features2 bit 3.
  bool twoModes = false;
  // v1.10 §18 living covers: the phone says which parts of each cover move and how
  // (COVER_MOTION, coverMotion()). Sets INFO features2 bit 4.
  bool coverMotion = false;
};

// v1.6 §14.3: one drawn lyric line (copied out of the store; its pictures stay where they are).
using MusicLinkLineArt = musiclink::LineArtBeginFrame;

// v1.5 §13: the colours the phone picked from the current cover.
struct MusicLinkCoverColors {
  uint32_t trackId = 0;
  bool valid = false;               // false: none yet, or a cover without colour
  uint8_t main[3] = {0, 0, 0};      // R, G, B: the most vibrant colour, bright enough to glow
  uint8_t second[3] = {0, 0, 0};    // another hue from the cover (or the same, darker)
  uint32_t version = 0;             // changes with every COVER_COLORS
};

struct MusicLinkStats {
  uint32_t packetsReceived = 0;
  uint32_t framesReceived = 0;
  uint32_t sequenceGaps = 0;
  uint32_t droppedPackets = 0;  // orphan / oversize / empty
  uint32_t unknownFrames = 0;
  uint32_t malformedFrames = 0;
  uint32_t artworkReceived = 0;
  uint32_t artworkFailed = 0;
  uint32_t syncRequestsSent = 0;
  uint32_t commandsSent = 0;
  uint32_t notifyFailures = 0;
  uint32_t eventOverflows = 0;
};

class MusicLink {
 public:
  using ConnectionCallback = std::function<void(bool connected)>;
  using TrackCallback = std::function<void(const MusicLinkTrack& track)>;
  using PlaybackCallback = std::function<void(const MusicLinkPlayback& playback)>;
  using ArtworkCallback = std::function<void(const MusicLinkArtwork& art)>;
  using ArtworkClearedCallback = std::function<void(uint32_t trackId)>;
  using SessionClearedCallback = std::function<void()>;
  using DisplaySettingsCallback = std::function<void(const MusicLinkDisplaySettings& wanted)>;
  using LyricsCallback = std::function<void(const MusicLinkLyricsInfo& lyrics)>;
  using LyricsClearedCallback = std::function<void()>;
  using UpdateRequestCallback = std::function<void(const char* secret)>;
  using ShowsChangedCallback = std::function<void()>;

  MusicLink();
  ~MusicLink();
  MusicLink(const MusicLink&) = delete;
  MusicLink& operator=(const MusicLink&) = delete;

  // Starts BLE and advertising. Call once from setup(). Only one MusicLink instance
  // may be started. Returns false if BLE could not be initialised (a failed begin() stays
  // failed; calling it again returns false). If NimBLE refuses to start advertising,
  // loop() retries every second.
  bool begin(const MusicLinkConfig& config = MusicLinkConfig());
  // Dispatches queued events to your callbacks, retries ART_STATUS / SYNC_REQUEST frames
  // the BLE stack had no buffer for, and restarts advertising if needed. Call it often
  // from loop() (every few ms is ideal). It never sleeps; only your callbacks take time.
  void loop();

  // ---- callbacks (all invoked from loop()) ----
  void onConnectionChanged(ConnectionCallback cb) { connectionCb_ = std::move(cb); }
  void onTrackChanged(TrackCallback cb) { trackCb_ = std::move(cb); }
  void onPlaybackChanged(PlaybackCallback cb) { playbackCb_ = std::move(cb); }
  // `art.data` stays valid until the next onArtwork / onArtworkCleared /
  // onSessionCleared / disconnect callback (also via artwork()). In the rare
  // single-buffer fallback (allocation of the second buffer failed) it is only valid
  // during the callback.
  void onArtwork(ArtworkCallback cb) { artworkCb_ = std::move(cb); }
  // The phone has no artwork for this track: show a placeholder.
  void onArtworkCleared(ArtworkClearedCallback cb) { artworkClearedCb_ = std::move(cb); }
  // No player session on the phone (music app closed): show an idle screen.
  void onSessionCleared(SessionClearedCallback cb) { sessionClearedCb_ = std::move(cb); }
  // v1.1: the phone wants these display settings (already clamped to the §9.2 ranges).
  // Apply them, then call reportDisplay() with what is actually in effect. Without a
  // callback the library reports the clamped values back as-is.
  void onDisplaySettings(DisplaySettingsCallback cb) { displayCb_ = std::move(cb); }
  // v1.1: lyrics arrived / grew / were declared absent (LYRICS_NONE) for a track.
  void onLyricsChanged(LyricsCallback cb) { lyricsCb_ = std::move(cb); }
  // v1.1: lyrics dropped (TRACK for another track, session cleared, disconnect).
  void onLyricsCleared(LyricsClearedCallback cb) { lyricsClearedCb_ = std::move(cb); }
  // v1.2: the phone wants to install a program (UPDATE_MODE with a valid secret: 8-63 of
  // A-Z a-z 0-9; bad ones are answered BAD_SECRET by the library). Answer with replyUpdate();
  // after Ready, restart into the updater. Without a callback the library answers NO_UPDATER.
  void onUpdateRequest(UpdateRequestCallback cb) { updateCb_ = std::move(cb); }
  // v1.2: UPDATE_STATUS (ssid = the updater's hotspot on Ready, else ""). Waits up to ~15 ms
  // for BLE buffers; false if it could not be sent.
  bool replyUpdate(MusicLinkUpdateStatus status, const char* ssid = "");
  // v1.3: a show was installed or deleted, or the screensaver setting changed.
  void onShowsChanged(ShowsChangedCallback cb) { showsChangedCb_ = std::move(cb); }

  // ---- v1.3 shows (config.shows) ----
  bool showsReady() const;  // the store is up (config.shows and a "spiffs" partition)
  // The screensaver show (id: musiclink::kMaxShowIdBytes + 1 bytes, "" = none) and how long the
  // music must be stopped before it starts. False when there is none.
  bool screensaver(char* id, uint16_t& delaySec) const;
  // v1.9 §17 (config.pictures): the picture (id: kMaxShowIdBytes + 1 bytes, "" = none).
  bool picture(char* id) const;
  // A stored show's whole .show file (§11.3), mapped from flash: valid until showClose() or the
  // next showOpen(), and kept even if the phone deletes or replaces it meanwhile. nullptr if it
  // is not stored. musiclink::parseShowHeader() / showFrame() read it.
  const uint8_t* showOpen(const char* id, uint32_t& size);
  void showClose();
  bool showReceiving() const;  // a show is arriving from the phone right now

  // ---- v1.4 tempo (config.eyes) ----
  // The current track's tempo in beats per minute x100 (11800 = 118 BPM); 0 = not known (yet).
  uint16_t tempoX100() const;

  // ---- v1.5 colours and lyric feelings (config.colors) ----
  // The current track's cover colours (valid only when they are this track's and it has some).
  MusicLinkCoverColors coverColors() const;
  // The feeling of line `index` of the current lyrics (musiclink::LyricMood: 0 none, 1 love, 2 sad,
  // 3 happy, 4 party, 5 shine, 6 angry, 7 dizzy, 8 sleepy).
  uint8_t lyricMood(int index) const;

  // ---- v1.6 switching off and drawn lyrics ----
  // True once after the phone sent POWER_OFF (config.powerOff): switch off now.
  bool takePowerOffRequest();
  // Lends memory for the three line slots (at least 3 x config.lineArtBytes; nullptr takes it
  // back). Either way the stored lines are dropped.
  void setLineArtMemory(uint8_t* p, size_t n);
  // No drawn lyrics after all (the sketch needs the memory back for good): INFO stops offering
  // them, so a phone that connects from now on sends the plain lines only.
  void dropLineArt();
  // The complete drawn line `index` if it is for this track, text (CRC-32 of the line as
  // received) and screen size: copies its words into `out` and points `pixels` at their pictures
  // (valid until setLineArtMemory() or a new line in the same slot, index % 3).
  bool lineArt(uint32_t trackId, uint16_t index, uint32_t textCrc, uint16_t width, uint16_t height,
               MusicLinkLineArt& out, const uint8_t*& pixels) const;
  uint32_t lineArtVersion() const;  // changes when a line arrives or lines are dropped

  // ---- v1.10 living covers (config.coverMotion) ----
  // Copies the newest COVER_MOTION frame (raw, type byte included, at most 2048 bytes) into
  // `out`; returns its length, 0 when there is none or `cap` is too small. Parse it with
  // musiclink::parseCoverMotion; it says which track and cover it is for.
  size_t coverMotion(uint8_t* out, size_t cap) const;
  uint32_t coverMotionVersion() const;  // changes when a new one arrives or it is dropped

  // ---- v1.1 display settings / lyrics ----
  // The settings now in effect: sent as DISPLAY_STATE right after the phone's HELLO and
  // whenever this is called with a change (the device is the source of truth, §9.2).
  void reportDisplay(const MusicLinkDisplaySettings& inEffect);
  // v1.8: the device's memory, sent as MEMORY (§16) after the phone's HELLO and on every call
  // with a change (loop() sends it). Phones that don't know the frame ignore it.
  void reportMemory(const MusicLinkMemoryReport& m);
  MusicLinkLyricsInfo lyricsInfo() const;
  // Line to highlight at a (live) position: last line with startMs <= positionMs, -1 before
  // the first line or for unsynced lyrics. Safe across seeks.
  int lyricsLineAt(uint32_t positionMs) const;
  // Copies line `index` (NUL-terminated, "" = instrumental gap). False if out of range.
  bool lyricsLine(int index, char* buf, size_t cap, uint32_t* startMs = nullptr) const;
  uint32_t lyricsMemoryBytes() const;  // RAM taken by the lyrics store

  // ---- commands (return false when not connected / phone not subscribed) ----
  // If the BLE stack is momentarily out of buffers these wait up to ~15 ms and retry.
  bool play();
  bool pause();
  bool togglePlayPause();
  bool next();
  bool previous();
  bool seekTo(uint32_t positionMs);
  bool sendCommand(MusicLinkCommand command, int32_t arg = 0);
  bool requestSync();  // ask the phone to resend everything
  void disconnect();

  // ---- state (as of the last callback dispatched by loop()) ----
  bool isConnected() const;
  bool hasTrack() const;  // false when idle (no session) or disconnected
  const MusicLinkTrack& track() const;
  const MusicLinkPlayback& playback() const;
  const MusicLinkArtwork& artwork() const;  // !valid() when none
  uint32_t positionMs() const;  // live, extrapolated (spec §3.1)
  uint32_t durationMs() const;  // 0 = unknown
  float progress() const;       // 0..1 (0 when duration unknown)
  bool isPlaying() const;
  MusicLinkPlayState playState() const;

  // ---- diagnostics ----
  const char* deviceName() const;
  uint16_t mtu() const;
  MusicLinkStats stats() const;
  uint32_t artBufferSize() const;   // bytes per buffer actually allocated (0 = none)
  uint8_t artBufferCount() const;   // 2 normally, 1 in low-memory fallback
  bool artInPsram() const;

  struct Impl;  // implementation detail (NimBLE glue), defined in MusicLink.cpp

 private:
  friend struct Impl;
  void dispatchEvents();

  Impl* impl_ = nullptr;
  ConnectionCallback connectionCb_;
  TrackCallback trackCb_;
  PlaybackCallback playbackCb_;
  ArtworkCallback artworkCb_;
  ArtworkClearedCallback artworkClearedCb_;
  SessionClearedCallback sessionClearedCb_;
  DisplaySettingsCallback displayCb_;
  LyricsCallback lyricsCb_;
  LyricsClearedCallback lyricsClearedCb_;
  UpdateRequestCallback updateCb_;
  ShowsChangedCallback showsChangedCb_;
};
