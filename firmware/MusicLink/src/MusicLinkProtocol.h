// MusicLinkProtocol.h — portable implementation of the MusicLink BLE protocol v1 (+ v1.1 §9,
// v1.2 §10).
//
// This file and MusicLinkProtocol.cpp contain NO Arduino / ESP-IDF / NimBLE code and
// compile on any C++17 host. They implement everything in docs/PROTOCOL.md that does
// not need a radio:
//
//   * CRC-32 (IEEE / zlib)                                      §7
//   * packetizer + reassembler (START/END/SEQ transport)        §2
//   * frame parsers (phone -> device) and encoders (device -> phone, INFO)  §3, §4
//   * the artwork transfer state machine (ART_BEGIN/CHUNK/END)  §5
//   * position extrapolation                                    §3.1
//   * display settings (SET_DISPLAY / DISPLAY_STATE) and lyrics (LYRICS_*), v1.1  §9
//   * installs from the phone (UPDATE_MODE / UPDATE_STATUS, INFO buildId), v1.2  §10
//
// The BLE glue (MusicLink.h/.cpp) feeds GATT writes into musiclink::Receiver and sends
// whatever it is told to send. Host unit tests (firmware/test) exercise this layer
// against docs/protocol-vectors.json.
#pragma once

#include <stddef.h>
#include <stdint.h>

namespace musiclink {

// ---------------------------------------------------------------------------
// Constants
// ---------------------------------------------------------------------------
constexpr uint8_t kProtocolVersion = 1;

constexpr const char* kServiceUuid = "4acc0001-f1c8-4eda-951e-d8cd2b603beb";
constexpr const char* kRxCharUuid = "4acc0002-f1c8-4eda-951e-d8cd2b603beb";
constexpr const char* kTxCharUuid = "4acc0003-f1c8-4eda-951e-d8cd2b603beb";
constexpr const char* kInfoCharUuid = "4acc0004-f1c8-4eda-951e-d8cd2b603beb";

constexpr size_t kMaxFrameSize = 2048;   // incl. the type byte (§2)
constexpr size_t kMaxStringBytes = 255;  // `str` payload limit (§3)
constexpr size_t kStringCapacity = kMaxStringBytes + 1;  // + NUL terminator
constexpr uint16_t kMinAttMtu = 23;
constexpr uint16_t kPreferredAttMtu = 517;
// Max ATT attribute value length (BLE Core Vol 3 Part F §3.2.9). NimBLE rejects longer
// writes and Android (API 33+) refuses to send them, so a packet never exceeds this
// even when ATT_MTU - 3 would allow 514 bytes.
constexpr size_t kMaxAttributeLength = 512;

constexpr uint8_t kPacketStart = 0x80;
constexpr uint8_t kPacketEnd = 0x40;
constexpr uint8_t kSeqMask = 0x3F;

enum class FrameType : uint8_t {
  Hello = 0x01,
  Track = 0x10,
  Playback = 0x11,
  Tempo = 0x12,        // v1.4 §12
  CoverColors = 0x13,  // v1.5 §13
  CoverMotion = 0x15,  // v1.10 §18 (0x14 is v1.7 song energy)
  ArtBegin = 0x20,
  ArtChunk = 0x21,
  ArtEnd = 0x22,
  ArtClear = 0x23,
  SessionClear = 0x30,
  SetDisplay = 0x40,   // v1.1 §9.2
  PowerOff = 0x41,     // v1.6 §14.2
  LyricsBegin = 0x50,  // v1.1 §9.3
  LyricsLines = 0x51,
  LyricsNone = 0x52,
  LyricsMoods = 0x53,  // v1.5 §13
  LineArtBegin = 0x54, // v1.6 §14.3
  LineArtData = 0x55,
  UpdateMode = 0x60,   // v1.2 §10
  ShowBegin = 0x70,    // v1.3 §11
  ShowChunk = 0x71,
  ShowEnd = 0x72,
  ShowDelete = 0x73,
  SetScreensaver = 0x74,
  SetPicture = 0x75,   // v1.9 §17
  Command = 0x80,
  ArtStatus = 0x81,
  SyncRequest = 0x82,
  DisplayState = 0x83,  // v1.1 §9.2
  UpdateStatus = 0x84,  // v1.2 §10
  ShowStatus = 0x85,    // v1.3 §11
  Shows = 0x86,
  Memory = 0x87,        // v1.8 §16
};

enum class PlayState : uint8_t { Stopped = 0, Playing = 1, Paused = 2, Buffering = 3 };

// PLAYBACK.actions bitmask (what the phone's player supports right now).
enum ActionBits : uint8_t {
  kActionPlay = 1u << 0,
  kActionPause = 1u << 1,
  kActionNext = 1u << 2,
  kActionPrevious = 1u << 3,
  kActionSeek = 1u << 4,
};

enum class Command : uint8_t { Play = 1, Pause = 2, Toggle = 3, Next = 4, Previous = 5, SeekTo = 6 };

enum class ArtStatus : uint8_t {
  Ok = 0,
  CrcMismatch = 1,
  TooLarge = 2,
  NoMemory = 3,
  UnsupportedFormat = 4,
  Aborted = 5,
};

enum class ArtFormat : uint8_t { None = 0, Jpeg = 1, Rgb565 = 2 };

// INFO.features bits.
enum FeatureBits : uint8_t {
  kFeatureDisplay = 1u << 0,
  kFeatureControls = 1u << 1,
  kFeatureDisplaySettings = 1u << 2,  // v1.1: SET_DISPLAY / DISPLAY_STATE
  kFeatureLyrics = 1u << 3,           // v1.1: LYRICS_* (INFO carries maxLyricsBytes)
  kFeatureUpdateMode = 1u << 4,       // v1.2: UPDATE_MODE / UPDATE_STATUS (§10)
  kFeatureShows = 1u << 5,            // v1.3: SHOW_* / SHOWS (§11)
  kFeatureEyes = 1u << 6,             // v1.4: SET_DISPLAY mode 2 (eyes) and TEMPO (§12)
  kFeatureColors = 1u << 7,           // v1.5: COVER_COLORS and LYRICS_MOODS (§13)
};

// v1.6 §14.1: INFO features2 bits (a trailing byte after buildId).
enum Feature2Bits : uint8_t {
  kFeature2PowerOff = 1u << 0,     // POWER_OFF (§14.2)
  kFeature2DrawnLyrics = 1u << 1,  // LINE_ART_* (§14.3)
  kFeature2Pictures = 1u << 2,     // v1.9 §17: SET_DISPLAY mode 3 (picture), SET_PICTURE, SHOWS.picture
  kFeature2TwoModes = 1u << 3,     // v1.9 §17: only modes 0 (now playing) and 3 (picture) are offered
  kFeature2CoverMotion = 1u << 4,  // v1.10 §18: COVER_MOTION (living covers)
};

const char* toString(PlayState s);
const char* toString(ArtStatus s);
const char* toString(ArtFormat f);
const char* toString(Command c);

// ---------------------------------------------------------------------------
// CRC-32 (§7): reflected poly 0xEDB88320, init/xorout 0xFFFFFFFF.
// ---------------------------------------------------------------------------
uint32_t crc32(const void* data, size_t len);

class Crc32 {
 public:
  void reset() { state_ = 0xFFFFFFFFu; }
  void update(const void* data, size_t len);
  uint32_t value() const { return state_ ^ 0xFFFFFFFFu; }

