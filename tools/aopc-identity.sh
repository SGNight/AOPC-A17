#!/usr/bin/env bash
#
# aopc-identity.sh -- the port's identity, from a shell, without the keymapper.
#
#   tools/aopc-identity.sh list
#   tools/aopc-identity.sh arm <package>
#   tools/aopc-identity.sh disarm <package>
#   tools/aopc-identity.sh apply <table.env>
#   tools/aopc-identity.sh revert
#   tools/aopc-identity.sh runs [count]
#   tools/aopc-identity.sh status
#
# WHY IT EXISTS.  The identity is the port's own: the app list, the property
# table, and the control daemon that serves both.  The daemon's control socket
# is authorised by its uid map, and until now that map named ONE package: the
# Games Manager (the keymapper app).  So the only way to arm a game was to
# have that app open -- and the games the owner wants armed are exactly the
# ones the app is not open for.
#
# This tool talks to the SAME socket as root, so the port's identity can be
# armed, changed and read from a terminal.  A game added to the list here is
# armed at its next start, with no app running and no reboot.
#
# THE SOCKET.  /data/aopc/control.sock, one request and one reply per
# connection:
#
#     <VERB> [ARG]\n<len>\n<body>   ->   OK\n<len>\n<body>   or   ERR <reason>\n
#
# The request is staged in a file on the device: "su" does not pass stdin
# through, so a pipe would arrive as nothing at all.
#
# SPDX-License-Identifier: Apache-2.0

set -euo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$X86_ROOT"

info() { printf '  \033[0;36m%s\033[0m\n' "$*"; }
ok()   { printf '  \033[0;32mok\033[0m   %s\n' "$*"; }
warn() { printf '  \033[0;33mwarn\033[0m %s\n' "$*"; }
die()  { printf '  \033[0;31mFAIL\033[0m %s\n' "$*" >&2; exit 1; }

SERIAL="${ADB_SERIAL:-}"
if [ -z "$SERIAL" ]; then
    # shellcheck source=port-device.sh
    . "$X86_ROOT/tools/port-device.sh"
    port_connect || die "the port was not reachable -- set ADB_SERIAL=<host>:<port>"
fi

adb_() { adb -s "$SERIAL" "$@"; }

IDENTITY_DIR=/data/aopc/identity
APP_LIST="$IDENTITY_DIR/identity.apps"
UID_LIST="$IDENTITY_DIR/identity.uids"
TABLE="$IDENTITY_DIR/identity.env"
RUNS="$IDENTITY_DIR/runs.log"
SOCKET=/data/aopc/control.sock
REQUEST=/data/local/tmp/aopc-identity.req
USER_DIR=/storage/emulated/0/aopc

# ensure_root_authorised -- the daemon's map must name root, or every request
# is refused.
#
# The map is the daemon's authorisation and it is re-read on every accept, so
# this takes effect at once.  The seed writes the map at every boot and it
# carries root there too; this is the repair for a port that was booted from
# an image that predates that.
ensure_root_authorised() {
    local map
    map="$(adb_ exec-out 'su 0 cat /data/aopc/control.uids' 2>/dev/null | tr -d '\r' || true)"
    if printf '%s\n' "$map" | awk '$1 == "0" { found = 1 } END { exit found ? 0 : 1 }'; then
        return 0
    fi
    adb_ shell "su 0 sh -c 'printf \"0 root\\n\" >> /data/aopc/control.uids'" \
        >/dev/null 2>&1 || die "could not add root to /data/aopc/control.uids"
    warn "root was not in the control map: it is now"
}

# daemon_request <verb> [arg] [body-file] -- the reply's body on stdout.
#
# The reply is "OK" and the body, or "ERR" and the reason.  A reason is a
# failure: the daemon refused, and the tool says why.
#
# One temporary file for both directions: the request goes out from it, the
# reply comes back into it.  The cleanup is explicit -- a RETURN trap would
# outlive this function and fire on the NEXT function's return, with these
# variables already gone.
daemon_request() {
    local verb="$1"
    local arg="${2:-}"
    local body_file="${3:-}"
    local tmp status len

    tmp="$(mktemp)"

    if [ -n "$body_file" ]; then
        len="$(wc -c < "$body_file" | tr -d ' ')"
    else
        len=0
    fi
    {
        if [ -n "$arg" ]; then
            printf '%s %s\n' "$verb" "$arg"
        else
            printf '%s\n' "$verb"
        fi
        printf '%s\n' "$len"
        if [ -n "$body_file" ]; then
            cat "$body_file"
        fi
    } > "$tmp"

    adb_ push "$tmp" "$REQUEST" >/dev/null \
        || { rm -f "$tmp"; die "could not stage the request on the port"; }
    adb_ exec-out "su 0 sh -c 'nc -U $SOCKET < $REQUEST'" > "$tmp" 2>/dev/null || true
    adb_ shell rm -f "$REQUEST" >/dev/null 2>&1 || true

    status="$(head -1 "$tmp" | tr -d '\r')"
    case "$status" in
        OK)
            tail -n +3 "$tmp" | tr -d '\r'
            rm -f "$tmp"
            ;;
        ERR*)
            printf '%s\n' "$status" | tr -d '\r' >&2
            rm -f "$tmp"
            return 1
            ;;
        *)
            rm -f "$tmp"
            die "the daemon's reply was not understood: '$status'"
            ;;
    esac
}

