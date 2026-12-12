// MusicLinkProtocol.cpp — portable protocol implementation (see MusicLinkProtocol.h).
#include "MusicLinkProtocol.h"

#include <stdlib.h>
#include <string.h>

namespace musiclink {

// ---------------------------------------------------------------------------
// Names
// ---------------------------------------------------------------------------
const char* toString(PlayState s) {
  switch (s) {
    case PlayState::Stopped: return "STOPPED";
    case PlayState::Playing: return "PLAYING";
    case PlayState::Paused: return "PAUSED";
    case PlayState::Buffering: return "BUFFERING";
  }
  return "UNKNOWN";
}

const char* toString(ArtStatus s) {
  switch (s) {
    case ArtStatus::Ok: return "OK";
    case ArtStatus::CrcMismatch: return "CRC_MISMATCH";
    case ArtStatus::TooLarge: return "TOO_LARGE";
    case ArtStatus::NoMemory: return "NO_MEMORY";
    case ArtStatus::UnsupportedFormat: return "UNSUPPORTED_FORMAT";
    case ArtStatus::Aborted: return "ABORTED";
  }
  return "UNKNOWN";
}

const char* toString(ArtFormat f) {
  switch (f) {
    case ArtFormat::None: return "NONE";
    case ArtFormat::Jpeg: return "JPEG";
    case ArtFormat::Rgb565: return "RGB565";
  }
  return "UNKNOWN";
}

const char* toString(Command c) {
  switch (c) {
    case Command::Play: return "PLAY";
    case Command::Pause: return "PAUSE";
    case Command::Toggle: return "TOGGLE";
    case Command::Next: return "NEXT";
    case Command::Previous: return "PREVIOUS";
    case Command::SeekTo: return "SEEK_TO";
  }
  return "UNKNOWN";
}

// ---------------------------------------------------------------------------
// CRC-32
// ---------------------------------------------------------------------------
namespace {

// Reflected CRC-32 (poly 0xEDB88320) lookup table. A literal so it also builds as C++11
// (arduino-esp32 2.0.x compiles with -std=gnu++11; 3.x with gnu++2b).
static const uint32_t kCrcTable[256] = {
    0x00000000u, 0x77073096u, 0xEE0E612Cu, 0x990951BAu, 0x076DC419u, 0x706AF48Fu,
    0xE963A535u, 0x9E6495A3u, 0x0EDB8832u, 0x79DCB8A4u, 0xE0D5E91Eu, 0x97D2D988u,
    0x09B64C2Bu, 0x7EB17CBDu, 0xE7B82D07u, 0x90BF1D91u, 0x1DB71064u, 0x6AB020F2u,
    0xF3B97148u, 0x84BE41DEu, 0x1ADAD47Du, 0x6DDDE4EBu, 0xF4D4B551u, 0x83D385C7u,
    0x136C9856u, 0x646BA8C0u, 0xFD62F97Au, 0x8A65C9ECu, 0x14015C4Fu, 0x63066CD9u,
    0xFA0F3D63u, 0x8D080DF5u, 0x3B6E20C8u, 0x4C69105Eu, 0xD56041E4u, 0xA2677172u,
    0x3C03E4D1u, 0x4B04D447u, 0xD20D85FDu, 0xA50AB56Bu, 0x35B5A8FAu, 0x42B2986Cu,
    0xDBBBC9D6u, 0xACBCF940u, 0x32D86CE3u, 0x45DF5C75u, 0xDCD60DCFu, 0xABD13D59u,
    0x26D930ACu, 0x51DE003Au, 0xC8D75180u, 0xBFD06116u, 0x21B4F4B5u, 0x56B3C423u,
    0xCFBA9599u, 0xB8BDA50Fu, 0x2802B89Eu, 0x5F058808u, 0xC60CD9B2u, 0xB10BE924u,
    0x2F6F7C87u, 0x58684C11u, 0xC1611DABu, 0xB6662D3Du, 0x76DC4190u, 0x01DB7106u,
    0x98D220BCu, 0xEFD5102Au, 0x71B18589u, 0x06B6B51Fu, 0x9FBFE4A5u, 0xE8B8D433u,
    0x7807C9A2u, 0x0F00F934u, 0x9609A88Eu, 0xE10E9818u, 0x7F6A0DBBu, 0x086D3D2Du,
    0x91646C97u, 0xE6635C01u, 0x6B6B51F4u, 0x1C6C6162u, 0x856530D8u, 0xF262004Eu,
    0x6C0695EDu, 0x1B01A57Bu, 0x8208F4C1u, 0xF50FC457u, 0x65B0D9C6u, 0x12B7E950u,
    0x8BBEB8EAu, 0xFCB9887Cu, 0x62DD1DDFu, 0x15DA2D49u, 0x8CD37CF3u, 0xFBD44C65u,
    0x4DB26158u, 0x3AB551CEu, 0xA3BC0074u, 0xD4BB30E2u, 0x4ADFA541u, 0x3DD895D7u,
    0xA4D1C46Du, 0xD3D6F4FBu, 0x4369E96Au, 0x346ED9FCu, 0xAD678846u, 0xDA60B8D0u,
    0x44042D73u, 0x33031DE5u, 0xAA0A4C5Fu, 0xDD0D7CC9u, 0x5005713Cu, 0x270241AAu,
    0xBE0B1010u, 0xC90C2086u, 0x5768B525u, 0x206F85B3u, 0xB966D409u, 0xCE61E49Fu,
    0x5EDEF90Eu, 0x29D9C998u, 0xB0D09822u, 0xC7D7A8B4u, 0x59B33D17u, 0x2EB40D81u,
    0xB7BD5C3Bu, 0xC0BA6CADu, 0xEDB88320u, 0x9ABFB3B6u, 0x03B6E20Cu, 0x74B1D29Au,
    0xEAD54739u, 0x9DD277AFu, 0x04DB2615u, 0x73DC1683u, 0xE3630B12u, 0x94643B84u,
    0x0D6D6A3Eu, 0x7A6A5AA8u, 0xE40ECF0Bu, 0x9309FF9Du, 0x0A00AE27u, 0x7D079EB1u,
    0xF00F9344u, 0x8708A3D2u, 0x1E01F268u, 0x6906C2FEu, 0xF762575Du, 0x806567CBu,
    0x196C3671u, 0x6E6B06E7u, 0xFED41B76u, 0x89D32BE0u, 0x10DA7A5Au, 0x67DD4ACCu,
    0xF9B9DF6Fu, 0x8EBEEFF9u, 0x17B7BE43u, 0x60B08ED5u, 0xD6D6A3E8u, 0xA1D1937Eu,
    0x38D8C2C4u, 0x4FDFF252u, 0xD1BB67F1u, 0xA6BC5767u, 0x3FB506DDu, 0x48B2364Bu,
    0xD80D2BDAu, 0xAF0A1B4Cu, 0x36034AF6u, 0x41047A60u, 0xDF60EFC3u, 0xA867DF55u,
    0x316E8EEFu, 0x4669BE79u, 0xCB61B38Cu, 0xBC66831Au, 0x256FD2A0u, 0x5268E236u,
    0xCC0C7795u, 0xBB0B4703u, 0x220216B9u, 0x5505262Fu, 0xC5BA3BBEu, 0xB2BD0B28u,
    0x2BB45A92u, 0x5CB36A04u, 0xC2D7FFA7u, 0xB5D0CF31u, 0x2CD99E8Bu, 0x5BDEAE1Du,
    0x9B64C2B0u, 0xEC63F226u, 0x756AA39Cu, 0x026D930Au, 0x9C0906A9u, 0xEB0E363Fu,
    0x72076785u, 0x05005713u, 0x95BF4A82u, 0xE2B87A14u, 0x7BB12BAEu, 0x0CB61B38u,
    0x92D28E9Bu, 0xE5D5BE0Du, 0x7CDCEFB7u, 0x0BDBDF21u, 0x86D3D2D4u, 0xF1D4E242u,
    0x68DDB3F8u, 0x1FDA836Eu, 0x81BE16CDu, 0xF6B9265Bu, 0x6FB077E1u, 0x18B74777u,
    0x88085AE6u, 0xFF0F6A70u, 0x66063BCAu, 0x11010B5Cu, 0x8F659EFFu, 0xF862AE69u,
    0x616BFFD3u, 0x166CCF45u, 0xA00AE278u, 0xD70DD2EEu, 0x4E048354u, 0x3903B3C2u,
    0xA7672661u, 0xD06016F7u, 0x4969474Du, 0x3E6E77DBu, 0xAED16A4Au, 0xD9D65ADCu,
    0x40DF0B66u, 0x37D83BF0u, 0xA9BCAE53u, 0xDEBB9EC5u, 0x47B2CF7Fu, 0x30B5FFE9u,
    0xBDBDF21Cu, 0xCABAC28Au, 0x53B39330u, 0x24B4A3A6u, 0xBAD03605u, 0xCDD70693u,
    0x54DE5729u, 0x23D967BFu, 0xB3667A2Eu, 0xC4614AB8u, 0x5D681B02u, 0x2A6F2B94u,
    0xB40BBE37u, 0xC30C8EA1u, 0x5A05DF1Bu, 0x2D02EF8Du,
};

uint32_t crcUpdate(uint32_t state, const uint8_t* p, size_t len) {
  for (size_t i = 0; i < len; ++i) state = kCrcTable[(state ^ p[i]) & 0xFFu] ^ (state >> 8);
  return state;
}

// ---- little-endian helpers ----
inline uint16_t rd16(const uint8_t* p) { return static_cast<uint16_t>(p[0] | (p[1] << 8)); }
inline uint32_t rd32(const uint8_t* p) {
  return static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[1]) << 8) |
         (static_cast<uint32_t>(p[2]) << 16) | (static_cast<uint32_t>(p[3]) << 24);
}
inline void wr16(uint8_t* p, uint16_t v) {
  p[0] = static_cast<uint8_t>(v);
  p[1] = static_cast<uint8_t>(v >> 8);
}
inline void wr32(uint8_t* p, uint32_t v) {
  p[0] = static_cast<uint8_t>(v);
  p[1] = static_cast<uint8_t>(v >> 8);
  p[2] = static_cast<uint8_t>(v >> 16);
  p[3] = static_cast<uint8_t>(v >> 24);
}

