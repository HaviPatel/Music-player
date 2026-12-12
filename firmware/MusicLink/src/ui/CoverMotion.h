// Living covers (PROTOCOL.md §18): the display keeps its own copy of the parts of the cover that
// move and moves those pixels by simple rules: wheels spin, fire flickers, water ripples, lights
// twinkle. Nothing new is drawn; every pixel on screen is one of the cover's own, taken from
// somewhere else in its part (or the same pixel, brighter or darker).
//
// Portable and header-only (host previews use it as is). Integer maths only per pixel: the
// ESP32-C3 has no FPU. All memory is lent by the caller (the UI's paused-cover copy, ~62 KB on a
// 240x320 panel); nothing is allocated here.
#pragma once
#include <stdint.h>
#include <string.h>

#include "../MusicLinkProtocol.h"

namespace nptui {

class CoverMotion {
 public:
  // Lays out the parts of `frame` (a raw COVER_MOTION frame, already checked by
  // parseCoverMotion) for a cover drawn `S` x `S` pixels, in `mem`. Patches that don't fit are left
  // still. `frame` may sit inside `mem` (at its end): it is read before anything overwrites it.
  // Returns the number of patches that will move (0: nothing to do).
  int load(const musiclink::CoverMotionFrame& f, int S, uint8_t* mem, size_t memBytes,
           const uint8_t* frameStart = nullptr, size_t frameLen = 0) {
    (void)frameLen;
    clear();
    if (f.regions == 0 || f.size == 0 || S < 8 || S > kMaxS || mem == nullptr) return 0;
    S_ = S;
    // Where the descriptors go and where the raw frame (if inside mem) must not be overwritten.
    uint8_t* const memEnd = mem + memBytes;
    uint8_t* limit = memEnd;
    if (frameStart != nullptr && frameStart >= mem && frameStart < memEnd) limit = const_cast<uint8_t*>(frameStart);
    regions_ = reinterpret_cast<Region*>(align4(mem));
    patches_ = reinterpret_cast<Patch*>(regions_ + musiclink::kMaxMotionRegions);
    uint8_t* data = align4(reinterpret_cast<uint8_t*>(patches_ + musiclink::kMaxMotionPatches));
    if (data > limit) return 0;
    data_ = data;
    musiclink::CoverMotionReader rd(f);
    for (uint8_t i = 0; i < f.regions; ++i) {
      musiclink::MotionRegionView rv;
      if (!rd.nextRegion(rv)) break;
      Region& R = regions_[nRegions_];
      R.rule = static_cast<uint8_t>(rv.rule);
      R.speed = rv.speed;
      R.amount = rv.amount;
      R.margin = marginFor(rv.rule, rv.amount, S, f.size);
      R.first = static_cast<uint16_t>(nPatches_);
      R.count = 0;
      for (uint8_t k = 0; k < rv.patchCount; ++k) {
        musiclink::MotionPatchView pv;
        if (!rd.nextPatch(pv)) break;
        if (rv.rule == musiclink::MotionRule::None || static_cast<uint8_t>(rv.rule) > musiclink::kMaxMotionRule ||
            nPatches_ >= static_cast<int>(musiclink::kMaxMotionPatches))
          continue;  // (a rule from a later version: that part stays still)
        Patch& P = patches_[nPatches_];
        P.region = static_cast<uint8_t>(nRegions_);
        P.hash = static_cast<uint8_t>((nPatches_ * 151u + 89u) ^ (pv.x * 7u + pv.y * 13u));
        // the patch on screen (cover pixels scaled to S, rounded outwards)
        P.x = static_cast<int16_t>(pv.x * S / f.size);
        P.y = static_cast<int16_t>(pv.y * S / f.size);
        int x1 = ((pv.x + pv.w) * S + f.size - 1) / f.size, y1 = ((pv.y + pv.h) * S + f.size - 1) / f.size;
        if (x1 > S) x1 = S;
        if (y1 > S) y1 = S;
        P.w = static_cast<int16_t>(x1 - P.x);
        P.h = static_cast<int16_t>(y1 - P.y);
        if (P.w <= 0 || P.h <= 0) continue;
        // the pixels kept: the patch plus the room the rule reaches outside it
        const int m = R.margin;
        int sx0 = P.x - m, sy0 = P.y - m, sx1 = P.x + P.w + m, sy1 = P.y + P.h + m;
        if (sx0 < 0) sx0 = 0;
        if (sy0 < 0) sy0 = 0;
        if (sx1 > S) sx1 = S;
        if (sy1 > S) sy1 = S;
        P.sx = static_cast<int16_t>(sx0);
        P.sy = static_cast<int16_t>(sy0);
        P.sw = static_cast<int16_t>(sx1 - sx0);
        P.sh = static_cast<int16_t>(sy1 - sy0);
        const size_t bitBytes = (static_cast<size_t>(P.w) * P.h + 7) / 8;
        const size_t pixBytes = static_cast<size_t>(P.sw) * P.sh * 2;
        uint8_t* bits = data;
        uint8_t* pix = align4(bits + bitBytes);
        if (pix + pixBytes > limit) continue;  // doesn't fit: this patch stays still
        P.bits = bits;
        P.pix = reinterpret_cast<uint16_t*>(pix);
        int moving = buildMask(P, pv, f.size);
        if (moving == 0) continue;
        movingPx_ += moving;
        boxPx_ += static_cast<uint32_t>(P.w) * P.h;
        data = pix + pixBytes;
        ++nPatches_;
        ++R.count;
      }
      if (R.count > 0) ++nRegions_;
    }
    used_ = static_cast<size_t>(data - mem);
    if (nPatches_ == 0) clear();
    return nPatches_;
  }

