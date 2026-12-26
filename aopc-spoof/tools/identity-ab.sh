#!/usr/bin/env bash
# identity-ab.sh -- the port's own identity, measured as a rate.
#
# Two configurations, and they differ by ONE line: the package is on the port's
# app list, or it is not. The list is a file, so the control is a file too.
#
#   tools/identity-ab.sh --runs 3            # three clean runs of each
#   tools/identity-ab.sh --runs 3 --pkg com.rovio.baba
#   tools/identity-ab.sh --list-only         # just set the configuration
#   tools/identity-ab.sh --lever policy      # the kernel's path policy
#   tools/identity-ab.sh --lever policy --rules FILE
#                                                 # the policy, from a rule
#                                                 # file instead of the model
#
# THE LEVER
#
# The two configurations differ by ONE thing, and the thing is named:
#
# list   the app list the module's daemon reads (the module's own lever)
# policy the kernel's path policy (the kernel's lever, the file surface)
#
# They are different mechanisms, so a measurement that does not say which one
# it moved cannot be read.  With the module disabled the list is inert -- the
# daemon is what reads it -- and the policy is the only live lever.
#
# WHY A RATE AND NOT A RUN
#
# The verdict is intermittent: the same game, the same identity and the same
# table have been measured giving the verdict and not giving it on the same
# afternoon (docs/codm/README.md). One run therefore
# answers nothing, and every "this is the cause" that rests on one run is
# wrong. The rate is the only thing worth comparing.
#
# THE CLEAN RUN
#
# The recipe is the port's own (docs/codm/README.md §1): pm clear, the
# anti-cheat's log flag re-planted (128 bytes -- without it the game's log is
# not written at all and the run is not comparable), the launch fullscreen and
# immersive, because the desktop presents an app in a FREEFORM window and a
# game that measures its own screen sees a different device in a 1612x907
# window than in a 1920x1080 one.
#
# THE LIST IS WRITTEN AROUND THE DAEMON, AND THAT IS DELIBERATE
#
# The daemon is the list's writer, and its write also closes the packages that
# ENTER the list -- a package that enters it while it is running was running
# unarmed. Here every run starts from a cleared and killed app, so the close
# has already happened, and the two configurations still differ by exactly the
# list. Writing through the daemon instead would need a client for the control
# socket on the device, and the port has none outside the Games Manager.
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
ACTIVITY=com.tencent.tmgp.cod.CODMPrivatePermissionActivity
RUNS=3
SECS=70
LIST_ONLY=0
LIST=/data/aopc/identity/identity.apps
LEVER=list
RULES=""

while [ $# -gt 0 ]; do
    case "$1" in
        --pkg) PKG="$2"; shift 2 ;;
        --lever) LEVER="$2"; shift 2 ;;
        --rules) RULES="$2"; shift 2 ;;
        --runs) RUNS="$2"; shift 2 ;;
        --seconds) SECS="$2"; shift 2 ;;
        --list-only) LIST_ONLY=1; shift ;;
        -h|--help) sed -n '2,40p' "$0"; exit 0 ;;
        *) die "unknown option: $1" ;;
    esac
done

case "$LEVER" in
    list|policy) ;;
    *) die "unknown lever: $LEVER (list or policy)" ;;
esac

port_connect || die "the port is not reachable"
P="$PORT_SERIAL"
adb -s "$P" root >/dev/null 2>&1 || true
adb -s "$P" wait-for-device >/dev/null 2>&1

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

# The policy's state as it is now, so it can be put back.  The table is in
# the kernel's memory: a rule is a line, and no rule means an empty table.
POLICY_WAS=off
if adb -s "$P" shell "cat /proc/aopc/policy" 2>/dev/null | grep -qv '^#'; then
    POLICY_WAS=on
fi
info "the kernel's path policy as it is now: $POLICY_WAS"

# The list as it is now, so it can be put back.
adb -s "$P" shell "cat $LIST" > "$WORK/list.orig" 2>/dev/null || : > "$WORK/list.orig"
info "the app list as it is now: $(grep -c . "$WORK/list.orig" || true) line(s)"

# Write the list. The file keeps its inode, its mode and its owner: the shell
# truncates it and writes, and it does not unlink it.
write_list() {
    local file="$1"
    adb -s "$P" shell "cat > $LIST" < "$file" || die "cannot write the list"
}

# The list for one configuration.
make_list() {
    local mode="$1"
    local out="$WORK/list.$mode"
    : > "$out"
    if [ "$mode" = "listed" ]; then
        cat "$WORK/list.orig" > "$out"
        grep -qx "$PKG" "$out" || printf '%s\n' "$PKG" >> "$out"
    else
        grep -vx "$PKG" "$WORK/list.orig" > "$out" || true
    fi
    printf '%s\n' "$out"
}

