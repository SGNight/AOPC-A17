#!/system/bin/sh
#
# Choose the GL implementation from the DRM driver actually present.
#
# ro.hardware.egl is a single build property applied to every device, but this
# image has to run on two very different ones and they need different answers:
#
#   virtio-gpu (QEMU)  -> mesa   Mesa's virgl driver forwards GL to the host
#                                GPU. Real acceleration; SwiftShader is not
#                                involved at all.
#   i915 / xe          -> mesa   Mesa's iris driver. Real acceleration on the
#                                Intel GPU; SwiftShader is not involved.
#   amdgpu / nouveau   -> mesa   Both have a gallium driver here now. Mesa is
#                                built gallium-drivers=iris,radeonsi,nouveau,
#                                virgl,softpipe -- confirmed in
#                                out/mesa/build-x86_64/meson-info/intro-buildoptions.json
#                                and by nm -a on the shipped libgallium_dri.so.
#                                (strings(1) cannot answer this: the
#                                DRM_DRIVER_DESCRIPTOR_STUB macro emits a
#                                pipe_<driver>_create_screen symbol for drivers
#                                that were NOT built.)
#   radeon             -> mesa   Pre-GCN. r300/r600 are not built, so this ends
#                                up on softpipe rather than a real driver.
#
# Getting this wrong is not subtle. Point real hardware at a Mesa with no
# driver for its GPU and EGL fails to initialise, so SurfaceFlinger aborts and
# crash-loops:
#     D libEGL   : Failed to load drivers from property ro.hardware.egl
#     F SurfaceFlinger: couldn't find an OpenGL ES implementation
# which is exactly the failure this port already spent a day on.
#
# So detect at boot instead. This runs from `on early-init` as
# `exec_start aopc-select-egl` (init.aopc.rc) -- before zygote or
# SurfaceFlinger exist, so every consumer sees the same answer.
#
# It no longer decides ro.hardware.egl: that is a static build property
# (device.mk) because every branch below resolves to mesa and the relay that
# used to translate vendor.aopc.gpu never fired. What the script is FOR now is
# the per-machine facts a build property cannot express -- which card owns the
# display (drm.gpu.*), the Vulkan HAL, present-fence reliability, and
# overlay-plane policy.

TAG=aopc-select-egl

# This script runs from `exec_start` on early-init, and logd does not exist
# yet -- it starts several hundred ms later. Everything sent to `log -t` before
# that is discarded, which is why a boot that took every decision correctly
# still came back with zero aopc-select-egl lines in logcat and no way to tell
# what it had chosen.
#
# /dev/kmsg is available from the moment init runs, and tools/collect-logs.sh
# already pulls the kernel log off the disk, so the decision lands somewhere
# that survives a power-off. <3> is KERN_ERR, which clears the loglevel=4 the
# default GRUB entry boots with; the logcat line is kept as well for the case
# where something starts this later, once logd is up.
say() {
    echo "<3>$TAG: $*" > /dev/kmsg 2>/dev/null || true
    log -t "$TAG" "$*" 2>/dev/null || true
}

# Detect by driver binding, not by the driver symlink on the DRM node.
#
# /sys/class/drm/card0/device/driver looked like the obvious source and is
# wrong: on virtio-gpu it resolves to "virtio-pci", the PCI transport, not to
# virtio_gpu. That silently selected the fallback and left the VM running
# SwiftShader while reporting success. The bus binding is unambiguous -- a
# device only appears under drivers/<name>/ when that driver has claimed it.
why=""

if [ -n "$(ls /sys/bus/virtio/drivers/virtio_gpu/ 2>/dev/null | grep '^virtio')" ]; then
    # Mesa's virgl forwards GL to the host GPU.
    why="virtio_gpu"