  void clear() {
    nRegions_ = 0;
    nPatches_ = 0;
    capturedRows_ = 0;
    movingPx_ = 0;
    boxPx_ = 0;
    used_ = 0;
    S_ = 0;
  }
  int patches() const { return nPatches_; }
  int regions() const { return nRegions_; }
  uint32_t movingPixels() const { return movingPx_; }
  uint32_t boxPixels() const { return boxPx_; }  // what a frame redraws
  size_t bytesUsed() const { return used_; }
  int size() const { return S_; }

  // Row r (0..S-1) of the cover as it is on screen (tone-mapped RGB565, S pixels): keeps what the
  // patches need. Call for every row, top to bottom, once after load().
  void captureRow(int r, const uint16_t* row) {
    for (int i = 0; i < nPatches_; ++i) {
      Patch& P = patches_[i];
      if (r < P.sy || r >= P.sy + P.sh) continue;
      memcpy(P.pix + static_cast<size_t>(r - P.sy) * P.sw, row + P.sx, static_cast<size_t>(P.sw) * 2);
    }
    if (r + 1 > capturedRows_) capturedRows_ = r + 1;
  }
  bool captured() const { return S_ > 0 && capturedRows_ >= S_; }

  // One frame at time `tMs`: every patch row goes to emit(x, y, w, row) in cover pixels (row
  // valid during the call). `row` is a scratch buffer of at least S pixels.
  template <class Emit>
  void render(uint32_t tMs, uint16_t* row, Emit emit) const {
    for (int ri = 0; ri < nRegions_; ++ri) {
      const Region& R = regions_[ri];
      Params q = paramsFor(R, tMs);
      for (int pi = R.first; pi < R.first + R.count; ++pi) renderPatch(R, patches_[pi], q, tMs, row, emit);
    }
  }
  // Puts the cover back as it was (each patch's own pixels).
  template <class Emit>
  void restore(uint16_t* row, Emit emit) const {
    for (int i = 0; i < nPatches_; ++i) {
      const Patch& P = patches_[i];
      for (int y = P.y; y < P.y + P.h; ++y) {
        const uint16_t* src = P.pix + static_cast<size_t>(y - P.sy) * P.sw + (P.x - P.sx);
        memcpy(row, src, static_cast<size_t>(P.w) * 2);
        emit(P.x, y, P.w, row);
      }
    }
  }

