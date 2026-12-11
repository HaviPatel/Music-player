// Host preview of the eyes (firmware/MusicLink/src/ui/Eyes.h): the same code and the same
// whole-number drawing path (renderSpan565) the display runs.
//
//   render_eyes W H FPS tour   > frames.rgb     raw RGB24 frames: every mood
//   render_eyes W H FPS music  > frames.rgb     the Eyes mode with music (MusicDirector, simulated)
//   render_eyes W H FPS sheet  OUTDIR           one still per mood: OUTDIR/NN_mood.ppm
//   render_eyes W H FPS labels tour|music       captions: "start end text" per line
//
// Stats go to stderr: how much of the screen is sent per frame (only the boxes that changed) and
// what that costs over SPI.
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>

#include <chrono>
#include <string>
#include <vector>

#include "ui/Eyes.h"

using eyes::Mood;

struct Step {
  Mood mood;
  float seconds;
  const char* label;
};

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
    {Mood::Bored, 3.0f, "Bored"},
    {Mood::Neutral, 2.0f, "Neutral"},
};

// The music scenario: what the phone does, second by second. (Bored/sleepy come after 60 s and
// 180 s on the display; here after 4 s and 9 s so the video stays short.)
struct MusicEvent {
  float at;
  bool hasTrack, playing;
  uint32_t track;
  float bpm;
  uint32_t positionMs;  // position at `at`
  const char* label;
};
static const MusicEvent kMusic[] = {
    {0.0f, false, false, 0, 0, 0, "Nothing playing - calm"},
    {2.5f, true, true, 0x1111, 118, 0, "Song starts (118 BPM) - happy, then grooves on the beat"},
    {11.0f, true, true, 0x2222, 92, 0, "Next song (92 BPM) - surprised, happy, groove"},
    {19.0f, true, false, 0x2222, 92, 8000, "Paused - calm"},
    {23.0f, true, false, 0x2222, 92, 8000, "Still paused - bored (after 1 min)"},
    {28.0f, true, false, 0x2222, 92, 8000, "Still paused - sleepy (after 3 min)"},
    {34.0f, true, true, 0x2222, 92, 8000, "Play again - happy hop, groove"},
    {40.0f, true, true, 0x3333, 0, 0, "A song with no known tempo - sways"},
    {46.0f, true, true, 0x3333, 0, 6000, ""},
};
static const float kMusicEnd = 46.0f;

// The mood scenario (v1.7 §15): one 110 BPM song whose energy map the phone sent, shortened.
struct MoodEvent {
  float at;
  int energy;  // at `at`; ramps climb to the next event's level
  bool ramp;
  const char* label;
};
static const MoodEvent kMood[] = {
    {0.0f, 15, false, "Quiet intro - slow, half-time bob"},
    {7.0f, 45, false, "Verse - steady groove"},
    {14.0f, 45, true, "Building up - livelier"},
    {19.0f, 100, false, "Chorus peak - big swell on every beat"},
    {28.0f, 45, false, "Back to the verse"},
    {34.0f, 15, false, "Outro - calm again"},
    {40.0f, 15, false, ""},
};
static const float kMoodEnd = 40.0f;

static int moodAt(float t) {
  const int n = sizeof kMood / sizeof kMood[0];
  int i = 0;
  while (i + 1 < n && t >= kMood[i + 1].at) ++i;
  if (!kMood[i].ramp || i + 1 >= n) return kMood[i].energy;
  const float k = (t - kMood[i].at) / (kMood[i + 1].at - kMood[i].at);
  return kMood[i].energy + static_cast<int>((kMood[i + 1].energy - kMood[i].energy) * k);
}

static eyes::Canvas g_canvas;

struct Sender {  // what the display would send: this frame's boxes joined with the last frame's
  std::vector<eyes::Box> prev;
  double pixels = 0, maxPixels = 0;
  long frames = 0, skipped = 0;
  uint32_t lastSig = 0;
  double renderUs = 0;

