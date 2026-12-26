# 26. The platform is called AOPC

The port's platform used to call itself **Baklava** -- AOSP's Android 16
codename -- because that is what the tree's `trunk_staging` release config
says. It is called **AOPC** now.

The name is not a property the port writes at runtime. It comes out of the
tree's release config, and it lands in three properties *and* in the target
SDK version every APEX declares. The last one is baked into the image, so the
name cannot be changed on a running device: the two halves have to be changed
where they are generated from, together.

## 1. Where the name lives

Four flag values in one repository of the tree (`platform/build/release`,
checked out at `build/release/`), in the release config this port builds
(`trunk_staging`):

    build/release/flag_values/trunk_staging/RELEASE_PLATFORM_VERSION_CODENAME.textproto
    build/release/flag_values/trunk_staging/RELEASE_PLATFORM_VERSION_ALL_CODENAMES.textproto
    build/release/flag_values/trunk_staging/RELEASE_PLATFORM_VERSION_ALL_PREVIEW_CODENAMES.textproto
    build/release/flag_values/trunk_staging/RELEASE_PLATFORM_VERSION_KNOWN_CODENAMES.textproto

The port carries the rename as a patch series of its own, because the patch
walker applies one series per repository
(`patches/android/<project path>/*.patch` -> `android_17/<project path>`):

    patches/android/build/release/0001-aopc-the-platform-is-called-aopc-not-baklava.patch

| flag | value | what the build makes of it |
|---|---|---|
| `RELEASE_PLATFORM_VERSION_CODENAME` | `AOPC` | `ro.build.version.codename` |
| `RELEASE_PLATFORM_VERSION_ALL_CODENAMES` | `AOPC` | `ro.build.version.all_codenames` |
| `RELEASE_PLATFORM_VERSION_ALL_PREVIEW_CODENAMES` | `AOPC` | the preview API levels |
| `RELEASE_PLATFORM_VERSION_KNOWN_CODENAMES` | `...,VanillaIceCream,AOPC` | `ro.build.version.known_codenames` |

The three properties are written by the tree's own writer
(`build/soong/scripts/gen_build_prop.py`, lines 209-211):

    ro.build.version.codename       = Platform_sdk_codename
    ro.build.version.all_codenames  = Platform_version_active_codenames
    ro.build.version.known_codenames = Platform_version_known_codenames

The known list keeps AOSP's history (Base ... VanillaIceCream) and ends with
**AOPC**: this platform was never called Baklava, so Baklava is not in its
history. The framework only uses that list to answer "is this string a
codename we know" (`Build.KNOWN_CODENAMES`, `Build.java:543`), and nothing
reads it for a name.

**What the name does *not* touch:** the fingerprint's release slot. That
carries the *number* of the release (17), which is the other patch's job
(`patches/android/build/soong/0001-aopc-the-release-slot-carries-the-release-number.patch`)
-- and the port's own fingerprints in `device/aopc/aopc/aopc.mk` already carry
the number, so the device tree needs no change at all.

## 2. The fourth place: the APEXes' target SDK version

This is the one that matters, and it is baked into the image.

For a platform whose codename is not `REL`, the tree's
`build/make/core/version_util.mk` makes the codename the default target SDK
of every package the build makes:

    ifeq (REL,$(PLATFORM_VERSION_CODENAME))
      DEFAULT_APP_TARGET_SDK := $(PLATFORM_SDK_VERSION)
    else
      DEFAULT_APP_TARGET_SDK := $(PLATFORM_VERSION_CODENAME)
    endif

So the platform's apps and its APEXes are built *against the codename*, and
the manifest fixer writes it into the payload's manifest as a **code**, not a
number (`build/soong/java/android_manifest.go:48`,
`targetSdkVersionForManifestFixer` -> `EffectiveVersionString`):

    <uses-sdk android:minSdkVersion="..." android:targetSdkVersion="Baklava"/>

The framework reads that attribute back as a string
(`PackageParser.java:2196`) and compares it with the platform's active
codenames (`PackageParser.computeTargetSdkVersion`,
`PackageParser.java:2615`):

    if (matchTargetCode(platformSdkCodenames, targetCode)) {
        return Build.VERSION_CODES.CUR_DEVELOPMENT;
    }
    ...
    outError[0] = "Requires development platform " + targetCode
            + " but this is a release platform.";

