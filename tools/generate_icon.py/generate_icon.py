"""Generate the Fils app icon: black leather, white serif 'fils', gold dot.

Same style as the previous 'amm.' icon. Output is a 1024x1024 RGB PNG
(no alpha, as required for the iOS marketing icon).
Usage: python3 tools/generate_icon.py [font.ttf] [output.png]
"""
import os
import random
import sys

from PIL import Image, ImageDraw, ImageFilter, ImageFont

SIZE = 1024
OUT = sys.argv[2] if len(sys.argv) > 2 else "Assets.xcassets/AppIcon.appiconset/icon-1024.png"
FONT_CANDIDATES = [
    sys.argv[1] if len(sys.argv) > 1 else "",
    "PlayfairDisplay.ttf",
    "/usr/share/fonts/truetype/dejavu/DejaVuSerif-Bold.ttf",
    "/usr/share/fonts/truetype/dejavu/DejaVuSerif.ttf",
    "/System/Library/Fonts/Supplemental/Georgia Bold.ttf",
    "/System/Library/Fonts/Supplemental/Georgia.ttf",
]


def leather():
    random.seed(42)
    grad = Image.linear_gradient("L").resize((SIZE, SIZE))
    top, bottom = (26, 26, 28), (5, 5, 6)
    img = Image.composite(Image.new("RGB", (SIZE, SIZE), bottom),
                          Image.new("RGB", (SIZE, SIZE), top), grad)
    mottle = Image.effect_noise((128, 128), 40).resize((SIZE, SIZE), Image.BICUBIC)
    mottle = mottle.filter(ImageFilter.GaussianBlur(24))
    img = Image.blend(img, Image.merge("RGB", (mottle, mottle, mottle)), 0.16)
    grain = Image.effect_noise((SIZE, SIZE), 34).filter(ImageFilter.GaussianBlur(0.7))
    img = Image.blend(img, Image.merge("RGB", (grain, grain, grain)), 0.20)
    overlay = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
    d = ImageDraw.Draw(overlay)
    for _ in range(9000):
        x, y = random.randrange(SIZE), random.randrange(SIZE)
        r = random.uniform(0.6, 2.4)
        shade = random.choice([(0, 0, 0, 70), (70, 70, 74, 46), (42, 42, 46, 55)])
        d.ellipse([x - r, y - r, x + r, y + r], fill=shade)
    for _ in range(1400):
        x, y = random.randrange(SIZE), random.randrange(SIZE)
        length = random.uniform(4, 18)
        shade = random.choice([(0, 0, 0, 60), (64, 64, 68, 38)])
        d.line([x, y, x + length * random.uniform(-1, 1), y + length * random.uniform(-1, 1)], fill=shade, width=1)
    overlay = overlay.filter(ImageFilter.GaussianBlur(0.6))
    img = Image.alpha_composite(img.convert("RGBA"), overlay).convert("RGB")
    mask = Image.new("L", (SIZE, SIZE), 0)
    md = ImageDraw.Draw(mask)
    md.ellipse([-SIZE * 0.25, -SIZE * 0.35, SIZE * 1.25, SIZE * 1.15], fill=255)
    mask = mask.filter(ImageFilter.GaussianBlur(180))
    dark = Image.new("RGB", (SIZE, SIZE), (2, 2, 3))
    return Image.composite(img, dark, mask)


def load_font(size):
    for path in FONT_CANDIDATES:
        if path and os.path.exists(path):
            font = ImageFont.truetype(path, size)
            try:
                font.set_variation_by_axes([620])
            except Exception:
                pass
            return font
    raise SystemExit("No serif font found; pass a .ttf path as the first argument")


def main():
    img = leather()
    draw = ImageDraw.Draw(img)
    target_width = 470
    size = 300
    while True:
        font = load_font(size)
        width = draw.textlength("fils.", font=font)
        if abs(width - target_width) < 4:
            break
        size = max(10, int(size * target_width / width))
    bbox = draw.textbbox((0, 0), "fils.", font=font)
    x = (SIZE - width) / 2 - bbox[0]
    y = (SIZE - (bbox[3] - bbox[1])) / 2 - bbox[1]
    shadow = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
    sd = ImageDraw.Draw(shadow)
    sd.text((x, y + 4), "fils.", font=font, fill=(0, 0, 0, 170))
    img = Image.alpha_composite(img.convert("RGBA"), shadow.filter(ImageFilter.GaussianBlur(5)))
    draw = ImageDraw.Draw(img)
    draw.text((x, y), "fils", font=font, fill=(246, 243, 236, 255))
    dot_x = x + draw.textlength("fils", font=font)
    draw.text((dot_x, y), ".", font=font, fill=(201, 162, 39, 255))
    img.convert("RGB").save(OUT, "PNG")
    print(f"Wrote {OUT} ({SIZE}x{SIZE})")


if __name__ == "__main__":
    main()
