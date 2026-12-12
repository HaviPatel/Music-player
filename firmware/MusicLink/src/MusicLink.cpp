// MusicLink.cpp — NimBLE-Arduino 2.x glue for the portable protocol layer.
//
// Threading model
// ---------------
// * NimBLE host task ("BLE task"): onConnect / onDisconnect / onMTUChange / onSubscribe /
//   onWrite. RX packets go straight into musiclink::Receiver (reassembly, parsing, artwork
//   state machine). Results are published into `rx*` state + a small event ring, both
//   guarded by `stateMutex`, and ART_STATUS is notified immediately. Nothing here blocks
//   for more than a memcpy; Serial logging is deferred to loop() through `logRing`.
// * Arduino loop task: MusicLink::loop() pops events, copies the matching `rx*` state
//   into the loop-side snapshot (track/playback/art) under the mutex, releases it and
//   only then invokes user callbacks. Accessors read the loop-side snapshot only.
// * TX: a device->phone frame may take several packets at MTU 23 (UPDATE_STATUS with a long
//   hotspot name does; the phone reassembles them). `txMutex` guards
//   the TX SEQ counter *and* the connection it belongs to (handle, subscription,
//   generation), so "check connection + assign SEQ + notify" is atomic: a send prepared
//   for an old connection can never consume SEQ 0 of the next one. ART_STATUS is sent at
//   once from the BLE task; if the stack is out of buffers it is queued (tagged with the
//   connection generation) and retried by loop(), in order. loop() itself never sleeps.
// * Artwork: two buffers. The BLE task receives into whichever buffer the loop does not
//   currently own; a completed image becomes `pendingIdx` and is handed to the loop
//   (`loopOwnedIdx`) without copying. A new transfer can therefore arrive while the
//   sketch is still drawing the previous image.
#include "MusicLink.h"

#include <NimBLEDevice.h>
#include <esp_heap_caps.h>
#include <esp_mac.h>
#include <esp_partition.h>
#include <freertos/FreeRTOS.h>
#include <freertos/semphr.h>
#include <stdarg.h>
#include <stdlib.h>
#include <string.h>

#include <atomic>
#include <new>

#include "MusicLinkShows.h"

using namespace musiclink;

namespace {

constexpr size_t kEventCapacity = 32;
constexpr size_t kLogLines = 16;
constexpr size_t kPendingStatusCap = 8;
constexpr uint32_t kSyncQuietMs = 1000;        // gaps this soon after a SYNC_REQUEST are ignored
constexpr uint32_t kAdvRetryIntervalMs = 1000;
constexpr size_t kMaxNameBytes = 29;  // 31-byte scan response - 2 bytes AD header
constexpr uint16_t kNoConn = BLE_HS_CONN_HANDLE_NONE;
constexpr int kMaxEventsPerLoop = 16;

enum class EvType : uint8_t {
  Connected,
  Disconnected,
  Track,
  Playback,
  ArtReady,
  ArtCleared,
  SessionCleared,
  Resync,
  DisplaySet,  // v1.1 SET_DISPLAY
  Lyrics,      // v1.1 lyrics store changed
  UpdateRequest,  // v1.2 UPDATE_MODE
  Shows,          // v1.3 a show installed / deleted, screensaver changed
};

struct Event {
  EvType type;
  uint32_t arg;
};

struct PendingStatus {
  uint32_t gen;  // connection generation the status belongs to
  uint32_t artId;
  ArtStatus status;
};

enum class SendResult : uint8_t { Sent, Busy, Stale };  // Busy = stack out of buffers

// A deferred log line: formatted by loop(), never on the (small) BLE task stack.
// `fmt` consumes (const char* s, unsigned long a, unsigned long b) in that order.
struct LogEntry {
  const char* fmt;
  const char* s;  // must be a string literal / static string
  uint32_t a;
  uint32_t b;
};

class Lock {
 public:
  // (a null mutex: begin() failed before creating it; nothing to guard then)
  explicit Lock(SemaphoreHandle_t m) : m_(m) {
    if (m_ != nullptr) xSemaphoreTake(m_, portMAX_DELAY);
  }
  ~Lock() {
    if (m_ != nullptr) xSemaphoreGive(m_);
  }
  Lock(const Lock&) = delete;
  Lock& operator=(const Lock&) = delete;

 private:
  SemaphoreHandle_t m_;
};

// v1.3 shows: the default partition scheme's "spiffs" data partition as raw flash (§11).
// Writes and erases come from the BLE task, maps from the loop task; the store locks around
// both with this recursive mutex.
class EspShowFlash : public ShowFlash {
 public:
  bool begin() {
    part_ = esp_partition_find_first(ESP_PARTITION_TYPE_DATA, ESP_PARTITION_SUBTYPE_DATA_SPIFFS, nullptr);
    mutex_ = xSemaphoreCreateRecursiveMutex();
    return part_ != nullptr && mutex_ != nullptr;
  }
  uint32_t size() const override { return part_->size / kSector * kSector; }
  bool erase(uint32_t offset, uint32_t len) override { return esp_partition_erase_range(part_, offset, len) == ESP_OK; }
  bool write(uint32_t offset, const void* data, size_t len) override {
    return esp_partition_write(part_, offset, data, len) == ESP_OK;
  }
  bool read(uint32_t offset, void* data, size_t len) override {
    return esp_partition_read(part_, offset, data, len) == ESP_OK;
  }
  const uint8_t* map(uint32_t offset, uint32_t len) override {
    unmap();
    const void* p = nullptr;
    if (esp_partition_mmap(part_, offset, len, ESP_PARTITION_MMAP_DATA, &p, &handle_) != ESP_OK) return nullptr;
    mapped_ = true;
    return static_cast<const uint8_t*>(p);
  }
  void unmap() override {
    if (!mapped_) return;
    esp_partition_munmap(handle_);
    mapped_ = false;
  }
  void lock() override { xSemaphoreTakeRecursive(mutex_, portMAX_DELAY); }
  void unlock() override { xSemaphoreGiveRecursive(mutex_); }

 private:
  const esp_partition_t* part_ = nullptr;
  SemaphoreHandle_t mutex_ = nullptr;
  esp_partition_mmap_handle_t handle_ = 0;
  bool mapped_ = false;
};

struct PendingShowStatus {
  bool have = false;
  uint32_t gen = 0;
  ShowStatus status = ShowStatus::Ready;
  uint32_t received = 0;
  char id[kMaxShowIdBytes + 1] = {};
};

uint8_t* allocArtBuffer(size_t n, bool preferPsram, bool* inPsram) {
  uint8_t* p = nullptr;
  if (preferPsram) {
    p = static_cast<uint8_t*>(heap_caps_malloc(n, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT));
    if (p != nullptr) {
      *inPsram = true;
      return p;
    }
  }
  p = static_cast<uint8_t*>(heap_caps_malloc(n, MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT));
  *inPsram = false;
  return p;
}

bool sameTrack(const MusicLinkTrack& a, const MusicLinkTrack& b) {
  return a.id == b.id && a.durationMs == b.durationMs && strcmp(a.title, b.title) == 0 &&
         strcmp(a.artist, b.artist) == 0 && strcmp(a.album, b.album) == 0 && strcmp(a.source, b.source) == 0;
}

const char* evName(EvType t) {
  switch (t) {
    case EvType::Connected: return "connected";
    case EvType::Disconnected: return "disconnected";
    case EvType::Track: return "track";
    case EvType::Playback: return "playback";
    case EvType::ArtReady: return "art-ready";
    case EvType::ArtCleared: return "art-cleared";
    case EvType::SessionCleared: return "session-cleared";
    case EvType::Resync: return "resync";
    case EvType::DisplaySet: return "set-display";
    case EvType::Lyrics: return "lyrics";
    case EvType::UpdateRequest: return "update-request";
    case EvType::Shows: return "shows";
  }
  return "?";
}

}  // namespace

// ===========================================================================
// Impl
// ===========================================================================
struct MusicLink::Impl : public NimBLEServerCallbacks, public NimBLECharacteristicCallbacks, public ReceiverListener {
  explicit Impl(MusicLink& o) : owner(o), receiver(*this) {}

  MusicLink& owner;
  MusicLinkConfig cfg;
  char name[kMaxNameBytes + 1] = {};
  char fwName[kStringCapacity] = {};
  bool started = false;

  NimBLEServer* server = nullptr;
  NimBLECharacteristic* rxChr = nullptr;
  NimBLECharacteristic* txChr = nullptr;
  NimBLECharacteristic* infoChr = nullptr;

  SemaphoreHandle_t stateMutex = nullptr;
  SemaphoreHandle_t txMutex = nullptr;

