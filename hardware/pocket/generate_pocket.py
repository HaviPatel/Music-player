#!/usr/bin/env python3
"""MusicLink Pocket: a screwed body + face cover around the finished stack -> one print-ready STL.

The stack (built by hand, measured): face cover on top, then the 2.0" screen (board 62 x 37),
the C3 + TP4056 + wiring under it and the battery at the back. Without the face cover it is
66.5 wide x 37 long x 15.9 thick (glass top to battery bottom), the screen board centred in the
width. The face cover holds the screen in its glass pocket (same window/pocket as the shell's
faceplate v3), so there are no standoffs.

  body   = tray around the stack, 4 corner posts for M3x4x5 brass heat-set inserts, USB-C tunnel
           on the north wall, BOOT button (flexing tongue + post) in the back
  cover  = face cover with the screen window/glass pocket and 4 holes for M3x5 screws

Made for an Ender-3 V3 KE (0.5 mm lines, 0.25 mm layers): walls 3 lines, floor 5 layers, cover 8
layers, nothing needs supports (the tunnel roof is a short bridge).

  pip install manifold3d trimesh numpy
  python3 hardware/pocket/generate_pocket.py [outdir]

All sizes in mm. x = left->right seen from the front, y = south->north, z = up (body bottom = 0).
"Screen" positions are measured from the screen board's edges, as the user measured them.
"""
import math
import os
import sys

import numpy as np
from manifold3d import CrossSection, JoinType, Manifold

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "shell"))
sys.dont_write_bytecode = True   # don't touch hardware/shell/__pycache__
import generate_shell as S  # noqa: E402  (measured screen window / glass pocket numbers + helpers)
from generate_shell import box, cyl, rounded_rect, to_trimesh  # noqa: E402

# ---------------- SETTINGS (mm) ----------------
STACK_W, STACK_L, STACK_T = 66.5, 37.0, 15.9   # measured, without the face cover
SCREEN_W = S.DISP_PCB_W                        # 62, centred in the stack's width
CLR = 0.5           # room around the stack each side (prints shrink a little as they cool)
CLR_Z = 0.4         # under the battery (a strip of foam tape fills it)
WALL = 1.5          # 3 lines @ 0.5
FLOOR = 1.25        # 5 layers @ 0.25
FACE_T = 2.0        # face cover (8 layers), as the shell
GLASS_DOWN = FACE_T - (S.GLASS_PROUD + 0.2)    # glass top sits this far under the cover top (0.8)
CORNER_R = 4.0
CHAMFER = 0.5       # 45 deg on the bed-side outer edges

# M3x4x5 brass heat-set inserts (M3, 4 long, 5 across) + M3x5 screws through the cover
BOSS_D = 8.5
INSERT_D = 4.3
INSERT_DEPTH = 5.0  # insert length + 1 mm for the plastic it pushes down
SCREW_HOLE = 3.4
BOSS_GAP = 0.3      # post to stack
END = BOSS_D + BOSS_GAP                        # north/south zone for the posts

# charging port (TP4056 USB-C, facing north), measured from the screen board
PORT_X0, PORT_FROM_RIGHT = 35.8, 15.7          # port spans 35.8 .. 62 - 15.7 from the screen's left
PORT_BELOW_GLASS = 8.4                         # port centre under the glass top
TUN_W, TUN_H, TUN_R = 13.0, 7.5, 1.5           # plug-sized tunnel (fits the cable's moulded end)
TUN_WALL = 1.2

# BOOT button (C3), pressed from the back
BTN_FROM_LEFT, BTN_FROM_SOUTH = 14.4, 16.8     # from the screen board's left / south edge
BTN_BELOW_GLASS = 8.9                          # button top under the glass top
POST_D = 3.0
POST_GAP = 0.3      # post top to button (so it isn't pressed all the time)
TONGUE_W, TONGUE_L = 8.0, 14.0
TONGUE_T = 1.0      # 4 layers: an easy press
TONGUE_PAST = 2.0   # tongue runs this far past the post
SLOT = 0.6
ENGRAVE = 0.25      # power symbol on the outside, 1 layer
# -----------------------------------------------

SEG = 64
W = STACK_W + 2 * CLR + 2 * WALL                      # 70.5
LEN = STACK_L + 2 * CLR + 2 * (WALL + END)            # 58.6
SX0, SY0, SZ0 = WALL + CLR, WALL + END + CLR, FLOOR + CLR_Z   # stack's south-west-bottom corner
GLASS_TOP = SZ0 + STACK_T
TOP = GLASS_TOP + GLASS_DOWN                           # cover top = total thickness
HB = TOP - FACE_T                                      # body height (cover sits on its rim)
SCREEN_X0 = SX0 + (STACK_W - SCREEN_W) / 2
BOSSES = [(WALL + BOSS_D / 2, WALL + BOSS_D / 2), (W - WALL - BOSS_D / 2, WALL + BOSS_D / 2),
          (WALL + BOSS_D / 2, LEN - WALL - BOSS_D / 2), (W - WALL - BOSS_D / 2, LEN - WALL - BOSS_D / 2)]


