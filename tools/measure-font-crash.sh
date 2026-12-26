#!/usr/bin/env bash
# measure-font-crash.sh -- how often the boot message's own font crashes the framework.
#
# The crash: system_server dies with a SIGSEGV in
# minikin::FontCollection::baseFontFaked, on the UI thread, while the boot
# message's dialog is measured for the first time.  The fix keeps the typefaces
# the font map replaces alive (patches/android/frameworks/base/0049), so the
# native object the Paint still points at is not freed under it.
#
# A fix that adds a method is not evidence the method is reached, so this
# script measures the crash on the device: it reboots the port a number of
# times and counts the crashes of each boot.
#
# The count comes from the port's OWN boot log (/data/local/tmp/bootlog.txt),
# because that log is what survives a boot that ends in a crash: the crash
# buffer is gone with the process, and the log on /data is the record.  The
# log is rotated on every boot -- the previous boot's log is kept as
# bootlog.prev.txt -- so the crash of the boot that just ended is read from
# the file itself, and the crash of the boot before it from the one beside it.
#
# The count is the crash's own name, not "any SIGSEGV": another app can crash
# too (a game, a browser), and a crash that is not the font's says nothing
# about the font.
#
# Usage:
#   ./tools/measure-font-crash.sh [--serial SERIAL] [--boots N]
#
#   --boots N     how many boots to measure (default: 3)
#
# The port is rebooted from here, so this takes the port down and brings it
# back N times.  Everything it does to the device is a reboot and a read.
set -uo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# The port is on wifi and its address comes from the AP's DHCP server, so it
# moves when the network changes: the candidate list lives in port-device.sh.
# shellcheck source=port-device.sh
. "$X86_ROOT/tools/port-device.sh"

SERIAL="${AOPC_ADB_SERIAL:-}"
BOOTS=3

info() { printf '  \033[0;36m%s\033[0m\n' "$*"; }
ok()   { printf '  \033[0;32m%s\033[0m\n' "$*"; }
warn() { printf '  \033[0;33m%s\033[0m\n' "$*" >&2; }
die()  { printf 'measure-font-crash: %s\n' "$*" >&2; exit 1; }

while [ $# -gt 0 ]; do
    case "$1" in
        --serial) SERIAL="${2:?--serial needs a value}"; shift 2 ;;
        --boots)  BOOTS="${2:?--boots needs a value}"; shift 2 ;;
        -h|--help) sed -n '2,32p' "$0"; exit 0 ;;
        *) die "unknown argument: $1" ;;
    esac
done

case "$BOOTS" in
    ''|*[!0-9]*) die "the number of boots is a number: $BOOTS" ;;
esac
[ "$BOOTS" -ge 1 ] || die "at least one boot is measured"

if [ -z "$SERIAL" ]; then
    port_connect || die "the port is not reachable"
    SERIAL="$PORT_SERIAL"
fi
export ADB_SERIAL="$SERIAL"

adb_() { adb -s "$SERIAL" "$@"; }
sh_()  { adb_ shell "$@" 2>/dev/null | tr -d '\r'; }

ok "port $SERIAL"

# The crashes of one boot's log: the font's own name, and the whole count of
# SIGSEGVs beside it, because a boot that crashes in a different place is
# still a boot worth reporting.
#
# The log is read on the device and counted there: a 100 MiB log pulled over
# the wifi for every boot is a long wait for a number.
count_boot() {   # $1 = the log file on the device
    local sig font
    # The lines that say "adbd service requested" are this script's OWN
    # commands: the port logs every adb command it is asked to run, so a
    # plain grep for the crash's name finds the grep itself.  Those lines are
    # left out, or the measurement counts itself.
    #
    # The name is split so that the search does not match the command that
    # carries it either: the pattern is "baseFont" and "Faked" with the
    # letters of the class name between them.
    sig="$(sh_ "su 0 sh -c 'grep \"Fatal signal 11\" $1 | grep -v adbd | wc -l'")"
    font="$(sh_ "su 0 sh -c 'grep baseFont $1 | grep -v adbd | grep -c Faked'")"
    printf '%s %s' "${sig:-0}" "${font:-0}"
}

# The boot's own id.  The kernel writes a new one at every boot, so
# it says whether the port has really rebooted -- and "adb reboot" followed
# by a port that answers at once is the port BEFORE the reboot, still up for
# the moment it takes the kernel to act.  Without this the script would
# read the same boot twice and call it two.
boot_id() {
    sh_ 'cat /proc/sys/kernel/random/boot_id'
}

# Waits for the boot to finish.  The framework's own answer is
# sys.boot_completed, and it is the only one that means what it says: the
# screen coming up does not mean the framework is up.
#
# The id is the second half of the answer: the framework says it is up, and
# the id says it is up in a boot that is not the one that was running before.
wait_for_boot() {   # $1 = the id the boot before this one had
    local i done="" id
    for i in $(seq 1 90); do
        done="$(sh_ 'getprop sys.boot_completed')"
        id="$(boot_id)"
        if [ "$done" = "1" ] && [ -n "$id" ] && [ "$id" != "$1" ]; then
            printf '%s' "$id"
            return 0
        fi
        sleep 4
    done
    return 1
}

