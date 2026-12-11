#!/usr/bin/env bash
# Cross-language interop test: the Android app's real protocol/link code (Kotlin, JVM) against the
# ESP32 firmware's real protocol layer (C++, host build), packet by packet, in both directions.
#
#   bash tools/interop/run.sh               # build + run everything; exit != 0 on any failure
#   bash tools/interop/run.sh --fetch       # same, with the pinned kotlinc + coroutines (downloaded into build/deps once)
#   bash tools/interop/run.sh raw|engine|d2p|v11|v12|v16  # only one part of the Kotlin side (check.py still runs)
#
# Needs: g++ (or $CXX), python3, curl + unzip (for --fetch), a JDK (17+), kotlinc (2.x) and the
# kotlinx-coroutines-core-jvm and kotlinx-coroutines-test-jvm jars. See README.md for how they are found;
# with --fetch the pinned versions below are downloaded into build/deps and always used.
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
BUILD="${INTEROP_BUILD:-$HERE/build}"
OUT="$BUILD/out"
DEPS="$BUILD/deps"
CXX="${CXX:-g++}"
APP="$ROOT/android/app/src/main/java/com/havi/musiclink/core"
FW="$ROOT/firmware/MusicLink/src"
KOTLIN_VERSION="${KOTLIN_VERSION:-2.4.20}"
COROUTINES_VERSION="${COROUTINES_VERSION:-1.11.0}"

FETCH=0
PART=""
for a in "$@"; do
  case "$a" in
    --fetch) FETCH=1 ;;
    raw|engine|d2p|v11|v12|v16) PART="$a" ;;
    *) echo "usage: $0 [--fetch] [raw|engine|d2p|v11|v12|v16]" >&2; exit 2 ;;
  esac
done

die() { echo "interop: $*" >&2; exit 2; }
quiet_java() { grep -v '^Picked up JAVA_TOOL_OPTIONS' >&2; }  # this JVM env prints it on every start

mkdir -p "$BUILD" "$DEPS"

# ---------------------------------------------------------------------------------------------
# Toolchain
# ---------------------------------------------------------------------------------------------
fetch() {  # $1 = destination, $2.. = candidate URLs (first that works wins)
  local dest="$1"; shift
  local url
  for url in "$@"; do
    if curl -fsSL --retry 3 --retry-delay 5 -o "$dest.part" "$url"; then mv "$dest.part" "$dest"; return 0; fi
  done
  rm -f "$dest.part"
  return 1
}
if [ "$FETCH" = 1 ]; then
  # Maven Central only (never Google Maven); repo1 rate-limits some CI/proxy egress, so try both hosts.
  for art in kotlinx-coroutines-core-jvm kotlinx-coroutines-test-jvm; do
    f="$DEPS/$art-$COROUTINES_VERSION.jar"
    p="org/jetbrains/kotlinx/$art/$COROUTINES_VERSION/$art-$COROUTINES_VERSION.jar"
    [ -s "$f" ] || fetch "$f" "https://repo.maven.apache.org/maven2/$p" "https://repo1.maven.org/maven2/$p" || die "download of $art failed"
  done
  if [ ! -x "$DEPS/kotlinc-$KOTLIN_VERSION/bin/kotlinc" ]; then
    command -v unzip >/dev/null || die "unzip not found"
    fetch "$DEPS/kotlin-compiler.zip" \
      "https://github.com/JetBrains/kotlin/releases/download/v$KOTLIN_VERSION/kotlin-compiler-$KOTLIN_VERSION.zip" \
      || die "download of kotlinc $KOTLIN_VERSION failed"
    rm -rf "$DEPS/unzip.tmp" "$DEPS/kotlinc-$KOTLIN_VERSION"
    (cd "$DEPS" && unzip -q kotlin-compiler.zip -d unzip.tmp && mv unzip.tmp/kotlinc "kotlinc-$KOTLIN_VERSION" \
      && rm -rf unzip.tmp kotlin-compiler.zip) || die "unzip failed"
  fi
  # The fetched, pinned toolchain wins over whatever the machine has (CI images ship their own kotlinc).
  KOTLINC="${KOTLINC:-$DEPS/kotlinc-$KOTLIN_VERSION/bin/kotlinc}"
  KOTLINX_COROUTINES_CORE_JAR="${KOTLINX_COROUTINES_CORE_JAR:-$DEPS/kotlinx-coroutines-core-jvm-$COROUTINES_VERSION.jar}"
  KOTLINX_COROUTINES_TEST_JAR="${KOTLINX_COROUTINES_TEST_JAR:-$DEPS/kotlinx-coroutines-test-jvm-$COROUTINES_VERSION.jar}"
