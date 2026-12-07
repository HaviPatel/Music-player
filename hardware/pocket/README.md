# MusicLink Pocket case

## Pocket Pro: the finished design

![Pocket Pro, real STL render](MusicLink_Pocket_Pro_preview.png)

One design language, two builds:

| | Pocket Pro | Pocket Pro Screw |
|---|---|---|
| File | `MusicLink_Pocket_Pro.stl` | `MusicLink_Pocket_Pro_Screw.stl` |
| Outside | 76 × 42 × 18.3 mm | 76 × 48.4 × 18.3 mm (a chin at the end away from the charging port) |
| Holding it shut | faceplate clicks in, no visible fasteners | the same + 2 × M3×5 screws from the back into M3×4×5 brass inserts |
| Print (estimate) | about 18 min, 15 g | about 23 min, 18 g |

**The design:**
- **Continuous curvature everywhere.** Every visible curve is a G3 blend: the plan corners, the
  front and back edges, the window corners and the logo's squircle. A circular round jumps
  straight from flat to full bend, and reflections kink there. A G3 blend's bend grows from zero,
  peaks in the middle and eases back to zero, with no jump in the bend or in how fast it changes.
  That's the "continuous corner" look of Apple's hardware and icons.
  - The bend follows k(s) ∝ sin²(πs/L).
  - Plan corners: tangent length 7.6 mm, which looks like an R5.
  - Front edge: a 1.35 mm quarter turn into the top face.
  - Back edge: a G3 blend into a short 45° chamfer at the bed, so it still prints without supports.
- **Body.** Flat sides, soft corners, a rounded back that sits nicely in the hand.
- **Faceplate.** It's the laptop type: a full plate over the top, with a small V-seam where it meets
  the body.
  - The screen's **glass sits in a pocket** underneath it; the screen board stays below.
  - A **1.2 mm lip** plugs down inside the body. 45° ridges on **all four sides** of the lip click
    0.2 mm past a groove in the 1.5 mm walls, so it locks in firmly.
  - The window has a 0.5 mm bevel.
  - A **pin hole in the back** pushes it out, like a SIM tray: a paperclip in the hole next to the
    right edge.
- **Lanyard loop.** Two **3.5 mm** holes side by side on the right side, near the top corner, 6 mm
  apart. They're perfectly round on the outside. Inside a solid block, a hidden tunnel joins them
  in **one smooth semicircle** (3 mm radius), so the string slides round with no corners to catch
  on: thread it in one hole and out the other.
- **BOOT.** A pill-shaped flexing tab with a finger dimple and a small ⏻. The post is 1 mm further
  from the charging port and **1.5 mm further west** than v1/v2 measured, to leave room for the
  battery.
- **Back.** An Apple Music style note mark, centred. The Screw build adds two screw heads that sit
  flush in recesses in the chin.
- **USB-C.** A stadium-shaped opening on the north side.

![Curvature along a corner: circular R5 vs the G3 corner](MusicLink_Pocket_Pro_curvature.png)

![Zebra stripes on a mirror finish: before (circular rounds) and after (G3)](MusicLink_Pocket_Pro_zebra.png)

![Pocket Pro and Pocket Pro Screw](MusicLink_Pocket_Pro_family.png)

![Side lanyard holes and USB-C](MusicLink_Pocket_Pro_detail.png)

![The hidden lanyard tunnel, cut open](MusicLink_Pocket_Pro_tunnel.png)

![Backs](MusicLink_Pocket_Pro_backs.png)

**Assembly:**
1. Screw build only: melt the two brass inserts into the tips of the faceplate's posts with the
   iron at about 210–220 °C, pressed straight down until flush.
2. Put the stack in, charging port to the north, with a strip of foam tape under the battery.
3. Press the faceplate on until the lip clicks in all round.
4. Screw build only: drive the two M3×5 screws in from the back. Snug is enough.
5. Thread the lanyard: push the string into one side hole until it comes out of the other.
   It follows the curve by itself; a stiff end (a bit of tape) helps.

![How Pocket Pro Screw goes together](MusicLink_Pocket_Pro_Screw_exploded.png)

**Printing:** the tray prints floor down and the faceplate face down; on the Screw build its posts
point up. No supports. The lanyard tunnel has a 45° pointed roof inside, so it prints without
support too. The only overhangs are short bridges: the logo, the button dimple, the screw
recesses, the tops of the lanyard openings and the top of the USB-C opening. Settings are the same as below.

`generate_pocket_pro.py` makes both STLs. It checks that the stack touches neither part and that
the faceplate only meets the body where it should. The meshes come out clean: watertight, with no
zero-length edges.

## v2: the laptop's faceplate, no screws

![Pocket v2, real STL render](MusicLink_Pocket_v2_preview.png)

The faceplate comes straight from the laptop lid:
- 74 × 40 × 2 mm, with the same screen window and glass pocket;
- the same lip, which presses inside the tray walls and holds it (the shell and laptop work the same way).

It sits on a tray just deep enough for the 15.9 mm stack. The USB-C opening (north wall) and the
⏻ BOOT tab (back) are at the same spots as in the screwed version below. There are no screws for now.

