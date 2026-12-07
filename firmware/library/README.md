# The Library

What the Music Link app's **Library** tab installs on a display (PROTOCOL.md §10). On every push to
the default branch, GitHub Actions builds every item here and publishes the result as the release
**library**:

```
https://github.com/havipatel/music-player/releases/download/library/library.json   the list
https://github.com/havipatel/music-player/releases/download/library/<file>         programs, pictures
```

The repo is public, so the app downloads these without logging in. Nothing secret goes in here:
the boards' pins only, never Wi-Fi details.

## Files

- `library.json`: the source list, with **boards** (FQBN + pin header) and **items** (a sketch
  built for one board).
- `boards/<board>.h`: the board's pins. The build puts it in front of the sketch's `config.h`;
  everything else keeps `config.h`'s default.
- `previews/`: a picture of each item on the screen (240 × 320 at 2×, PNG), shown on its card.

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
| `preview` | the picture's file name |

## Adding an item

1. Write the sketch (in `firmware/MusicLink/examples/`). It needs to:
   - take installs from the phone: `app.enableUpdateRequests(...)`, see NowPlayingC3's `updater_c3.h`;
   - report its build: `app.setBuildId(LIBRARY_BUILD_ID)`;
   - call `mlupdater::trialBegin()` first in `setup()` and `mlupdater::trialLoop()` in `loop()`.

   Without those the phone can't install the next program.
2. Add it to `library.json` with a preview picture, and push. The app shows it after **Check for
   Updates**.
