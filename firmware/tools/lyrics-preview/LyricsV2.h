// LyricsV2.h — prototype of a livelier full-screen lyrics mode (PREVIEW ONLY: not used by the
// firmware yet). Rendered next to today's poster lyrics by render_lyrics.cpp.
//
// What's new compared with today's poster lyrics (NowPlayingUI kUpdate):
//   * colours from the album cover: a dark gradient of the cover's colour behind, its colour as the
//     accent (glow, unsung words tinted with it);
//   * a karaoke wipe: each word fills from left to right while it's sung (soft edge), instead of
//     switching from grey to white;
//   * a soft glow under the word being sung, pulsing on the beat (TEMPO), and a little bounce;
//   * instrumental gaps: three dots that fill up across the gap (so you see when singing comes
//     back) and pulse on the beat, then pop as the next line arrives;
//   * feelings in the words (lyrics_mood.py): hearts rise from "pyaar", sparkles from "taare",
//     drops fall from "aansu", notes from "dancing" (the eyes engine's shapes and rasteriser);
//   * the next line waits small at the bottom;
//   * smoother changes: the old line glides up and fades (no font-size jump), new words rise in.
//
// How it stays fast: every word is drawn ONCE (when its line is laid out) into a stencil, a
// coverage mask at 16 levels (4 bits a pixel: what it would cost on the device), plus a blurred
// copy for the glow. A frame only composes stencils with colours (no font drawing), and only the
// boxes that changed are sent, not whole rows.
#pragma once

#include <math.h>
#include <stdint.h>
#include <string.h>

#include <chrono>
#include <string>
#include <vector>

#include "ui/Eyes.h"

namespace lyv2 {

inline double g_usRaster = 0, g_usCompose = 0, g_usScene = 0;  // (preview timing)

struct RGB8 {
  int r = 0, g = 0, b = 0;
};
inline RGB8 mixc(RGB8 a, RGB8 b, float t) {
  return {static_cast<int>(a.r + (b.r - a.r) * t), static_cast<int>(a.g + (b.g - a.g) * t), static_cast<int>(a.b + (b.b - a.b) * t)};
}
inline RGB8 scalec(RGB8 a, float k) { return {static_cast<int>(a.r * k), static_cast<int>(a.g * k), static_cast<int>(a.b * k)}; }
inline RGB8 hexc(uint32_t h) { return {static_cast<int>((h >> 16) & 255), static_cast<int>((h >> 8) & 255), static_cast<int>(h & 255)}; }
inline float clamp01(float v) { return v < 0 ? 0 : (v > 1 ? 1 : v); }
inline float smooth(float t) {
  t = clamp01(t);
  return t * t * (3 - 2 * t);
}
inline float easeOutBack(float t) {
  t = clamp01(t) - 1;
  return 1 + 2.4f * t * t * t + 1.4f * t * t;
}

enum class Feel : uint8_t { None, Love, Sad, Shine, Party };

struct Line {
  uint32_t startMs;
  std::string text;  // "" = instrumental gap
  Feel feel;
  int feelWord;  // the word that carries the feeling (-1: none)
};

struct Box {
  int x0 = 0, y0 = 0, x1 = 0, y1 = 0;
  bool empty() const { return x1 <= x0 || y1 <= y0; }
};

struct Mask {
  int w = 0, h = 0;
  std::vector<uint8_t> a;  // coverage 0..255, quantised to 16 levels
  uint8_t at(int x, int y) const { return x < 0 || y < 0 || x >= w || y >= h ? 0 : a[static_cast<size_t>(y) * w + x]; }
};

template <class Sprite>
class LyricsV2 {
 public:
  static constexpr int kPad = 6;  // around each word, for the glow

  explicit LyricsV2(Sprite& scratch) : spr_(scratch) {}

  void begin(int w, int h, const uint8_t* const fonts[4]) {
    w_ = w;
    h_ = h;
    for (int i = 0; i < 4; ++i) fonts_[i] = fonts[i];
    full_ = true;
  }
  void setTheme(RGB8 accent, RGB8 accent2) {
    accent_ = accent;
    accent2_ = accent2;
    full_ = true;
  }
  void setBpm(float bpm) { bpm_ = bpm; }
  void setLines(const std::vector<Line>& lines, uint32_t endMs) {
    lines_ = lines;
    endMs_ = endMs;
    cur_ = Block();
    old_ = Block();
    oldOn_ = false;
    parts_.clear();
    full_ = true;
  }

  // Bytes the stencils of the lines on screen would take on the device (4 bits a pixel).
  size_t stencilBytes() const { return blockBytes(cur_) + (oldOn_ ? blockBytes(old_) : 0) + preview_.mask.a.size() / 2; }

