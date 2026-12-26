# The port's own wallpapers, offered by the AOSP wallpaper picker.
#
# The picker keeps its "On-device wallpapers" list in two places: the framework's
# built-in wallpaper, and the resources of a "partner customization" app. This is
# that app. The sources live in aopc-wallpapers/ at the repo root and are staged
# into vendor/aopc/aopcwallpapers/ by tools/stage-aopcwallpapers.sh before the
# android build.
#
# The app asks for no permission at all: it holds two images and a marker
# receiver, and the picker reads the images straight out of its resources.

PRODUCT_PACKAGES += AopcWallpapers
