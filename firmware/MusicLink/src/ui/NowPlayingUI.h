// NowPlayingUI.h — the minimalist Apple-Music-style "now playing" screen, shared by the
// NowPlayingTFT (TFT_eSPI) and NowPlayingC3 (LovyanGFX) examples:
//
//   NowPlayingUI<TFT_eSPI, TFT_eSprite> ui(tft);        // or <LGFX, LGFX_Sprite>
//
// Include JPEGDEC (this header) BEFORE TFT_eSPI.h: TFT_eSPI includes <FS.h> with
// FS_NO_GLOBALS, which hides the `File` type JPEGDEC.h expects. The display library itself is
// only needed where the template is used, so this header doesn't include one.
//
//   * big rounded cover with a soft shadow, song title and artist under it, nothing else
//     (an optional 2 px progress hairline); landscape puts the text to the right;
//   * pause: the cover shrinks to 80% around its centre, play: it springs back (time-based
//     animation, one frame per update(), so buttons and BLE stay responsive);
//   * background = a dark tint of the cover's dominant colour fading to black;
//   * every cover / background pixel goes through a tone curve (contrast, black level, gamma,
//     saturation) at 8 bits per channel and is ordered-dithered (4x4 Bayer) down to RGB565.
//
// Memory (classic ESP32, no PSRAM): a paused-size RGB565 copy of the cover (P x P x 2,
// ~62 KB for P = 176) is made once per cover while the JPEG is decoded. In-between animation
// frames are bilinear-scaled from it; the final "playing" frame is decoded again from the JPEG
// at full size (pixel-sharp), the final "paused" frame is the copy itself. Without the copy
// (not enough RAM) every frame is decoded from the JPEG instead (slower, same look).
#pragma once

#include <JPEGDEC.h>
#include <MusicLink.h>
#include <math.h>
#include <stdlib.h>
#include <string.h>

#include <new>
#include <type_traits>
#include <utility>

#include "CoverMotion.h"
#include "FontOps.h"
#include "InterFonts.h"

// At namespace scope so the file also builds as C++11 (arduino-esp32 2.0.x), where odr-used
// static constexpr class members need a separate definition.
namespace nptui {
// Sprites that can draw into memory we hand them (LovyanGFX's setBuffer; TFT_eSPI has none).
template <class S, class = void>
struct HasSetBuffer : std::false_type {};
template <class S>
struct HasSetBuffer<S, decltype(std::declval<S&>().setBuffer(static_cast<void*>(nullptr), 1, 1), void())>
    : std::true_type {};

struct RGB {
  float r, g, b;
};
// Software colour tuning (config.h: CONTRAST, BLACK_LEVEL, GAMMA, SATURATION).
struct Tone {
  float contrast;    // 1 = unchanged, >1 = S-curve: deeper shadows, brighter highlights
  float black;       // 0..0.3: input brightness at or below this becomes pure black
  float gamma;       // 1 = unchanged, >1 = darker midtones
  float saturation;  // 1 = unchanged, 0 = grey, >1 = more colourful
};
static const RGB kNeutral = {72, 72, 82};  // no artwork: cool dark grey
static const RGB kWhite = {255, 255, 255};
static const uint8_t kBayer[4][4] = {{0, 8, 2, 10}, {12, 4, 14, 6}, {3, 11, 1, 9}, {15, 7, 13, 5}};

// Where the UI reads lyrics from (v1.1). NowPlayingApp adapts MusicLink to it; the host preview
// uses a LyricsStore directly. All calls come from the loop task.
struct LyricsSource {
  virtual ~LyricsSource() {}
  virtual MusicLinkLyricsInfo info() const = 0;
  // Line to highlight (synced lyrics): last line with startMs <= positionMs, -1 before the first.
  virtual int lineAt(uint32_t positionMs) const = 0;
  // Copies line `index` ("" = instrumental gap); false if out of range.
  virtual bool line(int index, char* buf, size_t cap) const = 0;
  // Start of line `index` in ms (0xFFFFFFFF for unsynced lyrics).
  virtual uint32_t startMs(int index) const = 0;
  // v1.6 drawn lyrics (optional). Memory the UI lends while the full-screen lyrics show, for the
  // phone's pictures of the lines; nullptr takes it back (the pictures are dropped).
  virtual void lendArtMemory(uint8_t* p, size_t n) {
    (void)p;
    (void)n;
  }
  // The phone's picture of line `index` (whose text has CRC-32 textCrc) drawn for a width x height
  // screen, if it has fully arrived. pixels: the words' pictures one after the other.
  virtual bool lineArt(uint32_t trackId, int index, uint32_t textCrc, int width, int height, MusicLinkLineArt& out,
                       const uint8_t*& pixels) const {
    (void)trackId, (void)index, (void)textCrc, (void)width, (void)height, (void)out, (void)pixels;
    return false;
  }
  // Changes whenever a picture arrives or the pictures are dropped.
  virtual uint32_t lineArtVersion() const { return 0; }
};
}  // namespace nptui

template <class Gfx, class Sprite>
class NowPlayingUI {
 public:
  using GfxType = Gfx;
  explicit NowPlayingUI(Gfx& tft) : tft_(tft), titleSpr_(&tft), bodySpr_(&tft), lyBand_(&tft) {
    const nptui::Tone t = {1.0f, 0.0f, 1.0f, 1.0f};
    tone_ = t;
  }

  // Call after tft.init() / setRotation() and BEFORE MusicLink::begin() (the cover buffers
  // want the big contiguous blocks that BLE would otherwise fragment). Returns the artwork edge
  // length (pixels) to request from the phone.
  uint16_t begin(bool showProgress = false) {
    W_ = tft_.width() < kMaxW ? tft_.width() : kMaxW;
    H_ = tft_.height() < kMaxH ? tft_.height() : kMaxH;
    showProgress_ = showProgress;
    tft_.setSwapBytes(true);  // our pixel buffers are native-endian RGB565
    if (!fontsLoaded_) {
      // With LgfxFonts.h every font's glyph table (~1-4.5 KB, bitmaps stay in flash) is built
      // here, once, while the big blocks are still free, and shared by all sprites: switching
      // fonts later allocates nothing (FontOps.h). Without it each sprite loads its own.
      prepareFonts();
      titleSpr_.setColorDepth(16);
      bodySpr_.setColorDepth(16);
      useFont(titleSpr_, InterSemiBold20);
      useFont(bodySpr_, InterRegular16);
      fontsLoaded_ = true;
    }
    // The cover size the phone sends is the portrait one (the biggest): a landscape layout
    // scales it down, so rotating at run time never needs a new image from the phone.
    {
      const int mn = W_ < H_ ? W_ : H_, mx = W_ < H_ ? H_ : W_;
      int s = portraitCover(mn, mx, false);
      if (s > kMaxCover * 100 / 103) s = kMaxCover * 100 / 103;
      artSize_ = s;
      copyCap_ = static_cast<int>(s * kPausedScale + 0.5f);
    }
    computeLayout();
    allocArena();
    applySprites();
    if (jpeg_ == nullptr && jpegMem_ == nullptr) {  // (raw memory + placement new: it can be lent)
      jpegMem_ = malloc(sizeof(JPEGDEC));
      if (jpegMem_ != nullptr) jpeg_ = new (jpegMem_) JPEGDEC();
    }
    if (band_ == nullptr) band_ = static_cast<uint8_t*>(malloc(bandBytes()));
    if (copy_ == nullptr) copy_ = static_cast<uint16_t*>(malloc(copyBytes()));
    buildLut();
    setTheme(nptui::kNeutral, false);
    shownScale_ = kPausedScale;
    lyArtLend();
    return static_cast<uint16_t>(artSize_);
  }

  // v1.1 display settings: orientation 0-3, mode (0 now playing, 1 full-screen lyrics),
  // flags (bit0 lyrics beside the cover in landscape, bit1 progress line). Rotates the panel,
  // lays everything out again and redraws (the cover is re-decoded at its new size).
  void setView(uint8_t rotation, uint8_t mode, uint8_t flags) {
    rotation &= 3;
    mode = mode > 1 ? 1 : mode;
    flags &= 3;
    if (viewSet_ && rotation == rotation_ && mode == mode_ && flags == flags_) return;
    motionOff();
    viewSet_ = true;
    rotation_ = rotation;
    mode_ = mode;
    flags_ = flags;
    showProgress_ = (flags_ & 2) != 0;
    tft_.setRotation(rotation_);
    W_ = tft_.width() < kMaxW ? tft_.width() : kMaxW;
    H_ = tft_.height() < kMaxH ? tft_.height() : kMaxH;
    anim_.active = false;
    shown_ = Frame();
    copyValid_ = false;  // the paused size / dither position changed
    computeLayout();
    lyColBuild();  // (the lyrics gradient spans the new height)
    applySprites();
    lyArtLend();  // (full-screen lyrics: the paused-cover copy holds the phone's line pictures)
    setTheme(themeBase_, themeFromArt_);  // per-row colours for the new height
    lyInvalidate();
    redraw();
  }
  uint8_t rotation() const { return rotation_; }
  // The size the UI draws at (the panel, capped), now and at rotation 0 (v1.6 INFO screen size).
  int width() const { return W_; }
  int height() const { return H_; }
  int width0() const { return (rotation_ & 1) ? H_ : W_; }
  int height0() const { return (rotation_ & 1) ? W_ : H_; }
  uint8_t mode() const { return mode_; }
  uint8_t flags() const { return flags_; }

  // v1.1 lyrics: where to read them, and "they changed" (from MusicLink's lyrics callbacks).
  // Lends the line-picture memory again (call once whoever gets it can take it, e.g. after
  // Bluetooth has started: a lend before that is lost).
  void relendLineArt() {
    lyArtReclaim();
    lyArtLend();
  }
  void setLyricsSource(nptui::LyricsSource* src) {
    lyArtReclaim();
    lySrc_ = src;
    lyInvalidate();
    lyArtLend();
  }
  void lyricsChanged() {
    lyInvalidate();
    if (!canDraw() || screen_ != Screen::NowPlaying) return;
    if (lyricsFull()) {
      if (!lyMessage_ && hasTrack_ && lyReload()) {
        kRelayout_ = true;  // more lines for what's on screen: no full repaint
      } else {
        drawAll();
      }
    } else if (lyricsBeside() && hasTrack_) {
      lyReload();
      lyRenderBox(true);
    }
  }

  bool spritesOk() const { return spritesOk_; }
  // The full-screen lyrics have no strip to draw with (not even 8 rows: only without the arena,
  // when the heap is in pieces). The app then frees the cover copy and calls retryLyricsStrip().
  bool lyricsStarved() const { return lyricsFull() && L_.lyrics.w > 0 && lyBandW_ == 0 && !lent_; }
  bool retryLyricsStrip() {
    if (lyBandW_ > 0 || L_.lyrics.w <= 0) return lyBandW_ > 0;
    applySprites();
    if (lyBandW_ == 0) return false;
    lyInvalidate();
    redraw();
    return true;
  }
  // Memory numbers for the [mem] log and the phone (v1.8 MEMORY): the sprites' shared block (0
  // without one) and the shared font tables.
  uint32_t arenaBytes() const { return arenaCap_; }
  uint32_t fontBytes() const { return nptui::FontOps<Sprite>::bytes(); }
  bool lyricsStripOk() const { return !lyricsFull() || lyBandW_ > 0; }
  bool decoderOk() const { return jpeg_ != nullptr && band_ != nullptr; }
  // (in full-screen lyrics the copy is lent out for the phone's line pictures: still ours)
  // (and while the cover moves, v1.10, the copy holds the moving parts: still ours)
  bool coverCopyOk() const {
    return copy_ != nullptr || copyArt_ != nullptr || (motionMem_ != nullptr && motionOwn_ == nullptr);
  }
  // Bytes this UI holds on the heap besides the text sprites (for the [mem] log).
  uint32_t coverCopyBytes() const { return coverCopyOk() ? copyBytes() : 0; }
  // The paused copy's full size, even after releaseCoverCopy(): sizes a motion block of its own.
  uint32_t pausedCopyBytes() const { return copyBytes(); }
  // v1.6: bytes for each of the phone's three line pictures (INFO lineArtBytes): a third of the
  // paused-cover copy, which holds them while the full-screen lyrics show. 0 = no copy.
  uint16_t lineArtSlotBytes() const {
    if (!coverCopyOk()) return 0;
    const uint32_t b = copyBytes() / musiclink::kLineArtSlots;
    return static_cast<uint16_t>(b > 0xFFFFu ? 0xFFFFu : b);
  }
  uint32_t decoderBytes() const {
    return (jpeg_ ? static_cast<uint32_t>(sizeof(JPEGDEC)) : 0) + (band_ ? bandBytes() : 0);
  }
  // Gives the paused-size copy back to the heap (animation then decodes every frame).
  void releaseCoverCopy() {
    motionOff();
    lyArtReclaim();
    free(copy_);
    copy_ = nullptr;
    copyValid_ = false;
  }
  // v1.4: the cover memory a full-screen mode (the eyes) can borrow while a show has the screen
  // (beginShow .. endShow): the JPEG decoder (~18 KB), its decode band and the paused-size copy.
  // Nothing here touches them in between: with the decoder away no cover is decoded, and a new
  // cover's theme colour is worked out on returnMemory(). Then the eyes need no RAM of their own.
  struct LentMemory {
    void* p[3] = {nullptr, nullptr, nullptr};
    size_t n[3] = {0, 0, 0};
    size_t total() const { return n[0] + n[1] + n[2]; }
  };
  LentMemory lendMemory() {
    LentMemory l;
    if (lent_ || !showMode_) return l;
    motionOff();
    lyArtReclaim();
    lent_ = true;
    int k = 0;
    if (jpeg_ != nullptr) {
      jpeg_->~JPEGDEC();
      jpeg_ = nullptr;
      l.p[k] = jpegMem_;
      l.n[k++] = sizeof(JPEGDEC);
    }
    if (band_ != nullptr) {
      bandLent_ = band_;
      band_ = nullptr;
      l.p[k] = bandLent_;
      l.n[k++] = bandBytes();
    }
    if (copy_ != nullptr) {
      copyLent_ = copy_;
      copy_ = nullptr;
      copyValid_ = false;
      l.p[k] = copyLent_;
      l.n[k++] = copyBytes();
    }
    return l;
  }
  // Takes it back (call before endShow(), once the borrower is done with it).
  void returnMemory() {
    if (!lent_) return;
    lent_ = false;
    if (jpegMem_ != nullptr) jpeg_ = new (jpegMem_) JPEGDEC();
    band_ = bandLent_;
    bandLent_ = nullptr;
    copy_ = copyLent_;
    copyLent_ = nullptr;
    copyValid_ = false;
    if (artValid_) setTheme(dominantColor(), true);  // (a cover that came while it was lent)
    lyArtLend();
  }
  bool memoryLent() const { return lent_; }

  // v1.5 §13: the cover's colours (picked on the phone) for the full-screen lyrics: a dark
  // gradient of them behind, the words tinted with them. off: grey on black, as before.
  void setLyricColors(bool on, const uint8_t main[3], const uint8_t second[3]) {
    if (on == lyColOn_ && (!on || (memcmp(main, lyColMain_, 3) == 0 && memcmp(second, lyColSecond_, 3) == 0))) return;
    lyColOn_ = on;
    if (on) {
      memcpy(lyColMain_, main, 3);
      memcpy(lyColSecond_, second, 3);
    }
    lyColBuild();
    if (lyricsFull() && canDraw()) drawAll();  // (repaints the background and the poster)
  }
  Gfx& gfx() { return tft_; }
  uint16_t pausedSize() const { return static_cast<uint16_t>(L_.P); }

  void setDeviceName(const char* name) { snprintf(deviceName_, sizeof deviceName_, "%s", name); }

  // ---- state changes (call from MusicLink callbacks) ----
  void showWaiting() {
    motionOff();
    screen_ = Screen::Waiting;
    forgetArt();  // the library reclaims the art buffer on disconnect
    copyValid_ = false;
    cover_ = Cover::AppIcon;
    hasTrack_ = false;
    trackId_ = 0;
    playing_ = false;
    artStaleSince_ = 0;
    setTheme(nptui::kNeutral, false);
    animStep_ = 0;
    setWaitingTitle(0);
    setLineText(1, deviceName_);
    drawAll();
  }

  void showConnected() {
    screen_ = Screen::NowPlaying;
    resetTrack("Connected", "Play music on your phone");
    drawAll();
  }

  void showIdle() {
    if (screen_ == Screen::Waiting) return;
    resetTrack("Not Playing", "Open Apple Music");
    drawAll();
  }

  void setTrack(const MusicLinkTrack& t) {
    const bool newTrack = t.id != trackId_ || !hasTrack_;
    if (newTrack) motionOff();
    hasTrack_ = true;
    trackId_ = t.id;
    durationMs_ = t.durationMs;
    setLineText(0, t.title[0] ? t.title : "Unknown title");
    setLineText(1, t.artist);
    if (screen_ != Screen::NowPlaying) return;
    // keep the old cover briefly: the new one usually follows within a second (armed even under
    // full-screen lyrics, so going back doesn't show the old cover with the new title)
    if (newTrack && cover_ == Cover::Art && coverTrackId_ != trackId_) artStaleSince_ = millis();
    if (lyricsFull()) {
      if (newTrack || lyMessage_) drawAll();
      return;
    }
    if (newTrack) barFill_ = -1;
    renderLines(false);
    drawProgress(newTrack);
  }

  void setPlaying(bool playing) {
    if (playing == playing_) return;
    motionOff();  // (the shrink or grow redraws the cover from the copy, given back here)
    playing_ = playing;
    if (!canDraw() || screen_ != Screen::NowPlaying || shown_.d == 0 || lyricsFull()) {
      shownScale_ = targetScale();
      return;
    }
    startAnimation(targetScale());
  }

  // `a` must stay valid until the next artwork callback (MusicLink guarantees this).
  void setArtwork(const MusicLinkArtwork& a) {
    motionOff();
    if (hasTrack_ && a.trackId != trackId_) {
      // Late art for a previous track: don't show it. MusicLink has handed us a new buffer,
      // so the one behind art_ may be reused: keep the pixels, drop the pointer.
      forgetArt();
      return;
    }
    art_ = a;
    artValid_ = a.valid() && a.format == MusicLinkArtFormat::JPEG;
    artStaleSince_ = 0;
    copyValid_ = false;
    if (artValid_) {
      cover_ = Cover::Art;
      coverTrackId_ = a.trackId;
      setTheme(dominantColor(), true);
    } else {
      cover_ = Cover::Placeholder;
      setTheme(nptui::kNeutral, false);
    }
    if (screen_ == Screen::NowPlaying && !lyricsFull()) drawAll();
  }

  void clearArtwork(uint32_t trackId) {
    motionOff();
    forgetArt();  // MusicLink released our buffer; the pixels in the copy stay valid
    if (hasTrack_ && trackId != trackId_) return;
    artStaleSince_ = 0;
    copyValid_ = false;
    cover_ = Cover::Placeholder;
    setTheme(nptui::kNeutral, false);
    if (screen_ == Screen::NowPlaying && !lyricsFull()) drawAll();
  }

  // Call every loop(): animation, marquee, progress hairline.
  void update(uint32_t positionMs, uint32_t durationMs) {
    if (!canDraw()) return;
    const uint32_t now = millis();
    if (lyricsFull()) {  // full-screen lyrics: no cover, no marquee
      if (durationMs != 0) durationMs_ = durationMs;
      positionMs_ = positionMs;
      if (screen_ == Screen::NowPlaying && hasTrack_) kUpdate(now, positionMs);
      return;
    }
    if (screen_ == Screen::Waiting) {
      if (now - lastAnim_ >= 450) {
        lastAnim_ = now;
        setWaitingTitle(++animStep_);
      }
      if (now - lastMarquee_ >= kMarqueeFrameMs) {
        lastMarquee_ = now;
        renderLines(false);
      }
      return;
    }
    if (artStaleSince_ != 0 && now - artStaleSince_ > kArtTimeoutMs) {  // no art came: placeholder
      artStaleSince_ = 0;
      clearArtwork(trackId_);
      return;
    }
    if (anim_.active) {  // the animation gets the whole update (one frame)
      stepAnimation(now);
      return;
    }
    if (motionOn_) {  // v1.10 living cover: a frame every kMotionFrameMs
      if (!motionReady(true)) {
        motionStill();
      } else if (static_cast<int32_t>(now - motionNext_) >= 0) {
        motionNext_ = now + kMotionFrameMs;
        drawMotion(now);
      }
    }
    if (now - lastMarquee_ >= kMarqueeFrameMs) {
      lastMarquee_ = now;
      renderLines(false);
    }
    if (now - lastProgress_ >= 250) {
      lastProgress_ = now;
      positionMs_ = positionMs;
      if (durationMs != 0) durationMs_ = durationMs;
      drawProgress(false);
    }
    if (lyricsBeside() && hasTrack_) lyUpdate(now, positionMs);
  }