# One configuration, set by the lever.
#
# The list is a file on the device; the policy is the kernel's knob, and the
# knob takes the table from the model.  Either way the two configurations
# differ by one thing and by nothing else.
set_configuration() {
    local mode="$1"
    if [ "$LEVER" = "policy" ]; then
        if [ "$mode" = "on" ]; then
            # The rule file is ONE argument, whatever its name holds: the
            # measured rule set, or the model's when there is none.
            if [ -n "$RULES" ]; then
                ./tools/aopc-path-policy.sh --pkg "$PKG" --rules "$RULES" --apply \
                    > "$WORK/policy-$mode.log" 2>&1 || die "cannot set the policy: $WORK/policy-$mode.log"
            else
                ./tools/aopc-path-policy.sh --pkg "$PKG" --apply \
                    > "$WORK/policy-$mode.log" 2>&1 || die "cannot set the policy: $WORK/policy-$mode.log"
            fi
        else
            ./tools/aopc-path-policy.sh --pkg "$PKG" --clear --apply \
                > "$WORK/policy-$mode.log" 2>&1 || die "cannot set the policy: $WORK/policy-$mode.log"
        fi
        ok "$LEVER-$mode: the kernel's path policy is set"
        return 0
    fi
    local list
    list=$(make_list "$mode")
    write_list "$list"
    ok "$LEVER-$mode: the list is set"
}

# One clean run, and the verdict out of the game's own log.
#
# The run itself is the PORT'S OWN (tools/game-launch.sh), because the
# hand-rolled launch this replaced measured a launch that never happened:
# it started the game within a second of "pm clear", and the package manager
# answers that with "Error type 3" -- the class is not there yet -- and the
# launch's own output was swallowed, so the run read as "no verdict" instead
# of "the game never started".  The port's own launch does the clean the
# README's recipe describes, SETTLES after it, plants the anti-cheat's log
# flag, starts the game fullscreen and immersive, and captures the game's own
# log.
one_run() {
    local n="$1"
    info "run $n: the clean run (the port's own launch: pm clear, the settle, the flag, fullscreen, immersive)"
    ./tools/games/game-launch.sh --pkg "$PKG" --seconds "$SECS" --out "$WORK/launch-$n" > "$WORK/launch-$n.txt" 2>&1 || true
    # The run's own verdict, read out of the game's own log.
    #
    # The reading has THREE answers and they are three facts: a name (the
    # anti-cheat decided), "clean" (it reached the log and wrote no name) and
    # "nolog" (it never wrote a log -- the game did not get that far).  Only
    # the first two are verdicts; "nolog" is a run that measured nothing.
    #
    # The capture must not lose that difference: the script exits 1 when there
    # is no log, so a pipeline that ends in "|| echo" appends its own line
    # AFTER the real one, and a "tail -1" then reads the fallback instead of
    # the answer.  That is how six runs of "VERDICT=none" hid the difference
    # between "clean" and "nolog" (measured 2026-12-06).
    local verdict
    verdict=$(python3.11 tools/games/codm-log.py --serial "$P" --ace 2>/dev/null | grep -m1 '^VERDICT=' || true)
    [ -n "$verdict" ] || verdict="VERDICT=none"
    # A run in which the game never got the window focus never starts its
    # engine and never writes a log; it is a broken run, not a verdict.
    local focus="unknown"
    [ -f "$WORK/launch-$n/display.txt" ] && focus=$(grep -m1 '^focus=' "$WORK/launch-$n/display.txt" | cut -d= -f2)
    printf '%s focus=%s\n' "$verdict" "$focus"
}

# The two configurations, one after the other.
measure() {
    local mode="$1"
    local verdict clean=0 named=0 broken=0
    set_configuration "$mode"
    if [ "$LIST_ONLY" = "1" ]; then
        return 0
    fi
    for n in $(seq 1 "$RUNS"); do
        verdict=$(one_run "$n" | tail -1)
        # Three facts, and the third one is not a verdict at all: a name (the
        # anti-cheat decided), "clean" (it reached its log and wrote no name)
        # and a run that never got the window focus -- the game did not start
        # its engine, so it wrote no log and the run measured nothing.
        case "$verdict" in
            *"focus=no"*) broken=$((broken + 1)) ;;
            VERDICT=clean*) clean=$((clean + 1)) ;;
            *) named=$((named + 1)) ;;
        esac
        printf '%s\n' "$verdict" | sed 's/^/   /'
    done
    printf 'RATE %s-%s: %s clean of %s' "$LEVER" "$mode" "$clean" "$RUNS"
    if [ "$named" -gt 0 ]; then
        printf ', %s named' "$named"
    fi
    if [ "$broken" -gt 0 ]; then
        printf ', %s broken (no window focus)' "$broken"
    fi
    printf '\n'
}

if [ "$LEVER" = "policy" ]; then
    measure on
    measure off
else
    measure listed
    measure control
fi

if [ "$LIST_ONLY" != "1" ]; then
    if [ "$LEVER" = "policy" ]; then
        # The policy is back to the state it was in, the way the list is.
        set_configuration "$POLICY_WAS"
        ok "the policy is back as it was ($POLICY_WAS)"
    else
        write_list "$WORK/list.orig"
        ok "the list is back as it was"
    fi
fi
