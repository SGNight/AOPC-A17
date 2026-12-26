#!/usr/bin/env bash
# A game round with a Perfetto trace beside it.
#
# What this adds to the port's own tracer: the tracer answers "which file
# did the guest open" (aopc_trace, a kernel kprobe -- see
# docs/36-the-tracer.md), and this answers "when, in what order, and with
# what memory" -- the process tree, the thread names, the scheduler, the
# binder traffic, the file map, the package list and the native heap, on
# one clock, in one file.
#
# The trace is written on the port and pulled back next to the round's own
# logs, so the two artefacts share the round's directory.
#
# usage:
#   tools/games/perfetto-round.sh --pkg com.activision.callofduty.shooter --seconds 900
#
# options:
#   --pkg PKG        package to launch          (default: call of duty)
#   --seconds N      how long the trace runs    (default: 900)
#   --serial S       the port's address         (default: from port-device.sh)
#   --config FILE    the Perfetto config        (default: tools/games/ace-perfetto.pbtxt)
#   --no-game        the trace only, no game
set -euo pipefail

unset -f grep egrep fgrep 2>/dev/null || true

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$X86_ROOT"

. ./tools/port-device.sh

PKG=com.activision.callofduty.shooter
SECS=900
CONFIG="$X86_ROOT/tools/games/ace-perfetto.pbtxt"
GAME=1
TIMEOUT_SECS=60

info() { echo "== $*"; }
ok()   { echo "   ok: $*"; }
warn() { echo "   warn: $*" >&2; }
die()  { echo "   die: $*" >&2; exit 1; }

while [ $# -gt 0 ]; do
    case "$1" in
        --pkg) PKG="$2"; shift 2 ;;
        --seconds) SECS="$2"; shift 2 ;;
        --serial) PORT_SERIAL="$2"; shift 2 ;;
        --config) CONFIG="$2"; shift 2 ;;
        --no-game) GAME=0; shift ;;
        --timeout) TIMEOUT_SECS="$2"; shift 2 ;;
        -h|--help) sed -n '2,22p' "$0"; exit 0 ;;
        *) die "unknown argument: $1" ;;
    esac
done

[ -f "$CONFIG" ] || die "no config: $CONFIG"
port_connect || die "the port is not reachable"
ADB_SERIAL="$PORT_SERIAL"

OUT="out/gamelaunch/$(date +%Y%m%d-%H%M%S)-perfetto"
mkdir -p "$OUT"
DEVICE_TRACE=/data/local/tmp/aopc-perfetto.pftrace

info "the config: $CONFIG"
adb -s "$ADB_SERIAL" push "$CONFIG" /data/local/tmp/aopc-perfetto.pbtxt >/dev/null \
    || die "cannot push the config"
adb -s "$ADB_SERIAL" shell "rm -f $DEVICE_TRACE" >/dev/null 2>&1 || true

# The trace runs for the length of the round and stops by itself: the
# duration is in the command, so a killed round does not leave the daemon
# tracing.
info "the trace starts now and runs for ${SECS}s"
adb -s "$ADB_SERIAL" shell "perfetto --txt -c /data/local/tmp/aopc-perfetto.pbtxt -o $DEVICE_TRACE" \
    > "$OUT/perfetto-device.log" 2>&1 &
PERF_PID=$!

sleep 5
if ! adb -s "$ADB_SERIAL" shell "ls -la $DEVICE_TRACE" >/dev/null 2>&1; then
    warn "the trace file is not there yet (perfetto writes it when the session ends)"
fi
ok "perfetto is running on the port"

if [ "$GAME" = "1" ]; then
    info "the round"
    ./tools/games/game-launch.sh --pkg "$PKG" --seconds "$SECS" --out "$OUT/round" \
        2>&1 | tee "$OUT/round.log"
else
    sleep "$SECS"
fi

info "the trace is collected"
adb -s "$ADB_SERIAL" shell "ls -la $DEVICE_TRACE" 2>&1 | sed 's/^/   /'
adb -s "$ADB_SERIAL" pull "$DEVICE_TRACE" "$OUT/perfetto.pftrace" >/dev/null 2>&1 \
    || warn "the trace could not be pulled"
adb -s "$ADB_SERIAL" shell "rm -f $DEVICE_TRACE" >/dev/null 2>&1 || true
if [ -f "$OUT/perfetto.pftrace" ]; then
    ok "the trace: $OUT/perfetto.pftrace ($(du -h "$OUT/perfetto.pftrace" | cut -f1))"
    ok "the round's own logs: $OUT/round"
else
    warn "no trace file was produced"
fi