fi

KOTLINC="${KOTLINC:-}"
if [ -z "$KOTLINC" ]; then
  for c in "$DEPS/kotlinc-$KOTLIN_VERSION/bin/kotlinc" "$(command -v kotlinc 2>/dev/null)" "${KOTLIN_HOME:+$KOTLIN_HOME/bin/kotlinc}"; do
    if [ -n "$c" ] && [ -x "$c" ]; then KOTLINC="$c"; break; fi
  done
fi
[ -n "$KOTLINC" ] && [ -x "$KOTLINC" ] || die "kotlinc not found: set KOTLINC=/path/to/kotlinc, put it on PATH, or run with --fetch"
KOTLINC="$(readlink -f "$KOTLINC")"
KOTLIN_LIB="$(dirname "$KOTLINC")/../lib"
STDLIB="${KOTLIN_STDLIB:-$KOTLIN_LIB/kotlin-stdlib.jar}"
[ -f "$STDLIB" ] || die "kotlin-stdlib.jar not found next to kotlinc (set KOTLIN_STDLIB)"

find_jar() {  # $1 = artifact name, $2 = explicit override
  if [ -n "$2" ]; then echo "$2"; return; fi
  local d
  for d in ${INTEROP_DEPS:+${INTEROP_DEPS//:/ }} "$DEPS" "$HOME/.m2/repository/org/jetbrains/kotlinx/$1" \
           "$HOME/.gradle/caches/modules-2/files-2.1/org.jetbrains.kotlinx/$1"; do
    [ -d "$d" ] || continue
    local f
    f="$(find "$d" -name "$1-*.jar" ! -name '*sources*' ! -name '*javadoc*' 2>/dev/null | sort -V | tail -1)"
    if [ -n "$f" ]; then echo "$f"; return; fi
  done
}
CORO="$(find_jar kotlinx-coroutines-core-jvm "${KOTLINX_COROUTINES_CORE_JAR:-}")"
CORO_TEST="$(find_jar kotlinx-coroutines-test-jvm "${KOTLINX_COROUTINES_TEST_JAR:-}")"
[ -f "$CORO" ] || die "kotlinx-coroutines-core-jvm jar not found: set KOTLINX_COROUTINES_CORE_JAR or INTEROP_DEPS=<dir>, or run with --fetch"
[ -f "$CORO_TEST" ] || die "kotlinx-coroutines-test-jvm jar not found: set KOTLINX_COROUTINES_TEST_JAR or INTEROP_DEPS=<dir>, or run with --fetch"
command -v javac >/dev/null || die "javac not found (need a JDK 17+)"
command -v python3 >/dev/null || die "python3 not found"

# ---------------------------------------------------------------------------------------------
# 1. ESP32 side: device_sim = real MusicLinkProtocol.cpp + the MusicLink.cpp glue semantics
# ---------------------------------------------------------------------------------------------
echo "== building device_sim ($CXX, ASan/UBSan) from firmware/MusicLink/src/MusicLinkProtocol.cpp"
"$CXX" -std=c++17 -Wall -Wextra -Werror -Wshadow -pedantic -g -O1 \
  -fsanitize=address,undefined -fno-sanitize-recover=all -fno-omit-frame-pointer \
  -I"$FW" "$HERE/device_sim.cpp" "$FW/MusicLinkProtocol.cpp" -o "$BUILD/device_sim" || die "device_sim build failed"

# ---------------------------------------------------------------------------------------------
# 2. Phone side: real core/protocol, core/model, CoreLog, LinkEngine + harness, against 3 tiny stubs
# ---------------------------------------------------------------------------------------------
GEN="$BUILD/gen"
CLASSES="$BUILD/classes"
mkdir -p "$GEN"
python3 -B "$HERE/kotlin/extract_decls.py" "$APP/ble/GattClient.kt" "$GEN/LinkTransport.kt" LinkSetup LinkTransport || die "extract failed"
python3 -B "$HERE/kotlin/extract_decls.py" "$APP/art/ArtEncoder.kt" "$GEN/ArtworkEncoder.kt" EncodedArt ArtworkEncoder || die "extract failed"

KT_SOURCES=(
  "$APP"/protocol/*.kt
  "$APP/model/DeviceInfo.kt" "$APP/model/Models.kt" "$APP/model/Library.kt"
  "$APP/CoreLog.kt"
  "$APP/link/LinkEngine.kt"
  "$APP/lyrics/LineArtLayout.kt" "$APP/lyrics/WordTiming.kt"
  "$APP/lyrics/SongEnergy.kt" "$APP/lyrics/LyricMoods.kt" "$APP/lyrics/UrduRoman.kt"
  "$GEN/LinkTransport.kt" "$GEN/ArtworkEncoder.kt"
  "$HERE"/kotlin/src/*.kt
)
JAVA_STUBS=()  # (paths with spaces stay whole)
while IFS= read -r -d '' stub; do JAVA_STUBS+=("$stub"); done < <(find "$HERE/kotlin/stubs" -name '*.java' -print0 | sort -z)
STAMP="$( (cat "${KT_SOURCES[@]}" "${JAVA_STUBS[@]}"; echo "$KOTLINC $CORO $CORO_TEST") | sha256sum | cut -c1-16)"
if [ -f "$CLASSES/.stamp" ] && [ "$(cat "$CLASSES/.stamp")" = "$STAMP" ]; then
  echo "== Kotlin classes up to date"
else
  echo "== compiling the Android core (protocol, model, CoreLog, LinkEngine) + harness with $("$KOTLINC" -version 2>&1 | grep -o 'kotlinc-jvm [0-9.]*')"
  rm -rf "$CLASSES"
  mkdir -p "$CLASSES/stubs" "$CLASSES/kotlin"
  javac --release 17 -nowarn -d "$CLASSES/stubs" "${JAVA_STUBS[@]}" 2> >(quiet_java) || die "javac (stubs) failed"
  "$KOTLINC" -jvm-target 17 -nowarn -cp "$CLASSES/stubs:$CORO:$CORO_TEST" -d "$CLASSES/kotlin" "${KT_SOURCES[@]}" 2> >(quiet_java) \
    || die "kotlinc failed"
  echo "$STAMP" > "$CLASSES/.stamp"
fi

# ---------------------------------------------------------------------------------------------
# 3. Run: Kotlin drives sessions against device_sim, then check.py verifies what the device decoded
# ---------------------------------------------------------------------------------------------
rm -rf "$OUT"
mkdir -p "$OUT"
echo "== running the phone side (output: ${OUT#"$ROOT"/})"
export ASAN_OPTIONS="detect_leaks=1:abort_on_error=1" UBSAN_OPTIONS="print_stacktrace=1"
java -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -Dsun.stdout.encoding=UTF-8 -Dsun.stderr.encoding=UTF-8 -cp "$CLASSES/kotlin:$CLASSES/stubs:$CORO:$CORO_TEST:$STDLIB" com.havi.musiclink.interop.MainKt \
  "$BUILD/device_sim" "$OUT" $PART 2> >(quiet_java)
KOTLIN_STATUS=$?

echo "== verifying the device side against the phone's intent and the Python reference encoder"
python3 -B "$HERE/check.py" "$OUT"
PY_STATUS=$?

echo
if [ "$KOTLIN_STATUS" = 0 ] && [ "$PY_STATUS" = 0 ]; then
  echo "INTEROP: ALL PASSED"
  exit 0
fi
echo "INTEROP: FAILED (kotlin side exit $KOTLIN_STATUS, check.py exit $PY_STATUS) — details above and in ${OUT#"$ROOT"/}/<session>/"
exit 1
