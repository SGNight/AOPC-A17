#!/usr/bin/env bash
# Stage aopc-widgets/ sources into the AOSP tree as a REAL copy.
#
# Not a symlink: Soong's bp globber never descends into vendor/aopc/aopcwidgets when it is
# a symlink, so the module is silently absent from the build graph and the image ships
# without the widgets -- the same failure the port hit with aopc-ui on 2026-10-09.
#
# aopc-widgets/ is the source of truth and is the only copy that is tracked in git; the
# tree under android_17/vendor/aopc/ is generated and rewritten on every build.
#
# `--force` re-stages even when the generated tree has been edited.
set -euo pipefail
X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SRC="$X86_ROOT/aopc-widgets"
DST="$X86_ROOT/android_17/vendor/aopc/aopcwidgets"
MANIFEST="$DST/.stage-manifest"

FORCE=0
[[ "${1:-}" == "--force" ]] && FORCE=1

die() { printf 'stage-aopcwidgets: %s\n' "$*" >&2; exit 1; }
info() { printf '  \033[0;36m%s\033[0m\n' "$*"; }

[[ -d "$SRC/app" ]] || die "missing $SRC/app -- aopc-widgets is not where this script expects it"

# Fingerprint of what we last wrote into the generated tree.
fingerprint() {
    # Sorted list of "relpath<TAB>size<TAB>sha256" for every regular file.
    ( cd "$1" && find . -type f -not -name .stage-manifest -print0 |
      sort -z | xargs -0 -r sha256sum )
}

if [[ -d "$DST" && -f "$MANIFEST" ]]; then
    if [[ "$(fingerprint "$DST")" != "$(cat "$MANIFEST")" ]]; then
        if [[ "$FORCE" -eq 0 ]]; then
            cat >&2 <<EOF
stage-aopcwidgets: REFUSING TO CLOBBER EDITS TO THE GENERATED TREE.

  $DST
  differs from what the last run staged. The source of truth is aopc-widgets/, and this tree
  is regenerated on every build, so anything edited here is lost on the next one. This has
  already cost a session's work twice.

  If you meant to change the code:
      move your edit into aopc-widgets/, then re-run.

  If you are certain the edits here are disposable:
      $0 --force
EOF
            exit 1
        fi
        info "--force: discarding local edits in $DST"
    fi
elif [[ -d "$DST" && ! -f "$MANIFEST" ]]; then
    # Pre-manifest tree from before this script kept one. We cannot tell whether it was
    # hand-edited, so say so rather than silently destroying it.
    info "no stage manifest present (pre-existing tree); cannot verify $DST is unmodified"
fi

# Stage to a sibling temp dir and swap it in, so an interrupted run can never leave the
# generated tree half-copied.
TMP="$(dirname "$DST")/.aopcwidgets.staging.$$"
trap 'rm -rf "$TMP"' EXIT
rm -rf "$TMP"
mkdir -p "$TMP"
cp -r "$SRC/." "$TMP/"
fingerprint "$TMP" > "$TMP/.stage-manifest"

rm -rf "$DST"
mv "$TMP" "$DST"
trap - EXIT

# Post-condition: what landed must be what we copied, or the next failure is a confusing
# compile error twenty minutes into an Android build.
if [[ "$(fingerprint "$DST")" != "$(cat "$MANIFEST")" ]]; then
    die "staged tree does not match the source after copying; refusing to continue"
fi

# Cheap guard against the 2026-10-09 failure mode: the module vanishing from the build
# graph builds successfully and ships an image with no widgets at all.
grep -q 'name: "AopcWidgets"' "$DST/app/Android.bp" ||
    die "AopcWidgets is not declared in $DST/app/Android.bp -- it will not be in the build graph"

info "staged aopc-widgets -> $DST ($(find "$DST" -type f | wc -l) files, manifest recorded)"
