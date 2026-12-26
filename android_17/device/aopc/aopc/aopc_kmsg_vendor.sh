#!/system/bin/sh
#
# Capture the kernel log. Runs in vendor_shell, not shell, and that is the
# whole point of its existence.
#
# Reading /dev/kmsg needs two gates open:
#   1. dmesg_restrict=0, set from the kernel command line (tools/mkdisk.sh),
#      because it otherwise needs CAP_SYSLOG.
#   2. SELinux syslog_read, because devkmsg_open still calls security_syslog()
#      even when dmesg_restrict is 0.
#
# The second cannot be granted to shell at any price:
#     neverallow appdomain kernel:system { syslog_read syslog_mod syslog_console };
# and shell is an appdomain. So the capture cannot live in aopc_kmsg_file.sh with
# the rest of the bring-up dumps; it needs a domain that is not an app.
# vendor_shell already exists here for aopc_select_egl and is not an appdomain.
#
# On a machine with no serial header and no network this is the only way to see
# which drivers bound, what firmware was requested, and why a device did not
# appear.
OUT=/data/vendor/pc/kmsg.txt
PREV=/data/vendor/pc/kmsg.prev.txt

# The file is bounded by construction. It used to be `exec cat /dev/kmsg`,
# which never ends: the kernel log grew for as long as the machine was up,
# with no cap and no rotation, while the logcat collector next to it has had
# one for a long time. Measured on the port: 632 KB at boot and growing
# 1054 B/s at idle -- about 91 MB a day -- into a partition that is 18 GB
# with 10 GB of it already used. "A full partition is not a slow device, it
# is a broken one": the package manager cannot stage anything into it.
#
# The cap is the logcat collector's, so the two files are bounded the same
# way. AOPC_LOG_MAX_BYTES moves it.
#
# The bytes kept when the cap is reached are the NEWEST ones: the panic is
# at the end of the log, and a file that kept its oldest bytes would freeze
# there and never show a later one.
MAX=${AOPC_LOG_MAX_BYTES:-104857600}

[ -f "$OUT" ] && mv -f "$OUT" "$PREV"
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

# /dev/kmsg ENDS the read when the reader has fallen behind and the
# kernel has already overwritten what was not read: the read returns EOF and
# the reader exits. On a busy boot that happens after seconds -- the capture
# used to stop there, and the port then had no kernel log of the panic it
# was supposed to keep.
#
# So the reader is reopened when it ends. A reopened reader starts at the
# OLDEST record the ring still holds, which by then is AHEAD of where the
# last reader stopped: the records that were lost are skipped and nothing
# is written twice.
#
# The file is capped and trimmed the same way the logcat collector's is, so
# the two files on disk are bounded the same way. A trimmed file costs one
# ring buffer of repeat (4 MB), once per cap.
while :; do
    cat /dev/kmsg >> "$OUT" &
    pid=$!
    while :; do
        sleep 1
        kill -0 "$pid" 2>/dev/null || break
        sz=$(stat -c %s "$OUT" 2>/dev/null || echo 0)
        [ "$sz" -lt "$MAX" ] || break
    done
    kill "$pid" 2>/dev/null
    wait "$pid" 2>/dev/null
    sz=$(stat -c %s "$OUT" 2>/dev/null || echo 0)
    if [ "$sz" -gt "$MAX" ]; then
        tail -c "$MAX" "$OUT" > "$OUT.trim" 2>/dev/null && mv -f "$OUT.trim" "$OUT"
    fi
done