  // ---- v1.10 living covers (PROTOCOL.md §18) ----
  // True when the Album screen could move the cover now and hasn't tried these parts (`version`
  // = MusicLink::coverMotionVersion()) on this cover yet: then call startMotion() with them.
  bool wantsMotion(uint32_t version) const {
    if (motionOn_ || version == 0 || !motionReady(false, true)) return false;
    return version != motionTriedVer_ || art_.crc32 != motionTriedArt_ || trackId_ != motionTriedTrack_;
  }
  // `frame` / `len`: a raw COVER_MOTION frame (copied, so it may be a temporary buffer). The
  // parts move only if they are for this track and cover. It borrows the paused-cover copy (given
  // back on a pause, a new cover or any other view) and decodes the cover once more to keep the
  // pixels the parts need. True: the cover moves.
  // Somewhere to fetch the frame into without a heap block: the last `cap` bytes of the paused
  // copy (no longer a valid copy after this; startMotion() decodes the cover again anyway).
  uint8_t* motionInbox(size_t& cap) {
    cap = 0;
    if (!motionReady(false) || motionBytes() < 2 * musiclink::kMaxFrameSize + 4096) return nullptr;
    if (motionOwn_ == nullptr) copyValid_ = false;
    cap = musiclink::kMaxFrameSize;
    return motionBase() + motionBytes() - cap;
  }
  // 1.9.2: on a board that gave its paused-cover copy back to the heap at start (the C3 does when
  // RAM is short), the parts move from a block of their own instead: `bytes` from the heap, only
  // while they move (freed with motionOff()). The app picks the size from what's free.
  bool hasCoverCopy() const { return copy_ != nullptr; }
  // These parts can't move on this cover (no memory for them): don't ask again until another
  // cover, track or set of parts.
  void markMotionTried(uint32_t version) {
    motionTriedVer_ = version;
    motionTriedArt_ = art_.crc32;
    motionTriedTrack_ = trackId_;
  }
  bool giveMotionBlock(size_t bytes) {
    if (copy_ != nullptr || motionOwn_ != nullptr || motionMem_ != nullptr) return false;
    motionOwn_ = static_cast<uint8_t*>(malloc(bytes));
    motionOwnBytes_ = motionOwn_ != nullptr ? bytes : 0;
    return motionOwn_ != nullptr;
  }
  void dropMotionBlock() {
    if (motionOwn_ == nullptr) return;
    if (motionMem_ == reinterpret_cast<uint16_t*>(motionOwn_)) {
      motion_.clear();
      motionMem_ = nullptr;
      motionOn_ = false;
    }
    free(motionOwn_);
    motionOwn_ = nullptr;
    motionOwnBytes_ = 0;
  }
  bool startMotion(const uint8_t* frame, size_t len, uint32_t version) {
    motionTriedVer_ = version;
    motionTriedArt_ = art_.crc32;
    motionTriedTrack_ = trackId_;
    if (!motionReady(false) || frame == nullptr || len == 0) return false;
    musiclink::CoverMotionFrame m;
    if (!musiclink::parseCoverMotion(frame, len, m)) return false;
    if (m.trackId != trackId_ || (m.artCrc != 0 && m.artCrc != art_.crc32) || m.regions == 0) return false;
    const size_t cap = motionBytes();
    if (len + 4096 > cap) {
      dropMotionBlock();
      return false;
    }
    // The frame goes at the end of the memory, the parts are laid out from its start.
    const bool own = motionOwn_ != nullptr;
    if (!own) copyValid_ = false;
    uint8_t* mem = motionBase();
    uint8_t* raw = mem + cap - len;
    memmove(raw, frame, len);
    if (!musiclink::parseCoverMotion(raw, len, m) || motion_.load(m, L_.S, mem, cap, raw, len) == 0) {
      dropMotionBlock();
      return false;
    }
    motionMem_ = reinterpret_cast<uint16_t*>(mem);
    if (!own) copy_ = nullptr;
    if (!decodeArt(nullptr, false, true) || !motion_.captured()) {
      motionOff();
      return false;
    }
    motionOn_ = true;
    motionTriedVer_ = 0;  // (worked: try again after a pause or another view)
    motionT0_ = millis();
    motionNext_ = motionT0_;
    return true;
  }
  // Stops it and puts the cover back as it was.
  void stopMotion() { motionStill(); }
  bool motionOn() const { return motionOn_; }
  const nptui::CoverMotion& motion() const { return motion_; }

  bool playing() const { return playing_; }
  // Waiting for a phone, or connected with nothing playing (for backlight dimming).
  bool idle() const { return screen_ == Screen::Waiting || !hasTrack_; }
  bool paused() const { return screen_ == Screen::NowPlaying && hasTrack_ && !playing_; }
  bool animating() const { return anim_.active; }
  uint32_t lastJpegMs() const { return lastJpegMs_; }

  // ---- live tuning ----
  const nptui::Tone& tone() const { return tone_; }
  void setTone(const nptui::Tone& t, bool redrawNow = true) {
    tone_ = t;
    buildLut();
    setTheme(themeBase_, themeFromArt_);
    copyValid_ = false;  // the copy holds tone-mapped pixels
    if (redrawNow) redraw();
  }
  // Repaint everything (after a panel re-init, or a tone change).
  void redraw() {
    if (testMode_) {
      drawTestPattern();
    } else {
      drawAll();
    }
  }
  // Grey steps + grey ramp + R/G/B ramps + colour bars + the current cover, all tone-mapped
  // like the real UI, with `caption` (the current settings) under them.
  void showTestPattern(bool on, const char* caption = "") {
    snprintf(caption_, sizeof caption_, "%s", caption ? caption : "");
    if (on == testMode_ && !on) return;
    testMode_ = on;
    if (!on) setTheme(themeBase_, themeFromArt_);  // the pattern blacked out the background
    redraw();
  }
  bool testPattern() const { return testMode_; }

  // A full-screen message (e.g. NowPlayingTFT's "Rebuild needed" for a stale TFT_eSPI build).
  void showError(const char* line1, const char* line2) {
    const uint16_t red = tft_.color565(120, 0, 0), white = tft_.color565(255, 255, 255);
    tft_.fillScreen(red);
    drawText(InterSemiBold20, line1, W_ / 2, H_ / 2 - 30, white, red);
    drawText(InterRegular16, line2, W_ / 2, H_ / 2 + 4, white, red);
  }

  // v1.9 picture mode with no picture yet (or one that won't open): a quiet note on black.
  void drawShowNote(const char* line1, const char* line2) {
    if (!showMode_ || testMode_) return;
    const uint16_t light = tft_.color565(170, 170, 170), dim = tft_.color565(100, 100, 100);
    tft_.fillScreen(0);
    showW_ = showH_ = 0;
    drawText(InterSemiBold20, line1, W_ / 2, H_ / 2 - 24, light, 0);
    drawText(InterRegular16, line2, W_ / 2, H_ / 2 + 8, dim, 0);
  }

  // ---- v1.3 shows: a full-screen animation (the screensaver) ----
  // beginShow() blacks the screen and pauses the rest of the UI (it still takes every state
  // change, it just draws nothing); drawShowFrame() draws one baseline JPEG frame centred
  // (halved until it fits a smaller screen), tone-mapped like the covers; endShow() redraws
  // (unless the caller is about to draw a whole screen itself).
  void beginShow() {
    if (showMode_) return;
    motionOff();
    showMode_ = true;
    anim_.active = false;
    showW_ = showH_ = 0;
    tft_.fillScreen(0);
  }
  bool showing() const { return showMode_; }
  // pixels = true (v1.9 pixel art): a small frame is drawn as big as fits by whole steps, every
  // pixel a sharp square (2x2, 3x3...).
  bool drawShowFrame(const uint8_t* jpeg, uint32_t len, bool pixels = false) {
    if (!showMode_ || testMode_ || jpeg_ == nullptr || jpeg == nullptr || len < 4) return false;
    JPEGDEC& j = *jpeg_;
    if (!j.openRAM(const_cast<uint8_t*>(jpeg), static_cast<int>(len), jpegShowCb)) return false;
    int w = j.getWidth(), h = j.getHeight(), opt = 0;
    while ((w > W_ || h > H_) && opt < JPEG_SCALE_EIGHTH) {
      opt = opt == 0 ? JPEG_SCALE_HALF : opt * 2;
      w = (w + 1) / 2;
      h = (h + 1) / 2;
    }
    showScale_ = 1;
    if (pixels && opt == 0) {
      while (showScale_ < 8 && w * (showScale_ + 1) <= W_ && h * (showScale_ + 1) <= H_) ++showScale_;
    }
    w *= showScale_;
    h *= showScale_;
    if (w != showW_ || h != showH_) tft_.fillScreen(0);  // (a frame of another size: clear its border)
    showW_ = w;
    showH_ = h;
    showX_ = (W_ - w) / 2;
    showY_ = (H_ - h) / 2;
    const uint32_t t0 = millis();
    j.setUserPointer(this);
    j.setPixelType(RGB8888);
    tft_.startWrite();
    const bool ok = j.decode(0, 0, opt) == 1;
    tft_.endWrite();
    j.close();
    lastJpegMs_ = millis() - t0;
    return ok;
  }
  void endShow(bool redrawNow = true) {
    if (!showMode_) return;
    showMode_ = false;
    if (redrawNow) redraw();
  }

 private:
  static constexpr int kMaxW = 320, kMaxH = 320;  // biggest panel sides (row/column arrays)
  static constexpr int kMaxCover = 248;           // biggest cover edge, spring overshoot included
  static constexpr int kBandRows = 16;            // tallest JPEG MCU row
  static constexpr int kMaxCorner = 16;
  static constexpr float kPausedScale = 0.80f;
  static constexpr uint32_t kShrinkMs = 320, kGrowMs = 420;
  static constexpr uint32_t kMarqueeFrameMs = 40;
  static constexpr uint32_t kMarqueePauseMs = 2500;
  static constexpr int kMarqueePxPerS = 26;
  static constexpr int kMarqueeGap = 36;
  static constexpr uint32_t kArtTimeoutMs = 3000;
  static constexpr uint32_t kMotionFrameMs = 40;  // v1.10 living cover: 25 frames a second

  using RGB = nptui::RGB;

  enum class Screen : uint8_t { None, Waiting, NowPlaying };
  enum class Cover : uint8_t { Placeholder, AppIcon, Art };
  // Where the cover pixels of a frame come from.
  enum class Src : uint8_t { Procedural, CopyDirect, CopyScaled, Decode };

  struct Rect {
    int x, y, w, h;
  };

  struct Layout {
    int S, artX, artY;  // full-size cover (what the phone sends)
    int P;              // paused-size cover
    float cx, cy;       // cover centre (both sizes)
    Rect stage;         // where the cover and its shadow live; the text never overlaps it
    int textX, textW;
    int lineY[2], lineH[2];
    int progY;  // progress hairline (SHOW_PROGRESS)
    Rect lyrics;  // lyrics area (full-screen lyrics mode / landscape beside the cover), w = 0: none
  };

  // One drawn state of the cover: size, position, corner radius, shadow.
  struct Frame {
    int d, x, y, r;
    int off, blur;  // shadow offset (down) and softness
    uint8_t alpha;  // shadow strength (darkens the background by up to alpha/256)
  };

  struct Line {
    Sprite* spr = nullptr;
    int x = 0, y = 0, w = 0, h = 0;
    char text[musiclink::kStringCapacity] = {};
    int textW = 0;
    uint32_t since = 0;  // marquee start (it waits kMarqueePauseMs, then scrolls)
    int shown = -1;      // scroll offset currently on screen
    bool dirty = true;
  };

  // Bilinear resampler from the JPEG strips to a d x d output (screen or copy).
  struct Resampler {
    int d, next;
    int32_t stepX, stepY;
    bool toCopy;
    bool toMotion;  // v1.10: rows go to the living cover's kept pixels
  };

  struct Anim {
    bool active;
    float from, to;
    uint32_t start, dur;
  };

  uint32_t copyBytes() const { return static_cast<uint32_t>(copyCap_) * copyCap_ * 2; }
  uint32_t bandBytes() const { return static_cast<uint32_t>(kBandRows + 1) * artSize_ * 3; }
  bool canDraw() const { return screen_ != Screen::None && !testMode_ && !showMode_; }
  bool landscape() const { return W_ * 100 > H_ * 115; }
  bool lyricsFull() const { return mode_ == 1; }
  bool lyricsBeside() const { return mode_ == 0 && (flags_ & 1) != 0 && landscape(); }
  float targetScale() const { return playing_ ? 1.0f : kPausedScale; }

  // The art buffer behind art_ belongs to MusicLink and may be reused after the next
  // artwork / clear / session / disconnect callback: never keep a pointer past that.
  void forgetArt() {
    art_ = MusicLinkArtwork();
    artValid_ = false;
  }
  bool canDecode() const { return artValid_ && jpeg_ != nullptr && band_ != nullptr; }

  // ---------------------------------------------------------------------------
  // v1.10 living covers
  // ---------------------------------------------------------------------------
  // The cover may move: Album screen, playing, full size and still (no animation), the cover
  // decoded from this track's art. `running`: it moves already (the copy is borrowed).
  bool motionReady(bool running, bool anyMemory = false) const {
    return canDraw() && screen_ == Screen::NowPlaying && hasTrack_ && playing_ && !lyricsFull() &&
           !anim_.active && !lent_ && cover_ == Cover::Art && canDecode() && copyArt_ == nullptr &&
           artStaleSince_ == 0 && coverTrackId_ == trackId_ && shown_.d == L_.S && L_.S <= 255 &&
           (running ? motionMem_ != nullptr : (anyMemory || copy_ != nullptr || motionOwn_ != nullptr));
  }
  uint8_t* motionBase() const {
    return motionOwn_ != nullptr ? motionOwn_ : reinterpret_cast<uint8_t*>(copy_);
  }
  size_t motionBytes() const { return motionOwn_ != nullptr ? motionOwnBytes_ : (copy_ != nullptr ? copyBytes() : 0); }
  // Gives the copy back (nothing redrawn: callers draw the cover themselves).
  void motionOff() {
    motionOn_ = false;
    if (motionOwn_ != nullptr) {  // (its own block: back to the heap, the copy was never touched)
      dropMotionBlock();
      return;
    }
    if (motionMem_ == nullptr) return;
    motion_.clear();
    copy_ = motionMem_;
    motionMem_ = nullptr;
    copyValid_ = false;
  }
  // Puts the moving parts back as they were, then gives the copy back.
  void motionStill() {
    if (motionOn_ && canDraw() && motion_.captured()) {
      const Frame f = shown_;
      tft_.startWrite();
      motion_.restore(coverBuf_, [this, &f](int x, int y, int w, uint16_t* row) { motionEmit(f, x, y, w, row); });
      tft_.endWrite();
    }
    motionOff();
  }
  void drawMotion(uint32_t now) {
    const Frame f = shown_;
    tft_.startWrite();
    motion_.render(now - motionT0_, coverBuf_,
                   [this, &f](int x, int y, int w, uint16_t* row) { motionEmit(f, x, y, w, row); });
    tft_.endWrite();
  }
  // One row of a moving part to the screen, with the cover's rounded corners.
  void motionEmit(const Frame& f, int x, int y, int w, uint16_t* row) {
    const int sy = f.y + y;
    if (sy < clip_.y || sy >= clip_.y + clip_.h) return;
    for (int i = 0; i < w; ++i) {
      const uint8_t cov = coverage(f.d, y, x + i);
      if (cov == 255) continue;
      const int sx = f.x + x + i;
      const uint16_t bg = bgPx(sx, sy, shadowAt(sx, sy));
      row[i] = cov ? blend565(row[i], bg, cov) : bg;
    }
    tft_.pushImage(f.x + x, sy, w, 1, row);
  }

  // ---------------------------------------------------------------------------
  // Layout
  // ---------------------------------------------------------------------------
  // Small panels (shorter side under 200 px, e.g. a 1.8" 128x160 ST7735) get a compact layout:
  // the same fonts, tighter margins.
  static bool compact(int w, int h) { return (w < h ? w : h) < 200; }
  static constexpr int kCompactTop = 6;  // compact portrait: cover this far below the top

  // Cover edge in the portrait layout (w <= h). Also the size asked from the phone (begin()).
  int portraitCover(int w, int h, bool progress) {
    if (!compact(w, h)) {
      const int s = w - 20;
      return s > h - 100 ? h - 100 : s;
    }
    // cover + 4% room for the spring/shadow, then title, artist (and the progress hairline)
    const int textH = (titleSpr_.fontHeight() + 1) + (bodySpr_.fontHeight() + 1) + (progress ? 8 : 2);
    const int s = w - 16;
    const int fit = (h - kCompactTop - textH) * 100 / 104;
    return s > fit ? fit : s;
  }

  void computeLayout() {
    Layout& L = L_;
    const int titleH = titleSpr_.fontHeight() + 1;  // Inter 20 px: 21 above + 5 below the baseline
    const int bodyH = bodySpr_.fontHeight() + 1;    // Inter 16 px: 16 + 4
    L.lineH[0] = titleH;
    L.lineH[1] = bodyH;
    L.lyrics = {0, 0, 0, 0};
    const bool small = compact(W_, H_);
    if (landscape()) {
      // Landscape: cover on the left, title / artist to the right of it, vertically centred.
      // Small panels: tighter margins and a smaller cover, so the text column stays readable.
      int s = small ? H_ - 24 : H_ - 44;
      if (s > W_ * (small ? 50 : 55) / 100) s = W_ * (small ? 50 : 55) / 100;
      L.S = s;
      L.artX = small ? 6 : 12;
      L.artY = (H_ - s) / 2;
      L.textX = L.artX + s + (small ? 8 : 18);
      L.textW = W_ - L.textX - (small ? 4 : 10);
      L.stage = {0, 0, L.textX - 4, H_};
      L.lineY[0] = L.artY + s / 2 - (titleH + bodyH) / 2 - (showProgress_ ? 5 : 0);
      if (lyricsBeside()) {  // title + artist at the top, lyrics in the rest of the column
        L.lineY[0] = L.artY - 4;
        const int top = L.lineY[0] + titleH + bodyH + (showProgress_ ? 16 : 8);
        L.lyrics = {L.textX, top, L.textW, H_ - 8 - top};
      }
    } else {
      // Portrait: big cover on top, the two lines under it, left-aligned with the cover.
      // Small panels: less room under the cover, and the lines may run past its right edge.
      const int s = portraitCover(W_, H_, showProgress_);
      L.S = s;
      L.artX = (W_ - s) / 2;
      L.artY = 14;
      if (small) L.artY = kCompactTop;  // (no ?: here: that would odr-use the constant in C++11)
      L.textX = L.artX;
      L.textW = small ? W_ - L.textX - 4 : s;
      L.stage = {0, 0, W_, L.artY + s + s * (small ? 4 : 8) / 100};  // room for the spring + shadow
      L.lineY[0] = L.stage.h;
    }
    if (L.S > kMaxCover * 100 / 103) L.S = kMaxCover * 100 / 103;
    L.lineY[1] = L.lineY[0] + titleH;
    L.progY = L.lineY[1] + bodyH + 7;
    if (L.progY > H_ - 2) L.progY = H_ - 2;  // small panels: keep the hairline on screen
    if (lyricsFull()) {
      const Rect full = {0, 0, W_, H_};
      L.lyrics = full;
    }
    L.P = static_cast<int>(L.S * kPausedScale + 0.5f);
    L.cx = L.artX + L.S * 0.5f;
    L.cy = L.artY + L.S * 0.5f;
  }

  Frame frameFor(int d) const {
    Frame f;
    f.d = d;
    f.x = static_cast<int>(floorf(L_.cx - d * 0.5f + 0.5f));
    f.y = static_cast<int>(floorf(L_.cy - d * 0.5f + 0.5f));
    f.r = (d * 45 + 500) / 1000;  // ~4.5% like Apple's artwork corners
    if (f.r < 3) f.r = 3;
    if (f.r > kMaxCorner) f.r = kMaxCorner;
    f.off = (d * 25 + 500) / 1000;
    f.blur = (d * 50 + 500) / 1000;
    if (f.blur < 4) f.blur = 4;
    f.alpha = 150;
    return f;
  }