else
    # Every KMS driver this Mesa can drive. One libgallium_dri.so carries
    # iris, radeonsi, nouveau and virgl, and the DRI loader picks between them
    # at runtime from the kernel driver name -- the same mechanism a Linux
    # distro uses, which is why one image covers all of them and there is no
    # per-vendor build.
    #
    # Order matters only on a hybrid machine. Intel and AMD integrated parts
    # are listed before nouveau because on a laptop with a discrete NVIDIA card
    # the integrated GPU is the one wired to the panel; the discrete card is
    # usually render-only and cannot scan out.
    for d in i915 xe amdgpu nouveau; do
        if [ -n "$(ls /sys/bus/pci/drivers/$d/ 2>/dev/null | grep '^0000:')" ]; then
            why="$d"
            break
        fi
    done
    # radeon is the pre-GCN driver. Mesa's r600 IS built here (r300 is not:
    # meson makes r300 require LLVM for its vertex shaders on an x86 IGP,
    # and LLVM is off for this target), and Mesa's loader picks it by PCI ID.
    # The kernel driver is what is detected here -- the loader does the
    # choosing between r300, r600 and radeonsi.
    if [ -z "$why" ]; then
        if [ -n "$(ls /sys/bus/pci/drivers/radeon/ 2>/dev/null | grep '^0000:')" ]; then
            why="radeon"
        fi
    fi
fi

# No DRM device recognised. This used to select ANGLE, on the reasoning that it
# needs no kernel driver at all -- but ANGLE is NOT INSTALLED. The only EGL
# implementation on these partitions is Mesa:
#
#     /vendor/lib64/egl/libEGL_mesa.so      /vendor/lib/egl/libEGL_mesa.so
#
# so selecting "angle" pointed the loader at a library that does not exist, and
# zygote aborted on every start:
#
#     Abort message: 'couldn't find an OpenGL ES implementation, make sure one of
#     persist.graphics.egl, ro.hardware.egl and ro.board.platform is set'
#     #04 libEGL.so android::Loader::open   #08 ZygoteInit.preload
#
# That is a crash loop with no GUI whatsoever, once every 15 seconds, and it is
# what the AMD workstation did when amdgpu failed to bind. Mesa is the only
# answer that can ever succeed here, and it now carries softpipe, so it produces
# a context even when the only DRM device is simpledrm on the UEFI framebuffer.
# Slow, but a usable desktop rather than a boot loop.

[ -z "$why" ] && why="none"

