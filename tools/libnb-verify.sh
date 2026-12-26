#!/bin/bash
# Verify on the PORT that libnb is the native bridge and that the patch landed
# IN MEMORY, in a running process, on a blob whose file on disk is stock.
#
# The check itself lives in the libnb repo, so the sites it verifies are read
# from libnb's own patch table and cannot drift away from it.  This wrapper
# only adds the port's device address.
set -e
. "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/port-device.sh"
export ADB_SERIAL="${ADB_SERIAL:-$(port_serial)}"
export ANDROID_SERIAL="$ADB_SERIAL"

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
exec "$ROOT/android_17/device/aopc/aopc/libnb/tools/verify-on-device.sh"
