#!/usr/bin/env bash
# Does the port's manifest still say what upstream says?
#
#   tools/check-manifest-pins.sh
#
# Exit 0 when every project in the manifest carries upstream's SHA for the
# tag; exit 1 with one line per project that differs. A project with no such
# tag upstream is reported as untagged and is NOT a failure: the PDK set is
# trimmed, and a project the port keeps can be one upstream no longer tags.
#
# The manifest is the port's only record of what the tree is built from, so
# this is what says whether that record is still true.
set -uo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)" || exit 1
cd "$X86_ROOT" || exit 1

MANIFEST="${MANIFEST:-$X86_ROOT/manifests/aosp-android17-pinned.xml}"
MANIFEST_TAG="${MANIFEST_TAG:-refs/tags/android-17.0.0_r2}"

info() { printf '  \033[0;36m==>\033[0m %s\n' "$*"; }
ok()   { printf '  \033[0;32m  ok\033[0m %s\n' "$*"; }
warn() { printf '  \033[0;33m  !!\033[0m %s\n' "$*"; }
die()  { printf '  \033[0;31m  !!\033[0m %s\n' "$*" >&2; exit 1; }

[ -x "$X86_ROOT/tools/manifest-pins-probe.sh" ] || die "tools/manifest-pins-probe.sh is missing"

info "probing upstream for $MANIFEST_TAG"
table="$(mktemp)" || die "cannot make a temporary file"
trap 'rm -f "$table"' EXIT

MANIFEST="$MANIFEST" MANIFEST_TAG="$MANIFEST_TAG" \
    "$X86_ROOT/tools/manifest-pins-probe.sh" > "$table" || die "the probe failed"

differ=0
untagged=0
equal=0
while IFS=$'\t' read -r name pinned upstream; do
    [ -n "$name" ] || continue
    if [ "$upstream" = "-" ]; then
        untagged=$((untagged + 1))
        printf '  untagged  %s\n' "$name"
    elif [ "$upstream" = "$pinned" ]; then
        equal=$((equal + 1))
    else
        differ=$((differ + 1))
        printf '  differs   %s\n    pinned   %s\n    upstream %s\n' "$name" "$pinned" "$upstream"
    fi
done < "$table"

info "$equal equal, $differ differ, $untagged untagged"
if [ "$differ" -ne 0 ]; then
    die "$differ project(s) do not carry upstream's SHA for $MANIFEST_TAG"
fi
ok "every project carries upstream's SHA for $MANIFEST_TAG"
