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

#include "InterFonts.h"

// At namespace scope so the file also builds as C++11 (arduino-esp32 2.0.x), where odr-used
// static constexpr class members need a separate definition.
namespace nptui {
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
}  // namespace nptui

template <class Gfx, class Sprite>
class NowPlayingUI {
 public:
  explicit NowPlayingUI(Gfx& tft) : tft_(tft), titleSpr_(&tft), bodySpr_(&tft) {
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
    if (!fontsLoaded_) {  // sprites keep their font (glyph metrics ~6 KB each, bitmaps in flash)
      titleSpr_.setColorDepth(16);
      bodySpr_.setColorDepth(16);
      titleSpr_.loadFont(InterSemiBold20);
      bodySpr_.loadFont(InterRegular16);
      fontsLoaded_ = true;
    }
    computeLayout();
    for (int i = 0; i < 2; ++i) {
      Line& l = lines_[i];
      l.spr = i == 0 ? &titleSpr_ : &bodySpr_;
      l.x = L_.textX;
      l.w = L_.textW;
      l.y = L_.lineY[i];
      l.h = L_.lineH[i];
    }
    spritesOk_ = titleSpr_.createSprite(L_.textW, L_.lineH[0]) != nullptr &&
                 bodySpr_.createSprite(L_.textW, L_.lineH[1]) != nullptr;
    if (jpeg_ == nullptr) jpeg_ = new (std::nothrow) JPEGDEC();
    if (band_ == nullptr) band_ = static_cast<uint8_t*>(malloc(bandBytes()));
    if (copy_ == nullptr) copy_ = static_cast<uint16_t*>(malloc(copyBytes()));
    buildLut();
    setTheme(nptui::kNeutral, false);
    shownScale_ = kPausedScale;
    return static_cast<uint16_t>(L_.S);
  }

  bool spritesOk() const { return spritesOk_; }
  bool decoderOk() const { return jpeg_ != nullptr && band_ != nullptr; }
  bool coverCopyOk() const { return copy_ != nullptr; }
  // Bytes this UI holds on the heap besides the text sprites (for the [mem] log).
  uint32_t coverCopyBytes() const { return copy_ ? copyBytes() : 0; }
  uint32_t decoderBytes() const {
    return (jpeg_ ? static_cast<uint32_t>(sizeof(JPEGDEC)) : 0) + (band_ ? bandBytes() : 0);
  }
  // Gives the paused-size copy back to the heap (animation then decodes every frame).
  void releaseCoverCopy() {
    free(copy_);
    copy_ = nullptr;
    copyValid_ = false;
  }
  uint16_t pausedSize() const { return static_cast<uint16_t>(L_.P); }

  void setDeviceName(const char* name) { snprintf(deviceName_, sizeof deviceName_, "%s", name); }

  // ---- state changes (call from MusicLink callbacks) ----
  void showWaiting() {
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
    hasTrack_ = true;
    trackId_ = t.id;
    durationMs_ = t.durationMs;
    setLineText(0, t.title[0] ? t.title : "Unknown title");
    setLineText(1, t.artist);
    if (screen_ != Screen::NowPlaying) return;
    if (newTrack) {
      // keep the old cover briefly: the new one usually follows within a second
      if (cover_ == Cover::Art && coverTrackId_ != trackId_) artStaleSince_ = millis();
      barFill_ = -1;
    }
    renderLines(false);
    drawProgress(newTrack);
  }

  void setPlaying(bool playing) {
    if (playing == playing_) return;
    playing_ = playing;
    if (!canDraw() || screen_ != Screen::NowPlaying || shown_.d == 0) {
      shownScale_ = targetScale();
      return;
    }
    startAnimation(targetScale());
  }

  // `a` must stay valid until the next artwork callback (MusicLink guarantees this).
  void setArtwork(const MusicLinkArtwork& a) {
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
    if (screen_ == Screen::NowPlaying) drawAll();
  }

  void clearArtwork(uint32_t trackId) {
    forgetArt();  // MusicLink released our buffer; the pixels in the copy stay valid
    if (hasTrack_ && trackId != trackId_) return;
    artStaleSince_ = 0;
    copyValid_ = false;
    cover_ = Cover::Placeholder;
    setTheme(nptui::kNeutral, false);
    if (screen_ == Screen::NowPlaying) drawAll();
  }

