#
# Device packages and configuration for the bare-metal x86_64 PC target.
#
# Kept deliberately small for the first build. HALs are added in the order
# given by docs/14-hals.md, not all at once.
#

# --- Dalvik heap -----------------------------------------------------------
# Required. Nothing else in this product's inherit chain sets dalvik.vm.heap*,
# so the runtime falls back to tiny defaults and apps die once the framework
# is actually up -- SystemUI crashed 379 times in a single boot, Settings 69:
#     E AndroidRuntime: java.lang.OutOfMemoryError: Failed to allocate a
#       32 byte allocation with 160264 free bytes and 156KB until OOM
#       at AccessibilityUserState.getShortcutTargetsLocked(...)
# This is a PC with plenty of RAM, so use the largest stock profile rather
# than Cuttlefish's phone-xhdpi-2048.
$(call inherit-product, frameworks/native/build/phone-xhdpi-6144-dalvik-heap.mk)

# --- APEX compression ------------------------------------------------------
# OFF on purpose. With compression on, apexd expands the 28 compressed platform
# APEXes (189 MiB) into /data/apex/decompressed (243 MiB) on the first boot
# after /data is wiped, and the boot blocks on it:
#     apexd: Activated 44 packages. duration=234186ms
# Everything (system AND data) is on the same USB disk, so that expansion costs
# minutes. The uncompressed APEXes are mounted straight off /system and cost
# +54 MiB of a 6 GiB system partition instead.
PRODUCT_COMPRESSED_APEX := false

# --- Vendor partition base -------------------------------------------------
# Required. The product makefile inherits only system-side products
# (generic_system, handheld_system_ext, aosp_product), which install nothing
# on /vendor. base_vendor.mk supplies what a vendor partition cannot work
# without: fs_config_dirs_nonsystem / fs_config_files_nonsystem, init_vendor,
# group_vendor, passwd_vendor, gralloc.default, and the VINTF data modules.
#
# In particular it installs vendor_compatibility_matrix.xml, the soong
# vintf_data module that generates /vendor/compatibility_matrix.xml. Setting
# DEVICE_MATRIX_FILE alone is not enough -- that only supplies the module's
# INPUT. Without this inherit, checkvintf fails with:
#   getDeviceCompatibilityMatrix: -2 ... Cannot read vendor/compatibility_matrix.xml
$(call inherit-product, $(SRC_TARGET_DIR)/product/base_vendor.mk)

# --- Boot configuration ----------------------------------------------------
PRODUCT_COPY_FILES += \
    device/aopc/aopc/fstab.aopc:$(TARGET_COPY_OUT_VENDOR)/etc/fstab.aopc \
    device/aopc/aopc/fstab.aopc:$(TARGET_COPY_OUT_RAMDISK)/first_stage_ramdisk/fstab.aopc \
    device/aopc/aopc/init.aopc.rc:$(TARGET_COPY_OUT_VENDOR)/etc/init/hw/init.aopc.rc \
    device/aopc/aopc/init.qcom.rc:$(TARGET_COPY_OUT_VENDOR)/etc/init/hw/init.qcom.rc \
    device/aopc/aopc/ueventd.aopc.rc:$(TARGET_COPY_OUT_VENDOR)/etc/ueventd.rc \
    device/aopc/aopc/aopc_debug_dump.sh:$(TARGET_COPY_OUT_SYSTEM_EXT)/bin/aopc_debug_dump.sh \
    device/aopc/aopc/aopc_mesa_debug.sh:$(TARGET_COPY_OUT_SYSTEM_EXT)/bin/aopc_mesa_debug.sh \
    device/aopc/aopc/aopc_screencap.sh:$(TARGET_COPY_OUT_SYSTEM_EXT)/bin/aopc_screencap.sh \
    device/aopc/aopc/aopc_select_egl.sh:$(TARGET_COPY_OUT_VENDOR)/bin/aopc_select_egl.sh \
    device/aopc/aopc/aopc_gpu_pm.sh:$(TARGET_COPY_OUT_VENDOR)/bin/aopc_gpu_pm.sh \
    device/aopc/aopc/aopc_pstore_dump.sh:$(TARGET_COPY_OUT_VENDOR)/bin/aopc_pstore_dump.sh \
    device/aopc/aopc/aopc_noop.sh:$(TARGET_COPY_OUT_VENDOR)/bin/aopc_noop.sh \
    device/aopc/aopc/aopc_kmsg_vendor.sh:$(TARGET_COPY_OUT_VENDOR)/bin/aopc_kmsg_vendor.sh \
    device/aopc/aopc/aopc_logcat_file.sh:$(TARGET_COPY_OUT_SYSTEM_EXT)/bin/aopc_logcat_file.sh \
    device/aopc/aopc/aopc_kmsg_file.sh:$(TARGET_COPY_OUT_SYSTEM_EXT)/bin/aopc_kmsg_file.sh \
    device/aopc/aopc/aopc_install.sh:$(TARGET_COPY_OUT_SYSTEM_EXT)/bin/aopc_install.sh \
    device/aopc/aopc/aopc_ksu_check.sh:$(TARGET_COPY_OUT_VENDOR)/bin/aopc_ksu_check.sh \
    device/aopc/aopc/aopc_seed.sh:$(TARGET_COPY_OUT_SYSTEM_EXT)/bin/aopc_seed.sh \
    device/aopc/aopc/aopc_console_tty.sh:$(TARGET_COPY_OUT_SYSTEM_EXT)/bin/aopc_console_tty.sh \
    device/aopc/aopc/boot_log.sh:$(TARGET_COPY_OUT_SYSTEM)/etc/boot_log.sh
# --- Mesa drirc (per-game GL identity spoofs; parsed because the Mesa build
# enables xmlconfig -- see tools/build-mesa.sh --sysconfdir). Identity only;
# spec: docs/19-gl-spoofing.md.
PRODUCT_COPY_FILES += \
    device/aopc/aopc/drirc/drirc:$(TARGET_COPY_OUT_SYSTEM)/etc/drirc
# --- Vendor preload (sideload-only apps, original signatures) ----------------
# KernelSU manager and MaterialFiles cannot be system apps (see the
# NOTE under PRODUCT_PACKAGES). Each ships as a prebuilt_etc file module
# (Android.bp next to the APK -- plain data copy, never a package, never
# unpacked, signature intact) to /vendor/etc/preload/, and aopc_preload.sh
# pm-installs them as user apps on first boot. (APKs are banned from
# PRODUCT_COPY_FILES by the kati prebuilt-apk rule, hence the file modules.)
PRODUCT_COPY_FILES += \
    device/aopc/aopc/aopc_preload.sh:$(TARGET_COPY_OUT_SYSTEM_EXT)/bin/aopc_preload.sh
PRODUCT_PACKAGES += \
    KernelSU.preload \
    MaterialFiles.preload

# --- Mesa (real GL driver) -------------------------------------------------
# Built out of tree by ./build.sh mesa -- AOSP's external/mesa3d/Android.bp
# compiles only gfxstream/virtio guest modules and no gallium driver at all, so
# Soong cannot produce these. See docs/05-mesa-graphics.md section 4.3.
#
# Declared as cc_prebuilt_library_shared in Android.bp, NOT PRODUCT_COPY_FILES:
# the build rejects ELF binaries copied that way --
#     error: found ELF prebuilt in PRODUCT_COPY_FILES,
#            use cc_prebuilt_binary / cc_prebuilt_library_shared instead
#
# Generated, not committed: mesa/ is gitignored. Run ./build.sh mesa first or
# Soong fails on missing srcs.
#
# libdrm_amdgpu is NOT decoration and it is not optional. It is a direct NEEDED
# of libgallium_dri.so -- enabling radeonsi turned on -Damdgpu=enabled in the
# libdrm cross-build, which made Mesa link it -- and AOSP ships libdrm to
# /vendor but none of the per-vendor helpers unless something asks. Leaving it
# out is silent and total: dlopen of libgallium_dri.so fails, libEGL_mesa.so
# fails with it, Android's EGL loader reports no implementation at all, and
# zygote aborts on every start --
#
#     Abort message: 'couldn't find an OpenGL ES implementation, make sure one
#     of persist.graphics.egl, ro.hardware.egl and ro.board.platform is set'
#
# -- a boot loop with no GUI that names neither library and reads as a GPU
# driver problem. AOSP's module is used rather than a prebuilt copy: it builds
# from the same external/libdrm source the Mesa cross-build used, and shipping
# a second copy collides on the install path.
PRODUCT_PACKAGES += \
    libEGL_mesa \
    libGLESv2_mesa \
    libgallium_dri \
    libdrm_amdgpu

# --- Graphics --------------------------------------------------------------
# drm_hwcomposer composites over a real DRM/KMS node, which is what both
# virtio-gpu (QEMU dev VM) and i915/amdgpu (metal) present. Deliberately NOT
# the goldfish ranchu composer, which is emulator-specific.
#
# Rendering is software for now. That is intentional: it keeps the Mesa work
# (docs/05-mesa-graphics.md, 1-3 months) off the critical path for first boot.
# minigbm gralloc and native Mesa land in roadmap phases 5 and 6.
PRODUCT_PACKAGES += \
    com.android.hardware.graphics.composer.drm_hwcomposer \

# gralloc. SurfaceFlinger needs an AIDL allocator service; the legacy
# gralloc.default.so that base_vendor.mk installs is not enough and SF aborts
# in a crash loop without one:
#     init: Service 'surfaceflinger' (pid N) received SIGABRT
#     init: process with updatable components 'surfaceflinger' exited 4 times
#           before boot completed
#
# The platform selects which backends drv.c compiles in, and getting it wrong
# is invisible under QEMU: backend_virtgpu is registered unconditionally, so
# 'generic' -- which defines no DRV_* at all -- appears to work in the VM and
# then fails on every real GPU:
#     E ...allocator-service.minigbm: Failed to initialize Minigbm AIDL allocator.
#     avc: denied { ioctl } path="/dev/dri/card0" ioctlcmd=0x6400   (DRM_IOCTL_VERSION)
# minigbm asks the kernel for the driver name, finds no matching backend in its
# table and exits; init restarts it every 5s forever. Nothing logs the real
# reason. The visible symptom is SurfaceFlinger: it reaches "Initializing
# graphics H/W...", blocks in buffer allocation, never publishes
# SurfaceFlingerAIDL, and the entire boot stalls behind it with no crash.
#
# 'intel' is the upstream platform for -DDRV_I915 -DDRV_XE, covering i915
# (through Alder Lake / Meteor Lake) and Xe (Lunar Lake and newer). Both
# backends are self-contained -- they need only xf86drm.h -- so no patch to
# external/minigbm is required. virtgpu stays compiled in, so the QEMU dev loop
# is unaffected by this.
#
# AMD is NOT covered here. backend_amdgpu is gated on -DDRV_AMDGPU, which no
# upstream platform sets, and amdgpu.c pulls in <amdgpu.h> and minigbm's dri.c
# loader -- meaning libdrm_amdgpu plus a Mesa gallium DRI driver. That is the
# Mesa work in docs/05-mesa-graphics.md sections 5-6, not a flag flip.
#
# 'pc' is 'intel' plus -DDRV_PC_FORCE_LINEAR. Stock 'intel' gets far enough to
# light the panel and then kills SurfaceFlinger, because minigbm hands out
# tiled buffers while the renderer is SwiftShader on the CPU:
#     E surfaceflinger: Mapping failed.
#     W Gralloc5: lock(...) failed: 3
#     E skia: ** ERROR ** Could not create EGL image, err = (0x300c)
#     F SurfaceFlinger: Failed to create a valid texture. [384,384] format:1
# i915_bo_map() only mmaps when tiling == I915_TILING_NONE, so a tiled buffer
# cannot be locked for CPU access at all. Revert to 'intel' once Mesa lands and
# the GPU, not the CPU, is doing the rendering.
$(call soong_config_set,minigbm,platform,pc)
PRODUCT_PACKAGES += \
    android.hardware.graphics.allocator-service.minigbm \
    mapper.minigbm \

