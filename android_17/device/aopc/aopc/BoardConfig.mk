#
# Board configuration for a bare-metal x86_64 PC.
#
# Deliberately crippled for bring-up: every feature disabled here is one fewer
# variable when first boot fails. See docs/01-design.md and
# docs/11-image-installer.md for what has to come back before this ships.
#

# --- Architecture ----------------------------------------------------------
TARGET_ARCH := x86_64
TARGET_ARCH_VARIANT := x86_64
TARGET_CPU_ABI := x86_64

TARGET_2ND_ARCH := x86
TARGET_2ND_ARCH_VARIANT := x86_64
TARGET_2ND_CPU_ABI := x86

# 64-bit only: ZYGOTE_FORCE_64 := true.
#
# Deliberately NOT set here. BoardConfig.mk is read after product inheritance,
# which is too late for core_64_bit.mk:30 -- the line that turns the flag into
# ro.zygote=zygote64. It is set in aopc.mk instead, immediately before the
# core_64_bit.mk inherit, which covers both readers. See the long comment there
# for the boot loop this prevents.

# --- Native bridge (ARM64 translation) ---------------------------------------
# Berberis/NDK translation: ARM64 apps run on this x86_64 device. Same four
# Only TARGET_NATIVE_BRIDGE_ABI is set: it appends arm64-v8a to
# ro.product.cpu.abilist (build/make/core/board_config.mk) so ARM apps stay
# installable and Houdini (selected at runtime via
# ro.dalvik.vm.native.bridge) translates them. The ARCH/VARIANT lines are
# DELIBERATELY absent: they feed Soong's NativeBridgeArch config, which
# auto-builds a source guest twin for every installed host lib -- each twin
# collides with the tested donor prebuilt in houdini/ (hard kati/fsgen
# error), and the berberis shims segfault under Houdini at runtime anyway.
# Net: x86_64 builds from source, arm64 ships donor blobs only. 64-bit
# guest only, so no TARGET_NATIVE_BRIDGE_2ND_ABI.
TARGET_NATIVE_BRIDGE_ABI := arm64-v8a

# --- Device identity (spoofed) ----------------------------------------------
# These two *generate* ro.board.platform / ro.product.board in
# /vendor/build.prop (build/make/core/sysprop_config.mk:120-121), so they are
# set here rather than by writing the properties by hand -- a hand-written
# copy would be a duplicate key in that same file, and the first one wins.
# No Soong module in this tree is named after $(TARGET_BOARD_PLATFORM), so
# this is inert at build time; it exists so games see a real tablet SoC
# (Galaxy Tab S9, SM8550).
# The mismatch risk is NOT here: ro.hardware is `qcom` (the kernel
# command line, tools/mkdisk.sh: HARDWARE_NAME) and ro.hardware.egl stays
# `mesa`. EGL's Loader.cpp:66-72 falls back to
# ro.board.platform ONLY when ro.hardware.egl is empty -- if that ever became
# live, libEGL would look for libEGL_kalama.so and the device would boot with
# no GL implementation at all.
TARGET_BOARD_PLATFORM := kalama
TARGET_BOOTLOADER_BOARD_NAME := kalama

# --- Kernel and bootloader -------------------------------------------------
# The kernel is built out of tree (linux/, see docs/03-kernel.md) and
# GRUB lives on the ESP, so AOSP builds neither. GRUB loads bzImage and
# ramdisk.img directly -- docs/11-image-installer.md option A.
TARGET_NO_BOOTLOADER := true
TARGET_NO_KERNEL := true
TARGET_NO_RECOVERY := true

# --- Bring-up simplifications ----------------------------------------------
# Verified boot needs a chain of trust from a bootloader we do not control on
# PC hardware. A/B adds moving parts we do not need yet.
#
# PRODUCT_USE_DYNAMIC_PARTITIONS is a product variable and is readonly by the
# time BoardConfig.mk is read -- it is set in aopc.mk instead.
BOARD_AVB_ENABLE := false
AB_OTA_UPDATER := false

# Fold product and system_ext into system so the disk needs three partitions
# rather than five. Revisit if/when dynamic partitions come back.
TARGET_COPY_OUT_PRODUCT := system/product
TARGET_COPY_OUT_SYSTEM_EXT := system/system_ext
TARGET_COPY_OUT_VENDOR := vendor

# --- Filesystems -----------------------------------------------------------
# Plain ext4 rather than erofs while bringing up: it is writable, which makes
# on-device debugging far easier.
TARGET_USERIMAGES_USE_EXT4 := true
TARGET_USERIMAGES_SPARSE_EXT_DISABLED := false

BOARD_SYSTEMIMAGE_PARTITION_SIZE := 6442450944      # 6 GiB
BOARD_SYSTEMIMAGE_FILE_SYSTEM_TYPE := ext4

