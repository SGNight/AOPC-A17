#!/usr/bin/env bash
# Push the game key mapper's runtime pieces to a live device, without a full image.
#
# The mapper's engine is native C++ inside libinputflinger, and the control surface is
# `IInputManager` in the boot classpath plus `InputManagerService` in services.jar. So the
# pieces that have to change together are:
#
#   system/framework/framework.jar     the IInputManager interface (the AIDL transaction codes)
#   system/framework/services.jar      InputManagerService, the Java side of the shim
#   system/lib64/libinputflinger.so    the engine itself, and the native control surface
#   system/lib64/libandroid_servers.so the JNI that reaches the engine
#
# Pushing them one at a time is a broken device: an interface without its implementation
# fails the transaction, and an implementation without its interface never sees the call.
# They go in together, and the device reboots, because system_server holds the engine.
#
# The originals are copied to /data/local/tmp/aopc-keymapper-backup/ on the device first,
# so a bad push is undone by putting them back and rebooting again:
#
#   adb -s SERIAL push /data/local/tmp/aopc-keymapper-backup/framework.jar /system/framework/
#   adb -s SERIAL reboot
#
# The APK is pushed into /system/priv-app rather than installed with
# `adb install -r`: an install would move the app out of the priv-app and into
# /data/app, and Play Protect then flags it, because the tree's platform key
# is the public AOSP test key.
#
# Usage:
#   ./tools/hot-swap-keymapper.sh [--serial SERIAL] [--apk PATH] [--no-reboot]
set -euo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
AOSP="$X86_ROOT/android_17"
PRODUCT="$AOSP/out/target/product/aopc"

# The port's address moves with the network, so it is RESOLVED and never
# hard-coded: the old default (192.168.1.51) was a stale address, and a swap
# against it pushed to a port that was up and answering on another address.
SERIAL="${AOPC_ADB_SERIAL:-}"
APK=""
REBOOT=1

info() { printf '  \033[0;36m%s\033[0m\n' "$*"; }
ok()   { printf '  \033[0;32m%s\033[0m\n' "$*"; }
warn() { printf '  \033[0;33m%s\033[0m\n' "$*" >&2; }
die()  { printf 'hot-swap-keymapper: %s\n' "$*" >&2; exit 1; }

if [ -z "$SERIAL" ]; then
    # shellcheck source=port-device.sh
    . "$X86_ROOT/tools/port-device.sh"
    port_connect || die "the port was not reachable"
    SERIAL="$PORT_SERIAL"
fi

while [ $# -gt 0 ]; do
    case "$1" in
        --serial) SERIAL="${2:?--serial needs a value}"; shift 2 ;;
        --apk)    APK="${2:?--apk needs a value}"; shift 2 ;;
        --no-reboot) REBOOT=0; shift ;;
        -h|--help) sed -n '2,30p' "$0"; exit 0 ;;
        *) die "unknown argument: $1" ;;
    esac
done

adb_() { adb -s "$SERIAL" "$@"; }

# The artifacts, as (host path, device path).
FILES=(
    "$PRODUCT/system/framework/framework.jar:/system/framework/framework.jar"
    "$PRODUCT/system/framework/services.jar:/system/framework/services.jar"
    "$PRODUCT/system/lib64/libinputflinger.so:/system/lib64/libinputflinger.so"
    "$PRODUCT/system/lib64/libandroid_servers.so:/system/lib64/libandroid_servers.so"
)

for entry in "${FILES[@]}"; do
    host="${entry%%:*}"
    [ -f "$host" ] || die "missing build artifact: $host -- build it first"
done

info "device $SERIAL"
adb_ wait-for-device >/dev/null
if ! adb_ shell id 2>/dev/null | grep -q 'uid=0'; then
    adb_ root >/dev/null 2>&1 || true
    adb_ wait-for-device >/dev/null
fi
adb_ shell id | grep -q 'uid=0' || die "no root on the device -- the swap needs it"
ok "root"

adb_ remount >/dev/null 2>&1 || true
# /system is not always a mount of its own: on this image it is a directory on the root
# filesystem, which is already writable. So the check is not "is it mounted rw" but "can a
# file be put there".
if ! adb_ shell 'touch /system/.aopc-write-test' >/dev/null 2>&1; then
    # "adb remount" refuses on a device whose bootloader is locked, even when the root
    # filesystem itself is not write-protected: adbd is root here, so the mount can be
    # remounted read-write directly. Measured on the device: the root filesystem is ext4
    # mounted ro, "adb remount" says "Device must be bootloader unlocked", and
    # "mount -o remount,rw /" makes /system writable.
    info "adb remount did not take; remounting the root filesystem rw directly"
    adb_ shell 'mount -o remount,rw /' >/dev/null 2>&1 || true
