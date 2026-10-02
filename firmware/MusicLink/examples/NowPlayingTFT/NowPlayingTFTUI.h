// NowPlayingTFTUI.h — the Apple-Music-style "now playing" screen for TFT_eSPI displays.
//
// Same look and behaviour as the LovyanGFX NowPlayingDisplay example, rebuilt on
// TFT_eSPI (+ JPEGDEC for the cover, + Inter smooth fonts):
//   * portrait: big cover on top, title / artist, progress bar, times, controls row;
//     landscape: cover left, title / artist / album right, progress + controls below;
//   * background = the cover's dominant colour fading to black, stored per row in bgRow_,
//     so any rectangle can be repainted without redrawing the whole screen;
//   * text lines are rendered into sprites (anti-aliased Inter, marquee when too long);
//     the progress bar redraws only the newly elapsed pixels; times redraw once a second;
//   * the cover is decoded strip by strip straight into its place on screen, with the
//     rounded corners applied to each strip before it is sent (no square-corner flash).
#pragma once

#include <JPEGDEC.h>  // before TFT_eSPI.h (it includes <FS.h> with FS_NO_GLOBALS)
#include <MusicLink.h>
#include <TFT_eSPI.h>
#include <math.h>
#include <string.h>

#include <new>

#include "InterFonts.h"

// Colours (float RGB 0..255). At namespace scope so the file also builds as C++11
// (arduino-esp32 2.0.x), where odr-used static constexpr class members need a definition.
namespace nptui {
struct RGB {
  float r, g, b;
};
static const RGB kNeutral = {72, 72, 82};      // no artwork: cool dark grey
static const RGB kWhite = {255, 255, 255};
static const RGB kSecondary = {235, 235, 245};  // iOS secondary label
}  // namespace nptui

class NowPlayingTFTUI {
 public:
  explicit NowPlayingTFTUI(TFT_eSPI& tft) : tft_(tft), titleSpr_(&tft), bodySpr_(&tft), timeSpr_(&tft) {}

  // Call after tft.init() / setRotation(). Returns the artwork edge length (pixels) to
  // request from the phone.
  uint16_t begin() {
    W_ = tft_.width();
    H_ = tft_.height();
    tft_.setSwapBytes(true);  // our pixel buffers are native-endian RGB565
    // Sprites keep their font loaded (glyph metrics ~6 KB each, bitmaps stay in flash).
    titleSpr_.setColorDepth(16);
    bodySpr_.setColorDepth(16);
    timeSpr_.setColorDepth(16);
    titleSpr_.loadFont(InterSemiBold20);
    bodySpr_.loadFont(InterRegular16);
    timeSpr_.loadFont(InterMedium14Time);
    computeLayout();
    for (int i = 0; i < 3; ++i) {
      Line& l = lines_[i];
      l.spr = i == 0 ? &titleSpr_ : &bodySpr_;  // artist and album share one sprite
      l.x = L_.textX;
      l.w = L_.textW;
      l.y = L_.lineY[i];
      l.h = L_.lineH[i];
      l.visible = L_.lineY[i] >= 0;
    }
    spritesOk_ = titleSpr_.createSprite(L_.textW, L_.lineH[0]) != nullptr &&
                 bodySpr_.createSprite(L_.textW, L_.lineH[1]) != nullptr &&
                 timeSpr_.createSprite(kTimeW, L_.timeH) != nullptr;
    computeCorner();
    setTheme(nptui::kNeutral, false);
    return static_cast<uint16_t>(L_.art);
  }

  bool spritesOk() const { return spritesOk_; }
  void setDeviceName(const char* name) { snprintf(deviceName_, sizeof deviceName_, "%s", name); }

  // ---- state changes (call from MusicLink callbacks) ----
  void showWaiting() {
    screen_ = Screen::Waiting;
    forgetArt();  // the library reclaims the art buffer on disconnect
    artStaleSince_ = 0;
    drawWaiting();
  }

  void showConnected() {
    screen_ = Screen::NowPlaying;
    resetTrack("Connected", "Play music on your phone");
    forgetArt();
    artStaleSince_ = 0;
    setTheme(nptui::kNeutral, false);
    drawAll();
  }

  void showIdle() {
    if (screen_ == Screen::Waiting) return;
    resetTrack("Not Playing", "Open Apple Music");
    forgetArt();
    artStaleSince_ = 0;
    setTheme(nptui::kNeutral, false);
    drawAll();
  }

  void setTrack(const MusicLinkTrack& t) {
    const bool newTrack = t.id != trackId_ || !hasTrack_;
    hasTrack_ = true;
    trackId_ = t.id;
    durationMs_ = t.durationMs;
    setLineText(0, t.title[0] ? t.title : "Unknown title");
    setLineText(1, t.artist);
    setLineText(2, "");
    if (screen_ != Screen::NowPlaying) return;
    if (newTrack) {
      if (artShown_ && artTrackId_ != trackId_) artStaleSince_ = millis();  // keep old art briefly
      barFill_ = -1;
      shownSecond_[0] = shownSecond_[1] = -2;
    }
    renderLines(true);
    drawProgress(true);
  }

