#!/usr/bin/env bash
# aopc-trace.sh -- the port's file-syscall tracer, on and off.
#
# The tracer (kernel/aopc_trace.c, patch 0004) is a kprobe on the syscall
# entry: it sees EVERY attempt -- successful or not -- from the app's own
# code and from the translator, and it prints the path.  That is the only
# way to find out what the anti-cheat actually reads: the app's libc is not
# the one the guest uses, so a hook in libc never sees the guest's reads.
#
#   tools/aopc-trace.sh on 10124     # trace one uid (the game's)
#   tools/aopc-trace.sh off          # trace nothing
#   tools/aopc-trace.sh status
#
# It is a KERNEL COMMAND LINE setting, so it takes a reboot to turn it on
# and a reboot to turn it off.  The command line lives in the ESP's
# grub.cfg, and the port mounts the ESP itself -- the disk never comes to
# this host.
#
# The trace is noisy by design (a path is printed the first time it is seen
# and then when its count doubles), so the port's kernel log fills up while
# it is on.  The port's own collector writes that log to
# /data/local/tmp/kmsg.txt on the port's disk.
#
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail

unset -f grep egrep fgrep 2>/dev/null || true

X86_ROOT="${AOPC_PORT_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}"
cd "$X86_ROOT"

. ./tools/port-device.sh

info() { printf '== %s\n' "$*"; }
ok()   { printf '   ok: %s\n' "$*"; }
warn() { printf '   warn: %s\n' "$*" >&2; }
die()  { printf '   die: %s\n' "$*" >&2; exit 1; }

MODE=""
UID_ARG=1

while [ $# -gt 0 ]; do
    case "$1" in
        on|off|status) MODE="$1"; shift ;;
        --uid) UID_ARG="$2"; shift 2 ;;
        # A bare number after the mode is the uid, which is what the
        # header says: "aopc-trace.sh on 10124".
        ''|*[!0-9]*) die "unknown argument: $1" ;;
        *) UID_ARG="$1"; shift ;;
        -h|--help) sed -n '2,25p' "$0"; exit 0 ;;
        *) die "unknown argument: $1" ;;
    esac
done

[ -n "$MODE" ] || die "on, off or status"
[ "$UID_ARG" -gt 0 ] 2>/dev/null || die "the uid must be a number"

port_connect || die "the port is not reachable"
P="$PORT_SERIAL"
adb -s "$P" root >/dev/null 2>&1 || true
adb -s "$P" wait-for-device >/dev/null

# The device-side part: the ESP is mounted and edited on the port itself.
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

cat > "$WORK/edit.sh" <<'EOS'
#!/system/bin/sh
# $1: on|off, $2: uid
set -e
MNT=/mnt/esp
mkdir -p $MNT
mount -t vfat /dev/block/sda1 $MNT
# The ESP is always unmounted again, even when a step fails: a mounted ESP
# is a mounted ESP, and the next boot must not find it busy.
trap 'cd /; umount $MNT' EXIT
cd $MNT
# Every trace token goes first, so the command line is the same line
# either way and the backup is the state without the tracer.
sed -i 's| aopc_trace=[0-9]*||g' grub.cfg
[ -f grub.cfg.orig ] || cp grub.cfg grub.cfg.orig
if [ "$1" = "on" ]; then
    # A plain space, not the GNU alternation "\|": the sed on the device
    # is toybox's, and it has no "\|" (measured 2026-12-07: the edit
    # died with "bad pattern" and the ESP stayed mounted).
    #
    # The token goes after a token that is on EVERY linux line of the menu:
    # androidboot.aopc_logs=1 is on all eight of them (measured 2026-12-22 on
    # the port's own grub.cfg).  The old anchor, aopc_maps_filter=off, is
    # gone from the menu and was a silent no-op when it was there -- one
    # anchor that cannot match is worse than none, so there is one now, and
    # a menu without it gets NO_ANCHOR and the tool dies above.
    if grep -q 'androidboot.aopc_logs=1 ' grub.cfg; then
        sed -i "s|androidboot.aopc_logs=1 |androidboot.aopc_logs=1 aopc_trace=$2 |" grub.cfg
    else
        echo 'NO_ANCHOR'
    fi
fi
echo "COUNT=$(grep -c 'aopc_trace=' grub.cfg || true)"
sync
EOS

adb -s "$P" push "$WORK/edit.sh" /data/local/tmp/aopc-trace-edit.sh >/dev/null \
    || die "cannot push the editor"
EDIT_OUT=$(adb -s "$P" shell "chmod 755 /data/local/tmp/aopc-trace-edit.sh && /data/local/tmp/aopc-trace-edit.sh $MODE $UID_ARG" \
    | tr -d '\r')
printf '%s\n' "$EDIT_OUT" | sed 's/^/   /'

# The editor prints the number of lines it armed.  Zero is a silent no-op:
# the token is not in the menu and the tracer would never be on.  That is a
# failure, not a note.
ARMED=$(printf '%s\n' "$EDIT_OUT" | sed -n 's/^COUNT=//p' | tail -1)
if [ "$MODE" = "on" ]; then
    case "$ARMED" in
        ''|0) die "the tracer is NOT in the command line: the edit matched nothing ($ARMED)" ;;
    esac
fi

info "the kernel command line now carries:"
adb -s "$P" shell 'cat /proc/cmdline' | tr ' ' '\n' | grep 'aopc_trace' | sed 's/^/   /' || true

if [ "$MODE" = "on" ]; then
    warn "the tracer is in the command line: it takes a REBOOT to turn it on"
    ok "reboot the port and the trace is in /data/local/tmp/kmsg.txt (grep aopc_trace)"
else
    ok "the tracer is out of the command line: it takes a REBOOT to turn it off"
fi