  // One frame at song position `pos` and clock `now` (ms): composes what changed into `fb`
  // (RGB565, w*h) and returns the boxes that would be sent to the panel.
  void frame(uint32_t pos, uint32_t now, uint16_t* fb, std::vector<Box>& sent) {
    const float dt = lastNow_ ? (now - lastNow_) / 1000.0f : 0;
    lastNow_ = now;
    const int target = lineAt(pos);
    if (target != cur_.index) {
      if (cur_.index != -100) {
        old_ = cur_;
        for (Word& wd : old_.words) wd.glow = Mask();  // (fading out: no glow, no memory for it)
        oldOn_ = true;
        oldPos_ = pos;
      }
      layout(cur_, target);
      changeAt_ = now;
      nextPreview(target);
    }
    if (oldOn_ && now - changeAt_ > kOutMs) oldOn_ = false;
    beats_ = bpm_ > 0 ? pos / 60000.0f * bpm_ : 0;
    // feelings: particles leave the word when it starts being sung
    if (cur_.feel != Feel::None && !cur_.spawned && cur_.feelWord >= 0 && cur_.feelWord < static_cast<int>(cur_.words.size())) {
      const Word& w = cur_.words[cur_.feelWord];
      if (wipe(cur_, cur_.feelWord, pos) > 0) {
        spawn(cur_.feel, w.x + w.w / 2.0f, w.y + w.h / 2.0f, w.w);
        cur_.spawned = true;
      }
    }
    step(dt);

    // the scene, as items with a box and a fingerprint of how they look
    items_.clear();
    sceneBlock(old_, pos, now, true);
    sceneBlock(cur_, pos, now, false);
    scenePreview(now);
    sceneParticles();

    // what to send: items whose look changed, at their old and new place
    std::vector<Box> dirty;
    const bool wasFull = full_;  // (a whole-screen redraw is never skipped)
    if (full_) {
      dirty.push_back({0, 0, w_, h_});
      full_ = false;
    } else {
      for (const Item& it : items_) {
        const Item* p = findPrev(it.key);
        if (p && p->sig == it.sig) continue;
        if (p && it.kind == kWord && p->look == it.look && p->box.y0 == it.box.y0) {
          // only the wipe moved: just the strip it crossed (plus its soft edge)
          const int a = static_cast<int>(p->wipeX < it.wipeX ? p->wipeX : it.wipeX) - 6;
          const int b = static_cast<int>(p->wipeX > it.wipeX ? p->wipeX : it.wipeX) + 7;
          dirty.push_back({a, it.box.y0, b, it.box.y1});
          continue;
        }
        dirty.push_back(it.box);
        if (p) dirty.push_back(p->box);
      }
      for (const Item& p : prev_)
        if (!findCur(p.key)) dirty.push_back(p.box);
    }
    for (Box& b : dirty) clip(b);
    merge(dirty);
    // big changes (a line arriving or leaving) at 30 frames a second, small ones at 60: the
    // motion runs on the clock either way, this just keeps the panel link from flooding
    long area = 0;
    for (const Box& b : dirty) area += static_cast<long>(b.x1 - b.x0) * (b.y1 - b.y0);
    if (!wasFull && area * 5 > static_cast<long>(w_) * h_ && now - lastBigAt_ < 30) {
      sent.clear();
      return;  // (prev_ stays the last frame drawn, so nothing is missed next time)
    }
    if (area * 5 > static_cast<long>(w_) * h_) lastBigAt_ = now;
    sent = dirty;
    const auto c0 = std::chrono::steady_clock::now();
    for (const Box& b : dirty) compose(b, pos, fb);
    g_usCompose += std::chrono::duration<double, std::micro>(std::chrono::steady_clock::now() - c0).count();
    prev_ = items_;
  }

 private:
  static constexpr uint32_t kOutMs = 320, kInMs = 280, kStaggerMs = 55;

  struct Word {
    std::string text;
    int font = 0, x = 0, y = 0, w = 0, h = 0;  // text box (screen)
    float a0 = 0, a1 = 1;                       // sung from / to (fraction of the line)
    Mask mask, glow;                            // (kPad around the text box)
  };
  struct Block {
    int index = -100;
    bool gap = false;
    uint32_t t0 = 0, t1 = 0;
    int cy = 0;
    std::vector<Word> words;
    Feel feel = Feel::None;
    int feelWord = -1;
    bool spawned = false;
  };
  enum Kind : uint8_t { kWord, kGlow, kDot, kPreview, kPart };
  struct Item {
    uint32_t key;  // which thing (block / word / kind)
    uint32_t sig;  // how it looks this frame
    Box box;
    uint8_t kind;
    const Block* block;
    int word;
    float alpha, dy, wipeX, glowA, r;  // look
    uint32_t look;                      // everything but the wipe
    int cx, cy;                         // dots
  };
  struct Part {
    Feel feel;
    float x, y, vx, vy, age, life, size, rot, spin;
  };

