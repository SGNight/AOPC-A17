#!/bin/bash
# Launch a game on the device with a CLEAN data directory, capture its logs,
# and report the stages it reached.
#
# Why "clean": a warm run is not the same measurement. The game caches its SDK
# state, and a warm start takes a different path through the same code. Every
# run here starts from `pm clear`, so two runs are comparable.
#
# "Clean" means the LOGS too: the module's own log for the app (which is
# where the spoof's decisions are read from), the dumps it took, and the
# game's own log directory. The step PROVES it afterwards, by counting what
# is left.
#
# It also prints the stage list (the game's own Unity / SDK log lines) so that
# "how far did it get" is answered by the log, not by guessing from a
# screenshot.
#
# usage:
#   tools/games/game-launch.sh [pkg] [seconds]
#   tools/games/game-launch.sh --pkg com.activision.callofduty.shooter --seconds 30 \
#                        --inject /path/to/your-payload.js
#
# options:
#   --pkg PKG        package to launch              (default: call of duty)
#   --activity ACT   activity component to start    (default: the game's own)
#   --seconds N      how long to watch, FROM THE FIRST FRAME   (default: 30)
#   --display-timeout N  how long to wait for that first frame (default: 60)
#   --settle N       pause after `pm clear`         (default: 4)
#   --no-clear       skip `pm clear` (warm run)     (default: clean)
#   --inject FILE    attach this Frida script with tools/frida/frida-run.py
#   --keep-data      alias of --no-clear, for readability
#   --out DIR        output directory               (default: out/gamelaunch/<stamp>)
set -euo pipefail

unset -f grep egrep fgrep 2>/dev/null || true

# The port's address moves with the network, and a game must be started
# FULLSCREEN and immersive: the AOPC desktop shell presents apps in a
# FREEFORM window, and a game that measures its own screen sees a different
# device in a 1612x907 freeform window than in a 1920x1080 fullscreen one.
. "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/../port-device.sh"

PKG=com.activision.callofduty.shooter
# The activity is EMPTY by default, and it is resolved from the package
# manager below: a hardcoded activity is COD's own, so every OTHER package
# was launched with CODM's activity -- which is how Brawl Stars came to be
# measured with an activity it does not have.  The one exception is CODM
# itself, whose launch activity is the permission activity (the framework
# hands the real one over), and that one is kept here.
ACTIVITY=""
CODM_PKG=com.activision.callofduty.shooter
CODM_ACTIVITY=com.tencent.tmgp.cod.CODMPrivatePermissionActivity
SECS=30
CLEAR=1
INJECT=""
OUT=""
# The Houdini gate: an arm64 game must not be instrumented while Houdini is
# still initialising, or libhoudini walks into the agent's extra so_list entry
# and the process dies in __dl_solist_get_head.  Set to 0 to attach anyway.
HOUDINI_GATE=1
HOUDINI_SETTLE=3
# The pause between `pm clear` and the launch.  See the comment at the sleep.
SETTLE=4
# How long to wait for the game to draw its first frame before the watch
# clock starts.  See the "wait for the game to be on screen" section below.
DISPLAY_TIMEOUT=60

info() { echo "== $*"; }
ok() { echo "   ok: $*"; }
warn() { echo "   warn: $*" >&2; }
die() { echo "   die: $*" >&2; exit 1; }

while [ $# -gt 0 ]; do
    case "$1" in
        --pkg) PKG=$2; shift 2 ;;
        --activity) ACTIVITY=$2; shift 2 ;;
        --seconds) SECS=$2; shift 2 ;;
        --display-timeout) DISPLAY_TIMEOUT=$2; shift 2 ;;
        --no-clear|--keep-data) CLEAR=0; shift ;;
        --inject) INJECT=$2; shift 2 ;;
        --no-houdini-gate) HOUDINI_GATE=0; shift ;;
        --houdini-settle) HOUDINI_SETTLE=$2; shift 2 ;;
        --settle) SETTLE=$2; shift 2 ;;
        --out) OUT=$2; shift 2 ;;
        -h|--help) sed -n '2,25p' "$0"; exit 0 ;;
        *) die "unknown argument: $1" ;;
    esac
done

