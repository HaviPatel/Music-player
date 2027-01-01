# Music Link

Show what **Apple Music** is playing on your Android phone on an **ESP32** (title, artist,
album, album art, play state and progress) and control playback from the ESP32: play,
pause, next, previous and seek.

```
 Android phone                                          ESP32
 ┌───────────────────────────────┐   Bluetooth LE   ┌──────────────────────────────┐
 │ Apple Music                   │                  │ MusicLink library            │
 │   │ (MediaSession)             │  track, state,   │   onTrackChanged()           │
 │   ▼                           │  album art ────► │   onPlaybackChanged()        │
 │ Music Link app ───────────────┼──────────────────┤   onArtwork()  → your screen │
 │   ▲                           │ ◄──── commands   │   play() pause() next() ...  │
 │   └ play/pause/next/previous  │                  │                              │
 └───────────────────────────────┘                  └──────────────────────────────┘
```

| Part | Where | What |
|---|---|---|
| Android app | [`android/`](android) | Kotlin + Jetpack Compose with an iOS / Apple Music look. Reads Apple Music's media session and keeps a BLE link to the ESP32 in the background. |
| ESP32 firmware | [`firmware/`](firmware) | Arduino library **MusicLink** (NimBLE) plus two examples: `SerialMonitor` (no extra hardware) and `NowPlayingDisplay` (Apple Music style screen on an SPI TFT). |
| Protocol | [`docs/PROTOCOL.md`](docs/PROTOCOL.md) | The BLE contract between the two, with golden test vectors. |
| Web player | [`web/`](web) | What your phone plays on Apple Music, as a website (no ESP32): the cover, Up Next and lyrics that light up word by word like the display's, with play / pause / skip / seek on the phone, and a full-screen moving-lyrics mode you can switch on or off, through the app's Web Player ([`docs/WEB-PLAYER.md`](docs/WEB-PLAYER.md)). Live at **https://havipatel.github.io/Music-player/** (GitHub Pages, `.github/workflows/pages.yml`). |

## How it fits together

* The **ESP32 tells the phone what it needs.** It sends its artwork size, format (JPEG or RGB565)
  and byte budget in a readable INFO characteristic. The phone crops, scales and compresses the
  cover to exactly that, so any display works without changing the app.
* **Artwork** is sent in chunks with a CRC-32 check and an acknowledgement. Track and play-state
  updates jump ahead of artwork chunks, so the screen updates instantly even mid-transfer.
* The ESP32 receives the **position** as a timestamped value and extrapolates it locally, so
  progress bars move smoothly without the phone sending updates every second.
* The app runs as a **foreground service** with auto-reconnect, and can start on boot.
* The app's **Library** tab installs programs on the display with one tap (ESP32-C3 with the
  C3Updater next to the music). GitHub Actions builds them from [`firmware/library`](firmware/library)
  and publishes them as the release `library`. The phone starts the display's updater over Bluetooth,
  joins its own hotspot and sends the program over Wi-Fi. A new program that doesn't start properly
  three times sends the display back to the updater, so nothing needs a USB cable
  ([`docs/PROTOCOL.md`](docs/PROTOCOL.md) §10, [`firmware/README.md`](firmware/README.md)).
* The Library also has **screensavers** (shows): animations the display keeps in its spare flash
  and plays by itself once the music has stopped for a minute. They go over Bluetooth while the
  music keeps playing (§11). The first one is **XM5**: black over-ear headphones turning on black.
* **Eyes** (Display tab ▸ Eyes, NowPlayingC3 1.4): two glowing eyes that bob on the song's beat
  (the app looks the tempo up on Deezer), look surprised at a new song and fall asleep when the
  music stays paused (§12). Since 1.5 they take the cover's colour and react to feelings in the
  lyrics (heart eyes for "pyaar", tears for "aansu"), and the lyrics screen uses the cover's colours
  (§13). Hindi and Urdu lyrics are romanized the way people type them (Hinglish / Roman Urdu).
* **AI lyrics** (Settings ▸ AI Lyrics, optional): with your own free OpenRouter or NVIDIA key,
  NVIDIA's Nemotron 3 Ultra reads each new song once, finds every line's feeling by its meaning and
  romanizes Hindi, Urdu, Punjabi and other scripts the way fans type them; answers are saved per
  song. `tools/lyrics-ai` measures it (97% of feelings right vs 52% for the word lists).
* **3D covers on the phone** (Settings ▸ This Phone, Android 13+): the cover on the app's Now Playing
  screen drifts slowly in 3D, nearer parts moving more, and pulses with the beat. A depth model
  (Depth Anything V2 Small) runs on the phone once per cover, so the cover never leaves the phone
  (the beat's tempo is looked up on Deezer by title and artist).
  `tools/depth-covers` checks the model and the shader.

---

## 1. Flash the ESP32

Full details are in [`firmware/README.md`](firmware/README.md). In short, using the Arduino IDE 2.x:

1. Add the ESP32 board package (*Boards Manager* URL
   `https://espressif.github.io/arduino-esp32/package_esp32_index.json`) and install **esp32 3.3.x**.
2. Install the libraries **NimBLE-Arduino 2.x** and, for the display example, **LovyanGFX**.
3. Copy [`firmware/MusicLink`](firmware/MusicLink) into your `Arduino/libraries/` folder.
4. Open an example from *File → Examples → MusicLink*:
   * **SerialMonitor**: works on any ESP32 board as-is. Use the BOOT button for play/pause
     (long press = next, double press = previous).
   * **NowPlayingDisplay**: pick your display in `display_config.h` (ST7789 240×240 or
     240×320, ILI9341 320×240, GC9A01 round, or LilyGO T-Display-S3) and wire it as shown in
     the firmware README.
5. Upload. The board advertises as `MusicLink-XXXX`.

Supported chips: ESP32, ESP32-S3, ESP32-C3 and ESP32-C6. The ESP32-S2 has no Bluetooth.

## 2. Install the Android app

**Download the APK** on the phone:
<https://github.com/havipatel/music-player/releases/download/app/MusicLink.apk> (the release
**app**, rebuilt on every push to the default branch; no login). Open it and allow your browser or
Files app to install it. Requires Android 8.0 or newer.

