#!/usr/bin/env python3
"""Renders the "XM5" show: over-ear headphones in the WH-1000XM5 shape (my own model, no logo),
matte black, turning on a black background. 48 frames per turn, 240x240 JPEG.

The model is a signed distance field (smooth shapes, so it renders without any 3D library):
egg-shaped cups with pillowy pads, slim arms rising into a thin headband. Lighting is set up for
black on black: a soft key light, and two rim lights from behind that draw the outline.

    python3 render.py OUT_DIR [--frames 48] [--size 240] [--ss 2] [--preview]

Writes OUT_DIR/frame_000.jpg ... and, with --preview, OUT_DIR/preview.gif (2x, for people).
Needs numpy and Pillow. Deterministic: the same command gives the same frames.
"""
import argparse
import math
import os
from concurrent.futures import ProcessPoolExecutor

import numpy as np
from PIL import Image

# ---- model (units: about 2 tall; y up, x across, z front/back) ----------------------------
X0 = 0.80          # cup centre, distance from the middle
Y0 = -0.50         # cup centre height
CUP_A = 0.50       # cup half height
CUP_B = 0.37       # cup half depth (front/back)
SHELL = (X0 - 0.01, X0 + 0.19)   # shell from .. to (x)
PAD = (X0 - 0.21, X0 - 0.01)     # ear pad (towards the head)
BAND_RX = X0 + 0.02              # headband ellipse: half width ..
BAND_RY = 1.00                   # .. half height
BAND_CY = 0.02                   # .. centre height
ARM_END = Y0 + 0.40              # the arms go down into the cups to here

MAT_SHELL, MAT_PAD, MAT_BAND, MAT_ARM = 0, 1, 2, 3


def smoothstep(e0, e1, x):
    t = np.clip((x - e0) / (e1 - e0), 0.0, 1.0)
    return t * t * (3 - 2 * t)


def round_box2(px, py, hx, hy, r):
    """2D rounded box distance (half sizes hx, hy include the rounding)."""
    qx = np.abs(px) - hx + r
    qy = np.abs(py) - hy + r
    outside = np.sqrt(np.maximum(qx, 0) ** 2 + np.maximum(qy, 0) ** 2)
    return outside + np.minimum(np.maximum(qx, qy), 0) - r


def oval(qy, qz, a, b):
    """Approximate distance to an egg-shaped oval (wider at the bottom), in the y-z plane."""
    b_at = b * (1.0 - 0.10 * np.clip(qy / a, -1, 1))  # 10% wider at the bottom
    n = 2.3  # a little squarer than an ellipse
    s = (np.abs(qy / a) ** n + np.abs(qz / b_at) ** n) ** (1.0 / n)
    return (s - 1.0) * np.minimum(a, b_at) * 0.92


def cup_parts(px, py, pz):
    """Distances to the shell and the pad of the cup on the +x side (mirror x for the other)."""
    qy, qz = py - Y0, pz
    d_oval = oval(qy, qz, CUP_A, CUP_B)
    cx = (SHELL[0] + SHELL[1]) / 2
    shell = rounded_extrusion(d_oval, px - cx, (SHELL[1] - SHELL[0]) / 2, 0.075)
    d_pad = oval(qy, qz, CUP_A - 0.025, CUP_B - 0.02)
    pcx = (PAD[0] + PAD[1]) / 2
    pad = rounded_extrusion(d_pad, px - pcx, (PAD[1] - PAD[0]) / 2, 0.085)
    return shell, pad


def rounded_extrusion(d2, h, half, r):
    """A 2D shape (distance d2) extruded along h by +-half, with edges rounded by r."""
    wx = d2 + r
    wy = np.abs(h) - half + r
    outside = np.sqrt(np.maximum(wx, 0) ** 2 + np.maximum(wy, 0) ** 2)
    return outside + np.minimum(np.maximum(wx, wy), 0) - r


def band_dist(px, py, pz):
    """The headband: a slim ribbon on an elliptical arc, narrowing into the arms at its ends."""
    qx, qy = px, py - BAND_CY
    sx, sy = qx / BAND_RX, qy / BAND_RY
    s = np.sqrt(sx * sx + sy * sy) + 1e-9
    grad = np.sqrt((qx / BAND_RX**2) ** 2 + (qy / BAND_RY**2) ** 2) / s + 1e-9
    dr = (s - 1.0) / grad  # distance to the ellipse (outside +)
    top = smoothstep(BAND_CY - 0.05, BAND_CY + 0.75, py)  # 0 at the arms, 1 over the head
    half_w = 0.055 + 0.105 * top     # front/back half width
    half_t = 0.030 + 0.020 * top     # thickness (padded on top)
    band = round_box2(dr + 0.02 * top, pz, half_t, half_w, 0.028)
    # only the upper part and the arms down to the cups
    band = np.maximum(band, (ARM_END - py))
    return band, top


