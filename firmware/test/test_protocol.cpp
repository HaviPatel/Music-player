// Host unit tests for the portable MusicLink protocol layer.
// Every byte-level expectation comes from docs/protocol-vectors.json (via the generated
// vectors.h); hand-built frames are only used for error paths the vectors don't cover,
// and the helpers that build them are themselves checked against the vectors.
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

#include "MusicLinkProtocol.h"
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
  CHECK_EQ(d.mode, 1);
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
  CHECK_EQ(n, kMaxInfoSize);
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