 private:
  uint32_t state_ = 0xFFFFFFFFu;
};

// trackId = CRC-32 of UTF-8 `title "\0" artist "\0" album` (§3.1).
uint32_t computeTrackId(const char* title, const char* artist, const char* album);

// Largest prefix length <= maxBytes of the NUL-terminated UTF-8 string `s` that does
// not split a code point.
size_t utf8TruncatedLength(const char* s, size_t maxBytes);

// ---------------------------------------------------------------------------
// Frames (phone -> device)
// ---------------------------------------------------------------------------
struct HelloFrame {
  uint8_t protocolVersion = 0;
  uint8_t flags = 0;
};

// Now-playing metadata. Strings are NUL-terminated UTF-8 (<= 255 bytes + NUL).
struct TrackInfo {
  uint32_t id = 0;          // trackId (CRC-32 of title\0artist\0album)
  uint32_t durationMs = 0;  // 0 = unknown
  char title[kStringCapacity] = {};
  char artist[kStringCapacity] = {};
  char album[kStringCapacity] = {};
  char source[kStringCapacity] = {};  // player app label, e.g. "Apple Music"

  void clear();
};

struct PlaybackInfo {
  PlayState state = PlayState::Stopped;
  uint32_t positionMs = 0;
  uint16_t rate = 0;    // playback speed x 1000 (1000 = normal, 0 when not playing)
  uint8_t actions = 0;  // ActionBits

  bool isPlaying() const { return state == PlayState::Playing; }
  bool can(ActionBits a) const { return (actions & a) != 0; }
};

struct ArtBeginFrame {
  uint32_t artId = 0;
  uint32_t trackId = 0;
  uint8_t format = 0;  // ArtFormat value as received
  uint16_t width = 0;
  uint16_t height = 0;
  uint32_t size = 0;
  uint32_t crc32 = 0;
};

struct ArtChunkFrame {
  uint32_t artId = 0;
  uint32_t offset = 0;
  const uint8_t* data = nullptr;  // points into the parsed frame
  size_t length = 0;
};

// All parsers take a complete frame (type byte first). They return false for a wrong
// type byte or a frame shorter than its fixed fields (strings included); trailing bytes
// are ignored (§3 forward compatibility). On failure `out` is left untouched.
bool parseHello(const uint8_t* frame, size_t len, HelloFrame& out);
bool parseTrack(const uint8_t* frame, size_t len, TrackInfo& out);
bool parsePlayback(const uint8_t* frame, size_t len, PlaybackInfo& out);
bool parseArtBegin(const uint8_t* frame, size_t len, ArtBeginFrame& out);
bool parseArtChunk(const uint8_t* frame, size_t len, ArtChunkFrame& out);
bool parseArtEnd(const uint8_t* frame, size_t len, uint32_t& artId);
bool parseArtClear(const uint8_t* frame, size_t len, uint32_t& trackId);
bool parseSessionClear(const uint8_t* frame, size_t len);

// ---------------------------------------------------------------------------
// v1.1 §9.2 display settings
// ---------------------------------------------------------------------------
enum class DisplayMode : uint8_t { NowPlaying = 0, Lyrics = 1, Eyes = 2 };  // Eyes: v1.4 §12
enum DisplayFlagBits : uint8_t {
  kDisplayLandscapeLyrics = 1u << 0,  // lyrics beside the cover in landscape now-playing
  kDisplayShowProgress = 1u << 1,
};
constexpr size_t kDisplaySettingsSize = 12;

struct DisplaySettings {
  uint8_t brightness = 170;     // backlight 0..255
  uint16_t contrast = 1000;     // x1000, 500..2000
  uint16_t blackLevel = 0;      // x1000, 0..300
  uint16_t gamma = 1000;        // x1000, 500..2000
  uint16_t saturation = 1000;   // x1000, 0..2000
  uint8_t rotation = 0;         // 0 portrait, 1 landscape, 2 portrait flipped, 3 landscape flipped
  uint8_t mode = 0;             // DisplayMode
  uint8_t flags = 0;            // DisplayFlagBits

