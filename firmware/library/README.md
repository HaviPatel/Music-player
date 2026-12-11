# The Library

What the Music Link app's **Library** tab installs on a display: **programs** (PROTOCOL.md §10,
over the display's Wi-Fi) and **shows**, screensaver animations (§11, over Bluetooth). On every push
to the default branch, GitHub Actions builds every item here and publishes the result as the release
**library**:

```
https://github.com/havipatel/music-player/releases/download/library/library.json   the list
https://github.com/havipatel/music-player/releases/download/library/<file>         programs, pictures
```

The repo is public, so the app downloads these without logging in. Nothing secret goes in here:
the boards' pins only, never Wi-Fi details.

## Files

- `library.json`: the source list, with **boards** (FQBN + pin header) and **items**: a program
  (`"kind": "program"`, a sketch built for one board) or a show (`"kind": "show"`, a render script
  and how long each frame shows, `frameMs`).
- `boards/<board>.h`: the board's pins. The build puts it in front of the sketch's `config.h`;
  everything else keeps `config.h`'s default.
- `previews/`: a picture of each program on the screen (240 × 320 at 2×, PNG), shown on its card.
- `shows/<id>/render.py`: a show's frames. `render.py OUT_DIR` writes `frame_000.jpg`, … (baseline
  JPEG, all the same size, up to 320 × 320); the build packs them into `<id>-<commit>.show` and an
  animated WebP preview the app plays on the card. Needs numpy and Pillow
  (`python3 -m pip install numpy pillow`); `--shows-only` builds just the shows, no arduino-cli.
- `shows/xm5/`: **XM5**, matte black over-ear headphones in the WH-1000XM5 shape (my own model, no
  logo) turning on black: 48 frames of 240 × 240, 90 ms each, about 150 KB.

## Building it yourself

```
bash firmware/scripts/ci-build.sh                          # installs the core + libraries once
python3 firmware/scripts/build_library.py --out library-out
```

`library-out/` then holds the programs, the pictures and the published `library.json`:

| Field | Meaning |
|---|---|
| `id`, `name`, `summary` | what the card shows |
| `version` | must also appear in the sketch (e.g. `NOWPLAYING_C3_VERSION "1.2.0"`); the build checks |
| `build` | `<id>@<version>+<commit>`: the program reports it in INFO, so the app knows what's installed |
| `file`, `size`, `md5`, `sha256` | the program image; the app checks the download, the device the MD5 |
| `preview` | the picture's file name (a show's: its animated WebP) |
| `width`, `height`, `frames`, `frameMs` | shows only: what the file holds (the app reads the file itself) |
| `older` | programs only: earlier versions the app can roll back to, newest first (`version`, `build`, `file`, `size`, `md5`, `sha256`) |

## Earlier versions (Roll Back)

The release step removes every file the new build doesn't make, so the build carries earlier
programs forward itself (`--previous URL`, the published library.json; CI passes it): the
published build and its `older` list are downloaded again, checked and kept, up to 3 versions
per program, newest version first. In the source `library.json` a program can also have:

- `"broken": ["1.6.0"]`: versions never offered again (one that didn't start, say);
- `"keep": [{"version": "1.5.0", "commit": "<sha>"}]`: a version rebuilt from that commit's own
  tree when the published history doesn't have it (it seeded the history after the release had
  already dropped 1.5.0).

See docs/LIBRARY-ROLLBACK.md.

## Adding an item

1. Write the sketch (in `firmware/MusicLink/examples/`). It needs to:
   - take installs from the phone: `app.enableUpdateRequests(...)`, see NowPlayingC3's `updater_c3.h`;
   - report its build: `app.setBuildId(LIBRARY_BUILD_ID)`;
   - call `mlupdater::trialBegin()` first in `setup()` and `mlupdater::trialLoop()` in `loop()`.

   Without those the phone can't install the next program.
2. Add it to `library.json` with a preview picture, and push. The app shows it after **Check for
   Updates**.

## Adding a show

1. Write `shows/<id>/render.py` (any way of making frames: the XM5 one ray-marches a model with
   numpy). Keep the whole file under the display's 1.4 MB; 100–300 KB plays smoothly.
2. Add `{"id": "<id>", "kind": "show", "name": …, "summary": …, "version": "1.0.0",
   "render": "shows/<id>/render.py", "frameMs": 90}` to `library.json` and push. Bump `version`
   when the frames change: the app then offers **Update**.
