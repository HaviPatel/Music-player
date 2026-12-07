#!/usr/bin/env python3
"""Verifies the ESP32 side of the interop run against what the Kotlin phone meant to send.

Inputs (written by the Kotlin harness and device_sim, one directory per session):
  intent.json     what the phone meant: untruncated strings, art files, expected device reactions
  events.jsonl    what the real firmware Receiver decoded (device_sim's ReceiverListener log)
  transcript.txt  every packet on the air (W = phone wrote, D = delivered after faults, N = device)
  art/            phone-*.bin (images the phone sent) and dev-*.bin (images the device completed)

Every expected wire value is derived here from the Python reference encoder
(tools/protocol_vectors.py: string truncation, trackId, CRC-32, packetization) — independent of
both the Kotlin and the C++ code under test.

Usage: check.py <out-dir>      (exit status 1 if anything failed)
"""
import json
import os
import sys
import zlib

HERE = os.path.dirname(os.path.abspath(__file__))
sys.dont_write_bytecode = True  # importing the reference encoder must not leave tools/__pycache__ behind
sys.path.insert(0, os.path.join(HERE, ".."))
import protocol_vectors as ref  # noqa: E402  (tools/protocol_vectors.py)

ROOT = os.path.abspath(os.path.join(HERE, "..", ".."))


class Checker:
    def __init__(self):
        self.checks = 0
        self.failures = []
        self.warnings = []
        self.group_name = ""
        self.group_checks = 0
        self.group_failures = 0

    def group(self, name):
        self.end_group()
        self.group_name = name
        self.group_checks = 0
        self.group_failures = 0

    def end_group(self):
        if self.group_name:
            if self.group_failures:
                print(f"  FAIL  {self.group_name} ({self.group_failures} of {self.group_checks} checks failed)")
            else:
                print(f"  PASS  {self.group_name} ({self.group_checks} checks)")
        self.group_name = ""

    def check(self, what, ok, detail=""):
        self.checks += 1
        self.group_checks += 1
        if not ok:
            self.group_failures += 1
            msg = f"[{self.group_name}] {what}" + (f": {detail}" if detail else "")
            self.failures.append(msg)
            if self.group_failures <= 12:
                print(f"        FAIL {msg}")
            elif self.group_failures == 13:
                print("        ... (more failures in this group omitted)")
        return ok

    def eq(self, what, expected, actual):
        return self.check(what, expected == actual, f"expected {expected!r} but was {actual!r}")

    def warn(self, msg):
        self.warnings.append(msg)
        print(f"        WARN {msg}")


C = Checker()

# ---------------------------------------------------------------------------------------------
# Spec helpers (PROTOCOL.md)
# ---------------------------------------------------------------------------------------------


def max_packet(mtu):  # §2: min(ATT_MTU - 3, 512)
    return min(max(mtu, 23) - 3, 512)


def chunk_size(mtu):  # §5: min(ATT_MTU - 4, 511) - 9
    return min(max(mtu, 23) - 4, 511) - 9


def clamp(v, lo, hi):
    return max(lo, min(hi, v))


def sent(s):  # §3: senders never include U+0000 (devices expose C strings)
    return s.replace("\0", "")


def ref_str(s):
    return ref.string(sent(s))[1:]  # reference truncation on a code-point boundary, without the length byte


def ref_track_id(t):  # over the untruncated strings as sent, i.e. without U+0000
    return "%08x" % ref.track_id(sent(t["title"]), sent(t["artist"]), sent(t["album"]))


def u16(b, at):
    return b[at] | b[at + 1] << 8


def u32(b, at):
    return b[at] | b[at + 1] << 8 | b[at + 2] << 16 | b[at + 3] << 24


def i32(b, at):
    v = u32(b, at)
    return v - (1 << 32) if v & 0x80000000 else v


