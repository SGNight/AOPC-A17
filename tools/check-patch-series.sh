#!/usr/bin/env bash
# Forward-apply every patch series the port carries onto the pristine upstream
# base of its tree with a throwaway index, and compare each result with that
# tree's HEAD. The series are the fifteen AOSP projects, the two vendored
# graphics trees, the kernel and the shim.
# This is the reproducibility gate: a fresh sync applies the patches in
# filename order, so each series has to apply in that order and has to land on
# the tree that the build compiles.
#
# TWO RULES, BOTH LEARNED THE HARD WAY
#
# 1. THE BASES COME FROM THE MANIFEST, not from constants here. A constant in
#    this file is a constant that goes stale, and the one that was here (a
#    twelve-character BASE) hid a stale pin behind a short SHA.
#
# 2. THE GATE APPLIES THE WAY THE APPLIER APPLIES. tools/sync-sources.sh runs
#    `git am "$patch"` -- plain, no 3-way. A gate that forward-applies with
#    `--3way` proves a merge, not an application: a patch can merge and still
#    not apply, and then the gate is green and the sync dies. So the gate
#    applies plain first, exactly like the applier, and only falls back to
#    `--3way` to NAME the conflict, never to pass it.
set -uo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)" || {
    echo "FAILED: cannot find the port tree root" >&2
    exit 1
}
[ -n "$X86_ROOT" ] && [ -d "$X86_ROOT" ] || {
    echo "FAILED: the port tree root is not a directory" >&2
    exit 1
}
cd "$X86_ROOT" || exit 1

# The manifest is the single source of the bases: the SHA the port pins is the
# SHA the tree is built from.
MANIFEST="${MANIFEST:-$X86_ROOT/manifests/aosp-android17-pinned.xml}"

# The kernel's own base: the upstream tag the tree was cloned at (v7.3.11).
# The kernel does not move with the AOSP base, so its base stays a constant.
LINUX_BASE="${LINUX_BASE:-5e357b17c0c27529e0b1b9f1cf9abac3050b4d6f}"

# The shim's base: the upstream tag the port's series against the shim was
# written.  It is a tag and not a moving branch, so it stays a constant the
# way the kernel's base does.
LIBNB_BASE="${LIBNB_BASE:-ca12f499ba67395810d61e0b8308a908160e2f64}"

# The two vendored trees: their baseline is the pristine upstream tarball,
# committed as one by tools/sync-sources.sh. That commit's sha changes on
# every re-vendor (new content, new commit time), so it is looked up in the
# tree instead of pinned here: a pinned sha went stale on the 26.3.1 uprev
# and failed the whole gate before the kernel could build.
vendored_base() {
    git -C "$1" rev-list --max-parents=0 HEAD 2>/dev/null | head -1
}

# The base of a series is the manifest's SHA for that project. Pinned there,
# not here.
manifest_sha() {
    python3 - "$MANIFEST" "$1" << 'PY'
import sys
import xml.etree.ElementTree as ET

want = sys.argv[2]
try:
    root = ET.parse(sys.argv[1]).getroot()
except Exception as exc:                      # a manifest that will not parse
    sys.stderr.write("manifest: %s\n" % exc)
    raise SystemExit(1)

for proj in root.findall("project"):
    # repo's default path is the name itself when the manifest gives none.
    if proj.get("path") == want or proj.get("name") == want:
        rev = proj.get("revision")
        if rev:
            print(rev)
            break
PY
}

IDX_DIR="$X86_ROOT/out/hotfix"
mkdir -p "$IDX_DIR" || exit 1
trap 'rm -f "$IDX_DIR"/fwd-index.$$.*' EXIT

