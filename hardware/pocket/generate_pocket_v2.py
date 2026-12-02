#!/usr/bin/env python3
"""MusicLink Pocket v2: the laptop lid's faceplate on a tray deep enough for the stack, no screws.

  faceplate = the laptop lid's (74 x 40, 2 mm): same screen window, glass pocket and press-fit lip
              (only the lip's notch for the hinge wires is left out), so the face looks the same
  tray      = 74 x 40 like the lid, as deep as the 15.9 mm stack needs; USB-C opening in the north
              wall and the BOOT press tab in the back, at the same spots as the screwed pocket case

The lip plugs inside the tray walls (press fit, as on the shell and the laptop), so nothing is
screwed for now. The stack (66.5 x 37 x 15.9, screen board centred in its width) sits with the
screen board exactly where the laptop lid puts it: picture centred left-right, board along the
north wall. The lip sits above the screen board's edge, beside the glass, so it never presses
on anything but the board's rim.

Made for an Ender-3 V3 KE (0.5 mm lines, 0.25 mm layers), no supports.

  pip install manifold3d trimesh numpy
  python3 hardware/pocket/generate_pocket_v2.py [outdir]

All sizes in mm. x = left->right seen from the front, y = south->north, z = up (tray bottom = 0).
"""
import json
import math
import os
import sys

import numpy as np
from manifold3d import Manifold

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
sys.path.insert(0, os.path.join(HERE, "..", "laptop"))
sys.path.insert(0, os.path.join(HERE, "..", "shell"))
sys.dont_write_bytecode = True   # don't touch hardware/shell/__pycache__
import generate_shell as S    # noqa: E402  (measured screen window / glass pocket / lip numbers)
import generate_laptop as LAP  # noqa: E402  (the lid: size, walls, faceplate and lip)
import generate_pocket as P    # noqa: E402  (stack size, USB-C and BOOT positions, power icon)
from generate_shell import box, cyl, to_trimesh  # noqa: E402

# ---------------- SETTINGS (mm) ----------------
L, DL = LAP.L, LAP.DL          # 74 x 40, the laptop lid
WALL, FLOOR = LAP.WALL, LAP.FLOOR
FACE_T = LAP.FACE_T            # 2.0
CLR_Z = 0.4                    # under the battery (a strip of foam tape fills it)
TUN_W, TUN_H, TUN_R = P.TUN_W, P.TUN_H, P.TUN_R   # USB-C opening, sized for the cable's plug end
TONGUE_T = min(P.TONGUE_T, FLOOR)
# -----------------------------------------------

TRAY = FLOOR + CLR_Z + P.STACK_T - S.GLASS_PROUD   # glass top ends GLASS_PROUD above the rim
TOP = TRAY + FACE_T
GLASS_TOP = TRAY + S.GLASS_PROUD
BOARD_TOP = GLASS_TOP - S.DISP_T + 1.0             # screen board top (board 1 + panel 3)

# screen board where the laptop lid has it (build_lid): picture centred left-right, board north
PIC_OFF = S.WIN_X0 - (S.L - S.DISP_PCB_W) / 2      # picture's left edge from the board's left (12.5)
DX0 = L / 2 - (PIC_OFF + S.ACTIVE_W / 2)
DY1 = DL - WALL - S.TOP_GAP
DY0 = DY1 - S.DISP_PCB_H
SX0 = DX0 - (P.STACK_W - P.SCREEN_W) / 2           # stack: screen board centred in its width
SY0 = DY0
SZ0 = GLASS_TOP - P.STACK_T