def reassemble(packets, max_frame=2048):
    """The receiver rules of §2, written from the spec. Returns [(frame|None, gap)] per packet + stats."""
    expected, buf, out = 0, None, []
    stats = {"orphans": 0, "discarded": 0, "oversize": 0}
    for p in packets:
        if not p:
            out.append((None, 0))
            continue
        h = p[0]
        start, end, seq = h & 0x80, h & 0x40, h & 0x3F
        gap = 0
        if seq != expected:
            gap = 1
            if buf is not None:
                stats["discarded"] += 1
            buf = None
        expected = (seq + 1) & 0x3F
        if start:
            if buf is not None:
                stats["discarded"] += 1
            buf = bytearray()
        elif buf is None:
            stats["orphans"] += 1
            out.append((None, gap))
            continue
        if len(buf) + len(p) - 1 > max_frame:
            stats["oversize"] += 1
            buf = None
            out.append((None, gap))
            continue
        buf += p[1:]
        if end:
            f = bytes(buf)
            buf = None
            out.append((f if f else None, gap))
        else:
            out.append((None, gap))
    return out, stats


def digest(f):
    return {"type": f[0], "len": len(f), "crc": "%08x" % (zlib.crc32(f) & 0xFFFFFFFF)}


def decode_device_frame(f):
    """§3.2 frames as the Kotlin harness records them (DeviceMessage -> messageJson)."""
    t = f[0]
    if t == 0x80 and len(f) >= 6:
        return {"type": "COMMAND", "code": f[1], "arg": i32(f, 2)}
    if t == 0x81 and len(f) >= 6:
        return {"type": "ART_STATUS", "artId": u32(f, 1), "code": f[5]}
    if t == 0x82:
        return {"type": "SYNC_REQUEST"}
    if t == 0x84 and len(f) >= 3 and len(f) >= 3 + f[2]:
        return {"type": "UPDATE_STATUS", "code": f[1], "ssid": f[3:3 + f[2]].decode("utf-8", "replace")}
    return {"type": "unknown", "hex": f.hex()}


def parse_track_frame(f):
    """TRACK (§3.1) -> (id, duration, [4 x bytes]) or None if the strings don't fit the frame."""
    if len(f) < 9:
        return None
    pos, strs = 9, []
    for _ in range(4):
        if pos >= len(f) or pos + 1 + f[pos] > len(f):
            return None
        strs.append(f[pos + 1:pos + 1 + f[pos]])
        pos += 1 + f[pos]
    return u32(f, 1), u32(f, 5), strs


def valid_utf8(b):
    try:
        b.decode("utf-8", errors="strict")
        return True
    except UnicodeDecodeError:
        return False


# ---------------------------------------------------------------------------------------------
# Session files
# ---------------------------------------------------------------------------------------------


def load_events(d):
    with open(os.path.join(d, "events.jsonl"), encoding="utf-8") as f:
        return [json.loads(line) for line in f if line.strip()]


def load_transcript(d):
    """Returns connections: [{"W": [...], "D": [...], "N": [...]}], split at reconnects."""
    conns = [{"W": [], "D": [], "N": []}]
    with open(os.path.join(d, "transcript.txt"), encoding="utf-8") as f:
        for line in f:
            if line.startswith("# ---- reconnect"):
                conns.append({"W": [], "D": [], "N": []})
                continue
            if line[:2] in ("W ", "D ", "N "):
                conns[-1][line[0]].append(bytes.fromhex(line[2:].split()[0]) if line[2:].split()[0] != "-" else b"")
    return conns


def read_bin(d, rel):
    with open(os.path.join(d, rel), "rb") as f:
        return f.read()


# ---------------------------------------------------------------------------------------------
# Checks shared by every session
# ---------------------------------------------------------------------------------------------