  static size_t blockBytes(const Block& b) {
    size_t n = 0;
    for (const Word& w : b.words) n += (w.mask.a.size() + w.glow.a.size()) / 2;
    return n;
  }

  int lineAt(uint32_t pos) const {
    int i = -1;
    for (size_t k = 0; k < lines_.size(); ++k)
      if (lines_[k].startMs <= pos) i = static_cast<int>(k);
    return i;
  }

  void rasterise(Word& w) {
    const auto t0 = std::chrono::steady_clock::now();
    rasteriseImpl(w);
    g_usRaster += std::chrono::duration<double, std::micro>(std::chrono::steady_clock::now() - t0).count();
  }
  void rasteriseImpl(Word& w) {
    const int mw = w.w + 2 * kPad, mh = w.h + 2 * kPad;
    spr_.setColorDepth(16);
    spr_.createSprite(mw, mh);
    spr_.fillSprite(0);
    spr_.loadFont(fonts_[w.font]);
    spr_.setTextColor(0xFFFF, 0x0000);
    spr_.setTextDatum(0);
    spr_.drawString(w.text.c_str(), kPad, kPad);
    w.mask.w = mw;
    w.mask.h = mh;
    w.mask.a.assign(static_cast<size_t>(mw) * mh, 0);
    for (int y = 0; y < mh; ++y)
      for (int x = 0; x < mw; ++x) {
        const uint32_t c = spr_.readPixel(x, y);
        const int g = (c >> 5) & 63;
        const int a = g * 255 / 63;
        w.mask.a[static_cast<size_t>(y) * mw + x] = static_cast<uint8_t>(((a + 8) / 17) * 17);  // 16 levels
      }
    spr_.deleteSprite();
    // glow: the stencil blurred (box blur, radius 4, twice)
    std::vector<int> tmp(w.mask.a.begin(), w.mask.a.end()), out(tmp.size());
    for (int pass = 0; pass < 2; ++pass) {
      for (int y = 0; y < mh; ++y)
        for (int x = 0; x < mw; ++x) {
          int s = 0, n = 0;
          for (int k = -4; k <= 4; ++k) {
            const int xx = x + k;
            if (xx >= 0 && xx < mw) {
              s += tmp[static_cast<size_t>(y) * mw + xx];
              ++n;
            }
          }
          out[static_cast<size_t>(y) * mw + x] = s / n;
        }
      for (int y = 0; y < mh; ++y)
        for (int x = 0; x < mw; ++x) {
          int s = 0, n = 0;
          for (int k = -4; k <= 4; ++k) {
            const int yy = y + k;
            if (yy >= 0 && yy < mh) {
              s += out[static_cast<size_t>(yy) * mw + x];
              ++n;
            }
          }
          tmp[static_cast<size_t>(y) * mw + x] = s / n;
        }
    }
    w.glow.w = (mw + 1) / 2;
    w.glow.h = (mh + 1) / 2;
    w.glow.a.assign(static_cast<size_t>(w.glow.w) * w.glow.h, 0);
    for (int y = 0; y < w.glow.h; ++y)
      for (int x = 0; x < w.glow.w; ++x) {
        int sum = 0, n = 0;
        for (int dy = 0; dy < 2; ++dy)
          for (int dx = 0; dx < 2; ++dx)
            if (2 * x + dx < mw && 2 * y + dy < mh) {
              sum += tmp[static_cast<size_t>(2 * y + dy) * mw + 2 * x + dx];
              ++n;
            }
        const int a = (sum / n) * 3 / 2 > 255 ? 255 : (sum / n) * 3 / 2;
        w.glow.a[static_cast<size_t>(y) * w.glow.w + x] = static_cast<uint8_t>(((a + 8) / 17) * 17);
      }
  }

  int textW(int f, const std::string& s) {
    spr_.loadFont(fonts_[f]);
    return spr_.textWidth(s.c_str());
  }
  int fontH(int f) {
    spr_.loadFont(fonts_[f]);
    return spr_.fontHeight();
  }

