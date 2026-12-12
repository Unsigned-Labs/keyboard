#!/usr/bin/env python3
"""Regenerate the keyboard's ᚒ assets with Python 3 and Pillow; no glyph fonts needed."""

import argparse
from io import BytesIO
from pathlib import Path
import sys

from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parents[1]
INK = "#171717"
PAPER = "#ffffff"
DEBUG_BG = "#f59e0b"
DEBUG_BORDER = "#b45309"
SIZE = 32

# U+1692: three upright strokes crossing the horizontal Ogham stemline.
OUTLINE = (
    (4, 14), (8, 14), (8, 9), (12, 9), (12, 14), (14, 14), (14, 9),
    (18, 9), (18, 14), (20, 14), (20, 9), (24, 9), (24, 14), (28, 14),
    (28, 18), (24, 18), (24, 23), (20, 23), (20, 18), (18, 18), (18, 23),
    (14, 23), (14, 18), (12, 18), (12, 23), (8, 23), (8, 18), (4, 18),
)


def svg():
    path = "M" + " ".join(f"{x} {y}" for x, y in OUTLINE) + "Z"
    return (
        '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 32 32" role="img">\n'
        '  <title>ᚒ</title>\n'
        f'  <rect width="32" height="32" rx="7" fill="{INK}"/>\n'
        f'  <path d="{path}" fill="{PAPER}"/>\n'
        '</svg>\n'
    ).encode()


def render(width, height, mark_size, badge):
    # Draw at 4× resolution so even the toolbar's 16 px icon is antialiased.
    scale = 4
    image = Image.new("RGBA" if badge else "RGB", (width * scale, height * scale),
                      (0, 0, 0, 0) if badge else INK)
    draw = ImageDraw.Draw(image)
    if badge:
        draw.rounded_rectangle((0, 0, width * scale - 1, height * scale - 1),
                               radius=7 * width * scale / SIZE, fill=INK)
    x0 = (width - mark_size) * scale / 2
    y0 = (height - mark_size) * scale / 2
    unit = mark_size * scale / SIZE
    draw.polygon([(round(x0 + x * unit), round(y0 + y * unit)) for x, y in OUTLINE],
                 fill=PAPER)
    return image.resize((width, height), Image.Resampling.LANCZOS)


def icon(size):
    return render(size, size, size, badge=True)


def debug_icon(size):
    scale = 4
    px = size * scale
    image = Image.new("RGBA", (px, px), (0, 0, 0, 0))
    draw = ImageDraw.Draw(image)
    unit = px / SIZE
    radius = 7 * unit
    draw.rounded_rectangle((0, 0, px - 1, px - 1), radius=radius, fill=DEBUG_BG)
    inset = round(1.5 * unit)
    draw.rounded_rectangle(
        (inset, inset, px - 1 - inset, px - 1 - inset),
        radius=max(1.0, radius - inset),
        outline=DEBUG_BORDER,
        width=max(2, round(1.25 * unit)),
    )
    draw.polygon([(round(x * unit), round(y * unit)) for x, y in OUTLINE], fill=INK)
    return image.resize((size, size), Image.Resampling.LANCZOS)


def image_bytes(image, fmt="PNG", **kwargs):
    with BytesIO() as output:
        image.save(output, format=fmt, optimize=True, **kwargs)
        return output.getvalue()


def assets():
    web = Path("apps/web")
    extension = Path("apps/extension/src")
    android = Path("apps/android/app/src/main/res")
    android_debug = Path("apps/android/app/src/debug/res")
    yield web / "public/keyboard-icon.svg", svg()
    yield web / "public/keyboard-social.png", image_bytes(render(1200, 630, 416, badge=False))
    yield web / "src/app/favicon.ico", image_bytes(icon(48), "ICO", sizes=[(16, 16), (32, 32), (48, 48)])
    yield extension / "assets/keyboard-icon.svg", svg()
    for size in (16, 32, 48, 128):
        yield extension / f"icons/keyboard-{size}.png", image_bytes(icon(size))
    for density, size in [("mdpi", 48), ("hdpi", 72), ("xhdpi", 96), ("xxhdpi", 144), ("xxxhdpi", 192)]:
        yield android / f"mipmap-{density}/ic_launcher.png", image_bytes(icon(size))
        yield android_debug / f"mipmap-{density}/ic_launcher.png", image_bytes(debug_icon(size))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="verify files without writing them")
    args = parser.parse_args()
    stale = []
    for path, content in assets():
        target = ROOT / path
        if args.check:
            if not target.is_file() or target.read_bytes() != content:
                stale.append(path)
        else:
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(content)
    if stale:
        print("Stale brand assets:", *stale, sep="\n", file=sys.stderr)
    return bool(stale)


if __name__ == "__main__":
    sys.exit(main())