# The dropbox is the SECOND signal, and it is the one that does not
# depend on the log's own rotation: every framework crash leaves a record
# there, named after the moment it happened.
#
# The COUNT is of the records that are NEW: the dropbox keeps the old ones,
# and there are hundreds of them from the crash loop that the hot-swap
# caused.  So the records are counted before the boots and after, and only
# the difference is the new boot's.
#
# The NEWEST record's name is the stronger half of the signal, and it is the
# one that cannot be fooled: a record is named after the millisecond it was
# written, so the newest name says when the last framework crash was.  The
# count alone is not enough: the dropbox prunes its oldest records, so a new
# crash and a pruned old one would leave the count where it was.
dropbox_count() {
    sh_ "su 0 sh -c 'ls -1 /data/system/dropbox 2>/dev/null | grep -c system_server_crash'"
}

# The name of the newest framework crash record, or nothing if there is none.
dropbox_newest() {
    sh_ "su 0 sh -c 'ls -1t /data/system/dropbox 2>/dev/null | grep system_server_crash | head -1'"
}

total_font=0
total_sig=0
crashes_before="$(dropbox_count)"
newest_before="$(dropbox_newest)"
info "the dropbox holds ${crashes_before:-0} framework crash record(s) before the boots"
info "the newest of them: ${newest_before:-<none>}"

for i in $(seq 1 "$BOOTS"); do
    id_before="$(boot_id)"
    info "boot $i of $BOOTS: rebooting the port (boot id $id_before)"
    adb_ reboot >/dev/null 2>&1 || true

    # The port is gone while it reboots, so the wait is for the device to come
    # back and then for the framework to finish coming up.
    back=0
    for _ in $(seq 1 60); do
        sleep 5
        if [ "$(adb_ get-state 2>/dev/null)" = "device" ]; then
            back=1
            break
        fi
    done
    # A boot that does not come back is a FAILURE and not a boot that is
    # skipped: a measurement that counts three boots and measured one is
    # not a measurement of three boots, and the count would say 0 crashes
    # because nothing ran.
    if [ "$back" -ne 1 ]; then
        printf '  FAIL: boot %s: the port did not come back\n' "$i"
        exit 1
    fi

    # The wait is for a boot that is not the one that was running: the port
    # answers for a moment after the reboot is asked for, and that answer is
    # the old boot.
    if ! id_after="$(wait_for_boot "$id_before")"; then
        printf '  FAIL: boot %s: the framework did not finish coming up\n' "$i"
        exit 1
    fi
    ok "boot $i: the framework is up (boot id $id_after)"

    # The log of the boot that just ended is bootlog.txt: the rotation
    # happens at the START of a boot, when the port moves the file it has
    # into bootlog.prev.txt and starts a new one.  So the file on the device
    # now is the boot that just ran, and the one beside it is the boot
    # before it.
    read -r sig font <<<"$(count_boot /data/local/tmp/bootlog.txt)"
    printf '  boot %s: SIGSEGV %s, the font crash %s\n' "$i" "${sig:-0}" "${font:-0}"

    if [ "${font:-0}" != "0" ]; then
        # The crash's own lines, so the record says WHICH fault it was: the
        # two faults in the same function read two different addresses.
        sh_ "su 0 sh -c 'grep -B2 -A8 baseFontFaked /data/local/tmp/bootlog.txt'"             | head -30 | sed 's/^/      /'
    fi

    total_font=$(( total_font + ${font:-0} ))
    total_sig=$(( total_sig + ${sig:-0} ))
done

# The dropbox's own answer: the records the boots added.
crashes_after="$(dropbox_count)"
newest_after="$(dropbox_newest)"
new_crashes=$(( ${crashes_after:-0} - ${crashes_before:-0} ))
if [ "$new_crashes" -lt 0 ]; then
    new_crashes=0
fi

echo
info "measured $BOOTS boot(s)"
printf '  SIGSEGV in total:   %s\n' "$total_sig"
printf '  the font crash:     %s\n' "$total_font"
printf '  new framework crashes (dropbox): %s\n' "$new_crashes"
printf '  the newest framework crash record: %s\n' "${newest_after:-<none>}"

if [ "$total_font" -ne 0 ]; then
    printf '  FAIL: the font crashed the framework %s time(s)\n' "$total_font"
    exit 1
fi
if [ "$new_crashes" -ne 0 ]; then
    printf '  FAIL: the framework crashed %s time(s) in the dropbox\n' "$new_crashes"
    exit 1
fi
# The strongest half of the dropbox signal: a record named after the
# millisecond it was written.  A newer name than the one before the boots
# means the framework crashed, whatever the count says.
if [ -n "${newest_after:-}" ] && [ "${newest_after}" != "${newest_before:-}" ]; then
    printf '  FAIL: the framework crashed during the boots: %s\n' "$newest_after"
    exit 1
fi
ok "PASS: the font did not crash the framework in $BOOTS boot(s)"
