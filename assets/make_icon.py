"""Generate a clean, hand-pixelled 16x16 icon for RegionLog, scaled 32x to 512x512.

Uses only the Python standard library (struct + zlib).
Style: minimal Minecraft-inspired pixel tile with a crisp 2px-thick rewind arrow.
"""

from pathlib import Path
import struct
import zlib

# Tight, muted indie-plugin palette (no neon, no gradients, no glow)
BG = (0x1B, 0x22, 0x29, 0xFF)       # deep slate background
BORDER = (0x2A, 0x35, 0x40, 0xFF)   # outer tile border
BEVEL = (0x3F, 0x4F, 0x5E, 0xFF)    # top/left crisp bevel
TILE = (0x23, 0x2C, 0x36, 0xFF)     # inner chunk surface
GRID_LN = (0x2C, 0x37, 0x43, 0xFF)  # subtle 2x2 chunk cross
SHADOW = (0x11, 0x16, 0x1B, 0xFF)   # 1px pixel drop shadow
ARROW = (0x4D, 0xC9, 0xA0, 0xFF)    # teal-mint rollback arrow
ARROW_HI = (0x86, 0xE5, 0xC4, 0xFF) # subtle top-edge highlight


def build_grid() -> list[list[tuple[int, int, int, int]]]:
    n = 16
    g = [[BG for _ in range(n)] for _ in range(n)]

    # Crisp 14x14 region tile centered on 16x16 canvas (symmetric MC-style bevel)
    for y in range(1, 15):
        for x in range(1, 15):
            if y == 1 or y == 14 or x == 1 or x == 14:
                g[y][x] = BORDER
            elif y == 2 or x == 2:
                g[y][x] = BEVEL
            elif y == 13 or x == 13:
                g[y][x] = SHADOW
            else:
                g[y][x] = TILE

    # Subtle 2x2 chunk divider inside the tile (evokes "region" without clutter)
    for i in range(3, 13):
        g[8][i] = GRID_LN
        g[i][8] = GRID_LN

    # Bold, unmistakable counter-clockwise rewind/undo arrow pixels
    arrow = {
        # Arrowhead pointing left (centered on row 5)
        (5, 3),
        (4, 4), (5, 4), (6, 4),
        (3, 5), (4, 5), (5, 5), (6, 5), (7, 5),
        # Top horizontal arm
        (4, 6), (5, 6),
        (4, 7), (5, 7),
        (4, 8), (5, 8),
        (4, 9), (5, 9),
        # Right curve going down
        (5, 10), (6, 10),
        (6, 11), (7, 11), (8, 11), (9, 11),
        (5, 11),
        (10, 10), (9, 10),
        # Bottom arm sweeping back left
        (10, 9), (11, 9),
        (10, 8), (11, 8),
        (10, 7), (11, 7),
        (10, 6), (11, 6),
        (10, 5), (11, 5),
    }

    # 1px crisp bottom-right drop shadow (behind arrow)
    for (ay, ax) in arrow:
        sy, sx = ay + 1, ax
        if (sy, sx) not in arrow and 3 <= sy <= 12 and 3 <= sx <= 12:
            g[sy][sx] = SHADOW

    # Paint arrow pixels with a restrained 1px top highlight edge
    for (ay, ax) in arrow:
        if (ay - 1, ax) not in arrow and ay <= 6:
            g[ay][ax] = ARROW_HI
        else:
            g[ay][ax] = ARROW

    return g


def write_png(path: Path, width: int, height: int, rgba_bytes: bytes) -> None:
    def chunk(tag: bytes, data: bytes) -> bytes:
        crc = zlib.crc32(tag + data) & 0xFFFFFFFF
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", crc)

    raw_rows = bytearray()
    stride = width * 4
    for y in range(height):
        raw_rows.append(0)
        raw_rows.extend(rgba_bytes[y * stride : (y + 1) * stride])

    ihdr = struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0)
    idat = zlib.compress(bytes(raw_rows), level=9)
    png = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", idat) + chunk(b"IEND", b"")
    path.write_bytes(png)


def main() -> None:
    grid = build_grid()
    scale = 32  # 16x16 -> 512x512 crisp nearest-neighbor
    size = 16 * scale
    buf = bytearray(size * size * 4)

    for gy, row in enumerate(grid):
        for gx, (r, g, b, a) in enumerate(row):
            for sy in range(scale):
                py = gy * scale + sy
                row_off = py * size * 4
                for sx in range(scale):
                    px = gx * scale + sx
                    off = row_off + px * 4
                    buf[off] = r
                    buf[off + 1] = g
                    buf[off + 2] = b
                    buf[off + 3] = a

    out = Path(__file__).resolve().parent / "icon.png"
    write_png(out, size, size, bytes(buf))
    print(f"Wrote {out} ({size}x{size}, {out.stat().st_size} bytes)")


if __name__ == "__main__":
    main()
