// Host preview of the NowPlayingTFT / NowPlayingC3 examples: renders the real shared NowPlayingUI (with the real
// Inter VLW fonts, JPEGDEC and the config.h colour defaults) into the TFT_eSPI stand-in
// (tft/TFT_eSPI.h), dumps PPMs. Built and driven by render_tft.sh (development aid only).
//
//   render_tft W H outprefix artdir [progress]     (artdir "-" = only print the art size)
#include <string>
#include <vector>

#include <TFT_eSPI.h>  // the PC stand-in (tft/TFT_eSPI.h)

#include "config.h"
#include "ui/NowPlayingUI.h"

using NowPlayingTFTUI = NowPlayingUI<TFT_eSPI, TFT_eSprite>;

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

static void dump(const TFT_eSPI& t, const std::string& path) {
  FILE* f = fopen(path.c_str(), "wb");
  fprintf(f, "P6\n%d %d\n255\n", t.fbWidth(), t.fbHeight());
  const uint16_t* fb = t.framebuffer();
  for (int i = 0; i < t.fbWidth() * t.fbHeight(); ++i) {
    const uint16_t c = fb[i];
    const uint8_t px[3] = {static_cast<uint8_t>(((c >> 11) & 0x1F) * 255 / 31),
                           static_cast<uint8_t>(((c >> 5) & 0x3F) * 255 / 63), static_cast<uint8_t>((c & 0x1F) * 255 / 31)};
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

// Runs update() in `step` ms steps for `ms` milliseconds (animations, marquee).
static void run(NowPlayingTFTUI& ui, uint32_t ms, uint32_t step, uint32_t pos, uint32_t dur) {
  for (uint32_t t = 0; t < ms; t += step) {
    g_fakeMillis += step;
    ui.update(pos + t, dur);
  }
}

int main(int argc, char** argv) {
  if (argc < 5) {
    fprintf(stderr, "usage: %s W H outprefix artdir|- [progress]\n", argv[0]);
    return 2;
  }
  TFT_eSPI tft(static_cast<int16_t>(atoi(argv[1])), static_cast<int16_t>(atoi(argv[2])));
  const std::string out = argv[3], artDir = argv[4];
  NowPlayingTFTUI ui(tft);
  const uint16_t art = ui.begin(argc > 5 ? true : SHOW_PROGRESS != 0);
  const nptui::Tone tone = {CONTRAST, BLACK_LEVEL, GAMMA, SATURATION};
  ui.setTone(tone, false);
  printf("%dx%d art=%u\n", tft.width(), tft.height(), art);
  if (artDir == "-") return 0;

  ui.setDeviceName("MusicLink-3F2A");
  ui.showWaiting();
  run(ui, 1400, 50, 0, 0);
  dump(tft, out + "_1waiting.ppm");

  ui.showConnected();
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
  run(ui, 3600, 40, 61500, 200040);  // marquee: 2.5 s rest, then scrolling
  dump(tft, out + "_2playing.ppm");

  ui.setPlaying(false);  // shrink
  run(ui, 120, 120, 65000, 200040);
  dump(tft, out + "_3shrinking.ppm");
  run(ui, 600, 100, 65000, 200040);
  dump(tft, out + "_4paused.ppm");

  ui.setPlaying(true);  // spring back
  run(ui, 200, 200, 65000, 200040);
  dump(tft, out + "_5growing.ppm");
  run(ui, 600, 100, 65000, 200040);

  setTrack(t, 0x1234, 245000, "Caf\xc3\xa9 del Mar \xe2\x80\x94 \xc3\x85ngstr\xc3\xb6m", "Beyonc\xc3\xa9 & Ros\xc3\xa9",
           "\xc3\x9c" "ber Alles");
  ui.setTrack(t);
  auto teal = readFile(artDir + "/teal_" + std::to_string(art) + ".jpg");
  a.data = teal.data();
  a.length = teal.size();
  a.trackId = t.id;
  ui.setArtwork(a);
  run(ui, 200, 100, 30000, 245000);
  dump(tft, out + "_6teal.ppm");

  setTrack(t, 0x777, 0, "Symphony No. 9 \xe2\x80\x93 Largo", "Anton\xc3\xadn Dvo\xc5\x99\xc3\xa1k",
           "\xc5\x81\xc3\xb3" "d\xc5\xba Philharmonic");
  ui.setTrack(t);
  ui.clearArtwork(0x777);
  run(ui, 200, 100, 12000, 0);
  dump(tft, out + "_7noart.ppm");

  setTrack(t, 0x999, 180000, "\xd0\x9a\xd0\xb8\xd0\xbd\xd0\xbe \xe2\x80\x94 \xd0\x93\xd1\x80\xd1\x83\xd0\xbf\xd0\xbf\xd0\xb0",
           "\xec\x95\x84\xec\x9d\xb4\xec\x9c\xa0 \xf0\x9f\x8e\xb5 Coldplay", "Parachutes");
  ui.setTrack(t);
  auto yellow = readFile(artDir + "/yellow_" + std::to_string(art) + ".jpg");
  a.data = yellow.data();
  a.length = yellow.size();
  a.trackId = t.id;
  ui.setArtwork(a);
  ui.setPlaying(false);
  run(ui, 800, 100, 150000, 180000);
  dump(tft, out + "_8yellowpaused.ppm");

  ui.showIdle();
  dump(tft, out + "_9idle.ppm");

  ui.showTestPattern(true, "b170 p1 c1.10 k0.03 g1.05 s1.10");
  dump(tft, out + "_10test.ppm");
  return 0;
}
