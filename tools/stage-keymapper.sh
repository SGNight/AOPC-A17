#!/usr/bin/env bash
# Stage aopc-keymapper/ sources into the AOSP tree as a REAL copy.
#
# The app lives at the repo root, OUTSIDE android_17/, so Soong never sees it there. Without
# this copy `GamesManager` is not in the build graph at all: the build reports success and
# the image ships no app (measured 2026-10-23 -- the module was in device.mk's
# PRODUCT_PACKAGES, nothing warned, and out/target/product had no GamesManager.apk).
#
# Not a symlink, for the same reason as stage-aopcui.sh: Soong's bp globber does not descend
# into a symlinked vendor path.
#
# aopc-keymapper/ is the source of truth and is the only copy tracked in git;
# android_17/vendor/aopc/keymapper/ is generated and rewritten on every build.
#
# `--force` re-stages even when the generated tree has been edited.
set -euo pipefail
X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SRC="$X86_ROOT/aopc-keymapper/app"
DST="$X86_ROOT/android_17/vendor/aopc/keymapper"
MANIFEST="$DST/.stage-manifest"

FORCE=0
[[ "${1:-}" == "--force" ]] && FORCE=1

die() { printf 'stage-keymapper: %s\n' "$*" >&2; exit 1; }
info() { printf '  \033[0;36m%s\033[0m\n' "$*"; }

[[ -d "$SRC" ]] || die "missing $SRC -- aopc-keymapper is not where this script expects it"

# "relpath<TAB>size<TAB>sha256" for every regular file we wrote.
fingerprint() {
    ( cd "$1" && find app -type f -print0 | sort -z | xargs -0 -r sha256sum )
}

if [[ -d "$DST" && -f "$MANIFEST" ]] &&
        [[ "$(fingerprint "$DST")" != "$(cat "$MANIFEST")" ]]; then
    if [[ "$FORCE" -eq 0 ]]; then
        die "REFUSING TO CLOBBER EDITS TO THE GENERATED TREE.

  $DST
  differs from what the last run staged. The source of truth is aopc-keymapper/, and this
  tree is regenerated on every build, so anything edited here is lost on the next one.

  If you meant to change the code: move the edit into aopc-keymapper/, then re-run.
  If the edits here really are disposable: $0 --force"
    fi
    info "--force: discarding local edits in $DST"
fi

# Stage into a sibling temp dir and swap it in, so an interrupted run cannot leave the
# generated tree half-copied.
TMP="$(dirname "$DST")/.keymapper.staging.$$"
trap 'rm -rf "$TMP"' EXIT
rm -rf "$TMP"
mkdir -p "$TMP"
cp -r "$SRC" "$TMP/app"
fingerprint "$TMP" > "$TMP/.stage-manifest"

rm -rf "$DST"
mv "$TMP" "$DST"
trap - EXIT

# The 2026-10-23 failure mode was this module silently missing from the graph, so assert the
# staged module name too.
grep -q 'name: "GamesManager"' "$DST/app/Android.bp" ||
    die "GamesManager is not declared in $DST/app/Android.bp -- it will not be built"

info "staged aopc-keymapper -> $DST ($(find "$DST" -type f | wc -l) files, manifest recorded)"
