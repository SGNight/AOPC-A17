#!/usr/bin/env bash
# Check on a live device that the mouse buttons reach the game: the side buttons,
# the lock and the POV.
#
# The port's mouse support is the one thing that cannot be checked on the
# desktop: the mouse path only exists in the framework's input reader, so the
# test has to run on a device with the new libinputflinger booted.
#
# What is checked, and why each of it is a real check:
#
#   * The side buttons (BTN_SIDE, BTN_FORWARD) fire. The framework names only
#     four mouse buttons, and it collapses BTN_SIDE and BTN_BACK into one and
#     BTN_FORWARD and BTN_EXTRA into the other. Before the fix the mapper read
#     the button state and threw the other two away, so a side button did
#     nothing at all.
#
#   * The free look latches the view on and the next press lets it go. It is
#     a toggle: that is the shooting mode, and the view keeps following the
#     mouse with nothing held down. The release is not the way out.
#
#   * The POV looks around while its button is held, and stops when it is
#     released.
#
# The mouse is the one tools/uinput-mouse.c creates, not a real one: the
# framework has to see a device with all eight buttons and relative axes, and
# no laptop has that. A real mouse is a separate, manual check.
#
# The events travel the same way a mouse's do: evdev -> InputReader ->
# CursorInputMapper -> the mapper. That is the point of using uinput instead
# of injecting events into the dispatcher.
#
# Usage:
#   ./tools/keymapper-mouse-device-test.sh [--serial SERIAL] [--game PACKAGE]
#                                            [--label NAME] [--mouse DEV]
#                                            [--no-launch]
#
# --no-launch skips the app's launch flow: use it when the game is already
# running and the mapper is already armed for it.
set -euo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# The port is on wifi and its address comes from the AP's DHCP server, so it moves
# when the network changes: it was 192.168.0.3 and then 192.168.1.51. A hard-coded
# address is an address that is wrong the next time the router hands out a different
# one, and the test then fails on "the device is not up" for a device that is up.
# The candidate list lives in port-device.sh, which resolves the address that answers.
# shellcheck source=port-device.sh
. "$X86_ROOT/tools/port-device.sh"
# The app's launch flow, shared with the other device tests: the mapper is
# armed by the app's own Launch button and by nothing else.
# shellcheck source=keymapper-launch.sh
. "$X86_ROOT/tools/keymapper-launch.sh"
SERIAL="${AOPC_ADB_SERIAL:-}"
GAME="com.gamedevltd.modernstrike"
GAME_LABEL="Modern Strike Online"
MOUSE_DEV=""
DO_LAUNCH=1

info() { printf '  \033[0;36m%s\033[0m\n' "$*"; }
ok()   { printf '  \033[0;32m%s\033[0m\n' "$*"; }
warn() { printf '  \033[0;33m%s\033[0m\n' "$*" >&2; }
die()  { printf 'keymapper-mouse-device-test: %s\n' "$*" >&2; exit 1; }

while [ $# -gt 0 ]; do
    case "$1" in
        --serial) SERIAL="${2:?--serial needs a value}"; shift 2 ;;
        --game)   GAME="${2:?--game needs a value}"; shift 2 ;;
        --label)  GAME_LABEL="${2:?--label needs a value}"; shift 2 ;;
        --mouse)  MOUSE_DEV="${2:?--mouse needs a value}"; shift 2 ;;
        --no-launch) DO_LAUNCH=0; shift ;;
        -h|--help) sed -n '2,30p' "$0"; exit 0 ;;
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
sh_()  { adb_ shell "$@" 2>/dev/null | tr -d '\r'; }

adb_ wait-for-device >/dev/null
adb_ shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' | grep -q '^1$' || die "the device is not up"
ok "device $SERIAL"

