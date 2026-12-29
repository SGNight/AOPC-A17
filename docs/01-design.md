# AOPC design

## Repository layout

```text
repo root (versioned; about 2 MB plus vendored firmware and APKs)
  build.sh ......... sync | mesa | kernel | android | image | run | test | usb | logs | clean
  tools/ ........... mkdisk.sh, build-mesa.sh, run-qemu.sh, test-vm.sh,
                     sync-sources.sh, write-usb.sh, collect-logs.sh, ...
  config/ .......... aopc.fragment (kernel config on top of android-base)
  firmware/ ........ i915 and amdgpu firmware, built into bzImage
  patches/ ......... linux/ and android/<manifest path>/ (see 10-patches.md)
  manifests/ ....... aosp-android17-pinned.xml (1084 AOSP projects)
  docs/ ............ guides and log

  linux/ (fetched mainline v7.3.11 plus patches, built into bzImage)
  android_17/ (fetched AOSP, about 350 GB)
    device/aopc/aopc/ ... target: device.mk, BoardConfig.mk, init scripts,
                          fstab, overlays, sepolicy, pc_*.sh helpers,
                          and the tracked libnb native bridge
    vendor/litegapps/ ... native x86_64 GMS
    vendor/termux/ ...... platform-signed shell (uid 0)
    vendor/x86/{aurorastore,mpv,duckduckgo,fdroid,libretube}
                          presigned system apps; original signatures kept;
                          APKs are fetched by tools/fetch-apps.sh
    vendor/x86/{kernelsu,materialfiles}
                          preload-only user apps (see 09-third-party-apps.md)
                          SmartDock, CpuInfo, and WebLibre were removed
                          2026-10-08 to 2026-10-13; F-Droid and LibreTube
                          left on 2026-10-13 and returned 2026-11-05
    external/minigbm/ ... gralloc and patches
    external/mesa3d/ .... GL build source and patches
```

## Disk layout

The default GPT image is 14 GiB:

- `esp`: FAT32 with GRUB, `bzImage`, and ramdisk.
- `system`: ext4, read-only, 6 GiB.
- `vendor`: ext4, read-only, 2 GiB.
- `metadata`: metadata partition.
- `userdata`: the remaining disk space.

Product and system_ext are folded into `/system`. There is no AVB and no A/B
slot layout. Partitions are mounted by GPT PARTNAME (`CONFIG_EFI_PARTITION=y`).
The boot disk is found through `androidboot.boot_part_uuid=<ESP PARTUUID>`, not
a hardcoded `/dev` path.

## Boot flow

GRUB (`Starting Android x86_64 ...`) loads the kernel and ramdisk. First-stage
init mounts system, vendor, and metadata, then runs `/system/bin/init`.
`pc-select-egl` blocks early-init while selecting the GPU. Init starts zygote,
SystemServer reaches `sys.boot_completed=1`, and `pc-audio-setup` and
`pc-preload` run the user-app first-boot installs.

AOPC boots with `selinux=permissive` on the kernel command line, verified in
kmsg. On userdebug builds the physical console shows a `console:/ $` shell
because of the `service console` configuration (`HOSTNAME=console`). This is
expected, not a failed boot.

## Why AOPC needs its own device target

An audit of AOSP `android-17.0.0_r2` found no usable bare-metal x86_64 target:

- `device/generic/x86_64/` contains four files and only a product stub:

  ```make
  # device/generic/x86_64/mini_x86_64.mk
  $(call inherit-product, $(SRC_TARGET_DIR)/product/core_64_bit.mk)
  $(call inherit-product, device/generic/armv7-a-neon/mini_common.mk)
  PRODUCT_NAME := mini_x86_64
  ```

  Its `BoardConfig.mk` sets `TARGET_NO_BOOTLOADER := true`,
  `TARGET_NO_KERNEL := true`, `BUILD_EMULATOR := false`,
  `TARGET_USERIMAGES_USE_EXT4 := true`, and `BOARD_USE_LEGACY_UI := true`. It
  has no graphics, HALs, kernel, or bootloader, and it inherits an ARMv7 minimal
  configuration. It is a vestigial build-system test target.

