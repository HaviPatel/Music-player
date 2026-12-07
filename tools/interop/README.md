# Cross-language interop test (phone Kotlin ⇄ ESP32 C++)

Unit tests on each side only prove that each side matches the golden vectors. This harness runs
the **real Kotlin phone code** against the **real C++ firmware code**, packet by packet, in both
directions, and checks every decoded field against `docs/PROTOCOL.md`.

```
bash tools/interop/run.sh            # build + run everything (~35 s); exit != 0 on any failure
bash tools/interop/run.sh --fetch    # same, with the pinned kotlinc + kotlinx-coroutines (downloaded once)
bash tools/interop/run.sh engine     # only one Kotlin part: d2p | raw | engine | v11 | v12 (check.py still runs)
```

Needs g++ (or `$CXX`), python3, a JDK 17+, kotlinc 2.x and the `kotlinx-coroutines-core-jvm` /
`kotlinx-coroutines-test-jvm` jars. No Android SDK and no Gradle are involved.

* With `--fetch`: kotlinc 2.4.20 (GitHub release) and kotlinx-coroutines 1.11.0 (Maven Central,
  `repo.maven.apache.org` then `repo1.maven.org`; never Google Maven) are downloaded into
  `build/deps` if missing and always used, whatever kotlinc the machine has on `PATH`. Needs curl and
  unzip. Override the versions with `KOTLIN_VERSION` / `COROUTINES_VERSION`.
* Without it: kotlinc from `$KOTLINC`, `build/deps`, `PATH` or `$KOTLIN_HOME`; the jars from
  `$KOTLINX_COROUTINES_CORE_JAR` / `$KOTLINX_COROUTINES_TEST_JAR`, any directory in `$INTEROP_DEPS`,
  `build/deps`, `~/.m2` or the Gradle cache.

Compiled Kotlin classes are cached in `build/classes`, keyed on the source hash.

## What runs

| Piece | Code under test |
|---|---|
| `device_sim.cpp` (ESP32 stand-in) | `firmware/MusicLink/src/MusicLinkProtocol.cpp`: `Receiver`, `Reassembler`, parsers, art state machine, `Packetizer`, encoders. It emulates the `MusicLink.cpp` glue: ART_STATUS is notified at once; a SEQ gap sends SYNC_REQUEST at once from the gap callback (so before any ART_STATUS the same packet causes), and gaps within 1 s of the previous SYNC_REQUEST, including a sketch `requestSync()`, are ignored, not deferred (§6). It also uses two art buffers and builds INFO the same way as `MusicLink::begin()`. Built with ASan/UBSan. Line protocol on stdin/stdout. |
| `kotlin/src/*.kt` (phone) | The real `core/protocol/*`, `core/model/*`, `CoreLog` and `core/link/LinkEngine.kt`. `LinkTransport`/`LinkSetup`/`EncodedArt`/`ArtworkEncoder` are extracted verbatim from the app sources at build time (`extract_decls.py`). The only stubs are `android.os.SystemClock` (virtual time), `android.graphics.Bitmap` (identity only) and `android.util.Log`, all in `kotlin/stubs/`. |
| `check.py` | Verifies what the firmware decoded against what the phone meant. Every expected wire value (string truncation, trackId, CRC-32, chunk size, packetization) comes from the Python reference encoder `tools/protocol_vectors.py` or the spec formulas, not from Kotlin or C++. |

Scenario groups:

* **d2p**: the firmware encodes and packetizes every COMMAND (incl. SEEK_TO and its edge args), every
  ART_STATUS, SYNC_REQUEST and INFO at 7 MTUs. Kotlin `PacketReader` + `DeviceMessage` /
  `DeviceInfoCodec` must decode them identically, and the C++ and Kotlin enum names must agree.
  This group also runs differential tests: C++ `Packetizer` vs Kotlin `PacketWriter` (1344 cases),
  C++ `Reassembler` vs Kotlin `PacketReader` on 400 random faulty streams, UTF-8 truncation,
  trackId, CRC-32 and §3.1 extrapolation. check.py replays all of it against the Python reference.
* **raw** (`p2d-*`, `fault-*`): the phone's `PhoneFrames` + `LinkScheduler` + `ArtTransfer` +
  `PacketWriter` at MTU 23/185/247/512/515/517 send TRACKs with ASCII, accented, CJK, emoji,
  >255-byte and exactly-255-byte strings, plus PLAYBACK variants. Artwork ranges from 1 B through
  2047/2048/2049 B, exact chunk multiples and 30–40 KB to 32 KB+1 (TOO_LARGE), as JPEG and RGB565.
  It covers a mid-transfer track change, ART_CLEAR and SESSION_CLEAR mid-transfer, and
  NO_MEMORY/UNSUPPORTED_FORMAT. The device's event sequence must match exactly. `fault-*` drops,
  duplicates, swaps or corrupts single packets (TRACK parts, chunks, ART_BEGIN/END, SEQ 63→0). It
  checks the gap count, SYNC_REQUEST, ABORTED/CRC_MISMATCH and recovery on the next START.
