#!/usr/bin/env bash
# port-hotswap.sh -- put changed files into the RUNNING port, over adb.
#
# The port's disk is a separate physical PC: verifying a rebuilt file normally
# means moving the disk, flashing the image and booting it.  That is a whole
# afternoon of moving hardware, and it is not needed to check that a file is
# the one the build produced -- the file can be pushed into the partition the
# port is already running from, and the port rebooted.
#
#     ./tools/port-hotswap.sh <local-file> <device-path> [<local-file> <device-path> ...]
#     ./tools/port-hotswap.sh --reboot <local-file> <device-path> ...
#
# What it does, per pair:
#
#   * finds the mount point the device path lives on (the port's / is one
#     partition and /vendor is another) and remounts THAT one read-write --
#     and puts it back the way it was found when the swap is done, because a
#     partition left writable is a change the running port did not ask for;
#   * reads the file that is there now -- its owner, its mode and its SELinux
#     context -- because the replacement has to carry the same three;
#   * pushes the new file to a temporary name in the SAME directory and renames
#     it over the old one, which is atomic: a process that has the old file
#     mapped keeps the old inode instead of faulting on a truncated file;
#   * restores the owner, the mode and the context, and verifies the digest of
#     what is on the device against the digest of what was pushed.
#
# It does NOT reboot unless --reboot is given, it does NOT write anything
# outside the paths it is given, and it leaves every partition it touched the
# way it found it -- read-write only while the swap needs it.
#
# The port has no dm-verity (plain ext4, verified 2026-11-28), so the
# partitions can be remounted read-write.  If that ever stops being true, the
# remount fails here and nothing is written -- which is the right outcome.
#
# A JAR OR AN APK IS NOT A FILE LIKE THE OTHERS
#
#   ART compiles the framework's jars, and the code of services.jar is NOT in
#   the boot image: it lives in the dalvik-cache, under
#   /data/misc/apexdata/com.android.art/dalvik-cache.  A jar that is replaced
#   while its cache entry sits beside it keeps the OLD code, so the entry has
#   to be moved aside before the port is restarted:
#
#       adb shell 'cd /data/misc/apexdata/com.android.art/dalvik-cache/x86_64 &&
#                  for f in system@framework@services.jar@classes.*; do mv "$f" "$f.stale"; done'
#
#   `cmd package compile` does not help: it takes a PACKAGE name, not a path,
#   and services.jar is not a package.  ART recompiles the jar at the next
#   boot -- a few minutes -- and the package manager re-reads the manifest,
#   so a new uses-permission needs that same restart.
#
# SPDX-License-Identifier: Apache-2.0

set -euo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$X86_ROOT"

# shellcheck source=tools/port-device.sh
. "$X86_ROOT/tools/port-device.sh"

REBOOT=0
if [ "${1:-}" = "--reboot" ]; then
    REBOOT=1
    shift
fi

if [ "$#" -eq 0 ] || [ $(( $# % 2 )) -ne 0 ]; then
    echo "usage: $0 [--reboot] <local-file> <device-path> [<local-file> <device-path> ...]" >&2
    exit 2
fi

info() { printf '  \033[0;36m%s\033[0m\n' "$*"; }
ok()   { printf '  \033[0;32mok\033[0m   %s\n' "$*"; }
warn() { printf '  \033[0;33mwarn\033[0m %s\n' "$*"; }
die()  { printf '  \033[0;31mFAIL\033[0m %s\n' "$*" >&2; exit 1; }

port_connect || die "the port is not reachable"
PORT_SERIAL="$PORT_SERIAL"

# The shell the port gives us is already root (adb root works on this image),
# so every command below runs as root without a su of its own.
case "$(adb -s "$PORT_SERIAL" shell id)" in
    "uid=0(root)"*) ;;
    *) die "the port's shell is not root" ;;
esac

# ps_mount_table -- the port's mount table: the device, the mount point and
# the options.  /proc/mounts has six fields; the mount point is the second and
# the options are the fourth.  The options are what say whether the partition
# was read-only, and that is what has to be put back when the swap is done.
ps_mount_table() {
    adb -s "$PORT_SERIAL" shell 'cat /proc/mounts' \
        | awk '{ print $1, $2, $4 }'
}

# The partitions this script made writable, and the state each one was in
# before.  A partition left writable is a partition the running port did not
# ask to be writable, so every one of them is put back the way it was found --
# on the way out, and after a failure too.
REMOUNTED=()
REMOUNT_MODE=()

remount_rw() {
    local mp="$1" mode="$2"
    case " ${REMOUNTED[*]} " in
        *" $mp "*) return 0 ;;
    esac
    adb -s "$PORT_SERIAL" shell "mount -o remount,rw '$mp'" >/dev/null 2>&1 \
        || die "cannot remount $mp read-write"
    REMOUNTED+=("$mp")
    REMOUNT_MODE+=("$mode")
}