  static Rect intersect(const Rect& a, const Rect& b) {
    const int x0 = a.x > b.x ? a.x : b.x, y0 = a.y > b.y ? a.y : b.y;
    const int x1 = a.x + a.w < b.x + b.w ? a.x + a.w : b.x + b.w;
    const int y1 = a.y + a.h < b.y + b.h ? a.y + a.h : b.y + b.h;
    const Rect r = {x0, y0, x1 > x0 ? x1 - x0 : 0, y1 > y0 ? y1 - y0 : 0};
    return r;
  }
  static Rect unite(const Rect& a, const Rect& b) {
    if (a.w <= 0 || a.h <= 0) return b;
    if (b.w <= 0 || b.h <= 0) return a;
    const int x0 = a.x < b.x ? a.x : b.x, y0 = a.y < b.y ? a.y : b.y;
    const int x1 = a.x + a.w > b.x + b.w ? a.x + a.w : b.x + b.w;
    const int y1 = a.y + a.h > b.y + b.h ? a.y + a.h : b.y + b.h;
    const Rect r = {x0, y0, x1 - x0, y1 - y0};
    return r;
  }
  // Everything a frame touches (cover + shadow), clipped to the stage.
  Rect extents(const Frame& f) const {
    if (f.d <= 0) {
      const Rect none = {0, 0, 0, 0};
      return none;
    }
    const Rect r = {f.x - f.blur, f.y + f.off - f.blur, f.d + 2 * f.blur, f.d + 2 * f.blur};
    const Rect c = {f.x, f.y, f.d, f.d};
    return intersect(unite(r, c), L_.stage);
  }

  // ---------------------------------------------------------------------------
  // Colour: tone curve, dithering, background theme
  // ---------------------------------------------------------------------------
  float toneCurve(float x) const {
    const float b = tone_.black;
    x = b < 0.99f ? (x - b) / (1.0f - b) : 0.0f;
    if (x <= 0.0f) return 0.0f;
    if (x >= 1.0f) return 1.0f;
    if (tone_.gamma != 1.0f) x = powf(x, tone_.gamma);
    const float c = tone_.contrast;
    if (c != 1.0f) x = x < 0.5f ? 0.5f * powf(2.0f * x, c) : 1.0f - 0.5f * powf(2.0f * (1.0f - x), c);
    return x;
  }

  // 8-bit input -> output level in 1/16 steps of the 5-bit (R, B) / 6-bit (G) panel value, so
  // the ordered dither can add 0..15 and shift: no banding in gradients.
  void buildLut() {
    for (int i = 0; i < 256; ++i) {
      const float v = toneCurve(i / 255.0f);
      lut5_[i] = static_cast<uint16_t>(v * 496.0f + 0.5f);
      lut6_[i] = static_cast<uint16_t>(v * 1008.0f + 0.5f);
    }
    float s = tone_.saturation;
    if (s < 0) s = 0;
    sat_ = static_cast<int>(s * 256.0f + 0.5f);
  }

  static uint8_t clamp255(int v) { return static_cast<uint8_t>(v < 0 ? 0 : (v > 255 ? 255 : v)); }

  // One cover pixel: saturation, tone curve, dither (x, y = screen position).
  uint16_t tonePx(int r, int g, int b, int x, int y) const {
    if (sat_ != 256) {
      const int l = (77 * r + 150 * g + 29 * b) >> 8;
      r = clamp255(l + (r - l) * sat_ / 256);
      g = clamp255(l + (g - l) * sat_ / 256);
      b = clamp255(l + (b - l) * sat_ / 256);
    }
    const uint32_t d = nptui::kBayer[y & 3][x & 3];
    return static_cast<uint16_t>((((lut5_[r] + d) >> 4) << 11) | (((lut6_[g] + d) >> 4) << 5) |
                                 ((lut5_[b] + d) >> 4));
  }

  void toneRow(const uint8_t* rgb, int n, int x, int y, uint16_t* out) const {
    for (int c = 0; c < n; ++c) out[c] = tonePx(rgb[3 * c], rgb[3 * c + 1], rgb[3 * c + 2], x + c, y);
  }

  // Background pixel, darkened by the shadow (a = 0..255), dithered.
  uint16_t bgPx(int x, int y, uint32_t a) const {
    const uint32_t d = nptui::kBayer[y & 3][x & 3];
    uint32_t r = bgR_[y], g = bgG_[y], b = bgB_[y];
    if (a != 0) {
      const uint32_t k = 256 - a;
      r = r * k >> 8;
      g = g * k >> 8;
      b = b * k >> 8;
    }
    return static_cast<uint16_t>((((r + d) >> 4) << 11) | (((g + d) >> 4) << 5) | ((b + d) >> 4));
  }
  uint32_t shadowAt(int x, int y) const { return (static_cast<uint32_t>(shA_) * shX_[x] * shY_[y]) >> 16; }

  static uint16_t blend565(uint16_t fg, uint16_t bg, uint32_t a) {  // a = 0..255 of fg
    uint32_t rb = bg & 0xF81F;
    rb += ((fg & 0xF81F) - rb) * (a >> 2) >> 6;
    uint32_t g = bg & 0x07E0;
    g += ((fg & 0x07E0) - g) * a >> 8;
    return static_cast<uint16_t>((rb & 0xF81F) | (g & 0x07E0));
  }

  static uint16_t c565(const RGB& c) {
    const uint8_t r = clamp255(static_cast<int>(c.r)), g = clamp255(static_cast<int>(c.g)),
                  b = clamp255(static_cast<int>(c.b));
    return static_cast<uint16_t>(((r & 0xF8) << 8) | ((g & 0xFC) << 3) | (b >> 3));
  }
  static RGB mix(const RGB& a, const RGB& b, float t) {
    const RGB m = {a.r + (b.r - a.r) * t, a.g + (b.g - a.g) * t, a.b + (b.b - a.b) * t};
    return m;
  }
  RGB bgRGB(int y) const {  // average background colour of a row (for text tints)
    if (y < 0) y = 0;
    if (y >= H_) y = H_ - 1;
    const RGB c = {bgR_[y] * (255.0f / 496), bgG_[y] * (255.0f / 1008), bgB_[y] * (255.0f / 496)};
    return c;
  }
  uint16_t tint(int y, const RGB& c, float alpha) const { return c565(mix(bgRGB(y), c, alpha)); }

  // Background = the cover's dominant colour x ~0.3 at the top, fading to black (Apple
  // Music style), through the same saturation + tone curve as the cover.
  void setTheme(RGB base, bool fromArt) {
    themeBase_ = base;
    themeFromArt_ = fromArt;
    RGB top = {30, 30, 35};
    if (fromArt) {
      top = {base.r * 0.30f, base.g * 0.30f, base.b * 0.30f};
      const float l = 0.299f * top.r + 0.587f * top.g + 0.114f * top.b;
      float k = 1.0f;
      if (l > 0.5f && l < 14.0f) k = 14.0f / l;  // very dark covers: keep a hint of colour
      if (l > 52.0f) k = 52.0f / l;              // bright covers: stay dark
      top = {top.r * k, top.g * k, top.b * k};
    }
    const float s = tone_.saturation;
    for (int y = 0; y < H_; ++y) {
      const float t = static_cast<float>(y) / (H_ - 1);
      const float k = 0.05f + 0.95f * powf(1.0f - t, 1.4f);
      RGB c = {top.r * k, top.g * k, top.b * k};
      const float l = 0.299f * c.r + 0.587f * c.g + 0.114f * c.b;
      c = {l + (c.r - l) * s, l + (c.g - l) * s, l + (c.b - l) * s};
      auto chan = [this](float v, float scale) -> uint16_t {
        v = v < 0 ? 0 : (v > 255 ? 255 : v);
        return static_cast<uint16_t>(toneCurve(v / 255.0f) * scale + 0.5f);
      };
      bgR_[y] = chan(c.r, 496.0f);
      bgG_[y] = chan(c.g, 1008.0f);
      bgB_[y] = chan(c.b, 496.0f);
    }
  }

  // ---------------------------------------------------------------------------
  // Frame set-up: shadow profiles and anti-aliased corners for one cover size
  // ---------------------------------------------------------------------------
  static uint8_t softEdges(float p, float a, float b, float blur) {
    float t1 = (p - (a - blur)) / (2.0f * blur), t2 = ((b + blur) - p) / (2.0f * blur);
    t1 = t1 < 0 ? 0 : (t1 > 1 ? 1 : t1);
    t2 = t2 < 0 ? 0 : (t2 > 1 ? 1 : t2);
    const float s = t1 * t1 * (3 - 2 * t1) * t2 * t2 * (3 - 2 * t2);
    return static_cast<uint8_t>(s * 255.0f + 0.5f);
  }

  void prepareFrame(const Frame& f) {
    // A blurred rectangle is separable: alpha(x, y) = shX_[x] * shY_[y].
    for (int x = 0; x < W_; ++x) shX_[x] = softEdges(x + 0.5f, f.x, f.x + f.d, f.blur);
    for (int y = 0; y < H_; ++y) shY_[y] = softEdges(y + 0.5f, f.y + f.off, f.y + f.d + f.off, f.blur);
    shA_ = f.alpha;
    cornerR_ = f.r;
    for (int ry = 0; ry < f.r; ++ry) {
      for (int cx = 0; cx < f.r; ++cx) {
        const float dx = f.r - (cx + 0.5f), dy = f.r - (ry + 0.5f);
        float cov = f.r - sqrtf(dx * dx + dy * dy) + 0.5f;
        cov = cov < 0 ? 0 : (cov > 1 ? 1 : cov);
        cornerCov_[ry][cx] = static_cast<uint8_t>(cov * 255.0f + 0.5f);
      }
    }
  }

  uint8_t coverage(int d, int r, int c) const {  // 255 = cover, 0 = background
    const int R = cornerR_;
    const int ry = r < R ? r : (r >= d - R ? d - 1 - r : -1);
    if (ry < 0) return 255;
    const int cx = c < R ? c : (c >= d - R ? d - 1 - c : -1);
    if (cx < 0) return 255;
    return cornerCov_[ry][cx];
  }

  // ---------------------------------------------------------------------------
  // Drawing a frame: background + shadow + cover, row by row, only inside `area`
  // ---------------------------------------------------------------------------
  Src sourceFor(int d, bool sharp) {
    if (cover_ != Cover::Art) return Src::Procedural;
    // Make the paused-size copy now unless a full-size decode is about to make it anyway.
    if (!copyValid_ && copy_ != nullptr && canDecode() && !(sharp && d == L_.S)) decodeArt(nullptr, true);
    if (copyValid_) {
      if (d == L_.P) return Src::CopyDirect;
      if (sharp && canDecode()) return Src::Decode;
      return Src::CopyScaled;
    }
    if (canDecode()) return Src::Decode;
    cover_ = Cover::Placeholder;  // nothing left to draw the art from
    return Src::Procedural;
  }

  // First half of a frame: everything except a JPEG-decoded cover. Returns the source;
  // for Src::Decode call finishFrame() afterwards (other drawing may happen in between).
  Src beginFrame(const Frame& f, const Rect& area, bool sharp) {
    const Src src = sourceFor(f.d, sharp);
    prepareFrame(f);
    clip_ = L_.stage;
    tft_.startWrite();
    composeRows(f, area, src);
    tft_.endWrite();
    return src;
  }

  void finishFrame(const Frame& f, Src src) {
    if (src != Src::Decode) return;
    if (decodeArt(&f, copy_ != nullptr && !copyValid_)) return;
    cover_ = Cover::Placeholder;  // broken JPEG
    const Rect c = intersect({f.x, f.y, f.d, f.d}, clip_);
    tft_.startWrite();
    composeRows(f, c, Src::Procedural);
    tft_.endWrite();
  }

  void pushBgSpan(int y, int x0, int x1, bool shadow) {
    if (x1 <= x0) return;
    for (int x = x0; x < x1; ++x) rowBuf_[x - x0] = bgPx(x, y, shadow ? shadowAt(x, y) : 0);
    tft_.pushImage(x0, y, x1 - x0, 1, rowBuf_);
  }

  void composeRows(const Frame& f, const Rect& a, Src src) {
    const int ax1 = a.x + a.w;
    for (int y = a.y; y < a.y + a.h; ++y) {
      const int r = y - f.y;
      const bool inCover = r >= 0 && r < f.d;
      if (inCover && src == Src::Decode) {  // the decoder paints the cover square itself
        pushBgSpan(y, a.x, f.x < ax1 ? f.x : ax1, true);
        pushBgSpan(y, f.x + f.d > a.x ? f.x + f.d : a.x, ax1, true);
        continue;
      }
      if (inCover) coverRow565(src, f, r, coverBuf_);
      for (int x = a.x; x < ax1; ++x) {
        const int c = x - f.x;
        uint16_t px;
        if (!inCover || c < 0 || c >= f.d) {
          px = bgPx(x, y, shadowAt(x, y));
        } else {
          const uint8_t cov = coverage(f.d, r, c);
          if (cov == 255) {
            px = coverBuf_[c];
          } else {
            const uint16_t bg = bgPx(x, y, shadowAt(x, y));
            px = cov ? blend565(coverBuf_[c], bg, cov) : bg;
          }
        }
        rowBuf_[x - a.x] = px;
      }
      tft_.pushImage(a.x, y, a.w, 1, rowBuf_);
    }
  }

  // Row r of the cover at size f.d, as dithered RGB565.
  void coverRow565(Src src, const Frame& f, int r, uint16_t* out) {
    if (src == Src::CopyDirect) {
      memcpy(out, copy_ + r * L_.P, static_cast<size_t>(L_.P) * 2);
    } else if (src == Src::CopyScaled) {
      scaledCopyRow(f, r, out);
    } else {
      proceduralRow(cover_, f.d, r, rgbRow_);
      toneRow(rgbRow_, f.d, f.x, f.y + r, out);
    }
  }

  // Bilinear scale of the paused-size copy (in-between animation frames), re-dithered.
  void scaledCopyRow(const Frame& f, int r, uint16_t* out) const {
    const int P = L_.P;
    const int32_t step = (static_cast<int32_t>(P) << 16) / f.d;
    const int32_t maxPos = static_cast<int32_t>(P - 1) << 16;
    int32_t fy = static_cast<int32_t>((2 * r + 1) * step / 2) - 32768;
    fy = fy < 0 ? 0 : (fy > maxPos ? maxPos : fy);
    const int y0 = fy >> 16, y1 = y0 + 1 < P ? y0 + 1 : y0;
    const uint32_t wy = (fy >> 8) & 0xFF;
    const uint16_t* row0 = copy_ + y0 * P;
    const uint16_t* row1 = copy_ + y1 * P;
    const uint8_t* bayer = nptui::kBayer[(f.y + r) & 3];
    int32_t fx = step / 2 - 32768;
    for (int c = 0; c < f.d; ++c, fx += step) {
      const int32_t px = fx < 0 ? 0 : (fx > maxPos ? maxPos : fx);
      const int x0 = px >> 16, x1 = x0 + 1 < P ? x0 + 1 : x0;
      const uint32_t wx = (px >> 8) & 0xFF;
      const uint32_t p00 = row0[x0], p01 = row0[x1], p10 = row1[x0], p11 = row1[x1];
      auto lerp2 = [wx, wy](uint32_t a, uint32_t b, uint32_t c2, uint32_t d2) -> uint32_t {
        const uint32_t top = a * (256 - wx) + b * wx, bot = c2 * (256 - wx) + d2 * wx;
        return (top * (256 - wy) + bot * wy) >> 12;  // 1/16 steps
      };
      const uint32_t d = bayer[(f.x + c) & 3];
      const uint32_t rr = lerp2(p00 >> 11, p01 >> 11, p10 >> 11, p11 >> 11);
      const uint32_t gg = lerp2((p00 >> 5) & 63, (p01 >> 5) & 63, (p10 >> 5) & 63, (p11 >> 5) & 63);
      const uint32_t bb = lerp2(p00 & 31, p01 & 31, p10 & 31, p11 & 31);
      out[c] = static_cast<uint16_t>((((rr + d) >> 4) << 11) | (((gg + d) >> 4) << 5) | ((bb + d) >> 4));
    }
  }

  // ---------------------------------------------------------------------------
  // Placeholder tile (no art) and app icon (waiting screen), drawn per row at any size:
  // a vertical gradient with an anti-aliased beamed eighth note.
  // ---------------------------------------------------------------------------
  void proceduralRow(Cover kind, int d, int r, uint8_t* rgb) const {
    const bool icon = kind == Cover::AppIcon;
    const RGB top = icon ? RGB{252, 92, 125} : RGB{66, 66, 72};
    const RGB bot = icon ? RGB{250, 36, 60} : RGB{40, 40, 45};
    const RGB ink = icon ? RGB{255, 255, 255} : RGB{150, 150, 158};
    const RGB bg = mix(top, bot, (r + 0.5f) / d);
    const float n = d * (icon ? 0.50f : 0.40f);  // note height
    const float cx = d * 0.5f - 0.02f * n, cy = d * 0.5f;
    const float a = 0.165f * n, b = 0.12f * n, cs = 0.9394f, sn = -0.3429f;  // heads tilted -20 deg
    const float lx = cx - 0.25f * n, ly = cy + 0.33f * n, rx = cx + 0.31f * n, ry = cy + 0.25f * n;
    const float ext = sqrtf(a * a * cs * cs + b * b * sn * sn);
    const float stem = 0.07f * n;
    const float ls1 = lx + ext * 0.97f, ls0 = ls1 - stem, rs1 = rx + ext * 0.97f, rs0 = rs1 - stem;
    const float topL = cy - 0.40f * n, topR = cy - 0.48f * n, beam = 0.15f * n;
    const float slope = (topR - topL) / (rs1 - ls0), cosA = 1.0f / sqrtf(1.0f + slope * slope);
    const float py = r + 0.5f;
    const bool rowHasInk = py > topR - 1 && py < ly + b + 2;
    for (int c = 0; c < d; ++c) {
      float cov = 0;
      const float px = c + 0.5f;
      if (rowHasInk && px > lx - a - 2 && px < rs1 + 2) {
        float sd = 1e9f;
        sd = fminf(sd, ellipseSd(px - lx, py - ly, a, b, cs, sn));
        sd = fminf(sd, ellipseSd(px - rx, py - ry, a, b, cs, sn));
        const float yl = topL + slope * (px - ls0);  // beam top edge at px
        sd = fminf(sd, fmaxf(fmaxf(ls0 - px, px - ls1), fmaxf(topL - py, py - ly)));
        sd = fminf(sd, fmaxf(fmaxf(rs0 - px, px - rs1), fmaxf(topL + slope * (rs0 - ls0) - py, py - ry)));
        sd = fminf(sd, fmaxf(fmaxf(-(py - yl), (py - yl) - beam) * cosA, fmaxf(ls0 - px, px - rs1)));
        cov = 0.5f - sd;
        cov = cov < 0 ? 0 : (cov > 1 ? 1 : cov);
      }
      const RGB p = cov > 0 ? mix(bg, ink, cov) : bg;
      rgb[3 * c] = clamp255(static_cast<int>(p.r + 0.5f));
      rgb[3 * c + 1] = clamp255(static_cast<int>(p.g + 0.5f));
      rgb[3 * c + 2] = clamp255(static_cast<int>(p.b + 0.5f));
    }
  }

  // Approximate signed distance (pixels) to a rotated ellipse with radii a, b.
  static float ellipseSd(float dx, float dy, float a, float b, float cs, float sn) {
    const float u = dx * cs + dy * sn, v = -dx * sn + dy * cs;
    const float k = sqrtf(u * u / (a * a) + v * v / (b * b));
    if (k < 0.5f) return -b;
    const float g = sqrtf(u * u / (a * a * a * a) + v * v / (b * b * b * b));
    return (k - 1.0f) * k / g;
  }

  // ---------------------------------------------------------------------------
  // JPEG (JPEGDEC, RGB8888 output): strips are collected into band_ (one MCU row + the row
  // before it), then bilinear-resampled to the screen and/or the paused-size copy.
  // ---------------------------------------------------------------------------
  bool decodeArt(const Frame* screen, bool toCopy, bool toMotion = false) {
    if (!canDecode()) return false;
    if (toCopy && copy_ == nullptr) toCopy = false;
    if (screen == nullptr && !toCopy && !toMotion) return false;
    JPEGDEC& j = *jpeg_;
    if (!j.openRAM(const_cast<uint8_t*>(art_.data), static_cast<int>(art_.length), jpegBandCb)) return false;
    int w = j.getWidth(), h = j.getHeight(), opt = 0;
    // The phone sends exactly S x S; scale down by powers of two if it ever sends more.
    while ((w > artSize_ || h > artSize_) && opt < JPEG_SCALE_EIGHTH) {
      opt = opt == 0 ? JPEG_SCALE_HALF : opt * 2;
      w = (w + 1) / 2;
      h = (h + 1) / 2;
    }
    if (w > artSize_ || h > artSize_ || w < 2 || h < 2) {
      j.close();
      return false;
    }
    imgW_ = w;
    imgH_ = h;
    bandY0_ = 0;
    nRes_ = 0;
    if (screen != nullptr) {
      scr_ = *screen;
      res_[nRes_++] = makeResampler(screen->d, false);
    }
    if (toCopy) res_[nRes_++] = makeResampler(L_.P, true);
    if (toMotion && nRes_ < 2) {  // the cover as it is on screen now (same size, same dither)
      scr_ = shown_;
      Resampler r = makeResampler(shown_.d, false);
      r.toMotion = true;
      res_[nRes_++] = r;
    }
    copyFrame_ = frameFor(L_.P);
    const uint32_t t0 = millis();
    j.setUserPointer(this);
    j.setPixelType(RGB8888);
    tft_.startWrite();
    bool ok = j.decode(0, 0, opt) == 1;
    tft_.endWrite();
    j.close();
    for (int i = 0; i < nRes_; ++i) ok = ok && res_[i].next >= res_[i].d;
    if (toCopy) copyValid_ = ok;
    lastJpegMs_ = millis() - t0;
    return ok;
  }

