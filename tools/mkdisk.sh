#!/usr/bin/env bash
#
# Assemble a bootable GPT disk image for the aopc target.
#
#   UEFI (OVMF) -> GRUB on the ESP -> bzImage + ramdisk.img -> Android init
#
# Deliberately rootless: no loop devices, no mounts, no sudo. mtools populates
# the FAT ESP in place and partition images are dd'd to computed GPT offsets.
# That keeps the edit/build/boot loop unprivileged and scriptable.
#
# See docs/11-image-installer.md.
#
set -euo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
KERNEL_SRC="$X86_ROOT/linux"
AOSP_ROOT="$X86_ROOT/android_17"
PRODUCT_OUT="$AOSP_ROOT/out/target/product/aopc"
HOST_BIN="$AOSP_ROOT/out/host/linux-x86/bin"
# Both paths can be moved. The image step needs room for the scratch
# partitions (esp.img 1 GiB, system.raw, vendor.raw) and for the finished
# image, and the Dev disk this tree lives on runs out before that is done --
# so the image can be built on a bigger volume:
#
#     WORK=/run/media/lenovo/Backup/out/disk \
#     DISK=/run/media/lenovo/Backup/android-pc.img ./build.sh image
#
# The tools that consume the image already take the path as an argument, the
# same way: DISK= for tools/run-qemu.sh and tools/test-vm.sh, IMG= for
# tools/write-usb.sh.
WORK="${WORK:-$X86_ROOT/out/disk}"
RELEASE_DIR="$X86_ROOT/release"
RELEASE_NAME="AOPC-x86_64_$(date +%d-%m-%Y).img"
DISK="${DISK:-$RELEASE_DIR/$RELEASE_NAME}"

# Sized for a 32 GB USB stick: 1024 ESP + 6144 system + 2048 vendor +
# 64 metadata + 16 GPT slack leaves userdata at 7680 MiB.
# (A nominal 16 GB stick is really ~14.9 GiB and no longer fits;
# shrink per-run with DISK_SIZE_MB=14336 for one.)
# Raise it for a larger target: DISK_SIZE_MB=28672 ./build.sh image
#
# The ESP was 512 MiB and a built image measured ~492 MiB of it -- 20 MiB of
# headroom before the firmware sweep stops fitting and the image step dies at
# mcopy. 1024 MiB removes that timer.
DISK_SIZE_MB=${DISK_SIZE_MB:-16976}
ESP_MB=${ESP_MB:-1024}
SYSTEM_MB=${SYSTEM_MB:-6144}
VENDOR_MB=${VENDOR_MB:-2048}
# Release packaging: after the disk is assembled, also write a compressed
# copy plus a SHA256 sidecar for upload (GitHub release, file share, ...).
# zstd wins on this image (measured 2026-12-26, 17G apparent / 3.5G on disk):
#   zstd -3: 2.0G, compress 9.3s, decompress 3.4s
#   7z  -mx=1: 1.9G, compress 56.3s, decompress 16.1s
# so zstd is the default. 7z stays available (SEVENZ=1) if needed.
COMPRESS=${COMPRESS:-1}
ZSTD_LEVEL=${ZSTD_LEVEL:--3}
SEVENZ=${SEVENZ:-0}
SEVENZ_LEVEL=${SEVENZ_LEVEL:-1}
# /metadata holds aconfig flag storage, apex data and encryption metadata.
# Without it aconfigd cannot initialise and every feature flag lookup fails
# with ERROR_PACKAGE_NOT_FOUND, which crash-loops system_server:
#     aconfigd_system: failed to copy /system/etc/aconfig/package.map
#                      to /metadata/aconfig/...
#     selinux: Could not stat /metadata: No such file or directory
#     IllegalArgumentException: Invalid feature flag: android.security.*
METADATA_MB=${METADATA_MB:-64}

# Deterministic PARTUUID for the ESP.
#
# Android init only creates /dev/block/by-name/* symlinks for partitions on the
# *boot device* (devices.cpp:568, `if (info.is_boot_device)`). It learns which
# device that is from androidboot.boot_part_uuid: the PARTUUID of the partition
# holding the kernel, which for us is the ESP. init finds that partition and
# sets boot_devices to the block device containing it.
#
# The older androidboot.boot_devices= takes a sysfs path instead, which would
# hardcode QEMU's virtio-blk topology and break on real NVMe/AHCI hardware.
# The UUID approach is topology-independent, so it works in both.
ESP_PARTUUID=${ESP_PARTUUID:-9d4ae3f2-1e6b-4a58-8b3c-000000000001}

if [[ -t 1 ]]; then R=$'\e[31m'; G=$'\e[32m'; Y=$'\e[33m'; B=$'\e[1m'; N=$'\e[0m'
else R=''; G=''; Y=''; B=''; N=''; fi
info() { printf '%s==>%s %s\n' "$B" "$N" "$*"; }
ok()   { printf '%s  ok%s %s\n' "$G" "$N" "$*"; }
warn() { printf '%swarn%s %s\n' "$Y" "$N" "$*" >&2; }
die()  { printf '%sfail%s %s\n' "$R" "$N" "$*" >&2; exit 1; }

for t in sgdisk mformat mcopy mmd mke2fs truncate dd; do
    command -v "$t" >/dev/null || die "missing tool: $t  (dnf install gdisk mtools e2fsprogs)"
done
# The loader is built from the PORT'S OWN GRUB, not from the host's.
#
# Stock GRUB presents the cleared screen before it repaints it, and that
# black frame is the flash when a submenu opens (tools/build-grub.sh has the
# story, and patches/grub/0001-*.patch is the change).  The host's
# grub2-mkstandalone is not a fallback here: it would build a loader that
# boots and blinks, and nothing anywhere would say why.
GRUB_DIR="$X86_ROOT/out/grub"
GRUB_MKSTANDALONE="$GRUB_DIR/bin/grub-mkstandalone"
GRUB_MKIMAGE="$GRUB_DIR/bin/grub-mkimage"
GRUB_MODULES="$GRUB_DIR/modules"
[[ -x "$GRUB_MKSTANDALONE" && -x "$GRUB_MKIMAGE" && -d "$GRUB_MODULES" ]] \
    || die "the port's GRUB is not built: run ./build.sh grub"

mkdir -p "$WORK"
mkdir -p "$(dirname "$DISK")"

# The GRUB menu theme: Elegant-grub2-themes' wave/window/right/dark variant
# at 1080p, cut down to the AOPC icon and the AOPC logo (grub-theme/README.md
# has the provenance). It is copied onto the ESP as /themes/grub-theme, and
# the menu's `theme' variable points at the theme.txt inside it.
GRUB_THEME_SRC="$X86_ROOT/grub-theme"
GRUB_THEME_ESP="grub-theme"

# ---------------------------------------------------------------- inputs ----
BZIMAGE="$KERNEL_SRC/arch/x86/boot/bzImage"
[[ -f "$BZIMAGE" ]] || die "no kernel: $BZIMAGE  (run ./build.sh kernel)"

RAMDISK="$PRODUCT_OUT/ramdisk.img"
SYSTEM_IMG="$PRODUCT_OUT/system.img"
VENDOR_IMG="$PRODUCT_OUT/vendor.img"