def check_phone_stream(mtu, W, label):
    """The packets the phone wrote (before fault injection) follow §2 and §5 to the letter."""
    mp = max_packet(mtu)
    too_big = [len(p) for p in W if len(p) > mp]
    C.check(f"{label}: every phone packet <= min(MTU-3, 512) = {mp}", not too_big, f"sizes {sorted(set(too_big))}")
    C.check(f"{label}: no empty phone packet", all(len(p) >= 1 for p in W))
    bad_seq = [i for i in range(1, len(W)) if (W[i][0] & 0x3F) != ((W[i - 1][0] & 0x3F) + 1) & 0x3F]
    C.check(f"{label}: phone SEQ starts at 0 and +1 per packet", (not W or (W[0][0] & 0x3F) == 0) and not bad_seq,
            f"breaks at packets {bad_seq[:5]}")
    results, stats = reassemble(W)
    C.check(f"{label}: phone frames are contiguous (no interleaving, no orphans)",
            stats["orphans"] == 0 and stats["discarded"] == 0 and stats["oversize"] == 0, str(stats))
    frames = [f for f, _ in results if f is not None]

    # Artwork (§5): one chunk = one packet, chunk size min(MTU-4, 511) - 9, offsets sequential, CRC.
    cs = chunk_size(mtu)
    for p in W:
        if p[0] & 0x80 and len(p) > 1 and p[1] == 0x21:
            if not C.check(f"{label}: ART_CHUNK fits one packet (START|END)", p[0] & 0x40 != 0, f"header {p[0]:02x}"):
                break
    begins, chunks, ended = {}, {}, set()
    for f in frames:
        if f[0] == 0x20 and len(f) >= 22:
            begins[u32(f, 1)] = {"size": u32(f, 14), "crc": u32(f, 18)}
            chunks[u32(f, 1)] = []
        elif f[0] == 0x21 and len(f) >= 9:
            chunks.setdefault(u32(f, 1), []).append((u32(f, 5), f[9:]))
        elif f[0] == 0x22 and len(f) >= 5:
            ended.add(u32(f, 1))
    for art_id, cl in chunks.items():
        size = begins.get(art_id, {}).get("size")
        expected_off, bad_off, bad_len = 0, [], []
        for off, data in cl:
            if off != expected_off:
                bad_off.append(off)
            if len(data) != cs and not (size is not None and off + len(data) == size and len(data) <= cs):
                bad_len.append(len(data))
            expected_off = off + len(data)
        C.check(f"{label}: art #{art_id} offsets strictly sequential from 0", not bad_off, f"unexpected offsets {bad_off[:3]}")
        C.check(f"{label}: art #{art_id} chunks carry {cs} B (min(MTU-4,511)-9) except the last", not bad_len, f"lengths {bad_len[:5]}")
        if art_id in ended and art_id in begins:
            data = b"".join(d for _, d in cl)
            C.eq(f"{label}: art #{art_id} bytes sent == ART_BEGIN.size", begins[art_id]["size"], len(data))
            C.eq(f"{label}: art #{art_id} CRC-32 of bytes sent == ART_BEGIN.crc32", begins[art_id]["crc"], zlib.crc32(data) & 0xFFFFFFFF)

    # Strings (§3): u8 length + valid UTF-8, <= 255 bytes.
    for f in frames:
        if f[0] == 0x10:
            parsed = parse_track_frame(f)
            if not C.check(f"{label}: TRACK frame parses", parsed is not None, f.hex()[:40]):
                continue
            C.check(f"{label}: TRACK strings are valid UTF-8 (cut on a code-point boundary)",
                     all(valid_utf8(s) for s in parsed[2]), str([s[-4:].hex() for s in parsed[2]]))
            C.check(f"{label}: TRACK strings contain no U+0000 (§3)", all(0 not in s for s in parsed[2]),
                     str([s.hex() for s in parsed[2] if 0 in s][:2]))
    return frames


def check_device_stream(mtu, N, label):
    mp = max_packet(mtu)
    C.check(f"{label}: every device notification <= min(MTU-3, 512)", all(1 <= len(p) <= mp for p in N))
    bad = [i for i in range(len(N)) if (N[i][0] & 0x3F) != i % 64]
    C.check(f"{label}: device SEQ starts at 0 and +1 per packet", not bad, f"breaks at {bad[:5]}")
    results, stats = reassemble(N)
    C.check(f"{label}: device frames reassemble cleanly", sum(g for _, g in results) == 0 and stats["orphans"] == 0, str(stats))


