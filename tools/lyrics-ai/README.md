# AI lyrics test kit

The app's AI lyrics (`android/.../core/lyrics/LyricsAi.kt` + `LyricsAiClient.kt`) ask NVIDIA's
**Nemotron 3 Ultra** (550B, open weights) about each new song once:

* each line's **feeling by meaning**, for the eyes (v1.5 §13), where the word lists
  (`LyricMoods.kt`) only see words;
* for lines not in Latin letters, the **romanization fans type** (Hinglish, Roman Urdu, romanized
  Punjabi...), where the rules (`Romanizer.hinglish`, `UrduRoman`) guess.

This kit runs that exact code against the real model on `cases.txt` and scores it next to today's
word lists and romanization (ICU4J stands in for android.icu), so a prompt change can be measured
before it ships.

```sh
OPENROUTER_API_KEY=sk-or-... bash tools/lyrics-ai/run.sh   # free model, thinking off (what the app does)
bash tools/lyrics-ai/run.sh --key-file my.key --paid      # the paid model
bash tools/lyrics-ai/run.sh --key-file my.key --thinking  # let it think first
bash tools/lyrics-ai/run.sh --offline                     # word lists only, no key
bash tools/lyrics-ai/run.sh ... --only Khamosh            # one song
```

Reports go to `build/report-<variant>.md` (every line: expected, word lists, AI) and the model's raw
answers to `build/raw-<variant>.txt`. Needs a JDK 17+, curl and unzip (kotlinc and ICU4J are
downloaded once). Not run in CI: it needs a key, and free plans count requests (OpenRouter's free
plan: about 50 a day; one run is one request per song).

## How it asks

* A song boils down to its distinct lines (a chorus is asked once); one request per song (up to 90
  distinct lines), the model's thinking switched off, temperature 0.2.
* Answers are short: `12|sad|tere bina jiya jaye na` (number, feeling, romanization only for lines
  not in Latin letters). The parser forgives thinking tags, code fences, bullets and spacing, and
  skips an unknown feeling or an implausible romanization (wrong script, far too short or long).
* Anything missing or rejected keeps the word-list version (`LyricsAi.merge`), so it can only help;
  under 80% of lines answered and the answer is dropped.
* The app saves the result per song (`lyrics-ai`, keyed by the song and `PROMPT_VERSION`), so a song
  is only ever asked once; bump `PROMPT_VERSION` when the prompt changes.

## Results (Dec 8, 2026; 7 songs, 64 lines, 35 in Devanagari / Urdu / Gurmukhi)

| | word lists | Ultra, free | Ultra, paid | Ultra, free, thinking |
|---|---|---|---|---|
| feeling right (64 lines) | 52% | 94% | **97%** | 64% (1 song failed) |
| feelings caught (47 lines with one) | 34% | 100% | 100% | 57% |
| romanization likeness (35 lines) | 66% | 95% | 95% | 64% |
| time per song | — | 2.8 s | **0.7 s** | 58 s |
| tokens per song (in + out) | — | 660 + 82 | 660 + 81 | 658 + 2004 |

* The misses: in a sad song it calls plain lines sad too ("The coffee's cold" in a breakup song);
  romanization differences are spelling variants (yeh / ye, kahu / kahoon, chai / chaaye).
* Thinking makes it slower and worse here: off.
* Paid: about $0.0003 a song ($0.25 / $2 per million tokens in / out).
* The Punjabi song (Gurmukhi) gets 0% from today's code (the device can't draw it, so no lyrics at
  all); the AI romanizes it.

`cases.txt` is written for this kit (no real songs' lyrics); add lines there for new kinds of songs.
