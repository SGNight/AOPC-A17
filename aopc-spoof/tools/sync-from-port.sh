#!/usr/bin/env bash
# sync-from-port.sh -- export the port tree's spoof into this repository.
#
# The port's tree is the BUILD's input: `build.sh sync patches` applies the
# patch series from patches/, the device tree carries the identity files, and
# Soong compiles the control daemon.  So the port's tree is where these files
# are edited and built from.
#
# This script copies them here, so the repository carries the whole of the
# spoof -- the source, the data, the patch series, the instruments -- in one
# place, with its own history.
#
#   tools/sync-from-port.sh            # export
#   tools/sync-from-port.sh --check    # report what would change, change nothing
#   tools/sync-from-port.sh --force    # overwrite a file this repository has changed
#
# The port's tree is found through AOPC_PORT_ROOT, or two levels up when this
# repository sits inside it.
#
# The instruments are adapted on the way (tools/adapt.py), so that they can
# find the tree from here.  The adaptation is a literal substitution in both
# directions, so tools/check-drift.sh can compare the two sides exactly.
#
# A file this repository has changed and not committed is NOT overwritten:
# that change is somebody's work, and it is not the port's tree's business
# to throw it away.  --force says it is meant to go.
set -euo pipefail

unset -f grep egrep fgrep 2>/dev/null || true

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=tools/lib.sh
. "$here/lib.sh"

info() { printf '  \033[0;36m==>\033[0m %s\n' "$*"; }
ok()   { printf '  \033[0;32m  ok\033[0m %s\n' "$*"; }
warn() { printf '  \033[0;33m  !!\033[0m %s\n' "$*"; }
die()  { printf '  \033[0;31m  !!\033[0m %s\n' "$*" >&2; exit 1; }

CHECK_ONLY=0
FORCE=0
for arg in "$@"; do
    case "$arg" in
        --check) CHECK_ONLY=1 ;;
        --force) FORCE=1 ;;
        -h|--help) sed -n '2,26p' "$0"; exit 0 ;;
        *) die "unknown argument: $arg" ;;
    esac
done

[ -d "$PORT_ROOT" ] || die "the port tree is not there: $PORT_ROOT (set AOPC_PORT_ROOT)"

changed=0
skipped=0

# Whether this repository has a change of its own in the file it is about
# to overwrite.  The repository is under git, so an uncommitted change is
# somebody's work in progress.
repo_has_own_change() {   # $1 = the repository's path
    local rel="$1"
    [ -n "$(git -C "$REPO_ROOT" status --porcelain -- "$rel" 2>/dev/null)" ]
}

copy_one() {   # $1 = the port tree's file, $2 = the repository's copy
    local src="$1" dst="$2"
    [ -e "$src" ] || die "the port tree does not have $src"
    if [ -e "$dst" ] && cmp -s "$src" "$dst"; then
        return 0
    fi
    if [ "$FORCE" != "1" ] && repo_has_own_change "${dst#"$REPO_ROOT"/}"; then
        warn "kept ${dst#"$REPO_ROOT"/}: this repository has changes of its own in it (--force overwrites them)"
        skipped=$((skipped + 1))
        return 0
    fi
    changed=$((changed + 1))
    if [ "$CHECK_ONLY" = "1" ]; then
        info "would change: ${dst#"$REPO_ROOT"/}"
        return 0
    fi
    mkdir -p "$(dirname "$dst")"
    cp "$src" "$dst"
    ok "wrote ${dst#"$REPO_ROOT"/}"
}

adapt_one() {  # $1 = the port tree's tool, $2 = the repository's copy
    local src="$1" dst="$2" tmp
    [ -e "$src" ] || die "the port tree does not have $src"
    tmp="$(mktemp)"
    python3 "$here/adapt.py" forward "$src" "$tmp" || true
    if [ -e "$dst" ] && cmp -s "$tmp" "$dst"; then
        rm -f "$tmp"
        return 0
    fi
    if [ "$FORCE" != "1" ] && repo_has_own_change "${dst#"$REPO_ROOT"/}"; then
        warn "kept ${dst#"$REPO_ROOT"/}: this repository has changes of its own in it (--force overwrites them)"
        skipped=$((skipped + 1))
        rm -f "$tmp"
        return 0
    fi
    changed=$((changed + 1))
    if [ "$CHECK_ONLY" = "1" ]; then
        info "would change: ${dst#"$REPO_ROOT"/}"
        rm -f "$tmp"
        return 0
    fi
    mkdir -p "$(dirname "$dst")"
    cp "$tmp" "$dst"
    chmod +x "$dst" 2>/dev/null || true
    rm -f "$tmp"
    ok "wrote ${dst#"$REPO_ROOT"/}"
}

info "the port tree is $PORT_ROOT"

for pair in "${SPOOF_FILES[@]}"; do
    copy_one "$PORT_ROOT/${pair%%|*}" "$REPO_ROOT/${pair##*|}"
done

# The patch series is LINKED, not copied: the one copy is the port tree's own
# patches/, and no sync moves it.  Say where it went, so nobody goes looking
# for it here.
info "${#SPOOF_LINKS[@]} link(s) point at the port tree's own patches/ (linked, not copied)"

for pair in "${SPOOF_TOOLS[@]}"; do
    adapt_one "$PORT_ROOT/${pair%%|*}" "$REPO_ROOT/${pair##*|}"
done

for pair in "${SPOOF_RETIRED[@]}"; do
    copy_one "$PORT_ROOT/${pair%%|*}" "$REPO_ROOT/${pair##*|}"
done

if [ "$CHECK_ONLY" = "1" ]; then
    if [ "$changed" -gt 0 ]; then
        info "$changed file(s) would change"
        exit 1
    fi
    ok "the repository already carries the port tree's spoof"
    exit 0
fi

ok "the repository carries the port tree's spoof ($changed file(s) changed)"
[ "$skipped" -gt 0 ] && info "$skipped file(s) were kept: this repository has changes of its own in them"
exit 0
