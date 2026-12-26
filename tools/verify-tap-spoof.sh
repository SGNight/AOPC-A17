#!/usr/bin/env bash
# verify-tap-spoof.sh -- the tap follows the spoof list, end to end on the device.
#
# The claim under test: turning the spoof ON for a game, from the key mapper,
# makes that game blind to the mouse -- so a click on it is a tap, and not a
# click the game cannot answer.
#
# What is checked, and why each of it is a real check:
#
#   * The switch in the key mapper is turned by TAPPING it. The switch is
#     what the player uses, so the check uses it too: a switch that is
#     written by a script is not the same thing as a switch the player turns.
#
#   * The round trip. The switch goes OFF and then ON again. A switch that is
#     already on proves nothing: the blindfold may have been there since the
#     last boot, published by the daemon's own start-up, and the test would
#     pass without the key mapper's write ever being made.  So the blindfold
#     has to be taken away with the switch and land again with it -- and
#     both halves are the key mapper's own write and the daemon's answer.
#
#   * The click becomes a tap. The dispatcher's own line says it -- "the click
#     on <pkg> is a tap at (...)" -- and it names the app the tap was made
#     for.  The rule is the port's own (frameworks/native's InputDispatcher),
#     and it fires only for a window under the pointer that belongs to an app
#     that is blind to the mouse.
#
#   * The click stays a click with the switch OFF.  This is the half that
#     makes the first half mean anything: the same click, the same place and
#     the same game, and the tap is not there.  Without it a pass would only
#     say that the tap can happen.
#
# Usage:
#   ./tools/verify-tap-spoof.sh [--serial SERIAL] [--package PKG] [--at X,Y]
#
#   --package PKG   the game to turn the spoof on for (default: com.rovio.baba)
#   --at X,Y        where the pointer is put before the click (default: 960,620)
#
# The switch is turned off and on, and the game is started again: this changes
# what the port is running.  The switch is left ON at the end -- that is the
# state the player asked for.
set -uo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# The port is on wifi and its address comes from the AP's DHCP server, so it
# moves when the network changes: the candidate list lives in port-device.sh.
# shellcheck source=port-device.sh
. "$X86_ROOT/tools/port-device.sh"

SERIAL="${AOPC_ADB_SERIAL:-}"
PACKAGE="com.rovio.baba"
AT_X=960
AT_Y=620

info() { printf '  \033[0;36m%s\033[0m\n' "$*"; }
ok()   { printf '  \033[0;32m%s\033[0m\n' "$*"; }
warn() { printf '  \033[0;33m%s\033[0m\n' "$*" >&2; }
die()  { printf 'verify-tap-spoof: %s\n' "$*" >&2; exit 1; }

while [ $# -gt 0 ]; do
    case "$1" in
        --serial)  SERIAL="${2:?--serial needs a value}"; shift 2 ;;
        --package) PACKAGE="${2:?--package needs a value}"; shift 2 ;;
        --at)      AT="${2:?--at needs a value}"; shift 2 ;;
        -h|--help) sed -n '2,40p' "$0"; exit 0 ;;
        *) die "unknown argument: $1" ;;
    esac
done

# --at is "X,Y".
if [ -n "${AT:-}" ]; then
    AT_X="${AT%%,*}"
    AT_Y="${AT##*,}"
fi

if [ -z "$SERIAL" ]; then
    port_connect || die "the port is not reachable"
    SERIAL="$PORT_SERIAL"
fi
export ADB_SERIAL="$SERIAL"

adb_() { adb -s "$SERIAL" "$@"; }
sh_()  { adb_ shell "$@" 2>/dev/null | tr -d '\r'; }

adb_ wait-for-device >/dev/null
ok "port $SERIAL"

# --- the game, and its uid --------------------------------------------------------
UID_LINE="$(sh_ "cmd package list packages -U $PACKAGE")"
APP_UID="$(printf '%s' "$UID_LINE" | grep -o 'uid:[0-9]*' | head -1 | cut -d: -f2)"
[ -n "$APP_UID" ] || die "the package $PACKAGE is not installed"
info "game $PACKAGE, uid $APP_UID"