# Report the finding as a breadcrumb. This is not what sets ro.hardware.egl any
# more -- that is a static build property in device.mk, because every branch
# below resolves to mesa and the relay in init.aopc.rc demonstrably never fired
# (ro.hardware.egl came back EMPTY on the AMD workstation while this script ran
# and exited 0). The setprop can only report: this runs as vendor_shell, and
#     neverallow { domain -init -vendor_init } exported_default_prop:property_service set;
# admits only init and vendor_init as writers -- as does persist.graphics.egl
# (gpuservice.te). Nothing here waits for an init-set property either:
# exec_start blocks init until this script returns, so polling for one would
# deadlock.
# Which GPU actually drives the screen, for Mesa.
#
# On a two-GPU machine Mesa's EGL takes the first render node it can probe --
# droid_open_device() walks _eglGlobal.DeviceList in order -- with no idea which
# card owns the display. minigbm now allocates on the card with a connected
# connector (external/minigbm patch 0003), so on the AMD+NVIDIA workstation with HDMI on the
# 3070 Ti the buffers and the display were both nouveau while SurfaceFlinger
# still rendered on radeonsi:
#
#     gralloc: /dev/dri/card1 -> ACCEPTED, backend 'nouveau'
#     SurfaceFlinger: renderer : AMD Radeon Graphics (radeonsi, ...)
#     drmhwc : Failed to commit pset ret=-16 errno=16    [EBUSY]   x2448
#
# Cross-GPU either way is a blank screen. platform_android.c:1114 reads
# drm.gpu.vendor_name and, when set, uses ONLY a device matching it
# (droid_filter_device), so publishing the display GPU's driver name here makes
# Mesa, gralloc and drm_hwcomposer all land on the same card.
#
# Derived at runtime from the connectors, so it needs no per-board knowledge:
# whichever card has something plugged into it wins, on any machine.
# Two rules, in order, and no board knowledge in either:
#
#   1. A card only counts if something is actually plugged into it. A GPU with
#      no connected connector cannot be the display, whatever else it is.
#   2. Among the cards that DO drive a display, prefer the discrete one. On a
#      dual-GPU desktop the monitor may be in either socket, and the discrete
#      card is the faster of the two.
#
# Rule 1 is what keeps this honest on a hybrid laptop. There the NVIDIA part is
# a 3D controller with no connectors at all -- "Cannot find any crtc or sizes"
# -- and the panel is wired to the iGPU, so no amount of preference can make it
# the display. Rendering on it and scanning out on the iGPU is PRIME render
# offload, which is what the render-GPU block below does when it is asked to.
best_card= best_drv=
for c in /sys/class/drm/card[0-9]; do
    [ -e "$c" ] || continue

    connected=0
    for conn in "$c"-*; do
        [ -e "$conn/status" ] || continue
        if [ "$(cat "$conn/status" 2>/dev/null)" = "connected" ]; then
            connected=1
            break
        fi
    done
    [ "$connected" = 1 ] || continue

    drv=$(basename "$(readlink -f "$c/device/driver" 2>/dev/null)" 2>/dev/null)
    [ -n "$drv" ] && [ "$drv" != "driver" ] || continue

    # FIRST connected card wins -- lowest card index -- because that is exactly
    # the rule minigbm uses, and the two MUST agree.
    #
    # minigbm allocates the scanout buffers:
    #     cros_gralloc_driver.cc:241-248
    #     for (i = min_card_node; i < max_card_node; i++)
    #             init_try_node(i, card_nodes_fmt, /*require_display=*/true)
    # i.e. the lowest card node that has a CONNECTED connector. If this script
    # names a different card as "the display", gralloc allocates on one GPU
    # while Mesa renders on another -- the cross-GPU split that is a black
    # screen with a perfect screencap, already paid for once on the workstation.
    #
    # The previous rule here ranked boot_vga=0 ABOVE boot_vga=1, to "prefer the
    # discrete card on a dual-GPU desktop". On a desktop that is harmless
    # because only one card has a monitor. On a LAPTOP it inverts the moment you
    # dock it: the panel (iGPU) and an external monitor on the dGPU are both
    # connected, both pass the test above, and rank 2 beat rank 1 -- so this
    # script picked the dGPU while minigbm kept picking the iGPU. Docking the
    # machine was enough to split them.
    #
    # Preference between two cards that can BOTH scan out is not this script's
    # to make; agreeing with the allocator is. Rule 2 is therefore gone, and
    # with it the only per-machine judgement call in the loop.
    if [ -z "$best_card" ]; then
        best_card=$c
        best_drv=$drv
    fi
done

if [ -n "$best_drv" ]; then
    say "display is on $(basename "$best_card") ($best_drv, boot_vga=$(cat "$best_card/device/boot_vga" 2>/dev/null || echo ?))"
else
    say "no card has a connected connector"
fi

