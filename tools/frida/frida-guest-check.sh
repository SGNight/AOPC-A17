#!/usr/bin/env bash
# frida-guest-check.sh -- the ONE frida test on this port.
#
#   ./tools/frida/frida-guest-check.sh                      # the whole experiment
#   ./tools/frida/frida-guest-check.sh --pkg com.rovio.baba  # another arm64 title
#   ./tools/frida/frida-guest-check.sh --no-game             # only the host-side half
#   ./tools/frida/frida-guest-check.sh --keep-server         # leave the server up
#
# WHY THIS SCRIPT EXISTS
# ---------------------
# The port carries 30-odd frida payloads that were each written for one
# measurement, and every one of them fails the same way against a game: the
# guest process dies two seconds after the attach.  Run one after another and
# the only thing they teach is the crash.
#
# This script runs the ONE experiment that answers the question, and it
# answers it with a CONTROL:
#
#   A. the CONTROL  -- a payload that installs NOTHING (a timer) is attached
#                      to the game.  If the game still dies, the agent's
#                      presence is what kills it, and no hook is to blame.
#   B. the AGENT    -- the same server, the same agent, against
#                      system_server, with real hooks installed.  If this one
#                      works, the agent is fine and the TARGET is the problem.
#
#   The two answers together are the verdict.  Without the control, a crash
#   only ever says "something failed"; with it, the crash says which thing.
#
# WHAT IT PROVES (measured on this port, 2026-12-02, kernel 7.3.7)
# ---------------------------------------------------------------
#   A: the game dies with SIGSEGV / SEGV_MAPERR / fault addr 0x58, every
#      frame in the agent's own mapping.
#   B: all thirteen hooks of the ported bypass script install against
#      system_server and the event loop answers.
#   => Frida cannot instrument a houdini guest process here.  The module
#      (tools/aopc-spoof) is the only instrument that can be in place before
#      the anti-cheat scans.
#
# THE TRAPS IT STEPS OVER
# -----------------------
#   * ATTACH, never SPAWN.  A frida spawn poisons the zygote for every app
#     forked afterwards (docs/18-frida.md).
#   * WAIT FOR HOUDINI.  libhoudini walks the linker's so_list when the guest
#     libraries load, and the agent is an extra entry in that list: attaching
#     too early kills the process in __dl_solist_get_head, which looks like a
#     game crash and is not one.  tools/game-launch.sh does the waiting.
#   * CLEAN UP THE SERVER.  The server's own file is a detection surface
#     (ACE reads four paths for it), so the binary is moved off the default
#     path, not only stopped.
set -euo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$X86_ROOT"

# The scripts are the executable truth; do not let an editor's grep shim into
# their output.
unset -f grep egrep fgrep 2>/dev/null || true

PKG=com.activision.callofduty.shooter
SECS=45
RUN_GAME=1
KEEP_SERVER=0

info() { printf '== %s\n' "$*"; }
ok()   { printf '   ok: %s\n' "$*"; }
warn() { printf '   warn: %s\n' "$*" >&2; }
die()  { printf '   die: %s\n' "$*" >&2; exit 1; }

while [ $# -gt 0 ]; do
    case "$1" in
        --pkg)        PKG="$2"; shift 2 ;;
        --seconds)    SECS="$2"; shift 2 ;;
        --no-game)    RUN_GAME=0; shift ;;
        --keep-server) KEEP_SERVER=1; shift ;;
        -h|--help)    sed -n '2,45p' "$0"; exit 0 ;;
        *)            die "unknown argument: $1" ;;
    esac
done

. "$X86_ROOT/tools/port-device.sh"

WORK="$(mktemp -d "${TMPDIR:-/tmp}/aopc-frida-check-XXXXXX")"
# The run's artefacts are kept: the tombstone is the evidence, and it is the
# one thing a reader will want to look at afterwards.

# --- the two payloads ------------------------------------------------------
# Written here rather than kept as files, so this script is the whole test:
# nothing to point at, nothing to go stale.

