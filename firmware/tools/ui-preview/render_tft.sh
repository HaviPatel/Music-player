#!/usr/bin/env bash
# Renders the shared NowPlayingTFT / NowPlayingC3 UI (Inter fonts) on the PC: portrait 240x320 and
# landscape (rotated at run time, lyrics beside the cover) and full-screen lyrics mode.
#
#   firmware/tools/ui-preview/render_tft.sh [outdir]
#
# Needs g++ and ImageMagick (convert, montage). Uses the JPEGDEC checkout that
# firmware/scripts/ci-build.sh installs (override with JPEGDEC_DIR). TFT_eSPI itself is not
# needed: tft/TFT_eSPI.h stands in for it (its smooth-font code mirrors TFT_eSPI 2.5.43).
# UPDATE_README_IMAGE=1 copies the portrait sheet to firmware/MusicLink/extras/preview/tft-preview.png.
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
FW="$(cd "$HERE/../.." && pwd)"
JPEGDEC="${JPEGDEC_DIR:-$FW/build/ci/sketchbook/libraries/JPEGDEC}/src"
OUT="${1:-$FW/build/ui-preview-tft}"
[[ -f "$JPEGDEC/JPEGDEC.h" ]] || { echo "JPEGDEC not found at $JPEGDEC (run ci-build.sh or set JPEGDEC_DIR)" >&2; exit 1; }
mkdir -p "$OUT/art" "$OUT/frames"

rm -f "$OUT/render_c3" "$OUT/render_tft"
g++ -std=c++17 -O1 -Wall -Wextra -D__LINUX__ -DNO_SIMD -I"$HERE/tft" -I"$HERE" -I"$JPEGDEC" -I"$FW/MusicLink/src" \
  -I"$FW/MusicLink/examples/NowPlayingTFT" "$HERE/render_tft.cpp" "$JPEGDEC/JPEGDEC.cpp" \
  "$FW/MusicLink/src/MusicLinkProtocol.cpp" -o "$OUT/render_tft" 2>&1 | grep -v "$JPEGDEC" || true

for l in "240 320 portrait" "240 320 landscape" "240 320 lyrics"; do
  set -- $l
  S="$("$OUT/render_tft" "$1" "$2" x - | sed 's/.*art=//')"
  C=$((S / 2))
  convert -size ${S}x${S} radial-gradient:'#ff5a4e'-'#3b0306' -fill '#120002' \
    -draw "circle $C,$((S * 3 / 4)) $C,$((S / 2 + S / 12))" -fill '#ffd0c0' \
    -draw "circle $((S * 3 / 4)),$((S / 4)) $((S * 3 / 4 + S / 20)),$((S / 4))" -interlace none -quality 85 "$OUT/art/red_$S.jpg"
  convert -size ${S}x${S} -seed 7 plasma:'#10d3c3'-'#123b7a' -blur 0x3 -interlace none -quality 85 "$OUT/art/teal_$S.jpg"
  convert -size ${S}x${S} gradient:'#ffe259'-'#ffa751' -stroke '#fff7d6' -strokewidth 2 \
    -draw "line 0,$((S / 3)) $S,$((S / 4))" -draw "line 0,$((S * 2 / 3)) $S,$((S / 2))" -interlace none -quality 85 "$OUT/art/yellow_$S.jpg"
  "$OUT/render_tft" "$1" "$2" "$OUT/frames/$3" "$OUT/art" "$3"
  montage $(ls -v "$OUT/frames/$3"_*.ppm) -tile x2 -geometry +8+8 -background '#9a9a9a' "$OUT/tft-$3.png"
  if [[ "$3" == portrait ]]; then  # the three main screens, for the README
    montage "$OUT/frames/$3"_2playing.ppm "$OUT/frames/$3"_4paused.ppm "$OUT/frames/$3"_1waiting.ppm \
      -tile x1 -geometry +8+8 -background '#9a9a9a' "$OUT/tft-$3-main.png"
  fi
done
echo "wrote $OUT/tft-portrait*.png and $OUT/tft-landscape*.png"
if [[ "${UPDATE_README_IMAGE:-0}" == "1" ]]; then
  cp "$OUT/tft-portrait-main.png" "$FW/MusicLink/extras/preview/tft-preview.png"
  # NowPlayingC3 (ST7789 240x320) runs the same UI code at the same size
  cp "$OUT/tft-portrait-main.png" "$FW/MusicLink/extras/preview/c3-preview.png"
  cp "$OUT/tft-landscape.png" "$FW/MusicLink/extras/preview/landscape-lyrics-preview.png"
  cp "$OUT/tft-lyrics.png" "$FW/MusicLink/extras/preview/lyrics-preview.png"
  echo "updated firmware/MusicLink/extras/preview/tft-preview.png and c3-preview.png"
fi
