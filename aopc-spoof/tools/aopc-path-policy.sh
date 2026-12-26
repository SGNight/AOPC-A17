#!/usr/bin/env bash
# aopc-path-policy.sh -- the kernel's path policy, published on the port.
#
# The policy is the list of paths that make an emulator's brand fire, and the
# kernel hides them from the processes the policy names.  The rules come from
# a file: --rules FILE publishes the table as it is.  (The model that used to
# answer which of the anti-cheat's paths make a record pass is gone; the rules
# it wrote are the port's own list, identity/policy.paths.)
#
#   tools/aopc-path-policy.sh --pkg com.activision.callofduty.shooter --apply
#   tools/aopc-path-policy.sh --pkg ... --check
#   tools/aopc-path-policy.sh --clear
#
# THE KNOB
#
# /proc/aopc/policy: written, it replaces the table; read, it dumps it.  It
# comes from the kernel patch (patches/linux/0010-...), so the port needs the
# kernel that carries it -- the ESP is flashed in place, and no image is
# needed.  The table lives in the kernel's memory, so a reboot empties it:
# publishing it again is one command.
#
# THE CHECK
#
# --check runs the probe twice: once armed as the package and once not.  The
# armed one must not see the paths the policy hides, and the other one must
# still see them.  That is the whole mechanism in two runs, and it is the
# gate before the verdict is measured.
#
# "Not see" is three questions, because the policy hides a path in three
# places: the path is not resolved (stat), it cannot be opened (open), and
# its entry is not in the listing of its parent (listing).  A path that is
# hidden from a stat but still opens is a path the policy does not reach.
set -euo pipefail

unset -f grep egrep fgrep 2>/dev/null || true

X86_ROOT="${AOPC_PORT_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}"
cd "$X86_ROOT"

. ./tools/port-device.sh

info() { printf '== %s\n' "$*"; }
ok()   { printf '   ok: %s\n' "$*"; }
warn() { printf '   warn: %s\n' "$*" >&2; }
die()  { printf '   die: %s\n' "$*" >&2; exit 1; }

PKG=com.activision.callofduty.shooter
APPLY=0
CHECK=0
CLEAR=0
RULES=""
KNOB=/proc/aopc/policy
REMOTE=/data/local/tmp/aopc-policy.txt

while [ $# -gt 0 ]; do
    case "$1" in
        --pkg) PKG="$2"; shift 2 ;;
        --rules) RULES="$2"; shift 2 ;;
        --apply) APPLY=1; shift ;;
        --check) CHECK=1; shift ;;
        --clear) CLEAR=1; shift ;;
        -h|--help) sed -n '2,28p' "$0"; exit 0 ;;
        *) die "unknown option: $1" ;;
    esac
done

port_connect || die "the port is not reachable"
P="$PORT_SERIAL"

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

# The knob has to be there: without the kernel that carries the patch there
# is no policy, and the port would look exactly as it does now.
knob_exists() {
    adb -s "$P" shell "[ -e $KNOB ] && echo yes || echo no" 2>/dev/null | tr -d '\r' | tail -1
}

if [ "$(knob_exists)" != "yes" ]; then
    die "the port has no $KNOB: the kernel that carries the path policy is not flashed"
fi

# 1. The rules.
#
# --rules FILE publishes the rules that are already written, and does not
# ask the model for them.  That is the measured rule set: the paths the
# anti-cheat was SEEN to read, which the shipped rule sets do not name
# (measured 2026-12-07: the eleven paths the model writes are not among
# the paths the game reads, and the paths the game reads are not among the
# eleven).
if [ "$CLEAR" = "1" ]; then
    printf '# the kernel path policy: empty\n' > "$WORK/policy.txt"
elif [ -n "$RULES" ]; then
    [ -f "$RULES" ] || die "no such rule file: $RULES"
    cp "$RULES" "$WORK/policy.txt"
    info "the measured rules: $RULES"
    # The knob's own dump cannot be published as it is.  The kernel writes
    # the placeholder uid (4294967295) for a rule whose package the port
    # could not resolve to a uid, and the parser refuses that uid with
    # -EINVAL: a rule for a package WITHOUT a uid is written with TWO
    # fields, and one with a uid with THREE (the uid came with patch 0026).
    # So the placeholder becomes a missing field -- measured 2026-12-22: a
    # table copied out of the knob is refused whole with "write error:
    # Invalid argument", and the port keeps the table it had.
    awk '
        $1 !~ /^#/ && NF >= 3 && $2 == "4294967295" {
            printf "%s %s\n", $1, $3
            placeholders++
            next
        }
        { print }
        END {
            if (placeholders)
                printf "   %d rule(s) carried the placeholder uid: written with two fields\n", placeholders > "/dev/stderr"
        }
    ' "$WORK/policy.txt" > "$WORK/policy.fixed"
    mv "$WORK/policy.fixed" "$WORK/policy.txt"
else
    die "no rule file: the brand predictor that used to answer this is gone.  Pass --rules FILE: the table in the knob's own format, one rule per line."
fi

