#!/usr/bin/env bash
# 3D covers check: test covers -> the app's DepthMap code + the real depth model (ONNX Runtime for
# the JVM, same Java API as on Android) -> depth maps -> the app's real shader (res/raw/live_cover.agsl)
# rendered with Skia -> build/live-covers.mp4. A shader that doesn't compile fails here, not on a phone.
#
#   bash tools/depth-covers/run.sh
# Needs a JDK 17+, curl, unzip, ffmpeg and Python 3 with numpy, Pillow and skia-python
# (pip install numpy pillow skia-python; skia-python needs libEGL/libGL on Linux).
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
BUILD="$HERE/build"
DEPS="$BUILD/deps"
KOTLIN_VERSION="${KOTLIN_VERSION:-2.4.20}"
ORT_VERSION="1.32.0"   # = android/gradle/libs.versions.toml onnxruntime
PY="${PYTHON:-python3}"
mkdir -p "$DEPS" "$BUILD/covers"

fetch() {
  local dest="$1"; shift
  for url in "$@"; do
    if curl -fsSL --retry 3 --retry-delay 5 -o "$dest.part" "$url"; then mv "$dest.part" "$dest"; return 0; fi
  done
  rm -f "$dest.part"; return 1
}

KOTLINC="${KOTLINC:-}"
if [ -z "$KOTLINC" ]; then
  if [ -x "$ROOT/tools/interop/build/deps/kotlinc-$KOTLIN_VERSION/bin/kotlinc" ]; then
    KOTLINC="$ROOT/tools/interop/build/deps/kotlinc-$KOTLIN_VERSION/bin/kotlinc"
  else
    if [ ! -x "$DEPS/kotlinc-$KOTLIN_VERSION/bin/kotlinc" ]; then
      fetch "$DEPS/kotlin-compiler.zip" "https://github.com/JetBrains/kotlin/releases/download/v$KOTLIN_VERSION/kotlin-compiler-$KOTLIN_VERSION.zip"
      (cd "$DEPS" && rm -rf unzip.tmp && unzip -q kotlin-compiler.zip -d unzip.tmp \
        && mv unzip.tmp/kotlinc "kotlinc-$KOTLIN_VERSION" && rm -rf unzip.tmp kotlin-compiler.zip)
    fi
    KOTLINC="$DEPS/kotlinc-$KOTLIN_VERSION/bin/kotlinc"
  fi
fi
ORT="$DEPS/onnxruntime-$ORT_VERSION.jar"
if [ ! -s "$ORT" ]; then
  p="com/microsoft/onnxruntime/onnxruntime/$ORT_VERSION/onnxruntime-$ORT_VERSION.jar"
  fetch "$ORT" "https://repo.maven.apache.org/maven2/$p" "https://repo1.maven.org/maven2/$p"
fi
MODEL="$BUILD/depth_anything_v2_vits_int8.onnx"
bash "$HERE/fetch_model.sh" "$MODEL"

"$PY" "$HERE/make_covers.py" "$BUILD/covers" >/dev/null
APP="$ROOT/android/app/src/main/java/com/havi/musiclink/core"
"$KOTLINC" -nowarn -jvm-target 17 -cp "$ORT" -d "$BUILD/depth.jar" "$HERE/src/Depth.kt" "$APP/art/DepthMap.kt" 2>&1 \
  | { grep -v "^Picked up\|^warning" || true; }
STDLIB="$(dirname "$KOTLINC")/../lib/kotlin-stdlib.jar"
java -cp "$BUILD/depth.jar:$ORT:$STDLIB" DepthKt "$MODEL" "$BUILD"/covers/{landscape,product,graphic}.png 2>&1 \
  | { grep -v "^Picked up" || true; }
"$PY" "$HERE/preview.py" "$BUILD/covers" "$BUILD/live-covers.mp4"
