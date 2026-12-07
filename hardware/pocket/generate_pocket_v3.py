#!/usr/bin/env python3
"""MusicLink Pocket v3: two looks for the same stack, both with a click-in faceplate and a
keyring / lanyard hole -> two print-ready STLs.

  v3        = v2 (the laptop lid's faceplate on a 74 x 40 tray) plus:
              - the BOOT tab moved 1 mm away from the charging port (south);
              - a keyring / lanyard hole through the corner next to the free strip of the stack;
              - snap ridges on the faceplate's lip that click into grooves in the tray walls.
  v3 Screw  = the same, plus a short "chin" at the south end (opposite the charging port) that
              holds two M3 screws and a keyring hole between them:
              - the screws go in from the BACK, through flush counterbores, into M3x4x5 brass
                inserts melted into two posts that hang down from the faceplate, so the front
                stays clean;
              - an Apple-Music-style note logo engraved on the back.

The stack (66.5 x 37 x 15.9, screen board centred in its width) and its screen board sit exactly
where v2 has them relative to the faceplate window (picture centred left-right).

  pip install manifold3d trimesh numpy
  python3 hardware/pocket/generate_pocket_v3.py [outdir]

All sizes in mm. x = left->right seen from the front, y = south->north (the charging port is
north), z = up (tray bottom = 0).
"""
import math
import os
import sys

import numpy as np
from manifold3d import CrossSection, JoinType, Manifold

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
sys.path.insert(0, os.path.join(HERE, "..", "laptop"))
sys.path.insert(0, os.path.join(HERE, "..", "shell"))
sys.dont_write_bytecode = True   # don't touch hardware/shell/__pycache__
import generate_shell as S    # noqa: E402  (measured screen window / glass pocket / lip numbers)
import generate_laptop as LAP  # noqa: E402  (lid size, walls, slab / cavity / lip helpers)
import generate_pocket as P    # noqa: E402  (stack size, USB-C and BOOT positions, power icon)
from generate_shell import box, cyl, to_trimesh  # noqa: E402

# ---------------- SETTINGS (mm) ----------------
L = LAP.L                      # 74 wide, like the laptop lid
WALL, FLOOR, FACE_T = LAP.WALL, LAP.FLOOR, LAP.FACE_T
CLR_Z = 0.4                    # under the battery (foam tape)
BTN_SHIFT = -1.0               # BOOT tab 1 mm further from the charging port than v1/v2 measured

# click-in faceplate: a ridge on the lip's left/right outer faces, a groove in the tray walls
RIDGE = 0.30                   # ridge height (the lip sits 0.15 from the wall: 0.15 interference)
GROOVE = 0.35                  # groove depth in the 1 mm wall
RIDGE_LEN = 18.0

# keyring / lanyard hole
KEY_D_CORNER = 3.4             # v3: through the south-east corner (fits a split ring or a cord)
KEY_D_CHIN = 4.0               # v3 Screw: in the middle of the chin
KEY_TUBE_WALL = 1.8

# v3 Screw: chin with two M3 screws from the back into brass inserts in faceplate posts
BOSS_D = 6.7                   # post around a 4.3 insert hole
INSERT_D, INSERT_DEPTH = 4.3, 5.0
BOSS_CLR = 0.2                 # post to tray wall / floor pad
PAD_D, PAD_TOP = 7.0, 3.0      # floor pad under each post (holds the counterbore)
SCREW_HOLE, HEAD_D, HEAD_DEPTH = 3.4, 6.2, 2.0   # M3x5 pan head sits flush in the back

LOGO_SIZE = 17.0               # Apple-Music-style squircle + note, engraved on the back
LOGO_DEPTH = 0.5               # 2 layers
# -----------------------------------------------

SEG = 64
STACK_W, STACK_L, STACK_T = P.STACK_W, P.STACK_L, P.STACK_T
TRAY = FLOOR + CLR_Z + STACK_T - S.GLASS_PROUD    # 16.3: glass top ends GLASS_PROUD above the rim
TOP = TRAY + FACE_T
GLASS_TOP = TRAY + S.GLASS_PROUD
BOARD_TOP = GLASS_TOP - S.DISP_T + 1.0
PIC_OFF = S.WIN_X0 - (S.L - S.DISP_PCB_W) / 2      # picture's left edge from the board's left (12.5)
DX0 = L / 2 - (PIC_OFF + S.ACTIVE_W / 2)           # board's left edge (picture centred), as v2
SX0 = DX0 - (STACK_W - P.SCREEN_W) / 2
SX1 = SX0 + STACK_W
SZ0 = GLASS_TOP - STACK_T


