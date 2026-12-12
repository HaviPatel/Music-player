#!/usr/bin/env python3
"""Reference encoder for the MusicLink BLE protocol (v1).

Generates the golden test vectors embedded in docs/PROTOCOL.md and
docs/protocol-vectors.json. Both the Android (Kotlin) and ESP32 (C++)
implementations are tested against these exact bytes.

Run:  python3 tools/protocol_vectors.py > docs/protocol-vectors.json
"""
import json
import struct
import zlib

START, END = 0x80, 0x40

# ---- primitives -------------------------------------------------------------

def u8(v): return struct.pack("<B", v)
def u16(v): return struct.pack("<H", v)
def u32(v): return struct.pack("<I", v & 0xFFFFFFFF)
def i32(v): return struct.pack("<i", v)

def string(s: str, limit: int = 255) -> bytes:
    """u8 length + UTF-8, truncated on a code-point boundary to <= limit bytes."""
    out = b""
    for ch in s:
        enc = ch.encode("utf-8")
        if len(out) + len(enc) > limit:
            break
        out += enc
    return u8(len(out)) + out

def crc32(b: bytes) -> int:
    return zlib.crc32(b) & 0xFFFFFFFF

def track_id(title, artist, album) -> int:
    return crc32(f"{title}\x00{artist}\x00{album}".encode("utf-8"))

# ---- frames -----------------------------------------------------------------

def hello(version=1, flags=0): return u8(0x01) + u8(version) + u8(flags)

def track(tid, duration_ms, title, artist, album, source):
    return (u8(0x10) + u32(tid) + u32(duration_ms) + string(title) + string(artist)
            + string(album) + string(source))

def playback(state, position_ms, rate_permille, actions):
    return u8(0x11) + u8(state) + u32(position_ms) + u16(rate_permille) + u8(actions)

def art_begin(art_id, tid, fmt, w, h, size, crc):
    return u8(0x20) + u32(art_id) + u32(tid) + u8(fmt) + u16(w) + u16(h) + u32(size) + u32(crc)

def art_chunk(art_id, offset, data): return u8(0x21) + u32(art_id) + u32(offset) + data
def art_end(art_id): return u8(0x22) + u32(art_id)
def art_clear(tid): return u8(0x23) + u32(tid)
def session_clear(): return u8(0x30)

def command(cmd, arg=0): return u8(0x80) + u8(cmd) + i32(arg)
def art_status(art_id, status): return u8(0x81) + u32(art_id) + u8(status)
def sync_request(): return u8(0x82)

def display(bright, contrast, black, gamma, sat, rotation, mode, flags, ftype):
    return (u8(ftype) + u8(bright) + u16(contrast) + u16(black) + u16(gamma) + u16(sat)
            + u8(rotation) + u8(mode) + u8(flags))

def lyrics_begin(tid, count, flags): return u8(0x50) + u32(tid) + u16(count) + u8(flags)

def lyrics_lines(tid, first, lines):
    out = u8(0x51) + u32(tid) + u16(first) + u8(len(lines))
    for start, text in lines:
        out += u32(start) + string(text, 120)
    return out

def lyrics_none(tid): return u8(0x52) + u32(tid)
def tempo(tid, bpm_x100): return u8(0x12) + u32(tid) + u16(bpm_x100)

# v1.5 (§13): cover colours, lyric feelings
def cover_colors(tid, flags, main, second):
    return u8(0x13) + u32(tid) + u8(flags) + bytes(main) + bytes(second)

# v1.6 (§14): switching off, drawn lyrics
def power_off(): return u8(0x41)

# v1.10 (PROTOCOL.md §18): regions = [(rule, speed, amount, [(x, y, w, h, [runs])])]
def cover_motion(tid, art_crc, size, regions):
    body = b""
    for rule, speed, amount, patches in regions:
        body += u8(rule) + struct.pack("<b", speed) + u8(amount) + u8(len(patches))
        for x, y, w, h, runs in patches:
            body += u8(x) + u8(y) + u8(w) + u8(h) + u16(len(runs)) + bytes(runs)
    return u8(0x15) + u32(tid) + u32(art_crc) + u8(size) + u8(len(regions)) + body

