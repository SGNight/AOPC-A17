#!/usr/bin/env bash
# Check on a live device that the precise aim halves the look.
#
# The precise aim is Panda's own key that slows the aim down: while it is held, the
# mouse moves the look at half its speed, so a long drag becomes a slow one and the
# crosshair can be put where the player wants it. It is a binding type of its own
# (the fourteenth), and the engine halves the mouse's delta before it reaches the
# look.
#
# What is measured: the SAME mouse movement, once with the precise aim held and once
# without it. The look's touch has to travel about half as far with the key held.
#
# The touch is read out of the framework's own dump (dumpsys input), so this is the
# touch the game would see -- not a number the engine reports about itself. The mapper
# injects its own touches under the device id -3, and the dump's recent queue carries
# each one with its position.
#
# The look is a keyboard key, not a mouse button: a mouse button cannot engage the
# look (the engine only takes the click once the look is already down), and the look
# being down is what captures the mouse -- so the key is the way in, and the mouse
# only has to move.
#
# The mouse is the one tools/uinput-mouse.c creates: the framework has to see a device
# with all eight buttons and relative axes, and no laptop has that. The keys go out
# through the real keyboard, so they travel the way a pressed key does:
# evdev -> InputReader -> the mapper.
#
# The game's own layout is backed up before the test writes its own and put back
# afterwards: a test must not leave the player's layout changed.
#
# Usage:
#   ./tools/keymapper-precision-device-test.sh [--serial SERIAL] [--game PACKAGE]
#                                                [--key EVDEV_CODE] [--move PIXELS]
set -euo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# The port is on wifi and its address comes from the AP's DHCP server, so it moves
# when the network changes. The candidate list lives in port-device.sh.
# shellcheck source=port-device.sh
. "$X86_ROOT/tools/port-device.sh"
# The app's launch flow, shared with the other device tests: the mapper is armed
# by the app's own Launch button and by nothing else.
# shellcheck source=keymapper-launch.sh
. "$X86_ROOT/tools/keymapper-launch.sh"
SERIAL="${AOPC_ADB_SERIAL:-}"
GAME="com.gamedevltd.modernstrike"
# The name the app's list shows for the game: the list finds the game by its
# name, not by its package.
GAME_LABEL="Modern Strike Online"
# The look's key: KEY_LEFTBRACKET, the Linux evdev code for "[". The layout names the
# Android keycode (KEYCODE_LEFT_BRACKET) and the framework maps the evdev code to it.
KEY=26
# The precise aim's key: KEY_RIGHTBRACKET, the evdev code for "]".
PRECISION_KEY=27
# How far the mouse is moved, in its own units. It has to stay inside the look's pan
# box: past the edge the engine re-seats the touch at the anchor and the distance is
# not what was moved.
MOVE=200
# How many times a reading is taken before the test gives up on the engine's touch.
TRIES=8

info() { printf '  \033[0;36m%s\033[0m\n' "$*"; }
ok()   { printf '  \033[0;32m%s\033[0m\n' "$*"; }
warn() { printf '  \033[0;33m%s\033[0m\n' "$*" >&2; }
die()  { printf 'keymapper-precision-device-test: %s\n' "$*" >&2; exit 1; }

while [ $# -gt 0 ]; do
    case "$1" in
        --serial) SERIAL="${2:?--serial needs a value}"; shift 2 ;;
        --game)   GAME="${2:?--game needs a value}"; shift 2 ;;
        --label)  GAME_LABEL="${2:?--label needs a value}"; shift 2 ;;
        --key)    KEY="${2:?--key needs a value}"; shift 2 ;;
        --move)   MOVE="${2:?--move needs a value}"; shift 2 ;;
        -h|--help) sed -n '2,30p' "$0"; exit 0 ;;
        *) die "unknown argument: $1" ;;
    esac
done

if [ -z "$SERIAL" ]; then
    SERIAL="$(port_serial)"
fi

adb_() { adb -s "$SERIAL" "$@"; }
sh_()  { adb_ shell "$@" 2>/dev/null | tr -d '\r'; }

