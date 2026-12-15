#!/usr/bin/env bash
# Puts the depth model for 3D covers (Depth Anything V2 Small, int8 ONNX, Apache-2.0) where the app
# build picks it up: android/app/src/main/assets/depth/depth_anything_v2_vits_int8.onnx (~27 MB, not
# in git). A pinned revision, checked by SHA-256. CI runs this before building; run it once before a
# local build (without it the app still builds and runs: covers just drift flat).
#
#   bash tools/depth-covers/fetch_model.sh [destination file]
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
DEST="${1:-$ROOT/android/app/src/main/assets/depth/depth_anything_v2_vits_int8.onnx}"
REVISION="4472b7362082ad9968fee890ca0f1e5aca36b93d"   # onnx-community/depth-anything-v2-small
URL="https://huggingface.co/onnx-community/depth-anything-v2-small/resolve/$REVISION/onnx/model_int8.onnx"
SHA256="01aa7a23de3f4a0ee1a2bb9997e6918104c85a9f95dea46d27b9b3fb0c6b9001"

check() { [ -s "$1" ] && echo "$SHA256  $1" | sha256sum -c --status; }
if check "$DEST"; then echo "depth model: already there"; exit 0; fi
mkdir -p "$(dirname "$DEST")"
curl -fsSL --retry 3 --retry-delay 5 -o "$DEST.part" "$URL"
if ! check "$DEST.part"; then
  rm -f "$DEST.part"
  echo "depth model: checksum mismatch" >&2
  exit 1
fi
mv "$DEST.part" "$DEST"
echo "depth model: $DEST"
