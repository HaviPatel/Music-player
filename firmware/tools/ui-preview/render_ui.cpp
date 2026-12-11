// Host preview of the NowPlayingDisplay example: renders NowPlayingUI into an off-screen
// LovyanGFX sprite for one panel size and dumps every scene as a PPM image.
// Built and driven by render.sh (development aid only; not part of the library).
//
//   render_ui W H round outprefix artdir     (artdir "-" = only print the art size)
#define LGFX_USE_V1
#include <LovyanGFX.hpp>

#include <string>
#include <vector>

#include "NowPlayingUI.h"

uint32_t g_fakeMillis = 1000;

static std::vector<uint8_t> readFile(const std::string& p) {
  std::vector<uint8_t> d;
  FILE* f = fopen(p.c_str(), "rb");
  if (!f) return d;
  fseek(f, 0, SEEK_END);
  d.resize(ftell(f));
  fseek(f, 0, SEEK_SET);
  if (fread(d.data(), 1, d.size(), f) != d.size()) d.clear();
  fclose(f);
  return d;
}

static void dump(LGFX_Sprite& s, const std::string& path, bool round) {
  FILE* f = fopen(path.c_str(), "wb");
  const int w = s.width(), h = s.height();
  fprintf(f, "P6\n%d %d\n255\n", w, h);
  for (int y = 0; y < h; ++y)
    for (int x = 0; x < w; ++x) {
      auto c = s.readPixelRGB(x, y);
      uint8_t px[3] = {c.R8(), c.G8(), c.B8()};
      if (round) {
        const float dx = x - w / 2.0f + 0.5f, dy = y - h / 2.0f + 0.5f;
        if (dx * dx + dy * dy > (w / 2.0f) * (w / 2.0f)) px[0] = px[1] = px[2] = 255;
      }
      fwrite(px, 1, 3, f);
    }
  fclose(f);
}

static void setTrack(MusicLinkTrack& t, uint32_t id, uint32_t dur, const char* ti, const char* ar, const char* al) {
  t.clear();
  t.id = id;
  t.durationMs = dur;
  snprintf(t.title, sizeof t.title, "%s", ti);
  snprintf(t.artist, sizeof t.artist, "%s", ar);
  snprintf(t.album, sizeof t.album, "%s", al);
  snprintf(t.source, sizeof t.source, "Apple Music");
}

int main(int argc, char** argv) {
  if (argc < 6) {
    fprintf(stderr, "usage: %s W H round outprefix artdir|-\n", argv[0]);
    return 2;
  }
  const int W = atoi(argv[1]), H = atoi(argv[2]);
  const bool round = atoi(argv[3]) != 0;
  const std::string out = argv[4];
  const std::string artDir = argv[5];

  LGFX_Sprite screen;
  screen.setColorDepth(16);
  screen.createSprite(W, H);
  NowPlayingUI ui(screen, round);
  const uint16_t art = ui.begin();
  printf("%dx%d%s art=%u\n", W, H, round ? " round" : "", art);
  if (artDir == "-") return 0;

  ui.setDeviceName("MusicLink-3F2A");
  ui.showWaiting();
  dump(screen, out + "_1waiting.ppm", round);

  ui.showConnected();
  dump(screen, out + "_2connected.ppm", round);

  // Track 1: playing, red cover, marquee title
  MusicLinkTrack t;
  setTrack(t, 0x51319466, 200040, "Blinding Lights (Extended Version) - Remastered 2024", "The Weeknd", "After Hours");
  ui.setTrack(t);
  ui.setPlaying(true);
  auto red = readFile(artDir + "/red_" + std::to_string(art) + ".jpg");
  MusicLinkArtwork a;
  a.data = red.data();
  a.length = red.size();
  a.width = a.height = art;
  a.format = MusicLinkArtFormat::JPEG;
  a.trackId = t.id;
  ui.setArtwork(a);
  for (int i = 0; i < 40; ++i) {  // let the marquee move a bit (2.5 s pause + ~40 px)
    g_fakeMillis += 100;
    ui.update(61500 + (g_fakeMillis - 1000), 200040);
  }
  for (int i = 0; i < 40; ++i) {
    g_fakeMillis += 34;
    ui.update(61500 + (g_fakeMillis - 1000), 200040);
  }
  dump(screen, out + "_3playing.ppm", round);

  // Track 2: paused, accented + Japanese text, teal cover
  setTrack(t, 0x1234, 1000 * 245, "Caf\xc3\xa9 del Mar \xe2\x80\x94 \xe6\x97\xa5\xe6\x9c\xac", "Beyonc\xc3\xa9 & Ros\xc3\xa9", "\xc3\x9c" "ber Alles");
  ui.setTrack(t);
  ui.setPlaying(false);
  auto teal = readFile(artDir + "/teal_" + std::to_string(art) + ".jpg");
  a.data = teal.data();
  a.length = teal.size();
  a.trackId = t.id;
  ui.setArtwork(a);
  g_fakeMillis += 100;
  ui.update(30000, 245000);
  dump(screen, out + "_4paused.ppm", round);

  // Track 3: no artwork -> placeholder
  setTrack(t, 0x777, 0, "Symphony No. 9 \xe2\x80\x93 Largo", "Anton\xc3\xadn Dvo\xc5\x99\xc3\xa1k", "\xc5\x81\xc3\xb3" "d\xc5\xba Philharmonic");
  ui.setTrack(t);
  ui.setPlaying(true);
  ui.clearArtwork(0x777);
  g_fakeMillis += 100;
  ui.update(12000, 0);
  dump(screen, out + "_5noart.ppm", round);

  // Track 4: yellow cover, short title
  setTrack(t, 0x999, 180000, "Yellow", "Coldplay", "Parachutes");
  ui.setTrack(t);
  auto yellow = readFile(artDir + "/yellow_" + std::to_string(art) + ".jpg");
  a.data = yellow.data();
  a.length = yellow.size();
  a.trackId = t.id;
  ui.setArtwork(a);
  g_fakeMillis += 100;
  ui.update(150000, 180000);
  dump(screen, out + "_6yellow.ppm", round);

  ui.showIdle();
  dump(screen, out + "_7idle.ppm", round);

  // Characters the font lacks: Hangul, emoji (ZWJ family, flag, skin tone), Hebrew, Thai,
  // Simplified Chinese, combining accent, invalid UTF-8 -> one '?' each.
  setTrack(t, 0xABC, 200000,
           "\xec\x95\x84\xec\x9d\xb4\xec\x9c\xa0 \xf0\x9f\x87\xb0\xf0\x9f\x87\xb7 "
           "\xf0\x9f\x91\xa8\xe2\x80\x8d\xf0\x9f\x91\xa9\xe2\x80\x8d\xf0\x9f\x91\xa7 "
           "\xf0\x9f\x91\x8d\xf0\x9f\x8f\xbd \xe2\x9d\xa4\xef\xb8\x8f",
           "\xd7\xa9\xd7\x9c\xd7\x95\xd7\x9d \xe0\xb9\x84\xe0\xb8\x97\xe0\xb8\xa2 "
           "\xe4\xbd\xa0\xe4\xbb\xac Jose\xcc\x81 \xff!",
           "Caf\xc3\xa9 \xe6\x97\xa5\xe6\x9c\xac \xd0\x9c\xd0\xbe\xd1\x81\xd0\xba\xd0\xb2\xd0\xb0");
  ui.showConnected();
  ui.setTrack(t);
  g_fakeMillis += 100;
  ui.update(1000, 200000);
  dump(screen, out + "_8unicode.ppm", round);
  return 0;
}
