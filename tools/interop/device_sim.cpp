// device_sim — the ESP32 side of the cross-language interop harness.
//
// Links the REAL firmware protocol layer (firmware/MusicLink/src/MusicLinkProtocol.cpp) and
// emulates what the NimBLE glue (MusicLink.cpp) does with it, so the Kotlin phone code can be
// run against it packet by packet:
//
//   * onWrite      -> Receiver::onPacket (reassembly, parsing, artwork state machine)
//   * onArtStatus  -> ART_STATUS notified immediately (BLE task), via a real Packetizer
//   * onSequenceGap-> SYNC_REQUEST notified immediately (BLE task, i.e. *before* the ART_STATUS
//                     the same packet may cause), unless a SYNC_REQUEST went out less than
//                     1000 ms ago: such gaps are ignored, not deferred (spec §6, kSyncQuietMs)
//   * two artwork buffers of `max` bytes each, handed out alternately
//   * INFO built like MusicLink::begin() (firmware name cut with utf8TruncatedLength)
//   * v1.1 (§9): DISPLAY_STATE after HELLO and after every SET_DISPLAY (clamped, applied as
//     is, like NowPlayingApp), lyrics kept in a real LyricsStore (--lyrics bytes), cleared on a
//     TRACK for another track and on RESET
//   * v1.2 (§10): UPDATE_MODE answered like MusicLink + NowPlayingC3 with an updater: a bad
//     secret gets UPDATE_STATUS(BAD_SECRET) from the glue, a good one READY + hotspot "MusicLink-51AB"
//
// Line protocol (stdin -> stdout). Every command is answered by zero or more lines and a
// final "." line, so the caller can run it in lock step:
//
//   P <hex>                 phone -> device packet (a GATT write to RX)
//   T <ms>                  set the device clock (millis())
//   MARK <name>             write a {"ev":"mark"} line into the event log
//   RESET                   new connection (Receiver::reset, TX SEQ 0, glue state cleared)
//   MTU <n>                 ATT MTU changed
//   NOMEM <0|1>             make onArtBufferRequest fail (-> NO_MEMORY)
//   CMD <code> <arg>        device sends COMMAND     -> "C <C++ enum name>", "N <hex>" lines
//   STATUS <artId> <code>   device sends ART_STATUS  -> "C <C++ enum name>", "N <hex>" lines
//   SYNC                    device sends SYNC_REQUEST (sketch requestSync()) -> "N <hex>" lines
//   INFO <fmt> <w> <h> <max> <features> <q> <namehex> [glue]
//                           encodeInfo(); with "glue" the name first goes into fwName[256] the
//                           way MusicLink::begin() does it (utf8TruncatedLength + memcpy) -> "I <hex>"
//   PKT <mtu> <seq> <hex>   standalone Packetizer (differential test)    -> "N <hex>" lines
//   REASM <hex> | REASM_RESET
//                           standalone Reassembler (differential test)   -> "R <result> <gap> <framehex>"
//   UTF8 <max> <hex>        utf8TruncatedLength                         -> "U <n>"
//   TRACKID <hex> <hex> <hex>  computeTrackId (title, artist, album)    -> "K <8 hex>"
//   CRC <hex>               crc32                                       -> "K <8 hex>"
//   EXTRAP <state> <pos> <rate> <receivedAt> <now> <duration>           -> "X <n>"
//   INFO11 <fmt> <w> <h> <max> <features> <q> <namehex> <maxLyrics>     -> "I <hex>" (v1.1 INFO)
//   INFO12 <fmt> <w> <h> <max> <features> <q> <namehex> <maxLyrics> <buildhex|->
//                                                                       -> "I <hex>" (v1.2 INFO)
//   LYRICS                  the device's lyrics store: "L <state> <synced> <count> <announced>
//                           <trackId hex8>" then one "Y <startMs> <texthex>" per stored line
//   LYRICSAT <posMs>        LyricsStore::lineAt                         -> "A <index>"
//   REPORT                  the sketch called reportDisplay() (DISPLAY_STATE after HELLO from now on)
//   QUIT                    write final stats and exit
//
// Lines written by the device to the phone are "N <hex>" (one TX notification each).
// Everything the device *decoded* goes to the JSONL event log (--events), and every completed
// image is written to --art-dir, so tools/interop/check.py can compare it with what the phone
// meant to send.
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include <string>
#include <vector>

#include "MusicLinkProtocol.h"

using namespace musiclink;
using Bytes = std::vector<uint8_t>;

