#!/usr/bin/env python3
"""Reference encoder for COVER_MOTION (PROTOCOL.md §18, living covers).

    python3 tools/cover_motion.py COVER.png MASK.png REGIONS.json OUT.bin [--track ID] [--jpeg OUT.jpg]

MASK.png: each pixel's region (red channel / 60: 0 = still, 1 = the first region in REGIONS.json, ...).
REGIONS.json: a list of {"rule": "spin"|"scroll"|..., "speed": number, "amount": number}; speed in
turns (or px for scroll) per second, amount in pixels. Lights-like rules (twinkle, blink) and
clouds-like ones (drift) get one patch per separate blob; the rest one patch per region. Sliding
regions (drift, sway) leave out pixels far brighter or darker than the region (lettering on a
cloud), unless the region says "keep_all": true.
Development aid only (the app has its own encoder, core/art/CoverMotion.kt).
"""
import json
import struct
import sys
import zlib

RULES = {"spin": 1, "scroll": 2, "flicker": 3, "twinkle": 4, "blink": 5, "ripple": 6, "drift": 7, "sway": 8, "pulse": 9}
PER_BLOB = {"twinkle", "blink", "drift", "pulse"}
SHIFTING = {"drift", "sway"}  # whole shapes slide: lettering on top of them must stay still
MAX_FRAME = 2048


def runs_of(box_mask):
    """box_mask: rows of 0/1. Alternating out/in run lengths (<= 255 each), row-major."""
    flat = [v for row in box_mask for v in row]
    if all(flat):
        return []
    out, cur, n = [], 0, 0
    for v in flat:
        if v == cur:
            n += 1
            continue
        out.append(n)
        cur, n = v, 1
    if cur == 1:
        out.append(n)  # (a trailing "out" run is implied)
    split = []
    for i, r in enumerate(out):  # runs over 255: split with zero-length runs of the other kind
        while r > 255:
            split += [255, 0]
            r -= 255
        split.append(r)
    return split


def blobs(mask, w, h):
    seen = [[False] * w for _ in range(h)]
    found = []
    for y in range(h):
        for x in range(w):
            if not mask[y][x] or seen[y][x]:
                continue
            stack, pts = [(x, y)], []
            seen[y][x] = True
            while stack:
                cx, cy = stack.pop()
                pts.append((cx, cy))
                for nx, ny in ((cx + 1, cy), (cx - 1, cy), (cx, cy + 1), (cx, cy - 1)):
                    if 0 <= nx < w and 0 <= ny < h and mask[ny][nx] and not seen[ny][nx]:
                        seen[ny][nx] = True
                        stack.append((nx, ny))
            found.append(pts)
    return found


def drop_lettering(sel, cover, w, h):
    """Take pixels much brighter or darker than the region's own colour (lettering, a moon edge)
    out of a sliding region, with a 1 px ring for their soft edges, so they don't slide with it."""
    cp = cover.load()
    luma = lambda x, y: (lambda c: (c[0] * 2 + c[1] * 5 + c[2]) >> 3)(cp[x, y])
    vals = sorted(luma(x, y) for y in range(h) for x in range(w) if sel[y][x])
    if len(vals) < 16:
        return sel
    med = vals[len(vals) // 2]
    mad = sorted(abs(v - med) for v in vals)[len(vals) // 2]
    lim = max(50, 4 * mad)
    odd = [[1 if sel[y][x] and abs(luma(x, y) - med) > lim else 0 for x in range(w)] for y in range(h)]
    out = [row[:] for row in sel]
    for y in range(h):
        for x in range(w):
            if odd[y][x]:
                for yy in range(max(0, y - 1), min(h, y + 2)):
                    for xx in range(max(0, x - 1), min(w, x + 2)):
                        out[yy][xx] = 0
    return out


def patch_bytes(pts, mask_fn):
    xs = [p[0] for p in pts]
    ys = [p[1] for p in pts]
    x0, y0, x1, y1 = min(xs), min(ys), max(xs) + 1, max(ys) + 1
    box = [[1 if mask_fn(x, y) else 0 for x in range(x0, x1)] for y in range(y0, y1)]
    runs = runs_of(box)
    return struct.pack("<BBBBH", x0, y0, x1 - x0, y1 - y0, len(runs)) + bytes(runs)


def encode(track_id, art_crc, size, regions):
    """regions: [(rule, speed_i8, amount_u8, [patch bytes...])]"""
    body = b""
    for rule, speed, amount, patches in regions:
        body += struct.pack("<BbBB", rule, speed, amount, len(patches)) + b"".join(patches)
    return struct.pack("<BIIBB", 0x15, track_id, art_crc, size, len(regions)) + body


def main():
    from PIL import Image

    args = sys.argv[1:]
    track = 0x4E52554E
    jpeg_out = None
    if "--track" in args:
        i = args.index("--track")
        track = int(args[i + 1], 0)
        del args[i : i + 2]
    if "--jpeg" in args:
        i = args.index("--jpeg")
        jpeg_out = args[i + 1]
        del args[i : i + 2]
    cover_p, mask_p, regions_p, out_p = args
    cover = Image.open(cover_p).convert("RGB")
    size = cover.width
    art_crc = 0
    if jpeg_out:
        cover.save(jpeg_out, "JPEG", quality=88, subsampling=0, progressive=False)
        art_crc = zlib.crc32(open(jpeg_out, "rb").read()) & 0xFFFFFFFF
    m = Image.open(mask_p).convert("RGB")
    w, h = m.size
    px = m.load()
    label = [[round(px[x, y][0] / 60) for x in range(w)] for y in range(h)]
    regs = json.load(open(regions_p))
    out = []
    patches_total = 0
    for k, r in enumerate(regs, start=1):
        rule = r["rule"]
        sel = [[1 if label[y][x] == k else 0 for x in range(w)] for y in range(h)]
        if rule in SHIFTING and not r.get("keep_all"):
            sel = drop_lettering(sel, cover, w, h)
        pts_all = [(x, y) for y in range(h) for x in range(w) if sel[y][x]]
        if not pts_all:
            continue
        groups = blobs(sel, w, h) if rule in PER_BLOB else [pts_all]
        groups = groups[: 160 - patches_total]
        patches = [patch_bytes(g, lambda x, y: sel[y][x]) for g in groups]
        patches_total += len(patches)
        sp = r.get("speed", 0)
        speed = int(round(sp if rule == "scroll" else sp * 10))
        speed = max(-127, min(127, speed))
        amount = max(0, min(255, int(round(r.get("amount", r.get("amp", 0)) * 10))))
        out.append((RULES[rule], speed, amount, patches))
    frame = encode(track, art_crc, size, out)
    while len(frame) > MAX_FRAME and out:  # too big: drop patches from the largest region
        big = max(range(len(out)), key=lambda i: sum(len(p) for p in out[i][3]))
        rule, sp, am, ps = out[big]
        ps = ps[:-1]
        out[big] = (rule, sp, am, ps)
        out = [o for o in out if o[3]]
        frame = encode(track, art_crc, size, out)
    open(out_p, "wb").write(frame)
    print(f"{out_p}: {len(frame)} bytes, {len(out)} parts, {sum(len(o[3]) for o in out)} patches")


if __name__ == "__main__":
    main()
