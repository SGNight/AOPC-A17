# The wallpapers

Three images: the one the framework shows before anything has been chosen, and
two more the wallpapers picker offers.

## The default is the framework's own resource

`frameworks/base/core/res/res/drawable-nodpi/default_wallpaper.png` was
AOSP's stock image. It is now the port's macOS-style gradient, and it is a
**JPEG**: the old file was 922x1024 and 759 KB, and the source is 6000x4000,
which the framework would decode into a 96 MB bitmap at every boot. The file is
2880x1920, the panel's own size, and 120 KB.

The resource keeps its name, so nothing else changes: `WallpaperManager`
reads `R.drawable.default_wallpaper` (`core/java/android/app/WallpaperManager.java:3460`),
and the picker's "Android wallpaper" tile is that same drawable.

It is an upstream tree, so it is a **patch**:
`patches/android/frameworks/base/0031-aopc-the-default-wallpaper-is-the-macos-one.patch`.

## The other two are the picker's "On-device wallpapers"

The picker keeps that list in four places, and the port uses one of them:

- the framework's built-in wallpaper (`DefaultWallpaperInfo`),
- the **partner resources** — the picker's `parsePartnerWallpaperInfoResources()`
  (`packages/apps/WallpaperPicker2/src/com/android/wallpaper/util/WallpaperParserImpl.kt`)
  reads a `partner_wallpapers` array out of a *partner customization app* and,
  for every name in it, a drawable of that name and a second one called
  `<name>_small` for the tile,
- the legacy partner **directory** (unused here),
- the private device wallpapers (`getPrivateDeviceWallpapers()` returns null in
  this build).

The partner app is found by `DefaultPartnerProvider.findSystemApk()`: the
**first system app** with a broadcast receiver for
`com.android.launcher3.action.PARTNER_CUSTOMIZATION`. That is the port's own
app, `com.aopc.wallpapers`:

- `aopc-wallpapers/app/src/main/res/values/strings.xml` — the array:
  `bg2`, `bg_light`,
- `aopc-wallpapers/app/src/main/res/drawable-nodpi/` — the four images
  (`bg2`, `bg2_small`, `bg_light`, `bg_light_small`),
- `aopc-wallpapers/app/src/main/java/com/aopc/wallpapers/PartnerReceiver.java`
  — the marker receiver, which does nothing: the picker wants to know **which
  app** carries the wallpapers, and then reads them out of its resources.

It asks for no permission, and it is signed with the platform key because the
picker only accepts a system app.

## The traps

- **A wallpaper without its `_small` thumbnail is skipped**, not shown broken:
  the picker only adds the entry when both the drawable and the `_small` one
  resolve.
- **The partner app has to be a system app.** `findSystemApk()` checks
  `FLAG_SYSTEM` and skips anything else, so an app installed as a normal
  download is invisible to the picker.
- **The first system app that answers the action wins.** The picker does not
  look for a second one, so a second partner app would be ignored.
- **The launcher looks for the same action.** `Launcher3`'s
  `Partner.get()` finds the same app and reads its grid resources by name; it
  ignores an app that has none (`getIntValue(..., -1)`), so this app does not
  touch the icon grid.

## Changing them

The files live in the repo, not in the tree: drop the image into
`aopc-wallpapers/app/src/main/res/drawable-nodpi/`, add its name to the
`partner_wallpapers` array, make the thumbnail `<name>_small`, re-stage
(`./tools/stage-aopcwallpapers.sh`) and rebuild. The staged copy under
`android_17/vendor/aopc/aopcwallpapers/` is generated and is not tracked.
