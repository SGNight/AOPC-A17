#!/usr/bin/env python3
"""Rebuild grub-theme/background.jpg from the owner's wallpaper.

The theme's layout is upstream's 1080p window-right artwork, and theme.txt
positions the menu, the logo and the countdown against it, so the geometry
below is not free: it is what the menu is laid out for.

    screen          1920x1080
    window          x 320..1600, y 140..940   rounded, radius 32
    menu panel      x 320..959                flat, where gfxmenu draws
    artwork pane    x 959..1580, y 160..920   rounded, radius 20

The panel is flat, so nothing behind it matters.  The artwork pane and the
backdrop are the same wallpaper: sharp inside the window, blurred outside it,
the way the upstream theme shows its wave.  The source is a 6000x4000 macOS
desktop wallpaper; the pane takes a portrait crop of it and the backdrop the
whole of it, cover-cropped to the screen.

The JPEG is written 4:4:4 with no chroma subsampling, like upstream's file:
GRUB's own decoder reads the file, and this is the format it ships in.
"""

import argparse
import os

from PIL import Image, ImageDraw, ImageFilter

HERE = os.path.dirname(os.path.abspath(__file__))
SRC = os.path.join(HERE, 'source', 'macos-background.jpg')
DST = os.path.join(HERE, 'background.jpg')

SCREEN = (1920, 1080)
WINDOW = (320, 140, 1600, 940)
PANEL = (320, 140, 959, 940)
ART = (959, 160, 1580, 920)
WINDOW_RADIUS = 32
ART_RADIUS = 20
PANEL_COLOR = (34, 32, 43)

# The wallpaper is blurred hard for the backdrop: down to a tenth of the
# width and back up, then a blur on top, which is upstream's glass look.
BACKDROP_SMALL = (192, 108)
BACKDROP_BLUR = 26

# The window floats: it casts a soft shadow on the backdrop.
SHADOW_OFFSET = (0, 10)
SHADOW_BLUR = 30
SHADOW_ALPHA = 150

# Where the portrait crop for the artwork pane starts, in source pixels.  The
# crop is the full height of the wallpaper and as wide as the pane's aspect
# asks for, so this chooses which part of the wave lands in the window.
ART_CROP_X = 1365


def cover(im, size):
    """Scale im up until it covers size, then crop the overflow away."""
    tw, th = size
    w, h = im.size
    scale = max(tw / float(w), th / float(h))
    nw = max(tw, int(round(w * scale)))
    nh = max(th, int(round(h * scale)))
    im = im.resize((nw, nh), Image.LANCZOS)
    left = (nw - tw) // 2
    top = (nh - th) // 2
    return im.crop((left, top, left + tw, top + th))


def rounded_mask(size, box, radius):
    mask = Image.new('L', size, 0)
    ImageDraw.Draw(mask).rounded_rectangle(box, radius=radius, fill=255)
    return mask


def build(src, art_crop_x):
    screen = Image.new('RGB', SCREEN, (0, 0, 0))
    art_w = ART[2] - ART[0]
    art_h = ART[3] - ART[1]

    # The backdrop: the whole wallpaper, cover-cropped to the screen and
    # blurred until it is a colour field.
    backdrop = cover(src, SCREEN)
    backdrop = backdrop.resize(BACKDROP_SMALL, Image.LANCZOS)
    backdrop = backdrop.resize(SCREEN, Image.LANCZOS)
    backdrop = backdrop.filter(ImageFilter.GaussianBlur(BACKDROP_BLUR))
    screen.paste(backdrop, (0, 0))

    # The window's shadow, on the backdrop.
    shadow = Image.new('L', SCREEN, 0)
    shadow.paste(rounded_mask(SCREEN, WINDOW, WINDOW_RADIUS), SHADOW_OFFSET)
    shadow = shadow.filter(ImageFilter.GaussianBlur(SHADOW_BLUR))
    shadow = shadow.point(lambda a: a * SHADOW_ALPHA // 255)
    screen.paste(Image.new('RGB', SCREEN, (0, 0, 0)), (0, 0), shadow)

    # The window is one flat dark panel: the menu's half, and the frame
    # around the artwork pane.
    panel = Image.new('RGB', SCREEN, PANEL_COLOR)
    screen.paste(panel, (0, 0), rounded_mask(SCREEN, WINDOW, WINDOW_RADIUS))

    # The artwork: a crop of the wallpaper the full height of the source and
    # as wide as the pane's aspect asks for, so the pane shows the
    # wallpaper's own proportions.
    crop_h = src.size[1]
    crop_w = min(int(round(crop_h * art_w / float(art_h))), src.size[0])
    x = min(max(0, art_crop_x), src.size[0] - crop_w)
    crop = src.crop((x, 0, x + crop_w, crop_h))
    crop = crop.resize((art_w, art_h), Image.LANCZOS)
    art_mask = rounded_mask((art_w, art_h), (0, 0, art_w, art_h), ART_RADIUS)
    screen.paste(crop, (ART[0], ART[1]), art_mask)

    return screen


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--src', default=SRC)
    ap.add_argument('--dst', default=DST)
    ap.add_argument('--crop-x', type=int, default=ART_CROP_X,
                    help='left edge of the artwork crop, in source pixels')
    ap.add_argument('--quality', type=int, default=90)
    args = ap.parse_args()

    src = Image.open(args.src).convert('RGB')
    out = build(src, args.crop_x)
    out.save(args.dst, quality=args.quality, subsampling=0, optimize=True)
    print('background.jpg rebuilt: %dx%d from %s, artwork crop at x=%d' %
          (out.size[0], out.size[1], os.path.basename(args.src), args.crop_x))


if __name__ == '__main__':
    main()
