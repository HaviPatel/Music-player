#!/usr/bin/env python3
"""MusicLink shell: tray + one-piece faceplate with flexure button tabs -> print-ready STLs.

Same design as hardware/shell/MusicLinkShell.py (the Fusion 360 script), sized for fast printing
on an Ender-3 V3 KE (0.4 nozzle, 0.5 mm lines, 0.25 mm layers): walls are whole line widths,
floors/plates whole layers, no overhangs that need supports.

  pip install manifold3d trimesh numpy matplotlib
  python3 hardware/shell/generate_shell.py [outdir]

Writes MusicLink_Tray.stl (floor down), MusicLink_Faceplate.stl (front face down, nubs up),
MusicLink_Assembly.stl (check only) and a preview PNG. All sizes in mm.
"""
import math
import os
import sys

import numpy as np
from manifold3d import CrossSection, JoinType, Manifold
import trimesh

# ---------------- SETTINGS (mm) ----------------
W = 94.0            # north-south
H = 14.0            # total thickness (tray 12 + faceplate 2): 8 mm under the display board
FACE_T = 2.0        # faceplate: covers the glass border (8 layers @ 0.25)
KEY_T = 1.0         # keys and their hinge stay this thin so they flex
WALL = 1.0          # tray side walls (2 lines @ 0.5)
FLOOR = 1.0         # tray base (4 layers)
CORNER_R = 3.0      # rounded outside corners

DISP_PCB_W = 62.0   # display board long side (W-E), measured
DISP_PCB_H = 37.0   # display board short side (N-S)
PCB_CLEAR = 0.2     # gap each side between board and wall (0 = inside exactly DISP_PCB_W)
L = DISP_PCB_W + 2 * PCB_CLEAR + 2 * WALL   # west-east, follows the board (64.4)
DISP_T = 4.0        # board 1 + panel 3
GLASS_PROUD = 1.0   # glass top sits this far above the tray rim (into the faceplate pocket)
HOLE_INSET_Y = 4.0  # hole centre from board top/bottom edge (29 mm apart)
HOLE_SPAN_X = 60.5  # hole centres apart along the long side, measured
POST_SHIFT_X = 1.5  # posts moved this far toward the centre (W-E), clear of the walls
HOLE_INSET_X = (DISP_PCB_W - HOLE_SPAN_X) / 2 + POST_SHIFT_X
TOP_GAP = 0.5       # board to north inner wall
POST_D = 4.5
PILOT_D = 1.7       # M2
GLASS_W = 43.0      # glass (W-E), measured
GLASS_H = 33.0      # glass (N-S), measured
ACTIVE_W = 40.8     # lit picture area of a 2.0" 240x320 panel, landscape (W-E)
ACTIVE_H = 30.6     # (N-S)
WIN_X0 = 13.7       # picture's left edge from the outer left wall, measured (display flipped)
ACTIVE_OFF_Y = 0.0  # picture centre offset from the board centre (+ = north)
POCKET_MARGIN_X = 2.5   # glass pocket under the faceplate: picture area + this each side (W-E)
POCKET_MARGIN_Y = 2.2   # (N-S); fits the 43 x 33 glass wherever it sits around the picture
LIP_T = 1.0         # locking lip under the faceplate, plugs inside the tray walls
LIP_D = 2.0         # lip depth
LIP_CLEAR = 0.15    # gap between lip and tray wall (snug press fit)

BTN = 12.2          # pocket inside (12 mm switch + 0.2)
BTN_WALL_T = 1.0    # pocket walls, shared between pockets
BTN_WALL_H = 5.0    # pocket wall height
BTN_FROM_SOUTH = 6.0
GATE_STUB = 2.0     # pocket north wall: only these stubs remain at each corner (wire gate)
BTN_H = 5.0         # switch height without cap (base to top of stem)  <-- measure

TAB_SLOT = 0.6      # slit between keys (> one line width so the gap stays open)
HINGE_EXT = 3.0     # keys hinge this far north of the pockets (longer = softer press)
KEY_RELIEF = 0.8    # tray rim lowered under the keys' free south/west edges (travel)
NUB_D = 4.0
NUB_GAP = 0.2

USB_BELOW_DISP = 10.0
USB_Z = 2.0         # above the floor
USB_W = 9.5
USB_H = 3.8
# -----------------------------------------------

SEG = 64
TRAY_H = H - FACE_T


def box(x0, y0, z0, x1, y1, z1):
    return Manifold.cube([x1 - x0, y1 - y0, z1 - z0]).translate([x0, y0, z0])


def cyl(x, y, d, z0, z1):
    return Manifold.cylinder(z1 - z0, d / 2, d / 2, SEG).translate([x, y, z0])


def rounded_rect(x0, y0, x1, y1, r, z0, z1):
    cs = CrossSection.square([x1 - x0 - 2 * r, y1 - y0 - 2 * r]).translate([x0 + r, y0 + r])
    cs = cs.offset(r, JoinType.Round, 2.0, SEG)
    return Manifold.extrude(cs, z1 - z0).translate([0, 0, z0])


