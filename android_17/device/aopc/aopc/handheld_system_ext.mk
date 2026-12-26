#
# The port's own system_ext product fragment.
#
# Upstream's build/make/target/product/handheld_system_ext.mk ships the stock
# Provision app, and the port must not have it: Provision declares
# ACTION_MAIN + CATEGORY_HOME + CATEGORY_SETUP_WIZARD -- the same filter the
# port's own Setup Wizard declares -- so the image would carry two setup
# wizards. The framework wants exactly one (PackageManagerService's
# getSetupWizardPackageNameImpl returns null for any other count, and says so
# in the log at every boot), the framework's HOME resolve breaks a tie on the
# package name, and "com.android.provision" sorts before
# "com.aopc.setupwizard" -- so the stock stub would win HOME, provision the
# device with no UI, and leave the port's own wizard behind the lock screen
# for good.
#
# PRODUCT_PACKAGES -= Provision cannot remove it. AOSP's product files are
# merged through an inherit tree: an inherited file's package list is
# substituted into its parent's list after the parent has been evaluated
# (build/make/core/node_fns.mk, _expand-inherited-values), so a removal
# written in the parent runs against a list that does not hold the name yet,
# and the package comes back. The list therefore has to be spelled out here,
# without Provision.
#
# Keep this list in step with
# build/make/target/product/handheld_system_ext.mk.
#
$(call inherit-product, $(SRC_TARGET_DIR)/product/media_system_ext.mk)

PRODUCT_PACKAGES += \
    AccessibilityMenu \
    AvatarPicker \
    Launcher3QuickStep \
    Settings \
    StorageManager \
    SystemUI \
    WallpaperCropper

PRODUCT_PACKAGES += preinstalled-packages-handheld-system-ext.xml
