#!/usr/bin/env python3
"""Makes SB3Utage Launcher's icon from the Android app's launcher icon, so both look the same.

python -I pc-launcher/tools/make-icon.py   (from the repository's root; needs Pillow)

The Android icon is an adaptive icon (app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml): the foreground
picture (mipmap-xxxhdpi/ic_launcher_foreground.png, 108 dp) over the background colour ic_launcher_background
(values/colors.xml). A launcher shows its middle 72 dp, masked to a shape. Here: the foreground over that colour,
its middle two thirds, as a rounded square, written as
  pc-launcher/src/Launcher/app.ico    the exe's icon (16 to 256 px)
  pc-launcher/src/Launcher/icon.png   256 px, the window header's logo
"""
import re
from pathlib import Path

from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parents[2]
RES = ROOT / 'app' / 'src' / 'main' / 'res'
OUT = ROOT / 'pc-launcher' / 'src' / 'Launcher'


def background_colour():
    text = (RES / 'values' / 'colors.xml').read_text(encoding='utf-8')
    argb = re.search(r'name="ic_launcher_background">#([0-9A-Fa-f]{8})<', text).group(1)
    return tuple(int(argb[i:i + 2], 16) for i in (2, 4, 6, 0))  # RGBA


def main():
    foreground = Image.open(RES / 'mipmap-xxxhdpi' / 'ic_launcher_foreground.png').convert('RGBA')
    icon = Image.new('RGBA', foreground.size, background_colour())
    icon.alpha_composite(foreground)
    side = foreground.width
    inset = side // 6  # 18 of 108 dp on each side: what a launcher masks away
    icon = icon.crop((inset, inset, side - inset, side - inset)).resize((1024, 1024), Image.LANCZOS)
    # A rounded square, drawn large and scaled down for smooth corners.
    mask = Image.new('L', icon.size, 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, icon.width - 1, icon.height - 1), radius=int(icon.width * 0.22), fill=255)
    icon.putalpha(mask)
    big = icon.resize((256, 256), Image.LANCZOS)
    big.save(OUT / 'icon.png', optimize=True)
    big.save(OUT / 'app.ico', sizes=[(16, 16), (20, 20), (24, 24), (32, 32), (40, 40), (48, 48), (64, 64), (128, 128), (256, 256)])
    print('wrote', OUT / 'icon.png', 'and', OUT / 'app.ico')


if __name__ == '__main__':
    main()