def slab(z0, z1, chamfer_bottom=False, chamfer_top=False):
    """Rounded W x LEN slab with an optional 45 deg chamfer on the bottom/top outer edge."""
    c = CHAMFER
    a, b = z0 + (c if chamfer_bottom else 0), z1 - (c if chamfer_top else 0)
    m = rounded_rect(0, 0, W, LEN, CORNER_R, a, b)
    if chamfer_bottom:
        m = m + Manifold.batch_hull([rounded_rect(c, c, W - c, LEN - c, CORNER_R - c, z0, z0 + 0.01),
                                     rounded_rect(0, 0, W, LEN, CORNER_R, a - 0.01, a)])
    if chamfer_top:
        m = m + Manifold.batch_hull([rounded_rect(0, 0, W, LEN, CORNER_R, b, b + 0.01),
                                     rounded_rect(c, c, W - c, LEN - c, CORNER_R - c, z1 - 0.01, z1)])
    return m


def cavity(z0, z1):
    return rounded_rect(WALL, WALL, W - WALL, LEN - WALL, CORNER_R - WALL, z0, z1)


def tunnel(cx, cz, w, h, r, y_in, y_out):
    """Rounded-rectangle tunnel along y (x-z cross-section), from y_in to y_out."""
    cs = CrossSection.square([w - 2 * r, h - 2 * r]).translate([-(w - 2 * r) / 2, -(h - 2 * r) / 2])
    cs = cs.offset(r, JoinType.Round, 2.0, SEG)
    m = Manifold.extrude(cs, y_out - y_in)
    # (u, v, w) -> (x = cx + u, y = y_out - w, z = cz + v): a proper rotation, no mirroring
    return m.transform(np.array([[1, 0, 0, cx], [0, 0, -1, y_out], [0, 1, 0, cz]], dtype=float))


def power_icon(cx, cy, r=3.0, stroke=0.8):
    """The on/off symbol: an open ring + a bar, strokes >= 0.8 mm so they print."""
    ring = CrossSection.circle(r, SEG) - CrossSection.circle(r - stroke, SEG)
    gap = CrossSection([[(0, 0), (-r * 0.75, r * 1.3), (r * 0.75, r * 1.3)]])   # opening at the top
    bar = CrossSection.square([stroke, r + 0.6]).translate([-stroke / 2, 0.1])
    return ((ring - gap) + bar).translate([cx, cy])


