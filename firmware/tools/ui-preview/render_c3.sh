#!/usr/bin/env bash
# Renders the shared NowPlayingUI with the REAL LovyanGFX (the NowPlayingC3 drawing path): stills
# of every view plus animated GIFs of the lyrics transitions.
#
#   firmware/tools/ui-preview/render_c3.sh [outdir]
#
# Needs g++ and ImageMagick (convert, montage). Uses the LovyanGFX and JPEGDEC checkouts that
# firmware/scripts/ci-build.sh installs (override with LOVYANGFX_DIR / JPEGDEC_DIR). LovyanGFX is
# built for the host (LGFX_LINUX_FB platform, sprites only: the "screen" is a 240x320 LGFX_Sprite).
# UPDATE_README_IMAGE=1 copies the sheets to firmware/MusicLink/extras/preview/.
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
FW="$(cd "$HERE/../.." && pwd)"
JPEGDEC="${JPEGDEC_DIR:-$FW/build/ci/sketchbook/libraries/JPEGDEC}/src"
LGFX="${LOVYANGFX_DIR:-$FW/build/ci/sketchbook/libraries/LovyanGFX}/src"
OUT="${1:-$FW/build/ui-preview-c3}"
[[ -f "$JPEGDEC/JPEGDEC.h" ]] || { echo "JPEGDEC not found at $JPEGDEC (run ci-build.sh or set JPEGDEC_DIR)" >&2; exit 1; }
[[ -f "$LGFX/LovyanGFX.hpp" ]] || { echo "LovyanGFX not found at $LGFX (run ci-build.sh or set LOVYANGFX_DIR)" >&2; exit 1; }
mkdir -p "$OUT/art" "$OUT/frames" "$OUT/obj"

# LovyanGFX: its portable sources once (slow), cached in $OUT/obj.
mapfile -t LGFX_C < <(find "$LGFX/lgfx/utility" "$LGFX/lgfx/Fonts" -name '*.c' | sort)
LGFX_SRC=("$LGFX/lgfx/v1/lgfx_v1.cpp" "${LGFX_C[@]}")
OBJS=()
for src in "${LGFX_SRC[@]}"; do
  o="$OUT/obj/$(basename "$src").o"
  if [[ ! -f "$o" || "$src" -nt "$o" ]]; then
    if [[ "$src" == *.c ]]; then gcc -O1 -w -DLGFX_LINUX_FB -I"$LGFX" -c "$src" -o "$o"
    else g++ -std=c++17 -O1 -w -DLGFX_LINUX_FB -I"$LGFX" -c "$src" -o "$o"; fi
  fi
  OBJS+=("$o")
done
rm -f "$OUT/render_c3" "$OUT/render_tft"
g++ -std=c++17 -O1 -Wall -Wextra -D__LINUX__ -DNO_SIMD -DRENDER_LGFX -DLGFX_LINUX_FB -I"$HERE" -I"$LGFX" -I"$JPEGDEC" \
  -I"$FW/MusicLink/src" -I"$FW/MusicLink/examples/NowPlayingC3" "$HERE/render_tft.cpp" "$JPEGDEC/JPEGDEC.cpp" \
  "$FW/MusicLink/src/MusicLinkProtocol.cpp" "${OBJS[@]}" -o "$OUT/render_c3" 2>&1 | { grep -v -e "$JPEGDEC" -e "$LGFX" || true; }

"$OUT/render_c3" 240 320 x - copycheck  # the cover copy still counts while lent (1.6.0 bug)
S="$("$OUT/render_c3" 240 320 x - | sed 's/.*art=//')"
C=$((S / 2))
convert -size ${S}x${S} radial-gradient:'#ff5a4e'-'#3b0306' -fill '#120002' \
  -draw "circle $C,$((S * 3 / 4)) $C,$((S / 2 + S / 12))" -fill '#ffd0c0' \
  -draw "circle $((S * 3 / 4)),$((S / 4)) $((S * 3 / 4 + S / 20)),$((S / 4))" -interlace none -quality 85 "$OUT/art/red_$S.jpg"
convert -size ${S}x${S} -seed 7 plasma:'#10d3c3'-'#123b7a' -blur 0x3 -interlace none -quality 85 "$OUT/art/teal_$S.jpg"
convert -size ${S}x${S} gradient:'#ffe259'-'#ffa751' -stroke '#fff7d6' -strokewidth 2 \
  -draw "line 0,$((S / 3)) $S,$((S / 4))" -draw "line 0,$((S * 2 / 3)) $S,$((S / 2))" -interlace none -quality 85 "$OUT/art/yellow_$S.jpg"

rm -f "$OUT/frames/"*.ppm
for v in portrait landscape lyrics anim-lyrics anim-landscape; do
  "$OUT/render_c3" 240 320 "$OUT/frames/$v" "$OUT/art" "$v"
done
for v in portrait landscape lyrics; do
  mapfile -t frames < <(ls -v "$OUT/frames/$v"_*.ppm)
  montage "${frames[@]}" -tile x2 -geometry +8+8 -background '#9a9a9a' "$OUT/c3-$v.png"
done
for v in anim-lyrics anim-landscape; do  # frames are 1/30 s apart
  mapfile -t frames < <(ls -v "$OUT/frames/$v"_*.ppm)
  convert -delay 3.33 -loop 0 "${frames[@]}" -layers Optimize "$OUT/c3-$v.gif"
done
# 1.6.2 karaoke sweep across the phone's word pictures (checks itself: fails if the sweep is off)
"$OUT/render_c3" 240 320 "$OUT/frames/art-sweep" "$OUT/art" art-sweep
mapfile -t frames < <(ls -v "$OUT/frames/art-sweep"_*.ppm)
montage "${frames[@]}" -tile x1 -geometry +8+8 -background '#9a9a9a' "$OUT/c3-art-sweep.png"
echo "wrote $OUT/c3-{portrait,landscape,lyrics,art-sweep}.png and $OUT/c3-anim-{lyrics,landscape}.gif"
if [[ "${UPDATE_README_IMAGE:-0}" == "1" ]]; then
  P="$FW/MusicLink/extras/preview"
  montage "$OUT/frames/portrait"_2playing.ppm "$OUT/frames/portrait"_4paused.ppm "$OUT/frames/portrait"_1waiting.ppm \
    -tile x1 -geometry +8+8 -background '#9a9a9a' "$P/c3-preview.png"
  cp "$OUT/c3-lyrics.png" "$P/lyrics-preview.png"
  cp "$OUT/c3-landscape.png" "$P/landscape-lyrics-preview.png"
  cp "$OUT/c3-anim-lyrics.gif" "$P/lyrics-animation.gif"
  echo "updated $P/c3-preview.png, lyrics-preview.png, landscape-lyrics-preview.png, lyrics-animation.gif"
fi