  // sin of `u` in 256ths of a turn, x16384.
  static int32_t sinU(int32_t u) {
    static const int16_t q[65] = {
        0,     402,   804,   1205,  1606,  2006,  2404,  2801,  3196,  3590,  3981,  4370,  4756,
        5139,  5520,  5897,  6270,  6639,  7005,  7366,  7723,  8076,  8423,  8765,  9102,  9434,
        9760,  10080, 10394, 10702, 11003, 11297, 11585, 11866, 12140, 12406, 12665, 12916, 13160,
        13395, 13623, 13842, 14053, 14256, 14449, 14635, 14811, 14978, 15137, 15286, 15426, 15557,
        15679, 15791, 15893, 15986, 16069, 16143, 16207, 16261, 16305, 16340, 16364, 16379, 16384};
    u &= 255;
    if (u < 64) return q[u];
    if (u < 128) return q[128 - u];
    if (u < 192) return -q[u - 128];
    return -q[256 - u];
  }

 private:
  static constexpr int kMaxS = 255;
  struct Region {
    uint8_t rule, amount, margin;
    int8_t speed;
    uint16_t first, count;
  };
  struct Patch {
    int16_t x, y, w, h;      // the part on screen (cover pixels)
    int16_t sx, sy, sw, sh;  // the pixels kept
    uint8_t* bits;           // w x h, row-major, 1 = moves
    uint16_t* pix;           // sw x sh RGB565
    uint8_t region, hash;
  };
  // What a region's rule works out once per frame.
  struct Params {
    int32_t a = 0, b = 0, c = 0;  // rule-specific
    int32_t f = 256;              // brightness x256
  };

  static uint8_t* align4(uint8_t* p) {
    return reinterpret_cast<uint8_t*>((reinterpret_cast<uintptr_t>(p) + 3u) & ~static_cast<uintptr_t>(3u));
  }

  static uint8_t marginFor(musiclink::MotionRule r, uint8_t amount, int S, int size) {
    using musiclink::MotionRule;
    int m = 0;
    switch (r) {
      case MotionRule::Flicker:
      case MotionRule::Ripple:
      case MotionRule::Drift:
      case MotionRule::Sway:
        m = (amount * S / size + 9) / 10 + 2;
        break;
      default:
        break;
    }
    return static_cast<uint8_t>(m > 40 ? 40 : m);
  }

  // The patch's mask on screen from the phone's runs (nearest cover pixel). Returns how many move.
  int buildMask(Patch& P, const musiclink::MotionPatchView& pv, int size) const {
    memset(P.bits, 0, (static_cast<size_t>(P.w) * P.h + 7) / 8);
    uint8_t coverRow[32];  // one cover row of the patch (w <= 255 bits)
    int rowAt = -1;
    uint16_t run = 0;      // next run to read
    uint32_t left = 0;     // pixels left in the current run
    bool in = false;       // the current run moves
    bool started = false;
    int moving = 0;
    for (int y = 0; y < P.h; ++y) {
      int cy = (P.y + y) * size / S_ - pv.y;
      if (cy < 0) cy = 0;
      if (cy >= pv.h) cy = pv.h - 1;
      while (rowAt < cy) {  // decode cover rows up to cy
        memset(coverRow, 0, sizeof coverRow);
        for (int x = 0; x < pv.w; ++x) {
          if (pv.runCount == 0) {
            coverRow[x >> 3] |= static_cast<uint8_t>(1u << (x & 7));
            continue;
          }
          while (left == 0) {
            if (run >= pv.runCount) {
              in = false;
              left = 0xFFFFFFFFu;
              break;
            }
            in = started ? !in : false;
            started = true;
            left = pv.runs[run++];
          }
          if (in) coverRow[x >> 3] |= static_cast<uint8_t>(1u << (x & 7));
          --left;
        }
        ++rowAt;
      }
      for (int x = 0; x < P.w; ++x) {
        int cx = (P.x + x) * size / S_ - pv.x;
        if (cx < 0) cx = 0;
        if (cx >= pv.w) cx = pv.w - 1;
        if (coverRow[cx >> 3] & (1u << (cx & 7))) {
          const int i = y * P.w + x;
          P.bits[i >> 3] |= static_cast<uint8_t>(1u << (i & 7));
          ++moving;
        }
      }
    }
    return moving;
  }