# ---------------------------------------------------------------- render GPU --
# Which card Mesa RENDERS on, which is not necessarily the one that scans out.
#
# drm.gpu.vendor_name is read by exactly one thing in this whole tree:
#
#     external/mesa3d/src/egl/drivers/dri2/platform_android.c
#         droid_open_device() -> property_get("drm.gpu.vendor_name")
#                             -> droid_filter_device() vs drmGetVersion()->name
#
# Grep for it: minigbm never reads it, and neither does drm_hwcomposer. An
# earlier comment here claimed it made "Mesa, gralloc and drm_hwcomposer all
# land on the same card", and that is simply not what the code does. Those two
# find their own device independently -- minigbm's init_try_nodes() prefers a
# card node that HAS a display, and drm_hwcomposer takes the card it can master.
#
# So this property selects the RENDER device and nothing else, and pointing it
# at a card that cannot scan out is not a bug. It is PRIME render offload:
#
#     gralloc  -> the display card    allocates scanout-capable buffers
#     Mesa     -> the offload card    renders into those buffers
#     drmhwc   -> the display card    scans them out
#
# The buffers are already shareable across vendors. minigbm is built with
# -DDRV_PC_FORCE_LINEAR (external/minigbm/Android.bp), so the Intel backend
# hands out DRM_FORMAT_MOD_LINEAR instead of the I915_FORMAT_MOD_4_TILED_MTL_RC_CCS
# it would otherwise prefer on Meteor Lake -- and a linear buffer is the one
# layout a non-Intel GPU can actually import.
#
# Discovery, generic and with no board knowledge, mirroring the rules above:
#
#   A card is an OFFLOAD candidate when it has a render node, has NO CONNECTORS
#   AT ALL, and is not the boot VGA device -- it can render, it physically
#   cannot scan out, and it is the add-in card. That is precisely what a muxless
#   laptop's discrete GPU is, and nothing else is.
#
#   "No connectors" is doing the real work; "drives no display" is not a
#   substitute for it. An idle GPU with outputs nobody plugged into drives no
#   display either, and treating that as an offload card is how the AMD
#   workstation ended up rendering on its iGPU and scanning out on its 3070 Ti.
#   See the loop below for the full post-mortem.
#
# The boot_vga test is not decoration, and leaving it out is wrong in a way that
# is easy to miss. On a desktop with the monitor plugged into the DISCRETE card,
# the integrated GPU also has a render node and also has nothing connected --
# so "renders but drives no display" describes it perfectly, and offloading to
# it would render on the weaker part and scan out on the faster one, which is
# the exact inverse of the point. boot_vga is the firmware's own answer to
# "which one is built in", so requiring boot_vga != 1 keeps the offload target
# the add-in card on every machine, with no vendor list and no PCI ids.
#
# OFF BY DEFAULT, and gated on the kernel command line, because
# droid_open_device() does NOT fall back once a vendor name is set:
#
#     if (!droid_probe_device(disp, false)) { close(fd); fd = -1; }
#     break;                                  /* do not try any other device */
#
# If the offload card's Mesa driver cannot create a screen, EGL initialisation
# fails outright, SurfaceFlinger cannot find a GL implementation and aborts in a
# loop -- the exact failure this file's header exists to prevent. Making it a
# GRUB choice keeps the default boot on the path that is known to work and
# leaves a labelled way back at the menu.
offload_card= offload_drv=
if [ "$(getprop ro.boot.aopc_render_gpu)" = "offload" ]; then
    for c in /sys/class/drm/card[0-9]; do
        [ -e "$c" ] || continue
        [ "$c" = "$best_card" ] && continue

        # Renders? A card only gets a render node when its driver offers one.
        ls "$c/device/drm/" 2>/dev/null | grep -q '^renderD' || continue

        # Add-in card? The built-in one is never the offload target.
        [ "$(cat "$c/device/boot_vga" 2>/dev/null)" = "1" ] && continue

        # Scans out? A muxless discrete GPU has NO CONNECTORS AT ALL -- it is a
        # PCI class 030200 "3D controller", not a display adapter, and DRM gives
        # it zero CRTCs ("Cannot find any crtc or sizes"). Counting connectors is
        # the property that identifies it.
        #
        # The earlier test here was "no connector reads connected", which is a
        # different and much weaker claim, and it is what blanked the AMD
        # workstation. That machine is amdgpu (Raphael iGPU, 0000:17:00.0, four
        # connectors, nothing plugged in) plus nouveau (GA104, boot VGA, the
        # monitor). The iGPU passed every test -- render node, boot_vga=0 because
        # the firmware picked the NVIDIA card, no connector "connected" -- so the
        # offload target became the INTEGRATED GPU and the scanout card the
        # discrete one, the exact inversion this block's boot_vga test was
        # written to prevent. Result: drm.gpu.vendor_name=amdgpu, SurfaceFlinger
        # rendering on the iGPU, nouveau asked to scan out a foreign buffer.
        # screencap came back a perfect composited desktop and the monitor stayed
        # black, because the readback never goes near scanout.
        #
        # boot_vga alone cannot catch that: it answers "which card did firmware
        # post", and on a desktop with the monitor in the add-in card that is the
        # add-in card. The connector count is not a preference, it is a physical
        # fact about the silicon, and it cannot invert.
        #
        # aopc_gpu_pm.sh was already hardened this same way, for the same reason.
        connectors=0
        for conn in "$c"-*; do
            [ -e "$conn/status" ] && connectors=$((connectors + 1))
        done
        [ "$connectors" = 0 ] || continue

        drv=$(basename "$(readlink -f "$c/device/driver" 2>/dev/null)" 2>/dev/null)
        [ -n "$drv" ] && [ "$drv" != "driver" ] || continue

        offload_card=$c
        offload_drv=$drv
        break
    done