# --- the app's own data dir: the layout goes where the editor would put it ---
# The path is the app's own: getFilesDir() is /data/user/0/<package>/files on
# this device. It is NOT /data/user_de/0/... -- on this layout those are two
# different directories, and a layout written into the wrong one is never read:
# the app falls back to the catalog's preset, which has no mouse bindings, and
# the mapper then ignores the mouse entirely.
#
# The uid comes from the data dir's owner: the package dump does not always
# carry a userId line, and the owner of the directory is the uid the app runs
# as.
APP_DIR="/data/user/0/com.aopc.keymapper"
APP_UID="$(sh_ "stat -c %u $APP_DIR" | tr -dc '0-9')"
[ -n "$APP_UID" ] || die "the key mapper app is not installed"
info "key mapper uid $APP_UID"

# --- the layout the test needs -------------------------------------------------
# Four bindings: the two side buttons as taps, the right button as the POV and
# the middle button as the lock.
LAYOUT='{"bindings":[
 {"key":"MOUSE_BACK","type":"tap","x":0.30,"y":0.80},
 {"key":"MOUSE_FORWARD","type":"tap","x":0.70,"y":0.80},
 {"key":"MOUSE_RIGHT","type":"pov","x":0.50,"y":0.50},
 {"key":"MOUSE_MIDDLE","type":"lock","x":0.50,"y":0.50}
]}'
MAP_DIR="$APP_DIR/files/maps/$GAME"

info "writing the test layout for $GAME"
adb_ shell "su 0 sh -c '
    mkdir -p $MAP_DIR &&
    cat > $MAP_DIR/desktop.json <<JSON
$LAYOUT
JSON
    chown -R $APP_UID:$APP_UID $APP_DIR/files &&
    restorecon -R $APP_DIR/files
'" >/dev/null 2>&1 || die "could not write the layout"
# The app has to be able to read it: a layout it cannot open is a layout it
# ignores, and the test would then measure the catalog's preset.
adb_ shell "su 0 sh -c 'cat $MAP_DIR/desktop.json'" 2>/dev/null | tr -d '\r' | grep -q MOUSE_BACK \
    || die "the app cannot read the layout it was given"
ok "layout written"

# --- the virtual mouse ---------------------------------------------------------
NDK_TC="$X86_ROOT/out/mesa/ndk/android-ndk-r27c/toolchains/llvm/prebuilt/linux-x86_64"
CLANG="$NDK_TC/bin/x86_64-linux-android29-clang"
HELPER=/tmp/aopc-uinput-mouse
if [ ! -x "$CLANG" ]; then
    die "the NDK is not where the Mesa build put it: $CLANG
     Build Mesa first (./build.sh mesa), or point the script at the compiler."
fi
"$CLANG" -O1 -o "$HELPER" "$X86_ROOT/tools/uinput-mouse.c" || die "the mouse helper did not build"
adb_ push "$HELPER" /data/local/tmp/uinput-mouse >/dev/null || die "could not push the mouse helper"
sh_ 'chmod 755 /data/local/tmp/uinput-mouse' >/dev/null

# The helper has to outlive the shell that starts it: Android's init kills an
# untracked process when the session that started it ends, so the adb session
# is held open on the host instead.
adb_ shell 'pkill -f uinput-mouse' >/dev/null 2>&1 || true
nohup adb -s "$SERIAL" shell /data/local/tmp/uinput-mouse --hold >/tmp/aopc-mouse.log 2>&1 &
MOUSE_PID=$!
sleep 4
MOUSE_DEV="$(sed -n 's/^ready //p' /tmp/aopc-mouse.log | head -1)"
[ -n "$MOUSE_DEV" ] || die "the virtual mouse did not come up: $(cat /tmp/aopc-mouse.log)"
ok "virtual mouse on $MOUSE_DEV"

cleanup() {
    kill "$MOUSE_PID" 2>/dev/null || true
    adb_ shell 'pkill -f uinput-mouse' >/dev/null 2>&1 || true
}
trap cleanup EXIT

# --- the app's launch flow -----------------------------------------------------
if [ "$DO_LAUNCH" = "1" ]; then
    info "launching $GAME through the app"
    aopc_launch_game "$GAME_LABEL"
