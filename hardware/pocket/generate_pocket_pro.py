#!/usr/bin/env python3
"""MusicLink Pocket Pro: one design language, two builds -> two print-ready STLs.

  Pro        click-in faceplate, no visible fasteners          76 x 42 x 18.3 mm
  Pro Screw  the same, plus a chin with 2 M3 screws driven     76 x 48.4 x 18.3 mm
             from the back into brass inserts (front stays clean)

Design:
  * body: R5 corners, flat sides, a 1 mm round on the front edge and a soft 3 mm round on the
    back edge (kept to 45 degrees near the bed, so it prints without supports);
  * faceplate: the laptop type, a full plate over the top (the screen's glass sits in a pocket
    underneath, the screen board stays below) with a 1.2 mm lip that plugs down inside the body.
    45-degree ridges on all four sides of the lip click into a groove in the walls. A small
    V-seam at the parting line hides print tolerances. The window has a 0.5 mm bevel. A pin
    hole in the back pushes the faceplate out (like a SIM tray);
  * lanyard: two 3.5 mm holes side by side on the right side near the top corner (a lanyard
    string threads in one and out the other), joined by a hidden semicircular tunnel in a solid
    block (the stack leaves a free strip there);
  * BOOT: a pill-shaped flexing tab (rounded end) with a finger dimple and a small power mark,
    1 mm further from the charging port and 1.5 mm further west than v1/v2 measured (room for
    the battery);
  * back: an Apple-Music-style note mark, centred and read from behind; the Screw build adds
    two flush screw heads in the chin;
  * USB-C: a stadium-shaped opening in the north side.

The stack (66.5 x 37 x 15.9, screen board centred in its width) sits with the picture centred
left-right in the window, as in v2/v3.

  pip install manifold3d trimesh numpy
  python3 hardware/pocket/generate_pocket_pro.py [outdir] [--parts]

All sizes in mm. x = left->right seen from the front, y = south->north (charging port north),
z = up (back = 0).
"""
import json
import math
import os
import sys

import numpy as np
from manifold3d import CrossSection, JoinType, Manifold, Mesh, OpType

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
sys.path.insert(0, os.path.join(HERE, "..", "shell"))
sys.dont_write_bytecode = True   # don't touch hardware/shell/__pycache__
import generate_shell as S    # noqa: E402  (measured screen window / glass numbers)
import generate_pocket as P    # noqa: E402  (stack size, USB-C and BOOT positions, power icon)
from generate_shell import box, cyl, rounded_rect, to_trimesh  # noqa: E402

# ---------------- SETTINGS (mm) ----------------
W, D_MAIN = 76.0, 42.0
# Every visible curve is a continuous-curvature (G3) blend: its bend grows smoothly from zero
# where it leaves a flat, peaks in the middle and eases back to zero (curvature and its rate of
# change both continuous), like Apple's continuous corners. A blend with tangent length E looks
# about as big as a circular round of radius E / 1.53.
CORNER_E = 7.6          # plan corners (looks like R5)
CORNER_N = 40           # points per corner
WALL = 1.5              # 3 lines
FLOOR = 1.0             # 4 layers
FACE_T = 2.0
CLR_Z = 0.4             # under the battery (foam tape)
TOP_E = 1.35            # front edge of the frame: quarter-turn blend into the top face
BACK_E, BACK_V = 2.0, 1.8   # back edge: blend from the side into a 45-degree chamfer whose
                            # corner with the side is BACK_V above the bed (prints unsupported)
LIP_T, LIP_D, LIP_CLEAR = 1.2, 2.0, 0.15   # faceplate lip that plugs inside the walls
RIDGE, GROOVE = 0.35, 0.35  # 45-degree ridges on the lip / groove in the walls (0.2 mm click)
SEAM = 0.3              # small 45-degree chamfer on both sides of the parting line (a V-seam)
WIN_E, WIN_BEVEL = 1.8, 0.5
BTN_SHIFT = -1.0        # BOOT tab 1 mm further from the charging port than measured for v1/v2
BTN_SHIFT_X = -1.5      # ... and 1.5 mm west (left, charging port at the top): room for the battery
SLIT = 0.45             # pill tab outline
DISH_D, DISH_DEPTH = 6.0, 0.3
LANYARD_D, LANYARD_PITCH, LANYARD_Z = 3.5, 6.0, 8.0   # the tunnel is a semicircle of radius PITCH/2
LANYARD_WALL = 1.05     # tunnel to the stack-side face of its block
LANYARD_FROM_TOP = 8.5  # upper hole's centre from the north end
PIN_D = 1.6             # faceplate release pin hole
LOGO_SIZE, LOGO_DEPTH = 16.0, 0.4
# Screw build
BOSS_D, BOSS_CLR = 6.7, 0.2
INSERT_D, INSERT_DEPTH = 4.3, 5.0
PAD_D, PAD_TOP = 7.0, 3.0
SCREW_HOLE, HEAD_D, HEAD_DEPTH = 3.4, 6.2, 2.0
# -----------------------------------------------