[ -n "$OUT" ] || OUT="out/gamelaunch/$(date +%Y%m%d-%H%M%S)"
mkdir -p "$OUT"
STAGES="$OUT/stages.txt"
# The capture runs on the device; the report is pulled back into OUT.
DEVICE_LOG="/data/local/tmp/gamelaunch-$(basename "$OUT").txt"

port_connect || die "the port is not reachable"
ADB_SERIAL=$PORT_SERIAL
adb -s "$ADB_SERIAL" root >/dev/null 2>&1 || true
adb -s "$ADB_SERIAL" wait-for-device || die "no device at $ADB_SERIAL"

# The activity to start, when the caller did not name one.
if [ -z "$ACTIVITY" ]; then
    if [ "$PKG" = "$CODM_PKG" ]; then
        ACTIVITY="$CODM_ACTIVITY"
    else
        RESOLVED=$(adb -s "$ADB_SERIAL" shell "cmd package resolve-activity --brief $PKG 2>/dev/null" \
            | tr -d '\r' | grep '/' | tail -1)
        [ -n "$RESOLVED" ] || die "cannot resolve an activity for $PKG -- name one with --activity"
        ACTIVITY="${RESOLVED##*/}"
        ok "activity for $PKG: $ACTIVITY"
    fi
fi

# --- cache size tracking ---------------------------------------------------
# How much the game wrote is a second, independent answer to "how far did it
# get": a game that dies during startup leaves a small cache, and a game that
# reached its first download leaves the assets. It also catches the case where
# the log says nothing but the files tell the story.
#
# The sizes are printed before and after the run and the delta is the number
# to compare between runs.
cache_snapshot() {
    local tag="$1"
    adb -s "$ADB_SERIAL" shell "du -sk /data/user/0/$PKG /storage/emulated/0/Android/data/$PKG 2>/dev/null" \
        > "$OUT/cache-$tag.txt" 2>/dev/null || true
    # The ten biggest files, so a jump can be attributed to something.
    adb -s "$ADB_SERIAL" shell "find /data/user/0/$PKG /storage/emulated/0/Android/data/$PKG -type f -size +64k 2>/dev/null \
        | head -200 | xargs -r du -k 2>/dev/null | sort -rn | head -10" \
        > "$OUT/cache-$tag-big.txt" 2>/dev/null || true
    local total
    total=$(awk '{ s += $1 } END { print s + 0 }' "$OUT/cache-$tag.txt")
    printf '   %s: %s KiB total\n' "$tag" "$total"
}