  Resampler makeResampler(int d, bool toCopy) const {
    Resampler r;
    r.d = d;
    r.next = 0;
    r.stepX = (static_cast<int32_t>(imgW_) << 16) / d;
    r.stepY = (static_cast<int32_t>(imgH_) << 16) / d;
    r.toCopy = toCopy;
    r.toMotion = false;
    return r;
  }

  static int jpegBandCb(JPEGDRAW* d) { return static_cast<NowPlayingUI*>(d->pUser)->onJpegBlock(d); }

  // Show frames: each decoded block straight to the screen, a row at a time through rowBuf_.
  static int jpegShowCb(JPEGDRAW* d) { return static_cast<NowPlayingUI*>(d->pUser)->onShowBlock(d); }
  int onShowBlock(JPEGDRAW* d) {
    if (showScale_ > 1) return onShowBlockScaled(d);
    int used = d->iWidthUsed;
    if (d->x + used > showW_) used = showW_ - d->x;
    int rows = d->iHeight;
    if (d->y + rows > showH_) rows = showH_ - d->y;
    const uint32_t* px = reinterpret_cast<const uint32_t*>(d->pPixels);
    const int x0 = showX_ + d->x;
    for (int r = 0; r < rows; ++r) {
      const int y = showY_ + d->y + r;
      if (y < 0 || y >= H_) continue;
      // clip to the screen (a frame wider than it after the halving steps)
      const int c0 = x0 < 0 ? -x0 : 0;
      const int c1 = x0 + used > W_ ? W_ - x0 : used;
      if (c1 <= c0) continue;
      const uint32_t* src = px + r * d->iWidth;
      for (int c = c0; c < c1; ++c) {
        const uint32_t p = src[c];  // 0xAABBGGRR
        rowBuf_[c - c0] = tonePx(p & 0xFF, (p >> 8) & 0xFF, (p >> 16) & 0xFF, x0 + c, y);
      }
      tft_.pushImage(x0 + c0, y, c1 - c0, 1, rowBuf_);
    }
    return 1;
  }

  // v1.9 pixel art: each decoded pixel becomes a showScale_ x showScale_ square (dithered per
  // screen pixel, so flat colours stay flat and gradients stay smooth).
  int onShowBlockScaled(JPEGDRAW* d) {
    const int k = showScale_;
    const int srcW = showW_ / k, srcH = showH_ / k;
    int used = d->iWidthUsed;
    if (d->x + used > srcW) used = srcW - d->x;
    int rows = d->iHeight;
    if (d->y + rows > srcH) rows = srcH - d->y;
    if (used <= 0 || rows <= 0) return 1;
    const uint32_t* px = reinterpret_cast<const uint32_t*>(d->pPixels);
    const int x0 = showX_ + d->x * k;
    const int c0 = x0 < 0 ? -x0 : 0;
    const int c1 = x0 + used * k > W_ ? W_ - x0 : used * k;
    if (c1 <= c0) return 1;
    for (int r = 0; r < rows; ++r) {
      const uint32_t* src = px + r * d->iWidth;
      for (int sy = 0; sy < k; ++sy) {
        const int y = showY_ + (d->y + r) * k + sy;
        if (y < 0 || y >= H_) continue;
        for (int c = c0; c < c1; ++c) {
          const uint32_t p = src[c / k];  // 0xAABBGGRR
          rowBuf_[c - c0] = tonePx(p & 0xFF, (p >> 8) & 0xFF, (p >> 16) & 0xFF, x0 + c, y);
        }
        tft_.pushImage(x0 + c0, y, c1 - c0, 1, rowBuf_);
      }
    }
    return 1;
  }

  int onJpegBlock(JPEGDRAW* d) {
    const int w = imgW_;
    int used = d->iWidthUsed;
    if (d->x + used > w) used = w - d->x;
    int rows = d->iHeight;
    if (rows > kBandRows) rows = kBandRows;
    if (d->y != bandY0_ || used <= 0) return 1;  // never happens with baseline JPEGs
    const uint32_t* px = reinterpret_cast<const uint32_t*>(d->pPixels);
    for (int j = 0; j < rows; ++j) {
      uint8_t* dst = band_ + (static_cast<size_t>(1 + j) * w + d->x) * 3;
      const uint32_t* src = px + j * d->iWidth;
      for (int i = 0; i < used; ++i) {
        // JPEGDEC's RGB8888 is 0xAABBGGRR: red in the low byte (JPEGPixelRGB in jpeg.inl).
        const uint32_t p = src[i];
        dst[0] = static_cast<uint8_t>(p);        // R
        dst[1] = static_cast<uint8_t>(p >> 8);   // G
        dst[2] = static_cast<uint8_t>(p >> 16);  // B
        dst += 3;
      }
    }
    if (d->x + used >= w) {  // the strip is complete
      const int last = bandY0_ + rows - 1;
      for (int i = 0; i < nRes_; ++i) emitRows(res_[i], last);
      memcpy(band_, band_ + static_cast<size_t>(rows) * w * 3, static_cast<size_t>(w) * 3);
      bandY0_ += rows;
    }
    return 1;
  }

  void emitRows(Resampler& rs, int lastRow) {
    const int w = imgW_, h = imgH_;
    const int32_t maxX = static_cast<int32_t>(w - 1) << 16, maxY = static_cast<int32_t>(h - 1) << 16;
    while (rs.next < rs.d) {
      int32_t fy = static_cast<int32_t>((2 * rs.next + 1) * rs.stepY / 2) - 32768;
      fy = fy < 0 ? 0 : (fy > maxY ? maxY : fy);
      const int y0 = fy >> 16, y1 = y0 + 1 < h ? y0 + 1 : y0;
      if (y1 > lastRow) return;
      const int wy = (fy >> 8) & 0xFF;
      const uint8_t* r0 = band_ + static_cast<size_t>(y0 - bandY0_ + 1) * w * 3;
      const uint8_t* r1 = band_ + static_cast<size_t>(y1 - bandY0_ + 1) * w * 3;
      int32_t fx = rs.stepX / 2 - 32768;
      for (int c = 0; c < rs.d; ++c, fx += rs.stepX) {
        const int32_t p = fx < 0 ? 0 : (fx > maxX ? maxX : fx);
        const int x0 = p >> 16, x1 = x0 + 1 < w ? x0 + 1 : x0;
        const int wx = (p >> 8) & 0xFF;
        for (int k = 0; k < 3; ++k) {
          const int a = r0[x0 * 3 + k], b = r0[x1 * 3 + k], c0 = r1[x0 * 3 + k], c1 = r1[x1 * 3 + k];
          const int top = a * 256 + (b - a) * wx, bot = c0 * 256 + (c1 - c0) * wx;
          rgbRow_[3 * c + k] = static_cast<uint8_t>((top * 256 + (bot - top) * wy) >> 16);
        }
      }
      if (rs.toMotion) {
        toneRow(rgbRow_, rs.d, scr_.x, scr_.y + rs.next, coverBuf_);
        motion_.captureRow(rs.next, coverBuf_);
      } else if (rs.toCopy) {
        uint16_t* out = copy_ + rs.next * L_.P;
        const Frame& f = copyFrame_;
        toneRow(rgbRow_, rs.d, f.x, f.y + rs.next, out);
      } else {
        screenRow(rs.next, rgbRow_);
      }
      ++rs.next;
    }
  }

  // One decoded cover row to the screen, with anti-aliased corners over background + shadow.
  void screenRow(int r, const uint8_t* rgb) {
    const Frame& f = scr_;
    const int y = f.y + r;
    if (y < clip_.y || y >= clip_.y + clip_.h) return;
    int x0 = f.x > clip_.x ? f.x : clip_.x;
    int x1 = f.x + f.d < clip_.x + clip_.w ? f.x + f.d : clip_.x + clip_.w;
    if (x1 <= x0) return;
    for (int x = x0; x < x1; ++x) {
      const int c = x - f.x;
      uint16_t px = tonePx(rgb[3 * c], rgb[3 * c + 1], rgb[3 * c + 2], x, y);
      const uint8_t cov = coverage(f.d, r, c);
      if (cov != 255) {
        const uint16_t bg = bgPx(x, y, shadowAt(x, y));
        px = cov ? blend565(px, bg, cov) : bg;
      }
      rowBuf_[x - x0] = px;
    }
    tft_.pushImage(x0, y, x1 - x0, 1, rowBuf_);
  }

  // Dominant colour from a 1/8-scale decode (DC coefficients only: very fast).
  struct ColourSum {
    float r = 0, g = 0, b = 0, w = 0, ar = 0, ag = 0, ab = 0;
    int n = 0;
  };

  static int jpegSumCb(JPEGDRAW* d) {
    ColourSum& s = *static_cast<ColourSum*>(d->pUser);
    for (int j = 0; j < d->iHeight; ++j) {
      for (int i = 0; i < d->iWidthUsed; ++i) {
        const uint16_t c = d->pPixels[j * d->iWidth + i];
        const float r = ((c >> 11) & 0x1F) * 255.0f / 31, g = ((c >> 5) & 0x3F) * 255.0f / 63,
                    b = (c & 0x1F) * 255.0f / 31;
        s.ar += r;
        s.ag += g;
        s.ab += b;
        ++s.n;
        const float mx = fmaxf(r, fmaxf(g, b)), mn = fminf(r, fminf(g, b));
        const float v = mx / 255.0f, sat = mx > 0 ? (mx - mn) / mx : 0;
        float w = sat * sat * v + 0.02f;  // vivid colours dominate, greys barely count
        if (v < 0.12f) w *= 0.15f;        // ignore near-black borders
        s.r += r * w;
        s.g += g * w;
        s.b += b * w;
        s.w += w;
      }
    }
    return 1;
  }

  RGB dominantColor() {
    if (jpeg_ == nullptr) return nptui::kNeutral;
    ColourSum sum;
    if (jpeg_->openRAM(const_cast<uint8_t*>(art_.data), static_cast<int>(art_.length), jpegSumCb)) {
      jpeg_->setUserPointer(&sum);
      jpeg_->setPixelType(RGB565_LITTLE_ENDIAN);
      jpeg_->decode(0, 0, JPEG_SCALE_EIGHTH);
      jpeg_->close();
    }
    if (sum.n == 0 || sum.w <= 0.0f) return nptui::kNeutral;
    const RGB vivid = {sum.r / sum.w, sum.g / sum.w, sum.b / sum.w};
    const RGB avg = {sum.ar / sum.n, sum.ag / sum.n, sum.ab / sum.n};
    return mix(avg, vivid, 0.75f);
  }

  // ---------------------------------------------------------------------------
  // Full redraw and the pause / play animation
  // ---------------------------------------------------------------------------
  void drawAll() {
    motionOff();
    if (!canDraw()) return;
    if (lyricsFull()) {
      anim_.active = false;
      drawLyricsScreen();
      return;
    }
    anim_.active = false;
    shownScale_ = targetScale();
    const Frame f = frameFor(static_cast<int>(L_.S * shownScale_ + 0.5f));
    // Background + shadow + (unless it is decoded) the cover; then text; the slow JPEG last.
    const Src src = beginFrame(f, L_.stage, true);
    tft_.startWrite();
    fillBgOutsideStage();
    tft_.endWrite();
    for (Line& l : lines_) l.dirty = true;
    renderLines(true);
    barFill_ = -1;
    drawProgress(true);
    finishFrame(f, src);
    shown_ = f;
    if (lyricsBeside() && screen_ == Screen::NowPlaying && hasTrack_) {
      lyReload();
      lyRenderBox(true);
    }
  }

  void fillBgOutsideStage() {
    Rect ex[5];
    int n = 0;
    ex[n++] = L_.stage;
    for (const Line& l : lines_) {
      const Rect r = {l.x, l.y, l.w, l.h};
      ex[n++] = r;
    }
    if (showProgress_ && screen_ == Screen::NowPlaying && hasTrack_) {
      const Rect r = {L_.textX, L_.progY, L_.textW, 2};
      ex[n++] = r;
    }
    if (lyricsBeside() && screen_ == Screen::NowPlaying && hasTrack_ && lyBandW_ > 0) ex[n++] = L_.lyrics;
    for (int y = 0; y < H_; ++y) {
      int x0s[5], x1s[5], k = 0;
      for (int i = 0; i < n; ++i) {
        const Rect& r = ex[i];
        if (r.w <= 0 || y < r.y || y >= r.y + r.h) continue;
        int j = k++;  // insertion sort by x
        while (j > 0 && x0s[j - 1] > r.x) {
          x0s[j] = x0s[j - 1];
          x1s[j] = x1s[j - 1];
          --j;
        }
        x0s[j] = r.x;
        x1s[j] = r.x + r.w;
      }
      int x = 0;
      for (int i = 0; i < k; ++i) {
        pushBgSpan(y, x, x0s[i], false);
        if (x1s[i] > x) x = x1s[i];
      }
      pushBgSpan(y, x, W_, false);
    }
  }

  void startAnimation(float to) {
    anim_.active = true;
    anim_.from = shownScale_;
    anim_.to = to;
    anim_.start = millis();
    anim_.dur = to > shownScale_ ? kGrowMs : kShrinkMs;
  }

  static float easeOutCubic(float t) {
    const float u = 1.0f - t;
    return 1.0f - u * u * u;
  }
  static float easeOutBack(float t) {  // ~10% overshoot of the distance: a gentle spring
    const float c1 = 1.70158f, c3 = c1 + 1.0f, u = t - 1.0f;
    return 1.0f + c3 * u * u * u + c1 * u * u;
  }

  void stepAnimation(uint32_t now) {
    const float t = static_cast<float>(now - anim_.start) / anim_.dur;
    if (t >= 1.0f) {  // final frame: sharp (full-size decode / exact copy)
      anim_.active = false;
      drawScaled(anim_.to, true);
      return;
    }
    const float e = anim_.to > anim_.from ? easeOutBack(t) : easeOutCubic(t);
    drawScaled(anim_.from + (anim_.to - anim_.from) * e, false);
  }

  void drawScaled(float s, bool sharp) {
    int d = static_cast<int>(L_.S * s + 0.5f);
    if (d > kMaxCover) d = kMaxCover;
    if (d < 8) d = 8;
    if (!sharp && d == shown_.d) return;
    const Frame f = frameFor(d);
    // Only what changes: the old and new cover + shadow (both centred on the same point).
    const Rect area = unite(extents(shown_), extents(f));
    const Src src = beginFrame(f, area, sharp);
    finishFrame(f, src);
    shown_ = f;
    shownScale_ = s;
  }

  // ---------------------------------------------------------------------------
  // Text lines (sprites with a dithered background; marquee when too long)
  // ---------------------------------------------------------------------------
  void setLineText(int i, const char* s) {
    Line& l = lines_[i];
    char clean[sizeof l.text];
    displayText(s, clean, sizeof clean);
    if (strcmp(l.text, clean) == 0) return;
    memcpy(l.text, clean, sizeof clean);
    l.dirty = true;
    l.since = millis();
    if (l.spr != nullptr && fontsLoaded_) l.textW = l.spr->textWidth(l.text);
  }

  void setWaitingTitle(uint32_t step) {
    char buf[32];
    const char* base = "Waiting for phone";
    if (fontsLoaded_ && !lyricsFull() && titleSpr_.textWidth("Waiting for phone...") > L_.textW) base = "Waiting";
    if (lyricsFull()) step = 0;  // the full-screen message is static
    snprintf(buf, sizeof buf, "%s%.*s", base, static_cast<int>(step % 4), "...");
    setLineText(0, buf);
    if (canDraw() && !lyricsFull()) renderLines(false);
  }

  void resetTrack(const char* title, const char* subtitle) {
    forgetArt();
    copyValid_ = false;
    cover_ = Cover::Placeholder;
    hasTrack_ = false;
    trackId_ = 0;
    durationMs_ = 0;
    positionMs_ = 0;
    playing_ = false;
    artStaleSince_ = 0;
    setTheme(nptui::kNeutral, false);
    setLineText(0, title);
    setLineText(1, subtitle);
  }

  void renderLines(bool force) {
    if (!spritesOk_ || !canDraw() || lyricsFull()) return;
    const uint32_t now = millis();
    for (int i = 0; i < 2; ++i) {
      Line& l = lines_[i];
      const bool scroll = l.textW > l.w;
      int offset = 0;
      if (scroll) {
        const uint32_t el = now - l.since;
        if (el > kMarqueePauseMs) {
          offset = static_cast<int>((el - kMarqueePauseMs) * kMarqueePxPerS / 1000);
          if (offset >= l.textW + kMarqueeGap) {  // one lap done: rest, then go again
            l.since = now;
            offset = 0;
          }
        }
      }
      if (!force && !l.dirty && offset == l.shown) continue;
      renderLine(l, i == 0 ? 1.0f : 0.60f, offset, scroll);
      l.shown = offset;
      l.dirty = false;
    }
  }

  void fillSpriteBg(const Line& l) {
    waitDma();
    uint16_t* p = spriteBuffer(*l.spr);
    for (int r = 0; r < l.h; ++r) {
      for (int c = 0; c < l.w; ++c) {
        const uint16_t v = bgPx(l.x + c, l.y + r, 0);
        p[r * l.w + c] = static_cast<uint16_t>((v >> 8) | (v << 8));
      }
    }
  }

  void renderLine(Line& l, float alpha, int offset, bool scroll) {
    Sprite& s = *l.spr;
    fillSpriteBg(l);
    s.setTextDatum(0);  // top left (same value in TFT_eSPI and LovyanGFX)
    s.setTextColor(tint(l.y + l.h / 2, nptui::kWhite, alpha));  // one colour: blends with the sprite
    const int ty = 1;
    if (!scroll) {
      s.drawString(l.text, 0, ty);
    } else {
      for (int copy = 0; copy < 2; ++copy) {
        const int x = -offset + copy * (l.textW + kMarqueeGap);
        if (x >= l.w) break;
        s.drawString(l.text, x, ty);
      }
      // fade the edges so the text slides in / out softly
      const int fade = 12;
      const bool leftFade = offset > 0;
      uint16_t* p = spriteBuffer(s);
      auto fadePx = [this, p, &l](int x, int r, uint8_t a) {
        uint16_t& px = p[r * l.w + x];
        const uint16_t v = blend565(bgPx(l.x + x, l.y + r, 0), static_cast<uint16_t>((px >> 8) | (px << 8)), a);
        px = static_cast<uint16_t>((v >> 8) | (v << 8));
      };
      for (int k = 0; k < fade; ++k) {
        const uint8_t a = static_cast<uint8_t>(255 - (k * 255) / fade);
        for (int r = 0; r < l.h; ++r) {
          if (leftFade) fadePx(k, r, a);
          fadePx(l.w - 1 - k, r, a);
        }
      }
    }
    s.pushSprite(l.x, l.y);
  }

  // ---------------------------------------------------------------------------
  // Progress hairline (SHOW_PROGRESS)
  // ---------------------------------------------------------------------------
  void drawProgress(bool full) {
    if (!showProgress_ || screen_ != Screen::NowPlaying || !hasTrack_ || !canDraw() || lyricsFull()) return;
    float p = 0;
    if (hasTrack_ && durationMs_ != 0) p = static_cast<float>(positionMs_) / durationMs_;
    p = p < 0 ? 0 : (p > 1 ? 1 : p);
    const int fill = static_cast<int>(p * L_.textW + 0.5f);
    const uint16_t trackC = tint(L_.progY, nptui::kWhite, 0.16f), fillC = tint(L_.progY, nptui::kWhite, 0.70f);
    if (full || barFill_ < 0) {
      tft_.fillRect(L_.textX, L_.progY, L_.textW, 2, trackC);
      if (fill > 0) tft_.fillRect(L_.textX, L_.progY, fill, 2, fillC);
    } else if (fill > barFill_) {
      tft_.fillRect(L_.textX + barFill_, L_.progY, fill - barFill_, 2, fillC);
    } else if (fill < barFill_) {
      tft_.fillRect(L_.textX + fill, L_.progY, barFill_ - fill, 2, trackC);
    }
    barFill_ = fill;
  }

