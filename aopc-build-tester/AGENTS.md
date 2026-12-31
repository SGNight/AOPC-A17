# AGENTS.md

AOPC Build Tester concise technical guide. Long-form notes are in
[`PORT-RECORD.md`](PORT-RECORD.md); the standalone user-facing page is
[`README.md`](README.md).

## What it is

An ARM APK (arm64-v8a or armeabi-v7a) that must run in the AOPC guest
process — the process an ARM game uses — so the native bridge and identity
path are exercised. It reports identity (`android.os.Build`, properties,
`/proc` files, path policy), GPU/Vulkan/EGL/GL, the Digitalis translator, DRM,
and x86 scans. The verdict line is in logcat so scripts can read it.

## Files

| File | Purpose |
|---|---|
| `build.sh` | Standalone build using AOSP prebuilts and host clang; signs with `keystore.jks` (or `PROBE_KEYSTORE`). |
| `probe.c` | Native half: JNI `Build` reads and rewrite probes, three x86 scans, raw property area and maps reads. |
| `src/aopc/osarch/probe/ProbeActivity.java` | Report, DRM, Vulkan, property/path checks, touch logging. |
| `src/aopc/osarch/probe/Vulkan10Activity.java` | Separate-process Vulkan 1.0 question. |
| `check-policy-copy.py`, `check-identity-copy.py` | Build-time drift checks against AOPC identity source. |
| `Android.bp`, `aopc-build-tester.mk` | Preload recipe (`AopcBuildTester.preload`); staged by `tools/stage-aopcbuildtester.sh`. |
| `PORT-RECORD.md` | Technical notes. |
| `LICENSE` | AOPC-NC-SA 1.0. |

## Build and run

```sh
./build.sh                                   # -> out/aopc-build-tester/probe-signed.apk
adb install -r out/aopc-build-tester/probe-signed.apk
adb shell am start -n aopc.osarch.probe/.ProbeActivity
adb logcat -d -s AOPC-OSARCH:I
```

`--abi armeabi-v7a` builds the 32-bit probe for a real 32-bit ARM device;
AOPC's bridge is arm64-only. `TARGET_SDK=37` rebuilds for the API 37
trusted-final measurement. The keystore lives next to `build.sh` so wiping
an output directory does not change the signing key.

## Touches

`dispatchTouchEvent` logs every touch with label `touch:`; keymapper device
scripts grep this log to confirm injected touches reach the app.

## Traps

- **An unarmed tester measures the host.** Identity and path policy apply to
  armed packages; the tester is on `/data/aopc/identity/identity.apps` in the
  shipped system, so a normal install is armed.
- **Arming matches package name and/or uid.** The policy uses the package's
  uid (`patches/linux/0022`) as well as name; root is never armed. The
  tester measures its own armed view, not another app's. Use
  `tools/check-app-list-view.sh` for per-package checks.
- **The Digitalis runner binaries (`berberis_program_runner_*`) are the
  tester's own exception** in the path policy; they are excluded from the
  leak count and reported on their own line.
- **The app carries copies of the path list and property table** because the
  live files are root-only. `check-policy-copy.py` and
  `check-identity-copy.py` fail the build when either copy is stale.
- **One fact per line.** Labels are the stable grep keys; do not combine facts.
- **Maps are files, not logcat:** `maps-host.txt`, `maps-guest.txt`,
  `maps-diff.txt` under the app's `files/` directory.
- **Target SDK matters.** SDK 37 treats `Build` static-final fields as
  trusted finals and changes the reflection/Unsafe/VarHandle answers.
- **`probe.c` links with `-nostdlib -ffreestanding`** against the tree's
  `jni.h`; otherwise clang picks up host glibc headers.
- **The verdict is a conjunction** of identity checks; AOPC-specific marks are
  reported separately.