  void setPlaying(bool playing) {
    if (playing == playing_) return;
    playing_ = playing;
    if (screen_ == Screen::NowPlaying) drawPlayGlyph();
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
    setTheme(artValid_ ? dominantColor() : nptui::kNeutral, artValid_);
    if (screen_ == Screen::NowPlaying) drawAll();
  }

  void clearArtwork(uint32_t trackId) {
    if (hasTrack_ && trackId != trackId_) {
      forgetArt();  // MusicLink released our buffer; the pixels on screen stay
      return;
    }
    forgetArt();
    artStaleSince_ = 0;
    setTheme(nptui::kNeutral, false);
    if (screen_ == Screen::NowPlaying) drawAll();
  }

  // Call every loop(): marquee, progress bar, clock, animations.
  void update(uint32_t positionMs, uint32_t durationMs) {
    const uint32_t now = millis();
    if (screen_ == Screen::Waiting) {
      if (now - lastAnim_ >= 350) {
        lastAnim_ = now;
        drawWaitingDots(++animStep_);
      }
      return;
    }
    if (artStaleSince_ != 0 && now - artStaleSince_ > kArtTimeoutMs) {  // no art came: placeholder
      artStaleSince_ = 0;
      clearArtwork(trackId_);
    }
    if (now - lastMarquee_ >= kMarqueeFrameMs) {
      lastMarquee_ = now;
      renderLines(false);
    }
    if (now - lastProgress_ >= 100) {
      lastProgress_ = now;
      positionMs_ = positionMs;
      if (durationMs != 0) durationMs_ = durationMs;
      drawProgress(false);
      drawTimes(false);
    }
  }

  bool playing() const { return playing_; }
  // Waiting for a phone, or connected with nothing playing (for backlight dimming).
  bool idle() const { return screen_ == Screen::Waiting || !hasTrack_; }
  uint32_t lastJpegMs() const { return lastJpegMs_; }

  // Shown instead of the UI when the TFT_eSPI library was compiled with other settings
  // than build_opt.h says (stale build) — see NowPlayingTFT.ino.
  void showError(const char* line1, const char* line2) {
    tft_.fillScreen(tft_.color565(120, 0, 0));
    tft_.setTextFont(1);
    tft_.setTextSize(2);
    tft_.setTextDatum(TC_DATUM);
    tft_.setTextColor(tft_.color565(255, 255, 255), tft_.color565(120, 0, 0));
    tft_.drawString(line1, W_ / 2, H_ / 2 - 20);
    tft_.setTextSize(1);
    tft_.drawString(line2, W_ / 2, H_ / 2 + 10);
  }

 private:
  static constexpr int kTimeW = 64;
  static constexpr uint32_t kMarqueeFrameMs = 33;
  static constexpr uint32_t kMarqueePauseMs = 2500;
  static constexpr int kMarqueeGap = 36;
  static constexpr uint32_t kArtTimeoutMs = 3000;
  static constexpr int kMaxH = 320;   // tallest supported panel (rows of bgRow_)
  static constexpr int kMaxCorner = 24;

  using RGB = nptui::RGB;

  enum class Screen { Waiting, NowPlaying };

  struct Layout {
    int art = 0, artX = 0, artY = 0, artR = 0;
    int textX = 0, textW = 0;
    int lineY[3] = {-1, -1, -1};
    int lineH[3] = {0, 0, 0};
    int barX = 0, barY = 0, barW = 0, barH = 4;
    int timeY = 0, timeH = 12;
    bool controls = false;
    int ctrlY = 0;  // centre of the controls row
    int glyphX = 0, glyphY = 0, glyphS = 12;  // small play/pause glyph when no controls row
    int dotX = 0, dotY = 0;  // connection indicator
  };

  struct Line {
    TFT_eSprite* spr = nullptr;
    int x = 0, y = 0, w = 0, h = 0;
    bool visible = false;
    char text[musiclink::kStringCapacity] = {};
    int textW = 0;
    int offset = 0;
    uint32_t pauseUntil = 0;
    bool dirty = true;
  };

  struct Rect {
    int x, y, w, h;
  };

  // The art buffer behind art_ belongs to MusicLink and may be reused after the next
  // artwork / clear / session / disconnect callback: never keep a pointer past that.
  // (What is already on screen stays; artShown_/artTrackId_ describe those pixels.)
  void forgetArt() {
    art_ = MusicLinkArtwork();
    artValid_ = false;
  }

