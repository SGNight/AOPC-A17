#
# Product definition for a bare-metal x86_64 PC.
#
# Modelled on device/google/cuttlefish/vsoc_x86_64_only/phone/aosp_cf.mk, with
# the crosvm-specific inherits removed. Telephony is omitted -- a PC has none.
#

# Must be set before the inherits below, and cannot live in BoardConfig.mk --
# it is readonly by the time board config is read.
PRODUCT_USE_DYNAMIC_PARTITIONS := false

# 64-bit only. Also must precede the core_64_bit.mk inherit on the next line,
# which is what reads it -- BoardConfig.mk is read too late for that half.
#
# One flag, two things it fixes, both reached from core_64_bit.mk:
#   * ro.product.cpu.abilist32 is written EMPTY (build/make/core/sysprop.mk:57)
#   * ro.zygote=zygote64 instead of zygote64_32 (core_64_bit.mk:30), so init
#     starts only app_process64 and never defines the app_process32 secondary
#
# Either half alone leaves a boot loop, and they fail in opposite directions:
#
#   abilist32 = x86, ro.zygote = zygote64_32   (neither set)
#     system_server preloads the 32-bit zygote (SystemServer.java:1598 gates on
#     SUPPORTED_32_BIT_ABIS, which Build.java:326 reads from that property), the
#     zygote runs zygote_preload_graphics, the 32-bit EGL loader cannot dlopen
#     Mesa in the sphal namespace, and libEGL aborts. init SIGKILLs zygote and
#     the system_server forked from it. Observed 38-76 times per boot.
#
#   abilist32 empty, ro.zygote = zygote64_32    (abilist32 empty alone)
#     The preload goes away, but app_process32 still starts and now refuses to
#     run at all:
#       Abort message: 'app_process: Unable to determine ABI list from
#                      property ro.product.cpu.abilist32.
#     Same loop, different message.
#
# Nothing is lost. With no TARGET_NATIVE_BRIDGE_2ND_ABI, abilist32 could only
# ever have been "x86" -- there is no 32-bit ARM guest -- and every app that
# matters is arm64 or x86_64. This is the design AGENTS.md describes as "No
# 32-bit ARM path ... empty abilist32"; it was documented but never built.
ZYGOTE_FORCE_64 := true

$(call inherit-product, $(SRC_TARGET_DIR)/product/core_64_bit.mk)
$(call inherit-product, $(SRC_TARGET_DIR)/product/generic_system.mk)
# The port's own system_ext fragment, in place of upstream's
# handheld_system_ext.mk: the stock Provision has to leave the image, and
# PRODUCT_PACKAGES -= cannot take it out (the fragment says why).
$(call inherit-product, device/aopc/aopc/handheld_system_ext.mk)

$(call inherit-product, $(SRC_TARGET_DIR)/product/aosp_product.mk)

$(call inherit-product, device/aopc/aopc/device.mk)

# generic_system.mk claims system/% as its artifact path. BoardConfig.mk folds
# system_ext and product into system/ to keep the disk to three partitions,
# which the enforcement reads as "device makefile produces files inside
# generic_system.mk's artifact path requirement".
#
# 'relaxed' does not help: build/soong/fsgen/artifact_path_requirements.go runs
# that check for every value except 'false'. Artifact path separation is GSI
# hygiene and this target is not a GSI, so turn it off outright.
PRODUCT_ENFORCE_ARTIFACT_PATH_REQUIREMENTS := false

