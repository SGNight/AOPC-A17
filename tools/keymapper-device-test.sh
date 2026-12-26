#!/usr/bin/env bash
# Check on a live device that a key produces a touch in a game.
#
# The test is the one that matters and the one that is easy to get wrong: the mapper turns a
# key into a touch at the game's own coordinates, and the touch has to reach the game.
#
# Two things have gone wrong before, and both of them show up here:
#
#   * The play-mode overlay windows were touchable. They sit exactly where the engine
#     injects, so they ate the injected touch, and their own touch handler pressed the
#     binding again -- thousands of injections a second, and the game never saw one.
#     The symptom is a huge "injected" counter and a game that does not react.
#
#   * The key event never reached the engine at all, because it was injected with
#     `input keyevent` (which goes straight into the dispatcher) instead of through the
#     keyboard device. The key is sent with sendevent, so it travels the same way a
#     pressed key does: evdev -> InputReader -> the mapper.
#
# Usage:
#   ./tools/keymapper-device-test.sh [--serial SERIAL] [--game PACKAGE] [--label NAME]
#                                     [--key CODE]
#
# --label is the name the app's list shows for the game (the app lists the games by their
# launcher label, not by their package). --key is the Linux evdev key code (57 is space).
# The default layout binds space to a tap, so one press is one touch.
set -euo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# The port is on wifi and its address comes from the AP's DHCP server, so it moves
# when the network changes: it was 192.168.0.4 and then 192.168.1.51. A hard-coded
# address is an address that is wrong the next time the router hands out a different
# one, and the test then fails on "the device is not up" for a device that is up.
# The candidate list lives in port-device.sh, which resolves the address that answers.
# shellcheck source=port-device.sh
. "$X86_ROOT/tools/port-device.sh"
SERIAL="${AOPC_ADB_SERIAL:-}"
GAME="com.nekki.shadowfight"
GAME_LABEL="Shadow Fight 2"
KEY=57
KEYDEV=""

info() { printf '  \033[0;36m%s\033[0m\n' "$*"; }
ok()   { printf '  \033[0;32m%s\033[0m\n' "$*"; }
warn() { printf '  \033[0;33m%s\033[0m\n' "$*" >&2; }
die()  { printf 'keymapper-device-test: %s\n' "$*" >&2; exit 1; }

while [ $# -gt 0 ]; do
    case "$1" in
        --serial) SERIAL="${2:?--serial needs a value}"; shift 2 ;;
        --game)   GAME="${2:?--game needs a value}"; shift 2 ;;
        --label)  GAME_LABEL="${2:?--label needs a value}"; shift 2 ;;
        --key)    KEY="${2:?--key needs a value}"; shift 2 ;;
        -h|--help) sed -n '2,26p' "$0"; exit 0 ;;
        *) die "unknown argument: $1" ;;
    esac
done

# --serial and AOPC_ADB_SERIAL both win over the resolver, and the resolver is only
# asked when neither was given: it connects, and a run that already knows the
# address should not wait for a connect to an address it will not use.
if [ -z "$SERIAL" ]; then
    SERIAL="$(port_serial)"
fi

adb_() { adb -s "$SERIAL" "$@"; }

adb_ wait-for-device >/dev/null
adb_ shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' | grep -q '^1$' ||
    die "the device is not up"
ok "device $SERIAL"

# The keyboard: the key has to travel through the real device, or the mapper never sees it.
if [ -z "$KEYDEV" ]; then
    KEYDEV="$(adb_ shell 'getevent -pl 2>/dev/null | grep -B1 "AT Translated Set 2 keyboard" \
        | grep -o "/dev/input/event[0-9]*" | head -1' | tr -d '\r')"
fi
[ -n "$KEYDEV" ] || die "no keyboard found on the device"
ok "keyboard $KEYDEV"

# The keyboard device is the only one that carries key codes, so the key number has to be
# right for that device. A wrong number is a key the keyboard does not have, and the test
# would pass with nothing injected.
#
# The count is taken on the HOST side of the pipe: the device's `grep -c` exits 1 when the
# count is zero, and under `set -euo pipefail` that would kill the script before the check
# below could say what is actually wrong.
COUNT="$(adb_ shell "getevent -pl $KEYDEV 2>/dev/null" 2>/dev/null | tr -d '\r' \
    | awk '/KEY_/ { c++ } END { print c + 0 }' || true)"
[ "${COUNT:-0}" -gt 0 ] || die "$KEYDEV carries no key codes"
ok "keyboard carries key codes"