  // Words into centred rows, each row in the biggest size that fits (a poster, like today's).
  void layout(Block& b, int index) {
    b = Block();
    b.index = index;
    if (index < 0) {  // before the first line: an intro gap
      b.gap = true;
      b.t0 = 0;
      b.t1 = lines_.empty() ? 4000 : lines_[0].startMs;
      b.cy = h_ * 42 / 100;
      return;
    }
    const Line& L = lines_[index];
    b.t0 = L.startMs;
    b.t1 = index + 1 < static_cast<int>(lines_.size()) ? lines_[index + 1].startMs : endMs_;
    b.cy = h_ * 42 / 100;
    b.feel = L.feel;
    b.feelWord = L.feelWord;
    std::vector<std::string> ws;
    for (size_t i = 0; i < L.text.size();) {
      while (i < L.text.size() && L.text[i] == ' ') ++i;
      size_t j = i;
      while (j < L.text.size() && L.text[j] != ' ') ++j;
      if (j > i) ws.push_back(L.text.substr(i, j - i));
      i = j;
    }
    if (ws.empty()) {
      b.gap = true;
      return;
    }
    const int boxW = w_ - 28, maxH = h_ - 96;  // (room for the next line at the bottom)
    // Try 1..5 balanced rows; each row gets the biggest size that fits; keep the split where the
    // most letters are big (a poster), as long as it fits the height.
    static const int kSize[4] = {48, 36, 28, 20};
    int chars = 0;
    for (const auto& s : ws) chars += static_cast<int>(s.size()) + 1;
    std::vector<std::vector<int>> rows;
    std::vector<int> rowFont;
    long bestScore = -1;
    for (int n = 1; n <= 5 && n <= static_cast<int>(ws.size()); ++n) {
      std::vector<std::vector<int>> rs(1);
      const int target = (chars + n - 1) / n;
      int rc = 0;
      for (int k = 0; k < static_cast<int>(ws.size()); ++k) {
        const int c = static_cast<int>(ws[k].size()) + 1;
        if (!rs.back().empty() && rc + c > target + target / 4 && static_cast<int>(rs.size()) < n) {
          rs.emplace_back();
          rc = 0;
        }
        rs.back().push_back(k);
        rc += c;
      }
      std::vector<int> fs;
      long score = 0;
      int total = 0;
      bool fits = true;
      for (const auto& r : rs) {
        std::string t;
        for (int k : r) t += (t.empty() ? "" : " ") + ws[k];
        int f = 0;
        while (f < 3 && textW(f, t) > boxW) ++f;
        if (textW(f, t) > boxW) fits = false;
        fs.push_back(f);
        total += fontH(f) * (f == 3 ? 100 : 86) / 100;
        score += static_cast<long>(t.size()) * kSize[f] * kSize[f];
      }
      if (rs.size() > 3) score = score * 3 / 4;  // fewer rows read better
      if (!fits || total > maxH) continue;
      if (score > bestScore) {
        bestScore = score;
        rows = rs;
        rowFont = fs;
      }
    }
    if (rows.empty()) {  // (nothing fitted: one word a row, small)
      for (int k = 0; k < static_cast<int>(ws.size()); ++k) {
        rows.push_back({k});
        rowFont.push_back(3);
      }
    }
    int total = 0;
    for (int f : rowFont) total += fontH(f) * (f == 3 ? 100 : 86) / 100;
    int y = b.cy - total / 2;
    int acc = 0;
    for (size_t r = 0; r < rows.size(); ++r) {
      const int f = rowFont[r], fh = fontH(f), rh = fh * (f == 3 ? 100 : 86) / 100;
      const int space = textW(f, "a a") - textW(f, "aa");
      int rw = 0;
      for (size_t k = 0; k < rows[r].size(); ++k) rw += (k ? space : 0) + textW(f, ws[rows[r][k]]);
      int x = (w_ - rw) / 2;
      for (int k : rows[r]) {
        Word wd;
        wd.text = ws[k];
        wd.font = f;
        wd.w = textW(f, ws[k]);
        wd.h = fh;
        wd.x = x;
        wd.y = y - (fh - rh) / 2;
        wd.a0 = acc * 0.9f / chars;
        acc += static_cast<int>(ws[k].size()) + 1;
        wd.a1 = acc * 0.9f / chars;
        x += wd.w + space;
        b.words.push_back(wd);
      }
      y += rh;
    }
    for (Word& wd : b.words) rasterise(wd);
  }

  void nextPreview(int index) {
    preview_ = Word();
    previewAt_ = -1;
    for (int k = index + 1; k < static_cast<int>(lines_.size()); ++k)
      if (!lines_[k].text.empty()) {
        std::string t = lines_[k].text;
        while (textW(3, t) > w_ - 24 && t.size() > 4) t = t.substr(0, t.size() - 4) + "...";
        preview_.text = t;
        preview_.font = 3;
        preview_.w = textW(3, t);
        preview_.h = fontH(3);
        preview_.x = (w_ - preview_.w) / 2;
        preview_.y = h_ - 34;
        rasterise(preview_);
        previewAt_ = k;
        break;
      }
  }