PRODUCT_NAME := aopc
# PRODUCT_DEVICE stays `aopc`, and it cannot be anything else: TARGET_DEVICE is
# PRODUCT_DEVICE (build/make/core/product_config.mk), and the build uses TARGET_DEVICE to
# find device/<vendor>/$(TARGET_DEVICE)/BoardConfig.mk
# (build/make/core/board_config.mk) and to name the output tree
# (PRODUCT_OUT := $(TARGET_PRODUCT_OUT_ROOT)/$(TARGET_DEVICE),
# build/make/core/envsetup.mk). Changing it would move out/target/product/aopc and break
# every path in build.sh and tools/mkdisk.sh.
#
# The *property* the device reports is a different thing, and it is set below.
PRODUCT_DEVICE := aopc
# Identity spoof: Samsung Galaxy Tab S9 Ultra (SM-X910). Unity reads Build.MODEL
# as SystemInfo.deviceModel and the cpuinfo `Hardware` line as processorType, so
# the model, the SoC props and the cpuinfo are kept on the same device.
# PRODUCT_DEVICE stays `aopc`: it also names out/target/product/aopc and every
# image path in tools/mkdisk.sh. Build.DEVICE is therefore `aopc` -- nothing
# that tiers games reads it, and ro.build.fingerprint is derived from
# brand/name/device so it can never contradict the brand.
PRODUCT_BRAND := samsung
PRODUCT_MANUFACTURER := samsung
# The model is the board code, the way a Samsung tablet reports it: SM-X910 is
# the Galaxy Tab S9 Ultra's Wi-Fi model. ro.product.model is Build.MODEL, so
# this is what an app sees as SystemInfo.deviceModel and what Unity reads; the
# board code is also what the device's own "model" line in Settings says.
#
# The *name* is a different thing and does not come from here. Settings seeds
# the default device name from Build.MODEL (SettingsProvider's
# DatabaseHelper.getDefaultDeviceName()), so leaving the model as a board code
# would leave the device calling itself "SM-X910" in Settings > About phone
# and in the AOPC drawer's user rail. aopc_seed.sh sets the name to the
# marketing name -- "Samsung Galaxy Tab S9 Ultra" -- and only while the
# stored name is still one of this port's own defaults, so a name the user
# chose survives.
PRODUCT_MODEL := SM-X910

# The SYSTEM partition's own product identity.
#
# PRODUCT_NAME/BRAND/MODEL above are the DEVICE's identity; the system
# partition carries a second, separate set, and it is the one that reaches
# the device as ro.product.system.* and ro.system.build.fingerprint.  The
# build takes them from generic_system.mk -- which this product inherits at
# the top of this file -- and that file ends with:
#
#   PRODUCT_NAME := generic_system
#   PRODUCT_BRAND := generic
#   PRODUCT_SYSTEM_NAME := generic_system
#   PRODUCT_SYSTEM_BRAND := Android
#   PRODUCT_SYSTEM_MANUFACTURER := Android
#   PRODUCT_SYSTEM_MODEL := Generic System
#   PRODUCT_SYSTEM_DEVICE := generic
#
# and the system partition's fingerprint is computed from exactly those three
# (build/core/config.mk:1409):
#
#   BUILD_SYSTEM_FINGERPRINT := $(PRODUCT_SYSTEM_BRAND)/$(PRODUCT_SYSTEM_NAME)/$(PRODUCT_SYSTEM_DEVICE):...
#
# so the device was shipping the AOSP EMULATOR's identity -- "Android/
# generic_system/generic:...:userdebug/test-keys", ro.product.system.model
# "Generic System" -- one property away from the Samsung identity above.
# An anti-cheat that reads ro.system.build.fingerprint, or any of the
# ro.product.system.* names, sees the emulator and not the tablet.
#
# The mechanism to fix it is the one the build provides: these five are
# single-value variables that, "if defined, are used in place of the
# corresponding PRODUCT_* flags for the sysprops on /system"
# (build/make/core/product.mk:69-77), and they default to the PRODUCT_*
# values only when they are NOT defined
# (build/make/core/product_config.mk:402-422).  Defining them here, after
# the inherit, is what makes the system partition agree with the device.
PRODUCT_SYSTEM_NAME := SM-X910
PRODUCT_SYSTEM_BRAND := samsung
PRODUCT_SYSTEM_MANUFACTURER := samsung
PRODUCT_SYSTEM_MODEL := SM-X910
PRODUCT_SYSTEM_DEVICE := SM-X910

