#!/usr/bin/env python3
"""MusicLink mini laptop: lid (display, C3 under it) and base (3 keys + battery + charger) -> 2 print-ready STLs.

  Top    = lid tray (prints back down)  + flush faceplate (prints face down)
  Bottom = base tray (prints floor down) + key deck       (prints face down)

The lid and base are joined by two pin hinges (a 1.75 mm piece of filament each) and a hollow
centre barrel that carries the 5 wires (3.6 V, GND, 3 buttons) from the base into the lid.
Display, button, key and lip numbers come from hardware/shell/generate_shell.py (measured on the
real parts), so both cases stay in sync. The lid has the shell's stack (tray 12 + faceplate 2,
8 mm under the display board for the C3 and its wiring) and is only as deep as the display board
(DL), so the closed lid covers the back of the base and leaves the 3 keys usable.

Made for fast printing on an Ender-3 V3 KE (0.4 nozzle, 0.5 mm lines, 0.25 mm layers): walls are
2 lines, floors 4 layers, plates 8 layers, every hinge barrel sits on a 45 deg gusset, and nothing
needs supports. The lid never touches the base from closed to flat (0-180 deg; the script checks
that on every run); on a table it comes to rest at about 150 deg.

  pip install manifold3d trimesh numpy
  python3 hardware/laptop/generate_laptop.py [outdir]

All sizes in mm. x = left->right, y = front->back, z = up (base frame; the lid frame is the same
with y = hinge edge -> top edge and z = back -> front face).
"""
import math
import os
import sys

import numpy as np
from manifold3d import CrossSection, Manifold

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "shell"))
sys.dont_write_bytecode = True   # don't touch hardware/shell/__pycache__
import generate_shell as S  # noqa: E402  (measured display/button/lip numbers + helpers)
from generate_shell import box, cyl, rounded_rect, to_trimesh  # noqa: E402

# ---------------- SETTINGS (mm) ----------------
L = 74.0            # width (left-right), same for lid and base
D = 61.0            # base depth (front-back) without the hinge barrels
DL = 40.0           # lid depth: just the display board, so the closed lid leaves the keys free
CORNER_R = 3.0
WALL = 1.0          # 2 lines @ 0.5
FLOOR = 1.0         # 4 layers @ 0.25
CHAMFER = 0.5       # 45 deg on every bed-side outer edge (hides the first-layer bulge)

TRAY_B = 8.0        # base tray height
DECK_T = 2.0        # key deck (8 layers)
HB = TRAY_B + DECK_T
TRAY_L = 12.0       # lid tray height, as the shell: 8 mm under the display board for the C3
FACE_T = 2.0        # flush faceplate (8 layers)
HL = TRAY_L + FACE_T

# hinges: axis behind the back walls, at the seam between lid and base
KN_R = 4.0          # barrel radius (all barrels)
KN_CLEAR = 0.4      # barrel to the other part's back wall
AY = D + KN_R + KN_CLEAR
HINGE_LEN = 16.0
HINGE_X0 = (4.0, L - 4.0 - HINGE_LEN)
OUTER_KN = 5.0      # base barrels on each side of the lid barrel
KN_GAP = 0.2
PIN_D = 1.8         # 1.75 filament pin: snug, so friction holds the screen angle
PIN_HEAD_D = 3.4    # counterbore for the melted pin head
PIN_HEAD_DEPTH = 0.8
WIRE_LEN = 16.0     # centre barrel: base half | lid half, no pin
WIRE_X0 = L / 2 - WIRE_LEN / 2
WIRE_BORE = 4.4     # 5 x 28 AWG silicone wires
WIRE_END = 1.2      # closed end of each half
CHAN_W = 5.4        # wire channel from the bore into the case
CHAN_DZ0, CHAN_DZ1 = 5.4, 1.4   # channel spans (part height - DZ0) .. (part height - DZ1)
LID_WIRE_Z0 = 5.6   # lid wall opening starts here (under the display board, above the gusset)