# gralloc0, for Mesa's YUV path only. Nothing in the Android framework loads
# this -- SurfaceFlinger and apps use mapper.minigbm (IMapper 5) above. Mesa
# does not, because we build it with -Dandroid-stub=true (tools/build-mesa.sh):
# that leaves dep_android_ui and dep_android_mapper4 as null_dep, so
# u_gralloc_imapper5_api.cpp and the gralloc4 backend are never compiled and
# u_gralloc falls all the way through CROS -> GRALLOC4 -> LIBDRM -> QCOM to the
# fallback backend. The fallback asks libhardware for a legacy gralloc0 module
# and describes YUV planes with its lock_ycbcr hook:
#     u_gralloc_fallback.c:181  hw_get_module(GRALLOC_HARDWARE_MODULE_ID, ...)
#     u_gralloc_fallback.c:187  else if (!gr->gralloc_module->lock_ycbcr)
#                                 "Gralloc doesn't support lock_ycbcr
#                                  (video buffers won't be supported)"
# hw_get_module SUCCEEDS without this package -- it finds the gralloc.default.so
# that base_vendor.mk installs -- and that stub has a NULL lock_ycbcr. So Mesa
# cannot describe an NV12 buffer, eglCreateImage refuses the camera's 1280x720
# preview (returning NULL with eglGetError() == EGL_SUCCESS, no diagnostic), and
# hwui aborts the app's RenderThread:
#     F libc: Fatal signal 6 (SIGABRT) in tid N (RenderThread), pid M
#            (android.camera2)
#     Abort message: 'frameworks/base/libs/hwui/AutoBackendTextureRelease.cpp
#                     Invalid GrBackendTexture. Width==1280, height==720'
#
# gralloc.minigbm, NOT gralloc.minigbm_intel. Both exist and both would load,
# but gralloc.minigbm links libgralloc.qcom -- the same library the allocator
# service and mapper.minigbm above link, and the only one that picks up
# aopc_cflags through the soong_config_variable("minigbm","platform") select.
# gralloc.minigbm_intel links a separate libminigbm_gralloc_intel, so its view
# of a buffer's layout would be built from a different backend set than the one
# that allocated it.
#
# ro.hardware.gralloc is what makes hw_get_module find it: the module filename
# is gralloc.minigbm.so, and hw_get_module tries gralloc.<ro.hardware.gralloc>,
# then gralloc.<ro.hardware> (= gralloc.aopc, absent), then gralloc.default.
# The library is opened by app processes in the sphal namespace, alongside Mesa
# itself; it needs no new sepolicy because cros_gralloc_driver.cc:122 tries
# render nodes before card nodes, and /dev/dri/renderD128 is already reachable
# from gpu_sphal_domain.
PRODUCT_PACKAGES += \
    gralloc.minigbm \

# gralloc.qcom is the SAME library under the vendor's name, and it is
# here for the ARMED packages only.  The armed view answers
# ro.hardware.gralloc=qcom (identity/identity.env), so an armed app opens
# gralloc.qcom.so -- and the file's name is in the app's own maps, where
# the anti-cheat looks.  The system's own value stays minigbm (the
# PRODUCT_VENDOR_PROPERTIES below), so every real x86 package and the
# port's own tooling keep the PC's name.  The two land together: a table
# that answers qcom without this module is a table that takes the armed
# apps' graphics away.
PRODUCT_PACKAGES += \
    gralloc.qcom \

PRODUCT_VENDOR_PROPERTIES += \
    ro.hardware.gralloc=minigbm

# Software rendering: SwiftShader (Vulkan) + ANGLE (GLES on top of Vulkan).
#
# SwiftShader alone is NOT enough. It provides Vulkan only, while SurfaceFlinger
# loads an OpenGL ES driver through libEGL and aborts without one:
#     Abort message: 'couldn't find an OpenGL ES implementation, make sure one
#     of persist.graphics.egl, ro.hardware.egl and ro.board.platform is set'
#     #03 libEGL.so (android::Loader::open(egl_connection_t*))
# ANGLE supplies the GLES implementation, backed by SwiftShader's Vulkan.
#
# This mirrors device/linaro/dragonboard/shared/graphics/swangle/device.mk,
# the in-tree reference for a software-only graphics stack. Mesa with native
# Intel/AMD drivers replaces this in roadmap phases 5-6 (docs/05-mesa-graphics.md).
PRODUCT_REQUIRES_INSECURE_EXECMEM_FOR_SWIFTSHADER := true

PRODUCT_PACKAGES += \
    libEGL_angle \
    libGLESv1_CM_angle \
    libGLESv2_angle \
    vulkan.nouveau \
    vulkan.intel \
    vulkan.amd \
    vulkan.adreno \

# vulkan.pastel is deliberately NOT installed.
#
# Pastel is SwiftShader's software Vulkan: a CPU rasterizer. Shipping it
# makes every app that probes Vulkan succeed and then render in software,
# on top of Houdini's ARM->x86 translation. Verified on hardware
# 2026-10-16: both Angry Birds 2 and Among Us mapped vulkan.pastel.so, and
# Angry Birds 2 never got past a black window at its VkQualityActivity.
# Nothing names it any more either: aopc_select_egl.sh emits an empty
# vendor.aopc.vulkan_hal for every render GPU that has no Vulkan driver, so
# ro.hardware.vulkan is empty rather than dangling. driver.cpp dlopens nothing
# and the app falls back to Mesa GLES on the real Intel/AMD GPU. Verified on
# hardware 2026-10-16: the Angry Birds 2 process maps libEGL_mesa.so,
# libGLESv2_mesa.so and libgallium_dri.so, with zero pastel/swiftshader hits.
#
# Consequence: a Vulkan-only app gets no Vulkan device. That is the trade --
# software Vulkan is slower than Mesa GLES for every title tested, and it
# also made the whole per-game drirc spoof inert, since drirc options only
# affect GL/GLES contexts. vulkan.nouveau stays for the NVIDIA GRUB entry,
# where NVK is real hardware.
#
# vulkan.intel (ANV) is installed for the same reason but on Intel: it is a
# real hardware Vulkan driver, so it can back zink (GL on top of Vulkan).
# aopc_select_egl.sh picks it for an i915 or xe render GPU:
#   ro.hardware.vulkan=intel -> ANV
#
# vulkan.amd (RADV) is the same thing for an AMD render GPU:
#   ro.hardware.vulkan=amd -> RADV
#
# It needs no LLVM. Mesa 26 compiles AMD shaders with its own ACO compiler
# (src/amd/compiler/), so the driver has no dependency on a guest LLVM and
# the vendor partition gains no second copy of one. It is 64-bit only, so
# there is no vulkan.amd.so for the 32-bit x86 ABI and the Soong module has
# no x86 variant.
#
# The port does NOT put the GLES path on top of any of these: Mesa's own
# driver is faster (measured on the live port, 25-60% on vertex-bound
# work), so the apps render through iris or radeonsi and a Vulkan game
# talks to the HAL directly.
#
# vulkan.adreno is the same ANV file under the name the DEVICE claims.
#
# The loader picks its driver by name and by nothing else, and inside an app
# the port's own HAL name is hidden (a property that only exists on the port
# is a fingerprint), so the loader asks for vulkan.adreno.so and finds
# nothing: the app has no Vulkan device and falls back to GLES. The alias
# changes the lookup and nothing else -- the game's own view of the device
# is still the phone's. See docs/codm/README.md.

# present_fence_not_reliable is required on virtio-gpu. Without it
# drm_hwcomposer returns BAD_DISPLAY from present and SurfaceFlinger fails
# every transaction, which aborts system_server's display thread:
#     E SurfaceFlinger: presentAndGetReleaseFences: present failed for
#       display N: BAD_DISPLAY (2)
#     E SurfaceFlinger: trackPendingFrame: Invalid present fence
#     F system_server: '[[BBQ] Sprite#N#0] acquireNextBufferLocked failed to
#       apply transaction. status=-2147483646'   (FAILED_TRANSACTION)
#
# Cuttlefish sets this for the same reason. An earlier revision of this file
# deliberately omitted it on the grounds that real i915/amdgpu present fences
# are reliable -- true, but irrelevant while the test platform is virtio-gpu.
# Re-evaluate when running on real hardware.
# ro.hardware.egl IS set here now, statically, and the runtime relay is no
# longer trusted to do it.
#
# It is the DEVICE's answer, and the device this image claims to be is a
# Qualcomm tablet: a real mobile device over USB says "adreno" for both ro.hardware.egl
# and ro.hardware.vulkan, and so does the port now.  A property that says
# "mesa" on a device that says "kalama" and "SM8550" is the port telling on
# itself, and the game's own native code reads it.
#
# The loader, on the other hand, needs the name of the driver that is ON the
# device, and that one is Mesa's.  So the two are different facts and they are
# two properties: vendor.aopc.egl_driver is the port's own driver name and it
# is the one the loader reads first (frameworks/native patch 0009, "the loaders
# answer with the port's own names").  The same split is on the Vulkan side,
# where vendor.aopc.vulkan_hal already existed and the loader now reads it
# first too (the same patch).
#
# The old arrangement had aopc_select_egl.sh publish vendor.aopc.gpu and
# init.aopc.rc translate it:
#
#     on property:vendor.aopc.gpu=mesa
#         setprop ro.hardware.egl mesa
#
# That rule is present on the device and it does not fire. Verified on the AMD
# workstation: amdgpu bound (0000:17:00.0 driver=amdgpu, card0 and renderD128
# both present), aopc-select-egl ran at early-init and exited 0, and
# ro.hardware.egl was still EMPTY -- so libEGL found no implementation and
# zygote aborted in a loop with no GUI.
#
# It is not a one-off. The same rc's vendor.aopc.boot=1 trigger never started the
# log services either, which cost five boot cycles of no evidence, and the file
# already documents an apexd.status=activated trigger failing identically.
# Property triggers in this vendor rc cannot be relied on; anything that must
# happen should be a build property or hang off a non-property trigger.
#
# Setting it statically is also simply correct now. Every branch of
# aopc_select_egl.sh resolves to mesa, Mesa carries softpipe so it produces a
# context even with no GPU driver bound, and the original reason for choosing at
# runtime -- iris needing LLVM -- was resolved by building mesa_clc on the host.
# aopc_select_egl.sh stays for its log line; ro.* can only be set once, so this
# wins and its setprop becomes a no-op.
# vendor.hwc.drm.device is deliberately NOT set, and that is what makes this
# image work on a machine with more than one GPU.
#
# It used to pin /dev/dri/card0. drm_hwcomposer only takes that path when the
# property is non-empty; left unset it falls back to the wildcard
# "/dev/dri/card%" and walks card0, card1, ... until stat() fails, opening each
# one (ResourceManager::Init, ResourceManager.cpp:55-81). Cards with no
# connectors contribute no displays and cost nothing, so enumeration is correct
# on every machine while a pinned index is correct only by luck.
#
# The luck runs out on hybrid laptops. On the ZBook Firefly G11 the Intel iGPU
# is 8086:7dd5 class 030000 and owns the eDP panel, while the NVIDIA GA107 is
# 10de:25bb class 030200 -- a "3D controller" with no display outputs at all.
# Whichever of those enumerates as card0 depends on probe order, and pinning the
# wrong one is a black screen with nothing in the log to explain it.
#
# It also means adding a GPU family needs no change here: the kernel driver
# binds, a DRM node appears, and hwcomposer finds it.
# Force Mesa's legacy nouveau-GL path instead of zink.
#
# loader.c:164 sets prefer_zink for any NVIDIA chipset >= 0x160, which is every
# NVIDIA part this project has touched (0x172, 0x177, 0x19x). This build has no
# zink and no NVK, so pipe_zink_create_screen is a DRM_DRIVER_DESCRIPTOR_STUB:
# it returns NULL and EGL falls back to kms_swrast SOFTWARE rendering, silently.
# Nothing announces it -- `dumpsys SurfaceFlinger | grep GLES` is the only place
# it shows.
#
# NOUVEAU_USE_ZINK reaches Android through os_get_android_option(), which
# lowercases the name, maps _ to ., prefixes "mesa." and tries "debug.",
# "vendor." and bare in that order (os_misc.c:180-193) -- hence this spelling.
#
# Honoured only below chipset 0x1a0: loader.c:167 sets require_zink for
# Blackwell and later, where nouveau GL does not exist and this is ignored with
# a warning. The proper fix for those is to build zink + NVK, both of which are
# already in the tree (src/gallium/drivers/zink, src/nouveau/vulkan).
#
# ro.vendor.hwc.use_overlay_planes=0 was here for a black-frame-flicker theory
# that the log then refuted outright. Measured on the HP laptop, over a boot
# that flickered throughout:
#
#     Failed to commit pset / Composite failed  ->    0
#     CPU pipe FIFO underrun                    ->    0
#     nouveau errored - disabling channel       ->  152
#
# Absent, not rare -- the atomic-commit path was clean the whole time. The real
# cause was a SIGSEGV in Mesa's pushbuf error handler taking SystemUI down 74
# times a boot. With its rationale gone the property is removed: it costs power
# and performance, and it pushes composition onto a GPU that is faulting.
#
# present_fence_not_reliable is now set at boot by aopc_select_egl.sh, true only
# for virtio-gpu (which needs it -- see the BAD_DISPLAY note above) and false
# for real KMS drivers, whose present fence is accurate. It was unconditionally
# true here, which forced SurfaceFlinger to drop present-fence feedback on real
# hardware; the two-layer transparent-launcher desktop is the surface that
# exposed it. See init.aopc.rc.
# vendor.mesa.nouveau.use.zink is NO LONGER FORCED to 0, and ro.hardware.vulkan
# is no longer a build property. Both changes exist for the same reason.
#
# loader.c:152-166 sets prefer_zink for any nouveau chipset >= 0x160 -- "Enable
# Zink by default on Turing and later GPUs". The HP laptop's GA107 reports
# 0x177, so pinning use.zink=0 ran Ampere on nouveau GL, the driver Mesa itself
# steers away from on that generation. Measured result: GSP raises type:69
# engine exceptions under ordinary HWUI drawing, the channel is killed, and once
# enough have died eglCreateContext returns EGL_BAD_ALLOC and apps stop
# launching. Leaving the property unset lets Mesa pick zink on Turing+ and keep
# nouveau GL on older cards, which is what upstream intends.
#
# zink needs a Vulkan driver, so NVK ships as vulkan.nouveau (see Android.bp).
# It must NOT load on Intel or AMD -- it would open, enumerate no devices, and
# the loader would never fall through to SwiftShader -- and driver.cpp:140-143
# picks the HAL purely by name from ro.hardware.vulkan. That has to vary per
# machine in a single image, and domain.te:851 is a NEVERALLOW:
#
#     neverallow { domain -init -vendor_init } exported_default_prop:property_service set;
#
# so aopc_select_egl.sh (vendor_shell) can never set it, whatever policy we write.
# init.aopc.rc sets it at early-init from the script's decision, which is NVK only
# when the render GPU is nouveau.
# Force the built-in panel desktop-first, so apps open in freeform windows
# instead of fullscreen. A newer AOSP added DesktopDisplayModeController
# (desktopmode/desktopfirst/), which -- when ENABLE_DISPLAY_WINDOWING_MODE_SWITCHING
# is on -- overrides the display's windowing mode from DeviceStateManager
# form-factor detection. A DIY PC has no foldable/laptop device states, so it is
# judged touch-first and the controller stamps FULLSCREEN over the FREEFORM that
# display_settings.xml sets, and every app opens fullscreen. This debug prop is
# the controller's own escape hatch (DesktopDisplayModeController.kt:79):
# canDesktopFirstModeBeEnabledOnDefaultDisplay() returns true unconditionally,
# so the target stays desktop-first. Inert (and harmless) if the switching flag
# is off, since the static FREEFORM already applies; wins if it is on.
PRODUCT_VENDOR_PROPERTIES += \
    persist.wm.debug.force_desktop_first_on_default_display_for_testing=true

