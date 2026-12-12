// Host unit tests for the portable MusicLink protocol layer.
// Every byte-level expectation comes from docs/protocol-vectors.json (via the generated
// vectors.h); hand-built frames are only used for error paths the vectors don't cover,
// and the helpers that build them are themselves checked against the vectors.
#include <algorithm>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

#include "MusicLinkProtocol.h"
#include "MusicLinkShows.h"
#include "vectors.h"

using namespace musiclink;
using Bytes = std::vector<uint8_t>;

// ---------------------------------------------------------------------------
// Tiny test harness
// ---------------------------------------------------------------------------
static int g_checks = 0;
static int g_failures = 0;

#define CHECK(cond)                                                             \
  do {                                                                          \
    ++g_checks;                                                                 \
    if (!(cond)) {                                                              \
      ++g_failures;                                                             \
      std::fprintf(stderr, "  FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond);    \
    }                                                                           \
  } while (0)

#define CHECK_EQ(a, b)                                                                     \
  do {                                                                                     \
    ++g_checks;                                                                            \
    const unsigned long long va_ = static_cast<unsigned long long>(a);                     \
    const unsigned long long vb_ = static_cast<unsigned long long>(b);                     \
    if (va_ != vb_) {                                                                      \
      ++g_failures;                                                                        \
      std::fprintf(stderr, "  FAIL %s:%d: %s == %s (0x%llx != 0x%llx)\n", __FILE__,       \
                   __LINE__, #a, #b, va_, vb_);                                            \
    }                                                                                      \
  } while (0)

#define CHECK_STR(a, b)                                                                    \
  do {                                                                                     \
    ++g_checks;                                                                            \
    if (std::strcmp((a), (b)) != 0) {                                                      \
      ++g_failures;                                                                        \
      std::fprintf(stderr, "  FAIL %s:%d: \"%s\" != \"%s\"\n", __FILE__, __LINE__, (a), (b)); \
    }                                                                                      \
  } while (0)

static std::string hex(const Bytes& b) {
  static const char* d = "0123456789abcdef";
  std::string s;
  for (uint8_t x : b) {
    s += d[x >> 4];
    s += d[x & 15];
  }
  return s;
}

#define CHECK_BYTES(a, b)                                                               \
  do {                                                                                  \
    ++g_checks;                                                                         \
    const Bytes ba_ = (a), bb_ = (b);                                                   \
    if (ba_ != bb_) {                                                                   \
      ++g_failures;                                                                     \
      std::fprintf(stderr, "  FAIL %s:%d: %s == %s\n    got      %s\n    expected %s\n", \
                   __FILE__, __LINE__, #a, #b, hex(ba_).c_str(), hex(bb_).c_str());     \
    }                                                                                   \
  } while (0)

struct TestCase {
  const char* name;
  void (*fn)();
};
static std::vector<TestCase>& registry() {
  static std::vector<TestCase> r;
  return r;
}
struct Registrar {
  Registrar(const char* n, void (*f)()) { registry().push_back({n, f}); }
};
#define TEST(name)                                \
  static void name();                             \
  static Registrar registrar_##name(#name, name); \
  static void name()

// ---------------------------------------------------------------------------
// Vector access
// ---------------------------------------------------------------------------
static const char* vecOrNull(const std::string& key) {
  for (unsigned i = 0; i < kVectorCount; ++i)
    if (key == kVectors[i].key) return kVectors[i].value;
  return nullptr;
}
static std::string V(const std::string& key) {
  const char* v = vecOrNull(key);
  if (v == nullptr) {
    std::fprintf(stderr, "missing vector key '%s'\n", key.c_str());
    std::exit(2);
  }
  return v;
}
static Bytes fromHex(const std::string& h) {
  Bytes out;
  auto nib = [](char c) -> int {
    if (c >= '0' && c <= '9') return c - '0';
    if (c >= 'a' && c <= 'f') return c - 'a' + 10;
    if (c >= 'A' && c <= 'F') return c - 'A' + 10;
    std::fprintf(stderr, "bad hex digit\n");
    std::exit(2);
  };
  for (size_t i = 0; i + 1 < h.size(); i += 2) out.push_back(static_cast<uint8_t>(nib(h[i]) << 4 | nib(h[i + 1])));
  return out;
}
static Bytes VB(const std::string& key) { return fromHex(V(key)); }
static Bytes frameVec(const std::string& name) { return VB("frames." + name); }
static std::vector<Bytes> VList(const std::string& key) {
  std::vector<Bytes> out;
  for (int i = 0;; ++i) {
    const char* v = vecOrNull(key + "." + std::to_string(i));
    if (v == nullptr) break;
    out.push_back(fromHex(v));
  }
  return out;
}
static std::vector<std::string> VStrList(const std::string& key) {
  std::vector<std::string> out;
  for (int i = 0;; ++i) {
    const char* v = vecOrNull(key + "." + std::to_string(i));
    if (v == nullptr) break;
    out.push_back(v);
  }
  return out;
}
static uint32_t VU32(const std::string& key) { return static_cast<uint32_t>(std::strtoul(V(key).c_str(), nullptr, 16)); }

// ---------------------------------------------------------------------------
// Phone-side encoders (test helpers; validated against the vectors below)
// ---------------------------------------------------------------------------
static void put16(Bytes& b, uint16_t v) {
  b.push_back(v & 0xFF);
  b.push_back(v >> 8);
}
static void put32(Bytes& b, uint32_t v) {
  for (int i = 0; i < 4; ++i) b.push_back((v >> (8 * i)) & 0xFF);
}
static void putStr(Bytes& b, const std::string& s) {
  b.push_back(static_cast<uint8_t>(s.size()));
  b.insert(b.end(), s.begin(), s.end());
}
static Bytes mkHello(uint8_t v = 1, uint8_t flags = 0) { return {0x01, v, flags}; }
static Bytes mkTrack(uint32_t id, uint32_t dur, const std::string& t, const std::string& ar, const std::string& al,
                     const std::string& src) {
  Bytes b{0x10};
  put32(b, id);
  put32(b, dur);
  putStr(b, t);
  putStr(b, ar);
  putStr(b, al);
  putStr(b, src);
  return b;
}
static Bytes mkPlayback(uint8_t st, uint32_t pos, uint16_t rate, uint8_t actions) {
  Bytes b{0x11, st};
  put32(b, pos);
  put16(b, rate);
  b.push_back(actions);
  return b;
}
static Bytes mkArtBegin(uint32_t artId, uint32_t tid, uint8_t fmt, uint16_t w, uint16_t h, uint32_t size, uint32_t crc) {
  Bytes b{0x20};
  put32(b, artId);
  put32(b, tid);
  b.push_back(fmt);
  put16(b, w);
  put16(b, h);
  put32(b, size);
  put32(b, crc);
  return b;
}
static Bytes mkArtChunk(uint32_t artId, uint32_t off, const Bytes& data) {
  Bytes b{0x21};
  put32(b, artId);
  put32(b, off);
  b.insert(b.end(), data.begin(), data.end());
  return b;
}
static Bytes mkArtEnd(uint32_t artId) {
  Bytes b{0x22};
  put32(b, artId);
  return b;
}
static Bytes mkArtClear(uint32_t tid) {
  Bytes b{0x23};
  put32(b, tid);
  return b;
}

static std::vector<Bytes> packetize(const Bytes& frame, uint16_t mtu, Packetizer& p) {
  std::vector<Bytes> out;
  p.send(frame.data(), frame.size(), mtu, [&](const uint8_t* d, size_t n) {
    out.emplace_back(d, d + n);
    return true;
  });
  return out;
}

// Records everything the Receiver reports.
struct Recorder : ReceiverListener {
  std::vector<std::string> events;
  HelloFrame hello;
  TrackInfo track;
  PlaybackInfo playback;
  ArtBeginFrame artMeta;
  Bytes artData;
  std::vector<std::pair<uint32_t, ArtStatus>> statuses;
  uint32_t clearedTrack = 0;
  int gaps = 0;
  bool provideBuffer = true;
  std::vector<uint8_t> buffer = std::vector<uint8_t>(4096, 0xEE);

  void onHello(const HelloFrame& h) override {
    hello = h;
    events.push_back("hello");
  }
  void onTrack(const TrackInfo& t) override {
    track = t;
    events.push_back("track");
  }
  void onPlayback(const PlaybackInfo& p) override {
    playback = p;
    events.push_back("playback");
  }
  void onArtCleared(uint32_t tid) override {
    clearedTrack = tid;
    events.push_back("art_clear");
  }
  void onSessionCleared() override { events.push_back("session_clear"); }
  void onSequenceGap() override {
    ++gaps;
    events.push_back("gap");
  }
  uint8_t* onArtBufferRequest(const ArtBeginFrame& b) override {
    events.push_back("art_buffer");
    if (!provideBuffer || b.size > buffer.size()) return nullptr;
    return buffer.data();
  }
  void onArtComplete(const ArtBeginFrame& b, const uint8_t* data) override {
    artMeta = b;
    artData.assign(data, data + b.size);
    events.push_back("art_complete");
  }
  DisplaySettings display;
  LyricsBeginFrame lyricsBegin;
  std::vector<std::pair<uint32_t, std::string>> lyricLines;
  uint32_t lyricsNoneTrack = 0;
  void onSetDisplay(const DisplaySettings& d) override {
    display = d;
    events.push_back("set_display");
  }
  void onLyricsBegin(const LyricsBeginFrame& b) override {
    lyricsBegin = b;
    events.push_back("lyrics_begin");
  }
  void onLyricsLines(const LyricsLinesFrame& f) override {
    size_t pos = 0;
    uint32_t start = 0;
    const char* t = nullptr;
    uint8_t n = 0;
    while (nextLyricsLine(f, pos, start, t, n)) lyricLines.emplace_back(start, std::string(t, n));
    events.push_back("lyrics_lines");
  }
  void onLyricsNone(uint32_t tid) override {
    lyricsNoneTrack = tid;
    events.push_back("lyrics_none");
  }
  UpdateModeFrame update;
  void onUpdateMode(const UpdateModeFrame& u) override {
    update = u;
    events.push_back(u.valid ? "update_mode" : "update_mode_bad");
  }
  void onArtStatus(uint32_t id, ArtStatus st) override {
    statuses.emplace_back(id, st);
    events.push_back(std::string("status:") + toString(st));
  }
  // v1.3 shows: a RAM "flash" behind the listener
  ShowStatus showBeginAnswer = ShowStatus::Ready;
  bool showDataOk = true;
  Bytes showData;
  ShowBeginFrame showMeta;
  std::vector<std::pair<ShowStatus, uint32_t>> showStatuses;
  std::string deleted, screensaverId;
  uint16_t screensaverDelay = 0;
  ShowStatus onShowBegin(const ShowBeginFrame& b) override {
    showMeta = b;
    showData.clear();
    events.push_back("show_begin");
    return showBeginAnswer;
  }
  bool onShowData(uint32_t offset, const uint8_t* data, size_t len) override {
    if (!showDataOk || offset != showData.size()) return false;
    showData.insert(showData.end(), data, data + len);
    return true;
  }
  ShowStatus onShowEnd(const ShowBeginFrame&) override {
    events.push_back("show_end");
    return ShowStatus::Done;
  }
  void onShowAbort() override { events.push_back("show_abort"); }
  void onShowStatus(ShowStatus st, uint32_t received, const char*) override {
    showStatuses.emplace_back(st, received);
    events.push_back(std::string("show:") + toString(st));
  }
  void onShowDelete(const char* id) override {
    deleted = id;
    events.push_back("show_delete");
  }
  void onSetScreensaver(const char* id, uint16_t d) override {
    screensaverId = id;
    screensaverDelay = d;
    events.push_back("set_screensaver");
  }
  uint32_t tempoTrack = 0;
  uint16_t tempoBpm = 0;
  void onTempo(uint32_t tid, uint16_t bpm) override {
    tempoTrack = tid;
    tempoBpm = bpm;
    events.push_back("tempo");
  }
  CoverColorsFrame colors;
  void onCoverColors(const CoverColorsFrame& c) override {
    colors = c;
    events.push_back("cover_colors");
  }
  uint32_t moodsTrack = 0;
  uint16_t moodsFirst = 0;
  std::vector<uint8_t> moods;
  void onLyricsMoods(const LyricsMoodsFrame& m) override {
    moodsTrack = m.trackId;
    moodsFirst = m.first;
    moods.assign(m.moods, m.moods + m.count);
    events.push_back("lyrics_moods");
  }
  void onPowerOff() override { events.push_back("power_off"); }
  LineArtBeginFrame lineArt;
  size_t lineArtBytes = 0;
  void onLineArtBegin(const LineArtBeginFrame& f) override {
    lineArt = f;
    events.push_back("line_art_begin");
  }
  void onLineArtData(const LineArtDataFrame& d) override {
    lineArtBytes += d.length;
    events.push_back("line_art_data");
  }
};

static void feedFrames(Receiver& rx, const std::vector<Bytes>& frames) {
  for (const Bytes& f : frames) rx.onFrame(f.data(), f.size());
}

// ---------------------------------------------------------------------------
// CRC / ids / UTF-8
// ---------------------------------------------------------------------------
TEST(crc32_check_value) {
  const std::string in = V("crc32_check.input_ascii");
  CHECK_EQ(crc32(in.data(), in.size()), VU32("crc32_check.crc32"));
  CHECK_EQ(crc32(in.data(), in.size()), 0xCBF43926u);
  CHECK_EQ(crc32(nullptr, 0), 0u);
}

TEST(crc32_incremental_matches_oneshot) {
  const Bytes art = VB("art_payload_hex");
  CHECK_EQ(crc32(art.data(), art.size()), VU32("art_payload_crc32"));
  for (size_t split = 0; split <= art.size(); ++split) {
    Crc32 c;
    c.update(art.data(), split);
    c.update(art.data() + split, art.size() - split);
    CHECK_EQ(c.value(), VU32("art_payload_crc32"));
  }
}

TEST(track_id_vector) {
  CHECK_EQ(computeTrackId(V("track_id.title").c_str(), V("track_id.artist").c_str(), V("track_id.album").c_str()),
           VU32("track_id.id"));
}

TEST(utf8_truncation) {
  CHECK_EQ(utf8TruncatedLength("hello", 10), 5u);
  CHECK_EQ(utf8TruncatedLength("hello", 3), 3u);
  CHECK_EQ(utf8TruncatedLength("Beyonc\xc3\xa9", 8), 8u);
  CHECK_EQ(utf8TruncatedLength("Beyonc\xc3\xa9", 7), 6u);  // never split the 2-byte 'é'
  CHECK_EQ(utf8TruncatedLength("\xe6\x97\xa5\xe6\x9c\xac", 5), 3u);  // "日本": keep only 日
  CHECK_EQ(utf8TruncatedLength("\xe6\x97\xa5", 2), 0u);
  CHECK_EQ(utf8TruncatedLength("\xf0\x9f\x8e\xb5x", 4), 4u);  // 🎵 fits exactly
  CHECK_EQ(utf8TruncatedLength("\xf0\x9f\x8e\xb5x", 3), 0u);
}

// ---------------------------------------------------------------------------
// Test helpers vs. vectors (so error-path tests build valid frames)
// ---------------------------------------------------------------------------
TEST(test_encoders_match_vectors) {
  const uint32_t tid = VU32("track_id.id");
  CHECK_BYTES(mkHello(), frameVec("hello"));
  CHECK_BYTES(mkTrack(tid, 200040, "Blinding Lights", "The Weeknd", "After Hours", "Apple Music"), frameVec("track"));
  CHECK_BYTES(mkPlayback(1, 61500, 1000, 0x1F), frameVec("playback_playing"));
  CHECK_BYTES(mkPlayback(2, 61500, 0, 0x1D), frameVec("playback_paused"));
  const Bytes art = VB("art_payload_hex");
  CHECK_BYTES(mkArtBegin(7, tid, 1, 240, 240, static_cast<uint32_t>(art.size()), VU32("art_payload_crc32")),
              frameVec("art_begin"));
  CHECK_BYTES(mkArtChunk(7, 0, Bytes(art.begin(), art.begin() + 24)), frameVec("art_chunk_0"));
  CHECK_BYTES(mkArtChunk(7, 24, Bytes(art.begin() + 24, art.end())), frameVec("art_chunk_1"));
  CHECK_BYTES(mkArtEnd(7), frameVec("art_end"));
  CHECK_BYTES(mkArtClear(tid), frameVec("art_clear"));
}

// ---------------------------------------------------------------------------
// Parsers
// ---------------------------------------------------------------------------
TEST(parse_hello) {
  const Bytes f = frameVec("hello");
  HelloFrame h;
  CHECK(parseHello(f.data(), f.size(), h));
  CHECK_EQ(h.protocolVersion, 1);
  CHECK_EQ(h.flags, 0);
}

TEST(parse_track) {
  const Bytes f = frameVec("track");
  TrackInfo t;
  CHECK(parseTrack(f.data(), f.size(), t));
  CHECK_EQ(t.id, VU32("track_id.id"));
  CHECK_EQ(t.durationMs, 200040u);
  CHECK_STR(t.title, "Blinding Lights");
  CHECK_STR(t.artist, "The Weeknd");
  CHECK_STR(t.album, "After Hours");
  CHECK_STR(t.source, "Apple Music");
}

TEST(parse_track_unicode) {
  const Bytes f = frameVec("track_unicode");
  TrackInfo t;
  CHECK(parseTrack(f.data(), f.size(), t));
  CHECK_EQ(t.durationMs, 1000u);
  CHECK_STR(t.title, "Caf\xc3\xa9 del Mar");
  CHECK_STR(t.artist, "Beyonc\xc3\xa9");
  CHECK_STR(t.album, "\xe6\x97\xa5\xe6\x9c\xac");
  CHECK_STR(t.source, "Apple Music");
  CHECK_EQ(t.id, computeTrackId(t.title, t.artist, t.album));
}

TEST(parse_track_max_length_strings) {
  const std::string s255(255, 'x');
  const Bytes f = mkTrack(1, 2, s255, s255, s255, s255);
  TrackInfo t;
  CHECK(parseTrack(f.data(), f.size(), t));
  CHECK_EQ(std::strlen(t.title), 255u);
  CHECK_EQ(std::strlen(t.source), 255u);
  CHECK(f.size() <= kMaxFrameSize);
}

TEST(parse_playback) {
  PlaybackInfo p;
  Bytes f = frameVec("playback_playing");
  CHECK(parsePlayback(f.data(), f.size(), p));
  CHECK(p.state == PlayState::Playing);
  CHECK_EQ(p.positionMs, 61500u);
  CHECK_EQ(p.rate, 1000u);
  CHECK_EQ(p.actions, 0x1Fu);
  CHECK(p.can(kActionSeek) && p.can(kActionPlay) && p.can(kActionPause) && p.can(kActionNext) && p.can(kActionPrevious));
  f = frameVec("playback_paused");
  CHECK(parsePlayback(f.data(), f.size(), p));
  CHECK(p.state == PlayState::Paused);
  CHECK_EQ(p.rate, 0u);
  CHECK(!p.can(kActionPause));
}

TEST(parse_art_frames) {
  const Bytes art = VB("art_payload_hex");
  ArtBeginFrame b;
  Bytes f = frameVec("art_begin");
  CHECK(parseArtBegin(f.data(), f.size(), b));
  CHECK_EQ(b.artId, 7u);
  CHECK_EQ(b.trackId, VU32("track_id.id"));
  CHECK_EQ(b.format, 1u);
  CHECK_EQ(b.width, 240u);
  CHECK_EQ(b.height, 240u);
  CHECK_EQ(b.size, art.size());
  CHECK_EQ(b.crc32, VU32("art_payload_crc32"));

  ArtChunkFrame c;
  f = frameVec("art_chunk_1");
  CHECK(parseArtChunk(f.data(), f.size(), c));
  CHECK_EQ(c.artId, 7u);
  CHECK_EQ(c.offset, 24u);
  CHECK_BYTES(Bytes(c.data, c.data + c.length), Bytes(art.begin() + 24, art.end()));

  uint32_t id = 0;
  f = frameVec("art_end");
  CHECK(parseArtEnd(f.data(), f.size(), id));
  CHECK_EQ(id, 7u);
  f = frameVec("art_clear");
  CHECK(parseArtClear(f.data(), f.size(), id));
  CHECK_EQ(id, VU32("track_id.id"));
  f = frameVec("session_clear");
  CHECK(parseSessionClear(f.data(), f.size()));
}

TEST(parsers_reject_short_frames) {
  const char* names[] = {"hello", "track", "track_unicode", "playback_playing", "art_begin", "art_chunk_0", "art_end", "art_clear"};
  for (const char* n : names) {
    const Bytes full = frameVec(n);
    // ART_CHUNK's data is variable; its fixed part is 9 bytes.
    const size_t minLen = std::string(n) == "art_chunk_0" ? 9 : full.size();
    for (size_t len = 0; len < minLen; ++len) {
      HelloFrame h;
      TrackInfo t;
      PlaybackInfo p;
      ArtBeginFrame b;
      ArtChunkFrame c;
      uint32_t u = 0;
      bool ok = parseHello(full.data(), len, h) || parseTrack(full.data(), len, t) || parsePlayback(full.data(), len, p) ||
                parseArtBegin(full.data(), len, b) || parseArtChunk(full.data(), len, c) ||
                parseArtEnd(full.data(), len, u) || parseArtClear(full.data(), len, u);
      if (ok) std::fprintf(stderr, "    accepted %s truncated to %zu bytes\n", n, len);
      CHECK(!ok);
    }
  }
  CHECK(!parseSessionClear(nullptr, 0));
}

TEST(parsers_reject_wrong_type) {
  const Bytes f = frameVec("art_end");
  HelloFrame h;
  uint32_t u = 0;
  CHECK(!parseHello(f.data(), f.size(), h));
  CHECK(!parseArtClear(f.data(), f.size(), u));
}

TEST(parsers_ignore_trailing_bytes) {
  const Bytes extra = {0xDE, 0xAD, 0xBE, 0xEF};
  auto ext = [&](const char* n) {
    Bytes b = frameVec(n);
    b.insert(b.end(), extra.begin(), extra.end());
    return b;
  };
  HelloFrame h;
  Bytes f = ext("hello");
  CHECK(parseHello(f.data(), f.size(), h) && h.protocolVersion == 1);
  TrackInfo t;
  f = ext("track");
  CHECK(parseTrack(f.data(), f.size(), t));
  CHECK_STR(t.source, "Apple Music");
  PlaybackInfo p;
  f = ext("playback_playing");
  CHECK(parsePlayback(f.data(), f.size(), p) && p.positionMs == 61500u && p.actions == 0x1F);
  ArtBeginFrame b;
  f = ext("art_begin");
  CHECK(parseArtBegin(f.data(), f.size(), b) && b.crc32 == VU32("art_payload_crc32"));
  uint32_t u = 0;
  f = ext("art_end");
  CHECK(parseArtEnd(f.data(), f.size(), u) && u == 7u);
  f = ext("art_clear");
  CHECK(parseArtClear(f.data(), f.size(), u) && u == VU32("track_id.id"));
  f = ext("session_clear");
  CHECK(parseSessionClear(f.data(), f.size()));
}

TEST(parse_failure_leaves_output_untouched) {
  Bytes f = frameVec("track");
  f.pop_back();  // last string now overruns the frame
  TrackInfo t;
  std::strcpy(t.title, "keep");
  t.id = 42;
  CHECK(!parseTrack(f.data(), f.size(), t));
  CHECK_STR(t.title, "keep");
  CHECK_EQ(t.id, 42u);
}

// ---------------------------------------------------------------------------
// Encoders
// ---------------------------------------------------------------------------
TEST(encode_device_frames) {
  uint8_t buf[16];
  auto enc = [&](size_t n) { return Bytes(buf, buf + n); };
  CHECK_BYTES(enc(encodeCommand(buf, sizeof buf, Command::Toggle)), frameVec("command_toggle"));
  CHECK_BYTES(enc(encodeCommand(buf, sizeof buf, Command::Next)), frameVec("command_next"));
  CHECK_BYTES(enc(encodeCommand(buf, sizeof buf, Command::Previous)), frameVec("command_previous"));
  CHECK_BYTES(enc(encodeCommand(buf, sizeof buf, Command::SeekTo, 90000)), frameVec("command_seek"));
  CHECK_BYTES(enc(encodeArtStatus(buf, sizeof buf, 7, ArtStatus::Ok)), frameVec("art_status_ok"));
  CHECK_BYTES(enc(encodeArtStatus(buf, sizeof buf, 7, ArtStatus::CrcMismatch)), frameVec("art_status_crc"));
  CHECK_BYTES(enc(encodeSyncRequest(buf, sizeof buf)), frameVec("sync_request"));
  // negative arg is two's complement little-endian
  CHECK_BYTES(enc(encodeCommand(buf, sizeof buf, Command::SeekTo, -1)), Bytes({0x80, 0x06, 0xFF, 0xFF, 0xFF, 0xFF}));
  CHECK_EQ(encodeCommand(buf, 5, Command::Play), 0u);
  CHECK_EQ(encodeArtStatus(buf, 5, 1, ArtStatus::Ok), 0u);
  CHECK_EQ(encodeSyncRequest(buf, 0), 0u);
}

TEST(encode_info) {
  DeviceInfo info;
  info.artFormat = ArtFormat::Jpeg;
  info.artWidth = 240;
  info.artHeight = 240;
  info.maxArtBytes = 32768;
  info.features = kFeatureDisplay | kFeatureControls;
  info.jpegQuality = 0;
  info.firmwareName = "MusicLink ESP32 1.0";
  uint8_t buf[kMaxInfoSize];
  const size_t n = encodeInfo(buf, sizeof buf, info);
  CHECK_BYTES(Bytes(buf, buf + n), VB("info_example"));
  CHECK_EQ(buf[0], static_cast<unsigned>(V("protocol_version")[0] - '0'));
  CHECK_EQ(encodeInfo(buf, n - 1, info), 0u);

  // Long UTF-8 name: truncated to <= 255 bytes on a code point boundary.
  std::string longName;
  for (int i = 0; i < 100; ++i) longName += "\xc3\xa9";  // 200 bytes
  longName += "\xe6\x97\xa5\xe6\x97\xa5\xe6\x97\xa5\xe6\x97\xa5\xe6\x97\xa5\xe6\x97\xa5\xe6\x97\xa5\xe6\x97\xa5"
              "\xe6\x97\xa5\xe6\x97\xa5\xe6\x97\xa5\xe6\x97\xa5\xe6\x97\xa5\xe6\x97\xa5\xe6\x97\xa5\xe6\x97\xa5"
              "\xe6\x97\xa5\xe6\x97\xa5\xe6\x97\xa5";  // +57 bytes = 257
  info.firmwareName = longName.c_str();
  const size_t m = encodeInfo(buf, sizeof buf, info);
  CHECK_EQ(buf[12], 254u);  // 200 + 18*3; the 19th 日 would end at 257
  CHECK_EQ(m, 13u + 254u);
}

// ---------------------------------------------------------------------------
// Packetizer
// ---------------------------------------------------------------------------
TEST(packetize_mtu23_track) {
  Packetizer p;
  CHECK_EQ(maxPacketSize(23), 20u);
  const auto pk = packetize(frameVec("track"), 23, p);
  const auto exp = VList("packetize_mtu23_track");
  CHECK_EQ(pk.size(), exp.size());
  for (size_t i = 0; i < pk.size() && i < exp.size(); ++i) CHECK_BYTES(pk[i], exp[i]);
  CHECK_EQ(p.nextSeq(), exp.size() & kSeqMask);
}

TEST(packetize_mtu517_track_seq5) {
  Packetizer p;
  p.reset(5);
  const auto pk = packetize(frameVec("track"), 517, p);
  const auto exp = VList("packetize_mtu517_track");
  CHECK_EQ(pk.size(), exp.size());
  for (size_t i = 0; i < pk.size() && i < exp.size(); ++i) CHECK_BYTES(pk[i], exp[i]);
  CHECK_EQ(p.nextSeq(), 6u);
}

TEST(packetize_session_mtu23) {
  Packetizer p;
  std::vector<Bytes> all;
  for (const std::string& name : VStrList("session_mtu23.frames")) {
    for (Bytes& pkt : packetize(frameVec(name), 23, p)) all.push_back(pkt);
  }
  const auto exp = VList("session_mtu23.packets");
  CHECK_EQ(all.size(), exp.size());
  for (size_t i = 0; i < all.size() && i < exp.size(); ++i) CHECK_BYTES(all[i], exp[i]);
}

TEST(packetize_caps_at_512_bytes) {
  CHECK_EQ(maxPacketSize(517), 512u);
  CHECK_EQ(maxPacketSize(515), 512u);
  CHECK_EQ(maxPacketSize(514), 511u);
  CHECK_EQ(maxPacketSize(10), 20u);  // below the BLE minimum: treat as 23
  Bytes frame(1500);
  for (size_t i = 0; i < frame.size(); ++i) frame[i] = static_cast<uint8_t>(i * 7);
  Packetizer p;
  const auto pk = packetize(frame, 517, p);
  CHECK_EQ(pk.size(), 3u);  // 511 + 511 + 478
  CHECK_EQ(pk[0].size(), 512u);
  CHECK_EQ(pk[1].size(), 512u);
  CHECK_EQ(pk[2].size(), 1500u - 2 * 511u + 1u);
  CHECK_EQ(pk[0][0], 0x80u);
  CHECK_EQ(pk[1][0], 0x01u);
  CHECK_EQ(pk[2][0], 0x42u);
}

TEST(packetize_seq_wraps_and_failure_keeps_seq) {
  Packetizer p;
  p.reset(62);
  const Bytes f = frameVec("hello");
  auto a = packetize(f, 23, p);
  auto b = packetize(f, 23, p);
  auto c = packetize(f, 23, p);
  CHECK_EQ(a[0][0], 0xC0u | 62u);
  CHECK_EQ(b[0][0], 0xC0u | 63u);
  CHECK_EQ(c[0][0], 0xC0u | 0u);
  int calls = 0;
  const bool ok = p.send(f.data(), f.size(), 23, [&](const uint8_t*, size_t) {
    ++calls;
    return false;
  });
  CHECK(!ok);
  CHECK_EQ(calls, 1);
  CHECK_EQ(p.nextSeq(), 1u);  // refused packet did not consume its SEQ
}

// ---------------------------------------------------------------------------
// Reassembler
// ---------------------------------------------------------------------------
static std::vector<Bytes> reassembleAll(Reassembler& r, const std::vector<Bytes>& packets) {
  std::vector<Bytes> frames;
  for (const Bytes& p : packets) {
    if (r.push(p.data(), p.size()) == Reassembler::Result::FrameReady)
      frames.emplace_back(r.frame(), r.frame() + r.frameLength());
  }
  return frames;
}

TEST(reassemble_session_mtu23) {
  Reassembler r;
  r.reset();
  const auto frames = reassembleAll(r, VList("session_mtu23.packets"));
  const auto names = VStrList("session_mtu23.frames");
  CHECK_EQ(frames.size(), names.size());
  for (size_t i = 0; i < frames.size() && i < names.size(); ++i) CHECK_BYTES(frames[i], frameVec(names[i]));
  CHECK(!r.takeSeqGap());
  CHECK_EQ(r.stats().seqGaps, 0u);
}

TEST(reassemble_mtu517_single_packet) {
  Reassembler r;
  r.reset();
  // The vector starts at SEQ 5: a fresh receiver expects 0, so this is a gap, but a
  // START packet is still accepted and becomes the new baseline.
  const auto frames = reassembleAll(r, VList("packetize_mtu517_track"));
  CHECK_EQ(frames.size(), 1u);
  if (!frames.empty()) CHECK_BYTES(frames[0], frameVec("track"));
  CHECK(r.takeSeqGap());
  CHECK(!r.takeSeqGap());
  CHECK_EQ(r.expectedSeq(), 6u);
}

TEST(reassemble_start_discards_partial) {
  Reassembler r;
  r.reset();
  const auto track = VList("packetize_mtu23_track");  // seq 0..3
  r.push(track[0].data(), track[0].size());
  r.push(track[1].data(), track[1].size());
  CHECK(r.inProgress());
  // A new START (seq 2, correct) replaces the partial TRACK frame.
  Bytes hello = {0xC2, 0x01, 0x01, 0x00};
  CHECK(r.push(hello.data(), hello.size()) == Reassembler::Result::FrameReady);
  CHECK_BYTES(Bytes(r.frame(), r.frame() + r.frameLength()), frameVec("hello"));
  CHECK(!r.takeSeqGap());
}

TEST(reassemble_orphan_continuation_dropped) {
  Reassembler r;
  r.reset();
  Bytes orphan = {0x40, 0x01, 0x02};  // END, no START, seq 0 (expected)
  CHECK(r.push(orphan.data(), orphan.size()) == Reassembler::Result::Dropped);
  CHECK_EQ(r.stats().orphanPackets, 1u);
  CHECK(!r.takeSeqGap());
  Bytes hello = {0xC1, 0x01, 0x01, 0x00};
  CHECK(r.push(hello.data(), hello.size()) == Reassembler::Result::FrameReady);
}

TEST(reassemble_seq_gap_mid_frame) {
  Reassembler r;
  r.reset();
  const auto pk = VList("session_mtu23.packets");
  // hello (0), track packets 1..4; lose packet #2.
  CHECK(r.push(pk[0].data(), pk[0].size()) == Reassembler::Result::FrameReady);
  CHECK(r.push(pk[1].data(), pk[1].size()) == Reassembler::Result::Pending);
  CHECK(r.push(pk[3].data(), pk[3].size()) == Reassembler::Result::Dropped);
  CHECK(r.takeSeqGap());
  CHECK(!r.inProgress());
  CHECK(r.push(pk[4].data(), pk[4].size()) == Reassembler::Result::Dropped);  // orphan END
  CHECK(!r.takeSeqGap());  // one loss -> one gap report
  // Next frame (playback, seq 5) is in sequence again.
  CHECK(r.push(pk[5].data(), pk[5].size()) == Reassembler::Result::FrameReady);
  CHECK_BYTES(Bytes(r.frame(), r.frame() + r.frameLength()), frameVec("playback_playing"));
  CHECK(!r.takeSeqGap());
  CHECK_EQ(r.stats().seqGaps, 1u);
}

TEST(reassemble_seq_gap_on_start_adopts_seq) {
  Reassembler r;
  r.reset();
  const auto pk = VList("session_mtu23.packets");
  r.push(pk[0].data(), pk[0].size());
  // Lose the whole TRACK frame (seq 1..4): PLAYBACK arrives with seq 5.
  CHECK(r.push(pk[5].data(), pk[5].size()) == Reassembler::Result::FrameReady);
  CHECK(r.takeSeqGap());
  CHECK_EQ(r.expectedSeq(), 6u);
  CHECK(r.push(pk[6].data(), pk[6].size()) == Reassembler::Result::Pending);
  CHECK(r.push(pk[7].data(), pk[7].size()) == Reassembler::Result::FrameReady);
  CHECK_BYTES(Bytes(r.frame(), r.frame() + r.frameLength()), frameVec("art_begin"));
  CHECK(!r.takeSeqGap());
}

TEST(reassemble_seq_wrap) {
  Reassembler r;
  r.reset();
  Packetizer p;
  int frames = 0;
  for (int i = 0; i < 200; ++i) {  // > 3 wraps of the 6-bit counter
    for (const Bytes& pkt : packetize(frameVec("track"), 23, p))
      if (r.push(pkt.data(), pkt.size()) == Reassembler::Result::FrameReady) ++frames;
  }
  CHECK_EQ(frames, 200);
  CHECK(!r.takeSeqGap());
}

TEST(reassemble_frame_size_limit) {
  Packetizer p;
  Reassembler r;
  r.reset();
  Bytes ok(kMaxFrameSize, 0x99);
  ok[0] = 0x7E;  // unknown type, irrelevant here
  int ready = 0;
  for (const Bytes& pkt : packetize(ok, 517, p))
    if (r.push(pkt.data(), pkt.size()) == Reassembler::Result::FrameReady) ++ready;
  CHECK_EQ(ready, 1);
  CHECK_EQ(r.frameLength(), kMaxFrameSize);

  Bytes big(kMaxFrameSize + 1, 0x55);
  ready = 0;
  for (const Bytes& pkt : packetize(big, 517, p))
    if (r.push(pkt.data(), pkt.size()) == Reassembler::Result::FrameReady) ++ready;
  CHECK_EQ(ready, 0);
  CHECK_EQ(r.stats().oversizeFrames, 1u);
  CHECK(!r.takeSeqGap());
  // Receiver recovers on the next frame.
  for (const Bytes& pkt : packetize(frameVec("hello"), 517, p))
    if (r.push(pkt.data(), pkt.size()) == Reassembler::Result::FrameReady) ++ready;
  CHECK_EQ(ready, 1);
}

TEST(reassemble_empty_packet_ignored) {
  Reassembler r;
  r.reset();
  CHECK(r.push(nullptr, 0) == Reassembler::Result::Dropped);
  Bytes emptyFrame = {0xC0};
  CHECK(r.push(emptyFrame.data(), emptyFrame.size()) == Reassembler::Result::Dropped);
  Bytes hello = {0xC1, 0x01, 0x01, 0x00};
  CHECK(r.push(hello.data(), hello.size()) == Reassembler::Result::FrameReady);
  CHECK(!r.takeSeqGap());
}

// ---------------------------------------------------------------------------
// Receiver end to end
// ---------------------------------------------------------------------------
TEST(receiver_session_mtu23_end_to_end) {
  Recorder rec;
  Receiver rx(rec);
  rx.configureArt(ArtFormat::Jpeg, 32768);
  rx.reset();
  for (const Bytes& p : VList("session_mtu23.packets")) rx.onPacket(p.data(), p.size());

  const std::vector<std::string> expected = {"hello", "track", "playback", "art_buffer", "art_complete", "status:OK"};
  CHECK(rec.events == expected);
  CHECK_EQ(rec.hello.protocolVersion, 1u);
  CHECK_STR(rec.track.title, "Blinding Lights");
  CHECK_STR(rec.track.artist, "The Weeknd");
  CHECK(rec.playback.state == PlayState::Playing);
  CHECK_EQ(rec.playback.positionMs, 61500u);
  CHECK_BYTES(rec.artData, VB("art_payload_hex"));
  CHECK_EQ(rec.artMeta.trackId, VU32("track_id.id"));
  CHECK_EQ(rec.artMeta.width, 240u);
  CHECK_EQ(rec.statuses.size(), 1u);
  // The status the device would notify is exactly the art_status_ok vector.
  uint8_t buf[8];
  const size_t n = encodeArtStatus(buf, sizeof buf, rec.statuses[0].first, rec.statuses[0].second);
  CHECK_BYTES(Bytes(buf, buf + n), frameVec("art_status_ok"));
  CHECK(!rx.artInProgress());
  CHECK_EQ(rx.stats().artCompleted, 1u);
}

TEST(receiver_crc_mismatch) {
  Recorder rec;
  Receiver rx(rec);
  rx.configureArt(ArtFormat::Jpeg, 32768);
  Bytes chunk1 = frameVec("art_chunk_1");
  chunk1.back() ^= 0x01;
  feedFrames(rx, {frameVec("art_begin"), frameVec("art_chunk_0"), chunk1, frameVec("art_end")});
  CHECK_EQ(rec.statuses.size(), 1u);
  uint8_t buf[8];
  const size_t n = encodeArtStatus(buf, sizeof buf, rec.statuses[0].first, rec.statuses[0].second);
  CHECK_BYTES(Bytes(buf, buf + n), frameVec("art_status_crc"));
  CHECK(rec.artData.empty());
}

TEST(receiver_size_mismatch_is_crc_mismatch) {
  Recorder rec;
  Receiver rx(rec);
  rx.configureArt(ArtFormat::Jpeg, 32768);
  // END after only the first chunk
  feedFrames(rx, {frameVec("art_begin"), frameVec("art_chunk_0"), frameVec("art_end")});
  CHECK_EQ(rec.statuses.size(), 1u);
  CHECK(rec.statuses[0].second == ArtStatus::CrcMismatch);
  // More data than announced
  rec.statuses.clear();
  const Bytes art = VB("art_payload_hex");
  feedFrames(rx, {mkArtBegin(8, 1, 1, 10, 10, 30, crc32(art.data(), 30)), mkArtChunk(8, 0, art),
                  mkArtEnd(8)});
  CHECK_EQ(rec.statuses.size(), 1u);
  CHECK(rec.statuses[0] == std::make_pair(8u, ArtStatus::CrcMismatch));
  CHECK(rec.artData.empty());
}

TEST(receiver_too_large_ignores_chunks) {
  Recorder rec;
  Receiver rx(rec);
  rx.configureArt(ArtFormat::Jpeg, 39);  // payload is 40 bytes
  feedFrames(rx, {frameVec("art_begin"), frameVec("art_chunk_0"), frameVec("art_chunk_1"), frameVec("art_end")});
  CHECK_EQ(rec.statuses.size(), 1u);
  CHECK(rec.statuses[0] == std::make_pair(7u, ArtStatus::TooLarge));
  CHECK(rec.artData.empty());
  CHECK_EQ(rx.stats().ignoredArtFrames, 3u);
  // Exactly max is fine.
  rx.configureArt(ArtFormat::Jpeg, 40);
  rec.statuses.clear();
  feedFrames(rx, {frameVec("art_begin"), frameVec("art_chunk_0"), frameVec("art_chunk_1"), frameVec("art_end")});
  CHECK(rec.statuses.size() == 1u && rec.statuses[0].second == ArtStatus::Ok);
}

TEST(receiver_unsupported_format) {
  Recorder rec;
  Receiver rx(rec);
  const Bytes art = VB("art_payload_hex");
  const uint32_t crc = crc32(art.data(), art.size());
  // Device asked for RGB565, phone sends JPEG.
  rx.configureArt(ArtFormat::Rgb565, 100000);
  feedFrames(rx, {frameVec("art_begin"), frameVec("art_chunk_0"), frameVec("art_chunk_1"), frameVec("art_end")});
  CHECK(rec.statuses.size() == 1u && rec.statuses[0] == std::make_pair(7u, ArtStatus::UnsupportedFormat));
  // Unknown format code.
  rec.statuses.clear();
  rx.configureArt(ArtFormat::Jpeg, 100000);
  feedFrames(rx, {mkArtBegin(9, 1, 3, 10, 10, 40, crc)});
  CHECK(rec.statuses.size() == 1u && rec.statuses[0] == std::make_pair(9u, ArtStatus::UnsupportedFormat));
  // Device wants no artwork at all.
  rec.statuses.clear();
  rx.configureArt(ArtFormat::None, 100000);
  feedFrames(rx, {frameVec("art_begin")});
  CHECK(rec.statuses.size() == 1u && rec.statuses[0].second == ArtStatus::UnsupportedFormat);
  // RGB565 whose size is not width*height*2.
  rec.statuses.clear();
  rx.configureArt(ArtFormat::Rgb565, 100000);
  feedFrames(rx, {mkArtBegin(10, 1, 2, 4, 4, 40, crc)});
  CHECK(rec.statuses.size() == 1u && rec.statuses[0] == std::make_pair(10u, ArtStatus::UnsupportedFormat));
  // ...and a correct RGB565 transfer (4x5 px = 40 bytes).
  rec.statuses.clear();
  feedFrames(rx, {mkArtBegin(11, 1, 2, 4, 5, 40, crc), mkArtChunk(11, 0, art), mkArtEnd(11)});
  CHECK(rec.statuses.size() == 1u && rec.statuses[0] == std::make_pair(11u, ArtStatus::Ok));
  CHECK_BYTES(rec.artData, art);
}

TEST(receiver_no_memory) {
  Recorder rec;
  rec.provideBuffer = false;
  Receiver rx(rec);
  rx.configureArt(ArtFormat::Jpeg, 32768);
  feedFrames(rx, {frameVec("art_begin"), frameVec("art_chunk_0"), frameVec("art_chunk_1"), frameVec("art_end")});
  CHECK(rec.statuses.size() == 1u && rec.statuses[0] == std::make_pair(7u, ArtStatus::NoMemory));
}

TEST(receiver_offset_gap_aborts) {
  Recorder rec;
  Receiver rx(rec);
  rx.configureArt(ArtFormat::Jpeg, 32768);
  feedFrames(rx, {frameVec("art_begin"), frameVec("art_chunk_1"), frameVec("art_chunk_0"), frameVec("art_end")});
  CHECK(rec.statuses.size() == 1u && rec.statuses[0] == std::make_pair(7u, ArtStatus::Aborted));
  CHECK(!rx.artInProgress());
}

TEST(receiver_unknown_art_id_aborts) {
  Recorder rec;
  Receiver rx(rec);
  rx.configureArt(ArtFormat::Jpeg, 32768);
  const Bytes art = VB("art_payload_hex");
  // Chunk for an id we never saw (no transfer active): ABORTED once for that id.
  feedFrames(rx, {mkArtChunk(99, 0, art), mkArtChunk(99, 40, art), mkArtEnd(99)});
  CHECK(rec.statuses.size() == 1u && rec.statuses[0] == std::make_pair(99u, ArtStatus::Aborted));
  // Chunk for another id while 7 is active: 7 and the stranger are both aborted.
  rec.statuses.clear();
  feedFrames(rx, {frameVec("art_begin"), frameVec("art_chunk_0"), mkArtChunk(8, 24, art)});
  CHECK_EQ(rec.statuses.size(), 2u);
  CHECK(rec.statuses[0] == std::make_pair(7u, ArtStatus::Aborted));
  CHECK(rec.statuses[1] == std::make_pair(8u, ArtStatus::Aborted));
  // ART_END for an unknown id also gets an answer (the phone is waiting for one).
  rec.statuses.clear();
  feedFrames(rx, {mkArtEnd(123)});
  CHECK(rec.statuses.size() == 1u && rec.statuses[0] == std::make_pair(123u, ArtStatus::Aborted));
}

TEST(receiver_ignore_list_keeps_aborted_and_unknown_ids) {
  Recorder rec;
  Receiver rx(rec);
  rx.configureArt(ArtFormat::Jpeg, 32768);
  const Bytes art = VB("art_payload_hex");
  // 7 active, then a chunk for unknown 8: both get ABORTED once...
  feedFrames(rx, {frameVec("art_begin"), frameVec("art_chunk_0"), mkArtChunk(8, 24, art)});
  CHECK_EQ(rec.statuses.size(), 2u);
  // ...and stragglers for either id stay silent (a single ignore slot would forget 7).
  rec.statuses.clear();
  feedFrames(rx, {frameVec("art_chunk_1"), frameVec("art_end"), mkArtChunk(8, 64, art), mkArtEnd(8)});
  CHECK(rec.statuses.empty());
  CHECK_EQ(rx.stats().ignoredArtFrames, 4u);

  // The list holds the 4 most recent ids; the oldest is forgotten.
  for (uint32_t id = 100; id < 104; ++id) feedFrames(rx, {mkArtEnd(id)});  // 4 unknown ids
  rec.statuses.clear();
  feedFrames(rx, {mkArtEnd(100), mkArtEnd(103)});  // still ignored
  CHECK(rec.statuses.empty());
  feedFrames(rx, {mkArtEnd(7)});  // evicted long ago -> answered again
  CHECK(rec.statuses.size() == 1u && rec.statuses[0] == std::make_pair(7u, ArtStatus::Aborted));

  // An ignored id that starts a new transfer is live again.
  rec.statuses.clear();
  const uint32_t crc = crc32(art.data(), art.size());
  feedFrames(rx, {mkArtBegin(101, 1, 1, 10, 10, 40, crc), mkArtChunk(101, 0, art), mkArtEnd(101)});
  CHECK(rec.statuses.size() == 1u && rec.statuses[0] == std::make_pair(101u, ArtStatus::Ok));

  // reset() (new connection) clears the list.
  rx.reset();
  rec.statuses.clear();
  feedFrames(rx, {mkArtEnd(103)});
  CHECK(rec.statuses.size() == 1u && rec.statuses[0] == std::make_pair(103u, ArtStatus::Aborted));
}

TEST(receiver_new_begin_supersedes) {
  Recorder rec;
  Receiver rx(rec);
  rx.configureArt(ArtFormat::Jpeg, 32768);
  const Bytes art = VB("art_payload_hex");
  const uint32_t crc = crc32(art.data(), art.size());
  feedFrames(rx, {frameVec("art_begin"), frameVec("art_chunk_0"),                       // id 7 unfinished
                  mkArtBegin(8, 5, 1, 120, 120, 40, crc), mkArtChunk(8, 0, art), mkArtEnd(8)});
  CHECK_EQ(rec.statuses.size(), 2u);
  CHECK(rec.statuses[0] == std::make_pair(7u, ArtStatus::Aborted));
  CHECK(rec.statuses[1] == std::make_pair(8u, ArtStatus::Ok));
  CHECK_EQ(rec.artMeta.artId, 8u);
  CHECK_EQ(rec.artMeta.trackId, 5u);
  CHECK_BYTES(rec.artData, art);
}

TEST(receiver_control_frames_between_chunks) {
  Recorder rec;
  Receiver rx(rec);
  rx.configureArt(ArtFormat::Jpeg, 32768);
  feedFrames(rx, {frameVec("art_begin"), frameVec("art_chunk_0"), frameVec("playback_paused"), frameVec("track"),
                  frameVec("art_chunk_1"), frameVec("art_end")});
  CHECK(rec.statuses.size() == 1u && rec.statuses[0].second == ArtStatus::Ok);
  CHECK(rec.playback.state == PlayState::Paused);
  CHECK_BYTES(rec.artData, VB("art_payload_hex"));
}

TEST(receiver_art_clear_and_session_clear) {
  Recorder rec;
  Receiver rx(rec);
  rx.configureArt(ArtFormat::Jpeg, 32768);
  feedFrames(rx, {frameVec("art_clear")});
  CHECK(rec.events.back() == "art_clear");
  CHECK_EQ(rec.clearedTrack, VU32("track_id.id"));
  CHECK(rec.statuses.empty());
  // ART_CLEAR / SESSION_CLEAR in the middle of a transfer abort it.
  feedFrames(rx, {frameVec("art_begin"), frameVec("art_chunk_0"), frameVec("art_clear")});
  CHECK(rec.statuses.size() == 1u && rec.statuses[0] == std::make_pair(7u, ArtStatus::Aborted));
  rec.statuses.clear();
  feedFrames(rx, {frameVec("art_begin"), frameVec("session_clear"), frameVec("art_chunk_0")});
  CHECK(rec.statuses.size() == 1u && rec.statuses[0] == std::make_pair(7u, ArtStatus::Aborted));
  CHECK(rec.events.back() == "session_clear");
}

TEST(receiver_reset_and_disconnect_abort_silently) {
  Recorder rec;
  Receiver rx(rec);
  rx.configureArt(ArtFormat::Jpeg, 32768);
  feedFrames(rx, {frameVec("art_begin"), frameVec("art_chunk_0")});
  CHECK(rx.artInProgress());
  rx.abortArt(false);
  CHECK(!rx.artInProgress());
  CHECK(rec.statuses.empty());
  feedFrames(rx, {frameVec("art_begin")});
  rx.reset();
  CHECK(!rx.artInProgress());
  CHECK(rec.statuses.empty());
  // After reset the SEQ baseline is 0 again: a full session parses without gaps.
  for (const Bytes& p : VList("session_mtu23.packets")) rx.onPacket(p.data(), p.size());
  CHECK_EQ(rec.gaps, 0);
  CHECK(rec.statuses.size() == 1u && rec.statuses[0].second == ArtStatus::Ok);
}

TEST(receiver_reports_seq_gap) {
  Recorder rec;
  Receiver rx(rec);
  rx.configureArt(ArtFormat::Jpeg, 32768);
  rx.reset();
  const auto pk = VList("session_mtu23.packets");
  for (size_t i = 0; i < pk.size(); ++i) {
    if (i == 9) continue;  // lose the 2nd packet of art_chunk_0
    rx.onPacket(pk[i].data(), pk[i].size());
  }
  CHECK_EQ(rec.gaps, 1);
  // chunk_0 lost -> chunk_1 offset 24 != 0 -> ABORTED; ART_END ignored for that id.
  CHECK(rec.statuses.size() == 1u && rec.statuses[0] == std::make_pair(7u, ArtStatus::Aborted));
  CHECK(rec.artData.empty());
}

TEST(receiver_ignores_unknown_and_malformed_frames) {
  Recorder rec;
  Receiver rx(rec);
  rx.configureArt(ArtFormat::Jpeg, 32768);
  Bytes unknown = {0x7F, 1, 2, 3};
  Bytes devToPhone = frameVec("command_toggle");  // device->phone type arriving on RX
  Bytes shortTrack = {0x10, 1, 2};
  feedFrames(rx, {unknown, devToPhone, shortTrack});
  CHECK(rec.events.empty());
  CHECK_EQ(rx.stats().unknownFrames, 2u);
  CHECK_EQ(rx.stats().malformedFrames, 1u);
  // Trailing bytes on a known frame are fine.
  Bytes pb = frameVec("playback_playing");
  pb.push_back(0xAA);
  feedFrames(rx, {pb});
  CHECK(rec.events.size() == 1u && rec.events[0] == "playback");
}

// ---------------------------------------------------------------------------
// Position extrapolation
// ---------------------------------------------------------------------------
TEST(position_extrapolation) {
  PlaybackInfo pb;
  pb.state = PlayState::Playing;
  pb.positionMs = 61500;
  pb.rate = 1000;
  CHECK_EQ(extrapolatePositionMs(pb, 1000, 1000, 200040), 61500u);
  CHECK_EQ(extrapolatePositionMs(pb, 1000, 2500, 200040), 63000u);
  pb.rate = 1500;
  CHECK_EQ(extrapolatePositionMs(pb, 1000, 3000, 200040), 64500u);
  pb.rate = 500;
  CHECK_EQ(extrapolatePositionMs(pb, 1000, 3000, 200040), 62500u);
  // clamp to duration; no clamp when duration unknown
  pb.rate = 1000;
  CHECK_EQ(extrapolatePositionMs(pb, 0, 1000000, 200040), 200040u);
  CHECK_EQ(extrapolatePositionMs(pb, 0, 1000000, 0), 1061500u);
  // millis() wrap-around
  CHECK_EQ(extrapolatePositionMs(pb, 0xFFFFFF00u, 0x00000100u, 0), 61500u + 0x200u);
  // not playing -> frozen
  pb.state = PlayState::Paused;
  CHECK_EQ(extrapolatePositionMs(pb, 0, 5000, 200040), 61500u);
  pb.state = PlayState::Buffering;
  CHECK_EQ(extrapolatePositionMs(pb, 0, 5000, 200040), 61500u);
  // a paused position beyond the duration is still clamped
  pb.positionMs = 300000;
  CHECK_EQ(extrapolatePositionMs(pb, 0, 0, 200040), 200040u);
}


// ---------------------------------------------------------------------------
// v1.1 §9: display settings, lyrics, INFO additions
// ---------------------------------------------------------------------------
TEST(v11_set_display_and_display_state) {
  const Bytes f = frameVec("set_display");
  DisplaySettings d;
  CHECK(parseSetDisplay(f.data(), f.size(), d));
  CHECK_EQ(d.brightness, 170);
  CHECK_EQ(d.contrast, 1100);
  CHECK_EQ(d.blackLevel, 30);
  CHECK_EQ(d.gamma, 1050);
  CHECK_EQ(d.saturation, 1100);
  CHECK_EQ(d.rotation, 1);
  CHECK_EQ(d.mode, 1);
  CHECK_EQ(d.flags, kDisplayLandscapeLyrics);
  // DISPLAY_STATE vector: same tone values, portrait, now-playing, progress on.
  d.rotation = 0;
  d.mode = 0;
  d.flags = kDisplayShowProgress;
  uint8_t buf[kDisplayStateFrameSize];
  const size_t n = encodeDisplayState(buf, sizeof buf, d);
  CHECK_BYTES(Bytes(buf, buf + n), frameVec("display_state"));
  CHECK_EQ(encodeDisplayState(buf, n - 1, d), 0u);
  // short frame rejected, trailing bytes ignored, wrong type rejected
  DisplaySettings untouched;
  CHECK(!parseSetDisplay(f.data(), f.size() - 1, untouched));
  CHECK_EQ(untouched.contrast, 1000);
  Bytes longer = f;
  longer.push_back(0x99);
  CHECK(parseSetDisplay(longer.data(), longer.size(), untouched));
  const Bytes ds = frameVec("display_state");
  CHECK(!parseSetDisplay(ds.data(), ds.size(), untouched));
}

TEST(v18_memory_report) {
  MemoryReport m;
  m.freeHeap = 47104;
  m.largestBlock = 38912;
  m.lowestFree = 31744;
  m.flags = kMemLyricsStrip | kMemCoverCopy;
  uint8_t buf[kMemoryFrameSize];
  const size_t n = encodeMemory(buf, sizeof buf, m);
  CHECK_EQ(n, kMemoryFrameSize);
  CHECK_BYTES(Bytes(buf, buf + n), frameVec("memory"));
  CHECK_EQ(encodeMemory(buf, n - 1, m), 0u);
}

TEST(v11_display_settings_clamp) {
  DisplaySettings d;
  d.brightness = 255;
  d.contrast = 100;
  d.blackLevel = 999;
  d.gamma = 5000;
  d.saturation = 3000;
  d.rotation = 7;
  d.mode = 9;
  d.flags = 0xFF;
  d.clamp();
  CHECK_EQ(d.brightness, 255);
  CHECK_EQ(d.contrast, 500);
  CHECK_EQ(d.blackLevel, 300);
  CHECK_EQ(d.gamma, 2000);
  CHECK_EQ(d.saturation, 2000);
  CHECK_EQ(d.rotation, 3);
  CHECK_EQ(d.mode, 3);  // v1.4: 2 = eyes, v1.9: 3 = picture
  CHECK_EQ(d.flags, kDisplayLandscapeLyrics | kDisplayShowProgress);
  DisplaySettings e = d;
  CHECK(e == d);
  e.flags = 0;
  CHECK(e != d);
}

TEST(v11_lyrics_frames) {
  const uint32_t tid = VU32("track_id.id");
  LyricsBeginFrame b;
  const Bytes fb = frameVec("lyrics_begin");
  CHECK(parseLyricsBegin(fb.data(), fb.size(), b));
  CHECK_EQ(b.trackId, tid);
  CHECK_EQ(b.lineCount, 3);
  CHECK_EQ(b.flags, kLyricsSynced);

  const Bytes fl = frameVec("lyrics_lines");
  LyricsLinesFrame l;
  CHECK(parseLyricsLines(fl.data(), fl.size(), l));
  CHECK_EQ(l.trackId, tid);
  CHECK_EQ(l.firstIndex, 0);
  CHECK_EQ(l.count, 3);
  size_t pos = 0;
  uint32_t start = 0;
  const char* t = nullptr;
  uint8_t n = 0;
  std::vector<std::pair<uint32_t, std::string>> lines;
  while (nextLyricsLine(l, pos, start, t, n)) lines.emplace_back(start, std::string(t, n));
  CHECK_EQ(lines.size(), 3u);
  if (lines.size() == 3) {
    CHECK_EQ(lines[0].first, 12000u);
    CHECK_STR(lines[0].second.c_str(), "I've been tryna call");
    CHECK_EQ(lines[1].first, 15500u);
    CHECK_STR(lines[1].second.c_str(), "");  // instrumental gap
    CHECK_EQ(lines[2].first, 17250u);
    CHECK_STR(lines[2].second.c_str(), "Caf\xc3\xa9 \xe2\x98\x95 \xe6\x97\xa5\xe6\x9c\xac");
  }
  // a truncated line list is malformed; trailing bytes are fine
  LyricsLinesFrame bad;
  CHECK(!parseLyricsLines(fl.data(), fl.size() - 1, bad));
  Bytes longer = fl;
  longer.push_back(0x00);
  CHECK(parseLyricsLines(longer.data(), longer.size(), bad));

  const Bytes fu = frameVec("lyrics_lines_unsynced");
  CHECK(parseLyricsLines(fu.data(), fu.size(), l));
  pos = 0;
  CHECK(nextLyricsLine(l, pos, start, t, n));
  CHECK_EQ(start, kLyricsUnsynced);
  CHECK_STR(std::string(t, n).c_str(), "Plain line");

  uint32_t none = 0;
  const Bytes fn = frameVec("lyrics_none");
  CHECK(parseLyricsNone(fn.data(), fn.size(), none));
  CHECK_EQ(none, tid);
  CHECK(!parseLyricsNone(fn.data(), 4, none));
}

TEST(v11_receiver_dispatches_new_frames) {
  Recorder rec;
  Receiver rx(rec);
  rx.configureArt(ArtFormat::Jpeg, 32768);
  feedFrames(rx, {frameVec("set_display"), frameVec("lyrics_begin"), frameVec("lyrics_lines"), frameVec("lyrics_none"),
                  frameVec("display_state")});  // DISPLAY_STATE is device->phone: ignored
  CHECK(rec.events.size() == 4u);
  if (rec.events.size() == 4u) {
    CHECK_STR(rec.events[0].c_str(), "set_display");
    CHECK_STR(rec.events[1].c_str(), "lyrics_begin");
    CHECK_STR(rec.events[2].c_str(), "lyrics_lines");
    CHECK_STR(rec.events[3].c_str(), "lyrics_none");
  }
  CHECK_EQ(rec.display.gamma, 1050);
  CHECK_EQ(rec.lyricLines.size(), 3u);
  CHECK_EQ(rx.stats().unknownFrames, 1u);
}

TEST(v11_info_with_lyrics) {
  DeviceInfo info;
  info.artFormat = ArtFormat::Jpeg;
  info.artWidth = 220;
  info.artHeight = 220;
  info.maxArtBytes = 24576;
  info.features = kFeatureDisplay | kFeatureControls | kFeatureDisplaySettings | kFeatureLyrics;
  info.jpegQuality = 0;
  info.firmwareName = "MusicLink C3 1.1";
  info.maxLyricsBytes = 8192;
  uint8_t buf[kMaxInfoSize];
  const size_t n = encodeInfo(buf, sizeof buf, info);
  CHECK_BYTES(Bytes(buf, buf + n), VB("info_example_v11"));
  CHECK_EQ(encodeInfo(buf, n - 1, info), 0u);
}

// ---------------------------------------------------------------------------
// v1.2 §10 installs from the phone
// ---------------------------------------------------------------------------
TEST(v12_update_mode_parse) {
  UpdateModeFrame u;
  const Bytes f = frameVec("update_mode");
  CHECK(parseUpdateMode(f.data(), f.size(), u));
  CHECK(u.valid);
  CHECK_STR(u.secret, "Zt8sQ2mN4vXc7LpA");
  // truncated string, wrong type, empty frame
  UpdateModeFrame t;
  CHECK(!parseUpdateMode(f.data(), f.size() - 1, t));
  CHECK(!parseUpdateMode(f.data(), 1, t));
  CHECK(!parseUpdateMode(nullptr, 0, t));
  const Bytes wrong = frameVec("hello");
  CHECK(!parseUpdateMode(wrong.data(), wrong.size(), t));
  // trailing bytes are ignored
  Bytes longer = f;
  longer.push_back(0x42);
  CHECK(parseUpdateMode(longer.data(), longer.size(), t) && t.valid);
  // unusable secrets parse, but invalid: too short, too long, a character outside A-Z a-z 0-9
  auto frame = [](const std::string& s) {
    Bytes b{0x60, static_cast<uint8_t>(s.size())};
    b.insert(b.end(), s.begin(), s.end());
    return b;
  };
  for (const std::string& s : {std::string("abc1234"), std::string(64, 'a'), std::string("abcd efgh"),
                               std::string("abcdefg\xc3\xa9"), std::string("abc-defgh")}) {
    const Bytes b = frame(s);
    UpdateModeFrame x;
    CHECK(parseUpdateMode(b.data(), b.size(), x));
    CHECK(!x.valid);
    CHECK_STR(x.secret, "");
  }
  for (const std::string& s : {std::string("abcdefgh"), std::string(63, 'Z')}) {
    const Bytes b = frame(s);
    UpdateModeFrame x;
    CHECK(parseUpdateMode(b.data(), b.size(), x) && x.valid);
    CHECK_STR(x.secret, s.c_str());
  }
}

TEST(v12_update_status_encode) {
  uint8_t buf[kMaxUpdateStatusFrameSize];
  size_t n = encodeUpdateStatus(buf, sizeof buf, UpdateStatus::Ready, "MusicLink-1A2B");
  CHECK_BYTES(Bytes(buf, buf + n), frameVec("update_status_ready"));
  CHECK_EQ(encodeUpdateStatus(buf, n - 1, UpdateStatus::Ready, "MusicLink-1A2B"), 0u);
  n = encodeUpdateStatus(buf, sizeof buf, UpdateStatus::NoUpdater, nullptr);
  CHECK_BYTES(Bytes(buf, buf + n), frameVec("update_status_no_updater"));
  // long names are cut to 32 bytes
  n = encodeUpdateStatus(buf, sizeof buf, UpdateStatus::Ready, "0123456789012345678901234567890123456789");
  CHECK_EQ(n, 3u + kMaxSsidBytes);
  CHECK_EQ(buf[2], kMaxSsidBytes);
  CHECK_STR(toString(UpdateStatus::UpdaterTooOld), "UPDATER_TOO_OLD");
}

TEST(v12_receiver_dispatches_update_mode) {
  Recorder rec;
  Receiver rx(rec);
  rx.configureArt(ArtFormat::Jpeg, 32768);
  const Bytes bad{0x60, 3, 'a', 'b', 'c'};
  feedFrames(rx, {frameVec("update_mode"), bad, frameVec("update_status_ready")});  // UPDATE_STATUS: device->phone
  CHECK(rec.events.size() == 2u);
  if (rec.events.size() == 2u) {
    CHECK_STR(rec.events[0].c_str(), "update_mode");
    CHECK_STR(rec.events[1].c_str(), "update_mode_bad");
  }
  CHECK_EQ(rx.stats().unknownFrames, 1u);
  CHECK_EQ(rx.stats().malformedFrames, 0u);
}

TEST(v12_info_with_build_id) {
  DeviceInfo info;
  info.artFormat = ArtFormat::Jpeg;
  info.artWidth = 220;
  info.artHeight = 220;
  info.maxArtBytes = 24576;
  info.features = kFeatureDisplay | kFeatureControls | kFeatureDisplaySettings | kFeatureLyrics | kFeatureUpdateMode;
  info.firmwareName = "MusicLink C3 1.2";
  info.maxLyricsBytes = 8192;
  info.buildId = "nowplaying-c3@1.2.0+3f2a1b0";
  uint8_t buf[kMaxInfoSize];
  size_t n = encodeInfo(buf, sizeof buf, info);
  CHECK_BYTES(Bytes(buf, buf + n), VB("info_example_v12"));
  CHECK_EQ(encodeInfo(buf, n - 1, info), 0u);
  // no lyrics: maxLyricsBytes is still sent (0), in front of the buildId
  info.features = kFeatureDisplay | kFeatureControls | kFeatureUpdateMode;
  info.maxLyricsBytes = 0;
  n = encodeInfo(buf, sizeof buf, info);
  CHECK_BYTES(Bytes(buf, buf + n), VB("info_example_v12_no_lyrics"));
  // an empty buildId changes nothing (v1.1 layout)
  info.features = kFeatureDisplay | kFeatureControls | kFeatureDisplaySettings | kFeatureLyrics;
  info.firmwareName = "MusicLink C3 1.1";
  info.maxLyricsBytes = 8192;
  info.buildId = "";
  n = encodeInfo(buf, sizeof buf, info);
  CHECK_BYTES(Bytes(buf, buf + n), VB("info_example_v11"));
  // the largest INFO fits kMaxInfoSize; buildIds are cut to 63 bytes
  const std::string longName(300, 'n'), longBuild(100, 'b');
  info.firmwareName = longName.c_str();
  info.buildId = longBuild.c_str();
  n = encodeInfo(buf, sizeof buf, info);
  CHECK_EQ(n, kMaxInfoSize - 7);  // (+7 with the v1.6 fields)
  CHECK_EQ(buf[12 + 1 + kMaxStringBytes + 2], kMaxBuildIdBytes);
}

TEST(v11_lyrics_store) {
  const uint32_t tid = VU32("track_id.id");
  LyricsStore st;
  CHECK(st.init(64, 8));
  CHECK(st.state() == LyricsStore::State::None);
  CHECK_EQ(st.lineAt(1000), -1);
  LyricsBeginFrame b;
  const Bytes fb = frameVec("lyrics_begin");
  CHECK(parseLyricsBegin(fb.data(), fb.size(), b));
  CHECK(st.begin(b));
  CHECK(st.state() == LyricsStore::State::Loading);
  LyricsLinesFrame l;
  const Bytes fl = frameVec("lyrics_lines");
  CHECK(parseLyricsLines(fl.data(), fl.size(), l));
  // lines for another track are ignored
  LyricsLinesFrame other = l;
  other.trackId = tid + 1;
  CHECK(!st.addLines(other));
  CHECK(st.addLines(l));
  CHECK(st.state() == LyricsStore::State::Ready);
  CHECK_EQ(st.lineCount(), 3);
  CHECK(st.synced());
  CHECK_STR(st.text(0), "I've been tryna call");
  CHECK_STR(st.text(1), "");
  CHECK_STR(st.text(99), "");
  // highlight: seek-safe binary search
  CHECK_EQ(st.lineAt(0), -1);
  CHECK_EQ(st.lineAt(11999), -1);
  CHECK_EQ(st.lineAt(12000), 0);
  CHECK_EQ(st.lineAt(16000), 1);
  CHECK_EQ(st.lineAt(17250), 2);
  CHECK_EQ(st.lineAt(999999), 2);
  CHECK_EQ(st.lineAt(13000), 0);  // seek backwards
  // a repeat of the same frame changes nothing
  const uint32_t v = st.version();
  CHECK(!st.addLines(l));
  CHECK_EQ(st.version(), v);
  // budget: 64 bytes of text keeps only what fits, never splits a code point
  LyricsStore small;
  CHECK(small.init(25, 8));
  CHECK(small.begin(b));
  small.addLines(l);  // 20 + 0 bytes fit, the 15-byte third line doesn't
  CHECK_EQ(small.lineCount(), 2);
  CHECK(small.state() == LyricsStore::State::Ready);
  // LYRICS_NONE and clear
  CHECK(st.setNone(tid));
  CHECK(st.state() == LyricsStore::State::NoLyrics);
  CHECK_EQ(st.lineCount(), 0);
  CHECK(st.clear());
  CHECK(st.state() == LyricsStore::State::None);
  CHECK(!st.clear());
  // unsynced lyrics: lineAt is -1 (the UI paces them by duration)
  LyricsBeginFrame ub;
  ub.trackId = tid;
  ub.lineCount = 1;
  ub.flags = 0;
  CHECK(st.begin(ub));
  const Bytes fu = frameVec("lyrics_lines_unsynced");
  CHECK(parseLyricsLines(fu.data(), fu.size(), l));
  CHECK(st.addLines(l));
  CHECK(!st.synced());
  CHECK_EQ(st.lineAt(50000), -1);
  CHECK_STR(st.text(0), "Plain line");
  // uninitialised store accepts nothing
  LyricsStore none;
  CHECK(none.begin(ub));
  CHECK(!none.addLines(l));
}

// ---------------------------------------------------------------------------
// ---------------------------------------------------------------------------
// v1.3 §11 shows
// ---------------------------------------------------------------------------
static Bytes mkShowBegin(const std::string& id, const std::string& build, uint32_t size, uint32_t crc) {
  Bytes b{0x70, static_cast<uint8_t>(id.size())};
  b.insert(b.end(), id.begin(), id.end());
  b.push_back(static_cast<uint8_t>(build.size()));
  b.insert(b.end(), build.begin(), build.end());
  for (int i = 0; i < 4; ++i) b.push_back(static_cast<uint8_t>(size >> (8 * i)));
  for (int i = 0; i < 4; ++i) b.push_back(static_cast<uint8_t>(crc >> (8 * i)));
  return b;
}
static Bytes mkShowChunk(uint32_t offset, const uint8_t* data, size_t n) {
  Bytes b{0x71};
  for (int i = 0; i < 4; ++i) b.push_back(static_cast<uint8_t>(offset >> (8 * i)));
  b.insert(b.end(), data, data + n);
  return b;
}

TEST(v13_show_frames_parse) {
  const Bytes file = VB("show_file_hex");
  CHECK_EQ(crc32(file.data(), file.size()), VU32("show_file_crc32"));
  CHECK_BYTES(mkShowBegin("xm5", "xm5@1.0.0+3f2a1b0", static_cast<uint32_t>(file.size()), VU32("show_file_crc32")),
              frameVec("show_begin"));
  CHECK_BYTES(mkShowChunk(0, file.data(), 40), frameVec("show_chunk_0"));
  CHECK_BYTES(mkShowChunk(40, file.data() + 40, file.size() - 40), frameVec("show_chunk_1"));

  ShowBeginFrame b;
  const Bytes fb = frameVec("show_begin");
  CHECK(parseShowBegin(fb.data(), fb.size(), b));
  CHECK_STR(b.id, "xm5");
  CHECK_STR(b.build, "xm5@1.0.0+3f2a1b0");
  CHECK_EQ(b.size, file.size());
  CHECK_EQ(b.crc32, VU32("show_file_crc32"));
  ShowBeginFrame t;
  CHECK(!parseShowBegin(fb.data(), fb.size() - 1, t));
  CHECK(!parseShowBegin(fb.data(), 3, t));
  // an id longer than 31 bytes parses as "" (refused later), a long build is cut
  const Bytes longer = mkShowBegin(std::string(40, 'a'), std::string(80, 'b'), 10, 0);
  CHECK(parseShowBegin(longer.data(), longer.size(), t));
  CHECK_STR(t.id, "");
  CHECK_EQ(std::strlen(t.build), kMaxShowBuildBytes);

  uint32_t off = 0;
  const uint8_t* data = nullptr;
  size_t n = 0;
  const Bytes c1 = frameVec("show_chunk_1");
  CHECK(parseShowChunk(c1.data(), c1.size(), off, data, n));
  CHECK_EQ(off, 40u);
  CHECK_EQ(n, file.size() - 40);
  CHECK(std::memcmp(data, file.data() + 40, n) == 0);
  CHECK(!parseShowChunk(c1.data(), 4, off, data, n));

  char id[kMaxShowIdBytes + 1];
  const Bytes del = frameVec("show_delete");
  CHECK(parseShowDelete(del.data(), del.size(), id));
  CHECK_STR(id, "xm5");
  CHECK(!parseShowDelete(del.data(), del.size() - 1, id));
  uint16_t delay = 0;
  const Bytes ss = frameVec("set_screensaver");
  CHECK(parseSetScreensaver(ss.data(), ss.size(), id, delay));
  CHECK_STR(id, "xm5");
  CHECK_EQ(delay, 60u);
  CHECK(!parseSetScreensaver(ss.data(), ss.size() - 1, id, delay));
  const Bytes off0 = frameVec("set_screensaver_off");
  CHECK(parseSetScreensaver(off0.data(), off0.size(), id, delay));
  CHECK_STR(id, "");

  CHECK(isValidShowId("xm5"));
  CHECK(isValidShowId("a-b-0"));
  CHECK(isValidShowId(std::string(31, 'z').c_str()));
  CHECK(!isValidShowId(std::string(32, 'z').c_str()));
  CHECK(!isValidShowId(""));
  CHECK(!isValidShowId("XM5"));
  CHECK(!isValidShowId("x m"));
  CHECK(!isValidShowId(nullptr));
}

TEST(v13_show_frames_encode) {
  uint8_t buf[kMaxShowsFrameSize];
  size_t n = encodeShowStatus(buf, sizeof buf, ShowStatus::Ready, 0, "xm5");
  CHECK_BYTES(Bytes(buf, buf + n), frameVec("show_status_ready"));
  n = encodeShowStatus(buf, sizeof buf, ShowStatus::Progress, 4096, "xm5");
  CHECK_BYTES(Bytes(buf, buf + n), frameVec("show_status_progress"));
  n = encodeShowStatus(buf, sizeof buf, ShowStatus::Done, 72, "xm5");
  CHECK_BYTES(Bytes(buf, buf + n), frameVec("show_status_done"));
  n = encodeShowStatus(buf, sizeof buf, ShowStatus::NoSpace, 0, "xm5");
  CHECK_BYTES(Bytes(buf, buf + n), frameVec("show_status_no_space"));
  CHECK_EQ(encodeShowStatus(buf, kMaxShowStatusFrameSize - 1, ShowStatus::Ready, 0, "xm5"), 0u);
  CHECK_STR(toString(ShowStatus::FlashError), "FLASH_ERROR");

  const ShowListEntry items[] = {{"xm5", "xm5@1.0.0+3f2a1b0", 153600}};
  n = encodeShows(buf, sizeof buf, 1302528, 1433600, "xm5", 60, items, 1);
  CHECK_BYTES(Bytes(buf, buf + n), frameVec("shows"));
  n = encodeShows(buf, sizeof buf, 1433600, 1433600, "", 60, nullptr, 0);
  CHECK_BYTES(Bytes(buf, buf + n), frameVec("shows_empty"));
  CHECK_EQ(encodeShows(buf, sizeof buf - 1, 0, 0, "", 60, nullptr, 0), 0u);
  CHECK_EQ(encodeShows(buf, sizeof buf, 0, 0, "", 60, items, kMaxShows + 1), 0u);
  // the largest SHOWS fits
  const std::string longId(40, 'i'), longBuild(90, 'b');
  ShowListEntry many[kMaxShows];
  for (auto& e : many) e = {longId.c_str(), longBuild.c_str(), 1};
  // (v1.9 adds room for the picture id after the list)
  CHECK_EQ(encodeShows(buf, sizeof buf, 0, 0, longId.c_str(), 60, many, kMaxShows),
           kMaxShowsFrameSize - 1 - kMaxShowIdBytes);
}

TEST(v13_info_with_shows) {
  DeviceInfo info;
  info.artFormat = ArtFormat::Jpeg;
  info.artWidth = 220;
  info.artHeight = 220;
  info.maxArtBytes = 24576;
  info.features = kFeatureDisplay | kFeatureControls | kFeatureDisplaySettings | kFeatureLyrics |
                  kFeatureUpdateMode | kFeatureShows;
  info.firmwareName = "MusicLink C3 1.3";
  info.maxLyricsBytes = 8192;
  info.buildId = "nowplaying-c3@1.3.0+3f2a1b0";
  uint8_t buf[kMaxInfoSize];
  const size_t n = encodeInfo(buf, sizeof buf, info);
  CHECK_BYTES(Bytes(buf, buf + n), VB("info_example_v13"));
}

TEST(v13_show_file_checks) {
  const Bytes file = VB("show_file_hex");
  ShowHeader h;
  CHECK(parseShowFile(file.data(), file.size(), h));
  CHECK_EQ(h.width, 8u);
  CHECK_EQ(h.height, 8u);
  CHECK_EQ(h.frameCount, 2u);
  CHECK_EQ(h.frameMs, 100u);
  CHECK_EQ(h.flags, 1u);
  const uint8_t* jpeg = nullptr;
  uint32_t jn = 0;
  CHECK(showFrame(file.data(), file.size(), 1, jpeg, jn));
  CHECK_EQ(jn, 10u);
  CHECK(jpeg != nullptr && jpeg[0] == 0xFF && jpeg[1] == 0xD8 && jpeg[jn - 1] == 0xD9);
  CHECK(!showFrame(file.data(), file.size(), 2, jpeg, jn));
  // every damaged variant is refused
  auto bad = [&](size_t at, uint8_t v) {
    Bytes f = file;
    f[at] = v;
    ShowHeader x;
    return !parseShowFile(f.data(), f.size(), x);
  };
  CHECK(bad(0, 'X'));         // magic
  CHECK(bad(4, 2));           // version
  CHECK(bad(5, 2));           // format
  CHECK(bad(6, 0));           // width 0 (low byte; high byte already 0)
  CHECK(bad(10, 0));          // 0 frames
  CHECK(bad(12, 10));         // frameMs 10
  CHECK(bad(32, 0x10));       // frame 0 starts inside the table
  CHECK(bad(36, 0xF0));       // frame 0 runs past the end
  CHECK(bad(48, 0x00));       // frame 0 does not start with FF D8
  CHECK(!parseShowFile(file.data(), file.size() - 1, h));  // frame 1 cut off
  CHECK(!parseShowFile(file.data(), 40, h));               // table cut off
  CHECK(!parseShowHeader(file.data(), 31, h));
}

TEST(v13_receiver_show_transfer) {
  const Bytes file = VB("show_file_hex");
  Recorder rec;
  Receiver rx(rec);
  feedFrames(rx, {frameVec("show_begin"), frameVec("show_chunk_0")});
  CHECK(rx.showInProgress());
  feedFrames(rx, {frameVec("track"), frameVec("show_chunk_1"), frameVec("show_end")});
  CHECK(!rx.showInProgress());
  CHECK_BYTES(rec.showData, file);
  CHECK(rec.showStatuses.size() == 3u);
  if (rec.showStatuses.size() == 3u) {
    CHECK(rec.showStatuses[0].first == ShowStatus::Ready);
    CHECK(rec.showStatuses[1].first == ShowStatus::Progress);  // the last byte always gets one
    CHECK_EQ(rec.showStatuses[1].second, file.size());
    CHECK(rec.showStatuses[2].first == ShowStatus::Done);
    CHECK_EQ(rec.showStatuses[2].second, file.size());
  }
  CHECK_STR(rec.track.title, "Blinding Lights");

  // bad CRC -> BAD_DATA (and the listener drops what it stored)
  Recorder r2;
  Receiver rx2(r2);
  const Bytes wrongCrc = mkShowBegin("xm5", "b", static_cast<uint32_t>(file.size()), 1234);
  feedFrames(rx2, {wrongCrc, frameVec("show_chunk_0"), frameVec("show_chunk_1"), frameVec("show_end")});
  CHECK(!r2.showStatuses.empty() && r2.showStatuses.back().first == ShowStatus::BadData);
  CHECK(r2.events.back() == "show:BAD_DATA");
  CHECK(std::find(r2.events.begin(), r2.events.end(), "show_abort") != r2.events.end());

  // END before everything arrived -> BAD_DATA
  Recorder r3;
  Receiver rx3(r3);
  feedFrames(rx3, {frameVec("show_begin"), frameVec("show_chunk_0"), frameVec("show_end")});
  CHECK(!r3.showStatuses.empty() && r3.showStatuses.back().first == ShowStatus::BadData);
  CHECK_EQ(r3.showStatuses.back().second, 40u);

  // a gap in the offsets -> ABORTED, later chunks ignored
  Recorder r4;
  Receiver rx4(r4);
  feedFrames(rx4, {frameVec("show_begin"), frameVec("show_chunk_1"), frameVec("show_chunk_0"), frameVec("show_end")});
  CHECK(r4.showStatuses.size() == 2u);
  if (r4.showStatuses.size() == 2u) CHECK(r4.showStatuses[1].first == ShowStatus::Aborted);
  CHECK(!rx4.showInProgress());

  // the listener refuses (no space): no transfer
  Recorder r5;
  r5.showBeginAnswer = ShowStatus::NoSpace;
  Receiver rx5(r5);
  feedFrames(rx5, {frameVec("show_begin"), frameVec("show_chunk_0")});
  CHECK(r5.showStatuses.size() == 1u && r5.showStatuses[0].first == ShowStatus::NoSpace);
  CHECK(r5.showData.empty());

  // bad id / size 0 -> BAD_REQUEST without asking the listener
  Recorder r6;
  Receiver rx6(r6);
  feedFrames(rx6, {mkShowBegin("XM5", "b", 10, 0), mkShowBegin("xm5", "b", 0, 0)});
  CHECK(r6.showStatuses.size() == 2u);
  for (auto& st : r6.showStatuses) CHECK(st.first == ShowStatus::BadRequest);
  CHECK(std::find(r6.events.begin(), r6.events.end(), "show_begin") == r6.events.end());

  // flash write fails -> FLASH_ERROR
  Recorder r7;
  r7.showDataOk = false;
  Receiver rx7(r7);
  feedFrames(rx7, {frameVec("show_begin"), frameVec("show_chunk_0")});
  CHECK(!r7.showStatuses.empty() && r7.showStatuses.back().first == ShowStatus::FlashError);

  // a new BEGIN aborts the unfinished one (ABORTED, then READY); a disconnect aborts silently
  Recorder r8;
  Receiver rx8(r8);
  feedFrames(rx8, {frameVec("show_begin"), frameVec("show_chunk_0"), frameVec("show_begin")});
  CHECK(r8.showStatuses.size() == 3u);
  if (r8.showStatuses.size() == 3u) {
    CHECK(r8.showStatuses[1].first == ShowStatus::Aborted);
    CHECK(r8.showStatuses[2].first == ShowStatus::Ready);
  }
  rx8.reset();
  CHECK(!rx8.showInProgress());
  CHECK(r8.showStatuses.size() == 3u);
  CHECK(r8.events.back() == "show_abort");

  // DELETE / SET_SCREENSAVER reach the listener; chunks with no transfer are ignored
  Recorder r9;
  Receiver rx9(r9);
  feedFrames(rx9, {frameVec("show_chunk_0"), frameVec("show_end"), frameVec("show_delete"), frameVec("set_screensaver")});
  CHECK(r9.showStatuses.empty());
  CHECK_STR(r9.deleted.c_str(), "xm5");
  CHECK_STR(r9.screensaverId.c_str(), "xm5");
  CHECK_EQ(r9.screensaverDelay, 60u);
  CHECK_EQ(rx9.stats().malformedFrames, 0u);
}

TEST(v13_receiver_show_window_and_acks) {
  // 10 000 bytes in 500-byte chunks: PROGRESS every >= 2048 bytes and at the end; a phone that
  // runs more than WINDOW past the last ack is cut off.
  Bytes data(10000);
  for (size_t i = 0; i < data.size(); ++i) data[i] = static_cast<uint8_t>(i * 7);
  const uint32_t crc = crc32(data.data(), data.size());
  Recorder rec;
  Receiver rx(rec);
  rx.onFrame(mkShowBegin("big", "b", 10000, crc).data(), mkShowBegin("big", "b", 10000, crc).size());
  for (uint32_t off = 0; off < 10000; off += 500) {
    const Bytes c = mkShowChunk(off, data.data() + off, 500);
    rx.onFrame(c.data(), c.size());
  }
  rx.onFrame(frameVec("show_end").data(), 1);
  std::vector<uint32_t> acks;
  for (auto& st : rec.showStatuses)
    if (st.first == ShowStatus::Progress) acks.push_back(st.second);
  CHECK(acks == std::vector<uint32_t>({2500, 5000, 7500, 10000}));
  CHECK(rec.showStatuses.back().first == ShowStatus::Done);

  Recorder r2;
  Receiver rx2(r2);
  const Bytes b2 = mkShowBegin("big", "b", 10000, crc);
  rx2.onFrame(b2.data(), b2.size());
  // 1 byte acked at 2048? no: the first 4096 bytes may go unacked, byte 4097 may not
  const Bytes c1 = mkShowChunk(0, data.data(), 2000);
  const Bytes c2 = mkShowChunk(2000, data.data() + 2000, 47);   // 2047: still no ack
  const Bytes c3 = mkShowChunk(2047, data.data() + 2047, 2049);  // 4096 total: allowed
  rx2.onFrame(c1.data(), c1.size());
  rx2.onFrame(c2.data(), c2.size());
  CHECK(r2.showStatuses.size() == 1u);  // READY only
  rx2.onFrame(c3.data(), c3.size());
  CHECK(r2.showStatuses.size() == 2u && r2.showStatuses.back().second == 4096u);
  // acked at 4096: up to 8192 may follow
  const Bytes c4 = mkShowChunk(4096, data.data() + 4096, 4097);
  rx2.onFrame(c4.data(), c4.size());
  CHECK(r2.showStatuses.back().first == ShowStatus::Aborted);
}

// A RAM "flash" with NOR rules: erase sets 0xFF, write can only clear bits.
struct RamFlash : ShowFlash {
  Bytes mem;
  int failWritesAfter = -1;  // number of writes before writes start failing (-1 = never)
  int writes = 0, erases = 0, maps = 0;
  bool mapped = false;
  uint32_t mapOff = 0, mapLen = 0;
  explicit RamFlash(uint32_t n) : mem(n, 0xFF) {}
  uint32_t size() const override { return static_cast<uint32_t>(mem.size()); }
  bool erase(uint32_t off, uint32_t len) override {
    if (off % kSector || len % kSector || off + len > mem.size()) return false;
    if (mapped && off < mapOff + mapLen && mapOff < off + len) std::abort();  // a pinned show was erased
    ++erases;
    std::memset(mem.data() + off, 0xFF, len);
    return true;
  }
  bool write(uint32_t off, const void* d, size_t len) override {
    if (off + len > mem.size()) return false;
    if (failWritesAfter >= 0 && writes >= failWritesAfter) return false;
    ++writes;
    const uint8_t* p = static_cast<const uint8_t*>(d);
    for (size_t i = 0; i < len; ++i) mem[off + i] &= p[i];
    return true;
  }
  bool read(uint32_t off, void* d, size_t len) override {
    if (off + len > mem.size()) return false;
    std::memcpy(d, mem.data() + off, len);
    return true;
  }
  const uint8_t* map(uint32_t off, uint32_t len) override {
    ++maps;
    mapped = true;
    mapOff = off;
    mapLen = (len + kSector - 1) / kSector * kSector;
    return mem.data() + off;
  }
  void unmap() override { mapped = false; }
};

static Bytes makeShow(uint16_t frames, size_t frameBytes, uint8_t seed) {
  // header + table + frames of FF D8 <pattern> FF D9
  Bytes f(32, 0);
  const char magic[] = "MLSH";
  std::memcpy(f.data(), magic, 4);
  f[4] = 1;
  f[5] = 1;
  f[6] = 8;
  f[8] = 8;
  f[10] = static_cast<uint8_t>(frames);
  f[11] = static_cast<uint8_t>(frames >> 8);
  f[12] = 100;
  f[14] = 1;
  const uint32_t tableEnd = 32 + 8u * frames;
  for (uint16_t i = 0; i < frames; ++i) {
    const uint32_t off = tableEnd + static_cast<uint32_t>(i * frameBytes), n = static_cast<uint32_t>(frameBytes);
    for (int k = 0; k < 4; ++k) f.push_back(static_cast<uint8_t>(off >> (8 * k)));
    for (int k = 0; k < 4; ++k) f.push_back(static_cast<uint8_t>(n >> (8 * k)));
  }
  for (uint16_t i = 0; i < frames; ++i) {
    Bytes jpg(frameBytes, static_cast<uint8_t>(seed + i));
    jpg[0] = 0xFF;
    jpg[1] = 0xD8;
    jpg[frameBytes - 2] = 0xFF;
    jpg[frameBytes - 1] = 0xD9;
    f.insert(f.end(), jpg.begin(), jpg.end());
  }
  ShowHeader h;
  if (!parseShowFile(f.data(), f.size(), h)) std::abort();
  return f;
}

static ShowStatus install(ShowStore& st, const char* id, const Bytes& file, const char* build = "b@1") {
  ShowBeginFrame m;
  std::snprintf(m.id, sizeof m.id, "%s", id);
  std::snprintf(m.build, sizeof m.build, "%s", build);
  m.size = static_cast<uint32_t>(file.size());
  m.crc32 = crc32(file.data(), file.size());
  const ShowStatus s = st.installBegin(m);
  if (s != ShowStatus::Ready) return s;
  for (size_t off = 0; off < file.size(); off += 500) {
    const size_t n = file.size() - off < 500 ? file.size() - off : 500;
    if (!st.installWrite(static_cast<uint32_t>(off), file.data() + off, n)) {
      st.installAbort();
      return ShowStatus::FlashError;
    }
  }
  return st.installCommit();
}

TEST(v13_show_store_install_play_delete) {
  RamFlash fl(64 * 1024);  // 2 directory sectors + 14 data sectors
  ShowStore st(fl);
  CHECK(st.begin());
  CHECK_EQ(st.totalBytes(), 56u * 1024);
  CHECK_EQ(st.freeBytes(), 56u * 1024);
  CHECK_EQ(st.count(), 0u);

  const Bytes a = makeShow(3, 3000, 1);  // 9056 bytes -> 3 sectors
  CHECK(install(st, "xm5", a, "xm5@1.0.0") == ShowStatus::Done);
  CHECK_EQ(st.count(), 1u);
  CHECK_EQ(st.freeBytes(), 44u * 1024);
  char ss[kMaxShowIdBytes + 1];
  uint16_t delay = 0;
  st.screensaver(ss, delay);
  CHECK_STR(ss, "xm5");  // the first show becomes the screensaver
  CHECK_EQ(delay, 60u);

  uint32_t size = 0;
  const uint8_t* p = st.open("xm5", size);
  CHECK(p != nullptr && size == a.size() && std::memcmp(p, a.data(), a.size()) == 0);
  st.close();
  CHECK(st.open("nope", size) == nullptr);

  // the SHOWS frame
  uint8_t buf[kMaxShowsFrameSize];
  const size_t n = st.encodeShowsFrame(buf, sizeof buf);
  ShowListEntry items[] = {{"xm5", "xm5@1.0.0", static_cast<uint32_t>(a.size())}};
  uint8_t want[kMaxShowsFrameSize];
  const size_t wn = encodeShows(want, sizeof want, 44u * 1024, 56u * 1024, "xm5", 60, items, 1);
  CHECK_BYTES(Bytes(buf, buf + n), Bytes(want, want + wn));

  // a second show, then settings, then a restart keeps everything
  const Bytes b = makeShow(2, 1000, 9);
  CHECK(install(st, "logo", b) == ShowStatus::Done);
  CHECK(st.setScreensaver("logo", 120));
  CHECK(!st.setScreensaver("nope", 120));
  CHECK(st.setScreensaver("logo", 0));  // 0 keeps the delay
  ShowStore again(fl);
  CHECK(again.begin());
  CHECK_EQ(again.count(), 2u);
  again.screensaver(ss, delay);
  CHECK_STR(ss, "logo");
  CHECK_EQ(delay, 120u);
  ShowStore::Entry e;
  CHECK(again.find("xm5", e) && e.size == a.size() && std::strcmp(e.build, "xm5@1.0.0") == 0);

  // deleting the screensaver's show turns it off
  CHECK(again.remove("logo"));
  CHECK(!again.remove("logo"));
  again.screensaver(ss, delay);
  CHECK_STR(ss, "");
  CHECK_EQ(again.count(), 1u);
  CHECK(again.setScreensaver("", 0));
  // a show installed while none is set becomes the screensaver again
  CHECK(install(again, "logo", b) == ShowStatus::Done);
  again.screensaver(ss, delay);
  CHECK_STR(ss, "logo");
}

// v1.9 §17: picture mode. SET_PICTURE, SHOWS with the picture, the store's picture.
TEST(v19_set_picture_and_shows_picture) {
  // SET_PICTURE "pic-a1"
  const uint8_t f[] = {0x75, 6, 'p', 'i', 'c', '-', 'a', '1'};
  char id[kMaxShowIdBytes + 1];
  CHECK(parseSetPicture(f, sizeof f, id));
  CHECK_STR(id, "pic-a1");
  const uint8_t none[] = {0x75, 0};
  CHECK(parseSetPicture(none, sizeof none, id));
  CHECK_STR(id, "");
  const uint8_t cut[] = {0x75, 6, 'p', 'i'};
  CHECK(!parseSetPicture(cut, sizeof cut, id));
  CHECK(!parseSetPicture(f, 1, id));
  CHECK(isPictureId("pic-a1"));
  CHECK(!isPictureId("xm5"));
  CHECK(!isPictureId("pic"));
  CHECK(!isPictureId(nullptr));

  // SHOWS: without a picture argument the frame is exactly the v1.3 one; with it, the id follows
  ShowListEntry items[] = {{"pic-a1", "pic@1", 100}};
  uint8_t a[kMaxShowsFrameSize], b[kMaxShowsFrameSize];
  const size_t na = encodeShows(a, sizeof a, 1000, 2000, "", 60, items, 1);
  const size_t nb = encodeShows(b, sizeof b, 1000, 2000, "", 60, items, 1, "pic-a1");
  CHECK_EQ(nb, na + 7);
  CHECK(std::memcmp(a, b, na) == 0);
  CHECK_EQ(b[na], 6u);
  CHECK(std::memcmp(b + na + 1, "pic-a1", 6) == 0);
  // the longest frame fits the bound
  char longId[kMaxShowIdBytes + 1];
  std::memset(longId, 'a', kMaxShowIdBytes);
  longId[kMaxShowIdBytes] = '\0';
  char longBuild[kMaxShowBuildBytes + 1];
  std::memset(longBuild, 'b', kMaxShowBuildBytes);
  longBuild[kMaxShowBuildBytes] = '\0';
  ShowListEntry full[kMaxShows];
  for (auto& e : full) e = {longId, longBuild, 1};
  CHECK(encodeShows(b, sizeof b, 1, 2, longId, 60, full, kMaxShows, longId) == kMaxShowsFrameSize);

  // the receiver hands it on
  struct L : ReceiverListener {
    std::string got = "-";
    void onSetPicture(const char* p) override { got = p; }
  } l;
  Receiver r(l);
  r.onFrame(f, sizeof f);
  CHECK_STR(l.got.c_str(), "pic-a1");
}

TEST(v19_show_store_picture) {
  RamFlash fl(96 * 1024);
  ShowStore st(fl);
  CHECK(st.begin());
  char pic[kMaxShowIdBytes + 1], ss[kMaxShowIdBytes + 1];
  uint16_t delay = 0;
  st.picture(pic);
  CHECK_STR(pic, "");

  // a picture doesn't become the screensaver; the first picture becomes the picture
  const Bytes p1 = makeShow(1, 3000, 1), p2 = makeShow(3, 2000, 5), sh = makeShow(2, 1000, 9);
  CHECK(install(st, "pic-one", p1) == ShowStatus::Done);
  st.screensaver(ss, delay);
  CHECK_STR(ss, "");
  st.picture(pic);
  CHECK_STR(pic, "pic-one");
  CHECK(install(st, "xm5", sh) == ShowStatus::Done);
  st.screensaver(ss, delay);
  CHECK_STR(ss, "xm5");
  CHECK(install(st, "pic-two", p2) == ShowStatus::Done);
  st.picture(pic);
  CHECK_STR(pic, "pic-one");  // (the second one doesn't take over)

  CHECK(st.setPicture("pic-two"));
  CHECK(!st.setPicture("pic-nope"));
  CHECK(st.setPicture("pic-two"));  // the same again: fine, nothing written
  ShowStore again(fl);
  CHECK(again.begin());
  again.picture(pic);
  CHECK_STR(pic, "pic-two");

  // SHOWS carries it only when asked
  uint8_t buf[kMaxShowsFrameSize];
  const size_t plain = again.encodeShowsFrame(buf, sizeof buf);
  const size_t with = again.encodeShowsFrame(buf, sizeof buf, true);
  CHECK_EQ(with, plain + 1 + 7);
  CHECK(std::memcmp(buf + plain + 1, "pic-two", 7) == 0);

  // deleting the picture's show turns it off; "" turns it off too
  CHECK(again.remove("pic-two"));
  again.picture(pic);
  CHECK_STR(pic, "");
  CHECK(again.setPicture("pic-one"));
  CHECK(again.setPicture(""));
  again.picture(pic);
  CHECK_STR(pic, "");
  CHECK(again.setPicture("pic-one"));

  // Roll Back safety: older firmware reads (and writes) only the first 912 bytes of the
  // directory. Its directory still reads; the picture is then simply unset.
  const uint32_t cur = fl.mem[0] == 0xFF ? 4096 : 0;  // (both copies are written in turn)
  ShowStore third(fl);
  CHECK(third.begin());
  third.picture(pic);
  CHECK_STR(pic, "pic-one");
  for (uint32_t s : {0u, 4096u}) std::memset(fl.mem.data() + s + 912, 0xFF, 40);  // as older firmware saves it
  (void)cur;
  ShowStore old(fl);
  CHECK(old.begin());
  CHECK_EQ(old.count(), 2u);
  old.picture(pic);
  CHECK_STR(pic, "");
  old.screensaver(ss, delay);
  CHECK_STR(ss, "xm5");
  // a damaged extension is ignored, never the whole directory
  CHECK(old.setPicture("pic-one"));
  for (uint32_t s : {0u, 4096u}) fl.mem[s + 912 + 10] ^= 0x01;
  ShowStore damaged(fl);
  CHECK(damaged.begin());
  CHECK_EQ(damaged.count(), 2u);
  damaged.picture(pic);
  CHECK_STR(pic, "");
}

TEST(v13_show_store_replace_and_space) {
  RamFlash fl(48 * 1024);  // 10 data sectors
  ShowStore st(fl);
  CHECK(st.begin());
  const Bytes v1 = makeShow(4, 4000, 1);  // 16 064 -> 4 sectors
  const Bytes v2 = makeShow(4, 4000, 2);
  CHECK(install(st, "xm5", v1, "xm5@1") == ShowStatus::Done);
  // room for both copies: the old one stays until the new one is done
  CHECK(install(st, "xm5", v2, "xm5@2") == ShowStatus::Done);
  CHECK_EQ(st.count(), 1u);
  uint32_t size = 0;
  const uint8_t* p = st.open("xm5", size);
  CHECK(p != nullptr && std::memcmp(p, v2.data(), v2.size()) == 0);
  st.close();
  ShowStore::Entry e;
  CHECK(st.find("xm5", e) && std::strcmp(e.build, "xm5@2") == 0);

  // the new copy went after the old one: sectors 2-5 and 10-11 are free, the largest gap counts
  CHECK_EQ(st.freeBytes(), 16u * 1024);
  const Bytes big = makeShow(4, 4000, 3);  // into sectors 2-5
  CHECK(install(st, "big", big) == ShowStatus::Done);
  CHECK_EQ(st.freeBytes(), 8u * 1024);
  CHECK(install(st, "more", makeShow(3, 4000, 4)) == ShowStatus::NoSpace);  // 3 sectors
  // too big for the whole store
  ShowBeginFrame huge;
  std::snprintf(huge.id, sizeof huge.id, "huge");
  huge.size = 41 * 1024;
  CHECK(st.installBegin(huge) == ShowStatus::BadRequest);

  // replacing a show with no room for two copies: the old one goes at BEGIN
  const Bytes v3 = makeShow(4, 4000, 5);
  CHECK(install(st, "xm5", v3, "xm5@3") == ShowStatus::Done);
  CHECK(st.find("xm5", e) && std::strcmp(e.build, "xm5@3") == 0);
  p = st.open("xm5", size);
  CHECK(p != nullptr && std::memcmp(p, v3.data(), v3.size()) == 0);
  // ...but not while it is playing (pinned): NO_SPACE, and it keeps playing
  CHECK(install(st, "xm5", v1, "xm5@4") == ShowStatus::NoSpace);
  CHECK(std::memcmp(p, v3.data(), v3.size()) == 0);
  // a deleted show that is still playing stays readable until it is closed
  CHECK(st.remove("xm5"));
  CHECK(install(st, "other", v1) == ShowStatus::NoSpace);  // its sectors are still pinned
  CHECK(std::memcmp(p, v3.data(), v3.size()) == 0);
  st.close();
  CHECK(install(st, "other", v1) == ShowStatus::Done);

  // 8 shows at most
  RamFlash fl2(64 * 1024);
  ShowStore st2(fl2);
  CHECK(st2.begin());
  const Bytes tiny = makeShow(1, 100, 6);
  for (int i = 0; i < 8; ++i) {
    const char id[] = {'s', static_cast<char>('0' + i), '\0'};
    CHECK(install(st2, id, tiny) == ShowStatus::Done);
  }
  CHECK(install(st2, "s8", tiny) == ShowStatus::NoSpace);
  CHECK(install(st2, "s3", tiny) == ShowStatus::Done);  // replacing is still fine
}

TEST(v13_show_store_bad_files_and_flash_errors) {
  RamFlash fl(48 * 1024);
  ShowStore st(fl);
  CHECK(st.begin());
  // a file the receiver's CRC accepted but that is not a valid .show -> BAD_DATA, nothing stored
  Bytes junk = makeShow(2, 500, 1);
  junk[0] = 'X';
  CHECK(install(st, "junk", junk) == ShowStatus::BadData);
  CHECK_EQ(st.count(), 0u);
  // out-of-order or overlong writes are refused
  const Bytes a = makeShow(2, 500, 1);
  ShowBeginFrame m;
  std::snprintf(m.id, sizeof m.id, "a");
  m.size = static_cast<uint32_t>(a.size());
  m.crc32 = crc32(a.data(), a.size());
  CHECK(st.installBegin(m) == ShowStatus::Ready);
  CHECK(st.installing());
  CHECK(!st.installWrite(10, a.data(), 10));
  CHECK(!st.installWrite(0, a.data(), a.size() + 1));
  CHECK(st.installWrite(0, a.data(), a.size()));
  st.installAbort();
  CHECK(!st.installing());
  CHECK(st.installCommit() == ShowStatus::Aborted);
  CHECK_EQ(st.count(), 0u);
  // the flash drops a write silently (bits stay set): the read-back catches it
  struct Lossy : RamFlash {
    using RamFlash::RamFlash;
    bool write(uint32_t off, const void* d, size_t len) override {
      if (off >= 3 * kSector) return true;  // "succeeds", writes nothing
      return RamFlash::write(off, d, len);
    }
  } lossy(48 * 1024);
  ShowStore ls(lossy);
  CHECK(ls.begin());
  CHECK(install(ls, "a", makeShow(2, 3000, 1)) == ShowStatus::FlashError);
  CHECK_EQ(ls.count(), 0u);
  // the directory write fails: FLASH_ERROR and the old directory is still in effect
  RamFlash f2(48 * 1024);
  ShowStore s2(f2);
  CHECK(s2.begin());
  CHECK(install(s2, "a", a) == ShowStatus::Done);
  f2.failWritesAfter = f2.writes + 3;  // the next show's file goes through, its directory does not
  CHECK(install(s2, "b", a) == ShowStatus::FlashError);
  CHECK_EQ(s2.count(), 1u);
  ShowStore s3(f2);
  CHECK(s3.begin());
  CHECK_EQ(s3.count(), 1u);
  ShowStore::Entry e;
  CHECK(s3.find("a", e));
  // too small to use
  RamFlash small(8 * 1024);
  ShowStore s4(small);
  CHECK(!s4.begin());
  CHECK(install(s4, "a", a) == ShowStatus::FlashError);
}

TEST(v13_show_store_power_cut_and_damage) {
  RamFlash fl(48 * 1024);
  {
    ShowStore st(fl);
    CHECK(st.begin());
    CHECK(install(st, "a", makeShow(1, 100, 1)) == ShowStatus::Done);   // directory copy 0
    CHECK(install(st, "b", makeShow(1, 100, 2)) == ShowStatus::Done);   // copy 1
  }
  // a power cut while copy 0 was being rewritten (erased, half written): copy 1 still counts
  std::memset(fl.mem.data(), 0xFF, 4096);
  std::memset(fl.mem.data(), 0x00, 100);
  {
    ShowStore st(fl);
    CHECK(st.begin());
    CHECK_EQ(st.count(), 2u);
    // and the next save goes to the damaged copy, leaving the good one alone
    CHECK(st.remove("a"));
    CHECK_EQ(st.count(), 1u);
  }
  {
    ShowStore st(fl);
    CHECK(st.begin());
    CHECK_EQ(st.count(), 1u);
    ShowStore::Entry e;
    CHECK(st.find("b", e));
  }
  // both copies damaged: an empty store that works
  fl.mem[10] ^= 1;
  fl.mem[4096 + 10] ^= 1;
  ShowStore st(fl);
  CHECK(st.begin());
  CHECK_EQ(st.count(), 0u);
  CHECK(install(st, "c", makeShow(1, 100, 3)) == ShowStatus::Done);
}

// ---------------------------------------------------------------------------
// v1.4 §12 eyes and tempo
// ---------------------------------------------------------------------------
TEST(v14_tempo_and_eyes_mode) {
  const uint32_t tid = VU32("track_id.id");
  uint32_t t = 0;
  uint16_t bpm = 1;
  const Bytes f = frameVec("tempo");
  CHECK(parseTempo(f.data(), f.size(), t, bpm));
  CHECK_EQ(t, tid);
  CHECK_EQ(bpm, 11800u);
  const Bytes u = frameVec("tempo_unknown");
  CHECK(parseTempo(u.data(), u.size(), t, bpm));
  CHECK_EQ(bpm, 0u);
  CHECK(!parseTempo(f.data(), f.size() - 1, t, bpm));
  CHECK(!parseTempo(frameVec("lyrics_none").data(), frameVec("lyrics_none").size(), t, bpm));

  Recorder rec;
  Receiver rx(rec);
  feedFrames(rx, {frameVec("track"), frameVec("tempo")});
  CHECK(rec.events.size() == 2u && rec.events[1] == "tempo");
  CHECK_EQ(rec.tempoTrack, tid);
  CHECK_EQ(rec.tempoBpm, 11800u);
  CHECK_EQ(rx.stats().malformedFrames, 0u);

  // SET_DISPLAY with mode 2 (eyes)
  DisplaySettings d;
  const Bytes sd = frameVec("set_display_eyes");
  CHECK(parseSetDisplay(sd.data(), sd.size(), d));
  CHECK_EQ(d.mode, 2u);
  CHECK_EQ(d.flags, kDisplayShowProgress);
  uint8_t buf[kDisplayStateFrameSize];
  const size_t n = encodeDisplayState(buf, sizeof buf, d);
  CHECK_EQ(buf[0], 0x83u);
  CHECK(Bytes(buf + 1, buf + n) == Bytes(sd.begin() + 1, sd.end()));

  DeviceInfo info;
  info.artFormat = ArtFormat::Jpeg;
  info.artWidth = 220;
  info.artHeight = 220;
  info.maxArtBytes = 24576;
  info.features = kFeatureDisplay | kFeatureControls | kFeatureDisplaySettings | kFeatureLyrics | kFeatureUpdateMode |
                  kFeatureShows | kFeatureEyes;
  info.firmwareName = "MusicLink C3 1.4";
  info.maxLyricsBytes = 8192;
  info.buildId = "nowplaying-c3@1.4.0+3f2a1b0";
  uint8_t ib[kMaxInfoSize];
  const size_t in = encodeInfo(ib, sizeof ib, info);
  CHECK_BYTES(Bytes(ib, ib + in), VB("info_example_v14"));
}

TEST(v15_cover_colors_and_lyric_moods) {
  const uint32_t tid = VU32("track_id.id");
  CoverColorsFrame c;
  const Bytes f = frameVec("cover_colors");
  CHECK(parseCoverColors(f.data(), f.size(), c));
  CHECK_EQ(c.trackId, tid);
  CHECK(c.hasColors());
  CHECK_EQ(c.main[0], 0xFDu);
  CHECK_EQ(c.main[1], 0x80u);
  CHECK_EQ(c.main[2], 0x3Bu);
  CHECK_EQ(c.second[0], 0xAEu);
  CHECK_EQ(c.second[2], 0x36u);
  const Bytes none = frameVec("cover_colors_none");
  CHECK(parseCoverColors(none.data(), none.size(), c));
  CHECK(!c.hasColors());
  CHECK(!parseCoverColors(f.data(), f.size() - 1, c));  // cut short
  CHECK(!parseCoverColors(frameVec("tempo").data(), frameVec("tempo").size(), c));

  LyricsMoodsFrame m;
  const Bytes mf = frameVec("lyrics_moods");
  CHECK(parseLyricsMoods(mf.data(), mf.size(), m));
  CHECK_EQ(m.trackId, tid);
  CHECK_EQ(m.first, 1u);
  CHECK_EQ(m.count, 4u);
  CHECK(Bytes(m.moods, m.moods + m.count) == Bytes({0, 2, 1, 5}));
  CHECK(!parseLyricsMoods(mf.data(), mf.size() - 1, m));  // a mood missing
  CHECK(parseLyricsMoods(Bytes({0x53, 1, 0, 0, 0, 0, 0, 0}).data(), 8, m));  // zero moods is fine
  CHECK_EQ(m.count, 0u);

  Recorder rec;
  Receiver rx(rec);
  feedFrames(rx, {frameVec("track"), frameVec("cover_colors"), frameVec("lyrics_begin"), frameVec("lyrics_moods")});
  CHECK(rec.events.size() == 4u && rec.events[1] == "cover_colors" && rec.events[3] == "lyrics_moods");
  CHECK_EQ(rec.colors.trackId, tid);
  CHECK_EQ(rec.moodsTrack, tid);
  CHECK_EQ(rec.moodsFirst, 1u);
  CHECK(rec.moods == std::vector<uint8_t>({0, 2, 1, 5}));
  CHECK_EQ(rx.stats().malformedFrames, 0u);

  DeviceInfo info;
  info.artFormat = ArtFormat::Jpeg;
  info.artWidth = 220;
  info.artHeight = 220;
  info.maxArtBytes = 24576;
  info.features = kFeatureDisplay | kFeatureControls | kFeatureDisplaySettings | kFeatureLyrics | kFeatureUpdateMode |
                  kFeatureShows | kFeatureEyes | kFeatureColors;
  info.firmwareName = "MusicLink C3 1.5";
  info.maxLyricsBytes = 8192;
  info.buildId = "nowplaying-c3@1.5.0+3f2a1b0";
  uint8_t ib[kMaxInfoSize];
  const size_t in = encodeInfo(ib, sizeof ib, info);
  CHECK_BYTES(Bytes(ib, ib + in), VB("info_example_v15"));
}

TEST(v16_power_off_and_line_art_frames) {
  const uint32_t tid = VU32("track_id.id");
  CHECK(parsePowerOff(frameVec("power_off").data(), 1));
  CHECK(!parsePowerOff(frameVec("tempo").data(), frameVec("tempo").size()));

  const Bytes bf = frameVec("line_art_begin");
  LineArtBeginFrame b;
  CHECK(parseLineArtBegin(bf.data(), bf.size(), b));
  CHECK_EQ(b.trackId, tid);
  CHECK_EQ(b.index, 2u);
  const char* text = "Caf\xC3\xA9 \xE2\x98\x95 \xE6\x97\xA5\xE6\x9C\xAC";
  CHECK_EQ(b.textCrc, crc32(text, strlen(text)));
  CHECK_EQ(b.width, 240u);
  CHECK_EQ(b.height, 320u);
  CHECK_EQ(b.bpp, 4u);
  CHECK_EQ(b.size, 6u);
  CHECK_EQ(b.wordCount, 2u);
  CHECK_EQ(b.words[0].x, 14);
  CHECK_EQ(b.words[0].w, 3u);
  CHECK_EQ(b.words[1].x, -2);  // (may start off screen)
  CHECK_EQ(b.words[1].y, 160);
  CHECK_EQ(b.words[1].at, 450u);
  CHECK(!parseLineArtBegin(bf.data(), bf.size() - 1, b));  // a word cut short
  CHECK_EQ(lineArtWordBytes(3, 2, 4), 4u);
  CHECK_EQ(lineArtWordBytes(2, 2, 4), 2u);
  CHECK_EQ(lineArtWordBytes(5, 3, 2), 6u);

  const Bytes df = frameVec("line_art_data");
  LineArtDataFrame d;
  CHECK(parseLineArtData(df.data(), df.size(), d));
  CHECK_EQ(d.index, 2u);
  CHECK_EQ(d.offset, 0u);
  CHECK_EQ(d.length, 6u);
  CHECK_EQ(d.data[0], 0x0Fu);

  Recorder rec;
  Receiver rx(rec);
  feedFrames(rx, {frameVec("power_off"), bf, df});
  CHECK(rec.events == std::vector<std::string>({"power_off", "line_art_begin", "line_art_data"}));
  CHECK_EQ(rec.lineArtBytes, 6u);
  CHECK_EQ(rx.stats().malformedFrames, 0u);

  DeviceInfo info;
  info.artFormat = ArtFormat::Jpeg;
  info.artWidth = 220;
  info.artHeight = 220;
  info.maxArtBytes = 24576;
  info.features = kFeatureDisplay | kFeatureControls | kFeatureDisplaySettings | kFeatureLyrics | kFeatureUpdateMode |
                  kFeatureShows | kFeatureEyes | kFeatureColors;
  info.firmwareName = "MusicLink C3 1.6";
  info.maxLyricsBytes = 8192;
  info.buildId = "nowplaying-c3@1.6.0+3f2a1b0";
  info.features2 = kFeature2PowerOff | kFeature2DrawnLyrics;
  info.lineArtBytes = 16384;
  info.screenWidth = 240;
  info.screenHeight = 320;
  uint8_t ib[kMaxInfoSize];
  const size_t in = encodeInfo(ib, sizeof ib, info);
  CHECK_BYTES(Bytes(ib, ib + in), VB("info_example_v16"));
  CHECK_EQ(encodeInfo(ib, in - 1, info), 0u);
  // the largest INFO still fits
  const std::string longName(300, 'n'), longBuild(100, 'b');
  info.firmwareName = longName.c_str();
  info.buildId = longBuild.c_str();
  CHECK_EQ(encodeInfo(ib, sizeof ib, info), kMaxInfoSize);
  // no buildId: an empty one is sent in front of the v1.6 fields
  info.firmwareName = "x";
  info.buildId = nullptr;
  const size_t n2 = encodeInfo(ib, sizeof ib, info);
  CHECK_EQ(n2, 12u + 2u + 2u + 1u + 7u);
  CHECK_EQ(ib[16], 0u);
  CHECK_EQ(ib[17], 3u);
}

TEST(v16_line_art_store) {
  LineArtStore st;
  st.configure(8);
  std::vector<uint8_t> mem(24);
  const Bytes bf = frameVec("line_art_begin"), df = frameVec("line_art_data");
  LineArtBeginFrame b;
  LineArtDataFrame d;
  CHECK(parseLineArtBegin(bf.data(), bf.size(), b));
  CHECK(parseLineArtData(df.data(), df.size(), d));
  CHECK(!st.begin(b));  // no memory lent yet
  st.setMemory(mem.data(), 23);  // too little for three slots
  CHECK(!st.hasMemory());
  st.setMemory(mem.data(), mem.size());
  CHECK(st.hasMemory());
  CHECK(st.begin(b));
  const uint8_t* px = nullptr;
  CHECK(st.find(b.trackId, 2, b.textCrc, 240, 320, &px) == nullptr);  // not complete yet
  LineArtDataFrame half = d;
  half.length = 4;
  CHECK(st.add(half));
  LineArtDataFrame rest = d;
  rest.offset = 4;
  rest.data = d.data + 4;
  rest.length = 2;
  const uint32_t v = st.version();
  CHECK(st.add(rest));
  CHECK(st.version() != v);
  const LineArtStore::Slot* s = st.find(b.trackId, 2, b.textCrc, 240, 320, &px);
  CHECK(s != nullptr);
  CHECK(px == mem.data() + 2 * 8);  // slot 2 % 3
  CHECK(Bytes(px, px + 6) == Bytes({0x0F, 0x80, 0xFF, 0xF0, 0x7F, 0xF7}));
  CHECK(!st.add(rest));  // already complete
  // any mismatch: drawn by the device itself
  CHECK(st.find(b.trackId + 1, 2, b.textCrc, 240, 320, &px) == nullptr);
  CHECK(st.find(b.trackId, 5, b.textCrc, 240, 320, &px) == nullptr);  // (same slot, other line)
  CHECK(st.find(b.trackId, 2, b.textCrc ^ 1, 240, 320, &px) == nullptr);  // the text changed
  CHECK(st.find(b.trackId, 2, b.textCrc, 320, 240, &px) == nullptr);      // rotated since
  // out-of-order data empties the slot
  CHECK(st.begin(b));
  CHECK(!st.add(rest));
  CHECK(!st.add(half));
  CHECK(st.find(b.trackId, 2, b.textCrc, 240, 320, &px) == nullptr);
  // refused lines: too big, a bad size total, a bad depth, an empty word
  LineArtBeginFrame big = b;
  big.words[0].w = 9;  // 9x2 @4 bpp = 10 bytes + 2 = 12 > 8
  big.size = 12;
  CHECK(!st.begin(big));
  LineArtBeginFrame wrong = b;
  wrong.size = 5;
  CHECK(!st.begin(wrong));
  LineArtBeginFrame depth = b;
  depth.bpp = 8;
  CHECK(!st.begin(depth));
  LineArtBeginFrame empty = b;
  empty.words[1].h = 0;
  CHECK(!st.begin(empty));
  // 2 bpp works; taking the memory back empties everything
  LineArtBeginFrame two = b;
  two.bpp = 2;
  two.size = 2 + 2;  // 3x2 -> 1 byte a row, 2x2 -> 1 byte a row
  CHECK(st.begin(two));
  st.setMemory(nullptr, 0);
  CHECK(!st.hasMemory());
  CHECK(st.find(b.trackId, 2, b.textCrc, 240, 320, &px) == nullptr);
}

int main() {
  int failedTests = 0;
  for (const TestCase& t : registry()) {
    const int before = g_failures;
    t.fn();
    const bool ok = g_failures == before;
    if (!ok) ++failedTests;
    std::printf("[%s] %s\n", ok ? " OK " : "FAIL", t.name);
  }
  std::printf("\n%zu tests, %d checks, %d failed checks, %d failed tests\n", registry().size(), g_checks, g_failures,
              failedTests);
  return g_failures == 0 ? 0 : 1;
}

TEST(v110_cover_motion) {
  const uint32_t tid = VU32("track_id.id");
  const Bytes f = frameVec("cover_motion");
  CoverMotionFrame m;
  CHECK(parseCoverMotion(f.data(), f.size(), m));
  CHECK_EQ(m.trackId, tid);
  CHECK_EQ(m.artCrc, VU32("art_payload_crc32"));
  CHECK_EQ(m.size, 220u);
  CHECK_EQ(m.regions, 2u);
  CHECK_EQ(m.patches, 3u);
  CoverMotionReader rd(m);
  MotionRegionView r;
  MotionPatchView p;
  CHECK(rd.nextRegion(r));
  CHECK(r.rule == MotionRule::Spin);
  CHECK_EQ(r.speed, 16);
  CHECK_EQ(r.patchCount, 1u);
  CHECK(rd.nextPatch(p));
  CHECK_EQ(p.x, 45u);
  CHECK_EQ(p.w, 40u);
  CHECK_EQ(p.runCount, 0u);  // the whole box moves
  CHECK(rd.nextRegion(r));
  CHECK(r.rule == MotionRule::Twinkle);
  CHECK_EQ(r.patchCount, 2u);
  CHECK(rd.nextPatch(p));
  CHECK(rd.nextPatch(p));
  CHECK_EQ(p.x, 30u);
  CHECK_EQ(p.runCount, 2u);
  CHECK_EQ(p.runs[0], 1u);
  CHECK_EQ(p.runs[1], 4u);
  CHECK(!rd.nextRegion(r));  // that was all

  // "keep it still": no regions
  const Bytes none = frameVec("cover_motion_none");
  CHECK(parseCoverMotion(none.data(), none.size(), m));
  CHECK_EQ(m.regions, 0u);

  // broken frames are refused whole
  CHECK(!parseCoverMotion(f.data(), f.size() - 1, m));  // cut short
  CHECK(!parseCoverMotion(f.data(), 10, m));            // no header
  Bytes b = f;
  b[0] = 0x14;                                           // another frame
  CHECK(!parseCoverMotion(b.data(), b.size(), m));
  b = f;
  b[9] = 30;                                             // patches outside a 30 px cover
  CHECK(!parseCoverMotion(b.data(), b.size(), m));
  b = f;
  b[10] = 9;                                             // more regions than the limit
  CHECK(!parseCoverMotion(b.data(), b.size(), m));
  b = f;
  b[11] = 10;                                            // a rule from a later version: allowed
  CHECK(parseCoverMotion(b.data(), b.size(), m));        // (that region stays still)
  b = f;
  b.back() = 6;                                          // mask runs longer than the 3x2 patch
  CHECK(!parseCoverMotion(b.data(), b.size(), m));
  b = f;
  b.push_back(0);                                        // bytes after the last region: a later
  CHECK(parseCoverMotion(b.data(), b.size(), m));        // version's fields, ignored (§3)

  // the receiver hands it on, raw
  struct L : ReceiverListener {
    size_t got = 0;
    uint32_t track = 0;
    void onCoverMotion(const CoverMotionFrame& c, const uint8_t*, size_t len) override {
      got = len;
      track = c.trackId;
    }
  } l;
  Receiver rx(l);
  rx.onFrame(f.data(), f.size());
  CHECK_EQ(l.got, f.size());
  CHECK_EQ(l.track, tid);

  // INFO features2 bit 4
  DeviceInfo info;
  info.artFormat = ArtFormat::Jpeg;
  info.artWidth = 220;
  info.artHeight = 220;
  info.maxArtBytes = 24576;
  info.features = 0xFF;
  info.firmwareName = "MusicLink C3 1.10";
  info.maxLyricsBytes = 8192;
  info.buildId = "nowplaying-c3@1.9.0+3f2a1b0";
  info.features2 = kFeature2PowerOff | kFeature2DrawnLyrics | kFeature2CoverMotion;
  info.lineArtBytes = 16384;
  info.screenWidth = 240;
  info.screenHeight = 320;
  uint8_t ib[kMaxInfoSize];
  const size_t in = encodeInfo(ib, sizeof ib, info);
  CHECK_BYTES(Bytes(ib, ib + in), VB("info_example_v110"));
}
