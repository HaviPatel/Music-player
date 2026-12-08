// Eyes.h — expressive robot eyes, drawn live from a handful of numbers (no stored pictures).
//
// Two glowing rounded shapes on black. Every frame each eye is described by its size, corner
// radius, where it looks, its lids (a top lid that can tilt, a flat bottom lid, and a round
// "smile" cut from below) and its shape (round, or an emoji shape: heart, star, X, > <). Moods set
// targets for those numbers and springs move towards them, so every change is smooth and a little
// bouncy. On top: blinks, glances (the eye on the side it looks to grows a bit), squash and
// stretch, and emoji extras (hearts, sparkles, tears, Zzz, notes, !, ?).
//
// Why it isn't choppy: nothing is decoded. A frame is a few polygons scan-converted row by row
// (4 sub-rows per pixel row for smooth edges), and only the rows/box that changed need sending.
// Animation runs on real time (dt), so a slow frame never slows the motion down.
//
// Portable C++ (no Arduino, no allocation), header-only: the host preview
// (firmware/tools/eyes-preview) draws with exactly this code.
//
//   eyes::Face face;  face.begin(240, 320, seed);  face.setMood(eyes::Mood::Happy);
//   every frame:  face.update(dt);  eyes::Canvas c;  face.draw(c);  c.renderRow(y, rgb) for each row
#pragma once

#include <math.h>
#include <stdint.h>
#include <string.h>

