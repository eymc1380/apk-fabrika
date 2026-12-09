import math
import os
import struct
import zlib

BG = (11, 17, 32, 255)          # #0b1120 koyu lacivert
SKY = (14, 165, 233, 255)        # #0ea5e9 kış mavisi
SKY_DARK = (3, 105, 161, 255)    # #0369a1 gölge mavi
AMBER = (245, 158, 11, 255)      # #f59e0b okul zili sarısı
CREAM = (254, 243, 199, 255)     # #fef3c7 krem detay
WHITE = (255, 255, 255, 255)     # #ffffff kar tanesi
RED = (239, 68, 68, 255)         # #ef4444 son dakika uyarısı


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


def in_round_rect(x, y, x0, y0, x1, y1, r):
    if x < x0 or x > x1 or y < y0 or y > y1:
        return False
    cx = min(max(x, x0 + r), x1 - r)
    cy = min(max(y, y0 + r), y1 - r)
    return math.hypot(x - cx, y - cy) <= r


def dist_to_segment(px, py, x1, y1, x2, y2):
    dx = x2 - x1
    dy = y2 - y1
    if dx == 0 and dy == 0:
        return math.hypot(px - x1, py - y1)
    t = max(0.0, min(1.0, ((px - x1) * dx + (py - y1) * dy) / (dx * dx + dy * dy)))
    return math.hypot(px - (x1 + t * dx), py - (y1 + t * dy))


def in_bell(x, y):
    # Üst kubbe + gövde
    if 34.0 <= x <= 66.0 and 33.0 <= y <= 63.0:
        if y >= 47.0:
            return True
        if math.hypot((x - 50.0) / 16.0, (y - 47.0) / 14.0) <= 1.0:
            return True
    # Alt etek
    if 29.0 <= x <= 71.0 and 63.0 <= y <= 70.0:
        if y >= 66.5:
            return True
        # Eğimli kenar
        inset = (66.5 - y) * (5.0 / 3.5)
        if 29.0 + inset <= x <= 71.0 - inset:
            return True
    return False


def render_icon(size, round_mask=False, transparent_bg=False):
    buf = bytearray(size * size * 4)
    for py in range(size):
        for px in range(size):
            x = (px + 0.5) * 108.0 / size
            y = (py + 0.5) * 108.0 / size

            if round_mask and math.hypot(x - 54.0, y - 54.0) > 52.0:
                continue

            col = (0, 0, 0, 0) if transparent_bg else BG

            # Arka gölge kart
            if in_round_rect(x, y, 20.0, 24.0, 84.0, 84.0, 8.0):
                col = SKY_DARK

            # Ön ana mavi kart
            if in_round_rect(x, y, 18.0, 22.0, 82.0, 82.0, 8.0):
                col = SKY

            # Zil üst halka ve alt tokmak
            if 47.0 <= x <= 53.0 and 29.0 <= y <= 34.0:
                col = CREAM
            if y >= 71.5 and math.hypot(x - 50.0, y - 71.5) <= 5.2:
                col = CREAM

            # Okul zili gövdesi
            if in_bell(x, y):
                col = AMBER
                # Zil içinde kar tanesi
                if (
                    dist_to_segment(x, y, 50.0, 42.0, 50.0, 60.0) <= 1.25
                    or dist_to_segment(x, y, 41.0, 51.0, 59.0, 51.0) <= 1.25
                    or dist_to_segment(x, y, 43.5, 44.5, 56.5, 57.5) <= 1.2
                    or dist_to_segment(x, y, 56.5, 44.5, 43.5, 57.5) <= 1.2
                ):
                    col = WHITE

            # Sağ üst son dakika rozeti
            d_badge = math.hypot(x - 75.0, y - 31.0)
            if d_badge <= 11.0:
                col = BG
            if d_badge <= 8.5:
                col = RED
                # Ünlem işareti
                if 73.8 <= x <= 76.2 and (26.0 <= y <= 32.8 or 34.4 <= y <= 36.6):
                    col = WHITE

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
