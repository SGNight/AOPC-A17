#!/usr/bin/env bash
# shellcheck shell=bash
# build-grub.sh -- the port's own GRUB, and the ESP loader built from it.
#
# WHY THE PORT BUILDS ITS OWN GRUB
#
# Stock GRUB puts a black frame on the display every time it draws a menu.
# grub_gfxmenu_view_draw() clears the screen and presents that cleared buffer
# BEFORE it repaints (grub-core/gfxmenu/view.c, the swap right after the
# fill_rect).  Drawing the first menu is invisible -- the screen still holds
# whatever the firmware left -- but opening a SUBMENU blanks the menu that was
# on the screen and paints it again, and that flash is what the port's owner
# reported as the menu "reloading the whole grub".
#
# patches/grub/0001-*.patch takes the intermediate frame out: the cleared
# buffer is still cleared, but it is presented only when the new menu is
# complete, so the old menu is replaced by the new one.
#
# The loader on the ESP is built from THIS GRUB.  The host's stock
# grub2-mkstandalone still flashes, so using it would be a silent difference:
# the image would boot and the menu would blink, and nothing would say why.
#
# SPDX-License-Identifier: Apache-2.0

set -euo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT="$X86_ROOT/out/grub"
SRC="$OUT/src"

# The upstream release, pinned.  The sha256 is checked on every fetch: an
# unpinned download is a bootloader that came from somewhere else.
GRUB_VERSION=2.12
GRUB_TARBALL="grub-$GRUB_VERSION.tar.xz"
GRUB_URL="https://ftp.gnu.org/gnu/grub/$GRUB_TARBALL"
GRUB_SHA256=f3c97391f7c4eaa677a78e090c7e97e6dc47b16f655f04683ebd37bef7fe0faa

if [[ -t 1 ]]; then R=$'\e[31m'; G=$'\e[32m'; Y=$'\e[33m'; B=$'\e[1m'; N=$'\e[0m'
else R=''; G=''; Y=''; B=''; N=''; fi
info() { printf '%s==>%s %s\n' "$B" "$N" "$*"; }
ok()   { printf '%s  ok%s %s\n' "$G" "$N" "$*"; }
warn() { printf '%swarn%s %s\n' "$Y" "$N" "$*" >&2; }
die()  { printf '%sfail%s %s\n' "$R" "$N" "$*" >&2; exit 1; }

JOBS="${JOBS:-$(nproc)}"

mkdir -p "$OUT/bin" "$OUT/modules" "$SRC"

# ------------------------------------------------------------------ fetch ---
TARBALL="$SRC/$GRUB_TARBALL"
if [[ -f "$TARBALL" ]]; then
    have=$(sha256sum "$TARBALL" | cut -d' ' -f1)
    [[ "$have" == "$GRUB_SHA256" ]] || die "$TARBALL is not the pinned tarball (sha256 $have)"
else
    info "fetching $GRUB_URL"
    curl -fsSL -o "$TARBALL.part" "$GRUB_URL" \
        || die "cannot fetch $GRUB_URL"
    mv "$TARBALL.part" "$TARBALL"
    have=$(sha256sum "$TARBALL" | cut -d' ' -f1)
    [[ "$have" == "$GRUB_SHA256" ]] \
        || die "$GRUB_TARBALL has sha256 $have, expected $GRUB_SHA256"
fi
ok "grub-$GRUB_VERSION.tar.xz (sha256 verified)"

# ------------------------------------------------------------------ build ---
TREE="$SRC/grub-$GRUB_VERSION"
if [[ ! -d "$TREE" ]]; then
    info "unpacking"
    tar -C "$SRC" -xf "$TARBALL"
fi

