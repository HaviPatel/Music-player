#!/usr/bin/env python3
"""Preview: the eyes react to feelings in the lyrics, in English, Hinglish, Hindi and Urdu.

    python3 lyrics_eyes_demo.py RENDER_EYES OUTDIR [DEVANAGARI_TTF URDU_TTF]

Each line (made up for the preview) goes through lyrics_mood.py; when it has a feeling, the eyes
(the real engine, MusicDirector.cue) show it for the line, then go back to grooving. Left: the line
in its own script, what the display shows today (the app's romanization), and what was found.
Writes OUTDIR/eyes-lyrics.mp4 and eyes-lyrics-sheet.png. Needs Pillow (with raqm), NumPy, ffmpeg.
"""
import subprocess
import sys
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFont

import lyrics_mood

W, H, FPS, K = 240, 320, 60, 2
INTER = "/usr/share/fonts/opentype/inter/Inter-SemiBold.otf"
INTER_B = "/usr/share/fonts/opentype/inter/Inter-Bold.otf"
SCENE_S, INTRO_S, BPM = 3.6, 2.0, 100

# (language, the line, what the display shows today: the app's ICU romanization, run on these lines)
LINES = [
    ("English", "Dancing all night under the city lights", None),
    ("Hinglish", "Pyaaar ki baarish mein bheeg jaayein hum", None),
    ("Hindi", "सितारों से आगे चमकती ये रात", "sitaron se age camakati ye rat"),
    ("Urdu", "تیری جدائی میں دل روئے", "tyry jdayy my dl rwyai"),
    ("Hinglish", "Naacho saare milke aaj", None),
    ("Hindi", "टूटा दिल फिर भी मुस्कुराए", "tuta dil phir bhi muskura'e"),
    ("Hinglish", "Dil mein hai tu", None),
    ("Urdu", "عشق میں ڈوبا یہ دیوانہ", "shq my dwba yh dywanh"),
    ("Hinglish", "Pagal sa dil yeh mera", None),
    ("English", "I keep the tears inside when you walk away", None),
    ("Hinglish", "Neend na aaye saari raat", None),
]
NOTES = {
    "टूटा दिल फिर भी मुस्कुराए": "\"broken heart\" is a phrase: it beats the smile",
    "Dil mein hai tu": "\"dil\" alone is a weak word: no reaction",
    "Neend na aaye saari raat": "a miss: it means \"I can't sleep\" (word lists don't get \"na\")",
    "تیری جدائی میں دل روئے": "today's Urdu romanization is unreadable (see the lyrics ideas)",
}


def font(path, size, raqm=False):
    return ImageFont.truetype(path, size, layout_engine=ImageFont.Layout.RAQM if raqm else ImageFont.Layout.BASIC)


def wrap(d, text, f, width, direction=None):
    words, rows, cur = text.split(), [], ""
    for w in words:
        t = (cur + " " + w).strip()
        if cur and d.textlength(t, font=f, direction=direction) > width:
            rows.append(cur)
            cur = w
        else:
            cur = t
    if cur:
        rows.append(cur)
    return rows


