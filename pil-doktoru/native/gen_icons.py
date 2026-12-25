import math
import os
import struct
import zlib

BG = (6, 13, 25, 255)          # #060d19
CARD = (15, 30, 54, 255)       # #0f1e36
EMERALD = (16, 185, 129, 255)  # #10b981
TEAL_DEEP = (13, 59, 56, 255)  # #0d3b38
SKY = (56, 189, 248, 255)      # #38bdf8
WHITE = (248, 250, 252, 255)   # #f8fafc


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


def in_triangle(x, y, x1, y1, x2, y2, x3, y3):
    def sign(px, py, ax, ay, bx, by):
        return (px - bx) * (ay - by) - (ax - bx) * (py - by)
    d1 = sign(x, y, x1, y1, x2, y2)
    d2 = sign(x, y, x2, y2, x3, y3)
    d3 = sign(x, y, x3, y3, x1, y1)
    has_neg = (d1 < 0) or (d2 < 0) or (d3 < 0)
    has_pos = (d1 > 0) or (d2 > 0) or (d3 > 0)
    return not (has_neg and has_pos)


def dist_segment(px, py, x1, y1, x2, y2):
    dx, dy = x2 - x1, y2 - y1
    if dx == 0 and dy == 0:
        return math.hypot(px - x1, py - y1)
    t = max(0.0, min(1.0, ((px - x1) * dx + (py - y1) * dy) / (dx * dx + dy * dy)))
    return math.hypot(px - (x1 + t * dx), py - (y1 + t * dy))


def render_icon(size, round_mask=False, transparent_bg=False):
    buf = bytearray(size * size * 4)
    pulse_pts = [(34, 73), (43, 73), (46, 67), (50, 77), (54, 69), (57, 73), (74, 73)]

    for py in range(size):
        for px in range(size):
            x = (px + 0.5) * 108.0 / size
            y = (py + 0.5) * 108.0 / size

            if round_mask and math.hypot(x - 54.0, y - 54.0) > 52.0:
                continue

            col = (0, 0, 0, 0) if transparent_bg else BG

            # Üst pil kutbu
            if in_round_rect(x, y, 43.0, 20.0, 65.0, 27.0, 2.5):
                col = SKY

            # Pil dış çerçevesi (yeşil kenarlık)
            if in_round_rect(x, y, 27.0, 26.0, 81.0, 86.0, 7.5):
                col = EMERALD
                if in_round_rect(x, y, 31.0, 30.0, 77.0, 82.0, 4.5):
                    col = TEAL_DEEP if y >= 58.0 else CARD

            # Şimşek simgesi (iki üçgenden oluşan keskin yıldırım)
            if in_triangle(x, y, 58.5, 33.5, 41.5, 57.5, 55.5, 57.5) or in_triangle(x, y, 52.5, 53.0, 66.5, 53.0, 49.0, 76.5):
                col = EMERALD

            # Nabız / sağlık çizgisi
            for i in range(len(pulse_pts) - 1):
                x1, y1 = pulse_pts[i]
                x2, y2 = pulse_pts[i + 1]
                if dist_segment(x, y, x1, y1, x2, y2) <= 1.65:
                    col = SKY
                    break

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
