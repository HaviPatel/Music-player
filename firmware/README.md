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
  * `examples/NowPlayingTFT` — a minimalist screen (big cover, title, artist, pause shrink
    animation) with **TFT_eSPI** + Inter fonts, set up for a **NodeMCU-32S + red 2.8″
    ILI9341**: [jump to its section](#nodemcu-32s--28-ili9341-nowplayingtft)
  * `examples/NowPlayingC3` — the same screen with **LovyanGFX**, set up for an **ESP32-C3
    SuperMini + 2.0″ GMT020-02 (ST7789V)**: [jump to its section](#esp32-c3-supermini--20-st7789-nowplayingc3)
  * `examples/C3Updater` — Wi-Fi updates for NowPlayingC3 (a second program next to it on the C3)
  * `src/ui/` — the screen code both share (`NowPlayingUI.h`, `NowPlayingApp.h`, Inter fonts);
    header-only, so sketches that don't include it need no display library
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

`examples/NowPlayingTFT` is a minimalist now-playing screen for a classic ESP32 (NodeMCU-32S,
no PSRAM) with a red 2.8″ ILI9341 (240×320, portrait) driven by **TFT_eSPI**: a big rounded
cover with a soft shadow, the song title and the artist in [Inter](https://rsms.me/inter/),
on a dark tint of the cover's colour. Pausing shrinks the cover to 80 %, playing springs it
back (like Apple Music). *Waiting for phone…* and *Not Playing* use the same layout.

![NowPlayingTFT: playing, paused, waiting (240×320)](MusicLink/extras/preview/tft-preview.png)

*Host render of the real UI code with the real fonts (see [`tools/ui-preview`](tools/ui-preview)).*

### Arduino IDE (Windows)

1. *Boards Manager*: **esp32 by Espressif Systems** 3.3.x (built against 3.3.12; 2.0.17 also
   compiles).
2. *Library Manager*: **NimBLE-Arduino** 2.x, **TFT_eSPI** (Bodmer) **2.5.43**, **JPEGDEC**
   (bitbank2) **1.8.4**.
3. Copy `firmware/MusicLink` to `Documents\Arduino\libraries\MusicLink`, restart the IDE.
4. *File → Examples → MusicLink → NowPlayingTFT*, *Tools → Board → **NodeMCU-32S***, **Upload**.

The driver and pins are in the sketch's **`build_opt.h`** (TFT_eSPI's `User_Setup.h` is
ignored): `ILI9341_2_DRIVER`, `TFT_INVERSION_ON`, 10 MHz SPI. **After editing `build_opt.h`**,
force a full rebuild once (change *Tools → Core Debug Level*): Arduino doesn't track that file.
The sketch compares TFT_eSPI's compiled settings with it and shows **Rebuild needed** otherwise.

### Wiring

| ILI9341 | NodeMCU-32S | |
|---|---|---|
| VCC / GND | 3V3 / GND | |
| CS / DC | GPIO13 / GPIO14 | `build_opt.h` |
| RESET | EN | `-DTFT_RST=-1` (software reset) |
| SDI (MOSI) / SCK / SDO (MISO) | GPIO27 / GPIO26 / GPIO25 | `build_opt.h` |
| LED | GPIO33 | `TFT_BACKLIGHT_PIN` (PWM, 12 kHz) |
| — | BOOT (GPIO0) | short = play/pause, long = next, double = previous |

SPI runs through the GPIO matrix at **10 MHz** (safe with long jumper wires). With short wires
try 20–27 MHz in `build_opt.h`: the pause animation goes from ~8 to ~20 frames/s. Extra
buttons: `BUTTON_*_PIN` in `config.h` (avoid 12–14, 25–27, 33, 6–11). Landscape:
`DISPLAY_ROTATION 1`.

### Picture tuning

* **Panel (`PANEL_TUNING`)**: TFT_eSPI's `ILI9341_2` init, which this panel needs, loads low
  drive voltages and a gamma table with a zeroed bright end (washed out, clipped whites).
  After `init()` + `setRotation()` the sketch re-sends the standard ILI9341 values
  (PWCTR1 0x23, PWCTR2 0x10, VMCTR1 3E 28, VMCTR2 86, GAMMASET 01, E0/E1 gamma) — preset
  **1**, the default. **0** keeps TFT_eSPI's values; **2** ("deep blacks") lowers the gamma
  voltages of the dark half (V61/V62/V43, derived from the datasheet's gamma formulas, see
  `PanelTuning.h`).
* **Software (`CONTRAST` 1.10, `BLACK_LEVEL` 0.03, `GAMMA` 1.05, `SATURATION` 1.10)**: every
  cover and background pixel is decoded at 8 bits per channel (JPEGDEC RGB8888), tone-mapped
  and ordered-dithered to RGB565, so gradients don't band.
* **Backlight**: `BACKLIGHT_LEVEL` 170/255, dims to `BACKLIGHT_DIM` after
  `BACKLIGHT_DIM_AFTER_S` (30 s) of waiting / not playing / paused.
* **Live, over Serial** (115200 baud): `b <0-255>` brightness, `p <0|1|2>` panel preset,
  `c` / `k` / `g` / `s <x>` contrast / black level / gamma / saturation, `t` test pattern
  (grey steps + ramp, R/G/B ramps, colour bars, the current cover), `save` (kept in flash and
  printed as `#define` lines for `config.h`; editing `config.h` later overrides the saved
  values), `reset`, `mem`, `help`. Each change redraws immediately.

### How it's built

| Part | Choice |
|---|---|
| Display | TFT_eSPI 2.5.43 via `build_opt.h` (works on cores 2.0.x and 3.x, Windows too) |
| Shared code | the library's `src/ui/`: `NowPlayingUI<Gfx, Sprite>` (the screen, a template so TFT_eSPI and LovyanGFX both work) and `NowPlayingApp` (MusicLink callbacks, buttons, backlight, Serial tuning); the sketch only sets up the display |
| Cover | JPEGDEC 1.8.4, RGB8888 strips → bilinear resampler → tone curve + 4×4 Bayer dither → rows on screen with anti-aliased corners over the shadow |
| Pause animation | a 176×176 RGB565 copy of the cover (62 KB) made during the normal decode; in-between frames are bilinear-scaled from it, the final paused frame *is* the copy, the final playing frame is decoded again at full size (sharp). Time-based easing (320 ms ease-out, 420 ms spring), one frame per `loop()`, only the cover + shadow rectangle is sent. Without the copy (low RAM) every frame is decoded from the JPEG |
| Text | Inter SemiBold 20 / Regular 16 as smooth fonts (168 KB flash, [`make_inter_vlw.py`](tools/vlw-fonts/make_inter_vlw.py)); sprites with a dithered background, marquee for long titles |

Text coverage: ASCII, Latin-1, Latin Extended-A, Romanian, Greek, Cyrillic, typographic
punctuation, € ™ ♪; anything else shows as `?`. Inter: SIL Open Font License 1.1
(`src/ui/Inter-OFL.txt`).

### Memory (no PSRAM)

| What | RAM |
|---|---|
| Artwork buffers (MusicLink, 2 × 24 KB) | 48 KB |
| Paused-size cover copy (176×176 RGB565) | 62 KB |
| JPEGDEC object + strip buffer (17 × 220 × RGB888) | 29 KB |
| Text sprites (220×27 + 220×21) + font metrics | 33 KB |
| MusicLink state | ~8 KB |
| **Total from this sketch** | **~180 KB** (all allocated at start: no peaks later) |

The cover buffers are allocated before BLE starts (they need one big block each). If less
than 150 KB is left for BLE + artwork at that point, or less than 40 KB after BLE has started,
the sketch gives the cover copy back (the animation then decodes every frame: slower, same
look). The Serial log prints `[mem] free heap … largest block … lowest ever …`
at boot, after the UI, when ready, on connect / disconnect and after each cover.

## ESP32-C3 SuperMini + 2.0″ ST7789: NowPlayingC3

`examples/NowPlayingC3` runs the same screen (same layout, pause animation, tone mapping,
Serial tuning, fonts: the shared `src/ui/` code) on an **ESP32-C3 SuperMini** with a **2.0″
GMT020-02** (ST7789V, 240×320 IPS, SPI) through **LovyanGFX**.

![NowPlayingC3: playing, paused, waiting (240×320)](MusicLink/extras/preview/c3-preview.png)

Why LovyanGFX: TFT_eSPI 2.5.43 doesn't work on the C3 with arduino-esp32 3.x. Its
`TFT_eSPI_ESP32_C3.h` uses `SPI_PORT SPI2_HOST` (= 1), but on the C3 `REG_SPI_BASE(1)` is 0,
so its register writes go to address 0 and `init()` crashes. Fixing that means editing the
library.

### Arduino IDE (Windows)

1. *Boards Manager*: **esp32 by Espressif Systems** 3.3.x.
2. *Library Manager*: **NimBLE-Arduino** 2.x, **LovyanGFX** 1.2.x, **JPEGDEC** 1.8.4.
3. Copy `firmware/MusicLink` to `Documents\Arduino\libraries\MusicLink`, restart the IDE.
4. *File → Examples → MusicLink → NowPlayingC3*.
5. *Tools → Board → esp32 → **ESP32C3 Dev Module***, *Tools → **USB CDC On Boot: Enabled***
   (the SuperMini has no USB-serial chip; without it the Serial Monitor stays empty), **Upload**.
   If the upload doesn't start: hold BOOT, tap RESET, release BOOT, upload again.

### Wiring

| GMT020-02 | C3 SuperMini | `config.h` |
|---|---|---|
| VCC / GND | 3V3 / GND | |
| SCL | GPIO4 | `TFT_SCLK_PIN` |
| SDA | GPIO6 | `TFT_MOSI_PIN` |
| RES | GPIO10 | `TFT_RST_PIN` |
| DC | GPIO5 | `TFT_DC_PIN` |
| CS (8-pin modules) | GPIO7 | `TFT_CS_PIN`; 7-pin modules (no CS): `-1`, the bus then uses SPI mode 3 |
| BLK | GPIO3 | `TFT_BACKLIGHT_PIN` (PWM) |
| — | BOOT (GPIO9) | short = play/pause, long = next, double = previous, hold 3 s = off |

**BOOT as on/off:** hold BOOT for 3 s (`BOOT_HOLD_OFF_MS`) to switch off: backlight, panel and
Bluetooth go off and the chip sleeps (light sleep, very little current); press BOOT to switch on
again (it restarts). With on/off enabled a long press (next) fires when you let go, so it doesn't
skip a track on the way to "off". It also looks after a battery wired straight to the 5V pin
(through a TP4056, no booster): when a nearly empty battery makes the board restart, it shows
"Battery low" and switches off instead of restarting over and over; charge it, then press BOOT.
`BOOT_HOLD_OFF_MS 0` turns both off.

**Updates over Wi-Fi (no USB cable):** handy when the battery is soldered to the 5V pin, because
then a USB cable would push the PC's 5 V into the battery. The C3 holds two programs side by side
(the default partition scheme has two program slots):
- **NowPlayingC3**, the music, with no Wi-Fi in it. Just linking Wi-Fi in would take ~26 KB of its
  RAM, even switched off, and the covers need that RAM.
- **`examples/C3Updater`**, a small updater with Wi-Fi and no Bluetooth. It takes the new
  NowPlayingC3 from the Arduino IDE, then starts it.

Once, to put the updater on (the only USB upload, well under a minute):
1. Copy your NowPlayingC3 `config.h` into the `C3Updater` folder (it replaces the same file there),
   so the updater knows your pins. At its end, set `OTA_WIFI_SSID` / `OTA_WIFI_PASSWORD` to your
   Wi-Fi. Leave them `""` and the board makes its own hotspot instead, named like the device
   (password `OTA_AP_PASSWORD`, default `musiclink`); join it from the PC.
2. *File → Examples → MusicLink → C3Updater*, same board settings as NowPlayingC3 (Partition
   Scheme **Default**), Upload over USB, then unplug. The screen says "Update mode" and "Upload
   NowPlayingC3".
3. Open NowPlayingC3, *Tools → Port →* the **MusicLink-XXXX** network port, Upload. When it's
   done the music starts.

Every update after that:
1. Switch off (hold BOOT 3 s), then hold BOOT 3 s again. The screen says "Update mode"; let go.
   The updater starts and joins your Wi-Fi (or makes its hotspot).
2. Upload NowPlayingC3 to the **MusicLink-XXXX** network port.

BOOT, or 5 minutes without an upload, goes back to the music unchanged. A failed upload stays in
update mode, so just upload again. If the network port doesn't show up, give it a few seconds,
and on Windows allow the IDE through the firewall when it asks. `OTA_PASSWORD` makes the IDE ask
for a password. Upload NowPlayingC3 to the network port, never C3Updater: the updater only
changes over USB.

### Installs from the phone: the Library (v1.2)

The Music Link app's **Library** tab installs programs on the C3 with one tap, no laptop. The list
lives on GitHub: on every push, GitHub Actions builds each item in `firmware/library` with the
pocket build's pins and publishes it as the release **library** (`firmware/library/README.md`).

What happens when you tap **Install** (details: `docs/PROTOCOL.md` §10):
1. The app downloads the program and checks it.
2. It asks NowPlayingC3 over Bluetooth to start the updater. C3Updater then opens its **own
   hotspot**, named like the device (`MusicLink-XXXX`), with a password the phone made up for this
   display.
3. Android asks once to connect to the device; tap **Connect**. The phone keeps its mobile data.
4. The app sends the program over that Wi-Fi; the C3 restarts into it and reconnects to the app.

**Trial starts (the safety net):** a newly installed program has to run properly for 15 s. If it
starts 3 times in a row without doing that (it crashes, or hangs: a watchdog restarts it), the
board goes back to the updater by itself, with the same hotspot. The screen says "Didn't start":
install again from the app (**Install Over Its Wi-Fi**). No USB cable needed. Switching off with
BOOT, or going to update mode, counts as running properly.

**One-time setup** (installs from the phone need C3Updater 2.0 or newer and NowPlayingC3 1.2 or newer on the board):
1. Put the new C3Updater on over USB exactly as the first time (copy your `config.h` in, upload,
   unplug). It's the only USB upload, and a short one.
2. The screen says "Update mode": upload NowPlayingC3 from the IDE to the **MusicLink-XXXX**
   network port, as usual.
3. Open the app's **Library** tab. It shows *Running: Music player 1.2.1 (from your computer)*.
   From now on use **Install** / **Update** there.

The BOOT way (hold BOOT while off, upload from the IDE) keeps working too.

### Screensavers (shows, v1.3)

NowPlayingC3 1.3 keeps **shows** from the Library (`app.enableShows()`, PROTOCOL.md §11): short
animations stored in the default partition scheme's spare 1.4 MB **spiffs** partition (used as raw
storage, so no SPIFFS/LittleFS in the same sketch; uploading a new program leaves them alone). Tap
**Install** on a screensaver in the Library: it goes over Bluetooth in a few seconds, no Wi-Fi.
The first one installed becomes the screensaver.

It starts once the music has been paused (or nothing has played, or no phone is connected) for the
delay picked in the Library (1 minute by default), full screen at normal brightness. Music, a button,
a new song or the phone's display settings bring Now Playing back. After 10 minutes it stops and the
screen dims as before. While a show is arriving the screensaver waits.

A show is a `.show` file: a 32-byte header, a frame table and baseline JPEG frames
(`tools/showfile.py` packs and checks them). `firmware/tools/ui-preview` renders one through the real
drawing code: `render_c3 240 320 out/p some.show show`.

### Eyes (v1.4)

NowPlayingC3 1.4 (and NowPlayingTFT) can show **two glowing eyes** instead of Now Playing
(`app.enableEyes()`, PROTOCOL.md §12). Pick **Eyes** in the app's Display tab (or Serial `m 2`).
They live with the music:
- **Playing:** they bob on the beat with a little squash as each beat lands, and music notes float
  up. The app looks the song's tempo up (Deezer, by title and artist, like the lyrics) and sends it
  as TEMPO; the beat is worked out from the song position, so a seek or a pause stays in step. Above
  135 BPM they bob every other beat. Without a known tempo they sway gently instead of faking a beat.
- **A new song:** surprised for a moment, then happy.
- **Paused:** calm and looking around; bored after 1 minute; sleepy with Zzz (and the backlight
  dimmed) after 3 minutes. Pressing play wakes them up happy.
- **The cover's colour (1.5):** the phone picks the cover's most vibrant colour (and a second one
  for the bottom of the eyes) and sends it as COVER_COLORS; feelings keep their own colours (love
  pink, sad blue, angry red). A black-and-white cover leaves them cyan.
- **Feelings in the lyrics (1.5):** the phone finds them in each line (English, Hinglish, Hindi and
  Urdu words, any script) and sends them as LYRICS_MOODS; while a line with "pyaar" is sung the eyes
  turn to hearts, "aansu" brings tears, "sitaare" stars, "nach" a happy squint.

The full-screen lyrics (mode 1) are drawn on the cover's colours too (1.5): a dark gradient of it
behind and the words tinted with it; without colours they stay grey on black as before.

They're drawn fresh every frame by `src/ui/Eyes.h` (whole-number maths, no FPU needed) and
`src/ui/EyesScreen.h`, which sends only the boxes around what moved (and skips frames where nothing
did). They take no extra RAM: while they're up they live in the cover decoder's memory (about
29 KB on the C3, unused then), and their shapes are constant data in flash (`src/ui/EyesShapes.h`,
made by `firmware/tools/eyes-preview/gen_shapes.sh`). (1.4.0 asked for ~32 KB of new memory, which
a C3 with Bluetooth running doesn't have, so it went straight back to Now Playing; fixed in 1.4.1.) Serial prints `[eyes]` numbers every 10 s:
frames per second, how many were skipped and how long drawing and sending took. A sped-up preview
of the same code: `firmware/tools/eyes-preview/render.sh` (the `music` part).

If the Library says...
- *"can't install from the phone yet"*: the board runs a NowPlayingC3 from before 1.2 (step 2).
- *"no updater"* or *"an older updater"*: step 1.
- *"couldn't join the display's Wi-Fi"*: keep the phone close, tap Connect when Android asks;
  some phones also need Location on to find it.

The display stays off the strapping pins 2, 8 (blue LED) and 9 (BOOT). SPI runs at **40 MHz**;
use `TFT_SPI_FREQ 27000000` if long jumper wires give noise. Colours look like a negative:
`PANEL_INVERT false`; red and blue swapped: `PANEL_RGB_ORDER true`. The ST7789 has no panel
presets, so Serial `p` isn't offered; everything else (`b c k g s t save reset mem help`) is the
same as on NowPlayingTFT.

### Other screen: 1.8″ ST7735S (128×160)

The same sketch runs a 1.8″ **ST7735S** (what Adafruit's library calls `INITR_BLACKTAB`).
Small screens get a compact layout: a 100 px cover with the title and artist under it across
the whole width (long titles scroll). Portrait works best.

![NowPlayingC3 on a 128×160 ST7735S: playing, paused, waiting (shown 2×)](MusicLink/extras/preview/c3-st7735-preview.png)

Put these lines at the top of `config.h`, right under `#pragma once`, with that board's pins
(these are for SCK 4, MOSI 6, CS 7, DC 2, RST 3 and the backlight on 3.3 V):

```cpp
#define PANEL_DRIVER 7735       // ST7735S, 128x160
#define TFT_SCLK_PIN 4
#define TFT_MOSI_PIN 6
#define TFT_CS_PIN 7
#define TFT_DC_PIN 2
#define TFT_RST_PIN 3
#define TFT_BACKLIGHT_PIN -1    // BLK/LED wired to 3.3 V
#define TFT_SPI_FREQ 27000000   // 20000000 or 10000000 if the picture is garbled
#define DISPLAY_ROTATION 2      // portrait, the same way up as Adafruit's rotation 0 (0 = flipped)
```

Rotation numbers compared with Adafruit's `setRotation()` on a black-tab ST7735S: Adafruit 0 = 2
here, 1 = 3, 2 = 0, 3 = 1. Sideways (3 or 1) the text column is narrow, so add
`#define LANDSCAPE_LYRICS 0` there.

If the picture looks wrong:
- **Stripe of noise along two edges** ("green tab" module): add `#define PANEL_OFFSET_X 2` and
  `#define PANEL_OFFSET_Y 1`.
- **Everything a photo negative:** add `#define PANEL_INVERT true`.
- **Red and blue swapped everywhere:** add `#define PANEL_RGB_ORDER false`.

### Settings from the phone, lyrics (v1.1)

Both NowPlayingTFT and NowPlayingC3 take their display settings from the Music Link app
(brightness, contrast, black level, gamma, saturation, rotation, mode, lyrics beside the cover,
progress line), apply them at once (rotation re-lays out the screen and re-scales the cover),
remember them in flash (written 2 s after the last change) and report them back. `config.h`
only holds the defaults (`DISPLAY_ROTATION`, `DISPLAY_MODE`, `LANDSCAPE_LYRICS`,
`SHOW_PROGRESS`, …). Serial gained `r <0-3>` rotation, `m <0|1>` mode and `f <0-3>` flags.

* **Portrait now playing**: unchanged.
* **Landscape now playing**: cover left; title + artist at the top right; with lyrics beside
  the cover on, the current lyric line (white, word-wrapped) at the top of the column and the
  next one dimmer below it; on a line change they slide up while the old line fades out.
* **Lyrics mode — a kinetic "poster"**: full screen, black and white. The current line's words
  are packed into a centred block; each row uses the biggest Inter Bold size that fills the width
  (48, 36 or 28 px; rows with characters beyond those fonts fall back to SemiBold 20), and the
  layout changes from line to line (left stack, centred, one oversized key word). When a line
  starts its words cascade in (each rises ~10 px and fades in over 180 ms with a slight
  overshoot, 40 ms apart); then they light up one by one as they are sung — the time to the next
  line is split by word length: the word being sung is bright white, sung words white, the rest
  dim grey. On a line change the old block shrinks a size, drifts up and fades out. Instrumental
  gaps and the intro show three big breathing dots; unsynced lyrics advance evenly over the song;
  no lyrics → title, artist and "No lyrics".

![Full-screen lyrics mode](MusicLink/extras/preview/lyrics-preview.png)
![Landscape with lyrics beside the cover](MusicLink/extras/preview/landscape-lyrics-preview.png)

Animated: [`lyrics-animation.gif`](MusicLink/extras/preview/lyrics-animation.gif) (30 frames/s,
rendered by the real LovyanGFX code on the PC: `tools/ui-preview/render_c3.sh`).

Drawing: only the rows that changed since the last frame are repainted, in full-width 32-pixel
strips through one sprite (15 KB at 240 px; the two text sprites are freed for it in lyrics
mode), at most every 30 ms. A word lighting up repaints one row of text; a line change repaints
the block (~100 KB at 27 MHz ≈ 30 ms). On LovyanGFX the strip waits for its DMA transfer
(`waitDMA()`) before it is reused. RAM: the lyrics store is `MAX_LYRICS_BYTES` (6 KB) + ~3 KB.
Flash: the lyrics fonts are 197 KB (NowPlayingC3 1,142,428 B = 87 % of the default app partition).

Battery: the SuperMini's 5V pin feeds its 3.3 V low-dropout regulator, so a TP4056
charger's OUT+ can go straight to **5V** (no extra regulator; it runs down to about 3.5 V).

Memory: the same plan as NowPlayingTFT (~180 KB from the sketch, allocated at start, with the
same safety nets). The C3 has 400 KB of SRAM and no PSRAM; check the `[mem]` lines.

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
  cfg.maxLyricsBytes = 8192;                    // v1.1 lyrics budget (0 = no lyrics)
  cfg.displaySettings = false;                  // v1.1: true if you handle onDisplaySettings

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
  **Exception:** if only one artwork buffer fitted in RAM (`artBufferCount() == 1`), `art.data`
  is valid *during the callback only*: decode or copy it there.
  Compare `art.trackId` with `track().id`: art can arrive shortly after the track.
* **RGB565** art is `width*height*2` bytes of little-endian RGB565 (e.g. 240×240 = 112.5 KB per
  buffer, two buffers): only sensible with PSRAM. `maxArtBytes` is raised automatically.
* **v1.1 display settings** (PROTOCOL.md §9.2): set `cfg.displaySettings = true`, handle
  `onDisplaySettings([](const MusicLinkDisplaySettings& wanted) {...})` (values already clamped),
  and call `reportDisplay(inEffect)` with what you actually applied — the library sends
  `DISPLAY_STATE` after the phone's `HELLO` and after every change.
* **v1.1 lyrics** (§9.3): `cfg.maxLyricsBytes` (default 8 KB of text; RAM = that + ~3 KB, one
  fixed pool) enables them. `onLyricsChanged(const MusicLinkLyricsInfo&)` /
  `onLyricsCleared()` fire from `loop()`; read with `lyricsLineAt(positionMs)` (current line,
  binary search, seek-safe) and `lyricsLine(i, buf, cap)`. A `TRACK` for another track,
  `SESSION_CLEAR` and disconnects clear them.
* **v1.3 shows** (§11): `cfg.shows = true` keeps shows in the `spiffs` partition (INFO bit 5;
  the library answers the phone itself). `screensaver(id, delaySec)` says which one and when;
  `showOpen(id, size)` maps the whole `.show` file (zero-copy, valid until `showClose()`), read it
  with `musiclink::parseShowHeader()` / `showFrame()`; `onShowsChanged()` fires after an install,
  a delete or a screensaver change. NowPlayingApp does all of this with `app.enableShows()`.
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
currently own, and completed images are handed over by index, without copying. (If the second
buffer doesn't fit, it falls back to one, and the image is only valid inside `onArtwork`.)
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

NowPlayingTFT (classic ESP32 only): `esp32:esp32:nodemcu-32s` 1,101,931 (84 %) flash / 48,368 RAM;
`esp32:esp32:esp32` 1,101,931 (84 %); landscape / no backlight / progress / preset 2 1,101,931.
NowPlayingC3 (`esp32:esp32:esp32c3`): 1,142,428 (87 %) / 35,500 RAM (poster lyrics: Inter Bold
48/36/28); 7-pin / landscape / no backlight / progress 1,142,458; lyrics mode default 1,142,428.
On arduino-esp32 **2.0.17** (`nodemcu-32s`, v1.0 code): NowPlayingTFT 883,969 (67 %), SerialMonitor
620,041 (47 %) — the library and that example also build there (C++11).

Other display presets (CI): 240×320 / 320×240 / round on ESP32-C3 ≈ 1,094,000 (83 %);
T-Display-S3 on ESP32-S3 1,038,223 (79 %). At runtime the library additionally allocates
two artwork buffers (2 × `maxArtBytes`, PSRAM if present) and the display example ~18–25 KB of
sprites (one per text line + the clock: 20.5 KB at 240×240 and 240×320, 18.8 KB at 320×240,
~18 KB round, 24.5 KB on the T-Display-S3).
The two fonts are ~380 KB of the display example's flash. ESP32-C6 binaries are larger, so
leave some headroom there or switch to *Huge APP* when adding features (not for the C3 with
C3Updater: that needs the default scheme's two app slots).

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
  `MUSICLINK_CHECK_PRESETS` (also compile every display preset, and NowPlayingTFT without a
  backlight pin, in landscape, with the progress line and panel preset 2; default 1), `JOBS`.
  It works where `downloads.arduino.cc` is unreachable: the core is then installed from a
  local copy of the Espressif index without the upload-only `arduino:dfu-util` dependency,
  and Arduino's `ctags` is built from its GitHub source.
* GitHub Actions: run it after `arduino/setup-arduino-cli@v2` on `ubuntu-latest`.
* UI previews without hardware: `tools/ui-preview/render.sh` (NowPlayingDisplay),
  `tools/ui-preview/render_tft.sh` (NowPlayingTFT, TFT_eSPI stand-in) and
  `tools/ui-preview/render_c3.sh` (the shared UI on a host build of the real LovyanGFX, as on the
  C3: stills + GIFs of the lyrics animations) render every screen.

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
default scheme, but your additions may not). **Not with C3Updater / installs from the phone**:
Huge APP has no second app slot, so updates over Wi-Fi stop working. There, keep *Default* and
make the sketch smaller instead.

**Brownout / resets when the display turns on** → power the display from 3V3 with a decent
USB supply; long thin wires on the backlight can drop the voltage.