  static bool inMask(const Patch& P, int x, int y) {
    if (x < P.x || y < P.y || x >= P.x + P.w || y >= P.y + P.h) return false;
    const int i = (y - P.y) * P.w + (x - P.x);
    return (P.bits[i >> 3] >> (i & 7)) & 1;
  }
  static uint16_t kept(const Patch& P, int x, int y) {
    if (x < P.sx) x = P.sx;
    if (y < P.sy) y = P.sy;
    if (x >= P.sx + P.sw) x = P.sx + P.sw - 1;
    if (y >= P.sy + P.sh) y = P.sy + P.sh - 1;
    return P.pix[static_cast<size_t>(y - P.sy) * P.sw + (x - P.sx)];
  }
  static uint16_t bright(uint16_t p, int32_t f) {
    if (f == 256) return p;
    int32_t r = ((p >> 11) & 31) * f >> 8, g = ((p >> 5) & 63) * f >> 8, b = (p & 31) * f >> 8;
    if (r > 31) r = 31;
    if (g > 63) g = 63;
    if (b > 31) b = 31;
    return static_cast<uint16_t>((r << 11) | (g << 5) | b);
  }
  // 256ths of a turn after tMs at `tenths` turns per second x10.
  static int32_t turns(uint32_t tMs, int32_t tenths) {
    return static_cast<int32_t>((static_cast<int64_t>(tMs) * tenths * 256 / 10000) & 0xFFFFFF);
  }
  static int32_t speedOr(const Region& R, int32_t dflt) { return R.speed != 0 ? R.speed : dflt; }

  Params paramsFor(const Region& R, uint32_t t) const {
    using musiclink::MotionRule;
    Params q;
    switch (static_cast<MotionRule>(R.rule)) {
      case MotionRule::Spin: {
        const int32_t a = turns(t, R.speed != 0 ? R.speed : 10);
        q.a = sinU(64 - a);  // cos(-a)
        q.b = sinU(-a);      // sin(-a)
        break;
      }
      case MotionRule::Scroll:
        q.a = static_cast<int32_t>(static_cast<int64_t>(t) * (R.speed != 0 ? R.speed : 20) / 1000);
        break;
      case MotionRule::Blink:
        q.f = (turns(t, speedOr(R, 10)) & 255) < 64 ? 320 : 115;
        break;
      case MotionRule::Pulse:
        q.f = 256 + sinU(turns(t, speedOr(R, 10))) * 40 / 16384;
        break;
      case MotionRule::Drift:
        q.a = sinU(turns(t, speedOr(R, 2))) * R.amount / (10 * 16384);
        break;
      case MotionRule::Ripple:
      case MotionRule::Sway:
        q.a = turns(t, speedOr(R, 5));
        break;
      case MotionRule::Flicker:
        // time phases for the flame waves, at speed x10 = 10 for the usual flicker
        q.a = turns(t, 18 * speedOr(R, 10) / 10);
        q.b = turns(t, 12 * speedOr(R, 10) / 10);
        q.c = turns(t, 14 * speedOr(R, 10) / 10);
        q.f = turns(t, 21 * speedOr(R, 10) / 10);  // (brightness wave phase)
        break;
      default:
        break;
    }
    return q;
  }