  // ---- BLE task only ----
  Receiver receiver;
  int8_t receivingIdx = -1;

  // ---- guarded by txMutex ----
  // NOTE: txMutex is a plain (non-recursive) FreeRTOS mutex and is held across
  // NimBLECharacteristic::notify(). NimBLE may deliver NimBLECharacteristicCallbacks::
  // onStatus() (BLE_GAP_EVENT_NOTIFY_TX) synchronously from inside notify() on the BLE
  // task, so onStatus must never be overridden to take txMutex: that self-deadlocks.
  Packetizer txPacketizer;
  uint16_t txConnHandle = kNoConn;
  bool txSubscribed = false;
  uint32_t txGen = 0;  // connection generation; +1 on every connect

  // ---- lock-free mirrors (authoritative copies live under txMutex) ----
  std::atomic<uint16_t> connHandle{kNoConn};
  std::atomic<uint32_t> connGen{0};
  std::atomic<uint16_t> attMtu{kMinAttMtu};
  std::atomic<bool> subscribed{false};
  std::atomic<uint32_t> notifyFailures{0};
  std::atomic<uint32_t> commandsSent{0};
  std::atomic<uint32_t> syncRequestsSent{0};
  // SYNC_REQUEST: at most one per burst of sequence gaps (spec §6)
  std::atomic<bool> syncPending{false};  // a gap wants a SYNC_REQUEST the BLE task couldn't send
  std::atomic<uint32_t> syncPendingGen{0};
  std::atomic<bool> syncEverSent{false};
  std::atomic<uint32_t> lastSyncMs{0};
  // advertising restart (retried from loop() if NimBLE refuses)
  std::atomic<bool> advRetry{false};
  std::atomic<uint32_t> lastAdvAttemptMs{0};

  // ---- guarded by stateMutex ----
  Event ring[kEventCapacity];
  size_t ringHead = 0;
  size_t ringCount = 0;
  uint32_t eventOverflows = 0;
  // Change counters: let loop() skip duplicate dispatches and replay transitions after an
  // event-queue overflow (Resync).
  uint32_t rxConnGen = 0;       // +1 per connect
  uint32_t rxSessionGen = 0;    // +1 per SESSION_CLEAR
  uint32_t rxArtClearGen = 0;   // +1 per ART_CLEAR
  uint32_t rxArtClearTrack = 0;
  uint32_t rxTrackVersion = 0;  // +1 per TRACK
  uint32_t rxPlaybackVersion = 0;
  PendingStatus pendingStatus[kPendingStatusCap];
  size_t pendingStatusHead = 0;
  size_t pendingStatusCount = 0;
  bool rxConnected = false;
  bool rxHasTrack = false;
  bool rxHasPlayback = false;
  MusicLinkTrack rxTrack;
  MusicLinkPlayback rxPlayback;
  // v1.1
  LyricsStore lyrics;           // written by the BLE task, read by loop() (both under the mutex)
  DisplaySettings rxDisplay;    // last SET_DISPLAY
  uint32_t rxDisplayVersion = 0;
  DisplaySettings reported;     // what reportDisplay() said is in effect
  MemoryReport memReport;       // v1.8: what reportMemory() said last
  bool memDirty = false, haveMem = false;
  bool haveReported = false;
  bool helloSeen = false;       // DISPLAY_STATE goes out after HELLO (§9.2)
  bool displayDirty = false;    // DISPLAY_STATE still to send
  // v1.2
  char rxUpdateSecret[kMaxUpdateSecret + 1] = {};  // last valid UPDATE_MODE secret
  uint32_t rxUpdateVersion = 0;
  // v1.3 (the store itself locks; these are under stateMutex)
  bool showsDirty = false;           // SHOWS still to send (after HELLO / a change)
  // v1.4
  uint32_t rxTempoTrack = 0;
  uint16_t rxTempoBpm = 0;
  // v1.5
  CoverColorsFrame rxColors;
  uint32_t rxColorsVersion = 0;
  // v1.10
  uint8_t* motion = nullptr;  // the newest COVER_MOTION frame (cfg.coverMotion), malloc'd
  size_t motionLen = 0, motionCap = 0;
  uint32_t motionVersion = 0;
  uint8_t* moods = nullptr;  // kMaxLyricsLines feelings for the lyrics of moodsTrack (cfg.colors)
  uint32_t moodsTrack = 0;
  // v1.6
  bool powerOffRequested = false;
  LineArtStore lineArt;  // its memory is lent by the sketch (setLineArtMemory)
  DeviceInfo info;       // what INFO says (kept, so dropLineArt() can say it again without drawn lyrics)
  PendingShowStatus pendingShow;     // the newest SHOW_STATUS the stack had no buffer for
  int8_t pendingIdx = -1;    // completed image waiting for loop()
  int8_t loopOwnedIdx = -1;  // image handed to the sketch
  ArtBeginFrame pendingMeta;
  MusicLinkStats rxStats;
  LogEntry logRing[kLogLines];
  size_t logHead = 0;
  size_t logCount = 0;
  uint32_t logDropped = 0;

  // ---- v1.3 shows (fixed after begin; nullptr = off) ----
  EspShowFlash* showFlash = nullptr;
  ShowStore* shows = nullptr;
  uint8_t* showsFrame = nullptr;  // kMaxShowsFrameSize, loop task only

  // ---- artwork buffers (fixed after begin) ----
  uint8_t* artBuf[2] = {nullptr, nullptr};
  uint8_t artBufCount = 0;
  uint32_t artCapacity = 0;
  bool artPsram = false;
  ArtFormat artFormat = ArtFormat::None;

  // ---- loop task only ----
  bool connected = false;
  bool hasTrack = false;
  MusicLinkTrack track;
  MusicLinkPlayback playback;
  MusicLinkArtwork art;
  MusicLinkTrack scratchTrack;  // keeps a 1 KB copy off the stack
  uint32_t seenConnGen = 0, seenSessionGen = 0, seenArtClearGen = 0;
  uint32_t seenTrackVersion = 0, seenPlaybackVersion = 0;
  uint32_t seenDisplayVersion = 0, seenLyricsVersion = 0, seenUpdateVersion = 0;
  bool dispatching = false;

  // -------------------------------------------------------------------------
  // helpers
  // -------------------------------------------------------------------------
  // BLE-task logging: stores the arguments, loop() formats them (no printf on the BLE
  // task stack, never blocks on Serial).
  void hostLog(const char* fmt, const char* str = "", uint32_t a = 0, uint32_t b = 0) {
    if (!cfg.debug) return;
    Lock l(stateMutex);
    if (logCount == kLogLines) {
      ++logDropped;
      return;
    }
    logRing[(logHead + logCount) % kLogLines] = {fmt, str, a, b};
    ++logCount;
  }

  void flushLogs() {
    if (!cfg.debug) return;
    for (size_t i = 0; i <= kLogLines; ++i) {
      LogEntry e{};
      bool have = false;
      uint32_t dropped = 0;
      {
        Lock l(stateMutex);
        if (logCount > 0) {
          e = logRing[logHead];
          logHead = (logHead + 1) % kLogLines;
          --logCount;
          have = true;
        } else {
          dropped = logDropped;
          logDropped = 0;
        }
      }
      if (!have) {
        if (dropped != 0) Serial.printf("[MusicLink] (%lu log lines dropped)\n", static_cast<unsigned long>(dropped));
        return;
      }
      Serial.print("[MusicLink] ");
      Serial.printf(e.fmt, e.s, static_cast<unsigned long>(e.a), static_cast<unsigned long>(e.b));
      Serial.println();
    }
  }

  void pushEventLocked(EvType t, uint32_t arg = 0) {
    if (ringCount > 0) {
      const Event& tail = ring[(ringHead + ringCount - 1) % kEventCapacity];
      if (tail.type == t && tail.arg == arg) return;  // coalesce repeats: state is read at dispatch
    }
    if (ringCount == kEventCapacity) {
      // loop() has not run for a long time: collapse everything into one resync.
      ++eventOverflows;
      ringHead = 0;
      ringCount = 1;
      ring[0] = {EvType::Resync, 0};
      return;
    }
    ring[(ringHead + ringCount) % kEventCapacity] = {t, arg};
    ++ringCount;
  }

  bool popEvent(Event& e) {
    Lock l(stateMutex);
    if (ringCount == 0) return false;
    e = ring[ringHead];
    ringHead = (ringHead + 1) % kEventCapacity;
    --ringCount;
    return true;
  }

  void resetRxModelLocked() {
    rxHasTrack = false;
    rxHasPlayback = false;
    rxTrack.clear();
    rxPlayback = MusicLinkPlayback();
    pendingIdx = -1;
    if (lyrics.clear()) pushEventLocked(EvType::Lyrics);
  }