  static void merge(std::vector<eyes::Box>& boxes) {
    for (bool again = true; again;) {
      again = false;
      for (size_t i = 0; i < boxes.size() && !again; ++i)
        for (size_t j = i + 1; j < boxes.size(); ++j) {
          const eyes::Box &a = boxes[i], &b = boxes[j];
          if (a.x0 <= b.x1 + 4 && b.x0 <= a.x1 + 4 && a.y0 <= b.y1 + 4 && b.y0 <= a.y1 + 4) {
            eyes::Box m{std::min(a.x0, b.x0), std::min(a.y0, b.y0), std::max(a.x1, b.x1), std::max(a.y1, b.y1)};
            boxes[i] = m;
            boxes.erase(boxes.begin() + static_cast<long>(j));
            again = true;
            break;
          }
        }
    }
  }

  void frame(int w, int h, std::vector<unsigned char>& rgb) {
    ++frames;
    const uint32_t sig = g_canvas.signature();
    std::vector<eyes::Box> cur;
    for (int i = 0; i < g_canvas.count(); ++i)
      if (!g_canvas.box(i).empty()) cur.push_back(g_canvas.box(i));
    if (sig == lastSig && frames > 1) {
      ++skipped;  // nothing moved: the display sends nothing
    } else {
      std::vector<eyes::Box> send = cur;
      send.insert(send.end(), prev.begin(), prev.end());
      merge(send);
      double px = 0;
      for (const eyes::Box& b : send) px += static_cast<double>(b.x1 - b.x0) * (b.y1 - b.y0);
      pixels += px;
      maxPixels = px > maxPixels ? px : maxPixels;
    }
    lastSig = sig;
    prev = cur;
    // the full picture for the video (through the same RGB565 path)
    const auto t0 = std::chrono::steady_clock::now();
    std::vector<uint16_t> row(w);
    rgb.assign(static_cast<size_t>(w) * h * 3, 0);
    for (int y = 0; y < h; ++y) {
      g_canvas.renderSpan565(y, 0, w, row.data(), eyes::Face::scanline(y));
      for (int x = 0; x < w; ++x) {
        const uint16_t c = row[x];
        unsigned char* p = &rgb[(static_cast<size_t>(y) * w + x) * 3];
        p[0] = static_cast<unsigned char>(((c >> 11) & 31) * 255 / 31);
        p[1] = static_cast<unsigned char>(((c >> 5) & 63) * 255 / 63);
        p[2] = static_cast<unsigned char>((c & 31) * 255 / 31);
      }
    }
    renderUs += std::chrono::duration<double, std::micro>(std::chrono::steady_clock::now() - t0).count();
  }

  void report(float fps, int w, int h) const {
    const long sent = frames - skipped;
    const double avg = sent ? pixels / sent : 0;
    auto ms = [](double px, double hz) { return px * 16.0 / hz * 1000.0; };
    fprintf(stderr,
            "%ld frames at %.0f fps, %ld unchanged (skipped). Sent per frame: average %.0f px (%.0f%% of the screen), "
            "largest %.0f px.\nSPI (RGB565): average %.1f ms at 27 MHz / %.1f ms at 40 MHz; largest %.1f / %.1f ms. "
            "Host: %.0f us to draw a whole frame.\n",
            frames, fps, skipped, avg, 100.0 * avg / (w * h), maxPixels, ms(avg, 27e6), ms(avg, 40e6), ms(maxPixels, 27e6),
            ms(maxPixels, 40e6), renderUs / (frames ? frames : 1));
  }
};

static void writeFrame(const std::vector<unsigned char>& rgb) { fwrite(rgb.data(), 1, rgb.size(), stdout); }

