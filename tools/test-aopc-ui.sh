#!/usr/bin/env bash
# UI test for the AOPC-UI taskbar: the navigation cluster, the app drawer, the
# recents button, the notification bell and the sound button.
#
# It drives the running device over adb, the way a person would, and asserts on
# what the system reports afterwards. A button that does nothing shows up as a
# failed check instead of a shrug.
#
#   tools/test-aopc-ui.sh [serial]
#
# With no serial, the only device in `adb devices` is used. Exit status is 0
# when every check passed.
#
# What is checked:
#   * the taskbar exposes its buttons (by Compose test tag, which the panel
#     publishes as a resource id)
#   * back, home and recents move the focus where they should
#   * the app drawer opens and closes again
#   * the bell opens the Action Center, the sound button opens the volume panel
#   * the screen actually changes when something is supposed to open
#   * the taskbar hides for a fullscreen app, the Win key brings it back with
#     the app drawer, there is no bottom-edge reveal, and the lock screen shows
#     no taskbar
#   * the Action Center is taken down when the screen locks, and every tile it shows
#     is one the device can actually do
#   * the display is not kept awake while plugged in, and the seed script that
#     clears the setting still does
#   * the lock screen is unlocked by Enter or by a swipe out of the band at the
#     bottom of the screen, and by nothing else
#   * the stock top bar switch in the drawer's settings panel creates and takes
#     away the stock window, and is written down when it is flipped
#
# It needs no build: it talks to whatever is running on the device.

set -u -o pipefail

SERIAL="${1:-}"
PASS=0
FAIL=0

# The tree this script belongs to, so that the seed script can be found no
# matter where the script is run from.
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(dirname "$SCRIPT_DIR")"

if [[ -z "$SERIAL" ]]; then
    # The first device in "device" state; anything else means we cannot test.
    SERIAL="$(adb devices | awk 'NR>1 && $2=="device" {print $1; exit}')"
    [[ -n "$SERIAL" ]] || { echo "no device in 'device' state" >&2; exit 2; }
fi

adb_() { adb -s "$SERIAL" "$@"; }
say()  { printf '\n== %s\n' "$*"; }
ok()   { PASS=$((PASS + 1)); printf '  PASS  %s\n' "$*"; }
bad()  { FAIL=$((FAIL + 1)); printf '  FAIL  %s\n' "$*"; }
skip() { printf '  SKIP  %s\n' "$*"; }

# --- keep the device awake, and put it back afterwards -----------------------
# This script talks to the device for a few minutes. A short screen-off timeout
# would put it to sleep mid-run -- and the taskbar is hidden for as long as the
# keyguard is up, so every "the taskbar is showing" check would fail for the
# wrong reason. The timeout and the stay-awake setting are remembered and put
# back on the way out, including when the script is interrupted.
SAVED_TIMEOUT=""
SAVED_STAY_ON=""

restore_device() {
    if [[ -n "$SAVED_TIMEOUT" ]]; then
        adb_ shell settings put system screen_off_timeout "$SAVED_TIMEOUT" >/dev/null 2>&1
    fi
    if [[ -n "$SAVED_STAY_ON" ]]; then
        if [[ "$SAVED_STAY_ON" == "null" ]]; then
            adb_ shell settings delete global stay_on_while_plugged_in >/dev/null 2>&1
        else
            adb_ shell settings put global stay_on_while_plugged_in "$SAVED_STAY_ON" >/dev/null 2>&1
        fi
    fi
    if [[ -n "$SAVED_DENSITY" ]]; then
        if [[ -n "$SAVED_DENSITY_OVERRIDE" ]]; then
            adb_ shell wm density "$SAVED_DENSITY" >/dev/null 2>&1
        else
            adb_ shell wm density reset >/dev/null 2>&1
        fi
    fi
}
trap restore_device EXIT

SAVED_TIMEOUT="$(adb_ shell settings get system screen_off_timeout 2>/dev/null | tr -d '\r')"
SAVED_STAY_ON="$(adb_ shell settings get global stay_on_while_plugged_in 2>/dev/null | tr -d '\r')"

# The display density, and whether it was overridden. The density check below
# changes it, and a density change restarts every app on the device, so the old
# value has to come back whatever happens -- including when this script is
# interrupted half way through.
SAVED_DENSITY=""
SAVED_DENSITY_OVERRIDE=""
saved_density="$(adb_ shell wm density 2>/dev/null | tr -d '\r')"
if [[ "$saved_density" =~ Override\ density:\ ([0-9]+) ]]; then
    SAVED_DENSITY="${BASH_REMATCH[1]}"
    SAVED_DENSITY_OVERRIDE=1
elif [[ "$saved_density" =~ density:\ ([0-9]+) ]]; then
    SAVED_DENSITY="${BASH_REMATCH[1]}"
fi

adb_ shell settings put system screen_off_timeout 600000 >/dev/null 2>&1
adb_ shell settings put global stay_on_while_plugged_in 0 >/dev/null 2>&1

# The window that has the input focus, as a bare window name ("launcher3",
# "BoringdroidOverview", "NotificationShade", ...).
focus() {
    adb_ shell dumpsys window 2>/dev/null \
        | grep -m1 'mCurrentFocus' | sed 's/.* u0 //; s/}.*//; s#/.*##'
}

# The focused window's package, for the checks that only care who is in front.
focus_pkg() {
    adb_ shell dumpsys window 2>/dev/null \
        | grep -m1 'mCurrentFocus' \
        | sed 's/.* u0 //; s/[{}].*//; s#/.*##'
}

# Hash of the screen, to tell "something opened" from "nothing happened".
screen_hash() {
    adb_ exec-out screencap -p 2>/dev/null | sha256sum | cut -d' ' -f1
}

# Centre of the Compose node with this test tag, as "x y" -- empty when the
# node is not on screen.
tag_center() {
    local tag="$1" xml="/tmp/aopc-ui-test.xml"
    adb_ shell uiautomator dump --windows /sdcard/aopc-ui-test.xml >/dev/null 2>&1
    adb_ shell cat /sdcard/aopc-ui-test.xml > "$xml" 2>/dev/null
    python3 - "$tag" "$xml" <<'PY'
import re, sys
tag, path = sys.argv[1], sys.argv[2]
try:
    xml = open(path, errors="ignore").read()
except OSError:
    sys.exit(0)
for m in re.finditer(r'<node[^>]*>', xml):
    node = m.group(0)
    rid = re.search(r'resource-id="([^"]*)"', node)
    # Compose publishes the test tag as "<package>:id/<tag>".
    if not rid or rid.group(1).split('/')[-1] != tag:
        continue
    b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node)
    if not b:
        continue
    x1, y1, x2, y2 = map(int, b.groups())
    print((x1 + x2) // 2, (y1 + y2) // 2)
    break
PY
}

