#include "MusicLinkShows.h"

#include <string.h>

namespace musiclink {

namespace {

constexpr uint32_t kDirMagic = 0x44534C4Du;  // "MLSD"
constexpr uint32_t kExtMagic = 0x50534C4Du;  // "MLSP" (v1.9 extension: the picture)
constexpr uint8_t kDirVersion = 1;
constexpr size_t kEntryBytes = 32 + 64 + 12;
constexpr size_t kEntriesAt = 44;
constexpr size_t kCrcAt = kEntriesAt + kMaxShows * kEntryBytes;  // 908
static_assert(kCrcAt + 4 == 912, "directory layout");

uint32_t rd32(const uint8_t* p) { return p[0] | p[1] << 8 | p[2] << 16 | static_cast<uint32_t>(p[3]) << 24; }
uint16_t rd16(const uint8_t* p) { return static_cast<uint16_t>(p[0] | p[1] << 8); }
void wr32(uint8_t* p, uint32_t v) {
  p[0] = v & 0xFF;
  p[1] = (v >> 8) & 0xFF;
  p[2] = (v >> 16) & 0xFF;
  p[3] = (v >> 24) & 0xFF;
}
void wr16(uint8_t* p, uint16_t v) {
  p[0] = v & 0xFF;
  p[1] = (v >> 8) & 0xFF;
}
// A fixed NUL-padded field into a NUL-terminated string (cap includes the NUL).
void getField(char* dst, const uint8_t* src, size_t cap) {
  memcpy(dst, src, cap - 1);
  dst[cap - 1] = '\0';
}
void putField(uint8_t* dst, const char* src, size_t cap) {
  memset(dst, 0, cap);
  strncpy(reinterpret_cast<char*>(dst), src, cap - 1);
}
uint16_t clampDelay(uint16_t s) { return s < 5 ? 5 : (s > 3600 ? 3600 : s); }

}  // namespace

bool ShowStore::begin() {
  Guard g(flash_);
  usable_ = false;
  dir_ = Directory();
  dirSector_ = ShowFlash::kSector;  // the first save goes to sector 0
  inst_ = Install();
  if (flash_.size() < kDataStart + ShowFlash::kSector) return false;
  usable_ = true;
  Directory a, b;
  const bool okA = readDir(0, a);
  const bool okB = readDir(ShowFlash::kSector, b);
  if (okA && (!okB || static_cast<int32_t>(a.seq - b.seq) > 0)) {
    dir_ = a;
    dirSector_ = 0;
  } else if (okB) {
    dir_ = b;
    dirSector_ = ShowFlash::kSector;
  }
  ++generation_;
  return true;
}

uint32_t ShowStore::totalBytes() const {
  Guard g(flash_);
  return usable_ ? flash_.size() - kDataStart : 0;
}

uint32_t ShowStore::freeBytes() const {
  Guard g(flash_);
  return freeLocked();
}

uint32_t ShowStore::freeLocked() const {
  if (!usable_) return 0;
  // the largest gap a new show could go into right now
  uint32_t best = 0;
  uint32_t starts[kMaxShows + 2];
  size_t n = 0;
  starts[n++] = kDataStart;
  for (uint8_t i = 0; i < dir_.count; ++i) starts[n++] = dir_.entries[i].offset + roundUp(dir_.entries[i].size);
  if (pinned_) starts[n++] = pinEnd_;
  for (size_t k = 0; k < n; ++k) {
    const uint32_t s = starts[k];
    if (s >= flash_.size() || overlapsUsed(s, s + 1, -1)) continue;
    uint32_t end = flash_.size();
    for (uint8_t i = 0; i < dir_.count; ++i) {
      const uint32_t o = dir_.entries[i].offset;
      if (o >= s && o < end) end = o;
    }
    if (pinned_ && pinStart_ >= s && pinStart_ < end) end = pinStart_;
    if (end - s > best) best = end - s;
  }
  return best;
}

size_t ShowStore::count() const {
  Guard g(flash_);
  return dir_.count;
}

bool ShowStore::entry(size_t i, Entry& out) const {
  Guard g(flash_);
  if (i >= dir_.count) return false;
  out = dir_.entries[i];
  return true;
}

bool ShowStore::find(const char* id, Entry& out) const {
  Guard g(flash_);
  const int i = indexOf(id);
  if (i < 0) return false;
  out = dir_.entries[i];
  return true;
}

void ShowStore::screensaver(char* id, uint16_t& delaySec) const {
  Guard g(flash_);
  memcpy(id, dir_.screensaver, sizeof dir_.screensaver);
  delaySec = dir_.delaySec;
}

uint32_t ShowStore::generation() const {
  Guard g(flash_);
  return generation_;
}

bool ShowStore::setScreensaver(const char* id, uint16_t delaySec) {
  Guard g(flash_);
  if (!usable_ || id == nullptr || (id[0] != '\0' && indexOf(id) < 0)) return false;
  work_ = dir_;
  memset(work_.screensaver, 0, sizeof work_.screensaver);
  strncpy(work_.screensaver, id, kMaxShowIdBytes);
  if (delaySec != 0) work_.delaySec = clampDelay(delaySec);
  if (strcmp(work_.screensaver, dir_.screensaver) == 0 && work_.delaySec == dir_.delaySec) return true;
  return saveDir();
}

void ShowStore::picture(char* id) const {
  Guard g(flash_);
  memcpy(id, dir_.picture, sizeof dir_.picture);
}

bool ShowStore::setPicture(const char* id) {
  Guard g(flash_);
  if (!usable_ || id == nullptr || (id[0] != '\0' && indexOf(id) < 0)) return false;
  if (strcmp(id, dir_.picture) == 0) return true;
  work_ = dir_;
  memset(work_.picture, 0, sizeof work_.picture);
  strncpy(work_.picture, id, kMaxShowIdBytes);
  return saveDir();
}

bool ShowStore::remove(const char* id) {
  Guard g(flash_);
  const int i = indexOf(id);
  if (i < 0) return false;
  work_ = dir_;
  for (uint8_t k = static_cast<uint8_t>(i); k + 1 < work_.count; ++k) work_.entries[k] = work_.entries[k + 1];
  work_.entries[--work_.count] = Entry();
  if (strcmp(work_.screensaver, id) == 0) memset(work_.screensaver, 0, sizeof work_.screensaver);
  if (strcmp(work_.picture, id) == 0) memset(work_.picture, 0, sizeof work_.picture);
  return saveDir();
}

size_t ShowStore::encodeShowsFrame(uint8_t* out, size_t cap, bool withPicture) const {
  Guard g(flash_);
  const uint32_t total = usable_ ? flash_.size() - kDataStart : 0;
  const uint32_t free = freeLocked();
  ShowListEntry items[kMaxShows];
  for (uint8_t i = 0; i < dir_.count; ++i) items[i] = {dir_.entries[i].id, dir_.entries[i].build, dir_.entries[i].size};
  return encodeShows(out, cap, free, total, dir_.screensaver, dir_.delaySec, items, dir_.count,
                     withPicture ? dir_.picture : nullptr);
}

// ---------------------------------------------------------------------------
// installing
// ---------------------------------------------------------------------------
ShowStatus ShowStore::installBegin(const ShowBeginFrame& meta) {
  Guard g(flash_);
  inst_.active = false;
  if (!usable_) return ShowStatus::FlashError;
  if (!isValidShowId(meta.id) || meta.size == 0 || meta.size > flash_.size() - kDataStart) {
    return ShowStatus::BadRequest;
  }
  const int old = indexOf(meta.id);
  if (old < 0 && dir_.count >= kMaxShows) return ShowStatus::NoSpace;
  const uint32_t need = roundUp(meta.size);
  uint32_t at = 0;
  if (!findGap(need, -1, at)) {
    // only room in the old version's place: it goes now (unless it is playing: pinned)
    if (old < 0 || !findGap(need, old, at)) return ShowStatus::NoSpace;
    work_ = dir_;
    for (uint8_t k = static_cast<uint8_t>(old); k + 1 < work_.count; ++k) work_.entries[k] = work_.entries[k + 1];
    work_.entries[--work_.count] = Entry();
    // (the screensaver keeps its id: the new version takes over)
    if (!saveDir()) return ShowStatus::FlashError;
  }
  inst_.active = true;
  inst_.meta = meta;
  inst_.offset = at;
  inst_.erasedEnd = at;
  inst_.written = 0;
  return ShowStatus::Ready;
}

bool ShowStore::installWrite(uint32_t offset, const uint8_t* data, size_t len) {
  Guard g(flash_);
  if (!inst_.active || offset != inst_.written || len > inst_.meta.size - inst_.written) return false;
  if (len == 0) return true;
  const uint32_t start = inst_.offset + offset;
  const uint32_t end = start + static_cast<uint32_t>(len);
  while (inst_.erasedEnd < end) {
    if (!flash_.erase(inst_.erasedEnd, ShowFlash::kSector)) return false;
    inst_.erasedEnd += ShowFlash::kSector;
  }
  if (!flash_.write(start, data, len)) return false;
  inst_.written += static_cast<uint32_t>(len);
  return true;
}

ShowStatus ShowStore::installCommit() {
  Guard g(flash_);
  if (!inst_.active) return ShowStatus::Aborted;
  inst_.active = false;
  if (inst_.written != inst_.meta.size) return ShowStatus::BadData;
  // the bytes on flash must be the bytes that arrived (the receiver checked their CRC)
  Crc32 crc;
  for (uint32_t done = 0; done < inst_.meta.size;) {
    const uint32_t n = inst_.meta.size - done < sizeof buf_ ? inst_.meta.size - done : sizeof buf_;
    if (!flash_.read(inst_.offset + done, buf_, n)) return ShowStatus::FlashError;
    crc.update(buf_, n);
    done += n;
  }
  if (crc.value() != inst_.meta.crc32) return ShowStatus::FlashError;
  if (!checkFile()) return ShowStatus::BadData;

  work_ = dir_;
  const int old = indexOf(inst_.meta.id);
  if (old >= 0) {
    for (uint8_t k = static_cast<uint8_t>(old); k + 1 < work_.count; ++k) work_.entries[k] = work_.entries[k + 1];
    work_.entries[--work_.count] = Entry();
  }
  if (work_.count >= kMaxShows) return ShowStatus::NoSpace;  // (begin checked; cannot happen)
  Entry& e = work_.entries[work_.count++];
  e = Entry();
  memcpy(e.id, inst_.meta.id, sizeof e.id);
  memcpy(e.build, inst_.meta.build, sizeof e.build);
  e.offset = inst_.offset;
  e.size = inst_.meta.size;
  e.crc32 = inst_.meta.crc32;
  if (isPictureId(e.id)) {
    if (work_.picture[0] == '\0') memcpy(work_.picture, e.id, sizeof work_.picture);
  } else if (work_.screensaver[0] == '\0') {
    memcpy(work_.screensaver, e.id, sizeof work_.screensaver);
  }
  return saveDir() ? ShowStatus::Done : ShowStatus::FlashError;
}

void ShowStore::installAbort() {
  Guard g(flash_);
  inst_.active = false;
}

bool ShowStore::installing() const {
  Guard g(flash_);
  return inst_.active;
}

// The §11.3 checks, reading the installed file from flash piece by piece.
bool ShowStore::checkFile() {
  const uint32_t len = inst_.meta.size;
  const uint32_t base = inst_.offset;
  ShowHeader h;
  if (len < kShowHeaderBytes || !flash_.read(base, buf_, kShowHeaderBytes) ||
      !parseShowHeader(buf_, kShowHeaderBytes, h) || showTableEnd(h.frameCount) > len) {
    return false;
  }
  for (uint16_t i = 0; i < h.frameCount; ++i) {
    uint8_t e[8], soi[2];
    if (!flash_.read(base + kShowHeaderBytes + 8u * i, e, sizeof e)) return false;
    const uint32_t off = rd32(e), size = rd32(e + 4);
    if (!showFrameEntryValid(off, size, len, h.frameCount)) return false;
    if (!flash_.read(base + off, soi, sizeof soi) || soi[0] != 0xFF || soi[1] != 0xD8) return false;
  }
  return true;
}

// ---------------------------------------------------------------------------
// playing
// ---------------------------------------------------------------------------
const uint8_t* ShowStore::open(const char* id, uint32_t& size) {
  Guard g(flash_);
  if (pinned_) {
    flash_.unmap();
    pinned_ = false;
  }
  const int i = indexOf(id);
  if (i < 0) return nullptr;
  const Entry& e = dir_.entries[i];
  const uint8_t* p = flash_.map(e.offset, e.size);
  if (p == nullptr) return nullptr;
  pinned_ = true;
  pinStart_ = e.offset;
  pinEnd_ = e.offset + roundUp(e.size);
  size = e.size;
  return p;
}

void ShowStore::close() {
  Guard g(flash_);
  if (!pinned_) return;
  flash_.unmap();
  pinned_ = false;
}

// ---------------------------------------------------------------------------
// internals (callers hold the lock)
// ---------------------------------------------------------------------------
int ShowStore::indexOf(const char* id) const {
  if (id == nullptr || id[0] == '\0') return -1;
  for (uint8_t i = 0; i < dir_.count; ++i)
    if (strcmp(dir_.entries[i].id, id) == 0) return i;
  return -1;
}

bool ShowStore::readDir(uint32_t sector, Directory& out) {
  if (!flash_.read(sector, buf_, kDirBytes)) return false;
  if (rd32(buf_) != kDirMagic || buf_[4] != kDirVersion || buf_[5] > kMaxShows) return false;
  Crc32 crc;
  crc.update(buf_, kCrcAt);
  if (crc.value() != rd32(buf_ + kCrcAt)) return false;
  Directory d;
  d.count = buf_[5];
  d.delaySec = clampDelay(rd16(buf_ + 6));
  d.seq = rd32(buf_ + 8);
  getField(d.screensaver, buf_ + 12, sizeof d.screensaver);
  for (uint8_t i = 0; i < d.count; ++i) {
    const uint8_t* p = buf_ + kEntriesAt + i * kEntryBytes;
    Entry& e = d.entries[i];
    getField(e.id, p, sizeof e.id);
    getField(e.build, p + 32, sizeof e.build);
    e.offset = rd32(p + 96);
    e.size = rd32(p + 100);
    e.crc32 = rd32(p + 104);
    if (!isValidShowId(e.id) || e.offset < kDataStart || e.offset % ShowFlash::kSector != 0 || e.size == 0 ||
        e.offset > flash_.size() || e.size > flash_.size() - e.offset) {
      return false;
    }
  }
  if (d.screensaver[0] != '\0') {
    bool found = false;
    for (uint8_t i = 0; i < d.count; ++i) found = found || strcmp(d.entries[i].id, d.screensaver) == 0;
    if (!found) memset(d.screensaver, 0, sizeof d.screensaver);
  }
  // v1.9 extension (optional: a directory older firmware saved has none)
  if (flash_.read(sector + kDirBytes, buf_ + kDirBytes, kExtBytes) && rd32(buf_ + kDirBytes) == kExtMagic) {
    Crc32 ext;
    ext.update(buf_ + kDirBytes, kExtBytes - 4);
    if (ext.value() == rd32(buf_ + kDirBytes + kExtBytes - 4)) {
      getField(d.picture, buf_ + kDirBytes + 4, sizeof d.picture);
      bool found = false;
      for (uint8_t i = 0; i < d.count; ++i) found = found || strcmp(d.entries[i].id, d.picture) == 0;
      if (!found) memset(d.picture, 0, sizeof d.picture);
    }
  }
  out = d;
  return true;
}

// Writes work_ (with the next sequence number) to the copy that is not current; on success it
// becomes dir_. A power cut in between leaves the current copy, which is still valid.
bool ShowStore::saveDir() {
  work_.seq = dir_.seq + 1;
  memset(buf_, 0, sizeof buf_);
  wr32(buf_, kDirMagic);
  buf_[4] = kDirVersion;
  buf_[5] = work_.count;
  wr16(buf_ + 6, work_.delaySec);
  wr32(buf_ + 8, work_.seq);
  putField(buf_ + 12, work_.screensaver, sizeof work_.screensaver);
  for (uint8_t i = 0; i < work_.count; ++i) {
    uint8_t* p = buf_ + kEntriesAt + i * kEntryBytes;
    const Entry& e = work_.entries[i];
    putField(p, e.id, sizeof e.id);
    putField(p + 32, e.build, sizeof e.build);
    wr32(p + 96, e.offset);
    wr32(p + 100, e.size);
    wr32(p + 104, e.crc32);
  }
  Crc32 crc;
  crc.update(buf_, kCrcAt);
  wr32(buf_ + kCrcAt, crc.value());
  wr32(buf_ + kDirBytes, kExtMagic);
  putField(buf_ + kDirBytes + 4, work_.picture, sizeof work_.picture);
  Crc32 ext;
  ext.update(buf_ + kDirBytes, kExtBytes - 4);
  wr32(buf_ + kDirBytes + kExtBytes - 4, ext.value());
  const uint32_t all = kDirBytes + kExtBytes;
  const uint32_t target = dirSector_ == 0 ? ShowFlash::kSector : 0;
  if (!flash_.erase(target, ShowFlash::kSector) || !flash_.write(target, buf_, all)) return false;
  // read it back (a failed write must not count as saved)
  uint8_t chk[64];
  for (uint32_t done = 0; done < all; done += sizeof chk) {
    const uint32_t n = all - done < sizeof chk ? all - done : sizeof chk;
    if (!flash_.read(target + done, chk, n) || memcmp(chk, buf_ + done, n) != 0) return false;
  }
  dir_ = work_;
  dirSector_ = target;
  ++generation_;
  return true;
}

bool ShowStore::overlapsUsed(uint32_t start, uint32_t end, int skipIndex) const {
  for (uint8_t i = 0; i < dir_.count; ++i) {
    if (i == skipIndex) continue;
    const uint32_t s = dir_.entries[i].offset, e = s + roundUp(dir_.entries[i].size);
    if (start < e && s < end) return true;
  }
  return pinned_ && start < pinEnd_ && pinStart_ < end;
}

// The lowest free stretch of `need` bytes (sector-aligned), treating entry `skipIndex` as free.
bool ShowStore::findGap(uint32_t need, int skipIndex, uint32_t& offset) const {
  uint32_t best = 0;
  bool found = false;
  auto consider = [&](uint32_t s) {
    if (s < kDataStart || s > flash_.size() || need > flash_.size() - s) return;
    if (overlapsUsed(s, s + need, skipIndex)) return;
    if (!found || s < best) {
      best = s;
      found = true;
    }
  };
  consider(kDataStart);
  for (uint8_t i = 0; i < dir_.count; ++i)
    if (i != skipIndex) consider(dir_.entries[i].offset + roundUp(dir_.entries[i].size));
  if (pinned_) consider(pinEnd_);
  if (found) offset = best;
  return found;
}

}  // namespace musiclink
