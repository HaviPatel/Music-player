# Ideas

Where the keychain is heading: now-playing as a vinyl disc made from the album art, a clock,
weather, photos from the phone, a face with eyes, and more later. Idea 2 (the Library: programs and
shows) is built; idea 3's eyes are on the display with the music moods; the rest are plans.

## 1. Canvas mode: the app can show anything

The app makes the image and sends it over Bluetooth, the same way it sends album art today, and
nothing is stored on the C3. It can show:
- pictures;
- clock faces;
- text;
- animations: frames sent one after another, roughly 5–10 a second for the full screen, faster
  when only a small part moves.

It comes after the library below: it is for live things the phone makes on the spot.

## 2. Library: Claude makes it, the app installs it (the chosen plan; step 1 built)

There's no AI inside the app. You ask Claude in a Claude Code session ("make the XM5 headphones
rotating", "a clock face", "a snake game"). Claude makes it, checks it, shows you a preview, and
pushes it to GitHub. In the app, it shows up in a **Library** screen; tap **Install** and the app
pulls it from GitHub and puts it on the C3. No laptop.

**Two kinds of library items:**

| | Programs | Shows |
|---|---|---|
| What | whole firmware: the music player, a game, a new app | animations, picture sets, clock faces |
| Where they go on the C3 | the program slot (replaces what's running) | the C3's spare 1.4 MB storage area, unused today |
| How they get there | over Wi-Fi, through the updater that's already on the C3 | over Bluetooth, while the music player keeps running |
| Time | about 30 s to a minute | about 10–20 s |
| Phone needed afterwards | no | no: the display plays them by itself |

The music player becomes the main program and gains a player for shows. Then most installs are
shows (quick), and full programs are rare.

**How the pieces work:**
- **GitHub.** GitHub Actions builds every library item for your C3 (your pins are in the repo;
  your Wi-Fi password never is). It publishes them as a GitHub Release with a list file: name,
  preview picture, size, version.
  - The repo is public, so the app needs no login. Anyone can see the files, which is fine because
    nothing in them is secret.
  - The app can also say "update available" when a newer version is pushed.
- **Installing a program from the phone:**
  1. The app downloads the file.
  2. Over Bluetooth, it tells the C3 to go to update mode, so there's no BOOT holding.
  3. The phone joins the C3's MusicLink-XXXX hotspot. Android asks "connect?" each time; that's a
     system rule.
  4. The app sends the file over HTTP (simpler and more reliable from a phone than the IDE's
     ArduinoOTA way, which still works for the laptop).
- **Installing a show:** the app sends the file over Bluetooth into the storage area. You then pick
  it on the display or in the app (for example Now Playing ↔ XM5 animation).
- **Safety net (a must).** Claude can compile and preview here, but can't test on your hardware.
  If a new program fails to start 3 times in a row, the C3 goes back to the updater by itself, so
  you can reinstall from the phone. You never need the USB cable for it.
- **One-time setup:** one short upload from the laptop (like the updater's) to put on the versions
  that can do all this. After that, everything is from the phone.

**Order to build it in:**
1. **Built.** The pipeline, with the music player as the first library item: GitHub publishing
   (`firmware/library`), the app's Library tab, installs over Wi-Fi from the phone and the safety
   net (PROTOCOL.md §10, firmware/README.md "Installs from the phone").
2. **Built.** Shows: the storage area, the screensaver in NowPlayingC3, and sending over Bluetooth
   (PROTOCOL.md §11). The first show is the XM5 animation: 48 JPEG frames per turn, 150 KB. It plays
   at about 11 frames a second, which looks choppy: stored pictures are slow to unpack and send.
   That's why the eyes (idea 3) are drawn live instead.
3. Canvas mode (idea 1), for live things the phone makes on the spot.

*Earlier version of this idea, parked:* an AI chat bot inside the app that writes the content
itself. It would need an AI key and a paid request each time, and GitHub builds from the phone.
The library above gives the same result with the code written here, and checked before it
reaches the phone.

## 3. Eyes: a face for the keychain (music moods built, v1.4)

Two glowing robot eyes on black, in the style of little desk robots: rounded shapes that squash,
blink, look around and change with a mood. The engine is `firmware/MusicLink/src/ui/Eyes.h`; the
preview (`firmware/tools/eyes-preview/render.sh`) runs that same code and makes a video of every mood.

**Why it's smooth (and the headphones weren't):** the headphones were 48 stored pictures, each
unpacked and sent whole, so about 11 a second. The eyes are drawn fresh every frame from a few
numbers (how big, how open, where they look), like drawing with a ruler instead of playing a video.
Only the part of the screen that changes is sent: on average a third of the screen, about 17 ms at
27 MHz or 11 ms at 40 MHz, so 50–60 frames a second fit. Motion runs on the clock: a slow frame never
slows an animation down, it just skips ahead. Springs give every move a little bounce.

**Moods so far:** neutral (looks around, blinks), happy, love (heart eyes, heartbeat, hearts float
up), sparkle (star eyes, twinkles), groove (bobs to the beat, notes), surprised (!), sad (tears),
angry, sleepy (Zzz, slow blinks, drooping lids), dizzy (X eyes, stars circling), laughing (> <),
suspicious (squint, looks side to side), confused (?), wink. Switching to an emoji shape is a quick
squash-and-pop, like a blink.

**How the mood could change (to pick from):** think of a mood meter with two sliders,
*happy ↔ sad* and *sleepy ↔ excited*. Things that happen nudge the sliders, the face shows whatever
mood is nearest, and short reactions (surprised, love, dizzy, laughing) play for a few seconds on
top before it settles back.
- **Music (built, v1.4):** playing → grooving on the song's real beat (tempo from Deezer, locked to
  the song position); a new song → surprised, then happy; paused → calm, bored after a minute,
  sleepy with Zzz after three. Still to do: a song you like (or one you replay) → love.
