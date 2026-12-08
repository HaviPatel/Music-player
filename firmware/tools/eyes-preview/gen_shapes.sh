#!/usr/bin/env bash
# Regenerates firmware/MusicLink/src/ui/EyesShapes.h from Eyes.h's shape builder (gen_shapes.cpp).
#   gen_shapes.sh           write it
#   gen_shapes.sh --check   exit 1 if the committed header differs from what the builder makes
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
FW="$(cd "$HERE/../.." && pwd)"
HDR="$FW/MusicLink/src/ui/EyesShapes.h"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
"${CXX:-g++}" -std=c++17 -O1 -Wall -Wextra -Werror -I"$FW/MusicLink/src" "$HERE/gen_shapes.cpp" -o "$TMP/gen_shapes"
"$TMP/gen_shapes" > "$TMP/EyesShapes.h"
if [[ "${1:-}" == "--check" ]]; then
  if ! diff -q "$HDR" "$TMP/EyesShapes.h" >/dev/null; then
    echo "EyesShapes.h is out of date: run bash firmware/tools/eyes-preview/gen_shapes.sh" >&2
    diff "$HDR" "$TMP/EyesShapes.h" | head -20 >&2
    exit 1
  fi
  echo "EyesShapes.h is up to date"
else
  cp "$TMP/EyesShapes.h" "$HDR"
  echo "wrote $HDR"
fi
