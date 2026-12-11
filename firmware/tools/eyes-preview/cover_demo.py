#!/usr/bin/env python3
"""Preview: the eyes take their colour from the album cover (idea 3, "the cover's colour").

    python3 cover_demo.py RENDER_EYES OUTDIR      (RENDER_EYES: the built render_eyes binary)

Writes OUTDIR/eyes-cover.mp4 (60 fps): the cover (made up, see covers.py) and the colour the phone
would pick on the left, the real eyes engine (Eyes.h, Face::setTint) on the right.
Needs Pillow, NumPy and ffmpeg.
"""
import subprocess
import sys
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFont

import covers

W, H, FPS, K = 240, 320, 60, 2  # display size, frames a second, video scale
FONT = "/usr/share/fonts/opentype/inter/Inter-SemiBold.otf"
FONT_B = "/usr/share/fonts/opentype/inter/Inter-Bold.otf"

# (seconds, cover, tint mode, what happens, caption)
SCENES = [
    (5.0, "golden", "always", "song 101 118", "The eyes take the cover's colour"),
    (5.0, "neon", "always", "song 102 124", "Each new song: surprised, then its colour"),
    (5.0, "forest", "always", "song 103 96", "Bottom of the eyes: the cover's second colour"),
    (5.0, "ocean", "always", "song 104 110", "Music notes in a lighter shade"),
    (5.0, "red", "always", "song 105 128", ""),
    (4.5, "pastel", "always", "song 106 100", "Pale covers are brightened so they glow"),
    (4.5, "mono", "off", "song 107 104", "No colour in the cover: the eyes stay cyan"),
    (2.6, "golden", "always", "mood Love", "Cover colour in every mood: love"),
    (2.6, "golden", "always", "mood Sad", "Cover colour in every mood: sad"),
    (2.6, "golden", "always", "mood Angry", "Cover colour in every mood: angry"),
    (2.6, "golden", "calm", "mood Love", "Feelings keep their own colour: love"),
    (2.6, "golden", "calm", "mood Sad", "Feelings keep their own colour: sad"),
    (2.6, "golden", "calm", "mood Angry", "Feelings keep their own colour: angry"),
    (3.0, "golden", "calm", "mood auto", "...and back to the music in the cover's colour"),
]


def main():
    exe, out = sys.argv[1], Path(sys.argv[2])
    out.mkdir(parents=True, exist_ok=True)
    art, colours, titles = {}, {}, {}
    for name, (title, make) in covers.COVERS.items():
        img = make()
        art[name] = img.resize((200 * K, 200 * K), Image.LANCZOS)
        colours[name] = covers.pick(img)
        titles[name] = title

    # the eyes' script
    lines, t, starts = [], 0.0, []
    for dur, cov, mode, what, _ in SCENES:
        a, b = colours[cov]
        if a is None or mode == "off":
            lines.append(f"{t:.3f} tint 3FE0FF 3FE0FF off")
        else:
            lines.append(f"{t:.3f} tint {covers.hexs(a)} {covers.hexs(b)} {mode}")
        lines.append(f"{t:.3f} {what}")
        starts.append(t)
        t += dur
    lines.append(f"{t:.3f} end")
    total = t
    script = out / "cover-script.txt"
    script.write_text("\n".join(lines) + "\n")

    # the left panel and caption for each scene, drawn once
    fs, fb = ImageFont.truetype(FONT, 13 * K), ImageFont.truetype(FONT_B, 15 * K)
    VW, VH = (W + 240) * K, (H + 44) * K
    panels = []
    for dur, cov, mode, what, cap in SCENES:
        p = Image.new("RGB", (VW, VH), (16, 16, 18))
        p.paste(art[cov], (20 * K, 34 * K))
        d = ImageDraw.Draw(p)
        d.text((20 * K, 12 * K), titles[cov], font=fb, fill=(240, 240, 240))
        a, b = colours[cov]
        if a is None or mode == "off":
            d.text((20 * K, 244 * K), "no colour: own cyan", font=fs, fill=(170, 170, 170))
            a = b = (63, 224, 255)
        else:
            d.text((20 * K, 244 * K), "eye colours picked:", font=fs, fill=(170, 170, 170))
        d.rounded_rectangle((20 * K, 264 * K, 104 * K, 300 * K), radius=6 * K, fill=a)
        d.rounded_rectangle((116 * K, 264 * K, 200 * K, 300 * K), radius=6 * K, fill=b)
        if cap:
            tw = d.textlength(cap, font=fs)
            d.text(((VW - tw) / 2, (H + 14) * K), cap, font=fs, fill=(255, 255, 255))
        panels.append(np.asarray(p).copy())

    proc = subprocess.Popen([exe, str(W), str(H), str(FPS), "script", str(script)], stdout=subprocess.PIPE,
                            stderr=open(out / "stats-cover.txt", "w"))
    enc = subprocess.Popen(["ffmpeg", "-loglevel", "error", "-y", "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{VW}x{VH}",
                            "-r", str(FPS), "-i", "-", "-c:v", "libx264", "-preset", "medium", "-crf", "17", "-pix_fmt",
                            "yuv420p", "-movflags", "+faststart", str(out / "eyes-cover.mp4")], stdin=subprocess.PIPE)
    n = 0
    frame_bytes = W * H * 3
    stills = {}
    while True:
        buf = proc.stdout.read(frame_bytes)
        if len(buf) < frame_bytes:
            break
        tsec = n / FPS
        scene = max(i for i, s in enumerate(starts) if s <= tsec + 1e-6)
        eyes = np.frombuffer(buf, np.uint8).reshape(H, W, 3).repeat(K, 0).repeat(K, 1)
        frame = panels[scene].copy()
        frame[0:H * K, 240 * K:(240 + W) * K] = eyes
        enc.stdin.write(frame.tobytes())
        if abs(tsec - (starts[scene] + SCENES[scene][0] * 0.8)) < 0.5 / FPS:
            stills[scene] = frame
        n += 1
    enc.stdin.close()
    enc.wait()
    proc.wait()
    # a sheet of stills: one per scene
    pick = [stills[i] for i in sorted(stills)]
    if pick:
        thumbs = [Image.fromarray(f).resize((VW // 2, VH // 2), Image.LANCZOS) for f in pick]
        cols = 4
        rows = (len(thumbs) + cols - 1) // cols
        sheet = Image.new("RGB", (cols * VW // 2, rows * VH // 2), (0, 0, 0))
        for i, th in enumerate(thumbs):
            sheet.paste(th, ((i % cols) * VW // 2, (i // cols) * VH // 2))
        sheet.save(out / "eyes-cover-sheet.png")
    print(f"{n} frames ({total:.1f} s) -> {out / 'eyes-cover.mp4'}")


if __name__ == "__main__":
    main()
