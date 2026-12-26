#!/usr/bin/env bash
# Build one native module of the AOSP tree, with the tree's own environment.
#
# The image build (./build.sh android) is the shipping path, but it takes tens of
# minutes for everything. A single module is the iteration loop for the engine:
# libinputflinger carries the game key mapper, so a change there is a change in
# system_server.
#
# usage: tools/build-native-module.sh [--device] <module> [jobs]
#
# --device builds only the file the port loads -- the 64-bit copy in the
# product's system/lib64 -- and not every variant of the module. A module
# target builds all of them: the device's 64-bit and 32-bit copies, the host's
# copies, the asan copies and the benchmarks that link the same objects. The
# port loads one file, so one file is what an iteration needs.
set -euo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
AOSP_ROOT="$X86_ROOT/android_17"
DEVICE_ONLY=0
if [ "${1:-}" = "--device" ]; then DEVICE_ONLY=1; shift; fi
MODULE="${1:?usage: build-native-module.sh [--device] <module> [jobs]}"
JOBS="${2:-12}"

info() { printf '%s==>%s %s\n' "$B" "$N" "$*"; }
ok()   { printf '%s  ok%s %s\n' "$G" "$N" "$*"; }
die()  { printf '%sfail%s %s\n' "$R" "$N" "$*" >&2; exit 1; }
B=$'\033[1m'; G=$'\033[32m'; R=$'\033[31m'; N=$'\033[0m'

cd "$AOSP_ROOT"
set +u
# shellcheck disable=SC1091
source build/envsetup.sh
lunch "${ANDROID_TARGET:-aopc-trunk_staging-userdebug}"
set -u

if [ "$DEVICE_ONLY" = 1 ]; then
    TARGET="out/target/product/$TARGET_PRODUCT/system/lib64/$MODULE.so"
    info "building the device's $MODULE (64-bit): $TARGET"
    m -j"$JOBS" "$TARGET"
else
    info "building $MODULE with $JOBS jobs"
    m -j"$JOBS" "$MODULE"
fi
ok "$MODULE built"

find "$AOSP_ROOT/out/target/product" -name "${MODULE}.so" -printf '%T@ %p\n' 2>/dev/null \
    | sort -rn | head -3
