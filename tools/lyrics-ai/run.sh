#!/usr/bin/env bash
# AI lyrics test: the app's real LyricsAi / LyricsAiClient code against the real Nemotron model,
# scored on cases.txt next to today's word lists and romanization (report in build/).
#
#   OPENROUTER_API_KEY=sk-or-... bash tools/lyrics-ai/run.sh            # free model, thinking off
#   bash tools/lyrics-ai/run.sh --key-file ~/or.key --paid --thinking  # other variants
#   bash tools/lyrics-ai/run.sh --offline                               # word lists only (no key)
#   ... --only "Khamosh"                                                # one song
#
# Needs a JDK (17+), curl + unzip. Downloads kotlinc (as tools/interop does) and ICU4J (what
# android.icu is) from Maven Central into build/ once. Never run in CI: it calls a paid-or-limited API.
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
BUILD="$HERE/build"
DEPS="$BUILD/deps"
INTEROP_DEPS="$ROOT/tools/interop/build/deps"
KOTLIN_VERSION="${KOTLIN_VERSION:-2.4.20}"
ICU_VERSION="77.1"
APP="$ROOT/android/app/src/main/java/com/havi/musiclink/core"
mkdir -p "$DEPS"

fetch() {  # $1 = destination, $2.. = candidate URLs
  local dest="$1"; shift
  for url in "$@"; do
    if curl -fsSL --retry 3 --retry-delay 5 -o "$dest.part" "$url"; then mv "$dest.part" "$dest"; return 0; fi
  done
  rm -f "$dest.part"; return 1
}

KOTLINC="${KOTLINC:-}"
if [ -z "$KOTLINC" ]; then
  if [ -x "$INTEROP_DEPS/kotlinc-$KOTLIN_VERSION/bin/kotlinc" ]; then
    KOTLINC="$INTEROP_DEPS/kotlinc-$KOTLIN_VERSION/bin/kotlinc"
  else
    if [ ! -x "$DEPS/kotlinc-$KOTLIN_VERSION/bin/kotlinc" ]; then
      fetch "$DEPS/kotlin-compiler.zip" \
        "https://github.com/JetBrains/kotlin/releases/download/v$KOTLIN_VERSION/kotlin-compiler-$KOTLIN_VERSION.zip"
      (cd "$DEPS" && rm -rf unzip.tmp && unzip -q kotlin-compiler.zip -d unzip.tmp \
        && mv unzip.tmp/kotlinc "kotlinc-$KOTLIN_VERSION" && rm -rf unzip.tmp kotlin-compiler.zip)
    fi
    KOTLINC="$DEPS/kotlinc-$KOTLIN_VERSION/bin/kotlinc"
  fi
fi
ICU="$DEPS/icu4j-$ICU_VERSION.jar"
if [ ! -s "$ICU" ]; then
  p="com/ibm/icu/icu4j/$ICU_VERSION/icu4j-$ICU_VERSION.jar"
  fetch "$ICU" "https://repo.maven.apache.org/maven2/$p" "https://repo1.maven.org/maven2/$p"
fi
STDLIB="$(dirname "$KOTLINC")/../lib/kotlin-stdlib.jar"

SRC=("$HERE/src/Eval.kt" "$APP"/protocol/{Lyrics,Codec,Protocol}.kt)
for f in LyricsAi LyricsAiClient LyricMoods UrduRoman Romanizer Scripts DeviceGlyphs MiniJson Lrc LrcLib; do
  SRC+=("$APP/lyrics/$f.kt")
done
JAR="$BUILD/lyrics-ai.jar"
newest=$( (ls -t "${SRC[@]}" "$JAR" 2>/dev/null || true) | head -1)
if [ ! -s "$JAR" ] || [ "$newest" != "$JAR" ]; then
  "$KOTLINC" -nowarn -jvm-target 17 -cp "$ICU" -d "$JAR" "${SRC[@]}" 2>&1 | grep -v "^Picked up\|^warning" || true
fi
cd "$ROOT"
java -cp "$JAR:$ICU:$STDLIB" EvalKt "$@" 2> >(grep -v "^Picked up" >&2)
