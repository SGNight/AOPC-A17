#!/usr/bin/env bash
# fetch-widevine.sh -- get Google's Widevine CDM ("Rikers") for the port.
#
#   ./tools/fetch-widevine.sh            # fetch it if it is not there
#   ./tools/fetch-widevine.sh --force    # take the tree again even if it is
#   ./tools/fetch-widevine.sh --check    # say whether it is there, download
#                                       # nothing
#
# WIDVINE IS OPTIONAL
#
# device.mk inherits the CDM with
# `inherit-product-if-exists, vendor/google/proprietary/widevine-prebuilt/widevine.mk`,
# so the port builds with it and without it.  Without it there is no Widevine
# DRM: Netflix and the other DRM apps say the device is not supported, and
# every other app is unaffected.  AOSP's own ClearKey factory still works --
# that one is the tree's own, not this.
#
# The tree is not tracked in this repository: it is Google's own prebuilt,
# taken out of a Google-signed recovery image (the provenance is written down
# in the tree's own PROVENANCE.md).  It is fetched from the owner's public
# repository, pinned to one commit -- the one the port's tree was built
# against, so a clone gets the same CDM the image was measured with.
#
# The pin moved on 2026-12-21 to the commit that carries the CDM of the
# SECOND GoogleBook recovery image (17068098): a newer CDM build
# (20.0.0@CV2A.260601.002.B1) and the three donor libraries the CDM's
# OEMCrypto needs.  The tree also brings the init rc and the sepolicy that
# go with them -- see docs/51-the-googlebook-recovery-image.md.
#
#   github.com/SGNight/vendor_google_proprietary_widevine-prebuilt
#   84b2a596e8d087d94c07bdf33efffe57d0ef95a9
#
# WHERE IT LANDS
#
#   android_17/vendor/google/proprietary/widevine-prebuilt/
#
# which is inside the vendor tree the build ignores: the recipe is inherited,
# the prebuilts are not tracked.
set -euo pipefail

unset -f grep egrep fgrep 2>/dev/null || true

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
TARGET="$ROOT/android_17/vendor/google/proprietary/widevine-prebuilt"

REPO="SGNight/vendor_google_proprietary_widevine-prebuilt"
SHA="84b2a596e8d087d94c07bdf33efffe57d0ef95a9"
URL="https://codeload.github.com/${REPO}/tar.gz/${SHA}"

info() { printf '\033[36m==>\033[0m %s\n' "$*"; }
ok()   { printf '\033[32m  ok\033[0m %s\n' "$*"; }
warn() { printf '\033[33mwarn\033[0m %s\n' "$*" >&2; }
die()  { printf '\033[31m  !!\033[0m %s\n' "$*" >&2; exit 1; }

FORCE=0
CHECK=0
while [ $# -gt 0 ]; do
    case "$1" in
        --force) FORCE=1; shift ;;
        --check) CHECK=1; shift ;;
        -h|--help) sed -n '2,30p' "$0"; exit 0 ;;
        *) echo "unknown argument: $1" >&2; exit 2 ;;
    esac
done

# The tree is present when it carries the recipe the build inherits.
have_tree() {
    [ -f "$TARGET/widevine.mk" ] && [ -d "$TARGET/prebuilts" ]
}

if have_tree && [ "$FORCE" -eq 0 ]; then
    ok "the Widevine tree is already at $TARGET"
    exit 0
fi

if [ "$CHECK" -eq 1 ]; then
    die "the Widevine tree is not there: $TARGET
  It is optional -- the port builds without it -- and it can be fetched with
      ./tools/fetch-widevine.sh"
fi

info "downloading $REPO at ${SHA:0:12}"
STAGE="$ROOT/out/widevine"
mkdir -p "$STAGE" || die "cannot create $STAGE"
TARBALL="$STAGE/widevine-${SHA}.tar.gz"
curl -fsSL --retry 3 -o "$TARBALL" "$URL" || die "download failed: $URL"

EXTRACT="$STAGE/src"
mkdir -p "$EXTRACT"
tar xzf "$TARBALL" -C "$EXTRACT" --strip-components=1 || die "cannot unpack $TARBALL"

[ -f "$EXTRACT/widevine.mk" ] || die "the archive does not carry widevine.mk"

# The tree is replaced, not merged into: a half-old, half-new Widevine is
# worse than none.  The old one is moved aside rather than deleted, so a
# failed run leaves it recoverable.
if [ -e "$TARGET" ]; then
    info "the old tree is moved aside"
    mv "$TARGET" "$TARGET.old.$(date +%Y%m%d-%H%M%S)" \
        || die "cannot move the old tree aside -- close anything using it"
fi
mkdir -p "$(dirname "$TARGET")" || die "cannot create $(dirname "$TARGET")"
cp -r "$EXTRACT" "$TARGET" || die "cannot install the tree into $TARGET"

# The pinned tree puts setprop at the end of the service block, where init
# rejects it ("Invalid keyword 'setprop'") and the CDM never gets the
# property.  Move it into the post-fs-data action, where init accepts it.
RC="$TARGET/prebuilts/etc/init/vendor.drm-widevine.rc"
python3 - "$RC" <<'PY' || die "cannot fix the Widevine init rc"
import sys
path = sys.argv[1]
with open(path) as f:
    lines = f.readlines()
line = "    setprop persist.drm.forcel3.enabled 1\n"
if line not in lines:
    sys.exit("no forcel3 setprop in " + path)
out = [l for l in lines if l.strip() != "setprop persist.drm.forcel3.enabled 1"]
for i, l in enumerate(out):
    if l.strip() == "on post-fs-data":
        out.insert(i + 1, line)
        break
else:
    sys.exit("no post-fs-data action in " + path)
with open(path, "w") as f:
    f.writelines(out)
PY

have_tree || die "the installed tree does not carry widevine.mk"
ok "the Widevine tree is installed at $TARGET"
