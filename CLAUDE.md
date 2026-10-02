# Music Link — project notes for Claude

Android app (Kotlin/Compose, Apple-style UI) that streams Apple Music's now-playing info and
album art to an ESP32 over BLE; the ESP32 sends play/pause/next/previous back.
See `README.md` for the overview and `docs/PROTOCOL.md` for the wire protocol (authoritative).

## Layout
- `android/` — the app. Can't be built in the cloud sandbox (Google Maven is blocked); GitHub
  Actions builds it and publishes the `MusicLink-apk` artifact.
- `firmware/MusicLink/` — Arduino library (NimBLE-Arduino 2.x) + examples.
- `tools/protocol_vectors.py` — reference encoder; regenerates `docs/protocol-vectors.json`.
- `tools/interop/` — real Kotlin link engine vs real C++ firmware parser.

## Checks
- `bash firmware/test/run_tests.sh` — firmware protocol tests
- `bash firmware/scripts/ci-build.sh` — compile all firmware examples (needs arduino-cli)
- `bash tools/interop/run.sh --fetch` — cross-language interop
- `cd android && ./gradlew :app:testDebugUnitTest :app:assembleRelease` — app (CI)

## The user's hardware
- **Board:** NodeMCU-32S (ESP32-D0WD-V3, rev 3.1, 30-pin, no PSRAM) on an S/V/G expansion
  shield. Default board for all projects. Arduino board: "NodeMCU-32S" (`esp32:esp32:nodemcu-32s`).
- **Display:** red 2.8" ILI9341 TFT, 240×320. Works only with **TFT_eSPI + the standard
  `ILI9341_DRIVER`** and TFT_eSPI's rotations. `ILI9341_2_DRIVER` leaves it white; LovyanGFX's
  default `Panel_ILI9341` shows it mirrored with leftover content — don't use LovyanGFX for it.
  Wiring (known-good TFT_eSPI pins): MISO 25, MOSI 27, SCLK 26, CS 13, DC 14,
  RST −1 (display RESET tied to the board's EN/RST), no backlight pin (LED tied to 3V3).
- **IMU:** sold as MPU6050 but is an MPU6500 (WHO_AM_I = 0x70); the Adafruit MPU6050 library
  rejects it — use raw I2C or a library that accepts 0x70.
- **Servos:** SG90-size and Feetech FS5103R, all continuous-rotation (speed only, no angle).
- **Phone:** Samsung (Android, One UI). Windows PC.

## Where this is heading
This is the first step toward a phone-controlled **display keychain** (custom thin PCB later;
prototype on the ESP32 + TFT above). Wanted features: now-playing as a vinyl-style disc made
from the album art, digital/analog clock, weather, photos sent from the phone, more later.

## Working with the user
- Plain, casual, jargon-free explanations with concrete analogies; no safety lectures.
- Works iteratively: brief instructions first, then build up through revisions.
- Codes with Claude Code in VS Code; no formal CS background.