def line_art_begin(tid, index, text_crc, w, h, bpp, size, words):
    out = u8(0x54) + u32(tid) + u16(index) + u32(text_crc) + u16(w) + u16(h) + u8(bpp) + u32(size) + u8(len(words))
    for x, y, ww, hh, at in words:
        out += struct.pack("<hhHHH", x, y, ww, hh, at)
    return out

def line_art_data(tid, index, offset, data): return u8(0x55) + u32(tid) + u16(index) + u32(offset) + data

def lyrics_moods(tid, first, moods): return u8(0x53) + u32(tid) + u16(first) + u8(len(moods)) + bytes(moods)

# v1.2 (§10): installs from the phone
def update_mode(secret): return u8(0x60) + string(secret)
def update_status(status, ssid): return u8(0x84) + u8(status) + string(ssid)

# v1.3 shows (PROTOCOL.md §11)
def show_begin(show_id, build, size, crc): return u8(0x70) + string(show_id) + string(build) + u32(size) + u32(crc)
def show_chunk(offset, data): return u8(0x71) + u32(offset) + data
def show_end(): return u8(0x72)
def show_delete(show_id): return u8(0x73) + string(show_id)
def set_screensaver(show_id, delay_s): return u8(0x74) + string(show_id) + u16(delay_s)
def memory(free, largest, lowest, flags): return u8(0x87) + u32(free) + u32(largest) + u32(lowest) + u8(flags)
def show_status(status, received, show_id): return u8(0x85) + u8(status) + u32(received) + string(show_id)
def shows(free, total, screensaver, delay_s, items):
    out = u8(0x86) + u32(free) + u32(total) + string(screensaver) + u16(delay_s) + u8(len(items))
    for show_id, build, size in items:
        out += string(show_id) + string(build) + u32(size)
    return out

def info(version, fmt, w, h, max_bytes, features, jpeg_q, name):
    return (u8(version) + u8(fmt) + u16(w) + u16(h) + u32(max_bytes) + u8(features)
            + u8(jpeg_q) + string(name))

# ---- packetizer -------------------------------------------------------------

def packetize(frame: bytes, mtu: int, seq: int):
    """Split one frame into packets for an ATT MTU. Returns (packets, next_seq)."""
    max_frag = min(mtu - 3, 512) - 1  # 512 = max ATT attribute value length
    packets = []
    pos = 0
    while True:
        frag = frame[pos:pos + max_frag]
        hdr = seq & 0x3F
        if pos == 0:
            hdr |= START
        pos += len(frag)
        if pos >= len(frame):
            hdr |= END
        packets.append(bytes([hdr]) + frag)
        seq = (seq + 1) & 0x3F
        if pos >= len(frame):
            return packets, seq

# ---- vectors ----------------------------------------------------------------

def hx(b: bytes) -> str: return b.hex()

