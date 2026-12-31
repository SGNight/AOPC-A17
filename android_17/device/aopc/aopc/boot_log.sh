#!/system/bin/sh
# Usage: boot_log.sh setup|follow|<stage>
DIR=/data/local/tmp/bootlogs
umask 027

case "$1" in
setup)
    # Keep one previous boot.
    rm -rf "$DIR.prev"
    [ -e "$DIR" ] && mv "$DIR" "$DIR.prev"
    mkdir "$DIR" || exit 1
    # Split the kernel log for the stages that ran before a shell was available.
    dmesg > "$DIR/dmesg_full_early.txt"
    prev=
    for s in early-init init early-fs fs post-fs late-fs; do
        if [ -z "$prev" ]; then start=1; else start="/BOOTLOG end $prev\$/"; fi
        if grep -q "BOOTLOG end $s\$" "$DIR/dmesg_full_early.txt"; then
            sed -n "$start,/BOOTLOG end $s\$/p" "$DIR/dmesg_full_early.txt" > "$DIR/dmesg_$s.txt"
            prev=$s
        fi
    done
    # Logs left over from a previous crash or panic, if any.
    for f in /sys/fs/pstore/*; do
        [ -f "$f" ] && cat "$f" > "$DIR/pstore_${f##*/}.txt"
    done
    ;;
follow)
    logcat -b all -v threadtime -f "$DIR/logcat_stream.txt" -r 8192 -n 4 &
    # A hung boot can repeat kernel messages forever: rotate the raw stream
    # like logcat, 8192 records per file (each record is at most about 1 KiB).
    (
        n=0
        while IFS= read -r line; do
            printf '%s\n' "$line"
            n=$((n + 1))
            if [ "$n" -ge 8192 ]; then
                n=0
                exec >/dev/null
                [ -e "$DIR/kmsg_stream.4.txt" ] && rm -f "$DIR/kmsg_stream.4.txt"
                [ -e "$DIR/kmsg_stream.3.txt" ] && mv "$DIR/kmsg_stream.3.txt" "$DIR/kmsg_stream.4.txt"
                [ -e "$DIR/kmsg_stream.2.txt" ] && mv "$DIR/kmsg_stream.2.txt" "$DIR/kmsg_stream.3.txt"
                [ -e "$DIR/kmsg_stream.1.txt" ] && mv "$DIR/kmsg_stream.1.txt" "$DIR/kmsg_stream.2.txt"
                [ -e "$DIR/kmsg_stream.txt" ] && mv "$DIR/kmsg_stream.txt" "$DIR/kmsg_stream.1.txt"
                exec > "$DIR/kmsg_stream.txt"
            fi
        done
    ) < /dev/kmsg > "$DIR/kmsg_stream.txt" &
    wait
    ;;
*)
    # Snapshots are cumulative: everything still buffered up to this stage.
    dmesg > "$DIR/dmesg_$1.txt"
    logcat -b all -v threadtime -d > "$DIR/logcat_$1.txt"
    getprop > "$DIR/getprop_$1.txt"
    ps -A -Z > "$DIR/ps_$1.txt"
    ;;
esac
