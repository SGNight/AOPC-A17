#!/bin/bash
# Robust adb wrapper for this port's device.
#
# The device lives on wifi and its adbd link drops every few minutes (the
# PC suspends, the AP roams it, or adbd is restarted by the framework). A bare
# `adb -s ... shell` then fails with "device offline" and the whole session
# derails on something that is not a real fault.
#
# adbx.sh reconnects (and waits for the device to come back) and then runs
# the requested command with the real adb. Exit status is adb's.
#
#   ./tools/adbx.sh shell getprop ro.hardware.vulkan
#   ./tools/adbx.sh root
#
# ADB_SERIAL overrides the default device.  The port is on wifi and its
# address comes from the AP's DHCP server, so it moves when the network
# changes.  The candidate list lives in port-device.sh, which also knows how
# to scan the local subnet: a second, hand-maintained list here is a list
# that goes stale and silently sends every push to nowhere.
set -u

# shellcheck source=port-device.sh
. "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/port-device.sh"

CANDIDATES="$PORT_SERIAL_CANDIDATES"
SERIAL=""
WAIT="${ADBX_WAIT:-120}"

want_state() {
    # "device" -> connected; anything else -> not ready
    [ -n "$SERIAL" ] && [ "$(adb -s "$SERIAL" get-state 2>/dev/null)" = "device" ]
}

reconnect() {
    local deadline=$(( SECONDS + WAIT ))
    local c
    for c in $CANDIDATES; do
        adb disconnect "$c" >/dev/null 2>&1
    done
    while [ $SECONDS -lt $deadline ]; do
        # port_connect already knows the rule: a pinned ADB_SERIAL is final,
        # and the subnet scan is only for an address that has MOVED.  This
        # loop used to carry its own copy of the candidate list and swept the
        # subnet on every pass, so a pinned address that was down cost a
        # four-minute sweep per pass -- and the wait is two minutes, so the
        # pin was never reported dead, only slow.
        if port_connect >/dev/null 2>&1; then
            SERIAL="$PORT_SERIAL"
            return 0
        fi
        sleep 3
    done
    echo "adbx: none of [$CANDIDATES] came back within ${WAIT}s" >&2
    return 1
}

if ! want_state; then
    reconnect || exit 1
fi

# The port's adbd comes back as the *shell* user after every reboot, so
# anything that needs root (writing under /data/adb, ptrace, reading
# /proc/<pid>/maps of another uid) has to ask for it again.  Doing that here
# once is cheaper than every tool rediscovering it.
ensure_root() {
    # Only for shell commands; `adb root` is a no-op otherwise.
    case "${1:-}" in
        shell|push|pull|root) ;;
        *) return 0 ;;
    esac
    local uid
    uid=$(adb -s "$SERIAL" shell 'id -u' 2>/dev/null | tr -d '\r')
    [ "$uid" = "0" ] && return 0
    adb -s "$SERIAL" root >/dev/null 2>&1 || return 0
    sleep 3
    reconnect >/dev/null 2>&1 || true
    sleep 1
    return 0
}

ensure_root "$@"

adb -s "$SERIAL" "$@"
rc=$?

# A command that outlived the link (long logcat pulls) can fail with the link
# dying underneath it; retry once on a fresh connection.
if [ $rc -ne 0 ] && ! want_state; then
    reconnect || exit $rc
    adb -s "$SERIAL" "$@"
    rc=$?
fi

exit $rc
