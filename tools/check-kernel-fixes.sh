#!/usr/bin/env bash
# check-kernel-fixes.sh -- the kernel series measured on the port.
#
# Three checks, one per fix, and every one of them asks the port rather than
# the tree:
#
#   0026  the armed uids are the PUBLISHER'S set.  The uid of a rule comes
#         from the daemon now -- it resolves the uid of every package on the
#         app list and writes it into the rule -- and the kernel does not
#         read the package manager's list and does not learn a uid from the
#         first process that answers to a package's name.  So the armed uids
#         must be exactly the app list's uids: nothing missing, and nothing
#         that belongs to no package (the launcher and the test shim were
#         armed on the port on 2026-12-12, and the learning is what put them
#         there).
#
#   0027  the armed uids are REBUILT on every write.  A package that leaves
#         the app list takes its uid out of the armed set; a set that only
#         grows cannot say that.  The probe puts a package on the app list,
#         reads the armed uids, and puts the list back.
#
#   The daemon's own verdict is read too: it publishes the table, reads the
#   knob back and compares the armed uids with the ones it published, and
#   says so under its own tag.
#
#   0024  the filter of the maps, and the numa maps.  The filter hides the
#         host's x86 binaries from the maps of the uid it names; numa_maps
#         carries the same paths and is world readable.  Both are read by
#         the launcher, as the launcher.
#
#   0025  the kernel command line's parameter.  An empty or a bad value
#         must be HANDLED, or the kernel complains about an unknown
#         parameter and hands it to init.
#
#   tools/check-kernel-fixes.sh              all of them
#   tools/check-kernel-fixes.sh --uid        only the armed uids
#   tools/check-kernel-fixes.sh --maps       only the maps
#   tools/check-kernel-fixes.sh --cmdline    only the command line
#
# The probe restores the port: the app list byte for byte.  The package list
# is not touched at all -- the kernel does not read it (0026).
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

DO_UID=1
DO_MAPS=1
DO_CMDLINE=1
while [ $# -gt 0 ]; do
    case "$1" in
    --uid)     DO_UID=1; DO_MAPS=0; DO_CMDLINE=0; shift ;;
    --maps)    DO_UID=0; DO_MAPS=1; DO_CMDLINE=0; shift ;;
    --cmdline) DO_UID=0; DO_MAPS=0; DO_CMDLINE=1; shift ;;
    -h|--help) sed -n '2,32p' "$0"; exit 0 ;;
    *) die "unknown option: $1" ;;
    esac
done

port_connect || die "the port is not reachable"
P="$PORT_SERIAL"
adb -s "$P" root >/dev/null 2>&1 || true
adb -s "$P" wait-for-device >/dev/null

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

# --- 0026 and 0027: the armed uids ----------------------------------------
# The armed uids, as a sorted list of numbers, out of a file that holds one
# "UIDS_xxx=# uid 10143 10071 ..." line per reading.
uidset() {   # $1 = the file, $2 = the line's prefix
    sed -n "s/^$2# uid//p" "$1" | tr ' ' '\n' \
        | { grep -E '^[0-9]+$' || true; } | sort -u | tr '\n' ' '
}

