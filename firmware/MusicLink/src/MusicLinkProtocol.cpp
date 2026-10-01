// MusicLinkProtocol.cpp — portable protocol implementation (see MusicLinkProtocol.h).
#include "MusicLinkProtocol.h"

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

struct CrcTable {
  uint32_t v[256];
  constexpr CrcTable() : v() {
    for (uint32_t i = 0; i < 256; ++i) {
      uint32_t c = i;
      for (int k = 0; k < 8; ++k) c = (c & 1u) ? (0xEDB88320u ^ (c >> 1)) : (c >> 1);
      v[i] = c;
    }
  }
};
constexpr CrcTable kCrcTable{};

uint32_t crcUpdate(uint32_t state, const uint8_t* p, size_t len) {
  for (size_t i = 0; i < len; ++i) state = kCrcTable.v[(state ^ p[i]) & 0xFFu] ^ (state >> 8);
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
  const size_t total = 12 + 1 + n;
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
    default:
      ++stats_.unknownFrames;  // unknown (or device->phone) type: ignore (§3)
      break;
  }
  if (!ok) ++stats_.malformedFrames;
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
