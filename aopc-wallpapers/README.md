# AOPC Wallpapers

Offers the AOPC wallpaper images in the AOSP wallpaper picker under
"On-device wallpapers". It is a resource-holder app (`com.aopc.wallpapers`,
module `AopcWallpapers`) with one no-op marker receiver and no permissions.

## How the picker finds it

`WallpaperPicker2` looks for a partner customization app: it searches for a
system app answering `com.android.launcher3.action.PARTNER_CUSTOMIZATION`,
reads the `partner_wallpapers` string array from that app's resources, and
loads each named drawable plus a `<name>_small` thumbnail. A wallpaper missing
its `_small` drawable is skipped.

| Path | Contents |
|---|---|
| `app/src/main/java/com/aopc/wallpapers/PartnerReceiver.java` | Marker receiver; does nothing. |
| `app/src/main/res/values/strings.xml` | `partner_wallpapers` array: `bg2`, `bg_light`. |
| `app/src/main/res/drawable-nodpi/` | `bg2.jpg`, `bg2_small.jpg`, `bg_light.jpg`, `bg_light_small.jpg`. |
| `app/src/main/AndroidManifest.xml` | Declares the exported receiver with the partner action. |

The app is platform-signed because the picker only accepts a system app. The
framework's own default wallpaper is separate: it is a patch in
`patches/android/frameworks/base/` replacing the framework `default_wallpaper`.
The setup wizard also reuses `bg2.jpg` and `bg_light.jpg` as its dark and
light wallpaper choices.

## Build

```sh
./tools/stage-aopcwallpapers.sh   # copy into android_17/vendor/aopc/aopcwallpapers
./build.sh android                # shipping image build
```

The product package is declared in `aopc-wallpapers.mk`, inherited from
`device.mk`. The staged copy is generated and ignored; `./tools/precheck.sh`
reports drift.

## License

[AOPC Non-Commercial Share-Alike 1.0](LICENSE) — source-available,
non-commercial, share-alike; not OSI open source.
