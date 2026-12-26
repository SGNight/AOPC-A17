#!/usr/bin/env bash
#
# check-mesa-driver-selection.sh -- the Mesa driver choice, checked offline.
#
# aopc_select_egl.sh decides three things at boot: which Vulkan HAL the
# loader should load, which Mesa renderer the apps get, and which native
# driver the COMPOSITOR falls back to when it restarts. All three are
# decisions on a table of (GPU, forced value) pairs, and all three have been
# wrong at least once:
#
#   * a forced HAL that did not belong to the render GPU survived (the test
#     was "is it intel?", so a forced "nouveau" on an Intel machine stayed),
#     and the loader then loaded a HAL with no device behind it -- no Vulkan
#     at all, with the renderer still on zink;
#   * an xe machine got no Vulkan HAL, because the derivation table had no
#     xe row and the forced "intel" was dropped by the "is it intel?" test;
#   * the compositor's fallback was hardcoded to "iris", which is a driver
#     that does not exist on an AMD or an NVIDIA card.
#
# The rules are PURE -- they are a table, and the table is what is checked.
# The functions are taken OUT of the script (they are not copied here, so a
# change to the script's table is a change to what this checks) and are run
# over every pair that matters.
#
# No device, no build, no minutes.
#
# SPDX-License-Identifier: Apache-2.0
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# The script under test. The override is there so that a gate can be proved
# to FAIL: a broken copy of the script is checked with the same tool.
SCRIPT="${AOPC_SELECT_EGL:-$ROOT/android_17/device/aopc/aopc/aopc_select_egl.sh}"

fail=0
info() { printf '== %s\n' "$*"; }
ok()   { printf '   ok  %s\n' "$*"; }
bad()  { printf 'FAIL  %s\n' "$*" >&2; fail=1; }

[[ -f "$SCRIPT" ]] || { printf 'check-mesa-driver-selection: no %s\n' "$SCRIPT" >&2; exit 1; }

# Pull one function out of the script, by name. The text that is evaluated
# below is the script's own text.
extract_fn() {
    awk -v fn="$1" '
        $0 ~ "^"fn"\\(\\) *\\{" { inf = 1 }
        inf { print }
        inf && /^}/ { exit }
    ' "$SCRIPT"
}

# The script's say() writes to /dev/kmsg and to logd, neither of which exists
# here, and neither of which this check wants. A stub keeps the output clean.
say() { :; }

for fn in hal_for_render vulkan_hal_for renderer_for; do
    body=$(extract_fn "$fn")
    if [[ -z "$body" ]]; then
        bad "$fn() is not in $SCRIPT"
        exit 1
    fi
    eval "$body"
    ok "$fn() found"
done

# expected, forced, render GPU, what the HAL must be
check_hal() {
    got=$(vulkan_hal_for "$2" "$3")
    if [ "$got" = "$1" ]; then
        ok "forced='$2' render=$3 -> HAL '$got'"
    else
        bad "forced='$2' render=$3 -> HAL '$got', expected '$1'"
    fi
}

info "the derived HAL, with nothing forced"
check_hal intel    "" i915
check_hal intel    "" xe
check_hal nouveau  "" nouveau
check_hal amd      "" amdgpu
check_hal ""       "" virtio_gpu

info "a forced HAL that belongs to the render GPU is kept"
check_hal intel    intel   i915
check_hal nouveau  nouveau nouveau
check_hal amd      amd     amdgpu

info "a forced HAL that does NOT belong to the render GPU is dropped"
# The case that used to survive: the test was "is it intel?".
check_hal intel    nouveau i915
# And the one that was handled, on an AMD machine.
check_hal amd      intel   amdgpu
# A forced HAL on an xe machine is kept, not dropped.
check_hal intel    intel   xe

info "'none' is passed straight through -- it is how a boot says no Vulkan"
check_hal none     none    i915
check_hal none     none    nouveau

info "the renderer: the port never selects a driver"
# expected, forced, render GPU, the HAL
check_renderer() {
    got=$(renderer_for "$2" "$3" "$4")
    if [ "$got" = "$1" ]; then
        ok "forced='$2' render=$3 hal='$4' -> renderer '$got'"
    else
        bad "forced='$2' render=$3 hal='$4' -> renderer '$got', expected '$1'"
    fi
}
# Nothing the port can be told may make it pick a driver. Mesa's loader
# chooses per device, by the hardware's own identity -- iris, crocus,
# radeonsi, r600, virgl -- and zink on the NVIDIA cards where upstream
# requires it. The port decides which CARD and which HAL, never which
# driver.
check_renderer native ""     i915    intel
check_renderer native ""     amdgpu  amd
check_renderer native ""     virtio_gpu ""
check_renderer native ""     nouveau nouveau
check_renderer native none   i915    intel
check_renderer native zink   i915    intel
check_renderer native zink   nouveau nouveau
check_renderer native none   nouveau ""

# And the drirc may not name one either.  The drirc is the port's IDENTITY
# -- the vendor, the renderer, the extension list, the Vulkan fields -- and
# the driver is the card's own.  It carried dri_driver=zink from 2026-12-20
# to 2026-12-25 and the option moved the games off the card's own driver for
# nothing: force_gl_vendor and force_gl_renderer are applied in the shared
# Gallium DRI frontend, so the identity reaches iris exactly as it reached
# zink (measured on the port, 2026-12-25: the game still read "Qualcomm"
# and "Adreno (TM) 740", and the driver answered "Mesa Intel(R) Iris(R) Xe
# Graphics (RPL-P)").
info "the drirc names no driver"
for dric in "$ROOT/android_17/device/aopc/aopc/drirc/drirc" \
            "$ROOT/aopc-spoof/identity/drirc"; do
    if [ ! -f "$dric" ]; then
        bad "the drirc is not there: $dric"
    elif grep -q 'name="dri_driver"' "$dric"; then
        bad "$dric still names a driver"
    else
        ok "$dric names no driver"
    fi
done

# And the person's own copy may not carry one back in.  Mesa parses the
# image's copy first and the runtime directory second, and a later value
# wins for the option it names (src/util/xmlconfig.c), so a copy of the
# person's that still names a driver would put the games back on it.  The
# seed drops the option; this checks that it still does.
info "the seed drops the port's old driver choice from the person's copy"
SEED="$ROOT/android_17/device/aopc/aopc/aopc_seed.sh"
if [ ! -f "$SEED" ]; then
    bad "the seed is not there: $SEED"
elif grep -q 'name="dri_driver"' "$SEED"; then
    ok "the seed drops the option"
else
    bad "the seed does not drop a dri_driver option any more"
fi

if [ "$fail" != 0 ]; then
    printf 'check-mesa-driver-selection: FAIL\n' >&2
    exit 1
fi
printf 'check-mesa-driver-selection: ok\n'
