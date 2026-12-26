# AOPC UI product integration. Included from device.mk; sources live in
# aopc-ui/ at the repo root and are staged into vendor/aopc/aopcui/
# by tools/stage-aopcui.sh before the android build.
#
# There is deliberately NO PRODUCT_PACKAGES entry: AOPCUI is no longer a SystemUI
# plugin APK, it is an android_library linked into SystemUI itself (see
# AOPCUIShared in aopc-ui/app/Android.bp and the static_libs entry in
# frameworks/base/packages/SystemUI/Android.bp). Installing it as a package would
# re-introduce the second classloader whose host-resolved androidx.compose has no
# $stable markers, which crashes the overlay at startup.
#
# The privapp allowlist is gone for the same reason: SystemUI is already a privileged
# platform-signed app and holds these signature permissions in its own manifest.

PRODUCT_SYSTEM_DEFAULT_PROPERTIES += \
    persist.aopc_ui.enabled=1 \
    persist.boringdroid.n=false \
    persist.aopc.launcher_qsb=0 \
    persist.aopc.disable_launcher_taskbar=1 \
    persist.aopc.disable_launcher_all_apps=1 \
    persist.aopc.disable_system_statusbar=1

# Strips Launcher3's hotseat icon row out of the seeded workspace so the desktop has
# one launch surface (the AOPC dock) instead of two stacked. See the module's Android.bp.
PRODUCT_PACKAGES += AopcLauncherOverlay

# Collapses the stock status bar to zero height (AOPCUI's tray + action center
# replace it). See device/aopc/aopc_statusbar_overlay/Android.bp.
PRODUCT_PACKAGES += AopcStatusBarOverlay