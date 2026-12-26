#!/usr/bin/env bash
# port-kernel-update.sh -- put a new kernel on the port's ESP, over adb.
#
# The port boots the kernel from the ESP on its own disk, and the disk is
# not on this host -- the port mounts the ESP itself (the disk never comes
# here, see tools/port-disk-hotswap.sh).  So the kernel is written the way
# the GRUB config is written: the file is pushed over adb and the ESP is
# mounted ON THE PORT, edited there, and unmounted again.
#
# The old kernel is kept as /bzImage.bak before the new one goes in, so a
# kernel that does not boot is one GRUB edit away from being undone: pick
# any entry, press 'e', and put /bzImage.bak in place of /bzImage.
#
# The digests are compared on the device afterwards.  A kernel that is
# half-written is a kernel that does not boot, and the ESP is a FAT file
# system on the disk the port boots from.
#
#   tools/port-kernel-update.sh [--reboot] [bzImage]
#
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail

unset -f grep egrep fgrep 2>/dev/null || true

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$X86_ROOT"

. ./tools/port-device.sh

info() { printf '== %s\n' "$*"; }
ok()   { printf '   ok: %s\n' "$*"; }
warn() { printf '   warn: %s\n' "$*" >&2; }
die()  { printf '   die: %s\n' "$*" >&2; exit 1; }

REBOOT=0
BZIMAGE="$X86_ROOT/linux/arch/x86/boot/bzImage"

while [ $# -gt 0 ]; do
    case "$1" in
    --reboot) REBOOT=1; shift ;;
    -h|--help) sed -n '2,20p' "$0"; exit 0 ;;
    *) BZIMAGE="$1"; shift ;;
    esac
done

[ -f "$BZIMAGE" ] || die "no kernel at $BZIMAGE (run ./build.sh kernel)"

port_connect || die "the port is not reachable"
P="$PORT_SERIAL"
adb -s "$P" root >/dev/null 2>&1 || true
adb -s "$P" wait-for-device >/dev/null

LOCAL_SHA=$(sha256sum "$BZIMAGE" | cut -d' ' -f1)
info "the kernel: $BZIMAGE"
ok "sha256 (host): $LOCAL_SHA"

adb -s "$P" push "$BZIMAGE" /data/local/tmp/bzImage.new >/dev/null \
    || die "cannot push the kernel"
ok "pushed to the port"

# The device-side part: the ESP is mounted, the old kernel is kept, the new
# one goes in, and the ESP is unmounted again -- always, even if a step
# fails, because a mounted ESP is a mounted ESP.
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

cat > "$WORK/install.sh" <<'EOS'
#!/system/bin/sh
set -e
MNT=/mnt/esp
mkdir -p $MNT
# The ESP's own name and not its number: sda1 is what the disk's
# enumeration gave it today, and it is not what it is tomorrow.
ESP=/dev/block/by-name/esp
[ -e "$ESP" ] || ESP=/dev/block/sda1
mount -t vfat $ESP $MNT
trap 'cd /; umount $MNT' EXIT
cd $MNT
NEW=$(sha256sum /data/local/tmp/bzImage.new | cut -d' ' -f1)
OLD=$(sha256sum bzImage | cut -d' ' -f1)
if [ "$NEW" = "$OLD" ]; then
    # Already this build: do not touch the backup, or the kernel that
    # does not boot would be overwritten by the kernel that does.
    echo "$OLD" > /data/local/tmp/bzImage.sha
    exit 0
fi
# The old kernel is kept: a kernel that does not boot is one GRUB edit
# away from being undone.
cp -f bzImage bzImage.bak
cp -f /data/local/tmp/bzImage.new bzImage
sync
sha256sum bzImage | cut -d' ' -f1 > /data/local/tmp/bzImage.sha
EOS

adb -s "$P" push "$WORK/install.sh" /data/local/tmp/aopc-kernel-install.sh >/dev/null \
    || die "cannot push the installer"
adb -s "$P" shell "chmod 755 /data/local/tmp/aopc-kernel-install.sh && /data/local/tmp/aopc-kernel-install.sh" \
    | sed 's/^/   /' > "$WORK/out"

# The digest comes back as DATA and not as log text: the installer writes
# it to a file on the port and the host reads that file.  Picking a
# 64-character hex string out of the installer's output was a parse of
# the wrong thing -- and it would have matched any other hex string the
# installer ever printed.
DEVICE_SHA=$(adb -s "$P" shell 'cat /data/local/tmp/bzImage.sha' | tr -d '\r\n')
if [ "$DEVICE_SHA" != "$LOCAL_SHA" ]; then
    warn "the kernel on the ESP does not match the build:"
    warn "   host:   $LOCAL_SHA"
    warn "   device: ${DEVICE_SHA:-<none>}"
    die "the ESP carries a kernel that is not this build"
fi
ok "sha256 (device): $DEVICE_SHA -- the ESP carries this build"

if [ "$REBOOT" = "1" ]; then
    info "rebooting the port"
    adb -s "$P" reboot
    ok "the port is rebooting into the new kernel"
else
    ok "the new kernel is on the ESP; it boots at the next reboot"
fi
