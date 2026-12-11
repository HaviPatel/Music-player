// Today's full-screen lyrics (the real NowPlayingUI) next to the LyricsV2 prototype, on the same
// lines and timing, through the real LovyanGFX and Inter fonts (host build, like ui-preview).
//
//   render_lyrics COSTS_FILE > frames.rgb      (480x320 RGB24 frames at 60 fps on stdout)
//
// COSTS_FILE gets one line per frame: "<today px> <v2 px> <v2 stencil bytes>". Today's pixels are
// the rows that changed times the screen width (it redraws whole rows); V2's are its boxes.
#include <math.h>

#include <chrono>

#include <string>
#include <vector>

#define LGFX_USE_V1
#include <LovyanGFX.hpp>

#include "config.h"
#include "ui/NowPlayingUI.h"
#include "LyricsV2.h"

uint32_t g_fakeMillis = 1000;

using UI = NowPlayingUI<LGFX_Sprite, LGFX_Sprite>;

struct FakeLyrics : nptui::LyricsSource {  // (as in ui-preview/render_tft.cpp)
  musiclink::LyricsStore store;
  MusicLinkLyricsInfo info() const override {
    MusicLinkLyricsInfo li;
    li.state = store.state();
    li.trackId = store.trackId();
    li.synced = store.synced();
    li.lineCount = store.lineCount();
    li.announced = store.announced();
    li.version = store.version();
    return li;
  }
  int lineAt(uint32_t positionMs) const override { return store.lineAt(positionMs); }
  bool line(int index, char* buf, size_t cap) const override {
    if (index < 0 || index >= store.lineCount()) return false;
    snprintf(buf, cap, "%s", store.text(static_cast<uint16_t>(index)));
    return true;
  }
  uint32_t startMs(int index) const override {
    return index >= 0 && index < store.lineCount() ? store.startMs(static_cast<uint16_t>(index)) : 0xFFFFFFFFu;
  }
  void load(uint32_t trackId, const std::vector<lyv2::Line>& lines) {
    musiclink::LyricsBeginFrame b;
    b.trackId = trackId;
    b.lineCount = static_cast<uint16_t>(lines.size());
    b.flags = musiclink::kLyricsSynced;
    store.begin(b);
    std::vector<uint8_t> f = {0x51, uint8_t(trackId), uint8_t(trackId >> 8), uint8_t(trackId >> 16), uint8_t(trackId >> 24), 0, 0,
                              uint8_t(lines.size())};
    for (const auto& l : lines) {
      for (int k = 0; k < 4; ++k) f.push_back(uint8_t(l.startMs >> (8 * k)));
      f.push_back(uint8_t(l.text.size()));
      f.insert(f.end(), l.text.begin(), l.text.end());
    }
    musiclink::LyricsLinesFrame lf;
    if (musiclink::parseLyricsLines(f.data(), f.size(), lf)) store.addLines(lf);
  }
};

struct Song {
  uint32_t id;
  const char* title;
  uint32_t durMs, endMs;
  float bpm;
  uint32_t accent, accent2;  // the cover's colours (covers.py: golden, neon)
  std::vector<lyv2::Line> lines;
};

// Made-up lines (romanized, as the display gets them), with the feeling lyrics_mood.py finds.
static const std::vector<Song> kSongs = {
    {0x51319466, "Golden Hour", 200000, 28400, 104, 0xFD803B, 0xAE2936,
     {{4000, "Raat ke taare chamak rahe", lyv2::Feel::Shine, 2},
      {7600, "Tera pyaar hi meri duniya", lyv2::Feel::Love, 1},
      {11200, "Dancing all night with you", lyv2::Feel::Party, 0},
      {14400, "", lyv2::Feel::None, -1},
      {18800, "Aankhon mein aansu kyun hai", lyv2::Feel::Sad, 2},
      {22400, "Hold on, hold on", lyv2::Feel::None, -1},
      {25200, "Hum saath chalenge", lyv2::Feel::None, -1}}},
    {0x22334455, "Neon Nights", 180000, 7600, 120, 0x27D4E2, 0xB7209A,
     {{1200, "City lights in blue and pink", lyv2::Feel::None, -1},
      {4200, "Sitaare zameen pe utre", lyv2::Feel::Shine, 0}}},
};

static void setTrack(MusicLinkTrack& t, const Song& s) {
  t.clear();
  t.id = s.id;
  t.durationMs = s.durMs;
  snprintf(t.title, sizeof t.title, "%s", s.title);
  snprintf(t.artist, sizeof t.artist, "Preview");
  snprintf(t.album, sizeof t.album, "Preview");
  snprintf(t.source, sizeof t.source, "Apple Music");
}