# Does the current accessibility dump contain this string?
dump_has() {
    adb_ shell uiautomator dump --windows /sdcard/aopc-ui-test.xml >/dev/null 2>&1
    adb_ shell cat /sdcard/aopc-ui-test.xml 2>/dev/null | grep -q -- "$1"
}

# The quick-settings tiles that are on screen but DISABLED, one tag per line.
#
# A shortcut the device has no tile for is published as "unavailable" and the
# panel draws it dimmed and disabled: enabled=false in the accessibility tree.
# The grid must not show one -- the tap does nothing, and the catalogue is
# advertising a shortcut that cannot work. Empty when every tile is live.
disabled_tiles() {
    local xml="/tmp/aopc-ui-test.xml"
    adb_ shell uiautomator dump --windows /sdcard/aopc-ui-test.xml >/dev/null 2>&1
    adb_ shell cat /sdcard/aopc-ui-test.xml > "$xml" 2>/dev/null
    python3 - "$xml" <<'PY'
import re, sys
path = sys.argv[1]
try:
    xml = open(path, errors="ignore").read()
except OSError:
    sys.exit(0)
for m in re.finditer(r"<node[^>]*>", xml):
    node = m.group(0)
    rid = re.search(r'resource-id="([^"]*)"', node)
    if not rid:
        continue
    tag = rid.group(1).split("/")[-1]
    if not tag.startswith("qs_") or tag in ("qs_edit_button", "qs_brightness_slider"):
        continue
    en = re.search(r'enabled="([^"]*)"', node)
    if en and en.group(1) == "false":
        print(tag)
PY
}

# Tap the node with this test tag. Returns non-zero when the node is not there.
tap_tag() {
    local tag="$1" pos
    pos="$(tag_center "$tag")"
    [[ -n "$pos" ]] || return 1
    # shellcheck disable=SC2086
    adb_ shell input tap $pos
    sleep "${TAP_SETTLE:-2}"
    return 0
}

# The bounds of the Compose node with this test tag, as "x1 y1 x2 y2" -- empty
# when the node is not on screen.
tag_bounds() {
    local tag="$1" xml="/tmp/aopc-ui-test.xml"
    adb_ shell uiautomator dump --windows /sdcard/aopc-ui-test.xml >/dev/null 2>&1
    adb_ shell cat /sdcard/aopc-ui-test.xml > "$xml" 2>/dev/null
    python3 - "$tag" "$xml" <<'PY'
import re, sys
tag, path = sys.argv[1], sys.argv[2]
try:
    xml = open(path, errors="ignore").read()
except OSError:
    sys.exit(0)
for m in re.finditer(r'<node[^>]*>', xml):
    node = m.group(0)
    rid = re.search(r'resource-id="([^"]*)"', node)
    if not rid or rid.group(1).split('/')[-1] != tag:
        continue
    b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node)
    if not b:
        continue
    print(' '.join(b.groups()))
    break
PY
}

# Drag the node with this test tag to its left edge: a slider dragged to the
# bottom. Returns non-zero when the node is not there.
drag_to_left() {
    local tag="$1" bounds x1 y1 x2 y2
    bounds="$(tag_bounds "$tag")"
    [[ -n "$bounds" ]] || return 1
    read -r x1 y1 x2 y2 <<< "$bounds"
    adb_ shell input swipe "$x2" "$y1" "$x1" "$y2" 400
    sleep "${TAP_SETTLE:-2}"
    return 0
}

# --- taskbar helpers ---------------------------------------------------------

# The taskbar window's view visibility: "0x0" when it is on screen, "0x4" when
# it is hidden. Empty when there is no taskbar window at all.
#
# The title is matched loosely so the helper works both before and after the
# window is renamed from "BoringdroidTaskbar" to "AOPCTaskbar" -- and it is
# anchored on the closing brace so the reveal-edge windows, whose titles end
# in "TaskbarSwipeEdge" and "TaskbarRevealEdge", are not mistaken for it.
taskbar_visibility() {
    adb_ shell dumpsys window windows 2>/dev/null \
        | grep -A 24 -m1 -E 'Window\{[0-9a-f]+ u0 [A-Za-z]*Taskbar\}:' \
        | grep -m1 -o 'mViewVisibility=0x[0-9]' \
        | grep -o '0x[0-9]'
}

# The taskbar window's height in pixels, from its frame.
taskbar_height() {
    local frame
    frame="$(adb_ shell dumpsys window windows 2>/dev/null \
        | grep -A 24 -m1 -E 'Window\{[0-9a-f]+ u0 [A-Za-z]*Taskbar\}:' \
        | grep -m1 -o 'frame=\[[0-9,]*\]\[[0-9,]*\]' \
        | grep -o '[0-9,]*' | tr ',' ' ')"
    [[ -n "$frame" ]] || { echo 0; return; }
    # shellcheck disable=SC2086
    set -- $frame
    echo $(( $4 - $2 ))
}

# Wait for the taskbar to reach a visibility, up to a timeout in seconds.
# Returns non-zero when it never gets there, so the caller can report the
# state it did reach.
wait_taskbar() {
    local want="$1" limit="${2:-15}" i=0
    while [[ $i -lt $limit ]]; do
        [[ "$(taskbar_visibility)" == "$want" ]] && return 0
        sleep 1
        i=$((i + 1))
    done
    return 1
}

# "true" when the lock screen is up.
#
# dumpsys window's isKeyguardShowing is the authority: it is what WMS uses to
# decide whether the keyguard owns the screen. dumpsys activity's mKeyguardShowing
# is the ActivityManager's copy of the same thing and lags behind the
# transition -- measured disagreeing for a moment right after the screen came
# back on.
keyguard_showing() {
    if adb_ shell dumpsys window 2>/dev/null \
        | grep -m1 -o 'isKeyguardShowing=[a-z]*' | grep -q '=true'; then
        echo true
    else
        echo false
    fi
}

# "asleep" when the screen is off, "awake" when it is lit.
wakefulness() {
    adb_ shell dumpsys power 2>/dev/null \
        | grep -m1 -o 'mWakefulness=[A-Za-z]*' \
        | tr -d '\r' | sed 's/.*=//' | tr 'A-Z' 'a-z'
}

# The app drawer is on screen. It is the only overlay that takes the input
# focus -- the Action Center deliberately does not.
drawer_open() {
    [[ "$(focus_pkg)" == "com.android.systemui" ]]
}

