#!/usr/bin/env bash
# Pre-build checks. Run this BEFORE `./build.sh android` (or image), and
# before asking for a code review. It is fast (seconds) and catches the
# whole-file errors that a Soong build reports only after a multi-minute
# compile.
#
#   ./tools/precheck.sh            # check files changed vs HEAD
#   ./tools/precheck.sh --all      # check the whole port layer
#   ./tools/precheck.sh <file>...  # check specific files
#
# Exit 0 = clean. Exit 1 = at least one FAIL. WARN never fails the build.
#
# Why this exists: an invalid XML comment, a resource referenced but never
# declared, or a source file deleted while the manifest still names it are
# all instant failures that are cheap to find and expensive to find late.
#
# The source rules live in tools/precheck-lint.py (XML, Java, Kotlin, patches).
# This script is the entry point; it runs the lint and then checks the staged
# copies, which are the trees the build actually compiles.
set -uo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$X86_ROOT"

FAILS=0
WARNS=0

info() { printf '  \033[0;36m%s\033[0m\n' "$*"; }
ok()   { printf '  \033[0;32mok\033[0m   %s\n' "$*"; }
warn() { printf '  \033[0;33mwarn\033[0m %s\n' "$*"; WARNS=$((WARNS+1)); }
fail() { printf '  \033[0;31mFAIL\033[0m %s\n' "$*"; FAILS=$((FAILS+1)); }

# ---------------------------------------------------------------- inputs ---
MODE="changed"
if [ "${1:-}" = "--all" ]; then
    MODE="all"; shift
elif [ $# -gt 0 ]; then
    MODE="explicit"
fi

case "$MODE" in
    all)      info "checking the whole port layer [--all]" ;;
    explicit) info "checking the files you named" ;;
    *)        info "checking files changed vs HEAD [$MODE]" ;;
esac

# The lint takes the same mode. This used to pass "$@" straight through, so
# `--all` shifted the flag away and the lint fell back to its own default --
# "changed" -- which meant ./build.sh's preflight checked only the files
# touched since the last commit. The gate was narrower than it looked.
case "$MODE" in
    all)      LINT_ARGS=(--all) ;;
    explicit) LINT_ARGS=("$@") ;;
    *)        LINT_ARGS=() ;;
esac

# ------------------------------------------------------------ source lint ---
# One python process for every rule: XML well-formedness and '--' inside a
# comment, Java and Kotlin balance, unused imports, resource references,
# framework APIs that only exist behind one of our patches, and the patch
# series itself (it must apply in sorted order, or ./build.sh sync patches
# dies on a fresh tree).
LINT_OUT="$(python3 tools/precheck-lint.py "${LINT_ARGS[@]+"${LINT_ARGS[@]}"}" 2>&1)"
LINT_RC=$?
before=$FAILS

while IFS= read -r line; do
    case "$line" in
        FAIL\ *) fail "${line#FAIL }" ;;
        WARN\ *) warn "${line#WARN }" ;;
    esac
done <<< "$LINT_OUT"

# The lint's own exit status is the answer when the lint itself died: a
# traceback on stderr exits 1 with no FAIL line in it, and the gate would go
# green on a checker that never ran.  The two sub-checkers below already
# guard this; the lint was the one that forgot.
if [ "$LINT_RC" -ne 0 ] && [ "$FAILS" -eq "$before" ]; then
    fail "source lint: the checker failed (output above)"
fi

# -------------------------------------------------------------- patch XML ---
# The lint above checks the XML in our own trees. This one checks the XML the
# patch series changes inside the AOSP tree: a comment the series touches must
# not contain '--' and must not name a resource. Both are traps that only
# aapt2 finds after a multi-minute compile.
if [ -f tools/check-patch-xml.py ]; then
    XML_OUT="$(python3 tools/check-patch-xml.py 2>&1)"
    XML_RC=$?
    before=$FAILS
    while IFS= read -r line; do
        line="${line#"${line%%[![:space:]]*}"}"
        case "$line" in
            FAIL\ *) fail "${line#FAIL }" ;;
        esac
    done <<< "$XML_OUT"
    if [ "$XML_RC" -ne 0 ] && [ "$FAILS" -eq "$before" ]; then
        fail "patch series XML: the checker failed (output above)"
    elif [ "$XML_RC" -eq 0 ]; then
        ok "patch series XML: ${XML_OUT##*$'\n'}"
    fi
fi

# ------------------------------------------------------------- keymaps ----
# The numbers the app, the C library and the engine share are written down in
# more than one language -- the type on the wire, the count's default, the
# count's ceiling and the tap's length -- and nothing reads the C's constants
# at runtime. The validator is what holds the copies together, and a gate that
# runs only when someone remembers to run it is a weaker gate, so it runs here.
#
# The checks that need the AOSP tree are skipped with a warning when the tree
# is missing; the four shared numbers need only files that are always in the
# repo, so the check works without the tree.
if [ -f aopc-keymapper/tools/check-keymaps.py ]; then
    MAPS_OUT="$(python3 aopc-keymapper/tools/check-keymaps.py 2>&1)"
    MAPS_RC=$?
    before=$FAILS
    while IFS= read -r line; do
        case "$line" in
            error:\ *) fail "${line#error: }" ;;
            warning:\ *) warn "${line#warning: }" ;;
        esac
    done <<< "$MAPS_OUT"
    if [ "$MAPS_RC" -ne 0 ] && [ "$FAILS" -eq "$before" ]; then
        fail "the keymaps: the validator failed (output above)"
    elif [ "$MAPS_RC" -eq 0 ]; then
        ok "the keymaps: the validator passed"
    fi
fi

# ------------------------------------------------------------- identities ---
# The built-in identity profiles are the port's own table with one device's
# values in it, so they move when the port's table moves: the port's own
# identity is in the image, and an image that carries a new identity carries
# profiles that have to be rebuilt against it.  The validator is what says so,
# and a gate that runs only when somebody remembers to run it is a weaker
# gate, so it runs here.
if [ -f aopc-keymapper/tools/check-identities.py ]; then
    IDENT_OUT="$(python3 aopc-keymapper/tools/check-identities.py 2>&1)"
    IDENT_RC=$?
    before=$FAILS
    while IFS= read -r line; do
        case "$line" in
            error:\ *) fail "${line#error: }" ;;
            warning:\ *) warn "${line#warning: }" ;;
            note:\ *) info "${line#note: }" ;;
        esac
    done <<< "$IDENT_OUT"
    if [ "$IDENT_RC" -ne 0 ] && [ "$FAILS" -eq "$before" ]; then
        fail "the identities: the validator failed (output above)"
    elif [ "$IDENT_RC" -eq 0 ]; then
        ok "the identities: the validator passed"
    fi
fi

# ------------------------------------------------------- a value with a space --
# A value with a space cannot go through PRODUCT_*_PROPERTIES: the make list
# splits on whitespace (build/make/common/strings.mk:116, collapse-pairs) and
# the build writes one line per word, so init reads the first word and drops
# the rest (system/core/init/property_service.cpp:772).  The port shipped two
# of them like this -- ro.display.series and ro.build.description -- and the
# device reported "Samsung" and "gts9uwifixx-userdebug".
#
# The value has to be written by something that is not a make variable: a
# runtime setter (init.aopc.rc) or the build's own generator.  This gate
# catches the mistake in the tree, where it can still be fixed, instead of in
# a shipped image, where it is a silent truncation.
if compgen -G "android_17/device/aopc/aopc/*.mk" > /dev/null 2>&1; then
    PROP_SPACES="$(awk '
        /^[[:space:]]*PRODUCT_[A-Z_]*(PROPERTIES|PROPERTY_OVERRIDES)[[:space:]]*\+=/ { inblk = 1; next }
        inblk && /^[[:space:]]*#/ { next }
        inblk {
            line = $0
            cont = (line ~ /\\[[:space:]]*$/)
            sub(/[[:space:]]*\\[[:space:]]*$/, "", line)
            n = index(line, "=")
            if (n > 0) {
                name = substr(line, 1, n - 1)
                val = substr(line, n + 1)
                gsub(/^[[:space:]]+|[[:space:]]+$/, "", name)
                gsub(/^[[:space:]]+|[[:space:]]+$/, "", val)
                if (val ~ /[[:space:]]/) print FILENAME ":" FNR ": " name "=" val
            }
            if (!cont) inblk = 0
        }
    ' android_17/device/aopc/aopc/*.mk 2>/dev/null)"
    if [ -n "$PROP_SPACES" ]; then
        while IFS= read -r prop_line; do
            [ -n "$prop_line" ] || continue
            fail "a value with a space: $prop_line -- PRODUCT_*_PROPERTIES splits on whitespace, so init reads the first word and drops the rest; write the value from a runtime setter (init.aopc.rc) or from the build's own generator"
        done <<< "$PROP_SPACES"
    else
        ok "property values: no PRODUCT_*_PROPERTIES value carries a space"
    fi
else
    warn "property values: the device tree is missing (run ./build.sh sync), the gate did not run"
fi

# ---------------------------------------------------------- the phone's door ---
# The phone proxy is the one door the Device Manager's capture opens, and
# every process on the port can open it.  The request is handed to "adb shell",
# and the phone's own shell reads ";" and "|", so a request that starts with
# "getprop" and carries a second command runs that second command on the
# phone.  The test is what keeps the door narrow, and a gate that runs only
# when somebody remembers to run it is a weaker gate, so it runs here.
if [ -f tools/host-tests/test-phone-proxy.py ]; then
    DOOR_OUT="$(python3 tools/host-tests/test-phone-proxy.py 2>&1)"
    DOOR_RC=$?
    before=$FAILS
    if [ "$DOOR_RC" -ne 0 ]; then
        while IFS= read -r line; do
            case "$line" in
                FAIL\ *) fail "${line#FAIL }" ;;
                *) printf '       %s\n' "$line" ;;
            esac
        done <<< "$DOOR_OUT"
        if [ "$FAILS" -eq "$before" ]; then
            fail "the phone's door: the test failed (output above)"
        fi
    else
        ok "the phone's door: ${DOOR_OUT}"
    fi
fi

# --------------------------------------------------------- the sensors model --
# The sensors HAL answers with the model when the PC has no sensor, and the
# model is what a tablet lying flat on a desk reads.  Three pieces of logic
# can be wrong here with nothing on the device saying so: the
# classification (which IIO device is which sensor), the model (what the
# tablet reads) and the fusion (what the port's own sensors are made of) --
# a mis-classified device reads the wrong channels, a wrong model reads the
# wrong numbers for ever, and a wrong fusion reads a wrong attitude.  They
# are checked here, on the host, against a fake sysfs tree.
if [ -f tools/host-tests/sensors-model-test.sh ] && command -v g++ >/dev/null 2>&1; then
    SENSOR_OUT="$(bash tools/host-tests/sensors-model-test.sh 2>&1)"
    SENSOR_RC=$?
    before=$FAILS
    if [ "$SENSOR_RC" -ne 0 ]; then
        while IFS= read -r line; do
            case "$line" in
                FAIL:\ *) fail "${line#FAIL: }" ;;
                *) printf '       %s\n' "$line" ;;
            esac
        done <<< "$SENSOR_OUT"
        if [ "$FAILS" -eq "$before" ]; then
            fail "the sensors: the model, the classification and the fusion failed (output above)"
        fi
    else
        ok "the sensors: the model, the classification and the fusion passed"
    fi
fi

# ---------------------------------------------------------- the path list ---
# The Build Tester cannot read the port's own path list -- the file is
# root's and /proc/aopc/policy is 0600 -- so the app carries a copy of it and
# asks the paths from that copy.  A copy that is not the list is a hole in two
# directions: a path the port hides and the tester does not know about is a
# path the report never mentions, and a path the tester asks and the port does
# not hide is a path the report calls a leak for ever.  The tester's own build
# compared them; the gate compares them too, so a new port mark does not
# leave the tester asking about a list that no longer exists.
POLICY_FILE="$X86_ROOT/android_17/device/aopc/aopc/identity/policy.paths"
PROBE_FILE="$X86_ROOT/aopc-build-tester/src/aopc/osarch/probe/ProbeActivity.java"
if [ -f "$POLICY_FILE" ] && [ -f "$PROBE_FILE" ]; then
    LIST_OUT="$(python3 aopc-build-tester/check-policy-copy.py "$POLICY_FILE" "$PROBE_FILE" 2>&1)"
    LIST_RC=$?
    before=$FAILS
    if [ "$LIST_RC" -ne 0 ]; then
        while IFS= read -r line; do
            case "$line" in
                \!\!*\ *) fail "${line#\!\! }" ;;
            esac
        done <<< "$LIST_OUT"
        if [ "$FAILS" -eq "$before" ]; then
            fail "the path list: the tester's copy is not the port's list"
        fi
    else
        ok "the path list: ${LIST_OUT}"
    fi
fi

