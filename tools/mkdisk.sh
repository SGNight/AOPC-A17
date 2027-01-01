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
# zstd wins on this image (measured 2027-01-01, 16.6 GiB / 17G apparent,
# 3.4G on disk):
#   zstd -3:  2,054,009,242 B, compress 9.3s, decompress 3.4s
#   zstd -19: 1,843,569,404 B, compress 1m20s, decompress 4.0s
#   zstd -19 stays under 2 GB (decimal) for ~1m of extra build time.
# 7z -mx=1 measured 1.9G, compress 56.3s, decompress 16.1s.
# so zstd is the default. 7z stays available (SEVENZ=1) if needed.
COMPRESS=${COMPRESS:-1}
ZSTD_LEVEL=${ZSTD_LEVEL:--19}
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
# from linux-firmware: nvidia 202 MB, amdgpu 27 MB, i915 8.8 MB, xe 5.1 MB,
# radeon 1.5 MB, so ~245 MB of a 512 MB ESP against roughly 350 MB expanded.
# linux-firmware also symlinks
# heavily -- 274 nvidia files share just 4 distinct GSP blobs -- and cp -a plus
# cpio preserve those, so the archive never carries a blob twice.
GPU_FW_VENDORS="${GPU_FW_VENDORS:-nvidia amdgpu i915 xe radeon}"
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
# audio (sof) and other ISH generations this image does not need.
#
# intel/ish/ish_lnlm* is the Lunar Lake ISH firmware: the generic image and
# every vendor/name/sku variant the host's linux-firmware provides under the
# names the loader's DMI CRC patterns request (ishtp/loader.c). It must be in
# the initrd: ISH is built in and probes before /vendor is mounted. Compressed
# .xz/.zst are read directly through CONFIG_FW_LOADER_COMPRESS_{XZ,ZSTD}.
# The flat top-level iwlwifi-* globs are symlinks into intel/iwlwifi/ on the
# host.  Keep them as symlinks: the intel/iwlwifi directory is already in the
# archive, and dereferencing them duplicated 95 MB of already-xz'd firmware
# in gpufw.img (measured 2026-12-31: the zst image grew from 2.08 GB to
# 2.19 GB).
#
# intel/ish/ish_lnlm* is the exception: those vendor variants are symlinks into
# ../../LENOVO/ish (and HP/ and dell/), which are not in the archive, so they
# are copied dereferenced in their own block below.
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
# way the old "A/B: GLES3 on the discrete GPU" entry did.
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
    if [[ "$vendor" = xe ]]; then
        for f in cri_guc_70 nvlpg_guc_70 nvlpm_guc_70 nvl_gsc_1; do
            if [[ ! -e "$dst/$f.bin" && ! -e "$dst/$f.bin.xz" && ! -e "$dst/$f.bin.zst" ]]; then
                warn "xe: missing $f.bin -- the force-probed Xe parts cannot load GuC/GSC (update host linux-firmware)"
            fi
        done
    fi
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