  // ---------------------------------------------------------------------------
  // Test pattern (Serial "t")
  // ---------------------------------------------------------------------------
  void drawTestPattern() {
    for (int y = 0; y < H_; ++y) bgR_[y] = bgG_[y] = bgB_[y] = 0;  // black surround
    const bool land = W_ > H_;
    int dt = land ? H_ - 64 : H_ - 180;  // cover size
    if (land && dt > W_ * 45 / 100) dt = W_ * 45 / 100;
    const int patW = land ? W_ - dt - 16 : W_;
    const int hSteps = 34, hRamp = 26, hCol = 16, hBars = 30;
    const RGB bars[8] = {{255, 255, 255}, {255, 255, 0}, {0, 255, 255}, {0, 255, 0},
                         {255, 0, 255},   {255, 0, 0},   {0, 0, 255},   {0, 0, 0}};
    tft_.startWrite();
    for (int y = 0; y < H_; ++y) {
      const int py = land ? y - 12 : y;
      for (int x = 0; x < W_; ++x) {
        int r = 0, g = 0, b = 0;
        if (x < patW && py >= 0) {
          const int v = x * 255 / (patW - 1);
          if (py < hSteps) {
            r = g = b = (x * 16 / patW) * 17;  // 16 steps
          } else if (py < hSteps + hRamp) {
            r = g = b = v;
          } else if (py < hSteps + hRamp + 3 * hCol) {
            const int ch = (py - hSteps - hRamp) / hCol;
            r = ch == 0 ? v : 0;
            g = ch == 1 ? v : 0;
            b = ch == 2 ? v : 0;
          } else if (py < hSteps + hRamp + 3 * hCol + hBars) {
            const RGB& c = bars[x * 8 / patW];
            r = static_cast<int>(c.r);
            g = static_cast<int>(c.g);
            b = static_cast<int>(c.b);
          }
        }
        rowBuf_[x] = tonePx(r, g, b, x, y);
      }
      tft_.pushImage(0, y, W_, 1, rowBuf_);
    }
    tft_.endWrite();
    const int capY = land ? H_ - 30 : hSteps + hRamp + 3 * hCol + hBars + 4;
    drawText(InterRegular16, caption_, W_ / 2, capY, tft_.color565(255, 255, 255), 0);
    // the current cover, sharp, at a size that fits
    Frame f;
    f.d = dt;
    f.x = land ? patW + 8 : (W_ - dt) / 2;
    f.y = land ? 12 : H_ - dt - 8;
    f.r = (dt * 45 + 500) / 1000;
    f.off = 0;
    f.blur = 4;
    f.alpha = 0;
    prepareFrame(f);
    clip_ = {0, 0, W_, H_};
    const Rect area = {f.x, f.y, f.d, f.d};
    Src src = Src::Procedural;
    if (cover_ == Cover::Art) src = canDecode() ? Src::Decode : (copyValid_ ? Src::CopyScaled : Src::Procedural);
    if (src == Src::Decode) {
      scr_ = f;
      if (decodeArt(&f, false)) return;
      src = Src::Procedural;
    }
    tft_.startWrite();
    composeRows(f, area, src);
    tft_.endWrite();
  }

  // Centred anti-aliased text straight on the screen (font loaded only for this call).
  void drawText(const uint8_t* font, const char* text, int cx, int y, uint16_t color, uint16_t bg) {
    char clean[96];
    displayText(text, clean, sizeof clean);
    useFont(tft_, font);
    tft_.setTextDatum(1);  // top centre
    tft_.setTextColor(color, bg);
    tft_.drawString(clean, cx, y);
    nptui::FontOps<Gfx>::done(tft_);
  }


  // ---------------------------------------------------------------------------
  // Sprites for the current view: the two text lines (now playing) and/or the lyrics strip.
  //
  // LovyanGFX (sprites that take an outside buffer): all three live in one block, arena_, taken
  // once in begin() (before Bluetooth) and big enough for every layout. Switching views (the
  // phone switches Album <-> Lyrics by itself, often on every song) only re-carves it: nothing is
  // freed or allocated, so the heap can't get chopped up and the lyrics strip always has its RAM.
  //
  // TFT_eSPI, or no arena: each sprite is allocated for the view, the old ones freed first. The
  // full-screen lyrics strip then tries 32, 16 and 8 rows (a thinner strip only draws in more
  // passes), and lyricsStarved() tells the app when even that failed (it frees the cover copy).
  // ---------------------------------------------------------------------------
  void applySprites() {
    waitDma();  // (a sprite's last push may still be reading the memory)
    const bool text = !lyricsFull();
    const int bandW = L_.lyrics.w > 0 ? L_.lyrics.w : 0;
    for (int i = 0; i < 2; ++i) {
      Line& l = lines_[i];
      l.spr = i == 0 ? &titleSpr_ : &bodySpr_;
      l.x = L_.textX;
      l.w = L_.textW;
      l.y = L_.lineY[i];
      l.h = L_.lineH[i];
      l.dirty = true;
      l.shown = -1;
    }
    if (!(kArenaSprites && arenaSprites(text, bandW))) ownSprites(text, bandW);
    spritesOk_ = !text || textSprW_ != 0;
    if (lyBandW_ > 0) {  // row heights of the lyrics fonts
      for (int f = 0; f < 2; ++f) {
        useFont(lyBand_, lyFont(f));
        lyLh_[f] = lyBand_.fontHeight() + 1;
      }
      for (int f = 0; f < kKFonts; ++f) {
        useFont(lyBand_, kFont(f));
        kFh_[f] = lyBand_.fontHeight();
      }
      useFont(lyBand_, lyFont(1));
      lyFontLoaded_ = 2;
      lyFontPtr_ = lyFont(1);
    }
  }

  static uint32_t align4(uint32_t n) { return (n + 3u) & ~3u; }
  int fullStripRows() const { return kKStrip; }
  // Sprite bytes the current layout needs (L_): the two text lines and/or the lyrics strip.
  uint32_t layoutSpriteBytes() const {
    uint32_t n = 0;
    if (!lyricsFull() && L_.textW > 0)
      n += align4(static_cast<uint32_t>(L_.textW) * L_.lineH[0] * 2) + align4(static_cast<uint32_t>(L_.textW) * L_.lineH[1] * 2);
    if (L_.lyrics.w > 0)
      n += align4(static_cast<uint32_t>(L_.lyrics.w) * (lyricsFull() ? fullStripRows() : kLyBandH) * 2);
    return n;
  }
  // The biggest of every view (now playing with lyrics beside, full-screen lyrics) in both
  // orientations: the arena's size.
  uint32_t arenaBytesNeeded() {
    const int w = W_, h = H_;
    const uint8_t m = mode_, f = flags_;
    uint32_t need = 0;
    for (int o = 0; o < 2; ++o) {
      const int pw = o == 0 ? w : h, ph = o == 0 ? h : w;
      W_ = pw < kMaxW ? pw : kMaxW;
      H_ = ph < kMaxH ? ph : kMaxH;
      for (int md = 0; md < 2; ++md) {
        mode_ = static_cast<uint8_t>(md);
        flags_ = static_cast<uint8_t>(f | 1);
        computeLayout();
        const uint32_t n = layoutSpriteBytes();
        if (n > need) need = n;
      }
    }
    W_ = w;
    H_ = h;
    mode_ = m;
    flags_ = f;
    computeLayout();
    return need;
  }
  void allocArena() {
    if (!kArenaSprites || arena_ != nullptr) return;
    const uint32_t need = arenaBytesNeeded();
    arena_ = static_cast<uint8_t*>(malloc(need));
    arenaCap_ = arena_ != nullptr ? need : 0;
  }
  void detachSprites() {
    titleSpr_.deleteSprite();  // (an outside buffer is only let go, not freed)
    bodySpr_.deleteSprite();
    lyBand_.deleteSprite();
    textSprW_ = 0;
    lyBandW_ = 0;
  }
  // Carves the sprites for this view out of arena_. False: no arena (the caller allocates).
  bool arenaSprites(bool text, int bandW) {
    if (arena_ == nullptr) return false;
    const uint32_t need = layoutSpriteBytes();
    if (need > arenaCap_) {  // (not expected: arenaBytesNeeded() covers every view) grow it
      detachSprites();
      free(arena_);
      arena_ = static_cast<uint8_t*>(malloc(need));
      arenaCap_ = arena_ != nullptr ? need : 0;
      if (arena_ == nullptr) return false;
    }
    detachSprites();
    uint8_t* p = arena_;
    if (text && L_.textW > 0) {
      titleSpr_.setColorDepth(16);
      bodySpr_.setColorDepth(16);
      setSpriteBuffer(titleSpr_, p, L_.textW, L_.lineH[0]);
      p += align4(static_cast<uint32_t>(L_.textW) * L_.lineH[0] * 2);
      setSpriteBuffer(bodySpr_, p, L_.textW, L_.lineH[1]);
      p += align4(static_cast<uint32_t>(L_.textW) * L_.lineH[1] * 2);
      textSprW_ = L_.textW;
    }
    if (bandW > 0) {
      lyBand_.setColorDepth(16);
      lyBandH_ = lyricsFull() ? fullStripRows() : kLyBandH;
      setSpriteBuffer(lyBand_, p, bandW, lyBandH_);
      lyBandW_ = bandW;
    }
    return true;
  }
  // Without an arena: free what this view doesn't use, then allocate what it does.
  void ownSprites(bool text, int bandW) {
    if (textSprW_ != 0 && (!text || textSprW_ != L_.textW)) {
      titleSpr_.deleteSprite();
      bodySpr_.deleteSprite();
      textSprW_ = 0;
    }
    if (lyBandW_ != 0 && lyBandW_ != bandW) {
      lyBand_.deleteSprite();
      lyBandW_ = 0;
    }
    if (text && textSprW_ == 0) {
      const bool ok = titleSpr_.createSprite(L_.textW, L_.lineH[0]) != nullptr &&
                      bodySpr_.createSprite(L_.textW, L_.lineH[1]) != nullptr;
      textSprW_ = ok ? L_.textW : 0;
    }
    if (bandW > 0 && lyBandW_ == 0) {
      lyBand_.setColorDepth(16);
      if (lyricsFull()) {
        static const int kRows[3] = {kKStrip, 16, 8};
        for (int i = 0; i < 3 && lyBandW_ == 0; ++i) {
          lyBandH_ = kRows[i];
          if (lyBand_.createSprite(bandW, lyBandH_) != nullptr) lyBandW_ = bandW;
        }
      } else {
        lyBandH_ = kLyBandH;
        if (lyBand_.createSprite(bandW, lyBandH_) != nullptr) lyBandW_ = bandW;
      }
    }
  }

  // ---------------------------------------------------------------------------
  // Lyrics view (v1.1). Lines are word-wrapped once into a small cache around the current
  // line; each frame lays the cached lines out for the current line (and, while a transition
  // runs, for the next one) and interpolates position, size (a cross-fade between the small
  // and the big font) and brightness. The area is drawn in horizontal strips through one
  // sprite (lyBand_), so no full-screen buffer is needed.
  // ---------------------------------------------------------------------------
  static constexpr int kLyBandH = 24;
  static constexpr int kLyCache = 12;
  static constexpr int kLyMaxRows = 4;
  static constexpr int kLyTextCap = 128;
  static constexpr uint32_t kLyScrollMs = 520;

  struct LyLine {
    int index = -100;  // lyrics line index (-1 = intro before the first line), -100 = unused
    char text[kLyTextCap] = {};
    uint8_t rows[2] = {0, 0};                 // per font (0 small, 1 big)
    uint8_t brk[2][kLyMaxRows + 1] = {};      // row start offsets, brk[f][rows] = end
    bool more[2] = {false, false};            // text didn't fit kLyMaxRows rows
  };

  struct LyPos {
    float y, e, b;  // block centre, emphasis (0 small .. 1 big), brightness 0..1
  };

  const uint8_t* lyFont(int big) const {
    (void)big;
    return InterRegular16;  // landscape column: one size, brightness only
  }

  void lyLoadFont(int f) { lyLoadFontPtr(lyFont(f)); }
  void lyLoadFontPtr(const uint8_t* font) {
    if (lyFontPtr_ == font) return;
    useFont(lyBand_, font);
    lyFontPtr_ = font;
  }

  void lyInvalidate() {
    for (LyLine& l : lyCache_) l.index = -100;
    lyVersion_ = 0xFFFFFFFFu;
    lyCur_ = -2;
    lyAnim_ = false;
  }

  // Reads the lyrics state; returns true when lines can be shown.
  bool lyReload() {
    lyCount_ = 0;
    lyState_ = MusicLinkLyricsInfo::State::None;
    if (lySrc_ == nullptr) return false;
    const MusicLinkLyricsInfo li = lySrc_->info();
    if (li.version != lyVersion_) {
      for (LyLine& l : lyCache_) l.index = -100;
      lyVersion_ = li.version;
      lyCur_ = -2;
      lyAnim_ = false;
    }
    lyState_ = li.state;
    lySynced_ = li.synced;
    if (li.trackId == trackId_ &&
        (li.state == MusicLinkLyricsInfo::State::Ready || li.state == MusicLinkLyricsInfo::State::Loading)) {
      lyCount_ = li.lineCount;
    }
    return lyCount_ > 0;
  }

  int lyTarget(uint32_t positionMs) const {
    if (lyCount_ == 0) return -1;
    if (lySynced_) {
      int i = lySrc_->lineAt(positionMs);
      return i >= lyCount_ ? lyCount_ - 1 : i;
    }
    // unsynced: walk through the lines at an even pace over the track
    const uint32_t dur = durationMs_ != 0 ? durationMs_ : static_cast<uint32_t>(lyCount_) * 4000u;
    int i = static_cast<int>(static_cast<uint64_t>(positionMs) * static_cast<uint64_t>(lyCount_) / dur);
    return i >= lyCount_ ? lyCount_ - 1 : i;
  }

  // Greedy word wrap of `t` into rows no wider than `w` with the font loaded in lyBand_.
  void lyWrap(LyLine& l, int f, int w) {
    char tmp[kLyTextCap];
    const char* t = l.text;
    const int len = static_cast<int>(strlen(t));
    int pos = 0, rows = 0;
    auto widthOf = [&](int a, int b) -> int {
      memcpy(tmp, t + a, static_cast<size_t>(b - a));
      tmp[b - a] = '\0';
      return lyBand_.textWidth(tmp);
    };
    while (pos < len && rows < kLyMaxRows) {
      while (pos < len && t[pos] == ' ') ++pos;
      if (pos >= len) break;
      int end = pos;
      int scan = pos;
      while (scan < len) {  // add words while they fit
        int j = scan;
        while (j < len && t[j] == ' ') ++j;
        while (j < len && t[j] != ' ') ++j;
        if (widthOf(pos, j) > w) break;
        end = j;
        scan = j;
      }
      if (end == pos) {  // one word wider than the row: cut it on a code point
        int j = pos + 1;
        while (j < len) {
          int k = j + 1;
          while (k < len && (static_cast<uint8_t>(t[k]) & 0xC0u) == 0x80u) ++k;
          if (widthOf(pos, k) > w) break;
          j = k;
        }
        while (j < len && (static_cast<uint8_t>(t[j]) & 0xC0u) == 0x80u) ++j;
        end = j;
      }
      l.brk[f][rows++] = static_cast<uint8_t>(pos);
      pos = end;
    }
    l.rows[f] = static_cast<uint8_t>(rows);
    l.brk[f][rows] = static_cast<uint8_t>(pos);
    while (pos < len && t[pos] == ' ') ++pos;
    l.more[f] = pos < len;
  }

  // Makes sure lines lo..hi are cached (wrapped for both fonts).
  void lyEnsure(int lo, int hi) {
    if (lo < (lySynced_ ? -1 : 0)) lo = lySynced_ ? -1 : 0;
    if (hi > lyCount_ - 1) hi = lyCount_ - 1;
    bool need[kLyCache] = {};
    bool any = false;
    for (int i = lo; i <= hi; ++i) {
      if (lySlot(i) >= 0) continue;
      int slot = -1;  // a free slot, else the one farthest from the window
      int far = -1;
      for (int k = 0; k < kLyCache; ++k) {
        const int idx = lyCache_[k].index;
        if (idx == -100) {
          slot = k;
          break;
        }
        const int dist = idx < lo ? lo - idx : (idx > hi ? idx - hi : 0);
        if (dist > far) {
          far = dist;
          slot = k;
        }
      }
      if (slot < 0 || (far == 0 && lyCache_[slot].index != -100)) break;  // window too big
      LyLine& l = lyCache_[slot];
      l.index = i;
      l.text[0] = '\0';
      if (i >= 0) {
        char raw[kLyTextCap];
        if (lySrc_->line(i, raw, sizeof raw)) displayText(raw, l.text, sizeof l.text);
      }
      need[slot] = true;
      any = true;
    }
    if (!any) return;
    for (int f = 0; f < 2; ++f) {
      lyLoadFont(f);
      const int w = L_.lyrics.w;
      for (int k = 0; k < kLyCache; ++k)
        if (need[k]) lyWrap(lyCache_[k], f, w);
    }
  }

  int lySlot(int index) const {
    for (int k = 0; k < kLyCache; ++k)
      if (lyCache_[k].index == index) return k;
    return -1;
  }

  float lyHeight(const LyLine& l, bool current) const {
    if (l.text[0] == '\0') return current ? static_cast<float>(lyLh_[1]) : lyLh_[0] * 0.5f;
    const int f = current ? 1 : 0;
    return static_cast<float>(l.rows[f] * lyLh_[f]);
  }

  // Layout with line `cur` highlighted: block centre, emphasis and brightness per cache slot.
  // (Landscape column: the current line at the top in white, the next one dim; lines above
  // and further below fade out as they slide.)
  void lyLayout(int cur, LyPos* out) const {
    const int cs = lySlot(cur);
    const float hc = cs >= 0 ? lyHeight(lyCache_[cs], true) : 0.0f;
    const float focus = L_.lyrics.y + 2.0f + hc / 2;
    const float gap = lyLh_[0] * 0.35f;
    for (int k = 0; k < kLyCache; ++k) out[k] = {-10000.0f, 0.0f, 0.0f};
    float top = focus, bottom = focus;
    if (cs >= 0) {
      const float h = hc;
      out[cs] = {focus, 1.0f, 1.0f};
      top = focus - h / 2;
      bottom = focus + h / 2;
    }
    for (int i = cur - 1, d = 1; i >= cur - kLyCache; --i, ++d) {  // upwards
      const int k = lySlot(i);
      if (k < 0) continue;
      const float h = lyHeight(lyCache_[k], false);
      top -= gap + h;
      out[k] = {top + h / 2, 0.0f, 0.0f};  // already sung: fades out upwards
    }
    for (int i = cur + 1, d = 1; i <= cur + kLyCache; ++i, ++d) {  // downwards
      const int k = lySlot(i);
      if (k < 0) continue;
      const float h = lyHeight(lyCache_[k], false);
      out[k] = {bottom + gap + h / 2, 0.0f, d == 1 ? 0.45f : (d == 2 ? 0.16f : 0.0f)};
      bottom += gap + h;
    }
  }

  static float easeInOut(float t) { return t < 0.5f ? 4 * t * t * t : 1 - powf(-2 * t + 2, 3) / 2; }

  uint16_t lyColour(float alpha, int y) const {
    alpha = alpha < 0 ? 0 : (alpha > 1 ? 1 : alpha);
    if (lyricsFull()) {
      const uint8_t v = static_cast<uint8_t>(alpha * 255.0f + 0.5f);
      return tft_.color565(v, v, v);
    }
    return tint(y, nptui::kWhite, alpha);
  }

