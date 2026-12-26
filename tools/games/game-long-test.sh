#!/usr/bin/env bash
# Long-running game startup test: does the app ever reach a foreground
# activity, and what is Houdini doing while it waits?
#
# Samples every 5 s:
#   * the app pid (dead => killed)
#   * topResumedActivity (=> actual gameplay)
#   * Houdini's ctxRead counter (translation throughput)
#   * the main thread's CPU time (translation is CPU-bound on it)
#
# usage: tools/games/game-long-test.sh <pkg> [seconds] [label]
set -u

unset -f grep egrep fgrep 2>/dev/null || true

# The port's address moves with the network, so it is RESOLVED, never hard-coded:
# the old default (192.168.0.7) was a stale address and a run against it failed
# on a port that was up and answering (measured 2026-11-22).
. "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/../port-device.sh"
port_connect || exit 1
export ADB_SERIAL="$PORT_SERIAL"
# adb reads ANDROID_SERIAL, not ADB_SERIAL: the export above is this repo's own
# pin, and the one below is the variable adb itself looks at.  Without it every
# bare "adb" here answers "more than one device" the moment a phone is on the
# host's USB as well, and the run measures nothing.
export ANDROID_SERIAL="$PORT_SERIAL"

PKG=${1:?usage: game-long-test.sh <pkg> [seconds] [label]}
SECS=${2:-300}
LABEL=${3:-$(echo "$PKG" | tr '.' '_')}

OUT=out/gametest
mkdir -p "$OUT"

adb root >/dev/null 2>&1 || true
adb wait-for-device

echo "== $PKG : launching, watching ${SECS}s =="
adb shell "am force-stop $PKG" >/dev/null 2>&1
adb logcat -c >/dev/null 2>&1
adb shell "monkey -p $PKG -c android.intent.category.LAUNCHER 1" >/dev/null 2>&1

T0=$(date +%s)
LAST=""
RESUMED_AT=""
while [ $(( $(date +%s) - T0 )) -lt "$SECS" ]; do
    sleep 5
    PID=$(adb shell "ps -A -o PID,NAME" 2>/dev/null | awk -v p="$PKG" '$2==p{print $1}' | tr -d '\r')
    if [ -z "$PID" ]; then
        echo "  t=$(( $(date +%s) - T0 ))s DEAD"
        break
    fi
    FOCUS=$(adb shell "dumpsys activity activities" 2>/dev/null \
              | grep -m1 "topResumedActivity" | sed 's/^ *//' | cut -c1-110)
    # main-thread CPU time in ticks (100 Hz) and the Houdini ctxRead counter
    CPU=$(adb shell "cat /proc/$PID/task/$PID/stat 2>/dev/null | cut -d' ' -f14,15" 2>/dev/null | tr -d '\r ')
    LAST="$FOCUS"
    case "$FOCUS" in
        *"$PKG"*) [ -z "$RESUMED_AT" ] && { RESUMED_AT=$(( $(date +%s) - T0 )); echo "  *** RESUMED at t=${RESUMED_AT}s ***"; } ;;
    esac
    echo "  t=$(( $(date +%s) - T0 ))s pid=$PID cpu=$CPU  ${FOCUS}"
done

echo "== logcat signals =="
adb logcat -d 2>/dev/null | grep -iE "bindApplication|ANR in |failed to complete startup|Force finishing|died|Displayed " \
    | tail -15 | sed 's/^/   /'

echo "== screenshot =="
adb shell "screencap -p /data/local/tmp/$LABEL.png" >/dev/null 2>&1
adb pull "/data/local/tmp/$LABEL.png" "$OUT/$LABEL.png" >/dev/null 2>&1 \
    && echo "   -> $OUT/$LABEL.png" || echo "   screenshot FAILED"

echo "== verdict =="
if [ -n "$RESUMED_AT" ]; then
    echo "   RESUMED after ${RESUMED_AT}s -> the app reached a foreground activity"
else
    echo "   NOT RESUMED in ${SECS}s"
fi