inline bool isType(const uint8_t* f, size_t len, FrameType t) {
  return f != nullptr && len >= 1 && f[0] == static_cast<uint8_t>(t);
}

// Validates a `str` at `pos`; on success advances pos past it.
inline bool skipStr(const uint8_t* f, size_t len, size_t& pos) {
  if (pos >= len) return false;
  const size_t n = f[pos];
  if (len - pos - 1 < n) return false;
  pos += 1 + n;
  return true;
}

inline void copyStr(const uint8_t* f, size_t& pos, char* dst) {
  const size_t n = f[pos];  // <= 255 < kStringCapacity
  memcpy(dst, f + pos + 1, n);
  dst[n] = '\0';
  pos += 1 + n;
}

}  // namespace

uint32_t crc32(const void* data, size_t len) {
  return crcUpdate(0xFFFFFFFFu, static_cast<const uint8_t*>(data), len) ^ 0xFFFFFFFFu;
}

void Crc32::update(const void* data, size_t len) {
  state_ = crcUpdate(state_, static_cast<const uint8_t*>(data), len);
}

uint32_t computeTrackId(const char* title, const char* artist, const char* album) {
  static const uint8_t kNul = 0;
  Crc32 c;
  c.update(title, strlen(title));
  c.update(&kNul, 1);
  c.update(artist, strlen(artist));
  c.update(&kNul, 1);
  c.update(album, strlen(album));
  return c.value();
}

size_t utf8TruncatedLength(const char* s, size_t maxBytes) {
  const size_t len = strlen(s);
  if (len <= maxBytes) return len;
  size_t n = maxBytes;
  // Back up while the byte at the cut is a continuation byte (10xxxxxx): the cut
  // would otherwise split that code point.
  while (n > 0 && (static_cast<uint8_t>(s[n]) & 0xC0u) == 0x80u) --n;
  return n;
}

// ---------------------------------------------------------------------------
// Parsers
// ---------------------------------------------------------------------------
void TrackInfo::clear() {
  id = 0;
  durationMs = 0;
  title[0] = artist[0] = album[0] = source[0] = '\0';
}

bool parseHello(const uint8_t* f, size_t len, HelloFrame& out) {
  if (!isType(f, len, FrameType::Hello) || len < 3) return false;
  out.protocolVersion = f[1];
  out.flags = f[2];
  return true;
}

bool parseTrack(const uint8_t* f, size_t len, TrackInfo& out) {
  if (!isType(f, len, FrameType::Track) || len < 9) return false;
  size_t pos = 9;
  for (int i = 0; i < 4; ++i) {
    if (!skipStr(f, len, pos)) return false;
  }
  out.id = rd32(f + 1);
  out.durationMs = rd32(f + 5);
  pos = 9;
  copyStr(f, pos, out.title);
  copyStr(f, pos, out.artist);
  copyStr(f, pos, out.album);
  copyStr(f, pos, out.source);
  return true;
}

bool parsePlayback(const uint8_t* f, size_t len, PlaybackInfo& out) {
  if (!isType(f, len, FrameType::Playback) || len < 9) return false;
  out.state = static_cast<PlayState>(f[1]);
  out.positionMs = rd32(f + 2);
  out.rate = rd16(f + 6);
  out.actions = f[8];
  return true;
}

bool parseArtBegin(const uint8_t* f, size_t len, ArtBeginFrame& out) {
  if (!isType(f, len, FrameType::ArtBegin) || len < 22) return false;
  out.artId = rd32(f + 1);
  out.trackId = rd32(f + 5);
  out.format = f[9];
  out.width = rd16(f + 10);
  out.height = rd16(f + 12);
  out.size = rd32(f + 14);
  out.crc32 = rd32(f + 18);
  return true;
}

bool parseArtChunk(const uint8_t* f, size_t len, ArtChunkFrame& out) {
  if (!isType(f, len, FrameType::ArtChunk) || len < 9) return false;
  out.artId = rd32(f + 1);
  out.offset = rd32(f + 5);
  out.data = f + 9;
  out.length = len - 9;
  return true;
}

bool parseArtEnd(const uint8_t* f, size_t len, uint32_t& artId) {
  if (!isType(f, len, FrameType::ArtEnd) || len < 5) return false;
  artId = rd32(f + 1);
  return true;
}

bool parseArtClear(const uint8_t* f, size_t len, uint32_t& trackId) {
  if (!isType(f, len, FrameType::ArtClear) || len < 5) return false;
  trackId = rd32(f + 1);
  return true;
}

bool parseSessionClear(const uint8_t* f, size_t len) { return isType(f, len, FrameType::SessionClear); }

// ---------------------------------------------------------------------------
// v1.1 §9.2 display settings
// ---------------------------------------------------------------------------
namespace {
template <typename T>
T clampTo(T v, T lo, T hi) {
  return v < lo ? lo : (v > hi ? hi : v);
}
}  // namespace