# base parts
BTN_FROM_SOUTH = 2.5
TP_L, TP_W = 28.0, 17.5      # TP4056 USB-C module            <-- measure
TP_CLEAR = 0.5
USB_W, USB_Z0, USB_Z1 = 9.6, 0.8, 5.0   # USB-C cutout, heights above the floor
BAT_L, BAT_W = 52.5, 35.5    # SX 523450 (50 x 34 x 5.2) + room for tape and its protection board
BAT_X0, BAT_Y0 = 2.3, 21.5   # clear of the deck lip (battery top 6.2-6.5 > lip bottom 6)
MT_L, MT_W = 37.2, 17.4      # MT3608 (lying N-S at the back right)   <-- measure
RIB_T, RIB_H = 1.0, 1.5

# lid parts (the C3 sits under the display, stuck on by the user: no bay, no USB hole)
LOGO = True                  # record logo engraved on the lid back
ICONS = True                 # prev / play / next engraved on the keys
ENGRAVE = 0.5                # 2 layers
# -----------------------------------------------

SEG = 64


def slab(z0, z1, chamfer_bottom=False, chamfer_top=False, depth=D):
    """Rounded L x depth slab with optional 45 deg chamfers on the bottom/top outer edge."""
    c = CHAMFER
    a, b = z0 + (c if chamfer_bottom else 0), z1 - (c if chamfer_top else 0)
    m = rounded_rect(0, 0, L, depth, CORNER_R, a, b)
    if chamfer_bottom:
        m = m + Manifold.batch_hull([rounded_rect(c, c, L - c, depth - c, CORNER_R - c, z0, z0 + 0.01),
                                     rounded_rect(0, 0, L, depth, CORNER_R, a - 0.01, a)])
    if chamfer_top:
        m = m + Manifold.batch_hull([rounded_rect(0, 0, L, depth, CORNER_R, b, b + 0.01),
                                     rounded_rect(c, c, L - c, depth - c, CORNER_R - c, z1 - 0.01, z1)])
    return m


def along_x(cs, x0, x1, cy, cz):
    """Extrude a (y, z) cross-section along x from x0 to x1, centred on (cy, cz)."""
    m = Manifold.extrude(cs, x1 - x0)
    return m.transform(np.array([[0, 0, 1, x0], [1, 0, 0, cy], [0, 1, 0, cz]], dtype=float))


def cyl_x(x0, x1, cy, cz, r):
    return along_x(CrossSection.circle(r, SEG), x0, x1, cy, cz)


def teardrop_x(x0, x1, cy, cz, d, cap):
    """Horizontal bore that prints without support: circle + 45 deg roof, flattened `cap` above."""
    r = d / 2
    s = r * math.sqrt(0.5)
    cs = CrossSection.circle(r, SEG) + CrossSection([[(-s, s), (s, s), (0, r * math.sqrt(2))]])
    cs = cs ^ CrossSection.square([4 * r, r + cap]).translate([-2 * r, -r])
    return along_x(cs, x0, x1, cy, cz)


def fin(x0, x1, ay, az, y_wall_in, y_wall_upper, z_full, out):
    """Hinge barrel on a 45 deg gusset, so it prints without support and stays slim.

    Profile (y, z): from the part's back wall (y_wall_in, fused into it) out to the barrel, under it
    a 45 deg slope from the barrel's outer tangent down to the bed, or down to the wall when the part
    is tall enough that the slope meets the wall first. Above z_full it starts at y_wall_upper, clear
    of the deck/faceplate. out = +1 grows toward +y (base), -1 toward -y (lid).
    """
    s = math.sqrt(0.5)
    r_in = KN_R - 0.05   # edges cross the barrel cleanly (no tangents, clear of the bores) -> no slivers
    yt, zt = ay + out * r_in * s, az - r_in * s
    z_wall = zt - abs(yt - y_wall_in)          # where the 45 deg slope reaches the wall
    if z_wall > 0:
        bottom = [(y_wall_in, z_wall)]
    else:
        bottom = [(y_wall_in, 0), (yt - out * zt, 0)]
    pts = bottom + [(yt, zt), (ay, az - 2.6), (y_wall_upper, az - 1.0), (y_wall_upper, z_full), (y_wall_in, z_full)]
    area = sum(a[0] * b[1] - b[0] * a[1] for a, b in zip(pts, pts[1:] + pts[:1]))
    if area < 0:
        pts.reverse()
    return along_x(CrossSection([pts]), x0, x1, 0, 0) + cyl_x(x0, x1, ay, az, KN_R)


