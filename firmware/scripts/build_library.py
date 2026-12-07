#!/usr/bin/env python3
"""Builds the Music Link app's Library: every item in firmware/library/library.json (a program
compiled for its board, or a show rendered and packed), plus the published list (library.json)
the app downloads. GitHub Actions publishes the output as the release "library" (see
.github/workflows/build.yml).

    python3 firmware/scripts/build_library.py --out DIR

Run firmware/scripts/ci-build.sh first: it installs the pinned core and libraries, and this
script uses its arduino-cli config (same environment variables: ARDUINO_CLI, MUSICLINK_CI_DIR).

Each program is built from a copy of its sketch whose config.h first includes the board's header
(pins) and sets LIBRARY_BUILD_ID ("<id>@<version>+<commit>"), which the program reports to the
phone (PROTOCOL.md §10.1) so the app can tell what is installed.

Each show (PROTOCOL.md §11) runs its render script, which writes JPEG frames, and packs them into a
.show file (tools/showfile.py) plus an animated WebP preview. That needs numpy and Pillow; shows
don't need arduino-cli (--shows-only builds just them).
"""
import argparse
import datetime
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
LIB_DIR = os.path.join(ROOT, "firmware", "MusicLink")
SRC = os.path.join(ROOT, "firmware", "library")
SCHEMA = 1
SHOW_STORE_BYTES = 1_433_600  # the C3's show store (default partition scheme, PROTOCOL.md §11.4)


def die(msg):
    print(f"build_library: {msg}", file=sys.stderr)
    sys.exit(1)


def commit():
    sha = os.environ.get("GITHUB_SHA")
    if not sha:
        try:
            sha = subprocess.check_output(["git", "-C", ROOT, "rev-parse", "HEAD"], text=True).strip()
        except (OSError, subprocess.CalledProcessError):
            sha = "0000000"
    return sha


def digest(path, algo):
    h = hashlib.new(algo)
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 16), b""):
            h.update(block)
    return h.hexdigest()


def check_item(item, boards):
    kind = item.get("kind")
    if kind not in ("program", "show"):
        die(f"item {item.get('id', '?')}: kind must be 'program' or 'show'")
    needed = ("sketch", "board") if kind == "program" else ("render",)
    for key in ("id", "kind", "name", "summary", "version") + needed:
        if not isinstance(item.get(key), str) or not item[key]:
            die(f"item {item.get('id', '?')}: '{key}' missing")
    if not re.fullmatch(r"[a-z0-9][a-z0-9-]{0,30}", item["id"]):  # a show id on the device: 1-31 of a-z 0-9 -
        die(f"item id '{item['id']}': use a-z, 0-9 and '-' (at most 31)")
    if not re.fullmatch(r"\d+\.\d+\.\d+", item["version"]):
        die(f"item {item['id']}: version must look like 1.2.0")
    if kind == "program" and item["board"] not in boards:
        die(f"item {item['id']}: unknown board '{item['board']}'")
    if kind == "show" and not (isinstance(item.get("frameMs"), int) and 20 <= item["frameMs"] <= 10000):
        die(f"item {item['id']}: frameMs must be 20..10000")