void DisplaySettings::clamp() {
  contrast = clampTo<uint16_t>(contrast, 500, 2000);
  blackLevel = clampTo<uint16_t>(blackLevel, 0, 300);
  gamma = clampTo<uint16_t>(gamma, 500, 2000);
  saturation = clampTo<uint16_t>(saturation, 0, 2000);
  rotation = clampTo<uint8_t>(rotation, 0, 3);
  mode = clampTo<uint8_t>(mode, 0, 3);  // (2 = eyes, 3 = picture: devices without them use 0 instead)
  flags &= static_cast<uint8_t>(kDisplayLandscapeLyrics | kDisplayShowProgress);
}

bool DisplaySettings::operator==(const DisplaySettings& o) const {
  return brightness == o.brightness && contrast == o.contrast && blackLevel == o.blackLevel && gamma == o.gamma &&
         saturation == o.saturation && rotation == o.rotation && mode == o.mode && flags == o.flags;
}

bool parseSetDisplay(const uint8_t* f, size_t len, DisplaySettings& out) {
  if (!isType(f, len, FrameType::SetDisplay) || len < kDisplayStateFrameSize) return false;
  out.brightness = f[1];
  out.contrast = rd16(f + 2);
  out.blackLevel = rd16(f + 4);
  out.gamma = rd16(f + 6);
  out.saturation = rd16(f + 8);
  out.rotation = f[10];
  out.mode = f[11];
  out.flags = f[12];
  return true;
}

size_t encodeMemory(uint8_t* out, size_t cap, const MemoryReport& m) {
  if (out == nullptr || cap < kMemoryFrameSize) return 0;
  out[0] = static_cast<uint8_t>(FrameType::Memory);
  wr32(out + 1, m.freeHeap);
  wr32(out + 5, m.largestBlock);
  wr32(out + 9, m.lowestFree);
  out[13] = m.flags;
  return kMemoryFrameSize;
}

size_t encodeDisplayState(uint8_t* out, size_t cap, const DisplaySettings& s) {
  if (out == nullptr || cap < kDisplayStateFrameSize) return 0;
  out[0] = static_cast<uint8_t>(FrameType::DisplayState);
  out[1] = s.brightness;
  wr16(out + 2, s.contrast);
  wr16(out + 4, s.blackLevel);
  wr16(out + 6, s.gamma);
  wr16(out + 8, s.saturation);
  out[10] = s.rotation;
  out[11] = s.mode;
  out[12] = s.flags;
  return kDisplayStateFrameSize;
}

// ---------------------------------------------------------------------------
// v1.1 §9.3 lyrics
// ---------------------------------------------------------------------------
bool parseLyricsBegin(const uint8_t* f, size_t len, LyricsBeginFrame& out) {
  if (!isType(f, len, FrameType::LyricsBegin) || len < 8) return false;
  out.trackId = rd32(f + 1);
  out.lineCount = rd16(f + 5);
  out.flags = f[7];
  return true;
}

bool parseLyricsLines(const uint8_t* f, size_t len, LyricsLinesFrame& out) {
  if (!isType(f, len, FrameType::LyricsLines) || len < 8) return false;
  const uint8_t count = f[7];
  size_t pos = 8;
  for (uint8_t i = 0; i < count; ++i) {
    if (len - pos < 4) return false;
    pos += 4;
    if (!skipStr(f, len, pos)) return false;
  }
  out.trackId = rd32(f + 1);
  out.firstIndex = rd16(f + 5);
  out.count = count;
  out.lines = f + 8;
  out.linesLength = pos - 8;  // trailing bytes after the last line are ignored
  return true;
}

bool parseLyricsNone(const uint8_t* f, size_t len, uint32_t& trackId) {
  if (!isType(f, len, FrameType::LyricsNone) || len < 5) return false;
  trackId = rd32(f + 1);
  return true;
}

bool parseTempo(const uint8_t* f, size_t len, uint32_t& trackId, uint16_t& bpmX100) {
  if (!isType(f, len, FrameType::Tempo) || len < 7) return false;
  trackId = rd32(f + 1);
  bpmX100 = rd16(f + 5);
  return true;
}

// ---------------------------------------------------------------------------
// v1.5 §13 cover colours, lyric feelings
// ---------------------------------------------------------------------------
bool parseCoverColors(const uint8_t* f, size_t len, CoverColorsFrame& out) {
  if (!isType(f, len, FrameType::CoverColors) || len < 12) return false;
  out.trackId = rd32(f + 1);
  out.flags = f[5];
  for (int i = 0; i < 3; ++i) {
    out.main[i] = f[6 + i];
    out.second[i] = f[9 + i];
  }
  return true;
}

bool parseLyricsMoods(const uint8_t* f, size_t len, LyricsMoodsFrame& out) {
  if (!isType(f, len, FrameType::LyricsMoods) || len < 8) return false;
  out.trackId = rd32(f + 1);
  out.first = rd16(f + 5);
  out.count = f[7];
  if (len < 8u + out.count) return false;
  out.moods = f + 8;
  return true;
}

// ---------------------------------------------------------------------------
// v1.10 §18 living covers
// ---------------------------------------------------------------------------
bool CoverMotionReader::nextRegion(MotionRegionView& r) {
  if (end_ - p_ < 4) return false;
  r.rule = static_cast<MotionRule>(p_[0] <= kMaxMotionRule ? p_[0] : 0);
  r.speed = static_cast<int8_t>(p_[1]);
  r.amount = p_[2];
  r.patchCount = p_[3];
  p_ += 4;
  return true;
}

bool CoverMotionReader::nextPatch(MotionPatchView& v) {
  if (end_ - p_ < 6) return false;
  v.x = p_[0];
  v.y = p_[1];
  v.w = p_[2];
  v.h = p_[3];
  v.runCount = rd16(p_ + 4);
  p_ += 6;
  if (static_cast<size_t>(end_ - p_) < v.runCount) return false;
  v.runs = p_;
  p_ += v.runCount;
  return true;
}

bool parseCoverMotion(const uint8_t* f, size_t len, CoverMotionFrame& out) {
  if (!isType(f, len, FrameType::CoverMotion) || len < 11) return false;
  CoverMotionFrame m;
  m.trackId = rd32(f + 1);
  m.artCrc = rd32(f + 5);
  m.size = f[9];
  m.regions = f[10];
  m.body = f + 11;
  m.bodyLen = len - 11;
  if (m.regions > kMaxMotionRegions || (m.regions > 0 && m.size < 8)) return false;
  CoverMotionReader rd(m);
  for (uint8_t i = 0; i < m.regions; ++i) {
    MotionRegionView r;
    if (!rd.nextRegion(r) || r.patchCount == 0) return false;
    m.patches = static_cast<uint16_t>(m.patches + r.patchCount);
    if (m.patches > kMaxMotionPatches) return false;
    for (uint8_t k = 0; k < r.patchCount; ++k) {
      MotionPatchView p;
      if (!rd.nextPatch(p) || p.w == 0 || p.h == 0) return false;
      if (static_cast<unsigned>(p.x) + p.w > m.size || static_cast<unsigned>(p.y) + p.h > m.size) return false;
      uint32_t sum = 0;
      for (uint16_t j = 0; j < p.runCount; ++j) sum += p.runs[j];
      if (sum > static_cast<uint32_t>(p.w) * p.h) return false;
    }
  }
  out = m;  // (bytes after the last region: a later version's, ignored as §3 says)
  return true;
}

// ---------------------------------------------------------------------------
// v1.6 §14 switching off, drawn lyrics
// ---------------------------------------------------------------------------
bool parsePowerOff(const uint8_t* f, size_t len) { return isType(f, len, FrameType::PowerOff); }

