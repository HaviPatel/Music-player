# 3D covers check

3D covers (phone only, Android 13+, Settings ▸ This Phone ▸ 3D Covers): the cover on the app's Now
Playing screen drifts slowly as if seen through a moving camera, nearer parts moving more, with a
small zoom on the beat. The display is not involved.

How it works in the app:

* **Depth, once per cover, on the phone:** Depth Anything V2 Small (int8 ONNX, Apache-2.0, ~27 MB) on
  ONNX Runtime's CPU engine (2 threads) sees the cover at 266 x 266 and says how near each spot is;
  `core/art/DepthMap.kt` stretches that to a 256 x 256 grey map (2nd-98th percentile), grows the
  foreground 2 px and softens it 3 px so edges stretch instead of tearing. Saved in
  cacheDir/depth_maps (50 MB, least recently used out first, `DepthMapCache`), keyed by a CRC of a
  32 x 32 copy of the cover. Worked out only while Now Playing is open; the model closes a minute
  after it goes away. No network: nothing about the cover leaves the phone.
* **The shader** (`android/app/src/main/res/raw/live_cover.agsl`, `ui/screens/nowplaying/LiveCover.kt`):
  a slow Lissajous drift (17 s / 22 s), zoom 1.04 (+0.025 on the beat) so no edge shows, each pixel
  shifted by drift x (depth - 0.35), and a little sheen on the nearest parts on the beat. Until the
  map arrives the cover drifts flat, then the depth fades in (0.8 s). About 30 frames a second, and
  none while paused, with the screen off or the app in the background.
* **The beat** (`LiveCoverBeat`): the song's tempo from Deezer (TempoService, also looked up while a
  3D cover shows), locked to the song position like the display's eyes; unknown tempo = a slow breath.

This folder runs the same code outside the phone:

```sh
bash tools/depth-covers/run.sh     # -> build/live-covers.mp4 (+ build/covers/*-depth.png)
```

It draws three test covers (`make_covers.py`: layered landscape, a product render, a flat graphic
with big lettering), works out their depth maps with the app's `DepthMap` and ONNX Runtime for the
JVM (`src/Depth.kt`; same Java API as on Android), and renders the app's real `.agsl` file with Skia
(`preview.py`), so a shader that doesn't compile fails here, not on a phone. Needs a JDK 17+, curl,
unzip, ffmpeg and Python 3 with numpy, Pillow and skia-python.

`fetch_model.sh` puts the pinned model (Hugging Face onnx-community/depth-anything-v2-small, revision
4472b73, SHA-256 checked) into android/app/src/main/assets/depth/; CI runs it before building, and
the 27 MB file stays out of git. A build without it still works: covers drift flat.

Numbers (Dec 15, 2026): ~0.25-0.35 s per cover on 2 threads of a server CPU (phones: roughly 0.3-1 s);
APK about 38 MB instead of 2.9 MB (engine 13.7 MB compressed, arm64 only; model 21 MB compressed).
Flat graphic covers can wobble a little at shape edges (the model sees a circle as a ball).

ONNX Runtime's Android package registers a start-up hook that loads its engine and sends usage
telemetry; the app's manifest removes it, and `DepthEstimator` sets `ORT_DISABLE_TELEMETRY`.
