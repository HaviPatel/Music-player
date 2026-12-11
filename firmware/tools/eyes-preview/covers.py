#!/usr/bin/env python3
"""Made-up album covers for the eyes previews, and the colour each one gives the eyes.

    python3 covers.py OUTDIR            -> OUTDIR/<name>.png (480x480) + prints "name main second"

The colour pick copies what Android's Palette does on the phone (androidx.palette): shrink the
art, boil it down to 16 colours, score them like Palette's "Vibrant" target (saturated, mid
lightness, common enough), then brighten the winner so it glows on a black screen. The second
colour is the best one of another hue (it shades the bottom of the eyes). A cover with no real
colour in it (black and white) gives no tint: the eyes keep their own cyan.

The covers are drawn here (gradients and shapes), not real album art.
"""
import colorsys
import math
import sys
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter

S = 480


def gradient(stops):
    img = Image.new("RGB", (S, S))
    px = img.load()
    for y in range(S):
        t = y / (S - 1)
        for i in range(len(stops) - 1):
            a, b = stops[i], stops[i + 1]
            if a[0] <= t <= b[0]:
                u = (t - a[0]) / (b[0] - a[0] or 1)
                c = tuple(int(a[1][k] + (b[1][k] - a[1][k]) * u) for k in range(3))
                break
        for x in range(S):
            px[x, y] = c
    return img


def hexrgb(h):
    return tuple(int(h[i:i + 2], 16) for i in (1, 3, 5))


def cover_golden():
    img = gradient([(0, hexrgb("#2b0f4c")), (0.55, hexrgb("#ff5e3a")), (1, hexrgb("#ffc93c"))])
    d = ImageDraw.Draw(img)
    d.ellipse((150, 190, 330, 370), fill=hexrgb("#ffe29a"))
    d.polygon([(0, 400), (120, 330), (260, 410), (380, 340), (480, 390), (480, 480), (0, 480)], fill=hexrgb("#3a1030"))
    return img


def cover_neon():
    img = Image.new("RGB", (S, S), hexrgb("#0b0b2a"))
    glow = Image.new("RGB", (S, S), (0, 0, 0))
    d = ImageDraw.Draw(glow)
    for i in range(9):  # perspective grid
        y = 300 + int(180 * (i / 8) ** 1.8)
        d.line((0, y, S, y), fill=hexrgb("#ff2bd6"), width=3)
    for i in range(-8, 9):
        d.line((S / 2 + i * 12, 300, S / 2 + i * 90, S), fill=hexrgb("#ff2bd6"), width=3)
    d.ellipse((140, 70, 340, 270), outline=hexrgb("#23f0ff"), width=10)
    img.paste(Image.blend(img, glow.filter(ImageFilter.GaussianBlur(6)), 0.9), (0, 0))
    img = Image.composite(glow, img, glow.convert("L").point(lambda v: 255 if v > 40 else 0))
    return img


def cover_forest():
    img = gradient([(0, hexrgb("#a8e063")), (0.5, hexrgb("#56ab2f")), (1, hexrgb("#0f3d2e"))])
    d = ImageDraw.Draw(img)
    for i, x in enumerate(range(-20, S + 40, 55)):
        h = 160 + (i * 37) % 90
        d.polygon([(x, S), (x + 40, S - h), (x + 80, S)], fill=hexrgb("#123d22"))
    return img


def cover_ocean():
    img = gradient([(0, hexrgb("#00c6ff")), (1, hexrgb("#0047ab"))])
    d = ImageDraw.Draw(img)
    for k in range(6):
        pts = [(x, 260 + k * 34 + 14 * math.sin(x / 40 + k)) for x in range(0, S + 1, 8)]
        d.line(pts, fill=hexrgb("#bff3ff"), width=4)
    return img


def cover_red():
    img = Image.new("RGB", (S, S))
    px = img.load()
    for y in range(S):
        for x in range(S):
            r = math.hypot(x - S / 2, y - S / 2.4) / (S * 0.75)
            k = max(0.0, 1 - r)
            px[x, y] = (int(40 + 215 * k), int(4 + 80 * k * k), int(8 + 60 * k * k))
    d = ImageDraw.Draw(img)
    d.ellipse((170, 260, 310, 400), fill=(18, 0, 3))
    return img