namespace {

std::string toHex(const uint8_t* p, size_t n) {
  static const char* d = "0123456789abcdef";
  std::string s;
  s.reserve(n * 2);
  for (size_t i = 0; i < n; ++i) {
    s += d[p[i] >> 4];
    s += d[p[i] & 15];
  }
  return s;
}

int nibble(char c) {
  if (c >= '0' && c <= '9') return c - '0';
  if (c >= 'a' && c <= 'f') return c - 'a' + 10;
  if (c >= 'A' && c <= 'F') return c - 'A' + 10;
  return -1;
}

bool fromHex(const std::string& s, Bytes& out) {
  out.clear();
  if (s == "-") return true;  // explicit empty
  if (s.size() % 2 != 0) return false;
  out.reserve(s.size() / 2);
  for (size_t i = 0; i < s.size(); i += 2) {
    const int hi = nibble(s[i]), lo = nibble(s[i + 1]);
    if (hi < 0 || lo < 0) return false;
    out.push_back(static_cast<uint8_t>(hi << 4 | lo));
  }
  return true;
}

std::vector<std::string> split(const std::string& line) {
  std::vector<std::string> v;
  size_t i = 0;
  while (i < line.size()) {
    while (i < line.size() && line[i] == ' ') ++i;
    size_t j = i;
    while (j < line.size() && line[j] != ' ') ++j;
    if (j > i) v.push_back(line.substr(i, j - i));
    i = j;
  }
  return v;
}

// One JSON object per line. Only ASCII keys / names; arbitrary bytes go in as hex.
class Json {
 public:
  explicit Json(const char* ev) { s_ = "{\"ev\":\"" + std::string(ev) + "\""; }
  Json& num(const char* k, unsigned long long v) {
    s_ += ",\"" + std::string(k) + "\":" + std::to_string(v);
    return *this;
  }
  Json& str(const char* k, const std::string& v) {
    s_ += ",\"" + std::string(k) + "\":\"";
    for (char c : v) {
      if (c == '"' || c == '\\') s_ += '\\';
      if (static_cast<unsigned char>(c) < 0x20) continue;
      s_ += c;
    }
    s_ += "\"";
    return *this;
  }
  Json& hex(const char* k, const void* p, size_t n) {
    return str(k, toHex(static_cast<const uint8_t*>(p), n));
  }
  Json& u32hex(const char* k, uint32_t v) {
    char b[9];
    snprintf(b, sizeof b, "%08x", v);
    return str(k, b);
  }
  const std::string& text() {
    if (!closed_) {
      s_ += "}";
      closed_ = true;
    }
    return s_;
  }

 private:
  std::string s_;
  bool closed_ = false;
};

class Device final : public ReceiverListener {
 public:
  Device(FILE* events, std::string artDir, uint16_t lyricsBytes)
      : events_(events), artDir_(std::move(artDir)), receiver_(*this) {
    if (lyricsBytes > 0) lyrics_.init(lyricsBytes);
  }

  void connect(uint16_t mtu, ArtFormat fmt, uint32_t maxBytes) {
    mtu_ = mtu;
    format_ = fmt;
    max_ = maxBytes;
    for (Bytes& b : buffers_) b.assign(maxBytes, 0);
    receiver_.configureArt(fmt, maxBytes);
    reset();
    log(Json("connect").num("mtu", mtu).num("format", static_cast<unsigned>(fmt)).num("max", maxBytes));
  }

  // MusicLink::Impl::onConnect / onDisconnect.
  void reset() {
    receiver_.reset();
    shadow_.reset();
    shadowPackets_ = 0;
    tx_.reset();
    syncEverSent_ = false;  // onConnect
    nextBuffer_ = 0;
    helloSeen_ = false;
    lyrics_.clear();
    log(Json("reset"));
  }

  void setMtu(uint16_t mtu) { mtu_ = mtu; }
  void setNow(uint32_t now) { now_ = now; }
  void setNoMemory(bool v) { noMemory_ = v; }
  std::vector<std::string>& out() { return out_; }

  // MusicLink::Impl::onWrite.
  void onRxPacket(const Bytes& p) {
    const size_t maxPkt = maxPacketSize(mtu_);
    if (p.size() > maxPkt) {
      log(Json("violation").str("what", "packet_too_large").num("len", p.size()).num("max", maxPkt).hex("hdr", p.data(), 1));
    }
    if (p.empty()) log(Json("violation").str("what", "empty_packet"));
    feedShadow(p);
    receiver_.onPacket(p.data(), p.size());
  }

  // `by`: "receiver" (ART_STATUS from the Receiver), "gap" (sequence gap -> SYNC_REQUEST),
  // "harness" (CMD/STATUS/SYNC commands).
  void sendFrame(const uint8_t* f, size_t n, const char* what, const char* by) {
    log(Json("tx").str("what", what).str("by", by).num("now", now_).hex("frame", f, n));
    tx_.send(f, n, mtu_, [this](const uint8_t* p, size_t len) {
      if (len > maxPacketSize(mtu_)) {
        log(Json("violation").str("what", "tx_packet_too_large").num("len", len).num("max", maxPacketSize(mtu_)));
      }
      out_.push_back("N " + toHex(p, len));
      return true;
    });
  }

  void mark(const std::string& name) { log(Json("mark").str("name", name).num("now", now_)); }

  void finish() {
    const Reassembler::Stats& rs = receiver_.reassembler().stats();
    const Receiver::Stats& fs = receiver_.stats();
    log(Json("stats")
            .num("packets", rs.packets)
            .num("frames", rs.frames)
            .num("seqGaps", rs.seqGaps)
            .num("orphanPackets", rs.orphanPackets)
            .num("oversizeFrames", rs.oversizeFrames)
            .num("emptyPackets", rs.emptyPackets)
            .num("framesHandled", fs.framesHandled)
            .num("unknownFrames", fs.unknownFrames)
            .num("malformedFrames", fs.malformedFrames)
            .num("artCompleted", fs.artCompleted)
            .num("artFailed", fs.artFailed)
            .num("ignoredArtFrames", fs.ignoredArtFrames));
  }

