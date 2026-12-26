#!/usr/bin/env bash
# Verify that the libhoudini.so the image will ship is the UNMODIFIED donor.
#
#   tools/check-houdini-blob.sh [path/to/libhoudini.so]
#
# Why this is a build step and not a habit:
#
# libhoudini.so is a prebuilt that the build copies verbatim. The fixes that
# keep the games alive -- the pool-B workspace count and the shared-ring
# translation path -- are applied to it IN MEMORY by libnb, the native
# bridge ART loads. The blob itself therefore has to be the Intel donor, and
# the patch table in libnb has to be the one that was derived from it.
#
# Two ways to get this wrong, and both of them produce an image that
# compiles, boots, shows the desktop and then freezes every game with no
# visible cause:
#
#   * the tree holds the donor but libnb's table was written for another
#     build -- caught by libnb/tools/check-patches.py;
#   * the tree holds a blob that was patched at build time -- libnb would
#     find bytes that are already patched, which it tolerates, but the blob
#     is then not the one Intel shipped and the image cannot be checked
#     against Intel's own digest.
#
# The expected digests live next to the blob, in
# android_17/device/aopc/aopc/houdini/libhoudini.sha256.
set -euo pipefail

unset -f grep egrep fgrep 2>/dev/null || true

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
BLOB=${1:-$ROOT/android_17/device/aopc/aopc/houdini/lib64/libhoudini.so}
DIGESTS=${2:-$ROOT/android_17/device/aopc/aopc/houdini/libhoudini.sha256}

info() { printf '\033[36m==>\033[0m %s\n' "$*"; }
ok()   { printf '\033[32m  ok\033[0m %s\n' "$*"; }
die()  { printf '\033[31m  !!\033[0m %s\n' "$*" >&2; exit 1; }

[ -f "$BLOB" ] || die "libhoudini.so not found: $BLOB"
[ -f "$DIGESTS" ] || die "digest file not found: $DIGESTS"

shipped=$(awk '$1=="shipped"{print $2}' "$DIGESTS")
donor=$(awk '$1=="donor"{print $2}' "$DIGESTS")
[ -n "$shipped" ] && [ -n "$donor" ] || die "cannot read shipped/donor digests from $DIGESTS"

got=$(sha256sum "$BLOB" | awk '{print $1}')

if [ "$got" = "$shipped" ]; then
    ok "libhoudini.so is the donor blob ($shipped)"
    exit 0
fi

if [ "$got" = "5c4f83b03b6f5b1159fe19d32a65677e6529b02e866f154d59d28df48da8ec7c" ]; then
    die "$BLOB is the PATCHED blob.
  The image has to ship the UNMODIFIED Intel donor: libnb applies the fixes
  in memory at load time, so the blob that ships must be the one the patch
  table was derived from. Put the donor back:
      cp /run/media/lenovo/Dev/libhoudini/lib64/libhoudini.so $BLOB"
fi

die "$BLOB has an unknown digest.
  expected (shipped) $shipped
  expected (donor)   $donor
  got                 $got
  A new Intel blob needs a new patch table: see
  android_17/device/aopc/aopc/libnb/src/patches/houdini_17_39885/ and
  docs/libhoudini/07-translation-mode-switch.md."