  // ---------------------------------------------------------------------------
  // Layout (same proportions as the LovyanGFX example)
  // ---------------------------------------------------------------------------
  void computeLayout() {
    Layout& L = L_;
    const int titleH = titleSpr_.fontHeight() + 1;  // Inter 20 px: 21 above + 5 below the baseline
    const int bodyH = bodySpr_.fontHeight() + 1;    // Inter 16 px: 16 + 4
    L.timeH = timeSpr_.fontHeight() + 3;            // digits only
    const int m = W_ >= 300 ? 12 : 8;

    if (W_ * 100 > H_ * 115) {
      // Landscape: art on the left, title/artist/album on the right, progress below.
      const int bottom = 6 + L.barH + 5 + L.timeH;  // bar + times
      const bool controls = H_ - 2 * m - bottom >= 200;
      int art = H_ - 2 * m - bottom - 8 - (controls ? 34 : 0);
      if (art > W_ * 48 / 100) art = W_ * 48 / 100;
      L.art = art;
      L.artX = m;
      L.artY = m;
      L.artR = art / 18 + 2;
      L.textX = m + art + 12;
      L.textW = W_ - L.textX - m;
      const int block = titleH + bodyH * 2;
      int y = L.artY + (art - block) / 2;
      if (y < m) y = m;
      L.lineY[0] = y;
      L.lineH[0] = titleH;
      L.lineY[1] = y + titleH;
      L.lineH[1] = bodyH;
      L.lineY[2] = y + titleH + bodyH;
      L.lineH[2] = bodyH;
      L.barX = m;
      L.barW = W_ - 2 * m;
      L.barY = L.artY + art + 10;
      L.timeY = L.barY + L.barH + 5;
      L.controls = H_ - (L.timeY + L.timeH) >= 34;
      L.ctrlY = (L.timeY + L.timeH + H_) / 2;
      L.glyphS = 11;
      L.glyphX = W_ / 2;
      L.glyphY = L.timeY + L.timeH / 2;
      L.dotX = W_ - 6;
      L.dotY = 6;
      return;
    }

    // Portrait / square: art on top, text left-aligned below it.
    const bool controls = H_ * 100 >= W_ * 125;
    const int bottom = 5 + titleH + bodyH + 7 + L.barH + 5 + L.timeH + (controls ? 40 : 3) + m;
    int art = H_ - m - bottom;
    if (art > W_ - 2 * m) art = W_ - 2 * m;
    if (art > W_ - 2 * m) art = W_ - 2 * m;
    L.art = art;
    L.artX = (W_ - art) / 2;
    L.artY = m;
    L.artR = art / 18 + 2;
    L.textX = L.artX;
    L.textW = art;
    if (L.textW < W_ - 4 * m) {  // small art: use more of the width for text
      L.textX = 2 * m;
      L.textW = W_ - 4 * m;
    }
    L.lineY[0] = L.artY + art + 5;
    L.lineH[0] = titleH;
    L.lineY[1] = L.lineY[0] + titleH;
    L.lineH[1] = bodyH;
    L.lineY[2] = L.lineY[1] + bodyH;
    L.lineH[2] = bodyH;
    L.barX = L.textX;
    L.barW = L.textW;
    L.barY = L.lineY[1] + bodyH + 7;
    L.timeY = L.barY + L.barH + 5;
    L.controls = controls;
    L.ctrlY = L.timeY + L.timeH + 20;
    L.glyphS = 11;
    L.glyphX = W_ / 2;
    L.glyphY = L.timeY + L.timeH / 2;
    L.dotX = W_ - 6;
    L.dotY = 6;
  }

  // Width of the background showing in each corner row of the rounded cover.
  void computeCorner() {
    cornerR_ = L_.artR < kMaxCorner ? L_.artR : kMaxCorner;
    for (int dy = 0; dy < cornerR_; ++dy) {
      const float yy = cornerR_ - dy - 0.5f;
      int inset = cornerR_ - static_cast<int>(floorf(sqrtf(static_cast<float>(cornerR_ * cornerR_) - yy * yy) + 0.5f));
      cornerInset_[dy] = inset > 0 ? inset : 0;
    }
  }

  int cornerInsetAt(int row, int size) const {  // row inside a size x size rounded square
    if (row < cornerR_) return cornerInset_[row];
    if (row >= size - cornerR_) return cornerInset_[size - 1 - row];
    return 0;
  }

  // ---------------------------------------------------------------------------
  // Colour helpers & theme
  // ---------------------------------------------------------------------------
  static uint16_t c565(const RGB& c) {
    auto cl = [](float v) { return static_cast<uint8_t>(v < 0 ? 0 : (v > 255 ? 255 : v)); };
    const uint8_t r = cl(c.r), g = cl(c.g), b = cl(c.b);
    return static_cast<uint16_t>(((r & 0xF8) << 8) | ((g & 0xFC) << 3) | (b >> 3));
  }
  static RGB mix(const RGB& a, const RGB& b, float t) {
    return {a.r + (b.r - a.r) * t, a.g + (b.g - a.g) * t, a.b + (b.b - a.b) * t};
  }
  static RGB rgbOf(uint16_t c) {
    return {static_cast<float>(((c >> 11) & 0x1F) * 255 / 31), static_cast<float>(((c >> 5) & 0x3F) * 255 / 63),
            static_cast<float>((c & 0x1F) * 255 / 31)};
  }

