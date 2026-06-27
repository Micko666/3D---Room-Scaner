#!/usr/bin/env python3
"""Generate a labeled equirectangular test panorama to verify the 360 viewer.

Mapping used by the app: u = lon/(2pi)+0.5 (lon 0 = +Z = FRONT at image center),
v = 0.5 - lat/pi (top = up). Front is at the horizontal center."""
import sys
from PIL import Image, ImageDraw, ImageFont

W, H = 2048, 1024
img = Image.new("RGB", (W, H))
d = ImageDraw.Draw(img)

# Sky -> ground vertical gradient
for y in range(H):
    t = y / H
    if t < 0.5:  # sky
        c = (int(40 + 80 * t), int(110 + 120 * t), int(200 - 60 * t))
    else:        # ground
        g = (t - 0.5) * 2
        c = (int(110 - 40 * g), int(90 - 30 * g), int(70 - 30 * g))
    d.line([(0, y), (W, y)], fill=c)

# Colored sector tint per 90° to make rotation obvious
sectors = [((0.375, 0.625), (60, 180, 120, 60), "FRONT"),   # around u=0.5
           ((0.625, 0.875), (200, 150, 60, 60), "RIGHT"),   # u=0.75
           ((0.125, 0.375), (70, 130, 200, 60), "LEFT")]    # u=0.25
ov = Image.new("RGBA", (W, H), (0, 0, 0, 0))
od = ImageDraw.Draw(ov)
for (u0, u1), col, _ in sectors:
    od.rectangle([u0 * W, 0, u1 * W, H], fill=col)
img = Image.alpha_composite(img.convert("RGBA"), ov).convert("RGB")
d = ImageDraw.Draw(img)

# Grid: every 30° lon and lat
for k in range(0, 13):
    x = k * W // 12
    d.line([(x, 0), (x, H)], fill=(255, 255, 255), width=1)
for k in range(0, 7):
    y = k * H // 6
    d.line([(0, y), (W, y)], fill=(255, 255, 255), width=1)
d.line([(0, H // 2), (W, H // 2)], fill=(255, 255, 0), width=3)  # horizon

def font(sz):
    try:
        return ImageFont.truetype("arialbd.ttf", sz)
    except Exception:
        try:
            return ImageFont.truetype("arial.ttf", sz)
        except Exception:
            return ImageFont.load_default()

def label(text, u, v, sz=70, col=(255, 255, 255)):
    f = font(sz)
    bb = d.textbbox((0, 0), text, font=f)
    w, h = bb[2] - bb[0], bb[3] - bb[1]
    d.text((u * W - w / 2, v * H - h / 2), text, fill=col, font=f,
           stroke_width=4, stroke_fill=(0, 0, 0))

label("FRONT", 0.50, 0.5)
label("RIGHT", 0.75, 0.5)
label("LEFT", 0.25, 0.5)
label("BACK", 0.00, 0.5)
label("BACK", 1.00, 0.5)
label("UP", 0.50, 0.12, 90, (255, 255, 0))
label("DOWN", 0.50, 0.88, 90, (255, 255, 0))

out = sys.argv[1] if len(sys.argv) > 1 else "test_pano.jpg"
img.save(out, "JPEG", quality=92)
print(f"wrote {out} ({W}x{H})")