  // Brings every field into its range (§9.2: the device clamps).
  void clamp();
  bool operator==(const DisplaySettings& o) const;
  bool operator!=(const DisplaySettings& o) const { return !(*this == o); }
};

// SET_DISPLAY (phone -> device). Out-of-range values are returned as received; call clamp().
bool parseSetDisplay(const uint8_t* frame, size_t len, DisplaySettings& out);
constexpr size_t kDisplayStateFrameSize = 1 + kDisplaySettingsSize;
size_t encodeDisplayState(uint8_t* out, size_t cap, const DisplaySettings& s);

// ---------------------------------------------------------------------------
// v1.8 §16 memory report (device -> phone)
// ---------------------------------------------------------------------------
enum MemoryFlagBits : uint8_t {
  kMemLyricsStrip = 1u << 0,  // the full-screen lyrics have the memory they need to draw
  kMemCoverCopy = 1u << 1,    // the paused-cover copy is kept (holds the phone's drawn lyrics)
  kMemRecovered = 1u << 2,    // the device ran low and gave the cover copy up to keep lyrics going
};
struct MemoryReport {
  uint32_t freeHeap = 0;      // bytes free now
  uint32_t largestBlock = 0;  // biggest single block that can be allocated
  uint32_t lowestFree = 0;    // fewest bytes ever free since it started
  uint8_t flags = 0;          // MemoryFlagBits
  bool operator==(const MemoryReport& o) const {
    return freeHeap == o.freeHeap && largestBlock == o.largestBlock && lowestFree == o.lowestFree && flags == o.flags;
  }
};
constexpr size_t kMemoryFrameSize = 1 + 4 + 4 + 4 + 1;
size_t encodeMemory(uint8_t* out, size_t cap, const MemoryReport& m);

// ---------------------------------------------------------------------------
// v1.1 §9.3 lyrics
// ---------------------------------------------------------------------------
constexpr uint32_t kLyricsUnsynced = 0xFFFFFFFFu;  // startMs of an unsynced line
constexpr size_t kMaxLyricsLineBytes = 120;
constexpr uint16_t kMaxLyricsLines = 400;
enum LyricsFlagBits : uint8_t { kLyricsSynced = 1u << 0 };

struct LyricsBeginFrame {
  uint32_t trackId = 0;
  uint16_t lineCount = 0;
  uint8_t flags = 0;  // LyricsFlagBits
};

// LYRICS_LINES: the lines stay in the frame; walk them with nextLyricsLine().
struct LyricsLinesFrame {
  uint32_t trackId = 0;
  uint16_t firstIndex = 0;
  uint8_t count = 0;
  const uint8_t* lines = nullptr;  // count x (startMs u32, text str), validated
  size_t linesLength = 0;
};

bool parseLyricsBegin(const uint8_t* frame, size_t len, LyricsBeginFrame& out);
// Fails unless all `count` lines are present and well-formed.
bool parseLyricsLines(const uint8_t* frame, size_t len, LyricsLinesFrame& out);
bool parseLyricsNone(const uint8_t* frame, size_t len, uint32_t& trackId);
// v1.4 §12: TEMPO (bpm x100, 0 = unknown).
bool parseTempo(const uint8_t* frame, size_t len, uint32_t& trackId, uint16_t& bpmX100);

// v1.5 §13: the cover's colours and the feelings in the lyrics.
constexpr uint8_t kCoverHasColors = 0x01;  // COVER_COLORS flags bit0
struct CoverColorsFrame {
  uint32_t trackId = 0;
  uint8_t flags = 0;
  uint8_t main[3] = {0, 0, 0};    // R, G, B
  uint8_t second[3] = {0, 0, 0};  // R, G, B
  bool hasColors() const { return (flags & kCoverHasColors) != 0; }
};
enum class LyricMood : uint8_t { None = 0, Love, Sad, Happy, Party, Shine, Angry, Dizzy, Sleepy };
constexpr uint8_t kMaxLyricMood = 8;  // (higher values read as None)
struct LyricsMoodsFrame {
  uint32_t trackId = 0;
  uint16_t first = 0;
  uint8_t count = 0;
  const uint8_t* moods = nullptr;  // count bytes, inside the frame
};
bool parseCoverColors(const uint8_t* frame, size_t len, CoverColorsFrame& out);
// Fails unless all `count` moods are present.
bool parseLyricsMoods(const uint8_t* frame, size_t len, LyricsMoodsFrame& out);
// ---------------------------------------------------------------------------
// v1.6 §14.3 drawn lyrics: the phone draws each lyric line's words as small pictures
// ---------------------------------------------------------------------------
constexpr size_t kLineArtMaxWords = 24;
constexpr size_t kLineArtSlots = 3;  // line i lives in slot i % 3
constexpr uint16_t kLineArtMaxWordH = 160;
struct LineArtWord {
  int16_t x = 0, y = 0;  // top-left on the screen the line was laid out for
  uint16_t w = 0, h = 0;
  uint16_t at = 0;  // sung at this 1/1000 of the line
};
struct LineArtBeginFrame {
  uint32_t trackId = 0;
  uint16_t index = 0;
  uint32_t textCrc = 0;  // CRC-32 of the line's text as sent in LYRICS_LINES
  uint16_t width = 0, height = 0;  // the screen it was laid out for
  uint8_t bpp = 0;  // 4 or 2
  uint32_t size = 0;
  uint8_t wordCount = 0;
  LineArtWord words[kLineArtMaxWords];
};
struct LineArtDataFrame {
  uint32_t trackId = 0;
  uint16_t index = 0;
  uint32_t offset = 0;
  const uint8_t* data = nullptr;  // inside the frame
  size_t length = 0;
};
// Fails for a wrong type, a short frame, 0 or more than 24 words, or words missing.
bool parseLineArtBegin(const uint8_t* frame, size_t len, LineArtBeginFrame& out);
bool parseLineArtData(const uint8_t* frame, size_t len, LineArtDataFrame& out);
// Bytes of one word's picture (rows padded to a whole byte).
uint32_t lineArtWordBytes(uint16_t w, uint16_t h, uint8_t bpp);
bool parsePowerOff(const uint8_t* frame, size_t len);

// The three slots of drawn lyric lines, in a buffer the owner lends (it can be taken back at any
// time, e.g. when the screen needs it for something else). Not thread-safe: the owner locks.
class LineArtStore {
 public:
  struct Slot {
    LineArtBeginFrame head;
    uint32_t received = 0;
    bool used = false;  // a line was started here (and passed the checks)
    bool complete() const { return used && received == head.size; }
  };
  // slotBytes: the data capacity of each slot (INFO lineArtBytes).
  void configure(uint16_t slotBytes) { slotBytes_ = slotBytes; }
  uint16_t slotBytes() const { return slotBytes_; }
  // Lends `n` bytes (at least 3 x slotBytes for the store to work; less = nothing is kept).
  // nullptr takes it back. Either way the slots are emptied.
  void setMemory(uint8_t* p, size_t n);
  bool hasMemory() const { return mem_ != nullptr; }
  void clear();
  bool begin(const LineArtBeginFrame& b);  // false: refused (the slot is emptied anyway)
  bool add(const LineArtDataFrame& d);     // false: not this slot's line, or out of order (emptied)
  // The complete line `index` if it matches; its words' pictures follow each other at *data.
  const Slot* find(uint32_t trackId, uint16_t index, uint32_t textCrc, uint16_t width, uint16_t height,
                   const uint8_t** data) const;
  uint32_t version() const { return version_; }  // +1 whenever a line completes or slots empty