adb_ wait-for-device >/dev/null
adb_ shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' | grep -q '^1$' || die "the device is not up"
ok "device $SERIAL"

# --- the app's own data dir: the layout goes where the editor would put it ---
# The path is the app's own: getFilesDir() is /data/user/0/<package>/files on this
# device, and it is NOT /data/user_de/0/... -- a layout written into the wrong one is
# never read, and the mapper then measures the catalogue's preset.
APP_DIR="/data/user/0/com.aopc.keymapper"
APP_UID="$(sh_ "stat -c %u $APP_DIR" | tr -dc '0-9')"
[ -n "$APP_UID" ] || die "the key mapper app is not installed"
info "key mapper uid $APP_UID"

MAP_DIR="$APP_DIR/files/maps/$GAME"
LAYOUT_PATH="$MAP_DIR/desktop.json"
BACKUP="/data/local/tmp/aopc-precision-layout-backup.json"

# The player's own layout goes aside first, and its digest is what proves it came
# back: a test that leaves the player's layout changed is a test that did damage.
HAD_LAYOUT=0
# "test -f" says nothing when it succeeds, so the test asks for an answer:
# without one the script would take the branch that says there is no layout,
# and the cleanup below would delete the player's own one.
if [ -n "$(sh_ "[ -f $LAYOUT_PATH ] && echo yes")" ]; then
    HAD_LAYOUT=1
    sh_ "cp $LAYOUT_PATH $BACKUP" || die "could not back the layout up"
    BEFORE_MD5="$(sh_ "md5sum $LAYOUT_PATH" | awk '{print $1}')"
    [ -n "$BEFORE_MD5" ] || die "could not read the layout's digest"
    info "the player's layout is backed up ($BEFORE_MD5)"
else
    BEFORE_MD5=""
fi

restore_layout() {
    if [ "$HAD_LAYOUT" = "1" ]; then
        sh_ "cp $BACKUP $LAYOUT_PATH" >/dev/null 2>&1 || true
        sh_ "chown $APP_UID:$APP_UID $LAYOUT_PATH" >/dev/null 2>&1 || true
        sh_ "restorecon $LAYOUT_PATH" >/dev/null 2>&1 || true
        local now
        now="$(sh_ "md5sum $LAYOUT_PATH" | awk '{print $1}')"
        if [ "$now" = "$BEFORE_MD5" ]; then
            ok "the player's layout is back ($now)"
        else
            warn "the layout is $now, not $BEFORE_MD5 -- put it back by hand"
        fi
    else
        sh_ "rm -f $LAYOUT_PATH" >/dev/null 2>&1 || true
        ok "the layout the test wrote is gone"
    fi
}

# --- the layout the test needs -------------------------------------------------
# Two bindings: a key as the look (the POV), and a key as the precise aim. The
# precise aim puts nothing on the screen, so the look is the only touch on the
# mapper's device.
LAYOUT='{"bindings":[
 {"key":"KEYCODE_LEFT_BRACKET","type":"pov","x":0.5,"y":0.5},
 {"key":"KEYCODE_RIGHT_BRACKET","type":"precision","x":0.5,"y":0.5}
]}'

info "writing the test layout for $GAME"
adb_ shell "su 0 sh -c '
    mkdir -p $MAP_DIR &&
    cat > $LAYOUT_PATH <<JSON
$LAYOUT
JSON
    chown -R $APP_UID:$APP_UID $APP_DIR/files &&
    restorecon -R $APP_DIR/files
'" >/dev/null 2>&1 || die "could not write the layout"
adb_ shell "su 0 sh -c 'cat $LAYOUT_PATH'" 2>/dev/null | tr -d '\r' | grep -q precision \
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
# untracked process when the session that started it ends, so the adb session is
# held open on the host instead.
adb_ shell 'pkill -f uinput-mouse' >/dev/null 2>&1 || true
nohup adb -s "$SERIAL" shell /data/local/tmp/uinput-mouse --hold >/tmp/aopc-mouse.log 2>&1 &
MOUSE_PID=$!
sleep 4
MOUSE_DEV="$(sed -n 's/^ready //p' /tmp/aopc-mouse.log | head -1)"
[ -n "$MOUSE_DEV" ] || die "the virtual mouse did not come up: $(cat /tmp/aopc-mouse.log)"
ok "virtual mouse on $MOUSE_DEV"

