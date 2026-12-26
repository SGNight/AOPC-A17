#!/usr/bin/env bash
# port-cmdline.sh -- the port's kernel command line, read and changed.
#
# The command line lives in the ESP's grub.cfg, on the port's own disk, and
# the disk is not on this host: the port mounts the ESP itself, the file is
# pulled over adb, it is edited here, and it is pushed back.  A parameter is
# added to the entry the port BOOTS (the first one) and to no other, because
# the other entries are the owner's choices.
#
#   tools/port-cmdline.sh --show
#   tools/port-cmdline.sh --set aopc_maps_filter=1
#   tools/port-cmdline.sh --remove aopc_maps_filter
#   tools/port-cmdline.sh --show --on-device
#
# The change is made in the ESP's own file and nowhere else; the grub.cfg is
# read back and its digest is compared with the one that was written, and the
# port's own /proc/cmdline is printed so that the next boot can be checked
# against it.
#
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail

unset -f grep egrep fgrep 2>/dev/null || true

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$X86_ROOT"

. ./tools/port-device.sh

info() { printf '== %s\n' "$*"; }
ok()   { printf '   ok: %s\n' "$*"; }
warn() { printf '   warn: %s\n' "$*" >&2; }
die()  { printf '   die: %s\n' "$*" >&2; exit 1; }

SHOW=0
ON_DEVICE=0
ACTION=show
PARAM=""

while [ $# -gt 0 ]; do
    case "$1" in
    --show)      SHOW=1; shift ;;
    --on-device) ON_DEVICE=1; shift ;;
    --set)       ACTION=set;   PARAM=${2:?--set needs a parameter}; shift 2 ;;
    --remove)    ACTION=remove; PARAM=${2:?--remove needs a parameter}; shift 2 ;;
    -h|--help)   sed -n '2,22p' "$0"; exit 0 ;;
    *) die "unknown option: $1" ;;
    esac
done

port_connect || die "the port is not reachable"
P="$PORT_SERIAL"

# The ESP is mounted by root, and adbd comes back as the shell user after a
# reboot: the mount needs the root adbd.
adb -s "$P" root >/dev/null 2>&1 || true
adb -s "$P" wait-for-device >/dev/null

# --- the port's own answer -----------------------------------------------
if [ "$ON_DEVICE" = 1 ] || [ "$ACTION" = show ]; then
    info "the port's command line, as the kernel got it"
    adb -s "$P" shell 'cat /proc/cmdline' | tr -d '\r' | fold -w 100 -s
    echo
fi
[ "$ACTION" = show ] && exit 0

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

MOUNT='mkdir -p /mnt/esp; mount -t vfat /dev/block/by-name/esp /mnt/esp 2>/dev/null || mount -t vfat /dev/block/sda1 /mnt/esp'

info "reading the ESP's grub.cfg"
adb -s "$P" shell "$MOUNT" >/dev/null || die "cannot mount the ESP on the port"
trap 'adb -s "$P" shell "umount /mnt/esp 2>/dev/null || true" >/dev/null 2>&1 || true; rm -rf "$WORK"' EXIT
adb -s "$P" shell 'cat /mnt/esp/grub.cfg' | tr -d '\r' > "$WORK/grub.cfg"
adb -s "$P" shell 'cp -f /mnt/esp/grub.cfg /mnt/esp/grub.cfg.aopc-bak' || true
adb -s "$P" shell 'umount /mnt/esp' >/dev/null 2>&1 || true

[ -s "$WORK/grub.cfg" ] || die "the grub.cfg came back empty"
BEFORE=$(sha256sum "$WORK/grub.cfg" | cut -d' ' -f1)
ok "the grub.cfg on the ESP: $BEFORE"

# --- the edit -------------------------------------------------------------
#
# The first "linux /bzImage" line is the entry the port boots.  The
# parameter goes at the end of that entry's command line: the line ends with
# a backslash, so the parameter is inserted after it.
python3 - "$WORK/grub.cfg" "$ACTION" "$PARAM" <<'PY'
import re, sys