SEG = 72
STACK_W, STACK_L, STACK_T = P.STACK_W, P.STACK_L, P.STACK_T
SZ0 = FLOOR + CLR_Z
GLASS_TOP = SZ0 + STACK_T                  # 17.3
ZF = GLASS_TOP - S.GLASS_PROUD             # faceplate bottom = ledge top (16.3)
TOP = ZF + FACE_T                          # 18.3
BOARD_TOP = GLASS_TOP - S.DISP_T + 1.0
PIC_OFF = S.WIN_X0 - (S.L - S.DISP_PCB_W) / 2
DX0 = W / 2 - (PIC_OFF + S.ACTIVE_W / 2)   # screen board's left edge (picture centred)
SX0 = DX0 - (STACK_W - P.SCREEN_W) / 2
SX1 = SX0 + STACK_W


def g3_blend(turn, n):
    """Unit-arc-length curve that turns `turn` radians with curvature k(s) ~ sin^2(pi s): zero
    curvature and zero curvature change at both ends (G3 to the flats). Starts at the origin
    heading +x, turns left. Returns (points, tangent length)."""
    m = 4000
    t = np.linspace(0.0, 1.0, m)
    th = turn * (t - np.sin(2 * np.pi * t) / (2 * np.pi))
    dt = 1.0 / (m - 1)
    x = np.concatenate([[0.0], np.cumsum((np.cos(th[1:]) + np.cos(th[:-1])) * 0.5 * dt)])
    y = np.concatenate([[0.0], np.cumsum((np.sin(th[1:]) + np.sin(th[:-1])) * 0.5 * dt)])
    idx = np.linspace(0, m - 1, n).round().astype(int)
    tangent = x[-1] - y[-1] * math.cos(turn) / math.sin(turn)   # start point to the virtual corner
    return np.stack([x[idx], y[idx]], axis=1), tangent


_QUARTER = {}


def cc_rect_pts(x0, y0, x1, y1, e, n=CORNER_N):
    """Rectangle with continuous-curvature (G3) corners of tangent length e, as polygon points
    (counter-clockwise)."""
    if n not in _QUARTER:
        _QUARTER[n] = g3_blend(math.pi / 2, n)
    unit, tl = _QUARTER[n]
    c = unit * (e / tl)
    pts = []
    for vx, vy, ux, uy in ((x1, y0, 1, 0), (x1, y1, 0, 1), (x0, y1, -1, 0), (x0, y0, 0, -1)):
        vxp, vyp = -uy, ux                       # outgoing direction (u turned 90 deg left)
        sx, sy = vx - e * ux, vy - e * uy        # where the corner starts on the incoming edge
        for a, b in c:
            pts.append((sx + a * ux + b * vxp, sy + a * uy + b * vyp))
    return pts


def cc_rect(x0, y0, x1, y1, e, n=CORNER_N):
    return CrossSection([cc_rect_pts(x0, y0, x1, y1, e, n)])


def rr(inset, depth, z0, z1, n=CORNER_N, de=0.0):
    """The plan outline (W x depth, continuous corners) inset by `inset`, extruded z0..z1.
    Cutters that meet the walls use a different point count and a nudged corner size, so their
    edges never land exactly on the walls' edges (that would leave zero-length mesh edges)."""
    cs = cc_rect(0, 0, W, depth, CORNER_E + de, n)
    if inset > 0:
        cs = cs.offset(-inset, JoinType.Round, 2.0, SEG)
    return Manifold.extrude(cs, z1 - z0).translate([0, 0, z0])


