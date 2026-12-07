# MusicLink (Arduino library)

Show what Apple Music is playing on your Android phone on an ESP32 — title, artist,
album art, progress — and control playback, over Bluetooth LE. Pairs with the
**Music Link** Android app.

* Display-agnostic: you get callbacks with UTF-8 strings and verified JPEG / RGB565 bytes.
* All callbacks run from `loop()` (thread-safe hand-off from the NimBLE task).
* Double-buffered artwork (PSRAM when available), live position extrapolation.
* ESP32, ESP32-S3, ESP32-C3, ESP32-C6 with arduino-esp32 3.x and NimBLE-Arduino 2.x.

```cpp
#include <MusicLink.h>
MusicLink musicLink;  // (not "link": POSIX link() exists)

void setup() {
  Serial.begin(115200);
  musicLink.onTrackChanged([](const MusicLinkTrack& t) { Serial.printf("%s - %s\n", t.artist, t.title); });
  musicLink.begin();          // advertises as "MusicLink-XXXX"
}
void loop() { musicLink.loop(); }
```

Examples: **SerialMonitor** (no extra hardware) and **NowPlayingDisplay** (Apple-Music-style
screen on an SPI TFT via LovyanGFX).

Full documentation — wiring, display presets, API, troubleshooting — is in
[`firmware/README.md`](../README.md); the protocol is in [`docs/PROTOCOL.md`](../../docs/PROTOCOL.md).