def main():
    from showfile import pack as pack_show  # (same folder)
    title, artist, album = "Blinding Lights", "The Weeknd", "After Hours"
    tid = track_id(title, artist, album)
    jpeg_like = bytes(range(0, 40))  # stand-in payload for chunking tests
    art_crc = crc32(jpeg_like)
    # a tiny .show: 2 frames of 8x8, 100 ms each (the "JPEGs" are stand-ins starting with FF D8)
    show_file = pack_show(8, 8, 100, [b"\xff\xd8" + bytes(range(1, 11)) + b"\xff\xd9",
                                     b"\xff\xd8" + bytes(range(20, 26)) + b"\xff\xd9"])

    frames = {
        "hello": hello(),
        "track": track(tid, 200040, title, artist, album, "Apple Music"),
        "track_unicode": track(track_id("Café del Mar", "Beyoncé", "日本"), 1000,
                               "Café del Mar", "Beyoncé", "日本", "Apple Music"),
        "playback_playing": playback(1, 61500, 1000, 0b11111),
        "playback_paused": playback(2, 61500, 0, 0b11101),
        "art_begin": art_begin(7, tid, 1, 240, 240, len(jpeg_like), art_crc),
        "art_chunk_0": art_chunk(7, 0, jpeg_like[:24]),
        "art_chunk_1": art_chunk(7, 24, jpeg_like[24:]),
        "art_end": art_end(7),
        "art_clear": art_clear(tid),
        "session_clear": session_clear(),
        "command_toggle": command(3),
        "command_next": command(4),
        "command_previous": command(5),
        "command_seek": command(6, 90000),
        "art_status_ok": art_status(7, 0),
        "art_status_crc": art_status(7, 1),
        "sync_request": sync_request(),
        # v1.1 additions (PROTOCOL.md §9)
        "set_display": display(170, 1100, 30, 1050, 1100, 1, 1, 0b01, 0x40),
        "display_state": display(170, 1100, 30, 1050, 1100, 0, 0, 0b10, 0x83),
        "lyrics_begin": lyrics_begin(tid, 3, 1),
        "lyrics_lines": lyrics_lines(tid, 0, [(12000, "I've been tryna call"), (15500, ""),
                                              (17250, "Café ☕ 日本")]),
        "lyrics_lines_unsynced": lyrics_lines(tid, 0, [(0xFFFFFFFF, "Plain line")]),
        "lyrics_none": lyrics_none(tid),
        "tempo": tempo(tid, 11800),
        "tempo_unknown": tempo(tid, 0),
        "set_display_eyes": display(170, 1100, 30, 1050, 1100, 0, 2, 0b10, 0x40),
        # v1.5 additions (PROTOCOL.md §13): golden-hour orange + deep red; then a black-and-white cover
        "cover_colors": cover_colors(tid, 1, (0xFD, 0x80, 0x3B), (0xAE, 0x29, 0x36)),
        "cover_colors_none": cover_colors(tid, 0, (0, 0, 0), (0, 0, 0)),
        "lyrics_moods": lyrics_moods(tid, 1, [0, 2, 1, 5]),
        # v1.6 additions (PROTOCOL.md §14): line 2 ("Café ☕ 日本") as two 4-bit words on a 240x320 screen
        "power_off": power_off(),
        "memory": memory(47104, 38912, 31744, 0b011),
        "line_art_begin": line_art_begin(tid, 2, crc32("Café ☕ 日本".encode("utf-8")), 240, 320, 4, 6,
                                         [(14, 120, 3, 2, 0), (-2, 160, 2, 2, 450)]),
        "line_art_data": line_art_data(tid, 2, 0, bytes([0x0F, 0x80, 0xFF, 0xF0, 0x7F, 0xF7])),
        # v1.10 additions (PROTOCOL.md §18): a wheel that spins at 1.6 turns/s, and two little
        # windows that twinkle (the second one's mask: 1 out, 4 in, the last pixel out)
        "cover_motion": cover_motion(tid, art_crc, 220, [
            (1, 16, 0, [(45, 150, 40, 40, [])]),
            (4, 7, 0, [(10, 20, 2, 2, []), (30, 20, 3, 2, [1, 4])]),
        ]),
        "cover_motion_none": cover_motion(tid, 0, 0, []),
        # v1.2 additions (PROTOCOL.md §10)
        "update_mode": update_mode("Zt8sQ2mN4vXc7LpA"),
        "update_status_ready": update_status(0, "MusicLink-1A2B"),
        "update_status_no_updater": update_status(1, ""),
        # v1.3 additions (PROTOCOL.md §11)
        "show_begin": show_begin("xm5", "xm5@1.0.0+3f2a1b0", len(show_file), crc32(show_file)),
        "show_chunk_0": show_chunk(0, show_file[:40]),
        "show_chunk_1": show_chunk(40, show_file[40:]),
        "show_end": show_end(),
        "show_delete": show_delete("xm5"),
        "set_screensaver": set_screensaver("xm5", 60),
        "set_screensaver_off": set_screensaver("", 60),
        "show_status_ready": show_status(0, 0, "xm5"),
        "show_status_progress": show_status(1, 4096, "xm5"),
        "show_status_done": show_status(2, len(show_file), "xm5"),
        "show_status_no_space": show_status(3, 0, "xm5"),
        "shows": shows(1302528, 1433600, "xm5", 60, [("xm5", "xm5@1.0.0+3f2a1b0", 153600)]),
        "shows_empty": shows(1433600, 1433600, "", 60, []),
    }

    # A full phone->device session at the minimum MTU (23): every frame in
    # order, sequence numbers continuing across frames. The art chunks are
    # deliberately larger than one packet (a real phone sends 10-byte chunks at
    # MTU 23) to exercise multi-packet frame reassembly.
    session_order = ["hello", "track", "playback_playing", "art_begin",
                     "art_chunk_0", "art_chunk_1", "art_end"]
    seq = 0
    session_packets = []
    for name in session_order:
        pkts, seq = packetize(frames[name], 23, seq)
        session_packets += pkts

    out = {
        "protocol_version": 1,
        "crc32_check": {"input_ascii": "123456789", "crc32": f"{crc32(b'123456789'):08x}"},
        "track_id": {"title": title, "artist": artist, "album": album, "id": f"{tid:08x}"},
        "art_payload_hex": hx(jpeg_like),
        "art_payload_crc32": f"{art_crc:08x}",
        "frames": {k: hx(v) for k, v in frames.items()},
        "info_example": hx(info(1, 1, 240, 240, 32768, 0b11, 0, "MusicLink ESP32 1.0")),
        "info_example_v11": hx(info(1, 1, 220, 220, 24576, 0b1111, 0, "MusicLink C3 1.1") + u16(8192)),
        "info_example_v12": hx(info(1, 1, 220, 220, 24576, 0b11111, 0, "MusicLink C3 1.2") + u16(8192)
                               + string("nowplaying-c3@1.2.0+3f2a1b0")),
        "info_example_v12_no_lyrics": hx(info(1, 1, 220, 220, 24576, 0b10011, 0, "MusicLink C3 1.2") + u16(0)
                                         + string("nowplaying-c3@1.2.0+3f2a1b0")),
        "info_example_v13": hx(info(1, 1, 220, 220, 24576, 0b111111, 0, "MusicLink C3 1.3") + u16(8192)
                               + string("nowplaying-c3@1.3.0+3f2a1b0")),
        "info_example_v14": hx(info(1, 1, 220, 220, 24576, 0b1111111, 0, "MusicLink C3 1.4") + u16(8192)
                               + string("nowplaying-c3@1.4.0+3f2a1b0")),
        "info_example_v15": hx(info(1, 1, 220, 220, 24576, 0b11111111, 0, "MusicLink C3 1.5") + u16(8192)
                               + string("nowplaying-c3@1.5.0+3f2a1b0")),
        "info_example_v16": hx(info(1, 1, 220, 220, 24576, 0b11111111, 0, "MusicLink C3 1.6") + u16(8192)
                               + string("nowplaying-c3@1.6.0+3f2a1b0") + u8(0b11) + u16(16384) + u16(240) + u16(320)),
        "info_example_v110": hx(info(1, 1, 220, 220, 24576, 0b11111111, 0, "MusicLink C3 1.10") + u16(8192)
                                + string("nowplaying-c3@1.9.0+3f2a1b0") + u8(0b10011) + u16(16384) + u16(240) + u16(320)),
        "show_file_hex": hx(show_file),
        "show_file_crc32": f"{crc32(show_file):08x}",
        "packetize_mtu23_track": [hx(p) for p in packetize(frames["track"], 23, 0)[0]],
        "packetize_mtu517_track": [hx(p) for p in packetize(frames["track"], 517, 5)[0]],
        "session_mtu23": {"frames": session_order, "packets": [hx(p) for p in session_packets]},
    }
    print(json.dumps(out, indent=2, ensure_ascii=False))

if __name__ == "__main__":
    main()