# --------------------------------------------------------------- the guide ---
# The AOPC Help app has two halves that have to agree: the catalog names every
# article and the file it lives in, and the assets folder holds the articles.
# Nothing at build time checks that they agree, and the failure is silent -- an
# article that is missing opens as an empty page, and an article the catalog forgot
# is in the APK and nobody can reach it. The validator also holds the articles to
# the Markdown the app's own reader understands.
if [ -f aopc-help/tools/check-help.py ]; then
    HELP_OUT="$(python3 aopc-help/tools/check-help.py 2>&1)"
    HELP_RC=$?
    before=$FAILS
    while IFS= read -r line; do
        case "$line" in
            error:\ *) fail "${line#error: }" ;;
            warning:\ *) warn "${line#warning: }" ;;
        esac
    done <<< "$HELP_OUT"
    if [ "$HELP_RC" -ne 0 ] && [ "$FAILS" -eq "$before" ]; then
        fail "the guide: the validator failed (output above)"
    elif [ "$HELP_RC" -eq 0 ]; then
        ok "the guide: the validator passed"
    fi
fi

# The anti-cheat target validator is GONE (2026-12-05), and the gate that ran
# it went with it: it was the one-off research script under
# docs/games-debugging/scripts/, and the list it compared (the games the
# module arms against the anti-cheat's own target list) is a research
# artefact, not a build gate.  The pages that recorded what it found are
# in docs/games-debugging/, and the file is in this tree's git history:
#
#     git show <commit>:docs/games-debugging/scripts/check-anticheat-targets.py

# ------------------------------------------------------- mesa file lists ---
# Upstream Mesa ships no .bp files, so every Android.bp in the Mesa tree
# comes from the port's own conversion (patches/android/external/mesa3d/0013).
# That conversion is a patch, so a rebase that renames or removes an
# upstream file leaves it naming a path that no longer exists -- and the
# patch still applies cleanly. The failure lands in the build, one step
# later, and it costs a multi-minute compile to learn:
#
#     error: external/mesa3d/src/vulkan/runtime/bvh/Android.bp:195:1:
#     module "morton.spv.h": module source path
#     "external/mesa3d/src/vulkan/runtime/bvh/morton.comp" does not exist
#
# The checker walks the conversion's own file lists and asks the tree
# whether each one is there. It is a second of reading for what the
# build spends minutes on.
if [ ! -d android_17/external/mesa3d ]; then
    warn "mesa file lists: the Mesa tree is missing (run ./build.sh sync), the check did not run"
elif [ ! -f tools/check-mesa-bp-paths.py ]; then
    warn "mesa file lists: tools/check-mesa-bp-paths.py is missing, the check did not run"
else
    MESA_PATHS_OUT="$(python3 tools/check-mesa-bp-paths.py 2>&1)"
    MESA_PATHS_RC=$?
    if [ "$MESA_PATHS_RC" -eq 0 ]; then
        ok "mesa file lists: ${MESA_PATHS_OUT##*$'\n'}"
    else
        fail "mesa file lists: the conversion names files the tree does not have"
        while IFS= read -r line; do
            case "$line" in
                src/*) printf '       %s\n' "$line" ;;
            esac
        done <<< "$MESA_PATHS_OUT"
    fi
fi

# --------------------------------------------------------------- gapps ABI ---
# The image ships native x86_64 GMS from LiteGapps. An arm64 APK in the payload
# would run under Houdini instead (and pull an ARM64 Play Services update), so
# fail the preflight if any APK in the payload carries an arm64 library.
GAPPS_ABI_OUT="$(python3 - <<'PY'
import glob, os, sys, zipfile

apks = sorted(glob.glob('android_17/vendor/litegapps/system/**/*.apk', recursive=True))
if not apks:
    print('no APKs under android_17/vendor/litegapps/system')
    sys.exit(1)
bad = []
for apk in apks:
    with zipfile.ZipFile(apk) as z:
        for name in z.namelist():
            if name.startswith(('lib/arm64', 'arm64/')):
                bad.append('%s: %s' % (os.path.basename(apk), name))
if bad:
    print('arm64 libraries in the GApps payload:')
    for line in bad[:10]:
        print('  ' + line)
    sys.exit(1)
print('%d APKs, no arm64 libraries' % len(apks))
PY
)"
GAPPS_ABI_RC=$?
if [ "$GAPPS_ABI_RC" -eq 0 ]; then
    ok "gapps ABI: ${GAPPS_ABI_OUT}"
else
    fail "gapps ABI: ${GAPPS_ABI_OUT}"
fi

# ---------------------------------------------------- the drirc's own copies ---
# Mesa's drirc parser reads one flat file: <device>, <application>, <option>.
# There is no <profile> and no include, so the extension list cannot be
# written once and shared -- every <application> entry carries its own copy of
# it.  That is a fact of the parser, and it makes the list a thing that can
# drift: one entry edited, five left behind, and the games disagree about
# what the GPU is.  Nothing in the build notices.
#
# The copies are checked against the list they are made of
# (docs/games-debugging/data/adreno-extension-list.txt), in the order the
# phone reports the names in.
if [ ! -f android_17/device/aopc/aopc/drirc/drirc ]; then
    warn "dric extension lists: the drirc is missing (run ./build.sh sync), the check did not run"
elif [ ! -f tools/check-dric-extensions.py ]; then
    warn "dric extension lists: tools/check-dric-extensions.py is missing, the check did not run"
else
    DRIC_OUT="$(python3 tools/check-dric-extensions.py 2>&1)"
    DRIC_RC=$?
    if [ "$DRIC_RC" -eq 0 ]; then
        ok "dric extension lists: ${DRIC_OUT##*$'\n'}"
    else
        fail "dric extension lists: the drirc's copies do not agree with the list"
        while IFS= read -r line; do
            printf '       %s\n' "$line"
        done <<< "$DRIC_OUT"
    fi
fi

# ------------------------------------------------- mesa driver selection ---
# The rules that choose the Vulkan HAL, the renderer the apps get and the
# driver the COMPOSITOR falls back to are a table in aopc_select_egl.sh, and
# the table has been wrong: a forced HAL that did not belong to the render GPU
# survived, an xe machine got no Vulkan HAL, and the compositor's fallback was
# hardcoded to "iris" -- a driver that does not exist on an AMD or an NVIDIA
# card. The checker takes the functions out of the script (it does not copy
# them) and runs them over every pair that matters, so the rules are checked
# without a device and without a build.
if [ ! -x tools/check-mesa-driver-selection.sh ]; then
    warn "mesa driver selection: tools/check-mesa-driver-selection.sh is missing, the check did not run"
else
    MESA_SEL_OUT="$(bash tools/check-mesa-driver-selection.sh 2>&1)"
    MESA_SEL_RC=$?
    if [ "$MESA_SEL_RC" -eq 0 ]; then
        ok "mesa driver selection: ${MESA_SEL_OUT##*$'\n'}"
    else
        fail "mesa driver selection: the driver choice rules do not hold"
        while IFS= read -r line; do
            printf '       %s\n' "$line"
        done <<< "$MESA_SEL_OUT"
    fi
fi

# ----------------------------------------------------- patch file format ---
# Every patch in patches/ is applied with `git am` (tools/sync-sources.sh),
# and `git am` reads an EMAIL: it needs the "From <sha> <date>" header that
# `git format-patch` writes. A plain diff has no header, and `git am` answers
# "Patch format detection failed" and stops.
#
# The cost of that is not the one patch. The series is applied in sorted
# order and the run STOPS at the first failure, so a headerless patch in the
# middle of frameworks/base silently costs every patch after it -- 0031 to
# 0044 and every project that sorts later -- and the tree is left half
# patched. Nothing says so: the log's last line names the one patch that
# failed, and the tree looks like a tree.
#
# The reproducibility gate does not catch it: tools/check-patch-series.sh
# forward-applies with `git apply --cached --3way`, which accepts a headerless
# diff. The gate and the applier were checking two different file formats.
# This rule is the gate on the format the applier actually needs.
bad_format=0
while IFS= read -r p; do
    [ -f "$p" ] || continue
    if ! head -1 "$p" | grep -q '^From [0-9a-f]\{40\} '; then
        fail "patch without a git-am header: ${p#"$X86_ROOT"/}
  It must be exported with 'git format-patch -1 --no-signature': a plain
  diff has no 'From <sha>' line and 'git am' refuses it with
  'Patch format detection failed', stopping the whole series there."
        bad_format=$((bad_format + 1))
    fi
done < <(find "$X86_ROOT/patches" -name '*.patch' 2>/dev/null | sort)
[ "$bad_format" -eq 0 ] && ok "every patch carries the git-am header"

# --------------------------------------------------------- patch series ----
# The two AOSP trees are carried as patch series, not as committed trees:
# ./build.sh sync applies patches/android/frameworks/<tree>/*.patch onto the
# pinned upstream SHA to get the tree the build compiles. A tree edited
# without re-exporting its patch still builds here and loses the edit on the
# next sync, so the --all mode runs the reproducibility gate, which
# forward-applies each series onto its base and requires the result to land
# exactly on the tree that is being built. The gate takes ~20s, so it stays
# out of the fast path: plain ./tools/precheck.sh remains seconds.
if [ "$MODE" = "all" ]; then
    if [ ! -d android_17/frameworks/base ] || [ ! -d android_17/frameworks/native ]; then
        warn "patch series: the AOSP trees are missing (run ./build.sh sync), the gate did not run"
    elif [ ! -x tools/check-patch-series.sh ]; then
        warn "patch series: tools/check-patch-series.sh is missing, the gate did not run"
    else
        SERIES_OUT="$(tools/check-patch-series.sh 2>&1)"
        SERIES_RC=$?
        if [ "$SERIES_RC" -eq 0 ]; then
            last="${SERIES_OUT##*$'\n'}"
            ok "patch series: ${last#OK: }"
        else
            fail "patch series: the series does not land on the tree that is being built"
            # The gate's own output is too verbose for a summary report, so
            # print only its verdict lines: which series failed and why.
            while IFS= read -r line; do
                case "$line" in
                    FAILED:*|MISMATCH:*) printf '       %s\n' "$line" ;;
                esac
            done <<< "$SERIES_OUT"
        fi
    fi
fi

# ------------------------------------------------------- java typecheck ---
# The Game Manager is plain framework Java, so javac can compile it in seconds
# against the platform jar. This catches the class of mistake the lint cannot
# see: a method that does not exist, a resource aapt2 cannot resolve.
if [ -x tools/typecheck-java.sh ]; then
    tools/typecheck-java.sh || FAILS=$((FAILS+1))
fi

# ------------------------------------------------- the guide's reader tests ---
# The reader (Markdown.kt) is the app's only real logic and it is a parser: a
# construct it does not know renders as the markup the writer wrote. It has no
# Android in it, so it runs on the host JVM.
if [ -x tools/test-help-markdown.sh ]; then
    tools/test-help-markdown.sh || FAILS=$((FAILS+1))
fi

# ---------------------------------------------------------------- staging ----
# build.sh android re-stages these trees from the repo root over the AOSP copy,
# so an edit made under android_17/vendor/aopc/ instead of aopc-ui/ or
# aopc-keymapper/ is silently discarded. `.stage-manifest` is written by the
# stage scripts and has no counterpart in the source tree.
while IFS=: read -r src staged; do
    [ -d "$staged" ] || continue
    drifted=$(diff -rq -x .git -x .stage-manifest "$src" "$staged" 2>/dev/null | head -5 || true)
    if [ -n "$drifted" ]; then
        printf '%s\n' "$drifted"
        warn "$src/ differs from the staged $staged (run ./tools/stage-*.sh to re-stage)"
    fi
done <<'EOF'
aopc-ui:android_17/vendor/aopc/aopcui
aopc-keymapper/app:android_17/vendor/aopc/keymapper/app
aopc-widgets:android_17/vendor/aopc/aopcwidgets
aopc-help:android_17/vendor/aopc/aopchelp
EOF

# ------------------------------------------------------------- spoof drift ----
# The spoof's mirror (aopc-spoof/) carries a COPY of the port's own files:
# the control daemon, the identity data, the SELinux rules and the patch
# series that makes the identity.  The port's tree is the BUILD's input --
# `build.sh sync patches` applies patches/ and Soong compiles the daemon --
# so a file changed on one side and not the other is a change that is in the
# mirror and not in the image, or the other way round.
#
# The mirror used to be a repository of its own, so this was a question
# between two trees.  It is a question inside ONE repository now, and this is
# where it is asked: the check is cheap, and it is the only thing that
# notices.  The answer to a drift is always one of the two syncs --
# aopc-spoof/tools/sync-from-port.sh or aopc-spoof/tools/sync-into-port.sh --
# never a merge.
if [ -x aopc-spoof/tools/check-drift.sh ]; then
    if ! drift_out=$(aopc-spoof/tools/check-drift.sh 2>&1); then
        printf '%s\n' "$drift_out"
        fail "the spoof's mirror and the port tree disagree -- run aopc-spoof/tools/sync-from-port.sh (the tree is right) or aopc-spoof/tools/sync-into-port.sh (the mirror is right); the answer is one of the two syncs, never a merge"
    else
        ok "the spoof's mirror and the port tree agree"
    fi
fi

