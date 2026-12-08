#!/usr/bin/env bash
# Today's full-screen lyrics (the real NowPlayingUI) next to the LyricsV2 prototype, same lines and
# timing, real LovyanGFX + Inter fonts on the host, with a "screen link busy" meter (SPI at 27 MHz):
#   lyrics-v2.mp4, lyrics-v2-sheet.png, costs.txt (pixels sent per frame: today, v2, v2 stencil bytes)
#
#   firmware/tools/lyrics-preview/render.sh [outdir]
# Needs g++, ffmpeg, Python 3 with Pillow + NumPy, and the LovyanGFX / JPEGDEC checkouts that
# firmware/scripts/ci-build.sh installs (override with LOVYANGFX_DIR / JPEGDEC_DIR).
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
FW="$(cd "$HERE/../.." && pwd)"
JPEGDEC="${JPEGDEC_DIR:-$FW/build/ci/sketchbook/libraries/JPEGDEC}/src"
LGFX="${LOVYANGFX_DIR:-$FW/build/ci/sketchbook/libraries/LovyanGFX}/src"
OUT="${1:-$FW/build/lyrics-preview}"
PY="${PYTHON:-python3}"
mkdir -p "$OUT/obj"
mapfile -t LGFX_C < <(find "$LGFX/lgfx/utility" "$LGFX/lgfx/Fonts" -name '*.c' | sort)
OBJS=()
for src in "$LGFX/lgfx/v1/lgfx_v1.cpp" "${LGFX_C[@]}"; do
  o="$OUT/obj/$(basename "$src").o"
  if [[ ! -f "$o" || "$src" -nt "$o" ]]; then
    if [[ "$src" == *.c ]]; then gcc -O1 -w -DLGFX_LINUX_FB -I"$LGFX" -c "$src" -o "$o"
    else g++ -std=c++17 -O1 -w -DLGFX_LINUX_FB -I"$LGFX" -c "$src" -o "$o"; fi
  fi
  OBJS+=("$o")
done
g++ -std=c++17 -O2 -Wall -Wextra -D__LINUX__ -DNO_SIMD -DRENDER_LGFX -DLGFX_LINUX_FB -I"$FW/tools/ui-preview" -I"$LGFX" \
  -I"$JPEGDEC" -I"$FW/MusicLink/src" -I"$FW/MusicLink/examples/NowPlayingC3" -I"$HERE" "$HERE/render_lyrics.cpp" \
  "$JPEGDEC/JPEGDEC.cpp" "$FW/MusicLink/src/MusicLinkProtocol.cpp" "${OBJS[@]}" -o "$OUT/render_lyrics" 2>&1 |
  { grep -v -e "$JPEGDEC" -e "$LGFX" || true; }
"$OUT/render_lyrics" "$OUT/costs.txt" > /dev/null  # (the costs first: the composer reads them)
"$OUT/render_lyrics" /dev/null 2>/dev/null | "$PY" "$HERE/compose.py" "$OUT/costs.txt" "$OUT/lyrics-v2.mp4" "$OUT/lyrics-v2-sheet.png"