def cover_mono():
    img = gradient([(0, (225, 225, 225)), (1, (25, 25, 25))])
    d = ImageDraw.Draw(img)
    d.ellipse((120, 110, 360, 350), fill=(245, 245, 245))
    d.rectangle((0, 380, S, S), fill=(12, 12, 12))
    return img


def cover_pastel():
    img = gradient([(0, hexrgb("#ffd1dc")), (1, hexrgb("#d8c8f8"))])
    d = ImageDraw.Draw(img)
    d.ellipse((60, 80, 260, 280), fill=hexrgb("#fff1c9"))
    d.ellipse((230, 220, 430, 420), fill=hexrgb("#c9f1e8"))
    return img


COVERS = {
    "golden": ("Golden Hour", cover_golden),
    "neon": ("Neon Nights", cover_neon),
    "forest": ("Monsoon Greens", cover_forest),
    "ocean": ("Deep Blue", cover_ocean),
    "red": ("Red Room", cover_red),
    "mono": ("Black & White", cover_mono),
    "pastel": ("Pastel Days", cover_pastel),
}


def luminance(rgb):
    return 0.2126 * rgb[0] + 0.7152 * rgb[1] + 0.0722 * rgb[2]


def glow(rgb, lo=0.52, hi=0.70, min_y=0.36):
    """Brighten a colour so it glows on black: saturated, mid-to-light, never dim."""
    h, l, s = colorsys.rgb_to_hls(*(c / 255 for c in rgb))
    s = max(s, 0.62)
    l = min(max(l, lo), hi)
    out = colorsys.hls_to_rgb(h, l, s)
    while luminance(out) < min_y and l < 0.8:  # deep blues and purples look dim at the same lightness
        l += 0.02
        out = colorsys.hls_to_rgb(h, l, s)
    return tuple(int(round(c * 255)) for c in out)


def pick(img):
    """(main, second) as RGB tuples, or (None, None) for a cover without colour."""
    small = img.convert("RGB").resize((64, 64), Image.BILINEAR)
    q = small.quantize(colors=16, method=Image.Quantize.MEDIANCUT)
    pal = q.getpalette()
    sw = []
    for count, idx in q.getcolors():
        rgb = tuple(pal[3 * idx:3 * idx + 3])
        h, l, s = colorsys.rgb_to_hls(*(c / 255 for c in rgb))
        sw.append((count, rgb, h, l, s))
    top = max(c for c, *_ in sw)

    def score(sw_, target_l, l_range, min_s=0.35):
        count, rgb, h, l, s = sw_
        if s < min_s or not (l_range[0] <= l <= l_range[1]):
            return -1
        return 0.24 * (1 - abs(s - 1)) + 0.52 * (1 - abs(l - target_l)) + 0.24 * count / top

    for target, rng in ((0.5, (0.3, 0.7)), (0.74, (0.55, 1.0)), (0.26, (0.0, 0.45))):  # vibrant, light, dark
        ranked = sorted((x for x in sw if score(x, target, rng) >= 0), key=lambda x: -score(x, target, rng))
        if ranked:
            break
    else:
        return None, None
    main = ranked[0]
    # the second: another hue, vivid (not a near-black background), common enough
    other = [x for x in sw if x[4] >= 0.3 and 0.2 <= x[3] <= 0.92 and min(abs(x[2] - main[2]), 1 - abs(x[2] - main[2])) >= 25 / 360]
    second = max(other, key=lambda x: 0.5 * x[4] + 0.3 * (1 - abs(x[3] - 0.5)) + 0.2 * x[0] / top) if other else main
    return glow(main[1]), glow(second[1], lo=0.42, hi=0.62, min_y=0.22)


def hexs(rgb):
    return "%02X%02X%02X" % rgb if rgb else "-"


def main():
    out = Path(sys.argv[1] if len(sys.argv) > 1 else "covers")
    out.mkdir(parents=True, exist_ok=True)
    for name, (title, make) in COVERS.items():
        img = make()
        img.save(out / f"{name}.png")
        a, b = pick(img)
        print(name, hexs(a), hexs(b), title)


if __name__ == "__main__":
    main()