def build_item(cli, config, item, board, short, out_dir, work):
    sketch_src = os.path.join(LIB_DIR, item["sketch"])
    name = os.path.basename(sketch_src.rstrip("/"))
    if not os.path.isfile(os.path.join(sketch_src, name + ".ino")):
        die(f"item {item['id']}: no sketch at {item['sketch']}")
    with open(os.path.join(sketch_src, name + ".ino"), encoding="utf-8") as f:
        if f'"{item["version"]}"' not in f.read():
            die(f"item {item['id']}: version {item['version']} doesn't appear in {name}.ino (update one of them)")

    # A copy of the sketch: config.h starts with the board's pins and the build id.
    sketch = os.path.join(work, item["id"], name)
    shutil.copytree(sketch_src, sketch)
    build_id = f"{item['id']}@{item['version']}+{short}"
    with open(os.path.join(SRC, board["header"]), encoding="utf-8") as f:
        header = f.read()
    with open(os.path.join(sketch, "library_board.h"), "w", encoding="utf-8") as f:
        f.write(header)
        f.write(f'\n#define LIBRARY_BUILD_ID "{build_id}"\n')
    cfg = os.path.join(sketch, "config.h")
    with open(cfg, encoding="utf-8") as f:
        original = f.read()
    with open(cfg, "w", encoding="utf-8") as f:
        f.write('#include "library_board.h"  // added by build_library.py\n' + original)

    build_path = os.path.join(work, item["id"], "build")
    print(f"== {item['id']} {item['version']} for {item['board']} ({board['fqbn']})", flush=True)
    cmd = [cli, "--config-file", config, "compile", "--fqbn", board["fqbn"], "--library", LIB_DIR,
           "--warnings", "all", "--build-path", build_path, sketch]
    res = subprocess.run(cmd, text=True, capture_output=True)
    if res.returncode != 0:
        print(res.stdout[-6000:], res.stderr[-6000:], sep="\n")
        die(f"item {item['id']}: compile failed")
    for line in res.stdout.splitlines():
        if line.startswith(("Sketch uses", "Global variables")):
            print("   " + line)
    image = os.path.join(build_path, name + ".ino.bin")
    if not os.path.isfile(image):
        die(f"item {item['id']}: {image} wasn't built")

    # Each build its own name: the release swaps files one at a time, so with a fixed name an older
    # library.json could briefly point at a newer image (and its checksums wouldn't match).
    file_name = f"{item['id']}-{item['board']}-{short}.bin"
    shutil.copyfile(image, os.path.join(out_dir, file_name))
    entry = {
        "id": item["id"],
        "kind": item["kind"],
        "name": item["name"],
        "summary": item["summary"],
        "version": item["version"],
        "build": build_id,
        "board": item["board"],
        "boardName": board["name"],
        "file": file_name,
        "size": os.path.getsize(image),
        "md5": digest(image, "md5"),
        "sha256": digest(image, "sha256"),
    }
    preview = item.get("preview")
    if preview:
        src = os.path.join(SRC, preview)
        if not os.path.isfile(src):
            die(f"item {item['id']}: preview {preview} not found")
        ext = os.path.splitext(src)[1].lower()
        shutil.copyfile(src, os.path.join(out_dir, f"{item['id']}{ext}"))
        entry["preview"] = f"{item['id']}{ext}"
    return entry


