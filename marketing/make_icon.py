"""Draws marketing/icon-512.png: the adaptive icon (teal film frame + play glyph on dark) at 512x512.

Pure Python (zlib + struct), no Pillow, so it runs anywhere. Geometry mirrors
app/src/main/res/drawable/ic_launcher_foreground.xml on its 108-unit viewport.
"""
import struct
import zlib
from pathlib import Path

SIZE = 512
BG = (0x0F, 0x1B, 0x22)
TEAL = (0x19, 0xE3, 0xC4)
SCALE = SIZE / 108.0
SS = 4  # supersampling per axis


def rounded_rect(x, y, w, h, r, px, py):
    cx = min(max(px, x + r), x + w - r)
    cy = min(max(py, y + r), y + h - r)
    return (px - cx) ** 2 + (py - cy) ** 2 <= r * r


def rect(x, y, w, h, px, py):
    return x <= px <= x + w and y <= py <= y + h


def triangle(a, b, c, p):
    def sign(p1, p2, p3):
        return (p1[0] - p3[0]) * (p2[1] - p3[1]) - (p2[0] - p3[0]) * (p1[1] - p3[1])
    d1, d2, d3 = sign(p, a, b), sign(p, b, c), sign(p, c, a)
    return not ((d1 < 0 or d2 < 0 or d3 < 0) and (d1 > 0 or d2 > 0 or d3 > 0))


HOLES = [(28.5, y) for y in (39, 47, 55, 63)] + [(74.5, y) for y in (39, 47, 55, 63)]


def colour_at(u, v):
    if not rounded_rect(24, 32, 60, 44, 6, u, v):
        return BG
    if rect(38, 38, 32, 32, u, v):
        return TEAL if triangle((49, 45.5), (62, 54), (49, 62.5), (u, v)) else BG
    for hx, hy in HOLES:
        if rect(hx, hy, 5, 4, u, v):
            return BG
    return TEAL


def main():
    rows = []
    for py in range(SIZE):
        row = bytearray([0])
        for px in range(SIZE):
            r = g = b = 0
            for sy in range(SS):
                for sx in range(SS):
                    u = (px + (sx + 0.5) / SS) / SCALE
                    v = (py + (sy + 0.5) / SS) / SCALE
                    c = colour_at(u, v)
                    r += c[0]; g += c[1]; b += c[2]
            n = SS * SS
            row += bytes((r // n, g // n, b // n))
        rows.append(bytes(row))
    raw = b"".join(rows)

    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)

    png = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", SIZE, SIZE, 8, 2, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b"")
    out = Path(__file__).with_name("icon-512.png")
    out.write_bytes(png)
    print(out, len(png), "bytes")


if __name__ == "__main__":
    main()