def profile():
    """(z, inset) samples of the side profile, bed to top: a short 45-degree chamfer at the bed,
    a G3 blend up into the vertical side, the side, and a G3 quarter-turn into the top face.
    (The parting line's V-seam is added by tray_outer / face_outer.)"""
    pts45, t45 = g3_blend(math.pi / 4, 14)
    pts90, t90 = g3_blend(math.pi / 2, 18)
    zs, ds = [0.0], [BACK_V]                     # 45-degree chamfer meets the bed
    k = BACK_E / t45
    zb = BACK_V + BACK_E                         # blend starts here on the side (going down)
    for a, b in pts45[::-1]:                     # local: a = down along the side, b = inward
        zs.append(zb - a * k)
        ds.append(b * k)
    k = TOP_E / t90
    zt = TOP - TOP_E
    for a, b in pts90:                           # local: a = up along the side, b = inward
        zs.append(zt + a * k)
        ds.append(b * k)
    return zs, ds


def _hull(depth, samples):
    # the profile and the plan outline are both convex, so one hull of the slices is exact
    return Manifold.batch_hull([rr(d, depth, z, z + 0.001) for z, d in samples])


def tray_outer(depth):
    """Body below the parting line (ZF): back blend, side, and the lower half of the V-seam."""
    zs, ds = profile()
    lower = [(z, d) for z, d in zip(zs, ds) if z < ZF - SEAM]
    return _hull(depth, lower + [(ZF - SEAM, 0.0), (ZF - 0.001, SEAM)])


def face_outer(depth):
    """Faceplate above the parting line: the upper half of the V-seam, side, and front blend."""
    zs, ds = profile()
    upper = [(z, d) for z, d in zip(zs, ds) if z > ZF + SEAM]
    return _hull(depth, [(ZF, SEAM), (ZF + SEAM, 0.0)] + upper)


def along_y(cs, y0, y1):
    m = Manifold.extrude(cs, y1 - y0)
    return m.transform(np.array([[1, 0, 0, 0], [0, 0, 1, y0], [0, 1, 0, 0]], dtype=float))


def along_x(cs, x0, x1):
    m = Manifold.extrude(cs, x1 - x0)
    return m.transform(np.array([[0, 0, 1, x0], [1, 0, 0, 0], [0, 1, 0, 0]], dtype=float))


def lanyard_section(d, round_):
    """(u, v) outline, 64 points, counter-clockwise: a circle 0.05 mm wider than d, or a circle of d
    with a 45-degree roof (a teardrop, so a horizontal tunnel prints without support). Both have
    the same points, so one blends into the other along a sweep."""
    r, pts = d / 2, []
    for j in range(64):
        a = 2 * math.pi * j / 64
        c, s = math.cos(a), math.sin(a)
        if round_:
            rho = r + 0.05
        elif math.pi / 4 - 1e-9 <= a <= 3 * math.pi / 4 + 1e-9:
            rho = r * math.sqrt(2) / (abs(c) + s)       # on the roof
        else:
            rho = r
        pts.append((rho * c, rho * s))
    return pts


def sweep_xy(rings, z):
    """Tube through `rings` = [(x, y, tx, ty, outline)]: each outline is the same number of (u, v)
    points, u to the left of the travel direction (tx, ty), v up from z. Both ends are capped
    (the outlines are convex). One closed mesh, so it has no internal or coincident faces."""
    k = len(rings[0][4])
    verts, tris = [], []
    for x, y, tx, ty, outline in rings:
        for u, v in outline:
            verts.append((x - u * ty, y + u * tx, z + v))
    for i in range(len(rings) - 1):
        a, b = i * k, (i + 1) * k
        for j in range(k):
            j2 = (j + 1) % k
            tris += [(a + j, a + j2, b + j2), (a + j, b + j2, b + j)]
    last = (len(rings) - 1) * k
    for j in range(1, k - 1):
        tris += [(0, j + 1, j), (last, last + j, last + j + 1)]
    m = Manifold(Mesh(np.array(verts, np.float32), np.array(tris, np.uint32)))
    assert m.volume() > 0, m.status()
    return m


