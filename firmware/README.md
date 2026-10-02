# MusicLink firmware (ESP32)

The ESP32 half of **Music Link**: the Android app reads what Apple Music is playing on
your phone and streams it over Bluetooth LE to an ESP32. The ESP32 shows the title,
artist, album art and progress, and can send play / pause / next / previous / seek back.

```
 Android phone (BLE central)                         ESP32 (BLE peripheral, this library)
 ┌──────────────────────────┐   TRACK, PLAYBACK,    ┌──────────────────────────────────┐
 │ Apple Music              │   ART_BEGIN/CHUNK/END │ MusicLink library                │
 │   └─ Music Link app ─────┼──────────────────────►│   onTrackChanged / onArtwork ... │
 │                          │◄──────────────────────┼─  play() next() seekTo() ...     │
 └──────────────────────────┘   COMMAND, ART_STATUS └──────────────────────────────────┘
```

The wire protocol is specified in [`docs/PROTOCOL.md`](../docs/PROTOCOL.md).

* **`MusicLink/`** — an Arduino library (display-agnostic) + examples
  * `examples/SerialMonitor` — no extra hardware; prints everything, BOOT-button and serial controls
  * `examples/NowPlayingDisplay` — Apple-Music-style now-playing screen on an SPI TFT (LovyanGFX)
  * `examples/NowPlayingTFT` — the same screen with **TFT_eSPI** + Inter fonts, set up for a
    **NodeMCU-32S + red 2.8″ ILI9341**: [jump to its section](#nodemcu-32s--28-ili9341-nowplayingtft)
* **`test/run_tests.sh`** — host unit tests of the protocol layer against `docs/protocol-vectors.json`
* **`scripts/ci-build.sh`** — installs the pinned toolchain and compiles every example for every target

![NowPlayingDisplay on the five display presets](MusicLink/extras/preview/preview.png)

*NowPlayingDisplay rendered on the host (see [`tools/ui-preview`](tools/ui-preview)); left to
right: 240×240 ST7789, 240×320 ST7789, 320×240 ILI9341, 240×240 round GC9A01, LilyGO T-Display-S3.*

---

## Supported boards

| Chip | Build target (FQBN, compiled in CI) | BOOT button | Notes |
|---|---|---|---|
| ESP32 (classic) | `esp32:esp32:esp32` | GPIO0 | BLE 4.2: no 2M PHY (still fine) |
| ESP32-S3 | `esp32:esp32:esp32s3` | GPIO0 | PSRAM boards get bigger art buffers automatically |
| ESP32-C3 | `esp32:esp32:esp32c3` | GPIO9 | |
| ESP32-C6 | `esp32:esp32:esp32c6` | GPIO9 | bonus target, compiled in CI |

Built against arduino-esp32 **3.3.12**; the library, SerialMonitor and NowPlayingTFT also
compile on **2.0.17**. ESP32-S2 has no Bluetooth and is not supported. Other chips (C5, H2, …) stop with an `#error`
asking for their pins/BOOT button instead of silently using ESP32 pins. Everything fits the **default partition
scheme** (no Tools → Partition Scheme change needed); see [build sizes](#build-sizes).

Pinned versions (what CI builds against):

| Component | Version |
|---|---|
| arduino-esp32 core | **3.3.12** |
| NimBLE-Arduino (h2zero) | **2.5.1** |
| LovyanGFX (lovyan03) — NowPlayingDisplay only | **1.2.31** |
| TFT_eSPI (Bodmer) — NowPlayingTFT only | **2.5.43** |
| JPEGDEC (bitbank2 / Larry Bank) — NowPlayingTFT only | **1.8.4** |
| arduino-cli | 1.5.1 (any 1.x works) |

---

## Install

### Arduino IDE (2.x)

1. **Board package**: *File → Preferences → Additional boards manager URLs*:
   `https://espressif.github.io/arduino-esp32/package_esp32_index.json`, then
   *Tools → Board → Boards Manager* → install **esp32 by Espressif Systems 3.x**.
2. **Libraries**: *Tools → Manage Libraries* → install **NimBLE-Arduino** (2.5.1 or newer 2.x;
   `library.properties` declares `NimBLE-Arduino (>=2.5.1 && <3.0.0)`) and, for
   the display example, **LovyanGFX**.
3. **MusicLink**: copy the `firmware/MusicLink` folder into your sketchbook's `libraries/`
   folder (e.g. `~/Arduino/libraries/MusicLink`), or zip it and use
   *Sketch → Include Library → Add .ZIP Library*. Restart the IDE.
4. *File → Examples → MusicLink → SerialMonitor* (or *NowPlayingDisplay*).
5. Select your board (*ESP32 Dev Module*, *ESP32S3 Dev Module*, *ESP32C3 Dev Module*, …)
   and port, then **Upload**.

> **ESP32-S3 / C3 with native USB**: to see `Serial` output over the USB port, set
> *Tools → USB CDC On Boot → Enabled*.

### arduino-cli

```bash
arduino-cli config add board_manager.additional_urls \
  https://espressif.github.io/arduino-esp32/package_esp32_index.json
arduino-cli core update-index
arduino-cli core install esp32:esp32@3.3.12
arduino-cli lib install "NimBLE-Arduino@2.5.1" "LovyanGFX@1.2.31"

cd firmware
arduino-cli compile --fqbn esp32:esp32:esp32s3 --library MusicLink MusicLink/examples/SerialMonitor
arduino-cli upload  --fqbn esp32:esp32:esp32s3 -p /dev/ttyACM0 MusicLink/examples/SerialMonitor
arduino-cli monitor -p /dev/ttyACM0 -c baudrate=115200
```

If an upload doesn't start, hold **BOOT**, tap **RESET/EN**, release BOOT, and upload again.

---

## Using it

1. Flash an example. The ESP32 advertises as **`MusicLink-XXXX`** (last 4 hex digits of its
   Bluetooth MAC). The display example shows *Waiting for phone…*.
2. Open the **Music Link** app on Android, pick the device. No pairing PIN is involved.
3. Play something in Apple Music: title, artist, art and progress appear within a second.
4. Buttons on the ESP32 control the phone's player.

### SerialMonitor example

Prints connection / track / playback / artwork events (artwork: size, dimensions, CRC
check). Requests 120×120 JPEG art.

| Control | Action |
|---|---|
| BOOT short press | play / pause |
| BOOT long press (≥ 0.6 s) | next track |
| BOOT double press | previous track |
| serial `p` / `n` / `b` | play-pause / next / previous |
| serial `s90000` | seek to 1:30 |
| serial `i` / `r` / `d` / `h` | status / request resync / disconnect / help |

### NowPlayingDisplay example

Album art as large as the screen allows (rounded corners + soft shadow), bold white title,
grey artist (and album in landscape), a thin progress bar with elapsed / −remaining time,
play/pause glyph (plus ◀◀ ▶ ▶▶ controls row when there is room), a green
connection dot, a background tinted with the artwork's dominant colour fading to black,
a music-note placeholder when a track has no art, *Not Playing* when the phone has no
player session, and a *Waiting for phone…* screen while disconnected. Long titles scroll
(marquee with soft edges). Only changed regions are redrawn: text lines are rendered in
sprites, the progress bar redraws just the newly elapsed pixels, times redraw once per
second.

Text uses LovyanGFX's IPA Gothic fonts (20 px / 16 px, ~380 KB of flash):

| Script | Shown as |
|---|---|
| ASCII, Latin-1 (é ñ ü ß ç å ø …), Greek, Cyrillic, Japanese kana + JIS kanji, curly quotes | as is |
| Latin Extended-A (Polish, Czech, Turkish, Hungarian …) | without the accent: Dvořák → Dvorák, Łódź → Lódz |
| `–` `—` `…` `•` `™` | `-` `-` `...` `·` `TM` |
| Hangul, most Simplified Chinese, Hebrew, Arabic, Thai, Devanagari, emoji | `?` (one per character; one per emoji, incl. ZWJ sequences, flags and skin tones) |
| combining accents, zero-width characters | dropped (decomposed `é` shows as `e`) |

Whether a character is drawable is decided by looking it up in the font itself, so
swapping in another U8g2 font (e.g. `fonts::efontKR_16`, +470 KB) widens the coverage.

#### 1. Pick a display preset

Edit one line in `examples/NowPlayingDisplay/display_config.h`:

```cpp
#define DISPLAY_PRESET PRESET_ST7789_240x240
```

| Preset | Panel | Orientation | Art size requested |
|---|---|---|---|
| `PRESET_ST7789_240x240` (default) | 1.3″ / 1.54″ ST7789 IPS (CS pin optional) | square | 141×141 |
| `PRESET_ST7789_240x320` | 2.0″ / 2.4″ ST7789 IPS | portrait + controls row | 184×184 |
| `PRESET_ILI9341_320x240` | 2.4″ / 2.8″ / 3.2″ ILI9341 | landscape + controls row | 153×153 |
| `PRESET_GC9A01_240x240` | 1.28″ round GC9A01 | round, progress ring | 120×120 |
| `PRESET_LILYGO_T_DISPLAY_S3` | LilyGO T-Display-S3 (built-in 1.9″ 170×320) | landscape | 109×109 |

The phone scales and center-crops the cover to exactly the requested size, so no
scaling happens on the ESP32.

#### 2. Wire it (SPI presets)

Same wiring for all four SPI presets. Change the `TFT_*_PIN` numbers in `display_config.h`
if you wire differently.

| Display pin | ESP32 | ESP32-S3 | ESP32-C3 | ESP32-C6 |
|---|---|---|---|---|
| VCC | 3V3 | 3V3 | 3V3 | 3V3 |
| GND | GND | GND | GND | GND |
| SCL / SCK / CLK | GPIO18 | GPIO12 | GPIO6 | GPIO6 |
| SDA / DIN / MOSI | GPIO23 | GPIO11 | GPIO7 | GPIO7 |
| CS | GPIO15 | GPIO10 | GPIO10 | GPIO18 |
| DC / RS / A0 | GPIO2 | GPIO13 | GPIO4 | GPIO19 |
| RES / RST | GPIO4 | GPIO14 | GPIO5 | GPIO20 |
| BLK / BL / LED | GPIO32 | GPIO21 | GPIO3 | GPIO21 |
| Play/pause button | BOOT (GPIO0) | BOOT (GPIO0) | BOOT (GPIO9) | BOOT (GPIO9) |

* Many 240×240 ST7789 modules have **no CS pin**: just leave it unconnected (the preset
  uses SPI mode 3, which works without CS).
* No backlight pin on your module? Tie BL to 3V3 (or leave it, most modules pull it up).
* The default ESP32 pins match TFT_eSPI's common default wiring. On ESP32-S3 the SPI pins
  are the FSPI IO-MUX pins (fastest); avoid GPIO35–37 on boards with octal PSRAM.

**LilyGO T-Display-S3**: nothing to wire. Select *ESP32S3 Dev Module*, *Flash Size 16MB*,
*PSRAM: OPI PSRAM*, *USB CDC On Boot: Enabled*. Left button = play/pause, right = next.

#### 3. Buttons (optional)

In `display_config.h`, set `BUTTON_PREV_PIN`, `BUTTON_PLAY_PIN`, `BUTTON_NEXT_PIN` to GPIOs
wired to GND through a push button (internal pull-ups, 30 ms debounce). `-1` disables a
button. The play button flips the glyph immediately if the player currently allows that
action (`PLAYBACK.actions`); if the phone doesn't confirm with a `PLAYBACK` within 1.5 s
the glyph returns to the last reported state.

The backlight dims (to 40/255) after 30 s on the *Waiting for phone…* or *Not Playing*
screen and comes back on any connection, track, playback or button event
(`kBacklightDim` / `kDimAfterMs` in the sketch).

---

## NodeMCU-32S + 2.8″ ILI9341: NowPlayingTFT

`examples/NowPlayingTFT` is the now-playing screen for a classic ESP32 (NodeMCU-32S, no
PSRAM) with a red 2.8″ ILI9341 (240×320) driven by **TFT_eSPI** (`ILI9341_DRIVER`, TFT_eSPI's
own rotations). Same look and behaviour as NowPlayingDisplay, with anti-aliased
[Inter](https://rsms.me/inter/) text: cover on top, title / artist, progress, ◀◀ ▶ ▶▶.

![NowPlayingTFT, portrait 240×320](MusicLink/extras/preview/tft-preview.png)

*Host render of the real UI code with the real fonts (see [`tools/ui-preview`](tools/ui-preview)).*

### Arduino IDE (Windows) — just press Upload

1. *Boards Manager*: **esp32 by Espressif Systems** 3.3.x (built and tested against 3.3.12;
   2.0.17 also compiles).
2. *Library Manager*: **NimBLE-Arduino** (h2zero) 2.5.1 or newer 2.x, **TFT_eSPI** (Bodmer)
   **2.5.43**, **JPEGDEC** (Larry Bank / bitbank2) **1.8.4**.
3. Copy `firmware/MusicLink` to `Documents\Arduino\libraries\MusicLink`, restart the IDE.
4. *File → Examples → MusicLink → NowPlayingTFT*.
5. *Tools → Board → esp32 → **NodeMCU-32S***, pick the COM port, leave the other options at
   their defaults (Partition Scheme: Default), **Upload**.
6. Optional: *Serial Monitor* at 115200 shows the TFT settings, free memory and cover decode times.

You don't edit TFT_eSPI's `User_Setup.h` (whatever is in it is ignored for this sketch): the
sketch's **`build_opt.h`** holds the driver and pins. arduino-esp32 (2.0.x and 3.x) passes the
`-D` flags in that file to every file of the build, the TFT_eSPI library included.

### Wiring (your known-working TFT_eSPI pins)

| ILI9341 pin | NodeMCU-32S | `build_opt.h` |
|---|---|---|
| VCC | 3V3 | |
| GND | GND | |
| CS | GPIO13 | `-DTFT_CS=13` |
| RESET | EN (board reset) | `-DTFT_RST=-1` → TFT_eSPI uses a software reset |
| DC / RS | GPIO14 | `-DTFT_DC=14` |
| SDI (MOSI) | GPIO27 | `-DTFT_MOSI=27` |
| SCK | GPIO26 | `-DTFT_SCLK=26` |
| SDO (MISO) | GPIO25 | `-DTFT_MISO=25` (only for reading pixels; the sketch never does) |
| LED | 3V3 | no backlight GPIO (no dimming) |
| — | BOOT button (GPIO0) | short = play/pause, long = next, double = previous |

* These aren't the ESP32's dedicated SPI pins, so SPI runs through the GPIO matrix:
  **27 MHz** (`-DSPI_FREQUENCY=27000000`). 40 MHz usually works for writing to the screen
  and is ~30% faster; go back to 27 MHz if you see noise.
* Extra buttons (`BUTTON_PREV_PIN` / `BUTTON_PLAY_PIN` / `BUTTON_NEXT_PIN` in `config.h`,
  −1 = none) go between a GPIO and GND. Avoid 12–14 and 25–27 (display) and 6–11 (flash);
  16, 17, 21, 22, 32, 33 are free.
* If you ever wire LED to a GPIO, set `TFT_BACKLIGHT_PIN` in `config.h`: the screen then
  dims after 30 s on *Waiting for phone…* / *Not Playing*.
* Landscape (320×240, cover left): `#define DISPLAY_ROTATION 1` (or 3) in `config.h`.

**After editing `build_opt.h`**, force a full rebuild once (e.g. change *Tools → Core Debug
Level* and change it back later): Arduino doesn't notice that file changed and would keep
the old TFT_eSPI build. The sketch compares TFT_eSPI's compiled settings (`getSetup()`) with
`build_opt.h` at start-up and shows **Rebuild needed** instead of a broken picture.

### How it's built

| Part | Choice | Why |
|---|---|---|
| Display | TFT_eSPI 2.5.43 | compiles cleanly on arduino-esp32 3.3.12 and 2.0.17, no patches needed |
| Config | `build_opt.h` | works on both cores, Windows too; a sketch-folder `tft_setup.h` is only seen by core 3.x |
| Cover | JPEGDEC 1.8.4 | ~2× faster than tjpgd, no SD/SPIFFS baggage; decodes strip by strip straight into the cover area with the rounded corners applied before each strip is sent (no tearing or square-corner flash, no 65 KB full-frame buffer) |
| Text | Inter SemiBold 20 / Regular 16 / Medium 14 (tabular digits) as TFT_eSPI smooth fonts | 170 KB of flash; generated by [`tools/vlw-fonts/make_inter_vlw.py`](tools/vlw-fonts/make_inter_vlw.py) (`pip install freetype-py`) |

Text coverage: ASCII, Latin-1, **Latin Extended-A** (ő ł ž č ś ğ ş …), Romanian ș ț, Greek,
Cyrillic, typographic quotes / dashes / … / € / ™ / ♪. Everything else (Hangul, CJK, Hebrew,
Arabic, Thai, emoji) shows as `?` — one per character or emoji. Inter is © The Inter Project
Authors, SIL Open Font License 1.1 (`Inter-OFL.txt` next to the sketch).

### Memory (no PSRAM)

| What | RAM |
|---|---|
| Artwork buffers (MusicLink, 2 × 32 KB, allocated at start) | 64 KB |
| MusicLink state (reassembly, track copies, queues) | ~8 KB |
| Text sprites (title 208×27, artist/album 208×21, clock 64×14) | 21 KB |
| Font metrics kept in RAM (bitmaps stay in flash) | 12 KB |
| JPEGDEC decoder, only while a cover is decoded | 17.5 KB |
| Font metrics for the waiting screen, only while it is drawn | 6 KB |
| **Total from this sketch** | **~105 KB, peak ~123 KB** |

NimBLE + the BT controller take roughly 40–60 KB on top of the ~39 KB of static data, so a
classic ESP32 should keep roughly 80–100 KB free with a cover on screen. The sketch prints
`[mem] free heap … largest block … lowest ever …` at boot, on connect and on disconnect, so
you can check the real numbers.

---

## Library API

```cpp
#include <MusicLink.h>

MusicLink musicLink;   // NOTE: don't name it `link` — POSIX link() is already declared

void setup() {
  MusicLinkConfig cfg;
  cfg.deviceName  = nullptr;                    // nullptr -> "MusicLink-XXXX" (max 29 bytes)
  cfg.artFormat   = MusicLinkArtFormat::JPEG;   // JPEG, RGB565 or None
  cfg.artWidth    = 240;  cfg.artHeight = 240;  // phone scales to exactly this
  cfg.maxArtBytes = 32 * 1024;                  // per buffer; two buffers are allocated
  cfg.jpegQuality = 0;                          // 0 = phone picks the best that fits
  cfg.hasDisplay  = true;  cfg.hasControls = true;
  cfg.debug       = false;                      // protocol log on Serial

  musicLink.onConnectionChanged([](bool connected) { /* ... */ });
  musicLink.onTrackChanged([](const MusicLinkTrack& t) { /* t.title, t.artist, t.album, t.durationMs, t.id */ });
  musicLink.onPlaybackChanged([](const MusicLinkPlayback& p) { /* p.state, p.positionMs, p.rate, p.can(musiclink::kActionSeek) */ });
  musicLink.onArtwork([](const MusicLinkArtwork& a) { /* a.data, a.length, a.width, a.height, a.format, a.trackId */ });
  musicLink.onArtworkCleared([](uint32_t trackId) { /* show placeholder */ });
  musicLink.onSessionCleared([]() { /* nothing playing */ });

  musicLink.begin(cfg);
}

void loop() {
  musicLink.loop();      // all callbacks run here, on the Arduino loop task
  // musicLink.play(); pause(); togglePlayPause(); next(); previous(); seekTo(ms);
  // musicLink.isConnected(); hasTrack(); track(); playback(); artwork();
  // musicLink.positionMs();  // live, extrapolated between PLAYBACK updates
  // musicLink.durationMs(); progress(); isPlaying(); playState(); stats(); deviceName();
}
```

* `begin()` returns `false` if BLE could not be initialised (calling it again keeps returning
  `false`); if NimBLE refuses to start advertising, `loop()` retries every second.
* `loop()` never sleeps. Commands return `false` when no phone is connected (or it hasn't
  enabled notifications); if the BLE stack is momentarily out of buffers they wait up to ~15 ms.
* `onTrackChanged` fires only when the track actually changed (an identical `TRACK` re-sent
  by a full sync is not reported again); `onPlaybackChanged` fires for every `PLAYBACK`.
* `track()`, `playback()`, `artwork()` reflect what callbacks have seen so far and are reset
  on disconnect. `MusicLinkTrack` strings are NUL-terminated UTF-8, at most 255 bytes.
* **Artwork lifetime**: `art.data` stays valid until the next `onArtwork`,
  `onArtworkCleared`, `onSessionCleared` or disconnect callback, so you may keep drawing
  from it (also via `musicLink.artwork()`). The library already checked size and CRC-32.
  Compare `art.trackId` with `track().id`: art can arrive shortly after the track.
* **RGB565** art is `width*height*2` bytes of little-endian RGB565 (e.g. 240×240 = 112.5 KB per
  buffer, two buffers): only sensible with PSRAM. `maxArtBytes` is raised automatically.
* `src/MusicLinkProtocol.h` (namespace `musiclink`) is the portable protocol layer
  (CRC-32, packetizer/reassembler, frame codecs, artwork state machine) if you want to build
  something else on top of it.

### Threading & buffering design

NimBLE runs GATT callbacks on its own FreeRTOS host task. The library does only bounded,
non-blocking work there: reassembling packets, parsing frames, `memcpy`-ing art chunks into
a buffer (CRC computed incrementally), and notifying `ART_STATUS` / `SYNC_REQUEST`. Results go
into a "received" model plus a small ordered event queue, both protected by one FreeRTOS mutex
held only for short copies. `MusicLink::loop()` pops events, copies the matching state into the
loop-side snapshot under that mutex, releases it, and only then calls your callbacks, which
therefore run on the Arduino loop task and may take as long as they need. Change counters
(connection, session, art-clear, track, playback) suppress duplicate callbacks and let `loop()`
replay missed transitions if the queue ever overflows. Artwork uses two buffers (PSRAM when
present, else internal RAM): the BLE task always receives into the buffer the sketch does not
currently own, and completed images are handed over by index, without copying.
Transmissions are serialised by a second mutex that also owns the connection handle,
subscription and a connection generation, so a frame meant for an old connection can never
consume the next connection's SEQ 0. An `ART_STATUS` the stack has no buffer for is queued (in
order, tagged with its connection) and retried by `loop()`. Per spec §6 only one
`SYNC_REQUEST` is sent per burst of sequence gaps (gaps within 1 s of the last one are ignored).
Debug logging from the BLE task stores arguments only; `loop()` formats and prints them.

---

## Build sizes

`firmware/scripts/ci-build.sh` output (arduino-esp32 3.3.12, default partition scheme:
1,310,720 bytes app, 327,680 bytes DRAM; "RAM" = static globals, heap comes on top):

| Example | ESP32 | ESP32-S3 | ESP32-C3 | ESP32-C6 |
|---|---|---|---|---|
| SerialMonitor — flash | 612,748 (46 %) | 553,068 (42 %) | 595,061 (45 %) | 704,208 (53 %) |
| SerialMonitor — RAM | 36,108 (11 %) | 32,612 (9 %) | 22,876 (6 %) | 22,924 (6 %) |
| NowPlayingDisplay — flash | 1,090,699 (83 %) | 1,027,975 (78 %) | 1,094,140 (83 %) | 1,206,462 (92 %) |
| NowPlayingDisplay — RAM | 41,104 (12 %) | 37,416 (11 %) | 27,460 (8 %) | 27,764 (8 %) |

NowPlayingTFT (classic ESP32 only): `esp32:esp32:nodemcu-32s` 860,724 (65 %) flash / 39,564 RAM;
`esp32:esp32:esp32` 860,708 (65 %) / 39,564; with backlight PWM + landscape 869,879 (66 %).
On arduino-esp32 **2.0.17** (`nodemcu-32s`): NowPlayingTFT 870,169 (66 %), SerialMonitor
620,041 (47 %) — the library and that example also build there (C++11).

Other display presets (CI): 240×320 / 320×240 / round on ESP32-C3 ≈ 1,094,000 (83 %);
T-Display-S3 on ESP32-S3 1,038,223 (79 %). At runtime the library additionally allocates
two artwork buffers (2 × `maxArtBytes`, PSRAM if present) and the display example ~18–25 KB of
sprites (one per text line + the clock: 20.5 KB at 240×240 and 240×320, 18.8 KB at 320×240,
~18 KB round, 24.5 KB on the T-Display-S3).
The two fonts are ~380 KB of the display example's flash. ESP32-C6 binaries are larger, so
leave some headroom there or switch to *Huge APP* when adding features.

---

## Tests & CI

```bash
firmware/test/run_tests.sh          # host unit tests (g++ -std=c++17 -Wall -Wextra -Werror + ASan/UBSan)
firmware/scripts/ci-build.sh        # install toolchain + compile all examples for all targets
```

* `run_tests.sh` turns `docs/protocol-vectors.json` into a C++ header on every run and checks
  CRC-32, trackId, every frame parser/encoder, INFO, packetizer (MTU 23 / 517, 512-byte cap,
  SEQ wrap), the reassembler (session replay, START reset, orphans, SEQ gaps, 2048-byte
  limit) and the whole artwork state machine (OK / CRC_MISMATCH / TOO_LARGE / NO_MEMORY /
  UNSUPPORTED_FORMAT / ABORTED paths), plus position extrapolation.
* `ci-build.sh` pins the versions above; overrides: `ARDUINO_CLI`, `ARDUINO_CLI_CONFIG`,
  `MUSICLINK_CI_DIR`, `ARDUINO_DATA_DIR`, `ARDUINO_DOWNLOADS_DIR`, `ARDUINO_USER_DIR`,
  `ESP32_CORE_VERSION`, `NIMBLE_VERSION`, `LOVYANGFX_VERSION`, `TFT_ESPI_VERSION`,
  `JPEGDEC_VERSION`, `FQBNS`, `TFT_FQBNS` (NowPlayingTFT boards: `nodemcu-32s`, `esp32`),
  `MUSICLINK_CHECK_PRESETS` (also compile every display preset, and NowPlayingTFT with a
  backlight pin in landscape; default 1), `JOBS`.
  It works where `downloads.arduino.cc` is unreachable: the core is then installed from a
  local copy of the Espressif index without the upload-only `arduino:dfu-util` dependency,
  and Arduino's `ctags` is built from its GitHub source.
* GitHub Actions: run it after `arduino/setup-arduino-cli@v2` on `ubuntu-latest`.
* UI previews without hardware: `tools/ui-preview/render.sh` (LovyanGFX example) and
  `tools/ui-preview/render_tft.sh` (TFT_eSPI example) render every screen to PNG.

---

## Troubleshooting

**The phone can't find the device**
* Is the sketch running? With `cfg.debug = true` the Serial log shows `advertising as "MusicLink-XXXX"`.
* Only one phone can be connected at a time; while connected the ESP32 stops advertising.
  Disconnect the other phone (or reset the ESP32).
* Android needs Bluetooth **and** Location / Nearby-devices permission for scanning.
* Some generic BLE scanner apps show the name only after a *scan response*; the Music Link
  app filters on the service UUID, so it finds the device even without the name.

**Connects, but nothing shows / "incompatible firmware"**
* Something must be playing in Apple Music (or another app with a media session the
  Music Link app can see). The display shows *Not Playing* otherwise.
* "incompatible firmware" in the app = the INFO characteristic reports a different protocol
  version. Update the library and the app together.

**Artwork doesn't show**
* `cfg.artFormat` must not be `None`, and the allocation must succeed: with `cfg.debug = true`
  the log prints `art: JPEG 141x141, 2 x 32768 bytes in internal RAM`. If it says the
  allocation failed, lower `maxArtBytes` or free RAM (large sprites, Wi-Fi…).
* Art for a track arrives a moment after the title. Some players deliver it late; the
  phone then sends it as soon as it has it.
* Progressive JPEGs are not supported by the ESP32 decoder; the app always sends baseline.

**Display: black / white screen, wrong colours, offset image**
* Check the preset and wiring table; backlight pin; try `PANEL_SPI_FREQ 20000000` with long wires.
* Colours inverted → toggle `PANEL_INVERT`. Red/blue swapped → toggle `PANEL_RGB_ORDER`.
* Image shifted / noise band at an edge → adjust `PANEL_OFFSET_X` / `PANEL_OFFSET_Y`.

**No Serial output on ESP32-S3 / C3 / C6** → *Tools → USB CDC On Boot → Enabled* (native USB).

**`request for member 'begin' in 'link', which is of non-class type`** → you named your
object `link`, which clashes with POSIX `link()`. Use another name, e.g. `musicLink`.

**Sketch too big** → *Tools → Partition Scheme → Huge APP (3MB No OTA)* (the examples fit the
default scheme, but your additions may not).

**Brownout / resets when the display turns on** → power the display from 3V3 with a decent
USB supply; long thin wires on the backlight can drop the voltage.