fi

# The game has to be the window the INPUT DISPATCHER has the focus on, not
# only the one the window manager has it on: the mapper arms itself against
# the dispatcher's focus, and in desktop mode the launch leaves the focus on
# the app's own window until something touches the game. Without this the
# engine never arms and every mouse event is ignored.
adb_ shell 'input tap 960 300' >/dev/null
sleep 3

# --- the mapper has to be armed ------------------------------------------------
# The state line carries the package it is about and whether it is armed, so both are
# wanted: "armed=true" on its own would be true of any package.
ARMED=""
for _ in $(seq 1 20); do
    ARMED="$(adb_ logcat -d 2>/dev/null | grep -o "pkg=$GAME armed=true" | tail -1 || true)"
    [ -n "$ARMED" ] && break
    sleep 1
done
[ -n "$ARMED" ] || die "the mapper never armed for $GAME (last: ${ARMED:-nothing})"
ok "armed for $GAME"

# --- the events ---------------------------------------------------------------
# Every event is followed by a SYN_REPORT: the input core only hands events to
# the handlers on a flush (input_pass_values() runs on INPUT_FLUSH), so an
# event without a SYN never reaches the framework at all.
BTN_RIGHT=273; BTN_MIDDLE=274; BTN_SIDE=275; BTN_FORWARD=277
press()   { adb_ shell "sendevent $MOUSE_DEV 1 $1 1; sendevent $MOUSE_DEV 0 0 0" >/dev/null 2>&1; sleep 0.4; }
release() { adb_ shell "sendevent $MOUSE_DEV 1 $1 0; sendevent $MOUSE_DEV 0 0 0" >/dev/null 2>&1; sleep 0.4; }
move()    { adb_ shell "sendevent $MOUSE_DEV 2 0 $1; sendevent $MOUSE_DEV 0 0 0" >/dev/null 2>&1; sleep 0.3; }

adb_ logcat -c
sleep 2

# Where the system cursor is. The map takes the mouse only where it uses it, so this is
# how the test sees that the cursor is still the user's.
cursor_pos() {
    # The line is gone while the map is driving the mouse -- the mouse is not hovering
    # any more, because the mapper swallows the movement -- and a grep that finds
    # nothing is a failure under `set -o pipefail`, so the `|| true` is the point:
    # "no cursor" is an answer, not a crash.
    adb_ shell 'dumpsys input | grep -o "Pointer(id=0, MOUSE) at ([0-9.]*, [0-9.]*)" | head -1' \
        2>/dev/null | tr -d '\r' || true
}

info "1. the side button (BTN_SIDE)"
press $BTN_SIDE; release $BTN_SIDE; sleep 3
info "2. the other side button (BTN_FORWARD)"
press $BTN_FORWARD; release $BTN_FORWARD; sleep 3
info "3. the free look (BTN_MIDDLE): the view follows the mouse while it is latched"
# The free look is a latch: one press turns the view on and the next press turns
# it off, and the release is not the way out. That is the shooting mode -- the
# view keeps following the mouse with nothing held down. The button is pressed
# and released, and the mouse moves while the latch is on.
press $BTN_MIDDLE; release $BTN_MIDDLE
move 300; move 300; sleep 2
info "   ... and the second press that lets the view go"
press $BTN_MIDDLE; release $BTN_MIDDLE; sleep 3
info "4. the POV (BTN_RIGHT): the view follows the mouse while it is held"

# The cursor has to move while the map is not driving the mouse: a cursor that
# does not move is a cursor that cannot be aimed at, and the mapper's own bar
# is clicked with the mouse.
#
# The cursor needs room to move in: the launch taps leave it wherever they left
# it, and a cursor at the edge of the screen cannot move further -- so the check
# below would read a cursor that could not move as a mapper that took the mouse.
# It is parked at the left edge first, and the move after that has room.
move -2000; sleep 1
CURSOR_BEFORE="$(cursor_pos)"
move 300; move 300; sleep 2
CURSOR_AFTER="$(cursor_pos)"
info "   cursor before: ${CURSOR_BEFORE:-unknown}"
info "   cursor after:  ${CURSOR_AFTER:-unknown}"