fi

# Normalise sysfs transport names to DRM driver names before publishing.
#
# Mesa's droid_filter_device() strcmp()s the property against
# drmGetVersion(fd)->name, and on virtio-gpu those two namespaces disagree:
# sysfs /sys/class/drm/cardN/device/driver -> "virtio-pci" (the PCI
# transport), DRM -> "virtio_gpu". Publishing the transport name makes EGL
# reject the ONLY card on every attempt -- the hw, Zink and ForceSoftware
# retries of eglapi.c:697-713 (5x "Failed to open desired DRM device") --
# and land on pure swrast with fd_render_gpu=-1, which cannot import a
# gralloc buffer at all. SurfaceFlinger then aborts during primeCache:
#
#     Failed to create a valid texture. [384,384] isProtected:0 ...
#
# a 5-second reboot loop with no display output whatsoever. i915, amdgpu and
# nouveau are unaffected because their sysfs name already equals their DRM
# name; virtio-pci is the one known mismatch. The script's own detection
# above already special-cases virtio_gpu (line ~71) -- this keeps the
# published property consistent with it.
case "$best_drv" in virtio-pci) best_drv=virtio_gpu ;; esac
case "$offload_drv" in virtio-pci) offload_drv=virtio_gpu ;; esac

# Publish the display GPU separately from the render GPU.
#
# drm.gpu.vendor_name says where to RENDER. On an offload boot that is the
# discrete card, and because the property is global it takes SurfaceFlinger
# with it -- which is the inverse of PRIME offload on Linux, where the
# compositor stays on the card that owns the display.
#
# It is expensive. Measured on this laptop, WebGL Aquarium:
#
#     SurfaceFlinger composites nothing    5000 fish    60 fps
#     SurfaceFlinger composites each frame  500 fish    17 fps
#
# Ten times the geometry, three and a half times the rate: the cost is the
# compositor reading and writing display-GPU gralloc buffers from across PCIe,
# untiled, not the application's rendering.
#
# So name the display GPU too. Mesa reads this one instead when a process sets
# MESA_DRM_ROLE=display, which surfaceflinger.rc does. Always published, even
# when there is no offload, so the property never goes stale between boots of
# different GRUB entries on shared userdata.
if [ -n "$best_drv" ]; then
    setprop drm.gpu.display_vendor_name "$best_drv"
    say "display GPU -> drm.gpu.display_vendor_name=$best_drv"
fi

if [ -n "$offload_drv" ]; then
    setprop drm.gpu.vendor_name "$offload_drv"
    say "render offload: $(basename "$offload_card") ($offload_drv) renders, $(basename "${best_card:-none}") (${best_drv:-none}) scans out -> drm.gpu.vendor_name=$offload_drv"
