# MusicLink shell v2 — tray + one-piece faceplate with flexure button tabs
# 64.4 (W-E) x 94 (N-S) x 14 mm. Landscape 2.0" display on top, 3 buttons bottom-left.
# Fusion 360: Utilities > Add-Ins > Scripts and Add-Ins > select > Run (in a NEW design)
# All sizes in mm. Same design and numbers as generate_shell.py (which writes the STLs);
# thicknesses are whole line widths / layers for fast printing (0.5 mm lines, 0.25 mm layers).

import adsk.core, adsk.fusion, traceback

# ---------------- SETTINGS (mm) ----------------
W = 94.0            # north-south
H = 14.0            # total thickness (tray 12 + faceplate 2): 8 mm under the display board
FACE_T = 2.0        # faceplate: covers the glass border (8 layers)
KEY_T = 1.0         # keys and their hinge stay this thin so they flex
WALL = 1.0          # tray side walls (2 lines)
FLOOR = 1.0         # tray base (4 layers)
CORNER_R = 3.0      # rounded outside corners (0 = sharp)

# Display board (landscape) and its glass
DISP_PCB_W = 62.0   # board long side (W-E), measured
DISP_PCB_H = 37.0   # board short side (N-S)
PCB_CLEAR = 0.2     # gap each side between board and wall (0 = inside exactly DISP_PCB_W)
L = DISP_PCB_W + 2 * PCB_CLEAR + 2 * WALL   # west-east, follows the board (64.4)
DISP_T = 4.0        # board 1 mm + glass/panel 3 mm
GLASS_PROUD = 1.0   # glass top sits this far above the tray rim (into the faceplate pocket)
HOLE_INSET_Y = 4.0  # hole centre from board top/bottom edge (29 mm apart)
HOLE_SPAN_X = 60.5  # hole centres apart along the long side, measured
POST_SHIFT_X = 1.5  # posts moved this far toward the centre (W-E), clear of the walls
HOLE_INSET_X = (DISP_PCB_W - HOLE_SPAN_X) / 2 + POST_SHIFT_X
TOP_GAP = 0.5       # board to north inner wall
POST_D = 4.5        # screw post diameter
PILOT_D = 1.7       # M2 pilot hole
GLASS_W = 43.0      # glass width (W-E), measured
GLASS_H = 33.0      # glass height (N-S), measured
ACTIVE_W = 40.8     # lit picture area of a 2.0" 240x320 panel, landscape (W-E)
ACTIVE_H = 30.6     # (N-S)
WIN_X0 = 13.7       # picture's left edge from the outer left wall, measured (display flipped)
ACTIVE_OFF_Y = 0.0  # picture centre offset from the board centre (+ = north)
POCKET_MARGIN_X = 2.5   # glass pocket under the faceplate: picture area + this each side (W-E)
POCKET_MARGIN_Y = 2.2   # (N-S); fits the 43 x 33 glass wherever it sits around the picture
LIP_T = 1.0         # locking lip under the faceplate, plugs inside the tray walls
LIP_D = 2.0         # lip depth
LIP_CLEAR = 0.15    # gap between lip and tray wall (snug press fit)

# Button pockets (bottom-left cluster)
BTN = 12.2          # pocket inside size (12 mm switch + 0.2)
BTN_WALL_T = 1.0    # pocket wall thickness (also the wall shared between pockets)
BTN_WALL_H = 5.0    # pocket wall height
BTN_FROM_SOUTH = 6.0  # gap from the south inner wall to the pockets
GATE_STUB = 2.0     # pocket north wall: only these stubs remain at each corner (wire gate)
BTN_H = 5.0         # switch height WITHOUT cap, from its base to the top of the stem <-- MEASURE

