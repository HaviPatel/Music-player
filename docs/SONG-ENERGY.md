# Song energy: the eyes and lyrics follow each song's mood (plan, Dec 11 2026)

Goal: the Eyes animation and the lyric transitions speed up, soften or pulse with the song.
Calm parts: small, slow bob and soft, slow lyric fades. Building: everything ramps up. Peak
(usually the chorus): a big bob with a glow pulse on the beat and snappy lyric pops.

## What the phone works out

An **energy map** per song: a list of sections, each a start time and a level.

| Name | Level (0–100) | Typical part |
|---|---|---|
| calm | 15 | intro, quiet verse, outro |
| steady | 45 | a verse |
| building | 45 → next section | pre-chorus (the device ramps up to the next section) |
| peak | 100 | chorus, drop |

Where the levels come from, best first:

1. **The AI lyrics step** (already one Nemotron request per song, distinct lines only, so a chorus is
   asked once). Each answer line gets one more digit: `n|feeling|energy|romanized`, energy 0 calm,
   1 steady, 2 building, 3 peak. No extra request, so the free plan's daily limit is untouched.
   `PROMPT_VERSION` goes to 2, so saved answers are asked again once.
2. **A guess from the lyrics** when there is no AI answer (no key, refused, offline): lines sung
   2 or more times are the chorus (peak), the 1–2 lines before a chorus start are building, other
   lines are steady, the first four sung lines are calm; party and angry lines are at least steady,
   sleepy and sad ones calm (outside the chorus and the build).
3. **No lyrics at all**: a soft default from the tempo: calm for the first 10 seconds, then steady
   (slow songs) or a little above steady (above 118 BPM), calm again for the last 10 seconds when
   the length is known. No fake chorus.

Synced lyrics give each line a start time; long gaps between lines (8 s or more) become their own
section at the previous level (an instrumental break keeps the feel). Plain (unsynced) lyrics have
no times, so they use the default curve from (3).

Code: `core/lyrics/SongEnergy.kt` (pure Kotlin, unit tested), the energy field in
`LyricsAi.kt` (prompt + parser), `LyricLine.energy` (−1 = not scored).

## What goes over Bluetooth

One new frame, **SONG_ENERGY 0x14** (PROTOCOL.md §15, v1.7):
`trackId u32`, `flags u8` (bit0 from lyrics, bit1 from the AI), `count u8`, then `count` ×
(`startDs u16` start in tenths of a second, `level u8`: bits 0–6 level 0–100, bit7 ramp to the
next section).

* At most 48 sections, so at most 150 bytes, one packet on most phones.
* Sent **once per song, 3 s after the song starts** (not in the song-change burst, so it doesn't add
  to the headphone stutter), and once more only if the AI answer arrives later and changes the map.
  Again on a full sync.
* Only to devices with INFO `features2` bit2 (new). Older displays never see it.

## What the display does

`MusicLink::energyAt(positionMs)`: the level at the live position (ramps interpolated), or −1
without a map (then everything behaves exactly as today). The map is dropped on a `TRACK` for
another track.

Eyes (`Eyes.h`, `Face::setEnergy`, eased over about a second):
* the groove's bob and sway: 0.6× when calm up to 1.35× at peak;
* calm: the bob goes every other beat (half time); peak: every beat up to 135 BPM, as now;
* peak: the eyes swell a little on each beat landing (a glow pulse) and music notes float up faster;
* glances come less often when calm, more often at peak;
* a jump into a peak (from below steady) gives a quick happy pop, at most once every 20 s.

Lyrics (full-screen poster lyrics, `NowPlayingUI.h`): the word pop-in, stagger and fade-out
times are scaled: 1.5× when calm (softer, slower), 0.75× at peak (snappy). Drawn lyrics
(the phone's word pictures) move the same way, so they follow too.

## Order of work and other threads

* Own branch `claude/song-energy`, then merged onto the main branch once display program 1.6.1
  (the "Didn't start" fix) has landed.
* Shared files get small hooks only: `LinkEngine.kt` (one `updateEnergy()` like `updateTempo()`),
  `LinkScheduler.kt` (one queue), `LyricsAi.kt` (prompt + parser), `MusicLink.{h,cpp}`,
  `NowPlayingApp.h`, `NowPlayingUI.h` (the three timing constants). The word-by-word lyrics work
  also changes the AI answer format: the energy digit sits right after the feeling, so a word
  timing field can go after the romanization without clashing.
* Tests: SongEnergy unit tests, protocol vectors (`song_energy`), firmware host tests, interop.
* Not tested on the real board until Havi tries it.