def scene(p, want_mat=False):
    px, py, pz = p[..., 0], p[..., 1], p[..., 2]
    ax = np.abs(px)  # both sides mirrored
    shell, pad = cup_parts(ax, py, pz)
    band, top = band_dist(px, py, pz)
    # a small hinge block where each arm meets its cup
    hinge = round_box2(np.sqrt((ax - (X0 + 0.04)) ** 2 + (pz * 1.4) ** 2) - 0.05, py - (Y0 + CUP_A - 0.02), 0.0, 0.06, 0.03)
    d = np.minimum(np.minimum(shell, pad), np.minimum(band, hinge))
    if not want_mat:
        return d
    mat = np.full(d.shape, MAT_SHELL, dtype=np.int8)
    mat[pad <= d + 1e-4] = MAT_PAD
    mat[(band <= d + 1e-4) & (top > 0.25)] = MAT_BAND
    mat[((band <= d + 1e-4) & (top <= 0.25)) | (hinge <= d + 1e-4)] = MAT_ARM
    return d, mat


def normals(p):
    e = 1e-3
    k = np.array([[1, -1, -1], [-1, -1, 1], [-1, 1, -1], [1, 1, 1]], dtype=np.float64)
    n = np.zeros_like(p)
    for kk in k:
        n += kk * scene(p + kk * e)[..., None]
    return n / (np.linalg.norm(n, axis=-1, keepdims=True) + 1e-12)


def rot_y(v, a):
    c, s = math.cos(a), math.sin(a)
    x, y, z = v[..., 0], v[..., 1], v[..., 2]
    return np.stack([c * x + s * z, y, -s * x + c * z], axis=-1)


