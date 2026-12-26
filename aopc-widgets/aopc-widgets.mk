# The macOS-style widgets for the Launcher3 wallpaper.
#
# A real app, not a SystemUI plugin: a widget provider has to be a package of its own,
# because the launcher binds it by provider name and instantiates it in the launcher's own
# process. The sources live in aopc-widgets/ at the repo root and are staged into
# vendor/aopc/aopcwidgets/ by tools/stage-aopcwidgets.sh before the android build.
#
# The app is signed with the platform key (it reads the device's calendar) but it is not
# privileged: READ_CALENDAR and INTERNET are ordinary permissions, so there is no privapp
# allowlist entry. The calendar permission is granted to it in the port's default
# permissions file.

PRODUCT_PACKAGES += AopcWidgets
