#!/usr/bin/env bash
# touchscreen-state.sh -- what does the port's touch screen look like right now?
#
# The port carries a touch screen (frameworks/base patch 0047) and the point
# of it is that an app cannot tell it from a panel: it has a name, a phys, a
# bus and a place in the device list, and the framework calls it a physical
# device. This prints those answers and then checks them, so a change that
# takes one of them away shows up here instead of in a game.
#
#   tools/touchscreen-state.sh
#
# The answers come from dumpsys input (the device list), from
# /proc/bus/input/devices (the bus and the phys) and from pm list features
# (what the system declares). The checks are the ones that matter:
#
#   the panel is in the device list, under its own name
#   the framework calls it a physical device and not a virtual one
#   the bus it reports is the i2c bus its phys claims
#   the display says "finger", so an app sees a touch screen
#   the system declares the five touch features a real phone declares
#
# The bus and the physical-device check need an image that carries the
# patches: the port answers them with the old values until one does.
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/.."
. ./tools/port-device.sh

info() { printf '== %s\n' "$*"; }
ok()   { printf '   %s\n' "$*"; }
warn() { printf '!! %s\n' "$*" >&2; }
die()  { printf '!! %s\n' "$*" >&2; exit 1; }

port_connect || die "the port is not reachable"
export ADB_SERIAL="$PORT_SERIAL"

# Every answer is read into a variable first and searched afterwards. A pipe
# into grep -m1 or head ends the reader early, and the writer on the other
# side of it dies of SIGPIPE, which a script with pipefail on reads as a
# failure of the whole command.
sh() {
    adb -s "$PORT_SERIAL" shell "$1" | tr -d '\r'
}

# The name the panel carries. It is a property and it can be changed on a
# running port, so it is read here rather than written down.
NAME="$(sh 'getprop persist.aopc.touchscreen_name')"
[ -n "$NAME" ] || NAME="Samsung SM-X910 Touchscreen"

FAILED=0
check() {
    # check <what> <expected> <actual>
    if [ "$2" = "$3" ]; then
        ok "$1: $3"
    else
        warn "$1: expected '$2', got '$3'"
        FAILED=1
    fi
}

info "the touch screen in the device list"
DUMP="$(sh 'dumpsys input')"
PANEL="$(printf '%s\n' "$DUMP" | awk -v name="$NAME" '
    $0 ~ "Device [0-9-]+: " name { inblock = 1 }
    inblock && /^  Device [0-9-]+:/ && $0 !~ name { inblock = 0; next }
    inblock { print }')"
[ -n "$PANEL" ] || die "no device named '$NAME' in the device list"
printf '%s\n' "$PANEL" | sed -n '1,20p'
echo

info "what the system says about the display"
WINDOW="$(sh 'dumpsys window')"
CONF="$(printf '%s\n' "$WINDOW" | grep -o 'mGlobalConfiguration={[^}]*}' | sed -n '1p')"
printf '%s\n' "$CONF"
echo

info "the features the system declares"
FEATURES="$(sh 'pm list features' | grep -Ei 'touchscreen|faketouch' || true)"
printf '%s\n' "$FEATURES"
echo

info "the bus and the phys"
PROC="$(sh 'cat /proc/bus/input/devices' | grep -B4 -A4 "$NAME" || true)"
printf '%s\n' "$PROC"
echo

info "the checks"
BUS="$(printf '%s\n' "$PROC" | grep -o 'Bus=[0-9a-f]*' | sed -n '1p' | cut -d= -f2 || true)"
VIRTUAL="$(printf '%s\n' "$PANEL" | grep -o 'IsVirtualDevice: [a-z]*' | sed -n '1p' | cut -d' ' -f2 || true)"

check "the framework calls it a physical device" "false" "${VIRTUAL:-none}"
check "the bus is the i2c bus its phys claims" "0018" "${BUS:-none}"
check "the display says finger" "finger" \
    "$(printf '%s' "$CONF" | grep -q ' finger ' && echo finger || echo none)"
# The five a real phone declares: a real phone measured on
# 2026-12-05 answers pm list features with exactly these.
for feature in \
    android.hardware.touchscreen \
    android.hardware.touchscreen.multitouch \
    android.hardware.touchscreen.multitouch.distinct \
    android.hardware.touchscreen.multitouch.jazzhand \
    android.hardware.faketouch
do
    check "the system declares $feature" "1" \
        "$(printf '%s\n' "$FEATURES" | grep -c "feature:$feature\$" || true)"
done

echo
if [ "$FAILED" -eq 0 ]; then
    ok "the panel reads like a panel"
else
    warn "something does not read like a panel -- see the lines above"
fi
exit "$FAILED"
