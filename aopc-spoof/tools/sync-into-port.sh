#!/usr/bin/env bash
# sync-into-port.sh -- install this repository's spoof into the port tree.
#
# The other half of tools/sync-from-port.sh.  The repository is where the
# spoof is reviewed and kept whole; the port's tree is what the build reads.
# This script puts the repository's version into the tree, so a change lands
# in the image.
#
#   tools/sync-into-port.sh             # install
#   tools/sync-into-port.sh --dry-run   # report what would change, change nothing
#   tools/sync-into-port.sh --force     # overwrite a file the port tree has changed
#
# Everything it writes is under the port tree's own git, so the change is in
# `git status` before it is in an image.
#
# The port's tree is the build's input, so it is where the files are edited.
# A port file that differs from the version THIS repository has committed
# carries a change the repository has not seen -- and writing over it would
# lose that change.  So it is refused, and --force is the way to say that the
# repository's version is the one that wins.
set -euo pipefail

unset -f grep egrep fgrep 2>/dev/null || true

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=tools/lib.sh
. "$here/lib.sh"

info() { printf '  \033[0;36m==>\033[0m %s\n' "$*"; }
ok()   { printf '  \033[0;32m  ok\033[0m %s\n' "$*"; }
warn() { printf '  \033[0;33m  !!\033[0m %s\n' "$*"; }
die()  { printf '  \033[0;31m  !!\033[0m %s\n' "$*" >&2; exit 1; }

DRY=0
FORCE=0
for arg in "$@"; do
    case "$arg" in
        --dry-run) DRY=1 ;;
        --force) FORCE=1 ;;
        -h|--help) sed -n '2,22p' "$0"; exit 0 ;;
        *) die "unknown argument: $arg" ;;
    esac
done

[ -d "$PORT_ROOT" ] || die "the port tree is not there: $PORT_ROOT (set AOPC_PORT_ROOT)"

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

changed=0
skipped=0

# Whether the port's file carries a change this repository has not seen.
#
# The comparison is against the repository's HEAD, and for an instrument
# against the HEAD with the adaptation taken back out -- the two sides have
# to be compared like for like.
port_has_its_own_change() {   # $1 = the repository's path, $2 = the port's file, $3 = "tool" or ""
    local rel="$1" port_file="$2" kind="$3" head
    [ -e "$port_file" ] || return 1
    head="$WORK/head"
    git -C "$REPO_ROOT" show "HEAD:$rel" > "$head" 2>/dev/null || return 1
    if [ "$kind" = "tool" ]; then
        python3 "$here/adapt.py" reverse "$head" "$WORK/head-port" 2>/dev/null || return 1
        head="$WORK/head-port"
    fi
    cmp -s "$head" "$port_file" && return 1
    return 0
}

install_one() {   # $1 = the repository's file, $2 = the port tree's copy
    local src="$1" dst="$2"
    [ -e "$src" ] || die "the repository does not have $src"
    if [ -e "$dst" ] && cmp -s "$src" "$dst"; then
        return 0
    fi
    if [ "$FORCE" != "1" ] && port_has_its_own_change "${src#"$REPO_ROOT"/}" "$dst" ""; then
        warn "kept ${dst#"$PORT_ROOT"/}: the port tree has a change of its own in it (--force overwrites it)"
        skipped=$((skipped + 1))
        return 0
    fi
    changed=$((changed + 1))
    if [ "$DRY" = "1" ]; then
        info "would change: ${dst#"$PORT_ROOT"/}"
        return 0
    fi
    mkdir -p "$(dirname "$dst")"
    cp "$src" "$dst"
    ok "wrote ${dst#"$PORT_ROOT"/}"
}

adapt_one() {    # $1 = the repository's tool, $2 = the port tree's copy
    local src="$1" dst="$2" tmp
    [ -e "$src" ] || die "the repository does not have $src"
    tmp="$(mktemp)"
    python3 "$here/adapt.py" reverse "$src" "$tmp" || true
    if [ -e "$dst" ] && cmp -s "$tmp" "$dst"; then
        rm -f "$tmp"
        return 0
    fi
    if [ "$FORCE" != "1" ] && port_has_its_own_change "${src#"$REPO_ROOT"/}" "$dst" tool; then
        warn "kept ${dst#"$PORT_ROOT"/}: the port tree has a change of its own in it (--force overwrites it)"
        skipped=$((skipped + 1))
        rm -f "$tmp"
        return 0
    fi
    changed=$((changed + 1))
    if [ "$DRY" = "1" ]; then
        info "would change: ${dst#"$PORT_ROOT"/}"
        rm -f "$tmp"
        return 0
    fi
    mkdir -p "$(dirname "$dst")"
    cp "$tmp" "$dst"
    chmod +x "$dst" 2>/dev/null || true
    rm -f "$tmp"
    ok "wrote ${dst#"$PORT_ROOT"/}"
}

info "the port tree is $PORT_ROOT"

for pair in "${SPOOF_FILES[@]}"; do
    install_one "$REPO_ROOT/${pair##*|}" "$PORT_ROOT/${pair%%|*}"
done

# The patch series is LINKED, not copied: the port tree's own patches/ IS the
# one copy, so there is nothing to install here.
info "${#SPOOF_LINKS[@]} link(s) point at the port tree's own patches/ (linked, not copied)"

for pair in "${SPOOF_TOOLS[@]}"; do
    adapt_one "$REPO_ROOT/${pair##*|}" "$PORT_ROOT/${pair%%|*}"
done

for pair in "${SPOOF_RETIRED[@]}"; do
    install_one "$REPO_ROOT/${pair##*|}" "$PORT_ROOT/${pair%%|*}"
done

if [ "$DRY" = "1" ]; then
    info "$changed file(s) would change"
    exit 0
fi

ok "the port tree carries the repository's spoof ($changed file(s) changed)"
[ "$skipped" -gt 0 ] && info "$skipped file(s) were kept: the port tree has changes of its own in them"
info "the tree is under git: look at the diff before you build"
exit 0