# Put every partition back the way it was found.  The exit trap calls this,
# so a failure in the middle of a swap does not leave a system partition
# writable either.
restore_partitions() {
    local i
    for i in "${!REMOUNTED[@]}"; do
        if restore_one "${REMOUNTED[$i]}" "${REMOUNT_MODE[$i]}"; then
            info "${REMOUNTED[$i]} is back to ${REMOUNT_MODE[$i]}"
        else
            warn "cannot remount ${REMOUNTED[$i]} back to ${REMOUNT_MODE[$i]} -- it is left writable, and the port has to be rebooted to put it back"
        fi
    done
}

# Put one partition back the way it was found.  A partition that was just
# written to can refuse: ext4 answers EBUSY ("Device or resource busy") while
# it still has the writes open, and a flush alone does not always settle it
# (measured 2026-12-19: it stayed EBUSY after a sync, and the reboot is what
# put it back).  So try once more after a flush.
restore_one() {
    local mp="$1" mode="$2"
    if adb -s "$PORT_SERIAL" shell "mount -o remount,$mode '$mp'" >/dev/null 2>&1; then
        return 0
    fi
    adb -s "$PORT_SERIAL" shell "sync" >/dev/null 2>&1 || true
    adb -s "$PORT_SERIAL" shell "mount -o remount,$mode '$mp'" >/dev/null 2>&1
}
trap restore_partitions EXIT