# --- clean state -----------------------------------------------------------
# "Clean" has to mean clean for the game's OWN artefacts too, not just the
# app's data directory.  `pm clear` does NOT remove the app's external files
# dir on this port: the game's device-profile log
# (cache/Cache/Log/codm_<date>.log) survived several `pm clear`s, so a run
# could read a log that had lines from an EARLIER run in it -- and the
# verdict is read out of exactly that file.  Two runs then disagree about
# the verdict for a reason that has nothing to do with the run.
#
# So the clean step removes:
#   * the app's data directory      -- `pm clear`
#   * the app's external files dir  -- the game's own log and its caches
#   * the Mesa shader cache         -- a warm cache can hide a driver change
# and then it PROVES the log directory is empty, rather than assuming it.
if [ "$CLEAR" = "1" ]; then
    info "clean run: force-stop + pm clear $PKG"
    adb -s "$ADB_SERIAL" shell "am force-stop $PKG" >/dev/null 2>&1 || true

    # EVERY user, and EVERY kind of storage the app can own.
    #
    # `pm clear` takes the data of ONE user.  It does not take the
    # device-protected half (/data/user_de), it does not take the external
    # tree (the game's own files, its caches, its obb), and a guest account
    # that lives in the external files survives it -- which is what the owner
    # saw: the game came back as the same account after a clear.  So the
    # clean walks the users the device has and takes all of it.
    USERS=$(adb -s "$ADB_SERIAL" shell pm list users 2>/dev/null \
        | sed -n 's/.*UserInfo{\([0-9][0-9]*\):.*/\1/p' | tr -d '\r')
    [ -n "$USERS" ] || USERS=0
    for u in $USERS; do
        adb -s "$ADB_SERIAL" shell "pm clear --user $u $PKG" 2>&1 | sed 's/^/   /'
        # The two data directories themselves must STAY.  The zygote MOUNTS
        # them at the fork (com_android_internal_os_Zygote.cpp:865) and the
        # fork ABORTS when the device-protected one is missing -- so the
        # clean empties them and never removes them.
        adb -s "$ADB_SERIAL" shell "su 0 sh -c 'for d in /data/user/$u/$PKG /data/user_de/$u/$PKG; do if [ -d \"\$d\" ]; then rm -rf \"\$d\"/* \"\$d\"/.[!.]* 2>/dev/null; fi; done'" >/dev/null 2>&1 || true
        # The external tree, which `pm clear` does not touch at all: the
        # game's own files, its caches and its obb, and a guest account that
        # lives in one of them.
        adb -s "$ADB_SERIAL" shell "su 0 sh -c 'rm -rf /data/media/$u/Android/data/$PKG /data/media/$u/Android/obb/$PKG /data/media/$u/Android/media/$PKG /storage/emulated/$u/Android/data/$PKG /storage/emulated/$u/Android/obb/$PKG /storage/emulated/$u/Android/media/$PKG'" >/dev/null 2>&1 || true
    done
    ok "the app's data, its device-protected data and its whole external tree are gone, for user(s): $USERS"

    # A fresh device, not the same one with its data wiped.
    #
    # The id the game reports is md5(its ANDROID_ID) -- measured on the port:
    # the game's DeviceId b2a6a1b1... is md5 of the SSAID the framework had
    # stored for it -- and the SSAID survives `pm clear`.  So a wiped install
    # is the SAME device to the server, and the server has already seen this
    # one.  The rotation gives the next run a new id, the way a factory reset
    # does.
    python3.11 "$(dirname "${BASH_SOURCE[0]}")/rotate-ssaid.py" \
        --serial "$ADB_SERIAL" --package "$PKG" 2>&1 | sed 's/^/   /'

    adb -s "$ADB_SERIAL" shell "rm -rf /data/aopc/mesa" >/dev/null 2>&1 || true

    # The module's own logs, and the dumps it took.
    #
    # The module keeps its per-app log, its arm marker and every dump it took
    # in its own state directory (/data/local/tmp/aopc-spoof), and the files
    # are named after the app.  A run that starts with the previous run's
    # files in place measures the PREVIOUS run: the log is where the
    # spoof's own decisions are read from -- which path was denied, which
    # property was answered with what -- and the dumps are tens of megabytes
    # of the previous game's memory.
    #
    # The daemon's own log is the module's, not the game's, and the round
    # script reads it after every game: it is left alone here and cleaned by
    # the round.
    adb -s "$ADB_SERIAL" shell "rm -f /data/local/tmp/aopc-spoof/$PKG.*" >/dev/null 2>&1 || true

    # The leftovers of the measurement tools: the census and the traces that
    # the earlier rounds wrote into /data/local/tmp.  They are not the game's
    # own files, but they are on the device, and a file called
    # "codm-census.log" in /data/local/tmp is a file that says what the port
    # was doing.
    adb -s "$ADB_SERIAL" shell "rm -f /data/local/tmp/codm-census.log /data/local/tmp/aopc-spoof.trace" \
        >/dev/null 2>&1 || true

    LEFT=$(adb -s "$ADB_SERIAL" shell "ls /storage/emulated/0/Android/data/$PKG/cache/Cache/Log/*.log 2>/dev/null | wc -l" | tr -d '\r')
    if [ "${LEFT:-0}" = "0" ]; then
        ok "the game's own log directory is empty -- this run's log is this run's"
    else
        warn "$LEFT old log file(s) survived the clean; the verdict may be read from a previous run"
    fi

    # And the directories themselves are gone, not just emptied: a guest
    # account that lives in one of them is what the clean is for.
    LEFT_DIRS=0
    for u in $USERS; do
        for p in /data/media/$u/Android/data/$PKG /data/media/$u/Android/obb/$PKG \
                 /storage/emulated/$u/Android/data/$PKG; do
            if [ "$(adb -s "$ADB_SERIAL" shell "su 0 sh -c 'test -e $p && echo yes || echo no'" 2>/dev/null | tr -d '\r\n')" = "yes" ]; then
                LEFT_DIRS=$((LEFT_DIRS + 1))
                warn "$p is still there"
            fi
        done
        # The two data directories have to be THERE (the zygote mounts them)
        # and EMPTY.
        for d in /data/user/$u/$PKG /data/user_de/$u/$PKG; do
            if [ "$(adb -s "$ADB_SERIAL" shell "su 0 sh -c 'test -d $d && echo yes || echo no'" 2>/dev/null | tr -d '\r\n')" != "yes" ]; then
                LEFT_DIRS=$((LEFT_DIRS + 1))
                warn "$d is missing -- the zygote mounts it at the fork"
            else
                n=$(adb -s "$ADB_SERIAL" shell "su 0 sh -c 'ls -A $d 2>/dev/null | wc -l'" 2>/dev/null | tr -d '\r')
                if [ "${n:-0}" != "0" ]; then
                    LEFT_DIRS=$((LEFT_DIRS + 1))
                    warn "$d holds $n entries"
                fi
            fi
        done
    done
    if [ "$LEFT_DIRS" = "0" ]; then
        ok "the app's own files are gone and its two data directories are empty"
    else
        warn "$LEFT_DIRS of the app's own places are not what a clean run needs"
    fi

    # The module's own files for this app: they are named after it, and their
    # number is the proof that the clean reached them.
    MODLEFT=$(adb -s "$ADB_SERIAL" shell "ls /data/local/tmp/aopc-spoof/$PKG.* 2>/dev/null | wc -l" | tr -d '\r')
    if [ "${MODLEFT:-0}" = "0" ]; then
        ok "the module's own log and dumps for $PKG are gone -- this run's log is this run's"
    else
        warn "$MODLEFT module file(s) for $PKG survived the clean"
    fi

    info "cache before the run"
    cache_snapshot before

    # `pm clear` and the launch cannot follow each other immediately.  The
    # clear takes the app's data directory away and the package manager
    # answers the next install/launch out of a cache that is still being
    # rewritten: the launch that follows within a second comes back with
    # "Error type 3" / "Activity class does not exist" -- and the run then
    # measures a launch that never happened.  Measured on this port: the
    # class is there again about four seconds later.
    info "settling ${SETTLE}s after the clean (the package manager needs it)"
    sleep "$SETTLE"

    # The anti-cheat's log flag.  It lives in the app's EXTERNAL files
    # directory, which the clean above took away, so a clean run has to plant
    # it again -- and it has to be planted BEFORE the launch, because ACE
    # reads it when it starts.  The 128 bytes are the anti-cheat's module
    # table (a byte of 0x57 marks a module on) and the flag is read and
    # never consumed.
    adb -s "$ADB_SERIAL" shell "mkdir -p /storage/emulated/0/Android/data/$PKG/files" >/dev/null 2>&1 || true
    printf '9%.0s' $(seq 1 128) > "$OUT/enable.log"
    adb -s "$ADB_SERIAL" push "$OUT/enable.log" "/storage/emulated/0/Android/data/$PKG/files/enable.log" >/dev/null 2>&1 || true
    ok "the anti-cheat's log flag is planted (128 bytes)"