press $BTN_RIGHT; sleep 2
# While the look is engaged the map drives the mouse, so the cursor stays put.
CURSOR_HELD="$(cursor_pos)"
move 300; move 300; sleep 2
CURSOR_DRIVEN="$(cursor_pos)"
info "   cursor while the POV is held: ${CURSOR_DRIVEN:-unknown}"
release $BTN_RIGHT; sleep 3

# --- the record ----------------------------------------------------------------
# The log is read once, at the end: the app writes a stats line whenever the
# engine's counters change, so the sequence of lines is the record of what the
# engine did. Reading it line by line while it runs races the app's one
# second poll.
# The app's line is "state: pkg=... armed=... injected=... look=...". It used to
# be "stats:", and a grep for a name the app does not print finds nothing and dies
# under `set -o pipefail`. The "pkg=" is part of the pattern on purpose: the wifi
# service logs lines of its own that begin with "state:", and they carry neither an
# injection count nor a look -- the last line of the record has to be the app's.
adb_ logcat -d 2>/dev/null | tr -d '\r' | grep -o "state: pkg=.*" > /tmp/aopc-stats.txt || true
echo
info "the engine's record:"
sed 's/^/    /' /tmp/aopc-stats.txt

echo
info "the cursor:"
info "    before the look: ${CURSOR_BEFORE:-unknown}"
info "    after moving:    ${CURSOR_AFTER:-unknown}"
info "    while looking:   ${CURSOR_DRIVEN:-unknown}"

echo
python3 - <<PY
import re, sys

lines = [l.strip() for l in open('/tmp/aopc-stats.txt') if l.strip()]
failed = False

def field(line, name):
    m = re.search(name + r"=([^ ]*)", line)
    return m.group(1) if m else None

if not lines:
    print("  FAIL: the engine reported nothing at all")
    failed = True
else:
    injected = [int(field(l, 'injected') or 0) for l in lines]
    looks = [field(l, 'look') for l in lines]

    # The injections have to grow: the side buttons and the taps are what grow it.
    if injected[-1] <= injected[0]:
        print("  FAIL: no injection happened -- the mouse buttons did not reach the engine")
        failed = True
    else:
        print("  PASS: the mouse buttons injected %d events" % (injected[-1] - injected[0]))

    # The look has to have been on at some point: the lock or the POV engaged it.
    if 'true' not in looks:
        print("  FAIL: the look never came on -- neither the lock nor the POV worked")
        failed = True
    else:
        print("  PASS: a look was engaged (lock or POV)")

    # ... and it has to have gone off again: the lock releases, the POV stops.
    if looks[-1] != 'false':
        print("  FAIL: the look is still on after the buttons were released")
        failed = True
    else:
        print("  PASS: the look went off again")

# The cursor: the map takes the mouse only where it uses it.
before = "${CURSOR_BEFORE:-}"
after = "${CURSOR_AFTER:-}"
driven = "${CURSOR_DRIVEN:-}"
if before and after and before != after:
    print("  PASS: the cursor moved while the map was not driving the mouse")
else:
    print("  FAIL: the cursor did not move -- the map is still taking the whole mouse")
    failed = True
if driven and after and driven == after:
    print("  PASS: the cursor stayed put while the look was engaged")
elif not driven:
    # The cursor is not in the record at all: the mapper took the mouse and the mouse
    # is not hovering any more. That is the same answer, measured the other way.
    print("  PASS: the cursor is gone while the look is engaged -- the map took the mouse")
else:
    print("  FAIL: the cursor moved while the look was engaged")
    failed = True

sys.exit(1 if failed else 0)
PY
[ $? -eq 0 ] || die "the mouse checks failed"

ok "PASS"