- The only bootable x86_64 products are Cuttlefish (`aosp_cf_x86_64_*`) and the
  goldfish emulator, both virtual devices.

The audit can be reproduced with:

```bash
ls device/generic/x86_64/
cat device/generic/x86_64/BoardConfig.mk
```

## Cuttlefish as the reference device

Cuttlefish uses a real DRM/KMS pipeline. From
`device/google/cuttlefish/shared/graphics/device_vendor.mk`:

```make
PRODUCT_PACKAGES += com.android.hardware.graphics.composer.drm_hwcomposer
PRODUCT_PACKAGES += android.hardware.graphics.allocator-service.minigbm
PRODUCT_PACKAGES += mapper.minigbm
PRODUCT_VENDOR_PROPERTIES += vendor.hwc.drm.device=/dev/dri/card0
PRODUCT_VENDOR_PROPERTIES += ro.vendor.hwc.drm.present_fence_not_reliable=true
```

That is minigbm gralloc plus drm_hwcomposer on a real DRM node. The difference
from bare metal is the backend behind `/dev/dri/card0` (virtio-gpu versus
i915/amdgpu), not the Android architecture. `device/google/cuttlefish/shared/`
is the most complete reference for a modern AIDL-HAL device. Its makefiles also
pull in goldfish/ranchu libraries (`libEGL_emulation`, `libGLESv2_enc`,
`com.android.hardware.graphics.composer.ranchu`) and other crosvm-specific
parts that a bare-metal target does not need.

## Graphics stack in AOSP

The audit found that the source was present but native GPUs were mostly not
wired into the build:

| Layer | Source | AOSP build wiring | Work needed |
|---|---|---|---|
| libdrm core | present | `libdrm` | none |
| libdrm intel/amdgpu | present | `libdrm_intel`, `libdrm_amdgpu` | none |
| minigbm Intel | present | `platform:intel` sets `-DDRV_I915 -DDRV_XE` | none |
| minigbm AMD | present (`amdgpu.c`) | no platform sets `-DDRV_AMDGPU` | add platform |
| drm_hwcomposer | present | HWC3 AIDL service and APEX | none |
| Mesa GL (iris/radeonsi) | present | not built | large |
| Mesa Vulkan (ANV/RADV) | present | not built | large |
| SwiftShader | present | built | none, usable as fallback |
| Device target | none | only a skeleton | write it |
| Bootloader | none | none | use GRUB |

Details:

- `external/libdrm/Android.bp` builds core `libdrm`; the driver directories
  have their own Soong files and are picked up by the normal tree walk:
  `external/libdrm/amdgpu/Android.bp`, `intel/Android.bp`, and
  `radeon/Android.bp`.

- `external/minigbm/Android.bp` chooses backends through a Soong config
  variable:

  ```blueprint
  intel_cflags = [
      "-DDRV_I915",
      "-DDRV_XE",
  ]
  ...
  ] + select(soong_config_variable("minigbm", "platform"), {
      "generic": generic_cflags,
      "intel":   intel_cflags,
      "meson":   meson_cflags,
      "msm":     msm_cflags,
      "mt8186":  mediatek_cflags + ["-DMTK_MT8186"],
      "mt8188":  mediatek_cflags + ["-DMTK_MT8188G"],
      "mt8196":  mediatek_cflags + ["-DMTK_MT8196"],
      default:   [],
  }),
  ```

  The available platforms are `generic`, `intel`, `meson`, `msm`, and three
  MediaTek SoCs. There is no `amdgpu` platform, although the AMD backend source
  exists and is referenced in `external/minigbm/drv.c` and `amdgpu.c` under
  `#ifdef DRV_AMDGPU`. Only the ChromeOS `Makefile` defines `-DDRV_AMDGPU`, not
  Soong. AOPC adds an AMD or combined Intel/AMD platform; the backend links
  against `libdrm_amdgpu`. See [Mesa and graphics](05-mesa-graphics.md).

  Verification:

  ```bash
  grep -n 'DRV_AMDGPU' external/minigbm/*.c external/minigbm/Android.bp
  sed -n '73,112p' external/minigbm/Android.bp
  ```

