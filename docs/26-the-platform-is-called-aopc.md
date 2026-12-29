# The platform codename is AOPC

AOSP's Android 16 codename is Baklava, and the tree's `trunk_staging` release config names the platform accordingly. AOPC renames the platform to **AOPC**.

The name is not written by a runtime property. It comes from the tree's release config and lands in three properties and in the target SDK version declared by every APEX. The APEX value is baked into the image, so the platform name cannot be changed on a running system. Both sides must be generated from the same source.

## Where the name is defined

Four flag values in `platform/build/release` (checked out at `build/release/`), in the `trunk_staging` release config:

    build/release/flag_values/trunk_staging/RELEASE_PLATFORM_VERSION_CODENAME.textproto
    build/release/flag_values/trunk_staging/RELEASE_PLATFORM_VERSION_ALL_CODENAMES.textproto
    build/release/flag_values/trunk_staging/RELEASE_PLATFORM_VERSION_ALL_PREVIEW_CODENAMES.textproto
    build/release/flag_values/trunk_staging/RELEASE_PLATFORM_VERSION_KNOWN_CODENAMES.textproto

The rename is carried as a patch series because the patch walker applies one series per repository (`patches/android/<project path>/*.patch` -> `android_17/<project path>`):

    patches/android/build/release/0001-aopc-the-platform-is-called-AOPC-not-Baklava.patch

| Flag | Value | Build output |
|---|---|---|
| `RELEASE_PLATFORM_VERSION_CODENAME` | `AOPC` | `ro.build.version.codename` |
| `RELEASE_PLATFORM_VERSION_ALL_CODENAMES` | `AOPC` | `ro.build.version.all_codenames` |
| `RELEASE_PLATFORM_VERSION_ALL_PREVIEW_CODENAMES` | `AOPC` | preview API levels |
| `RELEASE_PLATFORM_VERSION_KNOWN_CODENAMES` | `...,VanillaIceCream,AOPC` | `ro.build.version.known_codenames` |

The three properties are written by `build/soong/scripts/gen_build_prop.py` (lines 209-211):

    ro.build.version.codename       = Platform_sdk_codename
    ro.build.version.all_codenames  = Platform_version_active_codenames
    ro.build.version.known_codenames = Platform_version_known_codenames

The known-codename list keeps AOSP's history (Base ... VanillaIceCream) and ends with AOPC. This platform was never called Baklava, so Baklava is not in its history. The framework uses the list only to answer whether a string is a known codename (`Build.KNOWN_CODENAMES`, `Build.java:543`); it is not used to name the platform.

The platform name does not affect the fingerprint's release slot. That slot carries the release number (17), handled by a separate patch:

    patches/android/build/soong/0001-aopc-the-release-slot-carries-the-release-s-number-not-the-tree-s-codename.patch

AOPC's fingerprints in `device/aopc/aopc/aopc.mk` already carry that number, so the device tree needs no change.

## The APEX target SDK version

The APEX target SDK version is baked into the image, which makes it the critical part of the rename. For a platform whose codename is not `REL`, `build/make/core/version_util.mk` makes the codename the default target SDK of every package the build creates:

    ifeq (REL,$(PLATFORM_VERSION_CODENAME))
      DEFAULT_APP_TARGET_SDK := $(PLATFORM_SDK_VERSION)
    else
      DEFAULT_APP_TARGET_SDK := $(PLATFORM_VERSION_CODENAME)
    endif

Platform apps and APEXes are therefore built against the codename. The manifest fixer writes it into the payload manifest as a code, not a number (`build/soong/java/android_manifest.go:48`, `targetSdkVersionForManifestFixer` -> `EffectiveVersionString`):

    <uses-sdk android:minSdkVersion="..." android:targetSdkVersion="Baklava"/>