def check_common(d, intent, events):
    mtu = intent["mtu"]
    conns = load_transcript(d)
    for i, conn in enumerate(conns):
        label = "transcript" if len(conns) == 1 else f"connection {i + 1}"
        check_phone_stream(mtu, conn["W"], label)
        check_device_stream(mtu, conn["N"], label)

    # Firmware-side sanity: no violations, nothing malformed or unknown from a conformant phone.
    viol = [e for e in events if e["ev"] == "violation"]
    C.check("device saw no protocol violations (packet size, art chunk split)", not viol, str(viol[:3]))
    stats = [e for e in events if e["ev"] == "stats"]
    if C.check("device_sim exited cleanly (stats written)", len(stats) == 1):
        C.eq("device: malformed frames", 0, stats[0]["malformedFrames"])
        C.eq("device: unknown frame types", 0, stats[0]["unknownFrames"])
        C.eq("device: oversize frames", 0, stats[0]["oversizeFrames"])

    # Reassembly differential on the stream the device actually received:
    # firmware Reassembler == Kotlin PacketReader == the spec's rules (above).
    delivered = []
    for conn in conns:
        stream = conn["D"] if conn["D"] else conn["W"]  # D lines exist whenever delivery may differ
        results, _ = reassemble(stream)
        delivered.append(results)
    ref_frames = [digest(f) for res in delivered for f, _ in res if f is not None]
    ref_gaps = sum(g for res in delivered for _, g in res)
    dev_frames = [{k: e[k] for k in ("type", "len", "crc")} for e in events if e["ev"] == "frame"]
    dev_gaps = sum(1 for e in events if e["ev"] == "gap")
    C.check("frames: firmware Reassembler == spec §2 rules", dev_frames == ref_frames,
            f"{len(dev_frames)} vs {len(ref_frames)} frames")
    C.check("frames: Kotlin PacketReader == spec §2 rules", intent["kotlin_frames"] == ref_frames,
            f"{len(intent['kotlin_frames'])} vs {len(ref_frames)} frames")
    C.eq("SEQ gaps: firmware == spec §2", ref_gaps, dev_gaps)
    C.eq("SEQ gaps: Kotlin == spec §2", ref_gaps, intent["kotlin_gaps"])

    # Device -> phone in situ: what the firmware sent is what the phone decoded.
    sent = [decode_device_frame(bytes.fromhex(e["frame"])) for e in events if e["ev"] == "tx"]
    C.check("every device notification decoded identically by the phone", sent == intent["phone_received"],
            f"device sent {sent[:4]}..., phone decoded {intent['phone_received'][:4]}...")
    syncs = sum(1 for e in events if e["ev"] == "tx" and e["what"] == "SYNC_REQUEST" and e["by"] == "gap")
    if dev_gaps:
        C.check("a SEQ gap makes the device send SYNC_REQUEST (§2 SHOULD)", syncs >= 1, f"{dev_gaps} gaps, {syncs} SYNC_REQUEST")
    else:
        C.eq("no SYNC_REQUEST without a gap", 0, syncs)
    # §6: at most one SYNC_REQUEST per burst of gaps — a gap within 1 s of the previous
    # SYNC_REQUEST (any origin) is ignored, any other gap sends one at once (not deferred).
    last, wrong = None, []
    for e in events:
        if e["ev"] in ("connect", "reset"):
            last = None
        elif e["ev"] == "tx" and e["what"] == "SYNC_REQUEST":
            last = e["now"]
        elif e["ev"] == "gap":
            want = "ignored" if last is not None and ((e["now"] - last) & 0xFFFFFFFF) < 1000 else "sent"
            if e["sync"] != want:
                wrong.append((e["now"], e["sync"], want))
            # (a "sent" gap is followed by its own tx event, which updates `last`)
    C.check("one SYNC_REQUEST per burst of gaps (§6)", not wrong, f"(time, did, should) {wrong[:3]}")


# ---------------------------------------------------------------------------------------------
# Raw (protocol-level) sessions: exact expected event sequence
# ---------------------------------------------------------------------------------------------

SEMANTIC = ("hello", "track", "playback", "art_complete", "art_status", "art_cleared", "session_cleared", "gap")