uint32_t lineArtWordBytes(uint16_t w, uint16_t h, uint8_t bpp) {
  return (static_cast<uint32_t>(w) * bpp + 7u) / 8u * h;
}

bool parseLineArtBegin(const uint8_t* f, size_t len, LineArtBeginFrame& out) {
  if (!isType(f, len, FrameType::LineArtBegin) || len < 21) return false;
  const uint8_t n = f[20];
  if (n == 0 || n > kLineArtMaxWords || len < 21u + 10u * n) return false;
  LineArtBeginFrame b;
  b.trackId = rd32(f + 1);
  b.index = rd16(f + 5);
  b.textCrc = rd32(f + 7);
  b.width = rd16(f + 11);
  b.height = rd16(f + 13);
  b.bpp = f[15];
  b.size = rd32(f + 16);
  b.wordCount = n;
  for (uint8_t i = 0; i < n; ++i) {
    const uint8_t* w = f + 21 + 10 * i;
    b.words[i].x = static_cast<int16_t>(rd16(w));
    b.words[i].y = static_cast<int16_t>(rd16(w + 2));
    b.words[i].w = rd16(w + 4);
    b.words[i].h = rd16(w + 6);
    b.words[i].at = rd16(w + 8);
  }
  out = b;
  return true;
}

bool parseLineArtData(const uint8_t* f, size_t len, LineArtDataFrame& out) {
  if (!isType(f, len, FrameType::LineArtData) || len < 11) return false;
  out.trackId = rd32(f + 1);
  out.index = rd16(f + 5);
  out.offset = rd32(f + 7);
  out.data = f + 11;
  out.length = len - 11;
  return true;
}

void LineArtStore::setMemory(uint8_t* p, size_t n) {
  mem_ = p != nullptr && slotBytes_ > 0 && n >= kLineArtSlots * static_cast<size_t>(slotBytes_) ? p : nullptr;
  clear();
}

void LineArtStore::clear() {
  for (Slot& s : slots_) {
    s.used = false;
    s.received = 0;
  }
  ++version_;
}

bool LineArtStore::begin(const LineArtBeginFrame& b) {
  Slot& s = slots_[b.index % kLineArtSlots];
  const bool had = s.used;
  s.used = false;
  s.received = 0;
  if (had) ++version_;
  if (mem_ == nullptr || (b.bpp != 2 && b.bpp != 4) || b.size == 0 || b.size > slotBytes_ || b.wordCount == 0 ||
      b.wordCount > kLineArtMaxWords || b.width == 0 || b.height == 0)
    return false;
  uint32_t total = 0;
  for (uint8_t i = 0; i < b.wordCount; ++i) {
    const LineArtWord& w = b.words[i];
    if (w.w == 0 || w.h == 0 || w.w > b.width || w.h > kLineArtMaxWordH || w.h > b.height) return false;
    total += lineArtWordBytes(w.w, w.h, b.bpp);
  }
  if (total != b.size) return false;
  s.head = b;
  s.used = true;
  return true;
}

bool LineArtStore::add(const LineArtDataFrame& d) {
  if (mem_ == nullptr) return false;
  const size_t i = d.index % kLineArtSlots;
  Slot& s = slots_[i];
  if (!s.used || s.head.trackId != d.trackId || s.head.index != d.index || s.complete()) return false;
  if (d.offset != s.received || d.length > s.head.size - s.received) {
    s.used = false;  // out of order or too much: this line won't be whole
    s.received = 0;
    ++version_;
    return false;
  }
  memcpy(slotData(i) + s.received, d.data, d.length);
  s.received += static_cast<uint32_t>(d.length);
  if (s.complete()) ++version_;
  return true;
}

const LineArtStore::Slot* LineArtStore::find(uint32_t trackId, uint16_t index, uint32_t textCrc, uint16_t width,
                                             uint16_t height, const uint8_t** data) const {
  if (mem_ == nullptr) return nullptr;
  const size_t i = index % kLineArtSlots;
  const Slot& s = slots_[i];
  if (!s.complete() || s.head.trackId != trackId || s.head.index != index || s.head.textCrc != textCrc ||
      s.head.width != width || s.head.height != height)
    return nullptr;
  if (data != nullptr) *data = slotData(i);
  return &s;
}

// ---------------------------------------------------------------------------
// v1.2 §10 installs from the phone
// ---------------------------------------------------------------------------
bool parseUpdateMode(const uint8_t* f, size_t len, UpdateModeFrame& out) {
  if (!isType(f, len, FrameType::UpdateMode)) return false;
  size_t pos = 1;
  if (!skipStr(f, len, pos)) return false;
  const size_t n = f[1];
  bool ok = n >= kMinUpdateSecret && n <= kMaxUpdateSecret;
  for (size_t i = 0; ok && i < n; ++i) {
    const uint8_t c = f[2 + i];
    ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9');
  }
  out.valid = ok;
  if (ok) {
    memcpy(out.secret, f + 2, n);
    out.secret[n] = '\0';
  } else {
    out.secret[0] = '\0';
  }
  return true;
}

size_t encodeUpdateStatus(uint8_t* out, size_t cap, UpdateStatus status, const char* ssid) {
  const char* s = ssid != nullptr ? ssid : "";
  const size_t n = utf8TruncatedLength(s, kMaxSsidBytes);
  const size_t total = 3 + n;
  if (out == nullptr || cap < total) return 0;
  out[0] = static_cast<uint8_t>(FrameType::UpdateStatus);
  out[1] = static_cast<uint8_t>(status);
  out[2] = static_cast<uint8_t>(n);
  memcpy(out + 3, s, n);
  return total;
}

const char* toString(UpdateStatus s) {
  switch (s) {
    case UpdateStatus::Ready: return "READY";
    case UpdateStatus::NoUpdater: return "NO_UPDATER";
    case UpdateStatus::UpdaterTooOld: return "UPDATER_TOO_OLD";
    case UpdateStatus::BadSecret: return "BAD_SECRET";
  }
  return "?";
}

bool nextLyricsLine(const LyricsLinesFrame& f, size_t& pos, uint32_t& startMs, const char*& text, uint8_t& textLen) {
  if (f.lines == nullptr || pos + 5 > f.linesLength) return false;
  const uint8_t* p = f.lines + pos;
  const uint8_t n = p[4];
  if (pos + 5 + n > f.linesLength) return false;
  startMs = rd32(p);
  text = reinterpret_cast<const char*>(p + 5);
  textLen = n;
  pos += 5 + n;
  return true;
}

LyricsStore::~LyricsStore() {
  free(text_);
  free(starts_);
  free(offsets_);
}

bool LyricsStore::init(uint16_t maxBytes, uint16_t maxLines) {
  if (text_ != nullptr || maxBytes == 0 || maxLines == 0) return text_ != nullptr;
  poolBytes_ = static_cast<size_t>(maxBytes) + maxLines;  // + one NUL per line
  text_ = static_cast<char*>(malloc(poolBytes_));
  starts_ = static_cast<uint32_t*>(malloc(sizeof(uint32_t) * maxLines));
  offsets_ = static_cast<uint16_t*>(malloc(sizeof(uint16_t) * maxLines));
  if (text_ == nullptr || starts_ == nullptr || offsets_ == nullptr || poolBytes_ > 0xFFFF) {
    free(text_);
    free(starts_);
    free(offsets_);
    text_ = nullptr;
    starts_ = nullptr;
    offsets_ = nullptr;
    poolBytes_ = 0;
    return false;
  }
  maxBytes_ = maxBytes;
  maxLines_ = maxLines;
  return true;
}

size_t LyricsStore::memoryBytes() const {
  return text_ == nullptr ? 0 : poolBytes_ + (sizeof(uint32_t) + sizeof(uint16_t)) * maxLines_;
}

