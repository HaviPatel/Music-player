"""The .show file format (docs/PROTOCOL.md §11.3): a header, a frame table, then JPEG frames.

Shared by tools/protocol_vectors.py (golden vectors) and firmware/scripts/build_library.py
(packing a show for the Library). `pack()` writes, `parse()` checks a file the way the device
does and returns its header fields.
"""
import struct

MAGIC = b"MLSH"
VERSION = 1
FORMAT_JPEG = 1
HEADER_BYTES = 32
MAX_FRAMES = 1024
MAX_SIDE = 320
FLAG_LOOP = 0x0001


def pack(width: int, height: int, frame_ms: int, frames: list, flags: int = FLAG_LOOP) -> bytes:
    """A .show file holding `frames` (each a complete baseline JPEG), shown `frame_ms` each."""
    if not 1 <= len(frames) <= MAX_FRAMES:
        raise ValueError(f"1..{MAX_FRAMES} frames, not {len(frames)}")
    if not (1 <= width <= MAX_SIDE and 1 <= height <= MAX_SIDE):
        raise ValueError(f"frames up to {MAX_SIDE}x{MAX_SIDE}, not {width}x{height}")
    if not 20 <= frame_ms <= 10000:
        raise ValueError(f"frame_ms 20..10000, not {frame_ms}")
    header = MAGIC + struct.pack("<BBHHHHH", VERSION, FORMAT_JPEG, width, height, len(frames), frame_ms, flags)
    header += bytes(HEADER_BYTES - len(header))
    table_end = HEADER_BYTES + 8 * len(frames)
    table, data, offset = b"", b"", table_end
    for f in frames:
        if f[:2] != b"\xff\xd8":
            raise ValueError("every frame must be a JPEG (FF D8 ...)")
        table += struct.pack("<II", offset, len(f))
        data += f
        offset += len(f)
    return header + table + data


def parse(blob: bytes) -> dict:
    """The device's checks (§11.3): raises ValueError for a file it would refuse."""
    if len(blob) < HEADER_BYTES or blob[:4] != MAGIC:
        raise ValueError("not a .show file")
    version, fmt, width, height, count, frame_ms, flags = struct.unpack_from("<BBHHHHH", blob, 4)
    if version != VERSION or fmt != FORMAT_JPEG:
        raise ValueError(f"version {version} / format {fmt} not supported")
    if not (1 <= width <= MAX_SIDE and 1 <= height <= MAX_SIDE and 1 <= count <= MAX_FRAMES
            and 20 <= frame_ms <= 10000):
        raise ValueError("header values out of range")
    table_end = HEADER_BYTES + 8 * count
    if table_end > len(blob):
        raise ValueError("frame table past the end")
    for i in range(count):
        off, size = struct.unpack_from("<II", blob, HEADER_BYTES + 8 * i)
        if off < table_end or size < 4 or off + size > len(blob) or blob[off:off + 2] != b"\xff\xd8":
            raise ValueError(f"frame {i} is bad")
    return {"width": width, "height": height, "frames": count, "frame_ms": frame_ms, "flags": flags}
