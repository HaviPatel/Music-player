# Word timing: lyrics that light up word by word

Goal: on the full-screen lyrics, each word lights up when it is sung, karaoke style, without
more Bluetooth traffic (Havi's headphones already stutter during song changes).

## What's already there (v1.6)
- Drawn lyrics (PROTOCOL.md §14.3) already carry a sing time for every word: `at` in
  LINE_ART_BEGIN, in 1/1000 of the time from the line's start to the next line's start.
- The display already lights each word on its own clock (NowPlayingUI `kScene`: a word pops and
  brightens once the song position passes `t0 + (t1 - t0) * at / 1000`). The position comes from
  PLAYBACK, corrected every 5 s, so nothing is sent per word.
- What's weak is the timing itself: `at` is the line's time split by word length in bytes, over
  90% of the gap to the next line. Two visible faults:
  1. a line followed by an instrumental break spreads its words over the whole break (a 3 s line
     before a 20 s solo lights its last word 18 s late);
  2. letters aren't syllables ("strengths" is one beat, "lazily" three).

## Where timing comes from
| Source | Verdict |
|---|---|
| Word-synced lyrics (enhanced LRC `<mm:ss.xx>` tags) | Exact when there. LRCLIB has them only for a few songs; `Lrc.parseSynced` currently throws them away. Step 2. |
| Other word-synced services (Apple Music, Musixmatch, NetEase) | Need private tokens or unofficial APIs. Not used. |
| Listening to the audio | Apple Music's audio isn't readable by other apps. Not possible. |
| The AI (Nemotron) | It reads text, it can't hear when a word lands, and every request counts against the free plan's ~50 a day. Not worth a request for timing. |
| **Estimate on the phone** | Syllables per word + the song's tempo (Deezer BPM, already looked up for the eyes) + the line's slot. Works for every song, costs nothing. **Step 1.** |

## Step 1: the estimate (app only, no protocol change, no new frames)
`core/lyrics/WordTiming.kt` (pure Kotlin, unit-tested):
- splits the line exactly like `LineArtLayout` (spaces, more than 24 words join the last);
- weighs each word by syllables (vowel groups with the usual English silent-e/-ed/-es rules,
  1 per CJK character, a rough letter count for other scripts), plus one extra for the last word,
  which singers hold;
- time per syllable = half a beat at the song's tempo (tempo folded into 70–160 BPM, clamped to
  200–420 ms), 300 ms when the tempo is unknown;
- the sung part of the line = min(90% of the line's slot, 1.3 × the estimate). So a packed line
  fills its slot as before, and a line before a break is sung at a natural pace and then waits;
- unsynced lyrics (no real line times) keep spreading over 90% of their slot.
LinkEngine re-times each drawn line right after the painter draws it, with the line slot the
display uses (same rules as its `kStart`). Same frames, same bytes: Bluetooth traffic unchanged.

## Step 2: exact times when the lyrics have them
Keep LRCLIB's `<mm:ss.xx>` word tags (LyricLine + the lyrics cache), and use them for `at` when the
drawn line has the same words (not after romanization changed the words). Touches the lyrics
cache, which the mood thread is also changing, so it goes in after that lands.

## Step 3: a karaoke sweep on the display (done: display program 1.6.2, Dec 11)
Instead of the whole word popping at once, the light sweeps through the sung word from its `at`
to the next word's `at` (capped at 1.5 s, so a word before a pause doesn't crawl). The last word
sweeps over 1.5 x the line's average word (250-900 ms, never past the line's end; 600 ms for a
one-word line). No new protocol fields: the next word's `at` is the end. Phone-drawn words split
their colour per pixel with a 4 px soft edge (`kBlitArt`); words the display draws itself are drawn
twice with clipping (LovyanGFX `setClipRect`, TFT_eSPI `setViewport`). Only the sung word's box is
redrawn, so the panel link stays light. Checked in the PC preview (`render_c3.sh` / `render_tft.cpp`
variant `art-sweep`, which fails if the left of a half-sung word isn't lit and its right is); not
yet on the board.

1.6.4 (Havi: "works perfectly but not smooth", no bounce wanted): the sung-word lift and the entry
overshoot are gone; the light's edge fades over 14 px with a smoothstep and moves in 1/16 px steps
(it runs from fully unsung to fully lit, so nothing jumps at either end); font words grade the edge
in 3 px clipped strips; a sung word eases from full to 200 brightness over 300 ms once the next word
starts; frames come every 16 ms (was 30) while the light moves. No new memory.

## Later, if timing feels early or late
Bluetooth headphones play sound ~0.2 s after the phone reports it. If the words lead the voice, a
"Lyrics timing" slider in the app can shift line start times when lyrics are sent (one resend on a
change, nothing extra while playing).