  // One device->phone frame, only if connection `gen` is still the current one and the
  // phone subscribed to TX. Never waits for buffers (callable from any task).
  SendResult trySend(const uint8_t* f, size_t n, uint32_t gen) {
    if (txChr == nullptr) return SendResult::Stale;
    Lock l(txMutex);
    if (gen != txGen || txConnHandle == kNoConn || !txSubscribed) return SendResult::Stale;
    const uint16_t h = txConnHandle;
    const bool ok = txPacketizer.send(f, n, attMtu.load(), [&](const uint8_t* p, size_t len) { return txChr->notify(p, len, h); });
    return ok ? SendResult::Sent : SendResult::Busy;
  }

  // For sketch-initiated sends (commands): waits up to ~15 ms for stack buffers.
  bool sendFromLoop(const uint8_t* f, size_t n) {
    const uint32_t gen = connGen.load();
    for (int attempt = 0;; ++attempt) {
      const SendResult r = trySend(f, n, gen);
      if (r == SendResult::Sent) return true;
      if (r == SendResult::Stale || attempt >= 3) {
        if (r == SendResult::Busy) ++notifyFailures;
        return false;
      }
      vTaskDelay(pdMS_TO_TICKS(5));
    }
  }

  // ART_STATUS: send now, or queue (in order) for loop() if the stack is out of buffers.
  void sendOrQueueStatus(uint32_t artId, ArtStatus st) {
    const uint32_t gen = connGen.load();
    bool queueIt;
    {
      Lock l(stateMutex);
      queueIt = pendingStatusCount > 0;  // keep order behind earlier queued statuses
    }
    if (!queueIt) {
      uint8_t f[kArtStatusFrameSize];
      const size_t n = encodeArtStatus(f, sizeof f, artId, st);
      const SendResult r = trySend(f, n, gen);
      if (r == SendResult::Sent) hostLog("ART_STATUS %s for art #%lu", toString(st), artId);
      if (r == SendResult::Stale) hostLog("ART_STATUS %s for art #%lu dropped (no subscriber)", toString(st), artId);
      if (r != SendResult::Busy) return;
      hostLog("ART_STATUS %s for art #%lu queued (BLE stack busy)", toString(st), artId);
    }
    Lock l(stateMutex);
    if (pendingStatusCount == kPendingStatusCap) {  // drop the oldest
      pendingStatusHead = (pendingStatusHead + 1) % kPendingStatusCap;
      --pendingStatusCount;
      ++notifyFailures;
    }
    pendingStatus[(pendingStatusHead + pendingStatusCount) % kPendingStatusCap] = {gen, artId, st};
    ++pendingStatusCount;
  }

  // loop(): retries queued ART_STATUS frames and a deferred SYNC_REQUEST. Never sleeps.
  // Lock order is always stateMutex -> txMutex (trySend); nothing takes them the other way.
  void flushPendingTx() {
    {
      Lock l(stateMutex);  // held across peek/send/pop: the BLE task may clear the queue
      while (pendingStatusCount > 0) {
        const PendingStatus& ps = pendingStatus[pendingStatusHead];
        uint8_t f[kArtStatusFrameSize];
        const size_t n = encodeArtStatus(f, sizeof f, ps.artId, ps.status);
        if (trySend(f, n, ps.gen) == SendResult::Busy) break;  // try again next loop()
        pendingStatusHead = (pendingStatusHead + 1) % kPendingStatusCap;  // sent, or stale: drop
        --pendingStatusCount;
      }
    }
    if (syncPending.load()) {
      const SendResult r = sendSyncRequest(syncPendingGen.load());
      if (r != SendResult::Busy) syncPending = false;
    }
    // v1.1 DISPLAY_STATE: after HELLO and after every reportDisplay() change. Kept pending
    // while the phone hasn't subscribed yet or the stack is out of buffers.
    {
      Lock l(stateMutex);
      if (displayDirty && helloSeen && haveReported) {
        uint8_t f[kDisplayStateFrameSize];
        const size_t n = encodeDisplayState(f, sizeof f, reported);
        if (trySend(f, n, connGen.load()) == SendResult::Sent) displayDirty = false;
      }
      // v1.8 MEMORY: same rules (after HELLO, kept while the stack is busy)
      if (memDirty && helloSeen && haveMem) {
        uint8_t f[kMemoryFrameSize];
        const size_t n = encodeMemory(f, sizeof f, memReport);
        if (trySend(f, n, connGen.load()) == SendResult::Sent) memDirty = false;
      }
    }
    // v1.3: a SHOW_STATUS the BLE task could not send, then SHOWS (always after the status)
    if (shows != nullptr) {
      Lock l(stateMutex);
      if (pendingShow.have) {
        uint8_t f[kMaxShowStatusFrameSize];
        const size_t n = encodeShowStatus(f, sizeof f, pendingShow.status, pendingShow.received, pendingShow.id);
        if (trySend(f, n, pendingShow.gen) != SendResult::Busy) pendingShow.have = false;
      }
      if (!pendingShow.have && showsDirty && helloSeen) {
        const size_t n = shows->encodeShowsFrame(showsFrame, kMaxShowsFrameSize, cfg.pictures);
        if (trySend(showsFrame, n, connGen.load()) == SendResult::Sent) showsDirty = false;
      }
    }
  }

  // SHOW_STATUS (BLE task): now, or kept for loop() if the stack is out of buffers. Only the
  // newest is kept: within a transfer a later status supersedes an earlier one.
  void sendOrQueueShowStatus(ShowStatus st, uint32_t received, const char* id) {
    const uint32_t gen = connGen.load();
    Lock l(stateMutex);
    if (!pendingShow.have) {
      uint8_t f[kMaxShowStatusFrameSize];
      const size_t n = encodeShowStatus(f, sizeof f, st, received, id);
      if (trySend(f, n, gen) != SendResult::Busy) return;
    }
    pendingShow.have = true;
    pendingShow.gen = gen;
    pendingShow.status = st;
    pendingShow.received = received;
    const size_t n = id != nullptr ? strnlen(id, kMaxShowIdBytes) : 0;
    if (n > 0) memcpy(pendingShow.id, id, n);
    pendingShow.id[n] = '\0';
  }

  void markShowsChanged() {
    Lock l(stateMutex);
    showsDirty = true;
    pushEventLocked(EvType::Shows);
  }

  SendResult sendSyncRequest(uint32_t gen) {
    uint8_t f[kSyncRequestFrameSize];
    const size_t n = encodeSyncRequest(f, sizeof f);
    const SendResult r = trySend(f, n, gen);
    if (r == SendResult::Sent) {
      lastSyncMs = millis();
      syncEverSent = true;
      ++syncRequestsSent;
    }
    return r;
  }

  void startAdvertising() {
    lastAdvAttemptMs = millis();
    const bool ok = NimBLEDevice::startAdvertising();
    advRetry = !ok;
    if (!ok) hostLog("%sstartAdvertising() failed, retrying every %lu ms", "", kAdvRetryIntervalMs);
  }

  // -------------------------------------------------------------------------
  // NimBLE server callbacks (BLE task)
  // -------------------------------------------------------------------------
  void onConnect(NimBLEServer* s, NimBLEConnInfo& ci) override {
    const uint16_t h = ci.getConnHandle();
    if (connHandle.load() != kNoConn) {  // one central at a time
      s->disconnect(h);
      return;
    }
    receiver.reset();
    receivingIdx = -1;
    attMtu = ci.getMTU();
    uint32_t gen;
    {
      Lock l(txMutex);
      gen = ++txGen;
      txConnHandle = h;
      txSubscribed = false;
      txPacketizer.reset();
    }
    connGen = gen;
    connHandle = h;
    subscribed = false;
    syncPending = false;
    syncEverSent = false;
    advRetry = false;  // NimBLE stops advertising when a central connects
    {
      Lock l(stateMutex);
      resetRxModelLocked();
      pendingStatusCount = 0;
      helloSeen = false;
      displayDirty = false;
      showsDirty = false;
      pendingShow.have = false;
      rxConnected = true;
      ++rxConnGen;
      pushEventLocked(EvType::Connected, rxConnGen);
    }
    s->setDataLen(h, 251);  // LE Data Length Extension: faster artwork (best effort)
    hostLog("%sphone connected (handle %lu, MTU %lu)", "", h, ci.getMTU());
  }

