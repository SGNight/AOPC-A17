# shellcheck shell=bash
# port-device.sh -- the port's adb address, and how a game is launched.
#
# Source this from a tool that talks to the port:
#
#     . "$(dirname "$0")/port-device.sh"
#     port_connect || die "the port is not reachable"
#     launch_fullscreen "$PKG/$ACT"
#
# The port is on wifi and its address comes from the AP's DHCP server, so it
# moves when the network changes: it was 192.168.0.3 on 192.168.0.0/24,
# 192.168.1.51 on 192.168.1.0/24, 192.168.0.4 and then 192.168.0.5.
#
# ADB_SERIAL replaces the candidate list entirely.  When none of the
# candidates answers, the local /24 is scanned for a host with the port's adb
# port open -- the address has moved more than once, and a hard-coded list is
# a list that is wrong.
#
# SPDX-License-Identifier: Apache-2.0

# The addresses the port has been seen on, most recent first.
#
# The LAN moved to 192.168.31.0/24 and the port answered at 192.168.31.182
# (2026-12-02), so that address leads the list. The 192.168.0.x and
# 192.168.1.x entries are kept: the port's address comes from the AP's DHCP
# server, so it moves with the network and any of them may be current again.
PORT_SERIAL_CANDIDATES="${ADB_SERIAL:-192.168.31.182:33445 192.168.1.51:33445 192.168.0.2:33445 192.168.0.5:33445 192.168.0.4:33445 192.168.0.3:33445}"
# The address that answered; set by port_connect().
PORT_SERIAL=""

# PORT_ADB_PORT -- the tcp port the port's adbd listens on.
PORT_ADB_PORT=33445

# port_connected -- is the port reachable at PORT_SERIAL?
port_connected() {
    [ -n "$PORT_SERIAL" ] &&
        [ "$(adb -s "$PORT_SERIAL" get-state 2>/dev/null)" = "device" ]
}

# port_known_devices -- the devices adb already holds on the port's adb port.
#
# The candidate list is where the port has BEEN; the adb server's own list is
# where it IS, and that is the truth.  A device adb already holds is also not
# reconnected: `adb connect` on an address that is already connected drops the
# transport and opens it again, and the state right after that is not "device"
# yet -- so a live device was rejected as unreachable.
#
# A pinned ADB_SERIAL is final: with it set, the list is that one address and
# nothing else is tried.
port_known_devices() {
    [ -n "${ADB_SERIAL:-}" ] && return 0
    adb devices 2>/dev/null \
        | awk -v p=":$PORT_ADB_PORT" 'NR>1 && $2=="device" && index($1, p) { print $1 }'
}

# port_scan_candidates -- hosts on the local /24 with the port's adb port open.
#
# The port's address comes from the AP's DHCP server, so the address in the
# candidate list goes stale every time the network changes.  Scanning the
# local subnet is what makes this work without editing the list.
port_scan_candidates() {
    local base ip
    base=$(ip -4 route get 1.1.1.1 2>/dev/null | sed -n 's/.*src \([0-9.]*\).*/\1/p' | head -1)
    [ -n "$base" ] || return 0
    local prefix=${base%.*}
    for ip in $(seq 1 254); do
        if timeout 1 bash -c "echo > /dev/tcp/$prefix.$ip/$PORT_ADB_PORT" 2>/dev/null; then
            printf '%s:%s\n' "$prefix.$ip" "$PORT_ADB_PORT"
        fi
    done
}

# port_adb_connect <address> -- adb connect, with a bound on the wait.
#
# `adb connect` to an address that is no longer there does NOT fail fast: it
# sits in the TCP connect until the kernel gives up, which is minutes.  The
# candidate list is addresses the port has been seen on, so a stale one is
# normal -- and one of them was enough to wedge a whole install for two
# minutes before the real address was ever tried.  Every connect goes through
# here so a stale candidate costs a few seconds instead of a hang.
PORT_CONNECT_TIMEOUT=${PORT_CONNECT_TIMEOUT:-5}
port_adb_connect() {
    timeout "$PORT_CONNECT_TIMEOUT" adb connect "$1" >/dev/null 2>&1 || true
}

