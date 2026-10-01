# Cross-language interop test (phone Kotlin ⇄ ESP32 C++)

Unit tests on each side only prove that each side matches the golden vectors. This harness runs
the **real Kotlin phone code** against the **real C++ firmware code**, packet by packet, in both
directions, and checks every decoded field against `docs/PROTOCOL.md`.

```
bash tools/interop/run.sh            # build + run everything (~35 s); exit != 0 on any failure
bash tools/interop/run.sh --fetch    # first download kotlinc + kotlinx-coroutines into build/deps
bash tools/interop/run.sh engine     # only one Kotlin part: d2p | raw | engine (check.py still runs)
```

Needs g++ (or `$CXX`), python3, a JDK 17+, kotlinc 2.x and the `kotlinx-coroutines-core-jvm` /
`kotlinx-coroutines-test-jvm` jars. kotlinc is taken from `$KOTLINC`, `PATH`, `$KOTLIN_HOME` or
`build/deps`; the jars from `$KOTLINX_COROUTINES_CORE_JAR` / `$KOTLINX_COROUTINES_TEST_JAR`, any
directory in `$INTEROP_DEPS`, `build/deps`, `~/.m2` or the Gradle cache. `--fetch` downloads them
from Maven Central and GitHub, never from Google Maven. No Android SDK and no Gradle are involved.

## What runs

| Piece | Code under test |
|---|---|
| `device_sim.cpp` (ESP32 stand-in) | `firmware/MusicLink/src/MusicLinkProtocol.cpp`: `Receiver`, `Reassembler`, parsers, art state machine, `Packetizer`, encoders. It emulates the `MusicLink.cpp` glue: ART_STATUS is notified at once, and a SEQ gap leads to SYNC_REQUEST from `loop()`, at most 1 per second. It also uses two art buffers and builds INFO the same way. Built with ASan/UBSan. Line protocol on stdin/stdout. |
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

Every session also checks the packet stream itself. Phone packets are at most min(MTU−3, 512) bytes,
SEQ is continuous per direction, and frames never interleave. Each ART_CHUNK is exactly one packet
of min(MTU−4, 511)−9 data bytes, offsets run sequentially and the CRC matches. Strings are valid
UTF-8 of at most 255 B. Three implementations of the §2 receiver (firmware, Kotlin, spec-in-Python)
must produce the same frames and gap counts. And every notification the device sent must be decoded
identically by the phone.

## Output

`build/out/<session>/`: `transcript.txt` (every packet: `W` phone wrote, `D` delivered after fault
injection, `N` device notified, with decoded annotations), `events.jsonl` (what the firmware
decoded), `intent.json` (what the phone meant), `phone.log` (LinkEngine's log), `art/` (images
sent and received). `build/out/diff/` holds the differential cases.

## Known failures

These tests fail on purpose until the bugs are fixed:

| Test | Bug |
|---|---|
| `engine/player-reopened` | After SESSION_CLEAR, the same track comes back with neither artwork nor ART_CLEAR. `LinkEngine` keeps `lastOk`/`clearedTrackId` across SESSION_CLEAR, but the firmware drops its image. |
| `engine/too-large`, `engine/no-memory` | `LinkEngine` keeps streaming every chunk of a transfer that the device refused. |
| `engine/reorder-then-1s` | One reordered packet pair makes the device ask for 2 full syncs, so the whole image is sent 3 times. |
| `d2p/info` (MusicLink::begin() case) | `snprintf(fwName[48])` cuts the firmware name inside a code point, so INFO carries invalid UTF-8. |
| `reference/packetize` | `tools/protocol_vectors.py` `packetize()` has no 512-byte cap at MTU ≥ 516. |
| WARN only | The `session_mtu23` golden vector splits ART_CHUNK frames over 2 packets, which goes against the §5 chunk sizing. |
