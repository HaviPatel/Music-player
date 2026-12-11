// FontOps.h — how NowPlayingUI switches a sprite (or the panel) to one of the Inter fonts.
//
// The default is the library's loadFont(): in both TFT_eSPI and LovyanGFX that builds the font's
// glyph table on the heap (about 9 bytes per glyph, so 1-4.5 KB for the Inter fonts) and frees the
// old one, every time. The poster lyrics switch between four sizes many times a frame, so with
// plain loadFont() the heap sees hundreds of small allocations a second, mixed in with Bluetooth's,
// and gets chopped into pieces until a big block (the lyrics strip) no longer fits.
//
// LgfxFonts.h (include it after LovyanGFX.hpp) replaces this for LovyanGFX: each font's table is
// built once, before Bluetooth starts, and shared by every sprite and the panel, so switching a
// font allocates nothing.
#pragma once

#include <stdint.h>

namespace nptui {

template <class G, class Enable = void>
struct FontOps {
  static constexpr bool kCached = false;
  // Build the font's glyph table now (while big blocks are still free). Nothing to do here.
  static void prepare(const uint8_t* /*font*/) {}
  static void use(G& g, const uint8_t* font) { g.loadFont(font); }
  // Back to the library's built-in font (after a one-off drawText on the panel).
  static void done(G& g) { g.unloadFont(); }
  // Heap bytes the shared tables take (0: none are shared).
  static uint32_t bytes() { return 0; }
};

}  // namespace nptui
