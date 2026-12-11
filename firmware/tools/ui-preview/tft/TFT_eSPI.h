// Host stand-in for the parts of TFT_eSPI that the NowPlayingTFT UI uses, so the real UI
// code (NowPlayingTFTUI.h) can render into a PC framebuffer for previews.
//
// Fidelity: the smooth-font path (VLW parsing, metrics, textWidth, datums, glyph placement,
// sprite read-back blending, alphaBlend, the box for a missing glyph) follows TFT_eSPI 2.5.43
// line by line, so text looks exactly as on the device. Shapes (triangles, ellipses,
// anti-aliased round rects/circles) are simple re-implementations.
#pragma once

#include <math.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include <algorithm>
#include <vector>

#ifndef PROGMEM
#define PROGMEM
#endif
#ifndef pgm_read_byte
#define pgm_read_byte(p) (*(const uint8_t*)(p))
#endif

#define TFT_BLACK 0x0000
#define TL_DATUM 0
#define TC_DATUM 1
#define TR_DATUM 2

class TFT_eSprite;

class TFT_eSPI {
 public:
  TFT_eSPI(int16_t w = 240, int16_t h = 320) { resize(w, h); }
  virtual ~TFT_eSPI() { unloadFont(); }

  // --- geometry / misc ---
  int16_t width() const { return _vpW ? _vpW : _w; }
  // Rotation: odd = the other orientation of the same panel (framebuffer dimensions swap).
  void setRotation(uint8_t r) {
    if (((r ^ _rotation) & 1) != 0) resize(_h, _w);
    _rotation = r & 3;
  }
  int16_t height() const { return _vpH ? _vpH : _h; }
  void setSwapBytes(bool) {}
  void startWrite() {}
  void endWrite() {}
  void setTextFont(int) {}
  void setTextSize(int) {}
  uint16_t color565(uint8_t r, uint8_t g, uint8_t b) const {
    return static_cast<uint16_t>(((r & 0xF8) << 8) | ((g & 0xFC) << 3) | (b >> 3));
  }
  uint16_t alphaBlend(uint8_t alpha, uint16_t fgc, uint16_t bgc) const {  // as TFT_eSPI
    uint32_t rxb = bgc & 0xF81F;
    rxb += ((fgc & 0xF81F) - rxb) * (alpha >> 2) >> 6;
    uint32_t xgx = bgc & 0x07E0;
    xgx += ((fgc & 0x07E0) - xgx) * alpha >> 8;
    return (rxb & 0xF81F) | (xgx & 0x07E0);
  }
  // vpDatum false: the viewport only clips, coordinates stay the screen's (as in TFT_eSPI)
  void setViewport(int32_t x, int32_t y, int32_t w, int32_t h, bool vpDatum = true) {
    _vpX = x;
    _vpY = y;
    _vpW = w;
    _vpH = h;
    _vpDatum = vpDatum;
  }
  void resetViewport() {
    _vpX = _vpY = _vpW = _vpH = 0;
    _vpDatum = true;
  }

