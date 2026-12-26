#!/usr/bin/env bash
# Host-side Frida against this port's own device.
#
#   ./tools/frida/frida.sh up              push frida-server (if needed) and start it
#   ./tools/frida/frida.sh down            stop it
#   ./tools/frida/frida.sh restart         stop it and start a fresh one
#   ./tools/frida/frida.sh status          is it running, what is the debug env
#   ./tools/frida/frida.sh check           liveness self-test: does the agent run?
#   ./tools/frida/frida.sh ps              frida-ps -U  (process list)
#   ./tools/frida/frida.sh trace -i vulkan ...   frida-trace -U ...
#   ./tools/frida/frida.sh repl -n com.rovio.baba -l hook.js   frida -U ...
#   ./tools/frida/frida.sh run 1260 hook.js    a JS file, Java bridge wired up
#   ./tools/frida/frida.sh objection -n com.android.launcher3 run env
#                                       objection (sensepost), same server
#
# Nothing is installed into the image: the server lives in /data/local/tmp and a
# reboot removes it. That is deliberate -- attached root instrumentation on a
# booted device is a debugging posture, not something to ship.
#
# The ABI that matters is the kernel's, not the APK's: com.rovio.baba installs
# arm64-v8a but its process is x86_64 with houdini translating the guest, so the
# x86_64 server attaches and hooks libvulkan.so, libgui, HWUI and system_server.
# Hooks inside the translated Unity engine itself are a different, unsolved
# problem. The pinned server is described in docs/18-frida.md ("The pins").
#
# Function tracing is usually the fastest way in:
#   ./tools/frida/frida.sh trace -i vkCreateSwapchainKHR -n com.launcher3
#
# Environment:
#   ADB_SERIAL=192.168.0.2:33445   device to use (default: adb's only device)
#   FRIDA_VENV=~/.venvs/frida        python env holding frida-tools
#   AOPC_FRIDA_SERVER=<path>         server to push instead of the pinned one
#                                    (a patched build of your own)
#   AOPC_FRIDA_REMOTE=<path>         where the pushed server lives on the device
#                                    (default /data/local/tmp/.aopc/svc --
#                                    a root-only, dot-named directory, because
#                                    a game that can list it can name the
#                                    binary; see cmd_up)
#   AOPC_FRIDA_HIDDEN_DIR=<path>     that directory (default
#                                    /data/local/tmp/.aopc)
set -uo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
# The server to push.  The repo does not fetch it: the pinned build is
# described in docs/18-frida.md ("The pins") and the binary is expected at
# out/frida/frida-server.  AOPC_FRIDA_SERVER points the tooling at another
# build without touching the pin, for example:
#
#     AOPC_FRIDA_SERVER="$X86_ROOT/out/frida/frida-server" \
#         ./tools/frida/frida.sh up
SERVER="${AOPC_FRIDA_SERVER:-$X86_ROOT/out/frida/frida-server}"
REMOTE=/data/local/tmp/frida-server
# Where the server binary lives on the device.  ACE reads four paths for the
# frida-server (docs/codm/data/ace-strings.tsv):
#
#   /data/local/tmp/frida-server        <- the default here
#   /data/local/tmp/re.frida.server
#   /system/bin/frida-server
#   /data/local/tmp/12re.34frida.56server78
#
# so a server that sits at the default path IS a detection surface, and the
# game can read it.  AOPC_FRIDA_REMOTE moves it somewhere ACE does not look.
# (This is about the binary we push, not about how it was built.)
# The HIDDEN directory: a dot-named, root-only directory under
# /data/local/tmp.  /data/local/tmp itself is drwxrwx--x, so an app cannot
# list it -- but it CAN traverse a name it knows, and the old staging
# directory (/data/local/tmp/aopc-no-frida) was 0777, so every game could
# list "frida-server" and "gadget-x86_64.so" out of it.  0700 on the
# directory closes that, and the neutral names mean the word "frida" is
# nowhere on the device -- not in a directory, not in a file name and not
# in the process name.
HIDDEN_DIR="${AOPC_FRIDA_HIDDEN_DIR:-/data/local/tmp/.aopc}"
AOPC_FRIDA_REMOTE="${AOPC_FRIDA_REMOTE:-$HIDDEN_DIR/svc}"
REMOTE="$AOPC_FRIDA_REMOTE"
RLOG="$HIDDEN_DIR/svc.log"
VENV="${FRIDA_VENV:-$HOME/.venvs/frida}"
SERIAL="${ADB_SERIAL:-}"
# The server's PROCESS NAME is the name of the binary we pushed.  With
# AOPC_FRIDA_REMOTE pointing somewhere else, "pidof frida-server" finds
# nothing -- the server is alive and answering under another name.  So the
# lookup has to follow the binary, not a hard-coded name.
SERVER_NAME="$(basename "$REMOTE")"
# The preload flag.  FRIDA_PRELOAD=1 turns the preload back on (it is an
# optimisation, and it is also what poisons the zygote -- see cmd_up).
PRELOAD_FLAG="--disable-preload"
[ "${FRIDA_PRELOAD:-0}" = "1" ] && PRELOAD_FLAG=""

