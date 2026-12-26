#!/usr/bin/env bash
# check-drift.sh -- does this repository still agree with the port tree?
#
# The repository is a mirror of the port's tree, and a mirror that is allowed
# to drift is worse than no mirror: it would carry a version of the spoof that
# nobody builds.  This is the check that says which side is telling the
# truth.
#
#   tools/check-drift.sh
#
# It compares the files byte for byte, and the instruments after the same
# adaptation the export uses (tools/adapt.py), so the two sides are compared
# like for like.  It changes nothing.
#
# Exit code 0 means the two agree.  Exit code 1 means they do not, and the
# answer is one of the two syncs -- not a merge.
set -euo pipefail

unset -f grep egrep fgrep 2>/dev/null || true

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=tools/lib.sh
. "$here/lib.sh"

info() { printf '  \033[0;36m==>\033[0m %s\n' "$*"; }
ok()   { printf '  \033[0;32m  ok\033[0m %s\n' "$*"; }
bad()  { printf '  \033[0;31m  !!\033[0m %s\n' "$*"; }
die()  { printf '  \033[0;31m  !!\033[0m %s\n' "$*" >&2; exit 1; }

[ -d "$PORT_ROOT" ] || die "the port tree is not there: $PORT_ROOT (set AOPC_PORT_ROOT)"

drift=0
tmp="$(mktemp)"
trap 'rm -f "$tmp"' EXIT

compare() {   # $1 = the port tree's file, $2 = the repository's copy, $3 = label
    if [ ! -e "$1" ]; then
        bad "the port tree does not have $1"
        drift=$((drift + 1))
        return 0
    fi
    if [ ! -e "$2" ]; then
        bad "the repository does not have $2"
        drift=$((drift + 1))
        return 0
    fi
    if ! cmp -s "$1" "$2"; then
        bad "$3 differs: the port tree has $1, the repository has $2"
        drift=$((drift + 1))
    fi
}

compare_adapted() {   # $1 = the port tree's tool, $2 = the repository's copy
    local src="$1" dst="$2"
    if [ ! -e "$src" ]; then
        bad "the port tree does not have $src"
        drift=$((drift + 1))
        return 0
    fi
    if [ ! -e "$dst" ]; then
        bad "the repository does not have $dst"
        drift=$((drift + 1))
        return 0
    fi
    # The warning is not silenced: an instrument whose root expression this
    # repository does not know would resolve the wrong tree, and that is
    # exactly the case the check has to hear about.
    python3 "$here/adapt.py" forward "$src" "$tmp" || return 1
    if ! cmp -s "$tmp" "$dst"; then
        bad "the instrument differs: the port tree has $src, the repository has $dst"
        drift=$((drift + 1))
    fi
}

info "the port tree is $PORT_ROOT"

for pair in "${SPOOF_FILES[@]}"; do
    compare "$PORT_ROOT/${pair%%|*}" "$REPO_ROOT/${pair##*|}" "${pair##*|}"
done

# The patch series: LINKS, not copies.  The one copy lives in the port's
# tree (patches/ at the root), and the mirror points at it.  A link that is
# no longer a link, or that points somewhere else, is the drift this check
# exists for -- and it is the only kind of drift the series can have now.
#
# The list is relative to each tree's patches/ directory, so the same path
# is the mirror's link and the port tree's copy.
for rel in "${SPOOF_LINKS[@]}"; do
    link="$REPO_ROOT/patches/$rel"
    port_file="$PORT_ROOT/patches/$rel"
    if [ ! -L "$link" ]; then
        bad "the link $rel is not a link any more"
        drift=$((drift + 1))
        continue
    fi
    if [ ! -e "$link" ]; then
        bad "the link $rel is broken: it points at $(readlink "$link")"
        drift=$((drift + 1))
        continue
    fi
    if ! cmp -s "$port_file" "$link"; then
        bad "the link $rel does not point at the port tree's copy of it"
        drift=$((drift + 1))
    fi
done

# The series is named in three places -- the README's tables, the links on
# disk and the list in tools/lib.sh -- and they have to say the same thing.
if ! python3 "$here/check-series.py" "$REPO_ROOT"; then
    drift=$((drift + 1))
fi

for pair in "${SPOOF_TOOLS[@]}"; do
    compare_adapted "$PORT_ROOT/${pair%%|*}" "$REPO_ROOT/${pair##*|}"
done

for pair in "${SPOOF_RETIRED[@]}"; do
    compare "$PORT_ROOT/${pair%%|*}" "$REPO_ROOT/${pair##*|}" "${pair##*|}"
done

# The excerpts: the port's files that carry the spoof inside a much larger
# file.  They are not copied whole, so the check is that the block this
# repository quotes is still in the port's file.
if ! python3 "$here/check-excerpts.py" "$PORT_ROOT"; then
    drift=$((drift + 1))
fi

if [ "$drift" -gt 0 ]; then
    bad "$drift file(s) differ"
    info "fix it with tools/sync-from-port.sh (the tree is right) or tools/sync-into-port.sh (this repository is right)"
    exit 1
fi

ok "the repository and the port tree agree"