path, action, param = sys.argv[1], sys.argv[2], sys.argv[3]
with open(path, 'r', encoding='utf-8', errors='surrogateescape') as f:
    text = f.read()
lines = text.split('\n')

# the first entry that boots: the first linux line with /bzImage
idx = None
for i, line in enumerate(lines):
    if re.match(r'^\s*linux\s+/bzImage\b', line):
        idx = i
        break
if idx is None:
    sys.exit('no linux /bzImage line in the grub.cfg')

name = param.split('=', 1)[0]

# The command line of an entry spans several lines: every line but the last
# ends with a backslash, and the last one carries the last parameter.  The
# parameter goes THERE and not after the first backslash -- a backslash in
# the middle of a line is an ordinary character to GRUB, and it would be
# handed to the kernel as an argument of its own.
last = idx
while lines[last].rstrip().endswith('\\'):
    last += 1
    if last >= len(lines):
        sys.exit('the linux line runs off the end of the grub.cfg')

if action == 'set':
    # the parameter is already there: replace it, do not add it twice
    pat = re.compile(r'(?<!\S)' + re.escape(name) + r'=\S*')
    if pat.search(lines[last]):
        lines[last] = pat.sub(param, lines[last], count=1)
    else:
        stripped = lines[last].rstrip()
        if stripped.endswith('\\'):
            lines[last] = stripped + ' ' + param + ' \\'
        else:
            lines[last] = stripped + ' ' + param
else:
    # the removal looks at the WHOLE entry: a parameter that was put in by
    # an older version of this tool can sit on any of its lines.
    pat = re.compile(r'(?<!\S)' + re.escape(name) + r'(=\S*)?')
    for k in range(idx, last + 1):
        lines[k] = pat.sub('', lines[k])
        lines[k] = re.sub(r'[ \t]+', ' ', lines[k])

# A doubled backslash is left over from a bad edit: GRUB reads the last
# backslash of a line as the continuation and the one before it as an
# escaped space, and the kernel is handed a space of its own.
for k in range(idx, last + 1):
    lines[k] = lines[k].replace('\\ \\', '\\')

with open(path, 'w', encoding='utf-8', errors='surrogateescape') as f:
    f.write('\n'.join(lines))
print('the entry that boots:')
for k in range(idx, last + 1):
    print(lines[k])
PY

AFTER=$(sha256sum "$WORK/grub.cfg" | cut -d' ' -f1)
if [ "$AFTER" = "$BEFORE" ]; then
    ok "the ESP's grub.cfg is already what was asked for"
    exit 0
fi

# --- the write back ------------------------------------------------------
info "writing the grub.cfg back"
adb -s "$P" push "$WORK/grub.cfg" /data/local/tmp/grub.cfg.new >/dev/null || die "cannot push the grub.cfg"
adb -s "$P" shell "$MOUNT" >/dev/null || die "cannot mount the ESP on the port"
adb -s "$P" shell 'cat /data/local/tmp/grub.cfg.new > /mnt/esp/grub.cfg && sync'
DEV=$(adb -s "$P" shell 'sha256sum /mnt/esp/grub.cfg' | cut -d' ' -f1)
adb -s "$P" shell 'umount /mnt/esp' >/dev/null 2>&1 || true
adb -s "$P" shell 'rm -f /data/local/tmp/grub.cfg.new'

[ "$DEV" = "$AFTER" ] || die "the grub.cfg on the ESP is $DEV and the file's is $AFTER"
ok "the ESP's grub.cfg now hashes to $AFTER"
info "the entry that boots, from the ESP"
adb -s "$P" shell "$MOUNT" >/dev/null 2>&1 || true
adb -s "$P" shell 'grep -A 12 "^ *linux /bzImage" /mnt/esp/grub.cfg | head -14' | tr -d '\r'
adb -s "$P" shell 'umount /mnt/esp' >/dev/null 2>&1 || true
ok "the parameter is in the ESP's grub.cfg; it takes effect at the next boot"
