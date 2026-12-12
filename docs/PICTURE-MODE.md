# Picture mode

Havi asked for a display that is either **Album** (now playing) or **Picture**, nothing else, where
Picture shows his own photos and GIFs in high quality. He then chose to add **song art**: pixel-art
scenes drawn by the phone for each part of the song, picked from what the song is about.

Wire format: `PROTOCOL.md` §17 (v1.9).

## On the display (firmware)

- Two Library programs come from the same sketch (`NowPlayingC3.ino`): **Music player**
  (`nowplaying-c3`, no picture mode) and **Music player + Picture** (`picture-c3`, built with
  `LIBRARY_PICTURE_MODE` from the item's `defines`), which calls `app.enablePictures()`: Album,
  Lyrics, Eyes and Picture. Havi wants Picture as an extra he can install any time, never in place
  of Lyrics and Eyes (display 1.8.0 did that and is marked broken). `enablePictures(true)` (only
  Album and Picture, TWO_MODES) is still there but nothing uses it.
- Pictures are shows (`ShowStore`) with ids starting `pic-`. The picture id lives in the `MLSP`
  extension after the show directory.
- Picture mode plays the show full screen. Shows with the PIXELS flag are scaled up by whole steps
  (up to 8x) with no smoothing. A picture change fades through dark (`pictureSwap_`).
- No picture: a note, "No picture yet / Add one in the Display tab".

## On the phone (app)

- `PictureShowMaker` in `core/pictures/PictureShow.kt` (pure): photo or GIF frames → show. 4:4:4 JPEG at the exact
  screen size, cropped to fill. GIF frames are held at least 100 ms. Over the free space (≤1 MB) it
  lowers quality, then frame rate, then length, and reports which.
- `core/pictures/GifDecoder` (pure): GIF frames with disposal and transparency.
- `core/pictures/PictureManager`: Display tab actions (add, choose, delete, song art on or off) and
  the song art loop. One send at a time (`sendLock`), and never while a Library install runs.
- Display tab: `PictureSection` (Song Art switch, Your Pictures, Add Photo or GIF, Delete). The mode
  widget shows two buttons (Album, Picture) when the display says TWO_MODES (`widget_mode_two.xml`).

## Song art

1. **Plan** (`SongArt.plan`, prompt version 2, Dec 12): the app's text AI (the same key and model
   as lyrics) gets the song's lines and returns one line per section:
   `line|sky|ground|weather|accent|mood|things`, where things are 1 to 4 picks from the sprite list
   (`PixelThings.NAMES`: person, couple, guitar, street_lamp, boat, rose, city...), each optionally
   placed (`@sky_left`, `@air`, `@center`...) and `+big`. It describes the song's story, never its
   words. The reader is forgiving: markdown, numbered lists, unknown words (folded onto known ones
   or left out) and the old `line|scene|sky|weather|mood` form all still read. With no key or no
   answer, `SongArt.fallback` builds the pictures from what each part's lines mention (moon, road,
   rain, dil, chand, safar... in English and romanized Hindi) plus the part's feeling, and never
   repeats the same things back to back. Plans are cached per song.
2. **Draw** (`SongArt.PIXELS`): composed looks (`Scene.COMPOSED`) put the picked sprites
   (`PixelThings`, 55 hand-made pixel sprites with small loops: bob, sway, flap, flicker, twinkle,
   blink) on a ground (grass, hills, sand, water, street, snow, floor, rooftop, none) under the sky,
   in the part's accent colour. The 12 older ready-made scenes still draw for old answers. Half the
   screen size, 8 frames, 250 ms each, looping. Up to about 76 KB per picture.
3. **Send**: two slots, `pic-art-a` and `pic-art-b`. While one shows, the next scene goes into the
   other up to 25 s ahead; `SET_PICTURE` switches at the section start and the display fades. Sends
   wait 4 s after a song change and use the usual Bluetooth pacing.

The step from plan to picture is one interface (`SongArt.Renderer`), so a free image AI can take the
place of `PixelScenes` later without changing the rest.

Tests and examples use made-up lyric lines only.

## Limits

- 8 show places and about 1.4 MB, shared with Library shows. Song art takes 2 places.
- GIFs play at up to about 10 frames a second.
- A picture made for one rotation is shown smaller after rotating the screen.
- Not tried on the board yet. The Android side wasn't compiled in the cloud (Google Maven is blocked);
  its pure parts are compiled and tested with kotlinc.
