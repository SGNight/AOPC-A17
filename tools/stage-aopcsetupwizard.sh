#!/usr/bin/env bash
# Stage aopc-setupwizard/ sources into the AOSP tree as a REAL copy.
#
# The app lives at the repo root, OUTSIDE android_17/, so Soong never sees it
# there. Without this copy the AopcSetupWizard module is not in the build graph
# at all: the build reports success and the image ships no wizard.
#
# Not a symlink, for the same reason as stage-aopchelp.sh: Soong's bp globber
# does not descend into a symlinked vendor path.
#
# aopc-setupwizard/ is the source of truth and is the only copy tracked in git;
# android_17/vendor/aopc/aopcsetupwizard/ is generated and rewritten on every
# build.
#
# The wallpapers are copied in from aopc-wallpapers/ rather than tracked here:
# they are images, and no binary belongs in git. The staged tree is git
# ignored, so the copies that land in it are never committed either.
#
# "--force" re-stages even when the generated tree has been edited.
set -euo pipefail
X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SRC="$X86_ROOT/aopc-setupwizard"
DST="$X86_ROOT/android_17/vendor/aopc/aopcsetupwizard"
WALLPAPERS="$X86_ROOT/aopc-wallpapers/app/src/main/res/drawable-nodpi"
MANIFEST="$DST/.stage-manifest"

FORCE=0
[[ "${1:-}" == "--force" ]] && FORCE=1

die() { printf 'stage-aopcsetupwizard: %s\n' "$*" >&2; exit 1; }
info() { printf '  \033[0;36m%s\033[0m\n' "$*"; }

[[ -d "$SRC/app" ]] || die "missing $SRC/app -- aopc-setupwizard is not where this script expects it"
[[ -d "$WALLPAPERS" ]] || die "missing $WALLPAPERS -- the port's wallpapers are not where this script expects them"

# Fingerprint of what we last wrote into the generated tree.
fingerprint() {
    ( cd "$1" && find . -type f -not -name .stage-manifest -print0 |
      sort -z | xargs -0 -r sha256sum )
}

if [[ -d "$DST" && -f "$MANIFEST" ]]; then
    if [[ "$(fingerprint "$DST")" != "$(cat "$MANIFEST")" ]]; then
        if [[ "$FORCE" -eq 0 ]]; then
            cat >&2 <<EOF
stage-aopcsetupwizard: REFUSING TO CLOBBER EDITS TO THE GENERATED TREE.

  $DST
  differs from what the last run staged. The source of truth is aopc-setupwizard/, and this
  tree is regenerated on every build, so anything edited here is lost on the next one.

  If you meant to change the code:
      move your edit into aopc-setupwizard/, then re-run.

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
TMP="$(dirname "$DST")/.aopcsetupwizard.staging.$$"
trap 'rm -rf "$TMP"' EXIT
rm -rf "$TMP"
mkdir -p "$TMP"
cp -r "$SRC/." "$TMP/"

# The wallpapers go in before the fingerprint is taken, so the guard sees them and the
# staged tree and the manifest agree.
mkdir -p "$TMP/app/src/main/assets/wallpapers"
cp "$WALLPAPERS/bg2.jpg" "$TMP/app/src/main/assets/wallpapers/dark.jpg"
cp "$WALLPAPERS/bg_light.jpg" "$TMP/app/src/main/assets/wallpapers/light.jpg"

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
grep -q 'name: "AopcSetupWizard"' "$DST/app/Android.bp" ||
    die "AopcSetupWizard is not declared in $DST/app/Android.bp -- it will not be in the build graph"

# The wallpapers travel inside the APK, so a staged tree without them is a wizard that
# cannot offer a wallpaper: the build is green and the step ships empty.
for wallpaper in dark.jpg light.jpg; do
    [[ -f "$DST/app/src/main/assets/wallpapers/$wallpaper" ]] ||
        die "no $wallpaper staged in $DST/app/src/main/assets/wallpapers -- the wallpaper step would ship empty"
done

info "staged aopc-setupwizard -> $DST ($(find "$DST" -type f | wc -l) files, 2 wallpapers, manifest recorded)"