bool LyricsStore::reset(State st, uint32_t trackId) {
  const bool changed = state_ != st || trackId_ != trackId || count_ != 0;
  state_ = st;
  trackId_ = trackId;
  count_ = 0;
  announced_ = 0;
  used_ = 0;
  textBytes_ = 0;
  synced_ = false;
  if (changed) ++version_;
  return changed;
}

bool LyricsStore::clear() { return reset(State::None, 0); }

bool LyricsStore::begin(const LyricsBeginFrame& b) {
  reset(State::Loading, b.trackId);
  synced_ = (b.flags & kLyricsSynced) != 0;
  announced_ = b.lineCount;
  if (announced_ == 0) state_ = State::Ready;
  ++version_;
  return true;
}

bool LyricsStore::addLines(const LyricsLinesFrame& f) {
  if (state_ != State::Loading || f.trackId != trackId_ || text_ == nullptr) return false;
  bool changed = false;
  size_t pos = 0;
  uint32_t start = 0;
  const char* txt = nullptr;
  uint8_t n = 0;
  uint16_t index = f.firstIndex;
  while (nextLyricsLine(f, pos, start, txt, n)) {
    const uint16_t i = index++;
    if (i != count_) continue;  // lines must arrive in order; repeats / gaps are skipped
    if (count_ >= maxLines_ || count_ >= announced_) break;
    size_t len = n;
    if (len > kMaxLyricsLineBytes) len = kMaxLyricsLineBytes;  // phone already truncates (§9.4)
    while (len > 0 && len < n && (static_cast<uint8_t>(txt[len]) & 0xC0u) == 0x80u) --len;  // code point
    if (textBytes_ + len > maxBytes_ || used_ + len + 1 > poolBytes_) {
      announced_ = count_;  // over budget: keep what fits, the rest is dropped
      break;
    }
    memcpy(text_ + used_, txt, len);
    for (size_t k = 0; k < len; ++k)
      if (text_[used_ + k] == '\0') text_[used_ + k] = ' ';  // never U+0000 (§3), be safe
    text_[used_ + len] = '\0';
    offsets_[count_] = static_cast<uint16_t>(used_);
    starts_[count_] = start;
    used_ += len + 1;
    textBytes_ += len;
    ++count_;
    changed = true;
  }
  if (count_ >= announced_ && state_ == State::Loading) {
    state_ = State::Ready;
    changed = true;
  }
  if (changed) ++version_;
  return changed;
}

bool LyricsStore::setNone(uint32_t trackId) {
  const bool changed = reset(State::NoLyrics, trackId);
  return changed;
}

const char* LyricsStore::text(uint16_t i) const { return i < count_ ? text_ + offsets_[i] : ""; }

uint32_t LyricsStore::startMs(uint16_t i) const { return i < count_ ? starts_[i] : kLyricsUnsynced; }

int LyricsStore::lineAt(uint32_t positionMs) const {
  if (!synced_ || count_ == 0) return -1;
  // last i with starts_[i] <= positionMs (unsynced entries count as "later")
  int lo = 0, hi = static_cast<int>(count_) - 1, best = -1;
  while (lo <= hi) {
    const int mid = (lo + hi) / 2;
    if (starts_[mid] != kLyricsUnsynced && starts_[mid] <= positionMs) {
      best = mid;
      lo = mid + 1;
    } else {
      hi = mid - 1;
    }
  }
  return best;
}

// ---------------------------------------------------------------------------
// Encoders
// ---------------------------------------------------------------------------
size_t encodeCommand(uint8_t* out, size_t cap, Command cmd, int32_t arg) {
  if (out == nullptr || cap < kCommandFrameSize) return 0;
  out[0] = static_cast<uint8_t>(FrameType::Command);
  out[1] = static_cast<uint8_t>(cmd);
  wr32(out + 2, static_cast<uint32_t>(arg));
  return kCommandFrameSize;
}

size_t encodeArtStatus(uint8_t* out, size_t cap, uint32_t artId, ArtStatus status) {
  if (out == nullptr || cap < kArtStatusFrameSize) return 0;
  out[0] = static_cast<uint8_t>(FrameType::ArtStatus);
  wr32(out + 1, artId);
  out[5] = static_cast<uint8_t>(status);
  return kArtStatusFrameSize;
}

size_t encodeSyncRequest(uint8_t* out, size_t cap) {
  if (out == nullptr || cap < kSyncRequestFrameSize) return 0;
  out[0] = static_cast<uint8_t>(FrameType::SyncRequest);
  return kSyncRequestFrameSize;
}

size_t encodeInfo(uint8_t* out, size_t cap, const DeviceInfo& info) {
  const char* name = info.firmwareName != nullptr ? info.firmwareName : "";
  const size_t n = utf8TruncatedLength(name, kMaxStringBytes);
  const char* build = info.buildId != nullptr ? info.buildId : "";
  const size_t b = utf8TruncatedLength(build, kMaxBuildIdBytes);
  // §10.1: a buildId needs maxLyricsBytes in front of it, so it is then always sent
  const bool v16 = info.features2 != 0 || info.lineArtBytes != 0 || info.screenWidth != 0 ||
                   info.screenHeight != 0;  // §14.1: after buildId (then always sent, maybe "")
  const bool buildField = b > 0 || v16;
  const bool lyricsField = info.maxLyricsBytes > 0 || buildField;
  const size_t total = 12 + 1 + n + (lyricsField ? 2 : 0) + (buildField ? 1 + b : 0) + (v16 ? 7 : 0);
  if (out == nullptr || cap < total) return 0;
  out[0] = info.protocolVersion;
  out[1] = static_cast<uint8_t>(info.artFormat);
  wr16(out + 2, info.artWidth);
  wr16(out + 4, info.artHeight);
  wr32(out + 6, info.maxArtBytes);
  out[10] = info.features;
  out[11] = info.jpegQuality;
  out[12] = static_cast<uint8_t>(n);
  memcpy(out + 13, name, n);
  if (lyricsField) wr16(out + 13 + n, info.maxLyricsBytes);
  if (buildField) {
    out[15 + n] = static_cast<uint8_t>(b);
    memcpy(out + 16 + n, build, b);
  }
  if (v16) {
    uint8_t* p = out + 16 + n + b;
    p[0] = info.features2;
    wr16(p + 1, info.lineArtBytes);
    wr16(p + 3, info.screenWidth);
    wr16(p + 5, info.screenHeight);
  }
  return total;
}

// ---------------------------------------------------------------------------
// Transport
// ---------------------------------------------------------------------------
size_t maxPacketSize(uint16_t attMtu) {
  if (attMtu < kMinAttMtu) attMtu = kMinAttMtu;
  const size_t p = static_cast<size_t>(attMtu) - 3;
  return p < kMaxAttributeLength ? p : kMaxAttributeLength;
}

void Reassembler::reset() {
  len_ = 0;
  inProgress_ = false;
  gap_ = false;
  expected_ = 0;
}

bool Reassembler::takeSeqGap() {
  const bool g = gap_;
  gap_ = false;
  return g;
}

