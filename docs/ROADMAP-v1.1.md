# v1.1 work in progress — display settings from the app + lyrics

Resume point for any session. Spec: `docs/PROTOCOL.md` §9 (committed). Contract: `DisplaySettings`,
`DisplayMode`, `LyricsStatus`, `AppSettings.sendLyrics`, facade `display` / `lyrics` /
`updateDisplay` (committed; implementations below may still be missing → CI red until done).

| Part | Owner | Status |
|---|---|---|
| Spec §9 + golden vectors | lead | done |
| Android core: §9 codec + tests, DISPLAY_STATE mirror, SET_DISPLAY coalescing, LRCLIB lyrics fetch/cache/send, facade impl | core worker | in progress |
| Android UI: "Display" screen (brightness/contrast/black/gamma/saturation sliders, rotation, mode: Now Playing / Lyrics, landscape lyrics, progress), lyrics status, FakeMusicLink | UI worker | in progress |
| Firmware: §9 parse/encode + host tests; apply/save settings (NVS) and report; runtime rotation; landscape now-playing with lyrics; full-screen lyrics mode (smooth scroll, big current line, fades); INFO bits + maxLyricsBytes | firmware worker | in progress |
| Interop harness: add §9 scenarios | later | todo |

User asks: settings changeable from the phone and remembered; landscape = cover + title/artist
(+ lyrics); portrait unchanged; lyrics-only mode, black & white OK, very smooth transitions,
font-size changes, animation. Hardware: see CLAUDE.md (C3 SuperMini + ST7789 is the main target).
