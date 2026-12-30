# Draws the W2-Pitch launcher icon (dark square, yellow strike zone, ball).
import os, sys
from PIL import Image, ImageDraw

OUT = sys.argv[1]
BG = (14, 17, 22, 255)
YEL = (255, 201, 60, 255)
WHITE = (240, 244, 248, 255)
RED = (255, 107, 94, 255)

def draw_fg(d, s, ox=0, oy=0, scale=1.0):
    # zone box with 3x3 grid, ball in the middle-right cell
    c = s / 2
    zw = s * 0.42 * scale
    zh = s * 0.50 * scale
    x0, y0 = ox + c - zw / 2, oy + c - zh / 2
    x1, y1 = x0 + zw, y0 + zh
    lw = max(2, int(s * 0.035 * scale))
    d.rectangle([x0, y0, x1, y1], outline=YEL, width=lw)
    tl = max(1, int(lw * 0.45))
    for i in (1, 2):
        xx = x0 + zw * i / 3
        yy = y0 + zh * i / 3
        d.line([xx, y0, xx, y1], fill=(255, 201, 60, 150), width=tl)
        d.line([x0, yy, x1, yy], fill=(255, 201, 60, 150), width=tl)
    r = s * 0.11 * scale
    bx, by = x0 + zw * 0.62, y0 + zh * 0.45
    d.ellipse([bx - r, by - r, bx + r, by + r], fill=WHITE)
    sw = max(1, int(s * 0.012 * scale))
    d.arc([bx - r * 1.55, by - r * 0.8, bx - r * 0.25, by + r * 0.8], -55, 55, fill=RED, width=sw)
    d.arc([bx + r * 0.25, by - r * 0.8, bx + r * 1.55, by + r * 0.8], 125, 235, fill=RED, width=sw)

def legacy(size):
    big = size * 4
    im = Image.new("RGBA", (big, big), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    d.rounded_rectangle([0, 0, big - 1, big - 1], radius=int(big * 0.22), fill=BG)
    draw_fg(d, big)
    return im.resize((size, size), Image.LANCZOS)

def foreground(size):
    big = size * 4
    im = Image.new("RGBA", (big, big), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    draw_fg(d, big, scale=0.62)
    return im.resize((size, size), Image.LANCZOS)

dens = {"mdpi": 1, "hdpi": 1.5, "xhdpi": 2, "xxhdpi": 3, "xxxhdpi": 4}
for name, f in dens.items():
    folder = os.path.join(OUT, "mipmap-" + name)
    os.makedirs(folder, exist_ok=True)
    legacy(int(48 * f)).save(os.path.join(folder, "ic_launcher.png"))
    foreground(int(108 * f)).save(os.path.join(folder, "ic_launcher_fg.png"))
legacy(512).save(os.path.join(os.path.dirname(os.path.abspath(__file__)), "icon-512.png"))