Reassembler::Result Reassembler::push(const uint8_t* packet, size_t len) {
  if (packet == nullptr || len == 0) {
    ++stats_.emptyPackets;
    return Result::Dropped;
  }
  ++stats_.packets;
  const uint8_t hdr = packet[0];
  const uint8_t seq = hdr & kSeqMask;
  const bool start = (hdr & kPacketStart) != 0;
  const bool end = (hdr & kPacketEnd) != 0;
  const uint8_t* frag = packet + 1;
  const size_t fragLen = len - 1;

  // Every packet becomes the new baseline ("last"), whether accepted or not.
  const bool seqOk = (seq == expected_);
  expected_ = static_cast<uint8_t>((seq + 1) & kSeqMask);

  if (!seqOk) {
    ++stats_.seqGaps;
    gap_ = true;
    inProgress_ = false;  // drop the partial frame (if any)
    len_ = 0;
    if (!start) {
      ++stats_.orphanPackets;
      return Result::Dropped;
    }
  }

  if (start) {
    inProgress_ = true;  // discards any partial frame
    len_ = 0;
  } else if (!inProgress_) {
    ++stats_.orphanPackets;
    return Result::Dropped;
  }

  if (fragLen > kMaxFrameSize - len_) {
    ++stats_.oversizeFrames;
    inProgress_ = false;  // later continuation packets become orphans
    len_ = 0;
    return Result::Dropped;
  }
  memcpy(buf_ + len_, frag, fragLen);
  len_ += fragLen;

  if (!end) return Result::Pending;
  inProgress_ = false;
  if (len_ == 0) return Result::Dropped;  // empty frame: never valid in v1
  ++stats_.frames;
  return Result::FrameReady;
}


// ---------------------------------------------------------------------------
// v1.3 §11 shows
// ---------------------------------------------------------------------------
const char* toString(ShowStatus s) {
  switch (s) {
    case ShowStatus::Ready: return "READY";
    case ShowStatus::Progress: return "PROGRESS";
    case ShowStatus::Done: return "DONE";
    case ShowStatus::NoSpace: return "NO_SPACE";
    case ShowStatus::BadData: return "BAD_DATA";
    case ShowStatus::Aborted: return "ABORTED";
    case ShowStatus::FlashError: return "FLASH_ERROR";
    case ShowStatus::BadRequest: return "BAD_REQUEST";
  }
  return "?";
}

bool isValidShowId(const char* id) {
  if (id == nullptr || id[0] == '\0') return false;
  size_t n = 0;
  for (; id[n] != '\0'; ++n) {
    const char c = id[n];
    if (n >= kMaxShowIdBytes) return false;
    if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-')) return false;
  }
  return true;
}

namespace {
// A `str` at pos into dst (capacity cap + 1), cut to `cap` bytes; advances pos. Caller checked it.
void copyStrCut(const uint8_t* f, size_t& pos, char* dst, size_t cap) {
  const size_t n = f[pos];
  const size_t keep = n <= cap ? n : 0;  // too long: "" (an id must not be silently changed)
  memcpy(dst, f + pos + 1, keep);
  dst[keep] = '\0';
  pos += 1 + n;
}
size_t putStr(uint8_t* out, const char* s, size_t limit) {
  const char* v = s != nullptr ? s : "";
  const size_t n = utf8TruncatedLength(v, limit);
  out[0] = static_cast<uint8_t>(n);
  memcpy(out + 1, v, n);
  return 1 + n;
}
}  // namespace

bool parseShowBegin(const uint8_t* f, size_t len, ShowBeginFrame& out) {
  if (!isType(f, len, FrameType::ShowBegin)) return false;
  size_t pos = 1;
  const size_t idPos = pos;
  if (!skipStr(f, len, pos)) return false;
  const size_t buildPos = pos;
  if (!skipStr(f, len, pos)) return false;
  if (len - pos < 8) return false;
  size_t p = idPos;
  copyStrCut(f, p, out.id, kMaxShowIdBytes);
  p = buildPos;
  const size_t bn = f[p];
  const size_t keep = utf8TruncatedLength(reinterpret_cast<const char*>(f + p + 1), bn < kMaxShowBuildBytes ? bn : kMaxShowBuildBytes);
  memcpy(out.build, f + p + 1, keep);
  out.build[keep] = '\0';
  out.size = rd32(f + pos);
  out.crc32 = rd32(f + pos + 4);
  return true;
}

bool parseShowChunk(const uint8_t* f, size_t len, uint32_t& offset, const uint8_t*& data, size_t& dataLen) {
  if (!isType(f, len, FrameType::ShowChunk) || len < 5) return false;
  offset = rd32(f + 1);
  data = f + 5;
  dataLen = len - 5;
  return true;
}

bool parseShowDelete(const uint8_t* f, size_t len, char* id) {
  if (!isType(f, len, FrameType::ShowDelete)) return false;
  size_t pos = 1;
  if (!skipStr(f, len, pos)) return false;
  pos = 1;
  copyStrCut(f, pos, id, kMaxShowIdBytes);
  return true;
}

bool parseSetScreensaver(const uint8_t* f, size_t len, char* id, uint16_t& delaySec) {
  if (!isType(f, len, FrameType::SetScreensaver)) return false;
  size_t pos = 1;
  if (!skipStr(f, len, pos) || len - pos < 2) return false;
  delaySec = rd16(f + pos);
  pos = 1;
  copyStrCut(f, pos, id, kMaxShowIdBytes);
  return true;
}

bool parseSetPicture(const uint8_t* f, size_t len, char* id) {
  if (!isType(f, len, FrameType::SetPicture)) return false;
  size_t pos = 1;
  if (!skipStr(f, len, pos)) return false;
  pos = 1;
  copyStrCut(f, pos, id, kMaxShowIdBytes);
  return true;
}

bool isPictureId(const char* id) { return id != nullptr && strncmp(id, "pic-", 4) == 0; }

size_t encodeShowStatus(uint8_t* out, size_t cap, ShowStatus status, uint32_t received, const char* id) {
  if (out == nullptr || cap < kMaxShowStatusFrameSize) return 0;
  out[0] = static_cast<uint8_t>(FrameType::ShowStatus);
  out[1] = static_cast<uint8_t>(status);
  wr32(out + 2, received);
  return 6 + putStr(out + 6, id, kMaxShowIdBytes);
}

size_t encodeShows(uint8_t* out, size_t cap, uint32_t freeBytes, uint32_t totalBytes, const char* screensaver,
                   uint16_t delaySec, const ShowListEntry* items, size_t count, const char* picture) {
  if (out == nullptr || cap < kMaxShowsFrameSize || count > kMaxShows || (count > 0 && items == nullptr)) return 0;
  size_t n = 0;
  out[n++] = static_cast<uint8_t>(FrameType::Shows);
  wr32(out + n, freeBytes);
  wr32(out + n + 4, totalBytes);
  n += 8;
  n += putStr(out + n, screensaver, kMaxShowIdBytes);
  wr16(out + n, delaySec);
  n += 2;
  out[n++] = static_cast<uint8_t>(count);
  for (size_t i = 0; i < count; ++i) {
    n += putStr(out + n, items[i].id, kMaxShowIdBytes);
    n += putStr(out + n, items[i].build, kMaxShowBuildBytes);
    wr32(out + n, items[i].size);
    n += 4;
  }
  if (picture != nullptr) n += putStr(out + n, picture, kMaxShowIdBytes);
  return n;
}

bool parseShowHeader(const uint8_t* d, size_t len, ShowHeader& out) {
  if (d == nullptr || len < kShowHeaderBytes || rd32(d) != kShowFileMagic) return false;
  if (d[4] != 1 || d[5] != 1) return false;  // version 1, JPEG frames
  ShowHeader h;
  h.width = rd16(d + 6);
  h.height = rd16(d + 8);
  h.frameCount = rd16(d + 10);
  h.frameMs = rd16(d + 12);
  h.flags = rd16(d + 14);
  if (h.width < 1 || h.width > kMaxShowSide || h.height < 1 || h.height > kMaxShowSide) return false;
  if (h.frameCount < 1 || h.frameCount > kMaxShowFrames || h.frameMs < 20 || h.frameMs > 10000) return false;
  out = h;
  return true;
}