  void onDisconnect(NimBLEServer*, NimBLEConnInfo& ci, int reason) override {
    if (ci.getConnHandle() != connHandle.load()) return;
    {
      Lock l(txMutex);
      txConnHandle = kNoConn;
      txSubscribed = false;
    }
    connHandle = kNoConn;
    subscribed = false;
    syncPending = false;
    receiver.reset();  // drops any transfer silently (we can't reply anyway)
    receivingIdx = -1;
    {
      Lock l(stateMutex);
      resetRxModelLocked();
      pendingStatusCount = 0;
      pendingShow.have = false;
      rxConnected = false;
      pushEventLocked(EvType::Disconnected, rxConnGen);
    }
    hostLog("%sdisconnected (reason 0x%lx), advertising again", "", static_cast<uint32_t>(reason));
    startAdvertising();
  }

  void onMTUChange(uint16_t mtu, NimBLEConnInfo& ci) override {
    if (ci.getConnHandle() != connHandle.load()) return;
    attMtu = mtu;
    hostLog("%sATT MTU %lu", "", mtu);
  }

  // -------------------------------------------------------------------------
  // NimBLE characteristic callbacks (BLE task)
  // -------------------------------------------------------------------------
  void onWrite(NimBLECharacteristic* c, NimBLEConnInfo& ci) override {
    if (c != rxChr || ci.getConnHandle() != connHandle.load()) return;
    const NimBLEAttValue v = c->getValue();
    receiver.onPacket(v.data(), v.size());

    const Reassembler::Stats& rs = receiver.reassembler().stats();
    const Receiver::Stats& fs = receiver.stats();
    Lock l(stateMutex);
    rxStats.packetsReceived = rs.packets;
    rxStats.framesReceived = rs.frames;
    rxStats.sequenceGaps = rs.seqGaps;
    rxStats.droppedPackets = rs.orphanPackets + rs.oversizeFrames + rs.emptyPackets;
    rxStats.unknownFrames = fs.unknownFrames;
    rxStats.malformedFrames = fs.malformedFrames;
    rxStats.artworkReceived = fs.artCompleted;
    rxStats.artworkFailed = fs.artFailed;
  }

  void onSubscribe(NimBLECharacteristic* c, NimBLEConnInfo& ci, uint16_t subValue) override {
    if (c != txChr) return;
    const bool on = (subValue & 0x0001) != 0;
    {
      Lock l(txMutex);
      if (ci.getConnHandle() != txConnHandle) return;
      txSubscribed = on;
    }
    subscribed = on;
    hostLog("TX notifications %s", subscribed ? "enabled" : "disabled");
  }

  // -------------------------------------------------------------------------
  // musiclink::ReceiverListener (BLE task)
  // -------------------------------------------------------------------------
  void onHello(const HelloFrame& h) override {
    if (h.protocolVersion != kProtocolVersion) {
      hostLog("%sHELLO with protocol version %lu (expected %lu)", "", h.protocolVersion, kProtocolVersion);
    } else {
      hostLog("%sHELLO v%lu", "", h.protocolVersion);
    }
    Lock l(stateMutex);
    helloSeen = true;
    displayDirty = true;  // loop() sends DISPLAY_STATE (if the sketch reported settings)
    showsDirty = shows != nullptr;  // and SHOWS (§11.1)
    memDirty = haveMem;             // and MEMORY (§16)
  }

  void onTrack(const TrackInfo& t) override {
    Lock l(stateMutex);
    // §9.3: TRACK for a different track clears the lyrics until new ones arrive.
    if (lyrics.state() != LyricsStore::State::None && lyrics.trackId() != t.id && lyrics.clear()) {
      pushEventLocked(EvType::Lyrics);
    }
    rxTrack = t;
    rxHasTrack = true;
    ++rxTrackVersion;
    pushEventLocked(EvType::Track, rxSessionGen);  // (a Track event from before a SESSION_CLEAR is stale)
  }

  void onPlayback(const PlaybackInfo& p) override {
    Lock l(stateMutex);
    static_cast<PlaybackInfo&>(rxPlayback) = p;
    rxPlayback.receivedAtMs = millis();
    rxHasPlayback = true;
    ++rxPlaybackVersion;
    pushEventLocked(EvType::Playback);
  }

  void onArtCleared(uint32_t trackId) override {
    Lock l(stateMutex);
    pendingIdx = -1;
    ++rxArtClearGen;
    rxArtClearTrack = trackId;
    pushEventLocked(EvType::ArtCleared, trackId);
  }

  void onSessionCleared() override {
    Lock l(stateMutex);
    resetRxModelLocked();
    ++rxSessionGen;
    pushEventLocked(EvType::SessionCleared);
  }

  // Spec §6: at most one SYNC_REQUEST per burst of gaps. Gaps within kSyncQuietMs of the
  // previous SYNC_REQUEST are ignored (not deferred): that full sync re-sends everything.
  void onSequenceGap() override {
    const uint32_t now = millis();
    if (syncPending.load() || (syncEverSent.load() && now - lastSyncMs.load() < kSyncQuietMs)) {
      hostLog("%sRX sequence gap (SYNC_REQUEST already sent/pending, ignored)");
      return;
    }
    const uint32_t gen = connGen.load();
    const SendResult r = sendSyncRequest(gen);
    if (r == SendResult::Busy) {  // stack out of buffers: loop() retries
      syncPendingGen = gen;
      syncPending = true;
    }
    hostLog(r == SendResult::Sent ? "%sRX sequence gap -> SYNC_REQUEST sent"
                                  : (r == SendResult::Busy ? "%sRX sequence gap -> SYNC_REQUEST queued"
                                                           : "%sRX sequence gap (no subscriber)"));
  }

  uint8_t* onArtBufferRequest(const ArtBeginFrame& b) override {
    Lock l(stateMutex);
    for (int8_t i = 0; i < static_cast<int8_t>(artBufCount); ++i) {
      if (i == loopOwnedIdx) continue;  // the sketch may be drawing from it right now
      if (pendingIdx == i) pendingIdx = -1;  // an undelivered image is superseded
      receivingIdx = i;
      return artBuf[i];
    }
    (void)b;
    return nullptr;
  }

  void onArtComplete(const ArtBeginFrame& b, const uint8_t*) override {
    Lock l(stateMutex);
    pendingIdx = receivingIdx;
    pendingMeta = b;
    pushEventLocked(EvType::ArtReady, b.artId);
  }

  void onArtStatus(uint32_t artId, ArtStatus st) override { sendOrQueueStatus(artId, st); }

  void onSetDisplay(const DisplaySettings& ds) override {
    Lock l(stateMutex);
    rxDisplay = ds;
    rxDisplay.clamp();
    if (!cfg.eyes && rxDisplay.mode == 2) rxDisplay.mode = 0;  // no eyes screen here
    if (!cfg.pictures && rxDisplay.mode == 3) rxDisplay.mode = 0;  // no picture mode here
    if (cfg.twoModes && (rxDisplay.mode == 1 || rxDisplay.mode == 2)) rxDisplay.mode = 0;  // §17
    ++rxDisplayVersion;
    pushEventLocked(EvType::DisplaySet);
  }
  void onLyricsBegin(const LyricsBeginFrame& b) override {
    Lock l(stateMutex);
    if (!lyrics.ready()) return;
    if (moods != nullptr) {  // new lyrics: their feelings come after their lines
      memset(moods, 0, kMaxLyricsLines);
      moodsTrack = b.trackId;
    }
    if (lyrics.begin(b)) pushEventLocked(EvType::Lyrics);
  }
  void onCoverColors(const CoverColorsFrame& c) override {
    if (!cfg.colors) return;
    Lock l(stateMutex);
    rxColors = c;
    ++rxColorsVersion;
    hostLog("%sCOVER_COLORS for track #%08lx: %06lx", c.hasColors() ? "" : "(no colour) ", c.trackId,
            (static_cast<uint32_t>(c.main[0]) << 16) | (static_cast<uint32_t>(c.main[1]) << 8) | c.main[2]);
  }
  void onCoverMotion(const CoverMotionFrame& m, const uint8_t* f, size_t len) override {
    if (!cfg.coverMotion) return;
    Lock l(stateMutex);
    if (len > motionCap) {
      uint8_t* p = static_cast<uint8_t*>(realloc(motion, len));
      if (p == nullptr) return;
      motion = p;
      motionCap = len;
    }
    memcpy(motion, f, len);
    motionLen = len;
    ++motionVersion;
    hostLog("COVER_MOTION for track #%08lx: %u parts, %u patches, %u bytes", m.trackId, m.regions, m.patches,
            static_cast<unsigned>(len));
  }
  void onPowerOff() override {
    if (!cfg.powerOff) return;
    Lock l(stateMutex);
    powerOffRequested = true;
    hostLog("POWER_OFF");
  }
  void onLineArtBegin(const LineArtBeginFrame& b) override {
    if (cfg.lineArtBytes == 0) return;
    Lock l(stateMutex);
    lineArt.begin(b);
  }
  void onLineArtData(const LineArtDataFrame& f) override {
    if (cfg.lineArtBytes == 0) return;
    Lock l(stateMutex);
    lineArt.add(f);
  }
  void onLyricsMoods(const LyricsMoodsFrame& m) override {
    if (!cfg.colors || moods == nullptr) return;
    Lock l(stateMutex);
    if (m.trackId != moodsTrack) return;  // (not the lyrics we have)
    for (uint16_t i = 0; i < m.count; ++i) {
      const uint32_t at = static_cast<uint32_t>(m.first) + i;
      if (at < kMaxLyricsLines) moods[at] = m.moods[i] <= kMaxLyricMood ? m.moods[i] : 0;
    }
  }
  void onLyricsLines(const LyricsLinesFrame& f) override {
    Lock l(stateMutex);
    if (lyrics.addLines(f)) pushEventLocked(EvType::Lyrics);
  }
  void onTempo(uint32_t trackId, uint16_t bpmX100) override {
    if (!cfg.eyes) return;
    Lock l(stateMutex);
    rxTempoTrack = trackId;
    rxTempoBpm = bpmX100;
    hostLog("%sTEMPO %lu (x100) for track #%08lx", "", bpmX100, trackId);
  }
  void onLyricsNone(uint32_t trackId) override {
    Lock l(stateMutex);
    if (!lyrics.ready()) return;
    if (lyrics.setNone(trackId)) pushEventLocked(EvType::Lyrics);
  }
  void onUpdateMode(const UpdateModeFrame& u) override {
    if (!u.valid || !cfg.updateMode) {  // answered right here; the sketch never sees it
      const UpdateStatus st = !u.valid ? UpdateStatus::BadSecret : UpdateStatus::NoUpdater;
      uint8_t f[kMaxUpdateStatusFrameSize];
      const size_t n = encodeUpdateStatus(f, sizeof f, st, "");
      trySend(f, n, connGen.load());
      hostLog("UPDATE_MODE answered %s", toString(st));
      return;
    }
    Lock l(stateMutex);
    memcpy(rxUpdateSecret, u.secret, sizeof rxUpdateSecret);
    ++rxUpdateVersion;
    pushEventLocked(EvType::UpdateRequest);
  }

