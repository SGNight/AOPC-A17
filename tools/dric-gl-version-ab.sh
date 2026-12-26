#!/usr/bin/env bash
# A/B the per-app GLSL version override and judge the result from a screenshot.
#
#   tools/dric-gl-version-ab.sh <package> <activity> [versions...]
#
# Versions are Mesa's integer form: 300 = GLSL 3.00, 310 = 3.10, 320 = 3.20.
# The special value "none" removes force_glsl_version from the app's entry
# entirely, which is the case that matters for the titles that cannot cope
# with a pin at all (Shadow Fight 2 -- see docs/19-gl-spoofing.md section 3).
#
# For each version it:
#
#   1. copies the image's /system/etc/drirc, sets force_glsl_version for that
#      package in the copy, and writes the copy into the person's own drirc
#      directory (/storage/emulated/0/aopc). The port's daemon projects that
#      into /data/aopc/dric, which Mesa reads AFTER the image's file, so the
#      copy is the one in force for that package during the run. The
#      person's own file is put back when the run is over;
#   2. CLEARS THE APP'S DATA (pm clear) and restarts the app -- the drirc is
#      read when the GL context is created, so the app has to be restarted,
#      not the framework;
#   3. waits, screenshots, and measures the frame.
#
# The pm clear is not optional. A warm shader cache makes a failing shader
# look like a working one: on 2026-10-28 a run without it read "300 is fine"
# for Shadow Fight 2, and the same run with the data cleared read "300 is
# magenta as well". Any GLSL result that was not measured cold is unproven.
#
# The measurement is the mean colour of the central region plus how flat the
# frame is. Unity's failure screen is a flat magenta fill, so a flat frame
# with a much lower green channel is that; a real scene has a high spread and
# a dominant colour that is not magenta.
set -euo pipefail

unset -f grep egrep fgrep 2>/dev/null || true

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)

# The port's address moves with the network, and a game must be started
# FULLSCREEN and immersive: the AOPC desktop shell presents apps in a
# FREEFORM window, and a game that measures its own screen sees a different
# device in a 1612x907 freeform window than in a 1920x1080 fullscreen one.
. "$ROOT/tools/port-device.sh"
port_connect || exit 1
S=$PORT_SERIAL

