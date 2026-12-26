#!/usr/bin/env bash
# Stage aopc-build-tester/ into the AOSP tree: the recipe, and the APK the
# port's own build produces.
#
# The tester is the port's INSTRUMENT, and it is an app with a build of its own
# (aopc-build-tester/build.sh): an arm64 APK carrying an arm64 native library,
# so that it runs in the guest, through the translator, in the process a game
# runs in. That is what makes it an instrument and not an app.
#
# It cannot be a Soong module. The product is x86_64, so a system app is
# installed for the product's ABI, and an x86_64 package with an arm64
# library and no x86_64 one is a package PackageManager cannot install. The
# port's own answer for this case is the preload directory: the APK rides in
# /vendor/etc/preload/ byte-identically (a prebuilt_etc file module, never a
# package, so the probe keeps its own certificate), and aopc_preload.sh
# pm-installs it as a user app on first boot.
#
# The APK is BUILT here, not fetched and not committed: there is no binary in
# git. It is the same build the tester has always been built with, so the APK
# in the image is the APK that was measured on the port.
#
# "--force" re-stages even when the generated tree has been edited.
set -euo pipefail
X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SRC="$X86_ROOT/aopc-build-tester"
DST="$X86_ROOT/android_17/vendor/aopc/aopcbuildtester"
BUILD_OUT="$X86_ROOT/out/build-tester"
BUILD_LOG="$X86_ROOT/out/build-tester.log"
MANIFEST="$DST/.stage-manifest"

FORCE=0
[[ "${1:-}" == "--force" ]] && FORCE=1

die() { printf 'stage-aopcbuildtester: %s\n' "$*" >&2; exit 1; }
info() { printf '  \033[0;36m%s\033[0m\n' "$*"; }

[[ -d "$SRC" ]] || die "missing $SRC -- aopc-build-tester is not where this script expects it"
[[ -f "$SRC/Android.bp" ]] ||
    die "missing $SRC/Android.bp -- the recipe is not where this script expects it"
[[ -f "$SRC/aopc-build-tester.mk" ]] ||
    die "missing $SRC/aopc-build-tester.mk -- the product file is not where this script expects it"

# Fingerprint of what we last wrote into the generated tree.
fingerprint() {
    ( cd "$1" && find . -type f -not -name .stage-manifest -print0 |
      sort -z | xargs -0 -r sha256sum )
}

if [[ -d "$DST" && -f "$MANIFEST" ]]; then
    if [[ "$(fingerprint "$DST")" != "$(cat "$MANIFEST")" ]]; then
        if [[ "$FORCE" -eq 0 ]]; then
            die "REFUSING TO CLOBBER EDITS TO THE GENERATED TREE.

  $DST
  differs from what the last run staged. The source of truth is aopc-build-tester/,
  and this tree is regenerated on every build, so anything edited here is lost on
  the next one.

  If you meant to change the code: move your edit into aopc-build-tester/, then re-run.
  If the edits here really are disposable: $0 --force"
        fi
        info "--force: discarding local edits in $DST"
    fi
fi

# Build the APK. The tester has a build of its own and this is it: the tree's
# own JDK and SDK tools, the arm64 library with the host clang, and the signed
# APK with its digest. About a minute.
mkdir -p "$(dirname "$BUILD_OUT")"
info "building the tester (its own build, about a minute)"
if ! "$SRC/build.sh" "$BUILD_OUT" > "$BUILD_LOG" 2>&1; then
    tail -20 "$BUILD_LOG" >&2
    die "the tester's build failed -- see $BUILD_LOG"
fi
APK="$BUILD_OUT/probe-signed.apk"
[[ -f "$APK" ]] || die "the build produced no $APK"

# The APK has to carry the arm64 library, or it is a probe that measures
# nothing: without it the package has no x86_64 library either, and PackageManager
# has nothing to install it as.
unzip -l "$APK" | grep -q 'lib/arm64-v8a/libaopcprobe.so' ||
    die "the APK carries no lib/arm64-v8a/libaopcprobe.so -- it is not the arm64 probe"
unzip -l "$APK" | grep -q 'classes.dex' ||
    die "the APK carries no classes.dex -- it would install and do nothing"

# Stage to a sibling temp dir and swap it in, so an interrupted run can never
# leave the generated tree half-copied.
TMP="$(dirname "$DST")/.aopcbuildtester.staging.$$"
trap 'rm -rf "$TMP"' EXIT
rm -rf "$TMP"
mkdir -p "$TMP"
cp "$SRC/Android.bp" "$SRC/aopc-build-tester.mk" "$TMP/"
cp "$APK" "$TMP/AopcBuildTester.apk"
fingerprint "$TMP" > "$TMP/.stage-manifest"

rm -rf "$DST"
mv "$TMP" "$DST"
trap - EXIT

# Post-condition: what landed must be what we copied, or the next failure is a
# confusing one twenty minutes into the Android build.
if [[ "$(fingerprint "$DST")" != "$(cat "$MANIFEST")" ]]; then
    die "staged tree does not match the source after copying; refusing to continue"
fi

# The module has to be in the graph, or the build is green and the image ships
# no instrument at all -- the same silent failure as every other port app.
grep -q 'name: "AopcBuildTester.preload"' "$DST/Android.bp" ||
    die "AopcBuildTester.preload is not declared in $DST/Android.bp -- it will not be in the build graph"

info "staged aopc-build-tester -> $DST ($(find "$DST" -type f | wc -l) files, apk sha256 $(sha256sum "$DST/AopcBuildTester.apk" | cut -c1-16))"