  // ---- ReceiverListener (what MusicLink.cpp would publish to the sketch) ----
  void onHello(const HelloFrame& h) override {
    log(Json("hello").num("version", h.protocolVersion).num("flags", h.flags));
    helloSeen_ = true;  // MusicLink: DISPLAY_STATE goes out after HELLO (§9.2), once the sketch
    if (haveReported_) sendDisplayState("hello");  // has reported its settings (REPORT)
  }
  // v1.1 §9.2: MusicLink clamps, the sketch applies and reportDisplay()s what is in effect.
  void onSetDisplay(const DisplaySettings& ds) override {
    DisplaySettings c = ds;
    c.clamp();
    log(Json("set_display")
            .num("brightness", ds.brightness)
            .num("contrast", ds.contrast)
            .num("blackLevel", ds.blackLevel)
            .num("gamma", ds.gamma)
            .num("saturation", ds.saturation)
            .num("rotation", ds.rotation)
            .num("mode", ds.mode)
            .num("flags", ds.flags));
    reported_ = c;
    haveReported_ = true;
    if (helloSeen_) sendDisplayState("set_display");
  }
  // MusicLink::reportDisplay() with the defaults (what NowPlayingApp does in begin()).
  void report() {
    haveReported_ = true;
    if (helloSeen_) sendDisplayState("report");
  }
  void sendDisplayState(const char* by) {
    uint8_t f[kDisplayStateFrameSize];
    const size_t n = encodeDisplayState(f, sizeof f, reported_);
    sendFrame(f, n, "DISPLAY_STATE", by);
  }
  // v1.1 §9.3, as MusicLink::Impl does it (under its state mutex).
  void onLyricsBegin(const LyricsBeginFrame& b) override {
    log(Json("lyrics_begin").u32hex("trackId", b.trackId).num("lines", b.lineCount).num("flags", b.flags));
    if (lyrics_.ready()) lyrics_.begin(b);
  }
  void onLyricsLines(const LyricsLinesFrame& f) override {
    log(Json("lyrics_lines").u32hex("trackId", f.trackId).num("first", f.firstIndex).num("count", f.count));
    lyrics_.addLines(f);
  }
  void onLyricsNone(uint32_t trackId) override {
    log(Json("lyrics_none").u32hex("trackId", trackId));
    if (lyrics_.ready()) lyrics_.setNone(trackId);
  }
  const LyricsStore& lyrics() const { return lyrics_; }
  // v1.4 §12, as MusicLink::Impl does it (with cfg.eyes): the last TEMPO is kept as it came.
  void onTempo(uint32_t trackId, uint16_t bpmX100) override {
    log(Json("tempo").u32hex("trackId", trackId).num("bpmX100", bpmX100));
    tempoTrack_ = trackId;
    tempoBpm_ = bpmX100;
    ++tempoCount_;
  }
  // v1.5 §13, as MusicLink::Impl keeps them (with cfg.colors).
  void onCoverColors(const CoverColorsFrame& c) override {
    log(Json("cover_colors").u32hex("trackId", c.trackId).num("flags", c.flags));
    colors_ = c;
    ++colorsCount_;
  }
  void onLyricsMoods(const LyricsMoodsFrame& m) override {
    log(Json("lyrics_moods").u32hex("trackId", m.trackId).num("first", m.first).num("count", m.count));
    moodsTrack_ = m.trackId;
    for (uint16_t i = 0; i < m.count; ++i)
      if (m.first + i < kMaxLyricsLines) moods_[m.first + i] = m.moods[i];
    ++moodsCount_;
  }
  std::string colorsLine() const {
    char h[96];
    snprintf(h, sizeof h, "K %08x %u %02x%02x%02x %02x%02x%02x %u", colors_.trackId, static_cast<unsigned>(colors_.flags),
             colors_.main[0], colors_.main[1], colors_.main[2], colors_.second[0], colors_.second[1], colors_.second[2],
             colorsCount_);
    return h;
  }
  std::string moodsLine(unsigned n) const {
    std::string s = "Q ";
    char h[16];
    snprintf(h, sizeof h, "%08x %u", moodsTrack_, moodsCount_);
    s += h;
    for (unsigned i = 0; i < n && i < kMaxLyricsLines; ++i) s += " " + std::to_string(moods_[i]);
    return s;
  }
  std::string tempoLine() const {
    char h[48];
    snprintf(h, sizeof h, "M %08x %u %u", tempoTrack_, static_cast<unsigned>(tempoBpm_), tempoCount_);
    return h;
  }
  // v1.6 §14, as MusicLink::Impl does it (with cfg.powerOff / cfg.lineArtBytes): POWER_OFF is a flag
  // the sketch picks up; drawn lines go into the store in the memory the UI lends.
  void onPowerOff() override {
    log(Json("power_off"));
    ++powerOffs_;
  }
  void onLineArtBegin(const LineArtBeginFrame& b) override {
    const bool ok = lineArt_.begin(b);
    log(Json("line_art_begin").u32hex("trackId", b.trackId).num("index", b.index).num("bpp", b.bpp).num("size", b.size)
            .num("words", b.wordCount).num("ok", ok ? 1 : 0));
    if (!ok) ++lineArtRefused_;
  }
  void onLineArtData(const LineArtDataFrame& d) override {
    if (!lineArt_.add(d)) {
      log(Json("line_art_data_refused").u32hex("trackId", d.trackId).num("index", d.index).num("offset", d.offset));
      ++lineArtRefused_;
    }
  }
  // The UI lends 3 x slotBytes while full-screen lyrics show (0: takes it back).
  void lendLineArt(uint16_t slotBytes) {
    lineArt_.setMemory(nullptr, 0);
    lineArt_.configure(slotBytes);
    lineArtMem_.assign(static_cast<size_t>(slotBytes) * kLineArtSlots, 0);
    lineArt_.setMemory(slotBytes ? lineArtMem_.data() : nullptr, lineArtMem_.size());
  }
  std::string powerOffLine() const { return "O " + std::to_string(powerOffs_); }
  // "A found bpp words size crc32(pixels) x,y,w,h,at;..." for line `index` of `trackId`.
  std::string lineArtLine(uint32_t trackId, uint16_t index, uint32_t crc, uint16_t w, uint16_t h) const {
    const uint8_t* px = nullptr;
    const LineArtStore::Slot* sl = lineArt_.find(trackId, index, crc, w, h, &px);
    if (sl == nullptr) return "A 0 " + std::to_string(lineArtRefused_);
    char head[96];
    snprintf(head, sizeof head, "A 1 %u %u %u %08x ", static_cast<unsigned>(sl->head.bpp), static_cast<unsigned>(sl->head.wordCount),
             static_cast<unsigned>(sl->head.size), crc32(px, sl->head.size));
    std::string out = head;
    for (unsigned k = 0; k < sl->head.wordCount; ++k) {
      const LineArtWord& wd = sl->head.words[k];
      char wb[64];
      snprintf(wb, sizeof wb, "%d,%d,%u,%u,%u;", wd.x, wd.y, wd.w, wd.h, wd.at);
      out += wb;
    }
    return out;
  }
  // v1.2 §10, as MusicLink::Impl + NowPlayingC3 do it: a bad secret is answered at once by the
  // glue (BAD_SECRET); a good one reaches the sketch, which (with an updater) answers READY.
  void onUpdateMode(const UpdateModeFrame& u) override {
    log(Json("update_mode").num("valid", u.valid ? 1 : 0).hex("secret", u.secret, strlen(u.secret)));
    uint8_t f[kMaxUpdateStatusFrameSize];
    const size_t n = encodeUpdateStatus(f, sizeof f, u.valid ? UpdateStatus::Ready : UpdateStatus::BadSecret,
                                        u.valid ? "MusicLink-51AB" : "");
    sendFrame(f, n, "UPDATE_STATUS", u.valid ? "sketch" : "glue");
  }
  void onTrack(const TrackInfo& t) override {
    if (lyrics_.state() != LyricsStore::State::None && lyrics_.trackId() != t.id && lyrics_.clear()) {
      log(Json("lyrics_cleared").u32hex("trackId", t.id));  // §9.3: TRACK for another track
    }
    // The sketch sees NUL-terminated C strings: log exactly that (strlen bytes).
    log(Json("track")
            .u32hex("id", t.id)
            .num("duration", t.durationMs)
            .hex("title", t.title, strlen(t.title))
            .hex("artist", t.artist, strlen(t.artist))
            .hex("album", t.album, strlen(t.album))
            .hex("source", t.source, strlen(t.source)));
  }
  void onPlayback(const PlaybackInfo& p) override {
    log(Json("playback")
            .num("state", static_cast<unsigned>(p.state))
            .num("pos", p.positionMs)
            .num("rate", p.rate)
            .num("actions", p.actions)
            .num("at", now_));
  }
  void onArtCleared(uint32_t trackId) override { log(Json("art_cleared").u32hex("trackId", trackId)); }
  void onSessionCleared() override {
    lyrics_.clear();  // like the firmware (resetRxModelLocked): no player, no lyrics
    log(Json("session_cleared"));
  }
  // MusicLink::Impl::onSequenceGap (spec §6): at most one SYNC_REQUEST per burst of gaps.
  // Gaps within kSyncQuietMs (1000 ms) of the previous SYNC_REQUEST are ignored, not deferred.
  // (The firmware's "stack busy -> retry from loop()" path never triggers here: the sink never
  // refuses a notification.)
  void onSequenceGap() override {
    const bool quiet = syncEverSent_ && now_ - lastSyncMs_ < 1000u;
    log(Json("gap").num("expected_next", receiver_.reassembler().expectedSeq()).num("now", now_).str("sync", quiet ? "ignored" : "sent"));
    if (!quiet) sendSyncRequest("gap");
  }