def trapezoid(u_face, depth, zc, half_base, half_top, side):
    s = side
    pts = [(u_face - s * 0.01, zc - half_base), (u_face + s * depth, zc - half_top),
           (u_face + s * depth, zc + half_top), (u_face - s * 0.01, zc + half_base)]
    area = sum(a[0] * b[1] - b[0] * a[1] for a, b in zip(pts, pts[1:] + pts[:1]))
    return CrossSection([pts if area > 0 else pts[::-1]])


def note_logo(cx, cy, size, mirror):
    """Apple-Music-style mark: a rounded-square outline with a beamed pair of eighth notes."""
    st = 0.85
    outer = cc_rect(-size / 2, -size / 2, size / 2, size / 2, size * 0.34)   # app-icon squircle
    frame = outer - outer.offset(-st, JoinType.Round, 2.0, SEG)
    u = size / 17.0
    head = CrossSection.circle(1.0, SEG).scale([1.45 * u, 1.05 * u]).rotate(-22)
    stem_w, stem_h = 0.95 * u, 7.6 * u
    x1, x2 = -2.6 * u, 3.0 * u
    yb1, yb2 = -3.6 * u, -2.6 * u
    g = head.translate([x1 - 1.0 * u, yb1]) + head.translate([x2 - 1.0 * u, yb2])
    g = g + CrossSection.square([stem_w, stem_h]).translate([x1 - stem_w + 0.25 * u, yb1])
    g = g + CrossSection.square([stem_w, stem_h]).translate([x2 - stem_w + 0.25 * u, yb2])
    t1, t2 = yb1 + stem_h, yb2 + stem_h
    g = g + CrossSection([[(x1 - stem_w + 0.25 * u, t1 - 1.6 * u), (x2 + 0.25 * u, t2 - 1.6 * u),
                           (x2 + 0.25 * u, t2), (x1 - stem_w + 0.25 * u, t1)]])
    mark = frame + g
    if mirror:
        mark = mark.mirror([1, 0])
    return mark.translate([cx, cy])