elif [ -n "$best_drv" ]; then
    setprop drm.gpu.vendor_name "$best_drv"
    say "render on the display card $(basename "$best_card") -> drm.gpu.vendor_name=$best_drv"
else
    say "no card has a connected connector; leaving drm.gpu.vendor_name unset"
fi

# Vulkan HAL follows the RENDER GPU, so one image picks the right one on any
# machine without a per-board GRUB entry.
#
# nouveau does not render through its legacy nvc0 GL driver here; it renders
# through zink, which is GL implemented on top of Vulkan, so it needs a REAL
# Vulkan device -- NVK, shipped as vulkan.nouveau. Every other GPU renders
# through native GL (radeonsi/iris) and now get NO Vulkan HAL at all --
# vulkan.pastel (SwiftShader) is no longer installed, see device.mk. NVK must
# not be chosen anywhere else:
# it would open, find no nouveau device, and the Vulkan loader never falls
# through to a second HAL.
#
# This used to be decided only by androidboot.vulkan_hal on the kernel command
# line, present on the NVIDIA render-offload GRUB entry alone. The DEFAULT
# entry therefore booted every nouveau-display machine with pastel, zink
# reported "failed to choose pdev", Mesa fell back to the software path and
# SurfaceFlinger died in drisw_init_screen (SIGSEGV, fault addr 0x8) in a
# 5-second crash loop: the workstation with the monitor on its RTX 3070 Ti
# never reached a desktop from the default entry. Deriving it from the render
# GPU detected above closes that; the command-line value still wins when set,
# so the offload entry keeps behaving exactly as before.
#
# Published as vendor.aopc.vulkan_hal because ro.hardware.vulkan is an
# exported_default_prop that vendor_shell may never set (domain.te neverallow);
# init.aopc.rc assigns the ro.* property from this right after this
# script returns. Only the two known HAL names are ever emitted, so a bad
# detection cannot turn into a bad ro.hardware.vulkan.
# The HAL the render GPU can actually use.
#
#   nouveau -> nouveau  (NVK, shipped as vulkan.nouveau)
#   i915    -> intel    (ANV, shipped as vulkan.intel)
#   xe      -> intel    (ANV drives xe as well: Mesa's own iris_predicate
#                         takes "i915" OR "xe" -- src/loader/loader.c:139 --
#                         so the two Intel KMS drivers are one GPU to Mesa)
#   amdgpu  -> amd      (RADV, shipped as vulkan.amd)
#
# RADV is the AMD Vulkan driver, and in this Mesa it needs no LLVM: the AMD
# shaders go through Mesa's own ACO compiler (src/amd/compiler/), so an AMD
# card gets a real Vulkan driver without a cross-compiled LLVM in the vendor
# partition. It is 64-bit only, like the driver itself.
#
# Every other GPU renders through native GL (iris, radeonsi) and gets NO
# Vulkan HAL. The fallback used to be "pastel" here, which stopped being
# true when vulkan.pastel was dropped from PRODUCT_PACKAGES (651ce43): the
# property went on naming a library that is not on the device at all. Verified
# on the ThinkPad -- the only vulkan.* on the partitions is vulkan.nouveau.so,
# yet ro.hardware.vulkan still read "pastel". An empty value is the accurate
# one and is what the loader already does with it: apps find no HAL and fall
# through to GL.
hal_for_render() {
    case "$1" in
        nouveau) echo nouveau ;;
        i915|xe) echo intel ;;
        amdgpu)  echo amd ;;
        *)       echo "" ;;
    esac
}

