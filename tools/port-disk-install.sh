#!/bin/bash
# Put the port's /system into the libnb arrangement, OFFLINE, on the disk.
#
# The port boots from a SATA disk.  When that disk is attached to the
# workstation (over a USB-SATA adapter), the arrangement can be written
# without the device being up -- which is the only way to change a
# `ro.*` property, because it lives in /system/build.prop and the property
# service reads it at boot.
#
# The arrangement is the one the TREE ships:
#
#   /system/lib64/libhoudini.so   the pristine Intel donor
#   /system/lib64/libnb.so        the runtime patch shim
#   /system/bin/houdini64          the binfmt runner, loading through libnb
#   ro.dalvik.vm.native.bridge=libnb.so
#
# usage: tools/port-disk-install.sh <sysmount> <usermount> install|restore
#
#   <sysmount>   where the SYSTEM partition is mounted (it holds system/)
#   <usermount>  where the USERDATA partition is mounted (it holds the
#                backup the install makes)
set -e
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TREE="$ROOT/android_17"
LIBNB=${LIBNB:-$TREE/out/target/product/aopc/system/lib64/libnb.so}
DONOR=${DONOR:-/run/media/lenovo/Dev/libhoudini/lib64/libhoudini.so}
BACKUP_REL=local/tmp/aopc-libnb-backup

SYS=${1:?usage: port-disk-install.sh <sysmount> <usermount> install|restore}
USER=${2:?usage: port-disk-install.sh <sysmount> <usermount> install|restore}
MODE=${3:-install}
SYSROOT="$SYS/system"
# The binfmt runner's PATH, and it is not a constant: the port renamed the
# runner, because "/system/bin/houdini64" is a path the anti-cheat's own
# rule set knows (the rule YYX-CloudInstanPlay, id 45) and a phone has no
# such interpreter -- it runs arm64 natively.  The tree's own registration
# string says which name the image uses, so there is one source of truth and
# both names work here.
RUNNER_PATH=$(sed -n 's|.*::\(/system/bin/[^:]*\):.*|\1|p' \
    "$TREE/device/aopc/aopc/houdini/etc/houdini/binfmt_misc/arm64_dyn" | head -1)
RUNNER_PATH=${RUNNER_PATH:-/system/bin/houdini64}
# The TREE says which name the image will carry; the DISK says which name it
# does carry.  The disk is usually an image built BEFORE the rename, so the
# file on it is still the old name -- and the script has to patch the file
# that is really there, not the one the tree will ship.
if [ ! -f "$SYSROOT/bin/$(basename "$RUNNER_PATH")" ] && [ -f "$SYSROOT/bin/houdini64" ]; then
    RUNNER_PATH=/system/bin/houdini64
fi
RUNNER_NAME=$(basename "$RUNNER_PATH")

BACKUP="$USER/$BACKUP_REL"

info() { printf '== %s\n' "$*"; }
die() { printf '!! %s\n' "$*" >&2; exit 1; }

[ -d "$SYSROOT" ] || die "$SYSROOT is not the system partition root"
[ -f "$LIBNB" ] || die "$LIBNB is not there -- build libnb first"

case "$MODE" in
install)
    info "backing up what is on the disk now"
    mkdir -p "$BACKUP"
    cp -a "$SYSROOT/build.prop" "$BACKUP/build.prop" 2>/dev/null || true
    cp -a "$SYSROOT/etc/init/init.houdini.rc" "$BACKUP/init.houdini.rc" 2>/dev/null || true
    cp -a "$SYSROOT/lib64/libhoudini.so" "$BACKUP/libhoudini.so" 2>/dev/null || true
    # The binfmt runner is patched IN PLACE (the DT_NEEDED string is rewritten
    # in the same length, so the file keeps its size), so the restore has to
    # put the original bytes back -- otherwise the runner is left pointing at
    # a libnb.so that the restore has just deleted, and every ARM executable
    # on the port fails to load its translator.
    cp -a "$SYSROOT/bin/$RUNNER_NAME" "$BACKUP/$RUNNER_NAME" 2>/dev/null || true

    info "the pristine donor + the shim"
    cp -f "$DONOR" "$SYSROOT/lib64/libhoudini.so"
    cp -f "$LIBNB" "$SYSROOT/lib64/libnb.so"
    chmod 0644 "$SYSROOT/lib64/libhoudini.so" "$SYSROOT/lib64/libnb.so"
    chown root:root "$SYSROOT/lib64/libhoudini.so" "$SYSROOT/lib64/libnb.so"

    info "the binfmt runner loads the translator through libnb"
    python3 "$ROOT/android_17/device/aopc/aopc/libnb/tools/patch-houdini64-bridge.py" \
        --in "$SYSROOT/bin/$RUNNER_NAME" --out "$SYSROOT/bin/$RUNNER_NAME"
    chmod 0755 "$SYSROOT/bin/$RUNNER_NAME"
    chown root:root "$SYSROOT/bin/$RUNNER_NAME"

    info "the bridge property"
    sed -i 's|^ro.dalvik.vm.native.bridge=libhoudini.so$|ro.dalvik.vm.native.bridge=libnb.so|' \
        "$SYSROOT/build.prop"
    sed -i 's|ro.dalvik.vm.native.bridge=libhoudini.so|ro.dalvik.vm.native.bridge=libnb.so|' \
        "$SYSROOT/etc/init/init.houdini.rc"
    grep -n 'native.bridge' "$SYSROOT/build.prop" "$SYSROOT/etc/init/init.houdini.rc"
    ;;