  // Background = the art's dominant colour, darkened so white text stays readable,
  // fading to near-black at the bottom (Apple Music style).
  void setTheme(RGB base, bool fromArt) {
    const float lum = 0.299f * base.r + 0.587f * base.g + 0.114f * base.b;
    const float target = fromArt ? 92.0f : 60.0f;
    float k = lum > 1 ? target / lum : 1.0f;
    if (k > 1.6f) k = 1.6f;
    RGB top = {base.r * k, base.g * k, base.b * k};
    const float mx = fmaxf(top.r, fmaxf(top.g, top.b));  // keep it from getting garish
    if (mx > 170) top = {top.r * 170 / mx, top.g * 170 / mx, top.b * 170 / mx};
    const RGB bottom = {top.r * 0.10f + 4, top.g * 0.10f + 4, top.b * 0.10f + 5};
    for (int y = 0; y < H_ && y < kMaxH; ++y) {
      const float t = static_cast<float>(y) / (H_ - 1);
      bgRow_[y] = c565(mix(top, bottom, powf(t, 0.85f)));
    }
  }

  uint16_t bgAt(int y) const {
    const int last = (H_ < kMaxH ? H_ : kMaxH) - 1;
    return bgRow_[y < 0 ? 0 : (y > last ? last : y)];
  }
  uint16_t tint(int y, const RGB& c, float alpha) const { return c565(mix(rgbOf(bgAt(y)), c, alpha)); }

  void fillBg(int x, int y, int w, int h) {
    if (w <= 0) return;
    for (int r = 0; r < h; ++r) tft_.drawFastHLine(x, y + r, w, bgAt(y + r));
  }