def compare_event(d, exp, got):
    """Returns a list of mismatch descriptions (empty when the device decoded what the phone meant)."""
    errs = []

    def same(field, e, g):
        if e != g:
            errs.append(f"{field}: expected {e!r}, device decoded {g!r}")

    same("event", exp["ev"], got["ev"])
    if errs:
        return errs
    ev = exp["ev"]
    if ev == "hello":
        same("version", exp["version"], got["version"])
        same("flags", exp["flags"], got["flags"])
    elif ev == "track":
        t = exp["track"]
        same("trackId (CRC-32 of untruncated title\\0artist\\0album)", ref_track_id(t), got["id"])
        same("durationMs", clamp(t["duration"], 0, 0xFFFFFFFF), got["duration"])
        for k in ("title", "artist", "album", "source"):
            want = ref_str(t[k])
            have = bytes.fromhex(got[k])
            if want != have:
                errs.append(f"{k}: expected {len(want)} B {want[-8:].hex()}..., device decoded {len(have)} B {have[-8:].hex()}"
                            f" ({have.decode('utf-8', 'replace')[:40]!r})")
    elif ev == "playback":
        same("state", exp["state"], got["state"])
        same("positionMs", clamp(exp["pos"], 0, 0xFFFFFFFF), got["pos"])
        same("rate", clamp(exp["rate"], 0, 0xFFFF), got["rate"])
        same("actions", exp["actions"], got["actions"])
    elif ev == "art_complete":
        phone = read_bin(d, exp["file"])
        crc = "%08x" % (zlib.crc32(phone) & 0xFFFFFFFF)
        same("artId", exp["artId"], got["artId"])
        same("trackId", ref_track_id(exp["track"]), got["trackId"])
        same("format", exp["format"], got["format"])
        same("width x height", (exp["w"], exp["h"]), (got["w"], got["h"]))
        same("size", len(phone), got["size"])
        same("ART_BEGIN.crc32", crc, got["crc"])
        same("CRC-32 of the received buffer", crc, got["data_crc"])
        if read_bin(d, got["file"]) != phone:
            errs.append("image bytes differ from what the phone sent")
    elif ev == "art_status":
        same("artId", exp["artId"], got["artId"])
        same("status", exp["status"], got["name"])
    elif ev == "art_cleared":
        same("trackId", ref_track_id(exp["track"]), got["trackId"])
    return errs


def check_raw(d, intent, events):
    C.check("all injected faults were applied", not intent.get("faults_unapplied"), str(intent.get("faults_unapplied")))
    got = [e for e in events if e["ev"] in SEMANTIC]
    exp = intent["expect"]
    n = max(len(exp), len(got))
    mismatches = 0
    for i in range(n):
        e = exp[i] if i < len(exp) else None
        g = got[i] if i < len(got) else None
        if e is None or g is None:
            C.check(f"event #{i}", False, f"expected {e and e['ev']!r}, device produced {g and g['ev']!r}")
            mismatches += 1
        else:
            errs = compare_event(d, e, g)
            C.check(f"event #{i} {e['ev']}" + (f" (art #{e['artId']})" if "artId" in e else ""), not errs, "; ".join(errs))
            mismatches += bool(errs)
        if mismatches >= 5:
            C.check("(stopping after 5 mismatching events)", False)
            break


# ---------------------------------------------------------------------------------------------
# Engine (closed-loop) sessions: device state at checkpoints + invariants
# ---------------------------------------------------------------------------------------------


def extrapolate(pb, now, duration):  # §3.1
    pos = pb["pos"]
    if pb["state"] == 1:
        pos += ((now - pb["at"]) & 0xFFFFFFFF) * pb["rate"] // 1000
    if duration > 0:
        pos = min(pos, duration)
    return pos