# The HAL this boot gets: the forced one when it belongs to the render GPU,
# the derived one otherwise.
#
# "none" is the one forced value that is passed straight through: it is how a
# boot says "no Vulkan at all" (the "AOPC (OpenGL)" GRUB entry), and the
# renderer follows it below and stays on native GL.
#
# A forced HAL is only usable for the vendor it belongs to. ANV on an AMD
# machine -- or NVK on an Intel one -- would open, find no device, and the
# Vulkan loader never falls through to a second HAL -- so the force is dropped
# and the derived answer is used instead.
#
# This used to test only "intel", so a forced "nouveau" on a machine with no
# NVIDIA card SURVIVED: the loader dlopened vulkan.nouveau.so, NVK found no
# nouveau device, and there was no Vulkan at all -- while the renderer stayed
# "zink", i.e. GLES on top of a Vulkan device that was not there, which is the
# software-rendering fallback. The test is now "does the forced HAL belong to
# the render GPU", for every name.
#
# It also fixes the xe case: "intel" was forced on a machine whose render GPU
# is xe, the old test dropped it, and the old derivation table had no xe row
# -- so an Xe machine got no Vulkan HAL at all.
vulkan_hal_for() {
    forced=$1
    render=$2
    derived=$(hal_for_render "$render")
    if [ -z "$forced" ]; then
        echo "$derived"
    elif [ "$forced" = none ]; then
        echo none
    elif [ "$forced" != "$derived" ]; then
        say "ignoring forced vulkan HAL '$forced': the render GPU is '$render'"
        echo "$derived"
    else
        echo "$forced"
    fi
}

vk=$(vulkan_hal_for "$(getprop ro.boot.vulkan_hal)" "$(getprop drm.gpu.vendor_name)")
setprop vendor.aopc.vulkan_hal "$vk"
say "vulkan HAL follows render GPU -> vendor.aopc.vulkan_hal=$vk"

# The renderer.
#
# NATIVE GL is the default, and the measurement says it should be. On the live
# port (Intel, Raptor Lake-P) the port's own benchmark put iris against zink
# over ANV on the same machine with the same binary:
#
#     200k small triangles (vertex-bound)   iris 0.51-0.52 ms  zink 0.62-0.83 ms
#     200 full-screen quads (fill-bound)    iris 17.38-17.41 ms zink 17.84-17.87 ms
#
# The fill workload draws into a 1920x1080 FBO; the first measurement put it
# at 0.18 ms, which no GPU reaches at that size -- the review page has the
# whole story, and the ratio (the part that decides) reproduced exactly.
#
# So zink costs 25-60% on vertex-bound work and about 2.6% on fill-bound work.
# The cost is the translation layer, not the Vulkan driver: ANV is the same
# silicon underneath. And the extension picture barely moves -- of the 98
# names the drirc advertises, 73 have a real implementation under zink and 72
# under iris (a difference of one), so nothing is lost by going native.
#
# The ONE exception is nouveau. NVIDIA's own GL driver is not an option on
# Turing and later: upstream Mesa's loader picks zink for those cards by
# itself (src/loader/pci_id_driver_map.h maps both "nouveau" and "zink" under
# nouveau_zink_predicate, which prefers zink from chipset 0x160 and REQUIRES
# it from 0x1a0), and the port measured the reason -- on Ampere, nouveau's GL
# raises GSP engine exceptions under ordinary drawing, the channel is killed,
# and eglCreateContext starts returning EGL_BAD_ALLOC until apps stop
# launching at all. So zink stays where it is the only working path.
#
# Everywhere else the loader already knows what to do, per device and by the
# hardware's own identity: iris for Intel Gen8+, crocus for Gen3-7, radeonsi
# for GCN+, r600 for pre-GCN, virgl for virtio-gpu. The port's job is to NOT
# override it.
#
# ro.boot.aopc_mesa_renderer is read and then IGNORED: the port does not
# choose a driver, so there is nothing left for the knob to choose. It is
# still read, because the GRUB entries pass it and the port's own tools
# read the published answer.
#
# The renderer.
#
# The port does NOT choose a driver. Mesa's loader picks one per device, by
# the hardware's own identity: iris for Intel Gen8+, crocus for Gen3-7,
# radeonsi for GCN+, r600 for pre-GCN, virgl for virtio-gpu -- and, on
# NVIDIA Turing and later, zink, because upstream REQUIRES zink there
# (nouveau_zink_predicate) and the card's own GL driver faults on those
# parts. What the port decides is WHICH CARD to render on
# (drm.gpu.vendor_name) and WHICH HAL to load (vendor.aopc.vulkan_hal).
#
# The port used to force zink wherever a Vulkan HAL existed, and that put
# Intel on the translation layer for nothing: measured on the live port,
# the card's own driver beat zink-over-ANV by 25-60% on vertex-bound work
# and by about 2.6% on fill-bound work. The forcing is gone -- the apps get
# ANV or NVK for Vulkan, and the card's own driver for GLES.
#
# The function stays because it is the RULE, and the checker takes it out of
# this file and runs it: nothing the port can be told may make it select a
# driver. zink still exists in the Mesa build -- Mesa's loader picks it by
# itself on the NVIDIA cards where the alternative is a broken one -- but the
# port never asks for it.
renderer_for() {
    echo native
}

