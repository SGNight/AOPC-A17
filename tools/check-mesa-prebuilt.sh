#!/usr/bin/env bash
# check-mesa-prebuilt.sh -- the vendor partition's Mesa must be the tree's Mesa.
#
# Mesa is shipped as a PREBUILT: `./build.sh mesa` builds it and copies the
# libraries into the device tree
# (device/aopc/aopc/mesa/lib64/...), and the android build copies those into
# the vendor partition as a cc_prebuilt_library_shared.  So there are three
# copies of every library:
#
#     out/mesa/build-<abi>/...            what meson built
#     device/aopc/aopc/mesa/<libdir>/...   what the device tree carries
#     out/target/product/<product>/vendor/...  what the image carries
#
# and the third is supposed to be a copy of the second.
#
# IT IS NOT ALWAYS.  Measured 2026-11-28: the tree carried Mesa with patch
# 0021 (the EGL version option), the image carried Mesa without it, and the
# build was GREEN.  Soong's prebuilt step did not re-copy: the prebuilt's copy
# in the build's intermediates was NEWER than the prebuilt in the tree, so the
# step saw an up-to-date output and left it alone -- and the output was a copy
# of the driver from before the Mesa rebuild.
#
# Nothing in the build complains about that.  The image simply ships the old
# driver, and the symptom is on the device: a Mesa patch that is in the source
# is not in the product, and the measurement of it (which one is the build?)
# comes out wrong.
#
# This check compares the two copies that must be equal, and fails when they
# are not.  A library that is MISSING from the vendor partition is as bad as
# one with the wrong bytes -- it is the same drift, one step further along --
# so it fails too, and it is not counted as "nothing to compare".
#
# It runs after the android build, because that is the moment the vendor
# partition exists; and it also works before the build, against the product of
# the previous run, which is when the drift is cheapest to see.
#
# SPDX-License-Identifier: Apache-2.0

set -euo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
AOSP_ROOT="$X86_ROOT/android_17"

info() { printf '  \033[0;36m%s\033[0m\n' "$*"; }
ok()   { printf '  \033[0;32mok\033[0m   %s\n' "$*"; }
warn() { printf '  \033[0;33mwarn\033[0m %s\n' "$*"; }
die()  { printf '  \033[0;31mFAIL\033[0m %s\n' "$*" >&2; exit 1; }

# The product directory: the build writes to out/target/product/<product>, and
# a wrong ANDROID_TARGET writes to ANOTHER product's directory and reports
# success (measured 2026-11-10).  So the product is taken from the tree's own
# configuration when there is one, and otherwise the newest product directory
# that has a vendor partition is used -- and whichever it is, it is named, so a
# check against the wrong product is visible.
PRODUCT=""
if [ -n "${ANDROID_TARGET:-}" ]; then
    cand="$AOSP_ROOT/out/target/product/${ANDROID_TARGET%%-*}/vendor"
    [ -d "$cand" ] && PRODUCT="${cand%/vendor}"
fi
if [ -z "$PRODUCT" ]; then
    for d in "$AOSP_ROOT"/out/target/product/*/; do
        [ -d "$d/vendor" ] || continue
        if [ -z "$PRODUCT" ] || [ "$d/vendor" -nt "$PRODUCT/vendor" ]; then
            PRODUCT="${d%/}"
        fi
    done
fi

if [ -z "$PRODUCT" ]; then
    warn "no product directory yet (out/target/product is empty): the vendor's Mesa was not checked"
    exit 0
fi

VENDOR="$PRODUCT/vendor"
TREE="$AOSP_ROOT/device/aopc/aopc/mesa"

# The libraries, and the directory each one lives in, for both ABIs.
LIBS="libgallium_dri.so egl/libEGL_mesa.so egl/libGLESv2_mesa.so"

checked=0
drift=0
missing=0
for libdir in lib64 lib; do
    for lib in $LIBS; do
        tree_file="$TREE/$libdir/$lib"
        vendor_file="$VENDOR/$libdir/$lib"
        [ -f "$tree_file" ] || continue

        # The tree has it and the vendor partition does not: the driver is not
        # in the image at all.  Skipping it is what this check used to do, and
        # a vendor partition without a driver is exactly the drift it exists
        # to catch -- so it is a failure of its own, with the tree's digest
        # beside it, because "the tree carries this file" is the fact that
        # makes the absence a fault.
        if [ ! -f "$vendor_file" ]; then
            missing=$((missing + 1))
            printf '  \033[0;31mFAIL\033[0m vendor/%s/%s is not in the vendor partition\n' \
                "$libdir" "$lib" >&2
            printf '        the tree carries it (%s)\n' \
                "$(sha256sum "$tree_file" | cut -d' ' -f1)" >&2
            continue
        fi

        tree_sha=$(sha256sum "$tree_file" | cut -d' ' -f1)
        vendor_sha=$(sha256sum "$vendor_file" | cut -d' ' -f1)
        checked=$((checked + 1))

        if [ "$tree_sha" != "$vendor_sha" ]; then
            drift=$((drift + 1))
            printf '  \033[0;31mFAIL\033[0m vendor/%s/%s\n' "$libdir" "$lib" >&2
            printf '        the tree carries %s\n' "$tree_sha" >&2
            printf '        the image carries %s\n' "$vendor_sha" >&2
        fi
    done
done

total=$((checked + missing))
if [ "$missing" -gt 0 ] || [ "$drift" -gt 0 ]; then
    die "$((drift + missing)) of $total Mesa librar(y|ies) in the vendor partition are not the tree's
    ($drift with the wrong bytes, $missing not there at all).
    The build was green and the image ships a driver that the source does not have.
    Soong's prebuilt step did not re-copy it: the copy in the build's intermediates
    was newer than the prebuilt in the tree, so the step left it alone.

    Touch the prebuilts so the copy is newer than the intermediate, and build again:

        touch $TREE/lib64/libgallium_dri.so $TREE/lib64/egl/libEGL_mesa.so \\
              $TREE/lib64/egl/libGLESv2_mesa.so \\
              $TREE/lib/libgallium_dri.so $TREE/lib/egl/libEGL_mesa.so \\
              $TREE/lib/egl/libGLESv2_mesa.so
        ./build.sh android"
fi

if [ "$checked" -eq 0 ]; then
    warn "no Mesa libraries to compare (the tree has none under $TREE)"
    exit 0
fi

ok "the vendor partition's Mesa is the tree's Mesa ($checked librar(y|ies) compared, $(basename "$PRODUCT"))"
