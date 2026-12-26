#!/usr/bin/env bash
# verify-adb-hiding.sh -- the port's adb debugging is not the games' business.
#
# The claim under test: a game on the port cannot learn that the port has adb
# debugging on.  The port keeps its adb -- it is the port's own door, and the
# owner drives the port over it -- but a phone with no debugging on answers
# "no" to both questions below, and the games have to get the phone's answer.
#
#   * Settings.Global.ADB_ENABLED.  The key is world readable, so an app that
#     asks about it learns that the port has adb debugging on.  The port's
#     answer to an app is "0" (the SettingsProvider, patch 0050); the port's
#     own side keeps the truth, because the framework's own services own the
#     state machine behind the key.
#
#     The reader is the port's OWN instrument: the Build Tester, which is
#     armed like a game and runs as an app, in the app's own domain.  Its
#     own line says what the app was told.
#
#   * /proc/net/unix.  The table carries the socket's path, and on this port
#     the path is "/dev/socket/adbd" -- the listener and the framework's own
#     connection to it.  The armed processes do not see the entry (kernel
#     patch 0031); the system's own table still carries it.
#
#     The reader is the GAME'S OWN UID, because that is the reader the claim
#     is about.
#
# The port's own side is read as well, and it is the negative control: if the
# port's own side cannot see its own adb either, then the port has been
# broken and not hidden.
#
# Usage:
#   ./tools/verify-adb-hiding.sh [--serial SERIAL] [--package PKG]
#
#   --package PKG   the game to read the socket table as
#                   (default: com.activision.callofduty.shooter)
#
# It reads and it changes nothing, except that it starts the probe.
set -uo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# The port is on wifi and its address comes from the AP's DHCP server, so it
# moves when the network changes: the candidate list lives in port-device.sh.
# shellcheck source=port-device.sh
. "$X86_ROOT/tools/port-device.sh"

SERIAL="${AOPC_ADB_SERIAL:-}"
PACKAGE="com.activision.callofduty.shooter"

info() { printf '  \033[0;36m%s\033[0m\n' "$*"; }
ok()   { printf '  \033[0;32m%s\033[0m\n' "$*"; }
warn() { printf '  \033[0;33m%s\033[0m\n' "$*" >&2; }
die()  { printf 'verify-adb-hiding: %s\n' "$*" >&2; exit 1; }

while [ $# -gt 0 ]; do
    case "$1" in
        --serial)  SERIAL="${2:?--serial needs a value}"; shift 2 ;;
        --package) PACKAGE="${2:?--package needs a value}"; shift 2 ;;
        -h|--help) sed -n '2,40p' "$0"; exit 0 ;;
        *) die "unknown argument: $1" ;;
    esac
done

if [ -z "$SERIAL" ]; then
    port_connect || die "the port is not reachable"
    SERIAL="$PORT_SERIAL"
fi
export ADB_SERIAL="$SERIAL"

adb_() { adb -s "$SERIAL" "$@"; }
sh_()  { adb_ shell "$@" 2>/dev/null | tr -d '\r'; }

# A command as a given uid.  The port's root is "su 0", and su takes the
# user, the group and the supplementary groups in one comma separated word.
as_uid() {  # $1 = uid, $2 = the command
    adb_ shell "su $1,$1,$1 sh -c '$2'" 2>/dev/null | tr -d '\r'
}

adb_ wait-for-device >/dev/null
ok "port $SERIAL"

UID_LINE="$(sh_ "cmd package list packages -U $PACKAGE")"
APP_UID="$(printf '%s' "$UID_LINE" | grep -o 'uid:[0-9]*' | head -1 | cut -d: -f2)"
[ -n "$APP_UID" ] || die "the package $PACKAGE is not installed"
info "game $PACKAGE, uid $APP_UID"

fails=0

# --- the settings key, as an app -----------------------------------------------------
#
# The port's own instrument: the Build Tester is armed like a game and runs
# as an app, and its own line says what the app was told.
adb_ logcat -c
sh_ "am force-stop aopc.osarch.probe" >/dev/null
sh_ "am start -n aopc.osarch.probe/aopc.osarch.probe.ProbeActivity" >/dev/null
PROBE_LINE=""
for _ in $(seq 1 20); do
    sleep 1
    PROBE_LINE="$(adb_ logcat -d -s AOPC-OSARCH 2>/dev/null | tr -d '\r' \
        | grep -m1 'settings:' | sed 's/.*settings: //')"
    [ -n "$PROBE_LINE" ] && break
done
info "the app reads: ${PROBE_LINE:-<the probe said nothing>}"
if [ -z "$PROBE_LINE" ]; then
    warn "the probe did not report: the installed probe is an old build"
    fails=$((fails + 1))
elif printf '%s' "$PROBE_LINE" | grep -q 'adb_enabled=0'; then
    ok "the app is told the port has no adb debugging on"
else
    warn "the app reads '$PROBE_LINE': the port's adb debugging is visible to it"
    fails=$((fails + 1))
fi

# The port's own side: the truth.  The framework writes this key at boot
# and watches it, and it starts adbd and stops it -- so this read has to
# keep answering 1, or the port has lost its own door.
SHELL_ADB="$(sh_ 'settings get global adb_enabled')"
info "the port reads Settings.Global.ADB_ENABLED = '$SHELL_ADB'"
if [ "$SHELL_ADB" = "1" ]; then
    ok "the port's own side still knows it has adb"
else
    warn "the port's own side reads '$SHELL_ADB': the port's adb state machine is not intact"
    fails=$((fails + 1))
fi

# --- the socket table, as the game ----------------------------------------------------
#
# The game's own read: no line may name the adbd.
GAME_ADBD_LINES="$(as_uid "$APP_UID" 'cat /proc/net/unix' | grep -c 'socket/adbd')"
info "the game reads /proc/net/unix: $GAME_ADBD_LINES line(s) name the adbd"
if [ "$GAME_ADBD_LINES" = "0" ]; then
    ok "the game does not see the adbd's socket"
else
    warn "the game sees $GAME_ADBD_LINES line(s) that name /dev/socket/adbd"
    fails=$((fails + 1))
fi

# The port's own side: the table still carries it, because the framework's
# own services and the port's own tools read it too.
ROOT_ADBD_LINES="$(adb_ shell "su 0 sh -c 'cat /proc/net/unix'" 2>/dev/null | tr -d '\r' | grep -c 'socket/adbd')"
info "the system's own table has $ROOT_ADBD_LINES line(s) that name the adbd"
if [ "$ROOT_ADBD_LINES" -ge 1 ]; then
    ok "the port's own table still carries the adbd"
else
    warn "the system's own table does not carry the adbd either: the port's adb is not running"
    fails=$((fails + 1))
fi

# --- the verdict ----------------------------------------------------------------------
if [ "$fails" -eq 0 ]; then
    ok "the port's adb debugging is hidden from the games"
    exit 0
fi
warn "$fails check(s) failed"
exit 1
