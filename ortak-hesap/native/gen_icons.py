import math
import os
import struct
import zlib

BG = (7, 16, 30, 255)           # #07101e koyu lacivert
EMERALD_DARK = (4, 120, 87, 255)  # #047857 gölge zümrüt
EMERALD = (16, 185, 129, 255)     # #10b981 ana zümrüt
SKY = (14, 165, 233, 255)         # #0ea5e9 üst mavi şerit
WHITE = (255, 255, 255, 255)      # #ffffff bölme simgesi
CREAM = (254, 243, 199, 255)      # #fef3c7 kişi noktaları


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
            if in_round_rect(x, y, 20.0, 24.0, 86.0, 86.0, 8.0):
                col = EMERALD_DARK

            # Ön ana zümrüt kart
            if in_round_rect(x, y, 18.0, 22.0, 84.0, 84.0, 8.0):
                col = EMERALD
                if y <= 36.0:
                    col = SKY

            # Yatay bölme çizgisi
            if in_round_rect(x, y, 28.0, 56.0, 74.0, 62.0, 3.0):
                col = WHITE

            # Üst toplam noktası
            if math.hypot(x - 51.0, y - 46.5) <= 5.5:
                col = WHITE

            # Alt eşit paylaşım kişi noktaları
            if math.hypot(x - 41.0, y - 71.5) <= 5.0 or math.hypot(x - 61.0, y - 71.5) <= 5.0:
                col = CREAM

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