# ro.display.series is the product-family name on Samsung's device trees
# (ro.display.series=Samsung Galaxy A15 and friends). It is not an AOSP
# property -- there is no such name anywhere in frameworks/base, packages/ or
# system/ -- so it has to come from the device tree, not a framework patch.
# The marketing name, so the device names itself the same way everywhere it is
# asked.
#
# It is NOT in PRODUCT_SYSTEM_PROPERTIES below, and that is not an oversight:
# the value has a space in it, and a value with a space cannot go through
# PRODUCT_*_PROPERTIES at all. The make list splits on whitespace
# (build/make/common/strings.mk:116, collapse-pairs) and the build writes one
# line per word, so the built file carried
#
#   ro.display.series=Samsung
#   Galaxy
#   Tab
#   S9
#   Ultra
#
# and init read the first line and dropped the other four
# (system/core/init/property_service.cpp:772): the device reported "Samsung".
#
# So init sets it instead (init.aopc.rc, early-init), where the tokenizer
# keeps a quoted token as one value. A ro.* property is write-once, so it must
# not be in build.prop at all -- the same reason ro.opengles.version is set
# there and not in the build.
#
# The comments in this block are above the assignments and not inside them: a
# comment on a continued line ends the logical line, and the next line then
# reads as a make target -- "missing separator", and the build stops.
#
# ro.build.type is NOT here, and cannot be. The build owns it: gen_build_prop.py
# writes "ro.build.type={BuildVariant}" into every partition's build.prop as a
# mandatory assignment, so a second mandatory assignment of the same name with
# a different value is a hard build error --
#
#   error: found duplicate sysprop assignments:
#   ro.build.type=userdebug
#   ro.build.type=user
#
# (build/make/tools/post_process_props.py: "When there are a=b and a=c, then
# it's an error.") The port builds the userdebug variant, so the device
# reports ro.build.type=userdebug. A retail-looking "user" would need the
# lunch target to change to a user variant, which takes root and adb with it.
#
# The props below are the ones the build does NOT own, so they can be set here.
# Two rules decide which value the device ends up reporting, and both of them
# caught the first version of this list:
#
#   1. PARTITION PRECEDENCE. init loads the partitions in this order -- system,
#      system_ext, system_dlkm, vendor, vendor_dlkm, odm_dlkm, odm, product --
#      and a later file overrides an earlier one
#      (system/core/init/property_service.cpp:1148, PropertyLoadBootDefaults:
#      "to always allow properties loaded in the later property files to
#      override the properties in loaded in the earlier property files").
#      The PRODUCT partition is read LAST, so a value in
#      PRODUCT_SYSTEM_PROPERTIES is only the final answer when no later
#      partition sets the same name. ro.product.first_api_level is the example:
#      it was set here to 33 and the device still reported 10000, because the
#      build writes it as a MANDATORY assignment into the VENDOR partition
#      (build/soong/scripts/gen_build_prop.py:436, from ShippingApiLevel), and
#      the vendor partition is loaded after the system one.
#
#   2. OPTIONAL vs MANDATORY, inside one file. An optional assignment
#      ("name?=value") loses to a mandatory one ("name=value") of the same name
#      in the same file, and the optional one is dropped
#      (build/make/tools/post_process_props.py, override_optional_props). Two
#      mandatory assignments of one name are a build error. The build writes
#      ro.build.tags and ro.build.display.id as optional assignments
#      ("ro.build.tags?={BuildVersionTags}", "ro.build.display.id?={BuildDesc}"),
#      so a mandatory assignment of either name here replaces them.
#
# ro.build.tags=release-keys is in PRODUCT_PRODUCT_PROPERTIES and NOT in
# PRODUCT_SYSTEM_PROPERTIES: it was here, the system partition really did get
# "ro.build.tags=release-keys", and the device still reported "test-keys",
# because the product partition is loaded last and carries the build's own
# optional "ro.build.tags?=test-keys", which resolved to a mandatory value
# because nothing in that file overrode it. The tags slot is the one the game
# reads: com.tencent.codm.launcher.Utils.isEmulator() is true when
# Build.FINGERPRINT contains "test-keys".
PRODUCT_SYSTEM_PROPERTIES += \
    ro.soc.manufacturer=QTI \
    ro.soc.model=SM8550-AC \
    ro.boot.verifiedbootstate=green \
    ro.boot.flash.locked=1 \
    ro.serialno=R5CX70A1BCD \
    pm.dexopt.install=assume-verified