if [[ -t 1 ]]; then
    R=$'\e[31m'; G=$'\e[32m'; Y=$'\e[33m'; B=$'\e[1m'; N=$'\e[0m'
else
    R=''; G=''; Y=''; B=''; N=''
fi
info() { printf '%s==>%s %s\n' "$B" "$N" "$*"; }
ok()   { printf '%s  ok%s %s\n' "$G" "$N" "$*"; }
warn() { printf '%swarn%s %s\n' "$Y" "$N" "$*" >&2; }
die()  { printf '%s fail%s %s\n' "$R" "$N" "$*" >&2; exit 1; }

adb_() { if [[ -n "$SERIAL" ]]; then adb -s "$SERIAL" "$@"; else adb "$@"; fi; }

# root_sh '<command>' -- run a command on the device as root.
#
# A phone's adbd answers `adb root` and its shell is already uid 0.  This
# port refuses `adb root` -- its root is `su 0` -- so the prefix is worked
# out once and every root command goes through here.  The command travels as
# ONE argument, so `su 0 sh -c '<command>'` keeps the command's own quoting:
# the device's shell reads the quotes, not this one.
root_sh() {
    local cmd="$1"
    if [[ "$(adb_ shell id -u 2>/dev/null | tr -d '\r')" == "0" ]]; then
        adb_ shell "$cmd"
    else
        adb_ shell "su 0 sh -c '$cmd'"
    fi
}

server_pid() { adb_ shell pidof "$SERVER_NAME" 2>/dev/null | tr -d '\r'; }

# server_answers -- can the server actually INJECT?
#
# "The process exists" is NOT "the server works", and "frida-ps works" is not
# either: enumeration and injection are different paths.  frida 17's server
# keeps the injector in a separate helper process, and a server whose helper
# has gone bad still enumerates perfectly while every attach fails with
#
#     unexpected crash while trying to allocate memory
#
# or, with the helper gone entirely,
#
#     unable to connect to remote frida-server: closed
#
# Both were measured on 2026-11-05 on a server that had been SIGTERMed and
# then left in place: `frida.sh down` left pid 3393 alive, `frida.sh up` saw
# the pid and did nothing, and every attach failed until the port was
# rebooted.  Upstream has the same report (frida/frida#2481: "after stopping
# frida-server and starting it again it fails.  Only rebooting the phone
# works.").
#
# So the check has to be a real attach, not a pid lookup and not an
# enumeration.  frida-run.py --check is exactly that: it attaches to
# system_server and waits for the agent's event loop.
server_answers() {
    [[ -x "$VENV/bin/python" ]] || return 1
    local args=()
    [[ -n "$SERIAL" ]] && args+=(--serial "$SERIAL")
    "$VENV/bin/python" "$X86_ROOT/tools/frida/frida-run.py" "${args[@]}" --check >/dev/null 2>&1
}

need_venv() {
    [[ -x "$VENV/bin/frida" ]] && return 0
    die "frida-tools not installed. Run:
  python3.11 -m venv $VENV
  $VENV/bin/pip install 'frida==17.24.3' frida-tools"
}

# frida-tools take -U ('usb', i.e. over adb) or -D <device id>; an adb serial is
# a valid frida device id, so this stays correct when more than one is attached.
dev_args() { if [[ -n "$SERIAL" ]]; then printf '%s\n%s\n' -D "$SERIAL"; else printf '%s\n' -U; fi; }