def render(angle, size, ss):
    n = size * ss
    # camera: a little above, looking slightly down, the model turning under it
    elev = math.radians(14)
    dist = 6.3
    cam = np.array([0.0, math.sin(elev) * dist - 0.05, math.cos(elev) * dist])
    target = np.array([0.0, -0.05, 0.0])
    fwd = target - cam
    fwd /= np.linalg.norm(fwd)
    right = np.cross(fwd, [0, 1, 0])
    right /= np.linalg.norm(right)
    up = np.cross(right, fwd)
    fov = math.radians(27)
    t = np.tan(fov / 2)
    ys, xs = np.mgrid[0:n, 0:n]
    u = ((xs + 0.5) / n * 2 - 1) * t
    v = (1 - (ys + 0.5) / n * 2) * t
    dirs = fwd + u[..., None] * right + v[..., None] * up
    dirs /= np.linalg.norm(dirs, axis=-1, keepdims=True)
    # turn the model, not the camera: rays go into model space
    ro = np.broadcast_to(rot_y(cam, -angle), dirs.shape).copy()
    rd = rot_y(dirs, -angle)

    flat_ro = ro.reshape(-1, 3)
    flat_rd = rd.reshape(-1, 3)
    tt = np.full(flat_ro.shape[0], 3.0)  # start near the model
    hit = np.zeros(flat_ro.shape[0], dtype=bool)
    alive = np.ones(flat_ro.shape[0], dtype=bool)
    for _ in range(140):
        idx = np.nonzero(alive)[0]
        if idx.size == 0:
            break
        p = flat_ro[idx] + flat_rd[idx] * tt[idx, None]
        d = scene(p)
        tt[idx] += d * 0.75
        done = d < 4e-4
        hit[idx[done]] = True
        gone = tt[idx] > 8.0
        alive[idx[done | gone]] = False

    img = np.zeros((flat_ro.shape[0], 3))
    hi = np.nonzero(hit)[0]
    if hi.size:
        p = flat_ro[hi] + flat_rd[hi] * tt[hi, None]
        _, mat = scene(p, want_mat=True)
        nrm = normals(p)
        view = -flat_rd[hi]
        # lights in world space, turned into model space with the rays
        def light(dirn):
            d = rot_y(np.array(dirn, dtype=np.float64) / np.linalg.norm(dirn), -angle)
            return d
        key = light([-0.55, 0.75, 0.65])
        fill = light([0.7, -0.15, 0.6])
        rim_l = light([-0.9, 0.35, -0.75])
        rim_r = light([0.9, 0.45, -0.7])
        top = light([0.0, 1.0, 0.1])

        # matte black plastic shell, soft protein-leather pads (a touch more sheen), black band,
        # dark satin metal arms
        albedo = np.choose(mat, [0.038, 0.026, 0.033, 0.050])[:, None] * np.array([1.0, 1.0, 1.03])
        spec_k = np.choose(mat, [0.15, 0.27, 0.18, 0.55])
        shine = np.choose(mat, [9.0, 26.0, 14.0, 60.0])

        def lambert(l):
            return np.clip(np.sum(nrm * l, axis=-1), 0, None)

        def blinn(l):
            h = l + view
            h /= np.linalg.norm(h, axis=-1, keepdims=True)
            return np.clip(np.sum(nrm * h, axis=-1), 0, None) ** shine

        # cheap ambient occlusion: how far the field opens up along the normal
        ao = np.ones(hi.size)
        for k_, step in enumerate((0.04, 0.09, 0.16, 0.26)):
            dd = scene(p + nrm * step)
            ao -= (step - dd) * (0.9 / (k_ + 1)) * 1.6
        ao = np.clip(ao, 0.25, 1.0)

        diffuse = 0.9 * lambert(key) + 0.2 * lambert(fill) + 0.45 * lambert(top)
        color = albedo * (0.25 * ao + diffuse)[:, None]
        # a broad soft sheen from the key and top lights (what makes black plastic read as a shape)
        spec = spec_k * (0.9 * blinn(key) + 0.5 * blinn(top) + 0.15 * blinn(fill))
        broad = 0.035 * np.clip(np.sum(nrm * top, axis=-1), 0, None) ** 2 * ao
        fres = (1.0 - np.clip(np.sum(nrm * view, axis=-1), 0, 1)) ** 3.0
        rim = (0.55 * lambert(rim_l) + 0.45 * lambert(rim_r)) * fres
        color += (spec * ao + broad)[:, None] * np.array([0.93, 0.95, 1.0])
        color += (rim * 0.40)[:, None] * np.array([0.82, 0.88, 1.0])  # cool studio rim on the outline
        color += (fres * 0.012 * ao)[:, None]
        img[hi] = color

    img = img.reshape(n, n, 3)
    img = np.clip(img, 0, 1) ** (1 / 2.2)  # gamma
    out = Image.fromarray((img * 255 + 0.5).astype(np.uint8), "RGB")
    if ss > 1:
        out = out.resize((size, size), Image.LANCZOS)
    return out


def _job(args):
    i, frames, size, ss, out_dir = args
    angle = 2 * math.pi * i / frames
    im = render(angle, size, ss)
    path = os.path.join(out_dir, f"frame_{i:03d}.png")
    im.save(path)
    return path


def main():
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("out")
    ap.add_argument("--frames", type=int, default=48)
    ap.add_argument("--size", type=int, default=240)
    ap.add_argument("--ss", type=int, default=2, help="supersampling per axis (anti-aliasing)")
    ap.add_argument("--quality", type=int, default=82, help="JPEG quality of the frames")
    ap.add_argument("--preview", action="store_true", help="also write preview.gif (2x)")
    ap.add_argument("--jobs", type=int, default=os.cpu_count() or 1)
    args = ap.parse_args()
    os.makedirs(args.out, exist_ok=True)
    work = [(i, args.frames, args.size, args.ss, args.out) for i in range(args.frames)]
    with ProcessPoolExecutor(max_workers=args.jobs) as ex:
        pngs = list(ex.map(_job, work))
    total = 0
    images = []
    for i, png in enumerate(pngs):
        im = Image.open(png).convert("RGB")
        jpg = os.path.join(args.out, f"frame_{i:03d}.jpg")
        # baseline (not progressive), 4:2:0: what the display's decoder handles fastest
        im.save(jpg, "JPEG", quality=args.quality, optimize=True, progressive=False, subsampling=2)
        total += os.path.getsize(jpg)
        images.append(im)
        os.remove(png)
    if args.preview:
        big = [im.resize((im.width * 2, im.height * 2), Image.LANCZOS) for im in images]
        big[0].save(os.path.join(args.out, "preview.gif"), save_all=True, append_images=big[1:],
                    duration=1000 // 12, loop=0, optimize=True)
    print(f"{len(pngs)} frames, {total} bytes of JPEG ({total // len(pngs)} per frame)")


if __name__ == "__main__":
    main()
