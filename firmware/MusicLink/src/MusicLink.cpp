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
// * TX: every device->phone frame fits in one packet even at MTU 23; `txMutex`
//   serialises "assign SEQ + notify" so packets from both tasks leave in SEQ order.
// * Artwork: two buffers. The BLE task receives into whichever buffer the loop does not
//   currently own; a completed image becomes `pendingIdx` and is handed to the loop
//   (`loopOwnedIdx`) without copying. A new transfer can therefore arrive while the
//   sketch is still drawing the previous image.
#include "MusicLink.h"

#include <NimBLEDevice.h>
#include <esp_heap_caps.h>
#include <esp_mac.h>
#include <freertos/FreeRTOS.h>
#include <freertos/semphr.h>
#include <stdarg.h>
#include <string.h>

#include <atomic>

using namespace musiclink;

namespace {

constexpr size_t kEventCapacity = 32;
constexpr size_t kLogLines = 16;
constexpr uint32_t kSyncMinIntervalMs = 1000;
constexpr size_t kMaxNameBytes = 29;  // 31-byte scan response - 2 bytes AD header
constexpr uint16_t kNoConn = BLE_HS_CONN_HANDLE_NONE;
constexpr int kMaxEventsPerLoop = 16;

enum class EvType : uint8_t { Connected, Disconnected, Track, Playback, ArtReady, ArtCleared, SessionCleared, Resync };

struct Event {
  EvType type;
  uint32_t arg;
};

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
  explicit Lock(SemaphoreHandle_t m) : m_(m) { xSemaphoreTake(m_, portMAX_DELAY); }
  ~Lock() { xSemaphoreGive(m_); }
  Lock(const Lock&) = delete;
  Lock& operator=(const Lock&) = delete;

 private:
  SemaphoreHandle_t m_;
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
  char fwName[48] = {};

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
  Packetizer txPacketizer;

  // ---- lock-free, written by the BLE task ----
  std::atomic<uint16_t> connHandle{kNoConn};
  std::atomic<uint16_t> attMtu{kMinAttMtu};
  std::atomic<bool> subscribed{false};
  std::atomic<bool> syncWanted{false};
  std::atomic<uint32_t> notifyFailures{0};
  std::atomic<uint32_t> commandsSent{0};
  std::atomic<uint32_t> syncRequestsSent{0};

