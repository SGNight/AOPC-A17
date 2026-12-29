#!/usr/bin/env bash
# fetch-houdini.sh -- get the Intel translator payload the port ships.
#
#   ./tools/fetch-houdini.sh            # fetch what is missing, verify what is there
#   ./tools/fetch-houdini.sh --force    # re-fetch everything, even what is there
#   ./tools/fetch-houdini.sh --check    # verify only, download nothing
#
# WHY THE PAYLOAD IS FETCHED
#
# The payload is ~138 MB of Intel binaries in 424 files: the translator
# (lib64/libhoudini.so), its helper (lib64/libtcb.so) and the arm64 guest
# libraries that sit next to it (lib64/arm64/*.so).  It used to be committed
# to this repository, which made the clone ~250 MB and put Intel's bytes in
# git history where they cannot be taken back.  It is fetched instead, from
# the owner's own public repository -- the same treatment the vendor APKs
# get -- and pinned to one commit:
#
#   github.com/SGNight/vendor_intel_proprietary_houdini
#
# THE PIN IS tools/houdini-payload.sha256
#
# Every file this script writes is listed there with the digest it has to
# have.  The offline guarantee is the same one tools/fetch-apps.sh gives: a
# second run hashes the files in the tree and returns without touching the
# network, so "the installed file matches its pin" is what the build proves,
# not "the file was in git".
#
# TWO FILES IN THE TREE ARE NOT THE VENDOR'S BYTES
#
#   1. bin/houdini64 -- the binfmt runner.  It LINKS the translator, so it
#      never calls a libnb callback and would run the unpatched blob on the
#      exec path.  The bridge patch is applied by libnb's OWN tool
#      (android_17/device/aopc/aopc/libnb/tools/patch-houdini64-
#      bridge.py), not by anything written here: the tool and the patch
#      table live in the same repository, so they cannot drift apart.  That
#      also means libnb has to be fetched FIRST -- this script says so and
#      stops if it is not there.
#
#   2. lib64/arm64/libwebviewchromium_plat_support.so -- one instruction.
#      The vendor's copy traps in JNI_OnLoad, which took Candy Crush down
#      with it ("Bad JNI version returned from JNI_OnLoad"); the port's
#      copy has that one instruction replaced by a NOP.  The patch is
#      applied here and the vendor's own bytes are verified first, so a
#      changed vendor blob is a loud failure and not a silently wrong one.
#      See docs/28-the-chromium-webview-and-the-support-lib.md.
#
# WHAT IS NOT COPIED
#
# The vendor repository also carries text files the port does not ship: its
# own README, its own AGENTS.md and its own etc/init/init.houdini.rc.  The
# port has its own init rc (android_17/device/aopc/aopc/init.aopc.rc), so
# the vendor's is not copied.  The port's own text -- Android.bp,
# build.prop.reference, guest-libs.mk, etc/houdini/, libhoudini.sha256 and
# the two manifests -- stays in git, and this script never touches it.
set -euo pipefail

unset -f grep egrep fgrep 2>/dev/null || true

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
TARGET="$ROOT/android_17/device/aopc/aopc/houdini"
PINS="$ROOT/tools/houdini-payload.sha256"
LIBNB="$ROOT/android_17/device/aopc/aopc/libnb"
STAGE="$ROOT/out/houdini"

# The vendor repository, pinned to one commit.  The commit is the pin; the
# branch it sits on moves, so a branch name would not be a pin.
VENDOR_REPO="SGNight/vendor_intel_proprietary_houdini"
VENDOR_SHA="641bcd563262efbb0d4441071e51eaf4db12659a"
VENDOR_URL="https://codeload.github.com/${VENDOR_REPO}/tar.gz/${VENDOR_SHA}"