def check_engine(d, intent, events):
    state = {"track": None, "playback": None, "art": None}
    snapshots = {}
    stale = []
    for e in events:
        ev = e["ev"]
        if ev in ("connect", "reset", "session_cleared"):
            state = {"track": None, "playback": None, "art": None}
        elif ev == "track":
            state["track"] = e
        elif ev == "playback":
            state["playback"] = e
        elif ev == "art_complete":
            # The previous track's artwork must not finish arriving under the new title.
            if state["track"] is not None and e["trackId"] != state["track"]["id"]:
                stale.append((e["artId"], e["trackId"], state["track"]["id"]))
            state["art"] = e
        elif ev == "art_cleared":
            state["art"] = "cleared"
        elif ev == "mark":
            snapshots[e["name"]] = (dict(state), e["now"])
    C.check("no artwork completes under a different track's TRACK", not stale, str(stale))

    for cp in intent["checkpoints"]:
        name = cp["mark"]
        if not C.check(f"checkpoint '{name}' reached", name in snapshots):
            continue
        st, now = snapshots[name]
        t = cp["track"]
        if t is None:
            C.check(f"'{name}': no track on the device", st["track"] is None, str(st["track"] and st["track"]["id"]))
        elif C.check(f"'{name}': device has a track", st["track"] is not None):
            g = st["track"]
            errs = compare_event(d, {"ev": "track", "track": t}, g)
            C.check(f"'{name}': track", not errs, "; ".join(errs))
        art = cp["art"]
        if art == "none":
            C.check(f"'{name}': no artwork", st["art"] is None, str(st["art"]))
        elif art == "cleared":
            C.check(f"'{name}': artwork cleared (placeholder)", st["art"] == "cleared", str(st["art"]))
        elif C.check(f"'{name}': device shows artwork", isinstance(st["art"], dict), str(st["art"])):
            phone = read_bin(d, art["file"])
            C.check(f"'{name}': artwork bytes == the phone's image", read_bin(d, st["art"]["file"]) == phone,
                    f"device {st['art']['file']} vs phone {art['file']}")
            C.eq(f"'{name}': artwork trackId", ref_track_id(art["track"]), st["art"]["trackId"])
        pb = cp.get("playback")
        if pb is not None and C.check(f"'{name}': device has PLAYBACK", st["playback"] is not None):
            g = st["playback"]
            C.eq(f"'{name}': play state", pb["state"], g["state"])
            C.eq(f"'{name}': rate", pb["rate"], g["rate"])
            C.eq(f"'{name}': actions", pb["actions"], g["actions"])
            if pb.get("pos") is not None:
                C.eq(f"'{name}': positionMs", pb["pos"], g["pos"])
            if pb.get("pos_base") is not None:
                want = pb["pos_base"] + (g["at"] - pb["pos_since"]) * pb["rate"] // 1000
                C.check(f"'{name}': positionMs == phone position at send time", abs(want - g["pos"]) <= 1, f"expected {want}, got {g['pos']}")
            if pb.get("min_at") is not None:
                C.check(f"'{name}': PLAYBACK heartbeat after >= 5 s", g["at"] >= pb["min_at"], f"last PLAYBACK at {g['at']} ms")
            if pb.get("sync", True) and "phone_position" in cp and st["track"] is not None:
                dev = extrapolate(g, now, st["track"]["duration"])
                C.check(f"'{name}': device's extrapolated position == phone's live position (§3.1)",
                        abs(dev - cp["phone_position"]) <= 1, f"device {dev} ms vs phone {cp['phone_position']} ms at t={now}")


# ---------------------------------------------------------------------------------------------
# Differential data from the Kotlin run, against the Python reference encoder
# ---------------------------------------------------------------------------------------------