The framework reads that attribute back as a string (`PackageParser.java:2196`) and compares it with the platform's active codenames (`PackageParser.computeTargetSdkVersion`, `PackageParser.java:2615`):

    if (matchTargetCode(platformSdkCodenames, targetCode)) {
        return Build.VERSION_CODES.CUR_DEVELOPMENT;
    }
    ...
    outError[0] = "Requires development platform " + targetCode
            + " but this is a release platform.";

`platformSdkCodenames` is `Build.VERSION.ACTIVE_CODENAMES`, derived from `ro.build.version.all_codenames` (`Build.java:554`):

    ACTIVE_CODENAMES = "REL".equals(ALL_CODENAMES[0]) ? new String[0] : ALL_CODENAMES

The two sides of the comparison are:

| Side | Source | Read at |
|---|---|---|
| Package target code | Platform codename at build time | Build time |
| Platform active codenames | `ro.build.version.all_codenames` | Zygote start |

## Why the name cannot be changed at runtime

Changing one side at runtime makes the two sides disagree. This was measured on AOPC on 2026-12-01 and broke boot.

The identity file wrote `ro.build.version.all_codenames=REL`, which empties the active list. `"REL"` in the first slot is what `PackageParser` treats as a release platform. Every APEX, whose baked target code was `Baklava`, was then refused:

    PackageParserException: Requires development platform Baklava but this
    is a release platform.

`PackageManagerService` throws this in its constructor, `system_server` crash-loops every five seconds, and the system stops at the "Tablet is starting..." animation with no framework, no Wi-Fi and no adb. The measurement is recorded in [log.md](log.md) (2026-12-01). The resulting rule in `AGENTS.md`: the platform's codename list is not AOPC's to change.

The name is therefore changed where both sides are generated from one value: the release config names the platform, the codename becomes the default target SDK, the APEXes bake it, and the framework's active list carries it. All four come from one value and cannot disagree. The module's runtime reset never touches `all_codenames`, so it cannot break boot.

## The module's half and the retail claim

The module writes none of the four flag values. Its identity file writes:

    ro.build.version.release_or_codename          17
    ro.build.version.release_or_preview_display   17
    ro.build.version.codename                     REL
    ro.build.version.preview_sdk                  0
    ro.build.version.preview_sdk_fingerprint      REL

and deliberately leaves `ro.build.version.all_codenames` and `ro.build.version.known_codenames` alone: the first is the platform's active list, the second is the platform's history.

With the module installed, the running system reports:

| Property | Value | Source |
|---|---|---|
| `ro.build.version.codename` | `REL` | Module: a released Android build's codename property is `REL` |
| `ro.build.version.all_codenames` | `AOPC` | Image: the platform's own name |
| `ro.build.version.known_codenames` | `...,VanillaIceCream,AOPC` | Image |

The module's **per-app** table reports `REL` to an app in the app's own process:

    "ro.build.version.codename":      "REL"
    "ro.build.version.all_codenames": "REL"

This matches what a retail Android system looks like from inside an app. The app reads the retail claim, not the platform's own name.

## Precheck gate

`tools/precheck.sh` checks the tree's release config before a build, because a tree that lost the patch would silently build an image that says Baklava again:

    ok   device identity: the tree's release config calls the platform AOPC

It fails on any other name and on a codename and active list that are not the same string, which is the state that would refuse the APEXes.

## Not claimed

- **The image has not been rebuilt.** At the time of measurement (2026-12-01, 18:39), the running system still reported `ro.build.version.all_codenames=Baklava` and a known list ending in `Baklava`. Nothing with the new name has been measured on the PC.
- `build/soong/android/api_levels.go` is untouched: `"Baklava": 36` remains in the released-versions map because a preview codename is resolved through `config.PreviewApiLevels()` (`build/soong/android/config.go:1384`), not through that map. The comparison in `build/soong/java/dex.go:669` still names Baklava; it is dead for this platform because the platform's SDK version is 37, so the other half of the condition already holds.
- `Build.VERSION_CODES.BAKLAVA = 36` is untouched: it is Android 16's public API constant, not the platform's name.