  // Draws rows y0..y1 of the lyrics area (strip by strip) for the current animation state.
  void lyRender(int y0, int y1) {
    if (lyBandW_ == 0) return;
    const Rect& A = L_.lyrics;
    if (y0 < A.y) y0 = A.y;
    if (y1 > A.y + A.h) y1 = A.y + A.h;
    if (y1 <= y0) return;
    LyPos pos[kLyCache];
    bool anim = false;
    float t = 1.0f;
    if (lyCount_ > 0 && lyCur_ != -2) {
      lyLayout(lyAnim_ ? lyFrom_ : lyCur_, pos);
      if (lyAnim_) {
        t = easeInOut(lyT_);
        LyPos to[kLyCache];
        lyLayout(lyTo_, to);
        for (int k = 0; k < kLyCache; ++k) {
          if (pos[k].y < -9000.0f) pos[k] = {to[k].y, to[k].e, 0.0f};  // appears: fade in
          if (to[k].y < -9000.0f) to[k] = {pos[k].y, pos[k].e, 0.0f};  // leaves: fade out
          pos[k].y += (to[k].y - pos[k].y) * t;
          pos[k].e += (to[k].e - pos[k].e) * t;
          pos[k].b += (to[k].b - pos[k].b) * t;
        }
        anim = true;
      }
    } else {
      for (int k = 0; k < kLyCache; ++k) pos[k] = {-10000.0f, 0.0f, 0.0f};
    }
    (void)anim;
    const uint32_t now = millis();
    const float fadeZone = lyricsFull() ? 56.0f : 14.0f;
    const bool oneFont = lyFont(0) == lyFont(1);  // landscape: same size, brightness only
    char tmp[kLyTextCap + 4];
    tft_.startWrite();
    for (int top = y0; top < y1; top += kLyBandH) {
      waitDma();  // the previous strip may still be on its way to the panel
      uint16_t* buf = spriteBuffer(lyBand_);
      if (lyricsFull()) {
        memset(buf, 0, static_cast<size_t>(lyBandW_) * kLyBandH * 2);
      } else {
        for (int r = 0; r < kLyBandH; ++r) {
          const int y = top + r < H_ ? top + r : H_ - 1;
          for (int c = 0; c < lyBandW_; ++c) {
            const uint16_t v = bgPx(A.x + c, y, 0);
            buf[r * lyBandW_ + c] = static_cast<uint16_t>((v >> 8) | (v << 8));
          }
        }
      }
      lyBand_.setTextDatum(0);
      for (int f = oneFont ? 1 : 0; f < 2; ++f) {
        for (int k = 0; k < kLyCache; ++k) {
          const LyLine& l = lyCache_[k];
          if (l.index == -100 || pos[k].y < -9000.0f) continue;
          // size change = a short cross-fade between the small and the big rendering
          float e = (pos[k].e - 0.3f) / 0.4f;
          e = e < 0 ? 0 : (e > 1 ? 1 : e);
          e = e * e * (3 - 2 * e);
          const float alpha = oneFont ? pos[k].b : (f == 1 ? e : 1.0f - e) * pos[k].b;
          if (alpha < 0.03f) continue;
          const int lh = lyLh_[f];
          if (l.text[0] == '\0') {  // instrumental gap: three breathing dots, big font only
            if (f == 0 || pos[k].e < 0.25f) continue;
            const int rowY = static_cast<int>(pos[k].y - lh / 2.0f + 0.5f);
            if (rowY + lh <= top || rowY >= top + kLyBandH) continue;
            lyLoadFont(1);
            for (int d = 0; d < 3; ++d) {
              const float ph = (now % 1500u) / 1500.0f - d / 3.0f;
              const float pulse = 0.35f + 0.65f * (0.5f + 0.5f * cosf(ph * 6.2832f));
              lyBand_.setTextColor(lyColour(alpha * pulse, rowY + lh / 2));
              lyBand_.drawString("\xE2\x80\xA2", d * lh * 2 / 3, rowY - top);
            }
            continue;
          }
          const int rows = l.rows[f];
          const float blockTop = pos[k].y - rows * lh / 2.0f;
          for (int r = 0; r < rows; ++r) {
            const int rowY = static_cast<int>(blockTop + r * lh + 0.5f);
            if (rowY + lh <= top || rowY >= top + kLyBandH) continue;
            const float mid = rowY + lh / 2.0f;
            float edge = (mid - A.y) / fadeZone;
            const float edge2 = (A.y + A.h - mid) / fadeZone;
            if (edge2 < edge) edge = edge2;
            edge = edge < 0 ? 0 : (edge > 1 ? 1 : edge);
            edge *= edge;
            if (alpha * edge < 0.03f) continue;
            const int a = l.brk[f][r], b = l.brk[f][r + 1];
            int n = b - a;
            while (n > 0 && l.text[a + n - 1] == ' ') --n;
            memcpy(tmp, l.text + a, static_cast<size_t>(n));
            if (r == rows - 1 && l.more[f]) {
              memcpy(tmp + n, "\xE2\x80\xA6", 3);  // ...
              n += 3;
            }
            tmp[n] = '\0';
            lyLoadFont(f);
            lyBand_.setTextColor(lyColour(alpha * edge, rowY + lh / 2));
            lyBand_.drawString(tmp, 0, rowY - top);
          }
        }
      }
      lyBand_.pushSprite(A.x, top);
    }
    tft_.endWrite();
  }

  // Redraws the whole lyrics area (full = also refresh the line cache).
  void lyRenderBox(bool full) {
    if (lyBandW_ == 0) return;
    if (full && lyCount_ > 0) {
      const int cur = lyCur_ == -2 ? lyTarget(positionMs_) : lyCur_;
      lyCur_ = cur;
      lyEnsure(cur - 4, cur + 6);
    }
    lyRender(L_.lyrics.y, L_.lyrics.y + L_.lyrics.h);
  }

  // Per update(): follow the playback position, animate line changes, breathe the dots.
  void lyUpdate(uint32_t now, uint32_t positionMs) {
    if (lyBandW_ == 0 || lySrc_ == nullptr) return;
    const MusicLinkLyricsInfo li = lySrc_->info();
    if (li.version != lyVersion_) {  // new lines / other lyrics: re-read
      const bool had = lyCount_ > 0;
      const bool has = lyReload();
      if (lyricsFull() && (had != has || !has)) {  // message <-> lines, or another message
        drawAll();
        return;
      }
      lyRenderBox(true);
      return;
    }
    if (lyCount_ == 0) return;
    const int target = lyTarget(positionMs);
    if (lyAnim_) {
      if (now - lyLastFrame_ < 25) return;
      lyLastFrame_ = now;
      lyT_ = static_cast<float>(now - lyAnimStart_) / kLyScrollMs;
      if (lyT_ >= 1.0f) {
        lyAnim_ = false;
        lyCur_ = lyTo_;
      }
      lyRender(L_.lyrics.y, L_.lyrics.y + L_.lyrics.h);
      return;
    }
    if (target != lyCur_) {
      const int d = target - lyCur_;
      if (lyCur_ == -2 || d > 2 || d < -2) {  // first draw or a seek: no slide
        lyEnsure(target - 4, target + 6);  // around the destination only (the cache is small)
        lyCur_ = target;
        lyRender(L_.lyrics.y, L_.lyrics.y + L_.lyrics.h);
        return;
      }
      lyEnsure((target < lyCur_ ? target : lyCur_) - 4, (target > lyCur_ ? target : lyCur_) + 6);
      lyFrom_ = lyCur_;
      lyTo_ = target;
      lyAnim_ = true;
      lyAnimStart_ = now;
      lyLastFrame_ = now;
      lyT_ = 0.0f;
      return;
    }
    const int cs = lySlot(lyCur_);
    if (cs >= 0 && lyCache_[cs].text[0] == '\0' && now - lyLastFrame_ >= 80) {  // dots
      lyLastFrame_ = now;
      const int y = static_cast<int>(L_.lyrics.y + L_.lyrics.h * (lyricsFull() ? 0.40f : 0.30f));
      lyRender(y - lyLh_[1], y + lyLh_[1]);
    }
  }


  // ---------------------------------------------------------------------------
  // Full-screen "poster" lyrics (kinetic typography). The current line's words are packed into
  // a centred block whose rows each use the biggest Inter Bold size that fits the width (one of
  // three layouts per line: left stack, centred, one oversized key word). Words cascade in when
  // the line starts (rise + fade, slight overshoot), then light up one by one as they are sung
  // (the phone's sing times, else the time to the next line split by word length): the light
  // sweeps through the word being sung, karaoke style, until the next word starts (1.6.2). On a
  // line change the old block shrinks,
  // drifts up and fades. Instrumental gaps show breathing dots. Only the rows that change are
  // redrawn, in full-width strips through lyBand_.
  // ---------------------------------------------------------------------------
  static constexpr int kKMaxWords = 24;
  static constexpr int kKStrip = 32;
  static constexpr int kKFonts = 4;
  static constexpr int kKMaxDraw = 2 * kKMaxWords + 3;
  static constexpr uint32_t kKPopMs = 180, kKStaggerMs = 40, kKOutMs = 320, kKFrameMs = 30;
  // the karaoke sweep: at most this long through one word (then it waits, lit), the last word
  // 1.5 x the line's average word so far (within these limits), a soft edge this wide
  static constexpr uint32_t kKSweepMaxMs = 1500, kKLastMinMs = 250, kKLastMaxMs = 900;
  // 1.6.4: the sweep's light edge fades over kKSoftPx pixels and moves in 1/kKSub pixel steps, and
  // frames come every kKSweepFrameMs while a word is being swept (or a sung word dims after it).
  static constexpr int kKSoftPx = 14, kKSub = 16;
  static constexpr uint32_t kKSweepFrameMs = 16, kKDimMs = 300;
  static constexpr int16_t kKLitAll = 32767;

  static constexpr uint8_t kArtFont = 7;  // KDraw::font of a word drawn from the phone's picture
  struct KWord {
    uint8_t start, len;  // in KBlock::text
    uint8_t font;        // 0 Bold48, 1 Bold36, 2 Bold28, 3 SemiBold20
    int16_t x, y, w, h;  // top-left (screen), width and height
    uint16_t at;         // when it is sung, in 1/1000 of the line
  };
  struct KBlock {
    int index = -100;  // lyrics line (-1 = intro), -100 = none
    bool gap = false;  // instrumental: breathing dots
    char text[kLyTextCap] = {};
    KWord w[kKMaxWords] = {};
    uint8_t n = 0;
    uint32_t t0 = 0, t1 = 0;  // line start / next line start (ms)
    int16_t cx = 0, cy = 0;   // block centre
    uint8_t greyAtEnd[kKMaxWords] = {};
    // v1.6: the phone's picture of the line (nullptr = drawn here with our fonts). The words'
    // alpha pictures (bpp 4 or 2) follow each other; artOff: where each word's starts.
    const uint8_t* art = nullptr;
    uint8_t bpp = 0;
    uint32_t artOff[kKMaxWords] = {};
  };
  struct KDraw {
    int16_t x, y, w, h;
    uint8_t font, grey;  // grey: brightness x fade (the look on black)
    int8_t block, word;  // block 0 current, 1 old, 2 dots, 3 old dots
    uint8_t level, alpha;  // words: brightness (72 unsung .. 255 sung) and fade, apart (cover colours)
    // the karaoke sweep: the light's front edge, in 1/kKSub pixels from x. Fully lit up to
    // kKSoftPx before it, fading to unsung (72) at it, unsung after. It runs from 0 (all unsung)
    // to (w + kKSoftPx) * kKSub (all lit). kKLitAll: the whole word as above.
    int16_t lit = kKLitAll;
  };

  // v1.5: the cover's colours behind the poster lyrics. Each row's colour: the cover's main colour
  // at 36% brightness at the top, fading to 6% (and towards its second colour) at the bottom;
  // dithered (4x4 Bayer) so the dark gradient doesn't show bands on the 16-bit panel.
  void lyColBuild() {
    for (int y = 0; y < kMaxH; ++y) {
      const float t = H_ > 1 ? static_cast<float>(y) / (H_ - 1) : 0;
      lyColK_[y] = static_cast<uint8_t>(255.0f * (0.06f + 0.30f * powf(1 - (t > 1 ? 1 : t), 1.5f)));
    }
  }
  // Row y's colour in 1/16 of an 8-bit level (0..4080) for channel ch.
  int lyColRow16(int y, int ch) const {
    const int t = H_ > 1 ? y * 256 / (H_ - 1) : 0;
    const int k = lyColK_[y < kMaxH ? y : kMaxH - 1];
    const int v = lyColMain_[ch] * (256 - t) + lyColSecond_[ch] * 154 / 256 * t;  // (second at 60%)
    return v * k / 4096;  // (/256 for t, /256 for k, x16)
  }
  // Fills one sprite row (byte-swapped RGB565) with the gradient.
  void lyColFill(int y, uint16_t* out, int n) const {
    const int r = lyColRow16(y, 0) * 31 / 255, g = lyColRow16(y, 1) * 63 / 255, b = lyColRow16(y, 2) * 31 / 255;
    for (int x = 0; x < n; ++x) {
      const int d = nptui::kBayer[y & 3][x & 3];
      const uint16_t v = static_cast<uint16_t>(((r + d) >> 4) << 11 | ((g + d) >> 4) << 5 | ((b + d) >> 4));
      out[x] = static_cast<uint16_t>((v >> 8) | (v << 8));
    }
  }
  // A word's (or dot's) colour on the gradient: sung near-white, unsung a grey tinted with the
  // cover, faded towards the background at the word's middle.
  uint16_t lyColInk(const KDraw& d) const {
    const int yc = d.y + d.h / 2 < 0 ? 0 : (d.y + d.h / 2 >= H_ ? H_ - 1 : d.y + d.h / 2);
    int bg[3], ink[3];
    for (int c = 0; c < 3; ++c) bg[c] = lyColRow16(yc, c) / 16;
    int amount;  // 0..255: how much ink over the background
    if (d.block >= 2) {  // dots: the cover's colour, lightened
      for (int c = 0; c < 3; ++c) ink[c] = 255 + (lyColMain_[c] - 255) * 77 / 256;
      amount = d.grey;
    } else {
      static const int kUnsung[3] = {62, 62, 68};
      int t = (d.level - 72) * 256 / (255 - 72);
      t = t < 0 ? 0 : (t > 256 ? 256 : t);
      for (int c = 0; c < 3; ++c) {
        const int unsung = kUnsung[c] + (lyColMain_[c] - kUnsung[c]) * 72 / 256;  // (28% of the cover)
        const int sung = 255 + (lyColMain_[c] - 255) * 31 / 256;                    // (12%)
        ink[c] = unsung + (sung - unsung) * t / 256;
      }
      amount = d.alpha;
    }
    int out[3];
    for (int c = 0; c < 3; ++c) out[c] = bg[c] + (ink[c] - bg[c]) * amount / 255;
    return tft_.color565(static_cast<uint8_t>(out[0]), static_cast<uint8_t>(out[1]), static_cast<uint8_t>(out[2]));
  }


  static const uint8_t* kFont(int f) {
    return f == 0 ? InterBold48 : (f == 1 ? InterBold36 : (f == 2 ? InterBold28 : InterSemiBold20));
  }

  // Does font f have glyphs for all of t[0..n)? (48/36: ASCII + punctuation, 28: + Latin-1.)
  static bool kCovers(int f, const char* t, int n) {
    if (f >= 3) return true;
    for (int i = 0; i < n;) {
      const uint8_t c = static_cast<uint8_t>(t[i]);
      uint32_t cp = c;
      int len = 1;
      if (c >= 0xF0) {
        return false;
      } else if (c >= 0xE0 && i + 2 < n) {
        cp = ((c & 0x0Fu) << 12) | ((static_cast<uint8_t>(t[i + 1]) & 0x3Fu) << 6) | (static_cast<uint8_t>(t[i + 2]) & 0x3Fu);
        len = 3;
      } else if (c >= 0xC0 && i + 1 < n) {
        cp = ((c & 0x1Fu) << 6) | (static_cast<uint8_t>(t[i + 1]) & 0x3Fu);
        len = 2;
      }
      i += len;
      if (cp < 0x80) continue;
      if (cp == 0x2013 || cp == 0x2014 || cp == 0x2018 || cp == 0x2019 || cp == 0x201C || cp == 0x201D ||
          cp == 0x2022 || cp == 0x2026 || cp == 0x266A)
        continue;
      if (f == 2 && cp >= 0xA0 && cp <= 0xFF) continue;
      return false;
    }
    return true;
  }

  int kWidth(int f, const char* t, int n) {
    char tmp[kLyTextCap];
    memcpy(tmp, t, static_cast<size_t>(n));
    tmp[n] = '\0';
    lyLoadFontPtr(kFont(f));
    return lyBand_.textWidth(tmp);
  }
  int kRowH(int f) const { return kFh_[f] * (f == 3 ? 100 : 84) / 100; }  // tight poster leading

  // v1.6 drawn lyrics: while the full-screen lyrics show, the paused-cover copy (only the cover
  // view draws from it) is lent to the lyrics source for the phone's pictures of the lines.
  void lyArtLend() {
    if (motionMem_ != nullptr) motionOff();
    const bool want = lyricsFull() && !lent_ && lySrc_ != nullptr;
    if (!want) {
      lyArtReclaim();
    } else if (copyArt_ == nullptr && copy_ != nullptr) {
      copyArt_ = copy_;
      copy_ = nullptr;
      copyValid_ = false;
      artSrc_ = lySrc_;
      artSrc_->lendArtMemory(reinterpret_cast<uint8_t*>(copyArt_), copyBytes());
    }
  }
  void lyArtReclaim() {
    if (copyArt_ == nullptr) return;
    if (artSrc_ != nullptr) artSrc_->lendArtMemory(nullptr, 0);
    artSrc_ = nullptr;
    copy_ = copyArt_;
    copyArt_ = nullptr;
    copyValid_ = false;
    kCur_.art = nullptr;  // (the pictures are gone: words fall back to our fonts)
    kOld_.art = nullptr;
    kOldActive_ = false;
    kRelayout_ = true;
  }

  // Line `index` from the phone's picture, if it has arrived for this screen and this text.
  const uint8_t* kArtFind(int index, const char* raw, MusicLinkLineArt& a) const {
    if (copyArt_ == nullptr || index < 0 || raw[0] == '\0') return nullptr;
    const uint8_t* px = nullptr;
    const uint32_t crc = musiclink::crc32(raw, strlen(raw));
    if (!lySrc_->lineArt(lySrc_->info().trackId, index, crc, W_, H_, a, px) || px == nullptr) return nullptr;
    if (a.wordCount == 0 || a.wordCount > kKMaxWords || (a.bpp != 2 && a.bpp != 4)) return nullptr;
    return px;
  }
  // Same, as a const lookup of the picture alone (nullptr: none).
  const uint8_t* kArtNow(int index) const {
    char raw[kLyTextCap];
    MusicLinkLineArt a;
    if (index < 0 || !lySrc_->line(index, raw, sizeof raw)) return nullptr;
    return kArtFind(index, raw, a);
  }
  bool kArtLayout(KBlock& b, int index, const char* raw) {
    MusicLinkLineArt a;
    const uint8_t* px = kArtFind(index, raw, a);
    if (px == nullptr) return false;
    uint32_t off = 0;
    for (int k = 0; k < a.wordCount; ++k) {
      const musiclink::LineArtWord& s = a.words[k];
      KWord& w = b.w[k];
      w.start = 0;
      w.len = 0;
      w.font = kArtFont;
      w.x = s.x;
      w.y = s.y;
      w.w = static_cast<int16_t>(s.w);
      w.h = static_cast<int16_t>(s.h);
      w.at = s.at > 1000 ? 1000 : s.at;
      b.artOff[k] = off;
      off += musiclink::lineArtWordBytes(s.w, s.h, a.bpp);
    }
    if (off > a.size) return false;
    b.n = a.wordCount;
    b.art = px;
    b.bpp = a.bpp;
    b.gap = false;
    return true;
  }
  // A picture arrived or the pictures were dropped: switch the shown lines to what is there now.
  void kArtCheck() {
    if (kOldActive_ && kOld_.art != nullptr) {
      if (kArtNow(kOld_.index) != kOld_.art) {
        kOld_.art = nullptr;  // its slot got reused: let it go (it was fading out anyway)
        kOldActive_ = false;
        kFull_ = true;
      }
    }
    if (kCur_.index < 0 || (kCur_.gap && kCur_.art == nullptr)) return;
    if (kArtNow(kCur_.index) != kCur_.art) {
      kLayout(kCur_, kCur_.index);  // (keeps the timing: the cascade carries on)
      kFull_ = true;
    }
  }

  void kReset() {
    kCur_.index = -100;
    kOldActive_ = false;
    kPrevN_ = 0;
    kFull_ = true;
    kRelayout_ = false;
  }

  uint32_t kStart(int i) const {
    if (i < 0) return 0;
    if (lySynced_) return lySrc_->startMs(i);
    const uint32_t dur = durationMs_ != 0 ? durationMs_ : static_cast<uint32_t>(lyCount_) * 4000u;
    return static_cast<uint32_t>(static_cast<uint64_t>(dur) * static_cast<uint64_t>(i) / static_cast<uint64_t>(lyCount_));
  }