namespace eyes {

constexpr float kPi = 3.14159265f;

struct V2 {
  float x = 0, y = 0;
};
inline V2 lerp(V2 a, V2 b, float t) { return {a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t}; }
inline float lerpf(float a, float b, float t) { return a + (b - a) * t; }
inline float clampf(float v, float lo, float hi) { return v < lo ? lo : (v > hi ? hi : v); }
inline float smooth01(float t) {
  t = clampf(t, 0, 1);
  return t * t * (3 - 2 * t);
}
inline float easeOutBack(float t) {
  const float c = 1.9f;
  t = clampf(t, 0, 1) - 1;
  return 1 + (c + 1) * t * t * t + c * t * t;
}

struct RGB {
  float r = 0, g = 0, b = 0;
};
inline RGB rgbHex(uint32_t hex) { return {((hex >> 16) & 255) / 255.0f, ((hex >> 8) & 255) / 255.0f, (hex & 255) / 255.0f}; }
inline RGB mix(RGB a, RGB b, float t) { return {lerpf(a.r, b.r, t), lerpf(a.g, b.g, t), lerpf(a.b, b.b, t)}; }
inline RGB scale(RGB a, float k) { return {clampf(a.r * k, 0, 1), clampf(a.g * k, 0, 1), clampf(a.b * k, 0, 1)}; }

// ---------------------------------------------------------------------------------------------
// Shapes: every contour has kPts points, equally spaced along its outline, starting where it
// crosses x = 0 above its centre and going clockwise. Any two can therefore morph point by point.
// ---------------------------------------------------------------------------------------------
constexpr int kPts = 64;
struct Contour {
  V2 p[kPts];
};

enum class Shape : uint8_t { Round, Heart, Star, Cross, ChevronRight, ChevronLeft };

namespace detail {

constexpr int kFine = 720;

// A closed polyline (any orientation) -> kPts points as described above.
inline void resample(const V2* in, int n, Contour& out) {
  static V2 buf[kFine + 1];
  if (n > kFine) n = kFine;
  float area = 0;
  for (int i = 0; i < n; ++i) {
    const V2 a = in[i], b = in[(i + 1) % n];
    area += a.x * b.y - b.x * a.y;
  }
  for (int i = 0; i < n; ++i) buf[i] = area > 0 ? in[i] : in[n - 1 - i];  // clockwise on screen (y down)
  // start: the edge crossing x = 0 (going right) above the centre
  int si = 0;
  float st = 0;
  for (int i = 0; i < n; ++i) {
    const V2 a = buf[i], b = buf[(i + 1) % n];
    if (a.x <= 0 && b.x > 0 && a.y + b.y < 0) {
      si = i;
      st = -a.x / (b.x - a.x);
      break;
    }
  }
  // walk from there
  static V2 walk[kFine + 3];
  int m = 0;
  walk[m++] = lerp(buf[si], buf[(si + 1) % n], st);
  for (int k = 1; k <= n; ++k) walk[m++] = buf[(si + k) % n];  // ... up to buf[si] again
  walk[m++] = walk[0];  // closed: back to the start
  float total = 0;
  for (int i = 1; i < m; ++i) total += hypotf(walk[i].x - walk[i - 1].x, walk[i].y - walk[i - 1].y);
  int seg = 1;
  float acc = 0, segLen = hypotf(walk[1].x - walk[0].x, walk[1].y - walk[0].y);
  for (int k = 0; k < kPts; ++k) {
    const float target = total * k / kPts;
    while (acc + segLen < target && seg < m - 1) {
      acc += segLen;
      ++seg;
      segLen = hypotf(walk[seg].x - walk[seg - 1].x, walk[seg].y - walk[seg - 1].y);
    }
    const float t = segLen > 1e-6f ? (target - acc) / segLen : 0;
    out.p[k] = lerp(walk[seg - 1], walk[seg], clampf(t, 0, 1));
  }
}

inline void polygon(const V2* v, int n, Contour& out) { resample(v, n, out); }

inline void ellipse(V2 c, float rx, float ry, float rot, Contour& out) {
  V2 tmp[96];
  const float cr = cosf(rot), sr = sinf(rot);
  for (int i = 0; i < 96; ++i) {
    const float a = 2 * kPi * i / 96;
    const float x = rx * cosf(a), y = ry * sinf(a);
    tmp[i] = {c.x + x * cr - y * sr, c.y + x * sr + y * cr};
  }
  resample(tmp, 96, out);
}

// A thick stroke along a polyline (used for "?").
inline void stroke(const V2* c, int n, float half, Contour& out) {
  V2 tmp[2 * 64];
  int m = 0;
  for (int i = 0; i < n; ++i) {
    const V2 a = c[i > 0 ? i - 1 : 0], b = c[i < n - 1 ? i + 1 : n - 1];
    float dx = b.x - a.x, dy = b.y - a.y;
    const float l = hypotf(dx, dy) + 1e-6f;
    dx /= l;
    dy /= l;
    tmp[m++] = {c[i].x - dy * half, c[i].y + dx * half};
  }
  for (int i = n - 1; i >= 0; --i) {
    const V2 a = c[i > 0 ? i - 1 : 0], b = c[i < n - 1 ? i + 1 : n - 1];
    float dx = b.x - a.x, dy = b.y - a.y;
    const float l = hypotf(dx, dy) + 1e-6f;
    dx /= l;
    dy /= l;
    tmp[m++] = {c[i].x + dy * half, c[i].y - dx * half};
  }
  resample(tmp, m, out);
}

}  // namespace detail

// A rounded rectangle (half sizes hw, hh, corner radius r), sampled directly along its outline.
inline void roundRect(float hw, float hh, float r, Contour& out) {
  hw = hw < 0.5f ? 0.5f : hw;
  hh = hh < 0.5f ? 0.5f : hh;
  r = clampf(r, 0, hw < hh ? hw : hh);
  const float sx = hw - r, sy = hh - r, q = kPi * 0.5f * r;
  const float lens[9] = {sx, q, 2 * sy, q, 2 * sx, q, 2 * sy, q, sx};
  float total = 0;
  for (float l : lens) total += l;
  for (int k = 0; k < kPts; ++k) {
    float s = total * k / kPts;
    int i = 0;
    while (i < 8 && s > lens[i]) s -= lens[i++];
    V2 p;
    const float u = lens[i] > 1e-6f ? s / lens[i] : 0;
    switch (i) {
      case 0: p = {u * sx, -hh}; break;
      case 1: p = {sx + r * cosf(-kPi / 2 + u * kPi / 2), -sy + r * sinf(-kPi / 2 + u * kPi / 2)}; break;
      case 2: p = {hw, -sy + u * 2 * sy}; break;
      case 3: p = {sx + r * cosf(u * kPi / 2), sy + r * sinf(u * kPi / 2)}; break;
      case 4: p = {sx - u * 2 * sx, hh}; break;
      case 5: p = {-sx + r * cosf(kPi / 2 + u * kPi / 2), sy + r * sinf(kPi / 2 + u * kPi / 2)}; break;
      case 6: p = {-hw, sy - u * 2 * sy}; break;
      case 7: p = {-sx + r * cosf(kPi + u * kPi / 2), -sy + r * sinf(kPi + u * kPi / 2)}; break;
      default: p = {-sx + u * sx, -hh}; break;
    }
    out.p[k] = p;
  }
}

// The fixed shapes, in a [-1, 1] box (built once).
struct ShapeSet {
  Contour heart, star, cross, chevR, chevL;  // eye shapes
  Contour sparkle, tear, z, noteHead, noteStem, noteFlag, bangBar, bangDot, askHook, askDot;  // extras
  bool ready = false;
};

inline const ShapeSet& shapes() {
  static ShapeSet s;
  if (s.ready) return s;
  using detail::polygon;
  V2 v[detail::kFine];
  // heart: the classic curve, scaled into the box
  for (int i = 0; i < 360; ++i) {
    const float t = 2 * kPi * i / 360;
    const float x = 16 * powf(sinf(t), 3);
    const float y = -(13 * cosf(t) - 5 * cosf(2 * t) - 2 * cosf(3 * t) - cosf(4 * t));
    v[i] = {x / 16.5f, (y - 2.65f) / 15.0f};
  }
  polygon(v, 360, s.heart);
  // star: 5 points, the top one up
  for (int i = 0; i < 10; ++i) {
    const float a = -kPi / 2 + i * kPi / 5, r = (i % 2) ? 0.47f : 1.0f;
    v[i] = {r * cosf(a), r * sinf(a) + 0.1f};
  }
  polygon(v, 10, s.star);
  // X: two diagonal bars (their outline)
  {
    const float q = 0.44f;
    const V2 x[16] = {{0, -q},     {1 - q, -1}, {1, -1}, {1, -1 + q}, {q, 0},      {1, 1 - q}, {1, 1},  {1 - q, 1},
                      {0, q},      {-1 + q, 1}, {-1, 1}, {-1, 1 - q}, {-q, 0},     {-1, -1 + q}, {-1, -1}, {-1 + q, -1}};
    polygon(x, 16, s.cross);
  }
  // > and <
  {
    const float w = 0.62f;
    const V2 c[6] = {{-1, -1}, {-1 + w, -1}, {1, 0}, {-1 + w, 1}, {-1, 1}, {1 - 1.6f * w, 0}};
    polygon(c, 6, s.chevR);
    V2 m[6];
    for (int i = 0; i < 6; ++i) m[i] = {-c[i].x, c[i].y};
    polygon(m, 6, s.chevL);
  }
  // sparkle: a 4-point star with curved sides (an astroid)
  for (int i = 0; i < 200; ++i) {
    const float t = 2 * kPi * i / 200, c = cosf(t), sn = sinf(t);
    v[i] = {c * c * c, sn * sn * sn};
  }
  polygon(v, 200, s.sparkle);
  // tear: a drop, point up
  for (int i = 0; i < 200; ++i) {
    const float t = 2 * kPi * i / 200;
    v[i] = {0.85f * sinf(t) * powf(fabsf(sinf(t / 2)), 1.4f), -cosf(t)};
  }
  polygon(v, 200, s.tear);
  // Z
  {
    const float t = 0.38f;
    const V2 z[10] = {{-1, -1}, {1, -1}, {1, -1 + t}, {-0.42f, 1 - t}, {1, 1 - t}, {1, 1}, {-1, 1}, {-1, 1 - t}, {0.42f, -1 + t}, {-1, -1 + t}};
    polygon(z, 10, s.z);
  }
  // eighth note: head, stem, flag
  detail::ellipse({-0.38f, 0.66f}, 0.44f, 0.31f, -0.35f, s.noteHead);
  {
    const V2 st[4] = {{-0.02f, -1}, {0.14f, -1}, {0.14f, 0.62f}, {-0.02f, 0.62f}};
    polygon(st, 4, s.noteStem);
    const V2 fl[5] = {{0.1f, -1}, {0.62f, -0.62f}, {0.78f, -0.2f}, {0.52f, -0.42f}, {0.1f, -0.58f}};
    polygon(fl, 5, s.noteFlag);
  }
  // !
  {
    const V2 b[4] = {{-0.26f, -1}, {0.26f, -1}, {0.15f, 0.36f}, {-0.15f, 0.36f}};
    polygon(b, 4, s.bangBar);
    detail::ellipse({0, 0.8f}, 0.2f, 0.2f, 0, s.bangDot);
  }
  // ?
  {
    V2 c[40];
    int n = 0;
    for (int i = 0; i <= 28; ++i) {  // the hook: a 270 degree arc
      const float a = kPi * 1.05f + i * (kPi * 1.45f) / 28;
      c[n++] = {0.52f * cosf(a), -0.42f + 0.5f * sinf(a)};
    }
    c[n++] = {0.0f, 0.22f};
    detail::stroke(c, n, 0.17f, s.askHook);
    detail::ellipse({0, 0.8f}, 0.18f, 0.18f, 0, s.askDot);
  }
  s.ready = true;
  return s;
}

// ---------------------------------------------------------------------------------------------
// Canvas: a frame's draw list, scan-converted one row at a time (nonzero fill, 4 sub-rows per
// row, exact horizontal coverage), so the caller can stream rows to a display.
// ---------------------------------------------------------------------------------------------

// What part of an eye to keep: below its top lid, above its bottom lid, outside its smile circle.
struct Clip {
  bool on = false;
  float cx = 0;
  bool lid = false;
  float lidY = 0, lidM = 0;  // keep y >= lidY + lidM * (x - cx)
  bool low = false;
  float lowY = 0;            // keep y <= lowY
  bool smile = false;
  float sx = 0, sy = 0, sr = 0;  // drop inside this circle
};

class Canvas {
 public:
  static constexpr int kMaxItems = 64, kMaxContours = 120, kMaxW = 320;

