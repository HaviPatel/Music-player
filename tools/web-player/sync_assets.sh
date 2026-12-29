#!/usr/bin/env bash
# Copies the web player (web/) into the Android app's assets (assets/web/), where the app's Web
# Player (core/web, docs/WEB-PLAYER.md) serves it from. CI runs this before building the app; run
# it yourself before a local build. The copy is not committed (.gitignore).
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
OUT="$ROOT/android/app/src/main/assets/web"
rm -rf "$OUT"
mkdir -p "$OUT"
for f in index.html manifest.webmanifest icon.svg icon-192.png icon-512.png icon-maskable-512.png apple-touch-icon.png; do
  cp "$ROOT/web/$f" "$OUT/$f"
done
echo "web player: $(ls "$OUT" | wc -l) files -> android/app/src/main/assets/web"