  // --- pixels (viewport-relative, clipped) ---
  void drawPixel(int32_t x, int32_t y, uint32_t c) {
    if (_vpDatum) {
      x += _vpX;
      y += _vpY;
    }
    if (_vpW && (x < _vpX || x >= _vpX + _vpW || y < _vpY || y >= _vpY + _vpH)) return;
    if (x < 0 || y < 0 || x >= _w || y >= _h) return;
    _fb[y * _w + x] = _storeSwapped ? swap16(static_cast<uint16_t>(c)) : static_cast<uint16_t>(c);
  }
  uint16_t readPixel(int32_t x, int32_t y) const {
    if (_vpDatum) {
      x += _vpX;
      y += _vpY;
    }
    if (x < 0 || y < 0 || x >= _w || y >= _h) return 0;
    return _storeSwapped ? swap16(_fb[y * _w + x]) : _fb[y * _w + x];
  }
  // panel commands (no-ops on the PC)
  void writecommand(uint8_t) {}
  void writedata(uint8_t) {}
  void invertDisplay(bool) {}
  void drawFastHLine(int32_t x, int32_t y, int32_t w, uint32_t c) {
    for (int32_t i = 0; i < w; ++i) drawPixel(x + i, y, c);
  }
  void fillRect(int32_t x, int32_t y, int32_t w, int32_t h, uint32_t c) {
    for (int32_t j = 0; j < h; ++j) drawFastHLine(x, y + j, w, c);
  }
  void fillScreen(uint32_t c) { fillRect(0, 0, _w, _h, c); }
  void drawRect(int32_t x, int32_t y, int32_t w, int32_t h, uint32_t c) {
    drawFastHLine(x, y, w, c);
    drawFastHLine(x, y + h - 1, w, c);
    for (int32_t j = 0; j < h; ++j) {
      drawPixel(x, y + j, c);
      drawPixel(x + w - 1, y + j, c);
    }
  }
  void pushImage(int32_t x, int32_t y, int32_t w, int32_t h, const uint16_t* data) {
    for (int32_t j = 0; j < h; ++j)
      for (int32_t i = 0; i < w; ++i) drawPixel(x + i, y + j, data[j * w + i]);
  }
  void fillTriangle(int32_t x0, int32_t y0, int32_t x1, int32_t y1, int32_t x2, int32_t y2, uint32_t c) {
    const int32_t minY = std::min(y0, std::min(y1, y2)), maxY = std::max(y0, std::max(y1, y2));
    const int32_t minX = std::min(x0, std::min(x1, x2)), maxX = std::max(x0, std::max(x1, x2));
    auto edge = [](float ax, float ay, float bx, float by, float px, float py) {
      return (bx - ax) * (py - ay) - (by - ay) * (px - ax);
    };
    const float area = edge(x0, y0, x1, y1, x2, y2);
    if (area == 0) return;
    for (int32_t y = minY; y <= maxY; ++y)
      for (int32_t x = minX; x <= maxX; ++x) {
        const float w0 = edge(x1, y1, x2, y2, x, y), w1 = edge(x2, y2, x0, y0, x, y), w2 = edge(x0, y0, x1, y1, x, y);
        if ((w0 >= 0 && w1 >= 0 && w2 >= 0) || (w0 <= 0 && w1 <= 0 && w2 <= 0)) drawPixel(x, y, c);
      }
  }
  void fillCircle(int32_t cx, int32_t cy, int32_t r, uint32_t c) { fillEllipse(cx, cy, r, r, c); }
  void fillEllipse(int32_t cx, int32_t cy, int32_t rx, int32_t ry, uint32_t c) {
    for (int32_t y = -ry; y <= ry; ++y)
      for (int32_t x = -rx; x <= rx; ++x)
        if (static_cast<float>(x * x) / (rx * rx) + static_cast<float>(y * y) / (ry * ry) <= 1.0f) drawPixel(cx + x, cy + y, c);
  }
  // Anti-aliased shapes: 4x4 supersampled coverage, blended with `bg` (as the device does).
  void fillSmoothRoundRect(int32_t x, int32_t y, int32_t w, int32_t h, int32_t r, uint32_t c, uint32_t bg = 0x00FFFFFF) {
    if (r > w / 2) r = w / 2;
    if (r > h / 2) r = h / 2;
    for (int32_t j = 0; j < h; ++j)
      for (int32_t i = 0; i < w; ++i) {
        int cov = 0;
        for (int sy = 0; sy < 4; ++sy)
          for (int sx = 0; sx < 4; ++sx) {
            const float px = i + (sx + 0.5f) / 4, py = j + (sy + 0.5f) / 4;
            const float qx = px < r ? r - px : (px > w - r ? px - (w - r) : 0);
            const float qy = py < r ? r - py : (py > h - r ? py - (h - r) : 0);
            if (qx * qx + qy * qy <= static_cast<float>(r * r)) ++cov;
          }
        if (cov) drawPixel(x + i, y + j, cov == 16 ? c : alphaBlend(cov * 255 / 16, c, bg));
      }
  }
  void fillSmoothCircle(int32_t cx, int32_t cy, int32_t r, uint32_t c, uint32_t bg = 0x00FFFFFF) {
    fillSmoothRoundRect(cx - r, cy - r, 2 * r + 1, 2 * r + 1, r, c, bg);
  }