else
    info "warm run (no pm clear) -- not comparable with a clean run"
    adb -s "$ADB_SERIAL" shell "am force-stop $PKG" >/dev/null 2>&1 || true

    # The cache is measured in a warm run too: what the game WROTE is the
    # number that matters, and the clean branch's snapshot is the baseline
    # for it.  Without this the report below has no "before" to compare
    # with, and the awk that reads it dies -- and with `set -e` the script
    # dies with it, BEFORE the force-stop at the end, so the game is left
    # running (and holding its memory) after the run that was supposed to
    # stop it.  Measured on the port, 2026-12-14.
    info "cache before the run"
    cache_snapshot before
fi

adb -s "$ADB_SERIAL" logcat -c >/dev/null 2>&1 || true
adb -s "$ADB_SERIAL" shell "nohup logcat -b all -v threadtime > $DEVICE_LOG 2>&1 &" >/dev/null 2>&1 || true
sleep 1

# --- launch ----------------------------------------------------------------
# The launch itself is in tools/port-device.sh: --windowingMode 1
# (WINDOWING_MODE_FULLSCREEN) and the immersive policy are both required, and
# neither is the default here.
info "launch $PKG/$ACTIVITY (fullscreen, immersive)"
# The launch runs in the background.  `am start -W` blocks for up to ~10 s
# waiting for the activity to be displayed, and the game makes its verdict
# about 11 s into the run -- so waiting for `am start` to return before
# attaching means attaching after the interesting part is over.  Starting it
# in the background lets the injector attach while the launch is still
# waiting.
launch_fullscreen "$PKG/$ACTIVITY" > "$OUT/launch.txt" 2>&1 &
LAUNCH_PID=$!