- `external/drm_hwcomposer/Android.bp` builds a complete HWC3 AIDL service and
  APEX: `android.hardware.composer.hwc3-service.drm`, `drm_hwcomposer_hwc3`,
  `drm_hwcomposer_common`, `drm_hwcomposer_fd`, and the APEX manifest, VINTF,
  and init rc modules. Vendor backends exist for Imagination, HiSilicon,
  Amlogic, and MediaTek. Intel and AMD use the generic DRM/KMS path that
  Cuttlefish already exercises. The last upstream snapshot was 2026-03-27
  (26Q2-release).

- `external/mesa3d/` contains the complete upstream source tree, including
  `src/gallium/drivers/` (`iris`, `crocus`, `radeonsi`, `r600`, `llvmpipe`,
  `softpipe`, `zink`, `virgl`, and more), `src/intel/` (ANV Vulkan), and
  `src/amd/` (RADV Vulkan). The checked-in `Android.bp` has 701 lines and builds
  none of them. It builds gfxstream/virtio guest components:

  ```text
  mesa_gfxstream_virtgpu          mesa_platform_virtgpu
  mesa_gfxstream_guest_android    mesa_goldfish_address_space
  mesa_gfxstream_connection_manager
  mesa_gfxstream_guest_iostream   virtgpu_kumquat_ffi_headers_mesa3d
  ```

  Module counts are 11 `cc_defaults`, 7 `cc_library_headers`, 4
  `cc_library_static`, and 2 `rust_defaults`, with no `cc_library_shared`
  producing a DRI or Vulkan driver. AOSP 17's Mesa integration serves only the
  virtualized guest. `README.aosp.md` explains that the `Android.bp` is
  generated by an external `meson2hermetic` fork:

  ```sh
  git clone -b meson2hermetic https://github.com/gurchetansingh/mesonbuild.git
  cd main/external/mesa3d
  python3 ~/meson/meson.py convert android aosp_mesa3d
  ```

  The `aosp_mesa3d` preset is not in the tree. AOPC builds Mesa separately; see
  [Mesa and graphics](05-mesa-graphics.md).

  Verification:

  ```bash
  wc -l external/mesa3d/Android.bp
  grep -E '^\s*name:' external/mesa3d/Android.bp | sed 's/.*name: *//'
  grep -cE 'iris|radeonsi|anv|radv|llvmpipe' external/mesa3d/Android.bp   # 0
  ls external/mesa3d/src/gallium/drivers/
  ```

- `external/swiftshader/` is present with `swiftshader_common`,
  `swiftshader_platform_headers`, and other modules. It is a complete software
  Vulkan/GLES implementation that needs no GPU. Cuttlefish enables it through
  `device/google/cuttlefish/shared/swiftshader/`:

  ```make
  BOARD_VENDOR_SEPOLICY_DIRS += device/google/cuttlefish/shared/swiftshader/sepolicy
  PRODUCT_REQUIRES_INSECURE_EXECMEM_FOR_SWIFTSHADER := true
  ```

  The `INSECURE_EXECMEM` requirement needs a matching SELinux exception.
  SwiftShader gave AOPC a full UI before native Mesa drivers worked.

## Device target layout

AOPC's device target lives in `device/aopc/aopc/`:

```text
device/aopc/
  AndroidProducts.mk
  aopc/
    BoardConfig.mk
    device.mk
    aopc.mk
    fstab.aopc
    init.aopc.rc
    ueventd.aopc.rc
    manifest.xml
    overlay/
    permissions/
    sepolicy/
```

`AndroidProducts.mk` declares the product and the lunch choice:

```make
PRODUCT_MAKEFILES := \
    $(LOCAL_DIR)/aopc/aopc.mk

COMMON_LUNCH_CHOICES := \
    aopc-trunk_staging-userdebug
```

Use `lunch aopc-trunk_staging-userdebug`.