info() { printf '\033[36m==>\033[0m %s\n' "$*"; }
ok()   { printf '\033[32m  ok\033[0m %s\n' "$*"; }
warn() { printf '\033[33mwarn\033[0m %s\n' "$*" >&2; }
die()  { printf '\033[31m  !!\033[0m %s\n' "$*" >&2; exit 1; }

FORCE=0
CHECK=0
while [ $# -gt 0 ]; do
    case "$1" in
        --force) FORCE=1; shift ;;
        --check) CHECK=1; shift ;;
        -h|--help) sed -n '2,50p' "$0"; exit 0 ;;
        *) echo "unknown argument: $1" >&2; exit 2 ;;
    esac
done

[ -f "$PINS" ] || die "the pin file is missing: $PINS"

# --------------------------------------------------------------- reading ---
# The pin file is the authority.  Read it once into three lists: the files
# copied verbatim, the one file the port patches, and the binfmt runner.
VENDOR_FILES=()
RENAMED_SHA=()
RENAMED_SRC=()
RENAMED_DST=()
PATCHED_FILE=""
PATCHED_BEFORE=""
PATCHED_AFTER=""
BRIDGE_FILE=""
BRIDGE_BEFORE=""
BRIDGE_AFTER=""

# The three kinds of line have different column counts, so the fields
# are read by position and not by name:
#   vendor  <sha> <path>              -> f1 = sha,     f2 = path
#   renamed <sha> <src> <dst>         -> f1 = sha,     f2 = src,  f3 = dst
#   patched <before> <after> <path>   -> f1 = before,  f2 = after, f3 = path
#   bridge  <before> <after> <path>   -> f1 = before,  f2 = after, f3 = path
while read -r kind f1 f2 f3; do
    case "$kind" in
        vendor)  [ -n "$f2" ] && VENDOR_FILES+=("$f2") ;;
        renamed) [ -n "$f3" ] || die "a 'renamed' line needs both paths: $f1 $f2"
                 RENAMED_SHA+=("$f1"); RENAMED_SRC+=("$f2"); RENAMED_DST+=("$f3") ;;
        patched) PATCHED_FILE="$f3"; PATCHED_BEFORE="$f1"; PATCHED_AFTER="$f2" ;;
        bridge)  BRIDGE_FILE="$f3"; BRIDGE_BEFORE="$f1"; BRIDGE_AFTER="$f2" ;;
        ''|'#'*) ;;
        *) die "unknown line kind '$kind' in $PINS" ;;
    esac
done < "$PINS"

[ -n "$PATCHED_FILE" ] || die "the pin file has no 'patched' line"
[ -n "$BRIDGE_FILE" ]  || die "the pin file has no 'bridge' line"
[ "${#VENDOR_FILES[@]}" -gt 0 ] || die "the pin file lists no vendor files"

# Every vendor file the pin names, plus the two the port changes, has to be
# in the tree with the right digest for the tree to be considered fetched.
tree_ok=1
verify_tree() {
    tree_ok=1
    while read -r kind f1 f2 f3; do
        case "$kind" in
            vendor)  want="$f1"; path="$f2" ;;
            renamed) want="$f1"; path="$f3" ;;
            patched) want="$f2"; path="$f3" ;;
            bridge)  want="$f2"; path="$f3" ;;
            *) continue ;;
        esac
        f="$TARGET/$path"
        if [ ! -f "$f" ]; then
            [ "$CHECK" -eq 1 ] && info "missing: $path"
            tree_ok=0
            continue
        fi
        got=$(sha256sum "$f" | cut -d' ' -f1)
        if [ "$got" != "$want" ]; then
            [ "$CHECK" -eq 1 ] && warn "$path: $got != $want"
            tree_ok=0
        fi
    done < "$PINS"
}

if [ "$FORCE" -eq 0 ]; then
    verify_tree
    if [ "$tree_ok" -eq 1 ]; then
        ok "the translator payload is present and matches the pin ($(( ${#VENDOR_FILES[@]} + ${#RENAMED_SRC[@]} + 2 )) files)"
        exit 0
    fi
    if [ "$CHECK" -eq 1 ]; then
        die "the translator payload does not match the pin -- run ./tools/fetch-houdini.sh"
    fi
    info "the translator payload is missing or stale -- fetching it"
