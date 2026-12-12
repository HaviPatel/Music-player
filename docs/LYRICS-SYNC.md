# Lyrics that match the music

Havi (Dec 12): a lot of songs show lyrics that don't line up with the audio. He also asked that
fixing it never loses lyrics for songs that only have one version, even when that version
isn't timed for the recording that plays. App only; no display program change, no protocol change.

## Why lyrics drift

1. **Another recording.** LRCLIB often only has lyrics timed for a different version (single vs
   album cut, a sped-up edit, a version with a longer intro). Their times are right for that
   version, not this one.
2. **Our clock.** The phone told the display the position only on play, pause, seek and every
   5 s, and resent only when the display was more than 750 ms off. Some players also report
   their position once and then drift without saying so.
3. **Headphone delay.** Bluetooth headphones play audio some 100-300 ms after the phone says it
   is playing; this differs per pair and the phone can't measure it.

## What the app does now

### Pick the right version, keep the rest (`LrcLib.pickBestFound`, `LyricsFit`)

- Lyrics whose length is within a few seconds of the song win, synced before plain, as before.
  An exact match that is plain or in another script no longer stops the search for a synced one.
- When nothing is close, a version with the **same title** at another length is kept (it used to
  be dropped). Plain lyrics are always kept and shown as they are.
- A far version's times are fitted to the song (`LyricsFit.plan`):
  - within 2 s: as is;
  - a sped-up / slowed / nightcore title on either side: every time scaled by the length ratio
    (exact for a speed change);
  - a shorter song where the last line would start after its end (or within 3 s of it): scaled;
  - otherwise as is (the difference is usually an intro or ending), and the nudge fixes the rest.
- The AI-improved copy and the prefetched next song get the same fit. Disk cache moved to
  `lyrics4/` so old copies picked by the old rules are fetched again.

### Lyrics timing nudge, per song (`LyricsNudge`, `LyricsService.nudgeLyrics`)

- Display ▸ "Lyrics Timing for This Song": Earlier / Later in 0.5 s steps (up to ±15 s), and
  "Use the Lyrics' Own Timing" to clear it. Shown in Lyrics mode for timed lyrics only.
- The Display Mode widget shows the same − / + row when stretched to two rows tall; the
  approved 2x1 glass is unchanged.
- Saved per song (SharedPreferences `lyrics_nudge`, keyed by a hash of the song, last 500 songs).
- The shift is applied to line times before they go out, so the word-by-word sweep moves with
  them (WordTiming re-times words from line starts). Taps are collected for 0.7 s, then the lyrics
  go out once, the same way the AI-improved copy does; drawn word pictures are kept (keyed by
  text). The progress bar, Eyes and Album are not shifted.
- Positive = lyrics later (they ran ahead of the singing).

### Tighter clock (`PositionDrift`, `PlaybackSync`)

- While a song plays, `MediaSessionMonitor` re-reads the player's position once a second and
  takes it when it disagrees with the last callback by 150 ms or more.
- The display gets a fresh PLAYBACK when its picture is more than 300 ms off (was 750 ms).
  A PLAYBACK frame is only a few bytes, so this stays light on the C3's link.
- A playing position is sent 60 ms ahead (`LINK_LEAD_MS`) for the queue and Bluetooth trip.
  Headphone delay is left to the nudge, since it differs per pair.

## Tests

`LyricsFitTest`, `PositionDriftTest`, `LyricsAheadTest` (far same-title fallback),
`ModeWidgetMathTest` (timing row), `PlaybackAndArtMathTest` (tolerance, lead), and the interop
sessions (device position = phone position + lead). Made-up lyric lines only.

## Later

- A per-headphones offset (remembered per Bluetooth audio device) on top of the per-song nudge.
- LRCLIB word tags (docs/WORD-TIMING.md) would also give exact word times.

Not tried on the board yet.