  // Call every loop(): animation, marquee, progress hairline.
  void update(uint32_t positionMs, uint32_t durationMs) {
    if (!canDraw()) return;
    const uint32_t now = millis();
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
  }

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
  };

  struct Anim {
    bool active;
    float from, to;
    uint32_t start, dur;
  };

  uint32_t copyBytes() const { return static_cast<uint32_t>(L_.P) * L_.P * 2; }
  uint32_t bandBytes() const { return static_cast<uint32_t>(kBandRows + 1) * L_.S * 3; }
  bool canDraw() const { return screen_ != Screen::None && !testMode_; }
  float targetScale() const { return playing_ ? 1.0f : kPausedScale; }

  // The art buffer behind art_ belongs to MusicLink and may be reused after the next
  // artwork / clear / session / disconnect callback: never keep a pointer past that.
  void forgetArt() {
    art_ = MusicLinkArtwork();
    artValid_ = false;
  }
  bool canDecode() const { return artValid_ && jpeg_ != nullptr && band_ != nullptr; }

  // ---------------------------------------------------------------------------
  // Layout
  // ---------------------------------------------------------------------------
  void computeLayout() {
    Layout& L = L_;
    const int titleH = titleSpr_.fontHeight() + 1;  // Inter 20 px: 21 above + 5 below the baseline
    const int bodyH = bodySpr_.fontHeight() + 1;    // Inter 16 px: 16 + 4
    L.lineH[0] = titleH;
    L.lineH[1] = bodyH;
    if (W_ * 100 > H_ * 115) {
      // Landscape: cover on the left, title / artist to the right of it, vertically centred.
      int s = H_ - 44;
      if (s > W_ * 55 / 100) s = W_ * 55 / 100;
      L.S = s;
      L.artX = 12;
      L.artY = (H_ - s) / 2;
      L.textX = L.artX + s + 18;
      L.textW = W_ - L.textX - 10;
      L.stage = {0, 0, L.textX - 4, H_};
      L.lineY[0] = L.artY + s / 2 - (titleH + bodyH) / 2 - (showProgress_ ? 5 : 0);
    } else {
      // Portrait: big cover on top, the two lines under it, left-aligned with the cover.
      int s = W_ - 20;
      if (s > H_ - 100) s = H_ - 100;
      L.S = s;
      L.artX = (W_ - s) / 2;
      L.artY = 14;
      L.textX = L.artX;
      L.textW = s;
      L.stage = {0, 0, W_, L.artY + s + s * 8 / 100};  // room for the spring + shadow
      L.lineY[0] = L.stage.h;
    }
    if (L.S > kMaxCover * 100 / 103) L.S = kMaxCover * 100 / 103;
    L.lineY[1] = L.lineY[0] + titleH;
    L.progY = L.lineY[1] + bodyH + 7;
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
  bool decodeArt(const Frame* screen, bool toCopy) {
    if (!canDecode()) return false;
    if (toCopy && copy_ == nullptr) toCopy = false;
    if (screen == nullptr && !toCopy) return false;
    JPEGDEC& j = *jpeg_;
    if (!j.openRAM(const_cast<uint8_t*>(art_.data), static_cast<int>(art_.length), jpegBandCb)) return false;
    int w = j.getWidth(), h = j.getHeight(), opt = 0;
    // The phone sends exactly S x S; scale down by powers of two if it ever sends more.
    while ((w > L_.S || h > L_.S) && opt < JPEG_SCALE_EIGHTH) {
      opt = opt == 0 ? JPEG_SCALE_HALF : opt * 2;
      w = (w + 1) / 2;
      h = (h + 1) / 2;
    }
    if (w > L_.S || h > L_.S || w < 2 || h < 2) {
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
    return r;
  }

  static int jpegBandCb(JPEGDRAW* d) { return static_cast<NowPlayingUI*>(d->pUser)->onJpegBlock(d); }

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
      if (rs.toCopy) {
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
    if (!canDraw()) return;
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
  }

  void fillBgOutsideStage() {
    Rect ex[4];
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
    for (int y = 0; y < H_; ++y) {
      int x0s[4], x1s[4], k = 0;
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
    if (fontsLoaded_ && titleSpr_.textWidth("Waiting for phone...") > L_.textW) base = "Waiting";
    snprintf(buf, sizeof buf, "%s%.*s", base, static_cast<int>(step % 4), "...");
    setLineText(0, buf);
    if (canDraw()) renderLines(false);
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
    if (!spritesOk_ || !canDraw()) return;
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
    if (!showProgress_ || screen_ != Screen::NowPlaying || !hasTrack_ || !canDraw()) return;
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
    tft_.loadFont(font);
    tft_.setTextDatum(1);  // top centre
    tft_.setTextColor(color, bg);
    tft_.drawString(clean, cx, y);
    tft_.unloadFont();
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

  // ---------------------------------------------------------------------------
  Gfx& tft_;
  Sprite titleSpr_, bodySpr_;
  bool fontsLoaded_ = false;
  bool spritesOk_ = false;
  bool showProgress_ = false;
  Line lines_[2];
  Layout L_ = {};
  int W_ = 0, H_ = 0;
  Screen screen_ = Screen::None;
  bool testMode_ = false;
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
  uint8_t* band_ = nullptr;   // (kBandRows + 1) x S x RGB888
  uint16_t* copy_ = nullptr;  // P x P RGB565, tone-mapped + dithered for the paused position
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
