#!/usr/bin/env bash
# codm-rounds.sh -- the anti-cheat's verdict, N rounds, masked or not.
#
# The verdict is INTERMITTENT (docs/codm/README.md), so one run is not a
# measurement: this runs the game N times and prints one line per round.
#
# Each round reads only the lines the game wrote DURING that round: the
# game's own log is XORed with 0x73 and appended to, so the file is read at
# its size before the round and only the new bytes are decoded.
#
#   tools/games/codm-rounds.sh --masked --rounds 5 --secs 70
#   tools/games/codm-rounds.sh --plain  --rounds 5 --secs 70
#   tools/games/codm-rounds.sh --traced --rounds 3 --secs 130 --clear
#
# --traced asks the port's own kernel tracer what the game opened in each
# round.  The tracer has to be armed first (tools/aopc-trace.sh on <uid>, and
# a reboot: it is a kernel command line), and it prints at most 20000 lines
# per boot, so a long run needs a reboot between the batches.
#
# --clear wipes the game's data (pm clear) before every round: the fresh
# install reads more, and the anti-cheat's own state starts empty.
#
# --fullscreen launches the game fullscreen (the port's own helper) instead of
# through the launcher.  The AOPC desktop shell presents apps in a FREEFORM
# window, and a game that measures its own screen sees a different device in
# a 1612x907 freeform window than in a 1920x1080 fullscreen one -- so two runs
# of the game are not comparable unless both are fullscreen.
#
# --masked sets the port's own blindfold for the game with the NEW name
# (persist.aopc.input.<uid>.hide_input=1); --plain clears it.  The game is
# stopped and started for every round, because the verdict is written by the
# game's own process.
set -uo pipefail

unset -f grep egrep fgrep 2>/dev/null || true

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$X86_ROOT"
. ./tools/port-device.sh

PKG=com.activision.callofduty.shooter
ROUNDS=5
SECS=70
MASKED=1
TRACED=0
CLEAR=0
FULLSCREEN=0
ACT=com.tencent.tmgp.cod.CODMPrivatePermissionActivity

while [ $# -gt 0 ]; do
    case "$1" in
        --masked) MASKED=1; shift ;;
        --plain)  MASKED=0; shift ;;
        --traced) TRACED=1; shift ;;
        --clear)  CLEAR=1; shift ;;
        --fullscreen) FULLSCREEN=1; shift ;;
        --rounds) ROUNDS="$2"; shift 2 ;;
        --secs)   SECS="$2"; shift 2 ;;
        -h|--help) sed -n '2,29p' "$0"; exit 0 ;;
        *) echo "codm-rounds: unknown argument: $1" >&2; exit 2 ;;
    esac
done

port_connect || { echo "codm-rounds: the port is not reachable" >&2; exit 1; }
export ADB_SERIAL="$PORT_SERIAL"

LOGDIR="/storage/emulated/0/Android/data/$PKG/cache/Cache/Log"

uid_of() {
    adb -s "$PORT_SERIAL" shell "cmd package list packages -U $PKG" 2>/dev/null | tr -d '\r' \
        | sed -n 's/^package:.* uid:\([0-9]*\).*/\1/p' | head -1
}
APP_UID="$(uid_of)"
[ -n "$APP_UID" ] || { echo "codm-rounds: $PKG is not installed" >&2; exit 1; }
PROPERTY="persist.aopc.input.$APP_UID.hide_input"

log_size() {
    adb -s "$PORT_SERIAL" shell "cat $LOGDIR/*.log 2>/dev/null | wc -c" 2>/dev/null | tr -d '\r' | tail -1
}

verdict_of() {
    # $1 = the size of the log before the round
    adb -s "$PORT_SERIAL" exec-out "cat $LOGDIR/*.log" 2>/dev/null \
        | python3.11 -c '
import sys
data = sys.stdin.buffer.read()
off = int(sys.argv[1])
text = bytes(b ^ 0x73 for b in data[off:]).decode("utf-8", "replace")
hits = [l.strip() for l in text.splitlines() if "EmulatorType" in l]
print(hits[-1] if hits else "no verdict in the new lines")
' "$1"
}