PRODUCT_VENDOR_PROPERTIES += \
    ro.hardware.egl=adreno \
    vendor.aopc.egl_driver=mesa \
    ro.hardware.vulkan=adreno \
    debug.hwui.renderer=skiagl \
    ro.surface_flinger.use_content_detection_for_refresh_rate=false \
    ro.surface_flinger.set_idle_timer_ms=0

# The keyguard stays enabled. It used to be disabled here, which
# LockSettingsStorage turns into a persistent `lockscreen.disabled=1` in
# locksettings.db at first boot -- so the drawer's lock button had nothing to
# show and only blanked the display. aopc_seed.sh clears that stale flag on
# devices provisioned with the old image.

# ro.opengles.version is NOT set here. It is set by init at early-init instead
# (init.aopc.rc), and it has to be init that owns it:
#
#   * ro.* properties are write-once. init's PropertySet() refuses to overwrite one
#     that already exists ("Read-only property was already set"), and /system/build.prop
#     is loaded before any rc file is parsed -- so a value here would freeze the
#     property at whatever build.prop says and init's set would fail.
#   * The value has to be in place before system_server starts: PackageManagerService
#     reads it once in getSystemAvailableFeatures() (reqGlEsVersion) and
#     ActivityTaskManagerService caches it in GL_ES_VERSION. Play Store filters its
#     catalogue by reqGlEsVersion, so a device that advertises 3.0 is never offered
#     the games that need 3.2.
#
# 196610 = 0x30002 = GLES 3.2. The driver is already there: SurfaceFlinger reports
# "OpenGL ES 3.2 Mesa 26.2.5" on this hardware. Only the advertised version lagged.
PRODUCT_SYSTEM_PROPERTIES += \
    ro.sf.lcd_density=160 \
    ro.sf.lcd_width=1920 \
    ro.sf.lcd_height=1080

# ro.sf.lcd_width/height pin the LOGICAL display size to 1920x1080 regardless of what DRM
# negotiates. This is the permanent fix for the guest never being the resolution we ask for:
# measured across boots, DRM settled on 640x480, then 1357x928, then 1920x1080. The two
# mechanisms meant to control it are both only advisory --
#   * -device virtio-vga-gl,xres=,yres= writes an EDID *preferred* mode; the script's own
#     comment says "nothing on this guest acts on it", and the guest did not.
#   * video=Virtual-1:1920x1080 on the kernel cmdline is a preferred-mode hint too, and it
#     silently matches nothing when the connector is named differently.
# SurfaceFlinger's lcd_width/lcd_height override the physical mode for layout purposes, so the
# desktop lays out as a 1920x1080 screen every time. Density stays 160 (1dp = 1px) so the UI
# fills that space instead of being scaled.
#
# Host auto-detection is deliberately NOT used: this machine has no xdpyinfo, xrandr or
# wlr-randr, so detect_host_screen() always failed and the old "95% of the host screen" path
# was never actually the source of the numbers seen -- DRM was.

# Density is 160 (mdpi) and the logical display is pinned to 1920x1080 (the
# ro.sf.lcd_* properties above), so the device is 1920x1080 dp and its smallest
# width is 1080dp: it is a large-screen device, well above the sw600dp
# threshold, and Launcher3 uses the desktop layout with its 6x5 grid. Measured
# on the device: ro.sf.lcd_density=160, ro.sf.lcd_width=1920,
# ro.sf.lcd_height=1080.
#
# This used to be the other way round, and the reason for it is gone. The
# density was 240 during bring-up so that the panel reported sw533dp and
# Launcher3 stayed on the phone layout: at 160 dpi it reported sw800dp, which
# switched Launcher3 to its own taskbar UI, and that path NPEs here --
#     java.lang.NullPointerException: Attempt to read from field
#       'CueBarController ...'
#       at TaskbarNavButtonController.onRecentsButtonLayoutChanged
#       at NavbarButtonsViewController.onBubbleBarLocationUpdated
#       at BubbleBarController.updateBubbleBarLocationInternal
# -- crash-looping the launcher so the home screen never appeared.
#
# The port's own taskbar is the one on screen now, and Launcher3's is not
# there, so that crash is not what the launcher does any more. The NPE is
# still worth fixing upstream, but it is not what stands between this device
# and the desktop layout.
#
# Note that ro.sf.lcd_width and ro.sf.lcd_height are read by nothing in the
# tree: the logical size comes from the density and the display's own mode.
# They are kept because SurfaceFlinger's lcd_width/lcd_height override the
# physical mode for layout purposes -- see the comment above.

# Disable StrictMode during bring-up.
#
# StrictMode is on in userdebug builds and fires constantly on a slow VM
# (main-thread disk I/O). Each violation is written to DropBox -- but
# DropBoxManagerService only starts partway through startOtherServices, so
# every early violation fails and logs a WTF with a full stack trace:
#     StrictMode: No activity manager; failed to Dropbox violation
#     E SystemServiceRegistry: No service published for: dropbox
#         at android.app.ContextImpl.getSystemService(...)   [+ full stack]
#
# That produced 107k of ~200k logcat lines in one boot, and the logging itself
# blocks system_server's main thread long enough for the watchdog to kill it:
#     Watchdog: *** WATCHDOG KILLING SYSTEM PROCESS:
#               Blocked in handler on main thread (main) for 67s
# The stack shows ordinary ULocale/Configuration/Resources work -- no deadlock,
# just starvation.
#
# Re-enable (drop this) once the platform is fast enough and the boot is clean;
# StrictMode is genuinely useful. See StrictMode.DISABLE_PROPERTY.
# PRODUCT_SYSTEM_PROPERTIES: PRODUCT_PROPERTY_OVERRIDES lands in
# vendor/build.prop on this product, so vendor_init applies it, and
# persist.sys.* is system_prop which vendor_init may not set.
PRODUCT_SYSTEM_PROPERTIES += \
    persist.sys.strictmode.disable=true

# --- Desktop-mode window sizes ----------------------------------------------
# The landscape desktop window and the portrait one are the same height, so a
# phone-shaped app in a portrait window is only narrower than a landscape one
# and never taller (DesktopModeBoundsCalculator's portrait path).
#
# 84% is what the port has been running with, set by hand on the live device.
# It is shipped here so a fresh device comes up the same size, and so the two
# scales cannot drift apart.
#
# The landscape scale is a persist.wm.debug.* property: it is the only knob the
# framework has for it, and a product that ships a value for it has to ship it
# under that name. The portrait scale is the port's own property.
PRODUCT_SYSTEM_PROPERTIES += \
    persist.wm.debug.desktop_mode_initial_bounds_scale=84 \
    persist.aopc.portrait.height_scale=84

PRODUCT_COPY_FILES += \
    frameworks/native/data/etc/android.hardware.opengles.aep.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.opengles.aep.xml \
    frameworks/native/data/etc/android.hardware.vulkan.compute-0.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.vulkan.compute.xml \
    frameworks/native/data/etc/android.hardware.vulkan.level-1.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.vulkan.level.xml \
    frameworks/native/data/etc/android.hardware.vulkan.version-1_1.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.vulkan.version.xml

# --- Declared features -----------------------------------------------------
# app_widgets is required by Launcher3. AppWidgetManager.getInstance() returns
# null when the feature is absent, and the launcher dereferences it during
# construction, so it crash-loops and the home screen never appears:
#     java.lang.NullPointerException: Attempt to invoke virtual method
#       'java.util.List android.appwidget.AppWidgetManager...'
#       at CustomWidgetManager.getAndAddInfo(CustomWidgetManager.java:182)
#       at CustomWidgetManager.<init>(CustomWidgetManager.java:88)
#
# Declared individually rather than via handheld_core_hardware.xml: that file
# also asserts bluetooth, microphone, compass, accelerometer, location and
# android.hardware.camera -- the last meaning a built-in sensor, which is still
# not true here even with the external camera HAL below (that declares
# camera.external, a different and accurate claim). Declaring a feature that is
# absent is worse than omitting it -- apps then call into it and fail. Add
# entries here as the corresponding HALs land (docs/14-hals.md).
PRODUCT_COPY_FILES += \
    frameworks/native/data/etc/android.software.app_widgets.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.software.app_widgets.xml

# --- The touch screen --------------------------------------------------------
# The port carries a touch screen of its own (patches/.../0047): a uinput
# device, a real device in the reader, associated with the built-in display,
# reporting SOURCE_TOUCHSCREEN. It is in dumpsys input, and an app that walks
# the device list finds it.
#
# The display still said "-touch" without this. Configuration.touchscreen is
# TOUCHSCREEN_NOTOUCH on every display until the system declares the feature:
# DisplayContent.computeScreenConfiguration() sets TOUCHSCREEN_FINGER only
# when WindowManagerService.mIsTouchDevice is true, and mIsTouchDevice is
# PackageManager.FEATURE_TOUCHSCREEN -- a feature, read from the permissions
# XMLs of the partitions, not from the input devices. So the device existed
# and the display did not know about it.
#
# The file is the one a real phone ships: it declares touchscreen,
# touchscreen.multitouch, touchscreen.multitouch.distinct,
# touchscreen.multitouch.jazzhand and faketouch, and a real phone
# measured on 2026-12-05 answers pm list features with exactly those five.
#
# faketouch is in there, and it is not optional:
# WindowManagerService.isTouchOrFaketouchDevice() throws
# IllegalStateException("touchscreen supported device must report faketouch.")
# on a device that claims a touch screen without one -- and a real phone
# declares it as well.
#
# jazzhand is the claim of five simultaneous fingers. The uinput device sets
# up ABS_MT_SLOT and ABS_MT_TRACKING_ID with a slot per pointer (16 of
# them), so five fingers fit, and the key mapper can inject fifteen
# pointers.
PRODUCT_COPY_FILES += \
    frameworks/native/data/etc/android.hardware.touchscreen.multitouch.jazzhand.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.touchscreen.multitouch.jazzhand.xml

# --- Rotation ----------------------------------------------------------------
# RotationPolicy.isRotationSupported() requires both features; without them
# the Rotate tile stays disabled, even when accelerometer_rotation is set and
# the sensor HAL reports real orientation.
PRODUCT_COPY_FILES += \
    frameworks/native/data/etc/android.hardware.screen.portrait.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.screen.portrait.xml \
    frameworks/native/data/etc/android.hardware.screen.landscape.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.screen.landscape.xml

# --- Default runtime-permission grants ---------------------------------------
# Preinstalled user apps start with their dangerous permissions granted
# (notifications, media/storage reads) instead of prompting on first launch.
# The OS-gated toggles (all-files access, install-unknown-apps) cannot be
# pre-granted by any image mechanism; see the XML header.
PRODUCT_COPY_FILES += \
    device/aopc/aopc/permissions/aopc-default-permissions.xml:$(TARGET_COPY_OUT_SYSTEM)/etc/default-permissions/aopc-default-permissions.xml

# The Setup Wizard's privileged-permission allowlist entry: WRITE_SECURE_SETTINGS
# (the device name, the provisioning bits, the IME subtype), CHANGE_CONFIGURATION
# (the system locale), SET_TIME_ZONE (the timezone) and MODIFY_DAY_NIGHT_MODE (the
# theme) are privileged -- the platform certificate is the signature half, and the
# allowlist is the privileged half. The port enforces the allowlist
# (ro.control_privapp_permissions=enforce), so a privileged permission that is
# not on this list is NOT granted to the wizard.
PRODUCT_COPY_FILES += \
    device/aopc/aopc/permissions/privapp-permissions-com.aopc.setupwizard.xml:$(TARGET_COPY_OUT_SYSTEM)/etc/permissions/privapp-permissions-com.aopc.setupwizard.xml

