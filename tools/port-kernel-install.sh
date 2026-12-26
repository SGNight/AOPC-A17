#!/usr/bin/env bash
# port-kernel-install.sh -- put a NEW kernel on the port's boot partition.
#
# The port boots from a SATA disk: the firmware hands over to GRUB on the
# ESP, and GRUB loads /bzImage from it.  A kernel change therefore needs
# the ESP written -- and there are two ways to do that.
#
#   live      The port is up and the disk is inside it.  The ESP is
#             mounted on the port itself, the old kernel is kept as
#             /bzImage.previous, and the new one is written and its
#             digest compared.  The running kernel is in memory, so the
#             file on the ESP is only read at the NEXT boot.
#
#   offline   The disk is here (the port is off, and the disk is on the
#             USB-SATA bridge).  This is the repair path: it is what
#             puts a working kernel back when a live write left the
#             port unbootable.
#
# What both do:
#
#   * keep the kernel that was there, under the name /bzImage.previous,
#     so a boot that goes wrong is one word away in the GRUB menu
#     (press 'e' on "Normal Boot" and change /bzImage to
#     /bzImage.previous, then F10),
#   * write the new kernel to a temporary name first, compare its
#     digest, and only then put it in place -- a kernel that did not
#     land is a port that boots the old one and says so,
#   * leave the userdata partition alone.  It is the partition that
#     tears the keystore's key blobs when two hosts write it, and
#     neither mode touches it.
#
# usage:
#   tools/port-kernel-install.sh live
#   tools/port-kernel-install.sh offline [disk]
#
#   disk   the port's disk (/dev/sdX) for the offline mode.  Without it
#          the only disk with the port's layout is used.
set -euo pipefail

unset -f grep egrep fgrep 2>/dev/null || true

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$X86_ROOT"

. ./tools/port-device.sh

info() { printf '== %s\n' "$*"; }
ok()   { printf '   ok: %s\n' "$*"; }
warn() { printf '   warn: %s\n' "$*" >&2; }
die()  { printf '   die: %s\n' "$*" >&2; exit 1; }

NEW_KERNEL="${NEW_KERNEL:-$X86_ROOT/linux/arch/x86/boot/bzImage}"
MODE="${1:-}"
DISK="${2:-${DISK:-}}"

[ -f "$NEW_KERNEL" ] || die "there is no built kernel at $NEW_KERNEL (run ./build.sh kernel)"
new_sha=$(sha256sum "$NEW_KERNEL" | cut -d' ' -f1)
info "the built kernel is $new_sha ($(du -h "$NEW_KERNEL" | cut -f1))"

run_root() {
    if [ "$(id -u)" = "0" ]; then
        "$@"
    elif command -v pkexec >/dev/null 2>&1; then
        pkexec "$@"
    else
        sudo "$@"
    fi
}

# --- the live mode: the ESP is mounted on the port itself ------------------

install_live() {
    local serial
    serial=$(port_serial)
    adb -s "$serial" root >/dev/null 2>&1 || true
    sleep 2
    adb -s "$serial" wait-for-device >/dev/null 2>&1

    # The root shell, and there are two ways to get one.
    #
    # adbd's own root is the first way, and this port's adbd refuses it:
    # "adbd cannot run as root in production builds", even though the port
    # is a userdebug build (ro.build.type=userdebug, ro.debuggable=1).  So
    # the port's OWN root is the second way: KernelSU's su, which is what
    # the port carries anyway.
    #
    # The command is passed as ONE argument to `su 0 sh -c`, so the device's
    # own shell sees the command as a single string and does not split it.
    ROOT_PREFIX=""
    if [ "$(adb -s "$serial" shell id -u 2>/dev/null | tr -d '\r')" = "0" ]; then
        ok "adbd gave a root shell"
    elif [ "$(adb -s "$serial" shell 'su 0 id -u' 2>/dev/null | tr -d '\r')" = "0" ]; then
        ROOT_PREFIX="su 0 "
        ok "adbd has no root shell; the port's own su is the root"
    else
        die "no root shell on the port"
    fi

    # port_root <command> -- run a command as root on the port.
    port_root() {
        if [ -n "$ROOT_PREFIX" ]; then
            adb -s "$serial" shell "su 0 sh -c '$1'"
        else
            adb -s "$serial" shell "$1"
        fi
    }

    info "the ESP as the port sees it"
    port_root 'mkdir -p /mnt/aopc-esp && mount -o rw /dev/block/sda1 /mnt/aopc-esp &&
        df -h /mnt/aopc-esp | tail -1; ls -l /mnt/aopc-esp/bzImage' ||
        die "could not mount the ESP on the port"

    local old_sha
    old_sha=$(port_root 'sha256sum /mnt/aopc-esp/bzImage' | cut -d' ' -f1 | tr -d '\r')
    [ -n "$old_sha" ] || die "the ESP carries no kernel"
    info "the kernel on the ESP is ${old_sha:0:12}"

    if [ "$old_sha" = "$new_sha" ]; then
        ok "the ESP already carries this kernel -- nothing to write"
        port_root 'umount /mnt/aopc-esp'
        return 0
    fi

    info "the new kernel goes to the port"
    adb -s "$serial" push "$NEW_KERNEL" /data/local/tmp/bzImage.new >/dev/null ||
        die "cannot push the kernel"

    # The write: a temporary name first, the digest compared, and only
    # then the old one kept and the new one put in its place.
    port_root 'cp /data/local/tmp/bzImage.new /mnt/aopc-esp/bzImage.new && sync'
    local landed
    landed=$(port_root 'sha256sum /mnt/aopc-esp/bzImage.new' | cut -d' ' -f1 | tr -d '\r')
    [ "$landed" = "$new_sha" ] || die "the kernel on the ESP is ${landed:0:12} and the build is ${new_sha:0:12}"
    ok "the kernel is on the ESP and its digest is the build's"

    port_root 'cp /mnt/aopc-esp/bzImage /mnt/aopc-esp/bzImage.previous &&
        mv -f /mnt/aopc-esp/bzImage.new /mnt/aopc-esp/bzImage && sync'
    local now
    now=$(port_root 'sha256sum /mnt/aopc-esp/bzImage' | cut -d' ' -f1 | tr -d '\r')
    [ "$now" = "$new_sha" ] || die "the kernel in place is ${now:0:12} and the build is ${new_sha:0:12}"
    ok "/bzImage is the new kernel and /bzImage.previous is the old one (${old_sha:0:12})"

    port_root 'umount /mnt/aopc-esp && rm -f /data/local/tmp/bzImage.new'
    ok "the ESP is unmounted"
    info "reboot the port to boot it: adb -s $serial reboot"
    info "if it does not come back: pick 'Normal Boot' in the GRUB menu, press 'e',"
    info "and change /bzImage to /bzImage.previous -- or attach the disk here and"
    info "run '$0 offline'"
}

