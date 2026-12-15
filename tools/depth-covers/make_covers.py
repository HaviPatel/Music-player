"""Test covers for tools/depth-covers (drawn here: no real album art in the repo).

  landscape  layered hills, a sun and a title: the kind of picture depth works best on
  product    the Pocket Pro render on a coloured backdrop with a title (3D renders are common covers)
  graphic    flat shapes and big lettering: the worst case, where depth can make text wobble

usage: python make_covers.py <outdir>
"""
import math
import sys
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = Path(__file__).resolve().parents[2]
SIDE = 1024
BOLD = "/usr/share/fonts/opentype/inter/Inter-Bold.otf"
BLACK = "/usr/share/fonts/opentype/inter/Inter-Black.otf"


def font(path, size):
    try:
        return ImageFont.truetype(path, size)
    except OSError:
        return ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf", size)


def landscape():
    y = np.linspace(0, 1, SIDE)[:, None]
    sky = np.concatenate([np.broadcast_to(c, (SIDE, SIDE, 1)) for c in (
        40 + 180 * y, 30 + 90 * y, 90 + 60 * (1 - y))], axis=2)
    img = Image.fromarray(np.clip(sky, 0, 255).astype(np.uint8))
    d = ImageDraw.Draw(img)
    d.ellipse((600, 250, 820, 470), fill=(255, 214, 150))
    xs = np.arange(SIDE)
    layers = [(0.55, (120, 70, 110), 40, 0.006), (0.66, (80, 45, 85), 55, 0.009),
              (0.78, (45, 25, 55), 70, 0.004), (0.9, (20, 12, 28), 45, 0.012)]
    for base, col, amp, freq in layers:
        top = base * SIDE + amp * np.sin(xs * freq * math.pi) + amp * 0.5 * np.sin(xs * freq * 2.7 + 1)
        d.polygon([(0, SIDE)] + [(int(x), int(t)) for x, t in zip(xs[::8], top[::8])] + [(SIDE, SIDE)], fill=col)
    # a lone tree in front
    d.rectangle((200, 700, 214, 930), fill=(10, 6, 14))
    d.ellipse((140, 600, 275, 760), fill=(10, 6, 14))
    d.text((70, 70), "NIGHT DRIVE", font=font(BLACK, 110), fill=(255, 240, 230))
    return img


def product():
    img = Image.new("RGB", (SIDE, SIDE), (232, 92, 70))
    d = ImageDraw.Draw(img)
    for r in range(900, 0, -60):
        c = 232 - (900 - r) // 12
        d.ellipse((512 - r, 560 - r, 512 + r, 560 + r), fill=(c, 92 - (900 - r) // 30, 70))
    render = Image.open(ROOT / "hardware/pocket/MusicLink_Pocket_Pro_preview.png").convert("RGBA")
    w, h = render.size
    s = min(w, h)
    render = render.crop(((w - s) // 2, (h - s) // 2, (w + s) // 2, (h + s) // 2)).resize((760, 760))
    # drop the render's own background (near-white) so the device sits on the backdrop
    a = np.asarray(render).copy()
    bg = (a[..., :3].astype(int).min(axis=2) > 225)
    a[bg, 3] = 0
    render = Image.fromarray(a).filter(ImageFilter.SMOOTH)
    shadow = Image.new("RGBA", (SIDE, SIDE), (0, 0, 0, 0))
    ImageDraw.Draw(shadow).ellipse((250, 820, 780, 900), fill=(60, 20, 10, 140))
    img = Image.alpha_composite(img.convert("RGBA"), shadow.filter(ImageFilter.GaussianBlur(25)))
    img.alpha_composite(render, (132, 170))
    ImageDraw.Draw(img).text((60, 50), "pocket", font=font(BOLD, 120), fill=(255, 245, 235, 255))
    return img.convert("RGB")


def graphic():
    img = Image.new("RGB", (SIDE, SIDE), (245, 238, 225))
    d = ImageDraw.Draw(img)
    d.ellipse((180, 260, 840, 920), fill=(30, 60, 160))
    d.rectangle((0, 600, SIDE, 640), fill=(230, 60, 40))
    for i in range(6):
        d.line((100 + i * 30, 120, 900, 120 + i * 30), fill=(20, 20, 20), width=6)
    f = font(BLACK, 200)
    d.text((70, 380), "SOLAR", font=f, fill=(250, 240, 220))
    d.text((70, 830), "the 5th album", font=font(BOLD, 70), fill=(20, 20, 20))
    return img


def main():
    out = Path(sys.argv[1])
    out.mkdir(parents=True, exist_ok=True)
    for name, make in (("landscape", landscape), ("product", product), ("graphic", graphic)):
        make().save(out / f"{name}.png")
        print(out / f"{name}.png")


if __name__ == "__main__":
    main()