bool showFrameEntryValid(uint32_t off, uint32_t size, size_t fileLen, uint16_t frameCount) {
  return off >= showTableEnd(frameCount) && size >= 4 && off <= fileLen && size <= fileLen - off;
}

bool parseShowFile(const uint8_t* d, size_t len, ShowHeader& out) {
  ShowHeader h;
  if (!parseShowHeader(d, len, h) || showTableEnd(h.frameCount) > len) return false;
  for (uint16_t i = 0; i < h.frameCount; ++i) {
    const uint32_t off = rd32(d + kShowHeaderBytes + 8u * i);
    const uint32_t size = rd32(d + kShowHeaderBytes + 8u * i + 4);
    if (!showFrameEntryValid(off, size, len, h.frameCount)) return false;
    if (d[off] != 0xFF || d[off + 1] != 0xD8) return false;
  }
  out = h;
  return true;
}

bool showFrame(const uint8_t* d, size_t len, uint16_t i, const uint8_t*& jpeg, uint32_t& jpegLen) {
  if (d == nullptr || len < kShowHeaderBytes) return false;
  const uint16_t count = rd16(d + 10);
  if (i >= count || kShowHeaderBytes + 8u * (i + 1u) > len) return false;
  const uint32_t off = rd32(d + kShowHeaderBytes + 8u * i);
  const uint32_t size = rd32(d + kShowHeaderBytes + 8u * i + 4);
  if (off > len || size > len - off) return false;
  jpeg = d + off;
  jpegLen = size;
  return true;
}

// ---------------------------------------------------------------------------
// Receiver
// ---------------------------------------------------------------------------
void Receiver::configureArt(ArtFormat accepted, uint32_t maxBytes) {
  acceptedFormat_ = accepted;
  maxArtBytes_ = maxBytes;
}

void Receiver::reset() {
  reasm_.reset();
  art_.active = false;
  art_.buf = nullptr;
  ignoreCount_ = 0;
  abortShow(ShowStatus::Aborted, false);  // a disconnect: drop it (no one to tell)
}

void Receiver::ignore(uint32_t artId) {
  if (ignored(artId)) return;
  if (ignoreCount_ == kIgnoreSlots) {  // full: forget the oldest
    for (size_t i = 1; i < kIgnoreSlots; ++i) ignoreIds_[i - 1] = ignoreIds_[i];
    --ignoreCount_;
  }
  ignoreIds_[ignoreCount_++] = artId;
}

bool Receiver::ignored(uint32_t artId) const {
  for (size_t i = 0; i < ignoreCount_; ++i)
    if (ignoreIds_[i] == artId) return true;
  return false;
}

void Receiver::unignore(uint32_t artId) {
  size_t o = 0;
  for (size_t i = 0; i < ignoreCount_; ++i)
    if (ignoreIds_[i] != artId) ignoreIds_[o++] = ignoreIds_[i];
  ignoreCount_ = o;
}

void Receiver::onPacket(const uint8_t* packet, size_t len) {
  const Reassembler::Result r = reasm_.push(packet, len);
  if (reasm_.takeSeqGap()) listener_.onSequenceGap();
  if (r == Reassembler::Result::FrameReady) onFrame(reasm_.frame(), reasm_.frameLength());
}

void Receiver::onFrame(const uint8_t* f, size_t len) {
  if (f == nullptr || len == 0) {
    ++stats_.malformedFrames;
    return;
  }
  ++stats_.framesHandled;
  bool ok = true;
  switch (static_cast<FrameType>(f[0])) {
    case FrameType::Hello: {
      HelloFrame h;
      if ((ok = parseHello(f, len, h))) listener_.onHello(h);
      break;
    }
    case FrameType::Track:
      if ((ok = parseTrack(f, len, trackScratch_))) listener_.onTrack(trackScratch_);
      break;
    case FrameType::Playback: {
      PlaybackInfo p;
      if ((ok = parsePlayback(f, len, p))) listener_.onPlayback(p);
      break;
    }
    case FrameType::ArtBegin: {
      ArtBeginFrame b;
      if ((ok = parseArtBegin(f, len, b))) handleArtBegin(b);
      break;
    }
    case FrameType::ArtChunk: {
      ArtChunkFrame c;
      if ((ok = parseArtChunk(f, len, c))) handleArtChunk(c);
      break;
    }
    case FrameType::ArtEnd: {
      uint32_t id = 0;
      if ((ok = parseArtEnd(f, len, id))) handleArtEnd(id);
      break;
    }
    case FrameType::ArtClear: {
      uint32_t tid = 0;
      if ((ok = parseArtClear(f, len, tid))) {
        abortArt(true);
        listener_.onArtCleared(tid);
      }
      break;
    }
    case FrameType::SessionClear:
      abortArt(true);
      listener_.onSessionCleared();
      break;
    case FrameType::SetDisplay: {
      DisplaySettings ds;
      if ((ok = parseSetDisplay(f, len, ds))) listener_.onSetDisplay(ds);
      break;
    }
    case FrameType::LyricsBegin: {
      LyricsBeginFrame b;
      if ((ok = parseLyricsBegin(f, len, b))) listener_.onLyricsBegin(b);
      break;
    }
    case FrameType::LyricsLines: {
      LyricsLinesFrame l;
      if ((ok = parseLyricsLines(f, len, l))) listener_.onLyricsLines(l);
      break;
    }
    case FrameType::LyricsNone: {
      uint32_t tid = 0;
      if ((ok = parseLyricsNone(f, len, tid))) listener_.onLyricsNone(tid);
      break;
    }
    case FrameType::Tempo: {
      uint32_t tid = 0;
      uint16_t bpm = 0;
      if ((ok = parseTempo(f, len, tid, bpm))) listener_.onTempo(tid, bpm);
      break;
    }
    case FrameType::CoverColors: {
      CoverColorsFrame c;
      if ((ok = parseCoverColors(f, len, c))) listener_.onCoverColors(c);
      break;
    }
    case FrameType::LyricsMoods: {
      LyricsMoodsFrame m;
      if ((ok = parseLyricsMoods(f, len, m))) listener_.onLyricsMoods(m);
      break;
    }
    case FrameType::PowerOff:
      if ((ok = parsePowerOff(f, len))) listener_.onPowerOff();
      break;
    case FrameType::LineArtBegin: {
      LineArtBeginFrame b;
      if ((ok = parseLineArtBegin(f, len, b))) listener_.onLineArtBegin(b);
      break;
    }
    case FrameType::LineArtData: {
      LineArtDataFrame d;
      if ((ok = parseLineArtData(f, len, d))) listener_.onLineArtData(d);
      break;
    }
    case FrameType::UpdateMode: {
      UpdateModeFrame u;
      if ((ok = parseUpdateMode(f, len, u))) listener_.onUpdateMode(u);
      break;
    }
    case FrameType::ShowBegin: {
      ShowBeginFrame b;
      if ((ok = parseShowBegin(f, len, b))) handleShowBegin(b);
      break;
    }
    case FrameType::ShowChunk: {
      uint32_t offset = 0;
      const uint8_t* data = nullptr;
      size_t n = 0;
      if ((ok = parseShowChunk(f, len, offset, data, n))) handleShowChunk(offset, data, n);
      break;
    }
    case FrameType::ShowEnd:
      handleShowEnd();
      break;
    case FrameType::ShowDelete: {
      char id[kMaxShowIdBytes + 1];
      if ((ok = parseShowDelete(f, len, id))) listener_.onShowDelete(id);
      break;
    }
    case FrameType::SetScreensaver: {
      char id[kMaxShowIdBytes + 1];
      uint16_t delay = 0;
      if ((ok = parseSetScreensaver(f, len, id, delay))) listener_.onSetScreensaver(id, delay);
      break;
    }
    case FrameType::SetPicture: {
      char id[kMaxShowIdBytes + 1];
      if ((ok = parseSetPicture(f, len, id))) listener_.onSetPicture(id);
      break;
    }
    case FrameType::CoverMotion: {
      CoverMotionFrame m;
      if ((ok = parseCoverMotion(f, len, m))) listener_.onCoverMotion(m, f, len);
      break;
    }
    default:
      ++stats_.unknownFrames;  // unknown (or device->phone) type: ignore (§3)
      break;
  }
  if (!ok) ++stats_.malformedFrames;
}