  // MusicLink::Impl::sendSyncRequest: every SYNC_REQUEST (gap or sketch requestSync()) starts the
  // quiet window.
  void sendSyncRequest(const char* by) {
    uint8_t f[kSyncRequestFrameSize];
    const size_t n = encodeSyncRequest(f, sizeof f);
    sendFrame(f, n, "SYNC_REQUEST", by);
    lastSyncMs_ = now_;
    syncEverSent_ = true;
  }
  uint8_t* onArtBufferRequest(const ArtBeginFrame& b) override {
    if (noMemory_) return nullptr;
    Bytes& buf = buffers_[nextBuffer_];
    nextBuffer_ ^= 1;
    if (buf.size() < b.size) {  // never happens: the Receiver checks size <= max first
      log(Json("violation").str("what", "buffer_too_small").num("size", b.size));
      return nullptr;
    }
    log(Json("art_begin").num("artId", b.artId).u32hex("trackId", b.trackId).num("size", b.size));
    return buf.data();
  }
  void onArtComplete(const ArtBeginFrame& b, const uint8_t* data) override {
    char name[64];
    snprintf(name, sizeof name, "dev-%03u-art%u.bin", ++artFiles_, b.artId);
    const std::string path = artDir_ + "/" + name;
    if (FILE* f = fopen(path.c_str(), "wb")) {
      if (b.size > 0) fwrite(data, 1, b.size, f);
      fclose(f);
    }
    log(Json("art_complete")
            .num("artId", b.artId)
            .u32hex("trackId", b.trackId)
            .num("format", b.format)
            .num("w", b.width)
            .num("h", b.height)
            .num("size", b.size)
            .u32hex("crc", b.crc32)
            .u32hex("data_crc", crc32(data, b.size))
            .str("file", std::string("art/") + name));
  }
  void onArtStatus(uint32_t artId, ArtStatus st) override {
    log(Json("art_status").num("artId", artId).num("status", static_cast<unsigned>(st)).str("name", toString(st)));
    uint8_t f[kArtStatusFrameSize];
    const size_t n = encodeArtStatus(f, sizeof f, artId, st);
    sendFrame(f, n, "ART_STATUS", "receiver");
  }

