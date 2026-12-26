#!/usr/bin/env bash
# Boot a kernel under QEMU and report whether KernelSU came up on it.
#
#   ./tools/ksu-kernel-check.sh [bzImage] [label]
#   ./tools/ksu-kernel-check.sh --compare <bzImage> <bzImage> ...
#
# WHY A MINIMAL INITRAMFS AND NOT THE PORT'S OWN
#
# The port's ramdisk is Android's: it wants the system partitions, the
# vendor firmware and the whole userspace, and in QEMU the guest never gets
# far enough to be interesting. What has to be measured here is one thing
# -- does KernelSU initialise on this kernel -- and that happens in the
# first half second, before userspace exists. So the guest gets a tiny
# initramfs with a static busybox whose /init prints dmesg to the
# virtconsole and powers the machine off.
#
# The console is a VIRT console, because this kernel has no 8250 UART
# (CONFIG_SERIAL_8250 is not set): the kernel's own printk goes to the
# guest's /dev/hvc0, and the host reads it out of the chardev file. That
# is also why netconsole is not needed here.
#
# WHAT IT PROVES
#
# The banner is printed by KSU's init, and the lines after it are the
# work itself: the syscall table is found, x64_sys_call is hot-patched and
# the dispatcher is installed in the ni_syscall slot. A kernel where that
# hot-patch triple-faults (CET/IBT on a CPU that has it) shows the banner
# and then dies -- which is why the image's GRUB entries pass ibt=off.
#
# Exit status: 0 if the banner and the dispatcher line are both there.
set -uo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
NEW_KERNEL="$X86_ROOT/linux/arch/x86/boot/bzImage"
INITRD=/tmp/aopc-ksu-initrd.img
ROOT=/tmp/aopc-ksu-initrd
BOOT_TIMEOUT=60

build_initrd() {
    [ -f "$INITRD" ] && return 0
    command -v busybox >/dev/null 2>&1 || {
        echo "no busybox on the host to build the initramfs with" >&2
        return 1
    }
    rm -rf "$ROOT"
    mkdir -p "$ROOT"/bin "$ROOT"/proc "$ROOT"/sys "$ROOT"/dev "$ROOT"/tmp
    cp "$(command -v busybox)" "$ROOT"/bin/busybox
    cat > "$ROOT"/init <<'INIT'
#!/bin/busybox sh
/bin/busybox mount -t proc proc /proc
/bin/busybox mount -t sysfs sysfs /sys
/bin/busybox mount -t devtmpfs devtmpfs /dev
echo "=== GUEST ALIVE: $(/bin/busybox uname -a) ===" > /dev/hvc0
/bin/busybox dmesg > /dev/hvc0
/bin/busybox poweroff -f
INIT
    chmod +x "$ROOT"/init
    ( cd "$ROOT" && find . | cpio -o -H newc 2>/dev/null ) | gzip -1 > "$INITRD"
}

run_one() {
    local kernel=$1 label=$2
    local out="/tmp/aopc-ksu-$label.txt"

    build_initrd || return 1
    : > "$out"
    qemu-system-x86_64 \
        -machine q35,accel=kvm \
        -cpu host \
        -smp 2 \
        -m 2G \
        -netdev user,id=n0 \
        -device virtio-net-pci,netdev=n0 \
        -kernel "$kernel" \
        -initrd "$INITRD" \
        -append "console=tty0 loglevel=7 ip=dhcp" \
        -display none \
        -no-reboot \
        -device virtio-serial-pci,id=vser0 \
        -chardev file,id=kmsgchr,path="$out" \
        -device virtconsole,chardev=kmsgchr,name=kmsg \
        >"/tmp/aopc-ksu-qemu-$label.log" 2>&1 &
    local qpid=$!
    # The guest powers itself off once it has printed dmesg, so QEMU
    # exiting 0 IS the success case -- waiting for the process to stay
    # alive would be waiting for the opposite.
    local waited=0
    while kill -0 "$qpid" 2>/dev/null; do
        sleep 1
        waited=$((waited + 1))
        [ "$waited" -ge "$BOOT_TIMEOUT" ] && { kill "$qpid" 2>/dev/null; break; }
    done
    wait "$qpid" 2>/dev/null
    if [ ! -s "$out" ]; then
        echo "QEMU said nothing:" >&2
        cat "/tmp/aopc-ksu-qemu-$label.log" >&2
        return 1
    fi

    echo "=== $label: $kernel ==="
    grep -m1 'Linux version' "$out" | cut -c1-160
    grep -i 'KernelSU' "$out" | head -14

    if grep -q 'KernelSU: welcome to KernelSU version' "$out"; then
        if grep -q 'dispatcher installed at slot' "$out"; then
            echo "OK: KernelSU came up and installed its syscall dispatcher [$label]"
            return 0
        fi
        echo "FAIL: the banner is there but the dispatcher was not installed [$label]"
        return 1
    fi
    echo "FAIL: no KernelSU banner in the guest's kernel log [$label]"
    return 1
}

case "${1:-}" in
    --compare)
        shift
        rc=0
        for k in "$@"; do
            run_one "$k" "$(basename "$k")" || rc=1
        done
        exit $rc
        ;;
    "")
        run_one "$NEW_KERNEL" "new"
        ;;
    *)
        run_one "$1" "${2:-$(basename "$1")}"
        ;;
esac