  // ---- guarded by stateMutex ----
  Event ring[kEventCapacity];
  size_t ringHead = 0;
  size_t ringCount = 0;
  uint32_t eventOverflows = 0;
  bool rxConnected = false;
  bool rxHasTrack = false;
  bool rxHasPlayback = false;
  MusicLinkTrack rxTrack;
  MusicLinkPlayback rxPlayback;
  int8_t pendingIdx = -1;    // completed image waiting for loop()
  int8_t loopOwnedIdx = -1;  // image handed to the sketch
  ArtBeginFrame pendingMeta;
  MusicLinkStats rxStats;
  LogEntry logRing[kLogLines];
  size_t logHead = 0;
  size_t logCount = 0;
  uint32_t logDropped = 0;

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
  uint32_t lastSyncMs = 0;
  bool syncEverSent = false;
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
  }

  // Sends one device->phone frame. `fromLoop` allows short retries when the stack is
  // out of buffers; the BLE task must never wait for buffers it would free itself.
  bool sendFrame(const uint8_t* f, size_t n, bool fromLoop) {
    for (int attempt = 0;; ++attempt) {
      const uint16_t h = connHandle.load();
      if (h == kNoConn || !subscribed.load() || txChr == nullptr) return false;
      bool ok;
      {
        Lock l(txMutex);
        ok = txPacketizer.send(f, n, attMtu.load(),
                               [&](const uint8_t* p, size_t len) { return txChr->notify(p, len, h); });
      }
      if (ok) return true;
      if (!fromLoop || attempt >= 3) {
        ++notifyFailures;
        return false;
      }
      vTaskDelay(pdMS_TO_TICKS(5));
    }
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
    {
      Lock l(txMutex);
      txPacketizer.reset();
    }
    subscribed = false;
    syncWanted = false;
    attMtu = ci.getMTU();
    connHandle = h;
    {
      Lock l(stateMutex);
      resetRxModelLocked();
      rxConnected = true;
      pushEventLocked(EvType::Connected);
    }
    s->setDataLen(h, 251);  // LE Data Length Extension: faster artwork (best effort)
    hostLog("%sphone connected (handle %lu, MTU %lu)", "", h, ci.getMTU());
  }

  void onDisconnect(NimBLEServer*, NimBLEConnInfo& ci, int reason) override {
    if (ci.getConnHandle() != connHandle.load()) return;
    connHandle = kNoConn;
    subscribed = false;
    syncWanted = false;
    receiver.reset();  // drops any transfer silently (we can't reply anyway)
    receivingIdx = -1;
    {
      Lock l(stateMutex);
      resetRxModelLocked();
      rxConnected = false;
      pushEventLocked(EvType::Disconnected);
    }
    hostLog("%sdisconnected (reason 0x%lx), advertising again", "", static_cast<uint32_t>(reason));
    NimBLEDevice::startAdvertising();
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
    if (c != txChr || ci.getConnHandle() != connHandle.load()) return;
    subscribed = (subValue & 0x0001) != 0;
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
  }

  void onTrack(const TrackInfo& t) override {
    Lock l(stateMutex);
    rxTrack = t;
    rxHasTrack = true;
    pushEventLocked(EvType::Track);
  }

  void onPlayback(const PlaybackInfo& p) override {
    Lock l(stateMutex);
    static_cast<PlaybackInfo&>(rxPlayback) = p;
    rxPlayback.receivedAtMs = millis();
    rxHasPlayback = true;
    pushEventLocked(EvType::Playback);
  }

  void onArtCleared(uint32_t trackId) override {
    Lock l(stateMutex);
    pendingIdx = -1;
    pushEventLocked(EvType::ArtCleared, trackId);
  }

  void onSessionCleared() override {
    Lock l(stateMutex);
    resetRxModelLocked();
    pushEventLocked(EvType::SessionCleared);
  }

  void onSequenceGap() override {
    syncWanted = true;
    hostLog("%sRX sequence gap -> will send SYNC_REQUEST");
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

  void onArtStatus(uint32_t artId, ArtStatus st) override {
    uint8_t f[kArtStatusFrameSize];
    const size_t n = encodeArtStatus(f, sizeof f, artId, st);
    const bool ok = sendFrame(f, n, /*fromLoop=*/false);
    hostLog("ART_STATUS %s for art #%lu (sent: %lu)", toString(st), artId, ok ? 1u : 0u);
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
  if (impl_ != nullptr) return true;
  if (g_instance != nullptr) return false;  // one instance per device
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
  if (config.firmwareName != nullptr) {
    snprintf(d->fwName, sizeof d->fwName, "%s", config.firmwareName);
  } else {
    snprintf(d->fwName, sizeof d->fwName, "MusicLink ESP32 %s", MUSICLINK_VERSION);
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

  DeviceInfo info;
  info.artFormat = d->artFormat;
  info.artWidth = config.artWidth;
  info.artHeight = config.artHeight;
  info.maxArtBytes = cap;
  info.features = static_cast<uint8_t>((config.hasDisplay ? kFeatureDisplay : 0) |
                                       (config.hasControls ? kFeatureControls : 0));
  info.jpegQuality = config.jpegQuality > 100 ? 100 : config.jpegQuality;
  info.firmwareName = d->fwName;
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
  const bool advOk = NimBLEDevice::startAdvertising();

  if (config.debug) {
    Serial.printf("[MusicLink] %s v%s: advertising as \"%s\"%s\n", d->fwName, MUSICLINK_VERSION, d->name,
                  advOk ? "" : " (advertising FAILED)");
    Serial.printf("[MusicLink] art: %s %ux%u, %u x %lu bytes in %s\n", toString(d->artFormat), config.artWidth,
                  config.artHeight, d->artBufCount, static_cast<unsigned long>(cap), d->artPsram ? "PSRAM" : "internal RAM");
  }
  return advOk;
}

void MusicLink::loop() {
  Impl* d = impl_;
  if (d == nullptr || d->dispatching) return;  // not started / re-entered from a callback
  d->flushLogs();

  if (d->syncWanted.load() && d->connHandle.load() != kNoConn && d->subscribed.load()) {
    const uint32_t now = millis();
    if (!d->syncEverSent || now - d->lastSyncMs >= kSyncMinIntervalMs) {
      if (requestSync()) {
        d->syncWanted = false;
        d->lastSyncMs = now;
        d->syncEverSent = true;
      }
    }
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
    d->connected = up;
    if (d->cfg.debug) Serial.printf("[MusicLink] %s\n", up ? "connected" : "disconnected");
    if (connectionCb_) connectionCb_(up);
  };
  auto doTrack = [&]() {
    {
      Lock l(d->stateMutex);
      if (!d->rxHasTrack) return false;
      d->track = d->rxTrack;
    }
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
      if (!d->rxHasPlayback) return false;
      d->playback = d->rxPlayback;
    }
    if (d->cfg.debug) {
      Serial.printf("[MusicLink] playback %s at %lu ms, rate %u, actions 0x%02x\n", toString(d->playback.state),
                    static_cast<unsigned long>(d->playback.positionMs), d->playback.rate, d->playback.actions);
    }
    if (playbackCb_) playbackCb_(d->playback);
    return true;
  };
  auto doArtReady = [&]() {
    {
      Lock l(d->stateMutex);
      if (d->pendingIdx < 0) return false;  // superseded before we got here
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
    releaseArt();
    if (d->cfg.debug) Serial.printf("[MusicLink] artwork cleared (track #%08lx)\n", static_cast<unsigned long>(trackId));
    if (artworkClearedCb_) artworkClearedCb_(trackId);
  };
  auto doSessionCleared = [&]() {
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
      case EvType::Track: doTrack(); break;
      case EvType::Playback: doPlayback(); break;
      case EvType::ArtReady: doArtReady(); break;
      case EvType::ArtCleared: doArtCleared(e.arg); break;
      case EvType::SessionCleared: doSessionCleared(); break;
      case EvType::Resync: {
        if (d->cfg.debug) Serial.printf("[MusicLink] %s (event queue overflow)\n", evName(e.type));
        bool up;
        {
          Lock l(d->stateMutex);
          up = d->rxConnected;
        }
        if (up != d->connected) doConnection(up);
        if (d->connected) {
          if (!doTrack() && d->hasTrack) doSessionCleared();
          doPlayback();
          doArtReady();
        }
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
  const bool ok = impl_->sendFrame(f, n, /*fromLoop=*/true);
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

bool MusicLink::requestSync() {
  if (impl_ == nullptr) return false;
  uint8_t f[kSyncRequestFrameSize];
  const size_t n = encodeSyncRequest(f, sizeof f);
  const bool ok = impl_->sendFrame(f, n, /*fromLoop=*/true);
  if (ok) ++impl_->syncRequestsSent;
  if (impl_->cfg.debug && ok) Serial.println("[MusicLink] SYNC_REQUEST sent");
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