# port_connect -- connect to the port and remember its address.
#
# The first candidate that answers wins.  ADB_SERIAL makes the list a single
# entry, so a tool that needs one specific address still gets it.
#
# A PINNED ADB_SERIAL IS FINAL: with it set, the list is that one address and
# nothing else is tried.  The fallback that scans the local subnet is for the
# case where the address has MOVED and nobody knows where it went -- but the
# scan is a 254-host sweep that takes minutes, and a script that waits for the
# port to boot must not be dragged into it.  A pinned address that does not
# answer is reported as such, straight away, instead of being papered over
# with a four-minute sweep (measured 2026-11-15: a run reported "the port did
# not boot in 5 minutes" while the port was up and answering, because the
# sweep was still running).
port_connect() {
    local c
    for c in $(port_known_devices); do
        PORT_SERIAL="$c"
        return 0
    done
    for c in $PORT_SERIAL_CANDIDATES; do
        port_adb_connect "$c"
        if [ "$(adb -s "$c" get-state 2>/dev/null)" = "device" ]; then
            PORT_SERIAL="$c"
            return 0
        fi
    done
    if [ -n "${ADB_SERIAL:-}" ]; then
        echo "the pinned address $ADB_SERIAL does not answer" >&2
        return 1
    fi
    # The list went stale: look for the port on the local subnet.
    for c in $(port_scan_candidates); do
        port_adb_connect "$c"
        if [ "$(adb -s "$c" get-state 2>/dev/null)" = "device" ]; then
            PORT_SERIAL="$c"
            return 0
        fi
    done
    echo "no device at any of [$PORT_SERIAL_CANDIDATES], and none on the local subnet" >&2
    return 1
}

# port_serial -- print the address of the port.
#
# The first candidate that answers wins.  When none of them answers -- the
# port is still booting, or the network is down -- the first candidate is
# printed anyway, so a script that waits for the device can still start and
# wait.  ADB_SERIAL makes the list a single entry.
port_serial() {
    local c
    for c in $(port_known_devices); do
        printf '%s' "$c"
        return 0
    done
    for c in $PORT_SERIAL_CANDIDATES; do
        port_adb_connect "$c"
        if [ "$(adb -s "$c" get-state 2>/dev/null)" = "device" ]; then
            printf '%s' "$c"
            return 0
        fi
    done
    # A pinned address that does not answer is still the answer: the sweep is
    # for an address that has MOVED, and a pinned one has not moved -- it is
    # either up or gone.  Sweeping here is what wedged a whole swap (measured
    # 2026-11-15: the run sat in the sweep for four minutes with the device
    # connected and answering).
    if [ -n "${ADB_SERIAL:-}" ]; then
        printf '%s' "$ADB_SERIAL"
        return 0
    fi
    for c in $(port_scan_candidates); do
        port_adb_connect "$c"
        if [ "$(adb -s "$c" get-state 2>/dev/null)" = "device" ]; then
            printf '%s' "$c"
            return 0
        fi
    done
    printf '%s' "${PORT_SERIAL_CANDIDATES%% *}"
    return 0
}

# dismiss_desktop_panels -- close the AOPC desktop's floating panels.
#
# The desktop's panels -- the all-apps drawer, the action centre, the calendar
# -- are SystemUI windows that watch for a press outside themselves, which is
# how "a click away closes it" works (aopc-ui's OutsideTouch.kt).  A panel that
# holds the input focus KEEPS it: the app launched under one never gets the
# focus, its engine never starts, and it writes no log at all.
#
# Measured on 2026-12-06, with the all-apps drawer open: Call of Duty Mobile
# came up ("Displayed ... +15s331ms") and sat there for the whole watch -- no
# "onWindowFocusChanged", no "il2cpp path", no "SystemInfo CPU", no profile log
# -- so there was no verdict to read and the run measured nothing.  With the
# drawer dismissed, the same launch reached "EmulatorType is LeiDianX86" in
# the game's own log.
#
# The desktop dismisses its own panels when it launches an app
# (AllAppsLayout.launchApp -> dispatchDismiss), so a launch from the shell has
# to do the same or it is not the run the user gets.
#
# The press goes just outside the panel: the panel's own bounds are read from
# the window manager and the press lands diagonally off its corner -- outside
# the panel, so the panel sees the ACTION_OUTSIDE and closes, and away from
# the desktop's own icons.
dismiss_desktop_panels() {
    [ -n "$PORT_SERIAL" ] || PORT_SERIAL="$(port_serial)"
    local focusline hash attrs left top pw ph px py
    focusline=$(adb -s "$PORT_SERIAL" shell "dumpsys window | grep -m1 mCurrentFocus" 2>/dev/null | tr -d '\r') || true
    case "$focusline" in
        *com.android.systemui*) : ;;
        *) return 0 ;;   # nothing of the desktop's is in front
    esac
    hash=$(printf '%s' "$focusline" | sed -n 's/.*Window{\([0-9a-f]*\).*/\1/p') || true
    [ -n "$hash" ] || return 0
    attrs=$(adb -s "$PORT_SERIAL" shell "dumpsys window windows | grep -A6 \"Window{$hash }\" | grep -m1 mAttrs=" 2>/dev/null | tr -d '\r') || true
    read -r left top pw ph <<< "$(printf '%s' "$attrs" | sed -n 's/.*mAttrs={\(-*[0-9]*\),\(-*[0-9]*\)}{\(-*[0-9]*\)x\(-*[0-9]*\)}.*/\1 \2 \3 \4/p')" || true
    if [ -z "${pw:-}" ] || [ -z "${ph:-}" ]; then
        # The bounds could not be read: the middle of the screen is outside a
        # panel that sits in a corner, and on the desktop otherwise.
        px=960
        py=600
    else
        px=$((left + pw + 60))
        py=$((top + ph + 60))
    fi
    adb -s "$PORT_SERIAL" shell "input tap $px $py" >/dev/null 2>&1 || true
    sleep 1
    focusline=$(adb -s "$PORT_SERIAL" shell "dumpsys window | grep -m1 mCurrentFocus" 2>/dev/null | tr -d '\r') || true
    case "$focusline" in
        *com.android.systemui*)
            echo "warn: a desktop panel still holds the focus ($focusline)" >&2
            ;;
    esac
    return 0
}