int main(int argc, char** argv) {
  if (argc < 5) {
    fprintf(stderr, "usage: %s W H FPS tour|music|mood|sheet OUTDIR|labels tour|music|mood\n", argv[0]);
    return 2;
  }
  const int w = atoi(argv[1]), h = atoi(argv[2]);
  const float fps = static_cast<float>(atof(argv[3]));
  const std::string mode = argv[4];
  const float dt = 1.0f / fps;

  if (mode == "labels") {
    const std::string which = argc > 5 ? argv[5] : "tour";
    if (which == "mood") {
      const int n = sizeof kMood / sizeof kMood[0];
      for (int i = 0; i + 1 < n; ++i)
        if (kMood[i].label[0]) printf("%.2f %.2f %s\n", kMood[i].at, kMood[i + 1].at, kMood[i].label);
    } else if (which == "music") {
      const int n = sizeof kMusic / sizeof kMusic[0];
      for (int i = 0; i + 1 < n; ++i)
        if (kMusic[i].label[0]) printf("%.2f %.2f %s\n", kMusic[i].at, kMusic[i + 1].at, kMusic[i].label);
    } else {
      float t = 0;
      for (const Step& s : kTour) {
        printf("%.2f %.2f %s\n", t, t + s.seconds, s.label);
        t += s.seconds;
      }
    }
    return 0;
  }

  eyes::Face face;
  face.begin(w, h, 20261208);
  std::vector<unsigned char> frame;
  Sender sender;

  if (mode == "sheet") {
    const char* dir = argc > 5 ? argv[5] : ".";
    const Mood all[] = {Mood::Neutral, Mood::Happy,  Mood::Love,  Mood::Sparkle, Mood::Groove,     Mood::Surprised, Mood::Sad,     Mood::Angry,
                        Mood::Sleepy,  Mood::Dizzy,  Mood::Laugh, Mood::Suspicious, Mood::Confused, Mood::Wink,      Mood::Bored};
    int n = 0;
    for (Mood m : all) {
      face.begin(w, h, 20261208);  // each still on its own
      face.holdBlinks(true);
      face.setGaze(0, 0);
      face.setMood(m);
      for (int i = 0; i < static_cast<int>(1.6f * fps); ++i) face.update(dt);
      face.draw(g_canvas);
      sender.frame(w, h, frame);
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

  if (mode == "script") {
    // A scripted scene (covers.py / lyrics_eyes.py write these), one event per line:
    //   <at s> song <id> <bpm>   a new song starts playing        <at> pause | play
    //   <at> tint <rgb hex> <rgb hex> off|always|calm             <at> mood <Mood>|auto
    //   <at> cue <Mood> <seconds>  a lyric line with a feeling    <at> end
    // (other words, e.g. label / cover / caption, are for the video and skipped here)
    const char* path = argc > 5 ? argv[5] : "";
    FILE* sf = fopen(path, "r");
    if (!sf) {
      fprintf(stderr, "can't read %s\n", path);
      return 1;
    }
    struct Ev {
      float at;
      std::string kind, a, b, c;
    };
    std::vector<Ev> evs;
    char line[512];
    while (fgets(line, sizeof line, sf)) {
      char kind[32] = {}, a[64] = {}, b[64] = {}, c[64] = {};
      float at = 0;
      if (sscanf(line, "%f %31s %63s %63s %63s", &at, kind, a, b, c) >= 2) evs.push_back({at, kind, a, b, c});
    }
    fclose(sf);
    auto moodOf = [](const std::string& name, Mood& out) {  // (any letter case)
      for (int i = 0; i <= static_cast<int>(Mood::Bored); ++i)
        if (strcasecmp(name.c_str(), eyes::moodName(static_cast<Mood>(i))) == 0) {
          out = static_cast<Mood>(i);
          return true;
        }
      return false;
    };
    auto hex = [](const std::string& txt) { return eyes::rgbHex(static_cast<uint32_t>(strtoul(txt.c_str(), nullptr, 16))); };
    eyes::MusicDirector director;
    director.boredAfterS = 4;
    director.sleepyAfterS = 9;
    director.reset(0);
    eyes::MusicState m;
    float songAt = 0, end = 1e9f;
    bool forced = false;
    Mood forcedMood = Mood::Neutral;
    size_t next = 0;
    for (float t = 0; t < end; t += dt) {
      while (next < evs.size() && evs[next].at <= t + 1e-4f) {
        const Ev& e = evs[next++];
        if (e.kind == "song") {
          m.hasTrack = m.playing = true;
          m.trackId = static_cast<uint32_t>(strtoul(e.a.c_str(), nullptr, 16));
          m.bpmX100 = static_cast<uint16_t>(atof(e.b.c_str()) * 100);
          m.positionMs = 0;
          songAt = t;
        } else if (e.kind == "pause") {
          m.playing = false;
        } else if (e.kind == "play") {
          m.playing = true;
          songAt = t - m.positionMs / 1000.0f;
        } else if (e.kind == "tint") {
          const auto md = e.c == "always" ? eyes::Face::Tint::Always : (e.c == "calm" ? eyes::Face::Tint::CalmOnly : eyes::Face::Tint::Off);
          face.setTint(hex(e.a), hex(e.b), md);
        } else if (e.kind == "mood") {
          forced = moodOf(e.a, forcedMood);
        } else if (e.kind == "cue") {
          Mood cm;
          if (moodOf(e.a, cm)) director.cue(cm, static_cast<float>(atof(e.b.c_str())), t);
        } else if (e.kind == "end") {
          end = e.at;
        }
      }
      if (m.playing) m.positionMs = static_cast<uint32_t>((t - songAt) * 1000);
      if (forced) {
        face.setMood(forcedMood);
      } else {
        director.update(face, m, t);
      }
      face.update(dt);
      face.draw(g_canvas);
      sender.frame(w, h, frame);
      writeFrame(frame);
    }
    sender.report(fps, w, h);
    return 0;
  }

  if (mode == "music") {
    eyes::MusicDirector director;
    director.boredAfterS = 4;  // (compressed for the video, see kMusic)
    director.sleepyAfterS = 9;
    director.reset(0);
    const int n = sizeof kMusic / sizeof kMusic[0];
    int ev = 0;
    float evAt = 0;
    for (float t = 0; t < kMusicEnd; t += dt) {
      while (ev + 1 < n && t >= kMusic[ev + 1].at) {
        ++ev;
        evAt = kMusic[ev].at;
      }
      const MusicEvent& e = kMusic[ev];
      eyes::MusicState m;
      m.hasTrack = e.hasTrack;
      m.trackId = e.track;
      m.playing = e.playing;
      m.bpmX100 = static_cast<uint16_t>(e.bpm * 100);
      m.positionMs = e.positionMs + (e.playing ? static_cast<uint32_t>((t - evAt) * 1000) : 0);
      director.update(face, m, t);
      face.update(dt);
      face.draw(g_canvas);
      sender.frame(w, h, frame);
      writeFrame(frame);
    }
    sender.report(fps, w, h);
    return 0;
  }

  if (mode == "mood") {
    eyes::MusicDirector director;
    director.reset(0);
    for (float t = 0; t < kMoodEnd; t += dt) {
      eyes::MusicState m;
      m.hasTrack = true;
      m.trackId = 0x4444;
      m.playing = true;
      m.bpmX100 = 11000;
      m.positionMs = static_cast<uint32_t>(t * 1000);
      m.energy = static_cast<int8_t>(moodAt(t));
      director.update(face, m, t);
      face.update(dt);
      face.draw(g_canvas);
      sender.frame(w, h, frame);
      writeFrame(frame);
    }
    sender.report(fps, w, h);
    return 0;
  }

  for (const Step& s : kTour) {
    face.setMood(s.mood);
    const int frames = static_cast<int>(s.seconds * fps + 0.5f);
    for (int i = 0; i < frames; ++i) {
      face.update(dt);
      face.draw(g_canvas);
      sender.frame(w, h, frame);
      writeFrame(frame);
    }
  }
  sender.report(fps, w, h);
  return 0;
}
