import math
import os
import struct
import zlib

BG = (8, 17, 31, 255)         # #08111f
SLATE = (23, 39, 66, 255)     # #172742
BORDER = (203, 213, 225, 255) # #cbd5e1
AMBER = (245, 158, 11, 255)   # #f59e0b
EMERALD = (16, 185, 129, 255) # #10b981
WHITE = (248, 250, 252, 255)  # #f8fafc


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


def in_bucket(x, y):
    if y < 36.0 or y > 85.0:
        return False
    t = (y - 36.0) / 49.0
    half_w = 25.0 - t * 8.5
    return abs(x - 54.0) <= half_w


def render_icon(size, round_mask=False, transparent_bg=False):
    buf = bytearray(size * size * 4)
    for py in range(size):
        for px in range(size):
            x = (px + 0.5) * 108.0 / size
            y = (py + 0.5) * 108.0 / size

            if round_mask and math.hypot(x - 54.0, y - 54.0) > 52.0:
                continue

            col = (0, 0, 0, 0) if transparent_bg else BG

            # Kova sapı
            dist_handle = math.hypot((x - 54.0) / 19.0, (y - 34.0) / 13.0)
            if y <= 35.0 and 0.86 <= dist_handle <= 1.14:
                col = BORDER

            # Kova gövdesi
            if in_bucket(x, y):
                col = AMBER if y >= 55.0 else SLATE
                t = (y - 36.0) / 49.0
                half_w = 25.0 - t * 8.5
                if abs(x - 54.0) >= half_w - 2.6 or y >= 82.2:
                    col = BORDER

            # Kova ağız çemberi
            if in_round_rect(x, y, 24.0, 33.0, 84.0, 39.0, 2.5):
                col = WHITE

            # Ortada K harf kutusu
            if in_round_rect(x, y, 41.0, 44.0, 67.0, 70.0, 4.0):
                col = BG
                if not in_round_rect(x, y, 43.2, 46.2, 64.8, 67.8, 2.5):
                    col = EMERALD

            # K harfi çizimi
            if 48.0 <= x <= 51.8 and 49.0 <= y <= 65.0:
                col = WHITE
            elif 51.5 <= x <= 61.5 and 49.0 <= y <= 65.0:
                # üst ve alt kollar
                upper_y = 57.0 - (x - 51.5) * 0.82
                lower_y = 57.0 + (x - 51.5) * 0.82
                if abs(y - upper_y) <= 2.1 or abs(y - lower_y) <= 2.1:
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