  void begin(int w, int h, RGB background) {
    w_ = w < kMaxW ? w : kMaxW;
    h_ = h;
    bg_ = background;
    ncont_ = nitems_ = 0;
  }
  int width() const { return w_; }
  int height() const { return h_; }

  // Adds `n` contours, each mapped p -> centre + R(rot) * (p.x * sx, p.y * sy), as one shape.
  bool add(const Contour* const* src, int n, V2 centre, float sx, float sy, float rot, RGB top, RGB bottom,
           float alpha, const Clip* clip = nullptr) {
    if (nitems_ >= kMaxItems || ncont_ + n > kMaxContours || alpha <= 0.002f) return false;
    Item& it = items_[nitems_];
    it.first = ncont_;
    it.n = n;
    it.top = top;
    it.bottom = bottom;
    it.alpha = clampf(alpha, 0, 1);
    it.clip = clip ? *clip : Clip();
    it.minx = it.miny = 1e9f;
    it.maxx = it.maxy = -1e9f;
    const float c = cosf(rot), s = sinf(rot);
    for (int k = 0; k < n; ++k) {
      Contour& dst = cont_[ncont_++];
      for (int i = 0; i < kPts; ++i) {
        const float x = src[k]->p[i].x * sx, y = src[k]->p[i].y * sy;
        const V2 q = {centre.x + x * c - y * s, centre.y + x * s + y * c};
        dst.p[i] = q;
        it.minx = q.x < it.minx ? q.x : it.minx;
        it.maxx = q.x > it.maxx ? q.x : it.maxx;
        it.miny = q.y < it.miny ? q.y : it.miny;
        it.maxy = q.y > it.maxy ? q.y : it.maxy;
      }
    }
    it.y0 = it.miny;
    it.y1 = it.maxy;
    ++nitems_;
    return true;
  }
  bool add(const Contour& src, V2 centre, float sx, float sy, float rot, RGB color, float alpha) {
    const Contour* one[1] = {&src};
    return add(one, 1, centre, sx, sy, rot, color, color, alpha);
  }

  // The box everything in this frame covers (for sending only what changed). False if empty.
  bool bounds(int& x0, int& y0, int& x1, int& y1) const {
    if (nitems_ == 0) return false;
    float a = 1e9f, b = 1e9f, c = -1e9f, d = -1e9f;
    for (int i = 0; i < nitems_; ++i) {
      a = items_[i].minx < a ? items_[i].minx : a;
      b = items_[i].miny < b ? items_[i].miny : b;
      c = items_[i].maxx > c ? items_[i].maxx : c;
      d = items_[i].maxy > d ? items_[i].maxy : d;
    }
    x0 = a < 0 ? 0 : static_cast<int>(a);
    y0 = b < 0 ? 0 : static_cast<int>(b);
    x1 = c + 2 > w_ ? w_ : static_cast<int>(c) + 2;
    y1 = d + 2 > h_ ? h_ : static_cast<int>(d) + 2;
    return x1 > x0 && y1 > y0;
  }

  // Row y as linear RGB 0..1 (3 floats per pixel, width() pixels).
  void renderRow(int y, float* rgb) const {
    for (int x = 0; x < w_; ++x) {
      rgb[3 * x] = bg_.r;
      rgb[3 * x + 1] = bg_.g;
      rgb[3 * x + 2] = bg_.b;
    }
    for (int i = 0; i < nitems_; ++i) {
      const Item& it = items_[i];
      if (y + 1 <= it.miny || y > it.maxy) continue;
      xa_ = it.minx < 0 ? 0 : static_cast<int>(it.minx);
      xb_ = it.maxx + 2 > w_ ? w_ : static_cast<int>(it.maxx) + 2;
      if (xb_ <= xa_) continue;
      for (int x = xa_; x < xb_; ++x) cov_[x] = 0;
      for (int s = 0; s < 4; ++s) coverRow(it, y + (s + 0.5f) * 0.25f);
      const float t = it.y1 > it.y0 ? clampf((y + 0.5f - it.y0) / (it.y1 - it.y0), 0, 1) : 0;
      const RGB col = mix(it.top, it.bottom, t);
      for (int x = xa_; x < xb_; ++x) {
        const float c = (cov_[x] > 1 ? 1 : cov_[x]) * it.alpha;
        if (c <= 0) continue;
        float* p = rgb + 3 * x;
        p[0] += (col.r - p[0]) * c;
        p[1] += (col.g - p[1]) * c;
        p[2] += (col.b - p[2]) * c;
      }
    }
  }

  // Row y as RGB565 (native byte order), what a panel takes.
  void renderRow565(int y, uint16_t* out, float scanline = 1.0f) const {
    float rgb[3 * kMaxW];
    renderRow(y, rgb);
    for (int x = 0; x < w_; ++x) {
      const int r = static_cast<int>(rgb[3 * x] * scanline * 31 + 0.5f), g = static_cast<int>(rgb[3 * x + 1] * scanline * 63 + 0.5f),
                b = static_cast<int>(rgb[3 * x + 2] * scanline * 31 + 0.5f);
      out[x] = static_cast<uint16_t>(r << 11 | g << 5 | b);
    }
  }

