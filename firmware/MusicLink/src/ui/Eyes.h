// Eyes.h — expressive robot eyes, drawn live from a handful of numbers (no stored pictures).
//
// Two glowing rounded shapes on black. Every frame each eye is described by its size, corner
// radius, where it looks, its lids (a top lid that can tilt, a flat bottom lid, and a round
// "smile" cut from below) and its shape (round, or an emoji shape: heart, star, X, > <). Moods set
// targets for those numbers and springs move towards them, so every change is smooth and a little
// bouncy. On top: blinks, glances (the eye on the side it looks to grows a bit), squash and
// stretch, and emoji extras (hearts, sparkles, tears, Zzz, notes, !, ?).
//
// Why it isn't choppy: nothing is decoded. A frame is a few polygons scan-converted row by row in
// whole-number maths (4 sub-rows per pixel row for smooth edges, only the edges crossing a row
// are looked at), only the boxes that changed are sent, and a frame where nothing moved is
// skipped. Animation runs on real time (dt), so a slow frame never slows the motion down.
//
// Portable C++ (no Arduino, no allocation), header-only: the display (EyesScreen.h) and the host
// preview (firmware/tools/eyes-preview) draw with exactly this code.
//
//   eyes::Face face;  face.begin(240, 320, seed);  face.setMood(eyes::Mood::Happy);
//   every frame:  face.update(dt);  face.draw(canvas);  canvas.renderSpan565(y, x0, x1, out, scan)
//   (MusicDirector picks the mood from the music: playing, a new song, paused for a while.)
#pragma once

#include <math.h>
#include <stdint.h>
#include <string.h>

#include <new>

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

// sin/cos from a table (the ESP32-C3 has no floating-point unit: sinf() costs ~100x more)
inline float fsin(float a) {
  static float* table = nullptr;  // (on the heap: no RAM taken until the eyes are used)
  if (table == nullptr) {
    float* t = new (std::nothrow) float[257];
    if (t == nullptr) return sinf(a);
    for (int i = 0; i <= 256; ++i) t[i] = sinf(2 * kPi * i / 256);
    table = t;
  }
  float u = a * (256 / (2 * kPi));
  u -= 256.0f * floorf(u / 256.0f);
  const int i = static_cast<int>(u);
  const float f = u - i;
  return table[i] + (table[i + 1] - table[i]) * f;
}
inline float fcos(float a) { return fsin(a + kPi * 0.5f); }

inline uint32_t isqrt(uint32_t v) {
  uint32_t r = 0, b = 1u << 30;
  while (b > v) b >>= 2;
  while (b) {
    if (v >= r + b) {
      v -= r + b;
      r = (r >> 1) + b;
    } else {
      r >>= 1;
    }
    b >>= 2;
  }
  return r;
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
// The same in whole numbers (1.0 = 4096), for shapes placed many times a frame (the extras).
struct ContourQ {
  int16_t x[kPts], y[kPts];
};
inline void toQ(const Contour& c, ContourQ& q) {
  for (int i = 0; i < kPts; ++i) {
    q.x[i] = static_cast<int16_t>(lrintf(c.p[i].x * 4096));
    q.y[i] = static_cast<int16_t>(lrintf(c.p[i].y * 4096));
  }
}

enum class Shape : uint8_t { Round, Heart, Star, Cross, ChevronRight, ChevronLeft };

namespace detail {

constexpr int kFine = 720;

// A closed polyline (any orientation) -> kPts points as described above.
inline void resample(const V2* in, int n, Contour& out) {
  if (n > kFine) n = kFine;
  // scratch on the heap (this runs once per shape, when the eyes start)
  V2* buf = new (std::nothrow) V2[2 * kFine + 4];
  if (buf == nullptr) {
    out = Contour();
    return;
  }
  V2* walk = buf + kFine + 1;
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
  delete[] buf;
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
      case 1: p = {sx + r * fcos(-kPi / 2 + u * kPi / 2), -sy + r * fsin(-kPi / 2 + u * kPi / 2)}; break;
      case 2: p = {hw, -sy + u * 2 * sy}; break;
      case 3: p = {sx + r * fcos(u * kPi / 2), sy + r * fsin(u * kPi / 2)}; break;
      case 4: p = {sx - u * 2 * sx, hh}; break;
      case 5: p = {-sx + r * fcos(kPi / 2 + u * kPi / 2), sy + r * fsin(kPi / 2 + u * kPi / 2)}; break;
      case 6: p = {-hw, sy - u * 2 * sy}; break;
      case 7: p = {-sx + r * fcos(kPi + u * kPi / 2), -sy + r * fsin(kPi + u * kPi / 2)}; break;
      default: p = {-sx + u * sx, -hh}; break;
    }
    out.p[k] = p;
  }
}

// The fixed shapes, in a [-1, 1] box (built once).
// About 5.6 KB, on the heap from the first use (prepareShapes()), so a program that never shows
// the eyes keeps that RAM.
struct ShapeSet {
  Contour heart, star, cross, chevR, chevL;  // eye shapes (morphed from the round eye)
  // the extras, in whole numbers
  ContourQ qHeart, qStar, qSparkle, qTear, qZ, qNoteHead, qNoteStem, qNoteFlag, qBangBar, qBangDot, qAskHook, qAskDot;
};

inline ShapeSet*& shapeStore() {
  static ShapeSet* s = nullptr;
  return s;
}