# How many stock top bar windows the device has.
#
# The port suppresses the stock TYPE_STATUS_BAR window, so this is 0 until the
# user switches the stock top bar back on in the drawer's settings panel. The
# title is matched exactly and the closing brace anchors it: "StatusBar" is the
# stock clock and battery row, while "StatusBarAdditional" and
# "NotificationShade" are different windows.
stock_status_bar_windows() {
    adb_ shell dumpsys window windows 2>/dev/null \
        | grep -c -E 'Window\{[0-9a-f]+ u0 StatusBar\}:' || true
}

# Toggle the app drawer.
#
# This is what the Win key ends in: PhoneWindowManager turns the key gesture
# into GLOBAL_ACTION_ACCESSIBILITY_ALL_APPS, SystemUI's RemoteAction for that
# accessibility action fires this broadcast, and the receiver toggles the
# drawer. Sending the broadcast is the only way to reach that path from a
# script -- "input keyevent KEYCODE_META" injects the key, it does not
# produce the key gesture, so the drawer never opens.
toggle_drawer() {
    adb_ shell am broadcast -a com.aopc.systemui.action.TOGGLE_ALL_APPS \
        -p com.android.systemui >/dev/null 2>&1
    sleep 2
}

# Wake the device and get past the lock screen.
#
# The taskbar is hidden for as long as the keyguard is up, so every check that
# asserts the taskbar is *showing* has to start here -- otherwise it measures
# the lock screen instead of the thing it is about.
wake_and_unlock() {
    # Already awake and unlocked? Nothing to do.
    if [[ "$(wakefulness)" == "awake" && "$(keyguard_showing)" != "true" ]]; then
        return 0
    fi
    adb_ shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1
    # Wait for the screen to come on.
    local i
    for i in $(seq 1 10); do
        [[ "$(wakefulness)" == "awake" ]] && break
        sleep 1
    done
    sleep 1
    # The lock screen may still be up. Note that the wake key is a key press,
    # and a key press dismisses the lock screen on this build -- so usually it
    # is already gone and the swipe is not needed.
    if [[ "$(keyguard_showing)" == "true" ]]; then
        adb_ shell input swipe 960 900 960 200 200 >/dev/null 2>&1
        sleep 2
    fi
}

# Turn the screen off, which is what puts the lock screen up.
#
# KEYCODE_SLEEP does not work on this port: the keyboard-shortcuts patch turns
# a single power press into the global-actions menu, so the screen-off timeout
# is the only way to reach the lock screen.
#
# A device that is told to stay awake while plugged in never reaches it, so
# that setting is cleared for the duration and put back afterwards.
lock_device() {
    local i
    # Start from a known state: awake and unlocked.
    wake_and_unlock
    adb_ shell settings put system screen_off_timeout 15000 >/dev/null 2>&1
    # Wait for the screen to actually go off rather than guessing how long the
    # timeout takes. The keyguard takes over as the display goes dark.
    for i in $(seq 1 30); do
        [[ "$(wakefulness)" == "asleep" ]] && break
        sleep 1
    done
    # Restore to the value the script saved at startup, not to a fresh read:
    # SAVED_TIMEOUT is the one the EXIT trap restores as well, so the two
    # cannot disagree and leave a value behind.
    #
    # This restore used to be the one line between a clean run and a broken
    # device. The 15 s timeout blanks the display, and on a port whose kernel
    # still suspended on screen-off the box went into s2idle and never came
    # back -- so the device was unreachable, the restore never ran, and 15000
    # stayed in the settings database across every later boot. The framework
    # overlay now keeps config_useAutoSuspend false, so the display can blank
    # without the machine going down, and aopc_seed.sh repairs a leaked
    # sub-minute timeout on the next boot as a second line of defence.
    adb_ shell settings put system screen_off_timeout "${SAVED_TIMEOUT:-600000}" >/dev/null 2>&1
}

# --- the lock screen ----------------------------------------------------------
# Put the lock screen up with the display ON.
#
# lock_device() turns the screen off, which is the only way to reach the
# keyguard on this port, but a key press on a sleeping device is eaten as the
# wake-up and never reaches the keyguard. So the screen is woken again before
# the input under test is sent -- and the wake key is not one of the keys that
# dismisses the lock screen, so the keyguard is still up when the input
# arrives.
lock_with_screen_on() {
    local i
    lock_device
    adb_ shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1
    for i in $(seq 1 10); do
        [[ "$(wakefulness)" == "awake" ]] && break
        sleep 1
    done
    # The status bar state machine needs a moment to leave the dozing state and
    # settle in the keyguard state, which is the state the key guard's own key
    # handling looks at.
    sleep 3
}

# Run one lock-screen case.
#
# $1 -- what the check is called
# $2 -- "locked" when the keyguard has to stay up, "unlocked" when it has to go
# $3 -- the adb shell command that sends the input, e.g. "input keyevent
#      KEYCODE_SPACE" or "input swipe 960 1050 960 400 300"
lock_screen_case() {
    local name="$1" want="$2" showing
    shift 2
    lock_with_screen_on
    if [[ "$(keyguard_showing)" != "true" ]]; then
        bad "$name (the lock screen was not up to begin with)"
        return
    fi
    adb_ shell "$@" >/dev/null 2>&1
    sleep 2
    showing="$(keyguard_showing)"
    if [[ "$want" == "locked" && "$showing" == "true" ]]; then
        ok "$name"
    elif [[ "$want" == "unlocked" && "$showing" == "false" ]]; then
        ok "$name"
    else
        bad "$name (the keyguard is $showing)"
    fi
}

# Make sure the taskbar is actually on screen: wake the device, get past the
# lock screen, and wait for the taskbar to come back. Returns non-zero when it
# does not, so the caller can say so instead of failing every check that
# follows.
ensure_taskbar_visible() {
    local i
    for i in 1 2 3; do
        wake_and_unlock
        [[ "$(taskbar_visibility)" == "0x0" ]] && return 0
        sleep 2
    done
    return 1
}

# --- the buttons exist ------------------------------------------------------
# The device may have gone to sleep while this script was not looking: the
# taskbar is hidden for as long as the keyguard is up, and a sleeping screen
# has no buttons to find. So wake it first.
say "taskbar buttons"
if ! ensure_taskbar_visible; then
    bad "the taskbar never came on screen"
fi
for tag in taskbar_root taskbar_nav_back taskbar_nav_home taskbar_nav_recents \
           taskbar_sound bt_all_apps action_center_bell; do
    if [[ -n "$(tag_center "$tag")" ]]; then
        ok "$tag is on screen"
    else
        bad "$tag is missing"
    fi
done

# --- navigation -------------------------------------------------------------
say "navigation"
adb_ shell am start -a android.settings.SETTINGS >/dev/null 2>&1
sleep 3

if tap_tag taskbar_nav_home; then
    if [[ "$(focus_pkg)" == "com.android.launcher3" ]]; then
        ok "home brings the launcher forward"
    else
        bad "home left $(focus_pkg) in front"
    fi
