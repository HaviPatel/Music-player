# Ideas

Where the keychain is heading: now-playing as a vinyl disc made from the album art, a clock,
weather, photos from the phone, and more later. Idea 2's first step (installing programs) is built;
the rest are plans.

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
2. Shows: the storage area, the player in NowPlayingC3, and sending over Bluetooth. The first show
   is the XM5 animation: about 48 frames per turn, JPEG, about 0.5 MB.
3. Canvas mode (idea 1), for live things the phone makes on the spot.

*Earlier version of this idea, parked:* an AI chat bot inside the app that writes the content
itself. It would need an AI key and a paid request each time, and GitHub builds from the phone.
The library above gives the same result with the code written here, and checked before it
reaches the phone.