# ------------------------------------------------------- device identity ---
# The device's identity properties live in two files that are edited
# independently: the product makefile (android_17/device/aopc/aopc/aopc.mk) and
# the GRUB generator (tools/mkdisk.sh). Two of them have to agree across the
# two, and one has to agree with the pinned tree:
#
#   ro.serialno (aopc.mk) == FAKE_SERIAL (mkdisk.sh)
#       init copies ro.boot.serialno into ro.serialno AFTER the partition
#       properties are loaded, so the command line wins. Two different serials
#       mean the device reports one and the image says the other.
#
#   ro.build.display.id (aopc.mk) == BUILD_ID (build/make/core/build_id.mk)
#       init derives ro.build.fingerprint from ro.build.id, and the game
#       cross-checks the display id against the fingerprint's id slot. When
#       the pinned tree moves to a new build id, the value here has to move
#       with it.
#
#   ro.chipname / ro.board.platform (tools/aopc-spoof/spoof.json)
#           == TARGET_BOARD_PLATFORM (android_17/device/aopc/aopc/BoardConfig.mk)
#       The runtime spoof answers the SoC name to the game; the image answers
#       the board platform. When the two disagree the game sees a phone whose
#       chipname and board are from two different devices -- the config used to
#       say "taro", which is the reference phone's platform, while the image said
#       "kalama".
#
# Both are silent failures: the build is green and the device reports a
# different value than the tree says.
AOPC_MK="android_17/device/aopc/aopc/aopc.mk"
BUILD_ID_MK="android_17/build/make/core/build_id.mk"
BOARD_CONFIG_MK="android_17/device/aopc/aopc/BoardConfig.mk"
SPOOF_JSON="tools/aopc-spoof/spoof.json"

mk_prop() {   # $1 = file, $2 = property name; prints its value
    awk -v key="$2" '
        /^[[:space:]]*#/ { next }
        {
            line = $0
            sub(/[[:space:]]*\\$/, "", line)
            n = index(line, "=")
            if (n == 0) next
            name = substr(line, 1, n - 1)
            gsub(/[[:space:]]/, "", name)
            if (name == key) {
                val = substr(line, n + 1)
                gsub(/[[:space:]]/, "", val)
                print val
                exit
            }
        }' "$1"
}