else
    bad "could not tap the home button"
fi

# Home first, so the app behind Settings is the launcher and "back" has one
# answer: whatever else was running before this script started would otherwise
# be what "back" returns to.
adb_ shell am start -a android.intent.action.MAIN -c android.intent.category.HOME \
    >/dev/null 2>&1
sleep 2
adb_ shell am start -a android.settings.SETTINGS >/dev/null 2>&1
sleep 3

# --- the window caption -----------------------------------------------------
say "window caption"
# The app in front must carry a title bar. The caption is the window's own frame,
# so it is there whatever the windowing mode is.
if dump_has "window_caption_icon"; then
    ok "the window in front has a caption"
else
    bad "no caption on the window in front"
fi
if tap_tag taskbar_nav_back; then
    if [[ "$(focus_pkg)" == "com.android.launcher3" ]]; then
        ok "back closes the app and returns to the launcher"
    else
        bad "back left $(focus_pkg) in front"
    fi
    # The desktop itself is not a window: no caption on it.
    if dump_has "window_caption_icon"; then
        bad "the desktop still has a caption"
    else
        ok "the desktop has no caption"
    fi
else
    bad "could not tap the back button"
fi

# --- app drawer -------------------------------------------------------------
say "app drawer"
before="$(screen_hash)"
if tap_tag bt_all_apps; then
    if [[ "$(focus_pkg)" == "com.android.systemui" ]]; then
        ok "the drawer takes the focus"
    else
        bad "the drawer did not take the focus ($(focus_pkg))"
    fi
    if [[ "$(screen_hash)" != "$before" ]]; then
        ok "the drawer changes the screen"
    else
        bad "the drawer changed nothing on screen"
    fi
    # Home has to work from the drawer too.
    if tap_tag taskbar_nav_home; then
        if [[ "$(focus_pkg)" == "com.android.launcher3" ]]; then
            ok "home closes the drawer"
        else
            bad "home left $(focus_pkg) in front"
        fi
    else
        bad "could not tap the home button"
    fi
else
    bad "could not tap the app drawer button"
fi

# --- recents ----------------------------------------------------------------
say "recents"
before="$(screen_hash)"
if tap_tag taskbar_nav_recents; then
    sleep 2
    if [[ "$(screen_hash)" != "$before" ]]; then
        ok "recents changes the screen"
    else
        bad "recents changed nothing on screen"
    fi
    if tap_tag taskbar_nav_home; then
        if [[ "$(focus_pkg)" == "com.android.launcher3" ]]; then
            ok "home leaves the recents"
        else
            bad "home left $(focus_pkg) in front"
        fi
    else
        bad "could not tap the home button"
    fi
else
    bad "could not tap the recents button"
fi

# --- action center ----------------------------------------------------------
say "notification bell"
if tap_tag action_center_bell; then
    # The panel is an overlay that deliberately does not take the input focus, so the
    # check is on the panel itself, not on mCurrentFocus.
    if dump_has 'action_center_panel'; then
        ok "the Action Center opens"
    else
        bad "the Action Center did not open"
    fi
    # The screen recorder is a stock quick-settings tile that the shell bridges out of the
    # real QSHost, so its tag is in the dump only when the bridge has published it.
    if dump_has 'qs_screenrecord'; then
        ok "the screen record tile is in the Action Center"
    else
        bad "the screen record tile is missing from the Action Center"
    fi
    # The pencil opens the editor over the whole catalogue of shortcuts.
    if dump_has 'id/qs_edit_button"'; then
        ok "the notification area has the edit button"
    else
        bad "the notification area is missing the edit button"
    fi
    # Only the pinned shortcuts are on the grid. The catalogue is longer than the grid.
    if dump_has 'id/qs_cast"'; then
        bad "an unpinned shortcut is on the grid"
    else
        ok "only the pinned shortcuts are on the grid"
    fi
    # Every tile on the grid must be live. A shortcut the device has no tile for is
    # published as unavailable and drawn dimmed: it is in the tree with enabled=false,
    # and tapping it does nothing. Two of the catalogue's entries were in that state
    # (night light and hotspot), so this is the fence for that class of bug.
    dead="$(disabled_tiles)"
    if [[ -z "$dead" ]]; then
        ok "every tile in the Action Center is live"
    else
        bad "the Action Center shows tiles the device cannot do: $(echo "$dead" | tr '\n' ' ')"
    fi
    if tap_tag qs_edit_button; then
        if dump_has 'id/qs_edit_sheet"'; then
            ok "the shortcut editor opens"
        else
            bad "the shortcut editor did not open"
        fi
        # The editor lists the whole catalogue, not just the pinned set.
        if dump_has 'id/qs_edit_cast"'; then
            ok "the editor lists the whole catalogue"
        else
            bad "the editor does not list the catalogue"
        fi
        # Unpin the dark theme: it is pinned by default, so it is in the grid and the
        # grid has to lose it.
        if tap_tag qs_edit_dark; then
            ok "the editor unpins a shortcut"
        else
            bad "could not tap the dark theme row in the editor"
        fi
        if tap_tag qs_edit_done; then
            ok "the editor closes"
        else
            bad "could not tap done in the editor"
        fi
        if dump_has 'id/qs_dark"'; then
            bad "an unpinned shortcut is still on the grid"
        else
            ok "the unpinned shortcut left the grid"
        fi
        # Pin it again, so the device is left the way it was found.
        if tap_tag qs_edit_button; then
            tap_tag qs_edit_dark || true
            tap_tag qs_edit_done || true
            if dump_has 'id/qs_dark"'; then
                ok "the pinned shortcut is back on the grid"
            else
                bad "the pinned shortcut did not come back to the grid"
            fi
        else
            bad "could not open the editor a second time"
        fi
    else
        bad "could not tap the edit button"
    fi
    # The brightness slider runs on the display's own brightness range, so it can go below
    # the panel's minimum. Dragging it to the left end must lower the display's brightness,
    # and the brightness is put back afterwards so the device is left as it was found.
    if dump_has 'id/qs_brightness_slider"'; then
        ok "the brightness slider is in the Action Center"
        before="$(adb_ shell cmd display get-brightness 2>/dev/null | tr -d '\r' | head -n 1)"
        if drag_to_left qs_brightness_slider; then
            after="$(adb_ shell cmd display get-brightness 2>/dev/null | tr -d '\r' | head -n 1)"
            if [[ -n "$before" && -n "$after" ]] && \
                awk "BEGIN{exit !($after < $before)}" 2>/dev/null; then
                ok "the brightness slider reaches lower than it was ($before -> $after)"
            else
                bad "the brightness slider did not lower the brightness ($before -> $after)"
            fi
            # Put the brightness back.
            if [[ -n "$before" ]]; then
                adb_ shell cmd display set-brightness "$before" >/dev/null 2>&1 || true
            fi
        else
            bad "could not drag the brightness slider"
        fi
    else
        bad "the brightness slider is missing from the Action Center"
    fi
    # Tap the bell again: it toggles the panel, and the panel covers the tray.
    tap_tag action_center_bell || true
    sleep 1