 private:
  // A second instance of the real Reassembler, fed the same packets: logs a digest of every
  // frame the firmware reassembles (for differential checks against Kotlin and the spec) and
  // how many packets each frame took (an ART_CHUNK must fit in one packet, §5).
  void feedShadow(const Bytes& p) {
    if (!p.empty() && (p[0] & kPacketStart) != 0) shadowPackets_ = 0;
    ++shadowPackets_;
    const Reassembler::Result r = shadow_.push(p.data(), p.size());
    shadow_.takeSeqGap();
    if (r != Reassembler::Result::FrameReady) return;
    const uint8_t* f = shadow_.frame();
    const size_t n = shadow_.frameLength();
    log(Json("frame").num("type", f[0]).num("len", n).u32hex("crc", crc32(f, n)).num("packets", shadowPackets_));
    if (f[0] == static_cast<uint8_t>(FrameType::ArtChunk) && shadowPackets_ != 1) {
      log(Json("violation").str("what", "art_chunk_split").num("packets", shadowPackets_).num("len", n));
    }
  }

  void log(Json&& j) { log(j); }
  void log(Json& j) {
    fputs(j.text().c_str(), events_);
    fputc('\n', events_);
  }

  FILE* events_;
  std::string artDir_;
  Receiver receiver_;
  Reassembler shadow_;
  uint32_t shadowPackets_ = 0;
  Packetizer tx_;
  uint16_t mtu_ = kMinAttMtu;
  ArtFormat format_ = ArtFormat::Jpeg;
  uint32_t max_ = 0;
  Bytes buffers_[2];
  int nextBuffer_ = 0;
  bool noMemory_ = false;
  bool syncEverSent_ = false;
  uint32_t lastSyncMs_ = 0;
  uint32_t now_ = 0;
  unsigned artFiles_ = 0;
  std::vector<std::string> out_;
  bool helloSeen_ = false;
  bool haveReported_ = false;
  DisplaySettings reported_;  // the settings "in effect" (defaults until a SET_DISPLAY)
  LyricsStore lyrics_;
  LineArtStore lineArt_;
  std::vector<uint8_t> lineArtMem_;
  unsigned powerOffs_ = 0, lineArtRefused_ = 0;
  CoverColorsFrame colors_;
  unsigned colorsCount_ = 0;
  uint8_t moods_[kMaxLyricsLines] = {};
  uint32_t moodsTrack_ = 0;
  unsigned moodsCount_ = 0;
  uint32_t tempoTrack_ = 0;
  uint16_t tempoBpm_ = 0;
  unsigned tempoCount_ = 0;
};

[[noreturn]] void usage() {
  fputs("usage: device_sim --events FILE --art-dir DIR [--mtu N] [--format 0|1|2] [--max BYTES] [--lyrics BYTES]\n",
        stderr);
  exit(2);
}

}  // namespace

