# MusicLink Pocket case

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
- **Uploading new code over the C3's own USB-C:** the C3's 5V pin is wired to the (soldered)
  battery, so the PC's 5 V pushes straight into it. The TP4056's protection chip stops it at about
  4.3 V, so a quick upload is OK, but don't leave it plugged into the PC for long.
  - The proper fix is one Schottky diode (1N5819 or SS14) in the wire from TP4056 OUT+ to the
    C3's 5V pin, with the stripe toward the C3.
  - After that, plugging into the PC is completely fine.
  - It costs about an hour of runtime (the diode drops ~0.3 V).

## Check before printing
- **The post to BOOT** goes straight up from the back:
  - Its spot is 14.4 mm from the screen board's left edge and 16.8 mm from its south edge.
  - It stops 0.3 mm short of the button, which sits 8.9 mm under the glass.
  - The battery or anything else mustn't sit between the back and the button there.
  - The numbers are `BTN_*` at the top of `generate_pocket.py`.
- **The USB-C cable's moulded end** must fit the 13 × 7.5 mm opening; most do.