BOARD_VENDORIMAGE_PARTITION_SIZE := 2147483648      # 2 GiB
BOARD_VENDORIMAGE_FILE_SYSTEM_TYPE := ext4

BOARD_FLASH_BLOCK_SIZE := 512

# Declares that this device has a /metadata partition, which makes the build
# create the /metadata mount point in the system image. Without it the
# directory does not exist and first-stage init dies while switching root:
#     init: Switching root to '/system'
#     init: Unable to move mount at '/metadata' to '/system/metadata':
#           No such file or directory
#     init: InitFatalReboot: signal 6
# The partition itself is created by tools/mkdisk.sh and mounted by
# fstab.aopc; aconfig flag storage lives there.
BOARD_USES_METADATA_PARTITION := true

# --- Graphics --------------------------------------------------------------
# Vulkan is provided in software by SwiftShader, with ANGLE on top for GLES.
# See device.mk for why both are needed.
TARGET_VULKAN_SUPPORT := true
TARGET_USES_VULKAN := true

# --- VINTF and SELinux -----------------------------------------------------
# manifest.xml  = what the vendor PROVIDES (empty; AIDL services ship their own
#                 vintf fragments -- see the file for why duplicating conflicts)
# compatibility_matrix.xml = what the vendor REQUIRES of the framework (empty,
#                 but the file must exist or checkvintf fails with
#                 "getDeviceCompatibilityMatrix: -2 ... No such file")
DEVICE_MANIFEST_FILE := device/aopc/aopc/manifest.xml
DEVICE_MATRIX_FILE := device/aopc/aopc/compatibility_matrix.xml
BOARD_VENDOR_SEPOLICY_DIRS += device/aopc/aopc/sepolicy

# The native bridge's own policy, from the libnb repo (a separate repository;
# see libnb/README.md).  init needs two permissions to register the binfmt
# entries: to mount binfmt_misc (proc:dir mounton) and to write the
# registration strings (binfmt_miscfs:file write).  Without them the arm64
# exec path is silently not registered on an ENFORCING build -- the port
# measures in permissive mode, where the denials are logged and ignored.
# Measured on the port 2026-11-22:
#   avc: denied { mounton } for comm="init" path="/proc/sys/fs/binfmt_misc"
#   avc: denied { write }   for comm="init" name="register" dev="binfmt_misc"
# AOSP's own cuttlefish and goldfish carry the same two lines next to their
# binfmt rules.
BOARD_VENDOR_SEPOLICY_DIRS += device/aopc/aopc/libnb/sepolicy

# Private platform policy additions. Needed for the bpffs name transitions,
# which reference bpfloader and the fs_bpf_* types -- private platform types
# that vendor policy cannot see. See sepolicy/private/bpffs_name_transitions.te
# for why they are required on a mainline kernel.
SYSTEM_EXT_PRIVATE_SEPOLICY_DIRS += device/aopc/aopc/sepolicy/private

# --- WiFi ------------------------------------------------------------------
# There is deliberately no vendor WiFi HAL here. That is a supported
# configuration rather than a gap: WifiNative has an explicit no-vendor-HAL
# path (handleIfaceCreationWhenVendorHalNotSupported, WifiNative.java), and
# everything this device needs -- scan, connect, WPA2/WPA3 -- goes through
# wpa_supplicant on nl80211 plus wificond, neither of which calls the vendor
# HAL. What is lost is the vendor-HAL-only surface: link-layer stats, RTT,
# Aware/NAN, tethered SoftAP and multi-iface concurrency.
#
# The alternative, android.hardware.wifi-service, is worse here: its vendor
# half is per-chip (libwifi-hal-bcm/-syna/-qcom/...), and with BOARD_WLAN_DEVICE
# unset it links libwifi-hal-fallback, whose every entry point returns
# NOT_SUPPORTED. IWifi.start() then fails and the framework reports a broken
# HAL -- strictly worse than not declaring one. libwifi-hal-desktop looks by
# name like the right answer for this device, but it is only REFERENCED in
# frameworks/opt/net/wifi/libwifi_hal/Android.bp; no module of that name exists
# in this tree, so BOARD_WLAN_DEVICE := desktop does not link.
#
# Soong reads all of these through
# external/wpa_supplicant_8/board_config_wpa_supplicant.mk, which
# build/make/core/board_config.mk includes.
BOARD_WPA_SUPPLICANT_DRIVER := NL80211

# REQUIRED, and easy to miss: in wpa_supplicant/Android.bp the supplicant's
# init_rc sits inside a soong_config_variables block gated on exactly this
# variable. Without it wpa_supplicant still builds and still installs to
# /vendor/bin/hw/wpa_supplicant -- with no init service anywhere. Nothing ever
# starts it, and the failure presents as the supplicant HAL being dead rather
# than as a missing .rc.
WIFI_HIDL_UNIFIED_SUPPLICANT_SERVICE_RC_ENTRY := true