  // ---------------------------------------------------------------------------
  // JPEG (JPEGDEC): dominant colour from a 1/8-scale decode, cover drawn strip by strip
  // ---------------------------------------------------------------------------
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
    JPEGDEC* jpeg = new (std::nothrow) JPEGDEC();
    if (jpeg == nullptr) return nptui::kNeutral;
    ColourSum sum;
    if (jpeg->openRAM(const_cast<uint8_t*>(art_.data), static_cast<int>(art_.length), jpegSumCb)) {
      jpeg->setUserPointer(&sum);
      jpeg->setPixelType(RGB565_LITTLE_ENDIAN);
      jpeg->decode(0, 0, JPEG_SCALE_EIGHTH);  // DC coefficients only: very fast
      jpeg->close();
    }
    delete jpeg;
    if (sum.n == 0 || sum.w <= 0.0f) return nptui::kNeutral;
    const RGB vivid = {sum.r / sum.w, sum.g / sum.w, sum.b / sum.w};
    const RGB avg = {sum.ar / sum.n, sum.ag / sum.n, sum.ab / sum.n};
    return mix(avg, vivid, 0.75f);
  }

  // One decoded block: paint the rounded corners (in cover coordinates) and send it.
  static int jpegDrawCb(JPEGDRAW* d) {
    NowPlayingTFTUI& ui = *static_cast<NowPlayingTFTUI*>(d->pUser);
    const int s = ui.L_.art;
    for (int j = 0; j < d->iHeight; ++j) {
      const int row = ui.decodeOy_ + d->y + j;  // row inside the cover square
      const int inset = ui.cornerInsetAt(row, s);
      if (inset == 0) continue;
      uint16_t* px = d->pPixels + j * d->iWidth;
      for (int i = 0; i < d->iWidth; ++i) {
        const int col = ui.decodeOx_ + d->x + i;
        if (col < inset || col >= s - inset) px[i] = ui.bgAt(ui.L_.artY + row);
      }
    }
    // The viewport is the image rectangle: MCU padding at the right/bottom edge is clipped.
    ui.tft_.pushImage(d->x, d->y, d->iWidth, d->iHeight, d->pPixels);
    return 1;
  }

  bool drawCover() {
    JPEGDEC* jpeg = new (std::nothrow) JPEGDEC();
    if (jpeg == nullptr) return false;
    bool ok = false;
    const uint32_t t0 = millis();
    if (jpeg->openRAM(const_cast<uint8_t*>(art_.data), static_cast<int>(art_.length), jpegDrawCb)) {
      const int s = L_.art;
      int w = jpeg->getWidth(), h = jpeg->getHeight(), opt = 0;
      // The phone sends exactly art x art; scale down by powers of two if it ever doesn't.
      while ((w > s || h > s) && opt < JPEG_SCALE_EIGHTH) {
        opt = opt == 0 ? JPEG_SCALE_HALF : opt * 2;
        w = (w + 1) / 2;
        h = (h + 1) / 2;
      }
      if (w < s || h < s) drawTile(L_.artX, L_.artY, s);  // smaller image: centre it on a tile
      decodeOx_ = (s - w) / 2;
      decodeOy_ = (s - h) / 2;
      jpeg->setUserPointer(this);
      jpeg->setPixelType(RGB565_LITTLE_ENDIAN);
      tft_.setViewport(L_.artX + decodeOx_, L_.artY + decodeOy_, w < s ? w : s, h < s ? h : s);
      tft_.startWrite();
      ok = jpeg->decode(0, 0, opt) == 1;
      tft_.endWrite();
      tft_.resetViewport();
      jpeg->close();
    }
    delete jpeg;
    lastJpegMs_ = millis() - t0;
    return ok;
  }

  // ---------------------------------------------------------------------------
  // Full redraw
  // ---------------------------------------------------------------------------
  // Paints the background on every row, skipping the given rectangles (they are about to
  // be covered by opaque sprites or the artwork, so painting them first would flash).
  void fillBgExcept(const Rect* rects, int n) {
    for (int y = 0; y < H_; ++y) {
      int x0s[8], x1s[8], k = 0;
      for (int i = 0; i < n && k < 8; ++i) {
        const Rect& r = rects[i];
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
      const uint16_t c = bgAt(y);
      int x = 0;
      for (int i = 0; i < k; ++i) {
        if (x0s[i] > x) tft_.drawFastHLine(x, y, x0s[i] - x, c);
        if (x1s[i] > x) x = x1s[i];
      }
      if (x < W_) tft_.drawFastHLine(x, y, W_ - x, c);
    }
  }

  void drawAll() {
    Rect keep[6];
    int n = 0;
    keep[n++] = {L_.artX, L_.artY, L_.art, L_.art};
    for (const Line& l : lines_)
      if (l.visible) keep[n++] = {l.x, l.y, l.w, l.h};
    keep[n++] = {timeX(false), L_.timeY, kTimeW, L_.timeH};
    keep[n++] = {timeX(true), L_.timeY, kTimeW, L_.timeH};
    tft_.startWrite();
    fillBgExcept(keep, n);
    tft_.endWrite();
    // Text and controls first, the (slow) JPEG decode last: nothing is blank meanwhile.
    for (Line& l : lines_) l.dirty = true;
    renderLines(true);
    barFill_ = -1;
    shownSecond_[0] = shownSecond_[1] = -2;
    drawProgress(true);
    drawTimes(true);
    drawControls();
    drawPlayGlyph();
    drawConnectionDot();
    drawArt();
  }

  void drawArt() {
    const int x = L_.artX, y = L_.artY, s = L_.art, r = L_.artR;
    if (artValid_ && drawCover()) {
      artShown_ = true;
      artTrackId_ = art_.trackId;
    } else {
      drawPlaceholder(x, y, s);
      artShown_ = false;
    }
    // soft shadow under the art (5 rows: the title line starts 5 px below the art and the
    // art is drawn last, so the shadow must not reach into it)
    tft_.startWrite();
    for (int i = 0; i < 5; ++i) {
      const int yy = y + s + i;
      if (yy >= H_) break;
      tft_.drawFastHLine(x + r, yy, s - 2 * r, tint(yy, {0, 0, 0}, 0.30f * (1.0f - i / 6.0f)));
    }
    tft_.endWrite();
  }

  // Grey rounded tile with a vertical gradient (corners already rounded).
  void drawTile(int x, int y, int s) {
    tft_.startWrite();
    for (int i = 0; i < s; ++i) {
      const float t = static_cast<float>(i) / s;
      const int inset = cornerInsetAt(i, s);
      tft_.drawFastHLine(x + inset, y + i, s - 2 * inset, c565(mix({68, 68, 74}, {40, 40, 44}, t)));
      if (inset > 0) {
        tft_.drawFastHLine(x, y + i, inset, bgAt(y + i));
        tft_.drawFastHLine(x + s - inset, y + i, inset, bgAt(y + i));
      }
    }
    tft_.endWrite();
  }

  void drawPlaceholder(int x, int y, int s) {
    drawTile(x, y, s);
    drawNote(x + s / 2, y + s / 2, s * 4 / 10, tft_.color565(150, 150, 158));
  }

  // Beamed eighth notes centred at (cx, cy), `size` pixels tall.
  void drawNote(int cx, int cy, int size, uint16_t color) {
    const int headRx = size * 17 / 100 + 1, headRy = size * 12 / 100 + 1;
    const int stem = size * 6 / 100 + 1;
    const int lx = cx - size * 28 / 100, rx = cx + size * 28 / 100;
    const int ly = cy + size * 34 / 100, ry = cy + size * 26 / 100;
    const int top = cy - size * 46 / 100;
    const int beam = size * 16 / 100 + 1;
    tft_.startWrite();
    tft_.fillEllipse(lx, ly, headRx, headRy, color);
    tft_.fillEllipse(rx, ry, headRx, headRy, color);
    const int lsx = lx + headRx - stem, rsx = rx + headRx - stem;
    tft_.fillRect(lsx, top + 4, stem, ly - top - 4, color);
    tft_.fillRect(rsx, top - 2, stem, ry - top + 2, color);
    tft_.fillTriangle(lsx, top + 4, rsx + stem, top - 2, rsx + stem, top - 2 + beam, color);
    tft_.fillTriangle(lsx, top + 4, lsx, top + 4 + beam, rsx + stem, top - 2 + beam, color);
    tft_.endWrite();
  }

  // ---------------------------------------------------------------------------
  // Text lines (sprites; marquee when too long)
  // ---------------------------------------------------------------------------
  void setLineText(int i, const char* s) {
    Line& l = lines_[i];
    char clean[sizeof l.text];
    displayText(s, clean, sizeof clean);
    if (strcmp(l.text, clean) == 0) return;
    memcpy(l.text, clean, sizeof clean);
    l.dirty = true;
    l.offset = 0;
    l.pauseUntil = millis() + kMarqueePauseMs;
    if (l.spr != nullptr) l.textW = l.spr->textWidth(l.text);
  }

  void resetTrack(const char* title, const char* subtitle) {
    hasTrack_ = false;
    trackId_ = 0;
    durationMs_ = 0;
    positionMs_ = 0;
    playing_ = false;
    artStaleSince_ = 0;
    setLineText(0, title);
    setLineText(1, subtitle);
    setLineText(2, "");
  }

  void renderLines(bool force) {
    if (!spritesOk_) return;
    const uint32_t now = millis();
    for (int i = 0; i < 3; ++i) {
      Line& l = lines_[i];
      if (!l.visible) continue;
      const bool scroll = l.textW > l.w;
      if (scroll && now >= l.pauseUntil) {
        l.offset += 1;
        if (l.offset >= l.textW + kMarqueeGap) {
          l.offset = 0;
          l.pauseUntil = now + kMarqueePauseMs;
        }
        l.dirty = true;
      }
      if (!l.dirty && !force) continue;
      renderLine(l, i == 0 ? nptui::kWhite : nptui::kSecondary, i == 0 ? 1.0f : (i == 1 ? 0.62f : 0.45f), scroll);
      l.dirty = false;
    }
  }

  void renderLine(Line& l, const RGB& color, float alpha, bool scroll) {
    TFT_eSprite& s = *l.spr;  // artist + album share bodySpr_: pushes are blocking (no DMA)
    for (int r = 0; r < l.h; ++r) s.drawFastHLine(0, r, l.w, bgAt(l.y + r));
    s.setTextDatum(TL_DATUM);
    s.setTextColor(tint(l.y + l.h / 2, color, alpha));  // one colour = blend with the sprite's pixels
    const int ty = 1;
    if (!scroll) {
      s.drawString(l.text, 0, ty);
    } else {
      for (int copy = 0; copy < 2; ++copy) {
        const int x = -l.offset + copy * (l.textW + kMarqueeGap);
        if (x >= l.w) break;
        s.drawString(l.text, x, ty);
      }
      // fade the edges so text slides in/out softly
      const int fade = 12;
      const uint16_t edge = bgAt(l.y + l.h / 2);
      const bool leftFade = l.offset > 0 || millis() >= l.pauseUntil;
      for (int k = 0; k < fade; ++k) {
        const uint8_t a = static_cast<uint8_t>(255 - (k * 255) / fade);
        for (int r = 0; r < l.h; ++r) {
          if (leftFade) s.drawPixel(k, r, s.alphaBlend(a, edge, s.readPixel(k, r)));
          s.drawPixel(l.w - 1 - k, r, s.alphaBlend(a, edge, s.readPixel(l.w - 1 - k, r)));
        }
      }
    }
    s.pushSprite(l.x, l.y);
  }

  // ---------------------------------------------------------------------------
  // Progress bar, times, controls
  // ---------------------------------------------------------------------------
  float progress() const {
    if (durationMs_ == 0) return 0.0f;
    const float p = static_cast<float>(positionMs_) / durationMs_;
    return p < 0 ? 0 : (p > 1 ? 1 : p);
  }

  void drawProgress(bool full) {
    if (screen_ != Screen::NowPlaying) return; 
    const int fill = static_cast<int>(progress() * L_.barW + 0.5f);
    const uint16_t trackC = tint(L_.barY, nptui::kWhite, 0.22f);
    const uint16_t fillC = tint(L_.barY, nptui::kWhite, 0.85f);
    const uint16_t bg = bgAt(L_.barY + L_.barH / 2);
    if (full || barFill_ < 0) {
      tft_.fillSmoothRoundRect(L_.barX, L_.barY, L_.barW, L_.barH, L_.barH / 2, trackC, bg);
      if (fill > 0) {
        tft_.fillSmoothRoundRect(L_.barX, L_.barY, fill < L_.barH ? L_.barH : fill, L_.barH, L_.barH / 2, fillC, bg);
      }
    } else if (fill > barFill_) {  // only the newly elapsed part
      tft_.fillRect(L_.barX + barFill_, L_.barY, fill - barFill_, L_.barH, fillC);
    } else if (fill < barFill_) {  // seek backwards
      tft_.fillRect(L_.barX + fill, L_.barY, barFill_ - fill, L_.barH, trackC);
    }
    barFill_ = fill;
  }

  // x of the elapsed (remaining = false) / remaining (true) time sprite
  int timeX(bool remaining) const { return remaining ? L_.barX + L_.barW - kTimeW : L_.barX; }

  static void fmtTime(char* out, size_t n, uint32_t ms, bool negative) {
    const uint32_t s = ms / 1000;
    if (s >= 3600) {
      snprintf(out, n, "%s%lu:%02lu:%02lu", negative ? "-" : "", static_cast<unsigned long>(s / 3600),
               static_cast<unsigned long>(s / 60 % 60), static_cast<unsigned long>(s % 60));
    } else {
      snprintf(out, n, "%s%lu:%02lu", negative ? "-" : "", static_cast<unsigned long>(s / 60),
               static_cast<unsigned long>(s % 60));
    }
  }

  void drawTimes(bool force) {
    if (screen_ != Screen::NowPlaying || !spritesOk_) return;
    const int32_t elapsedS = hasTrack_ ? static_cast<int32_t>(positionMs_ / 1000) : -1;
    const uint32_t remain = durationMs_ > positionMs_ ? durationMs_ - positionMs_ : 0;
    const int32_t remainS = (hasTrack_ && durationMs_ > 0) ? static_cast<int32_t>((remain + 999) / 1000) : -1;
    char buf[16];
    if (force || elapsedS != shownSecond_[0]) {
      shownSecond_[0] = elapsedS;
      if (elapsedS < 0) {
        snprintf(buf, sizeof buf, "--:--");
      } else {
        fmtTime(buf, sizeof buf, positionMs_, false);
      }
      renderTime(buf, timeX(false), false);
    }
    if (force || remainS != shownSecond_[1]) {
      shownSecond_[1] = remainS;
      if (remainS < 0) {
        snprintf(buf, sizeof buf, "--:--");
      } else {
        fmtTime(buf, sizeof buf, static_cast<uint32_t>(remainS) * 1000u, true);
      }
      renderTime(buf, timeX(true), true);
    }
  }

  void renderTime(const char* text, int x, bool alignRight) {
    TFT_eSprite& s = timeSpr_;  // elapsed and remaining share this sprite (blocking pushes)
    for (int r = 0; r < L_.timeH; ++r) s.drawFastHLine(0, r, kTimeW, bgAt(L_.timeY + r));
    s.setTextDatum(alignRight ? TR_DATUM : TL_DATUM);
    s.setTextColor(tint(L_.timeY + L_.timeH / 2, nptui::kSecondary, 0.62f));
    s.drawString(text, alignRight ? kTimeW - 1 : 0, 1);
    s.pushSprite(x, L_.timeY);
  }

  void drawControls() {
    if (!L_.controls || screen_ != Screen::NowPlaying) return;
    const int cy = L_.ctrlY, cx = W_ / 2, gap = W_ / 4;
    const uint16_t c = tint(cy, nptui::kWhite, 0.92f);
    drawSkip(cx - gap, cy, 13, false, c);
    drawSkip(cx + gap, cy, 13, true, c);
  }

  void drawSkip(int cx, int cy, int s, bool forward, uint16_t c) {
    const int h = s, w = s * 8 / 10;
    for (int k = 0; k < 2; ++k) {
      const int x = forward ? cx - w + k * w : cx + w - k * w;
      if (forward) {
        tft_.fillTriangle(x, cy - h / 2, x, cy + h / 2, x + w, cy, c);
      } else {
        tft_.fillTriangle(x, cy - h / 2, x, cy + h / 2, x - w, cy, c);
      }
    }
  }

  void drawPlayGlyph() {
    if (screen_ != Screen::NowPlaying) return;
    int cx, cy, s;
    if (L_.controls) {
      cx = W_ / 2;
      cy = L_.ctrlY;
      s = 22;
    } else {
      cx = L_.glyphX;
      cy = L_.glyphY;
      s = L_.glyphS;
    }
    const uint16_t c = tint(cy, nptui::kWhite, 0.92f);
    fillBg(cx - s, cy - s, 2 * s, 2 * s);
    if (playing_) {  // pause: two rounded bars (anti-aliased)
      const int bw = s * 32 / 100 + 1, bh = s + s / 4, gap = s * 26 / 100 + 1;
      const uint16_t bg = bgAt(cy);
      tft_.fillSmoothRoundRect(cx - gap / 2 - bw, cy - bh / 2, bw, bh, bw / 3, c, bg);
      tft_.fillSmoothRoundRect(cx + gap / 2, cy - bh / 2, bw, bh, bw / 3, c, bg);
    } else {  // play: triangle, optically centred
      const int h = s + s / 4, w = h * 87 / 100;
      const int x = cx - w / 2 + s / 10;
      tft_.fillTriangle(x, cy - h / 2, x, cy + h / 2, x + w, cy, c);
    }
  }

  void drawConnectionDot() {
    // small green dot = phone connected (the waiting screen covers "disconnected")
    tft_.fillSmoothCircle(L_.dotX, L_.dotY, 3, tft_.color565(48, 209, 88), bgAt(L_.dotY));
  }

  // ---------------------------------------------------------------------------
  // Waiting screen
  // ---------------------------------------------------------------------------
  void drawWaiting() {
    for (int y = 0; y < H_ && y < kMaxH; ++y) {
      const float t = static_cast<float>(y) / (H_ - 1);
      bgRow_[y] = c565(mix({40, 40, 46}, {4, 4, 6}, t));
    }
    tft_.startWrite();
    fillBg(0, 0, W_, H_);
    tft_.endWrite();

    const int titleH = titleSpr_.fontHeight();
    const int bodyH = bodySpr_.fontHeight();
    const int nameH = bodyH;
    const int nameY = H_ - nameH - 8;  // device name at the bottom
    const int avail = nameY - 4;
    const int textBlock = 10 + titleH + 4 + bodyH + 12 + 8;
    const int minDim = W_ < H_ ? W_ : H_;
    int icon = minDim * 34 / 100;
    if (icon > avail - textBlock - 12) icon = avail - textBlock - 12;
    const int top = (avail - icon - textBlock) / 2;
    const int ix = (W_ - icon) / 2, iy = top;

    // Apple-Music-like pink/red rounded tile with a white note
    const int ir = icon / 5;
    tft_.startWrite();
    for (int i = 0; i < icon; ++i) {
      const float t = static_cast<float>(i) / icon;
      const float yy = i < ir ? ir - i - 0.5f : (i >= icon - ir ? i - (icon - ir) + 0.5f : 0.0f);
      const int inset = yy > 0 ? ir - static_cast<int>(floorf(sqrtf(static_cast<float>(ir * ir) - yy * yy) + 0.5f)) : 0;
      tft_.drawFastHLine(ix + inset, iy + i, icon - 2 * inset, c565(mix({252, 92, 125}, {250, 36, 60}, t)));
    }
    tft_.endWrite();
    drawNote(ix + icon / 2, iy + icon / 2, icon * 55 / 100, tft_.color565(255, 255, 255));

    const int titleY = iy + icon + 10;
    const int subY = titleY + titleH + 4;
    drawText(InterSemiBold20, "Waiting for phone\xE2\x80\xA6", W_ / 2, titleY, tft_.color565(255, 255, 255));
    tft_.loadFont(InterRegular16);
    const char* sub = "Open Music Link on Android";
    if (tft_.textWidth(sub) > W_ - 16) sub = "Open the Music Link app";
    tft_.unloadFont();
    drawText(InterRegular16, sub, W_ / 2, subY, tint(subY, nptui::kSecondary, 0.62f));
    drawText(InterRegular16, deviceName_, W_ / 2, nameY, tint(nameY, nptui::kSecondary, 0.45f));
    dotsY_ = subY + bodyH + 12;
    if (dotsY_ > nameY - 8) dotsY_ = nameY - 8;
    drawWaitingDots(0);
  }

  // Centred anti-aliased text straight on the screen (font loaded only for this call).
  void drawText(const uint8_t* font, const char* text, int cx, int y, uint16_t color) {
    char clean[96];
    displayText(text, clean, sizeof clean);
    tft_.loadFont(font);
    tft_.setTextDatum(TC_DATUM);
    tft_.setTextColor(color, bgAt(y + tft_.fontHeight() / 2));
    tft_.drawString(clean, cx, y);
    tft_.unloadFont();
  }

  void drawWaitingDots(uint32_t step) {
    const int n = 3, gap = 12, cx = W_ / 2;
    for (int i = 0; i < n; ++i) {
      const bool on = static_cast<int>(step % (n + 1)) == i;
      tft_.fillSmoothCircle(cx + (i - 1) * gap, dotsY_, 3, tint(dotsY_, nptui::kWhite, on ? 0.9f : 0.25f), bgAt(dotsY_));
    }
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

  bool hasGlyph(uint32_t cp) {
    if (cp > 0xFFFF) return false;
    uint16_t index = 0;
    return titleSpr_.getUnicodeIndex(static_cast<uint16_t>(cp), &index);  // same set as the body font
  }

  // ---------------------------------------------------------------------------
  TFT_eSPI& tft_;
  TFT_eSprite titleSpr_, bodySpr_, timeSpr_;
  bool spritesOk_ = false;
  Line lines_[3];
  Layout L_;
  int W_ = 0, H_ = 0;
  uint16_t bgRow_[kMaxH] = {};
  int cornerR_ = 0;
  int cornerInset_[kMaxCorner] = {};
  int decodeOx_ = 0, decodeOy_ = 0;
  uint32_t lastJpegMs_ = 0;
  Screen screen_ = Screen::Waiting;
  char deviceName_[32] = "MusicLink";

  bool hasTrack_ = false;
  uint32_t trackId_ = 0;
  uint32_t durationMs_ = 0;
  uint32_t positionMs_ = 0;
  bool playing_ = false;

  MusicLinkArtwork art_;     // pointer into MusicLink's buffer (only while artValid_)
  bool artValid_ = false;
  bool artShown_ = false;    // a real cover (not the placeholder) is on screen...
  uint32_t artTrackId_ = 0;  // ...for this track
  uint32_t artStaleSince_ = 0;

  int barFill_ = -1;
  int32_t shownSecond_[2] = {-2, -2};
  uint32_t lastMarquee_ = 0, lastProgress_ = 0, lastAnim_ = 0;
  uint32_t animStep_ = 0;
  int dotsY_ = 0;
};
