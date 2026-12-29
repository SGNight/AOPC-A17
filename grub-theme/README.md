# AOPC GRUB theme

The GRUB menu theme for AOPC: the wave / window / right / dark variant of
[Elegant-grub2-themes](https://github.com/vinceliuice/Elegant-grub2-themes) at
1080p, cut down to the AOPC icon and logo, with the desktop image and overlay
rebuilt from AOPC artwork.

Upstream commit: `f8a8d41c8f306f8bdfae41db1a425cf0a2451477` (2026-06-23).
Upstream's own install produces the same tree with
`./install.sh -t wave -p window -i right -c dark -s 1080p`.

## Files and sources

| File | From upstream | Note |
|---|---|---|
| `theme.txt` | `config/theme-window-right-dark-1080p.txt` | unchanged |
| `background.jpg` | AOPC | built by `make-background.py` from the AOPC wallpaper |
| `info.png` | AOPC | upstream overlay with two regions cleared by `make-info.py` |
| `select_c.png`, `select_e.png`, `select_w.png` | AOPC | rebuilt by `make-select.py` from `source/select_*-wave-dark.png` in a darker Android green (`#2E7D32`) so the theme's white selected text is legible on the band |
| `terminus-14.pf2` | `common/terminus-14.pf2` | the theme's terminal font |
| `unifont-16.pf2` | `common/unifont-16.pf2` | the theme's item font (2.5 MB, and the reason the tree is 2.7 MB) |
| `logo.png` | AOPC | the green Android robot, 448x448, where upstream ships `Default.png` |
| `icons/aopc.png` | AOPC | the same robot at 32x32, the menu entry icon |
| `logo.svg` | AOPC | the source of the two PNGs above |
| `make-info.py` | AOPC | rebuilds `info.png` from `source/window-right-1080p.png` |
| `make-background.py` | AOPC | rebuilds `background.jpg` from `source/macos-background.jpg` |
| `make-select.py` | AOPC | rebuilds the `select_*.png` overlays from the upstream sources |
| `source/window-right-1080p.png` | `assets-other/other-1080p/window-right.png` | upstream overlay, untouched |
| `source/select_c-wave-dark.png`, `source/select_e-wave-dark.png`, `source/select_w-wave-dark.png` | `assets-other/other-1080p/select_*-wave-dark.png` | upstream selected-item overlays, untouched |
| `source/macos-background.jpg` | AOPC | the wallpaper source, 6000x4000 |

`source/`, the `make-*.py` scripts, `README.md` and `LICENSE` are sources, not
menu assets: the ESP does not carry them, and `tools/precheck.sh` verifies
that.

## Removed upstream assets

Upstream ships 78 distro icons in `icons/` and a mountain `Default.png` as the
logo. Neither belongs on AOPC: the menu has one vendor, AOPC, so `icons/`
holds only `aopc.png` and the logo is the Android robot.

Two elements were also removed from upstream's overlay `info.png`:

- the VINCE watermark at top right;
- the "Select Your System" pill next to it.

Both are baked into the overlay's pixels, so they are removed by clearing the
alpha of their two regions. GRUB composites the overlay over the desktop
image, so a transparent region shows the wallpaper through. The regions' RGB
is filled with the desktop image's own pixels, so the file also reads
correctly in a viewer that ignores alpha. `make-info.py` does this from the
pristine upstream file, so the edit is reproducible and the upstream original
stays in the tree:

```sh
cd grub-theme && python3 make-info.py
```

The bottom shortcut hints ("Press the Shortcut Key to Enable the Function")
are upstream's and are kept as part of the theme.

## Background image

`background.jpg` is the theme's desktop image, drawn by GRUB behind
everything else. `make-background.py` builds it from
`source/macos-background.jpg` (6000x4000), in the shape of the upstream
artwork: the wallpaper blurred as a backdrop, with a smaller sharp window in
front of it.

The geometry is upstream's, and `theme.txt` is laid out against it. The menu
panel, logo and countdown are placed by screen percentages, so the window must
stay where upstream put it:

```
screen          1920x1080
window          x 320..1600, y 140..940   rounded, radius 32
menu panel      x 320..959                flat, where gfxmenu draws
artwork pane    x 959..1580, y 160..920   rounded, radius 20
```

The panel is flat (`#22202b`). The artwork pane and backdrop are the same
wallpaper: sharp inside the window, blurred outside. The pane takes a portrait
crop of the wallpaper (the full height of the source, as wide as the pane's
aspect requires) and the backdrop uses the whole image cover-cropped to the
screen.

```sh
cd grub-theme && python3 make-background.py
```

The JPEG is written 4:4:4 without chroma subsampling, like upstream's file:
GRUB's decoder reads it in that format.

## Logo

`logo.svg` is the green (`#3DDC84`) Android robot from the AOPC icon set. The
PNGs are rendered from it with librsvg because ImageMagick's internal MSVG
renderer ignores `viewBox` and crops the result:

```sh
python3 - <<'EOF'
import gi, cairo, warnings
gi.require_version('Rsvg', '2.0')
from gi.repository import Rsvg
warnings.filterwarnings('ignore')
handle = Rsvg.Handle.new_from_file('grub-theme/logo.svg')
has_w, iw, ih = handle.get_intrinsic_size_in_pixels()
scale = 448 / iw
surface = cairo.ImageSurface(cairo.FORMAT_ARGB32, 448, 448)
ctx = cairo.Context(surface); ctx.scale(scale, scale)
handle.render_cairo(ctx)
surface.write_to_png('grub-theme/logo.png')
EOF
```

The icon is the same drawing at 32x32. `get_intrinsic_size_in_pixels()`
returns a three-tuple `(has_width, width, height)`; unpacking it as two or four
values fails.

## Installation and GRUB usage

`tools/mkdisk.sh` copies the menu assets onto the ESP as `/themes/grub-theme`
and the ESP's `grub.cfg` points GRUB's `theme` variable at `theme.txt` in it.
The menu entries carry `--class aopc`, which is how GRUB finds
`icons/aopc.png`: the icon manager looks for `<theme-dir>/icons/<class>.png`.

## Licence

Upstream is GPL-3.0 and its licence text is in `LICENSE` next to this file.
AOPC's own code stays Apache-2.0; these assets are third-party artwork and
keep their own licence. `logo.svg`, `logo.png`, `icons/aopc.png`,
`background.jpg` and the wallpaper behind it are AOPC artwork.