 private:
  uint8_t* slotData(size_t s) const { return mem_ + s * slotBytes_; }
  uint8_t* mem_ = nullptr;
  uint16_t slotBytes_ = 0;
  Slot slots_[kLineArtSlots];
  uint32_t version_ = 0;
};

// ---------------------------------------------------------------------------
// v1.10 §18 living covers: which parts of the cover move, and how
// ---------------------------------------------------------------------------
enum class MotionRule : uint8_t {
  None = 0,
  Spin = 1,     // turns round the patch's centre: speed = turns/s x10 (sign = direction)
  Scroll = 2,   // slides sideways, wrapping inside the patch: speed = px/s
  Flicker = 3,  // licks upwards like flames: amount = px x10
  Twinkle = 4,  // each patch brightens and dims on its own: speed = twinkles/s x10
  Blink = 5,    // flashes on and off: speed = blinks/s x10
  Ripple = 6,   // sideways wave, stronger towards the bottom: amount = px x10
  Drift = 7,    // slow sideways drift: amount = px x10
  Sway = 8,     // bends sideways from a still bottom: amount = px x10 at the top
  Pulse = 9,    // brightness swells: speed = swells/s x10
};
constexpr uint8_t kMaxMotionRule = 9;
constexpr size_t kMaxMotionRegions = 8;
constexpr size_t kMaxMotionPatches = 160;  // over all regions
struct CoverMotionFrame {
  uint32_t trackId = 0;
  uint32_t artCrc = 0;    // CRC-32 of the artwork bytes the parts were found on; 0 = any cover of the track
  uint8_t size = 0;       // the cover edge the coordinates refer to
  uint8_t regions = 0;    // 0 = keep the cover still
  uint16_t patches = 0;   // over all regions
  const uint8_t* body = nullptr;  // the regions, inside the frame
  size_t bodyLen = 0;
};
// Checks the whole frame (every patch inside `size`, every mask inside its patch). A rule this
// device doesn't know is allowed: that region stays still.
bool parseCoverMotion(const uint8_t* frame, size_t len, CoverMotionFrame& out);
// Walks a parsed frame's regions and patches. Mask runs: the patch row by row, alternating
// lengths out, in, out, ... (runCount 0 = the whole patch moves).
struct MotionRegionView {
  MotionRule rule = MotionRule::None;
  int8_t speed = 0;
  uint8_t amount = 0;
  uint8_t patchCount = 0;
};
struct MotionPatchView {
  uint8_t x = 0, y = 0, w = 0, h = 0;
  uint16_t runCount = 0;
  const uint8_t* runs = nullptr;
};
class CoverMotionReader {
 public:
  explicit CoverMotionReader(const CoverMotionFrame& f) : p_(f.body), end_(f.body + f.bodyLen) {}
  bool nextRegion(MotionRegionView& r);  // then patchCount x nextPatch()
  bool nextPatch(MotionPatchView& p);
 private:
  const uint8_t* p_;
  const uint8_t* end_;
};

// Iterates the lines of a parsed LYRICS_LINES frame: start with pos = 0. `text` is NOT
// NUL-terminated (textLen bytes).
bool nextLyricsLine(const LyricsLinesFrame& f, size_t& pos, uint32_t& startMs, const char*& text, uint8_t& textLen);

// ---------------------------------------------------------------------------
// v1.2 §10 installs from the phone
// ---------------------------------------------------------------------------
constexpr size_t kMinUpdateSecret = 8;
constexpr size_t kMaxUpdateSecret = 63;  // WPA2 passphrase limit
constexpr size_t kMaxBuildIdBytes = 63;
constexpr size_t kMaxSsidBytes = 32;

enum class UpdateStatus : uint8_t {
  Ready = 0,           // restarting into the updater: join `ssid` with the secret
  NoUpdater = 1,       // none installed (or overwritten since)
  UpdaterTooOld = 2,   // an updater that can't take installs from the phone
  BadSecret = 3,       // secret not 8-63 characters of A-Z a-z 0-9
};

struct UpdateModeFrame {
  char secret[kMaxUpdateSecret + 1] = {};  // NUL-terminated; "" when the secret is invalid
  bool valid = false;                      // 8-63 characters, A-Z a-z 0-9
};

// UPDATE_MODE. Fails only for a wrong type or a truncated frame; an unusable secret parses
// with valid = false (the device answers BAD_SECRET).
bool parseUpdateMode(const uint8_t* frame, size_t len, UpdateModeFrame& out);
constexpr size_t kMaxUpdateStatusFrameSize = 2 + 1 + kMaxSsidBytes;
// UPDATE_STATUS; `ssid` is cut to 32 bytes on a code point (nullptr = "").
size_t encodeUpdateStatus(uint8_t* out, size_t cap, UpdateStatus status, const char* ssid);
const char* toString(UpdateStatus s);

// ---------------------------------------------------------------------------
// v1.3 §11: shows (animations the device keeps and plays by itself)
// ---------------------------------------------------------------------------
constexpr size_t kMaxShowIdBytes = 31;
constexpr size_t kMaxShowBuildBytes = 63;
constexpr uint32_t kShowWindow = 4096;    // bytes the phone may send past the last ack
constexpr uint32_t kShowAckEvery = 2048;  // PROGRESS at least this often
constexpr size_t kMaxShows = 8;

enum class ShowStatus : uint8_t {
  Ready = 0,
  Progress = 1,
  Done = 2,
  NoSpace = 3,
  BadData = 4,
  Aborted = 5,
  FlashError = 6,
  BadRequest = 7,
};
const char* toString(ShowStatus s);

// 1-31 characters of a-z 0-9 '-'.
bool isValidShowId(const char* id);

struct ShowBeginFrame {
  char id[kMaxShowIdBytes + 1] = {};       // NUL-terminated ("" if it was too long)
  char build[kMaxShowBuildBytes + 1] = {};  // cut to 63 bytes
  uint32_t size = 0;
  uint32_t crc32 = 0;
};
bool parseShowBegin(const uint8_t* frame, size_t len, ShowBeginFrame& out);
// SHOW_CHUNK: `data` points into `frame`.
bool parseShowChunk(const uint8_t* frame, size_t len, uint32_t& offset, const uint8_t*& data, size_t& dataLen);
// SHOW_DELETE: id cut to 31 bytes.
bool parseShowDelete(const uint8_t* frame, size_t len, char* id /* kMaxShowIdBytes + 1 */);
bool parseSetScreensaver(const uint8_t* frame, size_t len, char* id /* kMaxShowIdBytes + 1 */, uint16_t& delaySec);
// v1.9 §17 SET_PICTURE: id cut to 31 bytes ("" = none).
bool parseSetPicture(const uint8_t* frame, size_t len, char* id /* kMaxShowIdBytes + 1 */);
// v1.9 §17: picture shows have ids starting "pic-"; they never become the screensaver by themselves.
bool isPictureId(const char* id);

constexpr size_t kMaxShowStatusFrameSize = 1 + 1 + 4 + 1 + kMaxShowIdBytes;
size_t encodeShowStatus(uint8_t* out, size_t cap, ShowStatus status, uint32_t received, const char* id);

struct ShowListEntry {
  const char* id;
  const char* build;
  uint32_t size;
};
constexpr size_t kMaxShowsFrameSize =
    1 + 4 + 4 + 1 + kMaxShowIdBytes + 2 + 1 + kMaxShows * (1 + kMaxShowIdBytes + 1 + kMaxShowBuildBytes + 4) +
    1 + kMaxShowIdBytes;  // v1.9 §17: the picture
// picture: nullptr = not sent (a device without picture mode); else appended after the list.
size_t encodeShows(uint8_t* out, size_t cap, uint32_t freeBytes, uint32_t totalBytes, const char* screensaver,
                   uint16_t delaySec, const ShowListEntry* items, size_t count, const char* picture = nullptr);

// The .show file (§11.3).
constexpr uint32_t kShowFileMagic = 0x48534C4Du;  // "MLSH" little-endian
constexpr size_t kShowHeaderBytes = 32;
constexpr uint16_t kShowFlagLoop = 0x0001;   // flags bit0: play the frames round and round
constexpr uint16_t kShowFlagPixels = 0x0002; // v1.9 flags bit1: pixel art, drawn bigger by whole steps (sharp)
constexpr uint16_t kMaxShowFrames = 1024;
constexpr uint16_t kMaxShowSide = 320;
struct ShowHeader {
  uint16_t width = 0, height = 0, frameCount = 0, frameMs = 0, flags = 0;
};
// Checks the 32-byte header only (magic, version, format, ranges).
bool parseShowHeader(const uint8_t* data, size_t len, ShowHeader& out);
// Bytes of header + frame table for `frameCount` frames.
constexpr size_t showTableEnd(uint16_t frameCount) { return kShowHeaderBytes + 8u * frameCount; }
// One frame-table entry of a `fileLen`-byte file: inside the file, after the table, >= 4 bytes.
bool showFrameEntryValid(uint32_t offset, uint32_t size, size_t fileLen, uint16_t frameCount);
// Checks the whole file (header ranges, table, every frame inside the file and starting FF D8).
bool parseShowFile(const uint8_t* data, size_t len, ShowHeader& out);
// Frame `i` of a file parseShowFile() accepted.
bool showFrame(const uint8_t* data, size_t len, uint16_t i, const uint8_t*& jpeg, uint32_t& jpegLen);

// Fixed-size lyrics storage for one track (no allocation after init()). Text is kept
// NUL-terminated in one pool; lines beyond the byte or line budget are dropped.
class LyricsStore {
 public:
  enum class State : uint8_t {
    None,     // nothing known for the current track yet
    Loading,  // LYRICS_BEGIN seen, lines still arriving
    Ready,    // all announced lines received
    NoLyrics, // LYRICS_NONE
  };