def icon(kind, cx, cy, h=4.2):
    """Simple transport glyphs as 2-D shapes (strokes >= 0.8 mm so they print)."""
    t = h / 2

    def tri(x0, direction):  # triangle with its flat side at x0, tip direction +-1
        return CrossSection([[(x0, -t), (x0 + direction * h * 0.8, 0), (x0, t)][::direction]])

    def bar(x0, w=0.9):
        return CrossSection.square([w, h]).translate([x0, -t])

    if kind == "prev":
        cs = bar(-3.4) + tri(-0.1, -1) + tri(3.3, -1)
    elif kind == "next":
        cs = tri(-3.3, 1) + tri(0.1, 1) + bar(2.5)
    else:  # play/pause
        cs = tri(-3.6, 1) + bar(0.8) + bar(2.5)
    return cs.translate([cx, cy])


def pockets_layout():
    n = 3
    px0, py0 = WALL, WALL + BTN_FROM_SOUTH
    pw = n * S.BTN + (n + 1) * S.BTN_WALL_T
    ph = S.BTN + 2 * S.BTN_WALL_T
    pockets = []
    for i in range(n):
        ix0 = px0 + S.BTN_WALL_T + i * (S.BTN + S.BTN_WALL_T)
        iy0 = py0 + S.BTN_WALL_T
        pockets.append((ix0, iy0, ix0 + S.BTN, iy0 + S.BTN))
    hinge_y = pockets[0][3] + S.HINGE_EXT
    slits = [WALL + S.BTN_WALL_T / 2 + i * (S.BTN + S.BTN_WALL_T) for i in (1, 2, 3)]
    keys_x1 = slits[-1] + S.TAB_SLOT / 2
    return px0, py0, pw, ph, pockets, hinge_y, slits, keys_x1


def lip(tray_h, depth=D):
    lo, li = WALL + S.LIP_CLEAR, WALL + S.LIP_CLEAR + S.LIP_T
    ri = max(CORNER_R - WALL - S.LIP_CLEAR, 0.1)
    return (rounded_rect(lo, lo, L - lo, depth - lo, ri, tray_h - S.LIP_D, tray_h + 0.01)
            - rounded_rect(li, li, L - li, depth - li, max(ri - S.LIP_T, 0.1), tray_h - S.LIP_D - 1, tray_h + 1))


def cavity(z0, z1, depth=D):
    return rounded_rect(WALL, WALL, L - WALL, depth - WALL, max(CORNER_R - WALL, 0.1), z0, z1)


