#!/bin/bash
# Launch a game and report whether it reaches a RESUMED foreground activity.
#
# The port-layer stall shows up as "the process is alive but never gets to a
# resumed activity", so process liveness alone is NOT a pass.  This script
# reports, every 2 s:
#   * the pid (dead => the app was killed)
#   * the focused/resumed activity (=> it actually got to gameplay)
#   * the number of ANRs / "bindApplication" watchdog kills in logcat
# and grabs a screenshot at the end so the visual state can be checked.
#
# usage: tools/games/game-startup-test.sh <pkg> [seconds] [label]
set -u

unset -f grep egrep fgrep 2>/dev/null || true

# The port's address moves with the network, so it is RESOLVED, never hard-coded:
# the old default (192.168.1.59) was a stale address and a run against it failed
# on a port that was up and answering (measured 2026-11-22).
. "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/../port-device.sh"
port_connect || exit 1
export ADB_SERIAL="$PORT_SERIAL"
# adb reads ANDROID_SERIAL, not ADB_SERIAL: the export above is this repo's own
# pin, and the one below is the variable adb itself looks at.  Without it every
# bare "adb" here answers "more than one device" the moment a phone is on the
# host's USB as well, and the run measures nothing.
export ANDROID_SERIAL="$PORT_SERIAL"

PKG=${1:?usage: game-startup-test.sh <pkg> [seconds] [label]}
SECS=${2:-40}
LABEL=${3:-$(echo "$PKG" | tr '.' '_')}

OUT=out/gametest
mkdir -p "$OUT"

adb root >/dev/null 2>&1 || true
adb wait-for-device

echo "== $PKG : launching for ${SECS}s =="
adb shell "am force-stop $PKG" >/dev/null 2>&1
adb logcat -c >/dev/null 2>&1
adb shell "monkey -p $PKG -c android.intent.category.LAUNCHER 1" >/dev/null 2>&1

T0=$(date +%s)
LAST=""
while [ $(( $(date +%s) - T0 )) -lt "$SECS" ]; do
    sleep 2
    PID=$(adb shell "ps -A -o PID,NAME" 2>/dev/null | awk -v p="$PKG" '$2==p{print $1}' | tr -d '\r')
    FOCUS=$(adb shell "dumpsys activity activities" 2>/dev/null \
              | grep -m1 "mResumedActivity\|topResumedActivity" \
              | sed 's/^ *//' | cut -c1-160)
    STATE="pid=${PID:-DEAD}"
    echo "  t=$(( $(date +%s) - T0 ))s $STATE  ${FOCUS}"
    LAST="$FOCUS"
done

echo "== logcat signals =="
adb logcat -d 2>/dev/null | grep -iE "bindApplication|ANR in |Input dispatching timed out|Force finishing activity|died" \
    | tail -12 | sed 's/^/   /'

echo "== screenshot =="
adb shell "screencap -p /data/local/tmp/$LABEL.png" >/dev/null 2>&1
adb pull "/data/local/tmp/$LABEL.png" "$OUT/$LABEL.png" >/dev/null 2>&1 \
    && echo "   -> $OUT/$LABEL.png" || echo "   screenshot FAILED"

echo "== verdict =="
case "$LAST" in
    *"$PKG"*) echo "   RESUMED: app reached a foreground activity" ;;
    *)        echo "   NOT RESUMED: no foreground activity for $PKG" ;;
esac
