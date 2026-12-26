#!/usr/bin/env bash
# Stage aopc-help/ sources into the AOSP tree as a REAL copy.
#
# The app lives at the repo root, OUTSIDE android_17/, so Soong never sees it there.
# Without this copy the AopcHelp module is not in the build graph at all: the build
# reports success and the image ships no help app (the same failure the port hit with
# aopc-ui on 2026-10-09 and with aopc-keymapper on 2026-10-23).
#
# Not a symlink, for the same reason as stage-aopcui.sh: Soong's bp globber does not
# descend into a symlinked vendor path.
#
# aopc-help/ is the source of truth and is the only copy tracked in git;
# android_17/vendor/aopc/aopchelp/ is generated and rewritten on every build.
#
# The whole directory is staged, not just app/: the product file (aopc-help.mk) sits
# beside the sources and device.mk inherits it from the staged tree, so the two cannot
# be staged apart.
#
# "--force" re-stages even when the generated tree has been edited.
set -euo pipefail
X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SRC="$X86_ROOT/aopc-help"
DST="$X86_ROOT/android_17/vendor/aopc/aopchelp"
MANIFEST="$DST/.stage-manifest"

FORCE=0
[[ "${1:-}" == "--force" ]] && FORCE=1

die() { printf 'stage-aopchelp: %s\n' "$*" >&2; exit 1; }
info() { printf '  \033[0;36m%s\033[0m\n' "$*"; }

[[ -d "$SRC/app" ]] || die "missing $SRC/app -- aopc-help is not where this script expects it"

# Fingerprint of what we last wrote into the generated tree.
fingerprint() {
    ( cd "$1" && find . -type f -not -name .stage-manifest -print0 |
      sort -z | xargs -0 -r sha256sum )
}

if [[ -d "$DST" && -f "$MANIFEST" ]]; then
    if [[ "$(fingerprint "$DST")" != "$(cat "$MANIFEST")" ]]; then
        if [[ "$FORCE" -eq 0 ]]; then
            cat >&2 <<EOF
stage-aopchelp: REFUSING TO CLOBBER EDITS TO THE GENERATED TREE.

  $DST
  differs from what the last run staged. The source of truth is aopc-help/, and this tree
  is regenerated on every build, so anything edited here is lost on the next one.

  If you meant to change the code:
      move your edit into aopc-help/, then re-run.

  If you are certain the edits here are disposable:
      $0 --force
EOF
            exit 1
        fi
        info "--force: discarding local edits in $DST"
    fi
elif [[ -d "$DST" && ! -f "$MANIFEST" ]]; then
    info "no stage manifest present (pre-existing tree); cannot verify $DST is unmodified"
fi

# Stage to a sibling temp dir and swap it in, so an interrupted run can never leave the
# generated tree half-copied.
TMP="$(dirname "$DST")/.aopchelp.staging.$$"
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
# graph builds successfully and ships an image with no app at all.
grep -q 'name: "AopcHelp"' "$DST/app/Android.bp" ||
    die "AopcHelp is not declared in $DST/app/Android.bp -- it will not be in the build graph"

# The articles travel inside the APK, so a staged tree with no articles is an app with
# nothing to show: the build is green and the guide opens empty.
article_count=$(find "$DST/app/src/main/assets/help" -name '*.md' 2>/dev/null | wc -l)
if [ "$article_count" -lt 1 ]; then
    die "no articles staged in $DST/app/src/main/assets/help -- the app would ship empty"
fi

info "staged aopc-help -> $DST ($(find "$DST" -type f | wc -l) files, $article_count articles, manifest recorded)"