* **engine** (`engine-*`): a closed loop. `LinkEngine` runs over a `LinkTransport` whose other end is
  device_sim, so ART_STATUS, SYNC_REQUEST and COMMAND from the firmware drive the engine. Checkpoints
  assert the device's state (track, playback, extrapolated position, exact artwork bytes) after full
  sync, pause, heartbeat, seek, supersession, the CRC_MISMATCH retry and give-up, drop/dup/reorder
  recovery, TOO_LARGE, NO_MEMORY, RGB565, a device without artwork, reconnect, and the player closing
  and reopening.
* **v11** (`v11/`, PROTOCOL.md §9) at MTU 23/185/517: `DisplayCodec.setDisplay` → firmware
  `parseSetDisplay` + `clamp` → `DISPLAY_STATE` (firmware encoder) → Kotlin `DeviceMessage.decode`
  must equal `DisplayCodec.clamp` of what was sent, also for raw out-of-range bytes, trailing bytes and
  short frames; `DISPLAY_STATE` after `HELLO` once the sketch has reported (`REPORT`). Lyrics built by
  `LyricsFrames.build` (multi-frame, 120-byte truncation on a code point, NUL removal, 8 KB and 500 B
  budgets, unsynced lines, `LYRICS_NONE`) must arrive line for line in the firmware `LyricsStore`;
  `lineAt` must match "last start ≤ position" for forward and backward seeks; lines for another track
  are ignored, a TRACK for another track and a disconnect clear. INFO with feature bits 2/3 and the
  trailing `maxLyricsBytes` is encoded by both sides byte-identically and decoded by Kotlin.
* **v12** (`v12/`, PROTOCOL.md §10) at MTU 23/185/517: `PhoneFrames.updateMode` with secrets from
  `UpdateSecrets.generate` (8 to 63 characters) → firmware `parseUpdateMode` → `UPDATE_STATUS` (firmware
  encoder; device_sim answers like NowPlayingC3 with an updater: READY + hotspot) → Kotlin decode;
  secrets the app would never send (short, long, space, dash, non-ASCII) come back `BAD_SECRET`. INFO
  with feature bit 4 and the trailing `buildId` (empty, normal, cut at 63 bytes) is encoded by both
  sides byte-identically and decoded by Kotlin.

Every session also checks the packet stream itself. Phone packets are at most min(MTU−3, 512) bytes,
SEQ is continuous per direction, and frames never interleave. Each ART_CHUNK is exactly one packet
of min(MTU−4, 511)−9 data bytes, offsets run sequentially and the CRC matches. Strings are valid
UTF-8 of at most 255 B, without U+0000. Every SEQ gap either sends a SYNC_REQUEST or falls within
1 s of the previous one (§6). Three implementations of the §2 receiver (firmware, Kotlin, spec-in-Python)
must produce the same frames and gap counts. And every notification the device sent must be decoded
identically by the phone.

## Output

`build/out/<session>/`: `transcript.txt` (every packet: `W` phone wrote, `D` delivered after fault
injection, `N` device notified, with decoded annotations), `events.jsonl` (what the firmware
decoded), `intent.json` (what the phone meant), `phone.log` (LinkEngine's log), `art/` (images
sent and received). `build/out/diff/` holds the differential cases.

## Known failures

None (as of 46d5c47). These tests guard the bugs this harness found, so keep them:

| Test | Guards |
|---|---|
| `engine/player-reopened` | SESSION_CLEAR makes the phone forget the acknowledged artwork and the ART_CLEAR, so the same track gets them again (§5). |
| `engine/too-large`, `engine/no-memory` | The phone stops streaming an image the device refused (§5). |
| `engine/reorder-then-1s` | One burst of SEQ gaps gives one SYNC_REQUEST and one re-sync; a later burst gets its own (§6). |
| `d2p/info` (`MusicLink::begin()` cases) | The firmware name in INFO is cut on a code-point boundary. |
| `reference/packetize` | `tools/protocol_vectors.py` applies the 512-byte packet cap. |
| `p2d-full-*` (U+0000 track), `diff/extrapolation` | U+0000 is stripped from strings and trackId (§3); the phone's position model clamps to the duration like the device (§3.1). |

## CI

On a GitHub-hosted `ubuntu-latest` runner, with `actions/checkout`, `actions/setup-java` (JDK 21;
17 also works) and `actions/cache` on `tools/interop/build/deps` (key:
`interop-deps-${{ hashFiles('tools/interop/run.sh') }}`), run `bash tools/interop/run.sh --fetch`.
The runner's g++, python3, curl and unzip are enough. It takes about 1–2 min: downloads (~95 MB, or
nothing when cached), about 25 s to compile, and about 15 s to run.
