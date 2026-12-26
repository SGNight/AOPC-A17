#!/usr/bin/env bash
# Launch a game, then dump every native thread backtrace while it is stuck.
#
#   tools/houdini-thread-dump.sh <package> <activity> [wait_seconds]
#
# The app is killed by ART's FinalizerWatchdogDaemon ~99 s after it starts
# (the ReferenceQueueDaemon stops making progress), so the dump has to be
# taken inside that window.  `debuggerd -b <pid>` gives a native backtrace
# per thread, which is the only way to see *where* a guest thread is stuck
# inside libhoudini.so.
set -uo pipefail

unset -f grep egrep fgrep 2>/dev/null || true

PKG=${1:?usage: houdini-thread-dump.sh <package> <activity> [wait_seconds]}
ACT=${2:?usage: houdini-thread-dump.sh <package> <activity> [wait_seconds]}
WAIT=${3:-45}
ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)

# The port's address moves with the network, and a game must be started
# FULLSCREEN and immersive: the AOPC desktop shell presents apps in a
# FREEFORM window, and a game that measures its own screen sees a different
# device in a 1612x907 freeform window than in a 1920x1080 fullscreen one.
. "$ROOT/tools/port-device.sh"
port_connect || exit 1
SERIAL=$PORT_SERIAL
OUT=${OUT:-/tmp/houdini-threads.txt}

info() { printf '\033[36m==>\033[0m %s\n' "$*"; }
bad()  { printf '\033[31m  !!\033[0m %s\n' "$*"; }

adb -s "$SERIAL" shell "am force-stop $PKG" >/dev/null 2>&1 || true
sleep 1
adb -s "$SERIAL" shell "input keyevent KEYCODE_WAKEUP" >/dev/null 2>&1 || true
adb -s "$SERIAL" shell "wm dismiss-keyguard" >/dev/null 2>&1 || true
adb -s "$SERIAL" logcat -c >/dev/null 2>&1 || true

info "launching $PKG/$ACT"
launch_fullscreen "$PKG/$ACT" >/dev/null 2>&1 || true

pid=""
for i in $(seq 1 30); do
    sleep 2
    pid=$(adb -s "$SERIAL" shell "pidof $PKG" 2>/dev/null | tr -d '\r' | awk '{print $1}')
    [ -n "$pid" ] && break
done
[ -n "$pid" ] || { bad "the app never started"; exit 1; }
info "pid=$pid -- waiting ${WAIT}s before the dump"

sleep "$WAIT"
pid=$(adb -s "$SERIAL" shell "pidof $PKG" 2>/dev/null | tr -d '\r' | awk '{print $1}')
if [ -z "$pid" ]; then
    bad "the app is already gone -- it died before the dump"
    exit 1
fi

info "pool state:"
ADB_SERIAL="$SERIAL" python3 "$ROOT/tools/poolprobe.py" "$pid" 2>&1 | sed 's/^/    /'

info "thread dump -> $OUT"
adb -s "$SERIAL" shell "debuggerd -b $pid" > "$OUT" 2>&1
wc -l "$OUT"

info "threads inside libhoudini.so:"
grep -n "libhoudini" "$OUT" | head -40