def build():
    info = {}
    # ---------------- tray ----------------
    tray = LAP.slab(0, TRAY, chamfer_bottom=True, depth=DL) - LAP.cavity(FLOOR, TRAY + 1, DL)

    # USB-C (TP4056, facing north): plug-sized opening straight through the north wall
    px = DX0 + (P.PORT_X0 + (P.SCREEN_W - P.PORT_FROM_RIGHT)) / 2
    pz = GLASS_TOP - P.PORT_BELOW_GLASS
    tray = tray - P.tunnel(px, pz, TUN_W, TUN_H, TUN_R, DL - WALL - 0.5, DL + 1)

    # BOOT button: tongue in the floor (hinged on its south end) with a post up to the button
    bx = DX0 + P.BTN_FROM_LEFT
    by = SY0 + P.BTN_FROM_SOUTH
    btn_top = GLASS_TOP - P.BTN_BELOW_GLASS
    tx0, tx1 = bx - P.TONGUE_W / 2, bx + P.TONGUE_W / 2
    ty1 = by + P.TONGUE_PAST
    ty0 = ty1 - P.TONGUE_L
    tray = tray - box(tx0 - P.SLOT, ty0, -1, tx0, ty1 + P.SLOT, FLOOR + 1)            # left slit
    tray = tray - box(tx1, ty0, -1, tx1 + P.SLOT, ty1 + P.SLOT, FLOOR + 1)            # right slit
    tray = tray - box(tx0 - P.SLOT, ty1, -1, tx1 + P.SLOT, ty1 + P.SLOT, FLOOR + 1)   # free end
    if TONGUE_T < FLOOR:
        tray = tray - box(tx0, ty0, TONGUE_T, tx1, ty1, FLOOR + 1)                     # thinner tongue
    post_top = btn_top - P.POST_GAP
    btn_post = cyl(bx, by, P.POST_D, TONGUE_T - 0.05, post_top)
    tray = tray + btn_post
    tray = tray - Manifold.extrude(P.power_icon(bx, by), P.ENGRAVE + 0.01).translate([0, 0, -0.01])

    # ---------------- faceplate (the laptop lid's, assembled position) ----------------
    face = LAP.slab(TRAY, TOP, chamfer_top=True, depth=DL)
    wx0 = DX0 + PIC_OFF
    wx1 = wx0 + S.ACTIVE_W
    wcy = (DY0 + DY1) / 2 + S.ACTIVE_OFF_Y
    wy0, wy1 = wcy - S.ACTIVE_H / 2, wcy + S.ACTIVE_H / 2
    face = face - box(wx0, wy0, TRAY - 1, wx1, wy1, TOP + 1)
    face = face - box(wx0 - S.POCKET_MARGIN_X, wy0 - S.POCKET_MARGIN_Y, TRAY - 1,
                      wx1 + S.POCKET_MARGIN_X, wy1 + S.POCKET_MARGIN_Y, GLASS_TOP + 0.2)
    face = face + LAP.lip(TRAY, DL)          # all the way round (no hinge-wire notch here)

    info.update(width=L, length=DL, thickness=TOP, tray_height=TRAY, glass_top=GLASS_TOP,
                board_x0=DX0, stack_x0=SX0, stack_y0=SY0, stack_z0=SZ0,
                room_left=SX0 - WALL, room_right=(L - WALL) - (SX0 + P.STACK_W),
                room_south=SY0 - WALL, room_north=(DL - WALL) - (SY0 + P.STACK_L),
                port_center_x=px, port_center_z=pz, button_x=bx, button_y=by, button_top=btn_top,
                post_top=post_top, window_x0=wx0, window_x1=wx1, window_y0=wy0, window_y1=wy1)
    return tray, face, btn_post, info


def fit_check(tray, face, btn_post, info):
    """The stack must not touch the case: everything up to the screen board's top is a
    66.5 x 37 block; above it only the 43 x 33 glass, which sits in the faceplate's pocket."""
    stack = box(SX0, SY0, SZ0, SX0 + P.STACK_W, SY0 + P.STACK_L, BOARD_TOP)
    gcx = (info["window_x0"] + info["window_x1"]) / 2
    gcy = (info["window_y0"] + info["window_y1"]) / 2
    glass = box(gcx - S.GLASS_W / 2, gcy - S.GLASS_H / 2, BOARD_TOP, gcx + S.GLASS_W / 2, gcy + S.GLASS_H / 2,
                GLASS_TOP)
    hit_tray = ((tray - btn_post) ^ (stack + glass)).volume()
    hit_face = (face ^ (stack + glass)).volume()
    return hit_tray, hit_face


def main():
    import trimesh  # noqa: F401
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    out = args[0] if args else HERE
    os.makedirs(out, exist_ok=True)
    tray, face, btn_post, info = build()

    ht, hf = fit_check(tray, face, btn_post, info)
    print("fit check: stack vs tray %.3f mm3, stack/glass vs faceplate %.3f mm3" % (ht, hf))

    # one STL: tray floor down + faceplate face down, side by side
    lo = tray.bounding_box()
    t = tray.translate([-lo[0], -lo[1], -lo[2]])
    f = face.rotate([180, 0, 0])
    flo = f.bounding_box()
    f = f.translate([-flo[0] + (lo[3] - lo[0]) + 6.0, -flo[1], -flo[2]])
    plate = to_trimesh(t + f)
    plate.export(os.path.join(out, "MusicLink_Pocket_v2.stl"))

    if "--parts" in sys.argv:   # assembled-position parts + numbers, for renders
        to_trimesh(tray).export(os.path.join(out, "tray.stl"))
        to_trimesh(face).export(os.path.join(out, "face.stl"))
        with open(os.path.join(out, "dims.json"), "w") as fh:
            json.dump({**info, "STACK_W": P.STACK_W, "STACK_L": P.STACK_L, "BOARD_TOP": BOARD_TOP}, fh)

    fil_area = math.pi * (1.75 / 2) ** 2
    for name, part in (("Tray", tray), ("Face", face)):
        m = to_trimesh(part)
        print("%-5s watertight=%s size=%s vol=%.0f mm3  %.2f m  %.1f g"
              % (name, m.is_watertight, np.round(m.extents, 2), m.volume, m.volume / fil_area / 1000,
                 m.volume * 1.24e-3))
    print("plate size=%s mm, watertight=%s" % (np.round(plate.extents, 1), plate.is_watertight))
    for k, v in info.items():
        print("  %-15s %.2f" % (k, v))


if __name__ == "__main__":
    main()
