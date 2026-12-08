#!/usr/bin/env python3
"""Puts render_lyrics' frames into a labelled side-by-side video with a "screen link busy" meter.

    render_lyrics costs.txt | python3 compose.py costs.txt OUT.mp4 [sheet.png]
"""
import subprocess
import sys

import numpy as np
from PIL import Image, ImageDraw, ImageFont

W, H, FPS, K = 480, 320, 60, 2
FONT = "/usr/share/fonts/opentype/inter/Inter-SemiBold.otf"
FONT_B = "/usr/share/fonts/opentype/inter/Inter-Bold.otf"
TOP, BOTTOM = 48, 26  # (at 1x)
CAPTIONS = [  # (from s, text)
    (0.0, "Before the singing: three dots fill up, pulsing on the beat"),
    (4.0, "Karaoke wipe + soft glow on the sung word; sparkles from \"taare\""),
    (7.6, "Hearts rise from \"pyaar\"; the next line waits at the bottom"),
    (11.2, "Music notes from \"Dancing\"; the sung word bounces on the beat"),
    (14.4, "Instrumental gap: the dots fill across it, so you see when singing returns"),
    (18.8, "Drops fall from \"aansu\""),
    (22.4, "Today: grey on black. V2: the cover's colours, behind and in the words"),
    (28.4, "A new song: the colours change with its cover"),
]


def main():
    costs = np.loadtxt(sys.argv[1])
    out, sheet_path = sys.argv[2], (sys.argv[3] if len(sys.argv) > 3 else None)
    ms = costs[:, :2] * 16 / 27e6 * 1000  # SPI time at 27 MHz for each frame (today, v2)
    VW, VH = W * K, (TOP + H + BOTTOM) * K
    fl, fs = ImageFont.truetype(FONT_B, 14 * K), ImageFont.truetype(FONT, 11 * K)
    enc = subprocess.Popen(["ffmpeg", "-loglevel", "error", "-y", "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{VW}x{VH}",
                            "-r", str(FPS), "-i", "-", "-c:v", "libx264", "-preset", "medium", "-crf", "17", "-pix_fmt",
                            "yuv420p", "-movflags", "+faststart", out], stdin=subprocess.PIPE)
    n, stills = 0, []
    fsz = W * H * 3
    while True:
        buf = sys.stdin.buffer.read(fsz)
        if len(buf) < fsz:
            break
        img = Image.new("RGB", (VW, VH), (14, 14, 16))
        frame = Image.fromarray(np.frombuffer(buf, np.uint8).reshape(H, W, 3)).resize((W * K, H * K), Image.NEAREST)
        img.paste(frame, (0, TOP * K))
        d = ImageDraw.Draw(img)
        a = max(0, n - 29)
        busy = ms[a:n + 1].sum(axis=0) / ((n + 1 - a) * 1000 / FPS) * 100  # last half second
        for side, (label, pct) in enumerate((("Today", busy[0]), ("Lyrics v2 (prototype)", busy[1]))):
            x0 = side * 240 * K
            d.text((x0 + 10 * K, 5 * K), label, font=fl, fill=(240, 240, 240))
            d.rectangle((x0 + 10 * K, 27 * K, x0 + 160 * K, 37 * K), fill=(40, 40, 44))
            fill = (90, 200, 120) if pct < 60 else ((230, 190, 70) if pct < 90 else (230, 90, 80))
            d.rectangle((x0 + 10 * K, 27 * K, x0 + 10 * K + int(150 * K * min(pct, 100) / 100), 37 * K), fill=fill)
            d.text((x0 + 166 * K, 25 * K), f"{pct:3.0f}% busy", font=fs, fill=(200, 200, 200))
        t = n / FPS
        cap = [c for at, c in CAPTIONS if at <= t][-1]
        tw = d.textlength(cap, font=fs)
        d.text(((VW - tw) / 2, (TOP + H + 7) * K), cap, font=fs, fill=(255, 255, 255))
        d.line((240 * K, TOP * K, 240 * K, (TOP + H) * K), fill=(14, 14, 16), width=2 * K)
        enc.stdin.write(img.tobytes())
        if sheet_path and n in (int(5.6 * FPS), int(9.0 * FPS), int(12.0 * FPS), int(17.0 * FPS), int(19.6 * FPS), int(31.0 * FPS)):
            stills.append(img.resize((VW // 2, VH // 2), Image.LANCZOS))
        n += 1
    enc.stdin.close()
    enc.wait()
    if sheet_path and stills:
        sheet = Image.new("RGB", (3 * VW // 2, 2 * VH // 2), (0, 0, 0))
        for i, s in enumerate(stills):
            sheet.paste(s, ((i % 3) * VW // 2, (i // 3) * VH // 2))
        sheet.save(sheet_path)
    print(f"{n} frames -> {out}")


if __name__ == "__main__":
    main()