if [[ ! -f "$TREE/.port-patched" ]]; then
    info "applying the port's patches"
    for p in "$X86_ROOT"/patches/grub/*.patch; do
        [[ -f "$p" ]] || die "no patch in patches/grub/ -- the GRUB build needs one"
        patch -d "$TREE" -p1 --forward < "$p" \
            || die "patch $(basename "$p") does not apply"
        ok "$(basename "$p")"
    done
    # The release tarball does not carry grub-core/extra_deps.lst: it is an
    # empty file upstream keeps in git (ChangeLog: "introduce a new file,
    # currently empty, called extra_deps.lst"), and the build stops without
    # it ("No rule to make target '../grub-core/extra_deps.lst'").
    : > "$TREE/grub-core/extra_deps.lst"
    touch "$TREE/.port-patched"
fi

if [[ ! -f "$TREE/Makefile" ]]; then
    info "configuring"
    ( cd "$TREE" && ./configure \
        --target=x86_64 \
        --with-platform=efi \
        --prefix=/usr \
        --disable-nls \
        --disable-werror \
        --disable-multiboot \
        --disable-efiemu \
    ) > "$OUT/configure.log" 2>&1 || { tail -20 "$OUT/configure.log" >&2; die "configure failed"; }
    ok "configured for x86_64-efi"
fi

info "building (jobs=$JOBS)"
( cd "$TREE" && make -j"$JOBS" ) > "$OUT/make.log" 2>&1 \
    || { tail -20 "$OUT/make.log" >&2; die "make failed"; }
ok "built"

# ----------------------------------------------------------------- install --
# grub-mkstandalone reads the module directory it is given (it copies the
# module files into the loader's memdisk), so the modules and the modinfo.sh
# that names the platform go together.
rm -f "$OUT/modules"/*.mod "$OUT/modules"/*.lst "$OUT/modules"/modinfo.sh "$OUT/modules"/kernel.img
cp "$TREE"/grub-core/*.mod "$OUT/modules/"
cp "$TREE"/grub-core/*.lst "$OUT/modules/"
cp "$TREE"/grub-core/modinfo.sh "$OUT/modules/"
# kernel.img is the core image: grub-mkstandalone wraps it with the memdisk
# and the embedded modules to make the EFI loader.
cp "$TREE"/grub-core/kernel.img "$OUT/modules/"
# The .lst files are the module lists the build generates: moddep.lst is the
# dependency list, command.lst the commands, and grub-mkstandalone reads them
# to work out what the embedded modules pull in.
cp "$TREE"/grub-mkstandalone "$TREE"/grub-mkimage "$OUT/bin/"
ok "installed: out/grub/bin/{grub-mkstandalone,grub-mkimage}, out/grub/modules/ ($(ls "$OUT/modules"/*.mod | wc -l) modules)"

# The loader is built here too, so that a broken loader is found by THIS
# script and not three steps later by the image build.
info "building the ESP loader"
"$OUT/bin/grub-mkstandalone" --grub-mkimage="$OUT/bin/grub-mkimage" \
    -O x86_64-efi -o "$OUT/bootx64.efi" \
    --modules="part_gpt fat ext2 normal linux echo all_video test true sleep search search_label configfile gzio" \
    --fonts= --themes= --locales= \
    -d "$OUT/modules/" \
    > "$OUT/mkstandalone.log" 2>&1 \
    || { tail -20 "$OUT/mkstandalone.log" >&2; die "grub-mkstandalone failed"; }

# The strings go to a file first: `strings | grep -q` would kill
# strings with SIGPIPE, and pipefail would turn that into a failed build.
strings -a "$OUT/bootx64.efi" > "$OUT/loader-strings.txt"
for m in gfxmenu gfxterm png jpeg font normal linux; do
    [ "$(grep -c "$m\.mod" "$OUT/loader-strings.txt")" -gt 0 ] \
        || die "the loader has no $m.mod -- the menu would not draw"
done
ok "loader $(du -h "$OUT/bootx64.efi" | cut -f1) with the patched gfxmenu"

echo
ok "GRUB ready: out/grub/ (the image build uses this loader, not the host's)"