else
    bad "could not tap the bell"
fi

# --- sound ------------------------------------------------------------------
say "sound button"
if tap_tag taskbar_sound; then
    # The stock volume panel hides itself again after a few seconds, so this has to
    # look at the window list straight away rather than at a later dump.
    sleep 1
    if adb_ shell dumpsys window 2>/dev/null | grep -q 'VolumeDialog'; then
        ok "the volume panel opens"
    else
        bad "the volume panel did not open"
    fi
    adb_ shell input keyevent KEYCODE_BACK >/dev/null 2>&1
    sleep 1
else
    bad "could not tap the sound button"
fi

# How many tags in the last dump match a prefix.
dump_has_count() {
    adb_ shell uiautomator dump --windows /sdcard/aopc-ui-test.xml >/dev/null 2>&1
    adb_ shell cat /sdcard/aopc-ui-test.xml 2>/dev/null \
        | grep -o -- "$1" | wc -l | tr -d ' '
}

# How many icons the running-app rail is showing.
rail_count() {
    dump_has_count "iv_task_info_icon__"
}

# The first pinned icon in the accessibility dump: its package and its centre.
pinned_icon() {
    local xml="/tmp/aopc-ui-test.xml"
    adb_ shell uiautomator dump --windows /sdcard/aopc-ui-test.xml >/dev/null 2>&1
    adb_ shell cat /sdcard/aopc-ui-test.xml > "$xml" 2>/dev/null
    python3 - "$xml" <<'PY'
import re, sys
xml = open(sys.argv[1], errors="ignore").read()
for m in re.finditer(r'<node[^>]*>', xml):
    node = m.group(0)
    rid = re.search(r'resource-id="([^"]*)"', node)
    if not rid:
        continue
    name = rid.group(1).split("/")[-1]
    if not name.startswith("tb_pin_"):
        continue
    pkg = name[len("tb_pin_"):]
    if not pkg:
        continue
    b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node)
    if not b:
        continue
    x1, y1, x2, y2 = map(int, b.groups())
    print(pkg, (x1 + x2) // 2, (y1 + y2) // 2)
    break
PY
}

# Every pinned icon in the accessibility dump, one package name per line, in
# the order they appear. The dump lists them left to right, so this is the
# dock's order.
pinned_icons() {
    local xml="/tmp/aopc-ui-test.xml"
    adb_ shell uiautomator dump --windows /sdcard/aopc-ui-test.xml >/dev/null 2>&1
    adb_ shell cat /sdcard/aopc-ui-test.xml > "$xml" 2>/dev/null
    python3 - "$xml" <<'PY'
import re, sys
xml = open(sys.argv[1], errors="ignore").read()
for m in re.finditer(r'<node[^>]*>', xml):
    rid = re.search(r'resource-id="([^"]*)"', m.group(0))
    if not rid:
        continue
    name = rid.group(1).split("/")[-1]
    if not name.startswith("tb_pin_"):
        continue
    pkg = name[len("tb_pin_"):]
    if pkg:
        print(pkg)
PY
}

# A long press and then a drag to the left by $2 pixels. The dock's reorder
# gesture is a long press followed by a drag (detectDragGesturesAfterLongPress),
# and `input swipe` moves continuously, so it never trips the long press.
long_press_drag() {
    local tag="$1" dx="$2" bounds x1 y1 x2 y2
    bounds="$(tag_bounds "$tag")"
    [[ -n "$bounds" ]] || return 1
    read -r x1 y1 x2 y2 <<< "$bounds"
    local mx=$(( (x1 + x2) / 2 )) my=$(( (y1 + y2) / 2 ))
    local tx=$(( mx - dx ))
    adb_ shell input motionevent DOWN "$mx" "$my" >/dev/null 2>&1
    sleep 1
    adb_ shell input motionevent MOVE "$tx" "$my" >/dev/null 2>&1
    sleep 0.4
    adb_ shell input motionevent UP "$tx" "$my" >/dev/null 2>&1
    sleep "${TAP_SETTLE:-2}"
    return 0
}

say "taskbar settings panel"
toggle_drawer
if drawer_open; then
    ok "the drawer opens for the settings"
else
    bad "the drawer did not open for the settings"
fi
if tap_tag start_menu_settings; then
    if dump_has "taskbar_settings_panel"; then
        ok "the taskbar settings panel opens"
    else
        bad "the taskbar settings panel did not open"
    fi
    # The panel is a centred dialog with FLAG_WATCH_OUTSIDE_TOUCH and
    # FLAG_NOT_FOCUSABLE, so a key press does not close it -- a tap outside it
    # does.
    adb_ shell input tap 40 40 >/dev/null 2>&1
    sleep 2
    if dump_has "taskbar_settings_panel"; then
        bad "the taskbar settings panel did not close"
    else
        ok "the taskbar settings panel closes"
    fi
else
    bad "could not tap the drawer's settings button"
fi
# The drawer is still open under the panel.
toggle_drawer
sleep 2

# --- the stock notification shade -------------------------------------------
# The stock top bar is a switch in the drawer's settings panel. Switching it on
# has to create the stock window -- that window is also what delivers the
# pull-down gesture from the top edge -- and switching it off has to take it
# away again. The choice is written down, so it has to be in the settings
# database as well as on the screen.
say "stock notification shade"
toggle_drawer
if drawer_open; then
    if tap_tag start_menu_settings; then
        if dump_has 'taskbar_settings_stock_shade'; then
            ok "the stock shade switch is in the settings panel"
        else
            bad "the stock shade switch is missing from the settings panel"
        fi
        before_windows="$(stock_status_bar_windows)"
        if tap_tag taskbar_settings_stock_shade; then
            setting="$(adb_ shell settings get global aopc_stock_shade_enabled 2>/dev/null | tr -d '\r')"
            if [[ "$setting" == "1" ]]; then
                ok "the stock shade switch is written down ($setting)"
            else
                bad "the stock shade switch was not written down ($setting)"
            fi
            sleep 1
            after_windows="$(stock_status_bar_windows)"
            if [[ "$after_windows" -gt 0 ]]; then
                ok "the stock top bar window is created"
            else
                bad "the stock top bar window was not created"
            fi
            # Switch it back off, so the device is left the way it was found.
            if tap_tag taskbar_settings_stock_shade; then
                setting="$(adb_ shell settings get global aopc_stock_shade_enabled 2>/dev/null | tr -d '\r')"
                if [[ "$setting" == "0" ]]; then
                    ok "the stock shade switch is written down again ($setting)"
                else
                    bad "the stock shade switch was not written down again ($setting)"
                fi
                sleep 1
                off_windows="$(stock_status_bar_windows)"
                if [[ "$off_windows" == "$before_windows" ]]; then
                    ok "the stock top bar window is taken away again"
                else
                    bad "the stock top bar window was not taken away ($before_windows -> $off_windows)"
                fi
            else
                bad "could not tap the stock shade switch a second time"
            fi
        else
            bad "could not tap the stock shade switch"
        fi
        # Close the panel again.
        adb_ shell input tap 40 40 >/dev/null 2>&1
        sleep 2
    else
        bad "could not tap the drawer's settings button"
    fi