The bring-up `BoardConfig.mk` disables features that were not yet needed:

```make
TARGET_ARCH := x86_64
TARGET_ARCH_VARIANT := x86_64
TARGET_CPU_ABI := x86_64
TARGET_2ND_ARCH := x86
TARGET_2ND_ARCH_VARIANT := x86_64
TARGET_2ND_CPU_ABI := x86

TARGET_USES_64_BIT_BINDER := true

# Bring-up simplifications
BOARD_AVB_ENABLE := false
TARGET_NO_RECOVERY := true
BOARD_USES_RECOVERY_AS_BOOT := false
PRODUCT_USE_DYNAMIC_PARTITIONS := false
AB_OTA_UPDATER := false

TARGET_USERIMAGES_USE_EXT4 := true
TARGET_USERIMAGES_SPARSE_EXT_DISABLED := false
BOARD_SYSTEMIMAGE_PARTITION_SIZE  := 6442450944   # 6 GiB
BOARD_VENDORIMAGE_PARTITION_SIZE  := 2147483648   # 2 GiB
BOARD_VENDORIMAGE_FILE_SYSTEM_TYPE := ext4
BOARD_FLASH_BLOCK_SIZE := 512

TARGET_NO_KERNEL := false
TARGET_NO_BOOTLOADER := true               # GRUB lives on the ESP
BOARD_VENDOR_SEPOLICY_DIRS += device/aopc/aopc/sepolicy
```

`BOARD_AVB_ENABLE := false` and `PRODUCT_USE_DYNAMIC_PARTITIONS := false` were
bring-up choices. Both would need to return for a production-style image, and
enabling them is real work.

`aopc.mk` selects the product configuration:

```make
$(call inherit-product, $(SRC_TARGET_DIR)/product/core_64_bit.mk)
$(call inherit-product, $(SRC_TARGET_DIR)/product/full_base.mk)
$(call inherit-product, device/aopc/aopc/device.mk)

PRODUCT_NAME    := aopc
PRODUCT_DEVICE  := aopc
PRODUCT_BRAND   := Android
PRODUCT_MODEL   := Android on PC x86_64
PRODUCT_CHARACTERISTICS := tablet
```

The `tablet` characteristics give a keyboard-and-mouse machine a suitable
default UI without phone telephony assumptions.

`fstab.aopc` has no dm-verity and no logical partitions:

```text
# <src>                  <mnt_point> <type> <mnt_flags>            <fs_mgr_flags>
/dev/block/by-name/system   /         ext4   ro,barrier=1           wait,first_stage_mount
/dev/block/by-name/vendor   /vendor   ext4   ro,barrier=1           wait,first_stage_mount
/dev/block/by-name/data     /data     ext4   noatime,nosuid,nodev   wait,check,formattable
```

The `by-name` entries require GPT partition labels with those names; see
[the image installer](11-image-installer.md).

## Kernel and ramdisk integration

`TARGET_NO_BOOTLOADER := true` because GRUB lives on the ESP and is not built by
AOSP. There were two options for the kernel:

- Option A, used for bring-up: keep the kernel outside AOSP. GRUB loads
  `bzImage` and `ramdisk.img` from the ESP. A new `bzImage` is copied to the ESP
  for fast iteration.
- Option B: set `TARGET_PREBUILT_KERNEL := device/aopc/kernel/bzImage` and let
  AOSP package `boot.img`. This is more Android-canonical and is needed for AVB
  and OTA updates.

AOPC started with Option A. Option B would be needed before turning AVB on.

## Bring-up order

The bring-up sequence was:

1. Complete the build (`m -j192`), stubbing missing HALs as needed.
2. Boot to `init` with the kernel and ramdisk over the serial console.
3. Mount `/system` and `/vendor` through first-stage mount and `by-name`
   symlinks.
4. Reach `adb` over USB or Ethernet.
5. Reach `zygote` without a crash loop, making `logcat` available.
6. Boot to the UI on SwiftShader, which needs no GPU driver.

The UI on SwiftShader was the phase-2 goal and did not depend on Mesa.