  // v1.3 shows: bytes go straight to flash from here (the BLE task); erasing a 4 KB sector
  // takes a few tens of ms, which only slows the transfer down.
  ShowStatus onShowBegin(const ShowBeginFrame& b) override {
    const ShowStatus st = shows != nullptr ? shows->installBegin(b) : ShowStatus::BadRequest;
    hostLog("SHOW_BEGIN %s (%lu bytes)", toString(st), b.size);
    return st;
  }
  bool onShowData(uint32_t offset, const uint8_t* data, size_t len) override {
    return shows != nullptr && shows->installWrite(offset, data, len);
  }
  ShowStatus onShowEnd(const ShowBeginFrame& b) override {
    if (shows == nullptr) return ShowStatus::FlashError;
    const ShowStatus st = shows->installCommit();
    hostLog("SHOW_END %s (%lu bytes)", toString(st), b.size);
    if (st == ShowStatus::Done) markShowsChanged();
    return st;
  }
  void onShowAbort() override {
    if (shows != nullptr) shows->installAbort();
  }
  void onShowStatus(ShowStatus st, uint32_t received, const char* id) override {
    sendOrQueueShowStatus(st, received, id);
  }
  void onShowDelete(const char* id) override {
    if (shows == nullptr) return;
    const bool ok = shows->remove(id);
    hostLog("SHOW_DELETE %s", ok ? "done" : "(not stored)");
    markShowsChanged();  // answered with SHOWS either way
  }
  void onSetScreensaver(const char* id, uint16_t delaySec) override {
    if (shows == nullptr) return;
    const bool ok = shows->setScreensaver(id, delaySec);
    hostLog("SET_SCREENSAVER %s (%lu s)", ok ? "done" : "refused", delaySec);
    markShowsChanged();
  }
  void onSetPicture(const char* id) override {
    if (shows == nullptr || !cfg.pictures) return;
    const bool ok = shows->setPicture(id);
    hostLog("SET_PICTURE %s", ok ? "done" : "refused");
    markShowsChanged();  // answered with SHOWS either way
  }
};

// ===========================================================================
// MusicLink
// ===========================================================================
namespace {
MusicLink* g_instance = nullptr;
}

MusicLink::MusicLink() = default;

MusicLink::~MusicLink() {
  // BLE keeps running (NimBLE has no clean per-object teardown); a global MusicLink is
  // the intended use, so this only runs at program end.
  if (g_instance == this) g_instance = nullptr;
}

