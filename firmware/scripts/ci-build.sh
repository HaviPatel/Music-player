#!/usr/bin/env bash
# Installs the pinned toolchain and compiles every MusicLink example for every target.
#
#   firmware/scripts/ci-build.sh
#
# Works in GitHub Actions (after arduino/setup-arduino-cli@v2) and locally.
#
# Environment overrides (all optional):
#   ARDUINO_CLI               arduino-cli binary                      (default: arduino-cli)
#   ARDUINO_CLI_CONFIG        use this arduino-cli.yaml as-is instead of generating one
#   MUSICLINK_CI_DIR          scratch dir for config/index/builds      (default: firmware/build/ci)
#   ARDUINO_DATA_DIR          arduino-cli data dir (cores, tools)      (default: $MUSICLINK_CI_DIR/data)
#   ARDUINO_DOWNLOADS_DIR     arduino-cli download cache               (default: $MUSICLINK_CI_DIR/downloads)
#   ARDUINO_USER_DIR          sketchbook (libraries/ go here)          (default: $MUSICLINK_CI_DIR/sketchbook)
#   ESP32_CORE_VERSION        arduino-esp32 core                       (default: 3.3.12)
#   NIMBLE_VERSION            NimBLE-Arduino git tag                   (default: 2.5.1)
#   LOVYANGFX_VERSION         LovyanGFX git tag                        (default: 1.2.31)
#   TFT_ESPI_VERSION          TFT_eSPI version (git tag V<version>)     (default: 2.5.43)
#   JPEGDEC_VERSION           JPEGDEC git tag                          (default: 1.8.4)
#   FQBNS                     space-separated boards
#                             (default: esp32:esp32:esp32 esp32:esp32:esp32s3 esp32:esp32:esp32c3 esp32:esp32:esp32c6)
#   TFT_FQBNS                 boards for NowPlayingTFT (classic ESP32 only)
#                             (default: esp32:esp32:nodemcu-32s esp32:esp32:esp32)
#   MUSICLINK_CHECK_PRESETS   1 = also build NowPlayingDisplay with every DISPLAY_PRESET and
#                             NowPlayingTFT / NowPlayingC3 variants (landscape, no backlight, ...) (default: 1)
#   JOBS                      parallel compile jobs per build (default: 0 = all cores)
#
# Offline fallback: if the main Arduino package index (downloads.arduino.cc) is not
# reachable, the script (a) installs the core from a local copy of the Espressif index with
# the `arduino:dfu-util` dependency removed (only used for USB-DFU uploads, never for
# compiling) and (b) builds Arduino's `ctags` (needed for .ino preprocessing) from its
# GitHub source. Nothing is fetched from downloads.arduino.cc in that mode.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
LIB_DIR="$ROOT/firmware/MusicLink"

ARDUINO_CLI="${ARDUINO_CLI:-arduino-cli}"
CI_DIR="${MUSICLINK_CI_DIR:-$ROOT/firmware/build/ci}"
DATA_DIR="${ARDUINO_DATA_DIR:-$CI_DIR/data}"
DOWNLOADS_DIR="${ARDUINO_DOWNLOADS_DIR:-$CI_DIR/downloads}"
USER_DIR="${ARDUINO_USER_DIR:-$CI_DIR/sketchbook}"
ESP32_CORE_VERSION="${ESP32_CORE_VERSION:-3.3.12}"
NIMBLE_VERSION="${NIMBLE_VERSION:-2.5.1}"
LOVYANGFX_VERSION="${LOVYANGFX_VERSION:-1.2.31}"
TFT_ESPI_VERSION="${TFT_ESPI_VERSION:-2.5.43}"
JPEGDEC_VERSION="${JPEGDEC_VERSION:-1.8.4}"
FQBNS="${FQBNS:-esp32:esp32:esp32 esp32:esp32:esp32s3 esp32:esp32:esp32c3 esp32:esp32:esp32c6}"
TFT_FQBNS="${TFT_FQBNS-esp32:esp32:nodemcu-32s esp32:esp32:esp32}"  # set to "" to skip
CHECK_PRESETS="${MUSICLINK_CHECK_PRESETS:-1}"
JOBS="${JOBS:-0}"
ESP32_INDEX_URL="https://raw.githubusercontent.com/espressif/arduino-esp32/gh-pages/package_esp32_index.json"
CTAGS_TAG="5.8-arduino11"

log() { printf '\n\033[1m== %s\033[0m\n' "$*"; }
die() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }

command -v "$ARDUINO_CLI" >/dev/null 2>&1 || die "arduino-cli not found (set ARDUINO_CLI)"
command -v git >/dev/null 2>&1 || die "git not found"
mkdir -p "$CI_DIR"

# ---------------------------------------------------------------------------
# arduino-cli configuration
# ---------------------------------------------------------------------------
if [[ -n "${ARDUINO_CLI_CONFIG:-}" ]]; then
  CONFIG="$ARDUINO_CLI_CONFIG"
  # read the directories back from the user's config
  DATA_DIR="$("$ARDUINO_CLI" --config-file "$CONFIG" config get directories.data 2>/dev/null || echo "$DATA_DIR")"
  USER_DIR="$("$ARDUINO_CLI" --config-file "$CONFIG" config get directories.user 2>/dev/null || echo "$USER_DIR")"
else
  CONFIG="$CI_DIR/arduino-cli.yaml"
  mkdir -p "$DATA_DIR" "$DOWNLOADS_DIR" "$USER_DIR"
  cat >"$CONFIG" <<EOF
board_manager:
  additional_urls:
    - $ESP32_INDEX_URL
directories:
  data: $DATA_DIR
  downloads: $DOWNLOADS_DIR
  user: $USER_DIR
network:
  connection_timeout: 600s
EOF
fi
cli() { "$ARDUINO_CLI" --config-file "$CONFIG" "$@"; }
log "arduino-cli: $("$ARDUINO_CLI" version)"
echo "config: $CONFIG"
echo "data:   $DATA_DIR"
echo "user:   $USER_DIR"

# ---------------------------------------------------------------------------
# Core
# ---------------------------------------------------------------------------
core_installed() { cli core list 2>/dev/null | grep -Eq "^esp32:esp32[[:space:]]+${ESP32_CORE_VERSION//./\\.}[[:space:]]"; }

