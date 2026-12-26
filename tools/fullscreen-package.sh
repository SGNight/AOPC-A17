#!/usr/bin/env bash
#
# fullscreen-package.sh -- add, remove or list a package in the port's fullscreen allowlist.
#
#   tools/fullscreen-package.sh list
#   tools/fullscreen-package.sh add com.example.game
#   tools/fullscreen-package.sh remove com.example.game
#
# The allowlist is the device overlay's config_desktopLaunchInFullscreenPackages array. A
# package in it launches fullscreen from ANYWHERE -- including from the desktop, with no
# keymapper involved -- which is the case the app's own per-game setting cannot cover.
#
# It is BUILD TIME. The overlay is compiled into a runtime resource overlay, so a change
# here lands in the next image and not before. The app's launch screen shows what the list
# already contains, so the user can see that a game is already fullscreen everywhere.
#
# The edit is line-based on purpose: the array carries a comment that explains one of its
# entries, and an XML parser that rewrites the file would drop it.
set -euo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$X86_ROOT"

CONFIG="$X86_ROOT/android_17/device/aopc/aopc/overlay/frameworks/base/core/res/res/values/config.xml"

info() { printf '  \033[0;36m%s\033[0m\n' "$*"; }
ok()   { printf '  \033[0;32mok\033[0m   %s\n' "$*"; }
warn() { printf '  \033[0;33mwarn\033[0m %s\n' "$*"; }
die()  { printf '  \033[0;31mFAIL\033[0m %s\n' "$*" >&2; exit 1; }

[[ -f "$CONFIG" ]] || die "no such file: $CONFIG"

# The array's items, one per line.
items() {
    sed -n '/<string-array name="config_desktopLaunchInFullscreenPackages"/,/<\/string-array>/p' \
        "$CONFIG" | sed -n 's|.*<item>\(.*\)</item>.*|\1|p'
}

MODE="${1:-}"
PKG="${2:-}"

case "$MODE" in
    list)
        items
        ;;
    add)
        [[ -n "$PKG" ]] || die "add needs a package"
        if items | grep -qx -- "$PKG"; then
            ok "$PKG is already in the list"
            exit 0
        fi
        # The item goes just before the array's closing tag, so the comment that explains
        # the keymapper entry keeps its place.
        python3 - "$CONFIG" "$PKG" <<'PY'
import sys
path, pkg = sys.argv[1], sys.argv[2]
with open(path, encoding="utf-8") as f:
    lines = f.readlines()
out = []
inside = False
for line in lines:
    if '<string-array name="config_desktopLaunchInFullscreenPackages"' in line:
        inside = True
    if inside and "</string-array>" in line:
        out.append("        <item>%s</item>\n" % pkg)
        inside = False
    out.append(line)
with open(path, "w", encoding="utf-8") as f:
    f.writelines(out)
PY
        ok "added $PKG"
        warn "this is BUILD TIME: rebuild the image for it to take effect"
        ;;
    remove)
        [[ -n "$PKG" ]] || die "remove needs a package"
        if ! items | grep -qx -- "$PKG"; then
            ok "$PKG is not in the list"
            exit 0
        fi
        python3 - "$CONFIG" "$PKG" <<'PY'
import sys
path, pkg = sys.argv[1], sys.argv[2]
with open(path, encoding="utf-8") as f:
    lines = f.readlines()
out = []
inside = False
for line in lines:
    if '<string-array name="config_desktopLaunchInFullscreenPackages"' in line:
        inside = True
    elif inside and "</string-array>" in line:
        inside = False
    # Only the allowlist's own items are removed. Another array in this file may
    # carry the same package, and the edit must not reach into it.
    if inside and line.strip() == "<item>%s</item>" % pkg:
        continue
    out.append(line)
with open(path, "w", encoding="utf-8") as f:
    f.writelines(out)
PY
        ok "removed $PKG"
        warn "this is BUILD TIME: rebuild the image for it to take effect"
        ;;
    *)
        die "usage: $0 {list|add|remove} [package]"
        ;;
esac
