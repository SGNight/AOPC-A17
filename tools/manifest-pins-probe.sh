#!/usr/bin/env bash
# Probe upstream for the SHA every project in the port's manifest carries at
# the tag the manifest names.
#
#   tools/manifest-pins-probe.sh            # the table: name, pinned sha, upstream sha
#   MANIFEST_TAG=refs/tags/android-17.0.0_r1 tools/manifest-pins-probe.sh
#
# It prints three columns, tab separated:
#
#   <project name>\t<the manifest's sha>\t<upstream's sha at the tag>
#
# The third column is "-" when the project carries no such tag upstream: the
# PDK set is trimmed, so a project the port keeps can be one that upstream no
# longer tags. That is not a failure of the probe; it is a fact about the
# project, and the check decides what it means.
#
# The comparison uses the PEELED commit ("^{}"): an annotated tag's plain ref
# is the tag object, not the commit the tree is built from.
set -uo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)" || exit 1
cd "$X86_ROOT" || exit 1

MANIFEST="${MANIFEST:-$X86_ROOT/manifests/aosp-android17-pinned.xml}"
MANIFEST_TAG="${MANIFEST_TAG:-refs/tags/android-17.0.0_r2}"
AOSP_BASE="${AOSP_BASE:-https://android.googlesource.com}"
JOBS="${JOBS:-12}"

[ -f "$MANIFEST" ] || { echo "no manifest: $MANIFEST" >&2; exit 1; }

# The tag's short name: the remote carries it under refs/tags/.
tag_name="${MANIFEST_TAG#refs/tags/}"

probe_one() {
    name="$1"
    pinned="$2"
    sha=$(git ls-remote --tags "$AOSP_BASE/$name" \
              "refs/tags/$tag_name^{}" "refs/tags/$tag_name" 2>/dev/null \
          | awk '/\^\{\}$/ {print $1; exit}')
    [ -n "$sha" ] || sha="-"
    printf '%s\t%s\t%s\n' "$name" "$pinned" "$sha"
}
export -f probe_one
export AOSP_BASE tag_name

python3 - "$MANIFEST" << 'PY' | xargs -P "$JOBS" -L1 bash -c 'probe_one "$@"' _
import sys
import xml.etree.ElementTree as ET

for proj in ET.parse(sys.argv[1]).getroot().findall("project"):
    name = proj.get("name")
    if name:
        print("%s\t%s" % (name, proj.get("revision") or ""))
PY