cat > "$WORK/control.js" <<'JS'
// The control: NO hooks at all.  A timer, so the agent's event loop is proven
// to be running and the log says how long the process survived the attach.
'use strict';
console.log("[control] pid " + Process.id + " frida " + Frida.version);
console.log("[control] no hooks installed -- the agent's presence is all there is");
var ticks = 0;
setInterval(function () {
    ticks++;
    console.log("[control] alive, tick " + ticks);
}, 1000);
JS

cat > "$WORK/hooked.js" <<'JS'
// The other half: real hooks, in a process that can hold them.
'use strict';
console.log("[hooked] pid " + Process.id + " frida " + Frida.version);

function findExport(name) {
    try {
        if (typeof Module.getGlobalExportByName === 'function') {
            return Module.getGlobalExportByName(name);
        }
    } catch (e) { /* fall through */ }
    try {
        return Process.getModuleByName("libc.so").findExportByName(name);
    } catch (e) {
        return null;
    }
}

var installed = [];
var hits = 0;
function hook(name) {
    var p = findExport(name);
    if (!p) { console.log("[hooked] MISSING " + name); return; }
    try {
        Interceptor.attach(p, { onEnter: function () { hits++; } });
        installed.push(name);
        console.log("[hooked] installed " + name);
    } catch (e) {
        console.log("[hooked] FAILED " + name + ": " + e);
    }
}
["__system_property_get", "open", "openat", "getauxval", "uname"].forEach(hook);
console.log("[hooked] hooks installed: " + installed.length + " (" + installed.join(",") + ")");
setInterval(function () { console.log("[hooked] alive, hits=" + hits); }, 2000);
JS

# --- preflight -------------------------------------------------------------
port_connect || die "the port is not reachable (tools/port-device.sh knows its addresses)"
export ADB_SERIAL="$PORT_SERIAL"
info "port $ADB_SERIAL"

command -v python3.11 >/dev/null 2>&1 || die "python3.11 is not on PATH (the frida client needs it)"

info "starting the frida server"
./tools/frida/frida.sh up > "$WORK/frida-up.txt" 2>&1 || { cat "$WORK/frida-up.txt"; die "the frida server did not come up"; }
ok "the server is up ($(./tools/frida/frida.sh status 2>/dev/null | sed -n 's/.*frida-server pid \([0-9]*\).*/pid \1/p' | head -1))"

# --- B: the agent against a process that can hold it -----------------------
info "B: the agent against system_server (hooks must install)"
SS_PID="$(adb -s "$ADB_SERIAL" shell 'pidof system_server' 2>/dev/null | tr -d '\r' | awk '{print $1}')"
[ -n "$SS_PID" ] || die "no system_server on the device"
timeout $(( SECS + 20 )) python3.11 tools/frida/frida-run.py --serial "$ADB_SERIAL" "$SS_PID" "$WORK/hooked.js" \
    --timeout "$SECS" > "$WORK/host-side.txt" 2>&1 || true
HOST_HOOKS="$(sed -n 's/.*hooks installed: \([0-9]*\).*/\1/p' "$WORK/host-side.txt" | head -1)"
HOST_HITS="$(sed -n 's/.*alive, hits=\([0-9]*\).*/\1/p' "$WORK/host-side.txt" | tail -1)"
if [ -n "$HOST_HOOKS" ] && [ "$HOST_HOOKS" -gt 0 ]; then
    ok "the agent works: $HOST_HOOKS hooks installed, $HOST_HITS hits in the window"
    AGENT_OK=1
else
    warn "the agent did not install any hook against system_server either:"
    sed 's/^/        /' "$WORK/host-side.txt" | head -20
    AGENT_OK=0
fi