def rounded_slab(z0, z1):
    return rounded_rect(0, 0, L, W, CORNER_R, z0, z1)


def build():
    # display + pockets layout (shared by both parts)
    dx0 = (L - DISP_PCB_W) / 2
    dx1 = dx0 + DISP_PCB_W
    dy1 = W - WALL - TOP_GAP
    dy0 = dy1 - DISP_PCB_H
    pcb_bottom = TRAY_H + GLASS_PROUD - DISP_T
    holes = [(dx0 + HOLE_INSET_X, dy0 + HOLE_INSET_Y), (dx1 - HOLE_INSET_X, dy0 + HOLE_INSET_Y),
             (dx0 + HOLE_INSET_X, dy1 - HOLE_INSET_Y), (dx1 - HOLE_INSET_X, dy1 - HOLE_INSET_Y)]
    n = 3
    px0, py0 = WALL, WALL + BTN_FROM_SOUTH
    pw = n * BTN + (n + 1) * BTN_WALL_T
    ph = BTN + 2 * BTN_WALL_T
    wall_top = FLOOR + BTN_WALL_H
    pockets = []
    for i in range(n):
        ix0 = px0 + BTN_WALL_T + i * (BTN + BTN_WALL_T)
        iy0 = py0 + BTN_WALL_T
        pockets.append((ix0, iy0, ix0 + BTN, iy0 + BTN))

    # ---- tray ----
    # cavity corners concentric with the outside ones, so the corner walls stay WALL thick
    cavity = rounded_rect(WALL, WALL, L - WALL, W - WALL, max(CORNER_R - WALL, 0.1), FLOOR - 0.02, TRAY_H + 1)
    tray = rounded_slab(0, TRAY_H) - cavity
    for hx, hy in holes:  # posts near the walls fuse into them, clipped so they never poke outside
        tray = tray + (cyl(hx, hy, POST_D, FLOOR - 0.01, pcb_bottom) ^ cavity)
    for hx, hy in holes:
        tray = tray - cyl(hx, hy, PILOT_D, FLOOR + 0.6, pcb_bottom + 1)
    tray = tray + box(px0 - 0.01, py0, FLOOR - 0.01, px0 + pw, py0 + ph, wall_top)
    for ix0, iy0, ix1, iy1 in pockets:
        tray = tray - box(ix0, iy0, FLOOR, ix1, iy1, wall_top + 1)
        # gate: north wall removed down to the floor, short stubs left at both corners
        tray = tray - box(ix0 + GATE_STUB, iy1 - 0.1, FLOOR, ix1 - GATE_STUB, py0 + ph + 0.1, wall_top + 1)
    uy = dy0 - USB_BELOW_DISP
    uz0 = FLOOR + USB_Z
    tray = tray - box(L - WALL - 1, uy - USB_W / 2, uz0, L + 1, uy + USB_W / 2, uz0 + USB_H)

    # keys: three long cantilevers hinged on the north, separated by single slits centred on the
    # pocket walls, free along the faceplate's south edge (key 1 also along the west edge)
    hinge_y = pockets[0][3] + HINGE_EXT
    slits = [WALL + BTN_WALL_T / 2 + i * (BTN + BTN_WALL_T) for i in (1, 2, 3)]
    keys_x1 = slits[-1] + TAB_SLOT / 2
    # lower the tray rim under the keys' free edges so they can move
    tray = tray - box(-1, -1, TRAY_H - KEY_RELIEF, keys_x1, WALL + 0.01, TRAY_H + 1)   # south rim
    tray = tray - box(-1, -1, TRAY_H - KEY_RELIEF, WALL + 0.01, hinge_y, TRAY_H + 1)   # west rim

    # ---- faceplate (assembled position) ----
    face = rounded_slab(TRAY_H, H)
    # window = lit picture only; a pocket underneath covers the glass and its black border
    wx0, wx1 = WIN_X0, WIN_X0 + ACTIVE_W
    wcy = (dy0 + dy1) / 2 + ACTIVE_OFF_Y
    wy0, wy1 = wcy - ACTIVE_H / 2, wcy + ACTIVE_H / 2
    face = face - box(wx0, wy0, TRAY_H - 1, wx1, wy1, H + 1)
    pocket_top = TRAY_H + GLASS_PROUD + 0.2
    face = face - box(wx0 - POCKET_MARGIN_X, wy0 - POCKET_MARGIN_Y, TRAY_H - 1,
                      wx1 + POCKET_MARGIN_X, wy1 + POCKET_MARGIN_Y, pocket_top)
    # keys: thin (KEY_T) from underneath so they still flex, slits between them
    key_ceiling = H - KEY_T
    face = face - box(-1, -1, TRAY_H - 1, keys_x1, hinge_y + 1, key_ceiling)
    for sx in slits:
        face = face - box(sx - TAB_SLOT / 2, -1, TRAY_H - 1, sx + TAB_SLOT / 2, hinge_y, H + 1)
    nub_len = TRAY_H - (FLOOR + BTN_H) - NUB_GAP
    if nub_len >= 0.3:
        for ix0, iy0, ix1, iy1 in pockets:
            face = face + cyl((ix0 + ix1) / 2, (iy0 + iy1) / 2, NUB_D, TRAY_H - nub_len, key_ceiling + 0.01)
    # locking lip: plugs inside the tray walls, left out where the keys must move freely
    lo, li = WALL + LIP_CLEAR, WALL + LIP_CLEAR + LIP_T
    ri = max(CORNER_R - WALL - LIP_CLEAR, 0.1)
    lip = (rounded_rect(lo, lo, L - lo, W - lo, ri, TRAY_H - LIP_D, TRAY_H + 0.01)
           - rounded_rect(li, li, L - li, W - li, max(ri - LIP_T, 0.1), TRAY_H - LIP_D - 1, TRAY_H + 1))
    lip = lip - box(-1, -1, TRAY_H - LIP_D - 1, keys_x1 + 0.5, hinge_y + 1, TRAY_H + 1)
    face = face + lip

    info = dict(under_display=pcb_bottom - FLOOR, side_room=dx0 - WALL, nub_len=nub_len,
                window_x0=wx0, window_x1=wx1, window_y0=wy0, window_y1=wy1,
                window_right_margin=L - wx1, glass_pocket_depth=pocket_top - TRAY_H,
                usb_center_y=uy, usb_bottom=uz0, pockets_w=pw, free_right=(L - WALL) - (px0 + pw))
    return tray, face, info


