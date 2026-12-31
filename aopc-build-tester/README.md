# AOPC Build Tester

An ARM APK (`aopc.osarch.probe`) that reports what an Android app actually
sees on AOPC: the system identity (`android.os.Build`, properties,
`/proc` files and path policy), the Digitalis native bridge, GPU/Vulkan/EGL/OpenGL
answers, the DRM plugin, and the common x86_64 system scans. It runs in an
ARM process, the process an ARM game runs in, where the native bridge is
initialised, rather than in an x86_64 system process.

Package `aopc.osarch.probe`, label **AOPC Build Tester**, min SDK 28, target
SDK 36 by default (37 with `TARGET_SDK=37`). The app is standalone apart from
using the AOSP tree's build prebuilts.

## Why an ARM APK

ART overrides `System.getProperty("os.arch")` only when the native bridge is
initialised, and the bridge is initialised only for an app whose ISA differs
from the runtime (`art/runtime/runtime.cc`, via `ZygoteHooks`). x86_64 system
apps such as Launcher3 and SystemUI never initialise it; an ARM game does.
The probe therefore ships a tiny no-libc ARM native library
(`lib/<abi>/libaopcprobe.so`) as its marker, plus a JNI half in `probe.c`.

## What it measures

- Java- and JNI-visible `Build` fields before/after bootstrapping
- GPU identity from Vulkan, EGL and OpenGL, plus PCI card ID comparison
- DRM plugin identity (Widevine, ClearKey), algorithms, provisioning model/IDs, HDCP/session limits, supported crypto schemes, and a Widevine session attempt (auto-provisions L3 on first use)
- Digitalis bridge identity, translation mode (`berberis.mode`), flags and
  LLNDK API level
- `/proc/cpuinfo`, core count, `/proc/self/maps`, property enumeration and
  x86_64-revealing paths
- Whether `android.os.Build` static-final fields can be rewritten through
  JNI `SetStaticObjectField`, reflection, `Unsafe` or `VarHandle` - the last
  two vary with target SDK 36 vs 37 (trusted-final rule)
- Files, properties and paths the identity layer exposes or hides
- Every touch event the probe receives (`dispatchTouchEvent`, label `touch:`),
  used to verify keymapper injection

The report is printed to the screen and logcat under `AOPC-OSARCH:I`, one fact
per line with grep-friendly labels. A `verdict:` line combines the identity
checks; AOPC-specific marks (properties, memory area mapping, etc.) are
reported separately.

## Build

Build prerequisites: `clang` with ARM Android targets, `python3.11`, `zip`,
`readelf`, `sha256sum`, `java`, and an AOSP checkout for prebuilts (JDK, SDK
tools, `android.jar`, JNI and Vulkan headers). Set `AOSP_ROOT` if the script
does not find an `android_17/` sibling; otherwise it uses the repository's
tree.

```sh
./build.sh                                       # arm64-v8a -> out/aopc-build-tester/probe-signed.apk
./build.sh --abi arm64-v8a --out out/arm64       # explicit ABI/output
./build.sh --abi armeabi-v7a --out out/armv7
TARGET_SDK=37 ./build.sh --abi arm64-v8a --out out/arm64-sdk37
```

The script builds `probe.c` with `clang -nostdlib`, compiles the Java half
against `android.jar`, packages and zipaligns the APK, signs it, and prints
the SHA-256 digest. A fresh keystore is generated at `keystore.jks` next to
`build.sh` (gitignored) unless `PROBE_KEYSTORE` is set; each output directory
is wiped at the start of a build, so keep the keystore outside it.

`check-policy-copy.py` and `check-identity-copy.py` verify the app's copies of
the path list and property table against the AOPC tree's own files and fail
the build if they drift. Outside the tree the checks are skipped with a
warning.

AOPC provides only an arm64 guest bridge, so the armv7a APK is built for
real 32-bit ARM hardware; it is not runnable on AOPC's arm64-only bridge.

## Install and run

```sh
adb install -r out/aopc-build-tester/probe-signed.apk
adb shell am start -n aopc.osarch.probe/.ProbeActivity
adb logcat -d -s AOPC-OSARCH:I
```

On AOPC the tester must be an armed package: the identity and path policy
apply to packages listed in `/data/aopc/identity/identity.apps` (and their
uids in `identity.uids`). The tester ships on the apps list, so a normal build
is armed; an unarmed install measures the real x86_64 system and produces a
false failure.

The maps comparison is saved to files rather than logcat:

```
/data/user/0/aopc.osarch.probe/files/maps-host.txt
/data/user/0/aopc.osarch.probe/files/maps-guest.txt
```

## Repository contents

| File | Purpose |
|---|---|
| `build.sh` | Standalone APK build and signing. |
| `probe.c` | Native library: JNI `Build` inspection/rewrite probes, x86_64 scans, raw property/maps reads. |
| `src/aopc/osarch/probe/ProbeActivity.java` | Report screen, DRM checks/provisioning, property/path tests, touch logging. |
| `src/aopc/osarch/probe/Vulkan10Activity.java` | Separate-process Vulkan 1.0 check. |
| `check-policy-copy.py`, `check-identity-copy.py` | Copy checks against AOPC identity source files. |
| `AndroidManifest.xml`, `res/` | Manifest and icon. |
| `Android.bp`, `aopc-build-tester.mk` | AOPC preload recipe; the APK is built by `tools/stage-aopcbuildtester.sh` into `out/build-tester`, staged under `android_17/vendor/aopc/aopcbuildtester/`, and preloaded on first boot. |
| `PORT-RECORD.md` | Technical notes on the identity checks and measurement. |
| `AGENTS.md` | Short repository guide and traps. |

## Releases and license

Published test builds use a self-signed test key (`CN=osarch probe`) generated
outside this repository; a clone builds with its own key, so an installed
package signed with another key must be uninstalled before upgrading.

[AOPC Non-Commercial Share-Alike 1.0](LICENSE) - source-available,
non-commercial, share-alike; not OSI open source. The surrounding AOPC
repository is Apache-2.0; this license covers this directory.