  // Lays out line `index` into block b (words, rows, fonts, positions, sing times).
  void kLayout(KBlock& b, int index) {
    b.index = index;
    b.n = 0;
    b.text[0] = '\0';
    b.art = nullptr;
    char raw[kLyTextCap];
    raw[0] = '\0';
    if (index >= 0) {
      if (lySrc_->line(index, raw, sizeof raw)) displayText(raw, b.text, sizeof b.text);
      else raw[0] = '\0';
    }
    b.t0 = kStart(index);
    b.t1 = index + 1 < lyCount_ ? kStart(index + 1) : b.t0 + 4000u;
    if (b.t1 <= b.t0) b.t1 = b.t0 + 1500u;
    b.cx = static_cast<int16_t>(W_ / 2);
    b.cy = static_cast<int16_t>(H_ * 46 / 100);
    if (b.text[0] != '\0' && kArtLayout(b, index, raw)) return;  // v1.6: the phone drew it
    // words
    const char* t = b.text;
    const int len = static_cast<int>(strlen(t));
    int i = 0;
    while (i < len) {
      while (i < len && t[i] == ' ') ++i;
      if (i >= len) break;
      int j = i;
      while (j < len && t[j] != ' ') ++j;
      if (b.n == kKMaxWords) {  // too many words: the rest joins the last one
        b.w[b.n - 1].len = static_cast<uint8_t>(j - b.w[b.n - 1].start);
      } else {
        KWord& w = b.w[b.n++];
        w.start = static_cast<uint8_t>(i);
        w.len = static_cast<uint8_t>(j - i);
      }
      i = j;
    }
    b.gap = b.n == 0;
    if (b.gap) return;
    // sing times: the line's time split by word length (the last 10% left for the final word)
    int total = 0;
    for (int k = 0; k < b.n; ++k) total += b.w[k].len + 1;
    int acc = 0;
    for (int k = 0; k < b.n; ++k) {
      b.w[k].at = static_cast<uint16_t>(acc * 900 / total);
      acc += b.w[k].len + 1;
    }
    // rows
    const int boxW = W_ - 28;
    const int style = ((index % 3) + 3) % 3;  // 0 left stack, 1 centred, 2 key word
    int rowFirst[kKMaxWords + 1], rowFont[kKMaxWords];
    int rows = 0;
    int key = -1;
    if (style == 2 && b.n >= 3) {  // the longest word gets its own oversized row
      int best = 0;
      for (int k = 0; k < b.n; ++k)
        if (b.w[k].len > best) {
          best = b.w[k].len;
          key = k;
        }
      if (best < 4) key = -1;
    }
    auto packRows = [&](int from, int to, int maxFont) {  // words [from, to) into rows
      if (from >= to) return;
      int chars = 0;
      for (int k = from; k < to; ++k) chars += b.w[k].len + 1;
      const int perRow = boxW / 19 > 6 ? boxW / 19 : 6;  // ~11 characters at 212 px
      // at most 8 rows even for a line longer than that (up to 120 bytes): smaller fonts make it fit
      int want0 = (chars + perRow - 1) / perRow;
      if (want0 > 8) want0 = 8;
      for (int want = want0; want <= 8; ++want) {
        int r0 = rows;
        int target = (chars + want - 1) / want;
        int rowChars = 0;
        rowFirst[rows++] = from;
        for (int k = from; k < to; ++k) {
          const int c = b.w[k].len + 1;
          if (rowChars > 0 && rowChars + c > target + target / 5 && rows - r0 < want) {
            rowFirst[rows++] = k;
            rowChars = 0;
          }
          rowChars += c;
        }
        rowFirst[rows] = to;
        bool fits = true;  // pick the biggest font per row
        for (int r = r0; r < rows; ++r) {
          const char* rt = t + b.w[rowFirst[r]].start;
          const KWord& last = b.w[rowFirst[r + 1] - 1];
          const int rn = last.start + last.len - b.w[rowFirst[r]].start;
          int f = maxFont;
          while (f < kKFonts - 1 && (!kCovers(f, rt, rn) || kWidth(f, rt, rn) > boxW)) ++f;
          rowFont[r] = f;
          if (kWidth(f, rt, rn) > boxW) fits = false;
        }
        if (fits || want == 8 || rows - r0 >= kKMaxWords) return;
        rows = r0;  // try more rows
      }
    };
    int blockH = 0;
    for (int base = 0; base < kKFonts; ++base) {  // smaller sizes until the block fits the screen
      rows = 0;
      const int m0 = base, m1 = base > 1 ? base : 1;
      if (key >= 0) {
        packRows(0, key, m1);
        packRows(key, key + 1, m0);
        packRows(key + 1, b.n, m1);
      } else {
        packRows(0, b.n, m0);
      }
      rowFirst[rows] = b.n;
      blockH = 0;
      for (int r = 0; r < rows; ++r) blockH += kRowH(rowFont[r]);
      if (blockH <= H_ - 24) break;
    }
    // positions
    int y = b.cy - blockH / 2;
    if (y < 10) y = 10;
    if (y + blockH > H_ - 6) y = H_ - 6 - blockH;
    for (int r = 0; r < rows; ++r) {
      const int f = rowFont[r];
      lyLoadFontPtr(kFont(f));
      const int space = lyBand_.textWidth("a a") - lyBand_.textWidth("aa");
      int rowW = 0;
      for (int k = rowFirst[r]; k < rowFirst[r + 1]; ++k) {
        b.w[k].w = static_cast<int16_t>(kWidth(f, t + b.w[k].start, b.w[k].len));
        rowW += b.w[k].w + (k > rowFirst[r] ? space : 0);
      }
      int x = style == 0 ? 14 : (W_ - rowW) / 2;
      if (x < 2) x = 2;
      // tight rows: Bold ascent includes accents, so pull the row up a little
      const int yOff = f < 3 ? -(kFh_[f] - kRowH(f)) / 2 : 0;
      for (int k = rowFirst[r]; k < rowFirst[r + 1]; ++k) {
        b.w[k].font = static_cast<uint8_t>(f);
        b.w[k].h = static_cast<int16_t>(kFh_[f]);
        b.w[k].x = static_cast<int16_t>(x);
        b.w[k].y = static_cast<int16_t>(y + yOff);
        x += b.w[k].w + space;
      }
      y += kRowH(f);
    }
  }

  // Everything to draw at `now` / playback position `pos`.
  // When word k of block b is sung (ms in the song).
  static uint32_t kWordAt(const KBlock& b, int k) {
    return b.t0 + static_cast<uint32_t>(static_cast<uint64_t>(b.t1 - b.t0) * b.w[k].at / 1000u);
  }
  // When the sweep through word k ends: where the next word starts (at most kKSweepMaxMs later);
  // the last word: 1.5 x the line's average word so far, never past the next line.
  static uint32_t kSweepEnd(const KBlock& b, int k) {
    const uint32_t at = kWordAt(b, k);
    uint32_t dur;
    if (k + 1 < b.n) {
      dur = kWordAt(b, k + 1) - at;
      if (dur > kKSweepMaxMs) dur = kKSweepMaxMs;
    } else {
      dur = k > 0 ? (at - b.t0) / static_cast<uint32_t>(k) * 3 / 2 : 600u;
      dur = dur < kKLastMinMs ? kKLastMinMs : (dur > kKLastMaxMs ? kKLastMaxMs : dur);
      if (at + dur > b.t1) dur = b.t1 > at ? b.t1 - at : 0;
    }
    return at + (dur > 0 ? dur : 1);
  }

  int kScene(uint32_t now, uint32_t pos, KDraw* out) {
    int n = 0;
    const uint32_t since = now - kChangeAt_;
    // the outgoing block: shrinks (one font size down), drifts up, fades
    if (kOldActive_) {
      if (since >= kKOutMs) {
        kOldActive_ = false;
      } else if (kOld_.gap) {  // the dots fade out while the first words come in
        const float p = static_cast<float>(since) / kKOutMs;
        for (int k = 0; k < 3; ++k) {
          const int r = 6;
          KDraw& d = out[n++];
          d = {static_cast<int16_t>(W_ / 2 - 30 + 30 * k - r), static_cast<int16_t>(kOld_.cy - r - 20.0f * p),
               static_cast<int16_t>(2 * r + 1), static_cast<int16_t>(2 * r + 1), 0,
               static_cast<uint8_t>(160.0f * (1.0f - p)), 3, static_cast<int8_t>(k), 0, 0};
        }
      } else if (kOld_.art != nullptr) {  // a drawn line: its pictures shrink smoothly
        float p = static_cast<float>(since) / kKOutMs;
        p = p * p * (3 - 2 * p);
        const float sc = 1.0f - 0.3f * p;
        for (int k = 0; k < kOld_.n; ++k) {
          const KWord& w = kOld_.w[k];
          const float ww = w.w * sc, hh = w.h * sc;
          const float mx = kOld_.cx + (w.x + w.w / 2.0f - kOld_.cx) * sc;
          const float my = kOld_.cy + (w.y + w.h / 2.0f - kOld_.cy) * sc - 46.0f * p;
          KDraw& d = out[n++];
          d = {static_cast<int16_t>(mx - ww / 2.0f), static_cast<int16_t>(my - hh / 2.0f),
               static_cast<int16_t>(ww + 0.5f), static_cast<int16_t>(hh + 0.5f), kArtFont,
               static_cast<uint8_t>(kOld_.greyAtEnd[k] * (1.0f - p)), 1, static_cast<int8_t>(k),
               kOld_.greyAtEnd[k], static_cast<uint8_t>(255.0f * (1.0f - p))};
        }
      } else {
        float p = static_cast<float>(since) / kKOutMs;
        p = p * p * (3 - 2 * p);
        for (int k = 0; k < kOld_.n; ++k) {
          const KWord& w = kOld_.w[k];
          int f = w.font;
          if (p > 0.35f && f < kKFonts - 1) ++f;
          const float sc = 1.0f - 0.3f * p;
          const int ww = f == w.font ? w.w : w.w * kFh_[f] / kFh_[w.font];
          const float mx = kOld_.cx + (w.x + w.w / 2.0f - kOld_.cx) * sc;
          const float my = kOld_.cy + (w.y + kFh_[w.font] / 2.0f - kOld_.cy) * sc - 46.0f * p;
          KDraw& d = out[n++];
          d = {static_cast<int16_t>(mx - ww / 2.0f), static_cast<int16_t>(my - kFh_[f] / 2.0f), static_cast<int16_t>(ww),
               static_cast<int16_t>(kFh_[f]), static_cast<uint8_t>(f),
               static_cast<uint8_t>(kOld_.greyAtEnd[k] * (1.0f - p)), 1, static_cast<int8_t>(k),
               kOld_.greyAtEnd[k], static_cast<uint8_t>(255.0f * (1.0f - p))};
        }
      }
    }
    if (kCur_.index == -100) return n;
    if (kCur_.gap) {  // breathing dots
      for (int k = 0; k < 3; ++k) {
        const float ph = ((now % 1600u) / 1600.0f - k / 6.0f) * 6.2832f;
        const float pulse = 0.5f + 0.5f * cosf(ph);
        float in = static_cast<float>(static_cast<int32_t>(since) - 120 - 60 * k) / kKPopMs;
        in = in < 0 ? 0 : (in > 1 ? 1 : in);
        const int r = 5 + static_cast<int>(3 * pulse + 0.5f);
        KDraw& d = out[n++];
        d = {static_cast<int16_t>(W_ / 2 - 30 + 30 * k - r), static_cast<int16_t>(kCur_.cy - r), static_cast<int16_t>(2 * r + 1),
             static_cast<int16_t>(2 * r + 1), 0, static_cast<uint8_t>((70 + 185 * pulse) * in), 2, static_cast<int8_t>(k), 0, 0};
      }
      return n;
    }
    // which word is being sung
    const uint32_t lineMs = kCur_.t1 - kCur_.t0;
    int sungLast = -1;
    for (int k = 0; k < kCur_.n; ++k)
      if (pos >= kCur_.t0 + static_cast<uint32_t>(static_cast<uint64_t>(lineMs) * kCur_.w[k].at / 1000u)) sungLast = k;
    for (int k = 0; k < kCur_.n; ++k) {
      const KWord& w = kCur_.w[k];
      // cascade in
      float q = static_cast<float>(static_cast<int32_t>(since) - 80 - static_cast<int32_t>(kKStaggerMs) * k) / kKPopMs;
      if (q <= 0) continue;
      q = q > 1 ? 1 : q;
      float dy = 10.0f * (1.0f - easeOutCubic(q));  // (1.6.4: no overshoot, no bounce)
      // sung: the light flows through the word being sung, then it stays lit and eases down a
      // little once the next word takes over (1.6.4: no lift, no jumps)
      float grey = 72.0f;
      int16_t lit = kKLitAll;
      if (k <= sungLast) {
        grey = 255.0f;
        if (k == sungLast) {
          const uint32_t at = kWordAt(kCur_, k), end = kSweepEnd(kCur_, k);
          if (pos < end) {
            const int64_t span = static_cast<int64_t>(w.w + kKSoftPx) * kKSub;
            lit = static_cast<int16_t>(span * (pos - at) / (end - at));
            kMoving_ = true;
          }
        } else {  // dims from when the next word starts
          const uint32_t since = pos - kWordAt(kCur_, k + 1);
          const float t = since >= kKDimMs ? 1.0f : static_cast<float>(since) / kKDimMs;
          if (t < 1.0f) kMoving_ = true;
          grey = 255.0f - 55.0f * (t * t * (3 - 2 * t));
        }
      }
      KDraw& d = out[n++];
      d = {w.x, static_cast<int16_t>(w.y + dy), w.w, w.h, w.font,
           static_cast<uint8_t>(grey * q), 0, static_cast<int8_t>(k), static_cast<uint8_t>(grey), static_cast<uint8_t>(255.0f * q),
           lit};
    }
    return n;
  }

  // A word's (or dot's) colour: on the cover's gradient, or grey on black.
  uint16_t kInk(const KDraw& d) const { return lyColOn_ ? lyColInk(d) : tft_.color565(d.grey, d.grey, d.grey); }
  // The part of a word the sweep hasn't reached: unsung, with the same fade.
  static KDraw kUnsungPart(const KDraw& d) {
    KDraw u = d;
    u.level = 72;
    u.grey = static_cast<uint8_t>(72 * d.alpha / 255);
    u.lit = kKLitAll;
    return u;
  }
  // Clips the sprite's drawing to a rectangle (coordinates stay the sprite's): LovyanGFX's
  // setClipRect, TFT_eSPI's setViewport; false when the sprite has neither (no sweep then).
  template <class S>
  static auto kClip(S& s, int x, int y, int w, int h, int) -> decltype(s.setClipRect(x, y, w, h), bool()) {
    s.setClipRect(x, y, w, h);
    return true;
  }
  template <class S>
  static auto kClip(S& s, int x, int y, int w, int h, long) -> decltype(s.setViewport(x, y, w, h, false), bool()) {
    s.setViewport(x, y, w, h, false);
    return true;
  }
  template <class S>
  static bool kClip(S&, int, int, int, int, ...) {
    return false;
  }
  template <class S>
  static auto kUnclip(S& s, int) -> decltype(s.clearClipRect(), void()) {
    s.clearClipRect();
  }
  template <class S>
  static auto kUnclip(S& s, long) -> decltype(s.resetViewport(), void()) {
    s.resetViewport();
  }
  template <class S>
  static void kUnclip(S&, ...) {}

  // Draws rows [y0, y1) of the screen: black, then every item of the scene overlapping it.
  void kDrawRows(int y0, int y1, const KDraw* items, int n) {
    if (y0 < 0) y0 = 0;
    if (y1 > H_) y1 = H_;
    if (y1 <= y0 || lyBandW_ == 0) return;
    char tmp[kLyTextCap];
    tft_.startWrite();
    for (int top = y0; top < y1; top += lyBandH_) {
      waitDma();  // the previous strip may still be on its way to the panel (LovyanGFX DMA)
      uint16_t* buf = spriteBuffer(lyBand_);
      if (lyColOn_) {
        for (int r = 0; r < lyBandH_; ++r) lyColFill(top + r, buf + static_cast<size_t>(r) * lyBandW_, lyBandW_);
      } else {
        memset(buf, 0, static_cast<size_t>(lyBandW_) * lyBandH_ * 2);
      }
      lyBand_.setTextDatum(0);
      for (int i = 0; i < n; ++i) {  // v1.6: words the phone drew
        const KDraw& d = items[i];
        if (d.font != kArtFont || d.block >= 2 || d.grey < 4 || d.y + d.h <= top || d.y >= top + lyBandH_) continue;
        const KBlock& b = d.block == 0 ? kCur_ : kOld_;
        if (b.art == nullptr) continue;
        const bool sweep = d.lit != kKLitAll;
        kBlitArt(buf, top, d, b, kInk(d), sweep ? kInk(kUnsungPart(d)) : 0,
                 sweep ? d.x * kKSub + d.lit : static_cast<int32_t>(0x3FFFFFFF));
      }
      for (int f = 0; f < kKFonts; ++f) {
        for (int i = 0; i < n; ++i) {
          const KDraw& d = items[i];
          if (d.grey < 4 || d.y + d.h <= top || d.y >= top + lyBandH_) continue;
          const uint16_t c = lyColOn_ ? lyColInk(d) : tft_.color565(d.grey, d.grey, d.grey);
          if (d.block >= 2) {  // dots
            if (f == 0) lyBand_.fillCircle(d.x + d.w / 2, d.y + d.h / 2 - top, d.w / 2, c);
            continue;
          }
          if (d.font != f) continue;
          const KBlock& b = d.block == 0 ? kCur_ : kOld_;
          const KWord& w = b.w[d.word];
          memcpy(tmp, b.text + w.start, w.len);
          tmp[w.len] = '\0';
          lyLoadFontPtr(kFont(f));
          if (d.lit != kKLitAll && kSweepFont(tmp, d, top, c)) continue;
          lyBand_.setTextColor(c);
          lyBand_.drawString(tmp, d.x, d.y - top);
        }
      }
      lyBand_.pushSprite(0, top);
    }
    tft_.endWrite();
  }

  // 0..256 -> 0..256 along a smoothstep (soft at both ends of the light's edge).
  static int kSmooth256(int t) {
    t = t < 0 ? 0 : (t > 256 ? 256 : t);
    return t * t * (768 - 2 * t) >> 16;
  }
  static uint16_t kMix565(uint16_t a, uint16_t b, int t) {  // t 0 (a) .. 256 (b)
    const int r = (a >> 11) + (((b >> 11) - (a >> 11)) * t >> 8);
    const int g = ((a >> 5) & 63) + ((((b >> 5) & 63) - ((a >> 5) & 63)) * t >> 8);
    const int bl = (a & 31) + (((b & 31) - (a & 31)) * t >> 8);
    return static_cast<uint16_t>(r << 11 | g << 5 | bl);
  }
  // A word in our own font being swept: drawn lit left of the soft edge, unsung right of the
  // light's front, and in between in strips of kKStripPx with the colour graded across (each
  // strip clipped). false: this sprite can't clip (the word is drawn plainly).
  static constexpr int kKStripPx = 3;
  bool kSweepFont(const char* text, const KDraw& d, int top, uint16_t lit) {
    const uint16_t dim = kInk(kUnsungPart(d));
    const int32_t edge = d.x * kKSub + d.lit, soft = kKSoftPx * kKSub;
    const int xa = static_cast<int>((edge - soft) >> 4), xb = static_cast<int>((edge + kKSub - 1) >> 4);
    const int left = d.x, right = d.x + d.w;
    auto part = [&](int x0, int x1, uint16_t col) {
      if (x0 < left) x0 = left;
      if (x1 > right) x1 = right;
      if (x1 <= x0) return true;
      if (!kClip(lyBand_, x0, 0, x1 - x0, lyBandH_, 0)) return false;
      lyBand_.setTextColor(col);
      lyBand_.drawString(text, d.x, d.y - top);
      kUnclip(lyBand_, 0);
      return true;
    };
    if (!part(left, xa, lit)) return false;
    for (int x = xa; x < xb; x += kKStripPx) {
      const int x1 = x + kKStripPx < xb ? x + kKStripPx : xb;
      const int32_t mid = (x + x1) * kKSub / 2;
      part(x, x1, kMix565(lit, dim, kSmooth256(static_cast<int>((mid - (edge - soft)) * 256 / soft))));
    }
    return part(xb, right, dim);
  }