 private:
  struct Item {
    int first = 0, n = 0;
    RGB top, bottom;
    float alpha = 1, y0 = 0, y1 = 1;
    Clip clip;
    float minx = 0, miny = 0, maxx = 0, maxy = 0;
  };

  void addSpan(float a, float b) const {
    if (a < xa_) a = static_cast<float>(xa_);
    if (b > xb_) b = static_cast<float>(xb_);
    if (a >= b) return;
    const int ia = static_cast<int>(a), ib = static_cast<int>(b);
    if (ia == ib) {
      cov_[ia] += (b - a) * 0.25f;
      return;
    }
    cov_[ia] += (ia + 1 - a) * 0.25f;
    for (int i = ia + 1; i < ib; ++i) cov_[i] += 0.25f;
    if (ib < xb_) cov_[ib] += (b - ib) * 0.25f;
  }

  void clipSpan(const Clip& c, float ys, float a, float b) const {
    if (c.on) {
      if (c.low && ys > c.lowY) return;
      if (c.lid) {
        if (fabsf(c.lidM) < 1e-4f) {
          if (ys < c.lidY) return;
        } else {
          const float xb = c.cx + (ys - c.lidY) / c.lidM;
          if (c.lidM > 0) b = b < xb ? b : xb;
          else a = a > xb ? a : xb;
        }
      }
      if (a >= b) return;
      if (c.smile) {
        const float dy = ys - c.sy;
        if (fabsf(dy) < c.sr) {
          const float d = sqrtf(c.sr * c.sr - dy * dy);
          addSpan(a, b < c.sx - d ? b : c.sx - d);
          addSpan(a > c.sx + d ? a : c.sx + d, b);
          return;
        }
      }
    }
    addSpan(a, b);
  }

  void coverRow(const Item& it, float ys) const {
    float xs[96];
    int ws[96];
    int n = 0;
    for (int k = 0; k < it.n; ++k) {
      const Contour& c = cont_[it.first + k];
      for (int i = 0; i < kPts; ++i) {
        const V2 a = c.p[i], b = c.p[(i + 1) % kPts];
        if ((a.y <= ys && b.y > ys) || (b.y <= ys && a.y > ys)) {
          if (n >= 96) break;
          xs[n] = a.x + (ys - a.y) * (b.x - a.x) / (b.y - a.y);
          ws[n] = b.y > a.y ? 1 : -1;
          ++n;
        }
      }
    }
    for (int i = 1; i < n; ++i) {  // insertion sort (a handful of crossings)
      const float x = xs[i];
      const int w = ws[i];
      int j = i - 1;
      while (j >= 0 && xs[j] > x) {
        xs[j + 1] = xs[j];
        ws[j + 1] = ws[j];
        --j;
      }
      xs[j + 1] = x;
      ws[j + 1] = w;
    }
    int wind = 0;
    for (int i = 0; i < n; ++i) {
      const int before = wind;
      wind += ws[i];
      if (before == 0 && wind != 0) {
        // span starts here; find where it ends
        int j = i + 1, w2 = wind;
        while (j < n) {
          w2 += ws[j];
          if (w2 == 0) break;
          ++j;
        }
        if (j < n) clipSpan(it.clip, ys, xs[i], xs[j]);
        wind = w2;
        i = j;
      }
    }
  }

  int w_ = 0, h_ = 0;
  RGB bg_;
  Contour cont_[kMaxContours];
  int ncont_ = 0;
  Item items_[kMaxItems];
  int nitems_ = 0;
  mutable float cov_[kMaxW + 2] = {};
  mutable int xa_ = 0, xb_ = 0;
};

// ---------------------------------------------------------------------------------------------
// Moods and the face
// ---------------------------------------------------------------------------------------------
enum class Mood : uint8_t {
  Neutral,
  Happy,
  Love,
  Sparkle,
  Groove,
  Surprised,
  Sad,
  Angry,
  Sleepy,
  Dizzy,
  Laugh,
  Suspicious,
  Confused,
  Wink,
};

inline const char* moodName(Mood m) {
  switch (m) {
    case Mood::Neutral: return "neutral";
    case Mood::Happy: return "happy";
    case Mood::Love: return "love";
    case Mood::Sparkle: return "sparkle";
    case Mood::Groove: return "groove";
    case Mood::Surprised: return "surprised";
    case Mood::Sad: return "sad";
    case Mood::Angry: return "angry";
    case Mood::Sleepy: return "sleepy";
    case Mood::Dizzy: return "dizzy";
    case Mood::Laugh: return "laugh";
    case Mood::Suspicious: return "suspicious";
    case Mood::Confused: return "confused";
    case Mood::Wink: return "wink";
  }
  return "?";
}

// A damped spring towards a target (a little overshoot = life).
struct Spring {
  float x = 0, v = 0;
  void step(float target, float dt, float hz, float zeta) {
    const float w = 2 * kPi * hz;
    v += (-w * w * (x - target) - 2 * zeta * w * v) * dt;
    x += v * dt;
  }
};

class Face {
 public:
  // Colours, one per mood family (the eyes fade between them).
  static RGB colorFor(Mood m) {
    switch (m) {
      case Mood::Love: return rgbHex(0xFF5FA8);
      case Mood::Sparkle: return rgbHex(0xFFD64D);
      case Mood::Sad: return rgbHex(0x5C9DFF);
      case Mood::Angry: return rgbHex(0xFF5A36);
      case Mood::Sleepy: return rgbHex(0x2B9FB8);
      case Mood::Dizzy: return rgbHex(0xB48CFF);
      case Mood::Surprised: return rgbHex(0x7AF0FF);
      default: return rgbHex(0x3FE0FF);
    }
  }

  void begin(int w, int h, uint32_t seed = 1) {
    w_ = w;
    h_ = h;
    rng_ = seed ? seed : 1;
    const bool wide = w > h;
    eyeW_ = wide ? clampf(h * 0.33f, 40, 120) : clampf(w * 0.315f, 30, 120);
    eyeH_ = eyeW_ * 1.28f;
    gap_ = wide ? w * 0.19f : eyeW_ * 0.72f;
    cx_ = w * 0.5f;
    cy_ = h * (wide ? 0.5f : 0.46f);
    color_ = colorFor(Mood::Neutral);
    for (int e = 0; e < 2; ++e) {
      Eye& eye = eye_[e];
      eye.w.x = eyeW_;
      eye.h.x = eyeH_;
      eye.r.x = eyeW_ * 0.30f;
      eye.shape = eye.shapeTo = Shape::Round;
      eye.morph = 1;
    }
    nextBlink_ = 1.2f;
    nextGlance_ = 0.8f;
    setMood(Mood::Neutral);
  }

