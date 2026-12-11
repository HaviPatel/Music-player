#!/usr/bin/env bash
# Renders the eyes preview with the real engine (firmware/MusicLink/src/ui/Eyes.h):
#   eyes-tour.mp4   every mood, 60 fps, 2x, with captions
#   eyes-tour.gif   the same at 50 fps, 1x
#   eyes-music.mp4  the display's Eyes mode with music (MusicDirector, a simulated phone), 60 fps
#   eyes-music.gif  the same at 50 fps, 1x
#   eyes-mood.mp4   one song following its energy map (v1.7 §15), 60 fps; eyes-mood.gif at 50 fps
#   eyes-moods.png  one still per mood
#
#   firmware/tools/eyes-preview/render.sh [outdir] [W H]     (default 240 x 320, the pocket display)
# Needs g++, ffmpeg and ImageMagick (montage).
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
FW="$(cd "$HERE/../.." && pwd)"
OUT="${1:-$FW/build/eyes-preview}"
W="${2:-240}"
H="${3:-320}"
FONT="${EYES_FONT:-/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf}"
mkdir -p "$OUT/sheet"
g++ -std=c++17 -O2 -Wall -Wextra -Wshadow -I"$FW/MusicLink/src" "$HERE/render_eyes.cpp" -o "$OUT/render_eyes"

# captions: one drawtext per tour step
captions() {  # which fontsize ypad
  local filters=""
  while read -r a b text; do
    filters+=",drawtext=fontfile=$FONT:text='$text':fontcolor=white:fontsize=$2:x=(w-tw)/2:y=h-$3:enable='gte(t,$a)*lt(t,$b)'"
  done < <("$OUT/render_eyes" "$W" "$H" 60 labels "$1")
  echo "$filters"
}

for which in tour music mood; do
  echo "== $which: mp4 (60 fps)"
  "$OUT/render_eyes" "$W" "$H" 60 "$which" 2>"$OUT/stats-$which.txt" |
    ffmpeg -loglevel error -y -f rawvideo -pix_fmt rgb24 -s "${W}x${H}" -r 60 -i - \
      -vf "scale=iw*2:ih*2:flags=neighbor,pad=iw:ih+84:0:0:color=0x101010$(captions "$which" 26 60)" \
      -c:v libx264 -preset slow -crf 16 -pix_fmt yuv420p -movflags +faststart "$OUT/eyes-$which.mp4"
  cat "$OUT/stats-$which.txt"
  echo "== $which: gif (50 fps)"
  "$OUT/render_eyes" "$W" "$H" 50 "$which" 2>/dev/null |
    ffmpeg -loglevel error -y -f rawvideo -pix_fmt rgb24 -s "${W}x${H}" -r 50 -i - \
      -vf "pad=iw:ih+40:0:0:color=0x101010$(captions "$which" 13 27),split[a][b];[a]palettegen=max_colors=160:stats_mode=full[p];[b][p]paletteuse=dither=bayer:bayer_scale=4" \
      "$OUT/eyes-$which.gif"
done

echo "== sheet"
rm -f "$OUT/sheet/"*.ppm
"$OUT/render_eyes" "$W" "$H" 60 sheet "$OUT/sheet"
args=()
for f in "$OUT/sheet/"*.ppm; do
  name="$(basename "$f" .ppm)"
  args+=(-label "${name#*_}" "$f")
done
montage "${args[@]}" -tile 8x -geometry +10+10 -background '#2a2a2a' -fill white -pointsize 14 -font "$FONT" "$OUT/eyes-moods.png"
ls -la "$OUT"/eyes-*