def main():
    exe, out = sys.argv[1], Path(sys.argv[2])
    dev_ttf = sys.argv[3] if len(sys.argv) > 3 else None
    urdu_ttf = sys.argv[4] if len(sys.argv) > 4 else None
    out.mkdir(parents=True, exist_ok=True)

    lines, starts, results = [f"0 song 7001 {BPM}"], [], []
    t = INTRO_S
    for lang, text, shown in LINES:
        m, score, found = lyrics_mood.mood(text)
        eyes = lyrics_mood.EYES.get(m)
        results.append((m, eyes, found))
        if eyes:
            lines.append(f"{t + 0.25:.3f} cue {eyes} {SCENE_S - 0.6:.2f}")
        starts.append(t)
        t += SCENE_S
    lines.append(f"{t:.3f} end")
    script = out / "lyrics-script.txt"
    script.write_text("\n".join(lines) + "\n")

    VW, VH = (240 + W) * K, (H + 8) * K
    small, label, big = font(INTER, 12 * K), font(INTER_B, 13 * K), font(INTER_B, 19 * K)
    big_dev = font(dev_ttf, 20 * K, True) if dev_ttf else big
    big_urdu = font(urdu_ttf, 19 * K, True) if urdu_ttf else big
    small_dev = font(dev_ttf, 13 * K, True) if dev_ttf else small
    small_urdu = font(urdu_ttf, 12 * K, True) if urdu_ttf else small
    panels = []
    intro = Image.new("RGB", (VW, VH), (16, 16, 18))
    di = ImageDraw.Draw(intro)
    di.text((16 * K, 120 * K), "A song plays (100 BPM):", font=label, fill=(230, 230, 230))
    di.text((16 * K, 140 * K), "the eyes groove, and react", font=small, fill=(170, 170, 170))
    di.text((16 * K, 156 * K), "to feelings in the lyrics", font=small, fill=(170, 170, 170))
    for (lang, text, shown), (m, eyes, found) in zip(LINES, results):
        p = Image.new("RGB", (VW, VH), (16, 16, 18))
        d = ImageDraw.Draw(p)
        d.text((16 * K, 14 * K), lang, font=label, fill=(140, 200, 255))
        rtl = lang == "Urdu"
        f = big_urdu if rtl else (big_dev if lang == "Hindi" else big)
        y = (46 if rtl else 40) * K
        for row in wrap(d, text, f, 208 * K, "rtl" if rtl else None):
            if rtl:
                d.text((224 * K, y), row, font=f, fill=(255, 255, 255), anchor="ra", direction="rtl")
            else:
                d.text((16 * K, y), row, font=f, fill=(255, 255, 255))
            y += (46 if rtl else 28) * K
        y += (14 if rtl else 6) * K
        if shown:
            d.text((16 * K, y), "the display shows today:", font=small, fill=(130, 130, 130))
            d.text((16 * K, y + 16 * K), shown, font=small, fill=(200, 200, 200))
            y += 40 * K
        d.text((16 * K, y), "found:", font=small, fill=(130, 130, 130))
        y += 17 * K
        if not found:
            d.text((16 * K, y), "nothing", font=small, fill=(200, 200, 200))
            y += 17 * K
        for word, mood in found:
            weak = word.endswith(" (weak)")
            w0 = word[:-7] if weak else word
            is_dev, is_ar = lyrics_mood.DEV.search(w0), lyrics_mood.ARAB.search(w0)
            wf = small_dev if is_dev else (small_urdu if is_ar else small)
            d.text((16 * K, y - (6 * K if is_ar else 0)), w0, font=wf, fill=(220, 220, 220), direction="rtl" if is_ar else None)
            x = 16 * K + d.textlength(w0, font=wf, direction="rtl" if is_ar else None)
            d.text((x, y), ("  (weak)" if weak else "") + f"  →  {mood}", font=small, fill=(220, 220, 220))
            y += (22 if is_ar else 18) * K
        y += 4 * K
        d.text((16 * K, y), f"eyes: {eyes.lower() if eyes else 'keep grooving'}", font=label,
               fill=(255, 210, 120) if eyes else (170, 170, 170))
        note = NOTES.get(text)
        if note:
            for i, row in enumerate(wrap(d, note, small, 212 * K)):
                d.text((16 * K, (H - 46) * K + i * 16 * K), row, font=small, fill=(255, 150, 150))
        panels.append(np.asarray(p).copy())

    proc = subprocess.Popen([exe, str(W), str(H), str(FPS), "script", str(script)], stdout=subprocess.PIPE,
                            stderr=open(out / "stats-lyrics.txt", "w"))
    enc = subprocess.Popen(["ffmpeg", "-loglevel", "error", "-y", "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{VW}x{VH}",
                            "-r", str(FPS), "-i", "-", "-c:v", "libx264", "-preset", "medium", "-crf", "17", "-pix_fmt",
                            "yuv420p", "-movflags", "+faststart", str(out / "eyes-lyrics.mp4")], stdin=subprocess.PIPE)
    intro_np = np.asarray(intro).copy()
    n, stills = 0, {}
    while True:
        buf = proc.stdout.read(W * H * 3)
        if len(buf) < W * H * 3:
            break
        ts = n / FPS
        idx = max([i for i, s in enumerate(starts) if s <= ts + 1e-6], default=-1)
        frame = (panels[idx] if idx >= 0 else intro_np).copy()
        frame[4 * K:(4 + H) * K, 240 * K:(240 + W) * K] = np.frombuffer(buf, np.uint8).reshape(H, W, 3).repeat(K, 0).repeat(K, 1)
        enc.stdin.write(frame.tobytes())
        if idx >= 0 and abs(ts - (starts[idx] + 1.6)) < 0.5 / FPS:
            stills[idx] = frame
        n += 1
    enc.stdin.close()
    enc.wait()
    proc.wait()
    thumbs = [Image.fromarray(stills[i]).resize((VW // 2, VH // 2), Image.LANCZOS) for i in sorted(stills)]
    cols = 4
    sheet = Image.new("RGB", (cols * VW // 2, ((len(thumbs) + cols - 1) // cols) * VH // 2), (0, 0, 0))
    for i, th in enumerate(thumbs):
        sheet.paste(th, ((i % cols) * VW // 2, (i // cols) * VH // 2))
    sheet.save(out / "eyes-lyrics-sheet.png")
    print(f"{n} frames -> {out / 'eyes-lyrics.mp4'}")


if __name__ == "__main__":
    main()
