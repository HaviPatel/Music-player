# Web Player

The website in `web/` (published at https://havipatel.github.io/Music-player/) is the app's Now
Playing screen without an ESP32. On its own it plays three original demo songs and your own files.
With the app's **Web Player** switched on it shows **what the phone is playing**: the song, the
cover, the progress and the lyrics as they're sung, and its buttons play, pause, skip, seek and
nudge the lyrics timing on the phone. The sound stays on the phone; a browser can't get Apple
Music's audio.

## Using it

1. In the Music Link app: **Settings ▸ Web Player**, switch it on.
2. **On the phone:** tap **Open on This Phone** (opens the player already paired), or open the
   website and tap the phone button, then type the 6-digit code.
3. **On a computer on the same Wi-Fi:** type the address the app shows (e.g. `192.168.1.23:8765`)
   into the browser, then the code. A website can't reach devices on your Wi-Fi (an https page
   isn't allowed to call a plain-http address), so on a computer you use the copy the app serves.

A browser pairs once and keeps its key (in its own storage). **New Code** changes the code; **Forget
All Browsers** makes every browser pair again. **Computers on This Wi-Fi** off = only this phone
(the server listens on 127.0.0.1 only).

## How it works

- App: `android/.../core/web/`. `WebPlayerServer` (plain java.net, no Android) serves the page from
  the app's assets (`assets/web/`, copied from `web/` by `tools/web-player/sync_assets.sh`, which CI
  runs) and a small API on port 8765 (or the next free of 10). `WebBridge` feeds it from the same
  flows the watch uses: now playing, `LyricsService.current` (already nudged and romanized, so the
  page shows what the display shows), the tempo, and a 640 px cover JPEG.
- Word times are worked out the way the display and the watch do it (`WordTiming`), so the page's
  word-by-word fill matches.
- Page: `web/index.html` `PH` / `PhonePlayer`. It finds out it was served by the app from
  `/api/hello`; elsewhere (github.io) it talks to `http://127.0.0.1:8765`.

## API (version 1)

All but the page, `/api/hello` and `/api/pair` need `?k=<key>`.

| Request | Answer |
|---|---|
| `GET /api/hello` | `{"app":"Music Link","api":1,"paired":bool}` |
| `POST /api/pair` `{"code":"123456"}` or `{"link":"…"}` | `{"key":"…"}`; 403 wrong code; 429 locked (`retryMs`) |
| `GET /api/state` | `{"api":1,"track":{title,artist,album,app,dur,pos,playing,speed,cover,canSeek,canPrev,canNext}\|null,"lyrics":id,"lyricsStatus":"loading\|synced\|unsynced\|none\|off\|unknown","nudge":ms\|null,"bpm":n}` |
| `GET /api/events` | Server-Sent Events: the state at once, on every change and every 5 s |
| `GET /api/lyrics` | `{"id","synced","lines":[{"t":ms,"w":[words],"a":[ms after t]}]}` |
| `GET /api/cover?id=` | JPEG (the state's `cover` id) |
| `POST /api/cmd` `{"cmd":"play\|pause\|toggle\|next\|previous\|seek\|nudge","ms":n}` | 204 |

`pos` is the live position when the state was written; the page carries it on while `playing`.

## Safety

- Nothing but the page works without pairing. The code is 6 digits; 5 wrong tries lock pairing for a
  minute and change the code. Keys are 128-bit random, kept in `shared_prefs/web_player.xml` and left
  out of backups.
- The `Host` header must be an IP address or `localhost`, so another website can't reach the server
  through DNS rebinding. Cross-site requests are only answered for `https://havipatel.github.io`
  (CORS, plus `Access-Control-Allow-Private-Network` for Chrome's local network checks).
- Off by default; off = no server.

## Checks

- `WebPlayerTest` (app unit tests): pairing, lockout, links, the JSON, and the real server on a socket
  (page, locked API, host/origin refusals, CORS preflight, commands, live events).
- Locally: the real server with a pretend song plus the real page in Chromium (paired by link and by
  code, wrong code, live lyrics, pause / Earlier / next reaching the phone, reconnect on reload).
- Not tried on the phone yet. If Android stops the app in the background, the page says it lost the
  phone and keeps trying; opening the app brings it back.