bool MusicLink::begin(const MusicLinkConfig& config) {
  if (impl_ != nullptr) return impl_->started;  // a failed begin() stays failed
  if (g_instance != nullptr) return false;       // one instance per device
  Impl* d = new Impl(*this);
  impl_ = d;
  g_instance = this;
  d->cfg = config;
  d->stateMutex = xSemaphoreCreateMutex();
  d->txMutex = xSemaphoreCreateMutex();
  if (d->stateMutex == nullptr || d->txMutex == nullptr) return false;

  // ---- name ----
  if (config.deviceName != nullptr && config.deviceName[0] != '\0') {
    const size_t n = utf8TruncatedLength(config.deviceName, kMaxNameBytes);
    memcpy(d->name, config.deviceName, n);
    d->name[n] = '\0';
  } else {
    uint8_t mac[6] = {};
    esp_read_mac(mac, ESP_MAC_BT);
    snprintf(d->name, sizeof d->name, "MusicLink-%02X%02X", mac[4], mac[5]);
  }
  {
    char def[40];
    snprintf(def, sizeof def, "MusicLink ESP32 %s", MUSICLINK_VERSION);
    const char* fw = config.firmwareName != nullptr ? config.firmwareName : def;
    const size_t n = utf8TruncatedLength(fw, kMaxStringBytes);  // never cut a code point
    memcpy(d->fwName, fw, n);
    d->fwName[n] = '\0';
  }

  // ---- artwork buffers ----
  d->artFormat = static_cast<ArtFormat>(config.artFormat);
  uint32_t cap = config.maxArtBytes;
  if (config.artFormat == MusicLinkArtFormat::RGB565) {
    const uint32_t need = static_cast<uint32_t>(config.artWidth) * config.artHeight * 2u;
    if (cap < need) cap = need;
  }
  if (d->artFormat != ArtFormat::None && cap > 0) {
    for (int i = 0; i < 2; ++i) {
      bool psram = false;
      d->artBuf[i] = allocArtBuffer(cap, config.usePsram, &psram);
      if (d->artBuf[i] == nullptr) break;
      if (i == 0) d->artPsram = psram;
      ++d->artBufCount;
    }
  }
  if (d->artBufCount == 0) {
    d->artFormat = ArtFormat::None;  // tell the phone not to send artwork at all
    cap = 0;
    if (config.artFormat != MusicLinkArtFormat::None) {
      Serial.printf("[MusicLink] could not allocate %lu bytes for artwork; artwork disabled\n",
                    static_cast<unsigned long>(config.maxArtBytes));
    }
  }
  d->artCapacity = cap;
  d->receiver.configureArt(d->artFormat, cap);

  // ---- v1.1 lyrics store (fixed pools, allocated once) ----
  if (config.maxLyricsBytes > 0 && !d->lyrics.init(config.maxLyricsBytes)) {
    Serial.printf("[MusicLink] could not allocate the %u-byte lyrics store; lyrics disabled\n",
                  static_cast<unsigned>(config.maxLyricsBytes));
  }

  // ---- v1.5 lyric feelings: one byte a line, allocated once ----
  if (config.colors && d->lyrics.ready()) d->moods = static_cast<uint8_t*>(calloc(kMaxLyricsLines, 1));

  // ---- v1.6 drawn lyrics: the slots' memory comes later (setLineArtMemory) ----
  d->lineArt.configure(config.lineArtBytes);

  // ---- v1.3 shows store ----
  if (config.shows) {
    d->showFlash = new (std::nothrow) EspShowFlash();
    if (d->showFlash != nullptr && d->showFlash->begin()) {
      d->shows = new (std::nothrow) ShowStore(*d->showFlash);
      d->showsFrame = new (std::nothrow) uint8_t[kMaxShowsFrameSize];
      if (d->shows == nullptr || d->showsFrame == nullptr || !d->shows->begin()) {
        delete d->shows;
        delete[] d->showsFrame;
        d->shows = nullptr;
        d->showsFrame = nullptr;
      }
    }
    if (d->shows == nullptr) Serial.println("[MusicLink] no usable \"spiffs\" partition: shows disabled");
  }

  // ---- BLE ----
  if (!NimBLEDevice::init(d->name)) return false;
  NimBLEDevice::setMTU(kPreferredAttMtu);

  d->server = NimBLEDevice::createServer();
  d->server->setCallbacks(d, /*deleteCallbacks=*/false);
  d->server->advertiseOnDisconnect(false);  // we restart it ourselves in onDisconnect

  NimBLEService* svc = d->server->createService(kServiceUuid);
  d->rxChr = svc->createCharacteristic(kRxCharUuid, NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_NR);
  d->txChr = svc->createCharacteristic(kTxCharUuid, NIMBLE_PROPERTY::NOTIFY);
  d->infoChr = svc->createCharacteristic(kInfoCharUuid, NIMBLE_PROPERTY::READ);
  d->rxChr->setCallbacks(d);
  d->txChr->setCallbacks(d);

  DeviceInfo& info = d->info;
  info.artFormat = d->artFormat;
  info.artWidth = config.artWidth;
  info.artHeight = config.artHeight;
  info.maxArtBytes = cap;
  info.features = static_cast<uint8_t>((config.hasDisplay ? kFeatureDisplay : 0) |
                                       (config.hasControls ? kFeatureControls : 0) |
                                       (config.displaySettings ? kFeatureDisplaySettings : 0) |
                                       (d->lyrics.ready() ? kFeatureLyrics : 0) |
                                       (config.updateMode ? kFeatureUpdateMode : 0) |
                                       (d->shows != nullptr ? kFeatureShows : 0) |
                                       (config.eyes ? kFeatureEyes : 0) |
                                       (config.colors ? kFeatureColors : 0));
  info.maxLyricsBytes = d->lyrics.ready() ? d->lyrics.maxBytes() : 0;
  info.jpegQuality = config.jpegQuality > 100 ? 100 : config.jpegQuality;
  info.firmwareName = d->fwName;
  info.buildId = config.buildId;  // encodeInfo copies it (cut to 63 bytes)
  info.features2 = static_cast<uint8_t>((config.powerOff ? kFeature2PowerOff : 0) |
                                        (config.lineArtBytes > 0 ? kFeature2DrawnLyrics : 0) |
                                        (config.pictures && d->shows != nullptr ? kFeature2Pictures : 0) |
                                        (config.twoModes ? kFeature2TwoModes : 0) |
                                        (config.coverMotion ? kFeature2CoverMotion : 0));
  info.lineArtBytes = config.lineArtBytes;
  info.screenWidth = config.screenWidth;
  info.screenHeight = config.screenHeight;
  uint8_t infoBuf[kMaxInfoSize];
  const size_t infoLen = encodeInfo(infoBuf, sizeof infoBuf, info);
  d->infoChr->setValue(infoBuf, infoLen);

  NimBLEAdvertising* adv = NimBLEDevice::getAdvertising();
  adv->enableScanResponse(true);
  NimBLEAdvertisementData advData;
  advData.setFlags(BLE_HS_ADV_F_DISC_GEN | BLE_HS_ADV_F_BREDR_UNSUP);
  advData.setCompleteServices(NimBLEUUID(kServiceUuid));
  NimBLEAdvertisementData scanData;
  scanData.setName(d->name, /*isComplete=*/true);
  adv->setAdvertisementData(advData);
  adv->setScanResponseData(scanData);
  d->started = true;
  d->startAdvertising();  // on failure loop() retries every second

  if (config.debug) {
    Serial.printf("[MusicLink] %s: advertising as \"%s\"%s\n", d->fwName, d->name,
                  d->advRetry.load() ? " (start FAILED, will retry)" : "");
    Serial.printf("[MusicLink] art: %s %ux%u, %u x %lu bytes in %s\n", toString(d->artFormat), config.artWidth,
                  config.artHeight, d->artBufCount, static_cast<unsigned long>(cap), d->artPsram ? "PSRAM" : "internal RAM");
    if (d->shows != nullptr) {
      Serial.printf("[MusicLink] shows: %u stored, %lu of %lu bytes free\n", static_cast<unsigned>(d->shows->count()),
                    static_cast<unsigned long>(d->shows->freeBytes()), static_cast<unsigned long>(d->shows->totalBytes()));
    }
  }
  return true;
}

void MusicLink::loop() {
  Impl* d = impl_;
  if (d == nullptr || !d->started || d->dispatching) return;  // not (fully) started / re-entered from a callback
  d->flushLogs();
  d->flushPendingTx();
  if (d->advRetry.load() && d->connHandle.load() == kNoConn &&
      millis() - d->lastAdvAttemptMs.load() >= kAdvRetryIntervalMs) {
    d->startAdvertising();
  }
  dispatchEvents();
}

