# AOPC Build Tester: technical record

Technical notes for the Build Tester on AOPC. The standalone app documentation
is [`README.md`](README.md); history and dated measurements live in the AOPC
tree's `docs/log.md`.

## Purpose

The tester answers "what does an ARM game see on this x86_64 Android
system?" in an actual guest process. It is an ARM APK with an ARM native
library so installd selects an ARM ABI and the zygote initialises the
Digitalis native bridge (`libberberis_arm64.so`) before the app starts. In an
x86_64 process (`launcher3`, `systemui`, a plain Java-only app) the bridge is
never initialised and `os.arch` keeps the x86_64 answer, which says nothing
about how a game runs.

## Files

| file | purpose |
|---|---|
| `build.sh` | Builds the ARM library with the system clang, uses the AOSP tree's JDK and SDK tools, signs and prints the APK digest. |
| `probe.c` | Native library: reads and probes writes to `android.os.Build` via JNI, runs three x86_64 scans, reads properties and maps. |
| `src/aopc/osarch/probe/ProbeActivity.java` | Report, DRM (Widevine/ClearKey, provisioning, properties/limits/schemes, legacy `android.drm`), Vulkan/EGL/GL, property and path-policy checks, touch logging. |
| `src/aopc/osarch/probe/Vulkan10Activity.java` | Vulkan 1.0 question in a separate process. |
| `check-policy-copy.py`, `check-identity-copy.py` | Verify the app's copies of the path list and property table against the AOPC tree. |
| `Android.bp`, `aopc-build-tester.mk` | AOPC preload recipe (`AopcBuildTester.preload`), staged by `tools/stage-aopcbuildtester.sh`. |
| `PORT-RECORD.md` | This record. |

## Identity interaction

An AOPC process is armed by package name from `/data/aopc/identity/identity.apps`
or by uid from `/data/aopc/identity/identity.uids`, resolved by the framework
and kernel path policy (`patches/linux/0022`). Root is never armed. The
tester is on the shipped app list as `aopc.osarch.probe`, so a normal install
is armed. An unarmed install measures the real x86_64 system and fails the
identity verdict.

The tester measures its own armed view. For a game's own view, use the tree
tooling that resolves each package and its uid separately
(`tools/check-app-list-view.sh`, the identity/spoof probes).

What the identity changes for an armed guest process:

- Property reads and area visibility from the bionic identity table
- `android.os.Build` fields written by the zygote before fork
- Guest `/proc/cpuinfo` and core count
- Path policy hiding x86_64-revealing paths (with per-package exclusions for
  the tester's own translator binaries)
- Optional maps filtering, kernel release/uname overrides, `<proc>` memory
  body, and proc restrictions configured by the AOPC kernel patches

## Output contract

One fact per line, `label: value`, so scripts can grep the log
(`adb logcat -d -s AOPC-OSARCH:I`). Key line families:

- `before:` / `jni before:` - Java and native `Build` fields
- `gpu:` / `egl:` / `gl:` / `card:` / `gpu ids:` - graphics identity and
  whether reported GPU IDs match the PCI card
- `translator:` - Digitalis bridge, mode/flags/tracing/profiling/entry-point
  configuration, and LLNDK API level
- `drm:` / `session` - DRM plugins, properties/limits/schemes, legacy `android.drm` engines, and a Widevine session attempt (L3 auto-provisioning)
- `cpuinfo:`, `maps:`, `area`, `policy:`, `props:`, `verdict:`
- `native JNI:`, `reflective:`, `unsafe:`, `restore:` - write-route probes
- `touch:` - every received touch (`action=`, `pointers=`, pointer positions)

The `verdict` is a conjunction of identity checks. AOPC-specific marks are
separate lines and do not affect the verdict.

## Maps and touches

`/proc/self/maps` is read twice in-process and compared; the full files are
written to the app's `files/maps-host.txt` and `files/maps-guest.txt` rather
than logcat.

Every `dispatchTouchEvent` is logged as `touch:`. Keymapper scripts on the
system launch the tester as a stand-in game to verify injected touch
positions.

## Build and install

```sh
./build.sh
adb install -r out/aopc-build-tester/probe-signed.apk
adb shell am start -n aopc.osarch.probe/.ProbeActivity
adb logcat -d -s AOPC-OSARCH:I
```

`AOSP_ROOT` overrides the tree location. `--abi` selects `arm64-v8a`
(default) or `armeabi-v7a`; `--out` selects the output directory. AOPC's
native bridge accepts arm64 guests only, so the 32-bit build is for 32-bit
ARM hardware. `TARGET_SDK=37` builds the API 37 trusted-final variant.

`tools/stage-aopcbuildtester.sh` builds the APK with `build.sh` into
`out/build-tester` and stages it as `AopcBuildTester.apk` under
`android_17/vendor/aopc/aopcbuildtester/` with the `prebuilt_etc` module
`AopcBuildTester.preload`. On first boot `aopc_preload.sh` installs it as a
user app so PackageManager extracts the ARM library. The APK is never
committed.