// Builds the shapes once (false if there is no memory for them).
inline bool prepareShapes() {
  if (shapeStore() != nullptr) return true;
  ShapeSet* ps = new (std::nothrow) ShapeSet();
  V2* v = new (std::nothrow) V2[detail::kFine];
  if (ps == nullptr || v == nullptr) {
    delete ps;
    delete[] v;
    return false;
  }
  ShapeSet& s = *ps;
  using detail::polygon;
  Contour tmp;  // an extra, before its whole-number copy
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
  polygon(v, 200, tmp);
  toQ(tmp, s.qSparkle);
  // tear: a drop, point up
  for (int i = 0; i < 200; ++i) {
    const float t = 2 * kPi * i / 200;
    v[i] = {0.85f * sinf(t) * powf(fabsf(sinf(t / 2)), 1.4f), -cosf(t)};
  }
  polygon(v, 200, tmp);
  toQ(tmp, s.qTear);
  // Z
  {
    const float t = 0.38f;
    const V2 z[10] = {{-1, -1}, {1, -1}, {1, -1 + t}, {-0.42f, 1 - t}, {1, 1 - t}, {1, 1}, {-1, 1}, {-1, 1 - t}, {0.42f, -1 + t}, {-1, -1 + t}};
    polygon(z, 10, tmp);
    toQ(tmp, s.qZ);
  }
  // eighth note: head, stem, flag
  detail::ellipse({-0.38f, 0.66f}, 0.44f, 0.31f, -0.35f, tmp);
  toQ(tmp, s.qNoteHead);
  {
    const V2 st[4] = {{-0.02f, -1}, {0.14f, -1}, {0.14f, 0.62f}, {-0.02f, 0.62f}};
    polygon(st, 4, tmp);
    toQ(tmp, s.qNoteStem);
    const V2 fl[5] = {{0.1f, -1}, {0.62f, -0.62f}, {0.78f, -0.2f}, {0.52f, -0.42f}, {0.1f, -0.58f}};
    polygon(fl, 5, tmp);
    toQ(tmp, s.qNoteFlag);
  }
  // !
  {
    const V2 b[4] = {{-0.26f, -1}, {0.26f, -1}, {0.15f, 0.36f}, {-0.15f, 0.36f}};
    polygon(b, 4, tmp);
    toQ(tmp, s.qBangBar);
    detail::ellipse({0, 0.8f}, 0.2f, 0.2f, 0, tmp);
    toQ(tmp, s.qBangDot);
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
    detail::stroke(c, n, 0.17f, tmp);
    toQ(tmp, s.qAskHook);
    detail::ellipse({0, 0.8f}, 0.18f, 0.18f, 0, tmp);
    toQ(tmp, s.qAskDot);
  }
  toQ(s.heart, s.qHeart);
  toQ(s.star, s.qStar);
  delete[] v;
  shapeStore() = ps;
  return true;
}

// The shapes (built on first use; call prepareShapes() first where memory is tight).
inline const ShapeSet& shapes() {
  if (shapeStore() == nullptr && !prepareShapes()) {
    static ShapeSet* none = new ShapeSet();  // (only if the first allocation failed)
    return *none;
  }
  return *shapeStore();
}

// ---------------------------------------------------------------------------------------------
// Canvas: a frame's draw list, scan-converted one row at a time in whole numbers.
//   - points are stored in 1/16 px, x positions while scanning in 1/4096 px;
//   - 4 sub-rows per pixel row, exact horizontal coverage, nonzero fill;
//   - each shape keeps only the edges crossing the current sub-row (sorted by where they start),
//     so a row costs a few edges per shape, not all 64;
//   - draws any part of a row (renderSpan565), so only what changed has to be sent.
// About 16 KB: allocate it once (EyesScreen borrows the cover buffer for it).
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

struct Box {
  int x0 = 0, y0 = 0, x1 = 0, y1 = 0;  // [x0, x1) x [y0, y1)
  bool empty() const { return x1 <= x0 || y1 <= y0; }
};

#ifndef EYES_MAX_CONTOURS
#define EYES_MAX_CONTOURS 32
#endif
#ifndef EYES_MAX_ITEMS
#define EYES_MAX_ITEMS 32
#endif

class Canvas {
 public:
  static constexpr int kMaxW = 320;
  static constexpr int kMaxContours = EYES_MAX_CONTOURS;
  static constexpr int kMaxItems = EYES_MAX_ITEMS;
  static constexpr int kMaxActive = 12;  // edges crossing one sub-row, per shape

  void begin(int w, int h) {
    w_ = w < kMaxW ? w : kMaxW;
    h_ = h;
    nitems_ = ncont_ = ndraw_ = 0;
    nedges_ = 0;
  }
  int width() const { return w_; }
  int height() const { return h_; }
  int count() const { return nitems_; }

  // A shape in screen pixels (one contour), with a vertical colour gradient and an optional clip.
  int addScreen(const Contour& c, RGB top, RGB bottom, float alpha, const Clip* clip = nullptr) {
    if (!room(1) || alpha <= 0.002f) return -1;
    const int idx = nitems_;
    Item& it = newItem(1, top, bottom, alpha);
    P* d = pts_[it.c0];
    for (int i = 0; i < kPts; ++i) d[i] = {q4(c.p[i].x), q4(c.p[i].y)};
    if (clip && clip->on) it.clip = toQ(*clip);
    finish(it);
    draw_[ndraw_++] = static_cast<uint8_t>(idx);
    return idx;
  }

