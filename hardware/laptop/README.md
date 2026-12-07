# MusicLink mini laptop case

![Real STL render](MusicLink_Laptop_preview.png)

A clamshell case:
- **Lid:** the 2.0" display with the C3 SuperMini under it. Same 14 mm stack as the shell: tray 12 + faceplate 2, with 8 mm under the display board.
- **Base:** the 3 buttons, battery, TP4056 and MT3608.
- **Hinges:** two filament-pin hinges plus a hollow centre barrel that carries the wires.

Size: base 74 × 61 × 10 mm, lid 74 × 40 × 14 mm. The hinge barrels add 8 mm at the back.
- The lid is only as deep as the screen board. Closed, it covers the back 40 mm of the base and
  leaves the **3 keys free**, so the music can be controlled without opening it.
- Closed it's 24 mm thick at the back and 10 mm at the front (over the keys).
- The lid opens to about 150°, where it rests on the table.

![Closed, keys free](MusicLink_Laptop_closed.png)

| File | Pieces (already laid out and oriented for printing) |
|---|---|
| `MusicLink_Laptop_Top.stl` | lid tray (back down) + faceplate with the screen window (face down) |
| `MusicLink_Laptop_Bottom.stl` | base tray (floor down) + key deck (face down) |

Both files fit on the 220 × 220 bed together, so all 4 pieces print in one go with **no supports**.

Made by `generate_laptop.py`. The display, button, key and lip numbers are shared with
`../shell/generate_shell.py`.

## Print settings: Creality Print, Ender 3 V3 KE, Bambu PLA Matte

| Setting | Value |
|---|---|
| Layer height | 0.25 mm |
| Line width | 0.5 mm (all) |
| Walls | 2 |
| Top / bottom layers | 4 / 4 |
| Infill | 15 % gyroid (only the hinge fins have any) |
| Supports | Off |
| Adhesion | Skirt |
| Outer / inner wall speed | 300 / 500 mm/s |
| Top / bottom speed | 200 mm/s |
| Travel | 500 mm/s |
| Acceleration | 6000–8000 |
| First layer | walls 50 mm/s, **infill 100 mm/s** |
| Max volumetric speed | 20 mm³/s |
| Nozzle / bed | 220 °C (225 °C first layer) / 60 °C |
| Fan | 100 % from layer 2 |

PrusaSlicer, set up with these values, gives:
- about **45 min** for all 4 pieces;
- **11.4 m / 36 g** of filament;
- about 50 min if the first layer stays at 50 mm/s everywhere.

Two things set the speed:
- **The first layer.** Four large flat faces, so first-layer infill speed matters most.
- **The amount of plastic.** A higher flow limit barely helps; 20 → 28 mm³/s saves about 2 min.

## Parts and where they go

![Inside](MusicLink_Laptop_inside.png)

**Base, from the front:**

| Part | Where | Notes |
|---|---|---|
| 3 × 12×12×5 mm switches | Pockets at the front-left | Prev / play / next = GPIO 8 / 7 / 10. Wires leave through the gate at the back of each pocket |
| TP4056 (USB-C, ≈28 × 17.5 mm) | Front-right bay | USB-C pushed into the **right-wall** cutout; this is the charging port |
| Battery 523450 (50 × 34 × 5.2) | Back-left | Foam tape. The bay is 52.5 × 35.5 |
| MT3608 (≈37 × 17, set to 3.6 V) | Back-right, lying front-to-back | Foam tape |

**Lid:**

| Part | Where | Notes |
|---|---|---|
| Display | 4 posts (M2 self-tapping) | Fills the lid. The picture sits centred, with a 4.7 mm border above and below. 8 mm under the board, as in the shell, so the pin header can stay |
| C3 SuperMini | Under the display, stuck on | No USB hole: pop the faceplate off to upload code |

**Wires through the centre barrel:** 5 thin silicone wires (26–28 AWG):
- MT3608 OUT+ (3.6 V) → C3 **5V**;
- GND → C3 **G**;
- prev → **GPIO 0**, play → **GPIO 1**, next → **GPIO 20**, and in NowPlayingC3's `config.h`:
  `#define BUTTON_PREV_PIN 0`, `#define BUTTON_PLAY_PIN 1`, `#define BUTTON_NEXT_PIN 20` (they
  default to -1, off).

These suit the example's default display wiring (display on GPIO 3–7 and 10; 7 and 10 are its CS
and reset, so a button there would hold the screen in reset). Keep buttons off 2, 8 and 9 (the
chip reads them at power-up). With other display pins (the pocket build uses 0–4 and 6), take
free ones from 5, 7, 10, 20 and 21.

The switches' other legs go to GND in the base. Thread the wires through the barrel **before**
soldering: in from the base's back wall, along the barrel, then through the lid's hinge-side wall,
where they come in under the display board next to the C3.

There's no power switch: TP4056 OUT+/OUT− go straight to MT3608 VIN+/VIN−.

## Assembly
1. Print. Clear any strings from the two pin bores with a 1.8 mm drill or a hot piece of filament.
2. **Hinges:**
   - Hold the lid upright in the base.
   - Push a 16 mm piece of 1.75 mm filament through each hinge. It's snug on purpose, so twist it
     in with pliers.
   - Melt each end flat into its counterbore with the soldering iron.
   - The tight fit is what holds the screen at any angle.
3. Thread the 5 wires through the centre barrel, then fit and solder the parts.
4. Snap the faceplate onto the lid and the deck onto the base. Both use the same locking lip as the
   shell.

## Measure first (change the numbers at the top of `generate_laptop.py` if they differ)
- TP4056 board length and width (`TP_L`, `TP_W`), and the height of its USB-C (`USB_Z0`/`USB_Z1`).
- MT3608 size (`MT_L`, `MT_W`). Its tallest part must be under 6.5 mm.
- The real battery size, including the protection board (`BAT_L`, `BAT_W`).
- Switch height without a cap (`BTN_H` in `../shell/generate_shell.py`, assumed 5 mm).