else
    bad "the drawer did not open for the stock shade"
fi
# The drawer is still open under the panel.
toggle_drawer
sleep 2

say "calendar"
if tap_tag clock; then
    if dump_has "calendar_grid"; then
        ok "the calendar opens"
    else
        bad "the calendar did not open"
    fi
    adb_ shell input tap 40 40 >/dev/null 2>&1
    sleep 2
else
    bad "could not tap the clock"
fi

say "battery panel"
if tap_tag textViewBatteryPercent; then
    if dump_has "battery_panel_percent"; then
        ok "the battery panel opens"
    else
        bad "the battery panel did not open"
    fi
    adb_ shell input tap 40 40 >/dev/null 2>&1
    sleep 2
else
    bad "could not tap the battery"
fi

say "network panel"
if tap_tag taskbar_network; then
    # The network button opens the stock Internet panel, which is a SystemUI
    # dialog rather than one of ours.
    if dump_has "internet_dialog_title"; then
        ok "the network panel opens"
    else
        bad "the network panel did not open"
    fi
    adb_ shell input tap 40 40 >/dev/null 2>&1
    sleep 2
else
    bad "could not tap the network button"
fi

say "pinned app"
read -r PINNED_PKG PINNED_X PINNED_Y <<< "$(pinned_icon)"
if [ -n "$PINNED_PKG" ]; then
    ok "a pinned icon is on the taskbar ($PINNED_PKG)"
    adb_ shell input tap "$PINNED_X" "$PINNED_Y" >/dev/null 2>&1
    # The app has to start and take the focus, and there is a moment in the
    # middle of that where nothing holds it, so wait for it rather than
    # reading the focus once.
    FOCUS_WAIT=0
    while [ "$FOCUS_WAIT" -lt 10 ]; do
        [[ "$(focus_pkg)" == "$PINNED_PKG" ]] && break
        FOCUS_WAIT=$((FOCUS_WAIT + 1))
        sleep 1
    done
    if [[ "$(focus_pkg)" == "$PINNED_PKG" ]]; then
        ok "the pinned app comes forward ($PINNED_PKG)"
    else
        bad "the pinned app did not come forward ($(focus_pkg), wanted $PINNED_PKG)"
    fi
else
    bad "no pinned icon is on the taskbar"
fi

say "pinned app reorder"
# A reorder must not lose a pin. The drag used to write the *resolved* list back
# as the whole dock order, and the resolved list is missing every package that
# had no launchable activity at that instant -- so a pin that did not resolve
# was erased for good, and never came back. This is a regression fence: it
# passes on a build that is already right and fails on one that drops a pin.
before_pins="$(pinned_icons)"
before_count="$(printf '%s\n' "$before_pins" | grep -c . || true)"
if [ "$before_count" -ge 2 ]; then
    second_pkg="$(printf '%s\n' "$before_pins" | sed -n 2p)"
    if long_press_drag "tb_pin_$second_pkg" 120; then
        after_pins="$(pinned_icons)"
        after_count="$(printf '%s\n' "$after_pins" | grep -c . || true)"
        before_set="$(printf '%s\n' "$before_pins" | sort | tr '\n' ' ')"
        after_set="$(printf '%s\n' "$after_pins" | sort | tr '\n' ' ')"
        if [ "$before_count" = "$after_count" ] && [ "$before_set" = "$after_set" ]; then
            ok "the reorder kept every pinned app"
        else
            bad "the reorder changed the pinned apps: [$before_set] -> [$after_set]"
        fi
    else
        skip "could not drag the second pinned icon"
    fi
else
    skip "fewer than two pinned apps to reorder"
fi

say "running-app rail"
# The rail is only on screen while the taskbar is, and the count only means
# anything if the taskbar is in the accessibility tree -- a window that is not
# there is not counted.
ensure_taskbar_visible || true
if [ -z "$(tag_center taskbar_root)" ]; then
    bad "the taskbar is not in the accessibility tree, so the rail cannot be counted"
else
    BEFORE="$(rail_count)"
    # Settings, on purpose: it is not pinned, so it belongs in the rail, and it
    # opens as a small freeform window, so the taskbar stays on screen. A
    # fullscreen app would hide the taskbar, and the rail with it.
    adb_ shell am start -a android.settings.SETTINGS >/dev/null 2>&1
    sleep 6
    AFTER="$(rail_count)"
    if [ "$AFTER" -gt "$BEFORE" ]; then
        ok "the rail gains an icon when an app starts ($BEFORE -> $AFTER)"
    else
        bad "the rail did not gain an icon ($BEFORE -> $AFTER)"
    fi
    adb_ shell am start -a android.intent.action.MAIN -c android.intent.category.HOME \
        >/dev/null 2>&1
    sleep 2
fi

# --- taskbar hide and reveal -------------------------------------------------
# The taskbar hides while a fullscreen app owns the screen, and the Win key
# brings it back together with the app drawer. There is no bottom-edge reveal
# any more, and the lock screen never shows the taskbar at all.
say "taskbar hide and reveal"
ensure_taskbar_visible || true

# The desktop: the taskbar is there.
adb_ shell am start -a android.intent.action.MAIN -c android.intent.category.HOME \
    >/dev/null 2>&1
if wait_taskbar 0x0 15; then
    ok "the taskbar is showing on the desktop"
else
    bad "the taskbar is not showing on the desktop ($(taskbar_visibility))"
fi

# A fullscreen app takes the screen, and the taskbar goes away.
#
# Angry Birds 2 is the subject on purpose. Tasks are created in the display's
# default FREEFORM mode, and TaskFullscreenMonitor moves a Unity game to
# FULLSCREEN after it launches -- that is the port's own definition of a
# fullscreen task, and the case the taskbar exists for. A plain app such as
# Settings stays a small freeform window and correctly leaves the taskbar
# alone, so it would not test this at all.
adb_ shell am force-stop com.rovio.baba >/dev/null 2>&1
adb_ shell monkey -p com.rovio.baba -c android.intent.category.LAUNCHER 1 \
    >/dev/null 2>&1