BLINDFOLD_PROP="persist.aopc.input.$APP_UID.hide_input"
info "$BLINDFOLD_PROP = $(sh_ "getprop $BLINDFOLD_PROP") before"

# The game's own launcher entry: the game is started directly, because the
# key mapper's own Launch button is not always there -- a game with no
# mapping of its own is offered "Add Keymapping" instead, and tapping that
# would map the game instead of starting it.
LAUNCH_ACTIVITY="$(sh_ "cmd package resolve-activity --brief $PACKAGE" | tail -1)"
case "$LAUNCH_ACTIVITY" in
    */*) ;;
    *) die "the game $PACKAGE has no launcher entry: $LAUNCH_ACTIVITY" ;;
esac
info "the game's launcher entry: $LAUNCH_ACTIVITY"

# --- the switch, in the key mapper ------------------------------------------------
#
# The game's own page has the switch, and it is the page the player uses.
#
# The page is NOT exported (AndroidManifest.xml: exported="false"), so the
# shell cannot start it: it takes root, and the root shell is the port's own
# ("su 0").
aopc_dump_ui() {
    adb_ shell "uiautomator dump /sdcard/aopc-ui.xml >/dev/null 2>&1; cat /sdcard/aopc-ui.xml" \
        2>/dev/null | tr -d '\r' > /tmp/aopc-ui.xml
    [ -s /tmp/aopc-ui.xml ] || die "the page's accessibility dump came back empty"
}

# The identity switch: where it is, and whether it is on.
#
# The page has three switches, and only one of them is the identity's. It is
# the one in the same row as the label, so the switch is found by the ROW and
# not by its own place on the screen: the fullscreen switch and the
# clean-data switch are on other rows.
#
# The output is "X Y checked": the centre of the switch, and 1 when it is on.
aopc_identity_switch() {
    python3 - <<'PY'
import re
label = "enable/disable aopc-spoof"
xml = open('/tmp/aopc-ui.xml', encoding='utf-8', errors='replace').read()

nodes = []
for m in re.finditer(r'<node[^>]*>', xml):
    tag = m.group(0)
    def attr(name):
        a = re.search(name + r'="([^"]*)"', tag)
        return a.group(1) if a else ''
    b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', tag)
    if not b:
        continue
    x1, y1, x2, y2 = (int(v) for v in b.groups())
    nodes.append({
        'text': attr('text'), 'class': attr('class'),
        'checked': attr('checked'), 'checkable': attr('checkable'),
        'x1': x1, 'y1': y1, 'x2': x2, 'y2': y2,
    })

row = [n for n in nodes if label in n['text'].lower()]
if not row:
    print("")
    raise SystemExit(0)
text = row[0]

# The switch of that row: a checkable node whose line crosses the label's
# own line, and which is to the right of the label.
#
# The line is compared by OVERLAP and not by the middle: the row holds the
# label and a hint under it in a column, and the switch is centred against
# that whole column, so its middle sits between the two texts and not on the
# label's middle.  An overlap test says what the row really is.
#
# A checkable node is one that carries checkable="true": the class of a
# Compose switch is not the same on every version of the framework, but a
# switch is always checkable.
best = None
for n in nodes:
    if n['checkable'] != 'true' and 'switch' not in n['class'].lower():
        continue
    overlap = min(n['y2'], text['y2']) - max(n['y1'], text['y1'])
    if overlap < max(8, (text['y2'] - text['y1']) // 3):
        continue
    if n['x1'] < text['x2']:
        continue
    if best is None or n['x1'] < best['x1']:
        best = n
if best is None:
    print("")
    raise SystemExit(0)
print((best['x1'] + best['x2']) // 2, (best['y1'] + best['y2']) // 2,
      '1' if best['checked'] == 'true' else '0')
PY
}

# Opens the game's page and reads the switch.
open_switch() {
    adb_ shell "su 0 am force-stop com.aopc.keymapper" >/dev/null 2>&1 || true
    adb_ shell "su 0 am start -n com.aopc.keymapper/.GameActivity --es pkg $PACKAGE" >/dev/null
    sleep 5

    # The port can be LOCKED, and the lock screen is drawn in the stock
    # shade's own window (the port's patch 0014 puts the keyguard there), so
    # a locked port answers every accessibility dump with the SHADE and the
    # switch is not in it.  The keyguard is dismissed, and the page is
    # waited for: the dump has to be of the game's page and not of whatever
    # is in front of it.
    adb_ shell "wm dismiss-keyguard" >/dev/null 2>&1 || true
    for _ in $(seq 1 20); do
        front="$(sh_ 'dumpsys window | grep -m1 mCurrentFocus')"
        case "$front" in
            *com.aopc.keymapper*) break ;;
        esac
        sleep 1
    done
    case "${front:-}" in
        *com.aopc.keymapper*) ;;
        *) die "the key mapper's page is not in front: ${front:-<none>}" ;;
    esac

    aopc_dump_ui
    read -r SW_X SW_Y SW_ON < <(aopc_identity_switch)
    [ -n "${SW_X:-}" ] || die "the game's page has no identity switch"
    info "the identity switch is at $SW_X,$SW_Y (on: ${SW_ON:-?})"
}

# Turns the switch and waits for the blindfold to follow.
#
# The blindfold is published by the daemon when the list is written, and the
# write goes through the daemon's own socket, so it is there a moment after
# the switch.  $1 is the state the switch is put into, $2 is the state the
# blindfold has to reach.
switch_to() {   # $1 = on|off, $2 = the blindfold's wanted value
    # The switch reads 1 or 0 and the words are on and off, so the two are
    # translated: a comparison of "1" with "on" fails for the right switch.
    local want=1
    [ "$1" = "off" ] && want=0

    open_switch
    if [ "${SW_ON:-0}" = "$want" ]; then
        ok "the switch is already $1"
    else
        info "turning the switch $1"
        adb_ shell "input tap $SW_X $SW_Y" >/dev/null
        sleep 4
        aopc_dump_ui
        read -r SW_X SW_Y SW_ON < <(aopc_identity_switch)
        [ "${SW_ON:-0}" = "$want" ] || die "the switch did not turn $1: it still reads $SW_ON"
        ok "the switch is $1"
    fi

    # The blindfold has to follow the switch.
    wanted="$2"
    for _ in $(seq 1 25); do
        value="$(sh_ "getprop $BLINDFOLD_PROP")"
        if [ "$value" = "$wanted" ]; then
            ok "$BLINDFOLD_PROP = $value"
            return 0
        fi
        sleep 1
    done
    printf '  FAIL: %s is %s and should be %s\n' "$BLINDFOLD_PROP" "${value:-<unset>}" "$wanted"
    exit 1
}

# --- the mouse -------------------------------------------------------------------
#
# The mouse is the one with relative axes and buttons: the touchpad has an
# absolute position and its taps are the desktop's.
MOUSE_DEV="$(sh_ 'for d in /dev/input/event*; do
    i=$(getevent -pl "$d" 2>/dev/null)
    case "$i" in *BTN_MOUSE*) ;; *) continue ;; esac
    case "$i" in *REL_X*) ;; *) continue ;; esac
    case "$i" in *ABS_X*) continue ;; esac
    echo "$d"; break
done')"
[ -n "$MOUSE_DEV" ] || die "no mouse with relative axes and buttons was found"
MOUSE_NAME="$(sh_ "getevent -pl $MOUSE_DEV" | sed -n -E 's/^ *name: *\\?"(.*)\\?"$/\1/p' | head -1)"
DEVICE_ID="$(sh_ "dumpsys input | grep -F 'Device ' | grep -F '$MOUSE_NAME'" \
    | sed -n -E 's/^ *Device ([0-9]*):.*/\1/p' | head -1)"