int main(int argc, char** argv) {
  std::string eventsPath, artDir = ".";
  unsigned mtu = 23, format = 1;
  unsigned long maxBytes = 32768;
  unsigned long lyricsBytes = 8192;
  for (int i = 1; i < argc; ++i) {
    const std::string a = argv[i];
    if (i + 1 >= argc) usage();
    const char* v = argv[++i];
    if (a == "--events") eventsPath = v;
    else if (a == "--art-dir") artDir = v;
    else if (a == "--mtu") mtu = static_cast<unsigned>(strtoul(v, nullptr, 10));
    else if (a == "--format") format = static_cast<unsigned>(strtoul(v, nullptr, 10));
    else if (a == "--max") maxBytes = strtoul(v, nullptr, 10);
    else if (a == "--lyrics") lyricsBytes = strtoul(v, nullptr, 10);
    else usage();
  }
  FILE* events = eventsPath.empty() ? stderr : fopen(eventsPath.c_str(), "w");
  if (events == nullptr) {
    perror(eventsPath.c_str());
    return 2;
  }
  setvbuf(stdout, nullptr, _IOFBF, 1 << 16);

  static Device device(events, artDir, static_cast<uint16_t>(lyricsBytes));  // static: Receiver/Reassembler buffers are large
  device.connect(static_cast<uint16_t>(mtu), static_cast<ArtFormat>(format), static_cast<uint32_t>(maxBytes));

  Reassembler standalone;  // REASM differential
  std::string line;
  char buf[1 << 16];
  bool quit = false;
  while (!quit && fgets(buf, sizeof buf, stdin) != nullptr) {
    line.assign(buf);
    while (!line.empty() && (line.back() == '\n' || line.back() == '\r')) line.pop_back();
    // Very long lines (none expected: a packet is <= 512 bytes) would be split by fgets.
    const std::vector<std::string> t = split(line);
    std::vector<std::string>& out = device.out();
    out.clear();
    Bytes bytes;
    if (t.empty()) {
      // nothing
    } else if (t[0] == "P" && t.size() == 2 && fromHex(t[1], bytes)) {
      device.onRxPacket(bytes);
    } else if (t[0] == "T" && t.size() == 2) {
      device.setNow(static_cast<uint32_t>(strtoul(t[1].c_str(), nullptr, 10)));
    } else if (t[0] == "MARK" && t.size() == 2) {
      device.mark(t[1]);
    } else if (t[0] == "RESET") {
      device.reset();
    } else if (t[0] == "MTU" && t.size() == 2) {
      device.setMtu(static_cast<uint16_t>(strtoul(t[1].c_str(), nullptr, 10)));
    } else if (t[0] == "NOMEM" && t.size() == 2) {
      device.setNoMemory(t[1] == "1");
    } else if (t[0] == "CMD" && t.size() == 3) {
      uint8_t f[kCommandFrameSize];
      const Command c = static_cast<Command>(strtoul(t[1].c_str(), nullptr, 10));
      const size_t n = encodeCommand(f, sizeof f, c, static_cast<int32_t>(strtol(t[2].c_str(), nullptr, 10)));
      out.push_back(std::string("C ") + toString(c));
      device.sendFrame(f, n, "COMMAND", "harness");
    } else if (t[0] == "STATUS" && t.size() == 3) {
      uint8_t f[kArtStatusFrameSize];
      const ArtStatus st = static_cast<ArtStatus>(strtoul(t[2].c_str(), nullptr, 10));
      const size_t n = encodeArtStatus(f, sizeof f, static_cast<uint32_t>(strtoul(t[1].c_str(), nullptr, 10)), st);
      out.push_back(std::string("C ") + toString(st));
      device.sendFrame(f, n, "ART_STATUS", "harness");
    } else if (t[0] == "SYNC") {
      device.sendSyncRequest("harness");  // MusicLink::requestSync()
    } else if (t[0] == "INFO" && (t.size() == 8 || t.size() == 9) && fromHex(t[7], bytes)) {
      std::string name(bytes.begin(), bytes.end());
      if (t.size() == 9 && t[8] == "glue") {
        char fwName[kStringCapacity] = {};  // MusicLink::Impl::fwName, filled as in MusicLink::begin()
        const size_t n = utf8TruncatedLength(name.c_str(), kMaxStringBytes);
        memcpy(fwName, name.c_str(), n);
        fwName[n] = '\0';
        name = fwName;
      }
      DeviceInfo info;
      info.artFormat = static_cast<ArtFormat>(strtoul(t[1].c_str(), nullptr, 10));
      info.artWidth = static_cast<uint16_t>(strtoul(t[2].c_str(), nullptr, 10));
      info.artHeight = static_cast<uint16_t>(strtoul(t[3].c_str(), nullptr, 10));
      info.maxArtBytes = static_cast<uint32_t>(strtoul(t[4].c_str(), nullptr, 10));
      info.features = static_cast<uint8_t>(strtoul(t[5].c_str(), nullptr, 10));
      info.jpegQuality = static_cast<uint8_t>(strtoul(t[6].c_str(), nullptr, 10));
      info.firmwareName = name.c_str();
      uint8_t f[kMaxInfoSize];
      const size_t n = encodeInfo(f, sizeof f, info);
      out.push_back("I " + toHex(f, n));
    } else if (t[0] == "PKT" && t.size() == 4 && fromHex(t[3], bytes)) {
      Packetizer p;
      p.reset(static_cast<uint8_t>(strtoul(t[2].c_str(), nullptr, 10)));
      p.send(bytes.data(), bytes.size(), static_cast<uint16_t>(strtoul(t[1].c_str(), nullptr, 10)),
             [&out](const uint8_t* pk, size_t n) {
               out.push_back("N " + toHex(pk, n));
               return true;
             });
    } else if (t[0] == "REASM_RESET") {
      standalone.reset();
    } else if (t[0] == "REASM" && t.size() == 2 && fromHex(t[1], bytes)) {
      const Reassembler::Result r = standalone.push(bytes.data(), bytes.size());
      const bool gap = standalone.takeSeqGap();
      const char* rs = r == Reassembler::Result::FrameReady ? "frame" : r == Reassembler::Result::Pending ? "pending" : "dropped";
      std::string fh = r == Reassembler::Result::FrameReady ? toHex(standalone.frame(), standalone.frameLength()) : "-";
      if (fh.empty()) fh = "-";
      out.push_back(std::string("R ") + rs + " " + (gap ? "1" : "0") + " " + fh);
    } else if (t[0] == "UTF8" && t.size() == 3 && fromHex(t[2], bytes)) {
      std::string s(bytes.begin(), bytes.end());
      out.push_back("U " + std::to_string(utf8TruncatedLength(s.c_str(), strtoul(t[1].c_str(), nullptr, 10))));
    } else if (t[0] == "TRACKID" && t.size() == 4) {
      Bytes a, b, c;
      if (fromHex(t[1], a) && fromHex(t[2], b) && fromHex(t[3], c)) {
        const std::string sa(a.begin(), a.end()), sb(b.begin(), b.end()), sc(c.begin(), c.end());
        char k[16];
        snprintf(k, sizeof k, "K %08x", computeTrackId(sa.c_str(), sb.c_str(), sc.c_str()));
        out.push_back(k);
      }
    } else if (t[0] == "CRC" && t.size() == 2 && fromHex(t[1], bytes)) {
      char k[16];
      snprintf(k, sizeof k, "K %08x", crc32(bytes.data(), bytes.size()));
      out.push_back(k);
    } else if (t[0] == "EXTRAP" && t.size() == 7) {
      PlaybackInfo pb;
      pb.state = static_cast<PlayState>(strtoul(t[1].c_str(), nullptr, 10));
      pb.positionMs = static_cast<uint32_t>(strtoul(t[2].c_str(), nullptr, 10));
      pb.rate = static_cast<uint16_t>(strtoul(t[3].c_str(), nullptr, 10));
      const uint32_t v = extrapolatePositionMs(pb, static_cast<uint32_t>(strtoul(t[4].c_str(), nullptr, 10)),
                                               static_cast<uint32_t>(strtoul(t[5].c_str(), nullptr, 10)),
                                               static_cast<uint32_t>(strtoul(t[6].c_str(), nullptr, 10)));
      out.push_back("X " + std::to_string(v));
    } else if (t[0] == "INFO11" && t.size() == 9 && fromHex(t[7], bytes)) {
      const std::string name(bytes.begin(), bytes.end());
      DeviceInfo info;
      info.artFormat = static_cast<ArtFormat>(strtoul(t[1].c_str(), nullptr, 10));
      info.artWidth = static_cast<uint16_t>(strtoul(t[2].c_str(), nullptr, 10));
      info.artHeight = static_cast<uint16_t>(strtoul(t[3].c_str(), nullptr, 10));
      info.maxArtBytes = static_cast<uint32_t>(strtoul(t[4].c_str(), nullptr, 10));
      info.features = static_cast<uint8_t>(strtoul(t[5].c_str(), nullptr, 10));
      info.jpegQuality = static_cast<uint8_t>(strtoul(t[6].c_str(), nullptr, 10));
      info.firmwareName = name.c_str();
      info.maxLyricsBytes = static_cast<uint16_t>(strtoul(t[8].c_str(), nullptr, 10));
      uint8_t f[kMaxInfoSize];
      const size_t n = encodeInfo(f, sizeof f, info);
      out.push_back("I " + toHex(f, n));
    } else if (t[0] == "INFO12" && t.size() == 10 && fromHex(t[7], bytes)) {
      const std::string name(bytes.begin(), bytes.end());
      Bytes buildBytes;
      if (!fromHex(t[9], buildBytes)) {
        out.push_back("E bad build id hex");
      } else {
        const std::string build(buildBytes.begin(), buildBytes.end());
        DeviceInfo info;
        info.artFormat = static_cast<ArtFormat>(strtoul(t[1].c_str(), nullptr, 10));
        info.artWidth = static_cast<uint16_t>(strtoul(t[2].c_str(), nullptr, 10));
        info.artHeight = static_cast<uint16_t>(strtoul(t[3].c_str(), nullptr, 10));
        info.maxArtBytes = static_cast<uint32_t>(strtoul(t[4].c_str(), nullptr, 10));
        info.features = static_cast<uint8_t>(strtoul(t[5].c_str(), nullptr, 10));
        info.jpegQuality = static_cast<uint8_t>(strtoul(t[6].c_str(), nullptr, 10));
        info.firmwareName = name.c_str();
        info.maxLyricsBytes = static_cast<uint16_t>(strtoul(t[8].c_str(), nullptr, 10));
        info.buildId = build.c_str();
        uint8_t f[kMaxInfoSize];
        const size_t n = encodeInfo(f, sizeof f, info);
        out.push_back("I " + toHex(f, n));
      }
    } else if (t[0] == "INFO16" && t.size() == 14 && fromHex(t[7], bytes)) {
      // INFO12's fields, then features2 lineArtBytes screenWidth screenHeight (v1.6 §14.1)
      const std::string name(bytes.begin(), bytes.end());
      Bytes buildBytes;
      if (!fromHex(t[9], buildBytes)) {
        out.push_back("E bad build id hex");
      } else {
        const std::string build(buildBytes.begin(), buildBytes.end());
        DeviceInfo info;
        info.artFormat = static_cast<ArtFormat>(strtoul(t[1].c_str(), nullptr, 10));
        info.artWidth = static_cast<uint16_t>(strtoul(t[2].c_str(), nullptr, 10));
        info.artHeight = static_cast<uint16_t>(strtoul(t[3].c_str(), nullptr, 10));
        info.maxArtBytes = static_cast<uint32_t>(strtoul(t[4].c_str(), nullptr, 10));
        info.features = static_cast<uint8_t>(strtoul(t[5].c_str(), nullptr, 10));
        info.jpegQuality = static_cast<uint8_t>(strtoul(t[6].c_str(), nullptr, 10));
        info.firmwareName = name.c_str();
        info.maxLyricsBytes = static_cast<uint16_t>(strtoul(t[8].c_str(), nullptr, 10));
        info.buildId = build.c_str();
        info.features2 = static_cast<uint8_t>(strtoul(t[10].c_str(), nullptr, 10));
        info.lineArtBytes = static_cast<uint16_t>(strtoul(t[11].c_str(), nullptr, 10));
        info.screenWidth = static_cast<uint16_t>(strtoul(t[12].c_str(), nullptr, 10));
        info.screenHeight = static_cast<uint16_t>(strtoul(t[13].c_str(), nullptr, 10));
        uint8_t f[kMaxInfoSize];
        const size_t n = encodeInfo(f, sizeof f, info);
        out.push_back("I " + toHex(f, n));
      }
    } else if (t[0] == "LEND" && t.size() == 2) {
      device.lendLineArt(static_cast<uint16_t>(strtoul(t[1].c_str(), nullptr, 10)));
    } else if (t[0] == "POWEROFFS") {
      out.push_back(device.powerOffLine());
    } else if (t[0] == "LINEART" && t.size() == 6) {
      out.push_back(device.lineArtLine(static_cast<uint32_t>(strtoul(t[1].c_str(), nullptr, 16)),
                                       static_cast<uint16_t>(strtoul(t[2].c_str(), nullptr, 10)),
                                       static_cast<uint32_t>(strtoul(t[3].c_str(), nullptr, 16)),
                                       static_cast<uint16_t>(strtoul(t[4].c_str(), nullptr, 10)),
                                       static_cast<uint16_t>(strtoul(t[5].c_str(), nullptr, 10))));
    } else if (t[0] == "REPORT") {
      device.report();
    } else if (t[0] == "LYRICS") {
      const LyricsStore& l = device.lyrics();
      char h[96];
      snprintf(h, sizeof h, "L %u %u %u %u %08x", static_cast<unsigned>(l.state()), l.synced() ? 1u : 0u,
               static_cast<unsigned>(l.lineCount()), static_cast<unsigned>(l.announced()), l.trackId());
      out.push_back(h);
      for (uint16_t i = 0; i < l.lineCount(); ++i) {
        const char* txt = l.text(i);
        const std::string th = toHex(reinterpret_cast<const uint8_t*>(txt), strlen(txt));
        out.push_back("Y " + std::to_string(l.startMs(i)) + " " + (th.empty() ? "-" : th));
      }
    } else if (t[0] == "TEMPO") {
      out.push_back(device.tempoLine());
    } else if (t[0] == "COLORS") {
      out.push_back(device.colorsLine());
    } else if (t[0] == "MOODS" && t.size() == 2) {
      out.push_back(device.moodsLine(static_cast<unsigned>(strtoul(t[1].c_str(), nullptr, 10))));
    } else if (t[0] == "LYRICSAT" && t.size() == 2) {
      out.push_back("A " + std::to_string(device.lyrics().lineAt(static_cast<uint32_t>(strtoul(t[1].c_str(), nullptr, 10)))));
    } else if (t[0] == "QUIT") {
      quit = true;  // stats are written below
    } else {
      out.push_back("E bad command: " + line.substr(0, 80));
    }
    for (const std::string& o : out) {
      fputs(o.c_str(), stdout);
      fputc('\n', stdout);
    }
    fputs(".\n", stdout);
    fflush(stdout);
    fflush(events);
  }
  device.finish();
  if (events != stderr) fclose(events);
  return 0;
}
