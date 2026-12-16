import math
import os
import struct
import zlib

BG = (6, 13, 24, 255)         # #060d18
RING_BG = (12, 25, 44, 255)   # #0c192c
CYAN = (6, 182, 212, 255)     # #06b6d4
SKY = (56, 189, 248, 255)     # #38bdf8
EMERALD = (16, 185, 129, 255) # #10b981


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


def lerp_col(c1, c2, t):
    t = max(0.0, min(1.0, t))
    return tuple(int(c1[i] + (c2[i] - c1[i]) * t) for i in range(4))


def point_in_poly(x, y, poly):
    inside = False
    n = len(poly)
    j = n - 1
    for i in range(n):
        xi, yi = poly[i]
        xj, yj = poly[j]
        if ((yi > y) != (yj > y)) and (x < (xj - xi) * (y - yi) / ((yj - yi) or 1e-9) + xi):
            inside = not inside
        j = i
    return inside


BOLT = [(57.0, 36.0), (43.5, 57.5), (53.5, 57.5), (49.5, 75.0), (65.5, 51.5), (55.0, 51.5)]


def render_icon(size, round_mask=False, transparent_bg=False):
    buf = bytearray(size * size * 4)
    cx, cy = 54.0, 54.0
    for py in range(size):
        for px in range(size):
            x = (px + 0.5) * 108.0 / size
            y = (py + 0.5) * 108.0 / size
            r_center = math.hypot(x - cx, y - cy)
            if round_mask and r_center > 52.0:
                continue

            col = (0, 0, 0, 0) if transparent_bg else BG

            if not transparent_bg and r_center <= 42.0:
                col = RING_BG

            angle = math.degrees(math.atan2(y - cy, x - cx))  # -180..180, 0=right, 90=down
            # Kadran yayı: alt açık kalsın (45..135 derece arası boş)
            in_gauge_angle = not (48.0 <= angle <= 132.0)
            if in_gauge_angle and 31.0 <= r_center <= 36.5:
                t = (x - 20.0) / 68.0
                col = lerp_col(CYAN, EMERALD, t)

            # Üst Wi-Fi yayı
            in_wifi_angle = (-142.0 <= angle <= -38.0)
            if in_wifi_angle and 21.0 <= r_center <= 25.5:
                col = EMERALD

            # Merkez turbo şimşeği
            if point_in_poly(x, y, BOLT):
                col = lerp_col(SKY, CYAN, (y - 36.0) / 39.0)

            idx = (py * size + px) * 4
            buf[idx : idx + 4] = bytes(col)
    return buf


DENSITIES = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}


def main(res_dir):
    for d, px in DENSITIES.items():
        mip = os.path.join(res_dir, f"mipmap-{d}")
        write_png(os.path.join(mip, "ic_launcher.png"), px, px, render_icon(px, round_mask=False, transparent_bg=False))
        write_png(os.path.join(mip, "ic_launcher_round.png"), px, px, render_icon(px, round_mask=True, transparent_bg=False))
        fg_px = int(px * 108 / 48) if px == 48 else int(px * 2.25)
        write_png(os.path.join(mip, "ic_launcher_foreground.png"), fg_px, fg_px, render_icon(fg_px, round_mask=False, transparent_bg=True))


if __name__ == "__main__":
    import sys
    main(sys.argv[1] if len(sys.argv) > 1 else "android/app/src/main/res")