[ -n "$DEVICE_ID" ] || die "the framework does not know the mouse $MOUSE_NAME"
info "mouse $MOUSE_DEV ($MOUSE_NAME, device $DEVICE_ID)"

# The pointer's place is read from the dispatcher's own record for THIS
# device, so the right mouse is moved to the right place.
pointer_pos() {
    sh_ "dumpsys input | grep -m1 'DeviceId($DEVICE_ID):'" \
        | grep -oE "Pointer\(id=0, MOUSE\) at \([0-9.]+, [0-9.]+\)" \
        | sed -E 's/.*at \(([0-9.]+), ([0-9.]+)\)/\1 \2/' \
        | awk '{printf "%d %d\n", int($1+0.5), int($2+0.5)}'
}

move_to() {
    local tx=$1 ty=$2 cx cy dx dy
    # The pointer is only in the dispatcher's record once it has moved: a
    # framework that was restarted has no pointer yet, and the first move is
    # what puts it there.  So the first move is a nudge.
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

# The game, in front, with the pointer over it.
start_game() {
    adb_ shell "su 0 am force-stop $PACKAGE" >/dev/null 2>&1 || true
    sleep 2
    adb_ shell "su 0 am start -n $LAUNCH_ACTIVITY" >/dev/null
    sleep 14

    # The port can be locked, and the lock screen is drawn in the stock
    # shade's window, so a locked port puts the shade in front of the game
    # and the click would land on the lock screen.
    adb_ shell "wm dismiss-keyguard" >/dev/null 2>&1 || true
    for _ in $(seq 1 20); do
        front="$(sh_ 'dumpsys window | grep -m1 mCurrentFocus')"
        case "$front" in
            *"$PACKAGE"*) break ;;
        esac
        sleep 1
    done
    case "${front:-}" in
        *"$PACKAGE"*) ;;
        *) die "the game is not in front: ${front:-<none>}" ;;
    esac
    info "the game is in front"
    move_to "$AT_X" "$AT_Y"
}

