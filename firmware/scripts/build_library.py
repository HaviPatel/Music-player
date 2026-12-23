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
import urllib.request

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
LIB_DIR = os.path.join(ROOT, "firmware", "MusicLink")
SRC = os.path.join(ROOT, "firmware", "library")
SCHEMA = 1
SHOW_STORE_BYTES = 1_433_600  # the C3's show store (default partition scheme, PROTOCOL.md §11.4)
MAX_OLDER = 3  # unpinned earlier versions kept per program (pinned ones always stay) (docs/LIBRARY-ROLLBACK.md)
OLDER_KEYS = ("version", "build", "file", "size", "md5", "sha256")
VERSION_RE = r"\d+\.\d+\.\d+"
FILE_RE = r"[A-Za-z0-9][A-Za-z0-9._-]{0,99}"  # what the app accepts as a file name
MAX_PROGRAM_BYTES = 4 * 1024 * 1024


class BuildFailed(Exception):
    pass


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
    # Earlier versions (programs only): "broken" versions are never offered again, "keep" pins a
    # version to the commit it is rebuilt from when the published history doesn't have it.
    broken = item.get("broken", [])
    if not (isinstance(broken, list) and all(isinstance(v, str) and re.fullmatch(VERSION_RE, v) for v in broken)):
        die(f"item {item['id']}: 'broken' must be a list of versions like \"1.6.0\"")
    keep = item.get("keep", [])
    if not isinstance(keep, list):
        die(f"item {item['id']}: 'keep' must be a list")
    for pin in keep:
        ok = (isinstance(pin, dict) and isinstance(pin.get("version"), str) and re.fullmatch(VERSION_RE, pin["version"])
              and isinstance(pin.get("commit"), str) and re.fullmatch(r"[0-9a-f]{7,40}", pin["commit"]))
        if not ok:
            die(f"item {item['id']}: each 'keep' entry needs \"version\" (1.2.0) and \"commit\" (a hex SHA)")
    if (broken or keep) and kind != "program":
        die(f"item {item['id']}: 'broken' and 'keep' are for programs")
    # "defines" (programs only): extra #defines for this item's build, so one sketch can make two
    # Library programs (Music player, and Music player + Picture with LIBRARY_PICTURE_MODE).
    defines = item.get("defines", {})
    if not (isinstance(defines, dict) and all(isinstance(k, str) and re.fullmatch(r"LIBRARY_[A-Z0-9_]{1,40}", k)
                                              and isinstance(v, str) and re.fullmatch(r"[A-Za-z0-9_]{1,40}", v)
                                              for k, v in defines.items())):
        die(f"item {item['id']}: 'defines' must map LIBRARY_NAMES to plain values like \"1\"")
    if defines and kind != "program":
        die(f"item {item['id']}: 'defines' are for programs")