# 2. The paths, for the check.
# The kernel stores a path without its trailing slash ("a trailing slash is
# the same path"), so the paths are normalised the same way on both sides.
awk '!/^#/ && NF >= 2 { p = $NF; sub(/\/+$/, "", p); print p }' "$WORK/policy.txt" > "$WORK/paths.txt"
info "the policy: $(wc -l < "$WORK/paths.txt") path(s) for $PKG"
sed 's/^/   /' "$WORK/policy.txt"

# 3. Publish it.
if [ "$APPLY" = "1" ]; then
    adb -s "$P" root >/dev/null 2>&1 || true
    adb -s "$P" wait-for-device >/dev/null
    adb -s "$P" push "$WORK/policy.txt" "$REMOTE" >/dev/null || die "cannot push the policy"
    # ONE write, and not a cat: the knob is a write-and-replace, and the
    # kernel parses what ONE write carries -- a table that arrives in
    # pieces is parsed piece by piece, and the second piece starts in the
    # middle of a rule, so the parser sees a line with no path in it and
    # refuses the WHOLE table with EINVAL (measured 2026-12-08: a cat of
    # the 101-rule table is refused, and the same table in one write is
    # taken).  dd with a block bigger than the table writes it once.
    # The errno is the port's answer and it was swallowed: dd's own
    # complaint ("write error: Invalid argument") is what says WHY the
    # kernel refused the table (a bad rule is EINVAL, a table that does
    # not fit is E2BIG), so it is read and not thrown away.
    dd_out=$(adb -s "$P" shell "dd if=$REMOTE of=$KNOB bs=1048576 2>&1" || true)
    if printf '%s\n' "$dd_out" | grep -q "write error"; then
        printf '%s\n' "$dd_out" | sed 's/^/   /' >&2
        die "the kernel refused the policy"
    fi
    # Read it back and compare: the table that is in the kernel is the one
    # that counts, not the file that was pushed.
    # The paths are compared and not the lines, and the path is the LAST
    # field on both sides: the kernel takes "<package> <uid> <path>" (the uid
    # came with 0026) and dumps "<package> <path>", so the second column is
    # the path in one form and the uid in the other.
    adb -s "$P" shell "cat $KNOB" | tr -d '\r' | awk '!/^#/ && NF >= 2 { p = $NF; sub(/\/+$/, "", p); print p }' | sort > "$WORK/kernel.txt"
    sort "$WORK/paths.txt" > "$WORK/ours.txt"
    if diff -q "$WORK/ours.txt" "$WORK/kernel.txt" >/dev/null; then
        ok "the kernel holds the policy: $(wc -l < "$WORK/kernel.txt") rule(s)"
    else
        die "the kernel's table is not the one that was written"
    fi
    # The kernel's own counters: how many paths it has checked, and how many
    # of them it hid.  They are the proof that the check ran at all.
    adb -s "$P" shell "cat $KNOB" | tail -1 | sed 's/^/   /'
fi

# 4. The check: the same paths, armed and not armed.
#
# The armed run must not see the paths and the unarmed run must still see
# them.  A path the armed run can still see is a path the rule does not
# match -- the kernel compares the RESOLVED path, so a rule written in the
# terms the process uses (a path that crosses a symlink) matches nothing.
# That is a failure and not a note: the policy would be published and would
# do nothing.
if [ "$CHECK" = "1" ]; then
    info "the probe: armed as $PKG, and not armed"
    gcc -O2 -static -o "$WORK/aopc-path-probe" tools/aopc-path-probe.c || die "the probe does not build"
    adb -s "$P" push "$WORK/aopc-path-probe" /data/local/tmp/aopc-path-probe >/dev/null || die "cannot push the probe"
    paths=$(tr '\n' ' ' < "$WORK/paths.txt")
    [ -n "$paths" ] || die "the policy has no path to check"
    armed=$(adb -s "$P" shell "/data/local/tmp/aopc-path-probe $PKG $paths" | tr -d '\r')
    plain=$(adb -s "$P" shell "/data/local/tmp/aopc-path-probe --plain $paths" | tr -d '\r')
    echo "-- armed"
    printf '%s\n' "$armed" | sed 's/^/   /'
    echo "-- not armed"
    printf '%s\n' "$plain" | sed 's/^/   /'
    still_stat=$(printf '%s\n' "$armed" | awk '/stat=there/' | wc -l)
    still_open=$(printf '%s\n' "$armed" | awk '/open=there/' | wc -l)
    still_list=$(printf '%s\n' "$armed" | awk '/listing=there/' | wc -l)
    seen=$(printf '%s\n' "$plain" | awk '/stat=there/' | wc -l)
    [ "$still_stat" -eq 0 ] || die "$still_stat path(s) are still resolved for the armed process: the rules do not match the paths the kernel resolves"
    [ "$still_open" -eq 0 ] || die "$still_open path(s) can still be opened for the armed process: the open route is not covered"
    [ "$still_list" -eq 0 ] || die "$still_list path(s) are still listed for the armed process: the listing route is not covered"
    [ "$seen" -gt 0 ] || warn "the unarmed process does not see them either: they are not there to begin with"
    ok "the armed process sees none of the $seen path(s) (stat, open, listing), the unarmed one sees them"
fi

ok "done"