# The click, and the dispatcher's own answer.
#
# The answer is WAITED for, not read once: the dispatcher prints the line
# when the tap is injected, and that is a moment after the click, so a
# single read a fixed time later can miss it.
#
# The button is released before the click as well: a press that was never
# released (an interrupted run, a killed script) leaves the mouse looking
# pressed, and the next "click" is then the second half of a press that
# started before, which is not a click at all.
click_and_read() {
    adb_ logcat -c >/dev/null 2>&1 || true
    sh_ "sendevent $MOUSE_DEV 1 272 0; sendevent $MOUSE_DEV 0 0 0" >/dev/null
    sleep 0.2
    sh_ "sendevent $MOUSE_DEV 1 272 1; sendevent $MOUSE_DEV 0 0 0" >/dev/null
    sleep 0.3
    sh_ "sendevent $MOUSE_DEV 1 272 0; sendevent $MOUSE_DEV 0 0 0" >/dev/null

    local line="" i
    for i in $(seq 1 15); do
        sleep 1
        # The port logs every adb command it is asked to run, so the search's
        # own command comes back in the log: the lines that say "adbd" are
        # left out.
        line="$(adb_ logcat -d 2>/dev/null \
            | grep -F 'is a tap at' | grep -v adbd | grep -F "$PACKAGE" | tail -1 || true)"
        [ -n "$line" ] && break
    done
    printf '%s' "$line"
}

# --- the round trip --------------------------------------------------------------
echo
info "the switch OFF: the blindfold has to be taken away"
switch_to off 0

echo
info "the switch ON: the blindfold has to land"
switch_to on 1

# The daemon's own line says it too: "published the blindfolds: N package(s)
# are blind to the mouse".
daemon_line="$(sh_ "su 0 sh -c 'logcat -d -t 3000 | grep -F \"are blind to the mouse\" | grep -v adbd | tail -1'")"
[ -n "$daemon_line" ] && info "the daemon: ${daemon_line#*aopc_control: }"

# --- the click that stays a click ------------------------------------------------
echo
info "the switch is off again, and the game is started again"
switch_to off 0
start_game

echo
info "clicking with the switch OFF: this must stay a click"
if [ -n "$(click_and_read)" ]; then
    printf '  FAIL: the click became a tap even though the game is not blind to the mouse\n'
    exit 1
fi
ok "the click stayed a click"

# --- the click that becomes a tap ------------------------------------------------
echo
info "the switch ON, and the game is started again"
switch_to on 1
start_game

echo
info "clicking with the switch ON: this must be a tap"
TAP_LINE="$(click_and_read)"
if [ -z "$TAP_LINE" ]; then
    printf '  FAIL: the click did not become a tap: the dispatcher printed no line\n'
    printf '         naming %s\n' "$PACKAGE"
    exit 1
fi
ok "the rule's own line: ${TAP_LINE#*InputDispatcher: }"

echo
ok "PASS: the tap follows the spoof list"