def build_show(item, short, out_dir, work):
    """Renders the show's frames with its script, packs them (tools/showfile.py) and makes the preview."""
    sys.path.insert(0, os.path.join(ROOT, "tools"))
    import showfile  # noqa: E402 (tools/ isn't a package)
    try:
        from PIL import Image
    except ImportError:
        die("shows need Pillow and numpy: python3 -m pip install numpy pillow")

    script = os.path.join(SRC, item["render"])
    if not os.path.isfile(script):
        die(f"item {item['id']}: no render script at {item['render']}")
    frames_dir = os.path.join(work, item["id"], "frames")
    os.makedirs(frames_dir)
    print(f"== {item['id']} {item['version']} (show): rendering", flush=True)
    res = subprocess.run([sys.executable, script, frames_dir] + [str(a) for a in item.get("args", [])],
                         text=True, capture_output=True)
    if res.returncode != 0:
        print(res.stdout[-6000:], res.stderr[-6000:], sep="\n")
        die(f"item {item['id']}: render failed")
    names = sorted(n for n in os.listdir(frames_dir) if re.fullmatch(r"frame_\d+\.jpg", n))
    if not names:
        die(f"item {item['id']}: the render script wrote no frame_NNN.jpg")
    frames = []
    for n in names:
        with open(os.path.join(frames_dir, n), "rb") as f:
            frames.append(f.read())
    with Image.open(os.path.join(frames_dir, names[0])) as first:
        width, height = first.size
        if first.info.get("progressive") or first.info.get("progression"):
            die(f"item {item['id']}: frames must be baseline JPEGs (the device decodes nothing else)")
    for n in names:
        with Image.open(os.path.join(frames_dir, n)) as im:
            if im.size != (width, height):
                die(f"item {item['id']}: {n} is {im.size}, the first frame {width}x{height}")
    blob = showfile.pack(width, height, item["frameMs"], frames)
    showfile.parse(blob)  # the device's own checks
    if len(blob) > SHOW_STORE_BYTES:
        die(f"item {item['id']}: {len(blob)} bytes is more than the display's show store ({SHOW_STORE_BYTES})")

    build_id = f"{item['id']}@{item['version']}+{short}"
    file_name = f"{item['id']}-{short}.show"  # (a new name per build, as for programs)
    path = os.path.join(out_dir, file_name)
    with open(path, "wb") as f:
        f.write(blob)
    print(f"   {len(frames)} frames {width}x{height}, {item['frameMs']} ms each: {len(blob)} bytes", flush=True)

    # The card's preview: the show itself, as an animated WebP (the app animates it on Android 9+).
    preview = f"{item['id']}.webp"
    images = [Image.open(os.path.join(frames_dir, n)).convert("RGB") for n in names]
    images[0].save(os.path.join(out_dir, preview), save_all=True, append_images=images[1:],
                   duration=item["frameMs"], loop=0, quality=80, method=6)
    for im in images:
        im.close()
    return {
        "id": item["id"],
        "kind": "show",
        "name": item["name"],
        "summary": item["summary"],
        "version": item["version"],
        "build": build_id,
        "file": file_name,
        "size": len(blob),
        "md5": digest(path, "md5"),
        "sha256": digest(path, "sha256"),
        "preview": preview,
        "width": width,
        "height": height,
        "frames": len(frames),
        "frameMs": item["frameMs"],
    }


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--out", required=True, help="output directory (emptied first)")
    ap.add_argument("--shows-only", action="store_true", help="build only the shows (no arduino-cli needed)")
    args = ap.parse_args()

    cli = os.environ.get("ARDUINO_CLI", "arduino-cli")
    ci_dir = os.environ.get("MUSICLINK_CI_DIR", os.path.join(ROOT, "firmware", "build", "ci"))
    config = os.environ.get("ARDUINO_CLI_CONFIG", os.path.join(ci_dir, "arduino-cli.yaml"))
    if not args.shows_only:
        if not os.path.isfile(config):
            die(f"{config} not found: run firmware/scripts/ci-build.sh first")
        if shutil.which(cli) is None and not os.path.isfile(cli):
            die(f"arduino-cli not found ({cli})")

    with open(os.path.join(SRC, "library.json"), encoding="utf-8") as f:
        src = json.load(f)
    boards, items = src["boards"], src["items"]
    ids = [i.get("id") for i in items]
    if len(ids) != len(set(ids)):
        die("item ids must be unique")
    for item in items:
        check_item(item, boards)

    out_dir = os.path.abspath(args.out)
    shutil.rmtree(out_dir, ignore_errors=True)
    os.makedirs(out_dir)
    # The programs draw with the Inter font: its licence (SIL OFL) has to travel with every copy.
    shutil.copyfile(os.path.join(LIB_DIR, "src", "ui", "Inter-OFL.txt"), os.path.join(out_dir, "Inter-OFL.txt"))
    sha = commit()
    short = sha[:7]
    entries = []
    with tempfile.TemporaryDirectory(prefix="musiclink-library-") as work:
        for item in items:
            if item["kind"] == "show":
                entries.append(build_show(item, short, out_dir, work))
            elif not args.shows_only:
                entries.append(build_item(cli, config, item, boards[item["board"]], short, out_dir, work))

    published = {
        "schema": SCHEMA,
        "repo": os.environ.get("GITHUB_REPOSITORY", "havipatel/music-player"),
        "commit": sha,
        "builtAt": datetime.datetime.now(datetime.timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z"),
        "items": entries,
    }
    with open(os.path.join(out_dir, "library.json"), "w", encoding="utf-8") as f:
        json.dump(published, f, indent=2, ensure_ascii=False)
        f.write("\n")
    print(f"== {len(entries)} item(s) in {out_dir}")
    for name in sorted(os.listdir(out_dir)):
        print(f"   {name:40} {os.path.getsize(os.path.join(out_dir, name)):>9} bytes")


if __name__ == "__main__":
    main()
