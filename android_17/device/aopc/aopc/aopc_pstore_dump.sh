#!/vendor/bin/sh
#
# aopc_pstore_dump -- keep the previous boot's kernel panic on disk.
#
# A panic on this port leaves nothing behind by itself. The log collectors
# (cat /dev/kmsg, logcat) are killed along with the kernel, so the file they
# were writing ends mid-line -- on 2026-11-13 the kernel log stopped in the
# middle of the word "handle_setresuid" -- and there is no serial console to
# print the panic on (config/aopc.fragment keeps CONFIG_SERIAL_8250 off,
# deliberately, because a 16550 on a virtualised host is a VM-exit storm).
#
# What the kernel does leave is pstore. The EFI pstore backend
# (CONFIG_EFI_VARS_PSTORE) stores the panic dmesg in an EFI variable, and that
# backend can read it back, so after the next boot the panic is in
# /sys/fs/pstore again -- even across the power cycle a panic usually ends
# with, because the record lives in the firmware's variable store rather than
# in RAM.
#
# This copies it to /data/vendor/pc/pstore.txt, which is where the rest of the
# port's debugging output lives (kmsg.txt, bootlog.txt, props.txt). The copy
# before it is kept as pstore.prev.txt.
#
# It runs once per boot, early, and does nothing at all when the last boot was
# clean: an empty /sys/fs/pstore means there was no panic.

OUT_DIR=/data/vendor/pc
OUT="$OUT_DIR/pstore.txt"
PREV="$OUT_DIR/pstore.prev.txt"
SRC=/sys/fs/pstore

log() { echo "aopc-pstore: $*" > /dev/kmsg 2>/dev/null; }

[ -d "$SRC" ] || { log "no $SRC on this kernel"; exit 0; }

# Any entry at all is a record of a crash. The files are named after the
# crash: console-ramoops-0, efi-..., dmesg-ramoops-0.
count=$(ls "$SRC" 2>/dev/null | wc -l)
[ "$count" -gt 0 ] || { log "no panic recorded"; exit 0; }

mkdir -p "$OUT_DIR" 2>/dev/null

# Keep this one, then the one before it.
[ -f "$OUT" ] && mv -f "$OUT" "$PREV" 2>/dev/null

{
    echo "=== aopc pstore dump, $(date) ==="
    for f in "$SRC"/*; do
        [ -f "$f" ] || continue
        echo "--- $f ---"
        cat "$f" 2>/dev/null
    done
} > "$OUT" 2>/dev/null

log "saved $count record(s) to $OUT"

# CLEAR THE AREA. The EFI pstore backend writes each panic into a firmware
# variable, and that store is finite: once it is full the kernel silently
# stops recording, and the panic nobody will ever see is the panic that
# matters.
#
# Measured on the port (2026-12-24): 216 records, the oldest from 2026-12-04
# and the newest from 2026-12-22 -- and then nothing. The port died twice
# more that day and NEITHER panic was recorded, because the area was full.
# The dump above is what keeps them: the records are copied to the disk
# first, so clearing them here loses nothing.
#
# The unlink is what clears the firmware variable: pstorefs removes the
# record and the backend deletes the variable behind it. It needs write
# access to /sys/fs/pstore, which the port has because its SELinux runs
# permissive; if it is refused, the dump above still happened and the next
# boot will try again.
for f in "$SRC"/*; do
    [ -f "$f" ] || continue
    rm -f "$f" 2>/dev/null || true
done

left=$(ls "$SRC" 2>/dev/null | wc -l)
log "cleared the pstore area: $left record(s) left"
