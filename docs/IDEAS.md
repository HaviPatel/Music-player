# Ideas

Where the keychain is heading: now-playing as a vinyl disc made from the album art, a clock,
weather, photos from the phone, and more later. The ideas below are plans only; none of them is
started yet.

## 1. Canvas mode: the app can show anything

The app makes the image and sends it over Bluetooth, the same way it sends album art today, and
nothing is stored on the C3. It can show:
- pictures;
- clock faces;
- text;
- animations: frames sent one after another, roughly 5–10 a second for the full screen, faster
  when only a small part moves.

The display bot below is built on top of this.

## 2. Display bot in the app

A chat box in the app. You type what you want on the display, and it makes it and puts it there,
all from the phone, with no laptop.

| You ask | What happens | New firmware? |
|---|---|---|
| "show this picture" / "make a picture of …" | it picks the photo, or has one made, fits it to 240×320 and sends it (canvas mode) | no |
| "make the XM5 headphones rotating" | the phone draws a 3D model frame by frame and streams the frames | no |
| "show the XM5 one again" | it plays it from the library | no |
| "put the music player back" | it downloads the ready-built NowPlayingC3 and installs it | yes, already built |
| "make me a snake game" | it writes new firmware, GitHub builds it, the app installs it | yes, new |

**Library.** Everything the bot makes is saved: pictures, animations and programs.
- It lives on the phone, and optionally in the GitHub repo: a `gallery/` folder, plus Releases for
  the built programs.
- Asking for something again reuses the saved copy instead of making it again.

**Building new programs.** A phone can't really compile ESP32 code: the compiler kit is about a
gigabyte of PC programs.
- GitHub Actions already compiles NowPlayingC3 for the C3 on every push. It would also need to
  keep the finished file (`.bin`) for the app to download.
- The bot's steps:
  1. Write the code and push it to a branch.
  2. Wait for the build.
  3. If the build fails, read the error and fix it.
  4. The app downloads the `.bin`.
- That's a few minutes per new program.
- Your pins need to be in a board file in the repo. Pins aren't secret; your Wi-Fi password stays
  in your own `config.h` and in the app.

**Installing from the phone.** This uses the updater that's already on the C3 (`C3Updater`):
1. The app tells the C3 over Bluetooth to go to update mode, so there's no BOOT holding.
2. The C3 restarts into the updater, which opens its MusicLink-XXXX hotspot or joins your Wi-Fi.
3. The phone connects and sends the file the same way the Arduino IDE does (ArduinoOTA). About
   1 MB takes seconds.
4. The C3 restarts into the new program.

**Safety net (a must).** If an AI-written program crashes as it starts, it can't open update mode
either, and you'd need the USB cable again. That's the cable you want to avoid with the soldered
battery. So when a new program doesn't start properly, the C3 must go back to the updater by
itself, for example after 3 failed starts in a row.

**The brain.** An AI model (for example Claude) that the app calls, with a fixed set of actions it
may use: show picture, play animation, search the library, build program, install program.
- It needs your own API key. You pay per use; a typical request costs a few cents.
- Pictures from scratch need an image AI. Claude can draw with code (shapes, pixel art, charts,
  animations) but doesn't paint photos.

**GitHub.** You sign in once in the app, and a GitHub token is stored on the phone. It also works
without GitHub: the library stays on the phone, but there are no new programs, because nothing
can build them.

**Limits.** A new program has to fit the C3:
- about 52 KB of free memory once Bluetooth and the screen are running;
- a 1.3 MB program slot, of which NowPlayingC3 already uses 70 %.

**Order to build it in:**
1. Canvas mode.
2. Installing from the phone, with the safety net.
3. The bot, with the library.
4. Building new programs on GitHub.