if [ -n "$INJECT" ]; then
    [ -f "$INJECT" ] || die "inject script not found: $INJECT"
    PID=""
    for _ in $(seq 1 40); do
        PID=$(adb -s "$ADB_SERIAL" shell "pidof $PKG" 2>/dev/null | tr -d '\r' | awk '{print $1}' || true)
        # "if", not "[ ... ] && break": with `set -e` a failing compound
        # command as the last statement of the loop body ends the whole
        # script, and the pid is usually not up yet on the first pass --
        # which killed the run before the injector was ever attached.
        if [ -n "$PID" ]; then break; fi
        sleep 0.25
    done
    if [ -n "$PID" ]; then
        # --- the Houdini gate -------------------------------------------------
        # An arm64 game must NOT be instrumented while Houdini is still
        # initialising.  libhoudini walks the linker's so_list when the guest
        # libraries are loaded, and the frida agent is an extra entry in that
        # list: libhoudini jumps through a data pointer and the process dies
        # with
        #     SIGSEGV, SEGV_ACCERR
        #     #00 linker64 (__dl_solist_get_head()+0)
        #     #01 libhoudini.so
        # which looks exactly like a game crash and is not one.  Measured: the
        # crash lands ~1.5 s after "Houdini now in android app mode".
        #
        # So wait for Houdini to settle, then attach.  The verdict this
        # instrument exists to catch is ~30 s later, so the window is wide.
        if [ "$HOUDINI_GATE" = "1" ]; then
            info "waiting for Houdini to settle before attaching"
            houdini_ok=0
            for _ in $(seq 1 120); do
                if adb -s "$ADB_SERIAL" shell "grep -c 'Houdini now in android app mode' $DEVICE_LOG" \
                        2>/dev/null | tr -d '\r' | grep -qE '^[1-9]'; then
                    houdini_ok=1
                    break
                fi
                sleep 0.25
            done
            if [ "$houdini_ok" = "1" ]; then
                ok "Houdini is up; settling for ${HOUDINI_SETTLE}s"
                sleep "$HOUDINI_SETTLE"
            else
                warn "no Houdini banner within 30 s -- attaching anyway"
            fi
        fi
        info "attach injector to pid $PID"
        # Hard timeout: detaching from a process that has blocked its own exit
        # can hang in the frida IPC, and this script must not hang with it.
        #
        # --serial is not optional: frida's default device is the FIRST usb
        # device, and a phone plugged into the same host would win that
        # race.  The injector has to reach the port.
        timeout $(( SECS + 20 )) python3.11 tools/frida/frida-run.py --serial "$ADB_SERIAL" "$PID" "$INJECT" \
            --timeout "$SECS" > "$OUT/frida.log" 2>&1 || true
        ok "injector log: $OUT/frida.log"
    else
        warn "no pid within 10 s, cannot attach the injector"
    fi
fi

wait "$LAUNCH_PID" 2>/dev/null || true
sed 's/^/   /' "$OUT/launch.txt" 2>/dev/null || true

# --- wait for the game to be on screen -------------------------------------
#
# THE WATCH MUST MEASURE THE GAME RUNNING, NOT THE GAME STARTING.
#
# `am start` returns at once, and the game then takes its own time to come
# up.  Measured on this port, 2026-12-05: Call of Duty Mobile drew its first
# frame 19.4 s after the launch -- the framework's own line reads "Displayed
# com.activision.callofduty.shooter/com.tencent.tmgp.cod.CODMainActivity for
# user 0: +19s436ms".  Free Fire needed 7.3 s.  A watch whose clock starts at
# the launch therefore spends most of its window on the game's own start-up:
# a "30 s run" of CODM showed six seconds of game and reported the game
# alive at the end of the watch.  The process being alive is not the game
# being on the screen, and the number that answers "did it run" is the
# number of seconds it was on the screen.
#
# So the clock starts when the game is DISPLAYED -- the framework's own
# "Displayed <pkg>/<activity>" line, which is the first frame.  The start-up
# time is reported separately: it is a measurement in its own right, not a
# part of the watch.
#
# A game that dies before it ever draws has no "Displayed" line, so the wait
# ends when the process is gone and the run is reported as a death.
DISPLAYED=no
BOOT=""
D0=$(date +%s)

