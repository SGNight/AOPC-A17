#!/usr/bin/env bash
# sensors-model-test.sh -- the port's sensor sources, tested on the host.
#
# WHY: the sensors HAL reads the kernel's IIO devices and falls back to a
# model for the sensors the PC does not have. The classification (which IIO
# device is which sensor) and the model (what a tablet lying flat on a desk
# reads) are the two pieces of logic that can be wrong with nothing on the
# device saying so: a mis-classified device reads the wrong channels, and a
# wrong model reads the wrong numbers forever.
#
# The build is a plain host build of the port's own files, with no shims: the
# sources have no Android in them, which is the point of keeping it that way.
#
# usage: sensors-model-test.sh [output-dir]
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
SRC="$ROOT/android_17/device/aopc/aopc/sensors"

if [ ! -f "$SRC/sensor_source.cpp" ]; then
    echo "no sensor sources at $SRC" >&2
    exit 1
fi

OUT="${1:-$(mktemp -d "${TMPDIR:-/tmp}/aopc-sensors-test.XXXXXX")}"
mkdir -p "$OUT"

g++ -std=c++17 -Wall -Wextra -O1 -o "$OUT/sensors-model-test" \
    -I "$SRC" \
    "$SRC/sensor_source.cpp" "$SRC/sensor_fusion.cpp" "$HERE/sensors_model_test.cpp"

"$OUT/sensors-model-test"
