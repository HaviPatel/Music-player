// NowPlayingUI.h — Apple-Music-style "now playing" screen for LovyanGFX displays.
//
// Layout adapts to the panel: square (art on top), portrait (art on top + controls row),
// landscape (art left, text right) and round GC9A01 (centered, progress ring).
// Everything is drawn with partial updates: the background is a per-row gradient kept
// in `bgRow_`, so any rectangle can be "erased" without a full-screen redraw.
#pragma once

#ifndef LGFX_USE_V1
#define LGFX_USE_V1
#endif
#include <LovyanGFX.hpp>
#include <MusicLink.h>
#include <math.h>
#include <string.h>

class NowPlayingUI {
 public:
  // `gfx` is the display (or any LovyanGFX target); `round` = circular panel (GC9A01).
  NowPlayingUI(lgfx::LovyanGFX& gfx, bool round)
      : lcd_(gfx), round_(round), titleSpr_(&gfx), artistSpr_(&gfx), albumSpr_(&gfx), timeSpr_(&gfx) {}

  // Call after lcd.init()/setRotation(). Returns the artwork edge length (pixels) to
  // request from the phone.
  uint16_t begin() {
    W_ = lcd_.width();
    H_ = lcd_.height();
    computeLayout();
    lines_[0] = {&titleSpr_, kTitleFont, true};
    lines_[1] = {&artistSpr_, kBodyFont, false};
    lines_[2] = {&albumSpr_, kBodyFont, false};
    for (int i = 0; i < 3; ++i) {
      Line& l = lines_[i];
      l.x = L_.textX;
      l.w = L_.textW;
      if (L_.round && L_.lineY[i] >= 0) {  // fit the line into the circle
        const int dy = abs(L_.lineY[i] + L_.lineH[i] - H_ / 2);
        const int half = static_cast<int>(sqrtf(static_cast<float>((W_ / 2) * (W_ / 2) - dy * dy))) - 10;
        l.w = 2 * half;
        l.x = W_ / 2 - half;
      }
      l.y = L_.lineY[i];
      l.h = L_.lineH[i];
      l.visible = L_.lineY[i] >= 0;
      if (l.visible) {
        l.spr->setColorDepth(16);
        if (l.spr->createSprite(l.w, l.h) == nullptr) l.visible = false;  // out of RAM
      }
    }
    timeSpr_.setColorDepth(16);
    timeSpr_.createSprite(kTimeW, L_.timeH);
    setTheme(kNeutral, false);
    return static_cast<uint16_t>(L_.art);
  }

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
    setTheme(kNeutral, false);
    drawAll();
  }

  void showIdle() {
    if (screen_ == Screen::Waiting) return;
    resetTrack("Not Playing", "Open Apple Music");
    forgetArt();
    artStaleSince_ = 0;
    setTheme(kNeutral, false);
    drawAll();
  }

  void setTrack(const MusicLinkTrack& t) {
    const bool newTrack = t.id != trackId_ || !hasTrack_;
    hasTrack_ = true;
    trackId_ = t.id;
    durationMs_ = t.durationMs;
    setLineText(0, t.title[0] ? t.title : "Unknown title");
    setLineText(1, t.artist);
    setLineText(2, t.album);
    if (screen_ != Screen::NowPlaying) return;
    if (newTrack) {
      if (artShown_ && artTrackId_ != trackId_) artStaleSince_ = millis();  // keep old art briefly
      barFill_ = -1;     // full progress redraw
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
    setTheme(artValid_ ? dominantColor() : kNeutral, artValid_);
    if (screen_ == Screen::NowPlaying) drawAll();
  }

  void clearArtwork(uint32_t trackId) {
    if (hasTrack_ && trackId != trackId_) {
      forgetArt();  // MusicLink released our buffer; the pixels on screen stay
      return;
    }
    forgetArt();
    artStaleSince_ = 0;
    setTheme(kNeutral, false);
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

 private:
  // ---------------------------------------------------------------------------
  // Fonts: IPA Gothic (proportional) covers ASCII, Latin-1 accents (é ñ ü ß ç Å),
  // Greek/Cyrillic, Japanese and typographic quotes in ~160/220 KB of flash.
  // Times are digits only, so a tiny ASCII font is enough.
  // ---------------------------------------------------------------------------
  static constexpr const lgfx::IFont* kTitleFont = &fonts::lgfxJapanGothicP_20;
  static constexpr const lgfx::IFont* kBodyFont = &fonts::lgfxJapanGothicP_16;
  static constexpr const lgfx::IFont* kTimeFont = &fonts::FreeSans9pt7b;

  static constexpr int kTimeW = 64;
  static constexpr int kTimeH = 14;  // FreeSans 9pt digits: 13 px above the baseline
  static constexpr uint32_t kMarqueeFrameMs = 33;
  static constexpr uint32_t kMarqueePauseMs = 2500;
  static constexpr int kMarqueeGap = 36;
  static constexpr uint32_t kArtTimeoutMs = 3000;

  struct RGB {
    float r, g, b;
  };
  static constexpr RGB kNeutral = {72, 72, 82};  // no artwork: cool dark grey
  static constexpr RGB kWhite = {255, 255, 255};
  static constexpr RGB kSecondary = {235, 235, 245};  // iOS secondary label

  enum class Screen { Waiting, NowPlaying };

  struct Layout {
    int art = 0, artX = 0, artY = 0, artR = 0;
    int textX = 0, textW = 0;
    int lineY[3] = {-1, -1, -1};
    int lineH[3] = {0, 0, 0};
    bool centerText = false;
    bool round = false;
    int barX = 0, barY = 0, barW = 0, barH = 4;
    int timeY = 0, timeH = 16;
    bool controls = false;
    int ctrlY = 0;   // center of the controls row
    int glyphX = 0, glyphY = 0, glyphS = 12;  // small play/pause glyph when no controls row
    int dotX = 0, dotY = 0;  // connection indicator
  };

  struct Line {
    LGFX_Sprite* spr = nullptr;
    const lgfx::IFont* font = nullptr;
    bool bold = false;
    int x = 0, y = 0, w = 0, h = 0;
    bool visible = false;
    char text[musiclink::kStringCapacity] = {};
    int textW = 0;
    int offset = 0;
    uint32_t pauseUntil = 0;
    bool dirty = true;
  };

  // The art buffer behind art_ belongs to MusicLink and may be reused after the next
  // artwork / clear / session / disconnect callback: never keep a pointer past that.
  // (What is already on screen stays; artShown_/artTrackId_ describe those pixels.)
  void forgetArt() {
    art_ = MusicLinkArtwork();
    artValid_ = false;
  }

  // ---------------------------------------------------------------------------
  // Layout
  // ---------------------------------------------------------------------------
  void computeLayout() {
    Layout& L = L_;
    L.round = round_;
    lcd_.setFont(kTitleFont);
    const int titleH = lcd_.fontHeight() + 1;  // 24 + 1 for the IPA Gothic 20 px
    lcd_.setFont(kBodyFont);
    const int bodyH = lcd_.fontHeight() + 1;   // 19 + 1
    L.timeH = kTimeH;
    const int m = W_ >= 300 ? 12 : 8;

    if (L.round) {
      // Round 240x240: centred art, centred text, progress ring along the rim.
      L.art = (W_ * 1) / 2;
      L.artX = (W_ - L.art) / 2;
      L.artY = H_ / 9;
      L.artR = L.art / 10;
      L.centerText = true;
      L.textW = W_ * 3 / 4;
      L.textX = (W_ - L.textW) / 2;
      L.lineY[0] = L.artY + L.art + 8;
      L.lineH[0] = titleH;
      L.lineY[1] = L.lineY[0] + titleH;
      L.lineH[1] = bodyH;
      L.timeY = L.lineY[1] + bodyH + 4;
      L.barX = W_ / 2 - 60;
      L.barW = 120;
      L.glyphS = 12;
      L.glyphX = W_ / 2;
      L.glyphY = L.timeY + L.timeH / 2;
      L.dotX = W_ / 2;
      L.dotY = 14;
      return;
    }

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

    // Square / portrait: art on top, text left-aligned to the art below it.
    const bool controls = H_ * 100 >= W_ * 125;
    const int bottom = 5 + titleH + bodyH + 7 + L.barH + 5 + L.timeH + (controls ? 40 : 3) + m;
    int art = H_ - m - bottom;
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

  // ---------------------------------------------------------------------------
  // Colour helpers & theme
  // ---------------------------------------------------------------------------
  static uint16_t c565(const RGB& c) {
    auto cl = [](float v) { return static_cast<uint8_t>(v < 0 ? 0 : (v > 255 ? 255 : v)); };
    return lgfx::color565(cl(c.r), cl(c.g), cl(c.b));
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
    // keep it from getting garish
    const float mx = fmaxf(top.r, fmaxf(top.g, top.b));
    if (mx > 170) top = {top.r * 170 / mx, top.g * 170 / mx, top.b * 170 / mx};
    const RGB bottom = {top.r * 0.10f + 4, top.g * 0.10f + 4, top.b * 0.10f + 5};
    for (int y = 0; y < H_ && y < kMaxH; ++y) {
      const float t = static_cast<float>(y) / (H_ - 1);
      bgRow_[y] = c565(mix(top, bottom, powf(t, 0.85f)));
    }  // rows beyond kMaxH reuse the last entry (bgAt clamps)
  }

  uint16_t bgAt(int y) const {
    const int last = (H_ < kMaxH ? H_ : kMaxH) - 1;
    return bgRow_[y < 0 ? 0 : (y > last ? last : y)];
  }
  uint16_t tint(int y, const RGB& c, float alpha) const { return c565(mix(rgbOf(bgAt(y)), c, alpha)); }

  // Paints the background into a screen rectangle.
  void fillBg(int x, int y, int w, int h) {
    for (int r = 0; r < h; ++r) lcd_.drawFastHLine(x, y + r, w, bgAt(y + r));
  }

  RGB dominantColor() {
    LGFX_Sprite tiny(&lcd_);
    tiny.setColorDepth(16);
    const int n = 24;
    if (tiny.createSprite(n, n) == nullptr) return kNeutral;
    const float s = art_.width > 0 ? static_cast<float>(n) / art_.width : 0.1f;
    tiny.drawJpg(art_.data, art_.length, 0, 0, n, n, 0, 0, s, s);
    float sr = 0, sg = 0, sb = 0, sw = 0, ar = 0, ag = 0, ab = 0;
    for (int y = 0; y < n; ++y) {
      for (int x = 0; x < n; ++x) {
        const auto px = tiny.readPixelRGB(x, y);
        const float r = px.R8(), g = px.G8(), b = px.B8();
        ar += r;
        ag += g;
        ab += b;
        const float mx = fmaxf(r, fmaxf(g, b)), mn = fminf(r, fminf(g, b));
        const float v = mx / 255.0f, sat = mx > 0 ? (mx - mn) / mx : 0;
        float w = sat * sat * v + 0.02f;  // vivid colours dominate, greys barely count
        if (v < 0.12f) w *= 0.15f;        // ignore near-black borders
        sr += r * w;
        sg += g * w;
        sb += b * w;
        sw += w;
      }
    }
    tiny.deleteSprite();
    if (sw <= 0.0f) return kNeutral;
    const RGB vivid = {sr / sw, sg / sw, sb / sw};
    const RGB avg = {ar / (n * n), ag / (n * n), ab / (n * n)};
    return mix(avg, vivid, 0.75f);
  }

  // ---------------------------------------------------------------------------
  // Full redraw
  // ---------------------------------------------------------------------------
  struct Rect {
    int x, y, w, h;
  };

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
        if (x0s[i] > x) lcd_.drawFastHLine(x, y, x0s[i] - x, c);
        if (x1s[i] > x) x = x1s[i];
      }
      if (x < W_) lcd_.drawFastHLine(x, y, W_ - x, c);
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
    lcd_.startWrite();
    fillBgExcept(keep, n);
    lcd_.endWrite();
    // Text and controls first, the (slow) JPEG decode last: nothing is blank meanwhile.
    for (Line& l : lines_) l.dirty = true;
    renderLines(true);
    barFill_ = -1;
    shownSecond_[0] = shownSecond_[1] = -2;
    lcd_.startWrite();
    drawProgress(true);
    drawTimes(true);
    drawControls();
    drawPlayGlyph();
    drawConnectionDot();
    drawArt();
    lcd_.endWrite();
  }

  void drawArt() {
    const int x = L_.artX, y = L_.artY, s = L_.art, r = L_.artR;
    if (artValid_) {
      float scale = 1.0f;
      if (art_.width > 0 && art_.width != s) scale = static_cast<float>(s) / art_.width;
      if (lcd_.drawJpg(art_.data, art_.length, x, y, s, s, 0, 0, scale, scale)) {
        roundCorners(x, y, s, r);
        artShown_ = true;
        artTrackId_ = art_.trackId;
      } else {
        drawPlaceholder(x, y, s, r);
        artShown_ = false;
      }
    } else {
      drawPlaceholder(x, y, s, r);
      artShown_ = false;
    }
    // soft shadow under the art (5 rows: the title line starts 5 px below the art and the
    // art is drawn last, so the shadow must not reach into it)
    for (int i = 0; i < 5; ++i) {
      const int yy = y + s + i;
      if (yy >= H_) break;
      lcd_.drawFastHLine(x + r, yy, s - 2 * r, tint(yy, {0, 0, 0}, 0.30f * (1.0f - i / 6.0f)));
    }
  }

  // Paints the background over the four corners outside a radius-r rounded square.
  void roundCorners(int x, int y, int s, int r) {
    for (int dy = 0; dy < r; ++dy) {
      const float yy = r - dy - 0.5f;
      const int inset = r - static_cast<int>(floorf(sqrtf(static_cast<float>(r * r) - yy * yy) + 0.5f));
      if (inset <= 0) continue;
      lcd_.drawFastHLine(x, y + dy, inset, bgAt(y + dy));
      lcd_.drawFastHLine(x + s - inset, y + dy, inset, bgAt(y + dy));
      lcd_.drawFastHLine(x, y + s - 1 - dy, inset, bgAt(y + s - 1 - dy));
      lcd_.drawFastHLine(x + s - inset, y + s - 1 - dy, inset, bgAt(y + s - 1 - dy));
    }
  }

  void drawPlaceholder(int x, int y, int s, int r) {
    // grey rounded tile with a vertical gradient + a beamed music note (♫)
    for (int i = 0; i < s; ++i) {
      const float t = static_cast<float>(i) / s;
      lcd_.drawFastHLine(x, y + i, s, c565(mix({68, 68, 74}, {40, 40, 44}, t)));
    }
    roundCorners(x, y, s, r);
    drawNote(x + s / 2, y + s / 2, s * 4 / 10, lcd_.color565(150, 150, 158));
  }

  // Beamed eighth notes centred at (cx, cy), `size` pixels tall.
  void drawNote(int cx, int cy, int size, uint16_t color) {
    const int headRx = size * 17 / 100 + 1, headRy = size * 12 / 100 + 1;
    const int stem = size * 6 / 100 + 1;
    const int lx = cx - size * 28 / 100, rx = cx + size * 28 / 100;
    const int ly = cy + size * 34 / 100, ry = cy + size * 26 / 100;
    const int top = cy - size * 46 / 100;
    const int beam = size * 16 / 100 + 1;
    lcd_.fillEllipse(lx, ly, headRx, headRy, color);
    lcd_.fillEllipse(rx, ry, headRx, headRy, color);
    const int lsx = lx + headRx - stem, rsx = rx + headRx - stem;
    lcd_.fillRect(lsx, top + 4, stem, ly - top - 4, color);
    lcd_.fillRect(rsx, top - 2, stem, ry - top + 2, color);
    // slanted beam: quad from left stem top to right stem top
    lcd_.fillTriangle(lsx, top + 4, rsx + stem, top - 2, rsx + stem, top - 2 + beam, color);
    lcd_.fillTriangle(lsx, top + 4, lsx, top + 4 + beam, rsx + stem, top - 2 + beam, color);
  }

  // ---------------------------------------------------------------------------
  // Text lines (sprites; marquee when too long)
  // ---------------------------------------------------------------------------
  void setLineText(int i, const char* s) {
    Line& l = lines_[i];
    char clean[sizeof l.text];
    displayText(l.font, s, clean, sizeof clean);
    if (strcmp(l.text, clean) == 0) return;
    memcpy(l.text, clean, sizeof clean);
    l.dirty = true;
    l.offset = 0;
    l.pauseUntil = millis() + kMarqueePauseMs;
    if (l.visible) {
      l.spr->setFont(l.font);
      l.textW = l.spr->textWidth(l.text) + (l.bold ? 1 : 0);
    }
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
      renderLine(l, i == 0 ? kWhite : kSecondary, i == 0 ? 1.0f : (i == 1 ? 0.62f : 0.45f), scroll);
      l.dirty = false;
    }
  }

  void renderLine(Line& l, const RGB& color, float alpha, bool scroll) {
    LGFX_Sprite& s = *l.spr;
    lcd_.waitDMA();  // the previous push of this sprite may still be reading its buffer
    for (int r = 0; r < l.h; ++r) s.drawFastHLine(0, r, l.w, bgAt(l.y + r));
    s.setFont(l.font);
    s.setTextDatum(textdatum_t::top_left);
    s.setTextColor(tint(l.y + l.h / 2, color, alpha));
    const int ty = 1;
    if (!scroll) {
      const int x = L_.centerText ? (l.w - l.textW) / 2 : 0;
      s.drawString(l.text, x, ty);
      if (l.bold) s.drawString(l.text, x + 1, ty);
    } else {
      for (int copy = 0; copy < 2; ++copy) {
        const int x = -l.offset + copy * (l.textW + kMarqueeGap);
        if (x >= l.w) break;
        s.drawString(l.text, x, ty);
        if (l.bold) s.drawString(l.text, x + 1, ty);
      }
      // fade the edges so text slides in/out softly
      const int fade = 12;
      const uint16_t edge = bgAt(l.y + l.h / 2);
      for (int k = 0; k < fade; ++k) {
        const uint8_t a = static_cast<uint8_t>(255 - (k * 255) / fade);
        if (l.offset > 0 || millis() >= l.pauseUntil) s.fillRectAlpha(k, 0, 1, l.h, a, edge);
        s.fillRectAlpha(l.w - 1 - k, 0, 1, l.h, a, edge);
      }
    }
    s.pushSprite(l.x, l.y);
  }

  // ---------------------------------------------------------------------------
  // Progress bar / ring, times, controls
  // ---------------------------------------------------------------------------
  float progress() const {
    if (durationMs_ == 0) return 0.0f;
    const float p = static_cast<float>(positionMs_) / durationMs_;
    return p < 0 ? 0 : (p > 1 ? 1 : p);
  }

  void drawProgress(bool full) {
    if (screen_ != Screen::NowPlaying) return;
    if (L_.round) {
      drawRing(full);
      return;
    }
    const int fill = static_cast<int>(progress() * L_.barW + 0.5f);
    const uint16_t trackC = tint(L_.barY, kWhite, 0.22f);
    const uint16_t fillC = tint(L_.barY, kWhite, 0.85f);
    lcd_.startWrite();
    if (full || barFill_ < 0) {
      lcd_.fillRoundRect(L_.barX, L_.barY, L_.barW, L_.barH, L_.barH / 2, trackC);
      if (fill > 0) lcd_.fillRoundRect(L_.barX, L_.barY, fill < L_.barH ? L_.barH : fill, L_.barH, L_.barH / 2, fillC);
    } else if (fill > barFill_) {  // only the newly elapsed part
      lcd_.fillRect(L_.barX + barFill_, L_.barY, fill - barFill_, L_.barH, fillC);
    } else if (fill < barFill_) {  // seek backwards
      lcd_.fillRect(L_.barX + fill, L_.barY, barFill_ - fill, L_.barH, trackC);
    }
    lcd_.endWrite();
    barFill_ = fill;
  }

  // Round displays: progress ring along the rim, clockwise from 12 o'clock.
  void drawRing(bool full) {
    const int cx = W_ / 2, cy = H_ / 2, r1 = W_ / 2 - 2, r0 = r1 - 4;
    const int deg = static_cast<int>(progress() * 360.0f + 0.5f);
    const uint16_t trackC = tint(cy, kWhite, 0.18f);
    const uint16_t fillC = tint(cy, kWhite, 0.85f);
    auto arc = [&](int a0, int a1, uint16_t c) {  // degrees from 12 o'clock
      if (a1 <= a0) return;
      lcd_.fillArc(cx, cy, r0, r1, 270.0f + a0, 270.0f + a1, c);
    };
    lcd_.startWrite();
    if (full || barFill_ < 0) {
      arc(0, 360, trackC);
      arc(0, deg, fillC);
    } else if (deg > barFill_) {
      arc(barFill_, deg, fillC);
    } else if (deg < barFill_) {
      arc(deg, barFill_, trackC);
    }
    lcd_.endWrite();
    barFill_ = deg;
  }

  // x of the elapsed (remaining = false) / remaining (true) time sprite
  int timeX(bool remaining) const {
    if (L_.round) return remaining ? W_ / 2 + 20 : W_ / 2 - 20 - kTimeW;
    return remaining ? L_.barX + L_.barW - kTimeW : L_.barX;
  }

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
    if (screen_ != Screen::NowPlaying) return;
    const int32_t elapsedS = hasTrack_ ? static_cast<int32_t>(positionMs_ / 1000) : -1;
    const uint32_t remain = durationMs_ > positionMs_ ? durationMs_ - positionMs_ : 0;
    const int32_t remainS = (hasTrack_ && durationMs_ > 0) ? static_cast<int32_t>((remain + 999) / 1000) : -1;
    const int x0 = timeX(false), x1 = timeX(true);
    char buf[16];
    if (force || elapsedS != shownSecond_[0]) {
      shownSecond_[0] = elapsedS;
      if (elapsedS < 0) {
        snprintf(buf, sizeof buf, "--:--");
      } else {
        fmtTime(buf, sizeof buf, positionMs_, false);
      }
      renderTime(buf, x0, L_.round);
    }
    if (force || remainS != shownSecond_[1]) {
      shownSecond_[1] = remainS;
      if (remainS < 0) {
        snprintf(buf, sizeof buf, "--:--");
      } else {
        fmtTime(buf, sizeof buf, static_cast<uint32_t>(remainS) * 1000u, true);
      }
      renderTime(buf, x1, !L_.round);
    }
  }

  void renderTime(const char* text, int x, bool alignRight) {
    LGFX_Sprite& s = timeSpr_;
    lcd_.waitDMA();  // elapsed and remaining share this sprite
    for (int r = 0; r < L_.timeH; ++r) s.drawFastHLine(0, r, kTimeW, bgAt(L_.timeY + r));
    s.setFont(kTimeFont);
    s.setTextDatum(alignRight ? textdatum_t::baseline_right : textdatum_t::baseline_left);
    s.setTextColor(tint(L_.timeY + L_.timeH / 2, kSecondary, 0.62f));
    s.drawString(text, alignRight ? kTimeW - 1 : 0, L_.timeH - 1);
    s.pushSprite(x, L_.timeY);
  }

  void drawControls() {
    if (!L_.controls || screen_ != Screen::NowPlaying) return;
    const int cy = L_.ctrlY, cx = W_ / 2, gap = W_ / 4;
    const uint16_t c = tint(cy, kWhite, 0.92f);
    drawSkip(cx - gap, cy, 13, false, c);
    drawSkip(cx + gap, cy, 13, true, c);
  }

  void drawSkip(int cx, int cy, int s, bool forward, uint16_t c) {
    const int h = s, w = s * 8 / 10;
    for (int k = 0; k < 2; ++k) {
      const int x = forward ? cx - w + k * w : cx + w - k * w;
      if (forward) {
        lcd_.fillTriangle(x, cy - h / 2, x, cy + h / 2, x + w, cy, c);
      } else {
        lcd_.fillTriangle(x, cy - h / 2, x, cy + h / 2, x - w, cy, c);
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
    const uint16_t c = tint(cy, kWhite, 0.92f);
    lcd_.startWrite();
    fillBg(cx - s, cy - s, 2 * s, 2 * s);
    if (playing_) {  // pause: two rounded bars
      const int bw = s * 32 / 100 + 1, bh = s + s / 4, gap = s * 26 / 100 + 1;
      lcd_.fillRoundRect(cx - gap / 2 - bw, cy - bh / 2, bw, bh, bw / 3, c);
      lcd_.fillRoundRect(cx + gap / 2, cy - bh / 2, bw, bh, bw / 3, c);
    } else {  // play: triangle, optically centred
      const int h = s + s / 4, w = h * 87 / 100;
      const int x = cx - w / 2 + s / 10;
      lcd_.fillTriangle(x, cy - h / 2, x, cy + h / 2, x + w, cy, c);
    }
    lcd_.endWrite();
  }

  void drawConnectionDot() {
    // small green dot = phone connected (the waiting screen covers "disconnected")
    lcd_.fillCircle(L_.dotX, L_.dotY, 3, lcd_.color565(48, 209, 88));
  }

  // ---------------------------------------------------------------------------
  // Waiting screen
  // ---------------------------------------------------------------------------
  void drawWaiting() {
    for (int y = 0; y < H_ && y < kMaxH; ++y) {
      const float t = static_cast<float>(y) / (H_ - 1);
      bgRow_[y] = c565(mix({40, 40, 46}, {4, 4, 6}, t));
    }
    lcd_.startWrite();
    fillBg(0, 0, W_, H_);
    lcd_.endWrite();

    lcd_.setFont(kTitleFont);
    const int titleH = lcd_.fontHeight();
    lcd_.setFont(kBodyFont);
    const int bodyH = lcd_.fontHeight();
    lcd_.setFont(kTimeFont);
    const int nameBase = H_ - (round_ ? 26 : 7);  // device name baseline
    const int avail = nameBase - kTimeH - 4;      // space above the name
    const int textBlock = 10 + titleH + 4 + bodyH + 12 + 8;
    const int minDim = W_ < H_ ? W_ : H_;
    int icon = minDim * 34 / 100;
    if (icon > avail - textBlock - 12) icon = avail - textBlock - 12;
    if (round_ && icon > minDim * 28 / 100) icon = minDim * 28 / 100;
    const int top = (avail - icon - textBlock) / 2 + (round_ ? 8 : 0);
    const int ix = (W_ - icon) / 2, iy = top;

    lcd_.startWrite();
    for (int i = 0; i < icon; ++i) {  // Apple-Music-like pink/red tile
      const float t = static_cast<float>(i) / icon;
      lcd_.drawFastHLine(ix, iy + i, icon, c565(mix({252, 92, 125}, {250, 36, 60}, t)));
    }
    roundCorners(ix, iy, icon, icon / 5);
    drawNote(ix + icon / 2, iy + icon / 2, icon * 55 / 100, lcd_.color565(255, 255, 255));
    lcd_.endWrite();

    char buf[64];
    const int titleY = iy + icon + 10;
    lcd_.setTextDatum(textdatum_t::top_center);
    lcd_.setFont(kTitleFont);
    lcd_.setTextColor(lcd_.color565(255, 255, 255));
    displayText(kTitleFont, "Waiting for phone\xE2\x80\xA6", buf, sizeof buf);
    lcd_.drawString(buf, W_ / 2, titleY);

    const int subY = titleY + titleH + 4;
    lcd_.setFont(kBodyFont);
    lcd_.setTextColor(tint(subY, kSecondary, 0.62f));
    const int subMax = round_ ? 2 * chordHalf(subY + bodyH) - 12 : W_ - 16;
    const char* sub = "Open Music Link on Android";
    if (lcd_.textWidth(sub) > subMax) sub = "Open the Music Link app";
    if (lcd_.textWidth(sub) > subMax) sub = "Open Music Link";
    lcd_.drawString(sub, W_ / 2, subY);

    lcd_.setFont(kTimeFont);
    lcd_.setTextDatum(textdatum_t::baseline_center);
    lcd_.setTextColor(tint(nameBase, kSecondary, 0.45f));
    lcd_.drawString(deviceName_, W_ / 2, nameBase);
    dotsY_ = subY + bodyH + 12;
    drawWaitingDots(0);
  }

  int chordHalf(int y) const {
    const int r = W_ / 2, dy = abs(y - H_ / 2);
    return dy >= r ? 0 : static_cast<int>(sqrtf(static_cast<float>(r * r - dy * dy)));
  }

  // Makes a UTF-8 string drawable with `font` (the IPA Gothic fonts):
  //  * Latin-1, Greek, Cyrillic, kana and the JIS kanji set render as is;
  //  * Latin Extended-A letters lose their accent (Dvořák -> Dvorák, Łódź -> Lódz);
  //  * dashes -> '-', '…' -> "...", '•' -> '·', '™' -> "TM";
  //  * anything else the font has no glyph for (Hangul, most Simplified Chinese, Hebrew,
  //    Arabic, Thai, Devanagari, emoji, ...) becomes '?': one per character, one per emoji
  //    (ZWJ sequences, flags, skin tones and variation selectors collapse into it);
  //  * combining accents and zero-width characters are dropped, invalid UTF-8 becomes '?'.
  void displayText(const lgfx::IFont* font, const char* in, char* out, size_t cap) const {
    static const char kLatinExtA[] =
        "AaAaAaCcCcCcCcDd" "DdEeEeEeEeEeGgGg" "GgGgHhHhIiIiIiIi" "IiIiJjKkkLlLlLlL"
        "lLlNnNnNnnNnOoOo" "OoOoRrRrRrSsSsSs" "SsTtTtTtUuUuUuUu" "UuUuWwYyYZzZzZzs";
    size_t o = 0;
    auto put = [&](const char* s, size_t n) {
      if (o + n >= cap) return;
      memcpy(out + o, s, n);
      o += n;
    };
    bool joinNext = false;   // previous emoji was followed by ZWJ
    bool pendingFlag = false;  // first half of a regional-indicator pair already emitted
    const uint8_t* p = reinterpret_cast<const uint8_t*>(in);
    while (*p != 0) {
      // ---- decode one code point (strictly) ----
      uint32_t cp = *p;
      size_t n = 1;
      if (cp >= 0x80) {
        n = cp >= 0xF0 ? 4 : cp >= 0xE0 ? 3 : cp >= 0xC0 ? 2 : 0;
        bool ok = n != 0 && cp < 0xF5;
        for (size_t i = 1; ok && i < n; ++i) ok = (p[i] & 0xC0) == 0x80;
        if (!ok) {  // stray continuation byte, truncated or overlong-start sequence
          put("?", 1);
          ++p;
          continue;
        }
        cp = n == 2 ? (cp & 0x1F) : n == 3 ? (cp & 0x0F) : (cp & 0x07);
        for (size_t i = 1; i < n; ++i) cp = (cp << 6) | (p[i] & 0x3F);
        if ((n == 2 && cp < 0x80) || (n == 3 && cp < 0x800) || (n == 4 && cp < 0x10000) ||
            (cp >= 0xD800 && cp <= 0xDFFF) || cp > 0x10FFFF) {  // overlong / surrogate / out of range
          put("?", 1);
          p += n;
          continue;
        }
      }
      const char* raw = reinterpret_cast<const char*>(p);
      p += n;

      // ---- emoji & friends (outside the BMP or emoji modifiers) ----
      const bool isRegional = cp >= 0x1F1E6 && cp <= 0x1F1FF;
      if (cp == 0x200D) {  // zero-width joiner: glue to the previous emoji
        joinNext = true;
        continue;
      }
      if ((cp >= 0xFE00 && cp <= 0xFE0F) || (cp >= 0x1F3FB && cp <= 0x1F3FF) || (cp >= 0xE0020 && cp <= 0xE007F) ||
          cp == 0x20E3) {
        continue;  // variation selectors, skin tones, tag characters, keycap
      }
      if (isRegional && pendingFlag) {  // second letter of a flag
        pendingFlag = false;
        continue;
      }
      pendingFlag = isRegional;
      if (cp >= 0x10000 || (cp >= 0x2600 && cp <= 0x27BF && !hasGlyph(font, cp))) {
        if (!joinNext) put("?", 1);
        joinNext = false;
        continue;
      }
      joinNext = false;

      // ---- look-alikes and droppable characters ----
      if (cp < 0x20 || cp == 0x7F) {
        if (cp == '\t') put(" ", 1);
        continue;
      }
      if ((cp >= 0x0300 && cp <= 0x036F) || (cp >= 0x200B && cp <= 0x200F) || cp == 0xFEFF) continue;
      if (cp >= 0x100 && cp <= 0x17F) {
        put(&kLatinExtA[cp - 0x100], 1);
      } else if (cp == 0x2010 || cp == 0x2011 || cp == 0x2012 || cp == 0x2013 || cp == 0x2014 || cp == 0x2015 ||
                 cp == 0x2212) {
        put("-", 1);
      } else if (cp == 0x2026) {
        put("...", 3);
      } else if (cp == 0x2022) {
        put("\xC2\xB7", 2);  // middle dot
      } else if (cp == 0x2122) {
        put("TM", 2);
      } else if (cp == 0x00A0 || cp == 0x2009 || cp == 0x202F) {
        put(" ", 1);
      } else if (cp < 0x80 || hasGlyph(font, cp)) {
        put(raw, n);
      } else {
        put("?", 1);
      }
    }
    out[o] = '\0';
  }

  static bool hasGlyph(const lgfx::IFont* font, uint32_t cp) {
    if (font == nullptr || cp > 0xFFFF) return false;
    lgfx::FontMetrics m;
    return font->updateFontMetric(&m, static_cast<uint16_t>(cp));
  }

  void drawWaitingDots(uint32_t step) {
    const int n = 3, gap = 12, cx = W_ / 2;
    lcd_.startWrite();
    for (int i = 0; i < n; ++i) {
      const bool on = static_cast<int>(step % (n + 1)) == i;
      lcd_.fillCircle(cx + (i - 1) * gap, dotsY_, 3, tint(dotsY_, kWhite, on ? 0.9f : 0.25f));
    }
    lcd_.endWrite();
  }

  // ---------------------------------------------------------------------------
  static constexpr int kMaxH = 480;  // tallest supported panel (rows of bgRow_)
  lgfx::LovyanGFX& lcd_;
  bool round_;
  LGFX_Sprite titleSpr_, artistSpr_, albumSpr_, timeSpr_;
  Line lines_[3];
  Layout L_;
  int W_ = 0, H_ = 0;
  uint16_t bgRow_[kMaxH] = {};
  Screen screen_ = Screen::Waiting;
  char deviceName_[32] = "MusicLink";

  bool hasTrack_ = false;
  uint32_t trackId_ = 0;
  uint32_t durationMs_ = 0;
  uint32_t positionMs_ = 0;
  bool playing_ = false;

  MusicLinkArtwork art_;   // pointer into MusicLink's buffer (only while artValid_)
  bool artValid_ = false;
  bool artShown_ = false;   // a real cover (not the placeholder) is on screen...
  uint32_t artTrackId_ = 0; // ...for this track
  uint32_t artStaleSince_ = 0;

  int barFill_ = -1;
  int32_t shownSecond_[2] = {-2, -2};
  uint32_t lastMarquee_ = 0, lastProgress_ = 0, lastAnim_ = 0;
  uint32_t animStep_ = 0;
  int waitTextY_ = 0, dotsY_ = 0;
};