# The Lunar Lake ISH variants: dereference their symlinks into the vendor
# directories that are not in the archive.
shopt -s nullglob
# shellcheck disable=SC2206
ish_files=( $GPU_FW_SRC/intel/ish/ish_lnlm* )
shopt -u nullglob
if (( ${#ish_files[@]} > 0 )); then
    mkdir -p "$FWROOT/lib/firmware/intel/ish"
    cp -aL "${ish_files[@]}" "$FWROOT/lib/firmware/intel/ish/"
    FW_COUNT=$(( FW_COUNT + ${#ish_files[@]} ))
    ok "intel/ish/ish_lnlm*: ${#ish_files[@]} files, $(du -shc --apparent-size -L "${ish_files[@]}" | tail -1 | cut -f1)"
else
    warn "no firmware matching intel/ish/ish_lnlm* -- Intel ISH will probe and fail"
fi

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

# Folder-boot packaging reuses this firmware build without assembling a disk.
if [[ "${GPUFW_ONLY:-0}" = "1" ]]; then
    ok "GPU firmware ready: $WORK/gpufw.img"
    exit 0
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
# The three entries, in order:
#
#   0  AOPC (Default Vulkan)     Vulkan (ANV, NVK or RADV), native GLES
#   1  AOPC (OpenGL)             OpenGL ES on the card's own driver, no Vulkan
#   2  AOPC (AMD/Nvidia GPU)     render offload onto the discrete AMD or NVIDIA card
#
# Each of them opens a submenu with the same two items, "Normal Boot"
# (loglevel=4) and "Verbose Boot" (loglevel=7).
#
# GRUB_DEFAULT still overrides the default: GRUB_DEFAULT=2 for the discrete
# GPU entry, GRUB_DEFAULT=0 for the default one.
#
# GRUB_TIMEOUT defaults to 5 so there is time to read the three entries and pick
# one before the default boots.
# Minimal kernel command line shared by every entry. Static flags
# (dmesg_restrict, proc_mem.force_override, log_buf_len, ibt=off,
# nouveau.atomic, amdgpu.dcdebugmask/runpm, aopc_release/fake_uname/
# fake_cpuinfo/maps_filter) live in config/aopc.fragment and patches/linux/
# so custom dual-boot GRUB entries stay short.
NOUVEAU_OVERRIDE=""
if [[ "${NOUVEAU_MODESET:-1}" = "0" || -z "$GPUFW_INITRD" ]]; then
    NOUVEAU_OVERRIDE=" nouveau.modeset=0"
fi
VULKAN_OVERRIDE=""
[[ "${VULKAN_HAL:-}" = "none" ]] && VULKAN_OVERRIDE=" androidboot.vulkan_hal=none"

COMMON_ARGS="root=/dev/ram0 rw androidboot.hardware=${HARDWARE_NAME} androidboot.boot_part_uuid=$ESP_PARTUUID androidboot.serialno=${FAKE_SERIAL} androidboot.selinux=permissive${NOUVEAU_OVERRIDE}${KERNEL_EXTRA_ARGS:+ ${KERNEL_EXTRA_ARGS}}"
VERBOSE_ARGS="loglevel=7 printk.devkmsg=on androidboot.aopc_logs=1 earlycon=efifb console=tty0"

cat > "$WORK/grub.cfg" <<EOF
set timeout=${GRUB_TIMEOUT:-5}
set default=${GRUB_DEFAULT:-0}

search --no-floppy --label ANDROIDESP --set=root

# Theme (exported so submenus inherit it).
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

# Minimal entries. No '#' comments inside menuentry/submenu braces:
# GRUB treats '#' as a comment to end of line after line-continuation joins.
submenu "AOPC (Default Vulkan)" --class aopc {
    menuentry "Normal Boot" --class aopc {
        echo "Starting AOPC (Default Vulkan) ..."
        linux  /bzImage ${COMMON_ARGS} androidboot.fstab_suffix=${FSTAB_SUFFIX}${VULKAN_OVERRIDE} loglevel=4
        initrd /ramdisk.img${GPUFW_INITRD}
    }
    menuentry "Verbose Boot" --class aopc {
        echo "Starting AOPC (Default Vulkan, verbose) ..."
        linux  /bzImage ${COMMON_ARGS} androidboot.fstab_suffix=${FSTAB_SUFFIX}${VULKAN_OVERRIDE} ${VERBOSE_ARGS}
        initrd /ramdisk.img${GPUFW_INITRD}
    }
}

submenu "AOPC (OpenGL)" --class aopc {
    menuentry "Normal Boot" --class aopc {
        echo "Starting AOPC (OpenGL) ..."
        linux  /bzImage ${COMMON_ARGS} androidboot.fstab_suffix=${FSTAB_SUFFIX} androidboot.vulkan_hal=none androidboot.aopc_render_gpu=offload loglevel=4
        initrd /ramdisk.img${GPUFW_INITRD}
    }
    menuentry "Verbose Boot" --class aopc {
        echo "Starting AOPC (OpenGL, verbose) ..."
        linux  /bzImage ${COMMON_ARGS} androidboot.fstab_suffix=${FSTAB_SUFFIX} androidboot.vulkan_hal=none androidboot.aopc_render_gpu=offload ${VERBOSE_ARGS}
        initrd /ramdisk.img${GPUFW_INITRD}
    }
}

submenu "AOPC (AMD/Nvidia GPU)" --class aopc {
    menuentry "Normal Boot" --class aopc {
        echo "Starting AOPC (AMD/Nvidia GPU) ..."
        linux  /bzImage ${COMMON_ARGS} androidboot.fstab_suffix=${FSTAB_SUFFIX} androidboot.aopc_render_gpu=offload loglevel=4
        initrd /ramdisk.img${GPUFW_INITRD}
    }
    menuentry "Verbose Boot" --class aopc {
        echo "Starting AOPC (AMD/Nvidia GPU, verbose) ..."
        linux  /bzImage ${COMMON_ARGS} androidboot.fstab_suffix=${FSTAB_SUFFIX} androidboot.aopc_render_gpu=offload ${VERBOSE_ARGS}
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
