#!/usr/bin/env bash
# grant-notification-listener.sh -- let the AOPC shell's notification list work.
#
# Why this exists
# ---------------
# The Action Center's notification column is fed by NotificationMirrorService, a
# NotificationListenerService that lives in the aopc-ui library.  The library is
# an android_library linked into SystemUI with static_libs -- it is NOT an app --
# so the component that actually runs is
#
#     com.android.systemui/com.aopc.systemui.actioncenter.NotificationMirrorService
#
# and not "com.aopc.systemui/...": there is no package called com.aopc.systemui
# on the device, so the command the manifest used to name could never have
# worked.
#
# The grant is DEVICE state, not image state.  Measured on the port: no file
# under /system/etc, /system_ext/etc or /product/etc mentions the service, so
# the grant does not travel with the image and a freshly flashed device shows
# "No notifications" in the Action Center forever.  This script does the grant
# and then checks that it landed.
#
# Usage:
#   tools/grant-notification-listener.sh            # the port, wherever it is
#   tools/grant-notification-listener.sh 192.168.1.51:33445
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
. "$ROOT/tools/port-device.sh"

COMPONENT="com.android.systemui/com.aopc.systemui.actioncenter.NotificationMirrorService"

info() { printf '== %s
' "$*"; }
ok()   { printf '   %s
' "$*"; }
warn() { printf '!! %s
' "$*" >&2; }
die()  { printf '!! %s
' "$*" >&2; exit 1; }

command -v adb >/dev/null 2>&1 || die "adb is not on PATH"

# An address given on the command line replaces the candidate list.
if [ $# -ge 1 ]; then
    ADB_SERIAL="$1"
    export ADB_SERIAL
fi

port_connect || die "the port is not reachable"
[ -n "$PORT_SERIAL" ] || PORT_SERIAL="$(port_serial)"
[ -n "$PORT_SERIAL" ] || die "no port address"

info "port: $PORT_SERIAL"
info "component: $COMPONENT"

listeners() {
    adb -s "$PORT_SERIAL" shell settings get secure enabled_notification_listeners 2>/dev/null |
        tr -d '' || true
}

current="$(listeners)"
[ -n "$current" ] || current="null"

if [ "$current" = "$COMPONENT" ]; then
    ok "already granted"
elif printf '%s' "$current" | grep -qF "$COMPONENT"; then
    ok "already granted (among others)"
else
    info "granting..."
    adb -s "$PORT_SERIAL" shell cmd notification allow_listener "$COMPONENT"
fi

# The platform writes the setting from its own handler, so the value lands a
# moment after the command returns.  Read it until it does: a script that reads
# it once would call a grant that worked a failure.
after=""
for _ in 1 2 3 4 5 6 7 8 9 10; do
    after="$(listeners)"
    if printf '%s' "$after" | grep -qF "$COMPONENT"; then
        break
    fi
    sleep 1
done

if printf '%s' "$after" | grep -qF "$COMPONENT"; then
    ok "enabled_notification_listeners: $after"
else
    die "the grant did not land (enabled_notification_listeners: ${after:-null})"
fi

# The listener is live only when the service is actually bound, so check the
# running services as well: the setting is the grant, the service is the truth.
sleep 1
if adb -s "$PORT_SERIAL" shell dumpsys notification 2>/dev/null | grep -q "NotificationMirrorService"; then
    ok "NotificationMirrorService is bound"
else
    warn "the service is not bound yet -- open the Action Center once and check it"
fi