if wait_taskbar 0x4 40; then
    ok "the taskbar hides for a fullscreen app"
else
    bad "the taskbar did not hide for a fullscreen app ($(taskbar_visibility))"
fi

# Nothing of ours is left covering the bottom of the screen, so a touch down
# there reaches the app instead of a shell window.
if adb_ shell dumpsys window windows 2>/dev/null | grep -qE 'TaskbarRevealEdge|TaskbarSwipeEdge'; then
    bad "a reveal edge window is still on screen"
else
    ok "no reveal edge window is on screen"
fi

# The Win key: the drawer comes up and the taskbar comes with it.
toggle_drawer
if drawer_open; then
    ok "the drawer opens"
else
    bad "the drawer did not open"
fi
if wait_taskbar 0x0 10; then
    ok "the drawer brings the taskbar back over a fullscreen app"
else
    bad "the drawer did not bring the taskbar back ($(taskbar_visibility))"
fi

# Closing the drawer puts it away again: the fullscreen app still owns the
# screen, so the taskbar must not stay on its own.
toggle_drawer
if drawer_open; then
    bad "the drawer did not close"
else
    ok "the drawer closes"
fi
if wait_taskbar 0x4 10; then
    ok "the taskbar hides again when the drawer closes"
else
    bad "the taskbar stayed out after the drawer closed ($(taskbar_visibility))"
fi

# The taskbar's controls must still be reachable to a screen reader after it
# has been hidden and shown again.
#
# The accessibility window list is rebuilt when the window is relaid out, and a
# window that is INVISIBLE at that moment is left out of it. The taskbar used
# to be re-expanded while it was still invisible and only made visible at the
# end of the slide, so it dropped out of the list and stayed there -- its
# buttons were gone until some other window was created or removed.
toggle_drawer
if wait_taskbar 0x0 10; then
    ok "the drawer brings the taskbar back for the accessibility check"
else
    bad "the taskbar did not come back for the accessibility check"
fi
if [ -n "$(tag_center taskbar_root)" ]; then
    ok "the taskbar is still reachable after a hide and a show"
else
    bad "the taskbar dropped out of the accessibility tree after a hide and a show"
fi
toggle_drawer
sleep 2

# The Action Center must not survive a lock.
#
# It is the one panel that sits above the keyguard (layer 25), so WMS does not
# hide it the way it hides the others (layer 11 is below the keyguard's own
# window). A panel open at lock time would be left on top of the lock screen.
# The lock comes from Win+L, which calls lockNow() and leaves the display on --
# the same path as the drawer's Lock button, and it can be sent without driving
# the drawer (which would close the panel before locking).
say "the Action Center and the lock screen"
# Only assert the lock behaviour when the panel actually opened: a tap that
# missed the bell would otherwise make the "panel absent" check pass vacuously.
if tap_tag action_center_bell && dump_has 'action_center_panel'; then
    ok "the Action Center is open before the lock"
    adb_ shell input keycombination KEYCODE_META_LEFT KEYCODE_L >/dev/null 2>&1
    # The shell notices the keyguard on a poll, so give it the interval plus a margin.
    sleep 3
    if [[ "$(keyguard_showing)" == "true" ]]; then
        ok "Win+L raises the lock screen"
    else
        bad "Win+L did not raise the lock screen"
    fi
    if dump_has 'action_center_panel'; then
        bad "the Action Center is on the lock screen"
    else
        ok "no Action Center on the lock screen"
    fi
else
    bad "the Action Center did not open before the lock"
fi
wake_and_unlock

# The lock screen: no taskbar.
#
# The lock comes from the drawer's own "Lock" button, not from the screen-off
# timeout. Two reasons, both measured:
#
#   * The timeout does not fire while a fullscreen game is running -- the
#     display stays awake for the whole 15 s window, so the keyguard never
#     comes up and the check measures nothing.
#   * The drawer's Lock button raises the keyguard and deliberately leaves the
#     display ON, so the keyguard state is directly observable. That is also
#     the harder case for the shell: this path sends no broadcast, so nothing
#     announces that the lock screen is up.
toggle_drawer
if drawer_open; then
    ok "the drawer opens for the lock"
else
    bad "the drawer did not open for the lock"
fi
if tap_tag start_menu_lock; then
    ok "the lock button was pressed"
else
    bad "could not press the lock button"
fi
# The shell has to notice the keyguard on its own here, so give it the poll
# interval plus a margin.
sleep 3
if [[ "$(keyguard_showing)" == "true" ]]; then
    ok "the lock screen is up"
else
    bad "the lock screen did not come up"
fi
if [[ "$(taskbar_visibility)" == "0x4" ]]; then
    ok "no taskbar on the lock screen"
else
    bad "the taskbar is on the lock screen ($(taskbar_visibility))"
fi

# Unlocking hands the screen back to the fullscreen app, so the taskbar has to
# go away again rather than flash over the game.
adb_ shell input swipe 960 900 960 200 200 >/dev/null 2>&1
sleep 3
if [[ "$(taskbar_visibility)" == "0x4" ]]; then
    ok "the taskbar stays hidden after the unlock"
else
    bad "the taskbar came back after the unlock ($(taskbar_visibility))"
fi

# The other lock path: the screen going off. The game has to be stopped first,
# because a running game holds the display awake and the timeout never fires.
adb_ shell am force-stop com.rovio.baba >/dev/null 2>&1
lock_device
if [[ "$(wakefulness)" == "asleep" ]]; then
    ok "the screen goes off on the timeout"
else
    bad "the screen did not go off on the timeout"
fi
if [[ "$(taskbar_visibility)" == "0x4" ]]; then
    ok "no taskbar while the screen is off"
else
    bad "the taskbar is on screen while it is off ($(taskbar_visibility))"
fi

# Leave the device on the desktop, awake and unlocked.
wake_and_unlock
adb_ shell am start -a android.intent.action.MAIN -c android.intent.category.HOME \
    >/dev/null 2>&1
sleep 2

# --- leaving a fullscreen app --------------------------------------------------
# The taskbar has to come back on its own when the app that took the screen
# gives it up. It used to stay hidden until the Win key opened the drawer: the
# decision was cached and only re-made on a task-stack event, and leaving
# fullscreen is not one of those.
say "leaving a fullscreen app"
ensure_taskbar_visible || true
adb_ shell am force-stop com.rovio.baba >/dev/null 2>&1
adb_ shell am start --windowingMode 1 \
    -n com.rovio.baba/com.rovio.abba.vkquality.VkQualityActivity >/dev/null 2>&1
