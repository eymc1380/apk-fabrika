import math
import os
import struct
import zlib

BG_TOP = (8, 15, 32)       # #080f20
BG_BOT = (18, 28, 56)      # #121c38
CYAN = (56, 189, 248)      # #38bdf8
BLUE = (59, 130, 246)      # #3b82f6
VIOLET = (168, 85, 247)    # #a855f7
WHITE = (248, 250, 252)    # #f8fafc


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


def lerp(a, b, t):
    return int(round(a + (b - a) * max(0.0, min(1.0, t))))


def lerp_rgb(c1, c2, t):
    return (lerp(c1[0], c2[0], t), lerp(c1[1], c2[1], t), lerp(c1[2], c2[2], t))


def dist_segment(px, py, x1, y1, x2, y2):
    dx, dy = x2 - x1, y2 - y1
    if dx == 0 and dy == 0:
        return math.hypot(px - x1, py - y1)
    t = max(0.0, min(1.0, ((px - x1) * dx + (py - y1) * dy) / (dx * dx + dy * dy)))
    return math.hypot(px - (x1 + t * dx), py - (y1 + t * dy))


def blend(dst, src, alpha):
    a = max(0.0, min(1.0, alpha))
    return (
        int(dst[0] * (1.0 - a) + src[0] * a),
        int(dst[1] * (1.0 - a) + src[1] * a),
        int(dst[2] * (1.0 - a) + src[2] * a),
        min(255, int(dst[3] + 255 * a * (1.0 - dst[3] / 255.0))),
    )


def render_icon(size, round_mask=False, transparent_bg=False):
    buf = bytearray(size * size * 4)
    cx, cy = 54.0, 54.0

    for py in range(size):
        for px in range(size):
            x = (px + 0.5) * 108.0 / size
            y = (py + 0.5) * 108.0 / size

            if round_mask and math.hypot(x - cx, y - cy) > 51.5:
                continue

            if transparent_bg:
                col = (0, 0, 0, 0)
            else:
                gt = y / 108.0
                bg_rgb = lerp_rgb(BG_TOP, BG_BOT, gt)
                # Subtle radial glow behind emblem
                d_center = math.hypot(x - cx, y - cy)
                glow = max(0.0, 1.0 - d_center / 44.0) * 0.25
                bg_rgb = lerp_rgb(bg_rgb, BLUE, glow)
                col = (bg_rgb[0], bg_rgb[1], bg_rgb[2], 255)

            # Tilted orbital ring around the A-prism
            dx = x - cx
            dy = y - cy
            ang = -0.38
            rx = dx * math.cos(ang) - dy * math.sin(ang)
            ry = dx * math.sin(ang) + dy * math.cos(ang)
            ellipse_val = math.hypot(rx / 31.0, ry / 13.5)
            ring_dist = abs(ellipse_val - 1.0) * 20.0
            if ring_dist < 1.9:
                t_ring = (x - 24.0) / 60.0
                ring_rgb = lerp_rgb(CYAN, VIOLET, t_ring)
                alpha = max(0.0, min(1.0, (1.9 - ring_dist) / 1.1)) * 0.85
                col = blend(col, ring_rgb, alpha)

            # Bold stylized "A" Antigravity chevron legs
            d_left = dist_segment(x, y, 54.0, 26.0, 33.0, 77.0)
            d_right = dist_segment(x, y, 54.0, 26.0, 75.0, 77.0)
            d_bar = dist_segment(x, y, 42.5, 61.5, 65.5, 61.5)

            d_leg = min(d_left, d_right)
            if d_leg < 5.4:
                t_g = (y - 26.0) / 51.0
                leg_rgb = lerp_rgb(CYAN, VIOLET, t_g)
                alpha = max(0.0, min(1.0, (5.4 - d_leg) / 1.2))
                col = blend(col, leg_rgb, alpha)
            elif d_bar < 3.6:
                bar_rgb = lerp_rgb(CYAN, BLUE, (x - 42.0) / 24.0)
                alpha = max(0.0, min(1.0, (3.6 - d_bar) / 1.0))
                col = blend(col, bar_rgb, alpha)

            # Bright apex spark dot
            d_spark = math.hypot(x - 54.0, y - 24.0)
            if d_spark < 4.0:
                alpha = max(0.0, min(1.0, (4.0 - d_spark) / 1.4))
                col = blend(col, WHITE, alpha)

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
    main(sys.argv[1] if len(sys.argv) > 1 else "app/src/main/res")
