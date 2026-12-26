#!/usr/bin/env bash
# Check on a live device that a mouse's click on an app that cannot see the mouse
# is a tap on the screen, and that the mouse's movement is not.
#
# What is checked, and why each of it is a real check:
#
#   * The click becomes a tap. The port is a tablet, and an app that carries the
#     port's identity is told that it is on a tablet: the blindfold
#     (persist.aopc.input.<uid>.hide_input) keeps the mouse out of the app's
#     device list, so a click that arrives as a click is a click the app cannot
#     answer -- the player clicks the game's own button and the game does not
#     answer. The tap is injected under the port's own touch screen, so the app
#     sees a touch from the device it believes it has.
#
#   * The movement is not a tap. The mouse's movement is how the player looks
#     around, and a movement that arrives as a touch is a drag on the screen.
#
# The mouse is the one with relative axes and buttons. The touchpad is a
# different device with an absolute position, and its taps are the desktop's.
#
# The app has to be on the screen: the tap lands on the window under the
# pointer, and a window that is not there is not a window to tap.
#
# Usage:
#   ./tools/mouse-tap-test.sh [--serial SERIAL] [--package PKG] [--at X,Y]
#
#   --package PKG   the app that is blind to the mouse (default: CODM)
#   --at X,Y        where the pointer is put before the click (default: 1155,755,
#                   the ACCEPT button of the game's own terms screen)
set -euo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# The port is on wifi and its address comes from the AP's DHCP server, so it moves
# when the network changes: the candidate list lives in port-device.sh, which
# resolves the address that answers.
# shellcheck source=port-device.sh
. "$X86_ROOT/tools/port-device.sh"

SERIAL="${AOPC_ADB_SERIAL:-}"
PACKAGE="com.activision.callofduty.shooter"
AT_X=1155
AT_Y=755

info() { printf '  \033[0;36m%s\033[0m\n' "$*"; }
ok()   { printf '  \033[0;32m%s\033[0m\n' "$*"; }
warn() { printf '  \033[0;33m%s\033[0m\n' "$*" >&2; }
die()  { printf 'mouse-tap-test: %s\n' "$*" >&2; exit 1; }

while [ $# -gt 0 ]; do
    case "$1" in
        --serial)  SERIAL="${2:?--serial needs a value}"; shift 2 ;;
        --package) PACKAGE="${2:?--package needs a value}"; shift 2 ;;
        --at)      AT="${2:?--at needs a value}"; shift 2 ;;
        --x)       AT_X="${2:?--x needs a value}"; shift 2 ;;
        --y)       AT_Y="${2:?--y needs a value}"; shift 2 ;;
        -h|--help) sed -n '2,28p' "$0"; exit 0 ;;
        *) die "unknown argument: $1" ;;
    esac
done

if [ -z "$SERIAL" ]; then
    SERIAL="$(port_serial)"
fi

# --at is "X,Y"; --x and --y are the same thing one number at a time.
if [ -n "${AT:-}" ]; then
    AT_X="${AT%%,*}"
    AT_Y="${AT##*,}"
fi

adb_() { adb -s "$SERIAL" "$@"; }
sh_()  { adb_ shell "$@" 2>/dev/null | tr -d '\r'; }

adb_ wait-for-device >/dev/null
adb_ shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' | rg -q '^1$' \
    || die "the device is not up"
ok "device $SERIAL"

# --- the app, and whether it is blind to the mouse --------------------------------
UID_LINE="$(sh_ "cmd package list packages -U $PACKAGE")"
APP_UID="$(printf '%s' "$UID_LINE" | rg -o 'uid:[0-9]+' | head -1 | cut -d: -f2)"
[ -n "$APP_UID" ] || die "the package $PACKAGE is not installed"
info "package $PACKAGE uid $APP_UID"

# The switch is persist.aopc.input.<uid>.hide_input, and it is the only name
# the port reads: the rename is measured on the port (the dispatcher's own
# log line names the app it made a tap for), so the old name is dead here.
BLINDFOLD="$(sh_ "getprop persist.aopc.input.$APP_UID.hide_input")"
if [ "$BLINDFOLD" != "1" ]; then
    die "the app is not blind to the mouse (persist.aopc.input.$APP_UID.hide_input=$BLINDFOLD):
     without the blindfold the click is a click, and there is nothing to check.
     Set it with: tools/aopc-input-mask.sh $PACKAGE on"
fi
ok "the app is blind to the mouse"

# --- the mouse --------------------------------------------------------------------
# The one with relative axes, buttons, and no absolute position: the touchpad has
# an absolute position and its taps are the desktop's.
MOUSE_DEV="$(sh_ 'for d in /dev/input/event*; do
    i=$(getevent -pl "$d" 2>/dev/null)
    case "$i" in *BTN_MOUSE*) ;; *) continue ;; esac
    case "$i" in *REL_X*) ;; *) continue ;; esac
    case "$i" in *ABS_X*) continue ;; esac
    echo "$d"; break
done')"
[ -n "$MOUSE_DEV" ] || die "no mouse with relative axes and buttons was found"

# The name of that device, and the id the framework gave it.
mouse_device_id() {
    sh_ "dumpsys input | grep -F 'Device ' | grep -F '$MOUSE_NAME'" \
        | sed -n -E 's/^ *Device ([0-9]*):.*/\1/p' | head -1
}