  void setMood(Mood m) {
    if (m == mood_ && moodT_ > 0) return;
    mood_ = m;
    moodT_ = 0;
    spawn_ = 0;
    for (int e = 0; e < 2; ++e) {
      const Shape want = shapeFor(m, e);
      Eye& eye = eye_[e];
      if (want != eye.shapeTo) {
        eye.shapeFrom = eye.shapeTo;
        eye.shapeTo = want;
        eye.pop = 0;  // squash, switch, spring back
        eye.morph = 0;
      }
    }
  }
  Mood mood() const { return mood_; }

  // Where to look, -1..1 each (overrides the idle glances until released). Later: the phone's gyro.
  void setGaze(float x, float y) {
    manualGaze_ = true;
    gazeX_ = clampf(x, -1, 1);
    gazeY_ = clampf(y, -1, 1);
  }
  void releaseGaze() { manualGaze_ = false; }
  // No blinks until resumed (for stills; and later e.g. while a menu is open).
  void holdBlinks(bool hold) { holdBlinks_ = hold; }
  void blinkNow() { blinkT_ = 0; }

  void update(float dt) {
    if (dt > 0.1f) dt = 0.1f;
    // fixed small steps: the springs stay stable whatever the frame rate
    while (dt > 0) {
      const float step = dt > 1.0f / 240 ? 1.0f / 240 : dt;
      tick(step);
      dt -= step;
    }
  }

  // The frame: glow, eyes, extras.
  void draw(Canvas& c) const {
    c.begin(w_, h_, RGB());
    const ShapeSet& S = shapes();
    for (int e = 0; e < 2; ++e) drawEye(c, e, true);
    for (int e = 0; e < 2; ++e) drawEye(c, e, false);
    for (const Particle& p : parts_) {
      if (!p.on) continue;
      const float k = p.age / p.life;
      const float alpha = smooth01(p.age / 0.15f) * (k > 0.7f ? 1 - (k - 0.7f) / 0.3f : 1.0f);
      float size = p.size;
      switch (p.kind) {
        case Fx::Sparkle: size *= sinf(kPi * k); break;
        case Fx::Z: size *= 0.6f + 0.6f * k; break;
        case Fx::Heart: size *= 0.7f + 0.3f * smooth01(k * 3); break;
        default: break;
      }
      const RGB col = p.color;
      switch (p.kind) {
        case Fx::Heart: c.add(S.heart, p.p, size, size, p.rot, col, alpha); break;
        case Fx::Sparkle: c.add(S.sparkle, p.p, size, size, p.rot, col, alpha); break;
        case Fx::Tear: c.add(S.tear, p.p, size * 0.75f, size * (1 + 0.25f * k), 0, col, alpha * 0.9f); break;
        case Fx::Z: c.add(S.z, p.p, size, size, p.rot, col, alpha); break;
        case Fx::Note: {
          const Contour* note[3] = {&S.noteHead, &S.noteStem, &S.noteFlag};
          c.add(note, 3, p.p, size, size, p.rot, col, col, alpha);
          break;
        }
        case Fx::Star: c.add(S.star, p.p, size, size, p.rot, col, alpha); break;
      }
    }
    // extras that belong to a mood rather than flying about
    if (mood_ == Mood::Dizzy) {
      for (int i = 0; i < 3; ++i) {
        const float a = moodT_ * 2 * kPi * 0.55f + i * 2 * kPi / 3;
        const float depth = 0.5f + 0.5f * sinf(a);
        const V2 p = {cx_ + cosf(a) * gap_ * 1.25f, cy_ - eyeH_ * 0.78f + sinf(a) * eyeH_ * 0.09f};
        const float s = eyeW_ * (0.07f + 0.05f * depth);
        c.add(S.star, p, s, s, a * 0.5f, rgbHex(0xFFD64D), 0.55f + 0.45f * depth);
      }
    }
    if (mood_ == Mood::Surprised || mood_ == Mood::Confused) {
      const float pop = easeOutBack(clampf((moodT_ - 0.12f) / 0.35f, 0, 1));
      if (pop > 0.01f) {
        const float s = eyeW_ * 0.2f * pop;
        const V2 p = {cx_ + gap_ + eyeW_ * 0.62f, cy_ - eyeH_ * 0.72f};
        const float wob = mood_ == Mood::Confused ? 0.18f * sinf(moodT_ * 2 * kPi * 0.9f) : 0.06f * sinf(moodT_ * 25) * expf(-moodT_ * 3);
        const RGB col = rgbHex(0xFFFFFF);
        if (mood_ == Mood::Surprised) {
          const Contour* bang[2] = {&S.bangBar, &S.bangDot};
          c.add(bang, 2, p, s * 0.7f, s, wob, col, col, 0.95f);
        } else {
          const Contour* ask[2] = {&S.askHook, &S.askDot};
          c.add(ask, 2, p, s * 0.8f, s, wob, col, col, 0.95f);
        }
      }
    }
  }

  // Row dimming for the scanline look (multiply row y's colour by this).
  static float scanline(int y) { return (y % 3 == 2) ? 0.72f : 1.0f; }

 private:
  enum class Fx : uint8_t { Heart, Sparkle, Tear, Z, Note, Star };
  struct Particle {
    bool on = false;
    Fx kind = Fx::Heart;
    V2 p, v;
    float age = 0, life = 1, size = 8, rot = 0, spin = 0, sway = 0, phase = 0, gravity = 0;
    RGB color;
  };
  struct Eye {
    Spring w, h, r, dx, dy, rot, lidTop, lidAngle, lidLow, smile;
    Shape shape = Shape::Round, shapeFrom = Shape::Round, shapeTo = Shape::Round;
    float pop = 1;    // 0..1: the squash-and-switch when the shape changes (1 = done)
    float morph = 1;  // 0..1 from shapeFrom to shapeTo
    float pulse = 0, blink = 0;  // this frame's heartbeat and blink
  };
  struct Pose {
    float w = 1, h = 1, r = 0.30f, dx = 0, dy = 0, rot = 0, lidTop = 0, lidAngle = 0, lidLow = 0, smile = 0;
  };

  static Shape shapeFor(Mood m, int e) {
    switch (m) {
      case Mood::Love: return Shape::Heart;
      case Mood::Sparkle: return Shape::Star;
      case Mood::Dizzy: return Shape::Cross;
      case Mood::Laugh: return e == 0 ? Shape::ChevronRight : Shape::ChevronLeft;
      default: return Shape::Round;
    }
  }