  // Unit shapes ([-1, 1], from ShapeSet's whole-number copies) at `centre`, scaled and rotated.
  int addUnit(const ContourQ* const* src, int n, V2 centre, float sx, float sy, float rot, RGB color, float alpha) {
    if (!room(n) || alpha <= 0.002f) return -1;
    const int idx = nitems_;
    Item& it = newItem(n, color, color, alpha);
    const float c = fcos(rot), s = fsin(rot);
    // matrix in 1/256 px per unit, points in 1/4096 units: x4 = c4 + (m * p) >> 16
    const int32_t m00 = static_cast<int32_t>(lrintf(sx * c * 256)), m01 = static_cast<int32_t>(lrintf(-sy * s * 256));
    const int32_t m10 = static_cast<int32_t>(lrintf(sx * s * 256)), m11 = static_cast<int32_t>(lrintf(sy * c * 256));
    const int32_t cx = q4(centre.x), cy = q4(centre.y);
    for (int k = 0; k < n; ++k) {
      P* d = pts_[it.c0 + k];
      const ContourQ& q = *src[k];
      for (int i = 0; i < kPts; ++i) {
        const int32_t x = q.x[i], y = q.y[i];
        d[i] = {static_cast<int16_t>(cx + ((m00 * x + m01 * y) >> 16)), static_cast<int16_t>(cy + ((m10 * x + m11 * y) >> 16))};
      }
    }
    finish(it);
    draw_[ndraw_++] = static_cast<uint8_t>(idx);
    return idx;
  }
  int addUnit(const ContourQ& src, V2 centre, float sx, float sy, float rot, RGB color, float alpha) {
    const ContourQ* one[1] = {&src};
    return addUnit(one, 1, centre, sx, sy, rot, color, alpha);
  }

  // Item `under`'s outline grown outwards by `grow` px, drawn just below it (a glow).
  int addGlow(int under, float grow, float alpha) {
    if (under < 0 || under >= nitems_) return -1;
    const Item& u = items_[under];
    if (!room(u.nc) || alpha <= 0.002f) return -1;
    const int idx = nitems_;
    Item& g = newItem(u.nc, RGB(), RGB(), alpha);
    for (int c = 0; c < 3; ++c) g.col[0][c] = g.col[1][c] = static_cast<uint8_t>((u.col[0][c] + u.col[1][c]) / 2);
    const int32_t grow4 = q4(grow);
    for (int k = 0; k < u.nc; ++k) {
      const P* s = pts_[u.c0 + k];
      P* d = pts_[g.c0 + k];
      for (int i = 0; i < kPts; ++i) {
        const P a = s[(i + kPts - 1) % kPts], b = s[(i + 1) % kPts];
        const int32_t dx = b.x - a.x, dy = b.y - a.y;
        const int32_t len = static_cast<int32_t>(isqrt(static_cast<uint32_t>(dx * dx + dy * dy)));
        if (len == 0) {
          d[i] = s[i];
          continue;
        }
        // outwards = (dy, -dx) for a clockwise outline on a y-down screen
        d[i] = {static_cast<int16_t>(s[i].x + dy * grow4 / len), static_cast<int16_t>(s[i].y - dx * grow4 / len)};
      }
    }
    g.clip = u.clip;
    if (g.clip.lid) g.clip.lidY4 -= grow4;
    if (g.clip.low) g.clip.lowY4 += grow4;
    if (g.clip.smile) g.clip.sr4 = g.clip.sr4 > grow4 ? g.clip.sr4 - grow4 : 0;
    finish(g);
    // draw it right under `under`
    int at = 0;
    while (at < ndraw_ && draw_[at] != under) ++at;
    for (int i = ndraw_; i > at; --i) draw_[i] = draw_[i - 1];
    draw_[at] = static_cast<uint8_t>(idx);
    ++ndraw_;
    return idx;
  }

  // Item i's pixel box (already including its soft edge).
  Box box(int i) const { return i >= 0 && i < nitems_ ? items_[i].box : Box(); }

  // A fingerprint of the whole frame: equal fingerprints = nothing to redraw.
  uint32_t signature() const {
    uint32_t h = 2166136261u;
    auto mixIn = [&h](uint32_t v) {
      h ^= v;
      h *= 16777619u;
    };
    mixIn(static_cast<uint32_t>(nitems_) | static_cast<uint32_t>(w_) << 8 | static_cast<uint32_t>(h_) << 20);
    for (int k = 0; k < ndraw_; ++k) {
      const Item& it = items_[draw_[k]];
      mixIn(draw_[k] | it.nc << 8 | it.alpha << 16);
      mixIn(it.col[0][0] | it.col[0][1] << 8 | it.col[0][2] << 16 | it.col[1][0] << 24);
      mixIn(it.col[1][1] | it.col[1][2] << 8);
      const ClipQ& c = it.clip;
      mixIn(static_cast<uint32_t>(c.on | c.lid << 1 | c.flat << 2 | c.mPos << 3 | c.low << 4 | c.smile << 5));
      mixIn(static_cast<uint32_t>(c.lidY4) ^ static_cast<uint32_t>(c.invM16) ^ static_cast<uint32_t>(c.lowY4) << 3);
      mixIn(static_cast<uint32_t>(c.sx8) ^ static_cast<uint32_t>(c.sy4) << 7 ^ static_cast<uint32_t>(c.sr4) << 14);
      for (int j = 0; j < it.nc; ++j) {
        const P* p = pts_[it.c0 + j];
        for (int i = 0; i < kPts; ++i) mixIn(static_cast<uint16_t>(p[i].x) | static_cast<uint32_t>(static_cast<uint16_t>(p[i].y)) << 16);
      }
    }
    return h;
  }