void MusicLink::dispatchEvents() {
  Impl* d = impl_;
  d->dispatching = true;

  auto releaseArt = [d]() {
    {
      Lock l(d->stateMutex);
      d->loopOwnedIdx = -1;
    }
    d->art = MusicLinkArtwork();
  };
  auto resetSnapshot = [d, &releaseArt]() {
    d->hasTrack = false;
    d->track.clear();
    d->playback = MusicLinkPlayback();
    releaseArt();
  };
  auto doConnection = [&](bool up) {
    resetSnapshot();
    {
      Lock l(d->stateMutex);  // a (re)connect makes older clears irrelevant
      d->seenConnGen = d->rxConnGen;
      d->seenSessionGen = d->rxSessionGen;
      d->seenArtClearGen = d->rxArtClearGen;
    }
    d->connected = up;
    if (d->cfg.debug) Serial.printf("[MusicLink] %s\n", up ? "connected" : "disconnected");
    if (connectionCb_) connectionCb_(up);
  };
  // checkGen: a queued Track event only delivers the track of its own session, so [Track A,
  // SESSION_CLEAR, Track B] can't hand over B early and then lose it to the clear.
  auto doTrack = [&](bool checkGen, uint32_t gen) {
    MusicLinkTrack& t = d->scratchTrack;
    {
      Lock l(d->stateMutex);
      if (checkGen && gen != d->rxSessionGen) return false;  // B has its own event after the clear
      // nothing new since the last dispatch (e.g. [Track, Playback, Track] in the queue)
      if (!d->rxHasTrack || d->rxTrackVersion == d->seenTrackVersion) return false;
      d->seenTrackVersion = d->rxTrackVersion;
      t = d->rxTrack;
    }
    if (d->hasTrack && sameTrack(t, d->track)) return false;  // identical re-send (full sync)
    d->track = t;
    d->hasTrack = true;
    if (d->cfg.debug) {
      Serial.printf("[MusicLink] track #%08lx \"%s\" - \"%s\" (%s) %lu ms\n", static_cast<unsigned long>(d->track.id),
                    d->track.title, d->track.artist, d->track.album, static_cast<unsigned long>(d->track.durationMs));
    }
    if (trackCb_) trackCb_(d->track);
    return true;
  };
  auto doPlayback = [&]() {
    {
      Lock l(d->stateMutex);
      if (!d->rxHasPlayback || d->rxPlaybackVersion == d->seenPlaybackVersion) return false;
      d->seenPlaybackVersion = d->rxPlaybackVersion;
      d->playback = d->rxPlayback;
    }
    if (d->cfg.debug) {
      Serial.printf("[MusicLink] playback %s at %lu ms, rate %u, actions 0x%02x\n", toString(d->playback.state),
                    static_cast<unsigned long>(d->playback.positionMs), d->playback.rate, d->playback.actions);
    }
    if (playbackCb_) playbackCb_(d->playback);
    return true;
  };
  // checkId: an ArtReady event only takes the image it announced, so [ready A, ART_CLEAR, ready B]
  // can't take B under A's event and then have the clear release it.
  auto doArtReady = [&](bool checkId, uint32_t artId) {
    {
      Lock l(d->stateMutex);
      if (d->pendingIdx < 0) return false;  // superseded before we got here
      if (checkId && d->pendingMeta.artId != artId) return false;  // a newer image: its own event
      d->loopOwnedIdx = d->pendingIdx;
      d->pendingIdx = -1;
      const ArtBeginFrame& m = d->pendingMeta;
      d->art.data = d->artBuf[d->loopOwnedIdx];
      d->art.length = m.size;
      d->art.width = m.width;
      d->art.height = m.height;
      d->art.format = static_cast<MusicLinkArtFormat>(m.format);
      d->art.trackId = m.trackId;
      d->art.artId = m.artId;
      d->art.crc32 = m.crc32;
    }
    if (d->cfg.debug) {
      Serial.printf("[MusicLink] artwork #%lu: %ux%u %s, %u bytes, track #%08lx\n",
                    static_cast<unsigned long>(d->art.artId), d->art.width, d->art.height,
                    toString(static_cast<ArtFormat>(d->art.format)), static_cast<unsigned>(d->art.length),
                    static_cast<unsigned long>(d->art.trackId));
    }
    if (artworkCb_) artworkCb_(d->art);
    if (d->artBufCount < 2) releaseArt();  // single-buffer fallback: valid during the callback only
    return true;
  };
  auto doArtCleared = [&](uint32_t trackId) {
    {
      Lock l(d->stateMutex);
      d->seenArtClearGen = d->rxArtClearGen;
    }
    releaseArt();
    if (d->cfg.debug) Serial.printf("[MusicLink] artwork cleared (track #%08lx)\n", static_cast<unsigned long>(trackId));
    if (artworkClearedCb_) artworkClearedCb_(trackId);
  };
  auto doDisplaySet = [&]() {
    DisplaySettings ds;
    {
      Lock l(d->stateMutex);
      if (d->rxDisplayVersion == d->seenDisplayVersion) return;
      d->seenDisplayVersion = d->rxDisplayVersion;
      ds = d->rxDisplay;
    }
    if (d->cfg.debug) {
      Serial.printf("[MusicLink] SET_DISPLAY brightness %u, rotation %u, mode %u, flags 0x%02x\n", ds.brightness,
                    ds.rotation, ds.mode, ds.flags);
    }
    if (displayCb_) {
      displayCb_(ds);
    } else {
      reportDisplay(ds);
    }
  };
  auto doLyrics = [&]() {
    MusicLinkLyricsInfo li = lyricsInfo();
    if (li.version == d->seenLyricsVersion) return;
    d->seenLyricsVersion = li.version;
    if (d->cfg.debug) {
      Serial.printf("[MusicLink] lyrics state %u, %u/%u lines, track #%08lx\n", static_cast<unsigned>(li.state),
                    li.lineCount, li.announced, static_cast<unsigned long>(li.trackId));
    }
    if (li.state == MusicLinkLyricsInfo::State::None) {
      if (lyricsClearedCb_) lyricsClearedCb_();
    } else if (lyricsCb_) {
      lyricsCb_(li);
    }
  };
  auto doUpdateRequest = [&]() {
    char secret[kMaxUpdateSecret + 1];
    {
      Lock l(d->stateMutex);
      if (d->rxUpdateVersion == d->seenUpdateVersion) return;
      d->seenUpdateVersion = d->rxUpdateVersion;
      memcpy(secret, d->rxUpdateSecret, sizeof secret);
    }
    if (d->cfg.debug) Serial.println("[MusicLink] UPDATE_MODE (install from the phone)");
    if (updateCb_) {
      updateCb_(secret);
    } else {
      replyUpdate(MusicLinkUpdateStatus::NoUpdater);
    }
  };
  auto doShows = [&]() {
    if (d->cfg.debug) Serial.println("[MusicLink] shows changed");
    if (showsChangedCb_) showsChangedCb_();
  };
  auto doSessionCleared = [&]() {
    {
      Lock l(d->stateMutex);
      d->seenSessionGen = d->rxSessionGen;
    }
    resetSnapshot();
    if (d->cfg.debug) Serial.println("[MusicLink] session cleared (no player)");
    if (sessionClearedCb_) sessionClearedCb_();
  };

  for (int i = 0; i < kMaxEventsPerLoop; ++i) {
    Event e;
    if (!d->popEvent(e)) break;
    switch (e.type) {
      case EvType::Connected: doConnection(true); break;
      case EvType::Disconnected: doConnection(false); break;
      case EvType::Track: doTrack(true, e.arg); break;
      case EvType::Playback: doPlayback(); break;
      case EvType::ArtReady: doArtReady(true, e.arg); break;
      case EvType::ArtCleared: doArtCleared(e.arg); break;
      case EvType::SessionCleared: doSessionCleared(); break;
      case EvType::DisplaySet: doDisplaySet(); break;
      case EvType::Lyrics: doLyrics(); break;
      case EvType::UpdateRequest: doUpdateRequest(); break;
      case EvType::Shows: doShows(); break;
      case EvType::Resync: {
        // The queue overflowed: replay what was missed from the change counters, in a
        // sensible order (connection, session, art clear, then current state).
        if (d->cfg.debug) Serial.printf("[MusicLink] %s (event queue overflow)\n", evName(e.type));
        bool up;
        uint32_t connGen, sessionGen, artClearGen, artClearTrack;
        {
          Lock l(d->stateMutex);
          up = d->rxConnected;
          connGen = d->rxConnGen;
          sessionGen = d->rxSessionGen;
          artClearGen = d->rxArtClearGen;
          artClearTrack = d->rxArtClearTrack;
        }
        if (d->connected && (!up || connGen != d->seenConnGen)) doConnection(false);  // missed a disconnect
        if (up && !d->connected) doConnection(true);
        if (d->connected) {
          if (sessionGen != d->seenSessionGen) doSessionCleared();
          if (artClearGen != d->seenArtClearGen) doArtCleared(artClearTrack);
          doTrack(false, 0);
          doPlayback();
          doArtReady(false, 0);
          doDisplaySet();
        }
        doLyrics();
        if (d->connected) doUpdateRequest();
        if (d->shows != nullptr) doShows();
        break;
      }
    }
  }
  d->dispatching = false;
}

// ---- commands ----
bool MusicLink::sendCommand(MusicLinkCommand command, int32_t arg) {
  if (impl_ == nullptr) return false;
  uint8_t f[kCommandFrameSize];
  const size_t n = encodeCommand(f, sizeof f, command, arg);
  const bool ok = impl_->sendFromLoop(f, n);
  if (ok) ++impl_->commandsSent;
  if (impl_->cfg.debug) {
    Serial.printf("[MusicLink] command %s(%ld)%s\n", toString(command), static_cast<long>(arg), ok ? "" : " NOT sent");
  }
  return ok;
}

bool MusicLink::play() { return sendCommand(MusicLinkCommand::Play); }
bool MusicLink::pause() { return sendCommand(MusicLinkCommand::Pause); }
bool MusicLink::togglePlayPause() { return sendCommand(MusicLinkCommand::Toggle); }
bool MusicLink::next() { return sendCommand(MusicLinkCommand::Next); }
bool MusicLink::previous() { return sendCommand(MusicLinkCommand::Previous); }
bool MusicLink::seekTo(uint32_t positionMs) {
  return sendCommand(MusicLinkCommand::SeekTo, positionMs > 0x7FFFFFFFu ? 0x7FFFFFFF : static_cast<int32_t>(positionMs));
}

// ---- v1.2 installs from the phone ----
bool MusicLink::replyUpdate(MusicLinkUpdateStatus status, const char* ssid) {
  if (impl_ == nullptr) return false;
  uint8_t f[kMaxUpdateStatusFrameSize];
  const size_t n = encodeUpdateStatus(f, sizeof f, status, ssid);
  const bool ok = impl_->sendFromLoop(f, n);
  if (impl_->cfg.debug) {
    Serial.printf("[MusicLink] UPDATE_STATUS %s%s\n", toString(status), ok ? "" : " NOT sent");
  }
  return ok;
}

// ---- v1.1 display settings / lyrics ----
void MusicLink::reportDisplay(const MusicLinkDisplaySettings& inEffect) {
  if (impl_ == nullptr) return;
  Lock l(impl_->stateMutex);
  if (impl_->haveReported && impl_->reported == inEffect) return;
  impl_->reported = inEffect;
  impl_->haveReported = true;
  impl_->displayDirty = true;  // loop() sends it (once the phone said HELLO)
}

void MusicLink::reportMemory(const MusicLinkMemoryReport& m) {
  if (impl_ == nullptr) return;
  Lock l(impl_->stateMutex);
  if (impl_->haveMem && impl_->memReport == m) return;
  impl_->memReport = m;
  impl_->haveMem = true;
  impl_->memDirty = true;
}

MusicLinkLyricsInfo MusicLink::lyricsInfo() const {
  MusicLinkLyricsInfo li;
  if (impl_ == nullptr) return li;
  Lock l(impl_->stateMutex);
  const LyricsStore& st = impl_->lyrics;
  li.state = st.state();
  li.trackId = st.trackId();
  li.synced = st.synced();
  li.lineCount = st.lineCount();
  li.announced = st.announced();
  li.version = st.version();
  return li;
}

int MusicLink::lyricsLineAt(uint32_t positionMs) const {
  if (impl_ == nullptr) return -1;
  Lock l(impl_->stateMutex);
  return impl_->lyrics.lineAt(positionMs);
}