cleanup() {
    adb_ shell "sendevent $KEYDEV 1 $KEY 0; sendevent $KEYDEV 0 0 0" >/dev/null 2>&1 || true
    adb_ shell "sendevent $KEYDEV 1 $PRECISION_KEY 0; sendevent $KEYDEV 0 0 0" >/dev/null 2>&1 || true
    kill "$MOUSE_PID" 2>/dev/null || true
    adb_ shell 'pkill -f uinput-mouse' >/dev/null 2>&1 || true
    restore_layout
}
trap cleanup EXIT

# --- the keyboard --------------------------------------------------------------
# The key has to travel through the real device, or the mapper never sees it.
KEYDEV="$(sh_ 'getevent -pl 2>/dev/null | grep -B1 "AT Translated Set 2 keyboard" \
    | grep -o "/dev/input/event[0-9]*" | head -1')"
[ -n "$KEYDEV" ] || die "no keyboard found on the device"
ok "keyboard $KEYDEV"

# --- arming the mapper ---------------------------------------------------------
# The app's own flow: the manager opens, the game's card is tapped, and the
# Launch button arms the mapper and starts the game. The service on its own
# cannot: the activity is what tells the engine which package it is armed
# for, and the game has to be the window the input dispatcher has the focus on.
info "launching $GAME through the app"
aopc_launch_game "$GAME_LABEL"

# The game has to be the window the INPUT DISPATCHER has the focus on, not only
# the one the window manager has it on: the mapper arms itself against the
# dispatcher's focus.
adb_ shell 'input tap 960 300' >/dev/null
sleep 3

ARMED=""
for _ in $(seq 1 20); do
    ARMED="$(adb_ logcat -d 2>/dev/null | grep -o "pkg=$GAME armed=true" | tail -1 || true)"
    [ -n "$ARMED" ] && break
    sleep 1
done
[ -n "$ARMED" ] || die "the mapper never armed for $GAME (last: ${ARMED:-nothing})"
ok "armed for $GAME"

# The engine has to know the precise aim, or the layout is refused whole and the
# test would measure a map that never had one. The engine says so when it is old.
if adb_ logcat -d 2>/dev/null | grep -q "bad key map for $GAME"; then
    die "the engine refused the layout: $(adb_ logcat -d 2>/dev/null | grep -o "bad key map for $GAME.*" | tail -1)
     The precise aim is not in the engine yet: swap the new libinputflinger.so first."
fi

# --- the events ----------------------------------------------------------------
# Every event is followed by a SYN_REPORT: the input core only hands events to the
# handlers on a flush, so an event without a SYN never reaches the framework.
move_mouse()    { adb_ shell "sendevent $MOUSE_DEV 2 0 $1; sendevent $MOUSE_DEV 0 0 0" >/dev/null 2>&1; sleep 0.5; }
press_key()    { adb_ shell "sendevent $KEYDEV 1 $1 1; sendevent $KEYDEV 0 0 0" >/dev/null 2>&1; sleep 0.4; }
release_key()  { adb_ shell "sendevent $KEYDEV 1 $1 0; sendevent $KEYDEV 0 0 0" >/dev/null 2>&1; sleep 0.4; }

# The look's touch, out of the framework's own dump: its position and the time the
# event was made. The mapper injects its own touches under the device id -3 (the
# framework's own virtual devices are -1 and -2), and the dump's recent queue
# carries the last of them.
look_touch() {
    sh_ 'dumpsys input' | python3 -c '
import re, sys
text = sys.stdin.read()
best = None
for line in text.splitlines():
    if "deviceId=-3" not in line:
        continue
    m = re.search(r"eventTime=([0-9]+)ns.*pointers=\[\d+: \((-?[0-9.]+), (-?[0-9.]+)\)\]", line)
    if m:
        best = (float(m.group(2)), float(m.group(3)), int(m.group(1)))
if best is not None:
    print(best[0], best[1], best[2])
'
}

