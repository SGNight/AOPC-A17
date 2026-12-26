#!/usr/bin/env bash
# Import a Panda Mouse Pro keymap into the AOPC key mapper.
#
# Panda keeps a per-game keymap in its own app data as JSON, and the port can
# read it. This pulls that file off the port, converts it with
# tools/keymapper/panda-keymap.py, and writes the result where the key mapper
# app looks for a layout -- the app's own maps directory, under the package's
# name and the profile's name.
#
# The file is Panda's, so the port has to be rooted to read it, and the
# key mapper's data directory has to keep its owner: the app cannot read a
# layout it cannot open, and it falls back to the catalogue's preset, which
# has no mouse bindings at all.
#
# The app reads the layout when its service starts, so the game has to be
# launched again for the import to take effect.
#
# usage:
#   ./tools/keymapper/panda-import.sh --pkg com.activision.callofduty.shooter \
#                                        [--profile desktop] [--mode N] [--dry-run]
#
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
# shellcheck source=../port-device.sh
. "$X86_ROOT/tools/port-device.sh"

PKG=""
PROFILE="desktop"
MODE=""
DRY_RUN=0

info() { printf '  \033[0;36m%s\033[0m\n' "$*"; }
ok()   { printf '  \033[0;32m%s\033[0m\n' "$*"; }
warn() { printf '  \033[0;33m%s\033[0m\n' "$*" >&2; }
die()  { printf 'panda-import: %s\n' "$*" >&2; exit 1; }

while [ $# -gt 0 ]; do
    case "$1" in
        --pkg)     PKG="${2:?--pkg needs a value}"; shift 2 ;;
        --profile) PROFILE="${2:?--profile needs a value}"; shift 2 ;;
        --mode)    MODE="${2:?--mode needs a value}"; shift 2 ;;
        --dry-run) DRY_RUN=1; shift ;;
        -h|--help) sed -n '2,18p' "$0"; exit 0 ;;
        *) die "unknown argument: $1" ;;
    esac
done

[ -n "$PKG" ] || die "no --pkg"

SERIAL="${AOPC_ADB_SERIAL:-}"
if [ -z "$SERIAL" ]; then
    SERIAL="$(port_serial)"
fi
ADB_SERIAL="$SERIAL"

PANDAS_FILE=/data/data/com.panda.mouse/files/keymap_cloud_config_json
APP_DIR=/data/user/0/com.aopc.keymapper

info "reading $PANDAS_FILE from $SERIAL"
SOURCE=/tmp/panda-keymap-cloud.json
adb -s "$SERIAL" shell "su 0 cat $PANDAS_FILE" > "$SOURCE" 2>/dev/null \
    || die "could not read Panda's keymap file (is the port rooted?)"
[ -s "$SOURCE" ] || die "Panda's keymap file came back empty"
ok "read $(wc -c < "$SOURCE") bytes"

OUT=/tmp/panda-layout.json
ARGS=(--input "$SOURCE" --pkg "$PKG" --out "$OUT")
[ -n "$MODE" ] && ARGS+=(--mode "$MODE")
python3 "$X86_ROOT/tools/keymapper/panda-keymap.py" "${ARGS[@]}"
[ -s "$OUT" ] || die "the conversion produced nothing"

if [ "$DRY_RUN" = "1" ]; then
    info "the layout would be:"
    cat "$OUT"
    exit 0
fi

MAP_DIR="$APP_DIR/files/maps/$PKG"
UID_="$(adb -s "$SERIAL" shell "stat -c %u $APP_DIR" | tr -dc '0-9')"
[ -n "$UID_" ] || die "the key mapper app is not installed"

info "writing $MAP_DIR/$PROFILE.json"
# The device parses the command line itself, so a nested quote is a trap
# here: the layout is pushed to a staging file and then moved into place by
# commands that carry no quoting of their own.
STAGE=/data/local/tmp/panda-layout.json
adb -s "$SERIAL" push "$OUT" "$STAGE" >/dev/null || die "could not push the layout"
adb -s "$SERIAL" shell "su 0 mkdir -p $MAP_DIR" >/dev/null || die "could not create the map directory"
# A layout that is already there is the player's own: it is kept beside the
# new one, so an import that turns out to be wrong is one command away from
# being undone.
if adb -s "$SERIAL" shell "su 0 test -f $MAP_DIR/$PROFILE.json" >/dev/null 2>&1; then
    adb -s "$SERIAL" shell "su 0 cp $MAP_DIR/$PROFILE.json $MAP_DIR/$PROFILE.json.bak" >/dev/null \
        || die "could not keep the old layout"
    info "the old layout is kept as $PROFILE.json.bak"
fi
adb -s "$SERIAL" shell "su 0 cp $STAGE $MAP_DIR/$PROFILE.json" >/dev/null || die "could not write the layout"
adb -s "$SERIAL" shell "su 0 rm -f $STAGE" >/dev/null 2>&1 || true
# The file has to belong to the app and carry the app's own context, or the
# app cannot read the layout it was given and falls back to the preset.
adb -s "$SERIAL" shell "su 0 chown -R $UID_:$UID_ $MAP_DIR" >/dev/null || die "could not set the owner"
adb -s "$SERIAL" shell "su 0 restorecon -R $MAP_DIR" >/dev/null 2>&1 \
    || warn "restorecon failed: the layout may not be readable by the app"

# The app has to be able to read it: a layout it cannot open is a layout it
# ignores, and the game would then run the catalogue's preset instead.
adb -s "$SERIAL" shell "su 0 cat $MAP_DIR/$PROFILE.json" 2>/dev/null \
    | tr -d '\r' | grep -q bindings || die "the app cannot read the layout it was given"
ok "the layout is written and readable"
info "launch the game again for it to take effect"