# Faceplate keys: three long keys hinged on the north, free along the south edge
TAB_SLOT = 0.6      # single slit between keys
HINGE_EXT = 3.0     # keys hinge this far north past the pockets (longer = softer press)
KEY_RELIEF = 0.8    # tray rim lowered under the keys' free south/west edges (travel)
NUB_D = 4.0         # nub diameter under each tab
NUB_GAP = 0.2       # gap between nub and switch at rest

# USB-C cutout, right (east) wall
USB_BELOW_DISP = 10.0
USB_Z = 2.0         # above the floor
USB_W = 9.5
USB_H = 3.8
# -----------------------------------------------

def run(context):
    ui = None
    try:
        app = adsk.core.Application.get()
        ui = app.userInterface
        design = adsk.fusion.Design.cast(app.activeProduct)
        root = design.rootComponent
        ext = root.features.extrudeFeatures
        F = adsk.fusion.FeatureOperations
        TRAY_H = H - FACE_T

        def cm(v):
            return v / 10.0

        def P(x, y):
            return adsk.core.Point3D.create(cm(x), cm(y), 0)

        def plane_at(z):
            if abs(z) < 1e-6:
                return root.xYConstructionPlane
            pi = root.constructionPlanes.createInput()
            pi.setByOffset(root.xYConstructionPlane, adsk.core.ValueInput.createByReal(cm(z)))
            pl = root.constructionPlanes.add(pi)
            pl.isLightBulbOn = False
            return pl

        def extrude(sk, z0, z1, op, body):
            inp = ext.createInput(sk.profiles.item(0), op)
            inp.setDistanceExtent(False, adsk.core.ValueInput.createByReal(cm(z1 - z0)))
            if body is not None and op != F.NewBodyFeatureOperation:
                inp.participantBodies = [body]
            feat = ext.add(inp)
            sk.isVisible = False
            return feat

        def box(x0, y0, z0, x1, y1, z1, op, body=None):
            sk = root.sketches.add(plane_at(z0))
            sk.sketchCurves.sketchLines.addTwoPointRectangle(P(x0, y0), P(x1, y1))
            return extrude(sk, z0, z1, op, body)

        def cyl(x, y, d, z0, z1, op, body=None):
            sk = root.sketches.add(plane_at(z0))
            sk.sketchCurves.sketchCircles.addByCenterRadius(P(x, y), cm(d / 2))
            return extrude(sk, z0, z1, op, body)

        def round_corners(body, inset=0.0, r=CORNER_R):
            # fillets the vertical edges at the corners of the rectangle inset from the outline
            if r <= 0:
                return
            edges = adsk.core.ObjectCollection.create()
            for e in body.edges:
                g = e.geometry
                if isinstance(g, adsk.core.Line3D):
                    s, t = g.startPoint, g.endPoint
                    vertical = abs(s.x - t.x) < 1e-5 and abs(s.y - t.y) < 1e-5
                    on_x = abs(s.x - cm(inset)) < 1e-5 or abs(s.x - cm(L - inset)) < 1e-5
                    on_y = abs(s.y - cm(inset)) < 1e-5 or abs(s.y - cm(W - inset)) < 1e-5
                    if vertical and on_x and on_y:
                        edges.add(e)
            if edges.count:
                fi = root.features.filletFeatures.createInput()
                fi.addConstantRadiusEdgeSet(edges, adsk.core.ValueInput.createByReal(cm(r)), True)
                root.features.filletFeatures.add(fi)

        # ================= TRAY =================
        tray = box(0, 0, 0, L, W, TRAY_H, F.NewBodyFeatureOperation).bodies.item(0)
        tray.name = "Tray"
        round_corners(tray)
        box(WALL, WALL, FLOOR, L - WALL, W - WALL, TRAY_H, F.CutFeatureOperation, tray)
        # round the cavity corners concentric with the outside ones, otherwise the sharp inner
        # corner breaks through the rounded outer wall and leaves a slit in each corner
        round_corners(tray, WALL, max(CORNER_R - WALL, 0.1))

        # display posts
        dx0 = (L - DISP_PCB_W) / 2
        dx1 = dx0 + DISP_PCB_W
        dy1 = W - WALL - TOP_GAP
        dy0 = dy1 - DISP_PCB_H
        pcb_bottom = TRAY_H + GLASS_PROUD - DISP_T
        holes = [(dx0 + HOLE_INSET_X, dy0 + HOLE_INSET_Y), (dx1 - HOLE_INSET_X, dy0 + HOLE_INSET_Y),
                 (dx0 + HOLE_INSET_X, dy1 - HOLE_INSET_Y), (dx1 - HOLE_INSET_X, dy1 - HOLE_INSET_Y)]
        # posts sit close to the walls: clip each one to the cavity so it fuses into the wall
        # but never pokes through the outside
        cav = box(WALL, WALL, FLOOR, L - WALL, W - WALL, pcb_bottom, F.NewBodyFeatureOperation).bodies.item(0)
        round_corners(cav, WALL, max(CORNER_R - WALL, 0.1))
        combines = root.features.combineFeatures
        for (hx, hy) in holes:
            post = cyl(hx, hy, POST_D, FLOOR, pcb_bottom, F.NewBodyFeatureOperation).bodies.item(0)
            tools = adsk.core.ObjectCollection.create()
            tools.add(cav)
            ci = combines.createInput(post, tools)
            ci.operation = F.IntersectFeatureOperation
            ci.isKeepToolBodies = True
            combines.add(ci)
            tools = adsk.core.ObjectCollection.create()
            tools.add(post)
            ci = combines.createInput(tray, tools)
            ci.operation = F.JoinFeatureOperation
            combines.add(ci)
        root.features.removeFeatures.add(cav)
        for (hx, hy) in holes:
            cyl(hx, hy, PILOT_D, FLOOR + 0.6, pcb_bottom, F.CutFeatureOperation, tray)

        # button pockets: bottom-left, shared 1 mm walls
        px0 = WALL
        py0 = WALL + BTN_FROM_SOUTH
        n = 3
        pw = n * BTN + (n + 1) * BTN_WALL_T
        ph = BTN + 2 * BTN_WALL_T
        wall_top = FLOOR + BTN_WALL_H
        box(px0, py0, FLOOR, px0 + pw, py0 + ph, wall_top, F.JoinFeatureOperation, tray)
        pockets = []
        for i in range(n):
            ix0 = px0 + BTN_WALL_T + i * (BTN + BTN_WALL_T)
            iy0 = py0 + BTN_WALL_T
            pockets.append((ix0, iy0, ix0 + BTN, iy0 + BTN))
            box(ix0, iy0, FLOOR, ix0 + BTN, iy0 + BTN, wall_top + 0.1, F.CutFeatureOperation, tray)
            # gate: north wall removed down to the floor, short stubs left at both corners
            box(ix0 + GATE_STUB, iy0 + BTN - 0.1, FLOOR, ix0 + BTN - GATE_STUB, py0 + ph + 0.1,
                wall_top + 0.1, F.CutFeatureOperation, tray)

        # USB-C cutout
        uy = dy0 - USB_BELOW_DISP
        uz0 = FLOOR + USB_Z
        box(L - WALL - 1.0, uy - USB_W / 2, uz0, L + 1.0, uy + USB_W / 2, uz0 + USB_H,
            F.CutFeatureOperation, tray)

        # keys: single slits centred on the pocket walls, running out through the south edge
        hinge_y = pockets[0][3] + HINGE_EXT
        slits = [WALL + BTN_WALL_T / 2 + i * (BTN + BTN_WALL_T) for i in (1, 2, 3)]
        keys_x1 = slits[-1] + TAB_SLOT / 2
        # lower the tray rim under the keys' free edges so they can move
        box(-1.0, -1.0, TRAY_H - KEY_RELIEF, keys_x1, WALL + 0.01, TRAY_H + 0.1,
            F.CutFeatureOperation, tray)   # south rim
        box(-1.0, -1.0, TRAY_H - KEY_RELIEF, WALL + 0.01, hinge_y, TRAY_H + 0.1,
            F.CutFeatureOperation, tray)   # west rim

        # ================= FACEPLATE =================
        face = box(0, 0, TRAY_H, L, W, H, F.NewBodyFeatureOperation).bodies.item(0)
        face.name = "Faceplate"
        round_corners(face)

        # window = lit picture only; a pocket underneath covers the glass and its black border
        wx0, wx1 = WIN_X0, WIN_X0 + ACTIVE_W
        wcy = (dy0 + dy1) / 2 + ACTIVE_OFF_Y
        wy0, wy1 = wcy - ACTIVE_H / 2, wcy + ACTIVE_H / 2
        box(wx0, wy0, TRAY_H - 0.1, wx1, wy1, H + 0.1, F.CutFeatureOperation, face)
        pocket_top = TRAY_H + GLASS_PROUD + 0.2
        box(wx0 - POCKET_MARGIN_X, wy0 - POCKET_MARGIN_Y, TRAY_H - 0.1,
            wx1 + POCKET_MARGIN_X, wy1 + POCKET_MARGIN_Y, pocket_top, F.CutFeatureOperation, face)

        # keys: thin (KEY_T) from underneath so they still flex
        key_ceiling = H - KEY_T
        box(-1.0, -1.0, TRAY_H - 0.1, keys_x1, hinge_y + 1.0, key_ceiling, F.CutFeatureOperation, face)

        # keys: one slit between neighbours (and east of key 3), from the hinge out through the south edge
        for sx in slits:
            box(sx - TAB_SLOT / 2, -1.0, TRAY_H - 0.1, sx + TAB_SLOT / 2, hinge_y, H + 0.1,
                F.CutFeatureOperation, face)

        # nubs under the tabs
        nub_len = TRAY_H - (FLOOR + BTN_H) - NUB_GAP
        nub_note = "Nub length: %.1f mm" % nub_len
        if nub_len >= 0.3:
            for (ix0, iy0, ix1, iy1) in pockets:
                cyl((ix0 + ix1) / 2, (iy0 + iy1) / 2, NUB_D, TRAY_H - nub_len, key_ceiling,
                    F.JoinFeatureOperation, face)
        else:
            nub_note = ("NO NUBS: switches are too tall (%.1f mm, max %.1f mm).\n"
                        "Remove the caps or use shorter switches, then set BTN_H."
                        % (BTN_H, TRAY_H - FLOOR - NUB_GAP - 0.3))

        # locking lip: straight segments inside the tray walls (clear of the rounded corners),
        # left out where the keys must move freely
        lo, li = WALL + LIP_CLEAR, WALL + LIP_CLEAR + LIP_T
        c = WALL + CORNER_R
        z0 = TRAY_H - LIP_D
        for (x0, y0, x1, y1) in [(c, W - li, L - c, W - lo),                # north
                                 (L - li, c, L - lo, W - c),                # east
                                 (lo, hinge_y + 1.0, li, W - c),            # west (above the keys)
                                 (keys_x1 + 0.5, lo, L - c, li)]:           # south (right of the keys)
            box(x0, y0, z0, x1, y1, TRAY_H, F.JoinFeatureOperation, face)

        ui.messageBox(
            "Created 'Tray' + 'Faceplate' (%.0f x %.0f x %.0f mm)\n"
            "Space under display: %.1f mm\n"
            "Room beside display board: %.1f mm each side\n"
            "Buttons block: %.1f mm wide, free space to its right: %.1f mm\n"
            "USB-C centre: %.1f mm up from the south edge\n%s"
            % (L, W, H, pcb_bottom - FLOOR, dx0 - WALL, pw, (L - WALL) - (px0 + pw), uy, nub_note))
    except:
        if ui:
            ui.messageBox("Failed:\n{}".format(traceback.format_exc()))
