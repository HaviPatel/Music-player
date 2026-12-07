#!/usr/bin/env python3
"""Builds the Music Link app's Library: every item in firmware/library/library.json, compiled for its
board, plus the published list (library.json) the app downloads. GitHub Actions publishes the
output as the release "library" (see .github/workflows/build.yml).

    python3 firmware/scripts/build_library.py --out DIR

Run firmware/scripts/ci-build.sh first: it installs the pinned core and libraries, and this
script uses its arduino-cli config (same environment variables: ARDUINO_CLI, MUSICLINK_CI_DIR).

Each item is built from a copy of its sketch whose config.h first includes the board's header
(pins) and sets LIBRARY_BUILD_ID ("<id>@<version>+<commit>"), which the program reports to the
phone (PROTOCOL.md §10.1) so the app can tell what is installed.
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
    for key in ("id", "kind", "name", "summary", "version", "sketch", "board"):
        if not isinstance(item.get(key), str) or not item[key]:
            die(f"item {item.get('id', '?')}: '{key}' missing")
    if not re.fullmatch(r"[a-z0-9][a-z0-9-]{0,31}", item["id"]):
        die(f"item id '{item['id']}': use a-z, 0-9 and '-'")
    if not re.fullmatch(r"\d+\.\d+\.\d+", item["version"]):
        die(f"item {item['id']}: version must look like 1.2.0")
    if item["kind"] != "program":
        die(f"item {item['id']}: only kind 'program' exists so far")
    if item["board"] not in boards:
        die(f"item {item['id']}: unknown board '{item['board']}'")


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


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--out", required=True, help="output directory (emptied first)")
    args = ap.parse_args()

    cli = os.environ.get("ARDUINO_CLI", "arduino-cli")
    ci_dir = os.environ.get("MUSICLINK_CI_DIR", os.path.join(ROOT, "firmware", "build", "ci"))
    config = os.environ.get("ARDUINO_CLI_CONFIG", os.path.join(ci_dir, "arduino-cli.yaml"))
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
