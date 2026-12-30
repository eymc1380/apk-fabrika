import math
import os
import struct
import sys
import zlib

BG = (6, 11, 22, 255)           # #060b16
SHIELD_IN = (15, 25, 48, 255)   # #0f1930
INDIGO = (99, 102, 241, 255)    # #6366f1
INDIGO_LT = (129, 140, 248, 255)
CYAN = (34, 211, 238, 255)      # #22d3ee
WHITE = (240, 249, 255, 255)    # #f0f9ff


def write_png(path, w, h, rgba_bytes):
    def chunk(tag, data):
        return struct.pack("!I", len(data)) + tag + data + struct.pack("!I", zlib.crc32(tag + data) & 0xFFFFFFFF)

    raw = bytearray()
    stride = w * 4
    for y in range(h):
        raw.append(0)
        raw.extend(rgba_bytes[y * stride : (y + 1) * stride])

    ihdr = struct.pack("!IIBBBBB", w, h, 8, 6, 0, 0, 0)
    idat = zlib.compress(bytes(raw), 6)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as f:
        f.write(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", idat) + chunk(b"IEND", b""))


def shield_sdf(x, y, scale=1.0):
    # Centered around (54, 54), normalized to [-1, 1]
    nx = abs(x - 54.0) / (28.0 * scale)
    ny = (y - 52.0) / (34.0 * scale)
    # Top sloped roof from y=-1.0 at x=0 to y=-0.68 at x=1
    if ny < -1.0 or ny > 1.05:
        return 1.0
    top_y = -1.0 + 0.32 * nx
    if ny < top_y:
        return top_y - ny
    if ny <= 0.05:
        return nx - 1.0
    # Lower curved taper to tip at (0, 1.05)
    t = (ny - 0.05) / 1.0
    max_x = math.sqrt(max(0.0, 1.0 - t * t))
    return nx - max_x


def render_icon(size, round_mask=False):
    buf = bytearray(size * size * 4)
    for py in range(size):
        for px in range(size):
            x = (px + 0.5) * 108.0 / size
            y = (py + 0.5) * 108.0 / size

            dist_c = math.hypot(x - 54.0, y - 54.0)
            if round_mask and dist_c > 52.0:
                continue

            col = BG

            # Subtle radial glow
            if dist_c < 45.0:
                col = (10, 18, 36, 255)

            sd = shield_sdf(x, y, 1.02)
            if sd <= 0.0:
                col = INDIGO
            sd_in = shield_sdf(x, y, 0.90)
            if sd_in <= 0.0:
                col = SHIELD_IN
            sd_rim = shield_sdf(x, y, 0.84)
            if sd_rim <= 0.03 and sd_rim >= -0.025:
                col = CYAN

            # Padlock shackle (top arch)
            d_arch = math.hypot(x - 54.0, y - 42.0)
            if y <= 43.0 and 7.8 <= d_arch <= 12.2:
                col = CYAN
            if 42.0 <= y <= 49.0 and ((41.8 <= x <= 46.2) or (61.8 <= x <= 66.2)):
                col = CYAN

            # Padlock body (rounded rect)
            rx = max(abs(x - 54.0) - 13.5, 0.0)
            ry = max(abs(y - 59.5) - 8.5, 0.0)
            if math.hypot(rx, ry) <= 3.6:
                col = INDIGO if y < 60.0 else INDIGO_LT

            # Fingerprint arcs inside padlock
            d_fp = math.hypot(x - 54.0, y - 59.5)
            if 5.2 <= d_fp <= 7.4 and y <= 63.5:
                col = WHITE
            elif 2.4 <= d_fp <= 4.1 and y <= 64.5:
                col = CYAN
            elif d_fp <= 1.5:
                col = WHITE

            idx = (py * size + px) * 4
            buf[idx : idx + 4] = bytes(col)
    return bytes(buf)


def main():
    res_dir = sys.argv[1] if len(sys.argv) > 1 else "android/app/src/main/res"
    densities = {
        "mipmap-mdpi": 48,
        "mipmap-hdpi": 72,
        "mipmap-xhdpi": 96,
        "mipmap-xxhdpi": 144,
        "mipmap-xxxhdpi": 192,
    }
    for folder, px in densities.items():
        sq = render_icon(px, round_mask=False)
        rd = render_icon(px, round_mask=True)
        write_png(os.path.join(res_dir, folder, "ic_launcher.png"), px, px, sq)
        write_png(os.path.join(res_dir, folder, "ic_launcher_round.png"), px, px, rd)
    print("Uygulama Kilidi Pro icons generated in", res_dir)


if __name__ == "__main__":
    main()
