// Host preview of the NowPlayingTFT / NowPlayingC3 examples: renders the real shared NowPlayingUI (with the real
// Inter VLW fonts, JPEGDEC and the config.h colour defaults) and dumps PPMs. Development aid only.
//
//   * render_tft.sh builds it against tft/TFT_eSPI.h, a TFT_eSPI stand-in (NowPlayingTFT);
//   * render_c3.sh builds it with -DRENDER_LGFX against the REAL LovyanGFX (host build of
//     LGFX_Sprite; the "screen" is a 240x320 sprite), i.e. exactly the C3's drawing code.
//
//   render W H outprefix artdir [portrait|landscape|lyrics]     (artdir "-" = only print the art size)
#include <string>
#include <vector>

#ifdef RENDER_LGFX
#define LGFX_USE_V1
#include <LovyanGFX.hpp>
#else
#include <TFT_eSPI.h>  // the PC stand-in (tft/TFT_eSPI.h)
#endif

#include "config.h"
#include "ui/NowPlayingUI.h"
#include "ui/EyesScreen.h"

#ifdef RENDER_LGFX
using Screen = LGFX_Sprite;
using NowPlayingTFTUI = NowPlayingUI<LGFX_Sprite, LGFX_Sprite>;
#else
using Screen = TFT_eSPI;
using NowPlayingTFTUI = NowPlayingUI<TFT_eSPI, TFT_eSprite>;
#endif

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