  LyricsStore() = default;
  ~LyricsStore();
  LyricsStore(const LyricsStore&) = delete;
  LyricsStore& operator=(const LyricsStore&) = delete;

  // Allocates the pools once: maxBytes of text (+ one NUL per line) and maxLines entries.
  bool init(uint16_t maxBytes, uint16_t maxLines = kMaxLyricsLines);
  bool ready() const { return text_ != nullptr; }
  uint16_t maxBytes() const { return maxBytes_; }
  size_t memoryBytes() const;

  // All of these return true if the stored lyrics changed.
  bool clear();                                // e.g. TRACK for another track
  bool begin(const LyricsBeginFrame& b);       // replaces everything
  bool addLines(const LyricsLinesFrame& f);    // ignored for another trackId
  bool setNone(uint32_t trackId);

  State state() const { return state_; }
  uint32_t trackId() const { return trackId_; }
  bool synced() const { return synced_; }
  uint16_t lineCount() const { return count_; }       // lines stored (in order, from 0)
  uint16_t announced() const { return announced_; }   // LYRICS_BEGIN lineCount
  uint32_t version() const { return version_; }        // +1 on every change
  const char* text(uint16_t i) const;                  // "" for an instrumental gap
  uint32_t startMs(uint16_t i) const;                  // kLyricsUnsynced for unsynced lyrics
  // Index of the line to highlight at positionMs: the last line whose startMs <=
  // positionMs (binary search, so seeks work both ways), -1 before the first line or when
  // there are no synced lines.
  int lineAt(uint32_t positionMs) const;

