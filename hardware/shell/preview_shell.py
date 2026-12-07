#!/usr/bin/env python3
"""Top-view preview of the shell STLs: python3 hardware/shell/preview_shell.py hardware/shell out.png (needs trimesh, rtree, matplotlib)."""
import sys, numpy as np, trimesh, matplotlib
matplotlib.use("Agg"); import matplotlib.pyplot as plt
d = sys.argv[1]; out = sys.argv[2]
fig, axs = plt.subplots(1, 2, figsize=(11, 8.2), facecolor="#202225")
for ax, (name, title) in zip(axs, [("MusicLink_Tray.stl", "Tray (top view, floor down)"),
                                   ("MusicLink_Faceplate.stl", "Faceplate (as printed: front face down)")]):
    m = trimesh.load(f"{d}/{name}")
    lo, hi = m.bounds; s = 0.2
    xs = np.arange(lo[0], hi[0], s); ys = np.arange(lo[1], hi[1], s)
    X, Y = np.meshgrid(xs, ys)
    o = np.c_[X.ravel(), Y.ravel(), np.full(X.size, hi[2] + 5)]
    dirs = np.tile([0, 0, -1.0], (len(o), 1))
    loc, idx, _ = m.ray.intersects_location(o, dirs, multiple_hits=False)
    Z = np.full(len(o), np.nan); Z[idx] = loc[:, 2]; Z = Z.reshape(X.shape)
    gy, gx = np.gradient(np.nan_to_num(Z, nan=lo[2] - 2), s)
    shade = np.clip(0.55 + 0.35 * (-gx * 0.4 + gy * 0.6) / np.sqrt(1 + gx**2 + gy**2), 0, 1)
    h = (np.nan_to_num(Z, nan=lo[2]) - lo[2]) / (hi[2] - lo[2])
    img = np.clip((0.35 + 0.6 * h) * shade * 1.2, 0, 1)
    rgb = np.dstack([img * 0.92, img * 0.95, img]); rgb[np.isnan(Z)] = [0.13, 0.135, 0.145]
    ax.imshow(rgb, origin="lower", extent=[lo[0], hi[0], lo[1], hi[1]])
    ax.set_title(f"{title}\n{m.extents[0]:.0f} x {m.extents[1]:.0f} x {m.extents[2]:.1f} mm", color="w")
    ax.tick_params(colors="#888"); [sp.set_color("#555") for sp in ax.spines.values()]
plt.tight_layout(); plt.savefig(out, dpi=110, facecolor=fig.get_facecolor())