  float wipe(const Block& b, int k, uint32_t pos) const {
    const Word& w = b.words[k];
    const float lineMs = static_cast<float>(b.t1 - b.t0);
    const float s = b.t0 + w.a0 * lineMs, e = b.t0 + w.a1 * lineMs;
    return clamp01((pos - s) / (e - s > 1 ? e - s : 1));
  }
  float hit() const {  // the beat's kick: 1 on the beat, gone a third of a beat later
    if (bpm_ <= 0) return 0;
    const float f = beats_ - floorf(beats_);
    return f < 0.33f ? (1 - f / 0.33f) * (1 - f / 0.33f) : 0;
  }

  static uint32_t fnv(std::initializer_list<int> v) {
    uint32_t h = 2166136261u;
    for (int x : v) {
      h ^= static_cast<uint32_t>(x);
      h *= 16777619u;
    }
    return h;
  }

  void sceneBlock(const Block& b, uint32_t pos, uint32_t now, bool out) {
    if (b.index == -100 || (out && !oldOn_)) return;
    const uint32_t since = now - changeAt_;
    const float u = smooth(static_cast<float>(since) / kOutMs);
    const float outA = out ? 1 - u : 1, outDy = out ? -42 * u : 0;
    const uint32_t keyBase = (out ? 1u : 0u) << 24 | static_cast<uint32_t>(b.index + 2) << 8;
    const float kick = hit();
    if (b.gap) {  // three dots that fill across the gap, pulse on the beat, pop at its end
      const float g = clamp01((static_cast<float>(out ? oldPos_ : pos) - b.t0) / (b.t1 - b.t0 > 1 ? b.t1 - b.t0 : 1));
      const float endPop = out ? u : 0;
      for (int k = 0; k < 3; ++k) {
        const float f = clamp01(g * 3 - k);
        Item it{};
        it.kind = kDot;
        it.key = keyBase | 0x80u | static_cast<uint32_t>(k);
        it.r = (5 + 3 * f + 1.6f * kick * f) * (1 + 0.7f * endPop);
        it.alpha = (0.22f + 0.78f * f) * outA * smooth(static_cast<float>(since) / 200.0f + (out ? 1 : 0));
        it.cx = w_ / 2 + (k - 1) * 30;
        it.cy = b.cy;
        const int R = static_cast<int>(it.r) + 2;
        it.box = {it.cx - R, it.cy - R, it.cx + R + 1, it.cy + R + 1};
        it.sig = fnv({static_cast<int>(it.r * 4), static_cast<int>(it.alpha * 64)});
        items_.push_back(it);
      }
      return;
    }
    int current = -1;
    for (int k = 0; k < static_cast<int>(b.words.size()); ++k)
      if (wipe(b, k, out ? oldPos_ : pos) > 0) current = k;
    for (int k = 0; k < static_cast<int>(b.words.size()); ++k) {
      const Word& w = b.words[k];
      float a = outA, dy = outDy;
      if (!out) {
        const float q = clamp01((static_cast<float>(since) - kStaggerMs * k) / kInMs);
        a *= smooth(q * 1.4f);
        dy += 16 * (1 - easeOutBack(q));
      }
      const float p = out ? (wipe(b, k, oldPos_) > 0 ? 1.0f : 0.0f) : wipe(b, k, pos);
      const bool isCur = !out && k == current && p < 1;
      if (isCur) dy -= floorf(3.0f * kick + 0.5f);
      const float kick3 = floorf(kick * 2 + 0.5f) / 2;  // 0, 0.5, 1: the glow steps, it doesn't crawl
      const float glowA = (p <= 0 || out ? 0 : (isCur ? 0.34f + 0.22f * kick3 : 0.10f)) * a;
      const int idy = static_cast<int>(lrintf(dy));
      const Box bb = {w.x - kPad, w.y - kPad + idy, w.x + w.w + kPad, w.y + w.h + kPad + idy};
      if (a <= 0.01f) continue;
      Item g{};
      g.kind = kGlow;
      g.key = keyBase | static_cast<uint32_t>(k) << 1 | 1u;
      g.block = &b;
      g.word = k;
      g.dy = static_cast<float>(idy);
      g.glowA = glowA;
      g.box = bb;
      g.sig = fnv({idy, static_cast<int>(glowA * 32)});
      if (glowA > 0.01f) items_.push_back(g);
      Item t{};
      t.kind = kWord;
      t.key = keyBase | static_cast<uint32_t>(k) << 1;
      t.block = &b;
      t.word = k;
      t.alpha = a;
      t.dy = static_cast<float>(idy);
      t.wipeX = w.x + p * w.w;
      t.box = bb;
      t.look = fnv({idy, static_cast<int>(a * 64)});
      t.sig = fnv({idy, static_cast<int>(a * 64), static_cast<int>(t.wipeX)});
      items_.push_back(t);
    }
  }

