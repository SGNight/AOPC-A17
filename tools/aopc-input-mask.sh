#!/bin/bash
# aopc-input-mask.sh -- tell one app to see a tablet's input devices.
#
# The port is a tablet and it is played with a mouse and a keyboard, and an
# app that enumerates the input devices finds both. A tablet has neither.
# The framework patch that hides them from one app reads a property per
# uid, and this sets it:
#
#     tools/aopc-input-mask.sh com.activision.callofduty.shooter on
#     tools/aopc-input-mask.sh com.activision.callofduty.shooter off
#     tools/aopc-input-mask.sh com.activision.callofduty.shooter show
#
# The property is persist.aopc.input.<uid>.hide_input=1.  It used to say
# "emulator" (persist.aopc.emulator., with the other fork's
# persist.teambr.emulator. read beside it), and a property name is a thing an
# app READS -- it is in the answer of getprop -- so the port's own switch must
# not carry the word the anti-cheat looks for.
#
# The rename is MEASURED on the port (2026-12-19): the dispatcher reads
# persist.aopc.input. and nothing else, so this script sets the new name
# only.  The port's identity table still declares the old names absent: that
# is the guard, not a second switch.
#
# It has to be set BEFORE the app starts: the framework reads it once per
# process, and the process is the app. So this script does not start the
# game -- it says so, and the game is started after.
#
# usage: tools/aopc-input-mask.sh <package|uid> on|off|show
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/.."
. ./tools/port-device.sh

info() { printf '== %s\n' "$*"; }
ok()   { printf '   %s\n' "$*"; }
warn() { printf '!! %s\n' "$*" >&2; }
die()  { printf '!! %s\n' "$*" >&2; exit 1; }

TARGET="${1:-}"
ACTION="${2:-}"
[ -n "$TARGET" ] && [ -n "$ACTION" ] || die "usage: $0 <package|uid> on|off|show"
case "$ACTION" in
    on|off|show) ;;
    *) die "the action is on, off or show" ;;
esac

port_connect || die "the port is not reachable"
export ADB_SERIAL="$PORT_SERIAL"

# The uid of a package, read from the package manager itself.
uid_of_package() {
    adb -s "$PORT_SERIAL" shell "cmd package list packages -U $1" 2>/dev/null \
        | tr -d '\r' \
        | sed -n 's/^package:.* uid:\([0-9]*\).*/\1/p' \
        | head -1
}

# UID is a readonly variable in bash -- the user id -- so the app's uid
# gets another name.
#
# A target that is NOTHING BUT DIGITS is the uid.  A target with a digit in
# it is still a package name: "com.miraclegames.farlight84" carries an 84 and
# it is not the uid 84, and reading it as one wrote the switch under the
# package's name -- a name the framework never reads, so the blindfold did
# nothing and the script said it had done something.
case "$TARGET" in
    ''|*[!0-9]*) APP_UID="$(uid_of_package "$TARGET")" ;;
    *)           APP_UID="$TARGET" ;;
esac
[ -n "$APP_UID" ] || die "no uid for $TARGET: $TARGET is not an installed package and not a uid"

PROPERTY="persist.aopc.input.$APP_UID.hide_input"

# The table has to hide the switch's name from the app, or the app reads it:
# the name is in the answer of getprop, and the port's own table is what says
# "this name is not there" for the apps on the app list.
#
# The table carries the SHAPE of the name and not the uids: the line is
# "absent.persist.aopc.input.*.hide_input", and the reader (the bionic patch
# 0010) matches a pattern by its prefix and its suffix.  A check that greps
# for the literal name therefore says "the table does not hide it" for every
# uid in the port -- a false alarm on a line that covers them all.  So the
# check matches the way the reader matches.
table_hides() {
    local name="$1" line pattern prefix suffix
    while IFS= read -r line; do
        pattern="${line#absent.}"
        case "$pattern" in
            *'*'*)
                # The reader (the bionic patch 0010) takes the FIRST star: the
                # text before it is the prefix, and everything after it is the
                # suffix -- a second star is part of the suffix.
                prefix="$(printf '%s' "$pattern" | awk -F'*' '{print $1}')"
                suffix="${pattern#"$prefix"\*}"
                [ "${#name}" -ge "$(( ${#prefix} + ${#suffix} ))" ] || continue
                [ "${name:0:${#prefix}}" = "$prefix" ] || continue
                if [ -z "$suffix" ]; then
                    return 0
                fi
                [ "${name: -${#suffix}}" = "$suffix" ] && return 0
                ;;
            *)
                [ "$pattern" = "$name" ] && return 0
                ;;
        esac
    done < <(adb -s "$PORT_SERIAL" shell "su 0 sh -c 'grep \"^absent\\.\" /data/aopc/identity/identity.env'" 2>/dev/null | tr -d '\r')
    return 1
}

case "$ACTION" in
    show)
        value="$(adb -s "$PORT_SERIAL" shell "getprop $PROPERTY" | tr -d '\r')"
        info "$PROPERTY = ${value:-<unset>}"
        if [ "${value:-0}" = "1" ]; then
            ok "the app is blind to the mouse and the keys"
        else
            ok "the app sees every input device"
        fi
        ;;
    on)
        adb -s "$PORT_SERIAL" shell "setprop $PROPERTY 1" || die "setprop failed"
        # The write is read back: a switch that was written under the wrong
        # name looks exactly like a switch that was written and did not take.
        value="$(adb -s "$PORT_SERIAL" shell "getprop $PROPERTY" | tr -d '\r')"
        [ "$value" = "1" ] || die "the property was not set: $PROPERTY is '${value:-unset}'"
        ok "$PROPERTY = 1"
        if ! table_hides "$PROPERTY"; then
            warn "the port's identity table does not declare $PROPERTY absent: the app can
     read the switch, and the name carries the port's own name.  Add the line
     absent.$PROPERTY
     to android_17/device/aopc/aopc/identity/identity.env (and to the key mapper's
     four profiles), and the table on the port with tools/identity-hotswap.sh."
        fi
        warn "the app has to be started again: the property is read once per process"
        ;;
    off)
        adb -s "$PORT_SERIAL" shell "setprop $PROPERTY 0" || die "setprop failed"
        value="$(adb -s "$PORT_SERIAL" shell "getprop $PROPERTY" | tr -d '\r')"
        [ "$value" = "0" ] || die "the property was not cleared: $PROPERTY is '${value:-unset}'"
        ok "$PROPERTY = 0"
        warn "the app has to be started again: the property is read once per process"
        ;;
esac