shell_var() { # $1 = file, $2 = variable name; prints its value
    awk -v key="$2" -F= '
        $0 ~ "^" key "=" {
            val = $2
            gsub(/"/, "", val)
            print val
            exit
        }' "$1"
}

# A check that cannot run has to say so.
#
# The module is retired: it was moved out of the device on 2026-12-07, its
# source is in aopc-spoof/ now, and the identity it carried is in the tree
# (android_17/device/aopc/aopc/identity/).  Every check that compares the
# image against the module cannot run, and has not run since the module left.
# A check that says nothing is a check the reader cannot tell from one that
# passed -- so the ones that did not run name themselves, and what is missing.

skipped() {
    warn "device identity: $1 did not run -- $2"
}

# --------------------------------------------------- the module's profiles --
# The module's repository is fetched, not tracked, so what is in it is a
# question and not a given.  Two states have to be told apart:
#
#   the module is not there            the module is retired (2026-12-07)
#                                    and its source is in aopc-spoof/ now, so every
#                                    check that compares the image against the
#                                    module cannot run, and says so.
#   the module is there, and it is not
#   the layout this port expects      a module from before the profiles
#                                    landed.  The port cannot use it, and
#                                    the checks that would notice are the
#                                    ones that CANNOT run -- so this has to
#                                    FAIL.  A gate that skips what it cannot
#                                    read reports nothing at all, and the
#                                    device then answers with the wrong
#                                    identity for a whole build.
#
# The layout is one directory per device:
#
#   profiles/<name>/meta.json      the profile's own facts
#   profiles/<name>/identity.env   its properties
#   profiles/<name>/gpu.json       its GPU identity
#   profiles/<name>/cpu.arm64.txt  its guest CPU
#
# and exactly ONE profile says "default": true -- that one is the port's own
# identity, because the image and the module have to tell the same story.
MODULE_DIR="tools/aopc-spoof"
PROFILE_DIR="$MODULE_DIR/profiles"
PROFILE_NAMES=""
PROFILE_DEFAULT=""
PROFILE_COUNT=0
profile_layout_ok=1

if [ ! -d "$MODULE_DIR" ]; then
    skipped "the module's profile layout" \
        "the module is retired (2026-12-07) and its source is in aopc-spoof/ now -- the identity is in the tree now: android_17/device/aopc/aopc/identity/"
    profile_layout_ok=0
elif [ ! -d "$PROFILE_DIR" ]; then
    fail "device identity: $MODULE_DIR is fetched but it carries no profiles/ directory -- this port expects one directory per device (profiles/<name>/{meta.json,identity.env,gpu.json,cpu.arm64.txt}), and a module from before the profiles landed cannot be used"
    profile_layout_ok=0
else
    PROFILE_NAMES="$(ls -1 "$PROFILE_DIR" 2>/dev/null)"
    for p in $PROFILE_NAMES; do
        [ -d "$PROFILE_DIR/$p" ] || continue
        PROFILE_COUNT=$((PROFILE_COUNT + 1))
        for f in meta.json identity.env gpu.json cpu.arm64.txt; do
            if [ ! -f "$PROFILE_DIR/$p/$f" ]; then
                fail "device identity: the profile $p carries no $f -- a profile is a whole device (its properties, its GPU and its guest CPU) and a half one answers half the questions"
                profile_layout_ok=0
            fi
        done
    done
    if [ "$PROFILE_COUNT" -eq 0 ]; then
        fail "device identity: $PROFILE_DIR holds no profile -- this port expects one directory per device (profiles/<name>/{meta.json,identity.env,gpu.json,cpu.arm64.txt})"
        profile_layout_ok=0
    fi

    # Exactly one profile is the default: the port's own identity.
    default_count=0
    for p in $PROFILE_NAMES; do
        [ -f "$PROFILE_DIR/$p/meta.json" ] || continue
        if grep -q '"default"[[:space:]]*:[[:space:]]*true' "$PROFILE_DIR/$p/meta.json" 2>/dev/null; then
            default_count=$((default_count + 1))
            PROFILE_DEFAULT="$p"
        fi
    done
    if [ "$default_count" -eq 0 ]; then
        fail "device identity: no profile says \"default\": true -- the default profile is the port's own identity, and without one the image and the module tell two different stories"
        profile_layout_ok=0
    elif [ "$default_count" -gt 1 ]; then
        fail "device identity: $default_count profiles say \"default\": true -- exactly one profile is the port's own identity"
        profile_layout_ok=0
        PROFILE_DEFAULT=""
    fi

    # A profile whose identity half is DERIVED is not the port's own: the
    # image's identity is the port's, and the port's image carries a real
    # device's facts.  A derived profile is a candidate, not the default.
    if [ -n "$PROFILE_DEFAULT" ] && [ -f "$PROFILE_DIR/$PROFILE_DEFAULT/meta.json" ]; then
        if grep -q '"captured"[[:space:]]*:[[:space:]]*false' "$PROFILE_DIR/$PROFILE_DEFAULT/meta.json"; then
            fail "device identity: the default profile $PROFILE_DEFAULT is not a captured identity (\"captured\": false) -- the default profile is the port's own identity, and a derived one is not"
            profile_layout_ok=0
        fi
    fi
fi

if [ -f "$AOPC_MK" ] && [ -f tools/mkdisk.sh ]; then
    mk_serial=$(mk_prop "$AOPC_MK" ro.serialno)
    grub_serial=$(shell_var tools/mkdisk.sh FAKE_SERIAL)
    if [ -n "$mk_serial" ] && [ -n "$grub_serial" ] && [ "$mk_serial" != "$grub_serial" ]; then
        fail "device identity: ro.serialno ($mk_serial) and FAKE_SERIAL ($grub_serial) differ -- the command line wins over build.prop, so the device reports $grub_serial"
    elif [ -n "$mk_serial" ] && [ -n "$grub_serial" ]; then
        ok "device identity: ro.serialno and FAKE_SERIAL agree ($mk_serial)"
    fi

    if [ -f "$BUILD_ID_MK" ]; then
        tree_build_id=$(awk -F= '/^BUILD_ID=/ { print $2; exit }' "$BUILD_ID_MK")
        mk_display_id=$(mk_prop "$AOPC_MK" ro.build.display.id)
        if [ -n "$tree_build_id" ] && [ -n "$mk_display_id" ] && [ "$tree_build_id" != "$mk_display_id" ]; then
            fail "device identity: ro.build.display.id ($mk_display_id) does not match the tree's BUILD_ID ($tree_build_id) -- the fingerprint carries the tree's id, so the two would disagree"
        elif [ -n "$tree_build_id" ] && [ -n "$mk_display_id" ]; then
            ok "device identity: ro.build.display.id matches the tree's BUILD_ID ($tree_build_id)"
        fi
    else
        warn "device identity: $BUILD_ID_MK is missing (run ./build.sh sync), the BUILD_ID check did not run"
    fi
fi

# The platform's own name, and the one place where two halves of it have to
# agree.
#
# The tree's release config names the platform, and that one name lands in
# three places at once: ro.build.version.codename, the list the framework
# reads (ro.build.version.all_codenames, Build.java:554) and the
# targetSdkVersion every APEX declares.  The framework compares the last one
# with the second one -- PackageParser.computeTargetSdkVersion -- and refuses
# every APEX that does not match:
#
#   PackageParserException: Requires development platform <name> but this is
#   a release platform.
#
# PackageManagerService throws that inside its own constructor, system_server
# crash-loops, and the port sits at the "Tablet is starting..." animation with
# no wifi and no adb (measured 2026-12-01).  The two halves can only disagree
# if one of them is changed at runtime, which is what the module's reset
# would do -- so the name is changed where both are generated from, in the
# release config, and this gate checks that the tree still says it.
#
# The check reads the tree's flag value, so it needs the tree; without it the
# check names itself instead of passing silently.
RELEASE_CONFIG="android_17/build/release/flag_values/trunk_staging"
if [ -f "$RELEASE_CONFIG/RELEASE_PLATFORM_VERSION_CODENAME.textproto" ]; then
    # The proto's spacing is upstream's business: it wrote "string_value: \"X\""
    # and r2 writes "string_value:  \"X\"" (two spaces). The rule reads the
    # value, not the format, so it takes any number of spaces -- a one-space
    # sed extracted nothing from r2's files and reported the platform as
    # unnamed.
    tree_codename=$(sed -n 's/.*string_value: *"\(.*\)".*/\1/p' "$RELEASE_CONFIG/RELEASE_PLATFORM_VERSION_CODENAME.textproto")
    tree_active=$(sed -n 's/.*string_value: *"\(.*\)".*/\1/p' "$RELEASE_CONFIG/RELEASE_PLATFORM_VERSION_ALL_CODENAMES.textproto")
    if [ "$tree_codename" != "AOPC" ]; then
        fail "device identity: the tree's release config calls the platform \"$tree_codename\", not AOPC -- the name lands in ro.build.version.codename, in the APEXes' targetSdkVersion and in the fingerprints the games read"
    elif [ "$tree_active" != "$tree_codename" ]; then
        fail "device identity: the tree's release config says codename \"$tree_codename\" but its active codenames are \"$tree_active\" -- the APEXes are built against the active list, so the two have to be one name"
    else
        ok "device identity: the tree's release config calls the platform $tree_codename"
    fi
else
    warn "device identity: $RELEASE_CONFIG is missing (run ./build.sh sync), the platform codename check did not run"
fi

# The image and the runtime module must tell the same story.
#
# The image carries the identity itself now (aopc.mk's PRODUCT_PRODUCT_PROPERTIES
# and the kernel command line), and the module's identity file carries it too:
# the module is what turns the userdebug build into a retail one, and it is
# what an image that predates the change still needs. Two copies of one
# machine is a drift waiting to happen, so the values they SHARE are compared
# here -- and a drift is silent: the build is green and the device reports one
# thing to the Java layer and another to the native layer.
#
# The type slot of the fingerprint is deliberately NOT compared: the image is a
# userdebug build and the module makes it a retail one, so the two have to
# disagree there. Everything before it has to agree.
#
# The identity is a PARAMETER, not a constant.  The module's own make-config.py
# reads the same AOPC_IDENTITY, so this gate and the module's installer agree
# on which identity file is the port's -- and a second identity is a file
# beside it, not a code change.  The file that is NOT selected is still held to
# the standard (below: every identity file must agree with itself).
# The port's identity file is the DEFAULT PROFILE's identity.env, unless
# AOPC_IDENTITY names one directly -- the old way, still working, and still
# winning over the profile's own.
IDENTITY_DIR="$PROFILE_DIR"
if [ "$profile_layout_ok" -eq 1 ]; then
    IDENTITY_ENV="${AOPC_IDENTITY:-$PROFILE_DIR/$PROFILE_DEFAULT/identity.env}"
else
    IDENTITY_ENV=""
fi

if [ -z "$IDENTITY_ENV" ]; then
    skipped "the image against the module's identity file" \
        "the module is retired (2026-12-07) and its source is in aopc-spoof/ now -- the identity is in the tree now: android_17/device/aopc/aopc/identity/"
elif [ ! -f "$IDENTITY_ENV" ]; then
    skipped "the image against the module's identity file" \
        "the module is retired (2026-12-07) and its source is in aopc-spoof/ now -- the identity is in the tree now: android_17/device/aopc/aopc/identity/"
elif [ ! -f "$AOPC_MK" ] || [ ! -f "$BOARD_CONFIG_MK" ] || [ ! -f tools/mkdisk.sh ]; then
    skipped "the image against the module's identity file" \
        "the tree is not synced ($AOPC_MK, $BOARD_CONFIG_MK, tools/mkdisk.sh)"
else
    drift=$(python3 - "$IDENTITY_ENV" "$AOPC_MK" "$BOARD_CONFIG_MK" tools/mkdisk.sh <<'PY'
import re
import sys

env_path, aopc_mk, board_mk, mkdisk = sys.argv[1:5]


def read(path):
    with open(path) as fh:
        return fh.read()


def env_prop(text, key):
    """The value of a "key=value" line in the module's identity file."""
    for line in text.splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        k, v = line.split("=", 1)
        if k.strip() == key:
            return v.strip()
    return ""


def mk_prop(text, key):
    """The value of a "key=value" line in a makefile's property list."""
    for line in text.splitlines():
        s = line.strip()
        if not s or s.startswith("#") or "=" not in s:
            continue
        k, v = s.split("=", 1)
        if k.strip() == key:
            return v.strip().rstrip("\\").strip()
    return ""


def mk_var(text, name):
    """The value of a "NAME := value" assignment in a makefile."""
    m = re.search(r"^[ \t]*%s[ \t]*[:?+]?=[ \t]*(.*)$" % re.escape(name), text, re.M)
    if not m:
        return ""
    return m.group(1).strip().strip('"').strip("'")


env_text = read(env_path)
aopc_text = read(aopc_mk)
board_text = read(board_mk)
disk_text = read(mkdisk)

# The image's copy of every value the two share. The left side is the
# property name in the module's identity file; the right side is where the
# IMAGE carries it.
image = {
    "ro.product.model": mk_var(aopc_text, "PRODUCT_MODEL"),
    "ro.product.name": mk_prop(aopc_text, "ro.product.name"),
    "ro.product.device": mk_prop(aopc_text, "ro.product.device"),
    "ro.product.brand": mk_var(aopc_text, "PRODUCT_BRAND"),
    "ro.product.manufacturer": mk_var(aopc_text, "PRODUCT_MANUFACTURER"),
    "ro.product.board": mk_var(board_text, "TARGET_BOOTLOADER_BOARD_NAME"),
    "ro.board.platform": mk_var(board_text, "TARGET_BOARD_PLATFORM"),
    "ro.soc.manufacturer": mk_prop(aopc_text, "ro.soc.manufacturer"),
    "ro.soc.model": mk_prop(aopc_text, "ro.soc.model"),
    "ro.product.first_api_level": mk_prop(aopc_text, "ro.product.first_api_level"),
    "ro.build.display.id": mk_prop(aopc_text, "ro.build.display.id"),
    "ro.hardware": mk_var(disk_text, "HARDWARE_NAME"),
}

bad = []
for key, want in sorted(image.items()):
    if not want:
        bad.append("%s: the image does not carry it" % key)
        continue
    got = env_prop(env_text, key)
    if not got:
        bad.append("%s: the module's identity file does not carry it" % key)
    elif got != want:
        bad.append("%s: the image says %s, the module says %s" % (key, want, got))


def fingerprint_prefix(fp):
    """The fingerprint without its type and tags slots.

    The slots are "brand/product/device : release/id/incremental :
    type/tags", so the last colon-separated part is the type and the tags
    together, and dropping it leaves everything the two halves have to
    agree on -- the release slot INCLUDED.  Dropping the last TWO parts
    (which is what this used to do) threw the release slot away with the
    type, and that is how the image could say "Baklava" and the module
    "17" without the gate noticing: the release slot is what a game reads
    first (measured 2026-12-01, COD Mobile: the codename in that slot is
    what the game's anti-cheat rejects)."""
    parts = fp.split(":")
    return ":".join(parts[:-1]) if len(parts) >= 3 else fp


img_fp = mk_prop(aopc_text, "ro.product.build.fingerprint")
mod_fp = env_prop(env_text, "ro.build.fingerprint")
if not img_fp:
    bad.append("ro.product.build.fingerprint: the image does not carry it")
elif not mod_fp:
    bad.append("ro.build.fingerprint: the module's identity file does not carry it")
elif fingerprint_prefix(img_fp) != fingerprint_prefix(mod_fp):
    bad.append("ro.build.fingerprint: the image says %s, the module says %s"
               % (img_fp, mod_fp))

print("\n".join(bad))
PY
    )
    if [ -n "$drift" ]; then
        while IFS= read -r line; do
            fail "device identity: $line -- the image and the runtime module tell two different stories"
        done <<< "$drift"
    else
        ok "device identity: the image and the module's identity file agree"
    fi

    # ro.product.first_api_level below 35 drags ro.vendor.api_level down with it
    # (init derives the vendor level from it), and libcutils needs 202604 for
    # the memfd policy capability -- below that it falls back to /dev/ashmem,
    # which this kernel does not have. The pin next to it is what makes the
    # shipping API level safe to state.
    first_api=$(mk_prop "$AOPC_MK" ro.product.first_api_level)
    vendor_api=$(mk_prop "$AOPC_MK" ro.vendor.api_level)
    if [ -n "$first_api" ] && [[ "$first_api" =~ ^[0-9]+$ ]] && [ "$first_api" -lt 35 ]; then
        if [ -z "$vendor_api" ]; then
            fail "device identity: ro.product.first_api_level=$first_api needs ro.vendor.api_level pinned in PRODUCT_VENDOR_PROPERTIES -- init derives the vendor level from it, and libcutils would fall back to /dev/ashmem"
        elif [[ "$vendor_api" =~ ^[0-9]+$ ]] && [ "$vendor_api" -lt 202604 ]; then
            fail "device identity: ro.vendor.api_level=$vendor_api is below the 202604 the memfd gate needs (system/core/libcutils/ashmem-dev.cpp:79)"
        else
            ok "device identity: ro.vendor.api_level is pinned ($vendor_api) next to ro.product.first_api_level=$first_api"
        fi
    fi
fi

# Every identity file must agree with ITSELF.
#
# The image can carry one identity, so the check above (the image against the
# module's identity file) can only be about the file that is the port's.  A
# second file -- a candidate for a future switch -- cannot be compared with
# the image, but it can be compared with itself: the fingerprint's slots are
# the brand, the name and the device, the id slot is the build id, and the
# type and tags slots are the build's.  The game cross-checks the display id
# against the fingerprint's id slot, and every partition's fingerprint has to
# say the same thing as the main one.
# Every PROFILE's identity file has to agree with itself -- the image can
# carry one identity, so only the default profile is compared with the image,
# but every profile is a device on its own and each one has to be consistent.
IDENTITY_FILES=$(ls "$PROFILE_DIR"/*/identity.env 2>/dev/null)
if [ -z "$IDENTITY_FILES" ]; then
    skipped "the identity files against themselves" \
        "the module is retired (2026-12-07) and its source is in aopc-spoof/ now -- the identity is in the tree now: android_17/device/aopc/aopc/identity/"
else
    drift=$(python3 - "$IDENTITY_DIR" <<'PY'
import glob
import os
import sys


def read_identity(path):
    """The identity file: "key=value" lines, "#" starts a comment."""
    props = {}
    for line in open(path):
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        props[key.strip()] = value.strip()
    return props


def fingerprint_prefix(fp):
    """The fingerprint without its type and tags slots.

    The slots are "brand/product/device : release/id/incremental :
    type/tags", so the last colon-separated part is the type and the tags
    together, and dropping it leaves everything the two halves have to
    agree on -- the release slot INCLUDED.  Dropping the last TWO parts
    (which is what this used to do) threw the release slot away with the
    type, and that is how the image could say "Baklava" and the module
    "17" without the gate noticing: the release slot is what a game reads
    first (measured 2026-12-01, COD Mobile: the codename in that slot is
    what the game's anti-cheat rejects)."""
    parts = fp.split(":")
    return ":".join(parts[:-1]) if len(parts) >= 3 else fp


bad = []
for path in sorted(glob.glob(os.path.join(sys.argv[1], "*", "identity.env"))):
    name = os.path.basename(os.path.dirname(path))
    props = read_identity(path)
    fp = props.get("ro.build.fingerprint", "")
    if not fp:
        bad.append("%s: it carries no ro.build.fingerprint" % name)
        continue
    parts = fp.split(":")
    if len(parts) != 3:
        bad.append("%s: the fingerprint %s is not brand/device/product:platform/id/incremental:type/tags"
                   % (name, fp))
        continue
    try:
        brand, product, device = parts[0].split("/")
        platform, build_id, incremental = parts[1].split("/")
        build_type, tags = parts[2].split("/")
    except ValueError:
        bad.append("%s: the fingerprint %s does not have its slots" % (name, fp))
        continue

    # The slots that are also properties: the file has to say the same thing twice.
    for key, want in (("ro.product.brand", brand),
                      ("ro.product.name", product),
                      ("ro.product.device", device),
                      ("ro.build.display.id", build_id),
                      ("ro.build.type", build_type),
                      ("ro.build.tags", tags)):
        got = props.get(key)
        if got is None:
            continue
        if got != want:
            bad.append("%s: %s says %s, the fingerprint says %s" % (name, key, got, want))

    # The codename, when the file carries one, is the fingerprint's platform slot.
    codename = props.get("ro.build.version.release_or_codename")
    if codename and codename != platform:
        bad.append("%s: ro.build.version.release_or_codename says %s, the fingerprint says %s"
                   % (name, codename, platform))

    # The release slot carries the NUMBER of the release, not a codename.  A
    # retail device's fingerprint says "17" where this tree's own build used
    # to say "Baklava" (the trunk_staging release config, which calls the
    # platform AOPC now), and the games read that slot: measured 2026-12-01,
    # COD Mobile dies two seconds into libanogs.so's JNI_OnLoad when the
    # codename is in it, and gets past that check when the number is.
    if not platform.isdigit():
        bad.append("%s: the fingerprint's release slot says %s, and a release slot carries the NUMBER of the release"
                   % (name, platform))

    # Every partition's fingerprint has to say the same thing as the main one.
    prefix = fingerprint_prefix(fp)
    for key, value in sorted(props.items()):
        if not key.endswith(".build.fingerprint") or key == "ro.build.fingerprint":
            continue
        if fingerprint_prefix(value) != prefix:
            bad.append("%s: %s says %s, ro.build.fingerprint says %s"
                       % (name, key, value, prefix))

print("\n".join(bad))
PY
    )
    if [ -n "$drift" ]; then
        while IFS= read -r line; do
            fail "device identity: $line -- an identity file whose own slots disagree"
        done <<< "$drift"
    else
        ok "device identity: every profile's identity file agrees with itself ($(echo "$IDENTITY_FILES" | wc -l) profile(s))"
    fi
fi

# The global reset and the module's per-app table must not disagree.
#
# The identity file (tools/aopc-spoof/identity/) is the GLOBAL
# scope: post-fs-data.sh writes every line into the live property area with
# resetprop BEFORE the zygote starts, and the zygote caches what it finds there.
# The module's per-app property table (spoof.json's defaults.props) is the
# PER-APP scope: it is what the native layer answers the guest with.
#
# A property in both, with different values, has two answers: the zygote's and
# the app's native one.  make-config.py lets the identity win over the
# template, so the merged table on the device is never the one that disagrees
# with the image -- but a duplicate in the template is a duplicate that drifts,
# and the drift is invisible until an app reads the property.
#
# "null" is not a value: it means the property does not exist, and it cannot
# disagree with one.
#
# The module repository is gone (the module is retired, 2026-12-07, and its
# source is in aopc-spoof/ now), so the check has neither file and skips with a note.
if [ ! -f "$IDENTITY_ENV" ] || [ ! -f "$SPOOF_JSON" ]; then
    skipped "the global reset against the module's table" \
        "the module is retired (2026-12-07) and its source is in aopc-spoof/ now -- the identity is in the tree now: android_17/device/aopc/aopc/identity/"
else
    drift=$(python3 - "$IDENTITY_ENV" "$SPOOF_JSON" <<'PY'
import json
import sys


def read_identity(path):
    """The identity file: "key=value" lines, "#" starts a comment."""
    props = {}
    for line in open(path):
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        props[key.strip()] = value.strip()
    return props


identity = read_identity(sys.argv[1])
table = json.load(open(sys.argv[2]))
props = table.get("defaults", {}).get("props", {})

bad = []
for key in sorted(set(identity) & set(props)):
    env_value = identity[key]
    table_value = props[key]
    # "null" means the property does not exist; it is not a value.
    if env_value == "null" or table_value is None:
        continue
    if env_value != str(table_value):
        bad.append("%s: the global reset says %s, the module's table says %s"
                   % (key, env_value, table_value))

print("\n".join(bad))
PY
    )
    if [ -n "$drift" ]; then
        while IFS= read -r line; do
            fail "device identity: $line -- the zygote and the app would answer two different values"
        done <<< "$drift"
    else
        ok "device identity: the global reset and the module's table agree"
    fi
fi

# The spoof config names the SoC the game is told about; the board config
# names the platform the image is built for. They are two files edited on
# different days, and when they drift the game is told a phone whose chipname
# and board platform are from different devices.
if [ ! -f "$SPOOF_JSON" ]; then
    skipped "the spoof config against the board platform" \
        "the module is retired (2026-12-07) and its source is in aopc-spoof/ now -- the spoof config is gone with it"
elif [ ! -f "$BOARD_CONFIG_MK" ]; then
    skipped "the spoof config against the board platform" \
        "$BOARD_CONFIG_MK is not there (the tree is not synced)"
else
    board_platform=$(awk -F':=' '/^[[:space:]]*TARGET_BOARD_PLATFORM[[:space:]]*:=/ { print $2; exit }' \
        "$BOARD_CONFIG_MK" | tr -d '[:space:]')
    spoof_platforms=$(python3 - "$SPOOF_JSON" <<'PY'
import json
import sys

cfg = json.load(open(sys.argv[1]))
for pkg, profile in cfg.get("apps", {}).items():
    props = profile.get("props", {})
    for key in ("ro.chipname", "ro.board.platform", "ro.product.board"):
        value = props.get(key)
        if value:
            print("%s %s %s" % (pkg, key, value))
PY
)
    if [ -z "$board_platform" ]; then
        warn "device identity: TARGET_BOARD_PLATFORM is not set in $BOARD_CONFIG_MK, the spoof check did not run"
    elif [ -z "$spoof_platforms" ]; then
        ok "device identity: the spoof config names no platform of its own"
    else
        mismatch=0
        while read -r pkg key value; do
            [ -n "${value:-}" ] || continue
            if [ "$value" != "$board_platform" ]; then
                fail "device identity: the spoof config gives $pkg $key=$value, but the board platform is $board_platform -- the game would see a chipname and a board from two different devices"
                mismatch=1
            fi
        done <<< "$spoof_platforms"
        [ "$mismatch" -eq 0 ] && ok "device identity: the spoof config and the board agree on the platform ($board_platform)"
    fi
fi

# The identity file (tools/aopc-spoof/identity/*.env) is the ONE place the
# machine the port claims to be is written down.  It deliberately names a
# platform of its own -- that is what a spoof is -- so the check against the
# image's board platform does not apply to it.  What must hold is that the
# identity does not tell the game a chip from one device and a board from
# another: the SoC props have to agree with each other.
IDENTITY_DIR="$X86_ROOT/tools/aopc-spoof/profiles"
if [ ! -d "$IDENTITY_DIR" ]; then
    skipped "the SoC names in the module's profile identities" \
        "the module is retired (2026-12-07) and its source is in aopc-spoof/ now -- the identity is in the tree now: android_17/device/aopc/aopc/identity/"
else
    soc_checked=0
    for identity in "$IDENTITY_DIR"/*/identity.env; do
        [ -f "$identity" ] || continue
        soc_checked=$((soc_checked + 1))
        profile=$(basename "$(dirname "$identity")")
        soc=$(awk -F= '/^ro\.(chipname|hardware|product\.board)=/ { print $2; exit }' "$identity")
        soc_count=$(awk -F= '/^ro\.(chipname|hardware|product\.board)=/ { print $2 }' "$identity" \
            | sort -u | wc -l)
        vendor=$(awk -F= '/^ro\.soc\.manufacturer=/ { print $2; exit }' "$identity")
        hardware=$(awk -F= '/^ro\.hardware=/ { print $2; exit }' "$identity")
        product_board=$(awk -F= '/^ro\.product\.board=/ { print $2; exit }' "$identity")
        board_platform=$(awk -F= '/^ro\.board\.platform=/ { print $2; exit }' "$identity")
        if [ -z "$soc" ]; then
            warn "device identity: the profile $profile names no SoC (ro.chipname / ro.hardware / ro.product.board)"
        elif [ "$vendor" = "QTI" ]; then
            # A QUALCOMM PHONE REPORTS THE VENDOR'S NAME in ro.hardware, and
            # the platform's codename beside it.
            #
            # Measured on the reference phone (a real mobile device, 2026-12-05):
            # ro.hardware=qcom, ro.product.board=taro, ro.board.platform=taro
            # -- and the same shape is in the reference presets (gltools'
            # mi11, op8t and rog3, mumu's xiaomi8_arm).  So the rule that
            # every one of the three names has to be the same string forbids
            # the real phone's own shape, and the profile that carried the
            # codename in both places named a device that does not exist.
            #
            # The board names still have to agree with each other: that is
            # the part that says the chip and the board are one device's.
            if [ "$hardware" != "qcom" ]; then
                fail "device identity: the profile $profile is a Qualcomm device (ro.soc.manufacturer=QTI) and reports ro.hardware=$hardware -- a Qualcomm phone reports the vendor's name there (qcom), measured on the reference phone 2026-12-05"
            elif [ -n "$product_board" ] && [ "$product_board" != "$board_platform" ]; then
                fail "device identity: the profile $profile names two different boards (ro.product.board=$product_board, ro.board.platform=$board_platform) -- the game would see a board from one device and a platform from another"
            else
                ok "device identity: the profile $profile names one Qualcomm device ($product_board, the vendor's name in ro.hardware)"
            fi
        elif [ "$soc_count" -ne 1 ]; then
            fail "device identity: the profile $profile names $soc_count different SoCs -- the game would see a chip from one device and a board from another"
        else
            ok "device identity: the profile $profile names one SoC throughout ($soc)"
        fi
    done
    if [ "$soc_checked" -eq 0 ]; then
        skipped "the SoC names in the module's profile identities" \
            "$IDENTITY_DIR carries no profile with an identity.env"
    fi
fi

# The merged table has to FIT.
#
# The module reads its three tables into fixed arrays of MAX_PROPS (256)
# entries (src/aopc-spoof.c:79), and a table that is over the limit does not
# raise an error the port would see: the entries that do not fit are simply
# NOT added, and the app reads a property the table does not carry.  The
# limit is invisible from the outside, so it is measured here -- on the merge
# the installer runs, with the default profile and the module's own template.
#
# All three tables are measured, because all three are MAX_PROPS wide.
if [ "$profile_layout_ok" -ne 1 ]; then
    skipped "the merged property table" \
        "the module is retired (2026-12-07) and its source is in aopc-spoof/ now -- the identity is in the tree now: android_17/device/aopc/aopc/identity/"
elif [ ! -f "$MODULE_DIR/make-config.py" ] || [ ! -f "$SPOOF_JSON" ]; then
    skipped "the merged property table" \
        "the module is retired (2026-12-07) and its source is in aopc-spoof/ now -- the module's own projector is gone with it"
else
    merged=$(mktemp "${TMPDIR:-/tmp}/aopc-merged.XXXXXX")
    if ! AOPC_PROFILE="$PROFILE_DEFAULT" python3 "$MODULE_DIR/make-config.py" \
            --identity-only "$SPOOF_JSON" "$merged" >/dev/null 2>&1; then
        fail "device identity: the module's make-config.py cannot merge the default profile ($PROFILE_DEFAULT) into its own template -- the table the device would get is not the table that was measured here"
        rm -f "$merged"
    else
        merge_report=$(python3 - "$merged" <<'PY'
import json
import sys

cfg = json.load(open(sys.argv[1]))
defaults = cfg.get("defaults", {})
limit = 256
counts = []
bad = []
for key in ("props", "guest_props", "identity"):
    table = defaults.get(key) or {}
    if not isinstance(table, dict):
        continue
    counts.append("%s=%d" % (key, len(table)))
    if len(table) > limit:
        bad.append("%s carries %d entries, and the module's array holds %d -- the entries that do not fit are NOT added, and the app reads a property the table does not carry"
                   % (key, len(table), limit))
print("COUNTS " + " ".join(counts))
for problem in bad:
    print("BAD " + problem)
PY
)
        rm -f "$merged"
        counts=$(printf '%s\n' "$merge_report" | sed -n 's/^COUNTS //p')
        problems=$(printf '%s\n' "$merge_report" | sed -n 's/^BAD //p')
        if [ -n "$problems" ]; then
            while IFS= read -r line; do
                [ -n "$line" ] || continue
                fail "device identity: $line"
            done <<< "$problems"
        else
            ok "device identity: the merged table fits the module's arrays ($counts, limit 256)"
        fi
    fi
fi

# The two flat files the runtime reads have to BE what the module's config
# projects.
#
# They are GENERATED (tools/identity-templates.py) and committed, because the
# image must carry the identity whether or not the module is fetched -- the
# module is optional for the build, and PRODUCT_COPY_FILES fails the build on
# a file that is not there.  So the projection is run here and the committed
# file is compared with it: the table the image carries and the table the
# port measures cannot drift apart.
IDENTITY_FILES_DIR="android_17/device/aopc/aopc/identity"
if [ "$profile_layout_ok" -ne 1 ]; then
    skipped "the identity files" \
        "the module is retired (2026-12-07) and its source is in aopc-spoof/ now -- the identity is in the tree now: android_17/device/aopc/aopc/identity/"
elif [ ! -f tools/identity-templates.py ]; then
    skipped "the identity files" "tools/identity-templates.py is not there"
else
    idtmp=$(mktemp -d "${TMPDIR:-/tmp}/aopc-identity.XXXXXX")
    if ! python3 tools/identity-templates.py "$MODULE_DIR" "$idtmp" >/dev/null 2>&1; then
        fail "device identity: the projection cannot run -- the module's make-config.py cannot merge the default profile into its own template"
    else
        drift=""
        if [ ! -f "$IDENTITY_FILES_DIR/identity.env" ]; then
            drift="$drift identity.env is missing"
        elif ! diff -q "$idtmp/identity.env" "$IDENTITY_FILES_DIR/identity.env" >/dev/null 2>&1; then
            drift="$drift identity.env is not what the module's config projects"
        fi

        # The app list is the projection PLUS the port's OWN test app.
        #
        # The tester is the port's own build tester: it answers "does an app
        # on this port see the identity", and it can only answer that if it
        # is ARMED like a game -- the identity and the path policy are both
        # per armed package, so an unarmed tester measures the HOST and
        # reports a false "the identity is not working".  It is not one of
        # the module's apps (the module is retired), so the projection does
        # not carry it, and the shipped list may carry it as the port's own.
        if [ ! -f "$IDENTITY_FILES_DIR/identity.apps" ]; then
            drift="$drift identity.apps is missing"
        else
            PORT_OWN_APPS="aopc.osarch.probe"
            tmp=$(mktemp -d)
            awk '!/^#/ && NF >= 1 { print $1 }' "$idtmp/identity.apps" | sort -u > "$tmp/projected"
            awk '!/^#/ && NF >= 1 { print $1 }' "$IDENTITY_FILES_DIR/identity.apps" | sort -u > "$tmp/shipped"
            missing=$(comm -23 "$tmp/projected" "$tmp/shipped" | tr '\n' ' ')
            extra=$(comm -13 "$tmp/projected" "$tmp/shipped" | tr '\n' ' ')
            rm -rf "$tmp"
            if [ -n "$missing" ]; then
                drift="$drift identity.apps is missing $missing"
            fi
            wrong=""
            for p in $extra; do
                own_found=0
                for own in $PORT_OWN_APPS; do
                    if [ "$p" = "$own" ]; then
                        own_found=1
                        break
                    fi
                done
                if [ "$own_found" != 1 ]; then
                    wrong="$wrong $p"
                fi
            done
            if [ -n "$wrong" ]; then
                drift="$drift identity.apps carries names that are neither projected nor the port's own:$wrong"
            fi
        fi
        rm -rf "$idtmp"
        if [ -n "$drift" ]; then
            fail "device identity:$drift -- run: python3 tools/identity-templates.py tools/aopc-spoof android_17/device/aopc/aopc/identity"
        else
            ok "device identity: the identity files agree with the module's config and the port's own app list"
        fi
    fi
fi

# The image's path policy has to BE the measured rule set.
#
# The paths are the ones the anti-cheat's brand scan finds on the port (the
# measured rule set), and the image carries them: the daemon publishes them
# for every package on the app list, so the lever is in force after every
# boot instead of being armed by hand after every reboot.
#
# The AREA is the second set.  It is not a brand record: it is the port's own
# property surface, and it has its own measured file (the probe maps the area
# from the guest and reads the port's real values out of it).  The policy is
# the two of them together.
#
# The COUNT is the third set: the sysfs file that says which cores are up.
# The game's own report carried the host's core count (16 on a sixteen-core
# host, where the tablet has eight), and hiding that one path from the
# armed package makes the report say eight.  It has its own measured file
# too, because the OTHER half of the same answer (.../cpu/possible) makes
# the report say one and must NOT be in the image's policy.
POLICY_PATHS_FILE="$IDENTITY_FILES_DIR/policy.paths"
POLICY_MEASURED="tools/check-data/measured-brand-holes.txt"
POLICY_AREA="tools/check-data/measured-area-holes.txt"
POLICY_COUNT="tools/check-data/measured-count-holes.txt"
POLICY_INPUT="tools/check-data/measured-input-holes.txt"
if [ ! -f "$POLICY_PATHS_FILE" ]; then
    fail "device identity: policy.paths is missing"
elif [ ! -f "$POLICY_MEASURED" ]; then
    skipped "the path policy" "$POLICY_MEASURED is not there"
elif [ ! -f "$POLICY_AREA" ]; then
    fail "device identity: $POLICY_AREA is missing"
elif [ ! -f "$POLICY_COUNT" ]; then
    fail "device identity: $POLICY_COUNT is missing"
elif [ ! -f "$POLICY_INPUT" ]; then
    fail "device identity: $POLICY_INPUT is missing"
else
    measured_paths=$( { awk '!/^#/ && NF >= 2 { print $2 }' "$POLICY_MEASURED"
                       awk '!/^#/ && NF >= 1 { print $1 }' "tools/check-data/measured-pc-holes.txt"
                       awk '!/^#/ && NF >= 1 { print $1 }' "$POLICY_AREA"
                       awk '!/^#/ && NF >= 1 { print $1 }' "$POLICY_COUNT"
                       awk '!/^#/ && NF >= 1 { print $1 }' "$POLICY_INPUT"; } | sort -u)
    # A line may carry an EXCEPTION -- "!<package> <path>" hides the path
    # from every package on the list except that one -- so the path is the
    # second field on such a line.
    shipped_paths=$(awk '!/^#/ && NF >= 1 { if ($1 ~ /^!/) { print $2 } else { print $1 } }' "$POLICY_PATHS_FILE" | sort -u)

    # The port's OWN paths are not a brand record: they are the port itself.
    # Two of them are the port's NAME (the directories an app can list and
    # read), and three are the port's own emulator MARKS -- the virtio bus a
    # bare PC has no answer for, the QEMU misc device a host without QEMU
    # does not have, and the x86 oat tree a phone does not have either.  The
    # anti-cheat was SEEN to read the three (the kernel's tracer, 2026-12-07,
    # docs/codm/data/measured-live-marks.txt), and a phone answers none of
    # them, so they belong here.  So the shipped set has to hold every
    # measured path, and any path beyond them has to be one of the port's own.
    # The TRANSLATOR'S marks are the port's own too: Digitalis registers
    # arm64 binfmt handlers (a phone runs arm64 natively and registers
    # nothing), and the registration strings, rc file and runner binaries
    # name the translator.  The runners carry the instrument's exception;
    # the registration directory and rc are hidden outright.
    #
    # The PORT'S OWN FILES, measured against a real phone (a LineageOS Poco
    # F5 over USB, 2026-12-11, docs/codm/data/measured-phone-vs-port-files
    # .txt): the names below are on the port and are not on a phone, and a
    # game that lists the directory sees them.  They are the port's own
    # NAME (aopc*), the port's own ARCHITECTURE (x86_64 next to the x86
    # tree) and the ROOT binary a phone does not have.
    #
    # /system/etc/aopc is the port's own too: it holds the two
    # registration strings the port ships (a phone registers nothing), and
    # they NAME the interpreter -- which is the path the anti-cheat's own
    # rule set knows.  Measured on the port, 2026-12-12: a game read
    # them (stat, open and listing all "there"), and with the rule in the
    # table it cannot (stat=absent open=absent).
    PORT_OWN_PATHS="/data/aopc
/system/etc/aopc
# The MACHINE ITSELF: its own BIOS identity (the DMI carries the name of the
# machine the kernel was built on), the host's own module list (one directory
# per loaded module: i915, amdgpu, intel_idle, kvm...) and the UEFI tables.
# A phone has none of the three, and the anti-cheat's own rules name one of
# the module trees (the Intel ACPI sound module).
/sys/devices/virtual/dmi
/sys/module
/sys/firmware/efi
/sys/bus/virtio
/sys/class/misc/qemu
/system/framework/x86
/system/framework/x86_64
/system/framework/oat/x86
/sys/module/snd_intel_sdw_acpi
/vendor/firmware/intel
/system/xbin/su
/proc/sys/fs/binfmt_misc
/sys/kernel/debug
/sys/kernel/tracing
# THE MACHINE'S OWN DISKS.  The partition table and the block devices carry
# the PC's own names -- "sda", "sda1" .. "sda5", "nvme0n1" -- and a phone
# carries its own storage names ("mmcblk0p1" and the rest).  The property
# half of the same family is already absent (the identity table declares
# dev.mnt.blk.* and dev.mnt.dev.* absent, because the port's answers there
# are the PC's own), so these two are the file half of it.  Measured on the
# port, 2026-12-22: both are gone from the game's own view and the game
# runs (docs/games-debugging/README.md, the section on the path policy).
/proc/partitions
/sys/block
/sys/fs/bpf/aopc
/data/adb
/data/data/me.weishu.kernelsu
/data/user/0/me.weishu.kernelsu
# The DEVICE-PROTECTED store of the same manager app: the port's own root.
# The reason is in the port's own policy.paths.
/data/user_de/0/me.weishu.kernelsu
/system/etc/binfmt_misc
/system/etc/init/berberis.rc
/system/bin/berberis_program_runner_binfmt_misc_arm64
/system/bin/berberis_program_runner_arm64
/system/bin/kcmdlinemodprobe
/system/lib64/libclang_rt.asan-x86_64-android.so
/system/lib64/libclang_rt.ubsan_standalone-x86_64-android.so
/system/lib64/libclcore_x86.bc
/vendor/lib64/hw/vulkan.amd.so
/vendor/lib64/hw/vulkan.intel.so
/vendor/lib64/hw/vulkan.nouveau.so
/vendor/lib64/libdrm_amdgpu.so
/system/lib/libclang_rt.asan-i686-android.so
/system/lib/libclang_rt.ubsan_standalone-i686-android.so
/system/lib/libclcore_x86.bc
/system/bin/tinycap
/system/bin/tinyhostless
/system/bin/tinymix
/system/bin/tinypcminfo
/system/bin/tinyplay
# The PC's EIGHT EXTRA CORES.  The port runs on a PC with sixteen cores and
# the device it claims to be has eight, so the extra eight are the port's
# own marks: the anti-cheat was SEEN to open them (the kernel's tracer,
# 2026-12-07, docs/codm/data/measured-live-marks.txt) and a phone has no
# such directory.  The COUNT is answered elsewhere -- the table hides
# cpu/online and the identity answers eight cores -- so these rules are
# about the cores the machine has, not about the number it reports.
# /sys/devices/system/cpu/possible is NOT one of them: hiding it makes the
# game's own report say one core (measured 2026-12-08,
# docs/codm/94-the-count-is-the-host-s-cores.md).
/sys/devices/system/cpu/cpu8
/sys/devices/system/cpu/cpu9
/sys/devices/system/cpu/cpu10
/sys/devices/system/cpu/cpu11
/sys/devices/system/cpu/cpu12
/sys/devices/system/cpu/cpu13
/sys/devices/system/cpu/cpu14
/sys/devices/system/cpu/cpu15
/sys/devices/system/cpu/cpufreq/policy8
/sys/devices/system/cpu/cpufreq/policy9
/sys/devices/system/cpu/cpufreq/policy10
/sys/devices/system/cpu/cpufreq/policy11
/sys/devices/system/cpu/cpufreq/policy12
/sys/devices/system/cpu/cpufreq/policy13
/sys/devices/system/cpu/cpufreq/policy14
/sys/devices/system/cpu/cpufreq/policy15
/vendor/etc/fstab.aopc
/vendor/bin/aopc_audio_setup
/vendor/bin/aopc_control
/vendor/bin/aopc_gpu_pm.sh
/vendor/bin/aopc_ksu_check.sh
/vendor/bin/aopc_select_egl.sh
# The port's OWN INPUT DEVICES.  The port is a PC that is played with a
# mouse and a keyboard, and the devices are the port's own marks: a tablet
# has no USB host bus, no HID bus, no PS/2 controller and no raw HID node.
# Measured on the port, 2026-12-18, with the port's own probe as the game's
# uid and a MCHOSE M7 Ultra mouse plugged in: the game could open the USB
# bus (the mouse's own product string, and the xHCI driver's version string,
# which carries the port's kernel version), the HID bus, the input device
# tree, the LED class and the i8042 serial port.
#
# /sys/class/input was already on the list, and it hid the CLASS directory
# and nothing else: every device in it is a symlink, and the kernel compares
# the RESOLVED path, so /sys/class/input/event11 resolved to
# /sys/devices/virtual/input/... and was still there.  The rule on the
# device tree is the one that closes it.
/data/adb/ksu
/data/adb/ksud
/data/adb/modules
/data/adb/modules_disabled
/data/local/tmp
/dev/hidraw0
/dev/hidraw1
/dev/hidraw2
/dev/hidraw3
/sys/bus/hid
/sys/bus/usb
/sys/class/leds
/sys/devices/platform/i8042
/sys/devices/virtual/input"
    tmp=$(mktemp -d)
    printf '%s\n' $measured_paths | sort -u > "$tmp/measured"
    printf '%s\n' $shipped_paths | sort -u > "$tmp/shipped"
    # A measured path is COVERED when a shipped path is it, or is a
    # directory above it: the kernel's own rule is "the path itself, or
    # something under it", and the policy spends one rule on a whole
    # directory instead of one rule per file in it.
    missing=$(awk 'NR==FNR { s[$0]=1; next } {
        path=$0
        if (path in s) next
        n=length(path)
        for (i=1; i<n; i++) {
            d=substr(path, 1, i)
            if ((d in s) && substr(path, i+1, 1) == "/") next
        }
        print path
    }' "$tmp/shipped" "$tmp/measured" | tr '\n' ' ')
    extra=$(comm -13 "$tmp/measured" "$tmp/shipped" | tr '\n' ' ')
    rm -rf "$tmp"

    if [ -n "$missing" ]; then
        fail "device identity: these measured paths are not in the image's policy.paths:$missing"
    elif [ -n "$extra" ]; then
        wrong=""
        for p in $extra; do
            own_found=0
            for own in $PORT_OWN_PATHS; do
                if [ "$p" = "$own" ]; then
                    own_found=1
                    break
                fi
            done
            if [ "$own_found" != 1 ]; then
                wrong="$wrong $p"
            fi
        done
        if [ -n "$wrong" ]; then
            fail "device identity: the image's policy.paths carry paths that are neither measured nor the port's own:$wrong"
        else
            ok "device identity: the image's path policy is the measured rule set and the port's own directories"
        fi
    else
        ok "device identity: the image's path policy is the measured rule set"
    fi
fi

# The image's guest cpuinfo is the port's own table of the CPU.
#
# The file in the image (device/aopc/aopc/houdini/etc/houdini/cpuinfo.arm64.txt)
# is what the seed hands to the translator, and it is a copy of a real SM8550
# dump (the Galaxy S23 Ultra's: the same SoC and the same vendor).  The rule
# here is the one that keeps the guest's CPU honest: ARM's implementer, ARM's
# part ids, the clusters the Tab S9 Ultra really has (one X3, two A715, two
# A710, three A510), the Hardware line, and the Features line -- the one the
# translator turns into the guest's AT_HWCAP.
#
# The shape matters as much as the values: a "Processor : AArch64 Processor
# rev 1 (aarch64)" line is the ANDROID EMULATOR's cpuinfo, and no phone
# reports it, so it is checked for here too.
CPUINFO=android_17/device/aopc/aopc/houdini/etc/houdini/cpuinfo.arm64.txt
if [ ! -f "$CPUINFO" ]; then
    skipped "the image's guest cpuinfo" "$CPUINFO is not there"
else
    drift=$(python3 - "$CPUINFO" <<'PY'
import re
import sys

path = sys.argv[1]
with open(path) as fh:
    text = fh.read()

bad = []

# The eight cores, in the order a real SM8550 kernel lists them.
expected = [
    ("0xd46", "0x1", "1"),   # Cortex-A510, r0p1
    ("0xd46", "0x1", "1"),
    ("0xd46", "0x1", "1"),
    ("0xd4d", "0x1", "0"),   # Cortex-A715, r1p0
    ("0xd4d", "0x1", "0"),
    ("0xd47", "0x2", "0"),   # Cortex-A710, r2p0
    ("0xd47", "0x2", "0"),
    ("0xd4e", "0x1", "0"),   # Cortex-X3, r1p0
]

blocks = re.findall(
    r"processor\s*:\s*(\d+)\n(.*?)(?=\nprocessor|\nHardware|$)", text, re.S)
if len(blocks) != len(expected):
    bad.append("%s has %d processor block(s), the Tab S9 Ultra has %d"
               % (path, len(blocks), len(expected)))
else:
    for index, (number, body) in enumerate(blocks):
        part, variant, revision = expected[index]
        if int(number) != index:
            bad.append("the block %s is numbered %s" % (index, number))
        for name, want in (("CPU implementer", "0x41"),
                           ("CPU part", part),
                           ("CPU variant", variant),
                           ("CPU revision", revision),
                           ("CPU architecture", "8"),
                           ("BogoMIPS", "38.40")):
            m = re.search(name + r"\s*:\s*(\S+)", body)
            if not m:
                bad.append("the block %d has no %s line" % (index, name))
            elif m.group(1) != want:
                bad.append("the block %d says %s %s and the silicon says %s"
                           % (index, name, m.group(1), want))
        if "Features" not in body:
            bad.append("the block %d has no Features line -- that line is what becomes the guest's AT_HWCAP"
                       % index)

# The Features line: the tokens the translator can back, and only those.
#
# MEASURED (2026-12-25, on the port):
#
# * The donor copies the Features LINE into a 128-byte buffer (sub_2B6480,
#   the feature parser), so the line may be at most 127 characters.  With
#   the "Features\t: " prefix that leaves 116 for the value, and one
#   character more is fatal: the donor writes to its own marker address and
#   every arm64 app dies at once with "dead: 0x1001" (SIGSEGV, fault addr
#   0xdead1001).  The line's LENGTH is what killed the long list, not the
#   words in it.
# * The tokens are the ones the translator executes CORRECTLY.  The port's
#   own probe (tools/feat-probe.c) runs one instruction per test on the
#   port: the half-precision arithmetic and load/store, LDAPR and SDOT all
#   execute and answer right, so fphp, asimdhp, lrcpc and asimddp may be
#   in the line.  "cpuid" is refused outright -- the guest is killed with
#   SIGILL the moment the translator starts -- and "asimdrdm" is executed
#   wrongly (FRINTX answers 2 for 2.5, where ARM says 3), so neither may
#   be in it.
# * "atomics" has to be in it: it is the guest's AT_HWCAP_ATOMICS, and the
#   port's games ask for it.
features = None
for line in text.splitlines():
    if line.startswith("Features"):
        features = line.split(":", 1)[1].strip()
        break
want_features = "fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp lrcpc dcpop asimddp"
if features is None:
    bad.append("%s carries no Features line" % path)
elif len(features) > 116:
    bad.append("the Features line is %d characters and the donor's buffer holds 116"
               % len(features))
elif features != want_features:
    bad.append("the Features line is %r and it should be %r" % (features, want_features))

# The Hardware line: the SoC the port claims to be.
hardware = None
for line in text.splitlines():
    if line.startswith("Hardware"):
        hardware = line.split(":", 1)[1].strip()
        break
if hardware != "Qualcomm Technologies, Inc SM8550":
    bad.append("the Hardware line is %r and it should be the SM8550's own" % hardware)

# The emulator's own shape, and the lines a phone does not have.
for line in ("Processor :", "model name"):
    if line in text:
        bad.append("%s carries a %r line -- that is the ANDROID EMULATOR's cpuinfo, and no phone reports it"
                   % (path, line.strip()))

print("\n".join(bad))
PY
    )
    if [ -n "$drift" ]; then
        while IFS= read -r line; do
            fail "device identity: $line"
        done <<< "$drift"
    else
        ok "device identity: the image's guest cpuinfo is the Tab S9 Ultra's own CPU"
    fi
fi

# The boot chain carries THREE names, and they are not the same name.
#
#   ro.hardware           the DEVICE's identity name ("kalama"), and it comes
#                         from the command line: init copies ro.boot.hardware
#                         into ro.hardware (property_service.cpp:1350).
#   fstab.<suffix>        the PORT's own name ("aopc"): libfstab names the
#                         fstab file after the suffix and asks for
#                         "fstab_suffix" BEFORE it asks for "hardware"
#                         (system/fs/fs_mgr/libfstab/fstab.cpp:472).
#   init.<ro.hardware>.rc the device rc init imports
#                         (/vendor/etc/init/hw/init.${ro.hardware}.rc,
#                         system/core/rootdir/init.rc:10), which has to reach
#                         the port's own rc.
#
# The 2026-11-21 image panicked because androidboot.hardware was changed to
# the identity name and the other two still carried the port's: the first
# stage found an EMPTY fstab, mounted nothing, and the kernel panicked before
# init started ("First stage mount skipped (missing/incompatible/empty fstab in
# device tree)", first_stage_mount.cpp:102). The failure is silent in a build
# and fatal on the machine, so it is checked here.
if [ -f tools/mkdisk.sh ] && [ -f "$AOPC_MK" ]; then
    boot_chain=$(python3 - tools/mkdisk.sh "$AOPC_MK" "$X86_ROOT/android_17/device/aopc/aopc" <<'PY'
import os
import re
import sys

mkdisk_path, aopc_mk, devtree = sys.argv[1:4]


def read(path):
    with open(path) as fh:
        return fh.read()


def mk_var(text, name):
    m = re.search(r"^[ \t]*%s[ \t]*[:?+]?=[ \t]*(.*)$" % re.escape(name), text, re.M)
    return m.group(1).strip().strip('"').strip("'") if m else ""


disk = read(mkdisk_path)
aopc = read(aopc_mk)
device_mk = read(os.path.join(devtree, "device.mk"))

hardware = mk_var(disk, "HARDWARE_NAME")
suffix = mk_var(disk, "FSTAB_SUFFIX")
product_device = mk_var(aopc, "PRODUCT_DEVICE")

bad = []

# 1. the command line has to carry the fstab suffix, in EVERY entry
#
# The menu's top level is a set of "submenu" blocks, and the BOOTABLE
# entries are the "menuentry" items inside them -- a submenu entry has no
# linux line of its own, it only opens its submenu. So the entries to count
# are the menuentry lines, indented or not.
entries = re.findall(r"^[ \t]*menuentry ", disk, re.M)
carrying = re.findall(r"androidboot\.fstab_suffix=\$\{FSTAB_SUFFIX\}", disk)
if not entries:
    bad.append("no GRUB entry found in tools/mkdisk.sh")
if not suffix:
    bad.append("tools/mkdisk.sh does not define FSTAB_SUFFIX -- the fstab's name is the "
               "port's own, and libfstab asks for the suffix before the hardware name")
elif len(carrying) != len(entries):
    bad.append("%d of %d GRUB entries do not carry androidboot.fstab_suffix -- the "
               "first stage would find no fstab and the kernel would panic before init "
               "starts" % (len(entries) - len(carrying), len(entries)))

# 2. the fstab file the suffix names has to exist and reach the ramdisk
if suffix:
    fstab = os.path.join(devtree, "fstab.%s" % suffix)
    if not os.path.isfile(fstab):
        bad.append("the device tree has no fstab.%s -- the suffix names the fstab file" % suffix)
    elif "first_stage_ramdisk/fstab.%s" % suffix not in device_mk:
        bad.append("fstab.%s is not installed into the ramdisk's first_stage_ramdisk -- the "
                   "first stage reads it from there" % suffix)

# 3. init imports the device rc by ro.hardware, so that name has to exist and
#    has to reach the port's own rc
if hardware and product_device:
    bridge = os.path.join(devtree, "init.%s.rc" % hardware)
    if not os.path.isfile(bridge):
        bad.append("the device tree has no init.%s.rc -- init imports "
                   "/vendor/etc/init/hw/init.${ro.hardware}.rc, and ro.hardware is %s"
                   % (hardware, hardware))
    else:
        body = read(bridge)
        if "init.%s.rc" % product_device not in body:
            bad.append("init.%s.rc does not import init.%s.rc -- the port's device rc would "
                       "never be loaded" % (hardware, product_device))
        if "etc/init/hw/init.%s.rc" % hardware not in device_mk:
            bad.append("init.%s.rc is not installed into the vendor's etc/init/hw -- init "
                       "would not find it" % hardware)
    if "etc/init/hw/init.%s.rc" % product_device not in device_mk:
        bad.append("the port's own init.%s.rc is not installed into the vendor's etc/init/hw"
                   % product_device)

print("\n".join(bad))
PY
    )
    if [ -n "$boot_chain" ]; then
        while IFS= read -r line; do
            fail "boot chain: $line"
        done <<< "$boot_chain"
    else
        ok "boot chain: the command line carries the fstab suffix, and the device rc reaches the port's rc"
    fi
fi

# ------------------------------------------------ the image's own claims --
# The property area is GLOBAL: one area for the whole device.  A property in
# it is a property every app sees, and the anti-cheat's rule VM walks that
# area (find_nth + read), so a property that says "x86" there cannot be
# per-app and cannot be answered for one app only.  Absent is what a phone
# has, and the port's runtime module already answered "absent" for these
# three (spoof.json: ro.dalvik.vm.isa.arm, ro.dalvik.vm.isa.arm64 and
# ro.enable.native.bridge.exec are null there).
#
# They were in the image until 2026-12-05, set for parity with the donor's
# setup.  This is the gate that keeps them out: the value is what the rule VM
# would read, and the image is the only place the area gets them from.
DEVICE_MK_BRIDGE="android_17/device/aopc/aopc/device.mk"
AOPC_MK_BRIDGE="android_17/device/aopc/aopc/aopc.mk"
claims=""
for p in ro.dalvik.vm.isa.arm ro.dalvik.vm.isa.arm64 ro.enable.native.bridge.exec; do
    for mk in "$DEVICE_MK_BRIDGE" "$AOPC_MK_BRIDGE"; do
        [ -f "$mk" ] || continue
        v=$(mk_prop "$mk" "$p")
        [ -n "$v" ] && claims="$claims $p=$v ($mk)"
    done
done
if [ -n "$claims" ]; then
    fail "device identity: the image carries$claims -- the property area is global, so a property that says x86 there is a property every app sees, and absent is what a phone has"
else
    ok "device identity: the image carries no x86 bridge claim in the property area"
fi

# The bridge itself has to stay: ART dlopen()s this name and resolves one
# symbol from it, so a port without it is a port without a native bridge.
bridge_name=$(mk_prop "$DEVICE_MK_BRIDGE" ro.dalvik.vm.native.bridge)
if [ -z "$bridge_name" ]; then
    fail "device identity: ro.dalvik.vm.native.bridge is not set -- ART dlopen()s that name and resolves one symbol from it, so the native bridge has to keep it"
else
    ok "device identity: the native bridge is $bridge_name"
fi
# ------------------------------------------- the vendor's own property names --
# AOSP's check on the merged vendor/odm property contexts is switched off for
# this device (BUILD_BROKEN_VENDOR_PROPERTY_NAMESPACE in BoardConfig.mk): the
# fetched Widevine prebuilt ships one property whose name is Google's, and the
# name is what the CDM reads. The port's own vendor contexts are then the
# only ones it owns, so they are checked here, with the same allowed
# prefixes AOSP's own check uses (system/sepolicy/tests/check_prop_prefix.py).
VENDOR_CTX="$X86_ROOT/android_17/device/aopc/aopc/sepolicy/property_contexts"
if [ -f "$VENDOR_CTX" ]; then
    ctx_checked=1
    if ! ctx_bad=$(python3 - "$VENDOR_CTX" <<'PY'
import re
import sys

ALLOWED = ('ctl.odm.', 'ctl.vendor.', 'ctl.start$odm.', 'ctl.start$vendor.',
           'ctl.stop$odm.', 'ctl.stop$vendor.', 'init.svc.odm.', 'init.svc.vendor.',
           'ro.boot.', 'ro.hardware.', 'ro.odm.', 'ro.vendor.', 'odm.',
           'persist.odm.', 'persist.vendor.', 'vendor.')
LINE = re.compile(r'^\s*(\S+)\s+u:object_r:([^:]+):s0')

bad = []
for raw in open(sys.argv[1]):
    line = raw.strip()
    if not line or line.startswith('#'):
        continue
    m = LINE.match(line)
    if not m:
        bad.append("malformed: %s" % line)
        continue
    if not m.group(1).startswith(ALLOWED):
        bad.append("not vendor-prefixed: %s" % m.group(1))
print("\n".join(bad))
PY
    ); then
        # A checker that cannot run has checked nothing.  Its exit status was
        # dropped here, so a broken checker answered with an empty list and
        # the gate said "ok": the one check left on the vendor's property
        # names could not fail.
        fail "vendor contexts: the checker failed -- the vendor-prefix rule was NOT checked"
        ctx_bad=""
        ctx_checked=0
    fi
    if [ "$ctx_checked" = 1 ]; then
        if [ -n "$ctx_bad" ]; then
            fail "vendor contexts: $(echo "$ctx_bad" | tr '\n' ';') -- a vendor property's name has to be vendor-prefixed"
        else
            ok "vendor contexts: every property in the port's own vendor contexts is vendor-prefixed"
        fi
    fi
else
    # A check that did not run has to say so: a gate that disappears is a gate
    # the reader cannot tell from one that passed.  skipped() carries a
    # "device identity:" prefix that does not fit here, so this one warns in
    # its own name.
    warn "vendor contexts: the check did not run -- the port's own vendor contexts file is missing (device/aopc/aopc/sepolicy/property_contexts)"
fi

# ------------------------------- what the ELF copy override covers ----------
# BUILD_BROKEN_ELF_PREBUILT_PRODUCT_COPY_FILES switches AOSP's check on ELF
# files copied through PRODUCT_COPY_FILES off for this device
# (BoardConfig.mk).  The Widevine CDM needs it: it brings its own
# libcrypto.so, libc++.so, libbase.so and libcutils.so, and they cannot be
# modules -- they carry the platform's names on purpose, and the init rc
# points LD_LIBRARY_PATH at /vendor/lib64/rikers so they shadow nothing.
#
# The switch is device-wide, so the port checks what it covers: every ELF the
# product copies has to be one of the CDM's own files.  A switch that is off
# is only honest if something says what it lets through.
#
# The walk follows the WHOLE product config: the product's own makefile, every
# makefile it inherits and what they inherit in turn -- 48 of them today.  Two
# files would not do: the switch covers every copy pair the build sees, so a
# copy pair added by an inherited recipe would have passed the gate in
# silence.
elf_out=""
elf_ran=0
if ! elf_out=$(python3 - "$X86_ROOT/android_17" <<'PY'
import glob
import os
import re
import sys

ROOT = sys.argv[1]
ALLOWED = "vendor/google/proprietary/widevine-prebuilt/"
# The product's own makefile: the walk starts there and follows the
# inherit-product lines it finds.
START = "device/aopc/aopc/aopc.mk"
INHERIT = re.compile(r"\$\(call\s+inherit-product(?:-if-exists)?\s*,((?:[^()]|\$\([^()]*\))*)\)")


def expand(s, base):
    # The make variables the port's product config uses.  LOCAL_PATH is the
    # directory of the file that used it, which is what make means by it.
    s = s.replace("$(LOCAL_PATH)", base)
    s = s.replace("$(SRC_TARGET_DIR)", "build/target")
    s = s.replace("$(WIDEVINE_PREBUILT_ROOT)",
                  "vendor/google/proprietary/widevine-prebuilt")
    s = s.replace("$(TOPDIR)/", "").replace("$(TOPDIR)", "")
    return s


def blocks(text):
    # The PRODUCT_COPY_FILES lines, with their continuations.
    lines = text.splitlines()
    i = 0
    while i < len(lines):
        if "PRODUCT_COPY_FILES" in lines[i]:
            buf = lines[i]
            while buf.rstrip().endswith("\\") and i + 1 < len(lines):
                i += 1
                buf += " " + lines[i]
            yield buf
        i += 1


def sources(text, base):
    # The source file of every copy pair in this makefile.
    out = []
    for buf in blocks(text):
        globbed = False
        for m in re.finditer(r"\$\(wildcard\s+([^)]+)\)", buf):
            pat = expand(m.group(1).strip(), base)
            if "$(" in pat:
                continue
            globbed = True
            out.extend(("FILE", f[len(ROOT) + 1:])
                       for f in sorted(glob.glob(os.path.join(ROOT, pat))))
        for tok in re.split(r"[\s\\]+", buf):
            if ":" not in tok or tok.startswith("PRODUCT"):
                continue
            src = tok.split(":", 1)[0]
            if not src:
                continue
            s = expand(src, base)
            if "$(" in s:
                if s == "$(f)" and globbed:
                    continue
                out.append(("UNRESOLVED", src))
                continue
            out.append(("FILE", s))
    return out


bad = []
unresolved = []
count = 0
seen = set()
read_files = []
stack = [START]
while stack:
    mk = stack.pop()
    if mk in seen:
        continue
    seen.add(mk)
    path = os.path.join(ROOT, mk)
    if not os.path.isfile(path):
        continue
    text = open(path).read()
    read_files.append(mk)
    base = os.path.dirname(mk)
    for m in INHERIT.finditer(text):
        target = expand(m.group(1).strip(), base)
        if "$(" in target:
            unresolved.append("INHERIT %s" % m.group(1).strip())
            continue
        if not target.endswith(".mk"):
            target += ".mk"
        stack.append(target)
    for kind, s in sources(text, base):
        if kind == "UNRESOLVED":
            unresolved.append(s)
            continue
        full = os.path.join(ROOT, s)
        if not os.path.isfile(full):
            continue
        try:
            with open(full, "rb") as fh:
                if fh.read(4) != b"\x7fELF":
                    continue
        except OSError:
            continue
        count += 1
        if not s.startswith(ALLOWED):
            bad.append(s)

print("MAKEFILES %d" % len(read_files))
for u in unresolved:
    print("UNRESOLVED %s" % u)
for b in bad:
    print("BAD %s" % b)
print("COUNT %d" % count)
PY
    ); then
        # A checker that cannot run has checked nothing.  This gate used to
        # say "ok" about the copies right after it said the check had not
        # run -- the defect the review found in the gate above it.
        fail "elf copies: the checker failed -- the ELF copies were NOT checked"
        elf_out=""
    else
        elf_ran=1
    fi
elf_bad=""
elf_unres=""
elf_count=0
elf_makes=0
while IFS= read -r elf_line; do
    case "$elf_line" in
        BAD*)        elf_bad="$elf_bad ${elf_line#BAD }" ;;
        UNRESOLVED*) elf_unres="$elf_unres ${elf_line#UNRESOLVED }" ;;
        COUNT*)      elf_count="${elf_line#COUNT }" ;;
        MAKEFILES*)  elf_makes="${elf_line#MAKEFILES }" ;;
    esac
