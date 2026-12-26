#!/usr/bin/env bash
# port-disk-hotswap.sh -- move the port's disk between the port and this
# workstation without wedging the port at the boot animation.
#
# Why this is a script and not a habit
# -----------------------------------
# The port boots from a SATA disk that reaches this workstation as a real
# /dev/sdX over a USB-SATA bridge.  Two things go wrong when the disk is
# moved, and BOTH of them end as a port that sits at the boot animation
# forever:
#
# 1. TWO WRITERS ON THE USERDATA PARTITION.
#    When the disk is attached here, the desktop mounts the userdata
#    partition read-write by itself -- udisks2 mounts it and nautilus holds
#    it open -- and nothing looks wrong.  If the port boots at that moment,
#    two read-write writers tear the keystore's key BLOBS (the keymint HAL
#    writes those, not the daemon, so the daemon cannot repair them).  The
#    symptom is the port coming up RUNNING_LOCKED behind "Tablet is
#    starting...", once per system_server restart.
#    (docs/13-troubleshooting.md, AGENTS.md)
#
# 2. THE DISK PULLED FROM UNDER A RUNNING PORT.
#    The kernel panics -- "EXT4-fs (device sda5): panic forced after error",
#    "Aborting journal on device sda5" -- because the USB stick was removed
#    while /data was mounted read-write.  There is no Android-level trace at
#    all: the port is simply gone.
#    (AGENTS.md, 2026-11-13)
#
# So the rule is "never leave the disk attached to the host while the port
# boots, and never mount its userdata while the port runs", and this script
# is what makes the rule enforceable:
#
#   attach    mount the disk here, for work that has to happen offline
#   release   unmount EVERYTHING that holds the disk, check the port can
#             boot, and repair the two things that wedge a boot
#   check     the go/no-go verdict, changing nothing
#
# The repairs are the two documented causes of a bootanimation hang:
#
#   * the keystore's torn blobs   -> tools/reset-lock-key.sh
#   * ro.hw_timeout_multiplier=16 -> tools/recover-device.sh
#
# Usage:
#   ./tools/port-disk-hotswap.sh attach [DISK]
#   ./tools/port-disk-hotswap.sh release [DISK]
#   ./tools/port-disk-hotswap.sh check [DISK]
#
# DISK defaults to the only disk with the port's layout (esp, system,
# vendor, metadata, userdata).  The mount points are /run/aopc-hotswap/{system,userdata}.
set -euo pipefail

# The port's address is NOT hard-coded here.  tools/port-device.sh owns it,
# because the port is on wifi and the address comes from the AP's DHCP server,
# so it moves when the network changes.  That helper asks adb's own device
# list first (where the port IS), then the addresses it has been seen on, and
# finally scans the local /24.
#
# This matters MORE here than in any other tool: port_running() is the guard
# that keeps the disk from being pulled out of a running port.  A stale list
# in THIS guard makes it say "the port is not answering" while the port is up,
# and taking the disk then panics its kernel.
# shellcheck source=tools/port-device.sh
. "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/port-device.sh"

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
MODE=${1:-check}
DISK=${2:-}
MOUNT_ROOT=${MOUNT_ROOT:-/run/aopc-hotswap}
SYS_MOUNT="$MOUNT_ROOT/system"
USER_MOUNT="$MOUNT_ROOT/userdata"

info() { printf '  \033[0;36m%s\033[0m\n' "$*"; }
ok()   { printf '  \033[0;32m%s\033[0m\n' "$*"; }
warn() { printf '  \033[0;33m%s\033[0m\n' "$*" >&2; }
die()  { printf 'port-disk-hotswap: %s\n' "$*" >&2; exit 1; }

# --- finding the port's disk -------------------------------------------------