// §11.2: one show transfer at a time; bytes go straight to the listener (flash), the window
// keeps what is in flight small.
void Receiver::handleShowBegin(const ShowBeginFrame& b) {
  abortShow(ShowStatus::Aborted, true);  // a new SHOW_BEGIN ends an unfinished one
  ShowStatus st = ShowStatus::BadRequest;
  if (isValidShowId(b.id) && b.size > 0) st = listener_.onShowBegin(b);
  listener_.onShowStatus(st, 0, b.id);
  if (st != ShowStatus::Ready) return;
  show_.active = true;
  show_.meta = b;
  show_.received = 0;
  show_.acked = 0;
  show_.crc.reset();
}

void Receiver::handleShowChunk(uint32_t offset, const uint8_t* data, size_t len) {
  if (!show_.active) return;  // after an abort the rest of its chunks are ignored
  if (offset != show_.received || len > show_.meta.size - show_.received ||
      offset + len > show_.acked + kShowWindow) {  // (a phone ignoring the window: refuse, safely)
    abortShow(ShowStatus::Aborted, true);
    return;
  }
  if (len == 0) return;
  if (!listener_.onShowData(offset, data, len)) {
    abortShow(ShowStatus::FlashError, true);
    return;
  }
  show_.crc.update(data, len);
  show_.received += static_cast<uint32_t>(len);
  if (show_.received - show_.acked >= kShowAckEvery || show_.received == show_.meta.size) {
    show_.acked = show_.received;
    listener_.onShowStatus(ShowStatus::Progress, show_.received, show_.meta.id);
  }
}

void Receiver::handleShowEnd() {
  if (!show_.active) return;
  show_.active = false;
  ShowStatus st = ShowStatus::BadData;
  if (show_.received == show_.meta.size && show_.crc.value() == show_.meta.crc32) {
    st = listener_.onShowEnd(show_.meta);
  }
  if (st != ShowStatus::Done) listener_.onShowAbort();
  listener_.onShowStatus(st, show_.received, show_.meta.id);
}

void Receiver::abortShow(ShowStatus why, bool notifyPeer) {
  if (!show_.active) return;
  show_.active = false;
  listener_.onShowAbort();
  if (notifyPeer) listener_.onShowStatus(why, show_.received, show_.meta.id);
}

void Receiver::abortArt(bool notifyPeer) {
  if (!art_.active) return;
  art_.active = false;
  art_.buf = nullptr;
  if (notifyPeer) {
    ignore(art_.meta.artId);  // stragglers for this id must not trigger another status
    sendStatus(art_.meta.artId, ArtStatus::Aborted);
  }
}

void Receiver::sendStatus(uint32_t artId, ArtStatus st) {
  if (st == ArtStatus::Ok) {
    ++stats_.artCompleted;
  } else {
    ++stats_.artFailed;
  }
  listener_.onArtStatus(artId, st);
}

void Receiver::handleArtBegin(const ArtBeginFrame& b) {
  abortArt(true);  // a new ART_BEGIN supersedes an unfinished transfer
  unignore(b.artId);  // a (re)started id is live again

  ArtStatus reject = ArtStatus::Ok;
  const bool knownFormat = b.format == static_cast<uint8_t>(ArtFormat::Jpeg) ||
                           b.format == static_cast<uint8_t>(ArtFormat::Rgb565);
  if (acceptedFormat_ == ArtFormat::None || !knownFormat ||
      b.format != static_cast<uint8_t>(acceptedFormat_) || b.size == 0) {
    reject = ArtStatus::UnsupportedFormat;
  } else if (b.format == static_cast<uint8_t>(ArtFormat::Rgb565) &&
             static_cast<uint64_t>(b.width) * b.height * 2u != b.size) {
    reject = ArtStatus::UnsupportedFormat;  // raw pixels must be exactly w*h*2 bytes
  } else if (b.size > maxArtBytes_) {
    reject = ArtStatus::TooLarge;
  }

  uint8_t* buf = nullptr;
  if (reject == ArtStatus::Ok) {
    buf = listener_.onArtBufferRequest(b);
    if (buf == nullptr) reject = ArtStatus::NoMemory;
  }
  if (reject != ArtStatus::Ok) {
    ignore(b.artId);  // "ignore chunks for that id"
    sendStatus(b.artId, reject);
    return;
  }

  art_.active = true;
  art_.overflow = false;
  art_.meta = b;
  art_.buf = buf;
  art_.received = 0;
  art_.crc.reset();
}

void Receiver::handleArtChunk(const ArtChunkFrame& c) {
  if (ignored(c.artId)) {
    ++stats_.ignoredArtFrames;
    return;
  }
  if (!art_.active || c.artId != art_.meta.artId) {
    // Unknown artId (e.g. its ART_BEGIN was lost in a SEQ gap): the phone has moved
    // on, so abort whatever we had and tell it this id failed.
    abortArt(true);
    ignore(c.artId);
    sendStatus(c.artId, ArtStatus::Aborted);
    return;
  }
  if (c.offset != art_.received) {
    abortArt(true);
    return;
  }
  if (art_.overflow || c.length > art_.meta.size - art_.received) {
    // More data than announced: keep counting so offsets still line up, and fail the
    // size check at ART_END (-> CRC_MISMATCH, the phone retries once).
    art_.overflow = true;
    art_.received += static_cast<uint32_t>(c.length);
    return;
  }
  memcpy(art_.buf + art_.received, c.data, c.length);
  art_.crc.update(c.data, c.length);
  art_.received += static_cast<uint32_t>(c.length);
}

void Receiver::handleArtEnd(uint32_t artId) {
  if (ignored(artId)) {
    ++stats_.ignoredArtFrames;
    return;
  }
  if (!art_.active || artId != art_.meta.artId) {
    abortArt(true);
    ignore(artId);
    sendStatus(artId, ArtStatus::Aborted);
    return;
  }
  art_.active = false;
  const bool ok = !art_.overflow && art_.received == art_.meta.size && art_.crc.value() == art_.meta.crc32;
  if (ok) listener_.onArtComplete(art_.meta, art_.buf);
  art_.buf = nullptr;
  sendStatus(artId, ok ? ArtStatus::Ok : ArtStatus::CrcMismatch);
}

// ---------------------------------------------------------------------------
// Position extrapolation
// ---------------------------------------------------------------------------
uint32_t extrapolatePositionMs(const PlaybackInfo& pb, uint32_t receivedAtMs, uint32_t nowMs,
                               uint32_t durationMs) {
  uint64_t pos = pb.positionMs;
  if (pb.state == PlayState::Playing) {
    const uint32_t elapsed = nowMs - receivedAtMs;  // wraps correctly with millis()
    pos += static_cast<uint64_t>(elapsed) * pb.rate / 1000u;
  }
  if (durationMs > 0 && pos > durationMs) pos = durationMs;
  if (pos > 0xFFFFFFFFu) pos = 0xFFFFFFFFu;
  return static_cast<uint32_t>(pos);
}

}  // namespace musiclink