  void scenePreview(uint32_t now) {
    if (previewAt_ < 0) return;
    Item it{};
    it.kind = kPreview;
    it.key = 0xFFFF0000u | static_cast<uint32_t>(previewAt_);
    it.alpha = smooth(static_cast<float>(now - changeAt_) / 350.0f);
    it.box = {preview_.x - kPad, preview_.y - kPad, preview_.x + preview_.w + kPad, preview_.y + preview_.h + kPad};
    it.sig = fnv({static_cast<int>(it.alpha * 64)});
    items_.push_back(it);
  }

  void spawn(Feel f, float x, float y, int width) {
    const int n = f == Feel::Shine ? 10 : (f == Feel::Love ? 8 : (f == Feel::Party ? 6 : 6));
    for (int i = 0; i < n; ++i) {
      Part p{};
      p.feel = f;
      p.x = x + rnd(-0.45f, 0.45f) * width;
      p.y = y + rnd(-6, 6);
      p.age = -i * 0.07f;  // a little cascade
      p.life = rnd(1.3f, 1.9f);
      p.rot = rnd(-0.3f, 0.3f);
      p.spin = rnd(-1.5f, 1.5f);
      switch (f) {
        case Feel::Love: p.vx = rnd(-16, 16); p.vy = -rnd(40, 62); p.size = rnd(9, 13); break;
        case Feel::Sad: p.vx = rnd(-4, 4); p.vy = rnd(12, 24); p.size = rnd(6, 8); p.rot = 0; break;
        case Feel::Shine: p.vx = rnd(-34, 34); p.vy = rnd(-38, 12); p.size = rnd(6, 11); p.life = rnd(0.9f, 1.4f); break;
        case Feel::Party: p.vx = rnd(-28, 28); p.vy = -rnd(32, 52); p.size = rnd(10, 13); break;
        default: break;
      }
      parts_.push_back(p);
    }
  }
  void step(float dt) {
    for (Part& p : parts_) {
      p.age += dt;
      if (p.age < 0) continue;
      if (p.feel == Feel::Sad) p.vy += 60 * dt;  // drops fall faster
      if (p.feel == Feel::Shine) {
        p.vx *= 1 - 1.8f * dt;
        p.vy *= 1 - 1.8f * dt;
      }
      p.x += p.vx * dt;
      p.y += p.vy * dt;
      p.rot += p.spin * dt;
    }
    std::vector<Part> keep;
    for (const Part& p : parts_)
      if (p.age < p.life) keep.push_back(p);
    parts_.swap(keep);
  }
  void sceneParticles() {
    canvas_.begin(w_, h_);
    const eyes::ShapeSet& S = eyes::shapes();
    for (size_t i = 0; i < parts_.size(); ++i) {
      const Part& p = parts_[i];
      if (p.age < 0) continue;
      const float k = p.age / p.life;
      float alpha = smooth(p.age / 0.12f) * (k > 0.65f ? 1 - (k - 0.65f) / 0.35f : 1.0f);
      float size = p.size;
      eyes::RGB col;
      switch (p.feel) {
        case Feel::Love:
          col = eyes::mix(eyes::rgbHex(0xFF5FA8), eyes::rgbHex(0xFF9CCB), (i % 3) / 2.0f);
          canvas_.addUnit(S.qHeart, {p.x, p.y}, size, size, p.rot, col, alpha);
          break;
        case Feel::Sad:
          col = eyes::rgbHex(0x8CC4FF);
          canvas_.addUnit(S.qTear, {p.x, p.y}, size * 0.75f, size * (1 + 0.3f * k), 0, col, alpha * 0.9f);
          break;
        case Feel::Shine:
          size *= eyes::fsin(eyes::kPi * k) + 0.2f;
          col = (i % 2) ? eyes::rgbHex(0xFFF3C4) : eyes::RGB{accent_.r / 255.0f, accent_.g / 255.0f, accent_.b / 255.0f};
          canvas_.addUnit(S.qSparkle, {p.x, p.y}, size, size, p.rot, col, alpha);
          break;
        case Feel::Party: {
          const eyes::ContourQ* note[3] = {&S.qNoteHead, &S.qNoteStem, &S.qNoteFlag};
          col = eyes::mix(eyes::RGB{accent_.r / 255.0f, accent_.g / 255.0f, accent_.b / 255.0f}, eyes::RGB{1, 1, 1}, 0.5f);
          canvas_.addUnit(note, 3, {p.x, p.y}, size, size, p.rot, col, alpha);
          break;
        }
        default: break;
      }
    }
    for (int i = 0; i < canvas_.count(); ++i) {
      Item it{};
      it.kind = kPart;
      it.key = 0xEE000000u | static_cast<uint32_t>(i);
      const eyes::Box cb = canvas_.box(i);
      it.box = {cb.x0, cb.y0, cb.x1, cb.y1};
      it.sig = 0x9E3779B9u ^ static_cast<uint32_t>(i) ^ canvas_.signature();  // (they move every frame)
      items_.push_back(it);
    }
  }

