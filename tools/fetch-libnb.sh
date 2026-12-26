#!/bin/bash
# fetch-libnb.sh -- get the native-bridge shim, which is its own repository now.
#
# The shim is published on its own -- https://github.com/SGNight/libnb -- so
# the port's tree pulls it instead of carrying a copy of it.  It is the
# native bridge ART loads: it loads libhoudini.so, patches the bytes of it
# that the patch table names, in memory, and forwards every callback.  The
# same deal as the retired spoof module (tools/fetch-aopc-spoof.sh, now a
# tombstone -- the spoof itself lives in the tree and in aopc-spoof/): the source is
# fetched and NOT tracked here, and the .gitignore excludes the directory so
# `git add` cannot record it as an embedded-repository gitlink -- which would
# leave a clone of this repo with an empty libnb/ directory and no way to
# obtain its contents.
#
#   ./tools/fetch-libnb.sh              # the default branch
#   ./tools/fetch-libnb.sh --ref <ref>  # a pinned commit or tag
#   ./tools/fetch-libnb.sh --force      # take upstream even if it overwrites
#                                       # local work in the shim's sources
#   ./tools/fetch-libnb.sh --if-missing # do nothing if the shim is already
#                                       # there, and do not touch the network
#
# The directory it lands in is the one the port's own build names:
# android_17/device/aopc/aopc/libnb/.  The build needs it -- Android.bp
# there defines the "libnb" module the image ships -- and so do the port's
# checks (libnb/tools/check-patches.py, libnb/tools/patch-houdini64-bridge.py).
#
# WHY THE GUARD.  `git checkout FETCH_HEAD` is a silent way to lose work: the
# tree comes back with upstream's patch table, the port builds a bridge that
# nobody patched, and the pool-B deadlock is back with no visible cause.  So
# a fetch that would replace the shim's BUILD INPUTS with upstream's refuses
# unless it is told to go ahead, and it names the branch that holds the work.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="$(cd "$here/.." && pwd)"
target="$root/android_17/device/aopc/aopc/libnb"

REPO=https://github.com/SGNight/libnb.git
# The port's own work in the shim is a PATCH SERIES -- patches/libnb/ -- and
# it was written against upstream's v0.3.0 tag.  So the fetch takes that tag:
# it is the base the series applies to, and a tag does not move.  Upstream's
# main carries the same tree today, but "the same tree today" is not a base a
# build can be reproduced from, and a shim fetched from a moving branch is
# exactly the tree that silently loses the port's patches.
REF=${LIBNB_REF:-v0.3.0}

while [ $# -gt 0 ]; do
    case "$1" in
        --ref) REF=$2; shift 2 ;;
        --force) FORCE=1; shift ;;
        --if-missing) IF_MISSING=1; shift ;;
        -h|--help) sed -n '2,26p' "$0"; exit 0 ;;
        *) echo "unknown argument: $1" >&2; exit 2 ;;
    esac
done

# The files that decide WHAT the port builds.  A checkout that replaces these
# with upstream's is what this script is for; a checkout that DISCARDS LOCAL
# COMMITS is not, and that is the case this script has to refuse.
#
# "release" is in the list because it carries the hotswap bundle's scripts
# (install.sh, verify.sh, collect-logs.sh).  Losing those means a release
# built from a stale tree, and the bundle is what a tester runs.
BUILD_INPUTS=(src include tools release Android.bp CMakeLists.txt libnb.mk)

# --if-missing: the build calls this, and the build must not go to the network
# on every run.  A shim that is already there, with its build inputs, is
# left alone; the fetch itself is what the flag is about.
if [ "${IF_MISSING:-0}" = "1" ]; then
    have=1
    for f in "${BUILD_INPUTS[@]}"; do
        [ -e "$target/$f" ] || have=0
    done
    if [ "$have" = "1" ] && [ -d "$target/.git" ]; then
        echo "== the shim is already at $target"
        exit 0
    fi
    echo "== the shim is missing or incomplete at $target -- fetching it"
fi

if [ -d "$target/.git" ]; then
    echo "== updating the shim in $target"
    git -C "$target" fetch --depth 1 origin "$REF"

    # Uncommitted work is the same hazard one step earlier: the checkout
    # either refuses it or carries it across silently.
    if [ -n "$(git -C "$target" status --porcelain)" ]; then
        echo "!! the shim in $target has UNCOMMITTED changes; commit or stash them first" >&2
        git -C "$target" status --short >&2
        exit 1
    fi

    # A checkout that replaces the shim's SOURCE with upstream's is the
    # normal case.  One that DISCARDS LOCAL COMMITS is not: the tree comes
    # back with upstream's patch table, the port builds a bridge nobody
    # patched, and nothing anywhere says so.  That is the silent-failure
    # class this repo keeps paying for, so it is refused here.
    #
    # The comparison is between the two TREES, not between the histories:
    # the fetch is --depth 1, so ancestry cannot be answered, and "do the
    # build inputs differ" is the question that actually matters.
    if ! git -C "$target" diff --quiet HEAD FETCH_HEAD -- "${BUILD_INPUTS[@]}"; then
        if [ "${FORCE:-0}" != "1" ]; then
            echo "!! the shim in $target differs from $REF in its BUILD INPUTS." >&2
            git -C "$target" diff --stat HEAD FETCH_HEAD -- "${BUILD_INPUTS[@]}" >&2
            echo "   local: $(git -C "$target" rev-parse --abbrev-ref HEAD) $(git -C "$target" log --oneline -1 HEAD)" >&2
            echo "   Taking upstream would replace those files: the patch table" >&2
            echo "   would go back to upstream's, and the port would build a" >&2
            echo "   bridge nobody patches.  The local work is on the branch" >&2
            echo "   named above -- get it back with:" >&2
            echo "       git -C $target checkout <branch>" >&2
            echo "   If you really mean to take upstream as it is, run this with --force." >&2
            exit 1
        fi
        echo "!! --force: taking upstream and dropping the local work in $target" >&2
    fi

    git -C "$target" checkout -q FETCH_HEAD
else
    if [ -e "$target" ]; then
        # Something is there that is not a clone: keep it out of the way
        # rather than deleting it.
        echo "!! $target exists and is not a clone -- move it away first" >&2
        exit 1
    fi
    echo "== cloning $REPO into $target"
    git clone --depth 1 --branch "$REF" "$REPO" "$target"
fi

echo "== the shim is at $(git -C "$target" rev-parse --short HEAD)"