# --- wait for the process to exist ------------------------------------------
#
# THE LAUNCH IS ASYNCHRONOUS, SO "NO PID" IS NOT YET "DEAD".
#
# `am start` runs in the BACKGROUND here (see the launch section above), so the
# game is not running yet when this wait begins: the first poll finds no pid and
# the old code took that as "the game is gone" and broke out of the wait at once.
# The watch clock then started at the LAUNCH instead of at the first frame, and
# the run reported "the game never drew a frame" for a game the framework
# reported as displayed 19.685 s after the launch (measured 2026-12-05 on
# Call of Duty Mobile: the logcat says
#   "Displayed com.activision.callofduty.shooter/com.tencent.tmgp.cod.CODMainActivity
#    for user 0: +19s685ms"
# and the pulled logcat held that line, but the run said the frame never came).
#
# So the process has to be SEEN before its absence means anything.  A pid that
# has not appeared yet is "the launch has not landed"; a pid that appeared and
# is gone is a death.
PROCESS_SEEN=0
while [ $(( $(date +%s) - D0 )) -lt "$DISPLAY_TIMEOUT" ]; do
    PID=$(adb -s "$ADB_SERIAL" shell "pidof $PKG" 2>/dev/null | tr -d '\r' | awk '{print $1}' || true)
    if [ -n "$PID" ]; then
        PROCESS_SEEN=1
        break
    fi
    sleep 0.5
done
if [ "$PROCESS_SEEN" = "1" ]; then
    ok "the game is running (pid $PID) -- the clock starts at its first frame"
else
    warn "the game never started within ${DISPLAY_TIMEOUT}s"
fi

while [ $(( $(date +%s) - D0 )) -lt "$DISPLAY_TIMEOUT" ]; do
    # The framework's OWN line -- "ActivityTaskManager: Displayed <pkg>/".
    #
    # The tag matters: adbd logs every shell command it is asked to run, and
    # the command that asks this question contains the text it is looking
    # for.  A grep for "Displayed $PKG/" therefore matches its own
    # invocation, every game reads as "displayed", and the instrument
    # measures its own reflection (measured 2026-12-05: Brawl Stars, which
    # died 0.6 s after the launch, was reported as displayed).
    # The framework's OWN line -- "ActivityTaskManager: Displayed <pkg>/" --
    # and NOT the text of this very command.
    #
    # adbd logs every shell command it is asked to run, and the command that
    # asks this question contains the text it is looking for.  A grep for
    # "Displayed $PKG/" therefore matches its own invocation, every game
    # reads as "displayed", and the instrument measures its own reflection
    # (measured 2026-12-05: Brawl Stars, which died 0.6 s after the launch,
    # was reported as displayed).  So the command is matched on the device
    # and the lines are filtered on the HOST, where the adbd echo -- the one
    # that carries "adbd service requested" -- can be dropped.
    LINES=$(adb -s "$ADB_SERIAL" shell "grep 'ActivityTaskManager: Displayed' $DEVICE_LOG 2>/dev/null" 2>/dev/null \
        | tr -d '\r' | grep -v 'adbd service requested' | grep -F "$PKG/" || true)
    if [ -n "$LINES" ]; then
        DISPLAYED=yes
        BOOT=$(printf '%s\n' "$LINES" | tail -1 | grep -o '+[0-9]*s[0-9]*ms' | tail -1 || true)
        break
    fi
    PID=$(adb -s "$ADB_SERIAL" shell "pidof $PKG" 2>/dev/null | tr -d '\r' | awk '{print $1}' || true)
    # The process was SEEN before this loop (see the wait above), so an empty
    # pid here is a death and not a launch that has not landed yet.
    [ -z "$PID" ] && break
    sleep 1