  const Item* findPrev(uint32_t key) const {
    for (const Item& p : prev_)
      if (p.key == key) return &p;
    return nullptr;
  }
  const Item* findCur(uint32_t key) const {
    for (const Item& p : items_)
      if (p.key == key) return &p;
    return nullptr;
  }
  void clip(Box& b) const {
    b.x0 = b.x0 < 0 ? 0 : b.x0;
    b.y0 = b.y0 < 0 ? 0 : b.y0;
    b.x1 = b.x1 > w_ ? w_ : b.x1;
    b.y1 = b.y1 > h_ ? h_ : b.y1;
  }
  static void merge(std::vector<Box>& v) {
    for (bool again = true; again;) {
      again = false;
      for (size_t i = 0; i < v.size() && !again; ++i) {
        if (v[i].empty()) {
          v.erase(v.begin() + static_cast<long>(i));
          again = true;
          break;
        }
        for (size_t j = i + 1; j < v.size(); ++j) {
          const Box &a = v[i], &b = v[j];
          if (a.x0 <= b.x1 + 4 && b.x0 <= a.x1 + 4 && a.y0 <= b.y1 + 4 && b.y0 <= a.y1 + 4) {
            v[i] = {a.x0 < b.x0 ? a.x0 : b.x0, a.y0 < b.y0 ? a.y0 : b.y0, a.x1 > b.x1 ? a.x1 : b.x1, a.y1 > b.y1 ? a.y1 : b.y1};
            v.erase(v.begin() + static_cast<long>(j));
            again = true;
            break;
          }
        }
      }
    }
  }

  RGB8 bg(int y) const {  // the cover's colour, dark at the top, fading to black
    const float t = static_cast<float>(y) / (h_ - 1);
    const float k = 0.06f + 0.30f * powf(1 - t, 1.5f);
    return mixc(scalec(accent_, k), scalec(accent2_, k * 0.6f), t);
  }

