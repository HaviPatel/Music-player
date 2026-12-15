"""Renders the app's real cover shader (android/.../res/raw/live_cover.agsl) with Skia, the engine
Android's RuntimeShader is built on, so a shader mistake shows up here instead of on the phone, and
makes a preview: each cover with its depth map moving for a few seconds at 120 BPM, the depth fading
in over the first second the way the app does when a map arrives.

usage: python preview.py <covers dir> <out.mp4> [names...]   (needs skia-python, numpy, Pillow, ffmpeg)
"""
import math
import subprocess
import sys
from pathlib import Path

import numpy as np
import skia
from PIL import Image

ROOT = Path(__file__).resolve().parents[2]
SHADER = ROOT / "android/app/src/main/res/raw/live_cover.agsl"
SIDE = 360          # drawn size of each cover in the preview
FPS = 30
SECONDS = 8
BPM = 120


def image(path, mode):
    img = Image.open(path).convert(mode)
    arr = np.asarray(img.convert("RGBA"))
    return skia.Image.fromarray(np.ascontiguousarray(arr), colorType=skia.kRGBA_8888_ColorType), img.size


def beat_pulse(t):
    """The app's beat pulse (LiveCoverBeat): quick rise, smooth fall, once per beat."""
    phase = (t * BPM / 60.0) % 1.0
    return (1.0 - phase) ** 3


def main():
    covers = Path(sys.argv[1])
    out = Path(sys.argv[2])
    names = sys.argv[3:] or ["landscape", "product", "graphic"]
    effect = skia.RuntimeEffect.MakeForShader(SHADER.read_text())
    if effect is None:
        sys.exit("shader didn't compile")
    print("shader compiled:", [u.name for u in effect.uniforms()], [c.name for c in effect.children()])
    inputs = []
    for n in names:
        cover, csize = image(covers / f"{n}.png", "RGB")
        depth, dsize = image(covers / f"{n}-depth.png", "L")
        inputs.append((cover, csize, depth, dsize))
    width = len(inputs) * SIDE + (len(inputs) + 1) * 12
    height = SIDE + 24
    frames_dir = out.parent / (out.stem + "-frames")
    frames_dir.mkdir(parents=True, exist_ok=True)
    for f in range(FPS * SECONDS):
        t = f / FPS
        surface = skia.Surface(width, height)
        canvas = surface.getCanvas()
        canvas.clear(skia.Color(18, 18, 20))
        for i, (cover, csize, depth, dsize) in enumerate(inputs):
            b = skia.RuntimeShaderBuilder(effect)
            b.setUniform("uSize", [SIDE, SIDE])
            b.setUniform("uCoverSize", [float(csize[0]), float(csize[1])])
            b.setUniform("uDepthSize", [float(dsize[0]), float(dsize[1])])
            b.setUniform("uCrop", [0.0, 0.0, 1.0, 1.0])
            b.setUniform("uTime", t + 3.0)
            b.setUniform("uBeat", beat_pulse(t))
            b.setUniform("uDepthMix", min(1.0, t / 1.0))
            b.setChild("uCover", cover.makeShader(skia.TileMode.kClamp, skia.TileMode.kClamp,
                                                  skia.SamplingOptions(skia.FilterMode.kLinear)))
            b.setChild("uDepth", depth.makeShader(skia.TileMode.kClamp, skia.TileMode.kClamp,
                                                  skia.SamplingOptions(skia.FilterMode.kLinear)))
            paint = skia.Paint(Shader=b.makeShader())
            x = 12 + i * (SIDE + 12)
            canvas.save()
            canvas.translate(x, 12)
            canvas.clipRRect(skia.RRect.MakeRectXY(skia.Rect.MakeWH(SIDE, SIDE), 14, 14), doAntiAlias=True)
            canvas.drawRect(skia.Rect.MakeWH(SIDE, SIDE), paint)
            canvas.restore()
        Image.fromarray(surface.makeImageSnapshot().toarray()[..., :3][..., ::-1]).save(frames_dir / f"{f:04d}.png")
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-framerate", str(FPS), "-i", str(frames_dir / "%04d.png"),
                    "-pix_fmt", "yuv420p", "-vf", "scale=trunc(iw/2)*2:trunc(ih/2)*2", str(out)], check=True)
    print(out)


if __name__ == "__main__":
    main()