 private:
  bool reset(State st, uint32_t trackId);

  char* text_ = nullptr;
  uint32_t* starts_ = nullptr;
  uint16_t* offsets_ = nullptr;
  uint16_t maxBytes_ = 0, maxLines_ = 0;
  size_t poolBytes_ = 0;
  size_t used_ = 0;  // pool bytes used (text + NULs)
  size_t textBytes_ = 0;  // text bytes only (budget = maxBytes_)
  uint16_t count_ = 0, announced_ = 0;
  uint32_t trackId_ = 0;
  bool synced_ = false;
  State state_ = State::None;
  uint32_t version_ = 0;
};

// ---------------------------------------------------------------------------
// Frames (device -> phone) and INFO. Each returns the encoded length, or 0 if `cap`
// is too small.
// ---------------------------------------------------------------------------
constexpr size_t kCommandFrameSize = 6;
constexpr size_t kArtStatusFrameSize = 6;
constexpr size_t kSyncRequestFrameSize = 1;
constexpr size_t kMaxInfoSize = 12 + 1 + kMaxStringBytes + 2 + 1 + kMaxBuildIdBytes + 7;

size_t encodeCommand(uint8_t* out, size_t cap, Command cmd, int32_t arg = 0);
size_t encodeArtStatus(uint8_t* out, size_t cap, uint32_t artId, ArtStatus status);
size_t encodeSyncRequest(uint8_t* out, size_t cap);

struct DeviceInfo {
  uint8_t protocolVersion = kProtocolVersion;
  ArtFormat artFormat = ArtFormat::Jpeg;
  uint16_t artWidth = 240;
  uint16_t artHeight = 240;
  uint32_t maxArtBytes = 32768;
  uint8_t features = 0;     // FeatureBits
  uint8_t jpegQuality = 0;  // 1..100, 0 = phone decides
  const char* firmwareName = "MusicLink ESP32";  // truncated to 255 bytes on a code point
  uint16_t maxLyricsBytes = 0;  // v1.1: appended after the name when > 0 (§9.1)
  // v1.2: appended after maxLyricsBytes (which is then always sent) when not empty (§10.1);
  // cut to 63 bytes on a code point.
  const char* buildId = nullptr;
  // v1.6 §14.1: appended after buildId (then always sent, maybe "") when features2 != 0.
  uint8_t features2 = 0;      // Feature2Bits
  uint16_t lineArtBytes = 0;  // each line slot's size (drawn lyrics)
  uint16_t screenWidth = 0, screenHeight = 0;  // the panel in rotation 0
};
size_t encodeInfo(uint8_t* out, size_t cap, const DeviceInfo& info);

// ---------------------------------------------------------------------------
// Transport layer (§2)
// ---------------------------------------------------------------------------

// Largest packet (header + fragment) for an ATT MTU: min(MTU - 3, 512).
size_t maxPacketSize(uint16_t attMtu);

// Splits frames into packets. One instance per direction per connection.
class Packetizer {
 public:
  void reset(uint8_t seq = 0) { seq_ = seq & kSeqMask; }
  uint8_t nextSeq() const { return seq_; }

