#!/bin/bash
# Put the port's /system into the arrangement the TREE ships:
#
#   /system/lib64/libhoudini.so   the PRISTINE Intel donor (sha a252c506...)
#   /system/lib64/libnb.so        the runtime patch shim
#   /system/bin/aopchd64      the binfmt runner, loading through libnb
#   ro.dalvik.vm.native.bridge=libnb.so
#
# This is the real test of the design: the file on the device is the donor,
# and the patch has to happen in memory, in every process, at load time.
#
# It cannot be done with a bind mount, because a bind mount does not survive
# the reboot that the new bridge property needs (ro.* properties come from
# build.prop, and a runtime resetprop is gone after a reboot).
#
# usage: tools/libnb-install.sh install|restore
set -e
. "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/port-device.sh"
export ADB_SERIAL="${ADB_SERIAL:-$(port_serial)}"
export ANDROID_SERIAL="$ADB_SERIAL"

TREE="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)/android_17"
LIBNB=${LIBNB:-$TREE/out/target/product/aopc/system/lib64/libnb.so}
DONOR=${DONOR:-/run/media/lenovo/Dev/libhoudini/lib64/libhoudini.so}
# The blob that is in the port's partition today: the donor with the three
# bytes already applied.  It is what restore puts back.
PATCHED_SHA=5c4f83b03b6f5b1159fe19d32a65677e6529b02e866f154d59d28df48da8ec7c
PATCHED_BLOB=${PATCHED_BLOB:-/run/media/lenovo/Dev/libhoudini/lib64/libhoudini.patched.so}
# The binfmt runner, in both versions.  The TREE's one is patched to load the
# translator through libnb.so; the pristine one loads libhoudini.so directly.
RUNNER_PATCHED=${RUNNER_PATCHED:-$TREE/device/aopc/aopc/houdini/bin/houdini64}
RUNNER_PRISTINE=${RUNNER_PRISTINE:-/run/media/lenovo/Dev/libhoudini/bin/houdini64}

# The binfmt runner's PATH, and it is not a constant: the port renamed the
# runner, because "/system/bin/houdini64" is a path the anti-cheat's own
# rule set knows (the rule YYX-CloudInstanPlay, id 45) and a phone has no
# such interpreter -- it runs arm64 natively.  The tree's own registration
# string says which name the image uses, so there is one source of truth and
# both names work here.
RUNNER_PATH=$(sed -n 's|.*::\(/system/bin/[^:]*\):.*|\1|p' \
    "$TREE/device/aopc/aopc/houdini/etc/houdini/binfmt_misc/arm64_dyn" | head -1)
RUNNER_PATH=${RUNNER_PATH:-/system/bin/houdini64}
RUNNER_NAME=$(basename "$RUNNER_PATH")

BACKUP=/data/local/tmp/aopc-libnb-backup

MODE=${1:-install}
info() { printf '== %s\n' "$*"; }
warn() { printf '!! %s\n' "$*" >&2; }
die() { printf '!! %s\n' "$*" >&2; exit 1; }

adb root >/dev/null 2>&1 || true
adb wait-for-device

# /system is read-only on a running device.  There are two ways to get it
# writable and which one works depends on how the port is set up, so try both
# and then CHECK that it really is writable -- a remount that silently fails
# looks exactly like a successful install.
#
# ROOT FIRST.  `mount -o remount` needs root, and without it the message is
# "not user mountable in fstab" -- which reads like the filesystem refuses,
# but it really means "you are not root".  After a reboot the port's adbd
# comes back as the shell user, so `adb root` has to be re-issued AND WAITED
# FOR: it restarts adbd, and any command sent before it finishes runs as
# shell and silently fails.
ensure_root() {
    if adb shell 'id -u' 2>/dev/null | tr -d '\r' | grep -q '^0$'; then
        return 0
    fi
    adb root >/dev/null 2>&1 || true
    # adbd restarts under the new privilege; wait for it to answer as root.
    for _ in 1 2 3 4 5 6 7 8 9 10; do
        sleep 1
        if adb shell 'id -u' 2>/dev/null | tr -d '\r' | grep -q '^0$'; then
            return 0
        fi
    done
    die "cannot get a root shell on the device (needed to remount /system)"
}

remount_rw() {
    ensure_root
    adb remount >/dev/null 2>&1 || true
    adb shell 'mount -o remount,rw /' >/dev/null 2>&1 || true
    adb shell 'mount -o remount,rw /system' >/dev/null 2>&1 || true
    if adb shell 'touch /system/lib64/.aopc-write-test 2>/dev/null && rm -f /system/lib64/.aopc-write-test'; then
        info "/system is writable"
    else
        die "/system is not writable -- the install cannot continue"
    fi
}

