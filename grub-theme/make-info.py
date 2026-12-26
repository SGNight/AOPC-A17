#!/usr/bin/env python3
"""Rebuild grub-theme/info.png from the pristine upstream overlay.

The upstream window-right overlay carries two things this port does not want:
the "Select Your System" pill (upstream's submenu back-button) and the
author's VINCE watermark.  Both are baked into the pixels, so they are removed
by clearing the alpha of their two regions -- GRUB composites the overlay over
the desktop image, so a transparent region shows the wave through.

The regions' RGB is filled with the desktop image's own pixels so the file also
reads correctly in a viewer that ignores the alpha channel.
"""

import os

from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
SRC = os.path.join(HERE, 'source', 'window-right-1080p.png')
DST = os.path.join(HERE, 'info.png')
BG = os.path.join(HERE, 'background.jpg')

# (x0, x1) of the two regions, and the rows they sit in.
REGIONS = [(990, 1166), (1386, 1551)]
ROWS = (186, 234)


def main():
    src = Image.open(SRC).convert('RGBA')
    bg = Image.open(BG).convert('RGB')
    px = src.load()
    bgpx = bg.load()
    cleared = 0
    for y in range(ROWS[0], ROWS[1]):
        for x0, x1 in REGIONS:
            for x in range(x0, x1):
                if px[x, y][3]:
                    cleared += 1
                px[x, y] = (bgpx[x, y][0], bgpx[x, y][1], bgpx[x, y][2], 0)
    src.save(DST, optimize=True)
    print('info.png rebuilt: %d opaque pixels cleared, alpha left at 0' % cleared)


if __name__ == '__main__':
    main()