  template <class Emit>
  void renderPatch(const Region& R, const Patch& P, const Params& q, uint32_t t, uint16_t* row, Emit emit) const {
    using musiclink::MotionRule;
    const MotionRule rule = static_cast<MotionRule>(R.rule);
    int32_t f = q.f;
    if (rule == MotionRule::Twinkle) {
      // each patch on its own clock: 0.6x to 1.6x the speed, its own start
      const int32_t u = turns(t, speedOr(R, 10) * (154 + P.hash) / 256) + P.hash * 40;
      const int32_t w = sinU(u);
      const int32_t inner = 192 + w / 256;            // 0.75 + 0.25 sin: 0.5 .. 1.0, x256
      const int32_t g = w > -9830 ? inner : inner / 4;  // a short dark dip each turn
      f = 128 + g / 2;
    }
    const int cx2 = 2 * P.x + P.w, cy2 = 2 * P.y + P.h;  // spin centre, doubled
    const int amt = R.amount;                             // px x10
    for (int y = P.y; y < P.y + P.h; ++y) {
      int rowDx = 0;
      if (rule == MotionRule::Ripple) {
        const int32_t k = 102 + 154 * (y - P.y) / (P.h > 1 ? P.h - 1 : 1);  // 0.4 .. 1.0 x256
        rowDx = static_cast<int>(static_cast<int64_t>(sinU(y * 22 - q.a)) * amt * k / (16384LL * 10 * 256));
      } else if (rule == MotionRule::Sway) {
        const int32_t k = 256 * (P.y + P.h - 1 - y) / (P.h > 1 ? P.h - 1 : 1);
        rowDx = static_cast<int>(static_cast<int64_t>(sinU(q.a)) * amt * k / (16384LL * 10 * 256));
      } else if (rule == MotionRule::Drift) {
        rowDx = q.a;
      }
      const uint8_t* bits = P.bits;
      for (int x = P.x; x < P.x + P.w; ++x) {
        const int i = (y - P.y) * P.w + (x - P.x);
        uint16_t px = kept(P, x, y);
        if (!((bits[i >> 3] >> (i & 7)) & 1)) {
          row[x - P.x] = px;
          continue;
        }
        int sx = x, sy = y;
        int32_t pf = f;
        switch (rule) {
          case MotionRule::Spin: {
            const int dx2 = 2 * x + 1 - cx2, dy2 = 2 * y + 1 - cy2;
            sx = (cx2 + ((dx2 * q.a - dy2 * q.b) >> 14)) >> 1;
            sy = (cy2 + ((dx2 * q.b + dy2 * q.a) >> 14)) >> 1;
            break;
          }
          case MotionRule::Scroll: {
            int o = (x - P.x - q.a) % P.w;
            if (o < 0) o += P.w;
            sx = P.x + o;
            break;
          }
          case MotionRule::Flicker: {
            const int32_t n = (sinU(x * 14 + q.a) + sinU(x * 5 - q.b + y * 8)) / 2;  // -16384..16384
            sy = y + static_cast<int>((n + 16384) * amt / (32768 * 10));
            sx = x + static_cast<int>(sinU(y * 16 + q.c) * 12 / (16384 * 10));
            pf = 236 + (sinU(q.f + x * 2) + 16384) * 41 / 32768;
            if (!inMask(P, sx, sy)) {  // never pull in what's outside the flames
              sx = x;
              sy = y;
            }
            break;
          }
          case MotionRule::Ripple: {
            sx = x + rowDx;
            const int l = ((px >> 11) & 31) * 2 + ((px >> 5) & 63) + (px & 31) * 2;  // 0..250
            if (l > 160) pf = 205 + (sinU(x * 28 + y * 53 + q.a * 2) + 16384) * 90 / 32768;
            break;
          }
          case MotionRule::Drift:
          case MotionRule::Sway:
            sx = x - rowDx;
            if (!inMask(P, sx, sy)) sx = x;  // never slide in what's outside the shape (lettering)
            break;
          default:
            break;
        }
        if (sx != x || sy != y) px = kept(P, sx, sy);
        row[x - P.x] = bright(px, pf);
      }
      emit(P.x, y, P.w, row);
    }
  }

  Region* regions_ = nullptr;
  Patch* patches_ = nullptr;
  uint8_t* data_ = nullptr;
  int nRegions_ = 0, nPatches_ = 0;
  int capturedRows_ = 0;
  int S_ = 0;
  uint32_t movingPx_ = 0, boxPx_ = 0;
  size_t used_ = 0;
};

}  // namespace nptui