def along_y(cs, y0, y1):
    """Extrude an (x, z) cross-section along y from y0 to y1."""
    m = Manifold.extrude(cs, y1 - y0)
    return m.transform(np.array([[1, 0, 0, 0], [0, 0, 1, y0], [0, 1, 0, 0]], dtype=float))


def trapezoid(x_face, depth, zc, half_base, half_top, side):
    """Ridge / groove profile on a wall face at x_face, growing `depth` toward -x (side=-1, left)
    or +x (side=+1, right): 45-degree flanks, so it prints and clicks in and out."""
    s = side
    pts = [(x_face - s * 0.01, zc - half_base), (x_face + s * depth, zc - half_top),
           (x_face + s * depth, zc + half_top), (x_face - s * 0.01, zc + half_base)]
    area = sum(a[0] * b[1] - b[0] * a[1] for a, b in zip(pts, pts[1:] + pts[:1]))
    return CrossSection([pts if area > 0 else pts[::-1]])


def note_logo(cx, cy, size, mirror):
    """Apple-Music-style mark: rounded-square outline with a beamed pair of eighth notes.
    Strokes >= 0.8 mm. mirror=True draws it flipped left-right (for the back, read from behind)."""
    h = size / 2
    r = size * 0.24
    st = 0.9

    def rrect(w, hh, rr):
        return (CrossSection.square([w - 2 * rr, hh - 2 * rr]).translate([-(w - 2 * rr) / 2, -(hh - 2 * rr) / 2])
                .offset(rr, JoinType.Round, 2.0, SEG))

    frame = rrect(size, size, r) - rrect(size - 2 * st, size - 2 * st, r - st)
    u = size / 17.0                       # glyph unit (designed on a 17 mm mark)
    head = CrossSection.circle(1.0, SEG).scale([1.45 * u, 1.05 * u]).rotate(-22)
    stem_w, stem_h = 0.95 * u, 7.6 * u
    x1, x2 = -2.6 * u, 3.0 * u            # stems (right edge of each head)
    yb1, yb2 = -3.6 * u, -2.6 * u         # head centres (the right note sits a bit higher)
    glyph = head.translate([x1 - 1.0 * u, yb1]) + head.translate([x2 - 1.0 * u, yb2])
    glyph = glyph + CrossSection.square([stem_w, stem_h]).translate([x1 - stem_w + 0.25 * u, yb1])
    glyph = glyph + CrossSection.square([stem_w, stem_h]).translate([x2 - stem_w + 0.25 * u, yb2])
    t1, t2 = yb1 + stem_h, yb2 + stem_h   # beam across the stem tops, 1.6 u thick
    beam = CrossSection([[(x1 - stem_w + 0.25 * u, t1 - 1.6 * u), (x2 + 0.25 * u, t2 - 1.6 * u),
                          (x2 + 0.25 * u, t2), (x1 - stem_w + 0.25 * u, t1)]])
    mark = frame + glyph + beam
    if mirror:
        mark = mark.mirror([1, 0])
    return mark.translate([cx, cy])