def build_item(cli, config, item, board, short, out_dir, work, root=ROOT):
    """Compiles a program. [root] is the source tree: this checkout, or an earlier commit's (a pinned
    earlier version, see keep_older)."""
    lib_dir = os.path.join(root, "firmware", "MusicLink")
    src_dir = os.path.join(root, "firmware", "library")
    sketch_src = os.path.join(lib_dir, item["sketch"])
    name = os.path.basename(sketch_src.rstrip("/"))
    if not os.path.isfile(os.path.join(sketch_src, name + ".ino")):
        raise BuildFailed(f"item {item['id']}: no sketch at {item['sketch']}")
    with open(os.path.join(sketch_src, name + ".ino"), encoding="utf-8") as f:
        if f'"{item["version"]}"' not in f.read():
            raise BuildFailed(f"item {item['id']}: version {item['version']} doesn't appear in {name}.ino (update one of them)")

    # A copy of the sketch: config.h starts with the board's pins and the build id.
    sketch = os.path.join(work, f"{item['id']}-{item['version']}-{short}", name)
    shutil.copytree(sketch_src, sketch)
    build_id = f"{item['id']}@{item['version']}+{short}"
    with open(os.path.join(src_dir, board["header"]), encoding="utf-8") as f:
        header = f.read()
    with open(os.path.join(sketch, "library_board.h"), "w", encoding="utf-8") as f:
        f.write(header)
        f.write(f'\n#define LIBRARY_BUILD_ID "{build_id}"\n')
        for key, value in item.get("defines", {}).items():
            f.write(f"#define {key} {value}\n")
    cfg = os.path.join(sketch, "config.h")
    with open(cfg, encoding="utf-8") as f:
        original = f.read()
    with open(cfg, "w", encoding="utf-8") as f:
        f.write('#include "library_board.h"  // added by build_library.py\n' + original)

    build_path = os.path.join(os.path.dirname(sketch), "build")
    print(f"== {item['id']} {item['version']} for {item['board']} ({board['fqbn']})", flush=True)
    cmd = [cli, "--config-file", config, "compile", "--fqbn", board["fqbn"], "--library", lib_dir,
           "--warnings", "all", "--build-path", build_path, sketch]
    res = subprocess.run(cmd, text=True, capture_output=True)
    if res.returncode != 0:
        print(res.stdout[-6000:], res.stderr[-6000:], sep="\n")
        raise BuildFailed(f"item {item['id']}: compile failed")
    for line in res.stdout.splitlines():
        if line.startswith(("Sketch uses", "Global variables")):
            print("   " + line)
    image = os.path.join(build_path, name + ".ino.bin")
    if not os.path.isfile(image):
        raise BuildFailed(f"item {item['id']}: {image} wasn't built")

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
    if preview and root == ROOT:
        src = os.path.join(SRC, preview)
        if not os.path.isfile(src):
            raise BuildFailed(f"item {item['id']}: preview {preview} not found")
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
            if im.mode != "RGB":  # JPEGDEC's RGB8888 output turns 1-channel JPEGs into stripes
                die(f"item {item['id']}: {n} is a {im.mode} JPEG; save frames as RGB (the device draws grey ones wrong)")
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


# ---- earlier versions (docs/LIBRARY-ROLLBACK.md) -------------------------------------------------

def version_key(version):
    return tuple(int(x) for x in version.split("."))


def is_url(text):
    return re.match(r"https?://", text or "") is not None


def http_get(url, max_bytes):
    req = urllib.request.Request(url, headers={"User-Agent": "musiclink-build-library", "Cache-Control": "no-cache"})
    with urllib.request.urlopen(req, timeout=120) as res:
        data = res.read(max_bytes + 1)
    if len(data) > max_bytes:
        raise OSError(f"{url}: more than {max_bytes} bytes")
    return data


def load_previous(source):
    """The list published now (a URL or a file) and where its files are; (None, None) if none."""
    if not source:
        return None, None
    try:
        if is_url(source):
            data, base = http_get(source, 1 << 20), source.rsplit("/", 1)[0]
        else:
            with open(source, "rb") as f:
                data = f.read()
            base = os.path.dirname(os.path.abspath(source))
        published = json.loads(data)
        if not isinstance(published, dict) or not isinstance(published.get("items"), list):
            raise ValueError("not a Library list")
    except (OSError, ValueError) as e:  # (urllib's errors are OSErrors)
        print(f"   (no earlier list from {source}: {e}; earlier versions come only from 'keep')", flush=True)
        return None, None
    return published, base


def carry_forward(entry, base, out_dir):
    """Copies a published build's file into the output again, checked. Returns its 'older' entry or None."""
    if not all(key in entry for key in OLDER_KEYS):
        return None
    name, size = entry["file"], entry["size"]
    if not (isinstance(name, str) and re.fullmatch(FILE_RE, name) and isinstance(size, int) and 0 < size <= MAX_PROGRAM_BYTES):
        return None
    dest = os.path.join(out_dir, name)
    if os.path.exists(dest):
        return None
    try:
        if is_url(base):
            data = http_get(f"{base}/{name}", size)
        else:
            with open(os.path.join(base, name), "rb") as f:
                data = f.read()
    except OSError as e:
        print(f"   (couldn't keep {entry.get('build')}: {e})", flush=True)
        return None
    if (len(data) != size or hashlib.sha256(data).hexdigest() != entry["sha256"]
            or hashlib.md5(data).hexdigest() != entry["md5"]):
        print(f"   (couldn't keep {entry.get('build')}: the file doesn't match its checksums)", flush=True)
        return None
    with open(dest, "wb") as f:
        f.write(data)
    return {key: entry[key] for key in OLDER_KEYS}


def git(*args, check=True):
    return subprocess.run(["git", "-C", ROOT, *args], text=True, capture_output=True, check=check)


