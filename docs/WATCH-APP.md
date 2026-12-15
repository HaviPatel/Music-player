# Music Link for Pixel Watch

A Wear OS app (`android/wear`) that controls what plays on the phone, with the same lyrics and
display controls as the phone app. Built for the Pixel Watch 2 (384 px round), works on any
Wear OS 3+ watch (API 30+).

Nothing here touches the display firmware.

## Pages (swipe sideways)

| Page | What it shows | Crown |
|---|---|---|
| Now Playing | blurred cover, red progress ring, previous / play-pause / next, the player's own extra buttons (when the session offers them) or the time left | volume |
| Lyrics | karaoke: the sung line in the middle fills word by word; tap a line to jump there; −0.5 s / +0.5 s timing (tap the offset to reset) | volume |
| Up Next | the next 12 songs in the player's queue; tap one to play it | scrolls |
| Display | Album / Lyrics / Eyes / Picture (whatever the connected display offers), Turn Off Display | — |

Plus a **tile** beside the watch face: song, previous / play-pause / next; tap the song to open the app.

## How the two apps talk

Google's Wearable Data Layer (Play services). Both APKs use application id `com.havi.musiclink`
and the same committed key (`android/app/musiclink.keystore`); the Data Layer only joins apps
that match. The names live in `core/watch/WatchCodec.kt` (phone) and `wear/.../WatchPaths.kt`
(watch): change both together.

Capabilities (`res/values/wear.xml`): the phone says `musiclink_phone`, the watch `musiclink_watch`.
The phone sends nothing until a node with `musiclink_watch` is reachable.

Phone → watch, data items (urgent; the watch keeps the last of each even while the app is closed):

| Path | Keys |
|---|---|
| `/musiclink/now` | `has`, `key` (title␟artist␟album␟seconds), `title`, `artist`, `album`, `app`, `duration`, `position`, `sentAt` (phone wall clock), `playing`, `speed`, `canSeek`, `canNext`, `canPrev`, `actionIds[]`, `actionNames[]`, `nudge` (ms, `Int.MIN_VALUE` = none), `volume` (0–100), `sync` |
| `/musiclink/cover` | `key`, `art` (Asset: JPEG ≤ 320 px, quality 82) |
| `/musiclink/lyrics` | `key`, `synced`, `starts[]` (ms), `lines[]`, `words[]` ("0,320,700": each word's sing time after the line's start), `chars[]` (each word's first char) |
| `/musiclink/queue` | `ids[]`, `titles[]`, `artists[]` (after the playing song) |
| `/musiclink/display` | `connected`, `mode`, `modes[]` (DisplayMode names), `canTurnOff` |

Lyrics already include the song's Earlier/Later nudge (the phone's `LyricsService.current`).
Word times come from `WordTiming`, the same estimate as the display's karaoke sweep.

Watch → phone, messages `/musiclink/cmd/<verb>` with the argument as UTF-8:
`toggle`, `next`, `prev`, `seek <ms>`, `vol <±steps>` (clamped to 5), `queue <id>`,
`action <custom action id>`, `mode <DisplayMode name>`, `nudge <±ms>` (0 = reset), `poweroff`,
`sync` (the app opened: everything is sent again). The phone's `WatchListenerService` gets them
even while Music Link is closed.

## Bluetooth care

The watch shares the phone's Bluetooth with the headphones. While Bluetooth audio plays, the
cover and lyrics wait 2.5 s after a song change (like the display's pacing); song info is a few
hundred bytes and goes at once.

## Limits

- The watch controls the phone; it doesn't play music by itself (Apple Music has no Wear OS app).
- Love / Shuffle / Repeat show only when the player puts them in its media session.
- Library browsing and an always-on screen are not built yet.
- The watch APK is published next to the phone app in the release `app` (`MusicLink-Watch.apk`)
  and as the `MusicLink-Watch` build artifact. The phone app's in-app update doesn't install it on
  the watch. First install needs ADB (for example an ADB installer app on the phone, over the watch's
  Wireless debugging).
