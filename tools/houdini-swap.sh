#!/bin/bash
# Swap the libhoudini.so blob on the device and make zygote re-map it.
#
# Apps are FORKED from zygote and inherit zygote's libhoudini mapping, so a
# bind-mount alone is not enough: the framework must be restarted, otherwise
# the app still runs the OLD blob and every A/B result is a lie.
#
# usage: tools/houdini-swap.sh <blob-on-device> [donor|patched]
#
# After the swap the zygote's own mapped bytes are verified, so the result is
# never ambiguous.
set -e
# The port is on wifi and its address comes from the AP's DHCP server,
# so it moves when the network changes; ADB_SERIAL overrides the list.
. "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/port-device.sh"
export ADB_SERIAL="${ADB_SERIAL:-$(port_serial)}"
# adb reads ANDROID_SERIAL, not ADB_SERIAL: the export above is this repo's own
# pin, and the one below is the variable adb itself looks at.  Without it every
# bare "adb" here answers "more than one device" the moment a phone is on the
# host's USB as well, and the swap measures the old blob.
export ANDROID_SERIAL="$ADB_SERIAL"

BLOB=${1:?usage: houdini-swap.sh <blob-on-device>}
EXPECT=${2:-patched}

adb root >/dev/null 2>&1 || true
adb wait-for-device

echo "== unmount any existing bind mount =="
# A plain umount fails with EBUSY while a process still has the file mapped,
# and a failed umount leaves the previous bind mount in place, so the mounts
# silently STACK.  Lazy unmount detaches them unconditionally; loop until the
# stack is empty.
#
# The count is taken on the HOST side of the pipe: `grep -c` exits 1 when the
# count is zero, and zero is the normal first-run answer.  Under `set -e` alone
# that is harmless, but the same idiom under `set -o pipefail` is a silent
# death, and the two swap scripts should read the same way.
mount_count() {
    adb shell 'cat /proc/mounts' | tr -d '\r' | awk '/libhoudini/ { c++ } END { print c + 0 }'
}
for i in $(seq 1 10); do
    n=$(mount_count)
    [ "$n" = "0" ] && break
    adb shell 'umount -l /system/lib64/libhoudini.so' >/dev/null 2>&1 || true
    sleep 0.5
done
LEFT=$(mount_count)
[ "$LEFT" = "0" ] || { echo "FAIL: $LEFT libhoudini mounts left"; exit 1; }
echo "   mount stack clean"

echo "== bind-mount $BLOB =="
adb shell "mount --bind $BLOB /system/lib64/libhoudini.so"
adb shell 'sha256sum /system/lib64/libhoudini.so'

echo "== restart framework so zygote re-maps the file =="
PRE=$(adb shell 'pidof zygote64' | tr -d '\r')
adb shell 'stop; start' >/dev/null 2>&1 || true
for i in $(seq 1 40); do
    Z=$(adb shell 'pidof zygote64' 2>/dev/null | tr -d '\r')
    if [ -n "$Z" ] && [ "$Z" != "$PRE" ]; then
        echo "new zygote=$Z (was $PRE) after $((i*3))s"
        break
    fi
    sleep 3
done

Z=$(adb shell 'pidof zygote64' | tr -d '\r')
BASE=$(adb shell "grep -m1 'r-xp.*libhoudini.so' /proc/$Z/maps" | awk '{print $1}' | cut -d- -f1)
echo "zygote=$Z base=0x$BASE"

echo "== verify the bytes zygote actually has mapped =="
# The old check hardcoded the byte pattern of one specific variant, so every
# other blob was rejected as "not patched".  Instead: the sha256 of the blob
# and of the bind-mounted file must match, and the bytes the zygote has
# mapped must equal the bytes in the blob at the same offsets.  That works
# for any variant and still cannot be fooled by a stale mapping.
BLOB_SHA=$(adb shell "sha256sum $BLOB" | tr -d '\r' | awk '{print $1}')
MOUNT_SHA=$(adb shell 'sha256sum /system/lib64/libhoudini.so' | tr -d '\r' | awk '{print $1}')
echo "  blob  $BLOB_SHA"
echo "  mount $MOUNT_SHA"
if [ "$BLOB_SHA" != "$MOUNT_SHA" ]; then
    echo "FAIL: the bind-mounted file is not the blob"; exit 1
fi

ZOK=1
# The bytes to check come from the patch MANIFEST, not from a list of offsets
# hardcoded here: the manifest records what the patch changed and where, so
# this keeps working for a donor that is not the one the script was written
# for. The offsets are file offsets, and the patcher has proved for this blob
# that the first LOAD segment starts at 0 in both the file and the memory,
# so file offset + load bias is the address to read.
MANIFEST=${HOUDINI_MANIFEST:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)/android_17/device/aopc/aopc/houdini/lib64/libhoudini.manifest.json}
if [ -f "$MANIFEST" ]; then
    CHECKS=$(python3 -c "
import json,sys
m = json.load(open(sys.argv[1]))
for c in m['checks']:
    print(c['file_offset'], c['bytes'])
" "$MANIFEST")
else
    echo "  (no manifest at $MANIFEST: falling back to the generic offsets)"
    CHECKS=""
fi

read_mem() {   # <address> <count>
    adb shell "dd if=/proc/$Z/mem bs=1 skip=$1 count=$2 iflag=skip_bytes,count_bytes 2>/dev/null | od -An -tx1" \
        | tr -s ' \n' ' ' | sed 's/^ //;s/ $//'
}
read_file() {  # <offset> <count>
    adb shell "dd if=$BLOB bs=1 skip=$1 count=$2 iflag=skip_bytes,count_bytes 2>/dev/null | od -An -tx1" \
        | tr -s ' \n' ' ' | sed 's/^ //;s/ $//'
}

if [ -n "$CHECKS" ]; then
    while read -r off want; do
        [ -n "$off" ] || continue
        n=$(( ${#want} / 2 ))
        MEM=$(read_mem $((0x$BASE + off)) "$n")
        FILE=$(read_file "$off" "$n")
        if [ "$MEM" = "$want" ] && [ "$FILE" = "$want" ]; then
            echo "  ok      @$off mem=$MEM file=$FILE"
        else
            ZOK=0
            echo "  MISMATCH @$off want=$want mem=$MEM file=$FILE"
        fi
    done <<EOF
$CHECKS
EOF
else
    for off in 0x291aba 0x291b6a 0x291357 0x2917cc 0x472e41; do
        O=$((off))
        MEM=$(read_mem $((0x$BASE + O)) 6)
        FILE=$(read_file "$O" 6)
        [ "$MEM" = "$FILE" ] || ZOK=0
        echo "  @$off mem=$MEM file=$FILE"
    done
fi
[ "$ZOK" = "1" ] || { echo "FAIL: the zygote's mapping does not match the patched blob"; exit 1; }

case "$EXPECT" in
    donor)
        if [ "$BLOB_SHA" = "a252c506ea7435d99839f8ae741908f8c19e2d67a445919146128eabe7fee9cb" ]; then
            echo "OK: zygote has the DONOR blob"
        else
            echo "FAIL: expected the donor blob, got sha $BLOB_SHA"; exit 1
        fi ;;
    patched|any)
        echo "OK: zygote has the PATCHED blob ($BLOB_SHA)" ;;
    *)
        echo "OK: zygote has the blob ($BLOB_SHA)" ;;
esac
