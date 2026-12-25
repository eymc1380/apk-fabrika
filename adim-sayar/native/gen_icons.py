import math
import os
import struct
import zlib

BG = (7, 14, 26, 255)          # #070e1a
CARD = (15, 29, 51, 255)       # #0f1d33
RING_BG = (30, 58, 95, 255)    # #1e3a5f
EMERALD = (16, 185, 129, 255)  # #10b981
EMERALD_LT = (52, 211, 153, 255)  # #34d399
SKY = (56, 189, 248, 255)      # #38bdf8
SKY_DK = (14, 165, 233, 255)   # #0ea5e9
GOLD = (251, 191, 36, 255)     # #fbbf24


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


def in_ellipse(x, y, cx, cy, rx, ry, angle_deg=0.0):
    rad = math.radians(angle_deg)
    ca, sa = math.cos(rad), math.sin(rad)
    dx = x - cx
    dy = y - cy
    ux = dx * ca + dy * sa
    uy = -dx * sa + dy * ca
    return (ux * ux) / (rx * rx) + (uy * uy) / (ry * ry) <= 1.0


def in_star(x, y, cx, cy, outer_r, inner_r):
    dx = x - cx
    dy = y - cy
    dist = math.hypot(dx, dy)
    if dist > outer_r:
        return False
    if dist <= inner_r * 0.72:
        return True
    ang = math.atan2(dy, dx) + math.pi / 2.0
    sector = (ang % (2.0 * math.pi / 5.0)) / (2.0 * math.pi / 5.0)
    t = abs(sector - 0.5) * 2.0
    lim = inner_r + (outer_r - inner_r) * (1.0 - t)
    return dist <= lim


def render_icon(size, round_mask=False, transparent_bg=False):
    buf = bytearray(size * size * 4)

    for py in range(size):
        for px in range(size):
            x = (px + 0.5) * 108.0 / size
            y = (py + 0.5) * 108.0 / size

            dist_c = math.hypot(x - 54.0, y - 54.0)
            if round_mask and dist_c > 52.0:
                continue

            col = (0, 0, 0, 0) if transparent_bg else BG

            # İç koyu daire
            if dist_c <= 34.0:
                col = CARD

            # Dış halka tabanı
            if 31.5 <= dist_c <= 36.8:
                col = RING_BG

            # Zümrüt ilerleme yayı (saat 12'den başlayıp %76 doluluk)
            if 31.2 <= dist_c <= 37.2:
                ang = (math.degrees(math.atan2(y - 54.0, x - 54.0)) + 90.0) % 360.0
                if ang <= 265.0:
                    col = EMERALD

            # Sol ayak izi (üst taban + topuk)
            if in_ellipse(x, y, 43.8, 47.0, 5.8, 9.2, -8.0):
                col = EMERALD_LT
            if in_ellipse(x, y, 44.0, 64.2, 4.4, 5.3, -4.0):
                col = EMERALD

            # Sağ ayak izi (üst taban + topuk, biraz ileri)
            if in_ellipse(x, y, 64.2, 53.8, 5.8, 9.2, 8.0):
                col = SKY
            if in_ellipse(x, y, 63.8, 70.8, 4.4, 5.3, 4.0):
                col = SKY_DK

            # Üst tepe altın rekor yıldızı
            if in_star(x, y, 54.0, 20.0, 6.8, 3.0):
                col = GOLD

            idx = (py * size + px) * 4
            buf[idx : idx + 4] = bytes(col)
    return buf


DENSITIES = {
    "mdpi": 48,
    "hdpi": 72,
    "xhdpi": 96,
    "xxhdpi": 144,
    "xxxhdpi": 192,
}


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