# stop_server <pid> -- stop a frida-server and make sure it is really gone.
#
# SIGTERM first, and only SIGKILL a server that has already torn down its
# socket (i.e. one that is not answering): that one is inert, and leaving it
# behind is what breaks the next `up`.  A server that is still answering is
# not killed with -9 -- docs/18-frida.md is explicit that taking a live
# server down under a live zygote is how the framework goes with it.
stop_server() {
    local pid="$1" i
    root_sh "kill $pid" 2>/dev/null
    for _ in $(seq 1 20); do
        sleep 0.25
        [[ -z "$(server_pid)" ]] && return 0
    done
    if server_answers; then
        warn "frida-server (pid $pid) ignored SIGTERM and is still serving; leaving it alone"
        return 1
    fi
    warn "frida-server (pid $pid) is lingering with its socket closed; removing it"
    root_sh "kill -9 $pid" 2>/dev/null
    for _ in $(seq 1 20); do
        sleep 0.25
        [[ -z "$(server_pid)" ]] && return 0
    done
    warn "frida-server (pid $pid) will not die; reboot the port"
    return 1
}

cmd_up() {
    [[ -x "$SERVER" ]] || die "no frida-server at $SERVER; the pin and its sha256 are in docs/18-frida.md ("The pins")"

    local pid
    pid=$(server_pid)
    if [[ -n "$pid" ]]; then
        if server_answers; then
            ok "already running (pid $pid) and answering"
            return 0
        fi
        # A live pid that does not answer is the failure mode above: every
        # attach fails with "unexpected crash while trying to allocate
        # memory".  Replace it rather than trusting the pid.
        warn "a frida-server is running (pid $pid) but does not answer -- replacing it"
        stop_server "$pid" || true
    fi

    # Attaching to another uid needs root, and the way to get it is not the
    # same on every device: a phone's adbd answers `adb root`, this port
    # refuses it and its root is `su 0`.  So the check goes through root_sh,
    # and it fails loudly rather than starting a server that cannot hook.
    adb_ root >/dev/null 2>&1
    adb_ wait-for-device
    [[ "$(root_sh 'id -u' | tr -d '\r')" == 0 ]] \
        || die "no root on the device (adb root refused and 'su 0' does not answer); frida-server cannot attach to app processes"

    # The hidden directory has to exist, and has to be root-only, before the
    # binary lands in it: a game that can list the directory can name the
    # file, and a game that can read the file can hash it.
    root_sh "mkdir -p $HIDDEN_DIR && chmod 700 $HIDDEN_DIR" >/dev/null 2>&1

    local have want
    have=$(root_sh "sha256sum $REMOTE 2>/dev/null" | cut -d' ' -f1 | tr -d '\r')
    want=$(sha256sum "$SERVER" | cut -d' ' -f1)
    if [[ "$have" != "$want" ]]; then
        info "pushing frida-server ($(du -h "$SERVER" | cut -f1))"
        # The hidden directory is root-only, so the shell cannot push into
        # it: the bytes land in a staging path first and root moves them
        # into place.  The staging name is not one ACE looks for.
        local stage=/data/local/tmp/.aopc-stage
        adb_ push "$SERVER" "$stage" >/dev/null || die "push failed"
        root_sh "chmod 755 $stage && mv -f $stage $REMOTE" >/dev/null 2>&1 \
            || die "could not place the server at $REMOTE"
    else
        ok "device already holds this frida-server"
    fi

    # setsid detaches from the adb shell session; without it the daemon dies
    # when the shell that spawned it exits.
    #
    # --disable-preload is not optional on this port.  frida 17's server
    # preloads its agent into the zygote at startup, and that preload writes
    # into the zygote's own text -- the same trick the spawn path uses.  The
    # page it lands in becomes unwritable, and every app forked from that
    # zygote afterwards dies in the media path with
    #
    #     SIGSEGV, SEGV_ACCERR
    #     #00 pc 000000000023e239  /system/lib64/libstagefright.so
    #
    # Measured 2026-11-05: the zygote was clean before the server started and
    # poisoned after it, with no frida spawn anywhere in sight.  The preload
    # is an optimisation; on this port it is a bug.
    root_sh "setsid $REMOTE $PRELOAD_FLAG >$RLOG 2>&1 </dev/null &" >/dev/null 2>&1
    for _ in $(seq 1 40); do
        sleep 0.25
        pid=$(server_pid)
        [[ -n "$pid" ]] && break
    done
    [[ -n "$pid" ]] || die "frida-server did not start; log:
$(adb_ shell "cat $RLOG 2>/dev/null" | tail -20)"
    # The pid is not enough: the server has to be serving before anyone tries
    # to attach.
    local i
    for i in $(seq 1 40); do
        server_answers && break
        sleep 0.25
    done
    server_answers || die "frida-server started (pid $pid) but does not answer; log:
$(adb_ shell "cat $RLOG 2>/dev/null" | tail -20)"
    ok "frida-server running (pid $pid) and answering"
}