static void dump(Screen& t, const std::string& path) {
  FILE* f = fopen(path.c_str(), "wb");
#ifdef RENDER_LGFX
  const int w = static_cast<int>(t.width()), h = static_cast<int>(t.height());
  std::vector<uint16_t> pix;
  for (int y = 0; y < h; ++y)
    for (int x = 0; x < w; ++x) pix.push_back(static_cast<uint16_t>(t.readPixel(x, y)));
  const uint16_t* fb = pix.data();
#else
  const int w = t.fbWidth(), h = t.fbHeight();
  const uint16_t* fb = t.framebuffer();
#endif
  fprintf(f, "P6\n%d %d\n255\n", w, h);
  for (int i = 0; i < w * h; ++i) {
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

// ---- lyrics for the previews (invented lines, not a real song) ----
struct FakeLyrics : nptui::LyricsSource {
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
  // v1.6: the memory the UI lends for the phone's line pictures (nullptr: taken back)
  uint8_t* lent = nullptr;
  size_t lentBytes = 0;
  void lendArtMemory(uint8_t* p, size_t n) override {
    lent = p;
    lentBytes = n;
  }
  // Loads lines as the phone would send them (LYRICS_BEGIN + one LYRICS_LINES frame).
  void load(uint32_t trackId, bool synced, const std::vector<std::pair<uint32_t, std::string>>& lines) {
    musiclink::LyricsBeginFrame b;
    b.trackId = trackId;
    b.lineCount = static_cast<uint16_t>(lines.size());
    b.flags = synced ? musiclink::kLyricsSynced : 0;
    store.begin(b);
    std::vector<uint8_t> f = {0x51, uint8_t(trackId), uint8_t(trackId >> 8), uint8_t(trackId >> 16),
                              uint8_t(trackId >> 24), 0, 0, uint8_t(lines.size())};
    for (const auto& l : lines) {
      const uint32_t st = synced ? l.first : musiclink::kLyricsUnsynced;
      for (int k = 0; k < 4; ++k) f.push_back(uint8_t(st >> (8 * k)));
      f.push_back(uint8_t(l.second.size()));
      f.insert(f.end(), l.second.begin(), l.second.end());
    }
    musiclink::LyricsLinesFrame lf;
    if (musiclink::parseLyricsLines(f.data(), f.size(), lf)) store.addLines(lf);
  }
};

static const std::vector<std::pair<uint32_t, std::string>> kLines = {
    {14000, "Neon rivers running through the night"},
    {18500, "I keep driving till the morning light"},
    {23000, ""},
    {27000, "Every signal turns to gold"},
    {31000, "Every story that we never told"},
    {35500, "Hold on, hold on"},
    {39000, "We were brighter than the sun"},
    {43500, "Caf\xc3\xa9 lights and \xc3\xa9toiles, we run"},
};

static MusicLinkArtwork loadArt(std::vector<uint8_t>& buf, const std::string& path, uint16_t size, uint32_t trackId) {
  buf = readFile(path);
  MusicLinkArtwork a;
  a.data = buf.data();
  a.length = buf.size();
  a.width = a.height = size;
  a.format = MusicLinkArtFormat::JPEG;
  a.trackId = trackId;
  return a;
}

int main(int argc, char** argv) {
  if (argc < 5) {
    fprintf(stderr, "usage: %s W H outprefix artdir|- [portrait|landscape|lyrics]\n", argv[0]);
    return 2;
  }
#ifdef RENDER_LGFX
  Screen tft;
  tft.setColorDepth(16);
  tft.createSprite(atoi(argv[1]), atoi(argv[2]));
#else
  TFT_eSPI tft(static_cast<int16_t>(atoi(argv[1])), static_cast<int16_t>(atoi(argv[2])));
#endif
  const std::string out = argv[3], artDir = argv[4];
  const std::string variant = argc > 5 ? argv[5] : "portrait";
  NowPlayingTFTUI ui(tft);
  const uint16_t art = ui.begin();
  const nptui::Tone tone = {CONTRAST, BLACK_LEVEL, GAMMA, SATURATION};
  ui.setTone(tone, false);
  FakeLyrics lyrics;
  lyrics.store.init(6144);
  ui.setLyricsSource(&lyrics);
  printf("%dx%d art=%u\n", tft.width(), tft.height(), art);
  if (variant == "copycheck") {
    // NowPlayingC3 1.6.0 didn't start on the board: in full-screen lyrics the cover copy was lent
    // out for the line pictures and coverCopyOk() said "no copy", so the low-RAM checks never
    // gave it back and Bluetooth ran out of memory. The copy counts while it's lent.
    int bad = 0;
    auto check = [&](bool ok, const char* what) {
      printf("[%s] %s\n", ok ? " OK " : "FAIL", what);
      if (!ok) ++bad;
    };
    check(ui.coverCopyOk() && lyrics.lent == nullptr, "cover view: the copy is the UI's, nothing lent");
    ui.setView(0, 1, 0);
    check(lyrics.lent != nullptr && lyrics.lentBytes == ui.coverCopyBytes(), "full-screen lyrics: the copy is lent");
    check(ui.coverCopyOk(), "full-screen lyrics: the copy still counts (the low-RAM checks can free it)");
    check(ui.lineArtSlotBytes() > 0, "full-screen lyrics: drawn lyrics offered");
    lyrics.lent = nullptr;  // (as if the first lend went nowhere: Bluetooth wasn't up yet)
    ui.relendLineArt();
    check(lyrics.lent != nullptr, "lent again once Bluetooth is up");
    ui.releaseCoverCopy();
    check(!ui.coverCopyOk() && lyrics.lent == nullptr && ui.lineArtSlotBytes() == 0,
          "low RAM: the copy is freed and taken back from the lyrics");
    ui.setView(0, 0, 0);
    ui.setView(0, 1, 0);
    check(lyrics.lent == nullptr, "no copy: nothing lent afterwards");
    return bad == 0 ? 0 : 1;
  }
  if (artDir == "-") return 0;
  ui.setDeviceName("MusicLink-3F2A");

  if (variant == "portrait") {
    ui.setView(0, 0, SHOW_PROGRESS ? 2 : 0);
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

  MusicLinkTrack t;
  std::vector<uint8_t> artBuf;
  if (variant == "show") {
    // v1.3 screensaver: artdir is a .show file. Paused screen -> frames 0, 12, 24, 36 -> back.
    const std::vector<uint8_t> show = readFile(artDir);
    musiclink::ShowHeader h;
    if (!musiclink::parseShowFile(show.data(), show.size(), h)) {
      fprintf(stderr, "not a valid .show file: %s\n", artDir.c_str());
      return 1;
    }
    ui.setView(0, 0, SHOW_PROGRESS ? 2 : 0);
    ui.showConnected();
    setTrack(t, 0x51319466, 200040, "Blinding Lights", "The Weeknd", "After Hours");
    ui.setTrack(t);
    ui.setPlaying(false);
    run(ui, 800, 100, 61500, 200040);
    dump(tft, out + "_0paused.ppm");
    ui.beginShow();
    for (uint16_t i = 0; i < h.frameCount; i = static_cast<uint16_t>(i + (h.frameCount + 3) / 4)) {
      const uint8_t* jpeg = nullptr;
      uint32_t n = 0;
      if (!musiclink::showFrame(show.data(), show.size(), i, jpeg, n) || !ui.drawShowFrame(jpeg, n)) {
        fprintf(stderr, "frame %u failed\n", i);
        return 1;
      }
      ui.setTrack(t);  // state changes during a show draw nothing
      run(ui, 100, 50, 61500, 200040);
      char name[32];
      snprintf(name, sizeof name, "_%02u.ppm", static_cast<unsigned>(1 + i));
      dump(tft, out + name);
    }
    printf("frame decode %u ms (host)\n", static_cast<unsigned>(ui.lastJpegMs()));
    ui.endShow();
    dump(tft, out + "_99back.ppm");
    return 0;
  }
  if (variant == "eyes" || variant == "eyes-ref" || variant == "eyes-c3" || variant == "eyes-c3-ref") {
    // v1.4: Now Playing -> the eyes, living in the cover decoder's memory -> a new song (and its
    // cover) arrives meanwhile -> back to Now Playing. "eyes-ref" does the same with the screen
    // simply paused instead (the v1.3 show path), so its last frame is what "back" must look like.
    // "-c3": like the C3 at run time, where RAM is short and the paused-size cover copy is given back.
    const bool withEyes = variant == "eyes" || variant == "eyes-c3";
    if (variant.size() > 4 && variant.compare(4, 3, "-c3") == 0) ui.releaseCoverCopy();
    ui.setView(0, 0, SHOW_PROGRESS ? 2 : 0);
    ui.showConnected();
    setTrack(t, 0x51319466, 200040, "Blinding Lights", "The Weeknd", "After Hours");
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
    run(ui, 1500, 50, 61500, 200040);
    dump(tft, out + "_0before.ppm");

    ui.beginShow();
    eyes::EyesScreen<Screen> face(tft);
    if (withEyes) {
      const auto lent = ui.lendMemory();
      eyes::EyesScreen<Screen>::Block b[3];
      for (int i = 0; i < 3; ++i) b[i] = {lent.p[i], lent.n[i]};
      if (!face.start(b, 3, 7)) {
        fprintf(stderr, "FAIL: the eyes didn't start\n");
        return 1;
      }
      printf("eyes: %zu bytes, %zu from the heap; lent %zu (decoder %zu + band + copy)\n", face.bytes(),
             face.heapBytes(), lent.total(), sizeof(JPEGDEC));
      if (face.heapBytes() != 0) {
        fprintf(stderr, "FAIL: the eyes needed heap memory\n");
        return 1;
      }
      if (ui.lendMemory().total() != 0) {
        fprintf(stderr, "FAIL: lent twice\n");
        return 1;
      }
    }
    // a new song while the screen is taken: its cover can't be decoded now, and nothing may touch the lent memory
    setTrack(t, 0x1234, 245000, "Save Your Tears", "The Weeknd", "After Hours");
    ui.setTrack(t);
    auto teal = readFile(artDir + "/teal_" + std::to_string(art) + ".jpg");
    a.data = teal.data();
    a.length = teal.size();
    a.trackId = t.id;
    ui.setArtwork(a);
    for (int f = 0; f < 96; ++f) {
      g_fakeMillis += 16;
      ui.update(30000, 245000);  // (NowPlayingApp doesn't call it while the eyes are up; it must draw nothing anyway)
      if (withEyes) face.frame(g_fakeMillis * 1000u);
      if (withEyes && f % 32 == 31) dump(tft, out + "_" + std::to_string(1 + f / 32) + "eyes.ppm");
    }
    if (withEyes) {
      const auto& st = face.stats();
      printf("eyes: %u frames, %u unchanged, %u px sent\n", static_cast<unsigned>(st.frames),
             static_cast<unsigned>(st.skipped), static_cast<unsigned>(st.pixels));
      face.stop();
      ui.returnMemory();
      if (!ui.decoderOk()) {
        fprintf(stderr, "FAIL: no decoder after the eyes\n");
        return 1;
      }
    }
    ui.endShow(true);
    run(ui, 1500, 50, 31500, 245000);
    dump(tft, out + "_9back.ppm");
    return 0;
  }
  if (variant == "landscape") {
    // rotated at run time, like Serial "r 1" / the app: lyrics beside the cover + progress
    ui.setView(1, 0, 1 | 2);
    ui.showWaiting();
    run(ui, 900, 50, 0, 0);
    dump(tft, out + "_1waiting.ppm");
    ui.showConnected();
    setTrack(t, 0x51319466, 200040, "Blinding Lights", "The Weeknd", "After Hours");
    ui.setTrack(t);
    ui.setPlaying(true);
    ui.setArtwork(loadArt(artBuf, artDir + "/red_" + std::to_string(art) + ".jpg", art, t.id));
    lyrics.load(t.id, true, kLines);
    ui.lyricsChanged();
    run(ui, 600, 40, 27500, 200040);
    dump(tft, out + "_2lyrics.ppm");
    run(ui, 200, 40, 31050, 200040);  // next line starts: mid-scroll
    dump(tft, out + "_3scrolling.ppm");
    run(ui, 600, 40, 31300, 200040);
    ui.setPlaying(false);
    run(ui, 700, 100, 31900, 200040);
    dump(tft, out + "_4paused.ppm");
    ui.setView(1, 0, 2);  // lyrics beside the cover off
    run(ui, 200, 100, 31900, 200040);
    dump(tft, out + "_5nolyrics.ppm");
    ui.setView(3, 0, 1);  // landscape flipped, no progress
    run(ui, 200, 100, 31900, 200040);
    dump(tft, out + "_6flipped.ppm");
    return 0;
  }

  if (variant == "anim-lyrics" || variant == "anim-landscape") {
    // One frame every 1/30 s across line changes (for a GIF): position advances with time.
    const bool full = variant == "anim-lyrics";
    ui.setView(full ? 0 : 1, full ? 1 : 0, full ? 0 : 1);
    ui.showConnected();
    setTrack(t, 0x51319466, 200040, "Blinding Lights", "The Weeknd", "After Hours");
    ui.setTrack(t);
    ui.setPlaying(true);
    if (!full) ui.setArtwork(loadArt(artBuf, artDir + "/red_" + std::to_string(art) + ".jpg", art, t.id));
    lyrics.load(t.id, true, kLines);
    ui.lyricsChanged();
    uint32_t pos = full ? 13200 : 17000;
    run(ui, 300, 33, pos, 200040);
    const int frames = full ? 330 : 150;  // 11 s / 5 s
    for (int i = 0; i < frames; ++i) {
      g_fakeMillis += 33;
      pos += 33;
      ui.update(pos, 200040);
      char name[32];
      snprintf(name, sizeof name, "_%04d.ppm", i);
      dump(tft, out + name);
    }
    return 0;
  }

  // variant == "lyrics": full-screen lyrics mode
  ui.setView(0, 1, 0);
  ui.showWaiting();
  run(ui, 300, 50, 0, 0);
  dump(tft, out + "_1waiting.ppm");
  ui.showConnected();
  setTrack(t, 0x51319466, 200040, "Blinding Lights", "The Weeknd", "After Hours");
  ui.setTrack(t);
  ui.setPlaying(true);
  run(ui, 200, 50, 5000, 200040);
  dump(tft, out + "_2looking.ppm");
  lyrics.load(t.id, true, kLines);
  ui.lyricsChanged();
  run(ui, 400, 40, 9000, 200040);  // before the first line: breathing dots
  dump(tft, out + "_3intro.ppm");
  run(ui, 900, 40, 18600, 200040);
  dump(tft, out + "_4line.ppm");
  run(ui, 240, 40, 23050, 200040);  // into the instrumental gap: mid-scroll
  dump(tft, out + "_5scrolling.ppm");
  run(ui, 700, 40, 23400, 200040);
  dump(tft, out + "_6gap.ppm");
  run(ui, 900, 40, 39100, 200040);
  dump(tft, out + "_7later.ppm");
  ui.setView(1, 1, 0);  // landscape full-screen lyrics
  run(ui, 300, 40, 39500, 200040);
  dump(tft, out + "_8landscape.ppm");
  ui.setView(0, 1, 0);
  setTrack(t, 0x777, 0, "Symphony No. 9 \xe2\x80\x93 Largo", "Anton\xc3\xadn Dvo\xc5\x99\xc3\xa1k", "");
  ui.setTrack(t);
  lyrics.store.setNone(0x777);
  ui.lyricsChanged();
  run(ui, 200, 50, 1000, 0);
  dump(tft, out + "_9nolyrics.ppm");
  return 0;
}