MOUSE_NAME="$(sh_ "getevent -pl $MOUSE_DEV" | sed -n -E 's/^ *name: *\\?"(.*)\\?"$/\1/p' | head -1)"
[ -n "$MOUSE_NAME" ] || die "the mouse $MOUSE_DEV has no name"
DEVICE_ID="$(mouse_device_id)"
[ -n "$DEVICE_ID" ] || die "the framework does not know the mouse $MOUSE_NAME"
ok "mouse $MOUSE_DEV ($MOUSE_NAME, device $DEVICE_ID)"

# --- the pointer ------------------------------------------------------------------
# The pointer of THIS device.  Two mice can be on the port at once -- the
# laptop's own touchpad interface and a USB mouse -- and the first MOUSE
# pointer in the dump belongs to whichever device the framework lists first,
# which is not necessarily the one this script drives.  Reading the wrong
# pointer moves the right mouse by the wrong delta and clicks the wrong
# place, so the pointer is read from THIS device's own block.
#
# The block is keyed by the device's id in the framework, and the id is found
# by the device's name: the event node's name and the framework's name are
# the same string.  The tool type is what tells the mouse's pointer from the
# touchpad's: the mouse's is a MOUSE and the touchpad's is a FINGER, and the
# touchpad is a different device with an absolute position of its own.
pointer_pos() {
    sh_ "dumpsys input | grep -m1 'DeviceId($DEVICE_ID):'" \
        | grep -oE "Pointer\(id=0, MOUSE\) at \([0-9.]+, [0-9.]+\)" \
        | sed -E 's/.*at \(([0-9.]+), ([0-9.]+)\)/\1 \2/' \
        | awk '{printf "%d %d\n", int($1+0.5), int($2+0.5)}'
}

move_to() {
    local tx=$1 ty=$2 cx cy dx dy
    # The pointer is only in the dispatcher's record once it has moved: a framework
    # that was restarted has no pointer yet, and the first move is what puts it
    # there. So the first move is a nudge, and the place is read after it.
    if [ -z "$(pointer_pos)" ]; then
        sh_ "sendevent $MOUSE_DEV 2 0 1; sendevent $MOUSE_DEV 2 1 1; sendevent $MOUSE_DEV 0 0 0" >/dev/null
        sleep 0.35
    fi
    for _ in $(seq 1 20); do
        read -r cx cy <<<"$(pointer_pos)"
        [ -n "$cx" ] || die "the pointer's place is not in the dispatcher's record"
        dx=$(( tx - cx ))
        dy=$(( ty - cy ))
        if [ "$dx" -lt -2 ] || [ "$dx" -gt 2 ] || [ "$dy" -lt -2 ] || [ "$dy" -gt 2 ]; then
            sh_ "sendevent $MOUSE_DEV 2 0 $dx; sendevent $MOUSE_DEV 2 1 $dy; sendevent $MOUSE_DEV 0 0 0" >/dev/null
            sleep 0.35
        else
            break
        fi
    done
    read -r cx cy <<<"$(pointer_pos)"
    info "the pointer is at $cx,$cy (asked for $tx,$ty)"
}

# The movement is the first half of the check: it has to move the pointer and it
# must not leave a touch behind.
info "moving the pointer"
move_to "$AT_X" "$AT_Y"

info "clicking"
sh_ "sendevent $MOUSE_DEV 1 272 1; sendevent $MOUSE_DEV 0 0 0" >/dev/null
sleep 0.3
sh_ "sendevent $MOUSE_DEV 1 272 0; sendevent $MOUSE_DEV 0 0 0" >/dev/null
sleep 1

# --- the record --------------------------------------------------------------------
# The rule's own line comes first: the dispatcher prints it when the tap is
# injected, and it names the app the tap was made for.  It is the record of
# the rule itself, and it is not lost to a busy queue.
#
# The recent queue is the second signal, and it holds ten events: a second
# mouse on the port fills it with its own hovering, which pushes the tap out
# of it.  So the queue alone cannot answer the question.
TAP_LINE="$(adb_ logcat -d -t 400 2>/dev/null | grep -F 'is a tap at' | grep -F "$PACKAGE" | tail -1 || true)"
if [ -n "$TAP_LINE" ]; then
    ok "the rule's own line: ${TAP_LINE#*InputDispatcher: }"
fi

adb_ shell dumpsys input > /tmp/aopc-input-dump.txt 2>/dev/null
RECENT="$(sed -n '/RecentQueue/,$p' /tmp/aopc-input-dump.txt | rg -o 'MotionEvent\(deviceId=[^)]*\)' | tail -12)"
printf '%s\n' "$RECENT" | sed 's/^/    /'

TAPS="$(printf '%s\n' "$RECENT" | rg -c 'source=TOUCHSCREEN' || true)"
MOUSE_EVENTS="$(printf '%s\n' "$RECENT" | rg -c 'source=MOUSE' || true)"
MOVES="$(printf '%s\n' "$RECENT" | rg -c 'source=TOUCHSCREEN.*action=MOVE' || true)"
TAPS="${TAPS:-0}"
MOUSE_EVENTS="${MOUSE_EVENTS:-0}"
MOVES="${MOVES:-0}"

echo
if [ "$TAPS" -lt 2 ] && [ -z "$TAP_LINE" ]; then
    printf '  FAIL: the click did not become a tap (no touch was dispatched,\n'
    printf '         and the rule did not say it made one)\n'
    exit 1
fi
ok "the click became a tap"

if [ "$MOVES" -ne 0 ]; then
    printf '  FAIL: the movement of the mouse became a touch -- a movement that\n'
    printf '         arrives as a touch is a drag on the screen\n'
    exit 1
fi
ok "the movement stayed a movement"

if [ "$MOUSE_EVENTS" -eq 0 ]; then
    warn "the record holds no mouse event at all: the click was swallowed whole"
fi

ok "PASS"
