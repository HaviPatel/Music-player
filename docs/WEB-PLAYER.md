# Web Player

The website in `web/` (published at https://havipatel.github.io/Music-player/) shows **what the
phone is playing** through the app's **Web Player**, and nothing else (the user's choice, Dec 31: no
demo songs, no adding files): the song, the cover, the progress, the phone's real **Up Next** and
the lyrics as they're sung, in the display's style (cover-colour background, sung words near-white,
unsung tinted with the cover, a line with a feeling tinted with it, the sung word popping, a pulse on
the beat). Play, pause, next, previous, the scrubber, tapping a lyric line, tapping an Up Next song
and the lyrics timing all control the phone. The sound stays on the phone; a browser can't get
Apple Music's audio.

## Using it

It's made for the phone (the user's choice: "has to be on phone").

1. In the Music Link app: **Settings ▸ Web Player**, switch it on.
2. Tap **Open on This Phone**. The website (https://havipatel.github.io/Music-player/, the one on
   the home screen) opens with a one-time link (`#link=…&port=…`) and pairs with the app by itself,
   no code. The browser may ask to let the site reach apps on this phone (Chrome's local network
   access): allow it. If the browser won't let the website reach the app at all, the page opens the
   app's own copy of the player (`http://127.0.0.1:8765/#link=…`) with the same link instead.
3. After that, opening the website again reconnects by itself while Web Player is on. The phone
   button at the top switches between the phone and the demo songs; the code the app shows is for
   pairing by typing it in instead.

**Other Devices on This Wi-Fi** (off by default): a tablet, computer or another phone on the same Wi-Fi types the address the app
shows (e.g. `192.168.1.23:8765`) into its browser, then the code. (A website can't reach devices on
the Wi-Fi: an https page isn't allowed to call a plain-http address, so another device uses the copy
the app serves.) Off = the server listens on 127.0.0.1 only.

A browser pairs once and keeps its key (in its own storage). **New Code** changes the code; **Forget
All Browsers** makes every browser pair again.

## How it works

- App: `android/.../core/web/`. `WebPlayerServer` (plain java.net, no Android) serves the page from
  the app's assets (`assets/web/`, copied from `web/` by `tools/web-player/sync_assets.sh`, which CI
  runs) and a small API on port 8765 (or the next free of 10). `WebBridge` feeds it from the same
  flows the watch uses: now playing, `LyricsService.current` (already nudged and romanized, so the
  page shows what the display shows), the tempo, and a 640 px cover JPEG.
- Word times are worked out the way the display and the watch do it (`WordTiming`), so the page's
  word-by-word fill matches. The cover colours (`coverColorsOf`), each line's feeling and the tempo
  (TempoService runs while a browser watches: `webPlayerWatched`) give the page the display's look and
  the beat. Up Next is `UpNext.upcoming` over the player's queue; pictures come from the queue items
  (`MediaSessionMonitor.queueArt`: a bitmap, or a web address) when the player gives them.
- Every command from a browser is written to the app's log (Settings ▸ Diagnostics) as
  "From the browser: …", to check that a button reached the phone.
- Page: `web/index.html` `PH` / `PhonePlayer`. It finds out it was served by the app from
  `/api/hello`; elsewhere (github.io) it talks to `http://127.0.0.1:8765`.

## API (version 1)

All but the page, `/api/hello` and `/api/pair` need `?k=<key>`.

| Request | Answer |
|---|---|
| `GET /api/hello` | `{"app":"Music Link","api":1,"paired":bool}` |
| `POST /api/pair` `{"code":"123456"}` or `{"link":"…"}` | `{"key":"…"}`; 403 wrong code; 429 locked (`retryMs`) |
| `GET /api/state` | `{"api":1,"track":{title,artist,album,app,dur,pos,playing,speed,cover,canSeek,canPrev,canNext}\|null,"lyrics":id,"lyricsStatus":"loading\|synced\|unsynced\|none\|off\|unknown","nudge":ms\|null,"bpm":n,"queue":id,"colors":["#main","#second"]\|null}` |
| `GET /api/events` | Server-Sent Events: the state at once, on every change and every 5 s |
| `GET /api/lyrics` | `{"id","synced","lines":[{"t":ms,"w":[words],"a":[ms after t],"m":feeling}]}` (`m` only when not 0: LyricMoods 1 love … 8 sleepy) |
| `GET /api/queue` | `{"id","items":[{"id":queueId,"t":title,"a":artist,"d":ms,"art":""\|"q"\|"https://…"}]}`: the songs after the current one (up to 25) |
| `GET /api/qcover?id=` | JPEG (160 px) of an Up Next song whose `art` is `"q"` |
| `GET /api/cover?id=` | JPEG (the state's `cover` id) |
| `POST /api/cmd` `{"cmd":"play\|pause\|toggle\|next\|previous\|seek\|nudge\|queue","ms":n}` | 204 (`queue`: `ms` = the Up Next id); 409 when nothing plays |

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
