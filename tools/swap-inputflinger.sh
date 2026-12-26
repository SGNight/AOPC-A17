#!/usr/bin/env bash
# Swap libinputflinger.so on a running port and restart the framework, without
# rebuilding the image.
#
# The game key mapper lives in libinputflinger, inside system_server, so a change
# to the engine is a change to that library. The shipping path is the image build
# (./build.sh android); this is the iteration loop: push the library, bind-mount
# it over the one in /system, restart the framework so system_server maps the new
# bytes, and prove that it did.
#
# A bind mount alone is not enough. system_server holds the old library mapped, so
# the new bytes would sit on disk unused; the framework has to be restarted for
# the process to map them. That is the same dance tools/houdini-swap.sh does for
# libhoudini.so, and for the same reason.
#
# The mount is temporary: it lasts until the device reboots. The shipping path
# for the change is the patch file in patches/ and the image build.
#
# usage: tools/swap-inputflinger.sh [path-to-libinputflinger.so]
set -euo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
. "$X86_ROOT/tools/port-device.sh"
export ADB_SERIAL="${ADB_SERIAL:-$(port_serial)}"
# adb reads ANDROID_SERIAL, not ADB_SERIAL: the export above is this repo's own
# pin, and the one below is the variable adb itself looks at.  Without it every
# bare "adb" here answers "more than one device" the moment a phone is on the
# host's USB as well.
export ANDROID_SERIAL="$ADB_SERIAL"

LIB="${1:-$X86_ROOT/android_17/out/target/product/aopc/system/lib64/libinputflinger.so}"
REMOTE="/data/local/tmp/libinputflinger.so"
TARGET="/system/lib64/libinputflinger.so"

info() { printf '%s==>%s %s\n' "$B" "$N" "$*"; }
ok()   { printf '%s  ok%s %s\n' "$G" "$N" "$*"; }
die()  { printf '%sfail%s %s\n' "$R" "$N" "$*" >&2; exit 1; }
B=$'\033[1m'; G=$'\033[32m'; R=$'\033[31m'; N=$'\033[0m'

[[ -f "$LIB" ]] || die "no library at $LIB -- build it first (tools/build-native-module.sh libinputflinger)"
adb connect "$ADB_SERIAL" >/dev/null 2>&1 || true
adb wait-for-device
adb root >/dev/null 2>&1 || true
sleep 2
adb wait-for-device

info "pushing $LIB"
adb push "$LIB" "$REMOTE" >/dev/null
adb shell "chmod 755 $REMOTE"

WANT="$(sha256sum "$LIB" | cut -d' ' -f1)"
GOT="$(adb shell "sha256sum $REMOTE" | tr -d '\r' | awk '{print $1}')"
[[ "$WANT" == "$GOT" ]] || die "the pushed file is $GOT, not $WANT"
ok "the pushed file is the one that was built ($WANT)"

info "bind-mounting over $TARGET"
# A plain umount fails with EBUSY while a process still has the file mapped, so
# the mounts would silently STACK; lazy unmount detaches them unconditionally.
#
# The count is taken on the HOST side of the pipe on purpose. `grep -c` exits 1
# when the count is zero, and under `set -euo pipefail` that kills the script --
# in the normal first-run case, where there is no mount yet and zero is exactly
# the answer. The adb call itself stays fatal: a device that cannot be reached
# must not look like a device with no mounts.
mount_count() {
    adb shell 'cat /proc/mounts' | tr -d '\r' | awk '/libinputflinger/ { c++ } END { print c + 0 }'
}
for i in $(seq 1 10); do
    n=$(mount_count)
    [[ "$n" == "0" ]] && break
    adb shell 'umount -l /system/lib64/libinputflinger.so' >/dev/null 2>&1 || true
    sleep 0.5
done
n=$(mount_count)
[[ "$n" == "0" ]] || die "$n libinputflinger mounts are still stacked"
adb shell "mount --bind $REMOTE $TARGET"
MOUNTED="$(adb shell "sha256sum $TARGET" | tr -d '\r' | awk '{print $1}')"
[[ "$MOUNTED" == "$WANT" ]] || die "$TARGET is $MOUNTED, not $WANT"
ok "$TARGET now holds the new library"

info "restarting the framework so system_server maps the new bytes"
# pidof exits 1 when the process is not there, and the framework is not there
# for a good part of a restart -- so its exit code is not an error here.
PRE="$(adb shell 'pidof system_server' | tr -d '\r' || true)"
adb shell 'stop; start' >/dev/null 2>&1 || true
for i in $(seq 1 60); do
    NEW="$(adb shell 'pidof system_server' 2>/dev/null | tr -d '\r' || true)"
    if [[ -n "$NEW" && "$NEW" != "$PRE" ]]; then
        ok "system_server $PRE -> $NEW after $((i * 3))s"
        break
    fi
    sleep 3
done
NEW="$(adb shell 'pidof system_server' 2>/dev/null | tr -d '\r' || true)"
[[ -n "$NEW" && "$NEW" != "$PRE" ]] || die "system_server did not come back"

info "verifying the mapping"
# The file on disk is not proof: the process must have the new bytes mapped.
#
# The path in the maps is the same before and after the swap -- it is the path the
# bind mount sits on -- so the path proves nothing about WHICH file is mapped. The
# inode does: a bind mount exposes the source file's inode, so the mapping's inode
# has to be the one the library was pushed to. A module that loads is not proof
# that the module you built is the one that loaded.
MAPS="$(adb shell "cat /proc/$NEW/maps" | tr -d '\r')"
# The first match only, and awk keeps reading: an awk that exits at the match closes
# the pipe while printf is still writing, printf dies of SIGPIPE, and the script's
# own verification step is what kills it.
MAPPED="$(printf '%s\n' "$MAPS" | awk '/libinputflinger\.so/ && !seen++ { print }')"
[[ -n "$MAPPED" ]] || die "system_server does not have libinputflinger.so mapped"
ok "system_server maps it:"
printf '   %s\n' "$MAPPED"

PUSHED_INO="$(adb shell "stat -c %i $REMOTE" | tr -d '\r')"
MAPPED_INO="$(printf '%s\n' "$MAPPED" | awk '{ print $5 }')"
[[ -n "$PUSHED_INO" && -n "$MAPPED_INO" ]] || die "the device did not report an inode"
[[ "$PUSHED_INO" == "$MAPPED_INO" ]] ||
    die "system_server maps inode $MAPPED_INO, not the pushed $PUSHED_INO"
ok "the mapping is the pushed file itself (inode $MAPPED_INO)"

info "done -- the engine on the device is the one that was built"
info "the mount is temporary: it ends at the next reboot, and the shipping path"
info "for the change is the patch file plus the image build"