  // Pixels [x0, x1) of row y as 8-bit RGB (3 bytes each). Within one box, rows must go down.
  void renderSpan(int y, int x0, int x1, uint8_t* rgb) const {
    if (x0 < 0) x0 = 0;
    if (x1 > w_) x1 = w_;
    if (x1 <= x0) return;
    memset(rgb, 0, static_cast<size_t>(x1 - x0) * 3);
    for (int k = 0; k < ndraw_; ++k) {
      const Item& it = items_[draw_[k]];
      if (y < it.box.y0 || y >= it.box.y1) continue;
      const int ix0 = x0 > it.box.x0 ? x0 : it.box.x0, ix1 = x1 < it.box.x1 ? x1 : it.box.x1;
      if (ix1 <= ix0) continue;
      for (int x = ix0; x <= ix1; ++x) part_[x] = run_[x] = 0;
      lo8_ = ix0 << 8;
      hi8_ = ix1 << 8;
      for (int s = 0; s < 4; ++s) coverSubRow(it, 4 * y + s);
      // the colour for this row (vertical gradient)
      int t = it.gy1 > it.gy0 ? (y - it.gy0) * 256 / (it.gy1 - it.gy0) : 0;
      t = t < 0 ? 0 : (t > 256 ? 256 : t);
      const int cr = it.col[0][0] + (((it.col[1][0] - it.col[0][0]) * t) >> 8);
      const int cg = it.col[0][1] + (((it.col[1][1] - it.col[0][1]) * t) >> 8);
      const int cb = it.col[0][2] + (((it.col[1][2] - it.col[0][2]) * t) >> 8);
      int32_t run = 0;
      for (int x = ix0; x < ix1; ++x) {
        run += run_[x];
        int32_t cov = part_[x] + run;  // 0..1024
        if (cov <= 0) continue;
        if (cov > 1024) cov = 1024;
        const int a = static_cast<int>((cov * it.alpha) >> 10);  // 0..256
        uint8_t* p = rgb + 3 * (x - x0);
        p[0] = static_cast<uint8_t>(p[0] + (((cr - p[0]) * a) >> 8));
        p[1] = static_cast<uint8_t>(p[1] + (((cg - p[1]) * a) >> 8));
        p[2] = static_cast<uint8_t>(p[2] + (((cb - p[2]) * a) >> 8));
      }
    }
  }

  // The same as RGB565 (native byte order), dimmed by scan/256 (the scanline look).
  void renderSpan565(int y, int x0, int x1, uint16_t* out, int scan = 256) const {
    if (x0 < 0) x0 = 0;
    if (x1 > w_) x1 = w_;
    if (x1 <= x0) return;
    renderSpan(y, x0, x1, rgb_);
    const uint8_t* p = rgb_;
    for (int x = x0; x < x1; ++x, p += 3) {
      const int r = (p[0] * scan) >> 8, g = (p[1] * scan) >> 8, b = (p[2] * scan) >> 8;
      out[x - x0] = static_cast<uint16_t>(((r * 31 + 127) / 255) << 11 | ((g * 63 + 127) / 255) << 5 | ((b * 31 + 127) / 255));
    }
  }

 private:
  struct P {
    int16_t x, y;  // 1/16 px
  };
  struct ClipQ {
    bool on = false, lid = false, flat = false, mPos = false, low = false, smile = false;
    int32_t cx8 = 0, lidY4 = 0, lowY4 = 0, sx8 = 0, sy4 = 0, sr4 = 0;
    int64_t invM16 = 0;  // 1/slope, 16 fraction bits
  };
  struct Act {
    int32_t x12, dx12;  // x at the current sub-row (1/4096 px) and per sub-row
    int16_t s1;         // first sub-row it no longer crosses
    int8_t w;
  };
  struct Item {
    uint8_t c0 = 0, nc = 0;
    uint8_t col[2][3] = {};  // gradient: top, bottom
    uint16_t alpha = 256;
    int16_t gy0 = 0, gy1 = 1;
    ClipQ clip;
    Box box;
    uint16_t e0 = 0, ne = 0;  // its edges, sorted by first sub-row: edges_[e0 .. e0 + ne)
    // scan state (rows go down; going back up restarts it)
    mutable int32_t sr = INT32_MIN;
    mutable uint16_t cursor = 0;
    mutable uint8_t nact = 0;
    mutable Act act[kMaxActive];
  };

  static int16_t q4(float v) {
    const float q = v * 16;
    return static_cast<int16_t>(q < -32000 ? -32000 : (q > 32000 ? 32000 : lrintf(q)));
  }
  static uint8_t c8(float v) { return static_cast<uint8_t>(lrintf(clampf(v, 0, 1) * 255)); }

  bool room(int n) const { return nitems_ < kMaxItems && ncont_ + n <= kMaxContours && nedges_ + n * kPts <= kMaxContours * kPts; }

  Item& newItem(int n, RGB top, RGB bottom, float alpha) {
    Item& it = items_[nitems_++];
    it = Item();
    it.c0 = static_cast<uint8_t>(ncont_);
    it.nc = static_cast<uint8_t>(n);
    ncont_ += n;
    it.col[0][0] = c8(top.r);
    it.col[0][1] = c8(top.g);
    it.col[0][2] = c8(top.b);
    it.col[1][0] = c8(bottom.r);
    it.col[1][1] = c8(bottom.g);
    it.col[1][2] = c8(bottom.b);
    it.alpha = static_cast<uint16_t>(lrintf(clampf(alpha, 0, 1) * 256));
    return it;
  }

  ClipQ toQ(const Clip& c) const {
    ClipQ q;
    q.on = c.on;
    q.cx8 = static_cast<int32_t>(lrintf(c.cx * 256));
    if (c.lid) {
      q.lid = true;
      q.lidY4 = q4(c.lidY);
      if (fabsf(c.lidM) < 1e-3f) {
        q.flat = true;
      } else {
        q.mPos = c.lidM > 0;
        q.invM16 = static_cast<int64_t>(llrintf(65536.0f / c.lidM));
      }
    }
    if (c.low) {
      q.low = true;
      q.lowY4 = q4(c.lowY);
    }
    if (c.smile) {
      q.smile = true;
      q.sx8 = static_cast<int32_t>(lrintf(c.sx * 256));
      q.sy4 = q4(c.sy);
      q.sr4 = q4(c.sr);
    }
    return q;
  }

