# Music Link — project notes for Claude

Android app (Kotlin/Compose, Apple-style UI) that streams Apple Music's now-playing info and
album art to an ESP32 over BLE; the ESP32 sends play/pause/next/previous back.
See `README.md` for the overview and `docs/PROTOCOL.md` for the wire protocol (authoritative).

## Layout
- `android/` — the app. Can't be built in the cloud sandbox (Google Maven is blocked); GitHub
  Actions builds it (`MusicLink-apk` artifact) and, on default-branch pushes, publishes the rolling
  release `app` (MusicLink.apk + app.json; `tools/publish_release.sh`, shared with `library`).
  In-app updates (`core/update/`, Settings ▸ App Update): app.json → download → SHA-256 →
  PackageInstaller session. versionCode = GITHUB_RUN_NUMBER, versionName = `musiclink.versionBase`
  (gradle.properties) + "." + run; every build uses the committed keystore, so no uninstalls.
- `android/wear/` — the Pixel Watch app (Wear OS, plain Compose, no Wear Compose libraries) +
  tile; same application id and keystore as the phone app (the Data Layer needs both). Phone side:
  `core/watch/` + `core/service/WatchListenerService.kt`. Names in `WatchCodec.kt` and
  `wear/.../WatchPaths.kt` must match. See `docs/WATCH-APP.md`. CI artifact `MusicLink-Watch`,
  also published as `MusicLink-Watch.apk` in the release `app`. Check: `./gradlew :wear:testDebugUnitTest :wear:assembleRelease`.
- `firmware/MusicLink/` — Arduino library (NimBLE-Arduino 2.x) + examples; `src/ui/` = the shared
  now-playing screen (header-only, used by NowPlayingTFT and NowPlayingC3).
