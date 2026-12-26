#!/system/bin/sh
#
# Persist logcat to /data so a boot can be diagnosed on real hardware.
#
# The other logcat service writes to /dev/hvc1, a virtio-console port that only
# exists under QEMU. On a physical machine that device is absent, so the boot
# produces no readable log at all -- which is exactly when one is needed most.
#
# This writes to /data instead. After a boot, plug the disk into a workstation
# and read it directly; userdata is plain ext4:
#
#     sudo mount -o ro /dev/sdX5 /mnt && less /mnt/local/tmp/bootlog.txt
#
# Started from a trigger that fires after /data is mounted -- starting earlier
# would land the file on the read-only ramdisk.
#
# Keeps the previous boot's log as bootlog.prev.txt so a failed boot is not
# overwritten by the retry that follows it.
#
# THE FILE IS CAPPED, AND THAT IS NOT A TUNING KNOB.
#
# The collector writes about 109 lines per second, and the file grew until it
# filled the userdata partition: 4.7 GB for one boot and 8.4 GB for the boot
# before it, 13.1 GB of the 17 GB the partition has (measured 2026-12-20).
# A full partition is not a slow device, it is a broken one -- the package
# manager refuses to stage anything:
#
#     java.io.IOException: Requested internal only, but not enough space
#
# and nothing can be installed until the logs are cleared by hand. So the log
# is bounded here: when it passes the cap it is rotated to bootlog.1.txt and
# a fresh one is started. The previous boot's log is trimmed to the same cap
# when it is put aside, and so is the rotated copy, so the pair is bounded at
# twice the cap and not at "whatever the flood managed to write". The cap is
# 100 MiB; AOPC_LOG_MAX_BYTES moves it.
#
# The size is checked EVERY SECOND, not every fifteen. A boot on this port
# once ran a `cmd package compile` that spun on the service manager and wrote
# the log at about 40 MB/s: a fifteen second check overshot the cap by 600 MB
# before it noticed.
#
# The rotation restarts logcat with -T, so the ring buffer is not dumped a
# second time at every rotation. The FIRST run dumps everything, because the
# early boot is in the buffer and nowhere else.

OUT=/data/local/tmp/bootlog.txt
PREV=/data/local/tmp/bootlog.prev.txt
ROT=/data/local/tmp/bootlog.1.txt

MAX=${AOPC_LOG_MAX_BYTES:-104857600}

[ -f "$OUT" ] && mv -f "$OUT" "$PREV"

# The previous boot's log is trimmed to the cap: it is the one that fills the
# partition when nobody is watching, and the first 8 GB of a boot are the
# least interesting part of it.
if [ -f "$PREV" ]; then
    prev_sz=$(stat -c %s "$PREV" 2>/dev/null || echo 0)
    if [ "$prev_sz" -gt "$MAX" ]; then
        tail -c "$MAX" "$PREV" > "$PREV.trim" 2>/dev/null && mv -f "$PREV.trim" "$PREV"
    fi
fi

# -b all covers main, system, crash, events and kernel.
# Continuous streaming is OFF unless androidboot.aopc_logs=1 is on the kernel
# command line. It is not free, and on this port it was the single largest
# source of jank.
#
# Measured on the HP laptop booted from the T7, so /data lives on USB: this
# service writes roughly 109 lines per SECOND to that external SSD. Same
# scrolling-UI benchmark, with and without it:
#
#     capture running   213 frames, 145 MISSED, 26.9 ms/frame
#     capture stopped   275 frames,   3 missed, 19.3 ms/frame
#
# A 98% drop in missed frames. The jank was the logging, not the GPU.
#
# aopc-kmsg-file still runs unconditionally: it is oneshot, dumps the kernel ring
# buffer once, and costs nothing, so a boot that never lights up the screen can
# still be explained without setting any flag.
[ "$(getprop ro.boot.aopc_logs)" = "1" ] || exit 0

first=1
while :; do
    if [ "$first" = "1" ]; then
        /system/bin/logcat -b all -v threadtime >> "$OUT" 2>/dev/null &
        first=0
    else
        /system/bin/logcat -b all -v threadtime -T "$(date '+%m-%d %H:%M:%S.000')" >> "$OUT" 2>/dev/null &
    fi
    pid=$!
    while :; do
        sleep 1
        kill -0 "$pid" 2>/dev/null || break
        sz=$(stat -c %s "$OUT" 2>/dev/null || echo 0)
        [ "$sz" -lt "$MAX" ] || break
    done
    kill "$pid" 2>/dev/null
    wait "$pid" 2>/dev/null
    mv -f "$OUT" "$ROT" 2>/dev/null
    : > "$OUT"
    rot_sz=$(stat -c %s "$ROT" 2>/dev/null || echo 0)
    if [ "$rot_sz" -gt "$MAX" ]; then
        tail -c "$MAX" "$ROT" > "$ROT.trim" 2>/dev/null && mv -f "$ROT.trim" "$ROT"
    fi
done