# --- WiFi / Bluetooth firmware ---------------------------------------------
# AOSP ships these itself in external/linux-firmware; they just have to be
# asked for. Staging blobs from the host's linux-firmware by hand was the wrong
# instinct -- it duplicated what Soong already installs and collided with it:
#     error: overriding commands for target
#            .../vendor/firmware/iwlwifi-QuZ-a0-hr-b0-77.ucode
#
# Each module installs to intel/iwlwifi/ AND creates the flat symlink the
# driver actually requests -- iwlwifi builds a bare name with no directory
# part, while btintel asks for "intel/ibt-...". ueventd already searches
# /vendor/firmware.
#
# This is the Intel set, since the bring-up machine is an Intel laptop:
#   QuZ  AX201 / 9560      so-a0-gf-a0  AX210 / AX211
#   gl   BE200             sc-a0-wh-b0  BE201 / BE202
# Add more from external/linux-firmware/ if a machine turns up with something
# else; the list is deliberately narrow rather than all 249 MB of iwlwifi.
PRODUCT_PACKAGES += \
    linux_firmware_iwlwifi-QuZ-a0-hr-b0-77 \
    linux_firmware_iwlwifi-so-a0-gf-a0-89 \
    linux_firmware_iwlwifi-so-a0-gf-a0-pnvm \
    linux_firmware_iwlwifi-gl-c0-fm-c0-101 \
    linux_firmware_iwlwifi-gl-c0-fm-c0-c101 \
    linux_firmware_iwlwifi-gl-c0-fm-c0-pnvm \
    linux_firmware_iwlwifi-sc-a0-wh-b0-c101 \
    linux_firmware_iwlwifi-sc-a0-wh-b0-c102 \
    linux_firmware_btusb-ibt_ax201 \
    linux_firmware_btusb-ibt_ax211 \
    linux_firmware_btusb-ibt_be200 \
    linux_firmware_btpci-ibt_be211

# MediaTek and Realtek, because the Intel-only list above is why the AMD laptop
# had no Bluetooth. Its radio is an MT7922 (mt7921e drives the WiFi half), and
# btusb asked for a file nothing installed:
#
#     bluetooth hci0: Direct firmware load for
#         mediatek/BT_RAM_CODE_MT7922_1_1_hdr.bin failed with error -2
#     Bluetooth: hci0: Failed to set up firmware (-2)
#
# THE INITRD DOES NOT COVER THIS, and that is the part worth remembering. The
# gpufw.img second initramfs unpacks at / and carries the whole mediatek/ tree
# including this exact blob -- but that filesystem only exists during early
# boot. This device boots system-as-root: / is an ext4 partition (it has a
# lost+found), and after the switch there is no /lib at all:
#
#     $ ls /lib
#     ls: /lib: No such file or directory
#
# So a driver that probes at boot gets its firmware from the initrd -- amdgpu
# and mt7921e both do, which is why the GPU and WiFi work -- and anything that
# asks LATER gets nothing. Bluetooth is enabled by the user after boot, so it
# is always in the second category. /vendor/firmware is the path that survives,
# and it is what ueventd searches.
PRODUCT_PACKAGES += \
    linux_firmware_mt7921 \
    linux_firmware_mt7921-bt \
    linux_firmware_mt7922 \
    linux_firmware_mt7922-bt \
    linux_firmware_mt7925 \
    linux_firmware_mt7925-bt \
    linux_firmware_rtw88-rtw8822c \
    linux_firmware_btusb-r8822cu \
    linux_firmware_btusb-rtl8761bu_config

