#!/usr/bin/env bash
#
# refresh-control-uids.sh -- rewrite the control daemon's uid map on a running device.
#
#   tools/refresh-control-uids.sh [package ...]
#
# The daemon re-reads the map on every accept, so this takes effect immediately: no
# reboot, and no restart of the daemon. It is what a reinstall of the Games Manager
# needs, because a reinstall changes the app's uid.
#
# The map is read from the device's own package manager, so it is always the uid the
# package manager has, not the one a previous map remembered.
#
# The write needs root: /data/aopc is 0755 and root-owned, so the adb shell user
# (uid 2000) cannot create a file in it. The port's own convention for a root shell
# is "adb shell su 0 sh -c '...'", and the map is assembled on the host and copied
# into place with it, so no quoting has to survive two shells.
set -euo pipefail

X86_ROOT="${AOPC_PORT_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}"
cd "$X86_ROOT"

info() { printf '  \033[0;36m%s\033[0m\n' "$*"; }
ok()   { printf '  \033[0;32mok\033[0m   %s\n' "$*"; }
die()  { printf '  \033[0;31mFAIL\033[0m %s\n' "$*" >&2; exit 1; }

# The port's address moves with the network, so it is RESOLVED and never
# hard-coded, and every adb call below names it: a bare "adb" answers "more
# than one device" the moment a phone is on the host's USB as well, and the
# map would then be read from the wrong device.
# shellcheck source=port-device.sh
. "$X86_ROOT/tools/port-device.sh"
port_connect || die "the port was not reachable"

adb_() { adb -s "$PORT_SERIAL" "$@"; }

PACKAGES=("$@")
[ ${#PACKAGES[@]} -gt 0 ] || PACKAGES=(com.aopc.keymapper)

TMP="$(mktemp)"
trap 'rm -f "$TMP"' EXIT

# "package:com.example uid:10035" -> "10035 com.example". One line per authorised
# package; the daemon compares the first field against the caller's uid.
for pkg in "${PACKAGES[@]}"; do
    adb_ shell pm list packages -U "$pkg" 2>/dev/null \
        | tr -d '\r' \
        | sed -n 's/^package:\(.*\) uid:\([0-9][0-9]*\)$/\2 \1/p' >> "$TMP"
done

[ -s "$TMP" ] || die "the package manager named none of: ${PACKAGES[*]} -- is the app installed?"

# Root is in the map as well: the port's identity is driven from a terminal
# (tools/aopc-identity.sh) and the Games Manager app is not the only way to
# arm a game.  The map is the daemon's authorisation and it is re-read on
# every accept.
printf '0 root\n' >> "$TMP"

adb_ push "$TMP" /data/local/tmp/control.uids >/dev/null \
    || die "could not push the map to the device"

# The copy is atomic: a temporary file in the target directory and a rename over the
# old one. The daemon re-reads the map on every accept, and a truncated map would
# authorise the wrong uid.
adb_ shell "su 0 sh -c 'cp /data/local/tmp/control.uids /data/aopc/control.uids.tmp \
    && chmod 0644 /data/aopc/control.uids.tmp \
    && mv /data/aopc/control.uids.tmp /data/aopc/control.uids \
    && rm -f /data/local/tmp/control.uids'" >/dev/null 2>&1 \
    || die "could not write the map -- is the device rooted and is /data/aopc there?"

ok "the map now reads:"
adb_ shell "su 0 sh -c 'cat /data/aopc/control.uids'" 2>/dev/null | tr -d '\r' | sed 's/^/  /'
