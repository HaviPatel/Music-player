// Shows store (docs/PROTOCOL.md §11): animations kept in a raw flash area and played by the
// device on its own (the screensaver).
//
// Portable: no Arduino / ESP-IDF here. The flash itself sits behind ShowFlash, so the same code
// runs on the ESP32 (MusicLinkShowsEsp.cpp: the default partition scheme's spare "spiffs"
// partition) and in the host tests (a RAM array).
//
// Layout of the area:
//   sector 0, sector 1   two copies of the directory (A/B): a save writes the older copy, so a
//                        power cut mid-save leaves the other one intact
//   sector 2 ...         show files, each starting on a sector boundary
//
// Installing writes the new file into free space while the old one (same id) stays usable, then
// one directory save switches over. The show being played is pinned: its sectors are not reused
// until it is closed, even after it was deleted or replaced.
#pragma once

#include <stddef.h>
#include <stdint.h>

#include "MusicLinkProtocol.h"

namespace musiclink {

class ShowFlash {
 public:
  virtual ~ShowFlash() = default;
  virtual uint32_t size() const = 0;                     // bytes, a multiple of kSector
  virtual bool erase(uint32_t offset, uint32_t len) = 0;  // sector-aligned
  virtual bool write(uint32_t offset, const void* data, size_t len) = 0;
  virtual bool read(uint32_t offset, void* data, size_t len) = 0;
  // A read-only view of [offset, offset + len) for playback, or nullptr. One view at a time:
  // map() replaces the previous one.
  virtual const uint8_t* map(uint32_t offset, uint32_t len) = 0;
  virtual void unmap() {}
  // The store calls these around every public method (it is used from two tasks).
  virtual void lock() {}
  virtual void unlock() {}

  static constexpr uint32_t kSector = 4096;
};

class ShowStore {
 public:
  static constexpr uint16_t kDefaultDelaySec = 60;

  struct Entry {
    char id[kMaxShowIdBytes + 1] = {};
    char build[kMaxShowBuildBytes + 1] = {};
    uint32_t offset = 0;  // in the flash area
    uint32_t size = 0;
    uint32_t crc32 = 0;
  };

  explicit ShowStore(ShowFlash& flash) : flash_(flash) {}

  // Reads the directory. False if the area is too small to use (the store then stays empty and
  // refuses installs); a blank or damaged directory just means "no shows".
  bool begin();
  bool usable() const { return usable_; }

  uint32_t totalBytes() const;  // room for show files
  uint32_t freeBytes() const;   // totalBytes minus the shows (rounded up to whole sectors)
  size_t count() const;
  bool entry(size_t i, Entry& out) const;
  bool find(const char* id, Entry& out) const;
  // The screensaver show id ("" = none) and how long the music must be stopped first.
  void screensaver(char* id /* kMaxShowIdBytes + 1 */, uint16_t& delaySec) const;
  // Changes whenever the shows or the screensaver change.
  uint32_t generation() const;

  // SET_SCREENSAVER: id "" turns it off; an id that is not stored is refused.
  bool setScreensaver(const char* id, uint16_t delaySec);
  // v1.9 §17: the show picture mode shows ("" = none).
  void picture(char* id /* kMaxShowIdBytes + 1 */) const;
  // SET_PICTURE: id "" = none; an id that is not stored is refused.
  bool setPicture(const char* id);
  // SHOW_DELETE. False if it is not stored (or the directory could not be saved).
  bool remove(const char* id);
  // The SHOWS frame (§11.2) for the current state; 0 if `cap` is too small. withPicture: v1.9
  // §17, the picture id goes after the list.
  size_t encodeShowsFrame(uint8_t* out, size_t cap, bool withPicture = false) const;

  // ---- installing (one at a time; the BLE task) ----
  ShowStatus installBegin(const ShowBeginFrame& meta);
  bool installWrite(uint32_t offset, const uint8_t* data, size_t len);  // in order, from 0
  // Reads the file back (CRC-32 and the .show checks), then saves the directory: Done,
  // BadData or FlashError. The first show installed becomes the screensaver; the first picture
  // ("pic-" id, §17) becomes the picture instead.
  ShowStatus installCommit();
  void installAbort();
  bool installing() const;

  // ---- playing (the UI task) ----
  // Maps the show and pins its sectors; nullptr if it is not stored. Closes any open show.
  const uint8_t* open(const char* id, uint32_t& size);
  void close();

 private:
  struct Guard {
    explicit Guard(ShowFlash& f) : f_(f) { f_.lock(); }
    ~Guard() { f_.unlock(); }
    ShowFlash& f_;
  };
  struct Directory {
    uint32_t seq = 0;
    char screensaver[kMaxShowIdBytes + 1] = {};
    uint16_t delaySec = kDefaultDelaySec;
    uint8_t count = 0;
    Entry entries[kMaxShows];
    char picture[kMaxShowIdBytes + 1] = {};  // v1.9: kept in the extension after the directory
  };
  static constexpr uint32_t kDirBytes = 912;
  // v1.9: "MLSP", the picture id (32), CRC-32, right after the directory in the same sector.
  // Older firmware reads only the 912 bytes and never sees it (a Roll Back keeps the shows).
  static constexpr uint32_t kExtBytes = 40;
  static constexpr uint32_t kDataStart = 2 * ShowFlash::kSector;

  static uint32_t roundUp(uint32_t n) { return (n + ShowFlash::kSector - 1) / ShowFlash::kSector * ShowFlash::kSector; }
  int indexOf(const char* id) const;
  bool readDir(uint32_t sector, Directory& out);
  bool saveDir();  // work_ to the other copy; on success it becomes dir_
  bool findGap(uint32_t need, int skipIndex, uint32_t& offset) const;
  bool overlapsUsed(uint32_t start, uint32_t end, int skipIndex) const;
  uint32_t freeLocked() const;
  bool checkFile();

  ShowFlash& flash_;
  bool usable_ = false;
  Directory dir_;
  Directory work_;  // the next directory while it is being saved
  uint32_t dirSector_ = 0;  // where dir_ came from / was last saved (0 or kSector)
  uint32_t generation_ = 0;

  struct Install {
    bool active = false;
    ShowBeginFrame meta;
    uint32_t offset = 0;
    uint32_t erasedEnd = 0;  // absolute: sectors below this are erased (or written)
    uint32_t written = 0;
  } inst_;

  bool pinned_ = false;
  uint32_t pinStart_ = 0, pinEnd_ = 0;

  uint8_t buf_[kDirBytes + kExtBytes];  // directory (de)serialising and read-back
};

}  // namespace musiclink