# The tracer's own counters.  It prints one line per file the game opens, and
# a PATH is printed the first time it is seen and then only when its count
# doubles -- so the count of the lines that name a path is the count of the
# BOOT, not of the round.  That is the right granularity for the question the
# tracer is asked here: did the anti-cheat EVER open the socket tables?
trace_lines() {
    adb -s "$PORT_SERIAL" shell "su 0 sh -c \"dmesg | grep -c aopc_trace\"" 2>/dev/null | tr -d '\r' | tail -1
}
socket_opens() {
    adb -s "$PORT_SERIAL" shell "su 0 sh -c \"dmesg | grep -c '/proc/net/tcp'\"" 2>/dev/null | tr -d '\r' | tail -1
}
# The tracer's line cap: it stops printing and says so once.
trace_limit() {
    adb -s "$PORT_SERIAL" shell "su 0 sh -c \"dmesg | grep -c 'line limit reached'\"" 2>/dev/null | tr -d '\r' | tail -1
}

OUT="out/codm-rounds/$(date +%Y%m%d-%H%M%S)"

echo "== $PKG (uid $APP_UID), $ROUNDS round(s), ${SECS}s each, $([ "$MASKED" = 1 ] && echo masked || echo plain)$([ "$CLEAR" = 1 ] && echo ', data cleared before each round')$([ "$TRACED" = 1 ] && echo ', traced') =="

for i in $(seq 1 "$ROUNDS"); do
    if [ "$MASKED" = 1 ]; then
        adb -s "$PORT_SERIAL" shell "setprop $PROPERTY 1" >/dev/null 2>&1
    else
        adb -s "$PORT_SERIAL" shell "setprop $PROPERTY 0" >/dev/null 2>&1
    fi
    before="$(log_size)"
    trace_before=0
    [ "$TRACED" = 1 ] && trace_before="$(trace_lines)"
    adb -s "$PORT_SERIAL" shell "am force-stop $PKG" >/dev/null 2>&1
    sleep 2
    if [ "$CLEAR" = 1 ]; then
        adb -s "$PORT_SERIAL" shell "pm clear $PKG" >/dev/null 2>&1
        sleep 2
    fi
    if [ "$FULLSCREEN" = 1 ]; then
        launch_fullscreen "$PKG/$ACT" >/dev/null 2>&1 || adb -s "$PORT_SERIAL" shell "monkey -p $PKG -c android.intent.category.LAUNCHER 1" >/dev/null 2>&1
    else
        adb -s "$PORT_SERIAL" shell "monkey -p $PKG -c android.intent.category.LAUNCHER 1" >/dev/null 2>&1
    fi
    sleep "$SECS"
    adb -s "$PORT_SERIAL" shell "am force-stop $PKG" >/dev/null 2>&1
    sleep 2
    line="round $i: $(verdict_of "${before:-0}")"
    if [ "$TRACED" = 1 ]; then
        trace_after="$(trace_lines)"
        sock="$(socket_opens)"
        mkdir -p "$OUT/round-$i"
        adb -s "$PORT_SERIAL" shell "su 0 sh -c 'dmesg'" > "$OUT/round-$i/dmesg.txt" 2>/dev/null
        # The round's own summary, in the shape the tables read: the counts
        # are the BOOT's, because a path is printed once per boot.
        printf '%s\n' "$trace_before" > "$OUT/round-$i/trace-lines-before.txt"
        {
            printf 'traced_lines=%s\n' "$trace_after"
            printf 'procnet_lines=%s\n' "$sock"
            printf 'limit_hit=%s\n' "$(trace_limit)"
        } > "$OUT/round-$i/counts.txt"
        printf '%s\n' "${line#round $i: }" > "$OUT/round-$i/verdict.txt"
        line="$line  trace: $(( trace_after - trace_before )) call(s), socket-table opens: $sock"
    fi
    echo "$line"
done