def build(screw):
    info = {}
    sy0 = (D_MAIN - STACK_L) / 2                         # 2.5: 1 mm room north and south
    if screw:   # chin: room for the posts and their floor pads south of the stack
        sy0 = WALL + BOSS_CLR + BOSS_D / 2 + max(BOSS_D, PAD_D) / 2 + 0.3
    depth = sy0 + STACK_L + (D_MAIN - STACK_L) / 2
    chin = depth - D_MAIN
    wcy = sy0 + S.DISP_PCB_H / 2 + S.ACTIVE_OFF_Y
    wx0 = DX0 + PIC_OFF
    wx1 = wx0 + S.ACTIVE_W
    wy0, wy1 = wcy - S.ACTIVE_H / 2, wcy + S.ACTIVE_H / 2
    zc = ZF - LIP_D / 2                                  # snap ridge / groove height (mid-lip)

    # ---------------- tray ----------------
    outer = tray_outer(depth)
    # cavity with a 45-degree inner chamfer at the floor (keeps the wall thick at the back round)
    cav = Manifold.batch_hull([rr(WALL + 0.5, depth, FLOOR, FLOOR + 0.01), rr(WALL, depth, FLOOR + 0.5, TOP + 1)])
    tray = outer - cav
    inside = rr(WALL, depth, FLOOR - 0.05, ZF)
    # solids added inside reach 0.5 mm into the wall (never ending exactly on its surface), but
    # stay inside the outer skin
    into_wall = rr(WALL - 0.5, depth, FLOOR - 0.05, ZF) ^ outer

    # snap groove all round the walls' inner face, at mid-lip: 45-degree flanks
    groove = Manifold.batch_hull([rr(WALL - GROOVE, depth, zc - 0.35, zc + 0.35, 47, 0.07),
                                  rr(WALL + 0.35, depth, zc - 1.05, zc + 1.05, 47, 0.07)])

    # USB-C: stadium opening through the north side
    px = DX0 + (P.PORT_X0 + (P.SCREEN_W - P.PORT_FROM_RIGHT)) / 2
    pz = GLASS_TOP - P.PORT_BELOW_GLASS
    stad = CrossSection.square([P.TUN_W - P.TUN_H, 0.001]).translate([-(P.TUN_W - P.TUN_H) / 2, 0]).offset(
        P.TUN_H / 2, JoinType.Round, 2.0, SEG)
    usb = Manifold.extrude(stad, WALL + 2).transform(
        np.array([[1, 0, 0, px], [0, 0, 1, depth - WALL - 1], [0, 1, 0, pz]], dtype=float))

    # BOOT: pill-shaped tab (hinged at its south end, round north end), post up to the button
    bx = DX0 + P.BTN_FROM_LEFT + BTN_SHIFT_X
    by = sy0 + P.BTN_FROM_SOUTH + BTN_SHIFT
    btn_top = GLASS_TOP - P.BTN_BELOW_GLASS
    hw = P.TONGUE_W / 2
    ty1 = by + P.TONGUE_PAST + hw * 0.4                  # centre of the round end
    ty0 = ty1 - P.TONGUE_L + hw
    slit = (box(bx - hw - SLIT, ty0, -1, bx - hw, ty1, FLOOR + 1) + box(bx + hw, ty0, -1, bx + hw + SLIT, ty1, FLOOR + 1)
            + ((cyl(bx, ty1, 2 * (hw + SLIT), -1, FLOOR + 1) - cyl(bx, ty1, 2 * hw, -2, FLOOR + 2))
               ^ box(bx - hw - 1, ty1, -2, bx + hw + 1, ty1 + hw + 1, FLOOR + 2)))
    post_top = btn_top - P.POST_GAP
    btn_post = cyl(bx, by, P.POST_D, FLOOR - 0.05, post_top)
    rs = (DISH_D ** 2 / 4 + DISH_DEPTH ** 2) / (2 * DISH_DEPTH)
    dish = Manifold.sphere(rs, 128).translate([bx, by, -rs + DISH_DEPTH])
    mark = Manifold.extrude(P.power_icon(bx, by, r=1.5, stroke=0.6), DISH_DEPTH + 0.26).translate([0, 0, -0.01])

    # lanyard: two holes side by side on the right side, near the top (north-east) corner, joined
    # by a hidden semicircular tunnel inside a solid block in the stack's free strip
    ly2 = depth - LANYARD_FROM_TOP
    ly1 = ly2 - LANYARD_PITCH
    block_x0 = SX1 + 0.3
    block = box(block_x0, ly1 - 3.2, FLOOR - 0.05, W, ly2 + 3.0, LANYARD_Z + 4.0) ^ into_wall
    # the tunnel: in at one hole, round a semicircle (radius = half the pitch, so the string
    # turns smoothly with no corners), out at the other. Teardrop section inside (prints without
    # support); just inside the openings it blends into a circle 0.05 mm wider, so the side shows
    # two clean round holes
    lr = LANYARD_PITCH / 2
    lxc = block_x0 + LANYARD_WALL + lr + LANYARD_D / 2   # where the straight ends meet the semicircle
    assert lxc + 0.3 < W - 0.2, "no room for the round openings"
    lym = (ly1 + ly2) / 2
    td, rd = lanyard_section(LANYARD_D, False), lanyard_section(LANYARD_D, True)
    rings = [(W + 1, ly1, -1, 0, rd), (lxc + 0.3, ly1, -1, 0, rd), (lxc + 0.1, ly1, -1, 0, td)]
    for k in range(49):
        a = -math.pi / 2 - math.pi * k / 48
        rings.append((lxc + lr * math.cos(a), lym + lr * math.sin(a), math.sin(a), -math.cos(a), td))
    rings += [(lxc + 0.1, ly2, 1, 0, td), (lxc + 0.3, ly2, 1, 0, rd), (W + 1, ly2, 1, 0, rd)]
    chan = sweep_xy(rings, LANYARD_Z)

    # release pin hole: under the faceplate's right edge, in the free strip
    pin_x = (SX1 + W - WALL - LIP_CLEAR - LIP_T) / 2
    pin_y = sy0 + 10.0

    tray = tray - groove + btn_post + block
    tray = tray - usb - slit - dish - mark - chan - cyl(pin_x, pin_y, PIN_D, -1, FLOOR + 1)

    bosses = []
    if screw:
        bxs = CORNER_E + 1.0                             # just past where the corner curve starts
        bys = WALL + BOSS_CLR + BOSS_D / 2
        bosses = [(bxs, bys), (W - bxs, bys)]
        for x, y in bosses:
            tray = tray + (cyl(x, y, PAD_D, FLOOR - 0.05, PAD_TOP) ^ into_wall)
            tray = tray - cyl(x, y, SCREW_HOLE, -1, PAD_TOP + 1) - cyl(x, y, HEAD_D, -1, HEAD_DEPTH)
    logo_x, logo_y = W / 2, sy0 + STACK_L / 2
    tray = tray - Manifold.extrude(note_logo(logo_x, logo_y, LOGO_SIZE, True), LOGO_DEPTH + 0.01).translate([0, 0, -0.01])

    # ---------------- faceplate (assembled position) ----------------
    face = face_outer(depth)
    wcs = cc_rect(wx0, wy0, wx1, wy1, WIN_E, 24)        # window with continuous corners
    win = Manifold.extrude(wcs, TOP + 1 - (ZF - 1)).translate([0, 0, ZF - 1])
    bevel = Manifold.batch_hull([Manifold.extrude(wcs, 0.01).translate([0, 0, TOP - WIN_BEVEL]),
                                 Manifold.extrude(wcs.offset(WIN_BEVEL, JoinType.Round, 2.0, SEG), 0.01).translate([0, 0, TOP])])
    pocket = rounded_rect(wx0 - S.POCKET_MARGIN_X, wy0 - S.POCKET_MARGIN_Y, wx1 + S.POCKET_MARGIN_X, wy1 + S.POCKET_MARGIN_Y,
                          1.0, ZF - 1, GLASS_TOP + 0.2)
    face = face - win - bevel - pocket
    # the lip that plugs down inside the walls, with 45-degree click ridges on all four sides
    # (short sides 16 mm, long sides 30 mm, centred)
    li = WALL + LIP_CLEAR
    lip = rr(li, depth, ZF - LIP_D, ZF + 0.01) - rr(li + LIP_T, depth, ZF - LIP_D - 1, ZF + 1)
    ridges = []
    for side, u in ((-1, li), (+1, W - li)):
        ridges.append(along_y(trapezoid(u, RIDGE, zc, 0.5, 0.15, side), depth / 2 - 8, depth / 2 + 8))
    for side, v in ((-1, li), (+1, depth - li)):
        ridges.append(along_x(trapezoid(v, RIDGE, zc, 0.5, 0.15, side), W / 2 - 15, W / 2 + 15))
    face = face + lip + Manifold.batch_boolean(ridges, OpType.Add)
    for x, y in bosses:
        post = cyl(x, y, BOSS_D, PAD_TOP + 0.1, ZF + 0.01)
        face = (face + post) - cyl(x, y, INSERT_D, PAD_TOP, PAD_TOP + 0.1 + INSERT_DEPTH)

    # collapse the sub-micron edges left where cutters cross the curved walls (surfaces move
    # less than 5 microns), so the STL survives any slicer's vertex merging
    tray, face = tray.simplify(0.005), face.simplify(0.005)

    info.update(width=W, length=depth, thickness=TOP, chin=chin, stack_y0=sy0, stack_x0=SX0,
                button_x=bx, button_y=by, button_top=btn_top, post_top=post_top,
                port_center_x=px, port_center_z=pz, lanyard_y1=ly1, lanyard_y2=ly2, lanyard_z=LANYARD_Z, lanyard_xc=lxc, lanyard_r=lr,
                pin_x=pin_x, pin_y=pin_y, logo_x=logo_x, logo_y=logo_y,
                window_x0=wx0, window_x1=wx1, window_y0=wy0, window_y1=wy1)
    return tray, face, btn_post, bosses, info


def checks(tray, face, btn_post, info):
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
    for name, screw in (("MusicLink_Pocket_Pro", False), ("MusicLink_Pocket_Pro_Screw", True)):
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
            print("    %-16s %.2f" % (k, v))
        if "--parts" in sys.argv:
            to_trimesh(tray).export(os.path.join(out, name + "_tray.stl"))
            to_trimesh(face).export(os.path.join(out, name + "_face.stl"))
            with open(os.path.join(out, name + ".json"), "w") as fh:
                json.dump({**info, "bosses": bosses, "STACK_W": STACK_W, "STACK_L": STACK_L, "SZ0": SZ0,
                           "BOARD_TOP": BOARD_TOP, "DX0": DX0, "GLASS_TOP": GLASS_TOP, "ZF": ZF}, fh)


if __name__ == "__main__":
    main()