| | |
|---|---|
| Outside | 74 × 40 × 18.3 mm (tray 16.3 + faceplate 2.0) |
| Holding it shut | the faceplate's lip, a snug press fit, no screws |
| Room around the stack | 0.5 mm north and south, 0.85 mm left, 4.65 mm right, 0.4 mm under it (foam tape) |
| Print | `MusicLink_Pocket_v2.stl`: tray floor down + faceplate face down, no supports, about **15 min / 12 g** |

The screen board sits where the laptop lid has it: picture centred left-right, board along the
north wall. That's why the stack has more room on the right. The lip lands on the screen board's
rim, beside the glass. `generate_pocket_v2.py` makes the STL and checks that the stack doesn't
touch the case. Print settings are the same as below.

![Pocket v2, how it goes together](MusicLink_Pocket_v2_exploded.png)

## v1: screwed body + face cover

![Real STL render](MusicLink_Pocket_preview.png)

A screwed case around the finished stack:
- the face cover with the screen;
- the C3, TP4056 and wiring under the screen;
- the battery at the back.

The stack without the face cover measures 66.5 × 37 × 15.9 mm (screen board centred in the width).
The face cover holds the screen in the same window and glass pocket as the shell's faceplate v3,
so there are no screen standoffs.

| | |
|---|---|
| Outside | 70.5 × 58.6 × 18.4 mm (body 16.35 + cover 2.0) |
| Fastening | 4 × M3×5 screws through the cover into 4 × M3×4×5 brass heat-set inserts in the corner posts |
| Charging | USB-C on the north side, at the end of a 13 × 7.5 mm plug-shaped opening (about 10 mm deep) |
| Button | BOOT, pressed through a flexing ⏻ tab in the back |
| Room for shrinking | 0.5 mm around the stack, 0.4 mm under it (a strip of foam tape fills it) |

`MusicLink_Pocket.stl` has both pieces laid out for printing: body floor down, cover face down.
No supports needed. Made by `generate_pocket.py`, which also checks that the stack doesn't touch
the case.

![How it goes together](MusicLink_Pocket_exploded.png)

## Print settings: Creality Print, Ender 3 V3 KE, Bambu PLA Matte
Same as the laptop case:
- 0.25 mm layers, 0.5 mm lines;
- 2 walls, 4 top / 4 bottom layers;
- 15 % gyroid infill (posts and port block);
- supports off, skirt;
- 220 °C nozzle (225 °C first layer), 60 °C bed;
- first-layer infill 100 mm/s, max volumetric speed 20 mm³/s.

PrusaSlicer with these values: about **35 min**, **8.2 m / 26 g** of filament.

## Assembly
1. **Brass inserts:**
   - Put the M3 tip on the soldering iron at about 210–220 °C.
   - Set an insert on each corner post and press it straight down until it's flush with the top.
   - Hold it still for a few seconds while it cools.
2. **Stack:**
   - Put a strip of foam tape under the battery.
   - Drop the stack in with the charging port at the north side (the port opening).
3. **Cover:** put the screen into the new face cover (same fit as your old one), lay the cover on,
   and screw in the 4 M3×5 screws. Snug is enough; don't overtighten.

## The button (BOOT, GPIO9)
| Press | Does |
|---|---|
| Click | play / pause |
| Double click | previous track |
| Hold ½–3 s, let go | next track |
| Hold 3 s | **off**: screen and Bluetooth off, the chip sleeps |
| Press when off | **on** again |

The on/off part needs the updated NowPlayingC3 firmware (`BOOT_HOLD_OFF_MS` in `config.h`, 3000 by
default). "Off" is a deep nap, not a real power cut: it still uses a tiny bit of battery, so a
full charge lasts months switched off.

## Power
Battery (SX 523450, 1000 mAh) → TP4056 (USB-C, charges it) → straight to the C3's 5V and G pins.
There's no booster and no switch.
- About 12–13 h of music per charge.
- Months switched off (hold BOOT 3 s).
- When the battery is nearly empty the C3 can't keep going. It then shows "Battery low" and
  switches itself off, instead of restarting over and over. Charge it, then press BOOT.
- **New code goes on over Wi-Fi**, so no cable is needed: switch off, hold BOOT 3 s again
  ("Update mode"), then in the Arduino IDE upload to the **MusicLink-XXXX** network port.
  - Details are in `firmware/README.md`.
  - The C3's 5V pin is wired to the soldered battery, so a USB cable from the PC would push its
    5 V straight into it. The one USB upload that puts the updater (`C3Updater`) on should be
    quick. The TP4056's protection chip stops it at about 4.3 V anyway.

## Check before printing
- **The post to BOOT** goes straight up from the back:
  - Its spot is 14.4 mm from the screen board's left edge and 16.8 mm from its south edge.
  - It stops 0.3 mm short of the button, which sits 8.9 mm under the glass.
  - The battery or anything else mustn't sit between the back and the button there.
  - The numbers are `BTN_*` at the top of `generate_pocket.py`.
- **The USB-C cable's moulded end** must fit the 13 × 7.5 mm opening; most do.
