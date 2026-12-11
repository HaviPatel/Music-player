// LgfxFonts.h — shared, built-once fonts for NowPlayingUI on LovyanGFX (see FontOps.h).
// Include it after <LovyanGFX.hpp> and before the UI is declared, e.g. at the end of the
// sketch's display header:
//
//   #include <LovyanGFX.hpp>
//   ...
//   #include <ui/LgfxFonts.h>
//
// Without it the UI still works, with LovyanGFX's own loadFont() on every font switch.
#pragma once

#include <type_traits>

#include "FontOps.h"

namespace nptui {

// Up to kSlots fonts, each loaded once into its own lgfx::VLWfont (glyph table on the heap,
// glyph bitmaps read straight from flash) and kept for good.
class LgfxFontCache {
 public:
  static constexpr int kSlots = 8;

  // The loaded font for this VLW array, or nullptr if its table doesn't fit (the caller falls
  // back to loadFont()); a failed font is tried again next time.
  static lgfx::VLWfont* get(const uint8_t* vlw) {
    if (vlw == nullptr) return nullptr;
    Slot* s = slots();
    for (int i = 0; i < kSlots; ++i)
      if (s[i].vlw == vlw) return &s[i].font;
    for (int i = 0; i < kSlots; ++i) {
      if (s[i].vlw != nullptr) continue;
      s[i].data.set(vlw);
      if (!s[i].font.loadFont(&s[i].data)) {
        s[i].font.unloadFont();  // (frees whatever part of the table it got)
        return nullptr;
      }
      s[i].vlw = vlw;
      s[i].bytes = static_cast<uint32_t>(s[i].font.gCount) * 9u;
      return &s[i].font;
    }
    return nullptr;
  }
  static uint32_t bytes() {
    uint32_t n = 0;
    const Slot* s = slots();
    for (int i = 0; i < kSlots; ++i) n += s[i].bytes;
    return n;
  }

 private:
  struct Slot {
    const uint8_t* vlw = nullptr;
    lgfx::PointerWrapper data;
    lgfx::VLWfont font;
    uint32_t bytes = 0;
  };
  static Slot* slots() {
    static Slot s[kSlots];
    return s;
  }
};

template <class G>
struct FontOps<G, typename std::enable_if<std::is_base_of<lgfx::LGFXBase, G>::value>::type> {
  static constexpr bool kCached = true;
  static void prepare(const uint8_t* font) { LgfxFontCache::get(font); }
  static void use(G& g, const uint8_t* font) {
    lgfx::VLWfont* f = LgfxFontCache::get(font);
    if (f != nullptr) {
      g.setFont(f);  // (drops a font loadFont() gave this sprite, if any)
    } else {
      g.loadFont(font);
    }
  }
  static void done(G& g) { g.setFont(&lgfx::fonts::Font0); }
  static uint32_t bytes() { return LgfxFontCache::bytes(); }
};

}  // namespace nptui