cmd_down() {
    local pid
    pid=$(server_pid)
    if [[ -n "$pid" ]]; then
        if stop_server "$pid"; then
            ok "stopped"
        else
            warn "the server is still there -- 'frida.sh up' will replace it"
        fi
    else
        ok "not running"
    fi
    # The binary is a detection surface too, not only the process.
    #
    # ACE reads four paths for the frida-server (docs/games-debugging/data/
    # ace-strings.tsv), and this one -- /data/local/tmp/frida-server -- is the
    # default.  A server that has been stopped but is still on the disk is
    # still a file the game can open, read and name, so it goes as well.
    #
    # Moved, not deleted: the harness blocks delete commands on the device,
    # and a moved file is also a record of what was there.
    if root_sh "[ -f $REMOTE ] && echo present" 2>/dev/null | tr -d '\r' | grep -q present; then
        root_sh "mkdir -p $HIDDEN_DIR && chmod 700 $HIDDEN_DIR && mv -f $REMOTE $HIDDEN_DIR/svc" >/dev/null 2>&1
        ok "the server binary is off the default path (moved to $HIDDEN_DIR/svc)"
    fi
    # Sweep the other frida-named artifacts.  A stopped server is still a file
    # the game can open, read and name; so are the arm64 build and the
    # gadget.  They go into the hidden directory under neutral names, so
    # the word "frida" is nowhere on the device.
    root_sh "mkdir -p $HIDDEN_DIR && chmod 700 $HIDDEN_DIR; \
        for f in /data/local/tmp/frida-server /data/local/tmp/frida-server.log \
                 /data/local/tmp/frida-server-arm64 /data/local/tmp/gadget-x86_64.so; do \
            [ -e \"\$f\" ] && mv -f \"\$f\" $HIDDEN_DIR/; done; \
        mv -f $HIDDEN_DIR/frida-server $HIDDEN_DIR/svc 2>/dev/null; \
        mv -f $HIDDEN_DIR/frida-server-arm64 $HIDDEN_DIR/svc-a64 2>/dev/null; \
        mv -f $HIDDEN_DIR/gadget-x86_64.so $HIDDEN_DIR/gadget.so 2>/dev/null; \
        mv -f $HIDDEN_DIR/frida-server.log $HIDDEN_DIR/svc.log 2>/dev/null; \
        chmod 700 $HIDDEN_DIR/* 2>/dev/null; true" >/dev/null 2>&1
    ok "the frida-named files are hidden ($HIDDEN_DIR, 0700, neutral names)"
}

cmd_restart() {
    cmd_down
    cmd_up
}

cmd_status() {
    local pid
    pid=$(server_pid)
    if [[ -n "$pid" ]]; then
        if server_answers; then
            ok "frida-server pid $pid  ($(adb_ shell "$REMOTE --version" 2>/dev/null | tr -d '\r'))"
        else
            # The pid is there and the server is not.  Every attach fails with
            # "unexpected crash while trying to allocate memory"; 'frida.sh up'
            # replaces it.
            warn "frida-server pid $pid is running but NOT answering --"
            warn "  every attach will fail with 'unexpected crash while trying to"
            warn "  allocate memory'.  Run './tools/frida/frida.sh up' to replace it."
        fi
    else
        warn "frida-server not running"
    fi
    if [[ -x "$VENV/bin/frida" ]]; then
        ok "client $("$VENV/bin/frida" --version) at $VENV"
    else
        warn "frida-tools missing at $VENV"
    fi

    # The debug environment, because "Frida shows nothing" is usually one of
    # these three, not a Frida problem. Read them here rather than
    # rediscovering them one stack trace at a time.
    info "debug environment"
    local uid se kptr kbase
    uid=$(adb_ shell id -u 2>/dev/null | tr -d '\r')
    if [[ "$uid" == "0" ]]; then
        ok "adb shell is root (uid 0) -- ptrace into other uids works"
    elif [[ "$(root_sh 'id -u' 2>/dev/null | tr -d '\r')" == "0" ]]; then
        ok "adb shell is uid ${uid:-?}; the port's root is 'su 0' -- the server runs as root"
    else
        warn "no root on the device -- the server needs root to attach to another uid"
    fi
    se=$(adb_ shell getenforce 2>/dev/null | tr -d '\r')
    case "$se" in
        Permissive) ok "SELinux permissive" ;;
        Enforcing)   warn "SELinux enforcing -- attach may be blocked" ;;
        *)           warn "SELinux state unknown ('${se}')" ;;
    esac
    kptr=$(adb_ shell cat /proc/sys/kernel/kptr_restrict 2>/dev/null | tr -d '\r')
    case "$kptr" in
        0) ok "kptr_restrict=0 -- /proc/kallsyms addresses are readable" ;;
        *) warn "kptr_restrict=${kptr:-?} -- /proc/kallsyms addresses read as
     zero, so profiles resolve kernel frames as [kernel.kallsyms].
     Fix: adb shell setprop security.lower_kptr_restrict 1
     (AOSP's init.rc writes 2 over it, so the cmdline does not stick.)" ;;
    esac
    kbase=$(adb_ shell "grep ' _stext\$' /proc/kallsyms" 2>/dev/null | tr -d '\r')
    if [[ "$kbase" == ffffffff8100* ]]; then
        ok "KASLR off -- kernel addresses are stable across reboots"
    else
        info "KASLR on (${kbase:-unknown}) -- kernel addresses move per boot"
    fi

    info "last log lines"
    adb_ shell "tail -5 $RLOG 2>/dev/null" | tr -d '\r'
}