def check_diffs(diff):
    def lines(name):
        with open(os.path.join(diff, name), encoding="utf-8") as f:
            return [json.loads(x) for x in f if x.strip()]

    C.group("reference/packetize (tools/protocol_vectors.py vs Kotlin PacketWriter == C++ Packetizer)")
    by_mtu = {}
    for c in lines("packetize.jsonl"):
        pk, _ = ref.packetize(bytes.fromhex(c["frame"]), c["mtu"], c["seq"])
        if [p.hex() for p in pk] != c["packets"]:
            by_mtu.setdefault(c["mtu"], []).append((len(c["frame"]) // 2, max(len(p) for p in pk)))
    for mtu in sorted({c["mtu"] for c in lines("packetize.jsonl")}):
        bad = by_mtu.get(mtu, [])
        C.check(f"reference packetize() at MTU {mtu}", not bad,
                f"{len(bad)} frames differ, e.g. a {bad[0][0]} B frame -> {bad[0][1]} B packets (§2 max is {max_packet(mtu)})" if bad else "")

    C.group("reference/reassembly (spec §2 rules vs Kotlin PacketReader == C++ Reassembler, 400 faulty streams)")
    for n, c in enumerate(lines("reassembly.jsonl")):
        res, _ = reassemble([bytes.fromhex(p) if p != "-" else b"" for p in c["packets"]])
        frames = [f.hex() if f is not None else None for f, _ in res]
        gaps = [g for _, g in res]
        C.check(f"stream #{n} frames", frames == c["frames"])
        C.check(f"stream #{n} gaps", gaps == c["gaps"])

    C.group("reference/strings (reference truncation, trackId, CRC-32 vs Kotlin == C++)")
    for n, c in enumerate(lines("utf8.jsonl")):
        want = len(ref.string(c["s"], c["max"])) - 1
        C.check(f"utf8 #{n} (max {c['max']})", want == c["kotlin"] == c["cpp"], f"reference {want}, Kotlin {c['kotlin']}, C++ {c['cpp']}")
    for n, c in enumerate(lines("trackid.jsonl")):
        want = "%08x" % ref.track_id(c["title"], c["artist"], c["album"])
        C.check(f"trackId #{n}", want == c["kotlin"] == c["cpp"], f"reference {want}, Kotlin {c['kotlin']}, C++ {c['cpp']}")
        C.eq(f"crc32 #{n}", "%08x" % (zlib.crc32(bytes.fromhex(c["bytes"])) & 0xFFFFFFFF), c["crc"])


def check_golden_vectors():
    """docs/protocol-vectors.json under the spec-in-Python receiver (its multi-packet art chunks are
    deliberate: they exercise reassembly; a real phone sends one chunk per packet, see check_phone_stream)."""
    C.group("docs/protocol-vectors.json consistency")
    with open(os.path.join(ROOT, "docs", "protocol-vectors.json"), encoding="utf-8") as f:
        v = json.load(f)
    packets = [bytes.fromhex(p) for p in v["session_mtu23"]["packets"]]
    results, _ = reassemble(packets)
    C.check("session_mtu23 reassembles under §2", sum(g for _, g in results) == 0)
    frames = [f.hex() for f, _ in results if f is not None]
    C.eq("session_mtu23 frames == the listed frames", [v["frames"][n] for n in v["session_mtu23"]["frames"]], frames)
    for name, pk in (("packetize_mtu23_track", 23), ("packetize_mtu517_track", 517)):
        seq = 5 if pk == 517 else 0
        C.eq(f"{name} == reference packetize()", v[name], [p.hex() for p in ref.packetize(bytes.fromhex(v["frames"]["track"]), pk, seq)[0]])


def main():
    out = sys.argv[1]
    sessions = sorted(s for s in os.listdir(out) if os.path.isfile(os.path.join(out, s, "intent.json")))
    for s in sessions:
        d = os.path.join(out, s)
        with open(os.path.join(d, "intent.json"), encoding="utf-8") as f:
            intent = json.load(f)
        C.group(f"{intent['kind']}/{s}")
        try:
            events = load_events(d)
            check_common(d, intent, events)
            if intent["kind"] == "raw":
                check_raw(d, intent, events)
            else:
                check_engine(d, intent, events)
        except Exception as e:  # a harness bug must not look like a pass
            C.check("session checks ran", False, f"{type(e).__name__}: {e}")
    if os.path.isdir(os.path.join(out, "diff")):
        check_diffs(os.path.join(out, "diff"))
    check_golden_vectors()
    C.end_group()
    print(f"check.py: {len(sessions)} sessions, {C.checks} checks, {len(C.failures)} failed, {len(C.warnings)} warnings")
    sys.exit(1 if C.failures else 0)


if __name__ == "__main__":
    main()