`platformSdkCodenames` is `Build.VERSION.ACTIVE_CODENAMES`, which the
framework derives from `ro.build.version.all_codenames`
(`Build.java:554`):

    ACTIVE_CODENAMES = "REL".equals(ALL_CODENAMES[0]) ? new String[0] : ALL_CODENAMES

So the two sides of that comparison are:

| side | where it comes from | when it is read |
|---|---|---|
| the package's target code | the platform's codename, at build time | when the image is built |
| the platform's active codenames | `ro.build.version.all_codenames`, at runtime | when the zygote starts |

## 3. Why the name cannot be changed at runtime

Change one side at runtime and the two disagree. That is not a theory: it was
measured on this port on 2026-12-01, and it took the port down.

The module's identity file wrote `ro.build.version.all_codenames=REL`, which
empties the active list -- and `"REL"` in the first slot is exactly what
PackageParser calls "a release platform". Every APEX, whose baked target code
was "Baklava", was then refused:

    PackageParserException: Requires development platform Baklava but this
    is a release platform.

`PackageManagerService` throws that inside its own constructor, `system_server`
crash-loops every five seconds, and the port sits at the "Tablet is starting..."
animation with no framework, no wifi and no adb. The full measurement is in
[log.md](log.md) (2026-12-01); the rule it produced is in
`AGENTS.md`: *the platform's codename list is
not the device's to change*.

**So the name is changed where both sides are generated from.** The release
config names the platform, the codename becomes the default target SDK, the
APEXes bake it, and the framework's active list carries it -- all four from
one value, so they cannot disagree. The module's runtime reset never touches
`all_codenames`, which is why it cannot wedge the port.

## 4. The module's half, and the retail claim

The module writes none of the four flag values. Its identity file writes:

    ro.build.version.release_or_codename          17
    ro.build.version.release_or_preview_display   17
    ro.build.version.codename                     REL
    ro.build.version.preview_sdk                  0
    ro.build.version.preview_sdk_fingerprint      REL

and deliberately leaves `ro.build.version.all_codenames` and
`ro.build.version.known_codenames` alone -- the first is the platform's list
(§3), the second is the platform's history.

So on the running port, with the module installed:

| property | value | who says it |
|---|---|---|
| `ro.build.version.codename` | `REL` | the module: a released device's codename property is REL |
| `ro.build.version.all_codenames` | `AOPC` | the image: the platform's own name |
| `ro.build.version.known_codenames` | `...,VanillaIceCream,AOPC` | the image |

And the module's **per-app** table says `REL` to a game, in the game's own
process:

    "ro.build.version.codename":      "REL"
    "ro.build.version.all_codenames": "REL"

which is what a retail device looks like from inside an app. The game is the
only reader that matters there, and it reads the *retail* claim, not the
platform's name.

## 5. The gate

`tools/precheck.sh` checks the tree's release config before a build, because
a tree that lost the patch would build an image that says Baklava again and
the build would be green:

    ok   device identity: the tree's release config calls the platform AOPC

It fails on any other name, and on a codename and an active list that are not
the same string -- the second is the state that would refuse the APEXes.

## 6. Not claimed

- **The image is not rebuilt.** The running port still reports
  `ro.build.version.all_codenames=Baklava` and a known list ending in
  `Baklava` (measured 2026-12-01, 18:39, before this change). Nothing with
  the new name has been measured on a device.
- The tree's own `build/soong/android/api_levels.go` was **not** touched:
  `"Baklava": 36` stays in the released-versions map, because a preview
  codename is resolved through `config.PreviewApiLevels()`
  (`build/soong/android/config.go:1384`) and never through that map. The
  comparison in `build/soong/java/dex.go:669` still says "Baklava"; it is
  dead for this platform (the platform's SDK version is 37, so the other half
  of the condition already holds).
- The framework's `Build.VERSION_CODES.BAKLAVA = 36` is untouched: that is
  Android 16's API number, a public constant, not the platform's name.