done
if [ "$DISPLAYED" = "yes" ]; then
    ok "the game is on screen -- the framework's own start-up time: ${BOOT:-unknown}"
elif [ "$PROCESS_SEEN" = "1" ]; then
    warn "the game never drew a frame within ${DISPLAY_TIMEOUT}s -- the watch starts at the launch"
else
    warn "the game never started, so it never drew a frame"
fi

# --- the window focus ------------------------------------------------------
#
# "DISPLAYED" is not "the game has the focus", and the difference is the whole
# measurement: a desktop panel that keeps the focus leaves the app launched
# under it without one, the engine never starts, and the app writes no log at
# all.  Measured 2026-12-06 with the all-apps drawer open: Call of Duty
# Mobile was DISPLAYED (+15s331ms) and sat there for the whole watch with no
# "onWindowFocusChanged", no "il2cpp path" and no profile log -- so there was
# no verdict to read.  The panel is dismissed before the launch (
# dismiss_desktop_panels in tools/port-device.sh); the focus is READ here, so
# that a run which still lost it is reported as the broken run it is.
FOCUS_OK=no
CUR=""
for _ in $(seq 1 30); do
    CUR=$(adb -s "$ADB_SERIAL" shell "dumpsys window | grep -m1 mCurrentFocus" 2>/dev/null | tr -d '\r' || true)
    case "$CUR" in
        *"$PKG"*) FOCUS_OK=yes; break ;;
    esac
    sleep 1
done
if [ "$FOCUS_OK" = "yes" ]; then
    ok "the game holds the window focus -- its engine starts"
else
    warn "the game never got the window focus (${CUR:-unknown}) -- it will write no log of its own"
fi

# --- the window the game was given -----------------------------------------
#
# A GAME MEASURES ITS OWN SCREEN, SO THE WINDOWING MODE IS PART OF THE MEASUREMENT.
#
# The port's display is in FREEFORM (device/aopc/aopc/display_settings.xml), so a plain
# `am start` puts the game into a freeform window inside the "Desk" root task and
# the game is told about THAT window.  `am start --windowingMode 1` (what this
# script uses) creates the task fullscreen instead.  The two are not comparable:
# a game that asks the platform for the screen size and whether the screen is
# "too large" gets two different answers.
#
# So the mode is read out of the task itself and printed.  "freeform" here means
# the launch did NOT give the game the whole display, whatever the log says.
MODE=$(adb -s "$ADB_SERIAL" shell "dumpsys activity activities | grep -m1 'Task{.* $PKG ' | grep -o 'mode=[a-z]*'" 2>/dev/null \
    | tr -d '\r' | head -1 || true)
if [ -n "$MODE" ]; then
    if [ "$MODE" = "mode=fullscreen" ]; then
        ok "the game's task is fullscreen -- it has the whole display"
    else
        warn "the game's task is $MODE -- it is in a window, not the whole display"
    fi
else
    info "the task's windowing mode could not be read (the game may be gone)"
fi

# --- watch -----------------------------------------------------------------
T0=$(date +%s)
ALIVE=""
while [ $(( $(date +%s) - T0 )) -lt "$SECS" ]; do
    sleep 2
    PID=$(adb -s "$ADB_SERIAL" shell "pidof $PKG" 2>/dev/null | tr -d '\r' | awk '{print $1}' || true)
    # A process that died on a signal can linger as a zombie, and `pidof`
    # still answers with it -- so a pid is not a running game.  The state is
    # the third field of /proc/PID/stat, but the second field (comm) may hold
    # spaces, so read what is after the last ')'.
    STATE=""
    if [ -n "$PID" ]; then
        STATE=$(adb -s "$ADB_SERIAL" shell "cat /proc/$PID/stat 2>/dev/null" 2>/dev/null \
            | tr -d '\r' | sed 's/.*) //' | awk '{print $1}' || true)
    fi
    if [ -n "$PID" ] && [ "$STATE" != "Z" ]; then
        ALIVE="$PID"
        printf '   t=%ss alive pid=%s\n' "$(( $(date +%s) - T0 ))" "$PID"
    else
        # ALIVE must be cleared here: it holds the LAST pid seen, so a game
        # that died mid-watch was reported as "still running at the end of the
        # watch" (measured 2026-11-18 on Critical Strike 2, which died on a
        # signal at t=4 s and was still announced as running).
        ALIVE=""
        if [ -n "$PID" ]; then
            printf '   t=%ss DEAD (zombie pid %s)\n' "$(( $(date +%s) - T0 ))" "$PID"
        else
            printf '   t=%ss DEAD\n' "$(( $(date +%s) - T0 ))"
        fi
        break
    fi