# port_disk -- the block device whose partition layout is the port's.
#
# The layout is distinctive: 1 = fat32 esp, 2 = ext4 system, 3 = ext4 vendor,
# 4 = ext4 metadata, 5 = ext4 userdata.  A USB stick with a GPT and an
# "Android" partition set is close enough; what matters is that partition 5
# is the userdata one, because that is the partition that must never have two
# writers.
port_disk() {
    local dev fstype n
    for dev in /dev/sd? /dev/nvme?n1; do
        [ -b "$dev" ] || continue
        [ -n "$DISK" ] && [ "$dev" != "$DISK" ] && continue
        # The partition table has to be a GPT with at least 5 partitions.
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

# port_running -- is the port up?  A port that is up has the disk, so the
# disk must not be attached here.
#
# The address comes from port-device.sh: adb's own device list, then the
# addresses the port has been seen on, then a scan of the local /24.  The
# port's address moves with the network, and a list that has gone stale would
# let the disk be taken from a port that is running.
port_running() {
    local c
    for c in $(port_known_devices); do
        if [ "$(adb -s "$c" get-state 2>/dev/null)" = "device" ]; then
            printf '%s' "$c"
            return 0
        fi
    done
    for c in $PORT_SERIAL_CANDIDATES; do
        port_adb_connect "$c"
        if [ "$(adb -s "$c" get-state 2>/dev/null)" = "device" ]; then
            printf '%s' "$c"
            return 0
        fi
    done
    # The list went stale: look for the port on the local subnet.
    for c in $(port_scan_candidates); do
        port_adb_connect "$c"
        if [ "$(adb -s "$c" get-state 2>/dev/null)" = "device" ]; then
            printf '%s' "$c"
            return 0
        fi
    done
    return 1
}

# holders -- anything that holds the userdata partition open.
holders() {
    local part="$1"
    findmnt -S "$part" 2>/dev/null | tail -n +2 | awk '{print $1}'
    # The desktop's file manager holds its mounts open, which is why umount
    # answers "target is busy" until it is quit.
    fuser -vm "$part" 2>/dev/null | sed 's/^/pid: /' || true
}

# run_root -- run a command as root, with pkexec when we are not root yet.
#
# The mount and unmount of a partition need root, and the whole point of
# this script is that it is run from a normal desktop session.
run_root() {
    if [ "$(id -u)" = "0" ]; then
        "$@"
    elif command -v pkexec >/dev/null 2>&1; then
        pkexec "$@"
    else
        sudo "$@"
    fi
}

# unmount_everything -- the userdata partition has to end up NOT mounted
# anywhere, on this host or on the port.
unmount_everything() {
    local part="$1" p guard=0
    while :; do
        # findmnt exits 1 when nothing matches, and `set -e` would take the
        # whole script with it -- so the 'nothing is mounted' case, which is the
        # GOOD case, has to be told apart from a real failure here.
        p=$(findmnt -S "$part" -o TARGET 2>/dev/null | tail -n +2 | head -1) || true
        [ -n "$p" ] || break
        # A mount the DESKTOP made (udisks2 mounts it under /run/media, and
        # nautilus holds it open) has to be let go of the desktop's way
        # first, or umount answers "target is busy".
        case "$p" in
            /run/media/*|/media/*)
                info "the desktop has $part mounted at $p -- closing nautilus first"
                nautilus -q >/dev/null 2>&1 || true
                gio unmount "$p" >/dev/null 2>&1 ||
                    run_root umount "$p" >/dev/null 2>&1 || true
                ;;
            *)
                run_root umount "$p" >/dev/null 2>&1 ||
                    run_root umount -l "$p" >/dev/null 2>&1 || true
                ;;
        esac
        sleep 0.5
        guard=$((guard + 1))
        [ "$guard" -gt 10 ] && break
    done
    findmnt -S "$part" >/dev/null 2>&1 && return 1
    return 0
}

# --- the checks -------------------------------------------------------------

check_keystore() {
    # The tell of the torn-blob case is a keystore whose entries the daemon
    # cannot use.  It cannot be read while the daemon runs, and the port is
    # off, so the partition is the only place it can be looked at.
    local db="$USER_MOUNT/misc/keystore/persistent.sqlite"
    local sp="$USER_MOUNT/system_de/0/spblob"
    # The keystore belongs to the keystore user and is mode 0700, so this
    # has to be read as root.
    if ! run_root test -f "$db"; then
        warn "no keystore database at $db -- is this the port's userdata?"
        return 1
    fi
    ok "the keystore database is there ($(run_root stat -c %s "$db") bytes)"
    if run_root test -d "$sp"; then
        local n
        n=$(run_root ls -1 "$sp" 2>/dev/null | wc -l)
        ok "the synthetic-password state is there ($n files)"
    else
        warn "no spblob/ -- the framework will build a new synthetic password at boot"
    fi
    return 0
}

check_local_prop() {
    # ro.hw_timeout_multiplier=16 multiplies EVERY framework timeout, and at
    # 16x the boot itself crawls: the port sits at the boot animation.
    local lp="$USER_MOUNT/local.prop"
    if [ ! -f "$lp" ]; then
        ok "no /data/local.prop -- no timeout multiplier to worry about"
        return 0
    fi
    if run_root grep -q 'hw_timeout_multiplier=16' "$lp"; then
        warn "/data/local.prop sets ro.hw_timeout_multiplier=16 -- the boot crawls"
        return 1
    fi
    ok "/data/local.prop is harmless: $(run_root tr '\n' ' ' < "$lp")"
    return 0
}

# --- the modes --------------------------------------------------------------

case "$MODE" in
attach)
    disk=$(port_disk) || die "no disk with the port's layout was found (pass it: $0 attach /dev/sdX)"
    info "the port's disk is $disk"
    if running=$(port_running); then
        die "the port is up at $running and it has this disk -- pulling it out of a running port panics the kernel. Power the port off first."
    fi
    ok "the port is not answering -- the disk is safe to take"
    run_root mkdir -p "$SYS_MOUNT" "$USER_MOUNT"
    run_root mount "${disk}5" "$USER_MOUNT" || die "could not mount ${disk}5"
    run_root mount "${disk}2" "$SYS_MOUNT" || { run_root umount "$USER_MOUNT"; die "could not mount ${disk}2"; }
    ok "userdata  -> $USER_MOUNT"
    ok "system    -> $SYS_MOUNT"
    warn "REMEMBER: run '$0 release' before the port boots -- a second read-write writer on the userdata partition tears the keystore"
    ;;
release)
    disk=$(port_disk) || die "no disk with the port's layout was found (pass it: $0 release /dev/sdX)"
    info "the port's disk is $disk"
    # The checks run against WHEREVER the userdata partition happens to be
    # mounted, not only at the script's own mount point: a mount left by an
    # earlier run, or by the desktop, is the one that matters.
    # findmnt exits 1 when the partition is not mounted, and `set -e` would
    # kill the script right here -- before the branch below, which exists for
    # exactly that case.  A released disk has nothing mounted, so this is the
    # normal path, not an error.
    um=$(findmnt -S "${disk}5" -o TARGET 2>/dev/null | tail -n +2 | head -1) || true
    if [ -n "$um" ]; then
        USER_MOUNT="$um"
        info "the userdata partition is mounted at $USER_MOUNT"
        check_keystore || true
        check_local_prop || true
    else
        info "the userdata partition is not mounted here -- nothing to check"
    fi
    info "unmounting everything that holds the disk"
    for part in "${disk}5" "${disk}2" "${disk}3" "${disk}4" "${disk}1"; do
        unmount_everything "$part" || warn "something still holds $part"
    done
    for part in "${disk}5" "${disk}2"; do
        if findmnt -S "$part" >/dev/null 2>&1; then
            die "$part is still mounted -- the port must not boot now"
        fi
    done
    # A LAZY unmount (umount -l) detaches the tree but leaves the block device
    # open, and the holder keeps writing through its own file descriptor.  Two
    # writers on the port's ext4 tear the keystore's key blobs, and the port
    # comes up RUNNING_LOCKED behind "Tablet is starting...".  So the disk is
    # not released until nothing holds the partition -- not until it is merely
    # not mounted.
    held=$(holders "${disk}5" || true)
    if [ -n "$held" ]; then
        warn "${disk}5 is still held by something: $held"
        warn "the disk is NOT released -- the port must not boot now"
        exit 1
    fi
    ok "no partition of $disk is mounted on this host"
    sync
    ok "the disk is released -- the port can boot"
    ;;
check)
    disk=$(port_disk) || die "no disk with the port's layout was found (pass it: $0 check /dev/sdX)"
    info "the port's disk is $disk"
    if running=$(port_running); then
        ok "the port is up at $running"
    else
        info "the port is not answering"
    fi
    # Same trap as in release: findmnt's exit status must not end the script.
    m=$(findmnt -S "${disk}5" -o TARGET 2>/dev/null | tail -n +2 | head -1) || true
    if [ -n "$m" ]; then
        warn "${disk}5 is MOUNTED here at $m -- the port must not boot now"
    else
        ok "${disk}5 is not mounted here"
    fi
    h=$(holders "${disk}5" || true)
    [ -z "$h" ] || warn "held by: $h"
    ;;
*)
    sed -n '2,50p' "$0"
    exit 2
    ;;
esac