# --- A: the control against the guest --------------------------------------
GUEST_CRASHED=0
GUEST_SIG=""
GUEST_FRAMES=""
if [ "$RUN_GAME" = 1 ]; then
    info "A: the control against $PKG (zero hooks -- the agent's presence is all there is)"
    ./tools/games/game-launch.sh --pkg "$PKG" --seconds "$SECS" --inject "$WORK/control.js" \
        > "$WORK/guest.txt" 2>&1 || true

    GUEST_SIG="$(sed -n 's/.*Fatal signal \(.*\)$/\1/p' "$WORK/guest.txt" | head -1)"
    GUEST_PID="$(sed -n 's/.*attach injector to pid \([0-9]*\).*/\1/p' "$WORK/guest.txt" | head -1)"

    # The tombstone is the evidence: the frames name who crashed.
    #
    # ONLY THE FIRST BACKTRACE BLOCK is the crashing thread's.  A tombstone
    # carries one block per thread, and the other threads are sitting in the
    # module's own mapping -- so a count taken over the whole file answers a
    # different question than the one being asked.
    if [ -n "$GUEST_PID" ]; then
        PAT="pid: $GUEST_PID,"
        TS="$(adb -s "$ADB_SERIAL" shell "grep -l '$PAT' /data/tombstones/tombstone_* 2>/dev/null | grep -v '[.]pb$' | head -1" 2>/dev/null | tr -d '\r' | head -1)"
        if [ -n "$TS" ]; then
            adb -s "$ADB_SERIAL" shell "cat $TS" > "$WORK/tombstone.txt" 2>/dev/null || true
            awk '/^backtrace:/{f=1;next} f&&/^[[:space:]]*$/{exit} f' "$WORK/tombstone.txt" > "$WORK/frames.txt" || true
            GUEST_FRAMES="$(sed -n 's/^[[:space:]]*#[0-9][0-9] pc [^[:space:]]*[[:space:]]*\([^[:space:]]*\).*/\1/p' "$WORK/frames.txt" | head -1)"
            GUEST_FRAME_COUNT="$(grep -c '^[[:space:]]*#[0-9][0-9] pc ' "$WORK/frames.txt" || true)"
            GUEST_AGENT_FRAMES="$(grep -c 'frida-agent' "$WORK/frames.txt" || true)"
            GUEST_FAULT="$(sed -n 's/.*fault addr \(0x[0-9a-f]*\).*/\1/p' "$WORK/tombstone.txt" | head -1)"
        fi
    fi

    if [ -n "$GUEST_SIG" ]; then
        GUEST_CRASHED=1
        warn "the guest died: $GUEST_SIG"
        [ -n "${GUEST_FAULT:-}" ] && warn "fault addr $GUEST_FAULT"
        [ -n "$GUEST_FRAMES" ] && warn "frame #00 is in $GUEST_FRAMES"
        [ -n "${GUEST_FRAME_COUNT:-}" ] && warn "${GUEST_FRAME_COUNT} frame(s) in the crashing thread's backtrace, ${GUEST_AGENT_FRAMES:-0} of them in the agent's own mapping"
    else
        ok "the guest survived the attach"
    fi
else
    info "A: skipped (--no-game)"
fi

# --- the verdict -----------------------------------------------------------
echo
info "the verdict"
if [ "$GUEST_CRASHED" = 1 ] && [ "$AGENT_OK" = 1 ]; then
    cat <<'EOT'
   The guest dies and the agent works elsewhere, so it is the AGENT'S PRESENCE
   in a houdini guest process that kills it -- not a hook, and not the script.

   => Frida is out for a game on this port.  The only instrument that can be
      in place before the anti-cheat scans is the module (tools/aopc-spoof).
EOT
elif [ "$GUEST_CRASHED" = 1 ]; then
    cat <<'EOT'
   The guest died AND the agent failed against system_server too: this is the
   "the server's injector has gone bad" failure, not the guest.  Reboot the
   port and run this again (docs/18-frida.md, "the server's injector").
EOT
    exit 1
else
    cat <<'EOT'
   The guest SURVIVED a zero-hook attach.  That is new: it means the agent is
   no longer fatal here, and the old payloads are worth another run.
EOT
fi

# --- cleanup ---------------------------------------------------------------
if [ "$KEEP_SERVER" = 1 ]; then
    warn "leaving the server up (--keep-server); the binary is still a detection surface"
else
    info "taking the server down (its binary leaves the detection path too)"
    ./tools/frida/frida.sh down > "$WORK/frida-down.txt" 2>&1 || true
    ok "the server is stopped"
fi

info "the run's artefacts (the tombstone, the injector logs) are in $WORK"