# pm.dexopt.install is ART's compiler filter for an app that is being
# INSTALLED, and it is the one knob that decides what an install costs:
# ReasonMapping.getCompilerFilterForReason() reads the property
# "pm.dexopt.<reason>" (art/libartservice/service/java/com/android/server/art/
# ReasonMapping.java:175).
#
# The default is "speed-profile", and the sideload-only apps carry NO baseline
# profile, so ART drops the filter to "verify" ("Adjusting the compiler filter
# ... because there is no valid profile", Dexopter.java:194) -- a full pass over
# the whole dex. Measured on the port (2026-11-21), a fresh install of a 9.9 MB
# APK: 4.58 s with verify, 3.93 s with assume-verified, 1.71 s with
# run-from-apk; the 181 MB one: 9.62 s, 7.58 s and 4.36 s.
#
# assume-verified is the owner's choice: ART skips the dex VERIFICATION pass
# and still compiles the app ahead of time, so the app runs as compiled code.
# run-from-apk is the fast one and is NOT used: it skips the compilation
# altogether and the app is JIT-compiled at run time, which would change how
# every app installed from then on starts -- games included.
#
# What "verify" checks is the dex's own type safety, not a security boundary:
# the sandbox and the policy are the boundary. The apps this affects are the
# port's own preload set (byte-identical upstream builds) and whatever the
# owner sideloads afterwards.

# ro.soc.manufacturer is QTI and not "Qualcomm": that is what a real Qualcomm
# device reports (the doc's census, §5.4a: the reference phone says QTI).
#
# ro.soc.model is SM8550-AC and not SM8550: the Galaxy Tab S9 Ultra carries
# the Galaxy-customised part, "Qualcomm SM8550-AC Snapdragon 8 Gen 2" -- the
# part number and the "-AC" suffix are how that chip is sold
# (gsmarena.com/samsung_galaxy_tab_s9_ultra-12217.php, Platform > Chipset).
# A real phone's ro.soc.model carries the same suffix (the reference phone says
# SM7475, its own part number).
#
# ro.serialno is the serial the GRUB command line also carries
# (tools/mkdisk.sh, FAKE_SERIAL): init copies ro.boot.serialno into ro.serialno
# (system/core/init/property_service.cpp:1346, ExportKernelBootProps), so the
# command line wins and this value is what the device reports when the command
# line does not. They have to be the same string -- Settings > Model and
# hardware shows Build.getSerial(), and a game that reads ro.serialno and
# Build.SERIAL has to find one serial, not two.
#
# ro.boot.verifiedbootstate=green and ro.boot.flash.locked=1 are the retail
# answer. The port does not actually verify anything -- it has no AVB and no
# locked bootloader -- but they are identity props, and the game's census reads
# verifiedbootstate (it was "orange" on the device: the GRUB command line
# carried androidboot.verifiedbootstate=orange, and the command line wins over
# build.prop here too).
#
# ro.product.first_api_level is 33, the Galaxy Tab S9 Ultra's: the tablet
# shipped with Android 13, and the game's census reads the property.
#
# It is safe HERE and it was not safe before, and the difference is one pin.
# The build writes ro.product.first_api_level into the VENDOR partition from
# ShippingApiLevel (build/soong/scripts/gen_build_prop.py:436), and init
# derives ro.vendor.api_level from it
# (system/core/init/property_service.cpp:1124,
# property_initialize_ro_vendor_api_level): the mapping is
# AVendorSupport_getVendorApiLevelOf() (system/core/libvendorsupport/
# version_props.cpp:23) and an API level below 35 maps to ITSELF, so
# first_api_level=33 makes the device claim ro.vendor.api_level=33 instead of
# 202604.
#
# That is not a cosmetic change. ro.vendor.api_level=33 is below the 202604
# that VSR-3.5.2-004 requires for the memfd policy capability, so libcutils
# would stop using memfd and fall back to /dev/ashmem
# (system/core/libcutils/ashmem-dev.cpp:79), which this kernel does not have.
# It also turns init's "no user specified for service" from an error into a
# warning (system/core/init/service_parser.cpp:681).
#
# The pin is ro.vendor.api_level=202604, and it lives in
# PRODUCT_PRODUCT_PROPERTIES (below) rather than in the vendor partition's own
# list. init skips the derivation entirely when the property is already in the
# property area (property_service.cpp:1105), and EVERY partition is loaded
# before that derivation runs -- not just the vendor one -- so the pinned value
# is the one the device keeps. It is also the value the derivation produces
# today, so the memfd gate sees exactly what it saw before.
# tools/precheck.sh fails the build if the pin and ro.product.first_api_level
# ever come apart.