missing=()
[[ -f "$RAMDISK"    ]] || missing+=("ramdisk.img")
[[ -f "$SYSTEM_IMG" ]] || missing+=("system.img")
[[ -f "$VENDOR_IMG" ]] || missing+=("vendor.img")
if (( ${#missing[@]} )); then
    die "missing AOSP images in $PRODUCT_OUT: ${missing[*]}
     run:  ANDROID_TARGET=aopc-trunk_staging-userdebug ./build.sh android"
fi

# AOSP ships ext4 images in Android sparse format; convert if needed.
unsparse() {
    local src=$1 dst=$2 simg2img
    simg2img=$(command -v simg2img || echo "$HOST_BIN/simg2img")
    if head -c4 "$src" | od -An -tx1 | grep -qi '3a ff 26 ed'; then
        [[ -x "$simg2img" ]] || die "sparse image but no simg2img (apt install android-sdk-libsparse-utils)"
        "$simg2img" "$src" "$dst"
    else
        cp --reflink=auto "$src" "$dst"
    fi
}

# --------------------------------------------------------- GPU firmware ----
# NVIDIA GSP ships in a SECOND INITRAMFS, not in the kernel.
#
# This is what finally makes nouveau possible here, and it is the answer
# docs/15-roadmap.md predicted. CONFIG_EXTRA_FIRMWARE is how i915 and amdgpu are
# served, and it cannot work for NVIDIA: one Ada GSP blob is 61 MB against a
# 24 MB bzImage, and every additional GPU family would add tens of megabytes to
# a kernel that has to be loaded whole on every machine.
#
# Firmware in an initramfs avoids all of that, and it works for a BUILT-IN
# driver, which is the part that is easy to get wrong:
#
#   - init/initramfs.c:792 is rootfs_initcall(populate_rootfs), and the initcall
#     order is fs(5) -> rootfs -> device(6). Built-in drivers probe at
#     device_initcall, so the archive is already unpacked when nouveau probes.
#   - firmware_loader/main.c:513 calls wait_for_initramfs() before searching, so
#     even async unpacking is waited for rather than raced.
#   - main.c:472 lists /lib/firmware among the search paths, and 881/886 accept
#     .zst and .xz. CONFIG_FW_LOADER_COMPRESS_ZSTD is on, so the blobs ship
#     exactly as linux-firmware stores them -- compressed, 202 MB of nvidia
#     rather than ~280 MB -- and nothing here has to decompress anything.
#
# GRUB concatenates multiple initrd files into one image, which is how distros
# ship early microcode, so this needs no change on the kernel side at all.
#
# WHY 570.144 AND NOT 535.113.01. gsp/ad102.c lists both, 570.144 FIRST:
#     { 1, tu102_gsp_load, &ad102_gsp, &r570_rm_ga102, "570.144"    },
#     { 0, tu102_gsp_load, &ad102_gsp, &r535_rm_ga102, "535.113.01" },
# so shipping only the smaller 535 set (37 MB) would miss on 570 first, and a
# miss is not free -- see the timeout note below. 61 MB and no stall beats
# 37 MB and a guaranteed one.
#
# THE 60-SECOND TRAP, kept here because it is why this took so long to attempt.
# CONFIG_FW_LOADER_USER_HELPER_FALLBACK=y sets
# fw_fallback_config.force_sysfs_fallback (fallback_table.c:21), so EVERY miss
# takes the sysfs path and blocks for .loading_timeout = 60 seconds
# (fallback_table.c:22) waiting for a userspace helper that does not exist yet.
# nouveau uses firmware_request_nowarn() (nvkm/core/firmware.c:94), which sets
# FW_OPT_UEVENT without FW_OPT_USERHELPER -- exactly the combination that
# fw_force_sysfs_fallback() grants the fallback to. So nouveau misses stall too.
# nouveau is built in and drivers/Makefile runs gpu/ (line 68) before usb/
# (line 107), so it happens before USB is even up: black screen, NumLock dead,
# mouse light off. Three boots were abandoned as "hung" during exactly this.
#
# The consequence for THIS file: a machine whose NVIDIA chip is not in
# NVIDIA_FW_CHIPS below still stalls. Add the family rather than re-deriving it.
# Every GPU family AMD, Intel and NVIDIA ship firmware for, not a chip list.
#
# A per-chip list does not survive contact with real machines: this project has
# already been caught out twice by it, once assuming Ampere when the part was
# Ada (AD107 vs GA10x), and once shipping ad107 to a laptop whose dGPU is a
# GA107. The chip is not guessable from the model name and the failure is a
# 60-second stall per missing file, so the answer is to ship the lot.
#
# It is affordable only because these stay COMPRESSED -- the kernel reads
# firmware/foo.bin.zst directly (see CONFIG_FW_LOADER_COMPRESS_ZSTD). Measured
# from linux-firmware: nvidia 202 MB, amdgpu 27 MB, i915 9.3 MB, so ~238 MB of
# a 512 MB ESP against roughly 345 MB expanded. linux-firmware also symlinks
# heavily -- 274 nvidia files share just 4 distinct GSP blobs -- and cp -a plus
# cpio preserve those, so the archive never carries a blob twice.
GPU_FW_VENDORS="${GPU_FW_VENDORS:-nvidia amdgpu i915}"
GPU_FW_SRC="${GPU_FW_SRC:-/lib/firmware}"

# nvidia/615.78.08 is 112 MB -- 4 files, half the nvidia tree -- and nouveau
# cannot ask for any of it. nvkm/core/firmware.c:90-92 builds every nouveau
# firmware path as
#     nvidia/<chip>/<name>.bin        e.g. nvidia/ga107/gsp/booter_load-570.144.bin
# where <chip> is a chip codename, so a directory named after a PROPRIETARY
# DRIVER VERSION is unreachable by construction; gsp_ga10x.bin, gsp_tu10x.bin
# and ucodes_ga10x.bin appear nowhere in drivers/gpu/drm/nouveau. They belong to
# NVIDIA's own nvidia.ko, which is not in this image.
#
# MATCH THE SHAPE, NOT THE NAME. This used to name 595.84 literally, and when
# linux-firmware renamed the directory the prune kept "succeeding" while doing
# nothing -- it only removes what -e finds -- and the built ESP went to ~492 of
# 512 MiB used. The rule now drops any nvidia/<digits...> directory, so the next
# rename is covered too.
#
# The reason is disk, and only disk: 112 MB of the GPU firmware initramfs. It is
# NOT a boot-time fix, and the archive's size turns out not to cost boot time at
# all -- across six boots the initrd ranged 1.5 MB to 238 MB and i915 still
# probed at 21.7-22.1 s every time, because what actually delays the probe is the
# verbose GRUB entry (loglevel=8 ignore_loglevel earlycon=efifb keep_bootcon),
# which paints every printk to the EFI framebuffer at ~35 ms each. Unpacking
# 238 MB costs 0.2 s.

# ------------------------------------------------ radio firmware ----
# WiFi and Bluetooth firmware, by the same mechanism and for the same reason.
#
# The AMD workstation came up with no WiFi and no Bluetooth. Half of that was
# the kernel (only CONFIG_IWLWIFI was built -- see config/aopc.fragment),
# and the other half is here: a driver without its firmware is a driver that
# probes and then fails, which looks identical to a missing driver.
#
# TWO ARMS, because linux-firmware is not consistently laid out and the GPU loop
# above only knows about subdirectories:
#
#   HW_FW_DIRS   subdirectories, copied whole (may be nested, e.g. intel/iwlwifi)
#   HW_FW_GLOBS  FLAT top-level files, which a subdir loop silently copies ZERO of
#
# That second arm is not a nicety. The 180 iwlwifi blobs (76 MB) do NOT live in
# /lib/firmware/iwlwifi/ -- they sit flat at the top level as
# iwlwifi-*.ucode.zst, so a vendor-directory loop would have bundled nothing at
# all for the one WiFi driver this image already had.
# cirrus/ is the speaker amplifier, not a radio. HP laptops drive their speakers
# through Cirrus CS35L41 amps hanging off the HDA codec (an ALC245 on the AMD
# machine), and CONFIG_SND_HDA_SCODEC_CS35L41{,_I2C,_SPI} are already =y -- only
# the blobs were missing, so the amp fell back to a default profile and the
# speakers stayed silent while AudioFlinger reported a perfectly healthy
# AUDIO_DEVICE_OUT_SPEAKER. 2.5 MB.
HW_FW_DIRS="${HW_FW_DIRS:-rtw88 rtw89 rtlwifi mediatek ath10k ath11k ath12k ath9k_htc brcm cypress qca rtl_bt ar3k rtl_nic intel/iwlwifi cirrus}"

# regulatory.db is the cheapest entry here and the easiest to miss. The kernel
# has CONFIG_CFG80211_REQUIRE_SIGNED_REGDB=y, and net/wireless/reg.c requests
# "regulatory.db" + "regulatory.db.p7s"; without them cfg80211 falls back to the
# built-in world domain, which makes most 5 GHz channels passive and 6 GHz
# unavailable. The symptom is "wifi connects but is slow, and the 5 GHz SSID is
# missing" -- which reads as a driver bug and is not one. 7.3 KB.
#
# intel/ibt-* is Intel Bluetooth. It is globbed rather than taking all of
# intel/, because that directory is 57 MB of which 26 MB is camera (ipu, vsc),
# audio (sof) and ISH firmware this image has no driver for.
HW_FW_GLOBS="${HW_FW_GLOBS:-regulatory.db regulatory.db.p7s iwlwifi-*.ucode* iwlwifi-*.pnvm* intel/ibt-* htc_9271.fw* htc_7010.fw* ath3k-1.fw* carl9170-1.fw* ar5523.bin*}"

# nouveau.modeset is now passed EXPLICITLY, and defaults to on.
#
# Leaving it out would already enable the driver -- nouveau_modeset defaults to
# -1 (auto) and nouveau_drm.c:1490 only turns that into 0 when
# drm_firmware_drivers_only() is true, i.e. when `nomodeset` is on the command
# line, which this image never passes. Stating it anyway is worth the eight
# characters: the boot log then shows what was asked for rather than what was
# defaulted to, so a boot that does not probe can be told apart from a boot that
# probed and failed without re-deriving the kernel's default.
#
# NOUVEAU_MODESET=0 in the environment puts the old workaround back for a
# machine whose GSP firmware is not in NVIDIA_FW_CHIPS. It is checked before the
# driver registers, so there is no probe and no firmware request at all --
# modprobe.blacklist would NOT work, because nouveau is built in.
NOUVEAU_MODESET="${NOUVEAU_MODESET:-1}"

# nouveau.atomic=1 is REQUIRED, not a tuning knob.
#
# nouveau keeps the atomic ioctl behind a module parameter that defaults OFF:
#     MODULE_PARM_DESC(atomic, "Expose atomic ioctl (default: disabled)");
#     static int nouveau_atomic = 0;                    nouveau_drm.c:106-108
#     if (nouveau_atomic)
#             driver_pci.driver_features |= DRIVER_ATOMIC;   nouveau_drm.c:882
# so without it the driver never advertises DRIVER_ATOMIC and
# drmSetClientCap(DRM_CLIENT_CAP_ATOMIC) fails. drm_hwcomposer is atomic-only,
# so that is fatal rather than a downgrade -- observed on an RTX 2000 Ada
# (AD107) where the kernel side was perfect (GSP 570.144 loaded, 16380 MiB VRAM,
# nouveaudrmfb primary) and userspace still went:
#     E drmhwc: Failed to set atomic cap -1
#     I drmhwc: No pipelines available. Creating null-display for headless mode
#     F SurfaceFlinger: output buffer not gpu writeable   <- abort, 13 times
# The SurfaceFlinger abort is downstream of the null display, not a gralloc bug:
# minigbm's dumb backend does grant BO_USE_RENDER_MASK|BO_USE_SCANOUT for
# ARGB/XRGB8888 (dumb_driver.c:38-39).
#
# The parameter is 0400 -- readable but not writable after boot -- so it has to
# be on the command line; there is no runtime way to set it.
NOUVEAU_ATOMIC="${NOUVEAU_ATOMIC:-1}"
NOUVEAU_ARG="nouveau.modeset=${NOUVEAU_MODESET} nouveau.atomic=${NOUVEAU_ATOMIC}"

# amdgpu.dcdebugmask=0x410 = DC_DISABLE_PSR (0x10) | DC_DISABLE_REPLAY (0x400),
# amd_shared.h. Both are eDP panel power features that act only on a STATIC
# screen and hand scanout back to the GPU when something moves -- the shape of
# the AMD Phoenix laptop fault where the desktop icons vanish while the mouse
# moves. Measurement put that fault below SurfaceFlinger: its composite is
# correct in every capture taken during movement, and it still flickers with
# every hardware plane disabled. The kernel log says PSR was never enabled on
# that panel ("PSR support 0"); Panel Replay, which DCN 3.1.4 is the first
# generation to default on, is the remaining candidate. UNCONFIRMED as the fix
# when written. amdgpu-only: on Intel/NVIDIA the driver binds no device and the
# parameter is inert, so one image still serves all three. Expanded on the
# `root=/dev/ram0 rw` line that every entry shares; never write it, or any '#',
# inside a linux line.
AMDGPU_ARG="amdgpu.dcdebugmask=0x410 amdgpu.runpm=0"

# VULKAN_HAL=none drops the Vulkan HAL from the boot, which is how a game that
# is Vulkan-only is put on OpenGL ES instead.
#
#     androidboot.vulkan_hal=none
#         -> ro.boot.vulkan_hal -> aopc_select_egl.sh publishes
#            vendor.aopc.vulkan_hal=none -> init has no trigger for "none", so
#            ro.hardware.vulkan is never set -> the Vulkan loader finds no HAL
#            -> a game that prefers Vulkan falls through to OpenGL ES.
#
# The renderer follows: with no HAL, aopc_select_egl.sh publishes
# vendor.aopc.mesa_renderer=none, so init does NOT set
# debug.mesa.loader.driver.override=zink either, and OpenGL ES runs on Mesa's
# NATIVE driver for the render GPU -- iris on Intel, radeonsi on AMD -- instead
# of being translated into Vulkan and back.
#
# The script only ever emits the two HAL names it has an ICD for, so "none" is
# the one value that is passed straight through (the forced-HAL branch drops
# "intel" on a machine whose render GPU is not i915 and otherwise keeps what it
# was given).
#
# The default is the port's own Vulkan path: ANV on the Intel card, for the
# apps that render through Vulkan (and for HWUI, which is on Vulkan).
#
# The GLES path is NOT zink: it is the card's own driver (iris on Intel,
# radeonsi on AMD, virgl on virtio-gpu), because the measurement says the
# translation layer costs 25-60% on vertex-bound work and buys nothing
# measurable in return
# (docs/reviews/2026-12-13-ponytail-audit-the-mesa-drivers.md).
# The old behaviour is still one command line away:
#     androidboot.aopc_mesa_renderer=zink
# and on an NVIDIA card the renderer is zink whatever this says, because
# nouveau's own GL driver is not an option on Turing and later. Forcing it
# changes nothing on a machine whose render GPU is not the Intel one -- the
# script drops a forced HAL that does not belong to the render GPU and
# derives the right one instead -- so the entry is the Vulkan path wherever
# there is a Vulkan driver and native GL where there is not.
#
# Set VULKAN_HAL=none to put the "Default Vulkan" entry on OpenGL ES, the
# way the old "A/B: GLES3 on AMD dGPU" entry did.
VULKAN_HAL_ARG="androidboot.vulkan_hal=intel"
[ "${VULKAN_HAL:-}" = "none" ] && \
    VULKAN_HAL_ARG="androidboot.vulkan_hal=none androidboot.aopc_mesa_renderer=none"

# amdgpu.runpm=0 disables the AMD driver's runtime power management, and with it
# the D3 suspend/resume cycle that killed a boot on 2026-11-13.
#
# The chain, measured on the HP Laptop 15q (Intel iGPU 00:02.0 + AMD Hawaii
# dGPU 01:00.0, bare metal): the port's own /vendor/bin/aopc_gpu_pm.sh wrote
# "auto" to the discrete card's power/control, the card suspended
# ("aopc-gpu-pm: card0: power/control=auto status=suspended"), the driver
# resumed it twice (the amdgpu GART is reprogrammed on every resume), and the
# machine was dead a minute later -- a hard kernel death with no Android-level
# trace at all. The same port on the same kernel in the KVM harness, where that
# script found only one GPU and did nothing, ran for 33 minutes.
#
# With runpm=0 the driver sets rpm_mode = AMDGPU_RUNPM_NONE and calls
# pm_runtime_forbid() (amdgpu_device.c:684, amdgpu_pmops_runtime_checks at
# amdgpu_drv.c:2834), so "auto" can no longer put the card into D3 at all. That
# is the belt to aopc_gpu_pm.sh's braces: the script is now opt-in
# (androidboot.aopc_gpu_pm=1) and skips a card with no reset method, and this
# parameter makes the D3 cycle impossible even if something else writes "auto".
#
# It is inert on Intel and NVIDIA, where amdgpu binds no device, so one image
# still serves all three. Expanded on the `root=/dev/ram0 rw` line that every
# entry shares; never write it, or any '#', inside a linux line.

# Settings > Model & hardware reads Build.getSerial(), which is a straight copy of
# ro.boot.serialno -> ro.serialno (system/core/init/property_service.cpp:1346), and a PC's
# command line has no serial at all. Give the tablet profile a plausible Samsung one.
#
# The command line wins over build.prop (init copies ro.boot.serialno into ro.serialno
# after the partition properties are loaded), so this is the serial the device reports.
# It has to be the same string as ro.serialno in
# android_17/device/aopc/aopc/aopc.mk: one serial, not two.
FAKE_SERIAL="R5CX70A1BCD"

# The verified-boot state the device reports. init takes ro.boot.verifiedbootstate
# from the command line in preference to build.prop, so the two have to agree --
# they did not: aopc.mk asks for "green" and two of the entries carried
# "androidboot.verifiedbootstate=orange" on the command line, which is what the
# device actually reported. The game's census reads it.
#
# This is an identity property, not a security claim: the port has no AVB and no
# locked bootloader, and it would be a lie if it were read as one.
VERIFIEDBOOT_STATE="green"

# The hardware name the device reports.
#
# init copies ro.boot.hardware into ro.hardware
# (system/core/init/property_service.cpp:1350), and the command line wins over
# build.prop, so this is the value of both -- and ro.hardware is what
# android.os.Build.HARDWARE is a copy of, so it is in every app's Build.
#
# It was "aopc", the port's own name: a phone's ro.hardware is the vendor's
# name for the chip ("qcom" on a Qualcomm phone -- measured on the reference
# phone, 2026-12-05, and the same in the reference presets), and "aopc" is a
# name no phone has ever answered to. The image cannot fix it -- ro.hardware
# is not a build property at all, it only exists on the command line -- so it
# is set here.
#
# The platform codename ("kalama" for the Snapdragon 8 Gen 2, the Galaxy Tab
# S9 Ultra's) is what ro.board.platform and ro.product.board carry, and that
# is where a phone puts it: the reference phone says ro.hardware=qcom and
# ro.board.platform=taro.
#
# It has to be the same string as ro.hardware in
# android_17/device/aopc/aopc/aopc.mk (where the runtime module's identity
# file sets it too): one hardware name, not two.
#
# AND IT IS NOT THE ONLY NAME THE PORT USES. This token selects THREE things,
# and the identity round broke two of them when it changed the value:
#
#   * libfstab's suffix. GetFstabPath() (system/fs/fs_mgr/libfstab/fstab.cpp)
#     tries "fstab_suffix" first and "hardware" second, and the suffix names
#     the fstab FILE: fstab.<suffix>. With the hardware name "kalama" it
#     looked for fstab.kalama, found nothing, and the first stage mounted
#     NOTHING: "First stage mount skipped (missing/incompatible/empty fstab in
#     device tree)" (first_stage_mount.cpp:102). Without /system there is no
#     /system/bin/init to exec, and the kernel panics. That is the panic the
#     2026-11-21 image died with, and it had nothing to do with the kernel
#     version or the firmware.
#
#   * init's device rc. The generic init.rc imports
#     /vendor/etc/init/hw/init.${ro.hardware}.rc, so the port's own rc
#     (init.aopc.rc) was never loaded either -- silently, and after the
#     panic: no mount_all for /data, no seed script, no collectors.
#
# So the port's own name is now spelled out where it belongs:
#   * FSTAB_SUFFIX (below) goes on the command line as
#     androidboot.fstab_suffix=aopc, which libfstab asks for FIRST.
#   * init.qcom.rc in the vendor partition imports init.aopc.rc, so the
#     identity's ro.hardware still finds the port's device rc.
HARDWARE_NAME="qcom"

# The fstab's suffix: the port's own name, and the name its fstab file
# carries. This is NOT the hardware name -- see above.
FSTAB_SUFFIX="aopc"

# Build the GPU firmware initramfs. See the NVIDIA GSP note above for why the
# firmware is delivered this way rather than linked into the kernel.
#
# The layout inside the archive is the kernel's search path with no leading
# slash -- lib/firmware/nvidia/<chip>/gsp/... -- because a cpio's members are
# relative and populate_rootfs unpacks them at /.
info "building GPU firmware initramfs"
FWROOT="$WORK/fwroot"
rm -rf "$FWROOT"
FW_COUNT=0
mkdir -p "$FWROOT/lib/firmware"
for vendor in $GPU_FW_VENDORS; do
    src="$GPU_FW_SRC/$vendor"
    if [[ ! -d "$src" ]]; then
        warn "no $vendor firmware at $src -- that vendor's GPUs will stall 60s per missing file"
        continue
    fi
    # -a keeps symlinks AS symlinks. linux-firmware leans on them heavily
    # (ad107 -> ad102, and ad102's gsp blob -> ga102's), and dereferencing here
    # would turn 4 shared GSP blobs into a copy per chip.
    cp -a "$src" "$FWROOT/lib/firmware/"

    # Version-named top-level directories under nvidia/ are NVIDIA's own
    # nvidia.ko userland blobs (615.78.08 was 595.84, next release will be
    # something else). nouveau only ever asks for nvidia/<chip>/..., so a
    # leading digit means unreachable -- prune by shape, never by name.
    if [[ "$vendor" = nvidia ]]; then
        for vdir in "$FWROOT/lib/firmware/nvidia"/[0-9]*; do
            [[ -d "$vdir" ]] || continue
            rm -rf "$vdir"
            ok "$vendor: pruned $(basename "$vdir") (version-named, unreachable by nouveau)"
        done
    fi

    # Count what was actually STAGED, not what is in $src -- after a prune the
    # source count overstates, and this number is what tells us at a glance
    # whether the archive still holds what the drivers need.
    dst="$FWROOT/lib/firmware/$vendor"
    n=$(find "$dst" -type f | wc -l)
    l=$(find "$dst" -type l | wc -l)
    FW_COUNT=$(( FW_COUNT + n + l ))
    ok "$vendor: $n files + $l links, $(du -sh --apparent-size "$dst" | cut -f1)"
done

# Radio firmware, both arms. Missing pieces are a warning, never fatal: a
# machine with no Realtek card does not care that rtw89/ was absent from the
# build host, and this must not stop an image being built.
for d in $HW_FW_DIRS; do
    src="$GPU_FW_SRC/$d"
    if [[ ! -d "$src" ]]; then
        warn "no firmware dir $d at $src -- that hardware will probe and fail"
        continue
    fi
    mkdir -p "$FWROOT/lib/firmware/$(dirname "$d")"
    cp -a "$src" "$FWROOT/lib/firmware/$(dirname "$d")/"
    dst="$FWROOT/lib/firmware/$d"
    n=$(find "$dst" -type f | wc -l); l=$(find "$dst" -type l | wc -l)
    FW_COUNT=$(( FW_COUNT + n + l ))
    ok "$d: $n files + $l links, $(du -sh --apparent-size "$dst" | cut -f1)"
done

for g in $HW_FW_GLOBS; do
    # Count first: an unmatched glob stays literal, and cp would then fail.
    #
    # Expand it as a bash glob under nullglob, NOT through `ls -d ... | wc -l`.
    # That form looked like a count and was a trap: on a glob with no match
    # `ls -d` exits 2, `pipefail` carries the 2 through `wc`, and `set -e`
    # kills the whole script on the assignment -- one line BEFORE the
    # `matches == 0` check that was written to handle exactly this case. The
    # image step then dies with no error text at all, after "ok intel/ibt-*",
    # and android-pc.img is silently left as the previous build. It bit on the
    # workstation on 2026-09-24, whose /lib/firmware has no htc_9271.fw. A
    # nullglob array has no exit status to propagate and no word-splitting to
    # disable, and it feeds cp and du the same list, so the count and the copy
    # can never disagree.
    shopt -s nullglob
    # shellcheck disable=SC2206
    files=( $GPU_FW_SRC/$g )
    shopt -u nullglob
    matches=${#files[@]}
    if (( matches == 0 )); then
        warn "no firmware matching $g -- that hardware will probe and fail"
        continue
    fi
    mkdir -p "$FWROOT/lib/firmware/$(dirname "$g")"
    cp -a "${files[@]}" "$FWROOT/lib/firmware/$(dirname "$g")/"
    FW_COUNT=$(( FW_COUNT + matches ))
    ok "$g: $matches files, $(du -shc --apparent-size "${files[@]}" | tail -1 | cut -f1)"
done

if (( FW_COUNT > 0 )); then
    # -H newc is the only format the kernel's initramfs unpacker accepts.
    ( cd "$FWROOT" && find . -print0 | cpio --null -o -H newc --quiet ) > "$WORK/gpufw.img"
    ok "gpufw.img $(du -h "$WORK/gpufw.img" | cut -f1) ($FW_COUNT files)"
    GPUFW_INITRD=" /gpufw.img"
else
    warn "no GPU firmware bundled; nouveau left disabled"
    NOUVEAU_ARG="nouveau.modeset=0"   # atomic is moot with the driver off
    GPUFW_INITRD=""
fi


info "building standalone GRUB EFI image"
# The DEFAULT is entry 0, the default Vulkan one.
#
# It was entry 2, the verbose one, until the owner booted the real laptop and
# said what the quiet one does there: it does not boot, and the verbose one
# does. The quiet boot is still there -- it is the "Normal Boot" item of every
# submenu now -- and it is still what the machine boots by itself.
#
# What the quiet entry was thought to be worth, for the record: it printed
# nothing to the screen AND omitted sysctl.kernel.dmesg_restrict=0, so
# aopc_kmsg_file.sh wrote every section of its report except the kernel log --
#
#     === /dev/kmsg unreadable (dmesg_restrict, needs CAP_SYSLOG) ===
#
# -- and a whole boot cycle produced no evidence at all. That happened twice on
# the AMD workstation. The other thing it lost was speed: loglevel=8 painted
# through fbcon is slow enough to be a nuisance on every ordinary boot.
#
# The verbose boot keeps loglevel=7 -- the owner's instruction, and the right
# level anyway: it shows the errors without the fbcon slowness of 8. It is the
# item that carries the early console and the two sysctl knobs that let the
# log capture write the kernel log.
# KERNEL_EXTRA_ARGS appends to every entry.
#
# The four entries, in order:
#
#   0  AOPC (Default Vulkan)   Vulkan (ANV, NVK or RADV), native GLES
#   1  AOPC (OpenGL)           OpenGL ES on the discrete AMD card, no Vulkan
#   2  AOPC (Nvidia GPU)       the discrete NVIDIA card (nouveau, NVK)
#   3  AOPC (AMD GPU)          the discrete AMD card (radeonsi, RADV)
#
# Each of them opens a submenu with the same two items, "Normal Boot"
# (loglevel=4) and "Verbose Boot" (loglevel=7).
#
# GRUB_DEFAULT still overrides the default: GRUB_DEFAULT=3 for the AMD card,
# GRUB_DEFAULT=0 for the default one.
#
# GRUB_TIMEOUT defaults to 20 so there is time to read the four entries and pick
# one before the default boots.
cat > "$WORK/grub.cfg" <<EOF
# 20 s, not 5. Five seconds auto-boots the default before anyone can read the
# menu, let alone pick another entry. That cost four boot cycles on the AMD
# laptop: the entry that ran the AMD I2C and GPIO drivers -- the only way to get
# speakers or a touchpad on that machine -- was never once selected, and every
# boot came back on the default with the drivers still blacklisted, which read
# as "the fix did not work" rather than "the entry was never chosen".
#
# The blacklist itself is gone from the whole menu now, so this can no longer
# happen by accident: see the AMD note below.
#
# set default is the "Default Mode" entry (0), not the verbose one (2). It was
# 2 until 2026-11-13, and that entry paints every printk straight into the EFI
# framebuffer (earlycon=efifb) at loglevel=7: on a permissive boot that is
# thousands of avc denials, each one a framebuffer scroll, and the machine
# reads as "stuck at the GRUB screen" for minutes. It was reported as exactly
# that -- a boot that never got past GRUB -- when the real cause was a boot
# that was only painting. The verbose entry is unchanged and still loglevel=7;
# it is now a choice instead of the default.
# The timeout is five seconds.  The port takes minutes to come back -- the
# boot, the framework and then the wifi -- so a long wait at the menu is
# dead time on every boot.  Five seconds is still enough to get into the
# menu (any key opens it) and to press 'e' on the entry, which is what
# the repair path needs: /bzImage.previous is one word away.
#
# set default is 0, the FIRST entry, and it boots on its own when the
# timeout runs out.
set timeout=${GRUB_TIMEOUT:-5}
set default=${GRUB_DEFAULT:-0}

# The ESP carries a volume label so GRUB finds it regardless of disk ordering.
search --no-floppy --label ANDROIDESP --set=root

# The menu is themed: the Elegant-grub2-themes wave/window/right/dark
# variant at 1080p, cut down to the AOPC icon and the green Android logo.
# The theme lives in the repository under grub-theme/ and is copied onto the
# ESP as /themes/grub-theme (see the ESP section below); this block is what
# makes GRUB use it.
#
# gfxmenu is the module that draws a theme, and it only takes the menu over
# when a fullscreen terminal output is active (grub-core/normal/menu.c), so
# gfxterm has to be loaded and selected. The theme's fonts are loaded before
# the menu is drawn: theme.txt asks for "Terminus Regular 14" and
# "Unifont Regular 16" by name, and a font that is not loaded is not drawn.
#
# gfxmode is set because the theme is the 1080p variant: without it GRUB asks
# the firmware for a text mode and paints the menu at whatever that mode is.
# gfxterm falls back to text on its own if the display cannot do 1920x1080.
#
# The block is guarded by the theme's own presence, so an ESP without it
# still gets the plain text menu instead of an error.
#
# console is NOT in terminal_output.  The console terminal prints the plain
# text menu into the screen (grub-core/normal/menu_text.c, print_entries),
# on top of the themed one -- that is the "the whole GRUB reloads" half of
# what the owner saw when a submenu opened: the whole menu was painted over
# the theme, again, every time.  gfxterm alone draws the theme and nothing
# else.  The keyboard is not affected: terminal_input is a separate list and
# still holds the EFI console (grub-core/term/efi/console.c registers the
# terminal for both directions), so GRUB's menu still takes the keyboard.
#
# theme is EXPORTED, and that is what makes a submenu themed.
#
# GRUB opens a fresh environment context when a submenu is shown
# (grub-core/normal/menu.c, grub_env_context_open() in grub_menu_execute_entry),
# and a new context copies only the variables that were EXPORTED
# (grub-core/normal/context.c, grub_env_new_context: "Copy exported
# variables"). The theme variable is set here and never exported, so it is
# invisible inside the submenu: the gfxmenu hook gives up (it wants the
# variable "theme" and does not find it, grub-core/gfxmenu/gfxmenu.c) and GRUB
# falls back to the plain
# text menu (grub-core/normal/menu_text.c) -- the submenu items came out with
# no theme at all. The main menu is drawn in the context that sets the
# variable, so it was themed, which is why only the submenu looked wrong.
if [ -f (\$root)/themes/grub-theme/theme.txt ]; then
    insmod all_video
    insmod gfxterm
    insmod gfxmenu
    insmod font
    insmod png
    insmod jpeg
    loadfont (\$root)/themes/grub-theme/terminus-14.pf2
    loadfont (\$root)/themes/grub-theme/unifont-16.pf2
    set gfxmode=1920x1080
    set theme=(\$root)/themes/grub-theme/theme.txt
    export theme
    terminal_output gfxterm
fi

# loglevel=4 on every entry that paints the screen, except the verbose one
# (loglevel=7).
#
# The kernel keeps writing to tty0 after SurfaceFlinger owns the display, and
# each message repaints part of the framebuffer underneath the compositor. With
# NVIDIA render offload running -- nouveau rendering, i915 scanning out -- that
# showed as constant flicker across the whole desktop, not just a scrolling
# corner. loglevel=7/8 with ignore_loglevel made it continuous.
#
# Nothing is lost by this: aopc_kmsg_vendor.sh streams /dev/kmsg to
# /data/vendor/pc/kmsg.txt from post-fs-data regardless of console level, so a
# failed boot still leaves the full kernel log on disk. loglevel only decides
# what gets PAINTED.
#
# The verbose item of each submenu is the one exception: it runs loglevel=7
# and adds earlycon=efifb, so the early boot is painted on the screen and can
# be photographed off it. The normal item of the same submenu is quiet.
#
# Default entry keeps the kernel console quiet.
#
# ttyS0 is an emulated 16550: every byte is a port write and therefore a VM
# exit. At loglevel=7 a permissive-mode boot emits thousands of avc denials
# (enough to hit "audit: backlog limit exceeded"), and pushing all of that
# through the UART starves the guest badly enough to trip Android's watchdog:
#     Watchdog: *** WATCHDOG KILLING SYSTEM PROCESS:
#               Blocked in handler on main thread (main) for 67s
# with no actual deadlock -- the main thread stack shows ordinary
# ULocale/Configuration/Resources work.
#
# The UART is not merely unused on the two verbose entries -- the 8250 driver
# is not built at all (config/aopc.fragment: "# CONFIG_SERIAL_8250 is not
# set"). A bare-metal PC has no serial header: the board may expose a COM
# port at 0x3F8 with nothing wired to it, so /dev/ttyS0 would exist and go
# nowhere while costing an IRQ per byte. A console that is never plugged in
# can only slow the boot down.
#
# Debugging does not lose anything by it. The adb port is fixed and open
# (33445), the kernel log is dumped to disk by aopc_kmsg_file.sh, and QEMU
# keeps its own virtio-console (hvc0/hvc1) for the harness. That is why
# neither verbose entry passes console=ttyS0 any more: with no 8250 driver
# in the kernel it would be a console= argument for a device that cannot
# exist, and it would read as "the serial console is still there" to anyone
# reading the menu.
#
# sysctl.kernel.dmesg_restrict=1 is on every entry.  It was 0 until
# 2026-12-12, and the reason it was 0 is worth keeping: it made the kernel
# log readable without CAP_SYSLOG, because the shell is an appdomain and may
# hold no capability, the machine has no serial header, and
# /proc/sys/kernel/dmesg_restrict is proc_security, which domain.te lets only
# init and vendor_init even READ.  So the setting could not be changed at
# runtime at all -- it had to be on the command line, before init starts, and
# the kernel parses sysctl.* itself (fs/proc/proc_sysctl.c,
# process_sysctl_arg).
#
# The cost was paid by the GAMES.  dmesg_restrict=0 lets EVERY app call the
# syslog(2) syscall and read the whole kernel log: the kernel addresses, the
# hardware detail (the display adapter's mode, the discrete GPU), and the
# port's own name in every line the port's own drivers print.  A phone's
# answer is 1 (CONFIG_SECURITY_DMESG_RESTRICT), so the port now answers like
# a phone.
#
# The developer does not lose the log.  adb root is on, so "adb shell dmesg"
# is a root shell with CAP_SYSLOG; /dev/kmsg is NOT gated by
# dmesg_restrict (it is gated by its own mode, 0640 root:log, and the port's
# own aopc_kmsg_vendor.sh reads it with the log group); and the pstore dump
# keeps the panic of a boot that did not come up.  The boot that does NOT
# come up is still the one the quiet entry used to throw away, and it cost
# two rounds of "the fix did not work" on the AMD workstation -- what changed
# is that its evidence is the screen and the pstore file, not a world
# readable log.
#
# sysctl.kernel.unprivileged_bpf_disabled=0 and sysctl.kernel.perf_event_paranoid=-1
# WERE on every entry until 2026-12-15, and they are gone from every entry now.
# They were the two kernel channels the port's own tracer runs on:
#
#   unprivileged_bpf_disabled -- the eBPF channel.  The kernel's default is 2
#       ("no unprivileged BPF at all"), because the tree's config has
#       CONFIG_BPF_UNPRIV_DEFAULT_OFF=y (linux/kernel/bpf/syscall.c:68).
#
#   perf_event_paranoid -- the perf-event channel, the one the BPF program is
#       attached through.  The kernel's default is 2, hardcoded
#       (linux/kernel/events/core.c:496).
#
# WHY THEY WENT.  Both are plain files an app can read:
# /proc/sys/kernel/perf_event_paranoid and
# /proc/sys/kernel/unprivileged_bpf_disabled, and the port runs permissive, so
# nothing stops the games from reading them (measured on the port as the
# game's own uid).  A phone answers 2 and 2.  The port was answering -1 and
# 0 -- "this device lets anybody trace anybody, and nobody has to ask".
# That is a live tell of the port's own kind, the same family as the eleven
# brand paths the path policy hides, and it was sitting in a file the
# anti-cheat can open.
#
# AND NOTHING WAS LOST.  The tracer does not need them: tools/aopc-ebpf/ runs
# as root over adb, and root is above both gates -- perf_allow_tracepoint()
# refuses only a user who is not perfmon_capable()
# (linux/kernel/events/core.c:14943).  Measured on the port with the two
# values at the kernel's own defaults: the program loads, attaches to the raw
# tracepoint and arms for the game's uid, exactly as it does with the old
# values.  The knobs were bought with a tell, and the tell was not worth the
# price.
#
# The kernel parses sysctl.* itself, before init starts
# (fs/proc/proc_sysctl.c, process_sysctl_arg), so a value on the command line
# is in force on a boot that never reaches init -- and unlike kptr_restrict,
# which init writes back to 2 (measured), nothing writes these two again.
# So the port now answers what a phone answers, and the tracer still runs.
#
# log_buf_len=4M is on every entry for the tracer: the kernel's default ring
# buffer is 256 KB (CONFIG_LOG_BUF_SHIFT=18), the tracer's own line limit is
# 20000 lines, and a traced game prints more than 256 KB -- so the early
# lines, which are the interesting ones, would be gone before anybody read
# the log.  4 MB holds the whole trace.
#
# loglevel=4 keeps warnings and above on the console; everything else is still
# in the ring buffer via dmesg. Logcat comes over virtio-console regardless,
# which is cheap. The "Normal Boot" item of each submenu runs loglevel=4 for
# that reason. "Verbose Boot" runs loglevel=7: earlycon paints every line, so
# level 7 costs a little time (level 8 crawled 0-5%), and it is the item that
# has to be readable when the boot goes wrong.
#
# NEVER put a '#' comment ANYWHERE inside a menuentry's or a submenu's
# braces, not even on its own line: backslash continuations merge the entry
# into one logical line first, so a '#' eats everything after it -- observed
# live: it silently dropped loglevel, earlycon, consoles AND ibt=off,
# leaving a default-loglevel boot with IBT still on and the identical CET
# oops (ThinkPad, 2026-10-08). A submenu block is the same trap with one
# more turn: the block is the entry's SOURCE CODE, so it is run as a script
# when the entry is chosen, and a '#' in it eats the rest of the block.
# Explanations live in comment blocks OUTSIDE the entries, like this one.
#
# No keep_bootcon on the verbose entry: keeping the efifb boot console
# registered after fbcon takes over makes BOTH paint every message -- efifb
# scrolls the EFI framebuffer its own way while fbcon scrolls normally, so
# the log visibly crawls from the top and the bottom at once (ThinkPad,
# 2026-10-08; /proc/consoles showed efifb0 with the B flag). Without it the
# boot console unregisters at fbcon handover and earlycon still covers the
# early phase it exists for.
# NO AMD BLACKLIST ANY MORE. There used to be one here --
# initcall_blacklist=amd_gpio_driver_init -- and this is why it is gone.
#
# Three AMD symbols (PINCTRL_AMD, I2C_AMD_MP2, I2C_DESIGNWARE_PCI) were the
# only kernel change between a build that booted the AMD laptop and one that
# hung with a black screen straight after the GRUB menu. The symptom fits
# pinctrl-amd: it registers GPIO interrupts after the console is up, and a
# stuck GPIO IRQ wedges the machine at exactly that point. The machine also
# NEEDS those drivers: the CS35L41 speaker amps and the SYNA3115/ELAN2513
# touchpad are I2C devices, and with the buses dead there is no sound and no
# touchpad.
#
# So the three were blacklisted at runtime -- a bisect that costs a reboot
# instead of a rebuild. And then nothing happened: four consecutive boots came
# back on the default with the blacklist still applied, because the entry that
# ran the drivers was never once selected. The hypothesis was never tested,
# because no log was ever captured from a hanging boot -- the boot never
# reaches Android and nothing on that machine persists a kernel log.
#
# Meanwhile the default entry has run WITHOUT the blacklist since 2026-10-24,
# and the machine boots with the touchpad and the speakers working. That is
# the opposite of what the blacklist was there to prevent. The AMD firmware
# (twelve amdgpu blobs, including the display microcontroller without which
# the GPU does not come up) and the AMD drivers are all in the kernel and all
# run now, on every entry.
#
# If the machine hangs again, the next step is a rebuild with
# I2C_DESIGNWARE_AMDPSP and I2C_PIIX4 added, or a one-off boot with
# KERNEL_EXTRA_ARGS=initcall_blacklist=amd_gpio_driver_init.
#
# DO NOT put earlycon=efifb on this entry, however tempting it is when a boot
# looks dead.
#
# earlycon=efifb writes each printk straight into the EFI framebuffer and
# scrolls it by moving the whole buffer through uncached MMIO. This file already
# notes ~35 ms a line on a 1920x1200 panel. On a 2560x1600 one that is 16 MB per
# scroll and it measures at roughly TWO SECONDS PER LINE -- a few hundred early
# messages is ten minutes of a machine that looks hung and is only painting.
# That cost a round trip: a boot was reported as "not booting" when it was
# almost certainly still going.
#
# androidboot.aopc_logs=1 is the cheap way to get the same information: the kernel
# ring buffer is dumped to /data/local/tmp/kmsg.txt once Android is up, with no
# console painting at all. Keep this entry quiet and read the disk.
#
# video= pins the QEMU display mode, and without it the guest sits at 640x480.
#
# virtio-gpu is told a preferred resolution by -device virtio-vga-gl,xres=,yres=
# and advertises it over EDID -- the guest confirms it negotiated the feature,
# "[drm] features: +virgl +edid" -- and then nothing applies it. fbcon comes up
# at "colour frame buffer device 80x30", which is 640x480, and the scanout stays
# there: measured with xwininfo, the QEMU window was 640x507 ten minutes into a
# boot while the device had been asked for 1824x1024. Android renders into
# whatever mode is set, so the boot animation and the whole UI were 640x480 and
# the window was small because the guest was small.
#
# Setting it here happens before any of that, and drm_hwcomposer inherits the
# mode rather than choosing one.
#
# Virtual-1 is the connector name for virtio-gpu: virtgpu_display.c registers
# DRM_MODE_CONNECTOR_VIRTUAL and drm_connector.c names that type "Virtual".
# Naming the connector rather than using the bare video=WxH form is what keeps
# this out of the way on real hardware, where the panel is eDP-1 and this
# argument matches nothing and is ignored.
#
# GUEST_MODE overrides it at image build time. 1920x1080 is the default: it is
# the panel the target hardware actually has, and at density 240 it is 1280x720dp
# -- a large-screen layout, not a phone one. It also replaced a 1600x900 default
# that left the desktop visibly cramped.
# TEMP: the default entry boots PERMISSIVE so the desktop flicker can be
# isolated live over adb (service call SurfaceFlinger / debugfs are denied to
# the shell under enforcing, and the laptop keyboard is too flaky to reach the
# permissive menu entry). Revert to enforcing once the flicker fix is baked in.
# NEVER put a '#' comment inside the linux line itself: GRUB treats it as a
# comment to end of line, which eats the trailing '\' and breaks the entry.
#
# proc_mem.force_override=always -- let /proc/pid/mem override a mapping's
# protection.
#
# The kernel asks one question about a write through /proc/pid/mem: may the
# writer override the target page's protection? linux/security/Kconfig ("Allow
# /proc/pid/mem access override") answers it with a choice, and this tree's
# default is PROC_MEM_FORCE_PTRACE -- only an ACTIVE ptrace tracer may
# override. That is the hardened default and it is right for Android's own
# debuggerd, but it silently breaks every injector that is not a tracer.
#
# Frida is such an injector. Its spawn path (17.24.3,
# src/linux/linux-host-session.vala, ZymbiotePatches.apply) writes the zymbiote
# payload straight into the zygote's read-only text through /proc/<zygote>/mem.
# It is not a tracer, so every one of those writes was refused with -EIO and
# 'frida -f' failed with "Failed to spawn: i/O error" for EVERY package, with
# no hint that the kernel was the problem. The identical write on a host
# kernel that keeps the traditional behaviour succeeds: the page is
# copy-on-written. Measured on the device before/after this flag: writing one
# page back into the zygote's r-xp boot.oat mapping went from
# "write error: I/O error" to 4096 bytes copied, and 'frida -f' went from
# "Failed to spawn: i/O error" to "Spawned 'com.android.settings'. Resuming
# main thread!".
#
# ALWAYS is the traditional Linux behaviour and is what a desktop kernel does;
# it is a boot-time override of the Kconfig choice (fs/proc/base.c,
# early_param("proc_mem.force_override")). The equivalent in-tree form is
# CONFIG_PROC_MEM_ALWAYS_FORCE=y in config/aopc.fragment, which needs a kernel
# rebuild. Either way the port wants the write to work: it is what makes
# 'frida -f' usable at all, and it is what gdb-style injection needs.
# The default entry now ENABLES pinctrl-amd (no amd_gpio blacklist), so a plain
# boot brings up the touchpad and the CS35L41 speakers along with the flicker
# fix. This is only sane because the CS35L41 firmware stall was root-caused and
# fixed: it was request_firmware() waiting the full 60s fallback on each missing
# spkid firmware variant, not slow I2C. With the kernel firmware timeout dropped
# to 5s the two amps bind in ~35s total instead of ~6 minutes, so the boot is
# fast. The earlier slow-default mistake stranded a user; that boot no longer
# exists. There is no entry with the blacklist any more: the verbose items
# differ from the normal ones in the log level and in the early console, not
# in what the kernel is allowed to touch.
# Kernel IBT (CET Indirect Branch Tracking) is off on both entries: our kernel
# builds with CONFIG_X86_KERNEL_IBT=y, but KernelSU's x86 syscall hooks hot-patch
# kernel text without ENDBR markers, which triple-faults CET-capable CPUs at
# ksu_syscall_hook_init ("Attempted to kill init", ThinkPad i3-1115G4). Verified
# by booting with a manual ibt=off. No-op where the CPU has no CET. Revisit if
# KSU ever ships CET-clean stubs.
# The menu is four entries, and every one of them opens a submenu with the
# same two items:
#
#     Normal Boot     loglevel=4, the quiet one
#     Verbose Boot    loglevel=7, and the early console with it
#
# The four are the renderer's choice, and the submenu is the verbosity:
#
#   0  AOPC (Default Vulkan)   Vulkan (ANV, NVK or RADV), native GLES
#   1  AOPC (OpenGL)           OpenGL ES on the discrete AMD card, no Vulkan
#   2  AOPC (Nvidia GPU)       the discrete NVIDIA card (nouveau, NVK)
#   3  AOPC (AMD GPU)          the discrete AMD card (radeonsi, RADV)
#
# WHY THE SUBMENU IS A TOP-LEVEL COMMAND
#
# "menuentry" and "submenu" are the same function in GRUB
# (grub-core/commands/menuentry.c): both are block commands that add an entry
# to the menu being built, and the block is not run then -- it is stored as
# the entry's source code and run when the entry is chosen. "submenu" only
# sets a flag on the entry, and the flag is what makes GRUB run that source
# in a NEW menu context and then show that menu.
#
# So the submenu is a top-level "submenu" command, which is the form
# grub-mkconfig emits, and NOT a "menuentry" with a "submenu" inside it. The
# nested form was measured wrong first: it puts a SECOND entry with the same
# title in the list (the menuentry has no boot command of its own, so it is
# an entry that only opens another entry), and the menu grows an extra line
# for every one that is pressed.
#
# WHY THE DEFAULT STILL BOOTS THE MACHINE
#
# GRUB's "default" is a NUMBER and not a title: run_menu() resolves it with
# get_entry_number() (grub-core/normal/menu.c), so it picks an entry of the
# menu being drawn. Entry 0 is "AOPC (Default Vulkan)", which is a menu with
# no boot command of its own -- it opens its submenu. When the timeout fires,
# grub_menu_execute_entry() runs the entry with auto_boot set, and for an
# entry with a submenu that means: draw the submenu with the timeout zeroed
# and boot its first item. So default=0 boots "AOPC (Default
# Vulkan)/Normal Boot" -- what the old "AOPC x86 (Default Mode)" booted, and
# the machine still boots itself.
#
# Pressing Enter on one of the four opens its submenu with the ordinary
# timeout, and ESC goes back out of it: the same code path, with nested=1.
# gfxmenu draws the submenu with the same theme in the same panel --
# menu_init() calls the gfxmenu hook with the nested flag set, and the
# theme's list component draws whatever menu it is handed.
#
# "AOPC (Default Vulkan)": the port's normal path -- the Vulkan HAL of the
# render GPU (ANV on Intel, NVK on NVIDIA, RADV on AMD) and the card's own
# GL driver for the GLES path.
#
# The HAL is forced to intel, and that is what the old "AOPC x86 (Verbose
# Mode)" entry did. Forcing it changes nothing on a machine whose render GPU
# is not the Intel one: aopc_select_egl.sh drops a forced HAL that does not
# belong to the render GPU and derives the right one instead, so this entry
# is the Vulkan path wherever there is a Vulkan driver and native GL where
# there is not.
#
# The renderer is NOT forced: the port does not override Mesa's driver
# choice any more (aopc_select_egl.sh), because the card's own driver beat
# zink over ANV by 25-60% on vertex-bound work, measured on the live port.
# A Vulkan game talks to the HAL directly, so it gets Vulkan either way.
# The menu is four entries, and every one of them opens a submenu with the
# same two items:
#
#     Normal Boot     loglevel=4, the quiet one
#     Verbose Boot    loglevel=7, and the early console with it
#
# The four are the renderer's choice, and the submenu is the verbosity:
#
#   0  AOPC (Default Vulkan)   Vulkan (ANV, NVK or RADV), native GLES
#   1  AOPC (OpenGL)           OpenGL ES on the discrete AMD card, no Vulkan
#   2  AOPC (Nvidia GPU)       the discrete NVIDIA card (nouveau, NVK)
#   3  AOPC (AMD GPU)          the discrete AMD card (radeonsi, RADV)
#
# WHY THE DEFAULT STILL BOOTS THE MACHINE
#
# GRUB's "default" is a NUMBER and not a title: run_menu() resolves it with
# get_entry_number() (grub-core/normal/menu.c), so it picks an entry of the
# menu being drawn. Entry 0 is "AOPC (Default Vulkan)", which is a menu with
# no boot command of its own -- it opens its submenu. When the timeout fires,
# grub_menu_execute_entry() runs the entry with auto_boot set, and for an
# entry with a submenu that means: draw the submenu with the timeout zeroed
# and boot its first item. So default=0 boots "AOPC (Default
# Vulkan)/Normal Boot" -- what the old "AOPC x86 (Default Mode)" booted, and
# the machine still boots itself.
#
# Pressing Enter on one of the four opens its submenu with the ordinary
# timeout, and ESC goes back out of it: the same code path, with nested=1.
# gfxmenu draws the submenu with the same theme in the same panel --
# menu_init() calls the gfxmenu hook with the nested flag set, and the
# theme's list component draws whatever menu it is handed.
#
# "AOPC (Default Vulkan)": the port's normal path -- the Vulkan HAL of the
# render GPU (ANV on Intel, NVK on NVIDIA, RADV on AMD) and the card's own
# GL driver for the GLES path.
#
# The HAL is forced to intel, and that is what the old "AOPC x86 (Verbose
# Mode)" entry did. Forcing it changes nothing on a machine whose render GPU
# is not the Intel one: aopc_select_egl.sh drops a forced HAL that does not
# belong to the render GPU and derives the right one instead, so this entry
# is the Vulkan path wherever there is a Vulkan driver and native GL where
# there is not.
#
# The renderer is NOT forced: the port does not override Mesa's driver
# choice any more (aopc_select_egl.sh), because the card's own driver beat
# zink over ANV by 25-60% on vertex-bound work, measured on the live port.
# A Vulkan game talks to the HAL directly, so it gets Vulkan either way.
submenu "AOPC (Default Vulkan)" --class aopc {
    menuentry "Normal Boot" --class aopc {
        echo "Starting AOPC (Default Vulkan, normal boot) ..."
        linux  /bzImage root=/dev/ram0 rw ${AMDGPU_ARG} \\
               androidboot.hardware=${HARDWARE_NAME} \\
               androidboot.fstab_suffix=${FSTAB_SUFFIX} \\
               androidboot.boot_part_uuid=$ESP_PARTUUID \\
               androidboot.serialno=${FAKE_SERIAL} \\
               androidboot.verifiedbootstate=${VERIFIEDBOOT_STATE} \\
               androidboot.selinux=permissive ${VULKAN_HAL_ARG} \\
               video=Virtual-1:${GUEST_MODE:-1920x1080}@60 \\
               ${NOUVEAU_ARG} \\
               sysctl.kernel.dmesg_restrict=1 \\
               log_buf_len=4M \\
               aopc_release=6.6.75-android17-11-00034-g8f3c1d9a2b-ab12345678 \\
               aopc_fake_uname \\
               aopc_fake_cpuinfo \\
               aopc_maps_filter=1 \\
               sysctl.kernel.kptr_restrict=0 \\
               proc_mem.force_override=always \\
               printk.devkmsg=on \\
               androidboot.aopc_logs=1 \\
               ibt=off \\
               console=tty0 loglevel=4 ${KERNEL_EXTRA_ARGS:-}
        initrd /ramdisk.img${GPUFW_INITRD}
    }
    menuentry "Verbose Boot" --class aopc {
        echo "Starting AOPC (Default Vulkan, verbose boot) ..."
        linux  /bzImage root=/dev/ram0 rw ${AMDGPU_ARG} \\
               androidboot.hardware=${HARDWARE_NAME} \\
               androidboot.fstab_suffix=${FSTAB_SUFFIX} \\
               androidboot.boot_part_uuid=$ESP_PARTUUID \\
               androidboot.serialno=${FAKE_SERIAL} \\
               androidboot.verifiedbootstate=${VERIFIEDBOOT_STATE} \\
               androidboot.selinux=permissive ${VULKAN_HAL_ARG} \\
               video=Virtual-1:${GUEST_MODE:-1920x1080}@60 \\
               ${NOUVEAU_ARG} \\
               sysctl.kernel.dmesg_restrict=1 \\
               log_buf_len=4M \\
               aopc_release=6.6.75-android17-11-00034-g8f3c1d9a2b-ab12345678 \\
               aopc_fake_uname \\
               aopc_fake_cpuinfo \\
               aopc_maps_filter=1 \\
               sysctl.kernel.kptr_restrict=0 \\
               proc_mem.force_override=always \\
               loglevel=7 printk.devkmsg=on \\
               androidboot.aopc_logs=1 \\
               earlycon=efifb \\
               ibt=off \\
               console=tty0 ${KERNEL_EXTRA_ARGS:-}
        initrd /ramdisk.img${GPUFW_INITRD}
    }
}


# "AOPC (OpenGL)": the game on OpenGL ES, on the discrete AMD card.
#
# TWO flags, and they are the pair that a Vulkan-only game needs to run on the
# discrete card:
#
#     androidboot.vulkan_hal=none
#         no Vulkan HAL at all, so the game falls through to OpenGL ES (see
#         VULKAN_HAL_ARG above).
#
#     androidboot.aopc_render_gpu=offload
#         aopc_select_egl.sh picks the card with NO CONNECTORS and that is not
#         the boot VGA device as the RENDER card, and publishes
#         drm.gpu.vendor_name=amdgpu, which is the one property Mesa's
#         platform_android.c reads to choose the DRM device. So Mesa renders on
#         the discrete AMD card through radeonsi, while minigbm keeps allocating
#         the scanout buffers on the card that has the panel.
#
# It matters because this entry forces androidboot.vulkan_hal=none: the port
# builds RADV now (Mesa is configured with -Dvulkan-drivers="nouveau intel
# amd"), so an AMD render GPU COULD have a Vulkan HAL -- but this entry asks
# for none, and a Vulkan-only game can never reach it. On the OpenGL path it
# can.
#
# This is the old "AOPC x86 (A/B: GLES3 on AMD dGPU)" entry, and the old
# "AOPC x86 (Mitigations=off)" entry is gone: the owner's four entries are
# the renderer's choice, and the CPU mitigations are not part of that choice.
submenu "AOPC (OpenGL)" --class aopc {
    menuentry "Normal Boot" --class aopc {
        echo "Starting AOPC (OpenGL, normal boot) ..."
        linux  /bzImage root=/dev/ram0 rw ${AMDGPU_ARG} \\
               androidboot.hardware=${HARDWARE_NAME} \\
               androidboot.fstab_suffix=${FSTAB_SUFFIX} \\
               androidboot.boot_part_uuid=$ESP_PARTUUID \\
               androidboot.serialno=${FAKE_SERIAL} \\
               androidboot.verifiedbootstate=${VERIFIEDBOOT_STATE} \\
               androidboot.selinux=permissive \\
               androidboot.vulkan_hal=none \\
               androidboot.aopc_mesa_renderer=none \\
               androidboot.aopc_render_gpu=offload \\
               video=Virtual-1:${GUEST_MODE:-1920x1080}@60 \\
               ${NOUVEAU_ARG} \\
               sysctl.kernel.dmesg_restrict=1 \\
               log_buf_len=4M \\
               aopc_release=6.6.75-android17-11-00034-g8f3c1d9a2b-ab12345678 \\
               aopc_fake_uname \\
               aopc_fake_cpuinfo \\
               aopc_maps_filter=1 \\
               sysctl.kernel.kptr_restrict=0 \\
               proc_mem.force_override=always \\
               printk.devkmsg=on \\
               androidboot.aopc_logs=1 \\
               ibt=off \\
               console=tty0 loglevel=4 ${KERNEL_EXTRA_ARGS:-}
        initrd /ramdisk.img${GPUFW_INITRD}
    }
    menuentry "Verbose Boot" --class aopc {
        echo "Starting AOPC (OpenGL, verbose boot) ..."
        linux  /bzImage root=/dev/ram0 rw ${AMDGPU_ARG} \\
               androidboot.hardware=${HARDWARE_NAME} \\
               androidboot.fstab_suffix=${FSTAB_SUFFIX} \\
               androidboot.boot_part_uuid=$ESP_PARTUUID \\
               androidboot.serialno=${FAKE_SERIAL} \\
               androidboot.verifiedbootstate=${VERIFIEDBOOT_STATE} \\
               androidboot.selinux=permissive \\
               androidboot.vulkan_hal=none \\
               androidboot.aopc_mesa_renderer=none \\
               androidboot.aopc_render_gpu=offload \\
               video=Virtual-1:${GUEST_MODE:-1920x1080}@60 \\
               ${NOUVEAU_ARG} \\
               sysctl.kernel.dmesg_restrict=1 \\
               log_buf_len=4M \\
               aopc_release=6.6.75-android17-11-00034-g8f3c1d9a2b-ab12345678 \\
               aopc_fake_uname \\
               aopc_fake_cpuinfo \\
               aopc_maps_filter=1 \\
               sysctl.kernel.kptr_restrict=0 \\
               proc_mem.force_override=always \\
               loglevel=7 printk.devkmsg=on \\
               androidboot.aopc_logs=1 \\
               earlycon=efifb \\
               ibt=off \\
               console=tty0 ${KERNEL_EXTRA_ARGS:-}
        initrd /ramdisk.img${GPUFW_INITRD}
    }
}


# "AOPC (Nvidia GPU)": a laptop with a discrete NVIDIA card (RTX 4060 and up).
# ONE flag, and it is the flag that matters:
#
#     androidboot.aopc_render_gpu=offload
#
# aopc_select_egl.sh reads that as ro.boot.aopc_render_gpu and, only when it
# equals "offload", looks for a second card to RENDER on while the display card
# keeps scanning out. It picks the offload target by physical facts, not by
# vendor list: the card must have a render node, must have NO CONNECTORS AT ALL,
# and must not be the boot VGA device.
#
# That is safe on both kinds of machine, which is why it is one entry:
#
#   MUXLESS (Optimus-style, dGPU has no connectors) -- the offload card is
#     found, and you get PRIME render offload: nouveau renders, the iGPU scans
#     out. minigbm allocates on the display card, Mesa renders on the add-in
#     card, and the buffers stay shareable because minigbm is built with
#     -DDRV_PC_FORCE_LINEAR.
#
#   MUXED (Legion 16 in discrete mode, dGPU has the connectors and IS boot VGA)
#     -- the offload card does not qualify, so the script falls through to the
#     display card and nouveau drives everything. Same entry, no special case.
#
# ro.boot.vulkan_hal is deliberately NOT forced here. The script already derives
# the Vulkan HAL from the render GPU it picked (nouveau -> NVK, anything else ->
# none), and NVK must not be chosen when there is no nouveau device: it would
# open, fail to find one, and the Vulkan loader never falls through to a second
# HAL. Forcing it would break the same entry on a machine with no NVIDIA card.
#
# NOUVEAU_ARG and ibt=off are on this entry for the same reason as the other
# two. ibt=off is load-bearing: the CET kernel plus built-in KernelSU
# triple-faults without it.
submenu "AOPC (Nvidia GPU)" --class aopc {
    menuentry "Normal Boot" --class aopc {
        echo "Starting AOPC (Nvidia GPU, normal boot) ..."
        linux  /bzImage root=/dev/ram0 rw ${AMDGPU_ARG} \\
               androidboot.hardware=${HARDWARE_NAME} \\
               androidboot.fstab_suffix=${FSTAB_SUFFIX} \\
               androidboot.boot_part_uuid=$ESP_PARTUUID \\
               androidboot.serialno=${FAKE_SERIAL} \\
               androidboot.verifiedbootstate=${VERIFIEDBOOT_STATE} \\
               androidboot.selinux=permissive \\
               androidboot.aopc_render_gpu=offload \\
               video=Virtual-1:${GUEST_MODE:-1920x1080}@60 \\
               ${NOUVEAU_ARG} \\
               sysctl.kernel.dmesg_restrict=1 \\
               log_buf_len=4M \\
               aopc_release=6.6.75-android17-11-00034-g8f3c1d9a2b-ab12345678 \\
               aopc_fake_uname \\
               aopc_fake_cpuinfo \\
               aopc_maps_filter=1 \\
               sysctl.kernel.kptr_restrict=0 \\
               proc_mem.force_override=always \\
               printk.devkmsg=on \\
               androidboot.aopc_logs=1 \\
               ibt=off \\
               console=tty0 loglevel=4 ${KERNEL_EXTRA_ARGS:-}
        initrd /ramdisk.img${GPUFW_INITRD}
    }
    menuentry "Verbose Boot" --class aopc {
        echo "Starting AOPC (Nvidia GPU, verbose boot) ..."
        linux  /bzImage root=/dev/ram0 rw ${AMDGPU_ARG} \\
               androidboot.hardware=${HARDWARE_NAME} \\
               androidboot.fstab_suffix=${FSTAB_SUFFIX} \\
               androidboot.boot_part_uuid=$ESP_PARTUUID \\
               androidboot.serialno=${FAKE_SERIAL} \\
               androidboot.verifiedbootstate=${VERIFIEDBOOT_STATE} \\
               androidboot.selinux=permissive \\
               androidboot.aopc_render_gpu=offload \\
               video=Virtual-1:${GUEST_MODE:-1920x1080}@60 \\
               ${NOUVEAU_ARG} \\
               sysctl.kernel.dmesg_restrict=1 \\
               log_buf_len=4M \\
               aopc_release=6.6.75-android17-11-00034-g8f3c1d9a2b-ab12345678 \\
               aopc_fake_uname \\
               aopc_fake_cpuinfo \\
               aopc_maps_filter=1 \\
               sysctl.kernel.kptr_restrict=0 \\
               proc_mem.force_override=always \\
               loglevel=7 printk.devkmsg=on \\
               androidboot.aopc_logs=1 \\
               earlycon=efifb \\
               ibt=off \\
               console=tty0 ${KERNEL_EXTRA_ARGS:-}
        initrd /ramdisk.img${GPUFW_INITRD}
    }
}


# "AOPC (AMD GPU)": a laptop with a discrete AMD card -- the HP 15q's
# Radeon, and any Optimus-style machine with an AMD add-in.
#
# ONE flag, and it is the same flag the NVIDIA entry uses:
#
#     androidboot.aopc_render_gpu=offload
#
# aopc_select_egl.sh reads that as ro.boot.aopc_render_gpu and, only when it
# equals "offload", looks for a second card to RENDER on while the display card
# keeps scanning out. It picks the offload target by physical facts, not by
# vendor list: the card must have a render node, must have NO CONNECTORS AT ALL,
# and must not be the boot VGA device. So the same entry covers both shapes:
#   MUXLESS (the HP 15q: i915 00:02.0 is boot VGA and drives the panel,
#     amdgpu 01:00.0 has no connectors at all) -- the offload card is found,
#     and you get render offload: the AMD card renders, the iGPU scans out.
#
#   MUXED (an AMD laptop in discrete mode, where the dGPU has the connectors
#     and IS boot VGA) -- the offload card does not qualify, the script falls
#     through to the display card, and the AMD card drives everything. Same
#     entry, no special case.
#
# The AMD render path is NATIVE GL (Mesa's radeonsi), and the Vulkan half
# follows the render GPU: this entry does not force a HAL, so the script
# derives one from the card -- RADV (vulkan.amd.so) on AMD, which is built
# without LLVM -- and the GLES path stays on radeonsi. The "AMD GPU" label is
# what it says: it moves the rendering to the AMD card.
#
# NOUVEAU_ARG is deliberately NOT here, the other way round from the NVIDIA
# entry: nouveau.modeset=1 makes nouveau drive an NVIDIA card, and this entry
# is for the machine that has no NVIDIA card.
#
# AMDGPU_ARG carries amdgpu.runpm=0, so the discrete AMD card stays in D0
# instead of being runtime-suspended: a D3 cycle of a card with no FLR is
# one-way, and on the HP 15q the card suspended and resumed twice inside the
# first minute of the boot.
submenu "AOPC (AMD GPU)" --class aopc {
    menuentry "Normal Boot" --class aopc {
        echo "Starting AOPC (AMD GPU, normal boot) ..."
        linux  /bzImage root=/dev/ram0 rw ${AMDGPU_ARG} \\
               androidboot.hardware=${HARDWARE_NAME} \\
               androidboot.fstab_suffix=${FSTAB_SUFFIX} \\
               androidboot.boot_part_uuid=$ESP_PARTUUID \\
               androidboot.serialno=${FAKE_SERIAL} \\
               androidboot.verifiedbootstate=${VERIFIEDBOOT_STATE} \\
               androidboot.selinux=permissive \\
               androidboot.aopc_render_gpu=offload \\
               video=Virtual-1:${GUEST_MODE:-1920x1080}@60 \\
               sysctl.kernel.dmesg_restrict=1 \\
               log_buf_len=4M \\
               aopc_release=6.6.75-android17-11-00034-g8f3c1d9a2b-ab12345678 \\
               aopc_fake_uname \\
               aopc_fake_cpuinfo \\
               aopc_maps_filter=1 \\
               sysctl.kernel.kptr_restrict=0 \\
               proc_mem.force_override=always \\
               printk.devkmsg=on \\
               androidboot.aopc_logs=1 \\
               ibt=off \\
               console=tty0 loglevel=4 ${KERNEL_EXTRA_ARGS:-}
        initrd /ramdisk.img${GPUFW_INITRD}
    }
    menuentry "Verbose Boot" --class aopc {
        echo "Starting AOPC (AMD GPU, verbose boot) ..."
        linux  /bzImage root=/dev/ram0 rw ${AMDGPU_ARG} \\
               androidboot.hardware=${HARDWARE_NAME} \\
               androidboot.fstab_suffix=${FSTAB_SUFFIX} \\
               androidboot.boot_part_uuid=$ESP_PARTUUID \\
               androidboot.serialno=${FAKE_SERIAL} \\
               androidboot.verifiedbootstate=${VERIFIEDBOOT_STATE} \\
               androidboot.selinux=permissive \\
               androidboot.aopc_render_gpu=offload \\
               video=Virtual-1:${GUEST_MODE:-1920x1080}@60 \\
               sysctl.kernel.dmesg_restrict=1 \\
               log_buf_len=4M \\
               aopc_release=6.6.75-android17-11-00034-g8f3c1d9a2b-ab12345678 \\
               aopc_fake_uname \\
               aopc_fake_cpuinfo \\
               aopc_maps_filter=1 \\
               sysctl.kernel.kptr_restrict=0 \\
               proc_mem.force_override=always \\
               loglevel=7 printk.devkmsg=on \\
               androidboot.aopc_logs=1 \\
               earlycon=efifb \\
               ibt=off \\
               console=tty0 ${KERNEL_EXTRA_ARGS:-}
        initrd /ramdisk.img${GPUFW_INITRD}
    }
}

EOF

# What gets embedded is a loader, not the menu.
#
# grub-mkstandalone bakes its config into the EFI binary, so a menu embedded
# here is unreachable to anything that is not rebuilding the image -- and
# aopc_install.sh has to edit the menu: the installed system needs its own
# boot_part_uuid, and it must not keep offering to install itself over its own
# disk. It was written to sed an ESP grub.cfg that this script never actually
# wrote, so the install died on "no grub.cfg on the copied ESP".
#
# So embed six lines that find the ESP by label and hand control to the real
# grub.cfg sitting on it, and ship the menu as a plain file. That also means the
# kernel command line can be edited on a written stick without a rebuild.
cat > "$WORK/grub-embed.cfg" <<'EOFEMBED'
search --no-floppy --label ANDROIDESP --set=root
if [ -f ($root)/grub.cfg ]; then
    configfile ($root)/grub.cfg
else
    echo "ANDROIDESP has no grub.cfg -- cannot boot."
    sleep 30
fi
EOFEMBED

$GRUB_MKSTANDALONE --grub-mkimage="$GRUB_MKIMAGE" -O x86_64-efi -o "$WORK/bootx64.efi" \
    --modules="part_gpt fat ext2 normal linux echo all_video test true sleep search search_label configfile gzio" \
    --fonts= --themes= --locales= \
    -d "$GRUB_MODULES/" \
    "boot/grub/grub.cfg=$WORK/grub-embed.cfg" 2>/dev/null
ok "bootx64.efi $(du -h "$WORK/bootx64.efi" | cut -f1) (loader; menu is grub.cfg on the ESP)"

# ------------------------------------------------------------------- ESP ----
info "building ESP (FAT32, ${ESP_MB} MiB)"
rm -f "$WORK/esp.img"
truncate -s "${ESP_MB}M" "$WORK/esp.img"
mformat -i "$WORK/esp.img" -F -v ANDROIDESP ::
mmd    -i "$WORK/esp.img" ::/EFI ::/EFI/BOOT
mcopy  -i "$WORK/esp.img" "$WORK/bootx64.efi" ::/EFI/BOOT/BOOTX64.EFI
mcopy  -i "$WORK/esp.img" "$BZIMAGE"          ::/bzImage
mcopy  -i "$WORK/esp.img" "$RAMDISK"          ::/ramdisk.img
mcopy  -i "$WORK/esp.img" "$WORK/grub.cfg"    ::/grub.cfg

# The menu theme, onto the ESP as /themes/grub-theme. The files are listed
# one by one rather than copied with -s, so the tree's README.md and LICENSE
# stay out of the boot partition and the set of assets is exactly what the
# menu's theme.txt asks for.
[[ -d "$GRUB_THEME_SRC" ]] || die "no GRUB theme at $GRUB_THEME_SRC"
mmd    -i "$WORK/esp.img" ::/themes
mmd    -i "$WORK/esp.img" ::/themes/$GRUB_THEME_ESP
mmd    -i "$WORK/esp.img" ::/themes/$GRUB_THEME_ESP/icons
mcopy  -i "$WORK/esp.img" \
        "$GRUB_THEME_SRC/theme.txt" "$GRUB_THEME_SRC/background.jpg" \
        "$GRUB_THEME_SRC/info.png" "$GRUB_THEME_SRC/select_c.png" \
        "$GRUB_THEME_SRC/select_e.png" "$GRUB_THEME_SRC/select_w.png" \
        "$GRUB_THEME_SRC/terminus-14.pf2" "$GRUB_THEME_SRC/unifont-16.pf2" \
        "$GRUB_THEME_SRC/logo.png" ::/themes/$GRUB_THEME_ESP/
mcopy  -i "$WORK/esp.img" "$GRUB_THEME_SRC/icons/aopc.png" ::/themes/$GRUB_THEME_ESP/icons/
ok "ESP: GRUB theme ($GRUB_THEME_ESP)"
[[ -n "$GPUFW_INITRD" ]] && mcopy -i "$WORK/esp.img" "$WORK/gpufw.img" ::/gpufw.img
ok "ESP populated: BOOTX64.EFI, grub.cfg, bzImage, ramdisk.img${GPUFW_INITRD:+, gpufw.img}"

# ------------------------------------------------------- partition images ----
info "preparing partition images"
unsparse "$SYSTEM_IMG" "$WORK/system.raw"
unsparse "$VENDOR_IMG" "$WORK/vendor.raw"
ok "system $(du -h "$WORK/system.raw" | cut -f1), vendor $(du -h "$WORK/vendor.raw" | cut -f1)"

rm -f "$WORK/metadata.raw"
truncate -s "${METADATA_MB}M" "$WORK/metadata.raw"
mke2fs -q -t ext4 -L metadata "$WORK/metadata.raw" >/dev/null 2>&1
ok "metadata ${METADATA_MB} MiB (empty ext4)"

USERDATA_MB=$(( DISK_SIZE_MB - ESP_MB - SYSTEM_MB - VENDOR_MB - METADATA_MB - 16 ))
rm -f "$WORK/userdata.raw"
truncate -s "${USERDATA_MB}M" "$WORK/userdata.raw"
mke2fs -q -t ext4 -L userdata "$WORK/userdata.raw" >/dev/null 2>&1
ok "userdata ${USERDATA_MB} MiB (empty ext4)"

# ------------------------------------------------------------------ disk ----
# Partition NAMES here are what become /dev/block/by-name/* via the kernel's
# EFI partition support -- they must match fstab.aopc.
info "creating disk image ${DISK_SIZE_MB} MiB"
rm -f "$DISK"
truncate -s "${DISK_SIZE_MB}M" "$DISK"

# The partition table is written LAST.
#
# It was written first until 2026-12-11, and the partition images, written
# over it afterwards, left the image's PRIMARY GPT header gone: the backup
# was intact, so the real firmware fell back to it and the port booted, but
# OVMF does not, and the image did not boot in QEMU at all ("No bootable
# option or device was found").  A table that is written last cannot be
# written over by a partition image, and the check below is what keeps a
# broken table from reaching a stick.
#
# The offsets are the same numbers sgdisk is asked for below: the images go
# in before the table exists, so the offsets cannot be read back from it.
ESP_START_MIB=1
SYSTEM_START_MIB=$(( ESP_START_MIB + ESP_MB ))
VENDOR_START_MIB=$(( SYSTEM_START_MIB + SYSTEM_MB ))
METADATA_START_MIB=$(( VENDOR_START_MIB + VENDOR_MB ))
USERDATA_START_MIB=$(( METADATA_START_MIB + METADATA_MB ))

# write_part <name> <image> <start_mib>
write_part() {
    local name=$1 src=$2 start_mib=$3 sector
    sector=$(( start_mib * 2048 ))
    dd if="$src" of="$DISK" bs=512 seek="$sector" conv=notrunc,sparse status=none
    ok "$(printf '%-9s' "$name") -> sector $sector"
}

info "writing partitions"
write_part esp      "$WORK/esp.img"      "$ESP_START_MIB"
write_part system   "$WORK/system.raw"   "$SYSTEM_START_MIB"
write_part vendor   "$WORK/vendor.raw"   "$VENDOR_START_MIB"
write_part metadata "$WORK/metadata.raw" "$METADATA_START_MIB"
write_part userdata "$WORK/userdata.raw" "$USERDATA_START_MIB"

info "creating the partition table"
sgdisk \
    -n 1:${ESP_START_MIB}MiB:+${ESP_MB}MiB         -t 1:ef00 -c 1:esp \
    -n 2:${SYSTEM_START_MIB}MiB:+${SYSTEM_MB}MiB   -t 2:8300 -c 2:system \
    -n 3:${VENDOR_START_MIB}MiB:+${VENDOR_MB}MiB   -t 3:8300 -c 3:vendor \
    -n 4:${METADATA_START_MIB}MiB:+${METADATA_MB}MiB -t 4:8300 -c 4:metadata \
    -n 5:${USERDATA_START_MIB}MiB:0                -t 5:8300 -c 5:userdata \
    -u 1:"$ESP_PARTUUID" \
    "$DISK" >/dev/null
ok "esp PARTUUID $ESP_PARTUUID (androidboot.boot_part_uuid)"

# The table has to be READABLE, not merely present: the primary header is
# what the firmware and OVMF read, and a zeroed one is a disk that does not
# boot.  sgdisk -v reads both headers and both entry arrays, and it is the
# only check that says the image is a bootable disk and not a pile of
# partitions.
# sgdisk's output goes to a file first: `sgdisk -v | grep -q` would kill
# sgdisk with SIGPIPE, and pipefail would turn that into a failed build.
sgdisk -v "$DISK" > "$WORK/gpt-verify.txt" 2>&1
grep -q 'No problems found' "$WORK/gpt-verify.txt" \
    || { cat "$WORK/gpt-verify.txt" >&2; die "the image's GPT is not valid -- the disk would not boot"; }

echo
sgdisk -p "$DISK" | tail -6
echo
ok "disk ready: $DISK ($(du -h --apparent-size "$DISK" | cut -f1) apparent, $(du -h "$DISK" | cut -f1) on disk)"
# Keep a stable path for run/test/write-usb defaults.
ln -sfn "$DISK" "$X86_ROOT/android-pc.img"
ok "latest image: $X86_ROOT/android-pc.img -> $DISK"
echo "    boot it with:  ./build.sh run"

# ------------------------------------------------------- release packaging ----
if (( COMPRESS )); then
    command -v zstd >/dev/null \
        || die "missing tool: zstd  (dnf install zstd)  or COMPRESS=0 ./build.sh image"
    command -v sha256sum >/dev/null \
        || die "missing tool: sha256sum  (dnf install coreutils)"
    info "compressing release image (zstd $ZSTD_LEVEL, threads: $(nproc))"
    rm -f "$DISK.zst" "$DISK.zst.sha256"
    # The source .img stays in place (sparse, still the dev-loop image);
    # the .zst is the upload artifact.
    zstd -T0 "$ZSTD_LEVEL" -v -f "$DISK" -o "$DISK.zst" 2>&1 | tail -2
    ok "release image $(du -h "$DISK.zst" | cut -f1)"
    ( cd "$(dirname "$DISK")" && sha256sum "$(basename "$DISK.zst")" > "$(basename "$DISK.zst").sha256" )
    ok "sha256: $(cat "$DISK.zst.sha256")"
    echo "    upload:  $DISK.zst ($(du -h "$DISK.zst" | cut -f1)) + $DISK.zst.sha256"
    echo "    verify:  (cd $(dirname "$DISK") && sha256sum -c $(basename "$DISK.zst").sha256)"
    echo "    expand:  unzstd $DISK.zst"
fi

if (( SEVENZ )); then
    command -v 7z >/dev/null \
        || die "missing tool: 7z  (dnf install p7zip p7zip-plugins)  or SEVENZ=0 ./build.sh image"
    command -v sha256sum >/dev/null \
        || die "missing tool: sha256sum  (dnf install coreutils)"
    info "packaging release image (7z -mx=$SEVENZ_LEVEL, fast decompression)"
    rm -f "$DISK.7z" "$DISK.7z.sha256"
    7z a -t7z -mx="$SEVENZ_LEVEL" -mmt=on "$DISK.7z" "$DISK" >/dev/null
    ok "release archive $(du -h "$DISK.7z" | cut -f1)"
    ( cd "$(dirname "$DISK")" && sha256sum "$(basename "$DISK.7z")" > "$(basename "$DISK.7z").sha256" )
    ok "sha256: $(cat "$DISK.7z.sha256")"
    echo "    upload:  $DISK.7z ($(du -h "$DISK.7z" | cut -f1)) + $DISK.7z.sha256"
fi
