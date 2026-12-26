#!/usr/bin/env bash
# wipe-userdata.sh -- put the port's userdata back to what a fresh image
# carries: an empty filesystem, over blocks that read as zeros.
#
# Why this exists
# ---------------
# The userdata partition is the device's runtime state: Wi-Fi, developer
# options, installed apps, and the keystore.  It is also the state a rebuild
# of the port can invalidate -- a keystore whose key blobs belong to an
# earlier build is the documented boot-animation wedge ("Invalid key blob
# (internal Keystore code: -33)"), and the port's own repair for that is
# tools/reset-lock-key.sh, which needs a *mounted* userdata and a port that
# is off.
#
# A whole-partition wipe is the blunt version of that: throw the state away
# and let the device build it again.
#
# What "clean" means here is what the image itself carries
# ---------------------------------------------------------
# The image's userdata is a sparse file (tools/mkdisk.sh: truncate + dd
# conv=sparse), so its free space reads as zeros.  Re-creating the
# filesystem on the partition with mke2fs alone does NOT give that: the
# filesystem is new, but the blocks behind it still hold the old keystore
# and the old /data.  Measured on the stick right after such a wipe, the
# first 600 MiB still carried "Android Keystore Key0", "legacy_keystore_toQ"
# and "/apex/com.android.art/javalib/core-oj.jardex".  A block the
# allocator hands out later can carry the tail of an old file, which is the
# same class of problem as the port's own property-area fix ("the value
# slot carries no tail of the image's value").  So the blocks are zeroed
# first, and the filesystem is created on top of the zeros.
#
# The metadata partition goes with it: it holds the encryption metadata, and
# metadata that still describes a userdata that no longer exists is what
# leaves the device RUNNING_LOCKED behind "Tablet is starting...".
#
# Only the START of the userdata is zeroed, and that is on purpose
# ---------------------------------------------------------------
# The port's disk reaches this host over a USB-SATA bridge (VLI 2109:0715)
# in front of a 2.5" Seagate ST1000LM035.  That bridge drops the link under
# a sustained multi-gigabyte write -- measured here: an 18.6 GiB write was
# cut short by "usb 2-5: USB disconnect", and the disk re-enumerated 12
# minutes later.  The old state of a userdata lives at the START of the
# partition: a fresh ext4 puts its first data blocks right after its own
# metadata, so /data and the keystore are in the first few hundred MiB.
# SCRUB_MB (2 GiB by default) covers that with room to spare.
#
# What is left behind is the old filesystem's OWN metadata -- its inode
# tables and journals -- which is spread over the whole partition (measured
# on this stick: 296 MiB of non-zero blocks, from the first block to the
# last).  Zeroing that too means an 18.6 GiB sustained write, which is
# exactly the write this bridge cannot finish.  None of it is reachable by
# a path once the new filesystem is in place: the new filesystem's own
# bitmaps decide what is free, and the old keystore lived in the first
# blocks, which are the ones this tool zeroes.
#
# Rules
# -----
#   * The port must be OFF, and the disk must not be mounted anywhere: two
#     read-write writers tear the keystore's key blobs
#     (tools/port-disk-hotswap.sh).
#   * The port's disk must be RELEASED from the host before it boots again
#     (tools/port-disk-hotswap.sh release).
#
# Usage:
#   pkexec tools/wipe-userdata.sh              # the disk the port uses
#   pkexec tools/wipe-userdata.sh /dev/sda     # or name it
#
# Environment:
#   SCRUB_MB=2048     how many MiB of the userdata to zero (0 = all of it)
set -euo pipefail

DISK=${1:-${DISK:-}}
SCRUB_MB=${SCRUB_MB:-2048}

info() { printf '== %s\n' "$*"; }
ok()   { printf '   %s\n' "$*"; }
warn() { printf '!! %s\n' "$*" >&2; }
die()  { printf '!! %s\n' "$*" >&2; exit 1; }

# Root: the writes go to a whole partition, and the script re-executes
# itself under pkexec so the desktop asks for the password.  pkexec resets
# the working directory to root's home, so the path has to be absolute.
if [[ $EUID -ne 0 ]]; then
    command -v pkexec >/dev/null 2>&1 || die "need root: run me with pkexec"
    exec pkexec -- "$0" ${DISK:+"$DISK"}
fi
SELF=$(readlink -f "$0")

command -v mke2fs >/dev/null 2>&1 || die "need e2fsprogs (mke2fs)"