  // The resting look of eye e (0 = left) for mood m; dx/dy in px.
  Pose poseFor(Mood m, int e) const {
    Pose p;
    const bool left = e == 0;
    switch (m) {
      case Mood::Neutral: break;
      case Mood::Happy: p.w = 1.05f; p.h = 0.98f; p.r = 0.36f; p.smile = 0.62f; p.dy = -eyeH_ * 0.04f; break;
      case Mood::Love: p.w = 1.0f; p.h = 1.0f; break;
      case Mood::Sparkle: p.w = 1.0f; p.h = 1.0f; break;
      case Mood::Groove: p.smile = 0.3f; p.r = 0.34f; break;
      case Mood::Surprised: p.w = 1.12f; p.h = 1.18f; p.r = 0.46f; p.dy = -eyeH_ * 0.06f; break;
      case Mood::Sad: p.h = 0.92f; p.lidTop = 0.34f; p.lidAngle = 0.42f; p.dy = eyeH_ * 0.08f; break;
      case Mood::Angry: p.w = 1.06f; p.h = 0.9f; p.lidTop = 0.38f; p.lidAngle = -0.52f; p.dy = eyeH_ * 0.03f; break;
      case Mood::Sleepy: p.h = 0.96f; p.lidTop = 0.55f; p.lidAngle = 0.1f; p.dy = eyeH_ * 0.08f; break;
      case Mood::Dizzy: p.w = 0.95f; p.h = 0.95f; break;
      case Mood::Laugh: p.w = 0.92f; p.h = 0.92f; break;
      case Mood::Suspicious: p.w = 1.05f; p.lidTop = 0.38f; p.lidLow = 0.26f; p.lidAngle = left ? -0.08f : 0.12f; break;
      case Mood::Confused:
        if (left) {
          p.w = 0.86f; p.h = 0.84f; p.dy = eyeH_ * 0.05f;
        } else {
          p.w = 1.08f; p.h = 1.12f; p.lidTop = 0.16f; p.lidAngle = -0.3f;
        }
        break;
      case Mood::Wink:
        if (left) {
          p.h = 0.9f; p.smile = 1.0f; p.r = 0.4f;
        } else {
          p.smile = 0.25f;
        }
        break;
    }
    return p;
  }

  float rnd() {  // 0..1
    rng_ ^= rng_ << 13;
    rng_ ^= rng_ >> 17;
    rng_ ^= rng_ << 5;
    return (rng_ & 0xFFFFFF) / 16777216.0f;
  }
  float rnd(float a, float b) { return a + (b - a) * rnd(); }

  Particle* spawn(Fx kind) {
    for (Particle& p : parts_) {
      if (p.on) continue;
      p = Particle();
      p.on = true;
      p.kind = kind;
      p.phase = rnd(0, 6.28f);
      return &p;
    }
    return nullptr;
  }

  void emit(float dt) {
    spawn_ -= dt;
    if (spawn_ > 0) return;
    Particle* p = nullptr;
    switch (mood_) {
      case Mood::Love:
        spawn_ = rnd(0.35f, 0.6f);
        if ((p = spawn(Fx::Heart))) {
          p->p = {cx_ + rnd(-1.2f, 1.2f) * gap_, cy_ + eyeH_ * rnd(0.55f, 0.75f)};
          p->v = {0, -rnd(38, 55)};
          p->life = rnd(1.8f, 2.4f);
          p->size = eyeW_ * rnd(0.09f, 0.15f);
          p->sway = rnd(6, 12);
          p->color = mix(rgbHex(0xFF5FA8), rgbHex(0xFF9CCB), rnd());
        }
        break;
      case Mood::Sparkle:
        spawn_ = rnd(0.07f, 0.14f);
        if ((p = spawn(Fx::Sparkle))) {
          const float a = rnd(0, 2 * kPi);
          p->p = {cx_ + cosf(a) * gap_ * rnd(1.25f, 1.9f), cy_ + sinf(a) * eyeH_ * rnd(0.55f, 0.95f)};
          p->life = rnd(0.5f, 0.85f);
          p->size = eyeW_ * rnd(0.06f, 0.14f);
          p->spin = rnd(-1.5f, 1.5f);
          p->color = rnd() < 0.5f ? rgbHex(0xFFF3C4) : rgbHex(0xFFD64D);
        }
        break;
      case Mood::Sad:
        spawn_ = rnd(1.0f, 1.6f);
        if ((p = spawn(Fx::Tear))) {
          const int e = rnd() < 0.5f ? 0 : 1;
          const float ex = eyeX(e) + (e == 0 ? 1 : -1) * eyeW_ * 0.22f;
          p->p = {ex, cy_ + eye_[e].dy.x + eyeH_ * 0.42f};
          p->v = {0, 12};
          p->gravity = 230;
          p->life = 1.3f;
          p->size = eyeW_ * 0.085f;
          p->color = rgbHex(0x8CC4FF);
        }
        break;
      case Mood::Sleepy:
        spawn_ = 1.35f;
        if ((p = spawn(Fx::Z))) {
          p->p = {eyeX(1) + eyeW_ * 0.2f, cy_ - eyeH_ * 0.3f};
          p->v = {9, -26};
          p->life = 2.6f;
          p->size = eyeW_ * 0.13f;
          p->sway = 4;
          p->rot = -0.15f;
          p->color = rgbHex(0xBFEFFF);
        }
        break;
      case Mood::Groove:
        spawn_ = rnd(0.55f, 0.85f);
        if ((p = spawn(Fx::Note))) {
          const float side = rnd() < 0.5f ? -1.0f : 1.0f;
          p->p = {cx_ + side * (gap_ + eyeW_ * rnd(0.05f, 0.35f)), cy_ - eyeH_ * rnd(0.55f, 0.7f)};
          p->v = {side * rnd(2, 7), -rnd(26, 36)};
          p->life = rnd(2.0f, 2.6f);
          p->size = eyeW_ * rnd(0.13f, 0.17f);
          p->sway = 8;
          p->rot = side * 0.15f;
          p->color = rnd() < 0.5f ? rgbHex(0x9FF2FF) : rgbHex(0xFFFFFF);
        }
        break;
      default: spawn_ = 0.2f; break;
    }
  }

  float eyeX(int e) const { return cx_ + (e == 0 ? -gap_ : gap_); }