  // Edge e of an item: top point a, bottom point b, winding. False if horizontal.
  bool edge(const Item& it, int e, P& a, P& b, int& w) const {
    const P* c = pts_[it.c0 + e / kPts];
    const int i = e % kPts;
    const P p = c[i], q = c[(i + 1) % kPts];
    if (p.y == q.y) return false;
    if (p.y < q.y) {
      a = p;
      b = q;
      w = 1;
    } else {
      a = q;
      b = p;
      w = -1;
    }
    return true;
  }
  // Sub-row sr samples y = 4 * sr + 2 (in 1/16 px): an edge from ya to yb covers [s0, s1).
  static int firstSub(int y4) { return (y4 + 1) >> 2; }
  int keyOf(const Item& it, int k) const {
    P a, b;
    int w;
    return edge(it, edges_[it.e0 + k], a, b, w) ? firstSub(a.y) : INT16_MAX;
  }

  void finish(Item& it) {
    // box, gradient rows
    int minx = INT32_MAX, miny = INT32_MAX, maxx = INT32_MIN, maxy = INT32_MIN;
    for (int k = 0; k < it.nc; ++k) {
      const P* p = pts_[it.c0 + k];
      for (int i = 0; i < kPts; ++i) {
        minx = p[i].x < minx ? p[i].x : minx;
        maxx = p[i].x > maxx ? p[i].x : maxx;
        miny = p[i].y < miny ? p[i].y : miny;
        maxy = p[i].y > maxy ? p[i].y : maxy;
      }
    }
    it.box.x0 = clampi((minx >> 4) - 1, 0, w_);
    it.box.x1 = clampi((maxx >> 4) + 2, 0, w_);
    it.box.y0 = clampi((miny >> 4) - 1, 0, h_);
    it.box.y1 = clampi((maxy >> 4) + 2, 0, h_);
    it.gy0 = static_cast<int16_t>(miny >> 4);
    it.gy1 = static_cast<int16_t>((maxy >> 4) + 1);
    // edges sorted by their first sub-row (insertion sort: an outline is two nearly sorted runs)
    it.e0 = static_cast<uint16_t>(nedges_);
    it.ne = static_cast<uint16_t>(it.nc * kPts);
    int16_t key[3 * kPts];
    for (int e = 0; e < it.ne; ++e) {
      P a, b;
      int w;
      key[e] = edge(it, e, a, b, w) ? static_cast<int16_t>(firstSub(a.y)) : INT16_MAX;
      int j = e - 1;
      while (j >= 0 && key[j] > key[e]) --j;
      // insert e after j
      const int16_t kv = key[e];
      for (int m = e; m > j + 1; --m) {
        key[m] = key[m - 1];
        edges_[it.e0 + m] = edges_[it.e0 + m - 1];
      }
      key[j + 1] = kv;
      edges_[it.e0 + j + 1] = static_cast<uint8_t>(e);
    }
    nedges_ += it.ne;
  }
  static int clampi(int v, int lo, int hi) { return v < lo ? lo : (v > hi ? hi : v); }

  void activate(const Item& it, int e, int sr) const {
    P a, b;
    int w;
    if (!edge(it, e, a, b, w)) return;
    const int s0 = firstSub(a.y), s1 = firstSub(b.y);
    if (sr < s0 || sr >= s1 || it.nact >= kMaxActive) return;
    const int32_t dy = b.y - a.y, dxq = static_cast<int32_t>(b.x - a.x) << 8;
    Act& ac = it.act[it.nact++];
    ac.x12 = (static_cast<int32_t>(a.x) << 8) + static_cast<int32_t>(static_cast<int64_t>(sr * 4 + 2 - a.y) * dxq / dy);
    ac.dx12 = static_cast<int32_t>(static_cast<int64_t>(dxq) * 4 / dy);
    ac.s1 = static_cast<int16_t>(s1);
    ac.w = static_cast<int8_t>(w);
  }

  void seek(const Item& it, int sr) const {
    if (it.sr == sr) return;
    if (it.sr == INT32_MIN || sr < it.sr) {  // (re)start here
      it.nact = 0;
      it.cursor = 0;
    } else {
      const int k = sr - it.sr;
      int n = 0;
      for (int i = 0; i < it.nact; ++i) {
        Act a = it.act[i];
        if (a.s1 <= sr) continue;
        a.x12 += a.dx12 * k;
        it.act[n++] = a;
      }
      it.nact = static_cast<uint8_t>(n);
    }
    it.sr = sr;
    while (it.cursor < it.ne && keyOf(it, it.cursor) <= sr) {
      activate(it, edges_[it.e0 + it.cursor], sr);
      ++it.cursor;
    }
  }

  void addSpan(int32_t a, int32_t b) const {
    if (a < lo8_) a = lo8_;
    if (b > hi8_) b = hi8_;
    if (a >= b) return;
    const int ia = a >> 8, ib = b >> 8;
    if (ia == ib) {
      part_[ia] += b - a;
      return;
    }
    part_[ia] += 256 - (a & 255);
    run_[ia + 1] += 256;
    run_[ib] -= 256;
    if ((b & 255) != 0) part_[ib] += b & 255;
  }