# ---------------------------------------------------------------- base
def build_base():
    info = {}
    px0, py0, pw, ph, pockets, hinge_y, slits, keys_x1 = pockets_layout()
    tray = slab(0, TRAY_B, chamfer_bottom=True) - cavity(FLOOR, TRAY_B + 1)

    # switch pockets with the north "gate" for the wires (same as the shell)
    wall_top = FLOOR + S.BTN_WALL_H
    tray = tray + box(px0 - 0.01, py0, FLOOR - 0.05, px0 + pw, py0 + ph, wall_top)
    for ix0, iy0, ix1, iy1 in pockets:
        tray = tray - box(ix0, iy0, FLOOR, ix1, iy1, wall_top + 1)
        tray = tray - box(ix0 + S.GATE_STUB, iy1 - 0.1, FLOOR, ix1 - S.GATE_STUB, py0 + ph + 0.1, wall_top + 1)

    # TP4056 bay, front right, USB-C through the right wall
    tx1 = L - WALL
    tx0 = tx1 - TP_L - TP_CLEAR
    ty0 = WALL + 0.5
    ty1 = ty0 + TP_W + TP_CLEAR
    tray = tray + box(tx0 - RIB_T, ty0 + 2, FLOOR - 0.05, tx0, ty1 - 2, FLOOR + RIB_H)   # end stop
    tray = tray + box(tx0 + 2, ty1, FLOOR - 0.05, tx1 - 2, ty1 + RIB_T, FLOOR + RIB_H)   # back rib
    ucy = (ty0 + ty1) / 2
    tray = tray - box(L - WALL - 1, ucy - USB_W / 2, FLOOR + USB_Z0, L + 1, ucy + USB_W / 2, FLOOR + USB_Z1)

    # battery bay (front rib only; foam tape holds it) and MT3608 bay
    tray = tray + box(BAT_X0 + 6, BAT_Y0 - RIB_T, FLOOR - 0.05, BAT_X0 + 30, BAT_Y0, FLOOR + RIB_H)
    mx1 = L - WALL - 0.4
    mx0 = mx1 - MT_W
    my0 = BAT_Y0
    my1 = my0 + MT_L

    # keys: lower the rim under the keys' free edges so they can move (shell logic)
    tray = tray - box(-1, -1, TRAY_B - S.KEY_RELIEF, keys_x1, WALL + 0.01, TRAY_B + 1)
    tray = tray - box(-1, -1, TRAY_B - S.KEY_RELIEF, WALL + 0.01, hinge_y, TRAY_B + 1)

    # hinge fins
    for hx in HINGE_X0:
        for a, b in ((hx, hx + OUTER_KN), (hx + HINGE_LEN - OUTER_KN, hx + HINGE_LEN)):
            tray = tray + fin(a, b, AY, HB, D - 0.5, D + 0.1, TRAY_B, +1)
    wb0, wb1 = WIRE_X0, WIRE_X0 + WIRE_LEN / 2 - KN_GAP / 2
    tray = tray + fin(wb0, wb1, AY, HB, D - 0.5, D + 0.1, TRAY_B, +1)
    # pin bores + counterbores for the melted heads
    for hx in HINGE_X0:
        tray = tray - cyl_x(hx - 1, hx + HINGE_LEN + 1, AY, HB, PIN_D / 2)
        tray = tray - cyl_x(hx - 1, hx + PIN_HEAD_DEPTH, AY, HB, PIN_HEAD_D / 2)
        tray = tray - cyl_x(hx + HINGE_LEN - PIN_HEAD_DEPTH, hx + HINGE_LEN + 1, AY, HB, PIN_HEAD_D / 2)
    # wire bore (open toward the lid half) and channel into the base
    tray = tray - teardrop_x(wb0 + WIRE_END, wb1 + 1, AY, HB, WIRE_BORE, KN_R - 1.3)
    cx = (wb0 + wb1) / 2
    tray = tray - box(cx - CHAN_W / 2, D - WALL - 1, HB - CHAN_DZ0, cx + CHAN_W / 2, AY - 1, HB - CHAN_DZ1)

    # ---- deck (assembled position) ----
    deck = slab(TRAY_B, HB, chamfer_top=True)
    key_ceiling = HB - S.KEY_T
    deck = deck - box(-1, -1, TRAY_B - 1, keys_x1, hinge_y + 1, key_ceiling)
    for sx in slits:
        deck = deck - box(sx - S.TAB_SLOT / 2, -1, TRAY_B - 1, sx + S.TAB_SLOT / 2, hinge_y, HB + 1)
    edges = [0.0] + [e for sx in slits for e in (sx - S.TAB_SLOT / 2, sx + S.TAB_SLOT / 2)]
    skirt_cut = rounded_rect(0, 0, L, D, CORNER_R, TRAY_B - 1, HB + 1)
    for xa, xb in zip(edges[0::2], edges[1::2]):   # one skirt per key along its free front edge
        deck = deck + (box(xa, 0, TRAY_B, xb, WALL, key_ceiling + 0.01) ^ skirt_cut)
    nub_len = TRAY_B - (FLOOR + S.BTN_H) - S.NUB_GAP
    for ix0, iy0, ix1, iy1 in pockets:
        deck = deck + cyl((ix0 + ix1) / 2, (iy0 + iy1) / 2, S.NUB_D, TRAY_B - nub_len, key_ceiling + 0.01)
    if ICONS:
        for (ix0, iy0, ix1, iy1), kind in zip(pockets, ("prev", "play", "next")):
            cs = icon(kind, (ix0 + ix1) / 2, (iy0 + iy1) / 2)
            deck = deck - Manifold.extrude(cs, ENGRAVE + 1).translate([0, 0, HB - ENGRAVE])
    lp = lip(TRAY_B)
    lp = lp - box(-1, -1, TRAY_B - S.LIP_D - 1, keys_x1 + 0.5, hinge_y + 1, TRAY_B + 1)   # keys
    lp = lp - box(mx0 - 1, my0 - 1, TRAY_B - S.LIP_D - 1, L + 1, D + 1, TRAY_B + 1)       # MT3608 corner
    lp = lp - box(wb0 - 0.5, D - 4, TRAY_B - S.LIP_D - 1, wb1 + 0.5, D + 1, TRAY_B + 1)  # wire entry
    deck = deck + lp

    info.update(base_nub_len=nub_len, tp_bay_x0=tx0, tp_bay_y1=ty1, usb_center_y=ucy,
                bat_x1=BAT_X0 + BAT_L, bat_y1=BAT_Y0 + BAT_W, mt_x0=mx0, mt_y1=my1,
                gap_bat_mt=mx0 - (BAT_X0 + BAT_L), back_lane=(D - WALL) - (BAT_Y0 + BAT_W),
                wire_lane=BAT_Y0 - RIB_T - (py0 + ph), keys_x1=keys_x1, hinge_y=hinge_y)
    return tray, deck, info


