import math
import os
import struct
import zlib

BG = (7, 11, 22, 255)          # #070b16
SCREEN = (14, 21, 38, 255)     # #0e1526
PURPLE = (124, 92, 255, 255)   # #7c5cff
CYAN = (34, 211, 238, 255)     # #22d3ee
BLUE = (91, 140, 255, 255)     # #5b8cff
WHITE = (255, 255, 255, 255)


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
    return not ((d1 < 0 or d2 < 0 or d3 < 0) and (d1 > 0 or d2 > 0 or d3 > 0))


def in_sparkle(x, y, cx, cy, r):
    dx = abs(x - cx)
    dy = abs(y - cy)
    if dx + dy > r:
        return False
    # 4 köşeli yıldız eğrisi
    return (dx * 0.42 + dy) <= r * 0.55 or (dy * 0.42 + dx) <= r * 0.55


def lerp_col(c1, c2, t):
    t = max(0.0, min(1.0, t))
    return tuple(int(c1[i] + (c2[i] - c1[i]) * t) for i in range(4))


def render_icon(size, round_mask=False, transparent_bg=False):
    buf = bytearray(size * size * 4)
    for py in range(size):
        for px in range(size):
            x = (px + 0.5) * 108.0 / size
            y = (py + 0.5) * 108.0 / size
            if round_mask and math.hypot(x - 54.0, y - 54.0) > 52.0:
                continue

            col = (0, 0, 0, 0) if transparent_bg else BG

            # TV gövdesi (mor-mavi geçişli çerçeve)
            if in_round_rect(x, y, 18.0, 28.0, 90.0, 78.0, 6.0):
                col = lerp_col(PURPLE, BLUE, (x - 18.0) / 72.0)

            # TV iç ekranı
            if in_round_rect(x, y, 23.0, 33.0, 85.0, 73.0, 2.5):
                col = SCREEN

            # TV ayağı
            if 78.0 <= y <= 84.0:
                inset = (y - 78.0) * (4.0 / 6.0)
                if 43.0 - inset <= x <= 65.0 + inset:
                    col = BLUE

            # Oynat üçgeni
            if in_triangle(x, y, 43.0, 43.0, 68.0, 53.0, 43.0, 63.0):
                col = CYAN

            # YZ kıvılcım yıldızı
            if in_sparkle(x, y, 73.0, 43.0, 6.5):
                col = WHITE

            idx = (py * size + px) * 4
            buf[idx : idx + 4] = bytes(col)
    return buf


def render_banner(w=320, h=180):
    buf = bytearray(w * h * 4)
    # 5x7 piksel yazı tipiyle "YZ TV"
    glyphs = {
        "Y": ["10001", "10001", "01010", "00100", "00100", "00100", "00100"],
        "Z": ["11111", "00001", "00010", "00100", "01000", "10000", "11111"],
        "T": ["11111", "00100", "00100", "00100", "00100", "00100", "00100"],
        "V": ["10001", "10001", "10001", "10001", "10001", "01010", "00100"],
    }
    text = "YZ TV"
    for py in range(h):
        for px in range(w):
            col = lerp_col(BG, (18, 27, 48, 255), px / float(w))
            # Sol tarafta küçük TV simgesi
            ix = (px - 20.0)
            iy = (py - 36.0)
            if in_round_rect(ix, iy, 18.0, 28.0, 90.0, 78.0, 6.0):
                col = lerp_col(PURPLE, BLUE, (ix - 18.0) / 72.0)
            if in_round_rect(ix, iy, 23.0, 33.0, 85.0, 73.0, 2.5):
                col = SCREEN
            if in_triangle(ix, iy, 43.0, 43.0, 68.0, 53.0, 43.0, 63.0):
                col = CYAN
            if in_sparkle(ix, iy, 73.0, 43.0, 6.5):
                col = WHITE

            # Sağ tarafta "YZ TV" yazısı (5 karakter * 6 * 5 = 150px, 132..282 -> ortalı)
            tx0, ty0, scale = 132, 72, 5
            rx = (px - tx0) // scale
            ry = (py - ty0) // scale
            if 0 <= ry < 7 and px >= tx0:
                ci = rx // 6
                cx = rx % 6
                if 0 <= ci < len(text) and cx < 5:
                    ch = text[ci]
                    if ch in glyphs and glyphs[ch][ry][cx] == "1":
                        col = CYAN if ci < 2 else WHITE

            idx = (py * w + px) * 4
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
    write_png(os.path.join(res_dir, "drawable-xhdpi", "tv_banner.png"), 320, 180, render_banner(320, 180))


if __name__ == "__main__":
    import sys
    main(sys.argv[1] if len(sys.argv) > 1 else "android/app/src/main/res")
