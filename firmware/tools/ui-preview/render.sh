#!/usr/bin/env bash
# Renders the NowPlayingDisplay UI on the PC for all five display presets.
#
#   firmware/tools/ui-preview/render.sh [outdir]
#
# Needs g++, python3 and ImageMagick (convert, montage). Uses the LovyanGFX checkout that
# firmware/scripts/ci-build.sh installs (override with LOVYANGFX_DIR). Writes one sheet per
# layout plus preview.png (playing / paused / waiting rows) into outdir
# (default firmware/build/ui-preview). UPDATE_README_IMAGE=1 also copies preview.png to
# firmware/MusicLink/extras/preview/.
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
FW="$(cd "$HERE/../.." && pwd)"
LGFX="${LOVYANGFX_DIR:-$FW/build/ci/sketchbook/libraries/LovyanGFX}/src"
OUT="${1:-$FW/build/ui-preview}"
OBJ="$OUT/obj"
[[ -f "$LGFX/LovyanGFX.hpp" ]] || { echo "LovyanGFX not found at $LGFX (run ci-build.sh or set LOVYANGFX_DIR)" >&2; exit 1; }
mkdir -p "$OBJ" "$OUT/art" "$OUT/frames"

# LovyanGFX for the PC (Linux framebuffer platform: no display needed, sprites only).
if [[ ! -f "$OBJ/lgfx_v1.o" ]]; then
  echo "building LovyanGFX for the host (once)..."
  g++ -std=c++17 -O1 -w -DLGFX_LINUX_FB -I"$LGFX" -c "$LGFX/lgfx/v1/lgfx_v1.cpp" -o "$OBJ/lgfx_v1.o"
  for f in tjpgd pngle qoi miniz qrcode; do gcc -O1 -w -I"$LGFX" -c "$LGFX/lgfx/utility/lgfx_$f.c" -o "$OBJ/$f.o"; done
  gcc -O0 -w -I"$LGFX" -c "$LGFX/lgfx/Fonts/IPA/lgfx_font_japan.c" -o "$OBJ/ipa.o"
fi
# lgfx_v1.cpp references every efont table; the UI never uses them, so they stay unresolved.
g++ -std=c++17 -O1 -Wall -Wextra -DLGFX_LINUX_FB -I"$HERE" -I"$LGFX" -I"$FW/MusicLink/src" \
  -I"$FW/MusicLink/examples/NowPlayingDisplay" "$HERE/render_ui.cpp" "$FW/MusicLink/src/MusicLinkProtocol.cpp" \
  "$OBJ"/*.o -lpthread -Wl,--unresolved-symbols=ignore-in-object-files -o "$OUT/render_ui" 2>&1 | { grep -v "$LGFX" || true; }

LAYOUTS=("240 240 0 1-st7789-240x240" "240 320 0 2-st7789-240x320" "320 240 0 3-ili9341-320x240"
         "240 240 1 4-gc9a01-round" "320 170 0 5-t-display-s3")
for l in "${LAYOUTS[@]}"; do
  set -- $l
  S="$("$OUT/render_ui" "$1" "$2" "$3" x - | sed 's/.*art=//')"
  C=$((S / 2))
  # synthetic baseline-JPEG covers at exactly the requested size (as the phone sends them)
  convert -size ${S}x${S} radial-gradient:'#ff5a4e'-'#3b0306' -fill '#120002' \
    -draw "circle $C,$((S * 3 / 4)) $C,$((S / 2 + S / 12))" -fill '#ffd0c0' \
    -draw "circle $((S * 3 / 4)),$((S / 4)) $((S * 3 / 4 + S / 20)),$((S / 4))" -interlace none -quality 85 "$OUT/art/red_$S.jpg"
  convert -size ${S}x${S} -seed 7 plasma:'#10d3c3'-'#123b7a' -blur 0x3 -interlace none -quality 85 "$OUT/art/teal_$S.jpg"
  convert -size ${S}x${S} gradient:'#ffe259'-'#ffa751' -stroke '#fff7d6' -strokewidth 2 \
    -draw "line 0,$((S / 3)) $S,$((S / 4))" -draw "line 0,$((S * 2 / 3)) $S,$((S / 2))" -interlace none -quality 85 "$OUT/art/yellow_$S.jpg"
  "$OUT/render_ui" "$1" "$2" "$3" "$OUT/frames/$4" "$OUT/art"
  montage "$OUT/frames/$4"_*.ppm -tile x1 -geometry +6+6 -background '#9a9a9a' "$OUT/sheet-$4.png"
done
montage "$OUT"/frames/*_3playing.ppm "$OUT"/frames/*_4paused.ppm "$OUT"/frames/*_1waiting.ppm \
  -tile 5x3 -geometry +8+8 -background '#9a9a9a' "$OUT/preview.png"
echo "wrote $OUT/preview.png and $OUT/sheet-*.png"
if [[ "${UPDATE_README_IMAGE:-0}" == "1" ]]; then
  cp "$OUT/preview.png" "$FW/MusicLink/extras/preview/preview.png"
  echo "updated firmware/MusicLink/extras/preview/preview.png"
fi