def build_pinned(cli, config, item, pin, out_dir, work):
    """Rebuilds an earlier version from its commit's own tree (sketch, library, board header)."""
    sha = pin["commit"]
    if git("cat-file", "-e", f"{sha}^{{commit}}", check=False).returncode != 0:
        res = git("fetch", "--quiet", "--depth=1", "origin", sha, check=False)
        if res.returncode != 0:
            raise BuildFailed(f"commit {sha} not available ({res.stderr.strip()[-300:]})")
    full = git("rev-parse", f"{sha}^{{commit}}").stdout.strip()
    tree = os.path.join(work, f"tree-{full[:7]}")
    git("worktree", "add", "--detach", "--force", tree, full)
    try:
        with open(os.path.join(tree, "firmware", "library", "library.json"), encoding="utf-8") as f:
            then = json.load(f)
        old = next((i for i in then.get("items", []) if i.get("id") == item["id"]), None)
        if old is None or old.get("version") != pin["version"]:
            raise BuildFailed(f"{item['id']} at {full[:7]} isn't version {pin['version']}")
        board = then.get("boards", {}).get(old.get("board"))
        if board is None:
            raise BuildFailed(f"{item['id']} at {full[:7]}: unknown board")
        entry = build_item(cli, config, old, board, full[:7], out_dir, work, root=tree)
    finally:
        git("worktree", "remove", "--force", tree, check=False)
    return {key: entry[key] for key in OLDER_KEYS}


def add_older(cli, config, item, entry, published, base, out_dir, work):
    """Fills entry["older"]: the published build and its earlier versions carried forward, plus pinned
    versions rebuilt where missing; newest version first, every pinned one plus at most MAX_OLDER others,
    broken ones left out."""
    skip = {item["version"], *item.get("broken", [])}
    older = []
    prev = next((e for e in (published or {}).get("items", [])
                 if isinstance(e, dict) and e.get("id") == item["id"] and e.get("kind", "program") == "program"), None)
    candidates = [prev] + [o for o in prev.get("older", []) if isinstance(o, dict)] if prev else []
    for candidate in candidates:
        version = candidate.get("version")
        if not (isinstance(version, str) and re.fullmatch(VERSION_RE, version)) or version in skip:
            continue
        kept = carry_forward(candidate, base, out_dir)
        if kept:
            older.append(kept)
            skip.add(version)
            print(f"   kept {kept['build']}", flush=True)
    for pin in item.get("keep", []):
        if pin["version"] in skip:
            continue
        print(f"== {item['id']} {pin['version']} (earlier version) from {pin['commit'][:7]}", flush=True)
        try:
            older.append(build_pinned(cli, config, item, pin, out_dir, work))
            skip.add(pin["version"])
        except (BuildFailed, OSError, subprocess.CalledProcessError, ValueError) as e:
            print(f"   (couldn't rebuild {item['id']} {pin['version']}: {e})", flush=True)
    older.sort(key=lambda o: version_key(o["version"]), reverse=True)
    # Pinned ("keep") versions always stay; up to MAX_OLDER newest unpinned ones go with them.
    pinned = {pin["version"] for pin in item.get("keep", [])}
    unpinned = [o for o in older if o["version"] not in pinned]
    stays = [o for o in older if o["version"] in pinned or o in unpinned[:MAX_OLDER]]
    for dropped in older:
        if dropped not in stays:
            os.remove(os.path.join(out_dir, dropped["file"]))
    entry["older"] = stays
    if entry["older"]:
        print(f"   earlier versions: {', '.join(o['version'] for o in entry['older'])}", flush=True)


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--out", required=True, help="output directory (emptied first)")
    ap.add_argument("--shows-only", action="store_true", help="build only the shows (no arduino-cli needed)")
    ap.add_argument("--previous", help="the published library.json (URL or file): its programs' builds are kept "
                                       "as earlier versions (docs/LIBRARY-ROLLBACK.md)")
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
    published, base = (None, None) if args.shows_only else load_previous(args.previous)
    with tempfile.TemporaryDirectory(prefix="musiclink-library-") as work:
        for item in items:
            if item["kind"] == "show":
                entries.append(build_show(item, short, out_dir, work))
            elif not args.shows_only:
                try:
                    entry = build_item(cli, config, item, boards[item["board"]], short, out_dir, work)
                except BuildFailed as e:
                    die(str(e))
                add_older(cli, config, item, entry, published, base, out_dir, work)
                entries.append(entry)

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
