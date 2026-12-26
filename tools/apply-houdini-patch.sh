#!/usr/bin/env bash
# Produce the STATIC-PATCHED libhoudini.so, for A/B testing.
#
#   tools/apply-houdini-patch.sh [donor] [out]
#   tools/apply-houdini-patch.sh --check          # verify what is in the tree
#
# WHAT THIS IS NOT ANY MORE
#
# This used to write the blob that the image ships. It does not any more.
#
# The fixes live in libnb (android_17/device/aopc/aopc/libnb): the shim is
# the native bridge ART loads, it loads libhoudini.so and patches it IN
# MEMORY at load time, checking every byte against the value the unpatched
# build has there before it writes it. So the blob that ships is the
# UNMODIFIED Intel donor, and the patch table lives in source, next to a
# comment that says what each byte does.
#
# That is strictly better for a shipping image: the prebuilt is the one
# Intel shipped, the fix is reviewable, and a new Intel blob needs a new
# table rather than a new blob.
#
# This script still exists because the static blob is the CONTROL for the
# runtime patch: the same three bytes, applied at build time instead of at
# load time. A/B-ing the two proves that the shim does what the build-time
# patch did.
#
# It therefore writes OUTSIDE the tree by default, so it can never end up
# in an image by accident. Writing into the tree's shipping path needs
# FORCE=1, and that is refused by the build anyway.
#
# WHAT THE PATCH DOES
#
# The donor is the unmodified Intel Houdini blob. The patched blob is the
# donor with three bytes changed:
#
#   pool B reset   "movl $1, pool_b_count(%rip)"  -> $16
#   pool B gate    "movl $1, pool_b_count(%rip)"  -> $16
#   mode test      "cmp dword [mode_counter], 2"  -> -1
#
#   The pool-B count has to grow because the workspace is held for the whole
#   life of a guest thread: with the donor's single workspace a second guest
#   thread spins forever in the pool-B wait and the game freezes with every
#   core at 100 %.
#
#   The mode test is disabled because the shared-ring translation path is
#   only reachable after the pool initialiser has run, and the initialiser
#   is only reached on the 8th translation request of a context. Taking the
#   ring path first spins forever and the game never draws a first frame.
#
# See docs/libhoudini/07-translation-mode-switch.md for the full analysis,
# and libnb/README.md for the same three bytes as a runtime patch.
#
# A NEW INTEL BLOB
#
# The patcher does not need this file to be updated when Intel ships a new
# blob. The sites are found from the shape of the instructions and the data
# flow around them (see tools/patch-houdini-pool.py), not from addresses:
#
#   * the mode counter is the dword six "lea rax,[rip+d]; mov dword [rax],2"
#     sites write to;
#   * the mode test is the "cmp dword [rip+d], 2" that reads that counter;
#   * the pool-B count is the dword exactly two "movl $1" sites write, and
#   the only candidate with the "pools initialised" flag below it.
#
# A donor whose code shape has changed is REFUSED, loudly, with what it saw:
# then the new donor is added to tools/houdini-donors.json, which is the
# record of every donor this port has ever shipped.
set -euo pipefail

unset -f grep egrep fgrep 2>/dev/null || true

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
BLOB_DIR="$ROOT/android_17/device/aopc/aopc/houdini/lib64"
SHIPPED_BLOB="$BLOB_DIR/libhoudini.so"
DONOR=${1:-/run/media/lenovo/Dev/libhoudini/lib64/libhoudini.so}
# Outside the tree on purpose: the shipping blob is the donor, and this
# script must never be able to put a patched blob where the donor belongs.
OUT=${2:-$ROOT/out/houdini/libhoudini.patched.so}
DIGEST_FILE="$(dirname "$OUT")/libhoudini.patched.sha256"
MANIFEST="$(dirname "$OUT")/libhoudini.patched.manifest.json"
POOL_B=${POOL_B:-16}

info() { printf '\033[36m==>\033[0m %s\n' "$*"; }
ok()   { printf '\033[32m  ok\033[0m %s\n' "$*"; }
die()  { printf '\033[31m  !!\033[0m %s\n' "$*" >&2; exit 1; }

if [ "${1:-}" = "--check" ]; then
    # The tree must hold the donor; libnb does the patching.
    [ -f "$SHIPPED_BLOB" ] || die "no blob to check: $SHIPPED_BLOB"
    "$ROOT/tools/check-houdini-blob.sh" "$SHIPPED_BLOB"
    python3 "$ROOT/android_17/device/aopc/aopc/libnb/tools/check-patches.py" \
        "$SHIPPED_BLOB" \
        "$ROOT/android_17/device/aopc/aopc/libnb/src/patches/houdini_17_39885"
    exit 0
fi

[ -f "$DONOR" ] || die "donor blob not found: $DONOR"

case "$OUT" in
    "$BLOB_DIR"/*)
        [ "${FORCE:-0}" = "1" ] || die "refusing to write into the shipping directory:
    $OUT
  The image ships the UNMODIFIED donor; libnb patches it in memory at load
  time. Write the static-patched blob somewhere else (the default), or set
  FORCE=1 if you really mean to."
        ;;
esac

mkdir -p "$(dirname "$OUT")"

info "patching $DONOR -> $OUT"
python3 "$ROOT/tools/patch-houdini-pool.py" \
    --in "$DONOR" --out "$OUT" \
    --pool-b "$POOL_B" --no-ring-path \
    --manifest "$MANIFEST"

donor_sha=$(sha256sum "$DONOR" | awk '{print $1}')
new=$(sha256sum "$OUT" | awk '{print $1}')

cat > "$DIGEST_FILE" <<EOF
# libhoudini.so digests -- the STATIC-PATCHED blob, for A/B testing.
#
# This is NOT what ships.  The shipping blob is the unpatched donor, and
# libnb applies the same three bytes in memory at load time.
donor $donor_sha
patched $new
EOF

info "donor   sha256 $donor_sha"
info "patched sha256 $new"
ok "written to $OUT"
ok "manifest $MANIFEST"
ok "digests $DIGEST_FILE"
info "this blob does NOT ship; to A/B it on a device:"
info "    adb push $OUT /data/local/tmp/libhoudini.patched.so"
info "    ADB_SERIAL=<serial> bash tools/houdini-swap.sh \\"
info "        /data/local/tmp/libhoudini.patched.so any"