bool MusicLink::lyricsLine(int index, char* buf, size_t cap, uint32_t* startMs) const {
  if (impl_ == nullptr || buf == nullptr || cap == 0) return false;
  Lock l(impl_->stateMutex);
  const LyricsStore& st = impl_->lyrics;
  if (index < 0 || index >= static_cast<int>(st.lineCount())) {
    buf[0] = '\0';
    return false;
  }
  const char* t = st.text(static_cast<uint16_t>(index));
  const size_t n = utf8TruncatedLength(t, cap - 1);
  memcpy(buf, t, n);
  buf[n] = '\0';
  if (startMs != nullptr) *startMs = st.startMs(static_cast<uint16_t>(index));
  return true;
}

uint32_t MusicLink::lyricsMemoryBytes() const {
  return impl_ != nullptr ? static_cast<uint32_t>(impl_->lyrics.memoryBytes()) : 0;
}

// ---- v1.3 shows ----
bool MusicLink::showsReady() const { return impl_ != nullptr && impl_->shows != nullptr; }

bool MusicLink::screensaver(char* id, uint16_t& delaySec) const {
  if (id == nullptr) return false;
  id[0] = '\0';
  if (!showsReady()) return false;
  impl_->shows->screensaver(id, delaySec);
  return id[0] != '\0';
}

bool MusicLink::picture(char* id) const {
  if (id == nullptr) return false;
  id[0] = '\0';
  if (!showsReady() || !impl_->cfg.pictures) return false;
  impl_->shows->picture(id);
  return id[0] != '\0';
}

const uint8_t* MusicLink::showOpen(const char* id, uint32_t& size) {
  size = 0;
  return showsReady() ? impl_->shows->open(id, size) : nullptr;
}

void MusicLink::showClose() {
  if (showsReady()) impl_->shows->close();
}

bool MusicLink::showReceiving() const { return showsReady() && impl_->shows->installing(); }

// ---- v1.4 tempo ----
uint16_t MusicLink::tempoX100() const {
  if (impl_ == nullptr || !impl_->hasTrack) return 0;
  Lock l(impl_->stateMutex);
  return impl_->rxTempoTrack == impl_->track.id ? impl_->rxTempoBpm : 0;
}

// ---- v1.5 colours and lyric feelings ----
MusicLinkCoverColors MusicLink::coverColors() const {
  MusicLinkCoverColors c;
  if (impl_ == nullptr || !impl_->hasTrack) return c;
  Lock l(impl_->stateMutex);
  const CoverColorsFrame& f = impl_->rxColors;
  c.trackId = f.trackId;
  c.version = impl_->rxColorsVersion;
  c.valid = impl_->rxColorsVersion != 0 && f.trackId == impl_->track.id && f.hasColors();
  for (int i = 0; i < 3; ++i) {
    c.main[i] = f.main[i];
    c.second[i] = f.second[i];
  }
  return c;
}

// ---- v1.10 living covers ----
size_t MusicLink::coverMotion(uint8_t* out, size_t cap) const {
  if (impl_ == nullptr || out == nullptr) return 0;
  Lock l(impl_->stateMutex);
  if (impl_->motionLen == 0 || impl_->motionLen > cap) return 0;
  memcpy(out, impl_->motion, impl_->motionLen);
  return impl_->motionLen;
}

uint32_t MusicLink::coverMotionVersion() const {
  if (impl_ == nullptr) return 0;
  Lock l(impl_->stateMutex);
  return impl_->motionVersion;
}

uint8_t MusicLink::lyricMood(int index) const {
  if (impl_ == nullptr || impl_->moods == nullptr || index < 0 || index >= static_cast<int>(kMaxLyricsLines)) return 0;
  Lock l(impl_->stateMutex);
  if (impl_->moodsTrack != impl_->lyrics.trackId()) return 0;
  return impl_->moods[index];
}

bool MusicLink::takePowerOffRequest() {
  if (impl_ == nullptr) return false;
  Lock l(impl_->stateMutex);
  const bool asked = impl_->powerOffRequested;
  impl_->powerOffRequested = false;
  return asked;
}

void MusicLink::dropLineArt() {
  if (impl_ == nullptr) return;
  Impl* d = impl_;
  Lock l(d->stateMutex);
  d->cfg.lineArtBytes = 0;
  d->lineArt.setMemory(nullptr, 0);
  d->lineArt.configure(0);
  if (d->infoChr == nullptr || d->info.lineArtBytes == 0) return;
  d->info.features2 = static_cast<uint8_t>(d->info.features2 & ~kFeature2DrawnLyrics);
  d->info.lineArtBytes = 0;
  uint8_t infoBuf[kMaxInfoSize];
  const size_t infoLen = encodeInfo(infoBuf, sizeof infoBuf, d->info);
  d->infoChr->setValue(infoBuf, infoLen);
}

void MusicLink::setLineArtMemory(uint8_t* p, size_t n) {
  if (impl_ == nullptr) return;
  Lock l(impl_->stateMutex);
  impl_->lineArt.setMemory(p, n);
}

bool MusicLink::lineArt(uint32_t trackId, uint16_t index, uint32_t textCrc, uint16_t width, uint16_t height,
                        MusicLinkLineArt& out, const uint8_t*& pixels) const {
  if (impl_ == nullptr) return false;
  Lock l(impl_->stateMutex);
  const LineArtStore::Slot* s = impl_->lineArt.find(trackId, index, textCrc, width, height, &pixels);
  if (s == nullptr) return false;
  out = s->head;
  return true;
}

uint32_t MusicLink::lineArtVersion() const {
  if (impl_ == nullptr) return 0;
  Lock l(impl_->stateMutex);
  return impl_->lineArt.version();
}

bool MusicLink::requestSync() {
  if (impl_ == nullptr) return false;
  const bool ok = impl_->sendSyncRequest(impl_->connGen.load()) == SendResult::Sent;
  if (impl_->cfg.debug) Serial.printf("[MusicLink] SYNC_REQUEST %s\n", ok ? "sent" : "NOT sent");
  return ok;
}

void MusicLink::disconnect() {
  if (impl_ == nullptr || impl_->server == nullptr) return;
  const uint16_t h = impl_->connHandle.load();
  if (h != kNoConn) impl_->server->disconnect(h);
}

// ---- state ----
namespace {
const MusicLinkTrack& emptyTrack() {
  static const MusicLinkTrack t;
  return t;
}
const MusicLinkPlayback& emptyPlayback() {
  static const MusicLinkPlayback p;
  return p;
}
const MusicLinkArtwork& emptyArtwork() {
  static const MusicLinkArtwork a;
  return a;
}
}  // namespace

bool MusicLink::isConnected() const { return impl_ != nullptr && impl_->connected; }
bool MusicLink::hasTrack() const { return impl_ != nullptr && impl_->hasTrack; }
const MusicLinkTrack& MusicLink::track() const { return impl_ ? impl_->track : emptyTrack(); }
const MusicLinkPlayback& MusicLink::playback() const { return impl_ ? impl_->playback : emptyPlayback(); }
const MusicLinkArtwork& MusicLink::artwork() const { return impl_ ? impl_->art : emptyArtwork(); }
uint32_t MusicLink::durationMs() const { return hasTrack() ? impl_->track.durationMs : 0; }
bool MusicLink::isPlaying() const { return impl_ != nullptr && impl_->playback.isPlaying(); }
MusicLinkPlayState MusicLink::playState() const { return impl_ ? impl_->playback.state : MusicLinkPlayState::Stopped; }

uint32_t MusicLink::positionMs() const {
  if (impl_ == nullptr) return 0;
  const MusicLinkPlayback& p = impl_->playback;
  return extrapolatePositionMs(p, p.receivedAtMs, millis(), durationMs());
}

float MusicLink::progress() const {
  const uint32_t d = durationMs();
  if (d == 0) return 0.0f;
  return static_cast<float>(positionMs()) / static_cast<float>(d);
}

const char* MusicLink::deviceName() const { return impl_ ? impl_->name : ""; }
uint16_t MusicLink::mtu() const { return impl_ ? impl_->attMtu.load() : kMinAttMtu; }
uint32_t MusicLink::artBufferSize() const { return impl_ ? impl_->artCapacity : 0; }
uint8_t MusicLink::artBufferCount() const { return impl_ ? impl_->artBufCount : 0; }
bool MusicLink::artInPsram() const { return impl_ != nullptr && impl_->artPsram; }

MusicLinkStats MusicLink::stats() const {
  MusicLinkStats s;
  if (impl_ == nullptr) return s;
  {
    Lock l(impl_->stateMutex);
    s = impl_->rxStats;
    s.eventOverflows = impl_->eventOverflows;
  }
  s.syncRequestsSent = impl_->syncRequestsSent.load();
  s.commandsSent = impl_->commandsSent.load();
  s.notifyFailures = impl_->notifyFailures.load();
  return s;
}
