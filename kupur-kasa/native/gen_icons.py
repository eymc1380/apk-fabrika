import math
import os
import struct
import zlib

BG = (15, 23, 42, 255)          # #0f172a deep slate
EMERALD = (16, 185, 129, 255)   # #10b981 banknote green
EMERALD_DARK = (6, 95, 70, 255) # #065f46 back note
GOLD = (245, 158, 11, 255)      # #f59e0b gold accent
CREAM = (254, 249, 195, 255)    # #fef9c3 crisp light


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

            # Back banknote card (shifted up-right)
            if in_round_rect(x, y, 27.0, 26.0, 86.0, 62.0, 7.0):
                col = EMERALD_DARK

            # Middle gold slip
            if in_round_rect(x, y, 23.0, 34.0, 83.0, 70.0, 7.0):
                col = GOLD

            # Front banknote card
            if in_round_rect(x, y, 19.0, 42.0, 79.0, 78.0, 7.0):
                col = EMERALD
                # Inner subtle frame
                if in_round_rect(x, y, 24.0, 47.0, 74.0, 73.0, 4.0) and not in_round_rect(x, y, 26.2, 49.2, 71.8, 70.8, 2.5):
                    col = CREAM

                # Center badge circle on front banknote
                d_center = math.hypot(x - 49.0, y - 60.0)
                if d_center <= 9.5:
                    col = CREAM
                # Stylized Turkish Lira (₺) bars inside circle
                if d_center <= 8.5:
                    # Vertical stem
                    if 46.2 <= x <= 48.6 and 53.5 <= y <= 66.2:
                        col = BG
                    # Bottom curve foot
                    if 46.2 <= x <= 53.6 and 63.8 <= y <= 66.2:
                        col = BG
                    # Two diagonal-ish horizontal strokes
                    if 43.8 <= x <= 53.4 and (56.6 <= y <= 58.3 or 59.8 <= y <= 61.5):
                        col = BG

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
