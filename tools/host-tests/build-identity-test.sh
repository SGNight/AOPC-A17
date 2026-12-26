#!/usr/bin/env bash
# build-identity-test.sh -- the port's identity table, parsed on the host.
#
# WHY: an armed process answers its property reads from the port's table, and
# the reader is bionic's own file.  The reader's edge cases decide whether the
# port is detected: an entry that does not fit is skipped (that property falls
# back to the port's own value), a table that does not fit is cut (the entries
# after the cut are not applied), and a read that fails half way leaves a file
# that looks complete.  A device cannot produce those on demand -- the port's
# own table is 9 KB and its list is 1 KB -- so the reader is compiled for the
# host and driven against a fixture.
#
# The build is a plain host build of the tree's own file, with three shim
# headers (the property header and the two log headers), and with the identity
# directory and the guest's CPU file pointed at the fixture: both are
# compile-time constants in the reader for exactly this reason.
#
# usage: build-identity-test.sh [output-dir]
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
AOSP="$ROOT/android_17"
SRC="$AOSP/bionic/libc/system_properties/aopc_identity.cpp"

if [ ! -f "$SRC" ]; then
    echo "no bionic tree at $AOSP -- run ./build.sh sync first" >&2
    exit 1
fi

OUT="${1:-$(mktemp -d "${TMPDIR:-/tmp}/aopc-identity-test.XXXXXX")}"
mkdir -p "$OUT/fixture"

g++ -std=c++17 -Wall -Wextra -O1 -o "$OUT/identity_parser_test" \
    -I "$HERE/cshim" \
    -D_Nonnull= -D_Nullable= \
    -I "$AOSP/bionic/libc" \
    -I "$AOSP/bionic/libc/system_properties/include" \
    -I "$AOSP/bionic/libc/platform/include" \
    -DAOPC_IDENTITY_DIR="\"$OUT/fixture\"" \
    -DAOPC_GUEST_CPU_PATH="\"$OUT/fixture/cpuinfo.arm64.txt\"" \
    "$SRC" "$HERE/identity_parser_test.c"

"$OUT/identity_parser_test"
