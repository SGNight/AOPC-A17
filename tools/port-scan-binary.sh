#!/bin/bash
# port-scan-binary.sh -- read a file on the port without moving it here.
#
# The port's game is 275 MB of native library and 64 MB of metadata, and
# pulling either of them here to look at it fills the memory of the machine
# that does the looking. The file does not have to move at all: adb can
# stream it, and ripgrep reads a stream in a fixed buffer.
#
#     tools/port-scan-binary.sh <path-on-the-port> <pattern> [-i]
#
# The pattern is a regular expression, and the file is read as text, so a
# binary is fine. The output is the matches, one per line, with the count of
# each one in front of it.
#
# The file is never written to disk on either side: the bytes go from the
# port's flash to this pipe and out of it, and nothing else happens to
# them.
#
# usage: tools/port-scan-binary.sh <device-path> <pattern> [-i]
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/.."
. ./tools/port-device.sh

info() { printf '== %s\n' "$*"; }
ok()   { printf '   %s\n' "$*"; }
warn() { printf '!! %s\n' "$*" >&2; }
die()  { printf '!! %s\n' "$*" >&2; exit 1; }

PATH_ON_PORT=""
PATTERN=""
CASE=""
while [ $# -gt 0 ]; do
    case "$1" in
        -i) CASE="-i"; shift ;;
        -*) die "unknown option: $1" ;;
        *)
            if [ -z "$PATH_ON_PORT" ]; then
                PATH_ON_PORT="$1"
            elif [ -z "$PATTERN" ]; then
                PATTERN="$1"
            else
                die "too many arguments"
            fi
            shift
            ;;
    esac
done

[ -n "$PATH_ON_PORT" ] || die "usage: $0 <device-path> <pattern> [-i]"
[ -n "$PATTERN" ] || die "usage: $0 <device-path> <pattern> [-i]"

port_connect || die "the port is not reachable"
export ADB_SERIAL="$PORT_SERIAL"

info "streaming $PATH_ON_PORT out of $PORT_SERIAL"

# exec-out is binary safe: it does not go through the shell's line ending
# translation, so the bytes that arrive are the bytes that are there.
adb -s "$PORT_SERIAL" exec-out "su 0 cat '$PATH_ON_PORT'" \
    | rg -a -o $CASE -- "$PATTERN" \
    | sort | uniq -c | sort -rn

ok "done: the file was read, not copied"
