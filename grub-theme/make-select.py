#!/usr/bin/env python3
"""Rebuild grub-theme/select_*.png from upstream's, in the port's accent.

The three selection images -- the band behind the highlighted menu entry and
the two ends of it -- are upstream's Elegant artwork, and upstream's accent is
a salmon orange (#F39468).  On this port the accent is Android's green, the
same green the AOPC logo and the icon are drawn in, so the highlighted entry
belongs to the same palette as the robot beside it.

The accent is one step darker than the logo's (#2E7D32 against the logo's
#3DDC84) because the band sits behind WHITE text -- the theme's
selected_item_color.  Android's green is a light one: white on #3DDC84 is
1.8:1, which is why the selected entry read as unreadable on the real
screen.  Material Green 800 is 5.1:1 against white, so the text is plainly
legible and the band is still unmistakably a green one.  Darker than this
(#1B5E20, 7.9:1) and the band starts to sink into the theme's own
#242424 desktop and the selection stops reading as a selection.

Only the colour changes: the alpha of every pixel is kept exactly, so the
anti-aliased edges stay where upstream put them and the shape of the band is
untouched.  The originals live in source/, so the change is reproducible and
upstream's own files stay in the tree.

    cd grub-theme && python3 make-select.py
"""

import os

from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))

# Upstream's accent, and the port's.
UPSTREAM = (243, 148, 104)   # #F39468
ACCENT = (46, 125, 50)       # #2E7D32 -- Material Green 800, dark enough for white text

# The three images: the band, and its two ends.
IMAGES = ('select_c', 'select_e', 'select_w')


def is_accent(rgb):
    """True for a pixel that is upstream's accent, however it is blended.

    Upstream's band is one flat colour and the edges are that colour with a
    falling alpha, so the test is a hue test: warm enough to be the orange,
    and not the grey of the transparent pixels (which carry the RGB of
    whatever was behind them, and never have any alpha of their own).
    """
    r, g, b = rgb
    return r > b + 60 and r >= g


def main():
    for name in IMAGES:
        src = os.path.join(HERE, 'source', name + '-wave-dark.png')
        dst = os.path.join(HERE, name + '.png')
        im = Image.open(src).convert('RGBA')
        px = im.load()
        changed = 0
        for y in range(im.size[1]):
            for x in range(im.size[0]):
                r, g, b, a = px[x, y]
                if a == 0:
                    continue
                if is_accent((r, g, b)):
                    px[x, y] = (ACCENT[0], ACCENT[1], ACCENT[2], a)
                    changed += 1
        im.save(dst, optimize=True)
        print('%s rebuilt: %d pixels in #%02X%02X%02X' % (
            name, changed, ACCENT[0], ACCENT[1], ACCENT[2]))


if __name__ == '__main__':
    main()