# $1 series label, $2 tree dir relative to the repo root, $3 patch dir
# relative to the repo root, $4 optional pinned base. Without a base the
# manifest's SHA for the tree's project path is used.
#
# The patch paths are built from the absolute repo root: git -C changes the
# working directory, so a relative patch path would be resolved against the
# tree and fail with "can't open patch".
check_series() {
    series="$1"
    tree_rel="$2"
    patches_rel="$3"
    base="${4:-}"          # no base given: the manifest's SHA for this project

    tree="$X86_ROOT/$tree_rel"

    if [ -z "$base" ]; then
        base=$(manifest_sha "${tree_rel#android_17/}")
    fi

    echo "=== $series series: $tree_rel (base ${base:-none}) ==="

    if [ -z "$base" ]; then
        echo "FAILED: the $series series: no base in the manifest for ${tree_rel#android_17/}"
        return 1
    fi

    if [ ! -d "$tree/.git" ] && [ ! -f "$tree/.git" ]; then
        echo "FAILED: the $series series: no tree at $tree_rel (run ./build.sh sync)"
        return 1
    fi

    idx="$IDX_DIR/fwd-index.$$.$series"

    if ! GIT_INDEX_FILE="$idx" git -C "$tree" read-tree "$base"; then
        echo "FAILED: the $series series: cannot read $base in $tree_rel"
        rm -f "$idx"
        return 1
    fi
    echo "base tree: $(GIT_INDEX_FILE="$idx" git -C "$tree" write-tree)"

    n=0
    for p in "$X86_ROOT"/$patches_rel/*.patch; do
        if [ ! -f "$p" ]; then
            echo "FAILED: the $series series: no patch files in $patches_rel"
            rm -f "$idx"
            return 1
        fi
        n=$((n + 1))

        # Plain first: this is what tools/sync-sources.sh runs.
        if err=$(GIT_INDEX_FILE="$idx" git -C "$tree" apply --cached "$p" 2>&1); then
            continue
        fi

        # The diagnosis, not the gate: can git merge it at all? A patch that
        # merges here and does not apply above needs a REBASE; it is not a
        # broken patch, and it is not a passing one either.
        if err3=$(GIT_INDEX_FILE="$idx" git -C "$tree" apply --cached --3way "$p" 2>&1); then
            echo "NEEDS A REBASE at $(basename "$p") (it merges, but it does not apply as the applier applies it)"
            echo "$err3"
        else
            echo "FAILED at $(basename "$p")"
            echo "$err"
        fi
        echo "FAILED: the $series series does not apply onto $base"
        rm -f "$idx"
        return 1
    done
    echo "applied $n patch files forward onto $base"

    applied=$(GIT_INDEX_FILE="$idx" git -C "$tree" write-tree)
    head=$(git -C "$tree" rev-parse HEAD^{tree})
    echo "applied tree: $applied"
    echo "HEAD   tree:  $head"
    rm -f "$idx"
    if [ "$applied" = "$head" ]; then
        echo "OK: the patch series lands exactly on the tree that is being built [$series]"
        return 0
    fi
    echo "MISMATCH: the series and the tree disagree [$series]"
    return 1
}

failed=""
run_series() {   # $1 label, $2 tree, $3 patches, $4 optional base
    check_series "$@" || failed="${failed:+${failed}, }${1}"
}

# The AOSP series. Their bases are the manifest's SHAs.
run_series bionic    "android_17/bionic"                    "patches/android/bionic"
run_series base      "android_17/frameworks/base"           "patches/android/frameworks/base"
run_series native    "android_17/frameworks/native"         "patches/android/frameworks/native"
run_series soong     "android_17/build/soong"               "patches/android/build/soong"
run_series release   "android_17/build/release"             "patches/android/build/release"
run_series make      "android_17/build/make"                "patches/android/build/make"
run_series sepolicy  "android_17/system/sepolicy"           "patches/android/system/sepolicy"
run_series core      "android_17/system/core"               "patches/android/system/core"
run_series vold      "android_17/system/vold"               "patches/android/system/vold"
run_series art       "android_17/art"                       "patches/android/art"
run_series hwif      "android_17/hardware/interfaces"       "patches/android/hardware/interfaces"
run_series launcher3 "android_17/packages/apps/Launcher3"   "patches/android/packages/apps/Launcher3"
run_series settings  "android_17/packages/apps/Settings"    "patches/android/packages/apps/Settings"
run_series conn      "android_17/packages/modules/Connectivity" "patches/android/packages/modules/Connectivity"
run_series cts      "android_17/cts"                       "patches/android/cts"
run_series minigbm   "android_17/external/minigbm"          "patches/android/external/minigbm"

# The two vendored graphics trees: their base is the vendored baseline commit.
mesa_tree="$X86_ROOT/android_17/external/mesa3d"
libdrm_tree="$X86_ROOT/android_17/external/libdrm"
mesa_base=$(vendored_base "$mesa_tree")
libdrm_base=$(vendored_base "$libdrm_tree")
if [ -z "$mesa_base" ]; then
    echo "FAILED: cannot find the vendored Mesa baseline commit in $mesa_tree"
    exit 1
fi
if [ -z "$libdrm_base" ]; then
    echo "FAILED: cannot find the vendored libdrm baseline commit in $libdrm_tree"
    exit 1
fi
run_series mesa   "android_17/external/mesa3d" "patches/android/external/mesa3d"  "$mesa_base"
run_series libdrm "android_17/external/libdrm" "patches/android/external/libdrm" "$libdrm_base"

# The kernel's own series: the tree it lands on is the one the kernel is built
# from.
run_series linux "linux" "patches/linux" "$LINUX_BASE"

# The shim: the port's own repository, fetched rather than tracked, and the
# port's work in it is a patch series like every other tree's.  Its base is
# the upstream tag the series was written against.
run_series libnb "android_17/device/aopc/aopc/libnb" "patches/libnb" "$LIBNB_BASE"

if [ -n "$failed" ]; then
    echo "FAILED: the $failed series did not land on the tree that is being built"
    exit 1
fi
echo "OK: every patch series lands exactly on the tree that is being built"
