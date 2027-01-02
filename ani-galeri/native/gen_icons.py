import math
import os
import struct
import zlib

BG = (9, 12, 20, 255)             # #090c14 koyu stüdyo lacivert
AMBER_DARK = (180, 83, 9, 255)    # #b45309 arka çerçeve
AMBER = (245, 158, 11, 255)       # #f59e0b ana altın çerçeve
CANVAS = (17, 24, 39, 255)        # #111827 fotoğraf içi
SUN = (251, 191, 36, 255)         # #fbbf24 güneş
SKY = (56, 189, 248, 255)         # #38bdf8 manzara
SKY_DEEP = (14, 165, 233, 255)    # #0ea5e9 ikinci tepe
EMERALD = (16, 185, 129, 255)     # #10b981 kişi rozeti
WHITE = (255, 255, 255, 255)      # #ffffff kişi ikonu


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


def in_triangle(px, py, ax, ay, bx, by, cx, cy):
    d1 = (px - bx) * (ay - by) - (ax - bx) * (py - by)
    d2 = (px - cx) * (by - cy) - (bx - cx) * (py - cy)
    d3 = (px - ax) * (cy - ay) - (cx - ax) * (py - ay)
    has_neg = (d1 < 0) or (d2 < 0) or (d3 < 0)
    has_pos = (d1 > 0) or (d2 > 0) or (d3 > 0)
    return not (has_neg and has_pos)


def render_icon(size, round_mask=False, transparent_bg=False):
    buf = bytearray(size * size * 4)
    for py in range(size):
        for px in range(size):
            x = (px + 0.5) * 108.0 / size
            y = (py + 0.5) * 108.0 / size

            if round_mask and math.hypot(x - 54.0, y - 54.0) > 52.0:
                continue

            col = (0, 0, 0, 0) if transparent_bg else BG

            # Arka gölge çerçeve
            if in_round_rect(x, y, 22.0, 27.0, 86.0, 86.0, 8.0):
                col = AMBER_DARK

            # Ön altın galeri çerçevesi
            if in_round_rect(x, y, 16.0, 22.0, 82.0, 82.0, 8.0):
                col = AMBER

            # İç fotoğraf alanı
            if in_round_rect(x, y, 21.0, 27.0, 77.0, 69.0, 4.5):
                col = CANVAS
                # Güneş
                if math.hypot(x - 61.0, y - 39.0) <= 5.8:
                    col = SUN
                # Arka tepe
                if in_triangle(x, y, 47.0, 69.0, 63.0, 50.0, 77.0, 69.0):
                    col = SKY_DEEP
                # Ön tepe
                if in_triangle(x, y, 21.0, 69.0, 40.0, 45.0, 60.0, 69.0):
                    col = SKY

            # Sağ alt kişi etiket rozeti
            if math.hypot(x - 75.0, y - 74.0) <= 13.0:
                col = EMERALD
                # Kişi başı
                if math.hypot(x - 75.0, y - 70.0) <= 3.6:
                    col = WHITE
                # Kişi omuzları
                if y >= 74.5 and y <= 80.5 and ((x - 75.0) ** 2) / 42.0 + ((y - 80.5) ** 2) / 36.0 <= 1.0:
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