  // --- smooth (VLW) fonts, as TFT_eSPI's Smooth_font.cpp ---
  void loadFont(const uint8_t* a) {
    unloadFont();
    _font = a;
    const uint8_t* p = a;
    _gCount = static_cast<uint16_t>(rd32(p));
    rd32(p);
    rd32(p);
    rd32(p);
    _ascent = static_cast<uint16_t>(rd32(p));
    _descent = static_cast<uint16_t>(rd32(p));
    _maxAscent = _ascent;
    _maxDescent = _descent;
    uint32_t bitmapPtr = 24 + _gCount * 28;
    _g.resize(_gCount);
    for (uint16_t n = 0; n < _gCount; ++n) {
      Glyph& g = _g[n];
      g.uni = static_cast<uint16_t>(rd32(p));
      g.h = static_cast<uint8_t>(rd32(p));
      g.w = static_cast<uint8_t>(rd32(p));
      g.adv = static_cast<uint8_t>(rd32(p));
      g.dY = static_cast<int16_t>(rd32(p));
      g.dX = static_cast<int8_t>(rd32(p));
      rd32(p);
      if ((static_cast<int16_t>(g.h) - g.dY) > _maxDescent &&
          (((g.uni > 0x20) && (g.uni < 0xA0) && (g.uni != 0x7F)) || (g.uni > 0xFF)))
        _maxDescent = g.h - g.dY;
      g.bitmap = bitmapPtr;
      bitmapPtr += g.w * g.h;
    }
    _yAdvance = _maxAscent + _maxDescent;
    _spaceWidth = (_ascent + _descent) * 2 / 7;
    _fontLoaded = true;
  }
  void unloadFont() {
    _g.clear();
    _fontLoaded = false;
  }
  int16_t fontHeight() const { return _fontLoaded ? _yAdvance : 8; }
  bool getUnicodeIndex(uint16_t u, uint16_t* index) const {
    for (uint16_t i = 0; i < _g.size(); ++i)
      if (_g[i].uni == u) {
        *index = i;
        return true;
      }
    return false;
  }
  int16_t textWidth(const char* s) {
    int32_t w = 0;
    _dec = 0;
    while (*s) {
      const uint16_t u = decodeUTF8(static_cast<uint8_t>(*s++));
      if (!u) continue;
      if (u == 0x20) {
        w += _spaceWidth;
      } else {
        uint16_t n = 0;
        if (getUnicodeIndex(u, &n)) {
          if (w == 0 && _g[n].dX < 0) w -= _g[n].dX;
          if (*s) {
            w += _g[n].adv;
          } else {
            w += _g[n].dX + _g[n].w;
          }
        } else {
          w += _spaceWidth + 1;
        }
      }
    }
    return static_cast<int16_t>(w);
  }
  void setTextDatum(uint8_t d) { _datum = d; }
  void setTextColor(uint16_t c) { _fg = _bg = c; }
  void setTextColor(uint16_t fg, uint16_t bg) {
    _fg = fg;
    _bg = bg;
  }
  int16_t drawString(const char* s, int32_t x, int32_t y) {
    const int16_t w = textWidth(s);
    if (_datum == TC_DATUM) x -= w / 2;
    if (_datum == TR_DATUM) x -= w;
    _cx = x;
    _cy = y;
    _dec = 0;
    while (*s) {
      const uint16_t u = decodeUTF8(static_cast<uint8_t>(*s++));
      if (u) drawGlyph(u);
    }
    return w;
  }

  const uint16_t* framebuffer() const { return _fb.data(); }
  int16_t fbWidth() const { return _w; }
  int16_t fbHeight() const { return _h; }

 protected:
  struct Glyph {
    uint16_t uni;
    uint8_t h, w, adv;
    int16_t dY;
    int8_t dX;
    uint32_t bitmap;
  };

  static uint16_t swap16(uint16_t v) { return static_cast<uint16_t>((v >> 8) | (v << 8)); }
  bool _storeSwapped = false;  // sprites keep their pixels byte-swapped, as TFT_eSprite does
  uint8_t _rotation = 0;

