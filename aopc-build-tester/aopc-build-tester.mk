# The AOPC Build Tester: the port's own instrument (the recipe is
# aopc-build-tester/Android.bp, staged by tools/stage-aopcbuildtester.sh).
#
# It is preload data, not a system app: the tester is an arm64 APK with an
# arm64 native library, and it has to run in the GUEST, through the translator,
# because that is the process a game runs in. The product is x86_64, so a
# system app would be installed for the wrong ABI. aopc_preload.sh installs it
# as a user app on first boot, and PackageManager extracts its library there.
PRODUCT_PACKAGES += AopcBuildTester.preload
