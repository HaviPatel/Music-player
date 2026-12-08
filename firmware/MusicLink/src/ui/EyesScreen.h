// EyesScreen.h — puts the eyes (Eyes.h) on a TFT_eSPI or LovyanGFX panel, smoothly.
//
// Every frame: the face moves on by the real time since the last frame, the draw list is built,
// and if it is the same as last frame's (nothing moved) nothing is sent at all. Otherwise only the
// boxes around this frame's shapes and last frame's (to erase where they were) are drawn, row by
// row into a small buffer and pushed in bands. The eyes usually cover about a third of the screen.
//
// Memory: about 21 KB (the Canvas ~16 KB, a 4 KB line buffer and the boxes). Give start() memory
// you already have and aren't using meanwhile (NowPlayingApp lends the cover decoder's: 18 KB + the
// decode band), and only what doesn't fit comes from the heap. The shapes are constant data.
#pragma once

#include <Arduino.h>
#include <stdint.h>
#include <stdlib.h>

#include <new>

#include "Eyes.h"

namespace eyes {

template <class Gfx>
class EyesScreen {
 public:
  struct Stats {
    uint32_t frames = 0;   // frames looked at
    uint32_t skipped = 0;  // nothing had moved: nothing sent
    uint32_t pixels = 0;   // pixels sent
    uint32_t drawUs = 0, sendUs = 0, worstUs = 0;
  };

  explicit EyesScreen(Gfx& tft) : tft_(tft) {}
  ~EyesScreen() { stop(); }

  static constexpr size_t kLinePx = 2048;  // the line buffer: bands of rows up to this many pixels
  static constexpr size_t bytes() { return sizeof(Canvas) + sizeof(Tail); }

  // Memory someone else owns and lends while the eyes are up.
  struct Block {
    void* p = nullptr;
    size_t n = 0;
  };

  // Takes the screen (it fills it black) and starts the face. Each part goes into the smallest
  // lent block it fits in, the rest comes from the heap. False if there is no memory.
  bool start(const Block* lent, int count, uint32_t seed) {
    stop();
    Block blocks[kMaxLent];
    int nb = 0;
    for (int i = 0; i < count && nb < kMaxLent; ++i) {
      if (lent[i].p == nullptr) continue;
      const uintptr_t a = reinterpret_cast<uintptr_t>(lent[i].p), up = (a + 7) & ~static_cast<uintptr_t>(7);
      if (lent[i].n <= up - a) continue;
      blocks[nb].p = reinterpret_cast<void*>(up);
      blocks[nb++].n = lent[i].n - (up - a);
    }
    canvas_ = place<Canvas>(blocks, nb, canvasOwned_);
    tail_ = place<Tail>(blocks, nb, tailOwned_);
    if (canvas_ == nullptr || tail_ == nullptr) {
      stop();
      return false;
    }
    w_ = tft_.width() < Canvas::kMaxW ? tft_.width() : Canvas::kMaxW;
    h_ = tft_.height();
    face_.begin(w_, h_, seed ? seed : 1);
    director_.reset(millis() / 1000.0f);
    tail_->nprev = 0;
    first_ = true;
    tft_.fillScreen(0);
    stats_ = Stats();
    return true;
  }

  // A plain start: everything from the heap.
  bool start(uint32_t seed) { return start(nullptr, 0, seed); }

  void stop() {
    if (canvas_ != nullptr) {
      canvas_->~Canvas();
      if (canvasOwned_) free(canvas_);
      canvas_ = nullptr;
    }
    if (tail_ != nullptr) {
      tail_->~Tail();
      if (tailOwned_) free(tail_);
      tail_ = nullptr;
    }
    canvasOwned_ = tailOwned_ = false;
  }

  bool running() const { return canvas_ != nullptr && tail_ != nullptr; }
  // How much of it came from the heap (0 when the lent memory was enough).
  size_t heapBytes() const { return (canvasOwned_ ? sizeof(Canvas) : 0) + (tailOwned_ ? sizeof(Tail) : 0); }
  Face& face() { return face_; }
  MusicDirector& director() { return director_; }
  const Stats& stats() const { return stats_; }
  void resetStats() { stats_ = Stats(); }

