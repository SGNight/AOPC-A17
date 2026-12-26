#!/vendor/bin/sh
#
# Let an unused discrete GPU sleep.
#
# OFF BY DEFAULT. This has to be asked for on the kernel command line:
#
#     androidboot.aopc_gpu_pm=1
#
# and it is the cmdline, not the presence of a second GPU, that turns this on.
# The reason is in "Why it is off by default" below, and it is not
# hypothetical: on 2026-11-13 this script was the one behaviour that differed
# between a boot that ran for 33 minutes and a boot that ended in a kernel
# panic.
#
# Linux defaults every PCI device to power/control=on, i.e. runtime PM disabled.
# On a desktop distro a udev rule flips Optimus-style discrete GPUs to "auto" so
# they can enter D3 when nothing is using them. Android ships no such rule, so
# nothing ever sets it and the card stays awake for the life of the boot.
#
# Measured on the HP laptop, booted on the INTEL entry, with the dGPU doing no
# rendering whatsoever (GLES: Intel, drm.gpu.vendor_name=i915):
#
#     card1 power_state             D0
#     card1 runtime_status          active
#     card1 power/control           on
#     card1 runtime_suspended_time  0      <- never suspended, all boot
#
# An idle RTX A500 held in D0 is several watts for nothing.
#
# "auto" does not disable the GPU. The driver keeps it powered while anything
# holds it open, and PRIME wakes it on demand, so the render-offload entry is
# unaffected beyond idling cheaply between uses.
#
# The card is chosen the same way aopc_select_egl.sh picks its offload target,
# and for the same reason: the discrete GPU is the one that renders but drives
# no display.
#   - has a render node        (it is a GPU, not simpledrm)
#   - boot_vga != 1            (not the built-in adapter)
#   - no connected connector   (muxless: the dGPU has no outputs at all)
# Anything driving the panel is left alone -- suspending the scanout GPU is not
# something to do casually.
#
# Why it is off by default
# ------------------------
# On the HP Laptop 15q (Intel kabylake iGPU 00:02.0 + AMD Hawaii dGPU
# 01:00.0, bare metal) this script put the discrete card into runtime PM:
#
#     aopc-gpu-pm: card0: power/control=auto status=suspended
#
# The card suspended, the driver brought it back twice (the amdgpu GART is
# reprogrammed on every resume -- "PCIE GART of 256M enabled" appears once per
# resume), and the machine was dead a minute later: a hard kernel death with
# no Android-level trace at all, no tombstone, no ANR, no watchdog kill, every
# writer on /data stopping in the same second. The same port on the same
# kernel, in the KVM harness, logged "only 1 GPU(s); nothing to do" and ran
# for 33 minutes.
#
# A D3 suspend of a discrete GPU is the kind of thing that is safe on the
# desktop it was written for and fatal on the laptop it was run on: a mobile
# GPU usually has no FLR, so nothing can put it back into a known state if the
# suspend loses it. So the feature is opt-in, and a card with no reset method
# is skipped even then.

log() { echo "aopc-gpu-pm: $*" > /dev/kmsg 2>/dev/null; }

# Off unless the kernel command line asks for it: androidboot.aopc_gpu_pm=1
# arrives as ro.boot.aopc_gpu_pm.
if [ "$(getprop ro.boot.aopc_gpu_pm)" != "1" ]; then
    log "not enabled (set androidboot.aopc_gpu_pm=1 to turn it on)"
    exit 0
fi

# Only ever act on a machine that genuinely has more than one GPU. On a
# single-GPU box there is nothing to power down and everything to lose.
gpus=0
for c in /sys/class/drm/card[0-9]; do
    [ -e "$c" ] && ls "$c/device/drm/" 2>/dev/null | grep -q '^renderD' && gpus=$((gpus + 1))
done
if [ "$gpus" -lt 2 ]; then
    log "only $gpus GPU(s); nothing to do"
    exit 0
fi

for c in /sys/class/drm/card[0-9]; do
    [ -e "$c" ] || continue

    ls "$c/device/drm/" 2>/dev/null | grep -q '^renderD' || continue
    [ "$(cat "$c/device/boot_vga" 2>/dev/null)" = "1" ] && continue

    # A muxless discrete GPU has NO connectors at all. The earlier test was
    # "no connector reads connected", which is not the same thing and is
    # dangerous: a connector reporting "unknown" -- common on DP and on some
    # HDMI links -- would make this suspend the GPU that is DRIVING THE SCREEN.
    # Counting connectors is the property that actually identifies a muxless
    # dGPU, and it cannot misfire on a single-GPU machine.
    connectors=0
    for conn in "$c"-*; do
        [ -e "$conn/status" ] && connectors=$((connectors + 1))
    done
    [ "$connectors" -eq 0 ] || continue

    # Skip a card that cannot be reset.
    #
    # pci-sysfs prints the device's reset methods (FLR, PM bus reset, ...) and
    # prints NOTHING when the device has none of them. No FLR and no bus reset
    # means nothing can put the card back into a known state, so a D3 cycle is
    # one-way: if the suspend loses the card, the resume has nothing to work
    # with. Mobile GPUs are the usual offenders -- the HP laptop's Hawaii has
    # no FLR.
    dev=$(readlink -f "$c/device" 2>/dev/null)
    method=$(cat "$dev/reset_method" 2>/dev/null)
    if [ -z "$method" ]; then
        log "$(basename "$c"): no reset method; leaving it awake"
        continue
    fi

    ctl="$c/device/power/control"
    [ -w "$ctl" ] || { log "$(basename "$c"): $ctl not writable"; continue; }

    echo auto > "$ctl" 2>/dev/null
    log "$(basename "$c"): power/control=$(cat "$ctl" 2>/dev/null) status=$(cat "$c/device/power/runtime_status" 2>/dev/null) reset=$method"
done