  // Calls `sink(const uint8_t* packet, size_t len) -> bool` for each packet in order.
  // Stops at the first packet the sink refuses (its SEQ is not consumed, so the
  // receiver simply sees a new START later). Returns true if every packet was taken.
  template <typename Sink>
  bool send(const uint8_t* frame, size_t len, uint16_t attMtu, Sink&& sink) {
    const size_t maxFrag = maxPacketSize(attMtu) - 1;
    uint8_t* pkt = pkt_;  // member, not stack: the BLE host task stack is small
    size_t pos = 0;
    do {
      size_t frag = len - pos;
      if (frag > maxFrag) frag = maxFrag;
      uint8_t hdr = seq_ & kSeqMask;
      if (pos == 0) hdr |= kPacketStart;
      if (pos + frag >= len) hdr |= kPacketEnd;
      pkt[0] = hdr;
      for (size_t i = 0; i < frag; ++i) pkt[1 + i] = frame[pos + i];
      if (!sink(static_cast<const uint8_t*>(pkt), frag + 1)) return false;
      seq_ = static_cast<uint8_t>((seq_ + 1) & kSeqMask);
      pos += frag;
    } while (pos < len);
    return true;
  }

 private:
  uint8_t seq_ = 0;
  uint8_t pkt_[kMaxAttributeLength];
};

// Reassembles packets into frames following the receiver rules of §2.
class Reassembler {
 public:
  enum class Result : uint8_t {
    Pending,     // packet accepted, frame not complete yet
    FrameReady,  // frame() / frameLength() hold a complete frame
    Dropped,     // packet (and possibly a partial frame) discarded
  };

  struct Stats {
    uint32_t packets = 0;
    uint32_t frames = 0;
    uint32_t seqGaps = 0;
    uint32_t orphanPackets = 0;   // continuation without a frame in progress
    uint32_t oversizeFrames = 0;  // > kMaxFrameSize
    uint32_t emptyPackets = 0;
  };

  // New connection: SEQ restarts at 0, partial frame discarded, gap flag cleared.
  void reset();
  Result push(const uint8_t* packet, size_t len);

  // Valid after push() returned FrameReady, until the next push()/reset().
  const uint8_t* frame() const { return buf_; }
  size_t frameLength() const { return len_; }

  // True once after a sequence gap was seen (the device should send SYNC_REQUEST).
  bool takeSeqGap();
  bool inProgress() const { return inProgress_; }
  uint8_t expectedSeq() const { return expected_; }
  const Stats& stats() const { return stats_; }

 private:
  uint8_t buf_[kMaxFrameSize];
  size_t len_ = 0;
  bool inProgress_ = false;
  bool gap_ = false;
  uint8_t expected_ = 0;
  Stats stats_;
};

// ---------------------------------------------------------------------------
// Receiver: reassembler + frame dispatch + artwork state machine (§2, §3, §5).
// Single-threaded: call everything from one task (on the ESP32: the NimBLE host task).
// ---------------------------------------------------------------------------
class ReceiverListener {
 public:
  virtual ~ReceiverListener() = default;
  virtual void onHello(const HelloFrame&) {}
  virtual void onTrack(const TrackInfo&) {}
  virtual void onPlayback(const PlaybackInfo&) {}
  virtual void onArtCleared(uint32_t /*trackId*/) {}
  virtual void onSessionCleared() {}
  // A SEQ gap was detected on RX; the device SHOULD send SYNC_REQUEST.
  virtual void onSequenceGap() {}

  // ART_BEGIN passed validation: return a buffer of at least begin.size bytes that
  // stays valid until the transfer ends, or nullptr to reply NO_MEMORY.
  virtual uint8_t* onArtBufferRequest(const ArtBeginFrame& /*begin*/) { return nullptr; }
  // A transfer completed with matching size and CRC (data == the buffer handed out).
  virtual void onArtComplete(const ArtBeginFrame& /*begin*/, const uint8_t* /*data*/) {}
  // Send ART_STATUS(artId, status) to the phone.
  virtual void onArtStatus(uint32_t /*artId*/, ArtStatus /*status*/) {}