**Updates install from inside the app:** it checks GitHub when you open it (at most every 6 hours),
or tap *Settings → Check for Updates*. A newer build shows up at the top of Settings: tap
**Install**, then **Update** in Android's question. The first time, Android asks you to allow
installs from Music Link (*Allow Installs* takes you there). Your settings and devices stay; no
uninstalling.

Every build is signed with the same key (`android/app/musiclink.keystore`), so each one installs over
the last; its version is `1.2.<build number>` (`musiclink.versionBase` in `android/gradle.properties`
plus the GitHub Actions run number). The Actions tab also has every build as the **MusicLink-apk**
artifact, with `MusicLink-debug.apk` (unoptimized, for debugging) next to `MusicLink.apk`.

**First launch** walks you through the permissions:

1. **Notification access.** This is how Android lets an app read another app's "now playing". The
   app only looks at media-player notifications (as an artwork fallback) and ignores everything else.
   > **Android 13+ with a sideloaded APK:** the toggle is greyed out ("Restricted setting").
   > Open *Settings → Apps → Music Link → ⋮ → Allow restricted settings*, then enable
   > notification access. The app shows an **Open App Info** button for this.
2. **Nearby devices (Bluetooth).** Lets the app find and connect to the ESP32.
3. **Notifications.** Shows the small "Connected to …" indicator that keeps the link alive in the background.
4. Optional: **unrestricted battery.** Recommended on aggressive OEM skins (Samsung, Xiaomi …).

Then open **Devices**, tap your `MusicLink-XXXX`, and play something in Apple Music.

## 3. Write your own ESP32 sketch

```cpp
#include <MusicLink.h>

MusicLink musicLink;   // don't name it `link` (clashes with POSIX link())

void setup() {
  Serial.begin(115200);
  MusicLinkConfig cfg;
  cfg.artFormat = MusicLinkArtFormat::JPEG;
  cfg.artWidth = 240;  cfg.artHeight = 240;   // the phone scales to exactly this
  cfg.maxArtBytes = 32 * 1024;

  musicLink.onTrackChanged([](const MusicLinkTrack& t) {
    Serial.printf("%s — %s (%s)\n", t.title, t.artist, t.album);
  });
  musicLink.onPlaybackChanged([](const MusicLinkPlayback& p) {
    Serial.printf("state=%d position=%u ms\n", (int)p.state, (unsigned)p.positionMs);
  });
  musicLink.onArtwork([](const MusicLinkArtwork& a) {
    // a.data / a.length: a CRC-checked JPEG, e.g. lcd.drawJpg(a.data, a.length, x, y)
  });
  musicLink.begin(cfg);
}

void loop() {
  musicLink.loop();                  // callbacks run here, never on the BLE task
  // musicLink.togglePlayPause(); musicLink.next(); musicLink.previous();
  // musicLink.positionMs();         // live position, extrapolated between updates
}
```

The full API and the threading design are in [`firmware/README.md`](firmware/README.md#library-api).

---

## Building & testing

| What | How |
|---|---|
| Android APKs + unit tests | `cd android && ./gradlew :app:testDebugUnitTest :app:assembleRelease` (JDK 21, Android SDK 37) |
| Firmware host tests | `bash firmware/test/run_tests.sh` (g++, ASan/UBSan) |
| Firmware compile, all targets | `bash firmware/scripts/ci-build.sh` (needs `arduino-cli`) |
| Phone ↔ ESP32 interop | `bash tools/interop/run.sh --fetch` runs the real Kotlin link engine against the real C++ firmware parser |
| Golden vectors | `python3 tools/protocol_vectors.py > docs/protocol-vectors.json` |

GitHub Actions ([`.github/workflows/build.yml`](.github/workflows/build.yml)) runs all of these on
every push and publishes the APKs as an artifact.

## Troubleshooting

| Problem | Fix |
|---|---|
| ESP32 doesn't appear in **Devices** | Check the board is powered and the Serial Monitor shows it advertising. Only one phone can be connected at a time. On Android 11 and older, Location must be on to scan. |
| "Not Playing" although music plays | Grant notification access (see the Android 13+ note above). Under **Settings → Source**, choose *Any Music App* to use players other than Apple Music. |
| No album art on the ESP32 | Open **Settings → Diagnostics**: it shows the last artwork transfer's size and status, plus a preview of exactly what the ESP32 received. `TOO_LARGE` means you should raise `maxArtBytes` or lower the art size. |
| Link drops in the background | Allow unrestricted battery use for Music Link, and keep **Reconnect Automatically** on. |