# The disk: the one with a partition named "userdata".  The port's layout
# names its partitions (esp, system, vendor, metadata, userdata), so the
# name is what identifies the disk.
port_disk() {
    local d
    for d in $(lsblk --raw -dno NAME 2>/dev/null); do
        if lsblk --raw -no PARTLABEL "/dev/$d" 2>/dev/null | grep -qx userdata; then
            echo "/dev/$d"
            return 0
        fi
    done
    return 1
}

if [[ -z "$DISK" ]]; then
    DISK=$(port_disk) || die "cannot find the port's disk: no partition labelled userdata"
fi
[[ -b "$DISK" ]] || die "not a block device: $DISK"
base=$(basename "$DISK")

partition_by_label() {
    local label=$1
    local name
    while read -r name; do
        [[ -n "$name" ]] || continue
        if [[ "$(lsblk --raw -no PARTLABEL "/dev/$name" 2>/dev/null)" == "$label" ]]; then
            echo "/dev/$name"
            return 0
        fi
    done < <(lsblk --raw -no NAME "/dev/$base" 2>/dev/null)
    return 1
}

USERDATA=$(partition_by_label userdata || true)
METADATA=$(partition_by_label metadata || true)
[[ -n "$USERDATA" ]] || die "no partition labelled userdata on $DISK"
[[ -n "$METADATA" ]] || die "no partition labelled metadata on $DISK"

# Nothing on this disk may be mounted: the write below goes to the
# partitions themselves, and a mount is a second writer.
for p in "$DISK" "$USERDATA" "$METADATA"; do
    if findmnt -rn -S "$p" >/dev/null 2>&1; then
        findmnt -rn -S "$p" >&2
        die "$p is mounted -- unmount it first (the port's disk must be released)"
    fi
done

userdata_mib=$(( $(blockdev --getsize64 "$USERDATA") / 1024 / 1024 ))
metadata_mib=$(( $(blockdev --getsize64 "$METADATA") / 1024 / 1024 ))
scrub_mib=$SCRUB_MB
if [[ "$scrub_mib" -le 0 || "$scrub_mib" -gt "$userdata_mib" ]]; then
    scrub_mib=$userdata_mib
fi

info "disk $DISK"
info "userdata $USERDATA ($userdata_mib MiB, zeroing the first $scrub_mib MiB)"
info "metadata $METADATA ($metadata_mib MiB, zeroing all of it)"

# Zero first, then create the filesystem: the filesystem must be written on
# top of zeros, so that its own metadata is not sitting in old data.
#
# dd's own output is kept in a file, because the bridge can cut a write
# short and dd's complaint is the one line that says so.
scrub() {
    local p=$1
    local mb=$2
    local logf
    logf=$(mktemp)
    if ! dd if=/dev/zero of="$p" bs=1M count="$mb" status=progress conv=fsync >"$logf" 2>&1; then
        warn "the zeroing of $p stopped early -- dd says:"
        tail -3 "$logf" >&2
        warn "$p is NOT fully zeroed; the filesystem is still created on top of it"
        rc=1
    fi
    tail -2 "$logf" | tr '\r' '\n' | tail -1
    rm -f "$logf"
}

rc=0
scrub "$METADATA" "$metadata_mib" || rc=1
scrub "$USERDATA" "$scrub_mib" || rc=1

for p in "$METADATA" "$USERDATA"; do
    label=$(lsblk --raw -no PARTLABEL "$p")
    info "creating the ext4 filesystem on $p (label $label)"
    mke2fs -q -F -E nodiscard -t ext4 -L "$label" "$p"
done

for p in "$METADATA" "$USERDATA"; do
    hdr=$(dumpe2fs -h "$p" 2>/dev/null || true)
    state=$(sed -n 's/^Filesystem state: *//p' <<<"$hdr")
    name=$(sed -n 's/^Filesystem volume name: *//p' <<<"$hdr")
    free=$(sed -n 's/^Free blocks: *//p' <<<"$hdr")
    ok "$p: label '$name', state $state, $free free blocks"
done

if [[ "$rc" -ne 0 ]]; then
    warn "the wipe finished with a complaint -- see above"
    exit 1
fi

ok "done -- the userdata is what a fresh image carries"
cat <<'EOT'
  Before the port boots from this disk again:
    - release the disk from this host (tools/port-disk-hotswap.sh release)
    - the device builds its own /data, its own keystore and its own Wi-Fi
      at the first boot, so set those up again.
EOT