restore)
    info "putting back what was on the disk before"
    [ -f "$BACKUP/libhoudini.so" ] || die "no backup at $BACKUP"
    cp -f "$BACKUP/libhoudini.so" "$SYSROOT/lib64/libhoudini.so"
    chmod 0644 "$SYSROOT/lib64/libhoudini.so"
    chown root:root "$SYSROOT/lib64/libhoudini.so"
    rm -f "$SYSROOT/lib64/libnb.so"
    [ -f "$BACKUP/build.prop" ] && cp -f "$BACKUP/build.prop" "$SYSROOT/build.prop"
    [ -f "$BACKUP/init.houdini.rc" ] &&
        cp -f "$BACKUP/init.houdini.rc" "$SYSROOT/etc/init/init.houdini.rc"
    # Put the binfmt runner back the way it was.  Without this it keeps
    # DT_NEEDED libnb.so while libnb.so is gone, and the exec path is dead.
    if [ -f "$BACKUP/$RUNNER_NAME" ]; then
        cp -f "$BACKUP/$RUNNER_NAME" "$SYSROOT/bin/$RUNNER_NAME"
        chmod 0755 "$SYSROOT/bin/$RUNNER_NAME"
        chown root:root "$SYSROOT/bin/$RUNNER_NAME"
    else
        die "no backup of bin/$RUNNER_NAME at $BACKUP -- the runner still points at libnb.so"
    fi
    grep -n 'native.bridge' "$SYSROOT/build.prop"
    ;;
*)
    die "usage: $0 <sysmount> <usermount> install|restore"
    ;;
esac

info "the SELinux labels (the device checks them, and a wrong one wedges the boot)"
#
# The labels are NOT taken from the file being replaced and NOT copied from
# whatever is nearby: they come from the tree's own policy, because that is
# what the device's file_contexts says.  /system/lib64(/.*)? is
# system_lib_file and /system(/.*)? is system_file.
#
# A file that was copied out of /data/local/tmp carries the shell_data_file
# label with it, and a /system file with that label cannot be read by the
# processes that need it -- which is a port that comes up and then falls
# over.
label_for() {
    case "$1" in
        */lib64/*) printf 'u:object_r:system_lib_file:s0' ;;
        */lib32/*) printf 'u:object_r:system_lib_file:s0' ;;
        *) printf 'u:object_r:system_file:s0' ;;
    esac
}
LABEL_FAIL=0
for f in "$SYSROOT/lib64/libhoudini.so" "$SYSROOT/lib64/libnb.so" \
         "$SYSROOT/bin/$RUNNER_NAME" "$SYSROOT/build.prop" \
         "$SYSROOT/etc/init/init.houdini.rc"; do
    [ -e "$f" ] || continue
    want=$(label_for "$f")
    got=$(getfattr -d -m security.selinux "$f" 2>/dev/null |
          sed -n 's/.*="\(.*\)".*/\1/p')
    if [ "$got" != "$want" ]; then
        setfattr -n security.selinux -v "$want" "$f" 2>/dev/null || true
        got=$(getfattr -d -m security.selinux "$f" 2>/dev/null |
              sed -n 's/.*="\(.*\)".*/\1/p')
    fi
    if [ "$got" = "$want" ]; then
        printf '   ok      %-34s %s\n' "${f#$SYSROOT}" "$got"
    else
        printf '   FAIL    %-34s want %s, got %s\n' "${f#$SYSROOT}" "$want" "${got:-<none>}"
        LABEL_FAIL=1
    fi
done
[ "$LABEL_FAIL" = "0" ] || die "a SELinux label could not be set -- the port would not boot with it"

info "digests"
# A missing file is not an error here: after a restore libnb.so is GONE, and
# that is the correct outcome.  Print what is there, say so plainly, and let
# the exit status stay zero.
for f in "$SYSROOT/lib64/libhoudini.so" "$SYSROOT/lib64/libnb.so" \
         "$SYSROOT/bin/$RUNNER_NAME"; do
    if [ -e "$f" ]; then
        sha256sum "$f"
    else
        printf '  (absent)  %s\n' "${f#$SYSROOT}"
    fi
done
sync
info "done -- the disk is ready to boot"