  void clipSpan(const ClipQ& c, int32_t ys4, int32_t a, int32_t b) const {
    if (c.on) {
      if (c.low && ys4 > c.lowY4) return;
      if (c.lid) {
        if (c.flat) {
          if (ys4 < c.lidY4) return;
        } else {
          const int32_t bx = c.cx8 + static_cast<int32_t>((static_cast<int64_t>(ys4 - c.lidY4) * c.invM16) >> 12);
          if (c.mPos) b = b < bx ? b : bx;
          else a = a > bx ? a : bx;
        }
      }
      if (a >= b) return;
      if (c.smile) {
        const int32_t dy = ys4 - c.sy4;
        if (dy > -c.sr4 && dy < c.sr4) {
          const int32_t d = static_cast<int32_t>(isqrt(static_cast<uint32_t>(c.sr4 * c.sr4 - dy * dy))) << 4;
          addSpan(a, b < c.sx8 - d ? b : c.sx8 - d);
          addSpan(a > c.sx8 + d ? a : c.sx8 + d, b);
          return;
        }
      }
    }
    addSpan(a, b);
  }

  void coverSubRow(const Item& it, int sr) const {
    seek(it, sr);
    int32_t xs[kMaxActive];
    int8_t ws[kMaxActive];
    int n = 0;
    for (int i = 0; i < it.nact; ++i) {
      const int32_t x = it.act[i].x12 >> 4;  // 1/256 px
      const int8_t w = it.act[i].w;
      int j = n - 1;
      while (j >= 0 && xs[j] > x) {
        xs[j + 1] = xs[j];
        ws[j + 1] = ws[j];
        --j;
      }
      xs[j + 1] = x;
      ws[j + 1] = w;
      ++n;
    }
    const int32_t ys4 = sr * 4 + 2;
    int wind = 0;
    int32_t start = 0;
    for (int i = 0; i < n; ++i) {
      const int before = wind;
      wind += ws[i];
      if (before == 0 && wind != 0) start = xs[i];
      else if (before != 0 && wind == 0) clipSpan(it.clip, ys4, start, xs[i]);
    }
  }

  int w_ = 0, h_ = 0;
  P pts_[kMaxContours][kPts];
  int ncont_ = 0;
  Item items_[kMaxItems];
  int nitems_ = 0;
  uint8_t draw_[kMaxItems] = {};  // drawing order
  int ndraw_ = 0;
  uint8_t edges_[kMaxContours * kPts] = {};  // each item's edge numbers, sorted
  int nedges_ = 0;
  mutable int32_t part_[kMaxW + 2] = {}, run_[kMaxW + 2] = {};
  mutable int32_t lo8_ = 0, hi8_ = 0;
  mutable uint8_t rgb_[3 * kMaxW] = {};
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
  Bored,  // music stopped for a while: half-lidded, slow glances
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
    case Mood::Bored: return "bored";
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
      case Mood::Bored: return rgbHex(0x34BCD6);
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