done <<< "$elf_out"
if [ "$elf_ran" = 1 ]; then
    if [ -n "$elf_bad" ]; then
        fail "elf copies: $elf_bad -- an ELF copied through PRODUCT_COPY_FILES has to be one of the Widevine CDM's own files"
    elif [ -n "$elf_unres" ]; then
        warn "elf copies: $elf_unres -- a copy source could not be resolved, so it was not checked"
    else
        ok "elf copies: every ELF the product copies is the CDM's own ($elf_count, over $elf_makes makefiles)"
    fi
fi

# ------------------------------------------------------------- grub theme ---
# The GRUB menu is themed, and the theme is a set of files on the ESP. A
# missing one does not fail the image build: the `theme' variable is set,
# gfxmenu finds nothing to draw, and the port comes up with the plain text
# menu and nothing in the log saying why. That is a silent failure, so the
# tree is checked here instead.
GRUB_THEME_DIR="$X86_ROOT/grub-theme"
GRUB_MKDISK="$X86_ROOT/tools/mkdisk.sh"

theme_missing=""
for a in theme.txt background.jpg info.png select_c.png select_e.png \
         select_w.png terminus-14.pf2 unifont-16.pf2 logo.png icons/aopc.png; do
    [ -s "$GRUB_THEME_DIR/$a" ] || theme_missing="$theme_missing $a"