if wait_taskbar 0x4 40; then
    ok "the taskbar hides for the fullscreen app"
else
    bad "the taskbar did not hide for the fullscreen app ($(taskbar_visibility))"
fi

# Home leaves the app. The drawer must not be involved: the taskbar comes back
# because the app in front no longer owns the screen.
adb_ shell input keyevent KEYCODE_HOME >/dev/null 2>&1
if wait_taskbar 0x0 20; then
    ok "the taskbar comes back on its own when the fullscreen app is left"
else
    bad "the taskbar stayed hidden after leaving the fullscreen app ($(taskbar_visibility))"
fi
adb_ shell am force-stop com.rovio.baba >/dev/null 2>&1

# --- the taskbar follows the system density -------------------------------------
# The bar is sized from the display's density: its window is 72dp tall, so 72px
# at 160dpi and 108px at 240dpi. A density change used to leave the bar at the
# size it was built with, so it no longer matched the system it was drawn in.
say "taskbar density"
adb_ shell am start -a android.intent.action.MAIN -c android.intent.category.HOME \
    >/dev/null 2>&1
sleep 2
ensure_taskbar_visible || true
base_height="$(taskbar_height)"
if [[ "$base_height" -gt 0 ]]; then
    ok "the taskbar has a height to measure ($base_height px)"
else
    bad "could not read the taskbar's height"
fi

# 160dpi -> 240dpi is 1.5x. The bar has to grow with it.
adb_ shell wm density 240 >/dev/null 2>&1
# A density change restarts every app on the device, so give the shell time.
sleep 8
adb_ shell am start -a android.intent.action.MAIN -c android.intent.category.HOME \
    >/dev/null 2>&1
sleep 2
ensure_taskbar_visible || true
dense_height="$(taskbar_height)"
if [[ "$base_height" -gt 0 && "$dense_height" -gt "$base_height" ]]; then
    ok "the taskbar grows with the system density ($base_height px -> $dense_height px)"
else
    bad "the taskbar did not follow the system density ($base_height px -> $dense_height px)"
fi

# And back again.
adb_ shell wm density reset >/dev/null 2>&1
sleep 8
adb_ shell am start -a android.intent.action.MAIN -c android.intent.category.HOME \
    >/dev/null 2>&1
sleep 2
ensure_taskbar_visible || true
reset_height="$(taskbar_height)"
if [[ "$reset_height" == "$base_height" ]]; then
    ok "the taskbar goes back to its old size ($reset_height px)"
else
    bad "the taskbar did not go back to its old size ($base_height px -> $reset_height px)"
fi

# --- the screen timeout -------------------------------------------------------
# The display has to go off when the timer says so.
#
# stay_on_while_plugged_in is a bitmask that is tested against the plug type,
# and a desktop is always on AC, so any non-zero value keeps the display on
# whatever the timeout says. AOSP seeds BATTERY_PLUGGED_ANY (15) into the
# settings database, and an unset value falls back to BATTERY_PLUGGED_AC (1)
# inside PowerManagerService, so both of those keep the screen awake.
#
# The value this script found on the device is the one the seed script left
# behind, because the script forces it to 0 for the duration of the run --
# so the value it found is the only one worth checking.
say "screen timeout"
if [[ "$SAVED_STAY_ON" == "0" ]]; then
    ok "the device is not kept awake while plugged in"
else
    bad "stay_on_while_plugged_in is $SAVED_STAY_ON, so the display never sleeps"
fi

# The seed script is what clears it. Run it against a device that has the
# setting back at 15 and see whether it puts it back to 0.
SEED_SCRIPT="$REPO_DIR/android_17/device/aopc/aopc/aopc_seed.sh"
if [[ ! -f "$SEED_SCRIPT" ]]; then
    skip "the seed script is not in the tree, so it cannot be checked"
elif ! adb_ shell su 0 id 2>/dev/null | grep -q 'uid=0'; then
    skip "no root on the device, so the seed script cannot be checked"
else
    adb_ shell settings put global stay_on_while_plugged_in 15 >/dev/null 2>&1
    adb_ push "$SEED_SCRIPT" /data/local/tmp/aopc_seed_test.sh >/dev/null 2>&1
    adb_ shell su 0 sh /data/local/tmp/aopc_seed_test.sh >/dev/null 2>&1
    adb_ shell rm -f /data/local/tmp/aopc_seed_test.sh >/dev/null 2>&1
    if [[ "$(adb_ shell settings get global stay_on_while_plugged_in 2>/dev/null | tr -d '\r')" == "0" ]]; then
        ok "the seed script clears stay_on_while_plugged_in"
    else
        bad "the seed script left stay_on_while_plugged_in at \
$(adb_ shell settings get global stay_on_while_plugged_in 2>/dev/null | tr -d '\r')"
    fi
fi

# --- the lock screen ----------------------------------------------------------
# The lock screen is unlocked by Enter, or by a swipe that starts in the band
# at the bottom of the screen and travels half the screen. Nothing else.
#
# The band is 240dp tall, and the display is 1920x1080 at density 160, so it
# starts 240px up from the bottom: y = 840. A swipe that starts above that
# does not unlock, whatever it does.
say "lock screen"

lock_screen_case "a letter key does not unlock" locked input keyevent KEYCODE_A
lock_screen_case "the space bar does not unlock" locked input keyevent KEYCODE_SPACE
lock_screen_case "the d-pad centre does not unlock" locked input keyevent KEYCODE_DPAD_CENTER
lock_screen_case "the menu key does not unlock" locked input keyevent KEYCODE_MENU
lock_screen_case "Enter unlocks" unlocked input keyevent KEYCODE_ENTER

# The swipe has to start in the band at the bottom ...
lock_screen_case "a swipe from the bottom band unlocks" unlocked \
    input swipe 960 1050 960 400 300
# ... and it has to travel half the screen, so a short swipe at the bottom is
# not enough.
lock_screen_case "a short swipe at the bottom does not unlock" locked \
    input swipe 960 1050 960 900 300
# A swipe that starts above the band is not the unlock gesture at all, however
# far it travels.
lock_screen_case "a swipe from above the band does not unlock" locked \
    input swipe 960 800 960 200 300
lock_screen_case "a swipe from near the top does not unlock" locked \
    input swipe 960 400 960 100 300
lock_screen_case "a tap does not unlock" locked input tap 960 500

# Leave the device on the desktop, awake and unlocked.
wake_and_unlock
adb_ shell am start -a android.intent.action.MAIN -c android.intent.category.HOME \
    >/dev/null 2>&1
sleep 2

# --- result -----------------------------------------------------------------
printf '\n%d passed, %d failed\n' "$PASS" "$FAIL"
[[ "$FAIL" -eq 0 ]]