  // The music, for the groove: `beats` = beats since the song started (from its position),
  // `bpm` 0 = tempo unknown (then a gentle sway, no fake beat). Call every frame.
  void setBeat(float beats, float bpm, bool playing) {
    beat_ = beats;
    bpm_ = bpm;
    beatRunning_ = playing;
  }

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
    c.begin(w_, h_);
    const ShapeSet& S = shapes();
    for (int e = 0; e < 2; ++e) drawEye(c, e);
    for (const Particle& p : parts_) {
      if (!p.on) continue;
      const float k = p.age / p.life;
      const float alpha = smooth01(p.age / 0.15f) * (k > 0.7f ? 1 - (k - 0.7f) / 0.3f : 1.0f);
      float size = p.size;
      switch (p.kind) {
        case Fx::Sparkle: size *= fsin(kPi * k); break;
        case Fx::Z: size *= 0.6f + 0.6f * k; break;
        case Fx::Heart: size *= 0.7f + 0.3f * smooth01(k * 3); break;
        default: break;
      }
      const RGB col = p.color;
      switch (p.kind) {
        case Fx::Heart: c.addUnit(S.qHeart, p.p, size, size, p.rot, col, alpha); break;
        case Fx::Sparkle: c.addUnit(S.qSparkle, p.p, size, size, p.rot, col, alpha); break;
        case Fx::Tear: c.addUnit(S.qTear, p.p, size * 0.75f, size * (1 + 0.25f * k), 0, col, alpha * 0.9f); break;
        case Fx::Z: c.addUnit(S.qZ, p.p, size, size, p.rot, col, alpha); break;
        case Fx::Note: {
          const ContourQ* note[3] = {&S.qNoteHead, &S.qNoteStem, &S.qNoteFlag};
          c.addUnit(note, 3, p.p, size, size, p.rot, col, alpha);
          break;
        }
        case Fx::Star: c.addUnit(S.qStar, p.p, size, size, p.rot, col, alpha); break;
      }
    }
    // extras that belong to a mood rather than flying about
    if (mood_ == Mood::Dizzy) {
      for (int i = 0; i < 3; ++i) {
        const float a = moodT_ * 2 * kPi * 0.55f + i * 2 * kPi / 3;
        const float depth = 0.5f + 0.5f * fsin(a);
        const V2 p = {cx_ + fcos(a) * gap_ * 1.25f, cy_ - eyeH_ * 0.78f + fsin(a) * eyeH_ * 0.09f};
        const float sz = eyeW_ * (0.07f + 0.05f * depth);
        c.addUnit(S.qStar, p, sz, sz, a * 0.5f, rgbHex(0xFFD64D), 0.55f + 0.45f * depth);
      }
    }
    if (mood_ == Mood::Surprised || mood_ == Mood::Confused) {
      const float pop = easeOutBack(clampf((moodT_ - 0.12f) / 0.35f, 0, 1));
      if (pop > 0.01f) {
        const float sz = eyeW_ * 0.2f * pop;
        const V2 p = {cx_ + gap_ + eyeW_ * 0.62f, cy_ - eyeH_ * 0.72f};
        const float wob = mood_ == Mood::Confused ? 0.18f * fsin(moodT_ * 2 * kPi * 0.9f) : 0.06f * fsin(moodT_ * 25) * expf(-moodT_ * 3);
        const RGB col = rgbHex(0xFFFFFF);
        if (mood_ == Mood::Surprised) {
          const ContourQ* bang[2] = {&S.qBangBar, &S.qBangDot};
          c.addUnit(bang, 2, p, sz * 0.7f, sz, wob, col, 0.95f);
        } else {
          const ContourQ* ask[2] = {&S.qAskHook, &S.qAskDot};
          c.addUnit(ask, 2, p, sz * 0.8f, sz, wob, col, 0.95f);
        }
      }
    }
  }

  // Row dimming for the scanline look (multiply row y's colour by this / 256).
  static int scanline(int y) { return (y % 3 == 2) ? 184 : 256; }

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
      case Mood::Bored: p.w = 1.02f; p.h = 0.9f; p.lidTop = 0.42f; p.lidAngle = left ? 0.05f : -0.03f; p.dy = eyeH_ * 0.04f; break;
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
          p->p = {cx_ + fcos(a) * gap_ * rnd(1.25f, 1.9f), cy_ + fsin(a) * eyeH_ * rnd(0.55f, 0.95f)};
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
    // the beat runs on between setBeat() calls; the groove fades in and out
    if (beatRunning_ && bpm_ > 0) beat_ += bpm_ / 60.0f * dt;
    grooveAmp_.step(mood_ == Mood::Groove ? 1.0f : 0.0f, dt, 3.0f, 1.0f);
    swayT_ += dt;

    // ---- glances (where to look) ----
    const bool glancing = !manualGaze_ && (mood_ == Mood::Neutral || mood_ == Mood::Happy || mood_ == Mood::Groove ||
                                           mood_ == Mood::Love || mood_ == Mood::Sparkle || mood_ == Mood::Confused ||
                                           mood_ == Mood::Bored);
    if (glancing) {
      nextGlance_ -= dt;
      if (nextGlance_ <= 0) {
        const bool center = rnd() < 0.35f;
        gazeX_ = center ? 0 : rnd(-1, 1);
        gazeY_ = center ? 0 : rnd(-0.7f, 0.7f);
        if (mood_ != Mood::Neutral && mood_ != Mood::Bored) {
          gazeX_ *= 0.4f;
          gazeY_ *= 0.4f;
        }
        if (mood_ == Mood::Bored) gazeY_ = gazeY_ * 0.4f + 0.25f;  // looking around, a little down
        nextGlance_ = mood_ == Mood::Bored ? rnd(2.5f, 5.5f) : rnd(1.1f, 3.2f);
      }
    } else if (!manualGaze_) {
      gazeX_ = gazeY_ = 0;
      if (mood_ == Mood::Suspicious) gazeX_ = fsin(moodT_ * 2 * kPi * 0.28f);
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
        case Mood::Happy: bounce = -eyeH_ * 0.035f * fabsf(fsin(t_ * kPi * 1.1f)); break;
        case Mood::Groove: break;  // the bob is added directly in eyeGeometry, on the beat
        case Mood::Love: {  // a heartbeat: lub-dub
          const float ph = fmodf(t_, 1.0f);
          const float u1 = (ph - 0.1f) / 0.05f, u2 = (ph - 0.3f) / 0.05f;
          pulse = 0.08f * (expf(-u1 * u1) + 0.7f * expf(-u2 * u2));
          break;
        }
        case Mood::Sparkle: wobble = (e == 0 ? 1 : -1) * 0.14f * fsin(t_ * 2 * kPi * 0.45f); pulse = 0.05f * fsin(t_ * 2 * kPi * 1.3f); break;
        case Mood::Angry: p.dx += 0.9f * fsin(t_ * 2 * kPi * 13); break;
        case Mood::Dizzy: wobble = (e == 0 ? 1 : -1) * 0.4f * fsin(t_ * 2 * kPi * 0.8f); p.dx += 6 * fcos(t_ * 2 * kPi * 0.8f); break;
        case Mood::Laugh: {
          const float giggle = fsin(t_ * 2 * kPi * 7) * (0.6f + 0.4f * fsin(t_ * 2 * kPi * 0.7f));
          bounce = eyeH_ * 0.03f * giggle;
          squash = 0.05f * giggle;
          break;
        }
        case Mood::Sleepy: p.lidTop += 0.16f * (0.5f + 0.5f * fsin(t_ * 2 * kPi * 0.22f)); break;
        default: break;
      }
      const float gx = gazeX_ * eyeW_ * 0.36f, gy = gazeY_ * eyeH_ * 0.17f;
      const float persp = (e == 0 ? -1 : 1) * gazeX_;  // the eye on the side it looks to is nearer
      const float near = 1 + (persp > 0 ? 0.10f : 0.06f) * persp;

      const float fast = 9.0f;  // Hz: gaze
      eye.dx.step(p.dx + gx, dt, fast, 0.55f);
      eye.dy.step(p.dy + gy + bounce, dt, mood_ == Mood::Laugh ? 14.0f : fast, 0.6f);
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
      p.p.x += (p.v.x + p.sway * fcos(p.age * 3.1f + p.phase)) * dt;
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
    // the groove: a bounce per beat, landing (squashed) right on it, swaying left and right
    float gdx = 0, gdy = 0, grot = 0;
    const float amp = clampf(grooveAmp_.x, 0, 1.2f);
    if (amp > 0.001f) {
      if (bpm_ > 0) {
        const float per = bpm_ > 135 ? 2.0f : 1.0f;  // fast songs: every other beat
        const float b = beat_ / per;
        const float ph = b - floorf(b);
        const float up = fsin(kPi * ph);
        float land = ph < 0.16f ? 1 - ph / 0.16f : 0;
        if (ph > 0.9f) land += (ph - 0.9f) / 0.1f * 0.5f;  // a little dip just before
        gdy = -eyeH_ * 0.075f * up * amp;
        h *= 1 - 0.1f * land * amp;
        w *= 1 + 0.05f * land * amp;
        gdx = eyeW_ * 0.055f * fsin(kPi * b) * amp;
        grot = 0.045f * fsin(kPi * b) * amp;
      } else {  // tempo unknown: sway, no fake beat
        gdx = eyeW_ * 0.05f * fsin(swayT_ * 2 * kPi * 0.25f) * amp;
        gdy = eyeH_ * 0.015f * fsin(swayT_ * 2 * kPi * 0.5f) * amp;
        grot = 0.03f * fsin(swayT_ * 2 * kPi * 0.25f) * amp;
      }
    }
    const V2 c = {eyeX(e) + eye.dx.x + gdx, cy_ + eye.dy.x + gdy + eye.h.x * 0.45f * eye.blink * 0.2f};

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
    const float cr = fcos(eye.rot.x + grot), sr = fsin(eye.rot.x + grot);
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

  void drawEye(Canvas& cv, int e) const {
    Contour out;
    Clip clip;
    float top = 0, bottom = 0;
    eyeGeometry(e, 0, out, clip, top, bottom);
    const int body = cv.addScreen(out, scale(color_, 1.12f), scale(color_, 0.8f), 1.0f, &clip);
    const float g = eyeW_ * 0.07f;
    cv.addGlow(body, g, 0.13f);
    cv.addGlow(body, 2 * g, 0.07f);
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
  Particle parts_[20];
  float beat_ = 0, bpm_ = 0, swayT_ = 0;
  bool beatRunning_ = false;
  Spring grooveAmp_;
  uint32_t rng_ = 1;
};