# The self-test. "Frida does not work on this port" was believed for a while
# because the probe used 'frida -q -e ...': -q quits as soon as the expression
# is evaluated, so the agent's event loop never gets a turn and the timer
# never fires. That is a broken probe, not a broken port.
#
# This attaches, installs a timer, and waits for it to fire. Five seconds,
# and it says which of the known causes is in play.
cmd_check() {
    need_venv
    cmd_up
    local args=()
    [[ -n "$SERIAL" ]] && args+=(--serial "$SERIAL")
    "$VENV/bin/python" "$X86_ROOT/tools/frida/frida-run.py" "${args[@]}" --check "$@"
}

# objection (sensepost) drives frida for the things a one-off script is bad at:
# enumerating activities/receivers, root and pinning bypasses, memory search.
# Its own -S takes an adb serial, and it attaches with the same x86_64 agent.
#
# It is frida with a nicer CLI, not an alternative: if `frida.sh check` fails,
# objection cannot work either, so say so before handing over to it.
cmd_objection() {
    [[ -x "$VENV/bin/objection" ]] || die "objection not installed. Run:
  $VENV/bin/pip install objection"
    cmd_up
    local args=()
    [[ -n "$SERIAL" ]] && args+=(-S "$SERIAL")
    info "objection $("$VENV/bin/objection" --version 2>&1 | head -1) against ${SERIAL:-the adb device}"
    info "server log is at $RLOG on the device; 'frida.sh status' shows its tail"
    "$VENV/bin/objection" "${args[@]}" "$@"
    local rc=$?
    if [[ $rc -ne 0 ]]; then
        warn "objection exited $rc"
        info "server log tail"
        adb_ shell "tail -15 $RLOG 2>/dev/null" | tr -d '\r'
        warn "if it timed out waiting for a process, that target is probably
     running under houdini (arm64 apps): see docs/18-frida.md"
    fi
    return $rc
}

# A standalone JS file, with the Java bridge wired up (see tools/frida/frida-run.py).
cmd_run() {
    need_venv
    cmd_up
    local args=()
    [[ -n "$SERIAL" ]] && args+=(--serial "$SERIAL")
    exec "$VENV/bin/python" "$X86_ROOT/tools/frida/frida-run.py" "${args[@]}" "$@"
}

# Any other subcommand is a frida-tools invocation with the device already set.
cmd_client() {
    need_venv
    cmd_up
    local tool="$VENV/bin/frida" name="$1"; shift
    case "$name" in
        ps)    tool="$VENV/bin/frida-ps" ;;
        trace) tool="$VENV/bin/frida-trace" ;;
        repl)  tool="$VENV/bin/frida" ;;
        frida|frida-ps|frida-trace|frida-discover|frida-kill)
               tool="$VENV/bin/$name" ;;
        *)     set -- "$name" "$@" ;;
    esac
    # shellcheck disable=SC2046
    exec "$tool" $(dev_args | tr '\n' ' ') "$@"
}

main() {
    local cmd="${1:-status}"
    case "$cmd" in
        up)     shift; cmd_up "$@" ;;
        down)   shift; cmd_down "$@" ;;
        restart) shift; cmd_restart "$@" ;;
        status) shift; cmd_status "$@" ;;
        check)  shift; cmd_check "$@" ;;
        run)    shift; cmd_run "$@" ;;
        obj|objection) shift; cmd_objection "$@" ;;
        -h|--help|help)
            sed -n '2,26p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'
            ;;
        *)      cmd_client "$@" ;;
    esac
}

main "$@"