- **The cover's colour (built, v1.5):** the eyes take the art's most vibrant colour (picked on
  the phone like Android's Palette, brightened to glow on black), its second colour shades the
  bottom of the eyes, notes come in a lighter shade; a black-and-white cover keeps the cyan.
  Feelings keep their own colours (love pink, sad blue, angry red: the user's choice). Preview:
  `firmware/tools/eyes-preview/covers.py` + `cover_demo.py`.
- **Lyrics (built, v1.5, word lists: the user's choice):** one feeling-word list per mood in four spellings at once: English,
  Hinglish / Roman Urdu (spellings boiled down: pyaar = pyar = pyaaar, ishq = ishk), Devanagari
  and Urdu script, with phrases first ("dil toota" is sad although "dil" is love), weak words
  (dil, baby, yaad) not enough alone, word endings (sitar* → sitaron). It runs on the phone on the
  original lines (before romanizing): app `core/lyrics/LyricMoods.kt`, sent as LYRICS_MOODS; the eyes
  show it for the line. Misses meaning ("neend na aaye" = can't sleep). **AI lyrics (built Dec 8):** Nemotron 3 Ultra
  reads each song once with the user's own OpenRouter / NVIDIA key (Settings ▸ AI Lyrics) and gets
  97% of the test lines' feelings right (word lists: 52%); `tools/lyrics-ai`. Preview: `lyrics_mood.py` +
  `lyrics_eyes_demo.py`.
- **Time of day:** late at night → sleepy and slower blinks; morning → a stretch and a yawn.
- **Battery:** low → tired, droopy lids; charging → happy sparkle; full → a proud wink.
- **The phone:** connected → happy hop; Bluetooth lost → sad, looking around for it; a message
  from a favourite person → love; any notification → surprised "!".
- **The button:** one press → a giggle; pressing it again and again → annoyed, then dizzy.
- **Weather** (from the phone): sunny → happy, rain → sad with a raindrop, hot → squint.
- **Streaks:** an hour of music → sparkle eyes; first song of the day → a big hello.
- **Idle life:** random blinks (sometimes double), glances, the occasional yawn, so it never looks
  frozen.

## 4. Lyrics mode v2 (previewed Dec 8; cover colours built in v1.5, the rest for later)

`firmware/tools/lyrics-preview` runs today's real poster lyrics next to a prototype (`LyricsV2.h`)
on the same lines: the cover's colours (a dark gradient behind, its colour in the words), a karaoke
wipe through each word, a soft glow and a bounce on the beat, gap dots that fill across an
instrumental gap, hearts / sparkles / drops / notes rising from feeling words, the next line
waiting at the bottom. Words are drawn once into 16-level stencils (+ half-size glows) and frames
only compose stencils and send the boxes that changed (a wipe only sends the strip it crossed); big
changes run at 30 fps, small ones at 60. Measured on the host (SPI at 27 MHz): today keeps the
panel link 9% busy (31% right after a line change), v2 17% (63%); stencils 26 KB typical, 49 KB at
worst (the lyrics screen could borrow the cover decoder's 29 KB + the 15 KB lyrics strip).

**Built (v1.5):** the cover's colours on today's poster lyrics (a dark gradient behind, words tinted).
**For later (the user liked them all):**
- a karaoke wipe through each word as it's sung;
- a soft glow and a little bounce on the beat (TEMPO);
- gap dots that fill across an instrumental gap, so you see when singing returns;
- hearts / sparkles / drops / notes rising from feeling words (LYRICS_MOODS is already there);
- the next line waiting small at the bottom.
`firmware/tools/lyrics-preview/LyricsV2.h` has them all (stencils + changed boxes; numbers above).

Also found: Urdu lyrics reach the display unreadable ("tyry jdayy my dl rwyai" for "teri judai
mein dil roye": Urdu writes no short vowels), Hindi readable but rough ("camakati", "rat"). Better
Hinglish rules give "chamakti", "raat", "aankhon mein"; Urdu goes through a list of common song
words ("teri judai mein dil roye") with a rough guess for the rest. **Built (v1.5, the user's
choice):** app `Romanizer.hinglish` and `UrduRoman`; with AI lyrics on, Nemotron romanizes every
non-Latin line the way fans type it (95% alike vs 66%), Punjabi (Gurmukhi) included. For later: the phone draws each line in the
real script (Devanagari / Urdu) and sends it as a picture.

**Idea (not started): eyes that follow the phone's tilt.** The phone sends its gyro/tilt over
Bluetooth about 30 times a second and the eyes look where the phone leans (the engine already has
`setGaze(x, y)`). Later, with the board's own motion sensor (the MPU6500): shaking it → dizzy,
tilting it → the eyes look downhill.
