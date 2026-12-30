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
    exec cat /dev/kmsg > "$DIR/kmsg_stream.txt"
    ;;
*)
    # Snapshots are cumulative: everything still buffered up to this stage.
    dmesg > "$DIR/dmesg_$1.txt"
    logcat -b all -v threadtime -d > "$DIR/logcat_$1.txt"
    getprop > "$DIR/getprop_$1.txt"
    ps -A -Z > "$DIR/ps_$1.txt"
    ;;
esac
