import math
import os
import struct
import zlib

BG = (7, 16, 30, 255)          # #07101e
SHIELD_BG = (11, 23, 42, 255)  # #0b172a
EMERALD = (16, 185, 129, 255)  # #10b981
SKY = (56, 189, 248, 255)      # #38bdf8
CYAN = (34, 211, 238, 255)     # #22d3ee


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


def in_shield(x, y, inset=0.0):
    top = 18.0 + inset
    shoulder_y = 28.0 + inset * 0.7
    waist_y = 53.0
    bottom = 90.0 - inset * 1.1
    half_w = 28.0 - inset
    if y < top or y > bottom:
        return False
    dx = abs(x - 54.0)
    if y <= shoulder_y:
        t = (y - top) / max(0.001, shoulder_y - top)
        return dx <= half_w * t + (2.0 if inset == 0 else 1.5)
    if y <= waist_y:
        return dx <= half_w
    t = (y - waist_y) / max(0.001, bottom - waist_y)
    # Kavisli alt uç
    max_x = half_w * math.cos(t * math.pi * 0.5) ** 0.85
    return dx <= max_x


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

            if in_shield(x, y, 0.0):
                col = lerp_col(EMERALD, SKY, (y - 18.0) / 72.0)

            if in_shield(x, y, 4.8):
                col = SHIELD_BG

            # Kilit halkası
            dist_arch = math.hypot(x - 54.0, y - 44.0)
            in_arch = (y <= 50.0 and 6.8 <= dist_arch <= 11.2) or (
                44.0 <= y <= 50.5 and (42.8 <= x <= 47.2 or 60.8 <= x <= 65.2)
            )
            if in_arch:
                col = SKY

            # Kilit gövdesi
            if in_round_rect(x, y, 39.0, 49.0, 69.0, 70.0, 3.0):
                col = lerp_col(SKY, CYAN, (x - 39.0) / 30.0)

            # Anahtar deliği
            if math.hypot(x - 54.0, y - 56.5) <= 2.8 or (52.4 <= x <= 55.6 and 58.0 <= y <= 65.0):
                col = SHIELD_BG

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
