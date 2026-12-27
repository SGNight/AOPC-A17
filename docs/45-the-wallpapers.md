# 45 — The wallpapers

AOPC ships three wallpaper images: the framework default and two images
offered by the wallpaper picker under "On-device wallpapers".

## Framework default

The framework's built-in `R.drawable.default_wallpaper` is the system
wallpaper shown before any choice is made and is the picker's "Android
wallpaper" tile. AOPC replaces it with a macOS-style gradient JPEG at
2880×1920 (the panel size, ~120 KB) in
`patches/android/frameworks/base/0022-aopc-the-default-wallpaper-is-the-macOS-one.patch`.
Keeping the resource name means `WallpaperManager` and the picker need no
changes. The source gradient is 6000×4000 and would decode to ~96 MB at boot,
so the JPEG is downscaled.

## Picker "On-device wallpapers"

`packages/apps/WallpaperPicker2` enumerates the list from a partner
customization app: a system app that answers
`com.android.launcher3.action.PARTNER_CUSTOMIZATION` and exposes a
`partner_wallpapers` string array. For each name the picker loads the drawable
of that name and a matching `<name>_small` thumbnail from the app's resources.

`aopc-wallpapers/` is that app (`com.aopc.wallpapers`):

| Path | Contents |
|---|---|
| `app/src/main/res/values/strings.xml` | `partner_wallpapers`: `bg2`, `bg_light` |
| `app/src/main/res/drawable-nodpi/` | `bg2.jpg`, `bg2_small.jpg`, `bg_light.jpg`, `bg_light_small.jpg` |
| `app/src/main/java/com/aopc/wallpapers/PartnerReceiver.java` | No-op receiver marking the package for the picker |
| `app/src/main/AndroidManifest.xml` | Exported receiver with the partner action |

The app requests no permissions and is platform-signed because the picker
only accepts a system app (`FLAG_SYSTEM`). The setup wizard copies `bg2.jpg`
and `bg_light.jpg` into its APK assets as its dark and light wallpapers, so
there is one source copy of the images in git.

## Traps

- A wallpaper without its `_small` drawable is skipped, not shown broken.
- The partner app must be a system app; a normally installed package is
  invisible to `findSystemApk()`.
- The first system app answering the action wins; the picker does not look
  for another.
- Launcher3's `Partner.get()` uses the same action for grid resources, but
  ignores an app that has none of its resources, so this app does not alter
  the launcher grid.

## Changing images

Add the image and its `_small` thumbnail to
`aopc-wallpapers/app/src/main/res/drawable-nodpi/`, add the name to
`partner_wallpapers`, then re-stage with `./tools/stage-aopcwallpapers.sh`
and rebuild. The staged copy under
`android_17/vendor/aopc/aopcwallpapers/` is generated and gitignored.
