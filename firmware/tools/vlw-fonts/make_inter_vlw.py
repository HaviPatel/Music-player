#!/usr/bin/env python3
"""Generates TFT_eSPI / LovyanGFX smooth fonts (.vlw format, as PROGMEM arrays) from the Inter TTFs.

    pip install freetype-py
    python3 firmware/tools/vlw-fonts/make_inter_vlw.py            # writes the header below

Output: firmware/MusicLink/src/ui/InterFonts.h

The VLW layout is what TFT_eSPI's Smooth_font.cpp reads (all integers big-endian int32):
    header : glyphCount, version(11), size, 0, ascent, descent
    glyphs : glyphCount x [unicode, height, width, xAdvance, dY (bitmap top above baseline),
                           dX (bitmap left of cursor), 0], sorted by code point
    bitmaps: width*height bytes of 8-bit coverage per glyph, in glyph order
TFT_eSPI never raises `ascent` from the glyph metrics (that code is commented out), so the
header ascent is the tallest glyph in the set: accented capitals are never clipped.

Inter: Copyright (c) 2016 The Inter Project Authors, SIL Open Font License 1.1
(android/app/src/main/assets/licenses/Inter-OFL.txt, copied next to InterFonts.h).
"""
import os
import sys

import freetype

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, "..", "..", ".."))
TTF_DIR = os.path.join(ROOT, "android", "app", "src", "main", "res", "font")
OUT = os.path.join(ROOT, "firmware", "MusicLink", "src", "ui", "InterFonts.h")


def rng(a, b):
    return list(range(a, b + 1))


# Text glyphs: ASCII, Latin-1, Latin Extended-A, Romanian comma letters, Greek, Cyrillic and
# the typographic punctuation that shows up in song titles. (0x20 is never drawn from a VLW
# font by TFT_eSPI; 0xAD soft hyphen and U+0149 are not in Inter / not wanted.)
TEXT_SET = (
    rng(0x21, 0x7E)
    + [c for c in rng(0xA1, 0xFF) if c != 0xAD]
    + [c for c in rng(0x100, 0x17F) if c != 0x149]
    + rng(0x218, 0x21B)
    + [0x386] + rng(0x388, 0x38A) + [0x38C] + rng(0x38E, 0x3A1) + rng(0x3A3, 0x3CE)  # Greek
    + rng(0x400, 0x45F) + [0x490, 0x491]  # Cyrillic (Russian, Ukrainian, Serbian, ...)
    + [0x2013, 0x2014, 0x2018, 0x2019, 0x201A, 0x201C, 0x201D, 0x201E, 0x2020, 0x2022, 0x2026,
       0x2030, 0x2039, 0x203A, 0x20AC, 0x2122, 0x2212, 0x266A]
)
# Poster lyrics (full-screen lyrics mode): big bold sizes only carry what most lyrics use; rows
# with other characters fall back to a smaller size (28 has Latin-1, SemiBold 20 everything).
POSTER_PUNCT = [0x2013, 0x2014, 0x2018, 0x2019, 0x201C, 0x201D, 0x2022, 0x2026, 0x266A]
POSTER_ASCII = rng(0x21, 0x7E) + POSTER_PUNCT
POSTER_LATIN1 = rng(0x21, 0x7E) + [c for c in rng(0xA1, 0xFF) if c != 0xAD] + POSTER_PUNCT

FONTS = [
    # C name, TTF, pixel size, code points, prefer tabular figures
    ("InterBold48", "inter_bold.ttf", 48, POSTER_ASCII, False),
    ("InterBold36", "inter_bold.ttf", 36, POSTER_ASCII, False),
    ("InterBold28", "inter_bold.ttf", 28, POSTER_LATIN1, False),
    ("InterSemiBold20", "inter_semibold.ttf", 20, TEXT_SET, False),
    ("InterRegular16", "inter_regular.ttf", 16, TEXT_SET, False),
    # For a clock (not used by NowPlayingTFT v2, which shows no times): tabular digits don't wobble.
    # ("InterMedium14Time", "inter_medium.ttf", 14, rng(0x30, 0x3A) + [0x2D], True),
]