build_ctags() {  # Arduino's patched ctags, from source (offline mode only)
  local dest="$DATA_DIR/packages/builtin/tools/ctags/$CTAGS_TAG"
  [[ -x "$dest/ctags" ]] && return 0
  log "building ctags $CTAGS_TAG from github.com/arduino/ctags"
  local src="$CI_DIR/ctags-src"
  rm -rf "$src"
  git -c advice.detachedHead=false clone -q --depth 1 --branch "$CTAGS_TAG" https://github.com/arduino/ctags.git "$src"
  # glibc >= 2.34 defines __has_attribute(__unused__); rename ctags' private macros.
  sed -i 's/__unused__/CTAGS_UNUSED/g; s/__printf__/CTAGS_PRINTF/g' "$src"/*.c "$src"/*.h
  (cd "$src" && ./configure --quiet >/dev/null && make -s -j"$(nproc)" CFLAGS="-O2 -std=gnu89 -w" >/dev/null)
  mkdir -p "$dest"
  cp "$src/ctags" "$dest/ctags"
}

install_core_offline() {
  log "main Arduino index unavailable: installing esp32 core from a local Espressif index"
  local idx="$CI_DIR/index/package_esp32_noarduino_index.json"
  mkdir -p "$(dirname "$idx")"
  local src="$DATA_DIR/package_esp32_index.json"
  [[ -f "$src" ]] || curl -fsSL "$ESP32_INDEX_URL" -o "$src"
  python3 - "$src" "$idx" <<'PY'
import json, sys
d = json.load(open(sys.argv[1]))
for p in d["packages"]:
    for pl in p["platforms"]:
        # arduino:dfu-util lives in the main Arduino index; it is only an upload tool.
        pl["toolsDependencies"] = [t for t in pl["toolsDependencies"] if t["packager"] != "arduino"]
json.dump(d, open(sys.argv[2], "w"))
PY
  local url="file://$idx"
  cli --additional-urls "$url" core update-index >/dev/null 2>&1 || true
  cli --additional-urls "$url" core install "esp32:esp32@$ESP32_CORE_VERSION"
  build_ctags
}

if core_installed; then
  log "esp32:esp32@$ESP32_CORE_VERSION already installed"
else
  log "updating board indexes"
  cli core update-index || echo "(some indexes could not be updated)"
  # Chosen by whether the install works, not by whether an index file exists: an old index
  # left in DATA_DIR while downloads.arduino.cc is unreachable must not block the fallback.
  if [[ -f "$DATA_DIR/package_index.json" ]] && { log "installing esp32:esp32@$ESP32_CORE_VERSION"; cli core install "esp32:esp32@$ESP32_CORE_VERSION"; }; then
    :
  else
    log "the main index didn't work: installing the core without it"
    install_core_offline
  fi
fi
core_installed || die "esp32:esp32@$ESP32_CORE_VERSION is not installed"
# ctags may be missing if the core was installed offline by an earlier run
[[ -f "$DATA_DIR/package_index.json" ]] || build_ctags

# ---------------------------------------------------------------------------
# Libraries (pinned git tags; github.com only)
# ---------------------------------------------------------------------------
install_lib() {  # name repo tag [version as in library.properties, default = tag]
  local name="$1" repo="$2" tag="$3" version="${4:-$3}" dir="$USER_DIR/libraries/$1"
  if [[ -f "$dir/library.properties" ]] && grep -q "^version=$version\$" "$dir/library.properties"; then
    echo "$name $version already installed"
    return
  fi
  rm -rf "$dir"
  mkdir -p "$USER_DIR/libraries"
  git -c advice.detachedHead=false clone -q --depth 1 --branch "$tag" "https://github.com/$repo.git" "$dir"
  echo "$name $tag installed"
}
log "libraries"
install_lib NimBLE-Arduino h2zero/NimBLE-Arduino "$NIMBLE_VERSION"
install_lib LovyanGFX lovyan03/LovyanGFX "$LOVYANGFX_VERSION"
install_lib TFT_eSPI Bodmer/TFT_eSPI "V$TFT_ESPI_VERSION" "$TFT_ESPI_VERSION"
install_lib JPEGDEC bitbank2/JPEGDEC "$JPEGDEC_VERSION"

# ---------------------------------------------------------------------------
# C3Updater shows its screens on NowPlayingC3's display with NowPlayingC3's config.h (users copy
# theirs over), so its copies of both must stay the same files.
# ---------------------------------------------------------------------------
for f in display_c3.h config.h; do
  cmp -s "$LIB_DIR/examples/NowPlayingC3/$f" "$LIB_DIR/examples/C3Updater/$f" ||
    die "examples/C3Updater/$f differs from examples/NowPlayingC3/$f (copy it over)"
done

# ---------------------------------------------------------------------------
# Compile
# ---------------------------------------------------------------------------
RESULTS=()
FAILED=0
compile() {  # label sketch fqbn [extra arduino-cli args...]
  local label="$1" sketch="$2" fqbn="$3"
  shift 3
  local board out
  board="${fqbn#*:*:}"
  board="${board%%:*}"  # esp32:esp32:esp32c3:PartitionScheme=... -> esp32c3
  out="$CI_DIR/logs/${label}-${board}.log"
  mkdir -p "$CI_DIR/logs"
  log "compile $label for $fqbn"
  if cli compile --fqbn "$fqbn" --library "$LIB_DIR" --warnings all --jobs "$JOBS" \
      --build-path "$CI_DIR/build/${label}-${board}" "$@" "$sketch" >"$out" 2>&1; then
    local flash ram
    flash="$(grep -Eo 'Sketch uses [0-9]+ bytes \([0-9]+%\)' "$out" | grep -Eo '[0-9]+ bytes \([0-9]+%\)' || echo '?')"
    ram="$(grep -Eo 'Global variables use [0-9]+ bytes \([0-9]+%\)' "$out" | grep -Eo '[0-9]+ bytes \([0-9]+%\)' || echo '?')"
    # surface warnings from our own code (third-party warnings are ignored)
    if grep -E "firmware/MusicLink/.*(warning|error):" "$out"; then echo "(warnings above)"; fi
    echo "OK  flash $flash  RAM $ram"
    RESULTS+=("$(printf '%-34s %-10s %-24s %-24s' "$label" "$board" "$flash" "$ram")")
  else
    tail -n 60 "$out"
    echo "FAILED (full log: $out)"
    RESULTS+=("$(printf '%-34s %-10s %s' "$label" "$board" "FAILED")")
    FAILED=1
  fi
}

for fqbn in $FQBNS; do
  for ex in "$LIB_DIR"/examples/*/; do
    [[ "$(basename "$ex")" == "NowPlayingTFT" ]] && continue  # classic-ESP32 pins, built below
    # ESP32-C3 SuperMini pins: only in the C3 build
    # (compares the board part, so "esp32:esp32:esp32c3:CDCOnBoot=cdc" still counts)
    board="${fqbn#*:*:}"
    board="${board%%:*}"
    [[ "$(basename "$ex")" =~ ^(NowPlayingC3|C3Updater)$ && "$board" != "esp32c3" ]] && continue
    compile "$(basename "$ex")" "$ex" "$fqbn"
  done
done

# NowPlayingTFT: TFT_eSPI configured by the sketch's build_opt.h (NodeMCU-32S + ILI9341 pins).
# arduino-cli doesn't track build_opt.h, so never reuse an old build of this sketch.
rm -rf "$CI_DIR"/build/NowPlayingTFT*
for fqbn in $TFT_FQBNS; do
  compile NowPlayingTFT "$LIB_DIR/examples/NowPlayingTFT" "$fqbn"
done

if [[ "$CHECK_PRESETS" == "1" ]]; then
  # Every display preset must compile (the default preset is already covered above).
  NP="$LIB_DIR/examples/NowPlayingDisplay"
  for p in 2 3 4; do
    compile "NowPlayingDisplay-preset$p" "$NP" esp32:esp32:esp32c3 \
      --build-property "compiler.cpp.extra_flags=-DDISPLAY_PRESET=$p"
  done
  # Preset 5 (T-Display-S3) only when the S3 is being built (it's left out of CI for now).
  if [[ " $FQBNS " == *" esp32:esp32:esp32s3 "* ]]; then
    compile "NowPlayingDisplay-preset5" "$NP" esp32:esp32:esp32s3 \
      --build-property "compiler.cpp.extra_flags=-DDISPLAY_PRESET=5"
  fi
  # NowPlayingTFT's other code paths (the default build covers the backlight on GPIO 33):
  # no backlight pin, landscape, progress hairline, "deep blacks" panel preset.
  # NowPlayingC3's other code paths: 7-pin module (no CS, SPI mode 3), no backlight pin,
  # landscape, progress hairline, no update mode.
  compile "NowPlayingC3-variant" "$LIB_DIR/examples/NowPlayingC3" esp32:esp32:esp32c3 \
    --build-property "compiler.cpp.extra_flags=-DTFT_CS_PIN=-1 -DTFT_BACKLIGHT_PIN=-1 -DDISPLAY_ROTATION=1 -DSHOW_PROGRESS=1 -DOTA_UPDATES=0"
  # C3Updater: no backlight pin, landscape.
  compile "C3Updater-variant" "$LIB_DIR/examples/C3Updater" esp32:esp32:esp32c3 \
    --build-property "compiler.cpp.extra_flags=-DTFT_BACKLIGHT_PIN=-1 -DDISPLAY_ROTATION=1"
  # 1.8" ST7735S 128x160 (a friend's prototype: DC 2, RST 3, BLK on 3.3 V), portrait flipped.
  compile "NowPlayingC3-st7735" "$LIB_DIR/examples/NowPlayingC3" esp32:esp32:esp32c3 \
    --build-property "compiler.cpp.extra_flags=-DPANEL_DRIVER=7735 -DTFT_DC_PIN=2 -DTFT_RST_PIN=3 -DTFT_BACKLIGHT_PIN=-1 -DDISPLAY_ROTATION=2"
  compile "C3Updater-st7735" "$LIB_DIR/examples/C3Updater" esp32:esp32:esp32c3 \
    --build-property "compiler.cpp.extra_flags=-DPANEL_DRIVER=7735 -DPANEL_OFFSET_X=2 -DPANEL_OFFSET_Y=1"
  # v1.1: full-screen lyrics as the default mode, no lyrics beside the cover, no lyrics store.
  compile "NowPlayingC3-lyrics-mode" "$LIB_DIR/examples/NowPlayingC3" esp32:esp32:esp32c3 \
    --build-property "compiler.cpp.extra_flags=-DDISPLAY_MODE=1 -DLANDSCAPE_LYRICS=0 -DMAX_LYRICS_BYTES=0"
  compile "NowPlayingTFT-landscape-variant" "$LIB_DIR/examples/NowPlayingTFT" esp32:esp32:nodemcu-32s \
    --build-property "compiler.cpp.extra_flags=-DTFT_BACKLIGHT_PIN=-1 -DDISPLAY_ROTATION=1 -DSHOW_PROGRESS=1 -DPANEL_TUNING=2"
fi

log "summary (default partition scheme: 1,310,720 bytes app / 327,680 bytes DRAM)"
printf '%-34s %-10s %-24s %-24s\n' "example" "board" "flash" "RAM (globals)"
for r in "${RESULTS[@]}"; do echo "$r"; done
exit "$FAILED"