# --- WiFi firmware: Intel "ma" family --------------------------------------
# The bring-up laptop's card is 8086:7e40, which iwlwifi claims through
# iwl_ma_mac_cfg (pcie/drv.c) -- the "ma" family, Meteor Lake CNVi. AOSP's
# external/linux-firmware has QuZ, so, gl and sc but NOT ma, so the driver
# probed, found no firmware and never bound: the PCI device showed up with an
# empty driver= and there was no wlan interface at all.
#
# All three RF variants are shipped (gf, gf4, hr) across API versions 83-89,
# 14 MB in total, because which one a given card needs depends on its RF module
# and that is not knowable from here. Flat in /vendor/firmware/: iwlwifi builds
# a bare filename with no directory part.
#
# The same directory carries the Wi-Fi 7 FM (BE200/BE201/BE202) core-107 ucode
# and the BZ PNVM. AOSP's gl modules only go up to c101, while kernel 7.3.11
# asks FM cards for core 102-107 and picks c107 first; AOSP's gl PNVM module
# already matches upstream, so only the missing BZ/GL files live here.
PRODUCT_COPY_FILES += \
    $(foreach f,$(wildcard device/aopc/aopc/firmware/iwlwifi/*), \
        $(f):$(TARGET_COPY_OUT_VENDOR)/firmware/$(notdir $(f)))

# --- Bluetooth firmware: Intel "0180" bootloader variant --------------------
# Same story as the iwlwifi "ma" family above, and found the same way -- from
# the kernel log rather than by guessing:
#     Bluetooth: hci0: Failed to load Intel firmware file
#                intel/ibt-0180-0041.sfi (-2)
#
# AOSP's external/linux-firmware/btusb-ibt_ax211/ ships ibt-0040-0041.{sfi,ddc}
# and nothing else, but this AX211 reports a different bootloader variant and
# so asks for ibt-0180-*. btintel builds the name from the hardware's own
# variant/revision, so the 0040 files are never even considered -- the
# controller stays down and hci0 never finishes coming up, which is why the
# Bluetooth stack sat forever on "Waiting for service ...IBluetoothHci/default".
#
# Taken from the host's linux-firmware. The .ddc is byte-identical to the 0040
# one (upstream ships ibt-0180-0041.ddc as a symlink to ibt-0040-0041.ddc), but
# it is stored here under its real name because request_firmware() does not
# follow anything -- it asks for exactly this filename.
#
# These keep the intel/ directory prefix, unlike the iwlwifi blobs: btintel
# builds "intel/ibt-..." while iwlwifi builds a bare filename.
PRODUCT_COPY_FILES += \
    $(foreach f,$(wildcard device/aopc/aopc/firmware/intel/*), \
        $(f):$(TARGET_COPY_OUT_VENDOR)/firmware/intel/$(notdir $(f)))

# --- Audio firmware: SOF ---------------------------------------------------
# See config/aopc.fragment for why this machine needs SOF at all rather
# than legacy HDA codec probing.
#
# The paths matter and are NOT the ones the host filesystem suggests. The
# driver builds them out of the platform descriptor (sound/soc/sof/intel/
# pci-mtl.c, pci-tgl.c):
#     .default_fw_path   [SOF_IPC_TYPE_3] = "intel/sof"
#                        [SOF_IPC_TYPE_4] = "intel/sof-ipc4/<platform>"
#     .default_tplg_path [SOF_IPC_TYPE_3] = "intel/sof-tplg"
#                        [SOF_IPC_TYPE_4] = "intel/sof-ipc4-tplg"
# On a distro, /lib/firmware/intel/sof-ace-tplg is a directory of symlinks
# pointing into sof-ipc4-tplg; copying from the name that shows up first would
# have shipped the topologies to a directory the driver never looks in.
#
# EVERY platform's firmware and EVERY topology are shipped, not one
# platform's. The platform is chosen at runtime from the PCI ID and the
# ACPI tables, and this port has now met three machines -- Meteor Lake
# (8086:7e28), Tiger Lake-LP (8086:a0c8) and Raptor Lake (8086:51c8) --
# so a set built for one of them is a set that is wrong on the next. The
# firmware of each generation is a different blob: the DSP will not run
# another generation's image, and the file name is what selects it.
#
# The blobs come from the pinned sof-bin release, not from the host's
# linux-firmware: the release carries the SIGNED images a retail DSP
# accepts, and tools/fetch-sof-firmware.sh records every file's sha256 in
# tools/sof-firmware.sha256, so a blob that is not the pinned one is not
# written. The device tree keeps them plain (no symlinks, no compression),
# because ueventd's firmware fallback serves the bare name only.
#
# The topology filename comes from the MACHINE driver, not the platform: a
# machine whose codec sits on the HDA link ("hda codecs found, mask 5")
# gets the generic HDA machine driver, and it asks for
# sof-hda-generic-*.tplg -- a name with no platform in it anywhere. Since
# the machine driver is itself chosen at runtime from ACPI/NHLT, the only
# way to be sure the right topology is present is to ship them all.
PRODUCT_COPY_FILES += \
    $(foreach d,$(wildcard device/aopc/aopc/firmware/sof-ipc4/*), \
        $(foreach f,$(wildcard $(d)/*), \
            $(f):$(TARGET_COPY_OUT_VENDOR)/firmware/intel/sof-ipc4/$(notdir $(d))/$(notdir $(f)))) \
    $(foreach f,$(wildcard device/aopc/aopc/firmware/sof-ipc4-tplg/*), \
        $(f):$(TARGET_COPY_OUT_VENDOR)/firmware/intel/sof-ipc4-tplg/$(notdir $(f)))

# --- Audio firmware: SOF IPC3 (Tiger Lake, Alder Lake, Raptor Lake) --------
# The set above is IPC4 (Meteor Lake and newer). The IPC3 platforms -- the
# ones the driver binds as sof-audio-pci-intel-tgl -- ask for a different
# pair of paths:
#     .default_fw_path   [SOF_IPC_TYPE_3] = "intel/sof"
#     .default_tplg_path [SOF_IPC_TYPE_3] = "intel/sof-tplg"
#     .default_fw_filename                = "sof-rpl.ri" (per platform)
# and the file name is what selects the generation, so all of them ship:
# sof-tgl.ri, sof-tgl-h.ri, sof-adl.ri, sof-adl-s.ri, sof-rpl.ri and
# sof-rpl-s.ri.
#
# Getting this wrong is what left the port silent for months. The live
# hardware is a ThinkPad with a Raptor Lake CPU, and the port shipped only
# Tiger Lake's blob, so the probe found no file at all and registered no
# card -- the AIDL HAL stream went to state ERROR and the machine had no
# sound:
#     ueventd: firmware: loading 'intel/sof/sof-rpl.ri'
#     sof-audio-pci-intel-tgl 0000:00:1f.3: SOF firmware and/or topology
#                              file not found.
#     sof-audio-pci-intel-tgl 0000:00:1f.3: error: sof_probe_work failed
#                              err: -110
# -110 is ETIMEDOUT: the request went to the userspace helper, which had
# no file to serve, and the firmware loader's fallback timer ran out. The
# only card on the machine was the ThinkPad's own EC console card, and
# /proc/asound/cards showed nothing else.
PRODUCT_COPY_FILES += \
    $(foreach f,$(wildcard device/aopc/aopc/firmware/sof/*), \
        $(f):$(TARGET_COPY_OUT_VENDOR)/firmware/intel/sof/$(notdir $(f))) \
    $(foreach f,$(wildcard device/aopc/aopc/firmware/sof-tplg/*), \
        $(f):$(TARGET_COPY_OUT_VENDOR)/firmware/intel/sof-tplg/$(notdir $(f)))

# --- WiFi: supplicant + wificond, no vendor HAL ----------------------------
# See BoardConfig.mk for why there is no android.hardware.wifi vendor HAL and
# why that is a supported configuration rather than a missing piece.
#
# wpa_supplicant is 'proprietary: true' so it installs to /vendor/bin/hw/, and
# it carries its own VINTF fragment via vintf_fragment_modules -- so unlike the
# external camera provider it must NOT also be listed in manifest.xml.
#
# wificond comes from base_system_ext.mk already; it is repeated here because
# that inclusion is conditional on the RELEASE_DISABLE_WIFICOND build flag and
# WiFi does not work without it -- wificond is what actually drives scans and
# carries the softap/scan interface the framework talks to.
PRODUCT_PACKAGES += \
    wpa_supplicant \
    wificond \
    aopc_wpa_supplicant_conf

# wpa_supplicant refuses to create a STA interface without a config file:
#     E wpa_supplicant: Conf file does not exist:
#                       /data/vendor/wifi/wpa/wpa_supplicant.conf
#     E WifiNative: Failed to setup iface in supplicant on Iface:{Name=wlan0..}
# It does NOT have to be seeded into /data by hand. supplicant.cpp's
# ensureConfigFileExists() falls back, in order, to /data/misc/wifi (legacy),
# then resolveVendorConfPath("/etc/wifi/wpa_supplicant.conf") -- which for a
# /vendor binary is /vendor/etc/wifi/wpa_supplicant.conf -- and copies whatever
# it finds into /data/vendor/wifi/wpa/. So shipping the template at that vendor
# path is enough, and the copy survives factory reset correctly.
#
# aopc_wpa_supplicant_conf is defined in Android.bp and installs the stock
# generated template under the real name. It is NOT called
# 'wpa_supplicant.conf': four vendor trees in AOSP already define a module by
# that exact name (bcmdhd, synadhd, and both qcwcn variants).

# The framework only starts WifiService when this feature is present; without
# it WifiManager is null and every caller NPEs. Those NPEs were exactly the two
# com.android.settings crashes left after the kernel-side WiFi work landed.
PRODUCT_COPY_FILES += \
    frameworks/native/data/etc/android.hardware.wifi.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.wifi.xml

# Not declared: android.hardware.wifi.direct (p2p), .aware (NAN), .rtt and
# .passpoint. p2p needs a P2P interface the no-vendor-HAL path will not create,
# and aware/rtt are vendor-HAL-only. Declaring a feature that is absent is
# worse than omitting it -- apps call into it and fail.

# --- Bluetooth -------------------------------------------------------------
# The stock AIDL HAL works unmodified on this hardware, which is not obvious:
# android.hardware.bluetooth-service.default is usually described as the
# rootcanal/UART emulator HAL, but BluetoothHci::initialize tries
# NetBluetoothMgmt::openHci() FIRST -- a real AF_BLUETOOTH/HCI_CHANNEL_USER
# socket bound to a kernel hci index via the Linux mgmt API -- and only falls
# back to the vendor.ser.bt-uart serial path when no hci device exists. Our
# btusb-bound Intel controller shows up as hci0, so the first path takes it.
#
# The HAL ships its own vintf fragment (bluetooth-service-default.xml), so
# again no manifest.xml entry.
PRODUCT_PACKAGES += \
    android.hardware.bluetooth-service.default

# Both features: android.hardware.bluetooth gates BluetoothAdapter itself and
# bluetooth_le gates the BLE APIs. The AX211 is a combo card and the kernel
# brings up both, and BluetoothAdapter being null is what the remaining
# com.android.settings crash was calling
# isLeAudioBroadcastSourceSupported() on.
PRODUCT_COPY_FILES += \
    frameworks/native/data/etc/android.hardware.bluetooth.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.bluetooth.xml \
    frameworks/native/data/etc/android.hardware.bluetooth_le.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.bluetooth_le.xml

# --- Home app -------------------------------------------------------------
# Stock AOSP launcher. Launcher3QuickStep is inherited via the port's
# own system_ext fragment, but the default `m` target set does not build it,
# so it has to be requested explicitly -- without this line there is no home
# app at all. Its source is present with local patches in
# packages/apps/Launcher3 (see patches/android/packages/apps/Launcher3/).
# (pclauncher removed 2026-10-09: superseded by aopc-ui, which ships as a
# SystemUI overlay plugin below rather than a standalone home app.)
PRODUCT_PACKAGES += \
    Launcher3QuickStep

# AOPCUI SystemUI overlay plugin (staged by tools/stage-aopcui.sh).
$(call inherit-product, vendor/aopc/aopcui/aopc-ui.mk)

# The macOS-style wallpaper widgets (staged by tools/stage-aopcwidgets.sh).
$(call inherit-product, vendor/aopc/aopcwidgets/aopc-widgets.mk)

# The port's own wallpapers for the AOSP wallpaper picker (staged by
# tools/stage-aopcwallpapers.sh). The picker reads them out of this app's
# resources, which is why it is an app and not a file in the vendor partition.
$(call inherit-product, vendor/aopc/aopcwallpapers/aopc-wallpapers.mk)

# The AOPC Help app: the operating system's own guide, in the operating system
# (staged by tools/stage-aopchelp.sh). It is an ordinary system app: it asks for no
# permission and needs no allowlist entry, because every page it shows is text that
# travels inside the APK.
$(call inherit-product, vendor/aopc/aopchelp/aopc-help.mk)

# The Setup Wizard: the port's own first-boot flow (staged by
# tools/stage-aopcsetupwizard.sh). It is a privileged system app: it is the HOME
# activity while it is pending, so the framework launches it at systemReady and
# the lock screen stays down while the device is unprovisioned.
$(call inherit-product, vendor/aopc/aopcsetupwizard/aopc-setupwizard.mk)

# The AOPC Build Tester: the port's own instrument (staged by
# tools/stage-aopcbuildtester.sh). It is preload data, not a system app: it is an
# arm64 APK with an arm64 native library, and it has to run in the GUEST, through
# the translator, because that is the process a game runs in. The product is
# x86_64, so a system app would be installed for the wrong ABI; the preload
# directory carries the APK byte-identically and aopc_preload.sh installs it as a
# user app on first boot.
$(call inherit-product, vendor/aopc/aopcbuildtester/aopc-build-tester.mk)

# The launcher's permissions are pre-granted, so nothing it needs is behind a
# dialog on a fresh install. Two mechanisms, because one cannot cover both
# halves of what it declares:
#
#   - SYSTEM_ALERT_WINDOW, PACKAGE_USAGE_STATS, BIND_APPWIDGET, REBOOT and
#     SHUTDOWN all carry the `signature` flag, so the platform certificate
#     grants the set. aopc-ui rides inside the platform-signed SystemUI
#     process itself (android_library, see aopc-ui.mk), so no separate
#     certificate or privapp allowlist is needed for the shell UI.
#     (`privileged: true` plus a privapp allowlist would not suffice:
#     SYSTEM_ALERT_WINDOW has no `privileged` flag.)
#
#   - POST_NOTIFICATIONS is `dangerous`, which no signature reaches. It is
# PcLauncher's pre-granted-permissions XML is removed with it. Launcher3 needs no
# equivalent: it is a stock AOSP app on a userdebug build and PackageManager
# grants it nothing by default, which is the correct AOSP behaviour. The
# SYSTEM_ALERT_WINDOW and home-app privileges allowlist that the removed app
# needed are exactly the part being dropped.

# --- Desktop windowing -----------------------------------------------------
# This is a PC: keyboard, mouse, 2560x1600. AOSP defaults every desktop switch
# off because the reference devices are phones, so they have to be turned on
# explicitly here.
#
# Four parts, and all four are needed -- any one alone does nothing:
#   1. the framework config booleans, in overlay/ (config_isDesktopModeSupported
#      and friends);
#   2. android.software.freeform_window_management, without which the window
#      manager will not put a task in freeform at all;
#   3. window_extensions, via large_screen_common.mk, which is what activity
#      embedding and the large-screen settings layout key off;
#   4. android.software.activities_on_secondary_displays, without which nothing
#      is ever placed on a second monitor -- see below.
DEVICE_PACKAGE_OVERLAYS += device/aopc/aopc/overlay

# WM Shell Desktop Mode 2.0
PRODUCT_VENDOR_PROPERTIES += \
    persist.wm.debug.desktop_mode_2=true \
    persist.wm.debug.caption_on_shell=true \
    persist.wm.debug.desktop_use_window_decorations=true \
    persist.sys.enable_desktop_mode_wallpaper=true

# Put the built-in panel in WINDOWING_MODE_FREEFORM. Without this desktop mode
# is available but never entered -- see the file's own comment.
PRODUCT_COPY_FILES += \
    device/aopc/aopc/display_settings.xml:$(TARGET_COPY_OUT_VENDOR)/etc/display_settings.xml

PRODUCT_COPY_FILES += \
    frameworks/native/data/etc/android.software.freeform_window_management.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.software.freeform_window_management.xml

# A second monitor gets a desktop only if this feature is declared.
#
# ActivityTaskManagerService derives mSupportsMultiDisplay from
# FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS (ActivityTaskManagerService.java:943)
# and three places refuse a non-default display when it is false:
# RootWindowContainer.shouldPlaceSecondaryHomeOnDisplayArea (no home on it),
# ActivityTaskSupervisor and LaunchParamsUtil (no app launch onto it). None of
# them log anything.
#
# What that looked like on the HP laptop with an HP 527pq on HDMI-A-1: every
# other layer had done its part -- drm_hwcomposer bound the connector,
# DisplayManager enabled display 2 extended, SystemUI put a status bar on it,
# WM Shell created freeform desk roots for it, the cursor crossed to it -- and
# `Set shouldShowSystemDecors for display: displayId=2, shouldShow=true` fired,
# which is the exact call that starts the home on a new display. No START ever
# followed. `pm has-feature android.software.activities_on_secondary_displays`
# said false. The monitor showed a status bar over black, and
# `am start --display 2` of anything landed on display 0.
#
# The feature file is upstream's; it declares nothing but the feature name.
PRODUCT_COPY_FILES += \
    frameworks/native/data/etc/android.software.activities_on_secondary_displays.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.software.activities_on_secondary_displays.xml

$(call inherit-product, $(SRC_TARGET_DIR)/product/large_screen_common.mk)

# --- Apps ------------------------------------------------------------------
# The AOSP app suite already arrives through aosp_product.mk -> handheld_
# product.mk (Camera2, Calendar, Contacts, DeskClock, Gallery2, Browser2,
# QuickSearchBox, messaging, Music) and handheld_system_ext.mk (Settings,
# Launcher3QuickStep, SystemUI). Nothing there needs adding; a survey of every
# AndroidManifest.xml in the tree carrying category.LAUNCHER turned up only
# automotive apps, test harnesses, library samples, and apps superseded by what
# is already installed (Gallery by Gallery2, LegacyCamera by Camera2, Launcher3
# by Launcher3QuickStep).
#
# Media playback is covered by Mpv (vendor/x86/mpv, presigned system app); the
# stock Music app has no launcher activity and UniversalMediaPlayer is
# redundant, so it is not installed (removed 2026-10-08 on request).

# Camera: USB webcams, via the external (V4L2/UVC) provider.
#
# Without a camera feature the Camera app is built and installed but has no
# icon, which reads as "the app is missing from the build" and is not:
#     dumpsys package com.android.camera2
#       disabledComponents:
#         com.android.camera.CameraLauncher
# Camera2 ships SetActivitiesCameraReceiver, which runs on BOOT_COMPLETED and
# disables its own launcher alias unless the device declares one of
# android.hardware.camera, .camera.front or .camera.external. So the icon is
# governed by the feature, not by PRODUCT_PACKAGES.
#
# camera.external is the honest declaration for this target rather than a
# workaround for that check. A PC has no built-in sensor; it has USB ports, and
# the feature means exactly "external cameras can be connected". That keeps
# faith with the rule stated above for handheld_core_hardware.xml -- do not
# declare hardware the device does not have -- because this hardware is real
# and simply hot-pluggable. android.hardware.camera.external.xml also declares
# camera.any, so apps that ask the generic question get a true answer.
#
# The HAL enumerates /dev/video* (ueventd.aopc.rc grants cameraserver
# access) and reports no cameras when none is plugged in, which is the correct
# answer rather than a failure. Under QEMU that is the normal state unless a
# host webcam is passed through with -device usb-host.
#
# SELinux needs nothing extra: system/sepolicy/vendor/file_contexts already
# labels android.hardware.camera.provider-V[0-9]+-external-service as
# hal_camera_default_exec.
PRODUCT_PACKAGES += \
    android.hardware.camera.provider-V1-external-service

PRODUCT_COPY_FILES += \
    frameworks/native/data/etc/android.hardware.camera.external.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.camera.external.xml \
    device/aopc/aopc/external_camera_config.xml:$(TARGET_COPY_OUT_VENDOR)/etc/external_camera_config.xml

# Media profiles. Without this file MediaProfiles falls back to built in
# defaults whose only encoders are H263 and MPEG4 SP capped at 352x288, and
# Camera API1 derives its video size window from exactly those caps. The
# smallest size this sensor offers is 640x360, so the window and the sensor do
# not overlap at all and Parameters::initialize fails with "generated preview
# size list is empty!!", taking video recording down with it. See the file
# itself for the full chain.
#
# vendor/etc is the third directory MediaProfiles searches, after product/etc
# and odm/etc; this product puts nothing in either, so vendor wins. The file
# name has to carry the _V1_0 variant, which is the default value of
# ro.media.xml_variant.profiles.
PRODUCT_COPY_FILES += \
    device/aopc/aopc/media/media_profiles_V1_0.xml:$(TARGET_COPY_OUT_VENDOR)/etc/media_profiles_V1_0.xml

# Select the AIDL Codec2 HAL. Without this the device has almost no codecs.
#
# IsCodec2AidlHalSelected() reads media.c2.hal.selection and DEFAULTS IT TO
# "hidl" (frameworks/av/media/codec2/hal/common/HalSelection.cpp), regardless of
# ro.vendor.api_level. HIDL then requires hwservicemanager, which this device
# does not run, so Codec2Client::CacheServiceNames() gets nothing back:
#
#     Cannot list manifest for android.hardware.media.c2@1.0::IComponentStore
#         without hwservicemanager
#     Available Codec2 services: "__ApexCodecs__"
#     Codec2InfoBuilder: adding type 'audio/mp4a-latm'
#     MediaCodecList generated and serialized (372 bytes)
#
# __ApexCodecs__ is the in process store gated on in_process_sw_audio_codec
# support, so it carries audio only. The result is a device whose entire codec
# list is one AAC entry: no video encoder for recording, and almost nothing to
# decode audio with either.
#
# mediaswcodec is running and does register the AIDL service, which makes this
# harder to spot than it should be. But CodecServiceRegistrant only backs that
# registration with the real component store when AIDL is selected; otherwise it
# deliberately registers a null store "so it's not accidentally used". So the
# service exists, answers, and provides nothing.
#
# dragonboard, cuttlefish and goldfish all set this property. It is effectively
# required on any device without hwservicemanager rather than a tuning knob.
PRODUCT_VENDOR_PROPERTIES += \
    media.c2.hal.selection=aidl

# Enable the Codec2 AIDL *input surface*, which is a second gate behind the one
# above and defaults OFF. Without it there is no way to encode from a Surface,
# so screen recording is impossible and the failure is a SIGSEGV rather than an
# error:
#
#     screenrecord: signal 11 (SIGSEGV), fault addr 0x0 (read)
#     #00 libsfplugin_ccodec.so (android::CCodec::createInputSurface()+190)
#
# The crash is upstream's, not ours. HalSelection.cpp:70
# IsCodec2AidlInputSurfaceSelected() reads debug.stagefright.c2inputsurface and
# returns false when it is <= 0, which is the default. CCodec.cpp
# createCompatibleInputSurface() then returns nullptr -- Codec2 declined, and
# the CreateOmxInputSurface() fallback has nothing to answer it on a device with
# no OMX -- and createInputSurface() dereferences that nullptr on the very next
# line to call getType(), with no check. Every other failure path in that
# function reports onInputSurfaceCreationFailed(); this one just dies.
#
# Encoders were never the problem, which is worth recording because it is the
# obvious wrong conclusion: `dumpsys media.player` lists 14 of them here,
# c2.android.avc.encoder included. The component exists and is fine. What was
# missing was permission to hand it a Surface to read from.
PRODUCT_VENDOR_PROPERTIES += \
    debug.stagefright.c2inputsurface=1

# Force shared memory onto memfd. This kernel has no ashmem, and the fallback
# that is supposed to cover that is gated shut on this device.
#
# ashmem_create_region() picks memfd only when use_memfd() agrees, and it
# checks three things: the memfd_class sepolicy capability, which reads 0 here
# because system/sepolicy never declares the policycap; ro.vendor.api_level;
# and the calling application's target SDK, which must be 37 or newer. Any one
# of those failing sends it to __ashmem_create_region, which opens
# /dev/ashmem<boot_id>, which does not exist:
#
#     E CursorWindow: Failed ashmem_create_region: No such file or directory
#     E SQLiteBlobTooBigException: Row too big to fit into CursorWindow
#         requiredPos=0, totalRows=8
#
# That was F-Droid crashing (no longer bundled; the value stays because the
# 16KB cliff is the property that matters). The mechanism is worth stating
# because it is not what it looks like. A CursorWindow starts at kInlineSize,
# 16KB on the heap, and only reaches config_cursorWindowSize by inflating into
# ashmem. With ashmem unavailable it is stuck at 16KB forever, so raising
# config_cursorWindowSize to 8192 changed nothing at all: the window never gets
# near the configured size. Any row over 16KB fails, which one of F-Droid's
# Version rows comfortably was.
#
# The target SDK gate is what makes this F-Droid's problem specifically: it
# targets SDK 30. The gate exists to protect older apps from assumptions about
# the fd they are given, which is reasonable where ashmem is the alternative
# and useless where the alternative is failing outright.
#
# sys.use_memfd is libcutils' own override for exactly this and short-circuits
# all three checks. Preferred over patching the gate or declaring the policycap:
# it is the supported switch, it is one line, and it leaves memfds labelled the
# way they already are on this device, so the tmpfs rules in sepolicy/private
# keep matching. Declaring policycap memfd_class would relabel every memfd as
# memfd_file and switch the whole device onto AOSP's memfd_file rules in one
# step; that is arguably the more correct end state and is not a change to make
# in the same breath as fixing a crash.
PRODUCT_SYSTEM_PROPERTIES += \
    sys.use_memfd=true

# The mixer setup. NOT bring-up: this device has no sound without it.
#
# It used to be labelled BRING-UP ONLY, and the note underneath said its unmute
# was "redundant now that output works". That is backwards, and acting on it
# would ship a silent machine: aopc_audio_setup is the ONLY thing in this tree
# that touches the mixer. There is no mixer_paths.xml, no UCM, no alsactl. The
# SOF/HDA card comes up with its analog outputs muted, which is normal for HDA
# -- a desktop has alsactl or UCM to fix it and a phone has a vendor HAL's
# mixer_paths.xml, and this device has neither -- and AOSP's default audio HAL
# only drives a handful of control names that a SOF topology does not use. So
# the stream opens, frames are written, and nothing is audible, with no error
# anywhere. See init.aopc.rc, which starts it from sys.boot_completed
# because SOF registers card0 around 3.7s, well after `on boot`.
#
# It also unmutes capture ("Capture Switch" off, "Capture Volume" 0 of 63 and
# "Dmic0 Capture Switch" off at boot, and they stay that way otherwise).
#
# The diagnostic half IS bring-up: dump_pcm_caps() prints the rate and channel
# ranges for every device on the card, and exists because mic capture still
# arrives at the encoder as silence. Drop that part -- not the unmute -- once
# capture is fixed.
PRODUCT_PACKAGES += \
    aopc_audio_setup

# --- The control daemon ----------------------------------------------------
# aopc_control owns /data/aopc/control.sock, the socket the Games Manager asks for
# the two things only root can change: the runtime Mesa drirc and the device's ro.*
# properties. It is started from init.aopc.rc, in init's domain -- see the comment
# on the module in Android.bp for why that domain is forced rather than chosen.
PRODUCT_PACKAGES += \
    aopc_control

# Ethernet. This device really does have a wired NIC, and without the feature
# EthernetService never configures eth0, so the guest has no IP at all:
# nothing in logcat mentions eth0, DHCP or IpClient. That makes adb over TCP
# impossible, which in turn is the only practical way to inspect the UI while
# the virtio-gpu scanout limitation keeps the framebuffer blank
# (adb shell screencap reads SurfaceFlinger's composited output directly).
PRODUCT_COPY_FILES += \
    frameworks/native/data/etc/android.hardware.ethernet.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.ethernet.xml

# --- Minimal HAL set -------------------------------------------------------
# Enough to reach a shell. Everything else is docs/14-hals.md.
PRODUCT_PACKAGES += \
    android.hardware.health-service.example \
    android.hardware.health-service.example_recovery \

# KeyMint is NOT optional. keystore2 is a core service and aborts without it,
# and init fatal-reboots after it crash-loops:
#     Failed to create service android.system.keystore2.IKeystoreService/default
#     Cannot connect to Keymint
#     Error::Km(r#HARDWARE_TYPE_UNAVAILABLE)
#     init: Service 'tombstoned' exited with status 1   (repeats every 5s)
#
# This PC has no secure element or TEE, so use the software ("nonsecure")
# implementations. These are the same APEXes Cuttlefish installs. They provide
# keymint, secureclock and sharedsecret, and ship their own vintf fragments --
# so nothing needs adding to manifest.xml (see that file for why duplicating
# a fragment breaks the build).
#
# NOTE: nonsecure KeyMint stores keys without hardware backing. Fine for
# bring-up; a shipping device needs a real TEE-backed implementation.
PRODUCT_PACKAGES += \
    com.android.hardware.keymint.rust_nonsecure \
    com.android.hardware.gatekeeper.nonsecure \

# Power HAL. Not optional: system_server's HintManagerService (ADPF) throws in
# its constructor without it, which is a FATAL EXCEPTION IN SYSTEM PROCESS and
# puts system_server into a crash loop:
#     java.lang.RuntimeException: Failed to create service
#       com.android.server.power.hint.HintManagerService: service constructor threw
#     at SystemServer.startOtherServices(SystemServer.java:1689)
# Downstream this shows up as repeated "ActivityManager has died".
PRODUCT_PACKAGES += \
    android.hardware.power-service.example \

# Audio HAL. Without one audioserver null-derefs in AudioFlinger::onFirstRef
# and crash-loops (100+ times in a single boot):
#     F libc: Fatal signal 11 (SIGSEGV) ... in tid N (audioserver)
#     #00 /system/bin/audioserver (android::AudioFlinger::onFirstRef()+749)
#
# Must be the APEX, not the binary. android.hardware.audio.service-aidl.example
# is declared `installable: false` in hardware/interfaces/audio/aidl/default/
# Android.bp ("installed in apex com.android.hardware.audio"), so naming it in
# PRODUCT_PACKAGES builds it but installs nothing -- /vendor/bin/hw stays empty
# and audioserver keeps crashing with no obvious clue why.
#
# This is the AIDL reference implementation: a stub with no real routing.
# A tinyalsa/snd_hda_intel HAL for real PC audio is docs/14-hals.md section 3.
PRODUCT_PACKAGES += \
    com.android.hardware.audio \

# The APEX alone is not enough: AudioPolicyManager needs an audio policy
# configuration in /vendor/etc, and audioserver exits immediately without one.
# It produces almost no log output when it does, so the only visible symptom is
# elsewhere -- audioserver restarting every 5s (73 times in one boot) and
# system_server blocking forever in a binder call to it:
#     D AudioSystem: getService: IAudioFlingerService retrieved: 0x0
#     W Watchdog: *** WATCHDOG KILLING SYSTEM PROCESS: Blocked in handler
#                 on main thread (main) for 65s
#       at android.media.AudioSystem.isMicrophoneMuted(Native Method)
#       at com.android.server.audio.AudioService.readUserRestrictions
#       at com.android.server.audio.AudioService.<init>
#
# audio_policy_configuration_generic.xml is the generic (non-SoC) config; it
# includes primary_ and r_submix_ by reference, so both must be copied too.
# Audio configuration.
#
# Use the canonical inherit-products rather than hand-copying XML. An earlier
# revision copied audio_policy_configuration_generic.xml plus the enginedefault
# "phone" example by hand; the AIDL HAL parsed them and aborted:
#     E AHAL_Config: convertAudioStreamTypeToAidl Review Audio Policy config,
#                    -1 is not a valid audio stream type.
#     F AHAL_Config: convertAttributesGroupToAidl Line: 132 Failed (BAD_VALUE)
# The legacy example configs are not interchangeable with the AIDL HAL's
# expectations. These are what Cuttlefish inherits for the same APEX.
$(call inherit-product, frameworks/av/services/audiopolicy/audio_policy_config_vendor_1.mk)
$(call inherit-product, hardware/interfaces/audio/aidl/default/audio_effects.mk)

# The device still supplies the top-level policy config naming its modules.
#
# That file declares no modules itself -- it xi:includes them. Every include
# must exist or libxml2 resolves the document to zero modules, and main.cpp
# then simply iterates an empty list:
#     auto configs(audioPolicyConverter.releaseModuleConfigs());
#     for (auto& configPair : *configs) { createModule(...); }
# No module is registered and NOTHING is logged -- createModule only complains
# about module types it does not support, and it is never reached. The HAL
# reports "Init for Audio AIDL HAL" and looks healthy while
# android.hardware.audio.core.IModule/default never appears, audioserver waits
# on it forever, and system_server hangs in AudioService's constructor.
#
# audio_policy_config_vendor_1.mk supplies r_submix, volumes and the volume
# tables, but NOT primary (which declares the primary module -- the one that
# actually matters) or the bluetooth config. Both must be copied explicitly.
USE_XML_AUDIO_POLICY_CONF := 1
PRODUCT_COPY_FILES += \
    device/google/cuttlefish/shared/config/audio/policy/audio_policy_configuration.xml:$(TARGET_COPY_OUT_VENDOR)/etc/audio_policy_configuration.xml \
    device/aopc/aopc/audio/primary_audio_policy_configuration.xml:$(TARGET_COPY_OUT_VENDOR)/etc/primary_audio_policy_configuration.xml \
    frameworks/av/services/audiopolicy/config/bluetooth_with_le_audio_policy_configuration_7_0.xml:$(TARGET_COPY_OUT_VENDOR)/etc/bluetooth_with_le_audio_policy_configuration_7_0.xml \

# --- Userspace -------------------------------------------------------------
PRODUCT_PACKAGES += \
    e2fsck \
    mke2fs \
    resize2fs \
    tune2fs \

# adb over Ethernet: most desktops have no USB device-mode controller.
# adb over TCP. PRODUCT_SYSTEM_PROPERTIES, not PRODUCT_VENDOR_PROPERTIES:
# anything in vendor/build.prop is applied by vendor_init, and these are core
# property types it may not write --
#     avc: denied { set } for property=persist.adb.tcp.port
#          scontext=u:r:vendor_init:s0 tcontext=u:object_r:default_prop:s0
# which is harmless while permissive and silently drops the setting under
# enforcing, leaving no adb at all.
# Port 33445, fixed, not 5555 and not a random one.
#
# Android's Wireless Debugging picks a FRESH RANDOM PORT every boot -- 40685,
# 33975, 46829 were three consecutive ones on the same laptop -- which means the
# connect string has to be re-read off the device's screen every time. That is
# fine for a phone you are holding and useless for a machine being brought up
# headless across the room.
#
# service.adb.tcp.port is a separate mechanism from Wireless Debugging: adbd
# binds it directly, so `adb connect <ip>:33445` works from the moment adbd
# starts and keeps working across reboots. persist.* makes it survive a wipe of
# the non-persistent property store.
PRODUCT_SYSTEM_PROPERTIES += \
    service.adb.tcp.port=33445 \
    persist.adb.tcp.port=33445

# There is no serial console on this port. The 8250 driver is not built
# (config/aopc.fragment: "# CONFIG_SERIAL_8250 is not set") and no GRUB entry
# passes console=ttyS0, so ro.boot.console is not a thing here.
#
# NOT set here: ro.boot.console is bootloader_prop, which vendor_init may not
# write, so from vendor/build.prop it is only ever a denial. Nothing needs it
# anyway -- init derives ro.boot.* from androidboot/cmdline itself, and the
# debugging channel is the adb port above.

# init.rc:1030 runs `exec_start init_dev_config` in on post-fs-data, after
# wait_for_prop apexd.status activated. The service is `service init_dev_config ${ro.vendor.init_dev_config.path}`,
# so if that property is unset init cannot expand the path and the command
# fails -- which takes ueventd and apexd-bootstrap down with it and reboots:
#     Cannot expand path: property 'ro.vendor.init_dev_config.path' doesn't exist
#     Service 'ueventd' failed to start due to a fatal error
#     reboot: ... 'bootloader,bootstrap-apexd-failed'
#
# It runs there, and not in on early-init where upstream runs it, because the
# hook is a shell script: /system/bin/sh's interpreter is a symlink into the
# runtime APEX, and the APEX is not mounted yet at early-init, so the exec
# fails with ENOENT. Upstream's contract is that the path "must point to a
# binary built with bootstrap bionic", and a script cannot be that.
#
# The hook exists for per-SKU settings and conditional APEX activation; on this
# device the property below only has to point at something valid, because the
# GL choice does not go through the hook at all -- ro.hardware.egl is a static
# PRODUCT_VENDOR_PROPERTIES entry, and aopc_select_egl.sh only reports what
# bound. Conditional APEX activation is what the move costs: apexd has
# already activated the APEXes by the time the hook runs, and on this device
# the hook is a no-op, so nothing is lost by it.
#
# It used to point at /vendor/bin/true, with a note that the no-op was fine
# only while permissive -- /vendor/bin/true is a symlink to toybox_vendor,
# labelled vendor_toolbox_exec, which init_dev_config may not entrypoint:
#     avc: denied { entrypoint } scontext=u:r:init_dev_config:s0
#          path="/vendor/bin/toybox_vendor" tclass=file
# So enforcing needed this replaced either way.
#
# This is also the ONLY domain that can set ro.hardware.egl. The property is a
# system_vendor_config_prop, and te_macros expands that to
#     neverallow { domain -init -vendor_init -init_dev_config } $(1):property_service set;
# so a shell or vendor_shell service of ours is refused at BUILD time, not just
# denied at runtime. Running in on post-fs-data also puts it ahead of zygote,
# which matters because ro.* can only be set once and the first client to load
# libEGL fixes the choice.
PRODUCT_VENDOR_PROPERTIES += \
    ro.vendor.init_dev_config.path=/vendor/bin/aopc_noop.sh

# --- Google Play Services: LiteGapps core (x86_64, SDK 37) -----------------
# Native x86_64 GMS, not ARM plus translation. Extracted from
#   LiteGapps-nano-x86_64-17.0-20261204-official -> files/files.tar.xz
# into android_17/vendor/litegapps/ (341 MB, 48 files; payload byte-identical
# to LiteGapps-core-x86_64-17.0-20261001-official.zip).
#
# Normally a Magisk module; installed at build time here instead. The payload
# is rooted at system/{product,system_ext}/ and this device folds both into
# /system (BoardConfig.mk:37-38), so the paths map 1:1 with no relocation:
#   TARGET_COPY_OUT_PRODUCT    := system/product
#   TARGET_COPY_OUT_SYSTEM_EXT := system/system_ext
#
# GmsCore and Phonesky are priv-app; the privapp-permissions-google*.xml files
# below are part of the payload and are required, not optional.
PRODUCT_COPY_FILES += \
    vendor/litegapps/system/product/etc/default-permissions/default-permissions_nowplaying.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/default-permissions/default-permissions_nowplaying.xml \
    vendor/litegapps/system/product/etc/default-permissions/default-permissions_pixelsupport.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/default-permissions/default-permissions_pixelsupport.xml \
    vendor/litegapps/system/product/etc/default-permissions/default-permissions_pixelweather.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/default-permissions/default-permissions_pixelweather.xml \
    vendor/litegapps/system/product/etc/default-permissions/default-permissions-safetyhub.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/default-permissions/default-permissions-safetyhub.xml \
    vendor/litegapps/system/product/etc/default-permissions/default-permissions_talkback.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/default-permissions/default-permissions_talkback.xml \
    vendor/litegapps/system/product/etc/default-permissions/default-permissions_wallpapereffect.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/default-permissions/default-permissions_wallpapereffect.xml \
    vendor/litegapps/system/product/etc/default-permissions/default-permissions.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/default-permissions/default-permissions.xml \
    vendor/litegapps/system/product/etc/permissions/com.android.vending.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/permissions/com.android.vending.xml \
    vendor/litegapps/system/product/etc/permissions/com.google.android.dialer.support.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/permissions/com.google.android.dialer.support.xml \
    vendor/litegapps/system/product/etc/permissions/com.google.android.gms.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/permissions/com.google.android.gms.xml \
    vendor/litegapps/system/product/etc/permissions/com.google.android.gsf.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/permissions/com.google.android.gsf.xml \
    vendor/litegapps/system/product/etc/permissions/privapp-permissions-google-pearl.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/permissions/privapp-permissions-google-pearl.xml \
    vendor/litegapps/system/product/etc/permissions/privapp-permissions-google-p.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/permissions/privapp-permissions-google-p.xml \
    vendor/litegapps/system/product/etc/permissions/privapp-permissions-google-se.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/permissions/privapp-permissions-google-se.xml \
    vendor/litegapps/system/product/etc/permissions/privapp-permissions-google.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/permissions/privapp-permissions-google.xml \
    vendor/litegapps/system/product/etc/permissions/split-permissions-google.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/permissions/split-permissions-google.xml \
    vendor/litegapps/system/product/etc/permissions/velvet_app-privapp-permissions.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/permissions/velvet_app-privapp-permissions.xml \
    vendor/litegapps/system/product/etc/preferred-apps/google.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/preferred-apps/google.xml \
    device/aopc/aopc/preferred-apps/pc.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/preferred-apps/pc.xml \
    vendor/litegapps/system/product/etc/sysconfig/dreamliner.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/sysconfig/dreamliner.xml \
    vendor/litegapps/system/product/etc/sysconfig/gemini_experience.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/sysconfig/gemini_experience.xml \
    vendor/litegapps/system/product/etc/sysconfig/google_build.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/sysconfig/google_build.xml \
    vendor/litegapps/system/product/etc/sysconfig/google_fi.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/sysconfig/google_fi.xml \
    vendor/litegapps/system/product/etc/sysconfig/google.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/sysconfig/google.xml \
    vendor/litegapps/system/product/etc/sysconfig/google_xr_projected.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/sysconfig/google_xr_projected.xml \
    vendor/litegapps/system/product/etc/sysconfig/pixel_experience_2017.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/sysconfig/pixel_experience_2017.xml \
    vendor/litegapps/system/product/etc/sysconfig/pixel_experience_2018.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/sysconfig/pixel_experience_2018.xml \
    vendor/litegapps/system/product/etc/sysconfig/pixel_experience_2019_midyear.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/sysconfig/pixel_experience_2019_midyear.xml \
    vendor/litegapps/system/product/etc/sysconfig/pixel_experience_2019.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/sysconfig/pixel_experience_2019.xml \
    vendor/litegapps/system/product/etc/sysconfig/pixel_experience_2020_midyear.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/sysconfig/pixel_experience_2020_midyear.xml \
    vendor/litegapps/system/product/etc/sysconfig/pixel_experience_2020.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/sysconfig/pixel_experience_2020.xml \
    vendor/litegapps/system/product/etc/sysconfig/pixel_experience_2021_midyear.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/sysconfig/pixel_experience_2021_midyear.xml \
    vendor/litegapps/system/product/etc/sysconfig/pixel_experience_2021.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/sysconfig/pixel_experience_2021.xml \
    vendor/litegapps/system/product/etc/sysconfig/pixel_experience_2022_midyear.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/sysconfig/pixel_experience_2022_midyear.xml \
    vendor/litegapps/system/product/etc/sysconfig/pixel_experience_2022.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/sysconfig/pixel_experience_2022.xml \
    vendor/litegapps/system/product/etc/sysconfig/pixel_experience_2023_midyear.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/sysconfig/pixel_experience_2023_midyear.xml \
    vendor/litegapps/system/product/etc/sysconfig/pixel_experience_2023.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/sysconfig/pixel_experience_2023.xml \
    vendor/litegapps/system/product/etc/sysconfig/pixel_experience_2024_midyear.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/sysconfig/pixel_experience_2024_midyear.xml \
    vendor/litegapps/system/product/etc/sysconfig/pixel_experience_2024.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/sysconfig/pixel_experience_2024.xml \
    vendor/litegapps/system/product/etc/sysconfig/pixel_experience_2025_midyear.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/sysconfig/pixel_experience_2025_midyear.xml \
    vendor/litegapps/system/product/etc/sysconfig/pixel_experience_2025.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/sysconfig/pixel_experience_2025.xml \
    vendor/litegapps/system/product/framework/com.google.android.dialer.support.jar:$(TARGET_COPY_OUT_PRODUCT)/framework/com.google.android.dialer.support.jar \
    vendor/litegapps/system/system_ext/etc/permissions/com.google.android.gsf.xml:$(TARGET_COPY_OUT_SYSTEM_EXT)/etc/permissions/com.google.android.gsf.xml \
    vendor/litegapps/system/system_ext/etc/permissions/privapp-permissions-google-se.xml:$(TARGET_COPY_OUT_SYSTEM_EXT)/etc/permissions/privapp-permissions-google-se.xml

# The five APKs are BUILD_PREBUILT modules (vendor/litegapps/Android.bp) -- AOSP
# rejects prebuilt APKs in PRODUCT_COPY_FILES. The XMLs above stay as copies.
PRODUCT_PACKAGES += \
    GmsCore \
    Phonesky \
    GoogleServicesFramework \
    GoogleCalendarSyncAdapter \
    GoogleContactsSyncAdapter

# --- Termux -----------------------------------------------------------------
# A real terminal on the device. USER APP since 2026-11-14 (see
# vendor/termux/Android.bp): preload data in /vendor/etc/preload, pm-installed
# by aopc_preload.sh, so it carries its OWN upstream signature and the user can
# uninstall it.
# The native libs need no copy any more: the APK declares
# android:extractNativeLibs="true", so PackageManager extracts them at install
# time. A system app never got that (termux/termux-app#2445), which is what
# the old hand-copy into system/app/Termux/lib/x86_64 was for. That copy line
# is gone, and with it the reason the BUILD_BROKEN_ELF_PREBUILT_PRODUCT_COPY_
# FILES override existed -- it is back now for the Widevine CDM's own files
# (see BoardConfig.mk, where it lives: board_config.mk resets every
# BUILD_BROKEN_* after product config is read).
PRODUCT_PACKAGES += \
    Termux.preload \
    TermuxBootstrap

# --- Aurora Store --------------------------------------------------------------
# Presigned with its OWN certificate -- see vendor/x86/aurorastore/Android.bp
# for the provenance sha256.
# SmartDock was removed 2026-10-09: AOPC UI (taskbar + drawer + action center
# over Launcher3QuickStep, enabled by default) replaces it as the desktop
# shell. Its copy-files lines go with it.
# NOTE: no KernelSU manager here on purpose. The driver only crowns a
# user-installed manager (/data/app/.../base.apk with the official release
# signature); a system copy can never be crowned, and Soong rejects the
# presigned+preprocessed:false combo that would keep its signature. It ships
# the same way the five apps below do: preload data plus aopc_preload.sh.
# Same story for MaterialFiles: it ships deflated JNI, so a presigned system
# install is impossible (Soong demands stored+aligned JNI, and stripping v2
# leaves a v1-only APK that PackageManager rejects with "No APK Signature
# Scheme v2 signature" -- proven on hardware 2026-10-07). Any re-sign would
# freeze it at our snapshot and kill upstream updates, so it is sideload-only
# too, with the original signature intact.
# F-Droid and LibreTube were removed 2026-10-13 and reinstated 2026-11-05 on
# request. WebLibre stays gone: the browser pc.xml names as its default is
# DuckDuckGo, and WebLibre was sideload-only for the same reason as
# MaterialFiles above. All the APKs below come from tools/fetch-apps.sh, not
# from git.
#
# USER APPS, NOT SYSTEM APPS (changed 2026-11-14). All five used to be
# android_app_import modules in product/app: system apps, therefore not
# uninstallable by the user, and installed only because Soong repacked and
# re-signed them. They are now prebuilt_etc modules -- a byte-for-byte copy
# into /vendor/etc/preload/, where aopc_preload.sh pm-installs them at boot as
# ordinary user apps. Two things come out of that:
#   * the user can uninstall any of them, and
#   * nothing repacks the archive, so each app keeps its OWN upstream
#     signature and can still update itself in place (the system install had
#     to strip the v2 signature, which is what presigned+preprocessed was for).
# Their permission grants moved to aopc_preload.sh with them: AOSP's
# default-permissions mechanism skips any package without the SYSTEM flag.
# --- DuckDuckGo ---------------------------------------------------------------
# Presigned with its OWN certificate -- see vendor/x86/duckduckgo/Android.bp for
# the F-Droid provenance sha256. It is here as a search browser that needs no
# Google account and no Play dependency, the gap WebLibre left behind.
# It DOES fill the default-browser role: preferred-apps/pc.xml names
# com.duckduckgo.mobile.android/com.duckduckgo.app.dispatchers.IntentDispatcherActivity
# with set="2" -- DuckDuckGo plus the WebView shell, the only other component on
# the image that matches a plain http(s) URL. (The package name is
# com.duckduckgo.mobile.android; the activity lives under the com.duckduckgo.app
# namespace.) That role does not need a system app: AOSP's preferred-apps
# reader applies the XML to whichever package holds the component.
# --- F-Droid, LibreTube, mpv --------------------------------------------------
# All three presigned with their own certificates (see their Android.bp files
# for provenance and sha256). F-Droid is the free-software store, LibreTube the
# Piped video client and mpv the native player; none needs a privapp
# allowlist, and none declares an unconstrained http(s) handler, so the
# default-browser set in pc.xml is untouched. Their permission grants are in
# aopc_preload.sh.
PRODUCT_PACKAGES += \
    AuroraStore.preload \
    DuckDuckGo.preload \
    Fdroid.preload \
    LibreTube.preload \
    Mpv.preload \
    GamesManager

# --- Native translation (ARM64 on x86_64): Intel Houdini ---------------------
# Replaces the berberis/libndk_translation bridge (kept in ndk/ for reference).
# Translator + runner are proprietary Intel blobs (houdini/, staged from the
# recovery image), so they are prebuilt -- same situation as mesa/ and the
# prior ndk/. See houdini/Android.bp and the README in /run/media/lenovo/Dev/
# libhoudini for the full analysis.
#
# Everything here is prebuilt: the translator (libhoudini), its init
# companion (installed as libdvb.so -- the donor's own name string is
# patched to that name, because libtcb.so is a name the anti-cheat's rule set
# knows; missing it aborts every ARM process, Fatal 0x0190017f), the binfmt
# runner (houdini64), guest libc, and the full
# tested donor guest set in /system/lib64/arm64 (houdini/guest-libs.mk,
# GENERATED). No source-built guest libs (see below).
#
# libnb is the ONE thing here that is NOT a prebuilt: it is the native
# bridge ART loads. It loads libhoudini.so, patches three bytes of it in
# memory (the pool-B workspace count and the shared-ring translation path)
# and forwards every callback to it. That way the Intel blob ships
# UNMODIFIED, and the patch lives in source with a table that says what each
# byte does -- see libnb/README.md.
#
# The blob therefore has to be the DONOR. tools/check-houdini-blob.sh refuses
# an image that ships a patched blob, and libnb/tools/check-patches.py
# refuses an image whose blob does not match libnb's patch table.
PRODUCT_PACKAGES += \
    libnb \
    libhoudini \
    houdini_companion \
    houdini64 \
    houdini_guest_libc

# Guest libs ship ENTIRELY as donor prebuilts (houdini/guest-libs.mk,
# GENERATED from the tested donor set). No source-built guest libs: the
# berberis shims need linux-vdso.so.1 and segfault under Houdini, and any
# source/prebuilt path overlap is a hard fsgen packaging conflict (Soong
# installs guest variants along shared-dep edges no matter what
# PRODUCT_PACKAGES says). Verified live 2026-10-15: donor set runs games.

# Generated ARM64 guest-lib prebuilts (houdini/guest-libs.mk).
include $(LOCAL_PATH)/houdini/guest-libs.mk

# Non-ELF support files for Houdini. cc_prebuilt_* (Android.bp) installs only
# the ELF above; these text/rc files are copied with PRODUCT_COPY_FILES.
#   cpuinfo.arm64.txt : faked guest /proc/cpuinfo (what the translator
#                       presents).  It goes to /system/etc/aopccpu/ -- the
#                       port's own name, because the directory that carried
#                       the translator's name was a tell of its own.
#   binfmt_misc/*     : the registration strings the init rc feeds to
#                       /proc/sys/fs/binfmt_misc/register (arm64, e_machine
#                       0xb7) -> handler /system/bin/aopchd64.  They go to
#                       /system/etc/aopc/, which the path policy hides from
#                       the games.
#
# The init rc comes from the libnb repo, NOT from the translator repo: the
# translator's own init.houdini.rc registers the binfmt entries on
# ro.dalvik.vm.native.bridge=libhoudini.so, so with the bridge renamed to
# libnb.so it registers nothing and the standalone arm64-executable path
# silently stops working while the JNI path carries on.  libnb ships its own
# rc for exactly that reason -- see libnb/README.md.
#
# It keeps the DESTINATION name init.houdini.rc: the port's disk-install and
# libnb-install tooling sed that exact path on the device (tools/
# port-disk-install.sh, tools/libnb-install.sh), and the file on the device
# is the houdini bridge's rc either way.
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/houdini/etc/houdini/cpuinfo.arm64.txt:$(TARGET_COPY_OUT_SYSTEM)/etc/aopccpu/cpuinfo.arm64.txt \
    $(LOCAL_PATH)/houdini/etc/houdini/binfmt_misc/arm64_exe:$(TARGET_COPY_OUT_SYSTEM)/etc/aopc/arm64_exe \
    $(LOCAL_PATH)/houdini/etc/houdini/binfmt_misc/arm64_dyn:$(TARGET_COPY_OUT_SYSTEM)/etc/aopc/arm64_dyn \
    $(LOCAL_PATH)/libnb/etc/init/init.libnb.rc:$(TARGET_COPY_OUT_SYSTEM)/etc/init/init.houdini.rc

# The port's identity: the property table and the list of packages that carry
# it.  The two files are GENERATED (tools/identity-templates.py) and committed,
# so the image carries the identity whether or not the runtime module is
# fetched -- the module is optional for the build, and PRODUCT_COPY_FILES
# fails the build on a file that is not there.
#
# The seed copies them into /data/aopc/identity/ at boot, root-only: the table
# is the port's own policy, and the game must not be able to read it.
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/identity/identity.env:$(TARGET_COPY_OUT_SYSTEM)/etc/aopc/identity.env \
    $(LOCAL_PATH)/identity/identity.apps:$(TARGET_COPY_OUT_SYSTEM)/etc/aopc/identity.apps \
    $(LOCAL_PATH)/identity/policy.paths:$(TARGET_COPY_OUT_SYSTEM)/etc/aopc/policy.paths \
    $(LOCAL_PATH)/identity/meminfo.arm64.txt:$(TARGET_COPY_OUT_SYSTEM)/etc/aopc/meminfo.arm64.txt

# The packages the port hides from the apps: the package manager answers an
# app's question about one of them with "there is no such package".  The
# framework is the only reader, and the port's path policy hides this
# directory from the apps on the port's list, so the name is not in the
# game's reach.
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/identity/hidden.packages:$(TARGET_COPY_OUT_SYSTEM)/etc/aopc/hidden.packages

# The kernel's path policy: the paths that are not there for a game on the
# app list.  The daemon publishes them for every package on that list, so the
# lever is in force after every boot and is not something to arm by hand.

# Bridge properties: select the native bridge. Only ro.dalvik.vm.native.bridge
# is set, and it names libnb.so -- ART dlopen()s this name and resolves one
# symbol from it, so the bridge has to keep it.
#
# The bridge is libnb.so, NOT libhoudini.so: ART dlopen()s this name and
# resolves one symbol from it. libnb loads the real translator and patches it
# in memory. init.libnb.rc registers the binfmt entries on the same property,
# so it follows the rename.
#
# The three that used to be here are gone (2026-12-05):
#
#   ro.dalvik.vm.isa.arm=x86
#   ro.dalvik.vm.isa.arm64=x86_64
#   ro.enable.native.bridge.exec=1
#
# They were set for parity with the donor's setup.  The exec flag has no reader
# at all in this stack (it is the flag AOSP's own riscv bridge gates its binfmt
# rc on), and the port's own init does not use it: the binfmt entries come from
# init.houdini.rc, whose content is the libnb repo's, and it registers on the
# bridge's NAME.
#
# One reader, and what it costs (2026-12-05, measured):
# art/libartservice/service/java/com/android/server/art/utils/Utils.java:242
# reads one of them -- "ro.dalvik.vm.isa." + isa -- to map an app's ABI to the
# ISA its code is compiled for.  It is the ART service's only reader, and the
# port's behaviour does not change without it: the device's ABI list is
# "x86_64,arm64-v8a", so the fallback (the device's preferred ABI) and the
# property give the SAME abi, the SAME dexopt target and the SAME oat
# directory (measured on the device: /data/app/.../oat/x86_64).  What changes
# is the service's bookkeeping: it stops calling the app's primary ABI
# "arm64-v8a, translated to x86_64" and calls it x86_64.
#
# They are gone because of what they ARE, not because of what reads them: the
# anti-cheat's rule VM walks the property AREA with find_nth + read, and the area
# is global -- one area for the whole device.  A property in it cannot be
# per-app, so a property that says "x86" there is a property every app sees.
# Absent is what a phone has, and the port's own runtime module already
# answered "absent" for them (spoof.json: ro.dalvik.vm.isa.arm, .arm64 and
# ro.enable.native.bridge.exec are all null there).  See
# docs/superpowers/specs/2026-12-05-in-tree-spoof-design.md section 4.1.1.
PRODUCT_SYSTEM_PROPERTIES += \
    ro.dalvik.vm.native.bridge=libnb.so

# Desktop window shape, per package.
#
# DesktopModeBoundsCalculator gives every resizeable app that declares no
# orientation the landscape ideal size (72% of the display, 1382x777 here),
# because a desktop window is assumed to be a document. Phone-first apps are
# not documents: a game or a social feed at 1382x777 is letterboxed or
# stretched, and it cannot ask for anything else because its manifest says
# nothing. Packages listed here get a 9:16 window at the ideal height instead,
# and ActivityClientController refuses their own fullscreen-enter requests so
# they cannot expand out of it.
#
# Games are the other half of the policy and are NOT listed here: they are
# routed to a fullscreen task at launch by
# overlay/frameworks/base/core/res/res/values/config.xml
# (config_desktopLaunchInFullscreenPackages). The split is "a title wants the
# whole display, a feed wants a phone-shaped window, a file manager wants a
# desktop-shaped one".
#
# Comma-separated, read once by system_server, so a change needs `stop; start`
# rather than a rebuild. Empty (the AOSP behaviour) if unset.
PRODUCT_SYSTEM_PROPERTIES += \
    persist.aopc.portrait.apps=com.king.candycrushsaga,com.instagram.android

# The Widevine CDM (Google's "Rikers"), staged into
# vendor/google/proprietary/widevine-prebuilt.  That tree is fetched, not
# tracked, so the recipe is inherited only when it is there: the port builds
# with it and without it.
$(call inherit-product-if-exists, vendor/google/proprietary/widevine-prebuilt/widevine.mk)

# AOSP's own ClearKey DRM factory, served over the AIDL IDrmFactory the
# framework reaches.  The legacy plugin in /vendor/lib64/mediadrm is not
# reachable on A17: the framework does not load plugins from that path any
# more, it asks the registered factories which one lists the UUID in
# getSupportedCryptoSchemes() (frameworks/av/drm/libmediadrm/DrmHalAidl.cpp).
# Without this the port has no factory for the ClearKey UUID, and every
# MediaDrm on the ClearKey scheme answers NO_INIT.
#
# The module is AOSP's, built by Soong from
# frameworks/av/drm/mediadrm/plugins/clearkey/aidl/Android.bp, and AOSP
# ships a product fragment for it -- so the port takes the fragment
# rather than repeating the package name, the way it already takes the
# audio policy's product fragment.  (AOSP's own products split over the
# two: device/linaro/hikey takes the plain service, and
# device/google/cuttlefish takes the com.android.hardware.drm.clearkey.lazy
# APEX.  The plain service is the one that fits this port: no APEX key
# to trust, and no apexd activation in front of it.)
$(call inherit-product, frameworks/av/drm/mediadrm/plugins/clearkey/service.mk)

# --- The sensors HAL -------------------------------------------------------
# The port's own android.hardware.sensors service, in device/aopc/aopc/sensors.
#
# The framework's compatibility matrix asks every device for this HAL
# (hardware/interfaces/compatibility_matrices/compatibility_matrix.202604.xml:
# android.hardware.sensors ISensors/default, version 2-3), and the port had no
# answer at all -- no service, and no sensor in "dumpsys sensorservice".
#
# It reads the kernel's IIO devices when the PC has them and models them when
# it does not; the model is what a tablet held in a hand reads. The rest of
# the list -- the gravity, the rotation vectors, the orientation and the
# triggers -- is worked out of the raw sensors by the HAL itself
# (device/aopc/aopc/sensors/sensor_fusion.cpp), so that the port's sensor
# list is a Samsung tablet's list and not a mixture of the HAL's and the
# framework's.
#
# The service ships its own VINTF fragment, so nothing goes into manifest.xml
# (see that file for why a second declaration breaks the build).
PRODUCT_PACKAGES += \
    aopc_sensors

# The features the HAL answers for. A Samsung tablet ships these, and the
# port's identity is one. Declaring a feature the device does not have is
# worse than omitting it -- but this HAL does answer for these: with the
# hardware where the PC has it, with the model where it does not. The
# proximity sensor is not among them: the tablet the port claims to be has
# none, so the port does not claim one.
PRODUCT_COPY_FILES += \
    device/aopc/aopc/sensors/60-sensor.hwdb:$(TARGET_COPY_OUT_VENDOR)/etc/sensors/hwdb.d/60-sensor.hwdb \
    frameworks/native/data/etc/android.hardware.sensor.accelerometer.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.sensor.accelerometer.xml \
    frameworks/native/data/etc/android.hardware.sensor.gyroscope.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.sensor.gyroscope.xml \
    frameworks/native/data/etc/android.hardware.sensor.compass.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.sensor.compass.xml \
    frameworks/native/data/etc/android.hardware.sensor.light.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.sensor.light.xml \
    frameworks/native/data/etc/android.hardware.sensor.stepcounter.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.sensor.stepcounter.xml \
    frameworks/native/data/etc/android.hardware.sensor.stepdetector.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.sensor.stepdetector.xml