TABULAR = {0x30 + i: n + b".tf" for i, n in enumerate(
    [b"zero", b"one", b"two", b"three", b"four", b"five", b"six", b"seven", b"eight", b"nine"])}
TABULAR[0x3A] = b"colon.tf"


def be32(v):
    return (v & 0xFFFFFFFF).to_bytes(4, "big")


def render(ttf, px, codepoints, tabular):
    face = freetype.Face(os.path.join(TTF_DIR, ttf))
    face.set_pixel_sizes(0, px)
    flags = freetype.FT_LOAD_RENDER | freetype.FT_LOAD_TARGET_LIGHT
    glyphs, missing = [], []
    for cp in sorted(set(codepoints)):
        index = face.get_char_index(cp)
        if tabular and cp in TABULAR and face.get_name_index(TABULAR[cp]):
            index = face.get_name_index(TABULAR[cp])
        if index == 0:
            missing.append(cp)
            continue
        face.load_glyph(index, flags)
        g = face.glyph
        bm = g.bitmap
        w, h, pitch = bm.width, bm.rows, bm.pitch
        data = bytes(bm.buffer[r * pitch + c] for r in range(h) for c in range(w))
        adv = (g.advance.x + 32) >> 6
        assert w < 256 and h < 256 and adv < 256 and -128 <= g.bitmap_left < 128, cp
        glyphs.append((cp, h, w, adv, g.bitmap_top, g.bitmap_left, data))
    ascent = max(g[4] for g in glyphs)
    descent = max(g[1] - g[4] for g in glyphs)
    out = bytearray()
    out += be32(len(glyphs)) + be32(11) + be32(px) + be32(0) + be32(ascent) + be32(descent)
    for cp, h, w, adv, dy, dx, _ in glyphs:
        out += be32(cp) + be32(h) + be32(w) + be32(adv) + be32(dy) + be32(dx) + be32(0)
    for g in glyphs:
        out += g[6]
    return bytes(out), len(glyphs), ascent, descent, missing


def c_array(name, data):
    lines = []
    for i in range(0, len(data), 40):
        lines.append("  " + ",".join(str(b) for b in data[i:i + 40]) + ",")
    return f"static const uint8_t {name}[] PROGMEM = {{\n" + "\n".join(lines) + "\n};\n"


def main():
    parts = [
        "// GENERATED by firmware/tools/vlw-fonts/make_inter_vlw.py -- do not edit.\n",
        "// Smooth fonts (VLW, for TFT_eSPI and LovyanGFX loadFont) made from Inter (https://rsms.me/inter/).\n",
        "// Inter: Copyright (c) 2016 The Inter Project Authors. SIL Open Font License 1.1,\n",
        "// see Inter-OFL.txt in this folder.\n",
        "#pragma once\n#include <Arduino.h>\n\n",
    ]
    total = 0
    for name, ttf, px, cps, tab in FONTS:
        data, n, asc, desc, missing = render(ttf, px, cps, tab)
        total += len(data)
        parts.append(f"// {name}: {ttf} {px}px, {n} glyphs, ascent {asc}, descent {desc}, {len(data)} bytes"
                     + (f"; not in font: {', '.join(hex(c) for c in missing)}" if missing else "") + "\n")
        parts.append(c_array(name, data) + "\n")
        print(f"{name}: {n} glyphs, ascent {asc}, descent {desc}, {len(data)} bytes", file=sys.stderr)
    parts.append(f"// total font data: {total} bytes\n")
    with open(OUT, "w", encoding="ascii") as f:
        f.write("".join(parts))
    print(f"wrote {os.path.relpath(OUT, ROOT)} ({total} bytes of font data)", file=sys.stderr)


if __name__ == "__main__":
    main()