done
if [ -n "$theme_missing" ]; then
    fail "grub theme: the theme tree is missing or empty:$theme_missing -- the menu falls back to the plain text menu and nothing says why"
else
    ok "grub theme: the theme tree is complete ($(du -sh "$GRUB_THEME_DIR" 2>/dev/null | cut -f1))"
fi

# Every image the theme names has to exist next to theme.txt: gfxmenu
# resolves them against the theme's own directory, and a missing one is an
# empty panel rather than an error.
theme_img_missing=""
for f in $(grep -oE '(desktop-image: *|file = *)"[^"]+"' "$GRUB_THEME_DIR/theme.txt" 2>/dev/null \
              | grep -oE '"[^"]+"' | tr -d '"' | sort -u); do
    [ -f "$GRUB_THEME_DIR/$f" ] || theme_img_missing="$theme_img_missing $f"
done
if [ -n "$theme_img_missing" ]; then
    fail "grub theme: theme.txt names$theme_img_missing and the theme tree does not have it"
else
    ok "grub theme: every image theme.txt names is in the tree"
fi

# The ESP copy lists the theme's files one by one, so the ESP carries the
# theme and not the tree's README and licence. The list and the directory
# have to agree: a file in the directory and not in the list is a file the
# menu asks for and the ESP does not have.
#
# The exclusions are the files that are SOURCES rather than menu assets, so
# the menu never asks for them and the ESP must not carry them:
#
#   README.md, LICENSE   the tree's own documentation and licence
#   logo.svg             the source the logo PNGs are rendered from
#   make-info.py         the script that rebuilds info.png
#   make-background.py   the script that rebuilds background.jpg
#   make-select.py       the script that rebuilds the selected-item pixmaps
#   source/*             the pristine upstream overlay info.png is derived
#                        from, the wallpaper background.jpg is built from, and
#                        the selected-item pixmaps are recoloured from
theme_uncopied=""
copied=$(grep -oE '\$GRUB_THEME_SRC/[A-Za-z0-9_./-]+' "$GRUB_MKDISK" 2>/dev/null \
         | sed 's|\$GRUB_THEME_SRC/||' | sort -u)