  // v1.1 §9: settings as received (not clamped yet) and the lyrics frames.
  virtual void onSetDisplay(const DisplaySettings&) {}
  virtual void onLyricsBegin(const LyricsBeginFrame&) {}
  virtual void onLyricsLines(const LyricsLinesFrame&) {}
  virtual void onLyricsNone(uint32_t /*trackId*/) {}
  // v1.4 §12: the tempo of track `trackId` (beats per minute x100, 0 = unknown).
  virtual void onTempo(uint32_t /*trackId*/, uint16_t /*bpmX100*/) {}
  // v1.5 §13: the cover's colours, and feelings for some lyric lines.
  virtual void onCoverColors(const CoverColorsFrame&) {}
  virtual void onLyricsMoods(const LyricsMoodsFrame&) {}
  // v1.6 §14: switch off; one drawn lyric line starts / continues.
  virtual void onPowerOff() {}
  virtual void onLineArtBegin(const LineArtBeginFrame&) {}
  virtual void onLineArtData(const LineArtDataFrame&) {}
  // v1.2 §10.
  virtual void onUpdateMode(const UpdateModeFrame&) {}

  // v1.3 §11 shows. The receiver checks offsets, the window and the CRC-32 of what arrived;
  // the listener stores the bytes.
  // SHOW_BEGIN with a valid id and size: prepare storage. Ready, NoSpace, BadRequest, FlashError.
  virtual ShowStatus onShowBegin(const ShowBeginFrame&) { return ShowStatus::BadRequest; }
  // Store `len` bytes at `offset` (strictly sequential). false = flash error (aborts).
  virtual bool onShowData(uint32_t /*offset*/, const uint8_t* /*data*/, size_t /*len*/) { return false; }
  // All bytes arrived and their CRC-32 matches: check what's stored and keep it. Done, BadData,
  // FlashError.
  virtual ShowStatus onShowEnd(const ShowBeginFrame&) { return ShowStatus::FlashError; }
  // Drop a transfer that won't finish (a new SHOW_BEGIN, a bad chunk, a disconnect).
  virtual void onShowAbort() {}
  // Send SHOW_STATUS(status, received, id) to the phone.
  virtual void onShowStatus(ShowStatus, uint32_t /*received*/, const char* /*id*/) {}
  virtual void onShowDelete(const char* /*id*/) {}
  virtual void onSetScreensaver(const char* /*id*/, uint16_t /*delaySec*/) {}
  // v1.9 §17.
  virtual void onSetPicture(const char* /*id*/) {}
  // v1.10 §18: `frame` / `len` are the raw frame (valid during the call).
  virtual void onCoverMotion(const CoverMotionFrame&, const uint8_t* /*frame*/, size_t /*len*/) {}
};

class Receiver {
 public:
  struct Stats {
    uint32_t framesHandled = 0;
    uint32_t unknownFrames = 0;
    uint32_t malformedFrames = 0;
    uint32_t artCompleted = 0;
    uint32_t artFailed = 0;  // any non-OK status sent
    uint32_t ignoredArtFrames = 0;
  };

  explicit Receiver(ReceiverListener& listener) : listener_(listener) {}

  // `accepted` = the format announced in INFO (None rejects every ART_BEGIN).
  void configureArt(ArtFormat accepted, uint32_t maxBytes);

  // New connection / disconnect: drops reassembly and any transfer WITHOUT a status.
  void reset();

  void onPacket(const uint8_t* packet, size_t len);
  void onFrame(const uint8_t* frame, size_t len);

  // Abort an unfinished transfer; optionally reply ABORTED.
  void abortArt(bool notifyPeer);

  bool artInProgress() const { return art_.active; }
  bool showInProgress() const { return show_.active; }
  const Stats& stats() const { return stats_; }
  const Reassembler& reassembler() const { return reasm_; }

 private:
  struct ArtTransfer {
    bool active = false;
    bool overflow = false;
    ArtBeginFrame meta;
    uint8_t* buf = nullptr;
    uint32_t received = 0;
    Crc32 crc;
  };

  void handleArtBegin(const ArtBeginFrame& b);
  void handleArtChunk(const ArtChunkFrame& c);
  void handleArtEnd(uint32_t artId);
  void handleShowBegin(const ShowBeginFrame& b);
  void handleShowChunk(uint32_t offset, const uint8_t* data, size_t len);
  void handleShowEnd();
  void abortShow(ShowStatus why, bool notifyPeer);

  struct ShowTransfer {
    bool active = false;
    ShowBeginFrame meta;
    uint32_t received = 0;
    uint32_t acked = 0;  // last `received` reported in PROGRESS
    Crc32 crc;
  };
  ShowTransfer show_;
  void sendStatus(uint32_t artId, ArtStatus st);
  // Ids whose remaining frames must be ignored (aborted / rejected transfers). A small
  // ring: aborting the active id and answering an unknown id in the same step needs 2 slots.
  void ignore(uint32_t artId);
  bool ignored(uint32_t artId) const;
  void unignore(uint32_t artId);

  ReceiverListener& listener_;
  Reassembler reasm_;
  ArtTransfer art_;
  ArtFormat acceptedFormat_ = ArtFormat::Jpeg;
  uint32_t maxArtBytes_ = 0;
  static constexpr size_t kIgnoreSlots = 4;
  uint32_t ignoreIds_[kIgnoreSlots] = {};
  size_t ignoreCount_ = 0;  // entries in use, oldest first
  TrackInfo trackScratch_;  // kept off the (small) BLE task stack
  Stats stats_;
};

// ---------------------------------------------------------------------------
// Position extrapolation (§3.1): positionMs + (now - receivedAt) * rate / 1000 while
// PLAYING, clamped to [0, durationMs] when durationMs > 0. Wrap-safe for millis().
// ---------------------------------------------------------------------------
uint32_t extrapolatePositionMs(const PlaybackInfo& pb, uint32_t receivedAtMs, uint32_t nowMs,
                               uint32_t durationMs);

}  // namespace musiclink