renderer=$(renderer_for "$(getprop ro.boot.aopc_mesa_renderer)" "$render_drv" "$vk")
setprop vendor.aopc.mesa_renderer "$renderer"
say "mesa renderer -> vendor.aopc.mesa_renderer=$renderer"

# Breadcrumb for logs; the GL choice itself is ro.hardware.egl, static in
# device.mk -- every branch above resolves to mesa.
setprop vendor.aopc.gpu mesa

# Whether the DRM present fence can be trusted, published for init to turn into
# ro.vendor.hwc.drm.present_fence_not_reliable (a ro.* prop this script cannot
# set itself, same as ro.hardware.egl).
#
# virtio-gpu's present fence signals before the host has actually scanned out,
# so drm_hwcomposer returns BAD_DISPLAY and SurfaceFlinger aborts every
# transaction unless it is told the fence is unreliable -- that is why the
# property existed, and it is required on QEMU.
#
# A real KMS driver (amdgpu, i915, nouveau, radeon) gives an accurate present
# fence. Forcing "unreliable" there made SurfaceFlinger drop its present-fence
# feedback on the two-layer transparent-launcher desktop, where it is the one
# surface that blends two full-screen buffers per frame. So publish 1 only for
# virtio and 0 for everything else, instead of the old unconditional build-time
# true.
case "$why" in
    virtio_gpu) setprop vendor.aopc.hwc.pf_unreliable 1 ;;
    *)          setprop vendor.aopc.hwc.pf_unreliable 0 ;;
esac

# Overlay (multi-plane / MPO) composition: off on amdgpu, on everywhere else.
# On the AMD Phoenix laptop the desktop icons flicker while the mouse moves.
# Everything above the display engine is correct (SurfaceFlinger's composite is
# right in every capture, the Android Studio mirror is clean), and the one
# reproducible cure across the whole investigation is single-plane composition:
# with drm_hwcomposer forced to put the whole frame on one GPU-composited plane
# the flicker is gone, and it returns the moment hardware planes are re-enabled.
# The DRM plane state confirms why -- during motion the composer oscillates
# between one plane and three (launcher + wallpaper + cursor as separate overlay
# pipes), i.e. amdgpu DCN Multi-Plane Overlay, whose plane-topology transitions
# glitch scanout on this DCN. use_overlay_planes=0 stops drm_hwcomposer from
# using overlay pipes, so it keeps the primary plane (the full composited frame)
# and the hardware cursor and never enters MPO. i915 and nouveau keep overlay
# planes: they do not have this fault and MPO is a power/perf win there.
case "$(getprop drm.gpu.display_vendor_name)" in
    amdgpu) setprop vendor.aopc.hwc.overlay_planes 0 ;;
    *)      setprop vendor.aopc.hwc.overlay_planes 1 ;;
esac


say "gpu=$why -> vendor.aopc.gpu=$(getprop vendor.aopc.gpu)"

