#!/bin/bash
# game-health-check.sh -- run one game on the port and report what it did.
#
#   ./tools/games/game-health-check.sh <package> [label] [seconds]
#
# ONE GAME AT A TIME.  The port keeps a game's process alive after its
# window closes, and a second game launched while the first is still running
# mixes two games' logs into one capture -- the old game's crash lines land
# in the new game's round, and the new game's own crash can be lost in the
# noise.  So this script force-stops the package it is about to test before
# it launches it, and the runner must stop the PREVIOUS game before it
# starts the next one:
#
#   for p in <pkg1> <pkg2> ...; do
#       adb shell am force-stop "$p"          # the one before this
#       ./tools/games/game-health-check.sh "$p" "health-$p" 45
#   done
#
# AT LEAST 20 SECONDS.  A shorter window can end before the game has
# finished its own start-up, so the round records "no crash" for a crash
# that happens a moment later, and the log is too short to tell a clean
# start from a stalled one.
#
# The question this answers is the one every title in
# docs/games-debugging/ asks: does the game SURVIVE, and if it does not,
# does the port own the reason?
#
# What it measures, and where each answer comes from:
#
#   * SURVIVAL -- is the process still there when the clock runs out?  The
#     pid is read from the device, not inferred from a screenshot.
#   * THE CRASH -- every fatal signal in the run, with the translator's own
#     backtrace when there is one.  A `dead: 0x...` line is the translator
#     reporting a GUEST address that was not mapped, which is a different
#     fact from the app choosing to exit.
#   * THE SPONEOUS EXIT -- `wm_finish_activity` with `app-request`, and a
#     self-SIGKILL.  A game that calls finish() on itself is not a crash.
#   * THE VM TELLS -- the lines the port's own kernel patch hides, and the
#     emulator verdicts the game itself writes.  Their ABSENCE here is the
#     measurement; the port's kernel patch is what removes them.
#   * THE IDENTITY -- the ro.* values the game actually saw, so that a run
#     can be compared with another run instead of remembered.
#
# The label names the round under out/gamelaunch/<label>/.
#
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail

# The repo root is TWO levels up: this script lives in tools/games/, and one
# level up is tools/ -- so "$REPO/tools/port-device.sh" asked for
# tools/tools/port-device.sh and the script died on line 50 before it ever
# reached the port (measured 2026-12-25).
REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
. "$REPO/tools/port-device.sh"

PKG="${1:?usage: game-health-check.sh <package> [label] [seconds]}"
LABEL="${2:-$PKG}"
SECS="${3:-60}"

OUT="$REPO/out/gamelaunch/$LABEL"
mkdir -p "$OUT"

port_connect || { echo "the port is not reachable" >&2; exit 1; }
echo "package: $PKG"
echo "port:    $PORT_SERIAL"

# The launcher activity, resolved on the device -- the activity name is not
# guessable and a wrong one is a silent no-op.
ACT=$(adb -s "$PORT_SERIAL" shell "cmd package resolve-activity --brief -c android.intent.category.LAUNCHER $PKG" 2>/dev/null \
      | tail -1 | tr -d '\r')
case "$ACT" in
    */*) ;;
    *) echo "no launcher activity for $PKG" >&2; exit 1 ;;
esac
echo "activity: $ACT"

# Wake it and take the keyguard down.  A black screen is not evidence.
adb -s "$PORT_SERIAL" shell 'input keyevent 224' >/dev/null 2>&1 || true
sleep 1
adb -s "$PORT_SERIAL" shell 'input keyevent 66' >/dev/null 2>&1 || true
sleep 1

# A game left over from the previous round must be gone before this one
# starts, or its crash lines land in this round's capture.  Its own crash
# must not be mistaken for this game's.
adb -s "$PORT_SERIAL" shell "am force-stop $PKG" >/dev/null 2>&1 || true
sleep 2

adb -s "$PORT_SERIAL" logcat -c >/dev/null 2>&1 || true

launch_fullscreen "$ACT"
echo "launched; waiting ${SECS}s"
sleep "$SECS"

adb -s "$PORT_SERIAL" logcat -d -v threadtime > "$OUT/logcat.txt" 2>&1 || true

# SURVIVAL: is it still running?  `pidof` exits non-zero when the package
# is gone, which must not abort the script -- the answer IS the exit code.
PID=$(adb -s "$PORT_SERIAL" shell "pidof $PKG" 2>/dev/null | tr -d '\r' | awk '{print $1}' || true)
if [ -n "$PID" ]; then
    echo "SURVIVED: pid $PID is still running after ${SECS}s"
else
    echo "DIED: no pid after ${SECS}s"
fi

echo
echo "--- fatal signals ---"
grep -aE 'Fatal signal|exited due to signal|ANR in ' "$OUT/logcat.txt" | head -20 || true

echo
echo "--- the translator's own report of an unmapped guest address ---"
grep -aE 'houdini.*dead: ' "$OUT/logcat.txt" | head -5 || true

echo
echo "--- the guest backtrace (if the translator printed one) ---"
grep -aE 'houdini.*#0[0-9]  pc ' "$OUT/logcat.txt" | head -12 || true

echo
echo "--- the app's own exit (finish() and a self-kill are not crashes) ---"
grep -aE 'wm_finish_activity|app-request|SIGKILL' "$OUT/logcat.txt" | head -10 || true

echo
echo "--- VM tells the game's own SDK reported ---"
grep -aE 'EmulatorType|IsPCHD|exist vm info|qemu|kvm|goldfish|ranchu' "$OUT/logcat.txt" | head -10 || true

echo
echo "--- the identity the game saw ---"
grep -aE '\[spoof\] prop |\[start\] app=' "$OUT/logcat.txt" | head -20 || true

echo
echo "log: $OUT/logcat.txt"