  void compose(const Box& b, uint32_t pos, uint16_t* fb) {
    (void)pos;
    if (bgFor_.r != accent_.r || bgFor_.g != accent_.g || bgFor_.b != accent_.b || static_cast<int>(bgTab_.size()) != h_) {
      bgTab_.resize(static_cast<size_t>(h_));
      for (int y = 0; y < h_; ++y) bgTab_[static_cast<size_t>(y)] = bg(y);
      bgFor_ = accent_;
    }
    const RGB8 sung = mixc({255, 255, 255}, accent_, 0.12f);
    const RGB8 unsung = mixc({62, 62, 68}, accent_, 0.28f);
    const RGB8 prevC = mixc({120, 120, 126}, accent_, 0.25f);
    const RGB8 dotC = mixc({255, 255, 255}, accent_, 0.3f);
    // the items that touch this box, once
    here_.clear();
    int py0 = h_, py1 = 0;  // rows with particles
    for (const Item& it : items_) {
      if (it.box.x1 <= b.x0 || it.box.x0 >= b.x1 || it.box.y1 <= b.y0 || it.box.y0 >= b.y1) continue;
      if (it.kind == kPart) {
        py0 = it.box.y0 < py0 ? it.box.y0 : py0;
        py1 = it.box.y1 > py1 ? it.box.y1 : py1;
      } else {
        here_.push_back(&it);
      }
    }
    const int bw = b.x1 - b.x0;
    row_.resize(static_cast<size_t>(bw) * 3);
    part_.resize(static_cast<size_t>(bw) * 3);
    for (int y = b.y0; y < b.y1; ++y) {
      const RGB8 c0 = bgTab_[static_cast<size_t>(y)];
      for (int i = 0; i < bw; ++i) {
        row_[3 * i] = c0.r;
        row_[3 * i + 1] = c0.g;
        row_[3 * i + 2] = c0.b;
      }
      for (const Item* ip : here_) {
        const Item& it = *ip;
        if (y < it.box.y0 || y >= it.box.y1) continue;
        const int ix0 = b.x0 > it.box.x0 ? b.x0 : it.box.x0, ix1 = b.x1 < it.box.x1 ? b.x1 : it.box.x1;
        if (it.kind == kGlow) {
          const Word& w = it.block->words[it.word];
          const int my = (y - (w.y - kPad + static_cast<int>(it.dy))) / 2;
          const int ga = static_cast<int>(it.glowA * 256);
          for (int x = ix0; x < ix1; ++x) {
            const int a = w.glow.at((x - (w.x - kPad)) / 2, my) * ga >> 8;
            if (a <= 0) continue;
            int* p = &row_[static_cast<size_t>(x - b.x0) * 3];
            p[0] += accent_.r * a >> 8;
            p[1] += accent_.g * a >> 8;
            p[2] += accent_.b * a >> 8;
          }
        } else if (it.kind == kWord || it.kind == kPreview) {
          const Word& w = it.kind == kWord ? it.block->words[it.word] : preview_;
          const int my = y - (w.y - kPad + static_cast<int>(it.dy));
          if (my < 0 || my >= w.mask.h) continue;
          const uint8_t* mrow = &w.mask.a[static_cast<size_t>(my) * w.mask.w];
          const int mx0 = w.x - kPad, al = static_cast<int>(it.alpha * 256);
          const int wx = static_cast<int>(it.wipeX * 16);  // (1/16 px)
          for (int x = ix0; x < ix1; ++x) {
            const int mx = x - mx0;
            if (mx < 0 || mx >= w.mask.w || mrow[mx] == 0) continue;
            RGB8 col = prevC;
            if (it.kind == kWord) {  // the wipe: sung left of it, unsung right of it, 8 px soft edge
              const int e = (wx - x * 16) / 8 + 128;  // 0..256 across the edge
              if (e >= 256) col = sung;
              else if (e <= 0) col = unsung;
              else col = {unsung.r + (sung.r - unsung.r) * e / 256, unsung.g + (sung.g - unsung.g) * e / 256, unsung.b + (sung.b - unsung.b) * e / 256};
            }
            const int a = mrow[mx] * al >> 8;
            int* p = &row_[static_cast<size_t>(x - b.x0) * 3];
            p[0] += (col.r - p[0]) * a >> 8;
            p[1] += (col.g - p[1]) * a >> 8;
            p[2] += (col.b - p[2]) * a >> 8;
          }
        } else if (it.kind == kDot) {
          const int r16 = static_cast<int>(it.r * 16), al = static_cast<int>(it.alpha * 256), dy = y - it.cy;
          for (int x = ix0; x < ix1; ++x) {
            const int dx = x - it.cx;
            const int d16 = static_cast<int>(eyes::isqrt(static_cast<uint32_t>((dx * dx + dy * dy) * 256)));
            int cov = r16 + 8 - d16;  // 1/16 px of coverage
            if (cov <= 0) continue;
            cov = cov > 16 ? 256 : cov * 16;
            const int a = cov * al >> 8;
            int* p = &row_[static_cast<size_t>(x - b.x0) * 3];
            p[0] += (dotC.r - p[0]) * a >> 8;
            p[1] += (dotC.g - p[1]) * a >> 8;
            p[2] += (dotC.b - p[2]) * a >> 8;
          }
        }
      }
      if (y >= py0 && y < py1) {  // particles, added like light (only rows that have them)
        canvas_.renderSpan(y, b.x0, b.x1, part_.data());
        for (int i = 0; i < 3 * bw; ++i) row_[static_cast<size_t>(i)] += part_[static_cast<size_t>(i)];
      }
      uint16_t* out = &fb[static_cast<size_t>(y) * w_ + b.x0];
      for (int i = 0; i < bw; ++i) {
        const int* p = &row_[static_cast<size_t>(i) * 3];
        const int r = p[0] > 255 ? 255 : p[0], g = p[1] > 255 ? 255 : p[1], bl = p[2] > 255 ? 255 : p[2];
        out[i] = static_cast<uint16_t>((r >> 3) << 11 | (g >> 2) << 5 | (bl >> 3));
      }
    }
  }

  float rnd(float lo, float hi) {
    rng_ ^= rng_ << 13;
    rng_ ^= rng_ >> 17;
    rng_ ^= rng_ << 5;
    return lo + (hi - lo) * ((rng_ & 0xFFFFFF) / 16777216.0f);
  }

  Sprite& spr_;
  const uint8_t* fonts_[4] = {};
  int w_ = 240, h_ = 320;
  RGB8 accent_ = {63, 224, 255}, accent2_ = {63, 224, 255};
  float bpm_ = 0, beats_ = 0;
  std::vector<Line> lines_;
  uint32_t endMs_ = 0, changeAt_ = 0, lastNow_ = 0, oldPos_ = 0, lastBigAt_ = 0;
  Block cur_, old_;
  bool oldOn_ = false, full_ = true;
  Word preview_;
  int previewAt_ = -1;
  std::vector<Item> items_, prev_;
  std::vector<Part> parts_;
  eyes::Canvas canvas_;
  uint32_t rng_ = 0x2545F491u;
  std::vector<const Item*> here_;
  std::vector<int> row_;
  std::vector<uint8_t> part_;
  std::vector<RGB8> bgTab_;
  RGB8 bgFor_ = {-1, -1, -1};
};

}  // namespace lyv2