done

# --- what was on the screen ------------------------------------------------
#
# A pid is not a game on the screen.  The focused window is, and the last
# frame is the proof of it -- so both are taken here, while the game is still
# up.
FOCUS=$(adb -s "$ADB_SERIAL" shell 'dumpsys window 2>/dev/null | grep -E "mCurrentFocus" | head -1' 2>/dev/null | tr -d '\r' || true)
info "the focused window at the end of the watch"
echo "   ${FOCUS:-unknown}"
adb -s "$ADB_SERIAL" exec-out screencap -p > "$OUT/screen.png" 2>/dev/null || true
if [ -s "$OUT/screen.png" ]; then
    ok "the last frame: $OUT/screen.png"
else
    warn "no screenshot"
fi

# The two numbers a later round needs, without re-reading the log:
#   boot   -- how long the game took to draw its first frame
#   watch  -- how long it was watched AFTER that frame
{
    echo "displayed=$DISPLAYED"
    echo "focus=$FOCUS_OK"
    echo "boot=${BOOT:-unknown}"
    echo "watch_seconds=$SECS"
} > "$OUT/display.txt"

# --- report ----------------------------------------------------------------
adb -s "$ADB_SERIAL" shell "cat $DEVICE_LOG" > "$OUT/logcat.txt" 2>/dev/null || true
adb -s "$ADB_SERIAL" shell "rm -f $DEVICE_LOG" >/dev/null 2>&1 || true

info "cache after the run"
cache_snapshot after
BEFORE=$(awk '{ s += $1 } END { print s + 0 }' "$OUT/cache-before.txt" 2>/dev/null || echo 0)
AFTER=$(awk '{ s += $1 } END { print s + 0 }' "$OUT/cache-after.txt" 2>/dev/null || echo 0)
if [ "$AFTER" -gt "$BEFORE" ]; then
    ok "the game wrote $(( AFTER - BEFORE )) KiB"
else
    info "the game wrote nothing new (before $BEFORE KiB, after $AFTER KiB)"
fi
sed 's/^/   /' "$OUT/cache-after-big.txt" | head -10

info "stages the game reached"
if [ -s "$OUT/logcat.txt" ]; then
    grep -E "Unity   :|MessageHub:|CODM    :|Pandora Init|SystemInfo" "$OUT/logcat.txt" \
        > "$STAGES" || true
    sed 's/^/   /' "$STAGES" | tail -40
else
    warn "no logcat captured"
fi

info "outcome"
if grep -q "exit Game Call" "$OUT/logcat.txt" 2>/dev/null; then
    warn "the game called exitGame() -- it quit by its own hand"
fi
if grep -qE "Fatal signal" "$OUT/logcat.txt" 2>/dev/null; then
    warn "the game died on a signal:"
    grep -E "Fatal signal" "$OUT/logcat.txt" | sed 's/^/   /'
fi
info "the watch"
if [ "$DISPLAYED" = "yes" ]; then
    ok "watched ${SECS}s of the game ON SCREEN (it took ${BOOT:-?} to get there)"
else
    warn "watched ${SECS}s from the launch -- the game never drew a frame"
fi
if [ -n "$ALIVE" ]; then
    ok "still running at the end of the watch (pid $ALIVE)"
else
    warn "not running at the end of the watch"
fi

# An injector can suppress the app's own exit and leave a zombie behind; the
# next run starts with pm clear anyway, but do not leave it on the device.
#
# Say so out loud: the force-stop shows up in logcat as
# "ActivityManager: Force stopping <pkg> ... from pid <n>", and on a device
# where the user is watching it looks exactly like the game crashing. It is
# not -- the process was still there when the watch ended (see the
# "still running at the end of the watch" line above).
adb -s "$ADB_SERIAL" shell "am force-stop $PKG" >/dev/null 2>&1 || true
info "stopped $PKG (force-stop by this tool, not a crash)"
ok "logs in $OUT"