  // One word's picture (alpha, b.bpp bits), scaled to d.w x d.h, in colour c over strip rows
  // [top, top + lyBandH_) of buf (byte-swapped RGB565, as the sprite keeps it). The karaoke sweep:
  // left of `edge` (screen x in 1/kKSub pixels) minus kKSoftPx in colour c, fading smoothly to
  // colour c2 at the edge and beyond.
  void kBlitArt(uint16_t* buf, int top, const KDraw& d, const KBlock& b, uint16_t c, uint16_t c2, int32_t edge) const {
    const KWord& w = b.w[d.word];
    const int sw = w.w, sh = w.h, bpp = b.bpp;
    if (sw <= 0 || sh <= 0 || d.w <= 0 || d.h <= 0) return;
    const uint8_t* pic = b.art + b.artOff[d.word];
    const int stride = (sw * bpp + 7) / 8, maxA = (1 << bpp) - 1;
    const int c1r = c >> 11, c1g = (c >> 5) & 63, c1b = c & 31;
    const int c2r = c2 >> 11, c2g = (c2 >> 5) & 63, c2b = c2 & 31;
    const int32_t soft = kKSoftPx * kKSub, edge0 = edge - soft;
    const int y0 = d.y > top ? d.y : top;
    const int y1 = d.y + d.h < top + lyBandH_ ? d.y + d.h : top + lyBandH_;
    const int x0 = d.x > 0 ? d.x : 0;
    const int x1 = d.x + d.w < lyBandW_ ? d.x + d.w : lyBandW_;
    for (int y = y0; y < y1; ++y) {
      const uint8_t* row = pic + static_cast<size_t>((y - d.y) * sh / d.h) * stride;
      uint16_t* out = buf + static_cast<size_t>(y - top) * lyBandW_;
      for (int x = x0; x < x1; ++x) {
        const int bit = (x - d.x) * sw / d.w * bpp;
        const int v = (row[bit >> 3] >> (8 - bpp - (bit & 7))) & maxA;
        if (v == 0) continue;
        const int a = v * 256 / maxA;
        int cr = c1r, cg = c1g, cb = c1b;
        const int32_t xc = x * kKSub + kKSub / 2;  // the pixel's centre
        if (xc > edge0) {
          const int t = xc >= edge ? 256 : kSmooth256(static_cast<int>((xc - edge0) * 256 / soft));
          cr = c1r + ((c2r - c1r) * t >> 8);
          cg = c1g + ((c2g - c1g) * t >> 8);
          cb = c1b + ((c2b - c1b) * t >> 8);
        }
        const uint16_t p = static_cast<uint16_t>((out[x] >> 8) | (out[x] << 8));
        const int r = (p >> 11) + ((cr - (p >> 11)) * a >> 8);
        const int g = ((p >> 5) & 63) + ((cg - ((p >> 5) & 63)) * a >> 8);
        const int bl = (p & 31) + ((cb - (p & 31)) * a >> 8);
        const uint16_t q = static_cast<uint16_t>(r << 11 | g << 5 | bl);
        out[x] = static_cast<uint16_t>((q >> 8) | (q << 8));
      }
    }
  }

  static bool kSame(const KDraw& a, const KDraw& b) {
    return a.x == b.x && a.y == b.y && a.w == b.w && a.h == b.h && a.font == b.font && a.grey == b.grey && a.lit == b.lit;
  }

  void kUpdate(uint32_t now, uint32_t pos) {
    if (lyBandW_ == 0 || lySrc_ == nullptr) return;
    const uint32_t av = lySrc_->lineArtVersion();
    if (av != kArtVersion_) {
      kArtVersion_ = av;
      if (kCur_.index != -100) kArtCheck();
    }
    const MusicLinkLyricsInfo li = lySrc_->info();
    if (li.version != lyVersion_ || kRelayout_) {
      const bool had = lyCount_ > 0;
      const bool has = lyReload();
      if (had != has || !has) {
        drawAll();
        return;
      }
      if (kCur_.index != -100) kLayout(kCur_, kCur_.index);
      kRelayout_ = false;
      kFull_ = true;
    }
    if (lyCount_ == 0) return;
    const int target = lyTarget(pos);
    if (target != kCur_.index) {
      if (kCur_.index != -100) {
        kOld_ = kCur_;  // freeze its colours for the fade-out
        const uint32_t lineMs = kOld_.t1 - kOld_.t0;
        for (int k = 0; k < kOld_.n; ++k) {
          const bool sung = pos >= kOld_.t0 + static_cast<uint32_t>(static_cast<uint64_t>(lineMs) * kOld_.w[k].at / 1000u);
          kOld_.greyAtEnd[k] = sung || target > kOld_.index ? 200 : 72;
        }
        kOldActive_ = true;
      }
      kLayout(kCur_, target);
      kChangeAt_ = now;
    }
    if (!kFull_ && now - kLastFrame_ < (kMoving_ ? kKSweepFrameMs : kKFrameMs)) return;
    kLastFrame_ = now;
    KDraw scene[kKMaxDraw];
    kMoving_ = false;  // (kScene sets it while the light moves: faster frames then)
    const int n = kScene(now, pos, scene);
    // dirty rows: everything that moved / changed / appeared / disappeared
    int y0 = H_, y1 = 0;
    auto grow = [&](const KDraw& d) {
      if (d.y < y0) y0 = d.y;
      if (d.y + d.h > y1) y1 = d.y + d.h;
    };
    if (kFull_) {
      y0 = 0;
      y1 = H_;
    } else {
      for (int i = 0; i < n; ++i) {
        const KDraw& d = scene[i];
        bool same = false;
        for (int j = 0; j < kPrevN_; ++j) {
          const KDraw& p = kPrev_[j];
          if (p.block == d.block && p.word == d.word && kSame(p, d)) {
            same = true;
            break;
          }
        }
        if (!same) grow(d);
      }
      for (int j = 0; j < kPrevN_; ++j) {
        const KDraw& p = kPrev_[j];
        bool same = false;
        for (int i = 0; i < n; ++i)
          if (p.block == scene[i].block && p.word == scene[i].word && kSame(p, scene[i])) same = true;
        if (!same) grow(p);
      }
    }
    kFull_ = false;
    if (y1 > y0) kDrawRows(y0, y1, scene, n);
    memcpy(kPrev_, scene, sizeof(KDraw) * static_cast<size_t>(n));
    kPrevN_ = n;
  }

  // Full-screen lyrics mode: lyrics, or a centred message (title, artist, status).
  void drawLyricsScreen() {
    if (lyBandW_ == 0 && L_.lyrics.w > 0) applySprites();  // (it didn't get its RAM: try again)
    const bool canDraw = lyBandW_ > 0;  // the lyrics band (sprite) got its RAM
    const bool lines = screen_ == Screen::NowPlaying && hasTrack_ && canDraw && lyReload();
    lyMessage_ = !lines;
    if (lines) {
      if (!lyColOn_) tft_.fillScreen(0);
      kReset();  // the poster lyrics draw themselves from the next update() (a full one: the
      return;    // whole screen, background included)
    }
    tft_.fillScreen(0);
    const char* status = "";
    if (screen_ == Screen::NowPlaying && hasTrack_) {
      status = lyState_ == MusicLinkLyricsInfo::State::NoLyrics ? "No lyrics" : "Looking for lyrics\xE2\x80\xA6";
      if (lySrc_ == nullptr) status = "";
      else if (!canDraw) status = "Not enough memory for lyrics";  // rather than a black screen
    }
    const int y = H_ / 2 - 40;
    drawTextFit(InterSemiBold20, lines_[0].text, W_ / 2, y, tft_.color565(255, 255, 255), 0, W_ - 32);
    drawTextFit(InterRegular16, lines_[1].text, W_ / 2, y + 30, tft_.color565(150, 150, 150), 0, W_ - 32);
    if (status[0]) drawTextFit(InterRegular16, status, W_ / 2, y + 70, tft_.color565(90, 90, 90), 0, W_ - 32);
  }

  // Centred text, shortened with "..." to fit maxW.
  void drawTextFit(const uint8_t* font, const char* text, int cx, int y, uint16_t color, uint16_t bg, int maxW) {
    char clean[kLyTextCap * 2];
    displayText(text, clean, sizeof clean - 4);
    useFont(tft_, font);
    if (tft_.textWidth(clean) > maxW) {
      size_t n = strlen(clean);
      while (n > 0) {
        do {
          --n;
        } while (n > 0 && (static_cast<uint8_t>(clean[n]) & 0xC0u) == 0x80u);
        memcpy(clean + n, "\xE2\x80\xA6", 4);
        if (tft_.textWidth(clean) <= maxW) break;
      }
    }
    tft_.setTextDatum(1);
    tft_.setTextColor(color, bg);
    tft_.drawString(clean, cx, y);
    nptui::FontOps<Gfx>::done(tft_);
  }

  // ---------------------------------------------------------------------------
  // Text clean-up for the Inter fonts (Latin-1, Latin Extended-A, Greek, Cyrillic, ...):
  //  * anything the font has no glyph for (Hangul, CJK, Hebrew, Arabic, Thai, emoji, ...)
  //    becomes '?': one per character, one per emoji (ZWJ sequences, flags, skin tones and
  //    variation selectors collapse into it);
  //  * a few look-alikes (other dashes -> '-', odd spaces -> ' '), combining accents and
  //    zero-width characters are dropped, invalid UTF-8 becomes '?'.
  // ---------------------------------------------------------------------------
  void displayText(const char* in, char* out, size_t cap) {
    size_t o = 0;
    auto put = [&](const char* s, size_t n) {
      if (o + n >= cap) return;
      memcpy(out + o, s, n);
      o += n;
    };
    bool joinNext = false;     // previous emoji was followed by ZWJ
    bool pendingFlag = false;  // first half of a regional-indicator pair already emitted
    const uint8_t* p = reinterpret_cast<const uint8_t*>(in);
    while (*p != 0) {
      uint32_t cp = *p;
      size_t n = 1;
      if (cp >= 0x80) {
        n = cp >= 0xF0 ? 4 : cp >= 0xE0 ? 3 : cp >= 0xC0 ? 2 : 0;
        bool ok = n != 0 && cp < 0xF5;
        for (size_t i = 1; ok && i < n; ++i) ok = (p[i] & 0xC0) == 0x80;
        if (!ok) {
          put("?", 1);
          ++p;
          continue;
        }
        cp = n == 2 ? (cp & 0x1F) : n == 3 ? (cp & 0x0F) : (cp & 0x07);
        for (size_t i = 1; i < n; ++i) cp = (cp << 6) | (p[i] & 0x3F);
        if ((n == 2 && cp < 0x80) || (n == 3 && cp < 0x800) || (n == 4 && cp < 0x10000) ||
            (cp >= 0xD800 && cp <= 0xDFFF) || cp > 0x10FFFF) {
          put("?", 1);
          p += n;
          continue;
        }
      }
      const char* raw = reinterpret_cast<const char*>(p);
      p += n;

      const bool isRegional = cp >= 0x1F1E6 && cp <= 0x1F1FF;
      if (cp == 0x200D) {
        joinNext = true;
        continue;
      }
      if ((cp >= 0xFE00 && cp <= 0xFE0F) || (cp >= 0x1F3FB && cp <= 0x1F3FF) || (cp >= 0xE0020 && cp <= 0xE007F) ||
          cp == 0x20E3) {
        continue;  // variation selectors, skin tones, tag characters, keycap
      }
      if (isRegional && pendingFlag) {
        pendingFlag = false;
        continue;
      }
      pendingFlag = isRegional;
      if (cp >= 0x10000 || (cp >= 0x2600 && cp <= 0x27BF && !hasGlyph(cp))) {
        if (!joinNext) put("?", 1);
        joinNext = false;
        continue;
      }
      joinNext = false;

      if (cp < 0x20 || cp == 0x7F) {
        if (cp == '\t') put(" ", 1);
        continue;
      }
      if ((cp >= 0x0300 && cp <= 0x036F) || (cp >= 0x200B && cp <= 0x200F) || cp == 0xFEFF || cp == 0xAD) continue;
      if (cp == 0x2010 || cp == 0x2011 || cp == 0x2012 || cp == 0x2015) {
        put("-", 1);
      } else if (cp == 0x00A0 || cp == 0x2009 || cp == 0x202F || cp == 0x2007 || cp == 0x2008) {
        put(" ", 1);
      } else if (cp < 0x80 || hasGlyph(cp)) {
        put(raw, n);
      } else {
        put("?", 1);
      }
    }
    out[o] = '\0';
  }

  // Looks the code point up in the VLW font itself (both fonts have the same set): the VLW
  // header is 6 big-endian int32, then 7 int32 per glyph sorted by code point.
  static bool hasGlyph(uint32_t cp) {
    const uint8_t* f = InterSemiBold20;
    auto rd = [f](uint32_t off) -> uint32_t {
      return (static_cast<uint32_t>(f[off]) << 24) | (static_cast<uint32_t>(f[off + 1]) << 16) |
             (static_cast<uint32_t>(f[off + 2]) << 8) | f[off + 3];
    };
    int lo = 0, hi = static_cast<int>(rd(0)) - 1;
    while (lo <= hi) {
      const int mid = (lo + hi) / 2;
      const uint32_t u = rd(24 + 28 * static_cast<uint32_t>(mid));
      if (u == cp) return true;
      if (u < cp) {
        lo = mid + 1;
      } else {
        hi = mid - 1;
      }
    }
    return false;
  }

  // Pixel buffer of a 16-bit sprite (byte-swapped RGB565 in both libraries):
  // TFT_eSprite::getPointer() / LGFX_Sprite::getBuffer().
  template <class S>
  static auto spriteBufferOf(S& s, int) -> decltype(s.getPointer()) {
    return s.getPointer();
  }
  template <class S>
  static auto spriteBufferOf(S& s, long) -> decltype(s.getBuffer()) {
    return s.getBuffer();
  }
  static uint16_t* spriteBuffer(Sprite& s) { return static_cast<uint16_t*>(spriteBufferOf(s, 0)); }

  // The sprite draws into p (w x h, 16-bit) from now on (only called when kArenaSprites).
  static constexpr bool kArenaSprites = nptui::HasSetBuffer<Sprite>::value;
  template <class S>
  static auto setSpriteBufferOf(S& s, void* p, int w, int h, int) -> decltype(s.setBuffer(p, w, h), void()) {
    s.setBuffer(p, w, h);
  }
  template <class S>
  static void setSpriteBufferOf(S&, void*, int, int, long) {}
  static void setSpriteBuffer(Sprite& s, void* p, int w, int h) { setSpriteBufferOf(s, p, w, h, 0); }

  // Fonts go through FontOps (FontOps.h): with LgfxFonts.h, built once and shared.
  template <class G>
  static void useFont(G& g, const uint8_t* font) {
    nptui::FontOps<G>::use(g, font);
  }
  static void prepareFonts() {
    static const uint8_t* const kAll[] = {InterSemiBold20, InterRegular16, InterBold48, InterBold36, InterBold28};
    for (const uint8_t* f : kAll) nptui::FontOps<Sprite>::prepare(f);
  }

  // LovyanGFX's pushSprite() sends a sprite in DMA-capable RAM asynchronously: the buffer must
  // not be touched until the transfer is done (waitDMA). TFT_eSPI's pushSprite() blocks.
  template <class G>
  static auto waitDmaOf(G& g, int) -> decltype(g.waitDMA(), void()) {
    g.waitDMA();
  }
  template <class G>
  static void waitDmaOf(G&, long) {}
  void waitDma() { waitDmaOf(tft_, 0); }

  // ---------------------------------------------------------------------------
  Gfx& tft_;
  Sprite titleSpr_, bodySpr_;
  Sprite lyBand_;  // lyrics strip (only while lyrics are on screen)
  uint8_t* arena_ = nullptr;  // the sprites' shared memory (LovyanGFX), taken once in begin()
  uint32_t arenaCap_ = 0;
  int lyBandW_ = 0;   // its width (0 = not allocated)
  int lyFontLoaded_ = 0;  // 1 small, 2 big font loaded in lyBand_
  int lyLh_[2] = {20, 26};
  LyLine lyCache_[kLyCache];
  nptui::LyricsSource* lySrc_ = nullptr;
  uint32_t lyVersion_ = 0xFFFFFFFFu;
  MusicLinkLyricsInfo::State lyState_ = MusicLinkLyricsInfo::State::None;
  bool lySynced_ = false;
  int lyCount_ = 0;
  int lyCur_ = -2;  // line drawn as current (-1 intro, -2 nothing drawn yet)
  int lyFrom_ = 0, lyTo_ = 0;
  bool lyAnim_ = false;
  float lyT_ = 0.0f;
  uint32_t lyAnimStart_ = 0, lyLastFrame_ = 0;
  bool lyMessage_ = false;
  const uint8_t* lyFontPtr_ = nullptr;  // font loaded in lyBand_
  int lyBandH_ = kLyBandH;
  // poster lyrics
  KBlock kCur_, kOld_;
  KDraw kPrev_[kKMaxDraw] = {};
  int kPrevN_ = 0;
  uint32_t kChangeAt_ = 0, kLastFrame_ = 0;
  bool kMoving_ = false;  // 1.6.4: the last scene had a word being swept or dimming
  uint32_t kArtVersion_ = 0;  // lineArtVersion() last looked at (v1.6)
  bool kOldActive_ = false, kFull_ = true, kRelayout_ = false;
  int kFh_[kKFonts] = {59, 44, 36, 26};
  bool fontsLoaded_ = false;
  bool spritesOk_ = false;
  bool showProgress_ = false;
  bool viewSet_ = false;
  uint8_t rotation_ = 0, mode_ = 0, flags_ = 0;
  int artSize_ = 0, copyCap_ = 0;  // cover size the phone sends / paused-copy edge capacity
  int textSprW_ = 0;               // width the text sprites were created with (0 = none)
  Line lines_[2];
  Layout L_ = {};
  int W_ = 0, H_ = 0;
  Screen screen_ = Screen::None;
  bool testMode_ = false;
  bool showMode_ = false;  // a show has the screen (beginShow .. endShow)
  int showX_ = 0, showY_ = 0, showW_ = 0, showH_ = 0;
  int showScale_ = 1;  // v1.9 pixel art: each frame pixel is this many screen pixels across
  char caption_[64] = "";
  char deviceName_[32] = "MusicLink";

  // colour
  nptui::Tone tone_;
  uint16_t lut5_[256] = {}, lut6_[256] = {};
  int sat_ = 256;
  RGB themeBase_ = {72, 72, 82};
  bool themeFromArt_ = false;
  uint16_t bgR_[kMaxH] = {}, bgG_[kMaxH] = {}, bgB_[kMaxH] = {};  // per row, 1/16 panel steps

  // frame being drawn
  uint8_t shX_[kMaxW] = {}, shY_[kMaxH] = {};
  uint8_t shA_ = 0;
  int cornerR_ = 0;
  uint8_t cornerCov_[kMaxCorner][kMaxCorner] = {};
  Rect clip_ = {0, 0, 0, 0};
  uint16_t rowBuf_[kMaxW] = {};
  uint16_t coverBuf_[kMaxCover] = {};
  uint8_t rgbRow_[kMaxCover * 3] = {};

  // cover
  Cover cover_ = Cover::Placeholder;
  uint32_t coverTrackId_ = 0;
  MusicLinkArtwork art_;  // pointer into MusicLink's buffer (only while artValid_)
  bool artValid_ = false;
  uint32_t artStaleSince_ = 0;
  JPEGDEC* jpeg_ = nullptr;
  uint8_t* band_ = nullptr;
  void* jpegMem_ = nullptr;      // the decoder's memory (jpeg_ lives in it unless lent)
  uint8_t* bandLent_ = nullptr;  // band_ / copy_ while lent (lendMemory .. returnMemory)
  uint16_t* copyLent_ = nullptr;
  uint16_t* copyArt_ = nullptr;                 // copy_ while it holds the line pictures (v1.6)
  nptui::LyricsSource* artSrc_ = nullptr;       // who has it
  bool lent_ = false;
  // v1.5 cover colours for the lyrics
  bool lyColOn_ = false;
  uint8_t lyColMain_[3] = {0, 0, 0}, lyColSecond_[3] = {0, 0, 0};
  uint8_t lyColK_[kMaxH] = {};  // the gradient's brightness per row (x255)   // (kBandRows + 1) x S x RGB888
  uint16_t* copy_ = nullptr;  // P x P RGB565, tone-mapped + dithered for the paused position
  // v1.10 living cover: copy_'s memory while the cover moves (holds the moving parts)
  uint16_t* motionMem_ = nullptr;
  uint8_t* motionOwn_ = nullptr;  // 1.9.2: the parts' own heap block when there's no copy
  size_t motionOwnBytes_ = 0;
  nptui::CoverMotion motion_;
  bool motionOn_ = false;
  uint32_t motionT0_ = 0, motionNext_ = 0;
  uint32_t motionTriedVer_ = 0, motionTriedArt_ = 0, motionTriedTrack_ = 0;
  bool copyValid_ = false;
  Frame copyFrame_ = {};
  Frame scr_ = {};
  Resampler res_[2] = {};
  int nRes_ = 0;
  int imgW_ = 0, imgH_ = 0, bandY0_ = 0;
  uint32_t lastJpegMs_ = 0;

  // animation
  Anim anim_ = {false, 1.0f, 1.0f, 0, 0};
  float shownScale_ = kPausedScale;
  Frame shown_ = {};

  // track
  bool hasTrack_ = false;
  uint32_t trackId_ = 0;
  uint32_t durationMs_ = 0;
  uint32_t positionMs_ = 0;
  bool playing_ = false;
  int barFill_ = -1;
  uint32_t lastMarquee_ = 0, lastProgress_ = 0, lastAnim_ = 0;
  uint32_t animStep_ = 0;
};