fi

if [ "$CHECK" -eq 1 ]; then
    die "the translator payload does not match the pin -- run ./tools/fetch-houdini.sh"
fi

# ----------------------------------------------------------------- fetch ---
mkdir -p "$STAGE" || die "cannot create the download staging dir: $STAGE"
TARBALL="$STAGE/vendor-${VENDOR_SHA}.tar.gz"

info "downloading $VENDOR_REPO at ${VENDOR_SHA:0:12}"
curl -fsSL --retry 3 -o "$TARBALL" "$VENDOR_URL" \
    || die "download failed: $VENDOR_URL"

EXTRACT="$STAGE/src"
mkdir -p "$EXTRACT"
tar xzf "$TARBALL" -C "$EXTRACT" --strip-components=1 \
    || die "cannot unpack $TARBALL"

# --------------------------------------------------------------- install ---
install_one() {   # $1 = path relative to the houdini/ dir, $2 = the name it takes in the tree
    local rel="$1"
    local dst_rel="${2:-$1}"
    local src="$EXTRACT/$rel"
    local dst="$TARGET/$dst_rel"
    [ -f "$src" ] || die "the vendor repository does not carry $rel"
    mkdir -p "$(dirname "$dst")" || die "cannot create $(dirname "$dst")"
    cp -f "$src" "$dst" || die "cannot write $dst"
}

info "installing ${#VENDOR_FILES[@]} file(s) into the tree"
for rel in "${VENDOR_FILES[@]}"; do
    install_one "$rel"
done

# The files the port carries under a different name.  The vendor's bytes are
# copied and then VERIFIED against the pin, so a vendor change is a loud
# failure rather than a silently different library.
for i in "${!RENAMED_SRC[@]}"; do
    install_one "${RENAMED_SRC[$i]}" "${RENAMED_DST[$i]}"
    got=$(sha256sum "$TARGET/${RENAMED_DST[$i]}" | cut -d' ' -f1)
    [ "$got" = "${RENAMED_SHA[$i]}" ] \
        || die "${RENAMED_DST[$i]} does not match the pin.
  expected ${RENAMED_SHA[$i]}
  got      $got
  The vendor repository changed under this pin."
    # A tree that was fetched BEFORE the rename still carries the old name.
    # It is the same bytes under the name the port no longer uses, and
    # nothing in the tree references it any more, so it goes: a file in the
    # tree that no build rule names is a file that only the next person to
    # run "git add" can turn into a committed binary.
    if [ "$TARGET/${RENAMED_SRC[$i]}" != "$TARGET/${RENAMED_DST[$i]}" ] \
       && [ -f "$TARGET/${RENAMED_SRC[$i]}" ]; then
        info "removing the old name ${RENAMED_SRC[$i]} (the file is ${RENAMED_DST[$i]} now)"
        rm -f "$TARGET/${RENAMED_SRC[$i]}"
    fi
done

# The one file the port patches.  The vendor's bytes are verified BEFORE the
# patch is applied, so a vendor change is a loud failure rather than a
# silently different library.
info "patching $PATCHED_FILE (the port's own one-instruction fix)"
install_one "$PATCHED_FILE"
got=$(sha256sum "$TARGET/$PATCHED_FILE" | cut -d' ' -f1)
[ "$got" = "$PATCHED_BEFORE" ] \
    || die "$PATCHED_FILE does not match the vendor pin.
  expected $PATCHED_BEFORE
  got      $got
  The vendor repository changed under this pin.  Do not re-pin silently: the
  port's patch is one instruction at a fixed offset, and a moved offset means
  the patch would land somewhere else."
