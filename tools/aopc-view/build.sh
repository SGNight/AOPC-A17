#!/bin/bash
# build.sh -- build the aopc-view module against the port's own kernel.
#
# The module is loaded with insmod and unloaded with rmmod: no reboot, no
# root stack, and nothing in the image.  It is the prototype of the port's
# own syscall layer (docs/codm/README.md).
#
#   ./build.sh                 # build
#   ./build.sh --clean         # clean
#   ./build.sh --install       # build and insmod it on the port
#   ./build.sh --uninstall     # rmmod it
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="$(cd "$here/../.." && pwd)"

KDIR="${KDIR:-$root/linux}"
# The release string the RUNNING kernel reports.  The module's vermagic is
# built from it, so a different string means the module will not load.
KERNELRELEASE="${KERNELRELEASE:-7.3.11-android17-9-00042-GSM.gc2a9c6a6d4b9-abi64}"
# The uid to watch; -1 is every app.
UID_FILTER="${UID_FILTER:--1}"
INTERCEPT="${INTERCEPT:-1}"

. "$root/tools/port-device.sh"

do_clean=0
do_install=0
do_uninstall=0
for a in "$@"; do
    case "$a" in
        --clean) do_clean=1 ;;
        --install) do_install=1 ;;
        --uninstall) do_uninstall=1 ;;
        -h|--help) sed -n '2,12p' "$0"; exit 0 ;;
        *) echo "unknown argument: $a" >&2; exit 2 ;;
    esac
done

if [ "$do_clean" = 1 ]; then
    make -C "$KDIR" M="$here" KERNELRELEASE="$KERNELRELEASE" LLVM=1 clean
    exit 0
fi

if [ "$do_uninstall" = 1 ]; then
    adbx shell 'rmmod aopc_view 2>/dev/null; lsmod | grep aopc || echo "aopc-view is out"'
    exit 0
fi

make -C "$KDIR" M="$here" KERNELRELEASE="$KERNELRELEASE" LLVM=1 modules

if [ "$do_install" = 1 ]; then
    adbx push "$here/aopc-view.ko" /data/local/tmp/aopc-view.ko
    adbx shell "insmod /data/local/tmp/aopc-view.ko uid_filter=$UID_FILTER intercept=$INTERCEPT"
    adbx shell 'cat /proc/aopc_view/stats'
fi