remount_ro() {
    adb shell 'sync'
    adb shell 'mount -o remount,ro /' >/dev/null 2>&1 || true
    adb shell 'mount -o remount,ro /system' >/dev/null 2>&1 || true
    # Check the RESULT.  A remount that fails leaves the filesystem writable,
    # and the failure mode is a filesystem that stays writable for the rest
    # of the session -- which is how a restore can quietly leave /system rw.
    if adb shell 'mount | grep -q "^/dev/block/[a-z0-9]* on / .*[(,]ro[,(]"'; then
        info "/system is read-only again"
    else
        warn "/system could not be remounted read-only -- it stays writable until the next reboot"
    fi
}

# The device checks these labels, and a wrong one wedges the boot: a file
# that came from /data/local/tmp carries shell_data_file with it, and the
# processes that need it cannot read it.
set_label() {
    adb shell "chcon $2 $1" 2>/dev/null ||
        adb shell "restorecon $1" 2>/dev/null || true
}

case "$MODE" in
install)
    for f in "$LIBNB" "$DONOR" "$RUNNER_PATCHED"; do
        [ -f "$f" ] || die "$f is not there -- build it first"
    done

    remount_rw

    info "backing up the current /system bits"
    # Only back up what is NOT already backed up.  A second install would
    # otherwise overwrite the good backup with the ALREADY MODIFIED files and
    # the restore would put back a build.prop pointing at a libnb.so that
    # the restore has just deleted.
    adb shell "mkdir -p $BACKUP"
    for pair in "build.prop:/system/build.prop" \
                "init.houdini.rc:/system/etc/init/init.houdini.rc" \
                "libhoudini.so:/system/lib64/libhoudini.so" \
                "$RUNNER_NAME:$RUNNER_PATH"; do
        name=${pair%%:*}
        path=${pair#*:}
        if adb shell "test -f $BACKUP/$name"; then
            info "keeping the existing backup of $name"
        else
            adb shell "cp $path $BACKUP/$name"
        fi
    done

    info "writing the pristine donor + libnb into /system/lib64"
    adb push "$DONOR" /data/local/tmp/libhoudini.donor.so >/dev/null
    adb push "$LIBNB" /data/local/tmp/libnb.so >/dev/null
    adb shell 'cp /data/local/tmp/libhoudini.donor.so /system/lib64/libhoudini.so'
    adb shell 'cp /data/local/tmp/libnb.so /system/lib64/libnb.so'
    adb shell 'chmod 0644 /system/lib64/libhoudini.so /system/lib64/libnb.so'
    adb shell 'chown root:root /system/lib64/libhoudini.so /system/lib64/libnb.so'
    set_label /system/lib64/libhoudini.so u:object_r:system_lib_file:s0
    set_label /system/lib64/libnb.so u:object_r:system_lib_file:s0

    info "the binfmt runner loads the translator through libnb"
    # The exec path is a SECOND way into the translator, and it links it
    # directly.  Without this the runner would load the pristine donor and
    # the games started from a shell would run an unpatched translator.
    adb push "$RUNNER_PATCHED" /data/local/tmp/$RUNNER_NAME.patched >/dev/null
    adb shell "cp /data/local/tmp/$RUNNER_NAME.patched $RUNNER_PATH"
    adb shell "chmod 0755 $RUNNER_PATH"
    adb shell "chown root:root $RUNNER_PATH"
    set_label $RUNNER_PATH u:object_r:system_file:s0
    # The registration strings name the runner, and the rename moves it.
    for reg in arm64_exe arm64_dyn; do
        adb shell "sed -i 's|/system/bin/houdini64|$RUNNER_PATH|' /etc/aopc/$reg" 2>/dev/null || true
    done
    # The old name goes: it is the one the anti-cheat's rule set knows.
    adb shell "rm -f /system/bin/houdini64" 2>/dev/null || true

    info "pointing the bridge property at libnb"
    # The 's' command is not optional: toybox sed rejects '|a|b|' with
    # "bad pattern" and, because of 'set -e', that aborted the whole install
    # half way through with /system still mounted rw.
    adb shell "sed -i 's|^ro.dalvik.vm.native.bridge=libhoudini.so\$|ro.dalvik.vm.native.bridge=libnb.so|' /system/build.prop"
    adb shell "sed -i 's|ro.dalvik.vm.native.bridge=libhoudini.so|ro.dalvik.vm.native.bridge=libnb.so|' /system/etc/init/init.houdini.rc"
    # Do not trust the exit status of sed alone: a pattern that matches
    # nothing leaves the file unchanged and sed still exits 0.  Check the
    # RESULT, or a failed edit looks like a successful install.
    adb shell "grep -q '^ro.dalvik.vm.native.bridge=libnb.so\$' /system/build.prop" ||
        die "the bridge property in build.prop was not changed"
    adb shell "grep -q 'ro.dalvik.vm.native.bridge=libnb.so' /system/etc/init/init.houdini.rc" ||
        die "the bridge trigger in init.houdini.rc was not changed"
    adb shell 'grep -n "native.bridge" /system/build.prop /system/etc/init/init.houdini.rc'

    remount_ro
    ;;
restore)
    remount_rw
    info "putting the shipped blob back"
    if [ -f "$PATCHED_BLOB" ]; then
        adb push "$PATCHED_BLOB" /data/local/tmp/libhoudini.patched.so >/dev/null
        adb shell 'cp /data/local/tmp/libhoudini.patched.so /system/lib64/libhoudini.so'
    elif adb shell "test -f $BACKUP/libhoudini.so"; then
        adb shell "cp $BACKUP/libhoudini.so /system/lib64/libhoudini.so"
    else
        die "no blob to restore"
    fi
    adb shell 'rm -f /system/lib64/libnb.so'
    set_label /system/lib64/libhoudini.so u:object_r:system_lib_file:s0

    info "putting the binfmt runner back"
    # It has to go back too: left patched, it points at a libnb.so that has
    # just been deleted, and the exec path is dead.
    if [ -f "$RUNNER_PRISTINE" ]; then
        adb push "$RUNNER_PRISTINE" /data/local/tmp/houdini64.pristine >/dev/null
        adb shell "cp /data/local/tmp/houdini64.pristine $RUNNER_PATH"
    elif adb shell "test -f $BACKUP/$RUNNER_NAME"; then
        adb shell "cp $BACKUP/$RUNNER_NAME $RUNNER_PATH"
    else
        die "no pristine binfmt runner to restore"
    fi
    adb shell "chmod 0755 $RUNNER_PATH"
    adb shell "chown root:root $RUNNER_PATH"
    set_label $RUNNER_PATH u:object_r:system_file:s0
    # The registration strings name the runner, and the rename moves it.
    for reg in arm64_exe arm64_dyn; do
        adb shell "sed -i 's|/system/bin/houdini64|$RUNNER_PATH|' /etc/aopc/$reg" 2>/dev/null || true
    done
    # The old name goes: it is the one the anti-cheat's rule set knows.
    adb shell "rm -f /system/bin/houdini64" 2>/dev/null || true

    info "restoring build.prop and init.houdini.rc"
    # The backup lives on the DEVICE, so the test has to run there too.
    # Testing $BACKUP on the host was always false, and the restore silently
    # left the bridge property pointing at libnb.so with libnb.so deleted.
    if adb shell "test -f $BACKUP/build.prop"; then
        adb shell "cp $BACKUP/build.prop /system/build.prop"
    else
        die "no backed-up build.prop at $BACKUP"
    fi
    if adb shell "test -f $BACKUP/init.houdini.rc"; then
        adb shell "cp $BACKUP/init.houdini.rc /system/etc/init/init.houdini.rc"
    else
        die "no backed-up init.houdini.rc at $BACKUP"
    fi

    remount_ro
    ;;
*)
    die "usage: $0 install|restore"
    ;;
esac

info "state on the device"
# A missing file is not an error here: after a restore libnb.so is GONE, and
# that is the correct outcome.  One sha256sum over all three exits non-zero
# when any of them is absent, and with 'set -e' that aborted the script
# BEFORE the final remount_ro -- leaving /system mounted rw.
for f in /system/lib64/libhoudini.so /system/lib64/libnb.so $RUNNER_PATH; do
    if adb shell "test -e $f"; then
        adb shell "sha256sum $f"
    else
        echo "  (absent)  $f"
    fi
done
adb shell 'grep -n "native.bridge" /system/build.prop'
info "the labels"
adb shell "ls -Z /system/lib64/libhoudini.so /system/lib64/libnb.so $RUNNER_PATH 2>&1"
info "reboot for the new bridge property to be read"
echo "   (adb reboot, then: tools/libnb-verify.sh)"