def build(screw):
    """Returns tray, face, button post, info for v3 (screw=False) or v3 Screw (screw=True)."""
    info = {}
    # chin: room for the posts (and the floor pads under them) south of the stack, 0.3 clear
    chin = (WALL + BOSS_CLR + BOSS_D / 2 + max(BOSS_D, PAD_D) / 2 + 0.3) - (WALL + S.TOP_GAP) if screw else 0.0
    sy0 = WALL + S.TOP_GAP + chin                    # stack's south edge (v2: 1.5)
    length = sy0 + STACK_L + S.TOP_GAP + WALL        # v2: 40
    dy0, dy1 = sy0, sy0 + S.DISP_PCB_H

    # ---------------- tray ----------------
    tray = LAP.slab(0, TRAY, chamfer_bottom=True, depth=length) - LAP.cavity(FLOOR, TRAY + 1, length)
    inside = LAP.cavity(FLOOR - 0.05, TRAY, length)

    # USB-C through the north wall (as v2)
    px = DX0 + (P.PORT_X0 + (P.SCREEN_W - P.PORT_FROM_RIGHT)) / 2
    pz = GLASS_TOP - P.PORT_BELOW_GLASS
    tray = tray - P.tunnel(px, pz, P.TUN_W, P.TUN_H, P.TUN_R, length - WALL - 0.5, length + 1)

    # BOOT: tongue in the back with a post up to the button, 1 mm further south than v2
    bx = DX0 + P.BTN_FROM_LEFT
    by = sy0 + P.BTN_FROM_SOUTH + BTN_SHIFT
    btn_top = GLASS_TOP - P.BTN_BELOW_GLASS
    tx0, tx1 = bx - P.TONGUE_W / 2, bx + P.TONGUE_W / 2
    ty1 = by + P.TONGUE_PAST
    ty0 = ty1 - P.TONGUE_L
    tray = tray - box(tx0 - P.SLOT, ty0, -1, tx0, ty1 + P.SLOT, FLOOR + 1)
    tray = tray - box(tx1, ty0, -1, tx1 + P.SLOT, ty1 + P.SLOT, FLOOR + 1)
    tray = tray - box(tx0 - P.SLOT, ty1, -1, tx1 + P.SLOT, ty1 + P.SLOT, FLOOR + 1)
    post_top = btn_top - P.POST_GAP
    btn_post = cyl(bx, by, P.POST_D, FLOOR - 0.05, post_top)
    tray = tray + btn_post
    tray = tray - Manifold.extrude(P.power_icon(bx, by), P.ENGRAVE + 0.01).translate([0, 0, -0.01])

    # click-in grooves in the left / right walls (centred on the stack, or its north half on Screw)
    zc = TRAY - S.LIP_D / 2
    ry0 = sy0 + (STACK_L - RIDGE_LEN) / 2 + (6.0 if screw else 0.0)
    ry1 = ry0 + RIDGE_LEN
    for side, xf in ((-1, WALL), (+1, L - WALL)):
        g = trapezoid(xf, GROOVE, zc, 0.6 + 0.1, 0.3, side)   # (faces swapped: the groove cuts INTO the wall)
        tray = tray - along_y(g, ry0 - 0.6, ry1 + 0.6)

    # keyring hole
    key_cuts = []
    if not screw:
        # south-east corner: the stack leaves a free strip on the right; fill the corner solid and
        # put the hole on the corner's rounding centre, so the ring wraps an even wall all round
        kx, ky = L - LAP.CORNER_R, LAP.CORNER_R
        col = box(SX1 + 0.3, -0.01, FLOOR - 0.05, L + 0.01, ky + KEY_D_CORNER / 2 + 2.5, TRAY)
        tray = tray + (col ^ inside)
        key_cuts.append(col)
        tray = tray - cyl(kx, ky, KEY_D_CORNER, -1, TRAY + 1)
        key_d = KEY_D_CORNER
    else:
        kx, ky = L / 2, WALL + 3.0
        key_d = KEY_D_CHIN
        tube = cyl(kx, ky, key_d + 2 * KEY_TUBE_WALL, FLOOR - 0.05, TRAY)
        tray = tray + (tube ^ inside) - cyl(kx, ky, key_d, -1, TRAY + 1)
        key_cuts.append(cyl(kx, ky, key_d + 2 * KEY_TUBE_WALL, -1, TRAY + 1))

    bosses = []
    if screw:
        bxl = WALL + BOSS_CLR + BOSS_D / 2
        byc = WALL + BOSS_CLR + BOSS_D / 2
        bosses = [(bxl, byc), (L - bxl, byc)]
        for x, y in bosses:   # floor pads with a flush counterbore for the screw head
            tray = tray + (cyl(x, y, PAD_D, FLOOR - 0.05, PAD_TOP) ^ inside)
            tray = tray - cyl(x, y, SCREW_HOLE, -1, PAD_TOP + 1)
            tray = tray - cyl(x, y, HEAD_D, -1, HEAD_DEPTH)
        # the logo, centred in the free part of the back (right of the BOOT tab), read from behind
        lx = (tx1 + L) / 2 + 1.0
        ly = sy0 + STACK_L / 2
        tray = tray - Manifold.extrude(note_logo(lx, ly, LOGO_SIZE, mirror=True), LOGO_DEPTH + 0.01).translate([0, 0, -0.01])
        info.update(logo_x=lx, logo_y=ly)

    # ---------------- faceplate (assembled position) ----------------
    face = LAP.slab(TRAY, TOP, chamfer_top=True, depth=length)
    wx0 = DX0 + PIC_OFF
    wx1 = wx0 + S.ACTIVE_W
    wcy = (dy0 + dy1) / 2 + S.ACTIVE_OFF_Y
    wy0, wy1 = wcy - S.ACTIVE_H / 2, wcy + S.ACTIVE_H / 2
    face = face - box(wx0, wy0, TRAY - 1, wx1, wy1, TOP + 1)
    face = face - box(wx0 - S.POCKET_MARGIN_X, wy0 - S.POCKET_MARGIN_Y, TRAY - 1,
                      wx1 + S.POCKET_MARGIN_X, wy1 + S.POCKET_MARGIN_Y, GLASS_TOP + 0.2)
    lip = LAP.lip(TRAY, length)
    for c in key_cuts:   # the lip steps around the keyring corner / tube (0.2 mm clear)
        bb = c.bounding_box()
        lip = lip - box(bb[0] - 0.2, bb[1] - 0.2, TRAY - S.LIP_D - 1, bb[3] + 0.2, bb[4] + 0.2, TRAY + 1)
    for side, xf in ((-1, WALL + S.LIP_CLEAR), (+1, L - WALL - S.LIP_CLEAR)):
        lip = lip + along_y(trapezoid(xf, RIDGE, zc, 0.5, 0.25, side), ry0, ry1)
    face = face + lip
    face = face - cyl(kx, ky, key_d, TRAY - 1, TOP + 1)
    for x, y in bosses:   # posts that hang down to the floor pads, with the brass insert at the tip
        post = cyl(x, y, BOSS_D, PAD_TOP + 0.1, TRAY + 0.01)
        face = (face + post) - cyl(x, y, INSERT_D, PAD_TOP + 0.1 - 1, PAD_TOP + 0.1 + INSERT_DEPTH)

    info.update(width=L, length=length, thickness=TOP, tray_height=TRAY, chin=chin, stack_y0=sy0,
                button_x=bx, button_y=by, button_top=btn_top, post_top=post_top,
                port_center_x=px, port_center_z=pz, key_x=kx, key_y=ky, key_d=key_d,
                window_x0=wx0, window_x1=wx1, window_y0=wy0, window_y1=wy1,
                ridge_y0=ry0, ridge_y1=ry1)
    if screw:
        info.update(screw_into_insert=5.0 - (PAD_TOP - HEAD_DEPTH))
    return tray, face, btn_post, bosses, info