for f in $(cd "$GRUB_THEME_DIR" 2>/dev/null && find . -type f | sed 's|^\./||' | sort); do
    case "$f" in
        README.md|LICENSE|logo.svg|make-info.py|make-background.py|make-select.py|source/*) continue ;;
    esac
    printf '%s\n' "$copied" | grep -qx "$f" || theme_uncopied="$theme_uncopied $f"
done
if [ -n "$theme_uncopied" ]; then
    fail "grub theme:$theme_uncopied is in the theme tree and not in the ESP copy in tools/mkdisk.sh"
else
    ok "grub theme: the ESP copy in mkdisk.sh lists every file the theme needs"
fi

# The entry icon is found by class: gfxmenu looks for
# <theme-dir>/icons/<class>.png, so an entry with no --class has no icon at
# all, and a class with no file behind it has none either.
# The menu's entries are "submenu" blocks with "menuentry" items inside
# them, so both count: GRUB draws every one of them in the list.
entries=$(grep -cE '^[[:space:]]*(menuentry|submenu) ' "$GRUB_MKDISK" 2>/dev/null || echo 0)
classed=$(grep -cE '^[[:space:]]*(menuentry|submenu) .*--class ' "$GRUB_MKDISK" 2>/dev/null || echo 0)
if [ "$entries" != "$classed" ]; then
    fail "grub theme: $entries menu entries and $classed with an icon class -- an entry without --class draws no icon"
else
    icon_missing=""
    for c in $(grep -oE '^[[:space:]]*(menuentry|submenu) .*--class [A-Za-z0-9_]+' "$GRUB_MKDISK" 2>/dev/null \
               | grep -oE -e '--class [A-Za-z0-9_]+' | awk '{print $2}' | sort -u); do
        [ -f "$GRUB_THEME_DIR/icons/$c.png" ] || icon_missing="$icon_missing $c.png"
    done
    if [ -n "$icon_missing" ]; then
        fail "grub theme: the menu asks for icons/$icon_missing and the theme tree does not have it"
    else
        ok "grub theme: all $entries menu entries carry an icon class with a file behind it"
    fi
fi

# The port's own system_ext product fragment must stay in step with upstream's,
# and upstream's file must not be inherited directly: the stock Provision has to
# leave the image, and PRODUCT_PACKAGES -= Provision cannot take it out.
#
# AOSP merges an inherited product file's package list into its parent's list
# AFTER the parent has been evaluated (build/make/core/node_fns.mk,
# _expand-inherited-values), so a removal written in the parent runs against a
# list that does not hold the name yet, and the package comes back. Measured
# 2026-12-18: the stock stub was still in the built image, and the boot log
# said "There should probably be exactly one setup wizard; found 2" at every
# boot -- and the stock one wins the HOME resolve, so it provisioned the
# device with no UI.
#
# So the port owns the list. That makes it a copy, and a copy can drift: when
# the next base move adds a package upstream, the port's list would silently
# not get it and the port would lose an app with a green build.
PORT_FRAGMENT="android_17/device/aopc/aopc/handheld_system_ext.mk"
UPSTREAM_FRAGMENT="android_17/build/make/target/product/handheld_system_ext.mk"
AOPC_PRODUCT_MK="android_17/device/aopc/aopc/aopc.mk"
if [ ! -f "$PORT_FRAGMENT" ] || [ ! -f "$UPSTREAM_FRAGMENT" ] || [ ! -f "$AOPC_PRODUCT_MK" ]; then
    skipped "the port's system_ext fragment against upstream's list" \
        "the tree is not synced ($PORT_FRAGMENT, $UPSTREAM_FRAGMENT, $AOPC_PRODUCT_MK)"
else
    FRAG_OUT="$(python3 - "$PORT_FRAGMENT" "$UPSTREAM_FRAGMENT" "$AOPC_PRODUCT_MK" <<'PY'
import sys

port_path, upstream_path, aopc_mk = sys.argv[1:4]


def packages(path):
    """The names a product fragment asks for, in its PRODUCT_PACKAGES statements."""
    with open(path) as fh:
        lines = fh.readlines()
    names = []
    i = 0
    while i < len(lines):
        line = lines[i].strip()
        i += 1
        if not line or line.startswith("#") or not line.startswith("PRODUCT_PACKAGES"):
            continue
        stmt = line.split("=", 1)[1].strip()
        while stmt.endswith("\\") and i < len(lines):
            stmt = stmt[:-1].strip()
            nxt = lines[i].strip()
            i += 1
            stmt = (stmt + " " + nxt).strip()
        for name in stmt.split():
            if name and name not in names:
                names.append(name)
    return names


port = packages(port_path)
upstream = packages(upstream_path)
expected = [name for name in upstream if name != "Provision"]

if "SystemUI" not in port:
    print("error: the port's list has no SystemUI -- the fragment was not read")
if sorted(port) != sorted(expected):
    missing = sorted(set(expected) - set(port))
    extra = sorted(set(port) - set(expected))
    if missing:
        print("error: upstream's list has " + ", ".join(missing) + " and the port's does not")
    if extra:
        print("error: the port's list has " + ", ".join(extra) + " and upstream's does not")
if "Provision" in port:
    print("error: the port's list still asks for Provision -- two setup wizards")

with open(aopc_mk) as fh:
    aopc = fh.read()
if "inherit-product, device/aopc/aopc/handheld_system_ext.mk" not in aopc:
    print("error: aopc.mk does not inherit device/aopc/aopc/handheld_system_ext.mk")
if "product/handheld_system_ext.mk" in aopc:
    print("error: aopc.mk inherits upstream's handheld_system_ext.mk -- the stock Provision comes back with it")

print("the port's list: " + (", ".join(port) if port else "(empty)"))
print("upstream without Provision: " + (", ".join(expected) if expected else "(empty)"))
PY
)"
    before=$FAILS
    while IFS= read -r line; do
        case "$line" in
            error:\ *) fail "${line#error: }" ;;
        esac
    done <<< "$FRAG_OUT"
    if [ "$FAILS" -eq "$before" ]; then
        ok "the system_ext fragment: the port's list is upstream's list without Provision"
    fi
fi

# --------------------------------------------------------------- report ----
echo
if [ "$FAILS" -gt 0 ]; then
    printf '  \033[0;31m%d FAIL\033[0m, %d warn -- do not build yet\n' "$FAILS" "$WARNS"
    exit 1
fi
ok "source lint clean"
printf '  \033[0;32mprecheck clean\033[0m (%d warn) -- now do the code review, then build\n' "$WARNS"
exit 0