# ---------------------------------------------------------------- lid
def build_lid():
    info = {}
    # display: picture centred left-right, board at the top edge (far from the hinge)
    shell_dx0 = (S.L - S.DISP_PCB_W) / 2
    pic_off = S.WIN_X0 - shell_dx0                       # picture left edge from the board's left edge
    dx0 = L / 2 - (pic_off + S.ACTIVE_W / 2)
    dx1 = dx0 + S.DISP_PCB_W
    dy1 = DL - WALL - S.TOP_GAP
    dy0 = dy1 - S.DISP_PCB_H
    pcb_bottom = TRAY_L + S.GLASS_PROUD - S.DISP_T
    holes = [(dx0 + S.HOLE_INSET_X, dy0 + S.HOLE_INSET_Y), (dx1 - S.HOLE_INSET_X, dy0 + S.HOLE_INSET_Y),
             (dx0 + S.HOLE_INSET_X, dy1 - S.HOLE_INSET_Y), (dx1 - S.HOLE_INSET_X, dy1 - S.HOLE_INSET_Y)]

    tray = slab(0, TRAY_L, chamfer_bottom=True, depth=DL) - cavity(FLOOR, TRAY_L + 1, DL)
    cav = cavity(FLOOR - 0.05, TRAY_L + 1, DL)   # posts overlap the floor, clipped to the inside
    for hx, hy in holes:
        tray = tray + (cyl(hx, hy, S.POST_D, FLOOR - 0.05, pcb_bottom) ^ cav)
    for hx, hy in holes:
        tray = tray - cyl(hx, hy, S.PILOT_D, FLOOR + 0.6, pcb_bottom + 1)

    if LOGO:  # record: ring + centre dot, engraved into the back
        lx, ly = L / 2, DL / 2
        logo = (Manifold.cylinder(ENGRAVE + 0.01, 8.0, 8.0, SEG) - Manifold.cylinder(1, 7.0, 7.0, SEG).translate([0, 0, -0.5])
                + Manifold.cylinder(ENGRAVE + 0.01, 1.8, 1.8, SEG))
        tray = tray - logo.translate([lx, ly, -0.01])

    # hinge barrels in the lid frame: axis at y = -(KN_R + KN_CLEAR), z = HL (front face plane)
    ly_ax = -(KN_R + KN_CLEAR)
    for hx in HINGE_X0:
        a, b = hx + OUTER_KN + KN_GAP, hx + HINGE_LEN - OUTER_KN - KN_GAP
        tray = tray + lid_fin(a, b, ly_ax)
        tray = tray - cyl_x(a - 1, b + 1, ly_ax, HL, PIN_D / 2)
    wl0, wl1 = WIRE_X0 + WIRE_LEN / 2 + KN_GAP / 2, WIRE_X0 + WIRE_LEN
    tray = tray + lid_fin(wl0, wl1, ly_ax)
    tray = tray - teardrop_x(wl0 - 1, wl1 - WIRE_END, ly_ax, HL, WIRE_BORE, KN_R - 1.3)
    cxw = (wl0 + wl1) / 2
    tray = tray - box(cxw - CHAN_W / 2, ly_ax + 1, HL - CHAN_DZ0, cxw + CHAN_W / 2, 0.5, HL - CHAN_DZ1)
    # the board sits right above the hinge wall: wires drop through the wall and enter under the board
    tray = tray - box(cxw - CHAN_W / 2, -0.3, LID_WIRE_Z0, cxw + CHAN_W / 2, WALL + 1, HL - CHAN_DZ1)

    # ---- faceplate (assembled position, lid frame) ----
    face = slab(TRAY_L, HL, chamfer_top=True, depth=DL)
    wx0 = dx0 + pic_off
    wx1 = wx0 + S.ACTIVE_W
    wcy = (dy0 + dy1) / 2 + S.ACTIVE_OFF_Y
    wy0, wy1 = wcy - S.ACTIVE_H / 2, wcy + S.ACTIVE_H / 2
    face = face - box(wx0, wy0, TRAY_L - 1, wx1, wy1, HL + 1)
    pocket_top = TRAY_L + S.GLASS_PROUD + 0.2
    face = face - box(wx0 - S.POCKET_MARGIN_X, wy0 - S.POCKET_MARGIN_Y, TRAY_L - 1,
                      wx1 + S.POCKET_MARGIN_X, wy1 + S.POCKET_MARGIN_Y, pocket_top)
    lp = lip(TRAY_L, DL)
    lp = lp - box(wl0 - 0.5, -1, TRAY_L - S.LIP_D - 1, wl1 + 0.5, 4, TRAY_L + 1)   # wire entry
    face = face + lp

    info.update(board_x0=dx0, board_x1=dx1, board_y0=dy0, under_display=pcb_bottom - FLOOR,
                pic_from_board_left=pic_off, window_x0=wx0, window_x1=wx1, window_y0=wy0, window_y1=wy1,
                window_margin_left=wx0, window_margin_right=L - wx1, window_margin_top=DL - wy1, window_margin_bottom=wy0,
                chin=dy0 - WALL, closed_thickness=HB + HL)
    return tray, face, info