  void tick(float dt) {
    t_ += dt;
    moodT_ += dt;
    // colour fades to the mood's
    const float kc = 1 - expf(-dt / 0.18f);
    color_ = mix(color_, colorFor(mood_), kc);

    // ---- glances (where to look) ----
    const bool glancing = !manualGaze_ && (mood_ == Mood::Neutral || mood_ == Mood::Happy || mood_ == Mood::Groove ||
                                           mood_ == Mood::Love || mood_ == Mood::Sparkle || mood_ == Mood::Confused);
    if (glancing) {
      nextGlance_ -= dt;
      if (nextGlance_ <= 0) {
        const bool center = rnd() < 0.35f;
        gazeX_ = center ? 0 : rnd(-1, 1);
        gazeY_ = center ? 0 : rnd(-0.7f, 0.7f);
        if (mood_ != Mood::Neutral) {
          gazeX_ *= 0.4f;
          gazeY_ *= 0.4f;
        }
        nextGlance_ = rnd(1.1f, 3.2f);
      }
    } else if (!manualGaze_) {
      gazeX_ = gazeY_ = 0;
      if (mood_ == Mood::Suspicious) gazeX_ = sinf(moodT_ * 2 * kPi * 0.28f);
      if (mood_ == Mood::Sad) gazeY_ = 0.35f;
    }

    // ---- blinks ----
    nextBlink_ -= dt;
    const bool canBlink = mood_ != Mood::Laugh && mood_ != Mood::Dizzy && mood_ != Mood::Wink;
    if (nextBlink_ <= 0 && canBlink && !holdBlinks_) {
      blinkT_ = 0;
      const bool sleepy = mood_ == Mood::Sleepy;
      nextBlink_ = sleepy ? rnd(2.0f, 3.5f) : (rnd() < 0.18f ? 0.28f : rnd(2.2f, 5.5f));  // sometimes a double blink
    }
    blinkT_ += dt;
    const float blinkLen = mood_ == Mood::Sleepy ? 0.5f : 0.17f;
    float blink = 0;
    if (blinkT_ < blinkLen) {
      const float u = blinkT_ / blinkLen;
      blink = u < 0.38f ? smooth01(u / 0.38f) : (u < 0.5f ? 1 : 1 - smooth01((u - 0.5f) / 0.5f));
    }

    // ---- each eye ----
    for (int e = 0; e < 2; ++e) {
      Eye& eye = eye_[e];
      Pose p = poseFor(mood_, e);
      // life on top of the pose
      float bounce = 0, wobble = 0, squash = 0, pulse = 0;
      switch (mood_) {
        case Mood::Happy: bounce = -eyeH_ * 0.035f * fabsf(sinf(t_ * kPi * 1.1f)); break;
        case Mood::Groove: {  // bob to the beat (~118 BPM)
          const float beat = fabsf(sinf(t_ * kPi * 1.97f));
          bounce = -eyeH_ * 0.07f * beat;
          squash = 0.07f * (1 - beat);
          wobble = 0.05f * sinf(t_ * kPi * 0.985f);
          break;
        }
        case Mood::Love: {  // a heartbeat: lub-dub
          const float ph = fmodf(t_, 1.0f);
          pulse = 0.08f * (expf(-powf((ph - 0.1f) / 0.05f, 2)) + 0.7f * expf(-powf((ph - 0.3f) / 0.05f, 2)));
          break;
        }
        case Mood::Sparkle: wobble = (e == 0 ? 1 : -1) * 0.14f * sinf(t_ * 2 * kPi * 0.45f); pulse = 0.05f * sinf(t_ * 2 * kPi * 1.3f); break;
        case Mood::Angry: p.dx += 0.9f * sinf(t_ * 2 * kPi * 13); break;
        case Mood::Dizzy: wobble = (e == 0 ? 1 : -1) * 0.4f * sinf(t_ * 2 * kPi * 0.8f); p.dx += 6 * cosf(t_ * 2 * kPi * 0.8f); break;
        case Mood::Laugh: {
          const float giggle = sinf(t_ * 2 * kPi * 7) * (0.6f + 0.4f * sinf(t_ * 2 * kPi * 0.7f));
          bounce = eyeH_ * 0.03f * giggle;
          squash = 0.05f * giggle;
          break;
        }
        case Mood::Sleepy: p.lidTop += 0.16f * (0.5f + 0.5f * sinf(t_ * 2 * kPi * 0.22f)); break;
        default: break;
      }
      const float gx = gazeX_ * eyeW_ * 0.36f, gy = gazeY_ * eyeH_ * 0.17f;
      const float persp = (e == 0 ? -1 : 1) * gazeX_;  // the eye on the side it looks to is nearer
      const float near = 1 + (persp > 0 ? 0.10f : 0.06f) * persp;

      const float fast = 9.0f;  // Hz: gaze
      eye.dx.step(p.dx + gx, dt, fast, 0.55f);
      eye.dy.step(p.dy + gy + bounce, dt, mood_ == Mood::Groove || mood_ == Mood::Laugh ? 14.0f : fast, 0.6f);
      eye.w.step(eyeW_ * p.w * near, dt, 4.5f, 0.55f);
      eye.h.step(eyeH_ * p.h * near * (1 - squash), dt, 4.5f, 0.55f);
      eye.r.step(eyeW_ * p.r, dt, 4, 0.7f);
      eye.rot.step(wobble, dt, 5, 0.6f);
      eye.lidTop.step(p.lidTop, dt, 5, 0.75f);
      eye.lidAngle.step(p.lidAngle, dt, 5, 0.75f);
      eye.lidLow.step(p.lidLow, dt, 5, 0.75f);
      eye.smile.step(p.smile, dt, 5, 0.7f);
      eye.pulse = pulse;
      eye.blink = blink;
      // shape change: squash flat, switch while flat, spring back
      if (eye.pop < 1) {
        eye.pop = clampf(eye.pop + dt / 0.36f, 0, 1);
        if (eye.pop >= 0.25f) eye.shape = eye.shapeTo;
        eye.morph = clampf((eye.pop - 0.2f) / 0.5f, 0, 1);
      } else {
        eye.shape = eye.shapeTo;
        eye.morph = 1;
      }
    }

    // ---- extras ----
    emit(dt);
    for (Particle& p : parts_) {
      if (!p.on) continue;
      p.age += dt;
      if (p.age >= p.life) {
        p.on = false;
        continue;
      }
      p.v.y += p.gravity * dt;
      p.p.x += (p.v.x + p.sway * cosf(p.age * 3.1f + p.phase)) * dt;
      p.p.y += p.v.y * dt;
      p.rot += p.spin * dt;
    }
  }

