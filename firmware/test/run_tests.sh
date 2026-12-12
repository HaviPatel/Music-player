#!/usr/bin/env bash
# Host-side unit tests for the portable MusicLink protocol layer.
#
#   firmware/test/run_tests.sh            # build + run (exit != 0 on failure)
#   CXX=clang++ firmware/test/run_tests.sh
#
# Test vectors are generated from docs/protocol-vectors.json on every run.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
SRC="$ROOT/firmware/MusicLink/src"
OUT="${MUSICLINK_TEST_OUT:-$HERE/bin}"
CXX="${CXX:-g++}"

mkdir -p "$OUT"
python3 "$HERE/gen_vectors.py" "$ROOT/docs/protocol-vectors.json" "$OUT/vectors.h"

FLAGS=(-std=c++17 -Wall -Wextra -Werror -Wshadow -pedantic -g -O1
       -fsanitize=address,undefined -fno-sanitize-recover=all -fno-omit-frame-pointer)

echo "== compiling with $CXX ${FLAGS[*]}"
"$CXX" "${FLAGS[@]}" -I"$SRC" -I"$OUT" \
  "$HERE/test_protocol.cpp" "$SRC/MusicLinkProtocol.cpp" "$SRC/MusicLinkShows.cpp" -o "$OUT/test_protocol"

echo "== running"
ASAN_OPTIONS="detect_leaks=1:abort_on_error=1" UBSAN_OPTIONS="print_stacktrace=1" "$OUT/test_protocol"

echo "== eyes: the generated shape data matches Eyes.h's builder"
CXX="$CXX" bash "$ROOT/firmware/tools/eyes-preview/gen_shapes.sh" --check

echo "== sketches: Music player keeps Album, Lyrics and Eyes"
for ino in "$ROOT/firmware/MusicLink/examples/NowPlayingC3/NowPlayingC3.ino" "$ROOT/firmware/MusicLink/examples/NowPlayingTFT/NowPlayingTFT.ino"; do
  if ! grep -qE '^[[:space:]]*app\.enableEyes\(\);' "$ino"; then
    echo "FAIL: $(basename "$ino") doesn't call app.enableEyes(): Eyes would vanish from the display" >&2
    exit 1
  fi
done
echo "Eyes switched on in both sketches"