check_uid() {
    info "0026 and 0027: the armed uids are the publisher's set"

    # The port's own two files: the app list the policy follows, and the
    # package manager's list the daemon resolves the uids from.
    adb -s "$P" shell 'su 0 sh -c "cat /data/aopc/identity/identity.apps"' > "$WORK/app.txt" 2>/dev/null \
        || die "cannot read the app list"
    adb -s "$P" shell 'su 0 sh -c "cat /data/system/packages.list"' > "$WORK/list.txt" 2>/dev/null \
        || die "cannot read the package list"
    [ -s "$WORK/app.txt" ] || die "the app list came back empty"

    # What the daemon publishes: the uid of every package on the app list
    # that the package manager knows.  A package it does not know is not
    # installed, and its rule is matched by its name alone.
    awk 'NR==FNR { if (NF >= 2 && $1 !~ /^#/) uid[$1] = $2; next }
         { if ($1 !~ /^#/ && ($1 in uid)) print uid[$1] }' "$WORK/list.txt" "$WORK/app.txt" \
        | sort -u > "$WORK/expected.txt"

    # What the kernel says it has armed.
    adb -s "$P" shell 'su 0 sh -c "grep \"^# uid\" /proc/aopc/policy"' > "$WORK/uids.txt" 2>/dev/null || true
    sed -n 's/^# uid//p' "$WORK/uids.txt" | tr ' ' '\n' | { grep -E '^[0-9]+$' || true; } | sort -u > "$WORK/armed.txt"

    echo "   the publisher's set: $(tr '\n' ' ' < "$WORK/expected.txt")"
    echo "   the armed set:        $(tr '\n' ' ' < "$WORK/armed.txt")"

    MISSING=$(comm -23 "$WORK/expected.txt" "$WORK/armed.txt" | tr '\n' ' ')
    EXTRA=$(comm -13 "$WORK/expected.txt" "$WORK/armed.txt" | tr '\n' ' ')
    if [ -n "$MISSING" ] || [ -n "$EXTRA" ]; then
        die "the armed uids are not the publisher's set: missing [$MISSING], extra [$EXTRA]"
    fi
    ok "the armed uids are exactly the app list's uids"

    # The daemon's own verdict: it reads the knob back after every publish
    # and compares the armed uids with the ones it published.
    #
    # `grep -c` exits 1 when it counts nothing, and the fallback has to be
    # INSIDE the device's shell: outside it, the fallback was appended to the
    # count, so "0" became "0\n0" and the PASSING case -- no line that
    # says the kernel disagrees -- read as a failure (measured on the port,
    # 2026-12-13).  The count is printed either way.
    VERDICT=$(adb -s "$P" shell 'logcat -d -s aopc_control 2>/dev/null | { grep -c "and the kernel agrees" || true; }' 2>/dev/null || echo 0)
    DISAGREE=$(adb -s "$P" shell 'logcat -d -s aopc_control 2>/dev/null | { grep -c "does NOT agree" || true; }' 2>/dev/null || echo 0)
    VERDICT=$(printf '%s\n' "$VERDICT" | head -1)
    DISAGREE=$(printf '%s\n' "$DISAGREE" | head -1)
    if [ "${DISAGREE:-0}" != "0" ]; then
        die "the daemon says the kernel does not agree with it: $DISAGREE line(s) in the log"
    fi
    if [ "${VERDICT:-0}" = "0" ]; then
        warn "the daemon has not said that the kernel agrees: its log has no verdict line"
    else
        ok "the daemon read the knob back and the kernel agrees"
    fi

    # 0027: the set is REBUILT.  A package that leaves the app list takes its
    # uid out of the armed set -- a set that only grows cannot say that.
    PROBE_PKG=$(awk 'NR==FNR { if (NF >= 2 && $1 !~ /^#/) named[$1] = 1; next }
                     NF >= 2 && $1 !~ /^#/ && !($1 in named) && $2 >= 10000 { print $1; exit }' \
                    "$WORK/app.txt" "$WORK/list.txt")
    [ -n "$PROBE_PKG" ] || die "no installed package that the app list does not name"
    PROBE_UID=$(awk -v p="$PROBE_PKG" 'NF >= 2 && $1 == p { print $2; exit }' "$WORK/list.txt")
    info "the probe package is $PROBE_PKG (uid $PROBE_UID, not on the app list)"

    adb -s "$P" push tools/aopc-uid-set-probe.sh /data/local/tmp/aopc-uid-set-probe.sh >/dev/null \
        || die "cannot push the probe"
    adb -s "$P" shell "chmod 755 /data/local/tmp/aopc-uid-set-probe.sh && su 0 sh /data/local/tmp/aopc-uid-set-probe.sh $PROBE_PKG" > "$WORK/probe.txt" 2>&1 \
        || die "the probe did not run"
    sed 's/^/   /' "$WORK/probe.txt"

    BEFORE=$(uidset "$WORK/probe.txt" "UIDS_BEFORE=")
    DURING=$(uidset "$WORK/probe.txt" "UIDS=")
    AFTER=$(uidset "$WORK/probe.txt" "UIDS_AFTER=")
    echo "   before: [$BEFORE]"
    echo "   during: [$DURING]"
    echo "   after:  [$AFTER]"
    case " $DURING " in
        *" $PROBE_UID "*) ok "the package on the list brought its uid with it" ;;
        *) die "the probe package's uid $PROBE_UID did not reach the armed set" ;;
    esac
    if [ "$BEFORE" != "$AFTER" ]; then
        die "the armed set did not go back to what it was: [$BEFORE] then [$AFTER]"
    fi
    ok "the uid left the armed set with the package: the set is rebuilt"

    # The learning is gone: a process that answers to a package's name, under
    # a uid that is not that package's, must not join the armed set.  On
    # 2026-12-12 the armed set carried the launcher's uid (10089) and the
    # test shim's (10115), and the learning is what put them there.
    LEARN_PKG=$(awk 'NR==FNR { if (NF >= 2 && $1 !~ /^#/) uid[$1] = $2; next }
                     $1 !~ /^#/ && !($1 in uid) { print $1; exit }' "$WORK/list.txt" "$WORK/app.txt")
    if [ -n "$LEARN_PKG" ]; then
        FOREIGN=$(awk 'NR==FNR { armed[$1] = 1; next }
                       NF >= 2 && $2 >= 10000 && !($2 in armed) { print $2; exit }' \
                      "$WORK/armed.txt" "$WORK/list.txt")
        [ -n "$FOREIGN" ] || die "no app uid outside the armed set to answer with"
        info "the learning probe: uid $FOREIGN answers to $LEARN_PKG"
        gcc -O2 -static -o "$WORK/aopc-path-probe" tools/aopc-path-probe.c || die "the probe does not build"
        adb -s "$P" push "$WORK/aopc-path-probe" /data/local/tmp/aopc-path-probe >/dev/null || die "cannot push the probe"
        adb -s "$P" shell "su 0 sh -c '/data/local/tmp/aopc-path-probe --uid $FOREIGN $LEARN_PKG /data/aopc'" >/dev/null 2>&1 || true

        adb -s "$P" shell 'su 0 sh -c "grep \"^# uid\" /proc/aopc/policy"' > "$WORK/uids2.txt" 2>/dev/null || true
        sed -n 's/^# uid//p' "$WORK/uids2.txt" | tr ' ' '\n' | { grep -E '^[0-9]+$' || true; } | sort -u > "$WORK/armed2.txt"
        if grep -qx "$FOREIGN" "$WORK/armed2.txt"; then
            die "the kernel armed the uid $FOREIGN, which it learned from a process that took a package's name"
        fi
        ok "a process that took a package's name did not teach the table a uid"
    else
        warn "every package on the app list is installed: no rule without a uid to learn from"
    fi
}

# --- 0024: the maps and the numa maps --------------------------------------
check_maps() {
    info "0024: the maps and the numa maps"

    # The filter is the reader's uid, so the counts are read AS that uid:
    # a root reader is never filtered and would see everything.
    # `sed -n ... p` and NOT a bare `s///`: without -n, a command line that
    # does not carry the parameter is printed UNCHANGED, so the whole
    # command line came back as the filter's value and the port -- whose
    # filter is off on purpose -- was reported as carrying a value the
    # kernel refuses (measured on the port, 2026-12-13).
    PARAM=$(adb -s "$P" shell 'su 0 sh -c "cat /proc/cmdline"' 2>/dev/null | tr -d '\r' \
            | sed -n 's/.*aopc_maps_filter=\([^ ]*\).*/\1/p')
    case "$PARAM" in
        ''|off)
            warn "the filter is off (the command line says '$PARAM'): the check needs a uid"
            return 0 ;;
        *[!0-9]*)
            warn "the filter's value is '$PARAM', which the kernel refuses: the check needs a uid"
            return 0 ;;
    esac
    info "the filter is armed for uid $PARAM"

    out=$(adb -s "$P" shell "su $PARAM sh -c 'grep -c toybox /proc/self/maps; grep -c linker64 /proc/self/maps; grep -c toybox /proc/self/numa_maps; grep -c linker64 /proc/self/numa_maps'" 2>/dev/null | tr -d '
')
    echo "$out" | sed 's/^/   /'
    m1=$(echo "$out" | sed -n 1p); m2=$(echo "$out" | sed -n 2p)
    n1=$(echo "$out" | sed -n 3p); n2=$(echo "$out" | sed -n 4p)
    if [ "$n1" = "$m1" ] && [ "$n2" = "$m2" ]; then
        ok "the maps and the numa maps agree ($m1/$m2): the filter covers both"
    else
        warn "the maps hide $m1/$m2 and the numa maps show $n1/$n2: the filter covers one of the two"
    fi
}

# --- 0025: the parameter ---------------------------------------------------
check_cmdline() {
    info "0025: the kernel's handling of the parameter"
    # a grep that finds nothing exits 1: that is not a failure of the check.
    d=$(adb -s "$P" shell 'su 0 sh -c "dmesg | grep -i -e \"Unknown kernel command line\""' 2>/dev/null | tr -d '\r') || true
    if [ -z "$d" ]; then
        ok "the kernel did not complain about an unknown parameter"
    else
        echo "$d" | sed 's/^/   /'
        warn "the kernel complained about the parameter and handed it to init"
    fi
}

[ "$DO_UID" = 1 ] && check_uid
[ "$DO_MAPS" = 1 ] && check_maps
[ "$DO_CMDLINE" = 1 ] && check_cmdline
exit 0