# The bring-up laptop's card is an AX211 (Wi-Fi 6E), so build the 11ax paths.
WIFI_FEATURE_SUPPLICANT_11AX := true

# BOARD_WPA_SUPPLICANT_PRIVATE_LIB is intentionally left unset. It names a
# per-vendor driver-command shim (cuttlefish uses lib_driver_cmd_simulated_cf_bp
# for mac80211_hwsim); empty selects the stub, which is what a generic nl80211
# driver such as iwlwifi wants. Same for BOARD_HOSTAPD_* -- no SoftAP without a
# vendor HAL, so hostapd is not built.

# BUILD_BROKEN_ELF_PREBUILT_PRODUCT_COPY_FILES is set here for the Widevine
# CDM's own files: the service binary and its thirteen private libraries.
# The build rejects an ELF file copied through PRODUCT_COPY_FILES --
#
#     error: found ELF prebuilt in PRODUCT_COPY_FILES,
#            use cc_prebuilt_binary / cc_prebuilt_library_shared instead
#
# and the CDM's libraries cannot be modules. They carry the platform's
# names on purpose (libcrypto.so, libc++.so, libbase.so, libcutils.so):
# the CDM brings its OWN BoringSSL and its own libc++, and a module would
# rename them and strip them, which is exactly what must not happen to a
# private copy of a library the CDM links against by name. They live in
# /vendor/lib64/rikers/ and the init rc points LD_LIBRARY_PATH at that
# directory, which is what keeps them from shadowing the platform's own
# copies for every other vendor component.
#
# Every other ELF the port ships is a proper module: the Mesa prebuilts are
# cc_prebuilt_library_shared in Android.bp. This override is the only thing
# that lets the CDM's fourteen files through, and tools/precheck.sh checks
# that it stays that narrow -- the rest of the port's copy pairs are text,
# XML or rc.
#
# It was set here before, for Termux's hand-copied native libraries, and
# went away with them (Termux extracts its own libraries at install time
# since 2026-11-14). It lives here and not in device.mk because
# build/make/core/board_config.mk resets every BUILD_BROKEN_* after the
# product config is read.
BUILD_BROKEN_ELF_PREBUILT_PRODUCT_COPY_FILES := true

# The Widevine tree is fetched, not tracked (like aopc-spoof and libnb), so its
# sepolicy directory is only there once it has been staged into the tree.  A
# BOARD_SEPOLICY_DIRS entry that does not exist is a build error, so the line
# is conditional on the directory actually being there.
BOARD_SEPOLICY_DIRS += $(if $(wildcard vendor/google/proprietary/widevine-prebuilt/sepolicy/file_contexts),vendor/google/proprietary/widevine-prebuilt/sepolicy)

# --- Vendor property namespace ----------------------------------------------
# The check on the merged vendor/odm property contexts refuses any property
# whose name is not vendor-prefixed, and the Widevine prebuilt's own sepolicy
# ships one: widevine.liboemcrypto.path, the path the CDM dlopen()s its
# OEMCrypto library from.
#
#     widevine.liboemcrypto.path u:object_r:widevine_config_prop:s0 exact string
#
# The name is Google's -- the CDM reads it by that name, so it cannot be
# renamed -- and the prebuilt is fetched, not tracked, so the port does not own
# the file that carries the line either. What the prebuilt does get right is
# the label: widevine_config_prop is a vendor_public_prop, so the property is
# written to /vendor/build.prop and read by the CDM exactly as it should be.
#
# The platform used to label the same property a SECOND time -- AOSP's own
# plat contexts call it drm_config_prop -- and the two labels are one
# duplicate exact match in one merged file. That stops the build
# (property_info_checker) and would stop init's own property area at run
# time, because CreateSerializedPropertyInfo() loads the plat, system_ext,
# vendor, product and odm contexts into ONE vector and builds ONE trie out
# of them.
#
# The platform's label is the one that goes. This device ships Google's CDM
# and no module in the tree builds AOSP's own Widevine service, so nothing
# in the platform reads the property through drm_config_prop: the reader is
# the vendor's CDM, and it reads the property through the vendor's own
# get_prop(hal_drm_default, widevine_config_prop). The property keeps its
# name and its value -- init loads /vendor/build.prop itself and holds the
# blanket allow on property_service set, so the value lands whatever the
# property's type is. That removal is the port's own patch:
# patches/android/system/sepolicy/0001.
#
# AOSP's own escape hatch is the variable below, and the port takes it: the
# rule exists for VTS, which a bare-metal PC port does not run, and the thing
# VTS is really about -- the label -- is unchanged. The port's own vendor
# property contexts (device/aopc/aopc/sepolicy/property_contexts) carry only
# vendor-prefixed names, and tools/precheck.sh keeps them that way.
BUILD_BROKEN_VENDOR_PROPERTY_NAMESPACE := true