fi
if ! adb_ shell 'touch /system/.aopc-write-test' >/dev/null 2>&1; then
    die "/system is not writable -- neither adb remount nor mount -o remount,rw / took"
fi
ok "/system is writable"

BACKUP=/data/local/tmp/aopc-keymapper-backup
adb_ shell "mkdir -p $BACKUP" >/dev/null
for entry in "${FILES[@]}"; do
    device_path="${entry#*:}"
    name="$(basename "$device_path")"
    # Keep the first copy: the backup is the state before the first swap, not the state
    # before the last one.
    adb_ shell "[ -f $BACKUP/$name ] || cp $device_path $BACKUP/$name" >/dev/null
done
ok "originals backed up to $BACKUP"

# The push is not a push over the live file.
#
# It goes to a temporary name in the same directory and is then moved into
# place, and the digest is compared after the move.  The port's adb link drops
# every few minutes, and a push that is cut in half would leave a truncated
# framework.jar where the system's own file was -- and the reboot at the end
# would boot-loop on it.  The identity hot-swap does the same thing, and the
# reason is written down there.
push_into() {
    local src="$1" dst="$2"
    # The temporary name is a dot-file in the same directory: a name that ends in
    # ".apk" would be picked up by the package manager's scan of /system/priv-app.
    local tmp="$(dirname "$dst")/.$(basename "$dst").aopc-swap"
    local want after
    want="$(sha256sum "$src" | cut -d' ' -f1)"
    adb_ push "$src" "$tmp" >/dev/null || die "cannot push $src"
    adb_ shell "mv -f '$tmp' '$dst'" >/dev/null || die "cannot install $dst"
    after="$(adb_ shell "sha256sum '$dst' 2>/dev/null" | cut -d' ' -f1 | tr -d '\r')"
    [ "$after" = "$want" ] || die "the digest of $dst is $after and the file's is $want"
}

for entry in "${FILES[@]}"; do
    host="${entry%%:*}"
    device_path="${entry#*:}"
    name="$(basename "$device_path")"
    info "push $name"
    push_into "$host" "$device_path"
    # The label matters: the file has to keep the one its neighbours have, or SELinux
    # denies the read that comes right after the reboot.
    adb_ shell "chmod 644 $device_path; chown root:root $device_path; restorecon $device_path" >/dev/null
done
ok "framework, services and libinputflinger pushed"

# The APK is pushed into /system, not installed with `adb install -r`.
#
# `adb install -r` would move the app out of the priv-app and into /data/app as
# an UPDATED_SYSTEM_APP. That is a real downgrade of the app: it stops being a
# privileged system app, and -- because the tree's platform key is the public
# AOSP test key -- Play Protect then flags it as an app signed with a test
# key and offers to uninstall it. Pushing the same signed APK into
# /system/priv-app keeps it exactly where it was, and the reboot at the end
# makes the package manager pick it up.
APK_SRC="$PRODUCT/system/priv-app/GamesManager/GamesManager.apk"
APK_DST="/system/priv-app/GamesManager/GamesManager.apk"
if [ -n "$APK" ]; then
    [ -f "$APK" ] || die "no APK at $APK"
    APK_SRC="$APK"
fi
if [ -f "$APK_SRC" ]; then
    info "push the app into /system/priv-app"
    adb_ shell "mkdir -p $(dirname "$APK_DST")" >/dev/null
    adb_ shell "[ -f $BACKUP/GamesManager.apk ] || cp $APK_DST $BACKUP/GamesManager.apk" >/dev/null
    push_into "$APK_SRC" "$APK_DST"
    adb_ shell "chmod 644 $APK_DST; chown root:root $APK_DST; restorecon $APK_DST" >/dev/null
    ok "app pushed"
else
    warn "no app APK at $APK_SRC -- only the framework was swapped"
fi

if [ "$REBOOT" -eq 1 ]; then
    info "rebooting"
    adb_ reboot >/dev/null 2>&1 || true
    adb_ wait-for-device >/dev/null
    ok "device is back"
else
    warn "no reboot -- system_server still holds the old engine"
fi

ok "done"