# --- the offline mode: the disk is here ------------------------------------

port_up() {
    local c
    for c in $(port_known_devices); do
        [ "$(adb -s "$c" get-state 2>/dev/null)" = "device" ] && return 0
    done
    for c in $PORT_SERIAL_CANDIDATES; do
        port_adb_connect "$c"
        [ "$(adb -s "$c" get-state 2>/dev/null)" = "device" ] && return 0
    done
    for c in $(port_scan_candidates); do
        port_adb_connect "$c"
        [ "$(adb -s "$c" get-state 2>/dev/null)" = "device" ] && return 0
    done
    return 1
}

# The port's disk: 1 = fat32 esp, 2 = ext4 system, 3 = ext4 vendor,
# 4 = ext4 metadata, 5 = ext4 userdata.
find_disk() {
    local dev fstype n
    for dev in /dev/sd? /dev/nvme?n1; do
        [ -b "$dev" ] || continue
        [ -n "$DISK" ] && [ "$dev" != "$DISK" ] && continue
        n=$(lsblk -no PARTTYPE "$dev" 2>/dev/null | grep -c . || true)
        [ "${n:-0}" -ge 5 ] || continue
        fstype=$(lsblk -no FSTYPE "${dev}5" 2>/dev/null | head -1)
        [ "$fstype" = "ext4" ] || continue
        fstype=$(lsblk -no FSTYPE "${dev}1" 2>/dev/null | head -1)
        [ "$fstype" = "vfat" ] || [ "$fstype" = "fat32" ] || continue
        printf '%s' "$dev"
        return 0
    done
    return 1
}

install_offline() {
    local mount_dir=/mnt/aopc-esp
    if port_up; then
        die "the port is up and it has this disk. Power it off first -- a disk pulled out of a running port panics its kernel."
    fi
    ok "the port is not answering -- the disk is safe to take"

    local disk
    disk=$(find_disk) || die "no disk with the port's layout was found (pass it: $0 offline /dev/sdX)"
    info "the port's disk is $disk"

    run_root mkdir -p "$mount_dir"
    run_root mount "${disk}1" "$mount_dir" || die "could not mount ${disk}1 (the ESP)"
    ok "the ESP is mounted at $mount_dir"

    [ -f "$mount_dir/bzImage" ] || die "there is no /bzImage on the ESP -- this is not the port's disk"

    local old_sha landed
    old_sha=$(sha256sum "$mount_dir/bzImage" | cut -d' ' -f1)
    info "the kernel on the disk is ${old_sha:0:12}"

    if [ "$old_sha" = "$new_sha" ]; then
        ok "the disk already carries this kernel -- nothing to write"
        run_root umount "$mount_dir"
        return 0
    fi

    run_root cp -a "$mount_dir/bzImage" "$mount_dir/bzImage.previous"
    ok "the old kernel is kept as bzImage.previous"
    run_root cp -f "$NEW_KERNEL" "$mount_dir/bzImage.new"
    run_root sync
    landed=$(sha256sum "$mount_dir/bzImage.new" | cut -d' ' -f1)
    [ "$landed" = "$new_sha" ] || die "the kernel on the disk is ${landed:0:12} and the build is ${new_sha:0:12}"
    run_root mv -f "$mount_dir/bzImage.new" "$mount_dir/bzImage"
    run_root sync
    landed=$(sha256sum "$mount_dir/bzImage" | cut -d' ' -f1)
    [ "$landed" = "$new_sha" ] || die "the kernel in place is ${landed:0:12} and the build is ${new_sha:0:12}"
    ok "the new kernel is on the disk (${new_sha:0:12})"

    run_root umount "$mount_dir"
    ok "the ESP is unmounted"
    info "put the disk back in the port and boot it; then check: adb shell uname -a"
}

case "$MODE" in
live)    install_live ;;
offline) install_offline ;;
*)
    sed -n '2,45p' "$0"
    exit 2
    ;;
esac
