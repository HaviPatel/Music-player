// Host preview of the eyes (firmware/MusicLink/src/ui/Eyes.h, the same code the display would run).
//
//   render_eyes W H FPS tour   > frames.rgb     raw RGB24 frames of the mood tour (for ffmpeg)
//   render_eyes W H FPS sheet  OUTDIR           one still per mood: OUTDIR/NN_mood.ppm
//   render_eyes W H FPS labels                  the tour's captions: "start end text" per line
//
// It also prints (to stderr) how much of the screen changes per frame, and how long sending that
// takes over SPI, to show the frame rate the display can keep.
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include <string>
#include <vector>

#include "ui/Eyes.h"

using eyes::Mood;

struct Step {
  Mood mood;
  float seconds;
  const char* label;
};

// The tour: every mood, long enough to see its life (blinks, glances, extras).
static const Step kTour[] = {
    {Mood::Neutral, 4.5f, "Neutral - looks around and blinks"},
    {Mood::Happy, 3.0f, "Happy"},
    {Mood::Love, 3.5f, "Love - heart eyes, heartbeat"},
    {Mood::Sparkle, 3.5f, "Sparkle - star eyes"},
    {Mood::Groove, 4.0f, "Groove - music playing"},
    {Mood::Surprised, 2.5f, "Surprised"},
    {Mood::Sad, 3.5f, "Sad - tears"},
    {Mood::Angry, 3.0f, "Angry"},
    {Mood::Sleepy, 4.0f, "Sleepy - Zzz"},
    {Mood::Dizzy, 3.0f, "Dizzy"},
    {Mood::Laugh, 3.0f, "Laughing"},
    {Mood::Suspicious, 3.0f, "Suspicious"},
    {Mood::Confused, 2.5f, "Confused"},
    {Mood::Wink, 2.0f, "Wink"},
    {Mood::Neutral, 2.0f, "Neutral"},
};

static eyes::Canvas g_canvas;  // (big: keep it off the stack)

static void renderFrame(const eyes::Face& face, int w, int h, std::vector<unsigned char>& out, bool scan) {
  face.draw(g_canvas);
  std::vector<float> row(3 * w);
  out.resize(static_cast<size_t>(w) * h * 3);
  for (int y = 0; y < h; ++y) {
    g_canvas.renderRow(y, row.data());
    const float k = scan ? eyes::Face::scanline(y) : 1.0f;
    for (int x = 0; x < w; ++x) {
      for (int c = 0; c < 3; ++c) {
        // through RGB565, like the panel
        const float v = row[3 * x + c] * k;
        const int levels = c == 1 ? 63 : 31;
        const int q = static_cast<int>(v * levels + 0.5f);
        out[(static_cast<size_t>(y) * w + x) * 3 + c] = static_cast<unsigned char>(q * 255 / levels);
      }
    }
  }
}

int main(int argc, char** argv) {
  if (argc < 5) {
    fprintf(stderr, "usage: %s W H FPS tour|sheet OUTDIR|labels\n", argv[0]);
    return 2;
  }
  const int w = atoi(argv[1]), h = atoi(argv[2]);
  const float fps = static_cast<float>(atof(argv[3]));
  const std::string mode = argv[4];
  const float dt = 1.0f / fps;

  if (mode == "labels") {
    float t = 0;
    for (const Step& s : kTour) {
      printf("%.2f %.2f %s\n", t, t + s.seconds, s.label);
      t += s.seconds;
    }
    return 0;
  }

  eyes::Face face;
  face.begin(w, h, 20261208);
  std::vector<unsigned char> frame;

  if (mode == "sheet") {
    const char* dir = argc > 5 ? argv[5] : ".";
    const Mood all[] = {Mood::Neutral, Mood::Happy,  Mood::Love,  Mood::Sparkle, Mood::Groove,     Mood::Surprised, Mood::Sad,
                        Mood::Angry,   Mood::Sleepy, Mood::Dizzy, Mood::Laugh,   Mood::Suspicious, Mood::Confused,  Mood::Wink};
    int n = 0;
    for (Mood m : all) {
      face.begin(w, h, 20261208);  // each still on its own (no extras left from the one before)
      face.holdBlinks(true);       // eyes open, looking ahead
      face.setGaze(0, 0);
      face.setMood(m);
      for (int i = 0; i < static_cast<int>(1.6f * fps); ++i) face.update(dt);  // settled, extras flying
      renderFrame(face, w, h, frame, true);
      char path[512];
      snprintf(path, sizeof path, "%s/%02d_%s.ppm", dir, n++, eyes::moodName(m));
      FILE* f = fopen(path, "wb");
      if (!f) return 1;
      fprintf(f, "P6\n%d %d\n255\n", w, h);
      fwrite(frame.data(), 1, frame.size(), f);
      fclose(f);
    }
    return 0;
  }

  // tour: raw frames to stdout + what changes per frame
  int px0 = 0, py0 = 0, px1 = 0, py1 = 0;
  bool have = false;
  double areaSum = 0;
  long areaMax = 0, frames = 0;
  for (const Step& s : kTour) {
    face.setMood(s.mood);
    const int n = static_cast<int>(s.seconds * fps + 0.5f);
    for (int i = 0; i < n; ++i) {
      face.update(dt);
      renderFrame(face, w, h, frame, true);
      fwrite(frame.data(), 1, frame.size(), stdout);
      int x0, y0, x1, y1;
      if (g_canvas.bounds(x0, y0, x1, y1)) {
        // what must be resent: this frame's box joined with the last one's (to erase it)
        int a = x0, b = y0, c = x1, d = y1;
        if (have) {
          a = a < px0 ? a : px0;
          b = b < py0 ? b : py0;
          c = c > px1 ? c : px1;
          d = d > py1 ? d : py1;
        }
        const long area = static_cast<long>(c - a) * (d - b);
        areaSum += area;
        areaMax = area > areaMax ? area : areaMax;
        px0 = x0, py0 = y0, px1 = x1, py1 = y1;
        have = true;
      }
      ++frames;
    }
  }
  const double avg = areaSum / (frames ? frames : 1);
  auto ms = [](double px, double hz) { return px * 16.0 / hz * 1000.0; };
  fprintf(stderr,
          "%ld frames at %.0f fps. Changed box per frame: average %.0f px (%.0f%% of the screen), largest %ld px.\n"
          "Sending it (RGB565): average %.1f ms at 27 MHz / %.1f ms at 40 MHz; largest %.1f / %.1f ms.\n",
          frames, fps, avg, 100.0 * avg / (w * h), areaMax, ms(avg, 27e6), ms(avg, 40e6), ms(areaMax, 27e6), ms(areaMax, 40e6));
  return 0;
}