# launch_fullscreen <pkg/activity> -- start an app fullscreen and immersive.
#
# Two things are needed, and neither is the default on this port:
#
#   * The AOPC desktop shell presents apps in a FREEFORM window inside its
#     "Desk" root task, the way a desktop presents windows.  A game that
#     measures its own screen (Call of Duty asks the platform for the screen
#     size and whether the screen is "too large") sees a different device
#     in a 1612x907 freeform window than in a 1920x1080 fullscreen one -- so
#     two runs of the same game are not comparable unless both are fullscreen.
#   * immersive.full=* hides the system bars, so the app gets the whole
#     display.
#
# Both are device state, not app state, so they are set here rather than in
# the game.
#
# WHY THERE IS NO `-W` HERE
#
# `am start -W` waits for the activity to be DISPLAYED and reports how long
# that took.  The wait is game-dependent — measured at 137 ms for Critical
# Strike 2 with a settle before the launch — and it is a wait the launcher
# cannot afford: the launch is run in the BACKGROUND precisely so that the
# injector can attach while the activity is still coming up, and the game's
# verdict lands about 11 s into the run.  A plain `am start` returns at once
# with "Starting: Intent …" and does not wait for the display.
#
# A caller that wants the wait asks for it: `launch_fullscreen <component>
# --wait`.
launch_fullscreen() {
    local component="$1" mode="${2:-}"
    # A class in the SHORT form (".GameApp") is not something `am` can
    # resolve: it expands the short name against the package and answers
    # "Error type 3 -- Activity class {pkg/pkg/.GameApp} does not exist"
    # (measured 2026-12-08, with com.supercell.brawlstars, whose launcher
    # activity the package manager prints in that short form).  The short
    # form means "the class in the app's own package", so it is expanded
    # here -- once, for every caller.
    #
    # A class that already carries ITS OWN package is a different form of the
    # same thing: "com.supercell.brawlstars/.GameApp" is the class of the app
    # com.supercell.brawlstars, and a caller that copied the class out of
    # `cmd package resolve-activity --brief` hands it over whole.  Prefixing
    # THAT with the package again gives
    # "com.supercell.brawlstars/com.supercell.brawlstars/.GameApp", whose
    # class part is not a class at all, and `am` answers "Error type 3 --
    # Activity class {...} does not exist" (measured 2026-12-08, on the run
    # that was supposed to measure Brawl Stars and measured the launch
    # instead).  So the class part is read for what it is:
    #
    #   ".Class"            the short form  -> the app's own package
    #   "other.pkg/.Class"  qualified      -> that package's own class
    #   "other.pkg.Class"   absolute       -> itself
    case "$component" in
        */*)
            local pkg="${component%%/*}" act="${component#*/}"
            case "$act" in
                */*)
                    local cpkg="${act%%/*}" ccls="${act#*/}"
                    case "$ccls" in
                        .*) act="$cpkg$ccls" ;;
                        *)  act="$ccls" ;;
                    esac
                    ;;
                .*) act="$pkg$act" ;;
            esac
            component="$pkg/$act"
            ;;
    esac
    # The address is resolved, not the list: adb takes one serial, and handing it the
    # whole list of the addresses the port has been seen on fails with "unknown host
    # service" (measured 2026-11-21).
    [ -n "$PORT_SERIAL" ] || PORT_SERIAL="$(port_serial)"
    adb -s "$PORT_SERIAL" shell "settings put global policy_control immersive.full=*" \
        >/dev/null 2>&1 || true
    # A desktop panel that holds the focus keeps the app launched under it from
    # ever getting it; see dismiss_desktop_panels().
    dismiss_desktop_panels
    if [ "$mode" = "--wait" ]; then
        adb -s "$PORT_SERIAL" shell "am start -W --windowingMode 1 -n $component"
    else
        adb -s "$PORT_SERIAL" shell "am start --windowingMode 1 -n $component"
    fi
}