// ---------------------------------------------------------------------------------------------
// MusicDirector: the mood from the music (PROTOCOL.md §12, the display's "Eyes" mode).
//   playing        -> groove: a bounce on every beat (the song's tempo, locked to its position)
//   a new song     -> surprised for a moment, then happy, then back to the groove
//   playing again  -> a happy hop, then the groove
//   stopped        -> calm (looks around, blinks), bored after boredAfterS, sleepy after sleepyAfterS
// ---------------------------------------------------------------------------------------------
struct MusicState {
  bool hasTrack = false;    // a song is known (connected, a player session)
  uint32_t trackId = 0;
  bool playing = false;
  uint32_t positionMs = 0;  // live position
  uint16_t bpmX100 = 0;     // the song's tempo x100, 0 = unknown
};

class MusicDirector {
 public:
  float boredAfterS = 60;
  float sleepyAfterS = 180;

  void reset(float nowS) {
    stoppedAt_ = nowS;
    hadTrack_ = playing_ = false;
    lastTrack_ = 0;
    nreact_ = 0;
  }

  // Call every frame (nowS: seconds from any steady clock).
  void update(Face& face, const MusicState& m, float nowS) {
    if (m.hasTrack && hadTrack_ && m.trackId != lastTrack_) {
      react(Mood::Surprised, 0.75f, nowS, true);
      react(Mood::Happy, 1.4f, nowS, false);
    } else if (m.hasTrack && !hadTrack_) {
      react(Mood::Happy, 1.0f, nowS, true);
    } else if (m.playing && !playing_) {
      if (nreact_ == 0) react(Mood::Happy, 0.6f, nowS, true);
    }
    if (!m.playing && playing_) stoppedAt_ = nowS;
    if (!m.hasTrack && hadTrack_ && !m.playing) stoppedAt_ = stoppedAt_ < nowS ? stoppedAt_ : nowS;
    hadTrack_ = m.hasTrack;
    lastTrack_ = m.trackId;
    playing_ = m.playing;

    // finished reactions drop off the front
    while (nreact_ > 0 && nowS >= react_[0].until) {
      for (int i = 1; i < nreact_; ++i) react_[i - 1] = react_[i];
      --nreact_;
      if (nreact_ > 0) react_[0].until = nowS + react_[0].seconds;  // the next one starts now
    }
    Mood mood;
    if (nreact_ > 0) {
      mood = react_[0].mood;
    } else if (m.playing) {
      mood = Mood::Groove;
    } else {
      const float idle = nowS - stoppedAt_;
      mood = idle < boredAfterS ? Mood::Neutral : (idle < sleepyAfterS ? Mood::Bored : Mood::Sleepy);
    }
    face.setMood(mood);
    const float bpm = m.bpmX100 / 100.0f;
    face.setBeat(bpm > 0 ? m.positionMs / 1000.0f * bpm / 60.0f : 0, bpm, m.playing);
  }

 private:
  struct Reaction {
    Mood mood;
    float seconds, until;
  };
  // `first`: a new event replaces whatever was still playing out. Queued ones start when the
  // one before them ends.
  void react(Mood mood, float seconds, float nowS, bool first) {
    if (first) nreact_ = 0;
    if (nreact_ >= 3) return;
    react_[nreact_] = {mood, seconds, nowS + seconds};
    ++nreact_;
  }

  Reaction react_[3] = {};
  int nreact_ = 0;
  float stoppedAt_ = 0;
  bool hadTrack_ = false, playing_ = false;
  uint32_t lastTrack_ = 0;
};

}  // namespace eyes