# --- the app: open the game and launch it with the map -------------------------------
adb_ logcat -c
# The app remembers the screen it was on, so it is started from scratch: the game list has
# to be the first screen, or the row is not there to be tapped.
adb_ shell "am force-stop com.aopc.keymapper" >/dev/null 2>&1 || true
adb_ shell "am start -n com.aopc.keymapper/.MainActivity" >/dev/null
sleep 4

# The game's row is found by its name in the list, so the test does not depend on the
# order the games come in.
read -r TAP_X TAP_Y < <(adb_ shell "uiautomator dump /sdcard/aopc-ui.xml >/dev/null 2>&1; \
    cat /sdcard/aopc-ui.xml" 2>/dev/null | python3 -c '
import sys, re
xml = sys.stdin.read()
want = sys.argv[1]
for m in re.finditer(r"text=\"([^\"]*)\"[^>]*?bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", xml):
    if want.lower() in m.group(1).lower():
        print((int(m.group(2)) + int(m.group(4))) // 2,
              (int(m.group(3)) + int(m.group(5))) // 2)
        break
' "$GAME_LABEL") || true
[ -n "${TAP_X:-}" ] || die "the game '$GAME' is not in the app's list"

adb_ shell "input tap $TAP_X $TAP_Y"
sleep 3

read -r TAP_X TAP_Y < <(adb_ shell "uiautomator dump /sdcard/aopc-ui.xml >/dev/null 2>&1; \
    cat /sdcard/aopc-ui.xml" 2>/dev/null | python3 -c '
import sys, re
xml = sys.stdin.read()
for m in re.finditer(r"text=\"([^\"]*)\"[^>]*?bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", xml):
    if m.group(1).strip() == "Launch":
        print((int(m.group(2)) + int(m.group(4))) // 2,
              (int(m.group(3)) + int(m.group(5))) // 2)
        break
') || true
[ -n "${TAP_X:-}" ] || die "the game screen has no Launch button"
adb_ shell "input tap $TAP_X $TAP_Y"
sleep 8

# --- the mapper has to be armed for the game ----------------------------------------
ARMED=""
for _ in $(seq 1 20); do
    ARMED="$(adb_ logcat -d 2>/dev/null | grep -o "armed=[^ ]*" | tail -1 || true)"
    [ "${ARMED#armed=}" = "$GAME" ] && break
    sleep 1
done
[ "${ARMED#armed=}" = "$GAME" ] || die "the mapper never armed for $GAME (last: ${ARMED:-nothing})"
ok "armed for $GAME"

# --- the key has to become a touch ---------------------------------------------------
injected() {
    adb_ logcat -d 2>/dev/null | grep -o "injected=[0-9]*" | tail -1 | cut -d= -f2
}

# The app polls the engine's counters about once a second, so the counter is read from the
# log and not from the app. It has to be waited for: reading it right after the press would
# read the value from before the press.
BEFORE="$(injected)"
[ -n "$BEFORE" ] || die "the app is not reporting the engine's counters"
info "injected before: $BEFORE"

# How fast the counter runs on its own. The overlay bug made it run at thousands a second
# with nothing pressed at all, so this is the check that catches it.
IDLE_BEFORE="$(injected)"
sleep 3
IDLE_AFTER="$(injected)"
IDLE_RATE=$(( (IDLE_AFTER - IDLE_BEFORE) / 3 ))
info "idle rate: ${IDLE_RATE}/s"

adb_ shell "sendevent $KEYDEV 1 $KEY 1; sleep 0.2; sendevent $KEYDEV 1 $KEY 0"

# Wait for the counter to move.
AFTER="$BEFORE"
for _ in $(seq 1 20); do
    sleep 1
    AFTER="$(injected)"
    [ "${AFTER:-0}" -gt "$BEFORE" ] && break
done
info "injected after:  $AFTER"
DELTA=$((AFTER - BEFORE))

if [ "$DELTA" -lt 1 ]; then
    die "the key was pressed and nothing was injected"
fi
if [ "$IDLE_RATE" -gt 200 ]; then
    die "the counter runs at ${IDLE_RATE}/s with nothing pressed -- the overlay is eating the touches and feeding them back"
fi
if [ "$DELTA" -gt 200 ]; then
    die "the key produced $DELTA injections -- the overlay is eating the touches and feeding them back"
fi
ok "one key press -> $DELTA injected events, ${IDLE_RATE}/s idle"

# --- and the game has to be the one that got them ------------------------------------
adb_ shell "dumpsys input" 2>/dev/null | grep -q "$GAME" ||
    die "the game is not in the foreground"
ok "the game is in the foreground"

ok "PASS"
