#!/system/bin/sh
#
# Bring-up diagnostics, written to the virtio-console port the QEMU harness
# captures (tools/run-qemu.sh). Started from init.aopc.rc.
#
# Exists because init's own messages are split across two streams -- kmsg
# early, logd once it is up -- which makes "did init ever try to start this
# service?" surprisingly hard to answer. init.svc.<name> is unambiguous:
# empty means init does not know the service at all, otherwise it is
# running/stopped/restarting.
#
# This is a debugging aid, not part of the product. Remove once boot is clean.

OUT=/dev/hvc1

# /dev/hvc1 is a virtio-console: it exists under QEMU and nowhere else, so on
# real hardware this dump went to a device that was not there and the whole
# thing was invisible. Write a second copy where tools/collect-logs.sh can find
# it -- it already scans /data/local/tmp for kmsg.txt and bootlog.txt.
#
# Worth having on its own: whether a GL client got the GPU-selection property is
# a one-line question, and answering it from logcat alone took a boot cycle.
FILE=/data/local/tmp/props.txt

gpu_state() {
    echo "=== GPU SELECTION ==="
    for p in drm.gpu.vendor_name vendor.aopc.gpu ro.hardware.egl ro.hardware.gralloc \
             ro.hardware.vulkan vendor.hwc.drm.device; do
        echo "$p = [$(getprop $p)]"
    done
    echo "--- cards, connectors and who drives what ---"
    for c in /sys/class/drm/card[0-9]; do
        [ -e "$c" ] || continue
        echo "$(basename "$c"): driver=$(basename "$(readlink -f "$c/device/driver" 2>/dev/null)" 2>/dev/null) boot_vga=$(cat "$c/device/boot_vga" 2>/dev/null)"
        for conn in "$c"-*; do
            [ -e "$conn/status" ] || continue
            echo "    $(basename "$conn") = $(cat "$conn/status" 2>/dev/null)"
        done
    done
    echo "--- dri nodes ---"
    ls -lZ /dev/dri/ 2>&1
    echo "=== END GPU SELECTION ==="
}

# Mesa's own knobs, which are properties, not environment variables -- see
# src/util/os_misc.c:os_get_android_option(). They are GLOBAL, so a leftover
# debug.mesa.debug=1 from a previous session makes every app on the device
# log, and a leftover debug.mesa.glsl=dump spams every shader in the system.
# An empty value counts as unset (os_get_android_option() checks the length
# __system_property_get() returns), so "[]" below means "not set".
#
# debug.mesa.shader.cache.* is NOT listed here on purpose: it is set by
# aopc_seed.sh and clearing it would silently disable the on-disk cache.
#
# debug.mesa.drirc.configdir IS printed, and it is not set by anything any
# more. The image has exactly ONE GL-spoofing config, /system/etc/drirc, and
# Mesa reads it because of its build-time sysconfdir (/system/etc). If this
# property is non-empty then something old is still pointing Mesa at another
# directory: xmlconfig.c REPLACES SYSCONFDIR instead of merging it, so the
# shipped config is then ignored and every game is silently unspoofed.
mesa_state() {
    echo "=== MESA DEBUG PROPERTIES ==="
    for p in debug.mesa.debug debug.mesa.glsl debug.mesa.log.level \
             debug.mesa.log debug.mesa.log.file debug.mesa.nvk.debug \
             debug.mesa.zink.debug debug.mesa.nir.debug debug.mesa.nak.debug \
             debug.mesa.shader.capture.path debug.mesa.shader.cache.disable \
             debug.mesa.shader.cache.dir debug.mesa.shader.cache.max.size \
             debug.mesa.drirc.configdir; do
        echo "$p = [$(getprop $p)]"
    done
    echo "--- mesa version in the shipped driver ---"
    for l in /vendor/lib64/libgallium_dri.so /vendor/lib/libgallium_dri.so; do
        [ -f "$l" ] || continue
        # "26.2.6 (git-8e87a503ebd9)" and "Mesa 26.2.6 implementation error: %s"
        # are both in the binary; either one proves which Mesa is loaded.
        v=$(strings "$l" 2>/dev/null | grep -m1 -oE 'Mesa [0-9]+\.[0-9]+\.[0-9]+')
        [ -n "$v" ] || v=$(strings "$l" 2>/dev/null | grep -m1 -oE '^[0-9]+\.[0-9]+\.[0-9]+')
        echo "$l: ${v:-unknown}"
    done
    echo "=== END MESA DEBUG PROPERTIES ==="
}

# /dev/hvc1 is a virtio-console: it exists under QEMU and nowhere else. The
# `[ -w ]` check MUST run before the block starts, because the block's own
# `> "$OUT"` redirect is set up at entry — a check inside the block is too
# late, the redirect already failed and the whole block (including the tee to
# $FILE) exits 1. That is the `aopc-debug-dump ... exited with status 1`
# in the boot log on real hardware.
[ -w "$OUT" ] || OUT=/dev/null
{
    echo "=== PC DEBUG DUMP ==="

    echo "--- init service states ---"
    for svc in \
        vendor.audio-hal-aidl \
        vendor.audio-effect-hal-aidl \
        audioserver \
        vendor.hwcomposer-3 \
        vendor.graphics.allocator \
        vendor.keymint-default \
        vendor.power-default
    do
        echo "init.svc.$svc = [$(getprop init.svc.$svc)]"
    done

    echo "--- apex activation ---"
    echo "apexd.status = [$(getprop apexd.status)]"
    ls /apex/ 2>&1 | grep -i audio

    echo "--- audio apex payload ---"
    ls -lZ /apex/com.android.hardware.audio/bin/hw/ 2>&1

    echo "--- audio HAL declared in vintf? ---"
    cat /apex/com.android.hardware.audio/etc/vintf/*.xml 2>&1 | head -20

    echo "--- screencap plumbing ---"
    echo "init.svc.aopc-screencap = [$(getprop init.svc.aopc-screencap)]"
    ls -l /dev/hvc* 2>&1
    ls -l /vendor/bin/aopc_screencap.sh 2>&1
    echo "screencap binary: $(ls -l /system/bin/screencap 2>&1)"

    echo "--- bpffs labels ---"
    ls -ldZ /sys/fs/bpf /sys/fs/bpf/net_shared /sys/fs/bpf/netd_shared 2>&1

    gpu_state
    mesa_state
    echo "=== END PC DEBUG DUMP ==="
} 2>&1 | tee "$FILE" > "$OUT"