# The touch, once it is newer than $1 (the time of the touch before it). An empty
# answer means the engine has not injected it yet, and the reading is taken again:
# a fixed sleep would be a guess, and a guess that loses the race reads a stale
# touch and measures nothing.
look_after() {
    local older="$1" out t
    for _ in $(seq 1 "$TRIES"); do
        out="$(look_touch)"
        if [ -n "$out" ]; then
            t="$(echo "$out" | awk '{print $3}')"
            if [ "$t" -gt "$older" ]; then
                echo "$out"
                return 0
            fi
        fi
        sleep 0.5
    done
    return 1
}

measure() {
    # $1 is "precision" or "plain". The look is engaged for the whole of it.
    #
    # The phase is atomic: the mouse is moved once, and the touch has to show it.
    # A move the framework drops before the mapper sees it leaves the touch where
    # it was, and the phase is tried again from the anchor -- so the two phases
    # are measured with the same number of moves, and the ratio is a ratio.
    local label="$1" attempt before after mark
    for attempt in $(seq 1 4); do
        mark="$(look_touch | awk '{print $3}')"
        mark="${mark:-0}"
        if [ "$label" = "precision" ]; then
            press_key "$PRECISION_KEY"
        fi
        press_key "$KEY"
        # The touch that goes down is the anchor: the look starts where it starts.
        if before="$(look_after "$mark")"; then
            move_mouse "$MOVE"
            if after="$(look_after "$(echo "$before" | awk '{print $3}')")"; then
                release_key "$KEY"
                if [ "$label" = "precision" ]; then
                    release_key "$PRECISION_KEY"
                fi
                echo "$before $after"
                return 0
            fi
        fi
        release_key "$KEY"
        if [ "$label" = "precision" ]; then
            release_key "$PRECISION_KEY"
        fi
        sleep 1
    done
    return 1
}

adb_ logcat -c
sleep 1

info "1. the look, with nothing held"
# The touch is a point: the look's anchor and where it went to, with the time
# of each event. The x ones are the ones that answer the question -- the look
# does not move on the y axis here.
MEASURED="$(measure plain)" || die "the engine never injected the look's touch"
read -r P1_BX P1_BY P1_BT P1_AX P1_AY P1_AT <<< "$MEASURED"
info "   the touch: ${P1_BX:-unknown},${P1_BY:-unknown} -> ${P1_AX:-unknown},${P1_AY:-unknown}"

info "2. the look, with the precise aim held"
MEASURED="$(measure precision)" || die "the engine never injected the look's touch"
read -r P2_BX P2_BY P2_BT P2_AX P2_AY P2_AT <<< "$MEASURED"
info "   the touch: ${P2_BX:-unknown},${P2_BY:-unknown} -> ${P2_AX:-unknown},${P2_AY:-unknown}"

python3 - "${P1_BX:-}" "${P1_AX:-}" "${P2_BX:-}" "${P2_AX:-}" <<'PY'
import sys

try:
    p1 = float(sys.argv[1]); p1a = float(sys.argv[2])
    p2 = float(sys.argv[3]); p2a = float(sys.argv[4])
except (IndexError, ValueError):
    print("  FAIL: the framework's dump did not carry the look's touch")
    sys.exit(1)

d1 = abs(p1a - p1)
d2 = abs(p2a - p2)
print("  the look moved %.1f px without the precise aim" % d1)
print("  the look moved %.1f px with it" % d2)
if d1 <= 0:
    print("  FAIL: the look did not move at all")
    sys.exit(1)
ratio = d2 / d1
print("  the ratio is %.2f" % ratio)
if 0.35 <= ratio <= 0.65:
    print("  PASS: the precise aim halved the look")
    sys.exit(0)
print("  FAIL: the precise aim did not halve the look")
sys.exit(1)
PY
[ $? -eq 0 ] || die "the precise aim did not halve the look"

ok "PASS"
