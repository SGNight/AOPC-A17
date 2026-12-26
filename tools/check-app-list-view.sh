#!/usr/bin/env bash
# check-app-list-view.sh -- what each package on the app list can still see.
#
# The port's path policy hides the port's own paths from the packages on the
# app list (/data/aopc/identity/identity.apps).  The instrument on the port
# measures its OWN view of them and not the games': the policy arms a
# process by its uid FIRST, and a process the uid names has its command line
# not read at all (patches/linux/0022 -- a packer renames itself, and the
# uid is the one thing it cannot).  The instrument's uid is armed (the
# tester is on the app list), so a shell the instrument spawns under a
# game's NAME is still the instrument.
#
# The GAMES' view is therefore measured from the host, where each package is
# asked with its OWN uid: that is what this tool does.  For every package on
# the app list it runs the port's own probe (tools/aopc-path-probe.c) with
# that package's uid and that package's name, over every path the port's
# policy hides, and it reports what the package can still see.
#
# The answer has to be "nothing", with one exception: the port's own policy
# holds the translator's runner for the instrument (the "!<package> <path>"
# rule in android_17/device/aopc/aopc/identity/policy.paths), because the
# instrument runs it to read the translator's version.  The games must not
# see it.
#
#   tools/check-app-list-view.sh
#   tools/check-app-list-view.sh --pkg com.activision.callofduty.shooter
#
# The ARMED uids are read out of the kernel's own table (the uid lines of
# /proc/aopc/policy), so a package the table does not know is reported: a
# package that is not armed is a package the identity does not reach.
set -euo pipefail

unset -f grep egrep fgrep 2>/dev/null || true

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

. ./tools/port-device.sh

info() { printf '== %s
' "$*"; }
ok()   { printf '   ok: %s
' "$*"; }
warn() { printf '   warn: %s
' "$*" >&2; }
die()  { printf '   die: %s
' "$*" >&2; exit 1; }

POLICY_FILE="android_17/device/aopc/aopc/identity/policy.paths"
APP_LIST="/data/aopc/identity/identity.apps"
PACKAGES="/data/system/packages.list"
KNOB="/proc/aopc/policy"
PROBE="/data/local/tmp/aopc-path-probe"
PKG=""
ONE=0

while [ $# -gt 0 ]; do
    case "$1" in
        --pkg) PKG="$2"; shift 2 ;;
        --one) ONE=1; shift ;;
        -h|--help) sed -n '2,30p' "$0"; exit 0 ;;
        *) die "unknown option: $1" ;;
    esac
done

[ -f "$POLICY_FILE" ] || die "no $POLICY_FILE"
port_connect || die "the port is not reachable"
P="$PORT_SERIAL"

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

adb -s "$P" root >/dev/null 2>&1 || true
adb -s "$P" wait-for-device >/dev/null

# 1. The paths the port hides, and the exceptions the port holds for them.
#    "!<package> <path>" is a path the port hides from EVERY package but
#    that one -- the runner, which the instrument has to run.
awk '!/^#/ && NF { print $NF }' "$POLICY_FILE" > "$WORK/paths.txt"
awk '!/^#/ && NF && $1 ~ /^!/ { sub(/^!/, "", $1); print $1, $NF }' "$POLICY_FILE" > "$WORK/exceptions.txt"
paths=$(tr '
' ' ' < "$WORK/paths.txt")
[ -n "$paths" ] || die "the policy file carries no path"
info "the port's policy: $(wc -l < "$WORK/paths.txt") path(s), $(wc -l < "$WORK/exceptions.txt") exception(s)"

# 2. The app list, the package list and the kernel's own table.
adb -s "$P" exec-out "su 0 sh -c 'cat $APP_LIST'" </dev/null | sed '/^#/d;/^[[:space:]]*$/d' > "$WORK/apps.txt"
adb -s "$P" exec-out "su 0 sh -c 'cat $PACKAGES'" </dev/null > "$WORK/packages.list"
adb -s "$P" exec-out "su 0 sh -c 'cat $KNOB'" </dev/null > "$WORK/policy.txt"
awk '/^# uid/ { for (i = 3; i <= NF; i++) print $i }' "$WORK/policy.txt" | sort -u > "$WORK/uids.txt"
[ -s "$WORK/apps.txt" ] || die "the app list is empty or unreadable"

# 3. The probe, and the paths that are really there.
gcc -O2 -static -o "$WORK/aopc-path-probe" tools/aopc-path-probe.c || die "the probe does not build"
adb -s "$P" push "$WORK/aopc-path-probe" "$PROBE" >/dev/null || die "cannot push the probe"
plain=$(adb -s "$P" exec-out "$PROBE --plain $paths" </dev/null)
printf '%s
' "$plain" | awk '/stat=there/ { print $1 }' | sort -u > "$WORK/exists.txt"
info "the paths that are on the port: $(wc -l < "$WORK/exists.txt") of $(wc -l < "$WORK/paths.txt")"

# 4. Every package on the app list, asked with its own uid and its own name.
leaks=0
exceptions_seen=0
not_armed=0
while read -r app; do
    [ -n "$app" ] || continue
    if [ -n "$PKG" ] && [ "$app" != "$PKG" ]; then continue; fi
    uid=$(awk -v p="$app" '$1 == p { print $2; exit }' "$WORK/packages.list")
    if [ -z "$uid" ]; then
        warn "$app: not installed, so it has no uid to ask"
        continue
    fi
    if ! awk -v u="$uid" '$1 == u { found = 1 } END { exit !found }' "$WORK/uids.txt"; then
        warn "$app (uid $uid): NOT ARMED -- the kernel's table does not carry this uid"
        not_armed=$((not_armed + 1))
    fi
    out=$(adb -s "$P" exec-out "$PROBE --uid $uid $app $paths" </dev/null)
    seen=$(printf '%s
' "$out" | awk '/stat=there/ { print $1 }' | sort -u)
    count=0
    while read -r path; do
        [ -n "$path" ] || continue
        count=$((count + 1))
        if awk -v p="$app" -v x="$path" '$1 == p && $2 == x { found = 1 } END { exit !found }' "$WORK/exceptions.txt"; then
            exceptions_seen=$((exceptions_seen + 1))
            printf "   %s (uid %s): %s -- the port's own exception (the instrument runs it)\n" "$app" "$uid" "$path"
            continue
        fi
        leaks=$((leaks + 1))
        printf "   %s (uid %s): %s -- LEAK\n" "$app" "$uid" "$path"
    done <<EOF
$seen
EOF
    if [ "$count" -eq 0 ]; then
        ok "$app (uid $uid): sees none of the port's own paths"
    fi
done < "$WORK/apps.txt"

info "the result"
if [ "$leaks" -ne 0 ]; then
    die "$leaks path(s) are still visible to a package on the app list"
fi
[ "$not_armed" -eq 0 ] || die "$not_armed package(s) on the app list are not armed"
ok "every package on the app list is blind to the port's own paths"
[ "$exceptions_seen" -eq 0 ] || info "$exceptions_seen path(s) were the port's own exception, and were seen by the package that holds it"
ok "done"