  void resize(int16_t w, int16_t h) {
    _w = w;
    _h = h;
    _fb.assign(static_cast<size_t>(w) * h, 0);
  }
  virtual bool readBackBlend() const { return false; }  // sprites: true when fg == bg

  static uint32_t rd32(const uint8_t*& p) {
    const uint32_t v = (uint32_t(p[0]) << 24) | (uint32_t(p[1]) << 16) | (uint32_t(p[2]) << 8) | p[3];
    p += 4;
    return v;
  }

  uint16_t decodeUTF8(uint8_t c) {  // TFT_eSPI's byte-wise decoder (1-3 byte sequences)
    if ((c & 0x80) == 0x00) {
      _dec = 0;
      return c;
    }
    if (_dec == 0) {
      if ((c & 0xE0) == 0xC0) {
        _buf = c & 0x1F;
        _dec = 1;
        return 0;
      }
      if ((c & 0xF0) == 0xE0) {
        _buf = c & 0x0F;
        _dec = 2;
        return 0;
      }
    } else {
      if ((c & 0xC0) == 0x80) {
        _buf = static_cast<uint16_t>((_buf << 6) | (c & 0x3F));
        if (--_dec == 0) return _buf;
        return 0;
      }
    }
    _dec = 0;
    return c;
  }

  void drawGlyph(uint16_t code) {
    const uint16_t fg = _fg;
    uint16_t bg = _bg;
    if (code < 0x21) {
      if (code == 0x20) _cx += _spaceWidth;
      return;
    }
    uint16_t n = 0;
    if (!getUnicodeIndex(code, &n)) {
      drawRect(_cx, _cy + _maxAscent - _ascent, _spaceWidth, _ascent, fg);
      _cx += _spaceWidth + 1;
      return;
    }
    const Glyph& g = _g[n];
    if (_cx == 0) _cx -= g.dX;
    const int16_t cy = static_cast<int16_t>(_cy + _maxAscent - g.dY);
    const int16_t cx = static_cast<int16_t>(_cx + g.dX);
    const bool getBG = readBackBlend() && fg == bg;
    for (int32_t y = 0; y < g.h; ++y)
      for (int32_t x = 0; x < g.w; ++x) {
        const uint8_t a = pgm_read_byte(_font + g.bitmap + x + g.w * y);
        if (!a) continue;
        if (a == 0xFF) {
          drawPixel(x + cx, y + cy, fg);
        } else {
          if (getBG) bg = readPixel(x + cx, y + cy);
          drawPixel(x + cx, y + cy, alphaBlend(a, fg, bg));
        }
      }
    _cx += g.adv;
  }

  std::vector<uint16_t> _fb;
  int16_t _w = 0, _h = 0;
  int32_t _vpX = 0, _vpY = 0, _vpW = 0, _vpH = 0;
  bool _vpDatum = true;
  const uint8_t* _font = nullptr;
  std::vector<Glyph> _g;
  uint16_t _gCount = 0, _ascent = 0, _descent = 0, _maxAscent = 0, _maxDescent = 0, _yAdvance = 0, _spaceWidth = 0;
  bool _fontLoaded = false;
  uint8_t _datum = TL_DATUM;
  uint16_t _fg = 0xFFFF, _bg = 0;
  int32_t _cx = 0, _cy = 0;
  uint8_t _dec = 0;
  uint16_t _buf = 0;
};

class TFT_eSprite : public TFT_eSPI {
 public:
  explicit TFT_eSprite(TFT_eSPI* parent) : TFT_eSPI(0, 0), _parent(parent) { _storeSwapped = true; }
  void setColorDepth(int) {}
  void deleteSprite() { resize(0, 0); }
  void* createSprite(int16_t w, int16_t h) {
    resize(w, h);
    return _fb.data();
  }
  void* getPointer() { return _fb.data(); }
  void pushSprite(int32_t x, int32_t y) {
    std::vector<uint16_t> native(_fb.size());
    for (size_t i = 0; i < _fb.size(); ++i) native[i] = swap16(_fb[i]);
    _parent->pushImage(x, y, _w, _h, native.data());
  }

 protected:
  bool readBackBlend() const override { return true; }

 private:
  TFT_eSPI* _parent;
};