usage() {
    sed -n '3,18p' "$0" | sed 's/^# \{0,1\}//'
}

cmd_list() {
    echo "the packages that carry the identity:"
    daemon_request READ "$APP_LIST" 2>/dev/null \
        | awk '!/^#/ && NF { printf "  %s\n", $0 }' || true
    echo
    echo "the same packages by their uid (the daemon publishes them):"
    if ! daemon_request READ "$UID_LIST" 2>/dev/null | awk 'NF { printf "  %s\n", $0 }'; then
        warn "no uid list yet -- the daemon publishes it with the path policy"
    fi
}

cmd_arm() {
    local pkg="${1:-}"
    [ -n "$pkg" ] || die "arm needs a package name"
    local list tmp
    list="$(daemon_request READ "$APP_LIST")" || die "could not read the app list"
    if printf '%s\n' "$list" | awk -v p="$pkg" '$0 == p { found = 1 } END { exit found ? 0 : 1 }'; then
        ok "$pkg already carries the identity"
        return 0
    fi
    tmp="$(mktemp)"
    printf '%s\n' "$list" > "$tmp"
    printf '%s\n' "$pkg" >> "$tmp"
    daemon_request WRITE "$APP_LIST" "$tmp" >/dev/null \
        || { rm -f "$tmp"; die "the daemon refused the list"; }
    rm -f "$tmp"
    ok "$pkg carries the identity from its next start"
}

cmd_disarm() {
    local pkg="${1:-}"
    [ -n "$pkg" ] || die "disarm needs a package name"
    local list tmp
    list="$(daemon_request READ "$APP_LIST")" || die "could not read the app list"
    tmp="$(mktemp)"
    printf '%s\n' "$list" | awk -v p="$pkg" '$0 != p' > "$tmp"
    daemon_request WRITE "$APP_LIST" "$tmp" >/dev/null \
        || { rm -f "$tmp"; die "the daemon refused the list"; }
    rm -f "$tmp"
    ok "$pkg carries no identity any more"
}

cmd_apply() {
    local file="${1:-}"
    [ -n "$file" ] || die "apply needs a table file"
    [ -f "$file" ] || die "no such file: $file"
    local name dest
    name="$(basename "$file")"
    dest="$USER_DIR/$name"
    adb_ shell mkdir -p "$USER_DIR" >/dev/null 2>&1 || true
    adb_ push "$file" "$dest" >/dev/null || die "could not put the table on the port"
    daemon_request APPLY "$dest" >/dev/null || die "the daemon refused the table"
    ok "the table is installed: it is in force at the next start of every armed app"
}

cmd_revert() {
    daemon_request REVERT >/dev/null || die "the daemon refused the revert"
    ok "the port's own table is back"
}

cmd_runs() {
    local count="${1:-20}"
    local tmp
    tmp="$(mktemp)"
    if ! daemon_request READ "$RUNS" > "$tmp" 2>/dev/null; then
        rm -f "$tmp"
        warn "no run record yet -- one line is written per armed process start"
        return 0
    fi
    tail -n "$count" "$tmp"
    rm -f "$tmp"
}

cmd_status() {
    echo "the app list:"
    daemon_request READ "$APP_LIST" 2>/dev/null \
        | awk '!/^#/ && NF { printf "  %s\n", $0 }' || true
    echo
    echo "the armed uids:"
    daemon_request READ "$UID_LIST" 2>/dev/null | awk 'NF { printf "  %s\n", $0 }' \
        || warn "no uid list yet"
    echo
    echo "the kernel's own armed set:"
    adb_ exec-out 'su 0 cat /proc/aopc/policy' 2>/dev/null | tr -d '\r' | sed -n 's/^# uid /  /p' || true
    echo
    echo "the run records:"
    cmd_runs 5
}

case "${1:-}" in
    ""|-h|--help|help) usage; exit 0 ;;
esac

# The daemon's map must name root, or every request is refused.
ensure_root_authorised

case "${1:-}" in
    list)   cmd_list ;;
    arm)    shift; cmd_arm "$@" ;;
    disarm) shift; cmd_disarm "$@" ;;
    apply)  shift; cmd_apply "$@" ;;
    revert) cmd_revert ;;
    runs)   shift; cmd_runs "$@" ;;
    status) cmd_status ;;
    *)      usage; die "unknown command: $1" ;;
esac