def build():
    info = {}
    # ---------------- body ----------------
    body = slab(0, HB, chamfer_bottom=True) - cavity(FLOOR, HB + 1)
    inside = cavity(FLOOR - 0.05, HB)
    for bx, by in BOSSES:
        post = cyl(bx, by, BOSS_D, FLOOR - 0.05, HB)
        # fill the gap between the post and the rounded inner corner so they fuse
        cx0, cx1 = (WALL - 0.01, bx) if bx < W / 2 else (bx, W - WALL + 0.01)
        cy0, cy1 = (WALL - 0.01, by) if by < LEN / 2 else (by, LEN - WALL + 0.01)
        body = body + ((post + box(cx0, cy0, FLOOR - 0.05, cx1, cy1, HB)) ^ inside)
    for bx, by in BOSSES:
        body = body - cyl(bx, by, INSERT_D, HB - INSERT_DEPTH, HB + 1)

    # USB-C: a plug-sized tunnel through a solid block in the north zone, ending at the stack
    px = SCREEN_X0 + (PORT_X0 + (SCREEN_W - PORT_FROM_RIGHT)) / 2
    pz = GLASS_TOP - PORT_BELOW_GLASS
    y_in = LEN - WALL - END                              # where the stack's space starts
    blk = box(px - TUN_W / 2 - TUN_WALL, y_in, FLOOR - 0.05, px + TUN_W / 2 + TUN_WALL, LEN - WALL + 0.01,
              pz + TUN_H / 2 + TUN_WALL)
    body = body + (blk ^ inside)
    body = body - tunnel(px, pz, TUN_W, TUN_H, TUN_R, y_in - 0.01, LEN + 1)

    # BOOT button: tongue in the floor (hinged on its south end) with a post up to the button
    bx = SCREEN_X0 + BTN_FROM_LEFT
    by = SY0 + BTN_FROM_SOUTH
    btn_top = GLASS_TOP - BTN_BELOW_GLASS
    tx0, tx1 = bx - TONGUE_W / 2, bx + TONGUE_W / 2
    ty1 = by + TONGUE_PAST
    ty0 = ty1 - TONGUE_L
    body = body - box(tx0 - SLOT, ty0, -1, tx0, ty1 + SLOT, FLOOR + 1)          # left slit
    body = body - box(tx1, ty0, -1, tx1 + SLOT, ty1 + SLOT, FLOOR + 1)          # right slit
    body = body - box(tx0 - SLOT, ty1, -1, tx1 + SLOT, ty1 + SLOT, FLOOR + 1)   # free end
    body = body - box(tx0, ty0, TONGUE_T, tx1, ty1, FLOOR + 1)                  # thinner tongue
    post_top = btn_top - POST_GAP
    btn_post = cyl(bx, by, POST_D, TONGUE_T - 0.05, post_top)
    body = body + btn_post
    body = body - Manifold.extrude(power_icon(bx, by), ENGRAVE + 0.01).translate([0, 0, -0.01])

    # ---------------- face cover (assembled position) ----------------
    cover = slab(HB, TOP, chamfer_top=True)
    pic_off = S.WIN_X0 - (S.L - S.DISP_PCB_W) / 2       # picture's left edge from the board's left (12.5)
    wx0 = SCREEN_X0 + pic_off
    wx1 = wx0 + S.ACTIVE_W
    wcy = SY0 + STACK_L / 2 + S.ACTIVE_OFF_Y
    wy0, wy1 = wcy - S.ACTIVE_H / 2, wcy + S.ACTIVE_H / 2
    cover = cover - box(wx0, wy0, HB - 1, wx1, wy1, TOP + 1)
    cover = cover - box(wx0 - S.POCKET_MARGIN_X, wy0 - S.POCKET_MARGIN_Y, HB - 1,
                        wx1 + S.POCKET_MARGIN_X, wy1 + S.POCKET_MARGIN_Y, GLASS_TOP)
    for hx, hy in BOSSES:
        cover = cover - cyl(hx, hy, SCREW_HOLE, HB - 1, TOP + 1)

    info.update(width=W, length=LEN, thickness=TOP, body_height=HB, glass_top=GLASS_TOP,
                screen_x0=SCREEN_X0, port_center_x=px, port_center_z=pz, tunnel_length=LEN - y_in,
                button_x=bx, button_y=by, button_top=btn_top, post_top=post_top,
                window_x0=wx0, window_x1=wx1, window_y0=wy0, window_y1=wy1,
                screw_into_insert=5.0 - FACE_T)
    return body, cover, btn_post, info


def fit_check(body, cover, btn_post, info):
    """The stack (and its glass, which sits in the cover's pocket) must not touch the case."""
    stack = box(SX0, SY0, SZ0, SX0 + STACK_W, SY0 + STACK_L, HB)
    gcx = (info["window_x0"] + info["window_x1"]) / 2
    gcy = (info["window_y0"] + info["window_y1"]) / 2
    glass = box(gcx - S.GLASS_W / 2, gcy - S.GLASS_H / 2, HB, gcx + S.GLASS_W / 2, gcy + S.GLASS_H / 2, GLASS_TOP)
    hit_body = ((body - btn_post) ^ stack).volume()
    hit_cover = ((cover ^ stack).volume() + (cover ^ glass).volume())
    return hit_body, hit_cover


def main():
    import trimesh  # noqa: F401
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    out = args[0] if args else HERE
    os.makedirs(out, exist_ok=True)
    body, cover, btn_post, info = build()

    hb, hc = fit_check(body, cover, btn_post, info)
    print("fit check: stack vs body %.3f mm3, stack/glass vs cover %.3f mm3" % (hb, hc))

    # one STL: body floor down + cover face down, side by side
    lo = body.bounding_box()
    b = body.translate([-lo[0], -lo[1], -lo[2]])
    c = cover.rotate([180, 0, 0])
    clo = c.bounding_box()
    c = c.translate([-clo[0] + (lo[3] - lo[0]) + 6.0, -clo[1], -clo[2]])
    plate = to_trimesh(b + c)
    plate.export(os.path.join(out, "MusicLink_Pocket.stl"))

    fil_area = math.pi * (1.75 / 2) ** 2
    for name, part in (("Body", body), ("Cover", cover)):
        m = to_trimesh(part)
        print("%-6s watertight=%s size=%s vol=%.0f mm3  %.2f m  %.1f g"
              % (name, m.is_watertight, np.round(m.extents, 2), m.volume, m.volume / fil_area / 1000,
                 m.volume * 1.24e-3))
    print("plate  size=%s mm, watertight=%s" % (np.round(plate.extents, 1), plate.is_watertight))
    for k, v in info.items():
        print("  %-18s %.2f" % (k, v))


if __name__ == "__main__":
    main()