python3 - "$TARGET/$PATCHED_FILE" <<'PY' || die "the patch of $PATCHED_FILE failed"
import sys

# The port's patch, in one place, with the bytes it expects.
#
# The vendor's library traps in JNI_OnLoad with an SVC to a marker address
# the guest has no handler for ("Bad JNI version returned from JNI_OnLoad"),
# which took Candy Crush down with it.  The port replaces that ONE
# instruction -- four bytes at a fixed file offset -- with a NOP.  Nothing
# else in the file moves, so no other offset has to be fixed up.
#
# The bytes are checked before the write, so a vendor blob that moved is
# refused instead of patched at the wrong place.  (It has already caught one:
# the offset was 19261 for a while, one byte past the instruction, and the
# check said so instead of writing four bytes into the middle of a
# different instruction.)
OFFSET = 19260
BEFORE = bytes.fromhex("e10102d4")   # svc #0x100f
AFTER = bytes.fromhex("1f2003d5")    # nop; nop

path = sys.argv[1]
with open(path, "rb") as fh:
    data = bytearray(fh.read())

found = bytes(data[OFFSET:OFFSET + 4])
if found == AFTER:
    print("    already patched")
    raise SystemExit(0)
if found != BEFORE:
    sys.stderr.write(
        "the bytes at offset %d are %s, not the vendor's %s -- refusing to patch\n"
        % (OFFSET, found.hex(), BEFORE.hex()))
    raise SystemExit(1)

data[OFFSET:OFFSET + 4] = AFTER
with open(path, "wb") as fh:
    fh.write(data)
print("    patched %d bytes at offset %d" % (4, OFFSET))
PY


# The binfmt runner.  libnb's own tool does the work and writes the
# manifest next to it, so the record of the bridge and the tool that makes
# it cannot drift apart.
info "bridging $BRIDGE_FILE through libnb"
[ -f "$LIBNB/tools/patch-houdini64-bridge.py" ] \
    || die "libnb is missing from the source tree.
  The bridge patch is libnb's own tool, so the shim source has to be present:
      android_17/device/aopc/aopc/libnb/tools/patch-houdini64-bridge.py"
install_one "$BRIDGE_FILE"
got=$(sha256sum "$TARGET/$BRIDGE_FILE" | cut -d' ' -f1)
[ "$got" = "$BRIDGE_BEFORE" ] \
    || die "$BRIDGE_FILE does not match the vendor pin.
  expected $BRIDGE_BEFORE
  got      $got
  The vendor repository changed under this pin -- do not re-pin silently."

python3 "$LIBNB/tools/patch-houdini64-bridge.py" \
    --in "$TARGET/$BRIDGE_FILE" \
    --out "$TARGET/$BRIDGE_FILE" \
    --manifest "$TARGET/$BRIDGE_FILE.manifest.json" \
    || die "libnb's bridge tool failed"

# ---------------------------------------------------------------- verify ---
info "verifying every file against the pin"
bad=0
while read -r kind f1 f2 f3; do
    case "$kind" in
        vendor)  want="$f1"; path="$f2" ;;
        renamed) want="$f1"; path="$f3" ;;
        patched) want="$f2"; path="$f3" ;;
        bridge)  want="$f2"; path="$f3" ;;
        *) continue ;;
    esac
    f="$TARGET/$path"
    if [ ! -f "$f" ]; then
        warn "missing after the fetch: $path"
        bad=$((bad + 1))
        continue
    fi
    got=$(sha256sum "$f" | cut -d' ' -f1)
    if [ "$got" != "$want" ]; then
        warn "$path: $got != $want"
        bad=$((bad + 1))
    fi
done < "$PINS"

[ "$bad" -eq 0 ] || die "$bad file(s) do not match the pin after the fetch"
ok "the translator payload is fetched and verified ($(( ${#VENDOR_FILES[@]} + ${#RENAMED_SRC[@]} + 2 )) files)"