PKG=${1:?usage: dric-gl-version-ab.sh <package> <activity> [versions...]}
ACT=${2:?usage: dric-gl-version-ab.sh <package> <activity> [versions...]}
shift 2
VERSIONS=("$@")
[ ${#VERSIONS[@]} -eq 0 ] && VERSIONS=(300 310 none)

WAIT=${WAIT:-30}
OUT=${OUT:-/tmp/dric-gl-ab}
IMAGE_CONF=/system/etc/drirc
SCRATCH=/data/local/tmp/dric-gl-ab
# The person's own drirc directory. The daemon projects it into the directory
# Mesa reads, so writing here is what puts a candidate in force.
USER_DIR=/storage/emulated/0/aopc
USER_FILE=$USER_DIR/aopc.conf
CLEAR=${CLEAR:-1}

info() { printf '\033[36m==>\033[0m %s\n' "$*"; }
ok()   { printf '\033[32m  ok\033[0m %s\n' "$*"; }
die()  { printf '\033[31m  !!\033[0m %s\n' "$*" >&2; exit 1; }
warn() { printf '\033[0;33m  !!\033[0m %s\n' "$*" >&2; }

mkdir -p "$OUT"

# The person's own file is what the experiment overwrites, so it is put back
# when the run is over -- and the file is removed again if there was none.
#
# The old mechanism was the debug.mesa.drirc.configdir property, and it is
# gone: the port's Mesa patch ignores the property on Android, because it
# REPLACES the image's config rather than merging with it, and a stale
# property silently unspoofs every game.
restore() {
    if [ -f "$OUT/user.conf" ]; then
        adb -s "$S" push "$OUT/user.conf" "$SCRATCH/user.conf" >/dev/null 2>&1 || true
        adb -s "$S" shell "cp $SCRATCH/user.conf $USER_FILE" >/dev/null 2>&1 || true
    else
        adb -s "$S" shell "rm -f $USER_FILE" >/dev/null 2>&1 || true
    fi
}
trap restore EXIT

adb -s "$S" pull "$IMAGE_CONF" "$OUT/aopc.conf" >/dev/null 2>&1 \
    || die "cannot pull $IMAGE_CONF"
adb -s "$S" shell "mkdir -p $SCRATCH $USER_DIR" >/dev/null 2>&1
# The person's own file, kept so it can be put back.
adb -s "$S" pull "$USER_FILE" "$OUT/user.conf" >/dev/null 2>&1 || rm -f "$OUT/user.conf"

for v in "${VERSIONS[@]}"; do
    info "force_glsl_version = $v for $PKG"

    cp "$OUT/aopc.conf" "$OUT/ab.conf"
    if [ "$v" = "none" ]; then
        # "Not forced" is zero, not an absent option: the image's file is read
        # first and the runtime file second, so a runtime file can only
        # OVERRIDE an option, never remove it. Mesa applies the GLSL version
        # only when it is greater than zero, so zero is the value that means
        # "no pin".
        prev=$(python3 "$ROOT/tools/set_dric_gl_version.py" "$OUT/ab.conf" "$PKG" none) \
            || die "cannot set the option (was '${prev:-?}')"
        ok "drirc: force_glsl_version ${prev} -> 0 (not forced)"
    else
        prev=$(python3 "$ROOT/tools/set_dric_gl_version.py" "$OUT/ab.conf" "$PKG" "$v") \
            || die "cannot set the option (was '${prev:-?}')"
        ok "drirc: force_glsl_version ${prev} -> ${v}"
    fi

    adb -s "$S" push "$OUT/ab.conf" "$SCRATCH/ab.conf" >/dev/null 2>&1 \
        || die "cannot push the candidate drirc"
    adb -s "$S" shell "cp $SCRATCH/ab.conf $USER_FILE" >/dev/null 2>&1 \
        || die "cannot write the candidate into $USER_FILE"
    # The daemon projects the person's file into the directory Mesa reads, and
    # the projection is refreshed when the file changes -- so wait for it
    # rather than measure the previous candidate.
    projected=""
    for _ in $(seq 1 25); do
        if adb -s "$S" shell "cmp -s $SCRATCH/ab.conf /data/aopc/dric/aopc.conf" \
                >/dev/null 2>&1; then
            projected=yes
            break
        fi
        sleep 0.4
    done
    [ -n "$projected" ] || warn "the candidate did not reach /data/aopc/dric in time"

    if [ "$CLEAR" = "1" ]; then
        adb -s "$S" shell "pm clear $PKG" >/dev/null 2>&1 || true
        ok "app data cleared (a warm cache would fake a pass)"
    fi
    adb -s "$S" shell "am force-stop $PKG" >/dev/null 2>&1
    sleep 2
    adb -s "$S" shell "input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard" >/dev/null 2>&1
    launch_fullscreen "$PKG/$ACT" >/dev/null 2>&1 || true
    sleep "$WAIT"

    # The verdict is only meaningful if the app is actually in front:
    # a screenshot of the launcher is not "not magenta".
    focus=$(adb -s "$S" shell dumpsys window 2>/dev/null \
            | grep -E 'mCurrentFocus|mFocusedApp' | head -2 | tr -d '\r' || true)
    case "$focus" in
        *"$PKG"*) fg=foreground ;;
        *)        fg="NOT foreground" ;;
    esac
    ok "focus: $fg  ($(echo "$focus" | tr -s ' ' | cut -c1-90))"

    shot="$OUT/${PKG}-v${v}.png"
    adb -s "$S" shell screencap -p /sdcard/dric-ab.png 2>/dev/null
    adb -s "$S" pull /sdcard/dric-ab.png "$shot" >/dev/null 2>&1 \
        || die "cannot pull the screenshot"

    python3 - "$shot" "$v" "$fg" <<'PY'
import sys
import numpy as np
from PIL import Image

path, ver, fg = sys.argv[1], sys.argv[2], sys.argv[3]
im = Image.open(path).convert('RGB')
w, h = im.size
# central region: the middle half in both axes
box = (w // 4, h // 4, 3 * w // 4, 3 * h // 4)
a = np.asarray(im.crop(box)).reshape(-1, 3).astype(float)
mean = a.mean(axis=0)
std = a.std(axis=0)
spread = float(std.mean())
r, g, b = mean
magenta = (r > 90 and b > 90 and g < 0.6 * r and spread < 45)
if fg != 'foreground':
    verdict = 'INCONCLUSIVE (app not in front)'
elif magenta:
    verdict = 'MAGENTA (failure screen)'
else:
    verdict = 'rendering'
print(f"  v{ver}: mean=({r:6.1f},{g:6.1f},{b:6.1f}) spread={spread:6.1f}  {verdict}")
PY
done

info "screenshots in $OUT"