def lid_fin(x0, x1, ly_ax):
    return fin(x0, x1, ly_ax, HL, 0.5, -0.1, TRAY_L, -1)


# ---------------------------------------------------------------- assembly helpers
def lid_to_world(m, open_deg):
    """Lid frame -> base frame: closed = flipped onto the base, then opened about the hinge axis."""
    m = m.rotate([180, 0, 0]).translate([0, D, HB + HL])
    if open_deg:
        m = m.translate([0, -AY, -HB]).rotate([-open_deg, 0, 0]).translate([0, AY, HB])
    return m


def to_bed(m):
    lo = m.bounding_box()
    return m.translate([-lo[0], -lo[1], -lo[2]])


def build_all():
    btray, deck, binfo = build_base()
    ltray, face, linfo = build_lid()
    return btray, deck, ltray, face, {**binfo, **linfo}


def main():
    import trimesh  # noqa: F401
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    out = args[0] if args else HERE
    os.makedirs(out, exist_ok=True)
    btray, deck, ltray, face, info = build_all()

    gap = 6.0
    # Bottom.stl: base tray floor down + deck face down, side by side
    b1 = to_bed(btray)
    b2 = to_bed(deck.rotate([180, 0, 0]))
    bottom = b1 + b2.translate([b1.bounding_box()[3] + gap, 0, 0])
    # Top.stl: lid tray back down + faceplate face down
    t1 = to_bed(ltray)
    t2 = to_bed(face.rotate([180, 0, 0]))
    top = t1 + t2.translate([t1.bounding_box()[3] + gap, 0, 0])

    meshes = {"Top": to_trimesh(top), "Bottom": to_trimesh(bottom)}
    meshes["Top"].export(os.path.join(out, "MusicLink_Laptop_Top.stl"))
    meshes["Bottom"].export(os.path.join(out, "MusicLink_Laptop_Bottom.stl"))

    # sanity: lid swings from closed to flat without touching the base
    base, lid = btray + deck, ltray + face
    worst = max((lid_to_world(lid, a) ^ base).volume() for a in range(0, 181, 15))
    print("hinge sweep 0-180 deg: max overlap %.3f mm3" % worst)

    fil_area = math.pi * (1.75 / 2) ** 2
    for name, part in (("Lid tray", ltray), ("Faceplate", face), ("Base tray", btray), ("Deck", deck)):
        m = to_trimesh(part)
        print("%-10s watertight=%s size=%s vol=%.0f mm3  %.2f m  %.1f g"
              % (name, m.is_watertight, np.round(m.extents, 2), m.volume, m.volume / fil_area / 1000,
                 m.volume * 1.24e-3))
    for name, m in meshes.items():
        print("%-7s file: size=%s mm, watertight=%s" % (name, np.round(m.extents, 1), m.is_watertight))
    for k, v in info.items():
        print("  %-22s %.2f" % (k, v))


if __name__ == "__main__":
    main()