SWAPPED=0
while [ "$#" -gt 0 ]; do
    local_file="$1"
    device_path="$2"
    shift 2

    [ -f "$local_file" ] || die "$local_file is not a file"

    want_sha="$(sha256sum "$local_file" | cut -d' ' -f1)"
    size="$(stat -c %s "$local_file")"

    mp_and_opts="$(ps_mount_table | awk -v p="$device_path" '
        {
            mp = $2
            sub(/\/+$/, "", mp)
            if (mp == "") mp = "/"
            prefix = (mp == "/") ? "/" : mp "/"
            if (index(p, prefix) == 1 && length(mp) > best) {
                best = length(mp)
                bestmp = $2
                bestopts = $3
            }
        }
        END { print bestmp "|" bestopts }')"
    mp="${mp_and_opts%%|*}"
    opts="${mp_and_opts##*|}"
    [ -n "$mp" ] || die "$device_path is not on any of the port's mounts"

    # Was this partition read-only?  That is the state it is put back in, so
    # a partition the port itself keeps writable stays writable and a system
    # partition goes back to read-only.
    case ",$opts," in
        *,ro,*) mp_mode=ro ;;
        *) mp_mode=rw ;;
    esac

    info "$device_path  (on $mp, $size bytes, $mp_mode before the swap)"

    # The file that is there now: its owner, its mode and its context.  The
    # replacement carries the same three, or the framework will refuse to load
    # it (a wrong context) or fail to write to it (a wrong mode).
    #
    # The mode comes from `stat -c %a` and not from `ls`: `ls` prints the mode
    # as "-rw-r--r--", and handing THAT to chmod makes chmod read the leading
    # dash as an option -- which leaves the file at mode 000 (measured
    # 2026-11-28, on this very file).  The numeric mode is what chmod wants.
    old_stat="$(adb -s "$PORT_SERIAL" shell "stat -c '%a %U %G' '$device_path'" 2>/dev/null || true)"
    old_mode="$(printf '%s\n' "$old_stat" | awk '{ print $1 }')"
    old_owner="$(printf '%s\n' "$old_stat" | awk '{ print $2 }')"
    old_group="$(printf '%s\n' "$old_stat" | awk '{ print $3 }')"
    # The context is the field that looks like one ("u:object_r:..."): the
    # column is not in a fixed place, because ls leaves the link count out
    # sometimes and the size and the date shift with it.
    #
    # The `|| true` is what keeps a file that is NOT there yet from killing the
    # script: the port's toybox `ls` answers a missing path with "Invalid
    # argument" and a non-zero status, pipefail turns that into the exit of
    # the whole pipeline, and `set -e` then ends the script -- silently, with
    # the error output sent to /dev/null.  The branch below is the one that
    # handles a file that is not there; without this, it was unreachable.
    old_ctx="$(adb -s "$PORT_SERIAL" shell "ls -laZ '$device_path'" 2>/dev/null \
        | awk '{ for (i = 1; i <= NF; i++) if ($i ~ /^u:/) { print $i; exit } }' || true)"

    if [ -z "$old_mode" ] || [ -z "$old_owner" ]; then
        warn "$device_path is not there; it will be created"
        # A file that is not there yet has no mode of its own, so it takes
        # the mode of the BUILD'S copy of it -- the build gives a binary the
        # exec bit and a configuration file none.  The hardcoded 644 was
        # wrong for a binary: init could not exec it, the service never
        # started, and the framework waited for a service that was never
        # coming (measured 2026-12-20 on the sensors HAL).
        old_mode="$(stat -c %a "$local_file")"
        old_owner=root
        old_group=root
        old_ctx=""
    fi

    remount_rw "$mp" "$mp_mode"

    dir="$(dirname "$device_path")"
    base="$(basename "$device_path")"
    # The transport file lives in /data/local/tmp and the install file in the
    # target's own directory, and they must not be the same path: a target
    # that IS in /data/local/tmp would make the copy a copy onto itself,
    # which toybox refuses ("cp: '...' is '...'").  So the transport carries
    # its own name.
    tmp="/data/local/tmp/.hotswap-push-$base"

    adb -s "$PORT_SERIAL" push "$local_file" "$tmp" >/dev/null \
        || die "the push of $local_file failed"

    # The rename has to happen on the same filesystem as the target, so the
    # temporary file is created in the target's own directory.  A push into
    # /data/local/tmp first is only the transport.
    #
    # The trap removes both temporaries when anything in the block fails: a
    # copy that dies halfway leaves a partial file in the target's own
    # directory, and a system partition nothing cleans up keeps it there for
    # good (the port's partitions are plain ext4 -- there is no reimage that
    # would sweep it away).
    adb -s "$PORT_SERIAL" shell "
        set -e
        trap 'rm -f $tmp $dir/.hotswap-$base' EXIT
        cp '$tmp' '$dir/.hotswap-$base'
        rm -f '$tmp'
        chown $old_owner:$old_group '$dir/.hotswap-$base'
        chmod $old_mode '$dir/.hotswap-$base'
        mv '$dir/.hotswap-$base' '$device_path'
    " || die "the install of $device_path failed"

    # The context is restored from the policy, and then compared with the one
    # the file had: restorecon knows the policy's answer for the path, and the
    # old file's answer is what the framework expects.
    if [ -n "$old_ctx" ]; then
        adb -s "$PORT_SERIAL" shell "restorecon '$device_path'" >/dev/null 2>&1 || true
        new_ctx="$(adb -s "$PORT_SERIAL" shell "ls -Za '$device_path'" 2>/dev/null | awk '{ for (i = 1; i <= NF; i++) if ($i ~ /^u:/) { print $i; exit } }' || true)"
        if [ "$new_ctx" != "$old_ctx" ]; then
            adb -s "$PORT_SERIAL" shell "chcon '$old_ctx' '$device_path'" \
                || die "cannot restore the context of $device_path"
            new_ctx="$(adb -s "$PORT_SERIAL" shell "ls -Za '$device_path'" 2>/dev/null | awk '{ for (i = 1; i <= NF; i++) if ($i ~ /^u:/) { print $i; exit } }' || true)"
        fi
        [ "$new_ctx" = "$old_ctx" ] \
            || die "$device_path has the context $new_ctx, not $old_ctx"
    fi

    # The same `|| true`: a digest that cannot be read is a mismatch to be
    # reported below, not a reason to end the script without a word.
    got_sha="$(adb -s "$PORT_SERIAL" shell "sha256sum '$device_path'" 2>/dev/null | cut -d' ' -f1 || true)"
    [ "$got_sha" = "$want_sha" ] \
        || die "$device_path is $got_sha on the device, $want_sha in the build"

    ok "$device_path  $got_sha  ${old_mode} $old_owner:$old_group $old_ctx"
    SWAPPED=$((SWAPPED + 1))
done

[ "$SWAPPED" -gt 0 ] || die "nothing was swapped"

# The partitions go back the way they were found, before the port is told to
# reboot: a reboot would remount them anyway, but the swap is done with the
# port running, and a partition that is left writable is a change the running
# port did not ask for.  The trap would do it too, but it would do it while
# the device is going down.
restore_partitions
REMOUNTED=()
REMOUNT_MODE=()

if [ "$REBOOT" -eq 1 ]; then
    info "rebooting the port"
    adb -s "$PORT_SERIAL" reboot
    ok "the port is rebooting; the swap is on its partitions now"
else
    info "$SWAPPED file(s) swapped; reboot the port to run them"
    info "  adb -s $PORT_SERIAL reboot"
fi