# The identity the device reports, as a Galaxy Tab S9 Ultra reports it: the
# product and the device are Samsung's OWN codenames there -- gts9uwifixx (the
# product and its international CSC) and gts9uwifi (the AOSP codename) -- and
# the model code SM-X910 is the model, which is a different property.  A
# fingerprint names the product and the device, so it is those two names and
# not the model code.
#
# These are the properties, not the make variables, on purpose. PRODUCT_DEVICE cannot
# carry the code (see above), and PRODUCT_NAME cannot either -- the build requires it to
# be a valid C identifier (build/make/core/product.mk) and "gts9uwifixx" is not one.
#
# init derives ro.product.name and ro.product.device from ro.product.<partition>.name and
# .device only when they have not been set already
# (system/core/init/property_service.cpp, property_initialize_ro_product_props), so an
# explicit value wins over the derivation.
#
# They go in the product partition because that is the partition init reads LAST
# (system/core/init/property_service.cpp, PropertyLoadBootDefaults: system, system_ext,
# vendor, odm, and then product), and because a duplicate property is won by the last
# one written (build/soong/scripts/gen_build_prop.py: "When there are duplicates, the
# last one wins"). So the values here are the values the device reports.
#
# ro.build.fingerprint needs no entry here. The build never writes it: the only
# fingerprints it emits are ro.<partition>.build.fingerprint?= -- optional assignments
# (build/soong/scripts/gen_build_prop.py) -- so ro.build.fingerprint is left unset and
# init derives it from ro.product.brand, ro.product.name and ro.product.device
# (system/core/init/property_service.cpp, property_derive_build_fingerprint, called
# after the product partition is loaded). With the two properties above, the device
# derives samsung/gts9uwifixx/gts9uwifi:17/... on its own, and the fingerprint and the
# identity properties cannot tell different stories.
#
# It cannot be set from here either. BUILD_FINGERPRINT is only computed at
# build/core/config.mk:1370, and this makefile is read long before that
# (build/make/core/envsetup.mk:351 reads the product makefiles, and envsetup.mk is
# included at build/core/config.mk:428). PRODUCT_PRODUCT_PROPERTIES is a simply
# expanded variable -- the inherit-product machinery re-declares it with := at
# build/make/core/product.mk:539 -- so += expands its right-hand side right here, with
# BUILD_FINGERPRINT still empty. A fingerprint written from this list would expand to
# nothing at all.
#
# ro.build.tags=release-keys belongs here for the partition-precedence reason above:
# this is the partition init reads last, so its value is the value the device
# reports. The build writes "ro.build.tags?=test-keys" into this same file as an
# optional assignment; a mandatory assignment of the same name in the same file
# replaces it and the optional one is dropped.
#
# ro.build.display.id is the build id alone, the way a retail build shows it
# ("UP1A.231005.007" on a Galaxy Tab S9 Ultra). The build's own value is the
# description "aopc-userdebug 17 CP2A.260605.016 <incremental> release-keys",
# and it is optional ("ro.build.display.id?={BuildDesc}"), so it can be replaced
# here. It has to stay equal to ro.build.id: the game cross-checks the display id
# against the fingerprint's id slot, and the fingerprint is derived from ro.build.id
# (init derives it in property_derive_build_fingerprint). BUILD_ID lives in
# build/make/core/build_id.mk in the pinned tree -- tools/precheck.sh fails the
# build when the value here and the tree's BUILD_ID have drifted apart.
#
# The rest of this list is the IDENTITY of the machine, and every line in it
# is here for ONE reason: this is the partition init reads LAST, so a property
# written here is the value the device reports, whatever the other partitions
# say. The mechanism is in init's PropertyLoadBootDefaults
# (system/core/init/property_service.cpp:1148): the partitions are read into a
# map, in order, and "a later file overrides an earlier one, regardless of if
# they are 'ro.' properties or not".
#
# That is what lets the image carry the tablet's identity even where the build
# writes another value:
#
#   * ro.product.<partition>.name and .device -- the build writes them per
#     partition from PRODUCT_NAME and PRODUCT_DEVICE (gen_build_prop.py:130),
#     which are "aopc" because they also name the output tree. Here they are
#     the tablet's.
#   * ro.<partition>.build.fingerprint and .tags -- the build writes them as
#     OPTIONAL assignments ("ro.<p>.build.fingerprint?=..."), so a mandatory
#     assignment of the same name in the same file replaces it and the
#     optional one is dropped (build/make/tools/post_process_props.py:97,
#     override_optional_props).
#
# Two rules of the build make the other half impossible, and both are left to
# the runtime module (tools/aopc-spoof/identity/tab-s9-ultra.env), which owns
# them because it can write the property area directly:
#
#   * A name the build writes MANDATORY in THIS SAME file cannot be given
#     another value here: two mandatory assignments of one name with
#     different values are a hard build error ("found duplicate sysprop
#     assignments", post_process_props.py:128). That is ro.product.product.*
#     (the product partition's own name and device), ro.build.type (the
#     variant), ro.build.flavor and ro.build.host.
#   * ro.product.locale is the DEVICE OWNER'S to choose and is not touched
#     here: the image's own value (en-US) is the default, and the language is
#     picked in Settings -> System -> Languages. A tablet's locale is not its
#     SIM's country.
#   * ro.hardware is not a build property at all: init copies it from
#     ro.boot.hardware, which is the kernel command line
#     (property_service.cpp:1350), so the tablet's platform codename is set
#     there -- tools/mkdisk.sh, "androidboot.hardware".
#     That token selects two more things, and both of them are named after
#     the PORT, not after the device: libfstab's fstab file (fstab.aopc) and
#     init's device rc (init.aopc.rc). The fstab is settled on the command
#     line instead -- "androidboot.fstab_suffix=aopc", which libfstab asks
#     for before it asks for the hardware name -- and init's rc is reached
#     through init.qcom.rc, which imports init.aopc.rc. Without either of
#     them the port does not boot: the first stage mounts nothing and the
#     kernel panics before init starts.
#
# The fingerprint's type slot is "userdebug" here, because the port builds the
# userdebug variant and the slot has to agree with ro.build.type. The runtime
# module is what turns the whole build into a retail one.
#
# ro.build.description is NOT here either, for the same reason as
# ro.display.series: it is a value with spaces, and PRODUCT_*_PROPERTIES splits
# it into words. The built file carried "ro.build.description=gts9uwifixx-userdebug"
# and four junk lines that init dropped, and the mandatory assignment also
# displaced the build's own value, so the product partition -- the one init
# reads last -- reported the truncated one.
#
# The build writes it instead (patches/android/build/soong/0003): the
# description is composed from ro.product.name, the release number and
# ro.build.tags, so the device reports
#
#   gts9uwifixx-userdebug 17 CP2A.260605.016 b3f1a92c07 release-keys
#
# which is the string the identity table carries.
PRODUCT_PRODUCT_PROPERTIES += \
    ro.product.name=gts9uwifixx \
    ro.product.device=gts9uwifi \
    ro.build.tags=release-keys \
    ro.build.display.id=CP2A.260605.016 \
    ro.product.first_api_level=33 \
    ro.product.vendor.name=gts9uwifixx \
    ro.product.vendor.device=gts9uwifi \
    ro.product.odm.name=gts9uwifixx \
    ro.product.odm.device=gts9uwifi \
    ro.product.system_ext.name=gts9uwifixx \
    ro.product.system_ext.device=gts9uwifi \
    ro.product.vendor_dlkm.name=gts9uwifixx \
    ro.product.vendor_dlkm.device=gts9uwifi \
    ro.system.build.fingerprint=samsung/gts9uwifixx/gts9uwifi:17/CP2A.260605.016/b3f1a92c07:userdebug/release-keys \
    ro.system.build.tags=release-keys \
    ro.system_ext.build.fingerprint=samsung/gts9uwifixx/gts9uwifi:17/CP2A.260605.016/b3f1a92c07:userdebug/release-keys \
    ro.system_ext.build.tags=release-keys \
    ro.vendor.build.fingerprint=samsung/gts9uwifixx/gts9uwifi:17/CP2A.260605.016/b3f1a92c07:userdebug/release-keys \
    ro.vendor.build.tags=release-keys \
    ro.vendor_dlkm.build.fingerprint=samsung/gts9uwifixx/gts9uwifi:17/CP2A.260605.016/b3f1a92c07:userdebug/release-keys \
    ro.vendor_dlkm.build.tags=release-keys \
    ro.odm.build.fingerprint=samsung/gts9uwifixx/gts9uwifi:17/CP2A.260605.016/b3f1a92c07:userdebug/release-keys \
    ro.odm.build.tags=release-keys \
    ro.product.build.fingerprint=samsung/gts9uwifixx/gts9uwifi:17/CP2A.260605.016/b3f1a92c07:userdebug/release-keys \
    ro.product.build.tags=release-keys