int main(int argc, char** argv) {
  FILE* costs = fopen(argc > 1 ? argv[1] : "/dev/null", "w");
  const bool todayColors = argc > 2 && strcmp(argv[2], "colors") == 0;  // the left side with v1.5's cover colours
  const int W = 240, H = 320;
  LGFX_Sprite tft;
  tft.setColorDepth(16);
  tft.createSprite(W, H);
  UI ui(tft);
  ui.begin();
  const nptui::Tone tone = {CONTRAST, BLACK_LEVEL, GAMMA, SATURATION};
  ui.setTone(tone, false);
  FakeLyrics lyrics;
  lyrics.store.init(6144);
  ui.setLyricsSource(&lyrics);
  ui.setView(0, 1, 0);  // full-screen lyrics
  ui.showConnected();

  LGFX_Sprite scratch;
  lyv2::LyricsV2<LGFX_Sprite> v2(scratch);
  const uint8_t* fonts[4] = {InterBold48, InterBold36, InterBold28, InterSemiBold20};
  v2.begin(W, H, fonts);
  std::vector<uint16_t> fb(static_cast<size_t>(W) * H, 0), prevToday(static_cast<size_t>(W) * H, 0);
  std::vector<unsigned char> out(static_cast<size_t>(2 * W) * H * 3);
  std::vector<lyv2::Box> sent;

  const double dt = 1.0 / 60.0;
  double usToday = 0, usV2 = 0;
  double clock = 0;
  bool first = true;
  for (const Song& s : kSongs) {
    MusicLinkTrack t;
    setTrack(t, s);
    ui.setTrack(t);
    ui.setPlaying(true);
    lyrics.load(s.id, s.lines);
    ui.lyricsChanged();
    v2.setTheme(lyv2::hexc(s.accent), lyv2::hexc(s.accent2));
    if (todayColors) {  // v1.5: today's lyrics on the cover's colours (what the phone's COVER_COLORS turns on)
      const uint8_t m[3] = {uint8_t(s.accent >> 16), uint8_t(s.accent >> 8), uint8_t(s.accent)};
      const uint8_t sc[3] = {uint8_t(s.accent2 >> 16), uint8_t(s.accent2 >> 8), uint8_t(s.accent2)};
      ui.setLyricColors(true, m, sc);
    }
    v2.setBpm(s.bpm);
    v2.setLines(s.lines, s.endMs);
    for (double songT = 0; songT < s.endMs / 1000.0; songT += dt, clock += dt) {
      g_fakeMillis = 1000 + static_cast<uint32_t>(lround(clock * 1000));
      const uint32_t pos = static_cast<uint32_t>(lround(songT * 1000));
      const auto c0 = std::chrono::steady_clock::now();
      ui.update(pos, s.durMs);
      const auto c1 = std::chrono::steady_clock::now();
      v2.frame(pos, g_fakeMillis, fb.data(), sent);
      const auto c2 = std::chrono::steady_clock::now();
      usToday += std::chrono::duration<double, std::micro>(c1 - c0).count();
      usV2 += std::chrono::duration<double, std::micro>(c2 - c1).count();
      // today: what changed (whole rows)
      const uint16_t* tb = static_cast<const uint16_t*>(tft.getBuffer());
      int y0 = H, y1 = -1;
      for (int y = 0; y < H; ++y)
        for (int x = 0; x < W; ++x) {
          const size_t i = static_cast<size_t>(y) * W + x;
          if (first || tb[i] != prevToday[i]) {
            if (y < y0) y0 = y;
            y1 = y;
            break;
          }
        }
      const long todayPx = y1 >= y0 ? static_cast<long>(y1 - y0 + 1) * W : 0;
      memcpy(prevToday.data(), tb, prevToday.size() * 2);
      long v2Px = 0;
      for (const auto& b : sent) v2Px += static_cast<long>(b.x1 - b.x0) * (b.y1 - b.y0);
      fprintf(costs, "%ld %ld %zu\n", todayPx, v2Px, v2.stencilBytes());
      first = false;
      // the frame: today | v2
      for (int y = 0; y < H; ++y)
        for (int x = 0; x < W; ++x) {
          const uint16_t a = static_cast<uint16_t>((tb[y * W + x] >> 8) | (tb[y * W + x] << 8));  // (sprite bytes are swapped)
          const uint16_t b = fb[static_cast<size_t>(y) * W + x];
          unsigned char* p = &out[(static_cast<size_t>(y) * 2 * W + x) * 3];
          unsigned char* q = p + W * 3;
          p[0] = static_cast<unsigned char>(((a >> 11) & 31) * 255 / 31);
          p[1] = static_cast<unsigned char>(((a >> 5) & 63) * 255 / 63);
          p[2] = static_cast<unsigned char>((a & 31) * 255 / 31);
          q[0] = static_cast<unsigned char>(((b >> 11) & 31) * 255 / 31);
          q[1] = static_cast<unsigned char>(((b >> 5) & 63) * 255 / 63);
          q[2] = static_cast<unsigned char>((b & 31) * 255 / 31);
        }
      fwrite(out.data(), 1, out.size(), stdout);
    }
  }
  fprintf(stderr, "host drawing time: today %.0f ms, v2 %.0f ms (whole run): stencils %.0f ms, composing %.0f ms\n",
          usToday / 1000, usV2 / 1000, lyv2::g_usRaster / 1000, lyv2::g_usCompose / 1000);
  fclose(costs);
  return 0;
}