def checks(tray, face, btn_post, info):
    """Stack + glass vs both parts, and faceplate vs tray (the ridges sit inside the grooves)."""
    sy0 = info["stack_y0"]
    stack = box(SX0, sy0, SZ0, SX1, sy0 + STACK_L, BOARD_TOP)
    gcx = (info["window_x0"] + info["window_x1"]) / 2
    gcy = (info["window_y0"] + info["window_y1"]) / 2
    glass = box(gcx - S.GLASS_W / 2, gcy - S.GLASS_H / 2, BOARD_TOP, gcx + S.GLASS_W / 2, gcy + S.GLASS_H / 2,
                GLASS_TOP)
    return (((tray - btn_post) ^ (stack + glass)).volume(), (face ^ (stack + glass)).volume(),
            (face ^ tray).volume())


def main():
    import trimesh  # noqa: F401
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    out = args[0] if args else HERE
    os.makedirs(out, exist_ok=True)
    fil_area = math.pi * (1.75 / 2) ** 2
    parts = {}
    for name, screw in (("MusicLink_Pocket_v3", False), ("MusicLink_Pocket_v3_Screw", True)):
        tray, face, btn_post, bosses, info = build(screw)
        a, b, c = checks(tray, face, btn_post, info)
        print("%s: stack vs tray %.3f, stack/glass vs face %.3f, face vs tray %.3f mm3" % (name, a, b, c))
        lo = tray.bounding_box()
        t = tray.translate([-lo[0], -lo[1], -lo[2]])
        f = face.rotate([180, 0, 0])
        flo = f.bounding_box()
        f = f.translate([-flo[0] + (lo[3] - lo[0]) + 6.0, -flo[1], -flo[2]])
        plate = to_trimesh(t + f)
        plate.export(os.path.join(out, name + ".stl"))
        for pn, part in (("tray", tray), ("face", face)):
            m = to_trimesh(part)
            print("  %-5s watertight=%s size=%s %.1f g" % (pn, m.is_watertight, np.round(m.extents, 2), m.volume * 1.24e-3))
        print("  plate %s mm, %.2f m filament" % (np.round(plate.extents, 1), plate.volume / fil_area / 1000))
        for k, v in info.items():
            print("    %-18s %.2f" % (k, v))
        parts[name] = (tray, face, bosses, info)
    if "--parts" in sys.argv:   # assembled-position parts + numbers, for renders
        import json
        for name, (tray, face, bosses, info) in parts.items():
            to_trimesh(tray).export(os.path.join(out, name + "_tray.stl"))
            to_trimesh(face).export(os.path.join(out, name + "_face.stl"))
            with open(os.path.join(out, name + ".json"), "w") as fh:
                json.dump({**info, "bosses": bosses, "SX0": SX0, "STACK_W": STACK_W, "STACK_L": STACK_L,
                           "SZ0": SZ0, "BOARD_TOP": BOARD_TOP, "DX0": DX0}, fh)


if __name__ == "__main__":
    main()