# The vendor partition's own properties.
#
# ro.vendor.api_level is PINNED here, and the pin is load-bearing: it is what
# keeps ro.product.first_api_level=33 above from dragging the vendor API level
# down with it (see the comment above). init skips the derivation of
# ro.vendor.api_level when the property is already in the property area
# (property_service.cpp:1105), and every partition is loaded before that
# derivation runs. The pinned value is the one the derivation produces today --
# 202604, the level VSR-3.5.2-004 asks for -- so the memfd gate
# (system/core/libcutils/ashmem-dev.cpp:79) sees exactly what it saw before.
#
# It is in the PRODUCT partition and not the vendor one on purpose: this list
# is where every value the device reports lives, because it is the partition
# init reads last. The build writes no ro.vendor.api_level of its own (the
# built vendor build.prop has none), so this is an addition and not a
# duplicate.
PRODUCT_PRODUCT_PROPERTIES += \
    ro.vendor.api_level=202604

# aconfigd rewrites boot flag copies after writing local_overrides.pb; make
# each copy a synced temp-file rename so an unclean shutdown cannot leave a
# zero-length boot file that panics ART/uprobestats before aconfigd heals it.
PRODUCT_PRODUCT_PROPERTIES += \
    ro.aconfigd.boot_file_copy_fsync_enabled=on

# Keyboard-and-mouse machine: tablet characteristics give a sane default UI
# without the phone-specific telephony assumptions.
PRODUCT_CHARACTERISTICS := tablet