- `tools/protocol_vectors.py` — reference encoder; regenerates `docs/protocol-vectors.json`.
- `web/` — the web player (Dec 29, the user's ask: "the same as the app but no ESP32"): one
  `index.html` (no build step) with the Now Playing look, three original demo songs synthesized with
  Web Audio (made-up lyrics, one Hindi with a Romanized toggle), the user's own files (jsmediatags from
  cdnjs for tags/cover, .lrc incl. word tags, plain text), word-by-word fill, gap dots, Earlier/Later
  timing, queue, manifest + icons for Add to Home screen. Published by `.github/workflows/pages.yml`
  (GitHub Pages, Source: GitHub Actions, default branch only) at https://havipatel.github.io/Music-player/.
  Also a claude.ai artifact (claude.ai/artifact/GkWKq4oF3NmjVgRNsTxA3S, artifact-wrapped copy).
  **Phone mode (Dec 29, the user's ask "play the real song playing on my phone"):** the app's Web
  Player (Settings ▸ Web Player, off by default; `core/web/`: `WebPlayerServer` plain java.net +
  `WebPlayerAuth` 6-digit code / one-time link → 128-bit keys, lockout, Host must be an IP, CORS only
  for github.io; `WebBridge` feeds it from the watch's flows) serves the page (assets/web/ from
  `tools/web-player/sync_assets.sh`, run by CI) and an API on port 8765; the page follows the phone
  (SSE), its buttons control it, the sound stays on the phone. On a computer use the address the app
  shows (https github.io can't call LAN http). docs/WEB-PLAYER.md. Not tried on the phone yet.
  **Phone first (Dec 29, the user: "Can't use on PC has to be on phone"):** "Open on This Phone" opens
  the github.io site with `#link=…&port=…`, which pairs with http://127.0.0.1 by itself (falls back to
  the app's own copy if the browser blocks it) and reconnects on later visits; Other Devices on This
  Wi-Fi (was "Computers on This Wi-Fi") is off by default (`webPlayerLan = false`, loopback only); no address box on the page.
  **Phone only (Dec 31, the user: no placeholder songs, no adding files, "just the current one playing
  on the apple music and up next"):** web/index.html was rewritten: no demo songs, synth, files or
  phone toggle; the connect card until paired; Up Next = the phone's queue (`/api/queue`, `/api/qcover`,
  cmd `queue` → skipToQueueItem; pictures from `MediaSessionMonitor.queueArt` when the player gives
  them); lyrics in the display's style (state `colors` from coverColorsOf, line `m` feelings, sung word
  pop, beat pulse with the tempo looked up while a browser watches, staggered line motion, drag to look
  around); every control is a phone command (seek no longer gated on canSeek), logged in the app as
  "From the browser: …". The claude.ai artifact is still the old demo copy.
  **Full-screen lyrics (Jan 1, the user: "put it as a side feature so that I could turn on or off"):**
  top bar button (T with speed lines) / K, off by default, remembered (`mlp.kin`): black screen, the
  kinetic-lyrics preview's patterns on a canvas (`kin`/`K` code in index.html, docs/WEB-PLAYER.md),
  driven by `PH.ents`, `time()` and the bpm; Back/Esc/✕ close it, full screen + Wake Lock while on.
  The glow is bloom (`kBloom`: lit-only light pass at 1/4 size, heat per word, blurred at 3 sizes,
  added with 'lighter'), not canvas shadows: the user found the shadow glow "forced and unreal".
- `tools/interop/` — real Kotlin link engine vs real C++ firmware parser.
- `hardware/shell/`, `hardware/laptop/` — 3D-printed cases (manifold3d generators + print-ready STLs).
  Laptop: 40 mm lid (display, C3 under it) on a 61 mm base, so the keys stay usable when closed.
  The laptop imports the shell's measured display/button/lip numbers; regenerate with
  `python3 hardware/laptop/generate_laptop.py` (it also checks the hinge sweep 0–180°).
- `hardware/pocket/` — the user's current build: screwed body + face cover (M3×5 screws into M3×4×5
  heat-set inserts) around their hand-built stack (66.5 × 37 × 15.9, C3 under the screen, battery
  at the back), BOOT pressed through the back, USB-C tunnel north. `generate_pocket.py` checks the
  stack doesn't touch the case. Firmware: hold BOOT 3 s = off (`BOOT_HOLD_OFF_MS`, light sleep).
  `generate_pocket_v2.py`: no screws. The laptop lid's faceplate (74 × 40, press-fit lip) on a 16.3 mm
  tray for the same stack, with the same USB-C/BOOT spots. It imports the laptop and v1 numbers.
  `generate_pocket_pro.py` is the finished design (it replaced v3, which the user rejected as
  unfinished). It makes Pro (76 × 42 × 18.3) and Pro Screw (76 × 48.4, a south chin).
  - Every visible curve is a continuous-curvature G3 blend (`g3_blend`, k ∝ sin², used via
    `cc_rect`/`profile`): plan corners with tangent length 7.6, front edge 1.35, back edge into a
    45° bed chamfer, window and logo squircle. Parts get `simplify(0.005)`, and solids added
    inside reach 0.5 mm into the wall, so meshes stay watertight after vertex merging.
  - Faceplate: the laptop type (the user's choice): a full plate (outer outline split at ZF with a
    0.3 V-seam), the glass pocket underneath (the screen board stays below), and a 1.2 × 2.0 lip
    with 45° ridges on all 4 sides clicking 0.2 mm into a groove in the 1.5 walls. Release pin
    hole in the back.
  - Lanyard: two side-by-side 3.5 mm holes on the right side, 8.5 from the north end, 6 apart,
    joined by a hidden semicircular tunnel (radius 3, the user's choice over a U with corners):
    one closed swept mesh (`sweep_xy`), teardrop section inside, blending into a round 3.6 opening;
    1.05 wall (`LANYARD_WALL`) towards the stack.
  - BOOT: a pill tab with a dimple, 1 mm further from the charging port (`BTN_SHIFT`) and 1.5 mm
    west (`BTN_SHIFT_X`, room for the battery).
  - Back: centred note mark. Pro Screw adds 2 M3 screws from the back into brass inserts in
    faceplate posts.
  - Cutters that meet the walls use other segment counts and nudged radii, so the mesh has no
    zero-length edges.
  The user wants Apple-level polish: no visible fasteners on the front, deliberate details.

## Checks
- `bash firmware/test/run_tests.sh` — firmware protocol tests
- `bash firmware/scripts/ci-build.sh` — compile all firmware examples (needs arduino-cli)
- `bash tools/interop/run.sh --fetch` — cross-language interop
- `cd android && ./gradlew :app:testDebugUnitTest :app:assembleRelease` — app (CI; run
  `bash tools/depth-covers/fetch_model.sh` first for 3D covers' model)
- `bash tools/depth-covers/run.sh` — 3D covers: the real depth model and shader on test covers
- **Standing rule from Havi (Dec 11 2026): build only for the ESP32-C3 and the NodeMCU-32S.**
  His words: "from now stop pushing to S3 only c3 and 32s". No ESP32-S3 or ESP32-C6 jobs in
  `build.yml` and no T-Display-S3 preset build; don't add them back unless he asks. The C3 job
  also runs the preset and variant builds. `ci-build.sh` run locally still builds every board.

## The user's hardware
- **In use now (Dec 2026):** the ESP32-C3 display (NowPlayingC3, the Library's `pocket-c3`
  program). Target the C3 first (about 320 KB RAM, no PSRAM), then the NodeMCU-32S.
- **Board:** NodeMCU-32S (ESP32-D0WD-V3, rev 3.1, 30-pin, no PSRAM) on an S/V/G expansion
  shield. Default board for all projects. Arduino board: "NodeMCU-32S" (`esp32:esp32:nodemcu-32s`).
- **Display:** red 2.8" ILI9341 TFT, 240×320 (needs inversion, so probably a normally-black IPS panel). Works with **TFT_eSPI +
  `ILI9341_2_DRIVER` + `TFT_INVERSION_ON`** (the standard `ILI9341_DRIVER` leaves it white;
  LovyanGFX's default `Panel_ILI9341` shows it mirrored with leftover content — don't use
  LovyanGFX for it). Rotation 0 = portrait. SPI 10 MHz (long jumper wires; 20–27 MHz may work
  with short ones). The ILI9341_2 init looks washed out (low GVDD/VCOM, zeroed bright end of the
  gamma table): after `init()` + `setRotation()` re-send the standard ILI9341 PWCTR1 0x23,
  PWCTR2 0x10, VMCTR1 3E 28, VMCTR2 86, GAMMASET 01 and E0/E1 gamma (NowPlayingTFT's
  `PANEL_TUNING 1`, see its `PanelTuning.h`).
  Wiring (known-good TFT_eSPI pins): MISO 25, MOSI 27, SCLK 26, CS 13, DC 14,
  RST −1 (display RESET tied to the board's EN/RST), backlight LED on **GPIO 33** (PWM).
- **Second board + display (NowPlayingC3):** ESP32-C3 SuperMini (native USB: Arduino board
  "ESP32C3 Dev Module", *USB CDC On Boot: Enabled*; BOOT = GPIO9, blue LED = GPIO8) with a 2.0"
  GMT020-02 (ST7789V, 240×320 IPS, 7- or 8-pin). Uses **LovyanGFX** (TFT_eSPI 2.5.43 crashes on
  C3 + core 3.x). Default example wiring: SCL 4, SDA 6, RES 10, DC 5, CS 7 (7-pin module: none
  → SPI mode 3), BLK 3 (PWM).
  **The user's actual, working C3 build** (their own `config.h`; `display_c3.h` reads these):
  **SCL 0, SDA 1, DC 3, RES 2, CS 4, BLK 6** (rewired for the pocket stack; it used to be SCL 4,
  SDA 3, DC 1, RES 2, CS 0, BLK 21), BOOT is the only button (the extra buttons are set to -1), and
  their config.h carries their Wi-Fi for C3Updater (never commit it). **`PANEL_INVERT true`,
  `PANEL_RGB_ORDER false`** (the defaults;
  confirmed correct on hardware), SPI **27 MHz** in their IDE config.h; the Library builds run **40 MHz** since display 1.9.5 / picture-c3 1.1.5
  (`boards/pocket-c3.h` `TFT_SPI_FREQ`, Dec 24, the user's choice; not yet seen on the board; if it
  shows specks or shifted rows, Roll Back to 1.9.4). 10 MHz is noticeably laggy.
  An earlier red/blue swap on album covers only was a code bug (JPEGDEC RGB8888 is 0xAABBGGRR),
  fixed in cbc023f — not a panel setting; don't "fix" covers by flipping panel flags.
  Chip: ESP32-C3 (QFN32) rev v0.4, single core 160 MHz, 4 MB embedded flash (XMC), 40 MHz
  crystal, USB mode USB-Serial/JTAG, MAC 44:bd:8d:4f:68:1c, shows up as COM5. NowPlayingC3 uses
  930,452 B flash (70% of 1,310,720) and 32,612 B static RAM; runtime free heap ≈ 52 KB
  (largest block ≈ 43 KB) once BLE + UI are up.
  **Power (current build):** SX 523450 1000 mAh Li-Po → TP4056 (USB-C, with protection) → OUT+/OUT−
  straight to the C3's 5V/G pins. No MT3608 booster any more, no power switch: holding BOOT 3 s is
  the soft off (light sleep), and a brownout restart (battery nearly empty) shows "Battery low" and
  switches off. TP4056 OUT+ is the battery itself and the battery is **soldered** (can't be
  unplugged), so plugging the C3's USB into the PC pushes USB 5 V into the battery (the TP4056's
  protection stops it at ~4.3 V). The user doesn't want a diode, so code goes on **over Wi-Fi**
  with two programs in the default scheme's two app slots: NowPlayingC3 (no Wi-Fi: linking it
  costs ~26 KB static RAM) and `examples/C3Updater` (Wi-Fi + ArduinoOTA, no BLE). Off, then hold
  BOOT 3 s again = update mode (NowPlayingC3 `updater_c3.h` boots the updater's slot, found via
  `src/MusicLinkUpdater.h`: NVS label + SHA-256); upload NowPlayingC3 to the "MusicLink-XXXX"
  network port. One short USB upload of C3Updater (with the user's config.h copied in) sets it
  up. Partition Scheme stays "Default". Keep any USB upload short.
  One of the user's two SuperMinis was flaky from the start (COM port dropping in a reset loop);
  recovery: hold BOOT while plugging in, enable *Erase All Flash Before Sketch Upload*, re-upload.
  Both screens share the library's `src/ui/` code (NowPlayingUI / NowPlayingApp / Inter fonts).
- **A friend's prototype:** a 1.8" ST7735S 128×160 ("black tab") on an ESP32-C3 (confirmed from his
  Adafruit_ST7735 sketch: initR(INITR_BLACKTAB), 27 MHz, setRotation(1) = sideways, which is
  LovyanGFX rotation 3), with SCK 4, MOSI 6, CS 7, DC 2, RST 3 and BLK on 3.3 V. It runs NowPlayingC3 with `PANEL_DRIVER 7735`
  and `DISPLAY_ROTATION 2` (that matches Adafruit's rotation 0); the config block is in
  firmware/README.md. Panels whose shorter side is under 200 px get NowPlayingUI's `compact()`
  layout; 240×320 renders are pixel-identical to before.
- **IMU:** sold as MPU6050 but is an MPU6500 (WHO_AM_I = 0x70); the Adafruit MPU6050 library
  rejects it — use raw I2C or a library that accepts 0x70.
- **Servos:** SG90-size and Feetech FS5103R, all continuous-rotation (speed only, no angle).
- **Phone:** Samsung (Android, One UI). Windows PC.

## Where this is heading
This is the first step toward a phone-controlled **display keychain** (custom thin PCB later;
prototype on the ESP32 + TFT above). Wanted features: now-playing as a vinyl-style disc made
from the album art, digital/analog clock, weather, photos sent from the phone, more later.
Ideas list: `docs/IDEAS.md`. The chosen plan is the **Library**: Claude writes programs (firmware)
and later shows (animations/pictures) in sessions and pushes them; GitHub Actions publishes them
as the release `library` with a list file (the repo is public, so the app needs no login).
**Programs: built** (PROTOCOL.md §10, v1.2):
- `firmware/library/` (items + `boards/pocket-c3.h` with the user's pins, previews);
  `firmware/scripts/build_library.py`; the CI job `library` publishes on pushes to the default
  branch.
- App: Library tab (`ui/screens/library`), `core/library/` (LibraryManager, UpdaterClient,
  DeviceHotspot = WifiNetworkSpecifier, Android 10+, LibraryCatalog).
- Flow: BLE UPDATE_MODE(secret) → UPDATE_STATUS(READY, ssid) → C3Updater 2.0 restarts in phone mode
  (own hotspot `ssid`, WPA2 = the phone's per-device secret) → HTTP `POST /update` (multipart,
  X-Secret / X-Size / X-MD5; a wrong secret is 403, not 401) → the new program on trial.
- INFO carries `buildId` (`id@version+commit`), so the app shows Installed / Update.
- Safety net (`MusicLinkUpdater.h`): `trialBegin()` / `trialLoop()` / `trialConfirm()`, 3
  unconfirmed starts → updater, a 30 s loop-task watchdog during the trial; switching off or update
  mode confirms.
- The user's setup is done (Dec 7): C3Updater 2.1 on the board, and a phone install of NowPlayingC3
  1.2.1 from the Library works end to end. Open question for the user: a BOOT press to approve a new
  phone's first install (UPDATE_MODE is unauthenticated over BLE).

**Shows: built** (PROTOCOL.md §11, v1.3): screensaver animations.
- `.show` = 32-byte header + frame table + baseline JPEGs (`tools/showfile.py`). Library items of
  kind `show` (`firmware/library/shows/<id>/render.py`, `frameMs`); build_library.py renders, packs,
  makes an animated WebP preview; CI installs numpy + Pillow in a venv for it.
- Device: `MusicLinkShows.{h,cpp}` (portable ShowStore: raw "spiffs" partition, A/B directory,
  pinning, read-back verify), MusicLink `cfg.shows`, NowPlayingApp `enableShows()`: after the delay
  (60 s) without music, full screen for up to 10 min, then the usual dimming. NowPlayingC3 1.3.0.
- App: `core/protocol/Shows.kt` (frames, ShowTransfer with the 4 KB window), LinkEngine
  `installShow()` / `deleteShow()` / `setScreensaver()` / `shows`, LibraryManager installs shows over
  BLE, Library page "Screensavers" section (animated preview, Use as Screensaver, Remove, delay).
- XM5 (user's choices): matte black, no logo, own SDF model (`shows/xm5/render.py`). The user linked
  a Sketchfab WH-1000XM5 model (sketchfab.com/3d-models/…5d0f643f7c7749fe808fc56d376b17aa) but
  declined giving a Sketchfab token; a personal "Music Link" cloud environment allowing
  api.sketchfab.com and sketchfab-prod-media.s3.amazonaws.com exists for a later session.

**Eyes: built (PROTOCOL.md §12, v1.4, Dec 8)** — the user found the XM5 show choppy (stored JPEG
frames, ~11 fps) and asked for robot eyes in the style of the little desk robots' rounded glowing
eyes, with moods and emoji; then "the music reactions, super smooth and highly accurate".
- `firmware/MusicLink/src/ui/Eyes.h` (portable, header-only): Face (15 moods incl. Groove and
  Bored, springs, blinks, glances, squash-and-pop shape changes, particles) + an integer Canvas
  (Q4 points, Q12 scan, 4 sub-rows, nonzero winding, lids/smile clips, glow outlines, FNV
  signature) + MusicDirector (playing → Groove on the beat; new track → Surprised 0.75 s then
  Happy; paused → Neutral, Bored after 60 s, Sleepy after 180 s). The fixed shapes + sine table
  are constexpr data in flash (`EyesShapes.h`, generated by `tools/eyes-preview/gen_shapes.sh` from
  the builder in Eyes.h under EYES_SHAPE_BUILDER; run_tests.sh fails if it's stale). Canvas limits
  24 items / 28 contours / 10 active edges (measured peaks 16 / 18 / 6) → Canvas 16.3 KB.
- Beat lock: beats = positionMs × bpm / 60000 from song position 0 (assumes beat 0 at the start,
  so some songs sit off-beat); squash on landing; every other beat above 135 BPM; unknown tempo →
  a sway, never a fake beat.
- `src/ui/EyesScreen.h`: skips unchanged frames, sends only this + last frame's merged boxes in
  bands (blocking pushImage). Memory (20.7 KB) goes into lent blocks (`start(Block[], n)`, best
  fit, heap only for what doesn't fit): NowPlayingUI `lendMemory()` / `returnMemory()` hands over
  the JPEGDEC object's memory (17.9 KB, placement new), the decode band (11.2 KB on 240×320) and
  the cover copy if any; so the eyes need 0 new heap. **1.4.0 bug (user, Dec 8):** picking Eyes
  showed Now Playing — the eyes wanted ~32 KB new heap (+23 KB transient for the shapes), the C3
  didn't have it, syncEyes fell back to mode 0. Fixed in NowPlayingC3 1.4.1. Host round trip test:
  `render_c3 240 320 out art eyes-c3` (+ `eyes-c3-ref`, last frames must be identical). Host
  estimate ~35% of the screen per frame ≈ 16 ms at 27 MHz (40 MHz would help); not yet measured on
  the board — Serial `[eyes]` stats every 10 s, and `[eyes] on: … N of them new` at the start.
- NowPlayingApp `enableEyes()`, display mode 2 (Serial `m 2`, app Display tab ▸ Eyes, shown only
  when INFO bit 6 is set); the screensaver doesn't run while the eyes are up; backlight dims only
  when Sleepy. NowPlayingC3 1.5.0 (flash 93%).
- Protocol: INFO bit 6 = eyes, SET_DISPLAY mode 2, TEMPO 0x12 (trackId u32 + bpm×100 u16, 0 =
  unknown), sent once per track right after PLAYBACK and again on a full sync.
- App: `core/tempo/` (Deezer.kt pure + TempoService: only while an eyes display is connected,
  1.2 s debounce, memory + disk cache, unknown re-asked after 7 days, Deezer error answers not
  cached), LinkEngine `tempo` flow, ScreenMockup eyes face.
- Preview: `firmware/tools/eyes-preview/render.sh` (tour, music with a simulated phone, mood sheet).
  Mood triggers and the phone-gyro idea are in docs/IDEAS.md §3.
- **v1.5 (PROTOCOL.md §13, NowPlayingC3 1.5.0, the user's choices Dec 8):** INFO bit7;
  COVER_COLORS 0x13 (trackId, flags bit0 has colours, main RGB, second RGB) picked on the phone
  (`core/art/CoverColors.kt` Palette-like median cut + `coverColorsOf(Bitmap)`), once per track with
  artwork, after TEMPO; LYRICS_MOODS 0x53 (trackId, first, count, moods) after LYRICS_LINES, from
  `core/lyrics/LyricMoods.kt` (word lists, run in `Romanizer.prepare` on the original lines, cached
  in `lyrics3`). Device: MusicLink `cfg.colors`, `coverColors()`, `lyricMood(i)`; NowPlayingApp
  sets `Face::setTint(..., CalmOnly)` (feelings keep their colours) and `MusicDirector::cue` when a
  line with a feeling starts (eyes mode, playing); NowPlayingUI `setLyricColors` draws the poster
  lyrics on a dithered gradient of the cover colour with tinted words (off: pixel-identical to
  before). Romanization: `Romanizer.hinglish` (aa/oo, ch/chh, schwa syncope, common words) and
  `UrduRoman` (common song words + a rough guess; میں = main at line start, mein elsewhere).
- Lyrics v2's other effects (beat glow/bounce, filling gap dots, feeling particles,
  next-line preview) wait for later (docs/IDEAS.md §4; prototype `firmware/tools/lyrics-preview`).
  Script previews need Pillow with raqm and the Noto Devanagari / Nastaliq fonts (npm @fontsource
  packages, woff2 → ttf with fontTools).

**AI lyrics: built (Dec 8, app only, no protocol change).** The user asked for Nemotron ("the top
and best version") for lyric feelings + romanization.
- `core/lyrics/LyricsAi.kt` (pure: plan = distinct lines, one request per song up to 90 lines,
  prompt `PROMPT_VERSION`, answers `n|feeling|romanized`, forgiving parser, plausibility checks,
  `merge` over the word-list version, ≥ 80% answered), `LyricsAiClient.kt` (java.net, one retry,
  429/401/402 handling), `LyricsAiService.kt` (one at a time, pauses after refusals, cache
  `lyrics-ai`), `LyricsCacheFile.kt` (shared cache format). LyricsService publishes the word-list
  version first, asks after 2.5 s on the song, then publishes the AI version (the device gets the
  lyrics again); a saved answer goes out straight away.
- Key: OpenRouter `sk-or-` or NVIDIA `nvapi-`, by prefix (`LyricsAi.providerFor`); model
  `nvidia/nemotron-3-ultra-550b-a55b` (`:free` on OpenRouter by default; thinking off: on is slower
  and worse). Stored by `core/settings/AiKeyStore` in shared_prefs/ai_lyrics.xml, excluded from
  backups (res/xml/backup_rules.xml, data_extraction_rules.xml); pasted from the clipboard in
  Settings ▸ AI Lyrics (no text field in the UI kit). Never commit or log a key.
- `tools/lyrics-ai/run.sh` (cases.txt, original lines only) runs the real code against the model:
  free 94% / paid 97% of feelings right vs word lists 52%, romanization 95% vs 66%, 2.8 s / 0.7 s
  per song. The user's key is on OpenRouter's free plan (~50 requests a day). openrouter.ai is
  allowed in the user's Default cloud environment. NVIDIA's own API path is untested.

**Headphone stutter (Dec 11, app only):** `core/link/BulkPacing.kt` + `MusicWatch`. While music plays
through Bluetooth (`core/media/AudioRoute`: A2DP / LE Audio / hearing aid output, plus
`AudioManager.isMusicActive`), PLAYING *or BUFFERING*, and for 8 s after it stops: nothing bulky for
2.5 s after a song change, bulky frames (cover, lyrics, drawn lines) in packets of at most 244 B
(one LE data packet) with a pause after each (10 KB/s), and never CONNECTION_PRIORITY_HIGH. The
1.2.102 version paced only PLAYING, so a song change that passed through BUFFERING went out at full
speed on the fastest connection setting. GattClient asks for BALANCED once the link is set up.
No Bluetooth audio output: full speed.

**Display Mode widget (Dec 10, app only):** 2x1 home-screen widget with Lyrics, Eyes, Album
(Album = now playing, mode 0), from the approved render `mode-widget/design-render.html` in the
project files. `ui/widget/ModeWidget{Math,Renderer,Controller}.kt`, `res/layout/widget_mode.xml`.
Two bitmaps (panel + content with the lens; the lens bends the red icons under its rim like the
render's displacement filter, but can't see the wallpaper) and three invisible thirds for taps.
Follows `MusicLinkFacade.display`; any mode change slides the lens with the render's spring sent
as ~30 fps partial updates at 0.75 scale, then one full update. Taps go through
WidgetActionReceiver → `updateDisplay`; while disconnected the buttons open the app.

**Lyrics ahead, drawn lyrics, switch off (Dec 10, v1.6, NowPlayingC3 1.6.0):** the user picked
ideas 1 and 4 and asked for an app "turn off" (only off: waking stays on BOOT).
- Lyrics ahead (app only): `core/media/UpNext.kt` reads the player's queue; LyricsService looks up
  and AI-improves the next song while the current one plays (cache only, nothing sent early).
- Drawn lyrics (PROTOCOL.md §14.3): full 240x320 RGB565 frames (150 KB) don't fit BLE or the C3's
  RAM, so the phone draws each word of the current and next line as a 4-bit (else 2-bit) alpha
  picture (`core/art/LyricLinePainter.kt`, layout `core/lyrics/LineArtLayout.kt` = firmware
  kLayout), LINE_ART_BEGIN 0x54 + LINE_ART_DATA 0x55, only in LYRICS mode and 600 ms after a
  mode/lyrics/rotation change. Device: `LineArtStore` (3 slots, line i in slot i%3) in the UI's
  paused-cover copy, lent while full-screen lyrics show (`lyArtLend/lyArtReclaim`); NowPlayingUI
  only moves, fades and tints the pictures, and falls back to its own fonts when one is missing.
- Switch off (§14.2): POWER_OFF 0x41 → `NowPlayingApp::powerOff()` (same path as holding BOOT);
  app Display tab ▸ Turn Off Display (with a confirm), shown when INFO features2 bit0 is set.
- INFO v1.6: features2, lineArtBytes, screenWidth/Height after buildId (sent when any is set).
- Tests: firmware host `v16_*`, interop `run.sh v16`, app ProtocolV16Test / LineArtLayoutTest.
  Not tried on the board yet.
- **1.6.0 bug (user, Dec 11): "Didn't start" after installing.** In full-screen lyrics the cover
  copy sits in `copyArt_`, and `coverCopyOk()` only looked at `copy_`, so both low-RAM checks in
  NowPlayingApp::begin (before BLE, and < 40 KB after) kept the ~58 KB copy: on the board BLE then
  ran out of memory and every start failed the trial (§10.4). Also the first lend happened before
  `link_.begin()` (impl_ null), so the store never got memory. Fixed in 1.6.1: coverCopyOk counts
  the lent copy, `relendLineArt()` after begin, `MusicLink::dropLineArt()` re-sends INFO without
  drawn lyrics when the copy is freed. Host check: `render_c3 240 320 x - copycheck`.
- Rescue: the updater's "Didn't start" screen is Wi-Fi only (no BLE), so a forgotten display can't
  be found. App Library ▸ "Display Says Didn't Start?" (`LibraryManager.rescueDevice()`: the last
  display with a saved hotspot name + secret) installs over its Wi-Fi without Bluetooth, then
  reconnects (and saves the display again).
- **Roll Back (docs/LIBRARY-ROLLBACK.md, Dec 11):** the release keeps up to 3 earlier versions per
  program (build_library.py `--previous` carries them forward; library.json `broken` drops a version,
  `keep` rebuilds a pinned version from its commit). Published `older` list; app card "Roll Back"
  (`Rollback.target`: the newest earlier version the display ran, from `LibraryManager.seen`), over
  Wi-Fi via the rescue display when stuck. Library ▸ "Display Program" shows the live build or the
  last seen one / "1.6.0 didn't start". The phone keeps its last 3 program downloads.

**Word timing (Dec 11, app only, no protocol change):** drawn lines' `at` (when each word is sung)
comes from `core/lyrics/WordTiming.kt` instead of byte length: syllables per word (+1 for the held
last word), half a beat per syllable at the Deezer tempo (300 ms unknown), the sung part = min(90% of
the line's slot, 1.3 x the estimate), so a line before a break no longer spreads over the break.
LinkEngine re-times each line after the painter. Display program 1.6.2 (NowPlayingUI) adds the
karaoke sweep: the sung word fills from its `at` to the next word's (KDraw `lit`, `kSweepEnd`), on
both phone-drawn and font words; preview check `render_tft.cpp art-sweep`. 1.6.4 makes it smooth: no bounce, 14 px soft edge in 1/16 px steps, 16 ms frames while it moves. Plan and next step (LRCLIB
word tags, after the mood thread): docs/WORD-TIMING.md. Not tried on the board yet.

**C3 memory (Dec 11, display 1.6.3):** "Not enough memory for lyrics" after a few songs came from the
heap getting chopped up, not from lyrics piling up: LovyanGFX `loadFont()` mallocs ~5 glyph tables per
call and the karaoke code switches fonts many times a frame, and every Album/Lyrics switch (the app now
does it per song) deleted and re-created the 15 KB lyrics strip, with no retry when that failed. Now
`ui/LgfxFonts.h` loads each VLW font once before BLE starts and switches with `setFont` (`FontOps<G>`
hook in `ui/FontOps.h`; TFT_eSPI keeps loadFont), and the text sprites and lyrics strip are carved from
one block (`arena_`, LGFX `setBuffer`, sized for the biggest layout, never freed). Anything else: strip
32→16→8 rows, retried each second (`lyricsStarved()`); if that fails the app drops the cover copy and
drawn lines. Device reports free/largest/lowest heap every 5 s (frame 0x87 MEMORY, PROTOCOL §16) shown
in Display ▸ Display Memory. Serial `mem` prints arena and font bytes. New code must use
`useFont()`/`lyLoadFontPtr()`, never `loadFont` on the LGFX objects, and allocate sprites only in
`applySprites()`. Cost: ~13 KB of fonts + the arena stay held, so lyrics mode has a few KB less free than
1.6.2 at best, but it no longer shrinks song by song. Not tried on the board yet.

**View changes (Dec 11, display 1.6.5):** Album/Lyrics/Eyes and rotation changes no longer show the
strip-by-strip redraw: `NowPlayingApp` dips the backlight to dark (120 ms, ease-in), draws the new view
while dark, then brings it up (240 ms, ease-out), shaped by perceived lightness with gamma 2.2 to PWM
(`Dip`, `startDip`/`tickDip`). A new cover in Album mode for the current song does the same
(`coverDipWanted`, 100 ms out, blocking). Brightness changes from the phone glide via `updateBacklight`.
Not while Eyes run, a show plays, idle or test pattern; no backlight pin = old behaviour. +1.3 KB flash,
16 B RAM on the C3. Not tried on the board yet.

**Picture mode (Dec 11-12):** Havi wants Picture mode as its own Library program he can install any time,
never replacing Lyrics and Eyes (1.8.0 did; it is marked broken, Music player 1.8.1 is back to 1.6.5 behaviour,
and "Music player + Picture" `picture-c3` = the same sketch with `LIBRARY_PICTURE_MODE`: Album, Lyrics, Eyes, Picture). Originally:
Album or Picture, nothing else, with his photos and GIFs in high quality, plus pixel song art the phone
draws per song section from an AI scene plan (themes only, never the words). Protocol v1.9 (PROTOCOL §17),
notes in `docs/PICTURE-MODE.md`. Pictures are `pic-` shows sharing the 8 places with Library shows; song art uses `pic-art-a`/`-b`.
Keep `SongArt.Renderer` swappable (a free image AI may replace `PixelScenes`). Use made-up lines in tests.

- Song art v2 (Dec 12): Havi said song art only showed "premade" scenes (Neptune and shooting stars = STARRY_SPACE). Now the AI picks things from `PixelThings` sprites per part and the phone composes them (`Scene.COMPOSED`); the parser is forgiving; the no-AI fallback builds pictures from lyric words + feeling and never uses the space scene. Preview: /mnt/project-files/picture-mode/song-art-v2-preview.png.

**Eyes on the C3 (Dec 12):** 1.8.0 (Picture mode) dropped `app.enableEyes()` from NowPlayingC3.ino and 1.8.1 and 1.9.0 shipped without it, so Eyes vanished (Havi was angry). 1.9.1 / picture-c3 1.1.1 put it back; `firmware/test/run_tests.sh` now fails if either sketch stops calling it. Album, Lyrics and Eyes must always stay.

**Moving covers were scrapped (Dec 14):** Havi tried them on the C3 (display 1.9.0 to 1.9.2) and on the
phone (app 1.2.153 to 1.2.166) and said to remove them everywhere. All of it is gone: the app side
(CoverMotion*, PhoneCoverMotion, MovingCover, Settings ▸ Moving Covers, the Google/Gemini key), the
display side (`ui/CoverMotion.h`, `motionTick`) and the vectors. Frame 0x15 and INFO features2 bit4
stay reserved (PROTOCOL §18); the app clears the old saved answers and Google key once
(`settings/RetiredData`). Don't bring moving covers back unless Havi asks. AI keys stay locked with
Android Keystore (`settings/KeyLock`).

**Lyrics sync (Dec 12, app only):** lyrics timed for another version are kept and fitted (scaled for
sped-up/slowed titles or when a shorter song would cut off the last lines), never dropped; plain lyrics
always kept. Per-song "Lyrics Timing" nudge (±0.5 s steps) in Display and in the Mode widget when two
rows tall, applied to line times before sending (sweep follows). Player position re-read every second
(`PositionDrift`), PLAYBACK resent past 300 ms (was 750), playing position sent 60 ms ahead
(`PlaybackSync.LINK_LEAD_MS`; interop expects it). Details: docs/LYRICS-SYNC.md. Not tried on the board yet.

**3D covers (Dec 15, phone only, app only):** Havi wanted a "universal live album cover" on the phone
(not the display), chose a 3D depth drift (over living parts), no scraping of Apple's motion covers,
and the song tempo for the pulse (no microphone). On-device Depth Anything V2 Small (int8 ONNX,
Apache-2.0, pinned + SHA-256 by `tools/depth-covers/fetch_model.sh`, which CI runs; not in git) on
onnxruntime-android 1.32.0 (CPU, 2 threads), `core/art/DepthMap` (266 px in, 256 px map out,
percentile stretch, grow + blur), `DepthMapCache` (cacheDir/depth_maps, 50 MB LRU), `DepthEstimator`
(model copied to noBackupFilesDir once, opened on use, closed 60 s after Now Playing goes away),
`LiveCoverService` (only while the artwork is on screen: `setLiveCoverVisible`; one map held),
`LiveCoverBeat` (eyes-style beat lock; TempoService now also runs while a 3D cover shows). AGSL shader
`res/raw/live_cover.agsl` + `ui/screens/nowplaying/LiveCover.kt` in ArtworkView (Android 13+, else the
plain cover). Settings ▸ This Phone ▸ 3D Covers. APK ~38 MB (arm64-v8a only, compressed jniLibs).
ONNX Runtime's telemetry start-up provider is removed in the manifest and ORT_DISABLE_TELEMETRY set.
No album-art "memory leaks" were found (art is already capped at 1024 px; the notification tracker
keeps one icon per player app). Check: `bash tools/depth-covers/run.sh` (real model + the real shader
via skia-python). Not tried on a phone yet.

**Whole-repo review (Dec 23, display 1.9.4 / picture-c3 1.1.4):** fixed a debug-log deadlock
(`hostLog` takes the non-recursive stateMutex, so it's called after the lock), a SHOW_BEGIN build
string read past the frame (`utf8CutLength`, ASan test), a late cover for the previous song taking
the current cover's buffer, the picture note not retrying, the single art buffer case (C3 low RAM:
`artBufferShared()` keeps the cover copy), GIF decode crashes and memory blow-ups on the phone
(frames shrunk as read, giant frames refused), stale queue/actions after a player goes away, AI lyrics
published off the main thread, a song-art retry storm, watch cover races and repeated tile taps.
Speed: show/picture frames (XM5, photos, GIFs) are toned in place inside JPEGDEC's block and sent
one window per block (JPEGDEC hands out ~64x16 blocks; per-row windows were a big share of a frame),
pixel-identical in the host renders. JPEGDEC draws 1-channel (grey) JPEGs as stripes in RGB8888, so
build_library.py rejects non-RGB show frames (the phone's JPEGs are always colour). Open ideas:
DMA ping-pong for show frames (`JPEG_USES_DMA` + swapped RGB565 + `pushImageDMA`, needs the board),
BulkPacing tuning. (SPI 40 MHz: done in 1.9.5, see the C3 notes.) Not tried on the board yet.

Next: Canvas mode (live BLE streaming) later. An AI bot inside the app was parked in favour of this.

## Working with the user
- Plain, casual, jargon-free explanations with concrete analogies; no safety lectures.
- Works iteratively: brief instructions first, then build up through revisions.
- Codes with Claude Code in VS Code; no formal CS background.