  // One frame (call as often as you like; ~60 a second is plenty). nowUs: micros().
  void frame(uint32_t nowUs) {
    if (!running()) return;
    const uint32_t t0 = micros();
    const float dt = first_ ? 0.0f : static_cast<float>(nowUs - lastUs_) * 1e-6f;
    lastUs_ = nowUs;
    face_.update(dt);
    Canvas& c = *canvas_;
    Tail& m = *tail_;
    face_.draw(c);
    ++stats_.frames;
    const uint32_t sig = c.signature();
    if (!first_ && sig == lastSig_) {
      ++stats_.skipped;
      stats_.drawUs += micros() - t0;
      return;
    }
    lastSig_ = sig;

    // what to send: this frame's boxes and last frame's, merged where they touch
    Box send[kMaxBoxes];
    int n = 0;
    Box cur[kMaxBoxes];
    int ncur = 0;
    for (int i = 0; i < c.count(); ++i) addBox(cur, ncur, c.box(i));
    mergeAll(cur, ncur);
    for (int i = 0; i < ncur; ++i) addBox(send, n, cur[i]);
    for (int i = 0; i < m.nprev; ++i) addBox(send, n, m.prev[i]);
    mergeAll(send, n);
    if (first_) {  // the first frame: the whole screen (start() blacked it, this makes it exact)
      n = 1;
      send[0] = {0, 0, w_, h_};
      first_ = false;
    }

    uint32_t drawUs = micros() - t0, sendUs = 0;
    tft_.startWrite();
    for (int b = 0; b < n; ++b) {
      const Box& bx = send[b];
      const int bw = bx.x1 - bx.x0;
      if (bw <= 0) continue;
      const int band = static_cast<int>(kLinePx) / bw > 0 ? static_cast<int>(kLinePx) / bw : 1;
      for (int y0 = bx.y0; y0 < bx.y1; y0 += band) {
        const int rows = y0 + band <= bx.y1 ? band : bx.y1 - y0;
        const uint32_t d0 = micros();
        for (int r = 0; r < rows; ++r) c.renderSpan565(y0 + r, bx.x0, bx.x1, m.line + r * bw, Face::scanline(y0 + r));
        const uint32_t s0 = micros();
        tft_.pushImage(bx.x0, y0, bw, rows, m.line);
        const uint32_t s1 = micros();
        drawUs += s0 - d0;
        sendUs += s1 - s0;
      }
      stats_.pixels += static_cast<uint32_t>(bw) * static_cast<uint32_t>(bx.y1 - bx.y0);
    }
    tft_.endWrite();
    for (int i = 0; i < ncur; ++i) m.prev[i] = cur[i];
    m.nprev = ncur;
    stats_.drawUs += drawUs;
    stats_.sendUs += sendUs;
    const uint32_t total = micros() - t0;
    stats_.worstUs = total > stats_.worstUs ? total : stats_.worstUs;
  }

  // Next frame redraws the whole screen (e.g. after something else drew on it).
  void invalidate() { first_ = true; }

 private:
  static constexpr int kMaxBoxes = 24;  // (on the stack twice per frame)
  static constexpr int kMaxLent = 4;
  struct Tail {  // everything but the Canvas
    Box prev[kMaxBoxes];
    int nprev = 0;
    uint16_t line[kLinePx];
  };

  // A T in the smallest block it fits in (that block shrinks), else on the heap.
  template <class T>
  static T* place(Block* blocks, int nb, bool& owned) {
    int best = -1;
    for (int i = 0; i < nb; ++i) {
      if (blocks[i].n >= sizeof(T) && (best < 0 || blocks[i].n < blocks[best].n)) best = i;
    }
    void* mem = nullptr;
    if (best >= 0) {
      mem = blocks[best].p;
      const size_t used = (sizeof(T) + 7) & ~static_cast<size_t>(7);
      blocks[best].p = static_cast<uint8_t*>(blocks[best].p) + used;
      blocks[best].n = blocks[best].n > used ? blocks[best].n - used : 0;
      owned = false;
    } else {
      mem = malloc(sizeof(T));
      owned = true;
      if (mem == nullptr) return nullptr;
    }
    return new (mem) T();
  }

  static bool touch(const Box& a, const Box& b) {
    return a.x0 <= b.x1 + 4 && b.x0 <= a.x1 + 4 && a.y0 <= b.y1 + 4 && b.y0 <= a.y1 + 4;
  }
  static Box join(const Box& a, const Box& b) {
    return {a.x0 < b.x0 ? a.x0 : b.x0, a.y0 < b.y0 ? a.y0 : b.y0, a.x1 > b.x1 ? a.x1 : b.x1, a.y1 > b.y1 ? a.y1 : b.y1};
  }
  static void addBox(Box* list, int& n, const Box& b) {
    if (b.empty()) return;
    if (n < kMaxBoxes) {
      list[n++] = b;
    } else {
      list[n - 1] = join(list[n - 1], b);  // (out of room: grow the last one)
    }
  }
  static void mergeAll(Box* list, int& n) {
    for (bool again = true; again;) {
      again = false;
      for (int i = 0; i < n && !again; ++i) {
        for (int j = i + 1; j < n; ++j) {
          if (!touch(list[i], list[j])) continue;
          list[i] = join(list[i], list[j]);
          list[j] = list[--n];
          again = true;
          break;
        }
      }
    }
  }

  Gfx& tft_;
  Face face_;
  MusicDirector director_;
  Canvas* canvas_ = nullptr;
  Tail* tail_ = nullptr;
  bool canvasOwned_ = false, tailOwned_ = false, first_ = true;
  int w_ = 240, h_ = 320;
  uint32_t lastUs_ = 0, lastSig_ = 0;
  Stats stats_;
};

}  // namespace eyes