def to_trimesh(m):
    mesh = m.to_mesh()
    return trimesh.Trimesh(vertices=np.asarray(mesh.vert_properties)[:, :3],
                           faces=np.asarray(mesh.tri_verts), process=True)


def preview(parts, path):
    import matplotlib
    matplotlib.use("Agg")
    import matplotlib.pyplot as plt
    from mpl_toolkits.mplot3d.art3d import Poly3DCollection
    fig = plt.figure(figsize=(14, 7), facecolor="white")
    for k, (title, mesh, color) in enumerate(parts):
        ax = fig.add_subplot(1, len(parts), k + 1, projection="3d")
        tris = mesh.vertices[mesh.faces]
        light = np.array([0.3, -0.5, 0.8]) / np.linalg.norm([0.3, -0.5, 0.8])
        shade = 0.45 + 0.55 * np.clip(mesh.face_normals @ light, 0, 1)
        base = np.array(matplotlib.colors.to_rgb(color))
        pc = Poly3DCollection(tris, facecolors=np.clip(base[None, :] * shade[:, None], 0, 1), linewidths=0)
        ax.add_collection3d(pc)
        lo, hi = mesh.bounds
        span = (hi - lo).max()
        c = (lo + hi) / 2
        ax.set_xlim(c[0] - span / 2, c[0] + span / 2)
        ax.set_ylim(c[1] - span / 2, c[1] + span / 2)
        ax.set_zlim(c[2] - span / 2, c[2] + span / 2)
        ax.view_init(elev=55, azim=-60)
        ax.set_axis_off()
        ax.set_title(title, fontsize=13)
    plt.tight_layout()
    plt.savefig(path, dpi=110)
    plt.close(fig)


def main():
    out = sys.argv[1] if len(sys.argv) > 1 else os.path.dirname(os.path.abspath(__file__))
    os.makedirs(out, exist_ok=True)
    tray, face, info = build()

    tray_m = to_trimesh(tray)
    # faceplate for printing: flip front-face-down (rotation, not a mirror), rest on z = 0
    face_print = face.rotate([180, 0, 0])
    face_print = face_print.translate([0, 0, -face_print.bounding_box()[2]])
    face_m = to_trimesh(face_print)
    asm_m = to_trimesh(tray + face.translate([0, 0, 0.0]))

    tray_m.export(os.path.join(out, "MusicLink_Tray.stl"))
    face_m.export(os.path.join(out, "MusicLink_Faceplate.stl"))
    asm_m.export(os.path.join(out, "MusicLink_Assembly.stl"))

    exploded = to_trimesh(tray + face.translate([0, 0, 14]))
    preview([("Tray (print floor down)", tray_m, "#8a8f98"),
             ("Faceplate (print face down)", face_m, "#9aa0a8"),
             ("Assembled (faceplate lifted)", exploded, "#7d838c")],
            os.path.join(out, "MusicLink_Shell_preview.png"))

    fil_area = math.pi * (1.75 / 2) ** 2
    for name, m in (("Tray", tray_m), ("Faceplate", face_m)):
        vol = m.volume
        print("%-9s watertight=%s  size=%s mm  volume=%.0f mm3  filament~%.2f m  %.1f g"
              % (name, m.is_watertight, np.round(m.extents, 2), vol, vol / fil_area / 1000, vol * 1.24e-3))
    for k, v in info.items():
        print("%-14s %.2f" % (k, v))


if __name__ == "__main__":
    main()
