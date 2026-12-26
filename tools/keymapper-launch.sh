#!/usr/bin/env bash
# The key mapper's launch flow, shared by the device tests.
#
# The mapper arms itself against the INPUT DISPATCHER's focus, so the game has to be
# the window that has it -- and the only thing that arms the mapper is the app's own
# Launch button: the activity tells the engine which package it is armed for, and the
# service on its own does not.
#
# So the flow is the app's: open the manager, tap the game's card, tap Launch, and
# wait for the game to come up.
#
# The caller sources this file, and it has to have adb_() and sh_() defined and SERIAL
# set. The die() it uses is the caller's.

# The game's row is found by its name, so the flow does not depend on the order the
# games come in.
#
# aopc_tap_text <text> [last]
#
# An exact match wins over a substring one, and the first exact match is the default.
# The Launch button is the exception: the launch CARD is titled "Launch" and it comes
# first in the tree, so the first match is the card's title and tapping it does
# nothing -- the game never starts and the test dies at "the mapper never armed". The
# button is the last exact match, and "last" asks for it. A substring match is the
# last resort: the page says "Erase the game's data before the launch", and that is
# not the button.
aopc_tap_text() {
    local want="$1" which="${2:-first}"
    adb_ shell "uiautomator dump /sdcard/aopc-ui.xml >/dev/null 2>&1; cat /sdcard/aopc-ui.xml" 2>/dev/null \
        | tr -d '\r' > /tmp/aopc-ui.xml
    python3 - "$want" "$which" <<'PY'
import re, sys
want, which = sys.argv[1], sys.argv[2]
xml = open('/tmp/aopc-ui.xml').read()
exact, loose = [], []
for m in re.finditer(r'text="([^"]*)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
    text = m.group(1)
    point = ((int(m.group(2)) + int(m.group(4))) // 2,
             (int(m.group(3)) + int(m.group(5))) // 2)
    if text.strip().lower() == want.lower():
        exact.append(point)
    elif want.lower() in text.lower():
        loose.append(point)
found = exact or loose
if found:
    print(*(found[-1] if which == 'last' else found[0]))
PY
}

# Launches the game through the app, the way a player does.
aopc_launch_game() {
    local label="$1"
    adb_ shell 'am force-stop com.aopc.keymapper' >/dev/null 2>&1 || true
    adb_ logcat -c
    adb_ shell "am start -n com.aopc.keymapper/.MainActivity" >/dev/null
    sleep 5

    local X Y
    read -r X Y < <(aopc_tap_text "$label")
    [ -n "${X:-}" ] || die "the game '$label' is not in the app's list"
    adb_ shell "input tap $X $Y" >/dev/null
    sleep 4

    read -r X Y < <(aopc_tap_text "Launch" last)
    [ -n "${X:-}" ] || die "the game screen has no Launch button"
    adb_ shell "input tap $X $Y" >/dev/null
    sleep 12
}