  // How flat the eye is squashed by a shape change (1 = not at all).
  static float popSquash(float pop) {
    if (pop >= 1) return 1;
    if (pop < 0.25f) return 1 - 0.9f * smooth01(pop / 0.25f);
    return 0.1f + 0.9f * easeOutBack((pop - 0.25f) / 0.75f);
  }

  // An emoji shape and its scale for an eye of w x h (not Round: that one is built from w, h, r).
  static void unitShape(Shape s, float w, float h, Contour& out, float& sx, float& sy) {
    const ShapeSet& S = shapes();
    const float m = w > h ? w : h;
    sx = sy = m * 0.5f;
    switch (s) {
      case Shape::Heart: out = S.heart; sx = sy = m * 0.43f; return;
      case Shape::Star: out = S.star; sx = sy = m * 0.47f; return;
      case Shape::Cross: out = S.cross; sx = sy = m * 0.36f; return;
      case Shape::ChevronRight: out = S.chevR; sx = m * 0.3f; sy = m * 0.4f; return;
      case Shape::ChevronLeft: out = S.chevL; sx = m * 0.3f; sy = m * 0.4f; return;
      case Shape::Round: roundRect(1, 1, 0.3f, out); return;
    }
  }

  // The eye's outline in screen coordinates, and what of it to keep.
  void eyeGeometry(int e, float grow, Contour& out, Clip& clip, float& top, float& bottom) const {
    const Eye& eye = eye_[e];
    const float pulse = 1 + eye.pulse;
    const float squash = popSquash(eye.pop);
    const float blinkK = 1 - 0.9f * eye.blink;
    float w = eye.w.x * pulse * (1 + 0.12f * (1 - squash)) + 2 * grow;
    float h = eye.h.x * pulse * squash * blinkK + 2 * grow;
    // a quick glance stretches the eye sideways a little
    const float vx = fabsf(eye.dx.v);
    const float stretch = clampf(vx * 0.0009f, 0, 0.14f);
    w *= 1 + stretch;
    h *= 1 - stretch * 0.6f;
    if (h < 1.5f) h = 1.5f;
    const V2 c = {eyeX(e) + eye.dx.x, cy_ + eye.dy.x + eye.h.x * 0.45f * eye.blink * 0.2f};

    // shape: rounded rectangle, or an emoji shape, or between the two while switching
    Contour a, b;
    auto build = [&](Shape s, Contour& dst) {
      if (s == Shape::Round) {
        roundRect(w * 0.5f, h * 0.5f, eye.r.x + grow, dst);
        return;
      }
      float sx = 1, sy = 1;
      unitShape(s, eye.w.x * pulse + 2 * grow, eye.h.x * pulse + 2 * grow, dst, sx, sy);
      const float k = squash * blinkK;
      for (int i = 0; i < kPts; ++i) {
        dst.p[i].x *= sx * (1 + 0.12f * (1 - squash));
        dst.p[i].y *= sy * k;
      }
    };
    build(eye.shape, b);
    if (eye.morph < 1 && eye.shapeFrom != eye.shape) {
      build(eye.shapeFrom, a);
      for (int i = 0; i < kPts; ++i) out.p[i] = lerp(a.p[i], b.p[i], smooth01(eye.morph));
    } else {
      out = b;
    }
    const float cr = cosf(eye.rot.x), sr = sinf(eye.rot.x);
    for (int i = 0; i < kPts; ++i) {
      const V2 p = out.p[i];
      out.p[i] = {c.x + p.x * cr - p.y * sr, c.y + p.x * sr + p.y * cr};
    }

    // lids (only on round eyes: emoji shapes stay whole)
    clip = Clip();
    top = c.y - h * 0.5f;
    bottom = c.y + h * 0.5f;
    // lids fade in as an emoji shape turns back into a round eye
    const float shapeK = eye.shape != Shape::Round ? 0.0f : (eye.shapeFrom == Shape::Round ? 1.0f : smooth01(eye.morph));
    clip.cx = c.x;
    const float lidTop = eye.lidTop.x * shapeK, lidLow = eye.lidLow.x * shapeK, smile = eye.smile.x * shapeK;
    const float hh = h - 2 * grow;
    if (lidTop > 0.004f || fabsf(eye.lidAngle.x * shapeK) > 0.004f) {
      clip.on = clip.lid = true;
      clip.lidY = top + grow + lidTop * hh - grow;
      const float m = tanf(eye.lidAngle.x * shapeK);
      clip.lidM = e == 0 ? -m : m;  // + = the outer side lower (sad), - = the inner side (angry)
    }
    if (lidLow > 0.004f) {
      clip.on = clip.low = true;
      clip.lowY = bottom - grow - lidLow * hh + grow;
    }
    if (smile > 0.004f) {
      clip.on = clip.smile = true;
      const float R = eye.w.x * 0.95f;  // the glow keeps the centre, with a smaller circle
      clip.sr = R - grow;
      clip.sx = c.x;
      clip.sy = bottom - grow + R - smile * hh * 0.78f;
    }
  }

  void drawEye(Canvas& cv, int e, bool glow) const {
    Contour out;
    Clip clip;
    float top = 0, bottom = 0;
    const RGB col = color_;
    if (glow) {
      const float g = eyeW_ * 0.07f;
      for (int k = 2; k >= 1; --k) {
        eyeGeometry(e, g * k, out, clip, top, bottom);
        const Contour* one[1] = {&out};
        cv.add(one, 1, {0, 0}, 1, 1, 0, col, col, k == 2 ? 0.07f : 0.13f, &clip);
      }
      return;
    }
    eyeGeometry(e, 0, out, clip, top, bottom);
    const Contour* one[1] = {&out};
    cv.add(one, 1, {0, 0}, 1, 1, 0, scale(col, 1.12f), scale(col, 0.8f), 1.0f, &clip);
  }

  int w_ = 240, h_ = 320;
  float eyeW_ = 72, eyeH_ = 92, gap_ = 52, cx_ = 120, cy_ = 150;
  Eye eye_[2];
  Mood mood_ = Mood::Neutral;
  float t_ = 0, moodT_ = 0;
  RGB color_;
  float gazeX_ = 0, gazeY_ = 0;
  bool manualGaze_ = false, holdBlinks_ = false;
  float nextGlance_ = 1, nextBlink_ = 2, blinkT_ = 10, spawn_ = 0;
  Particle parts_[40];
  uint32_t rng_ = 1;
};

}  // namespace eyes
