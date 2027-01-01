# ARM compatibility: what the tree actually does

This page records a claim-by-claim review of an external "autonomous ARM compatibility framework" proposal (a daemon that would detect untranslated processes, force per-app ABIs, and fetch APKs at boot) against this tree on 2026-10-23. Most of the proposal did not match how AOSP works. The verdict table and corrected design are kept here so the reasoning remains available.

Status: the CLI-bridge half is parked and unverified on hardware; the rest is not implemented. Shipped ARM64 guest support is described in [06 - ARM translation (Intel Houdini)](06-ndk-translation.md).

## Verdict table

Verdicts: WRONG (the code does something else), WILL NOT COMPILE, ALREADY IMPLEMENTED, UNNECESSARY, VERIFIED (feasible, not built), WRONG FILE, WRONG PREMISE, WRONG MECHANISM, WRONG SEMANTICS, ALREADY THE DEFAULT, COMMAND DOES NOT EXIST, FALSE PREMISE, STALE, WRONG PATH.

| # | Claim | Verdict | What the code actually does |
|---|---|---|---|
| 1 | Avoid the `-Xforce-nb-testing` flag | WRONG (inverted) | A non-zygote `app_process` reaches `kInitialize` only when `force_native_bridge_` is set (`art/runtime/runtime.cc:1182`). That flag is set only by `-Xforce-nb-testing` (`parsed_options.cc:406` -> `runtime.cc:1829`). The flag is the mechanism, not something to avoid. |
| 2 | `app_main.cpp` parses `--arm` / `--arm64` and rewrites `argv` | WILL NOT COMPILE + UNNECESSARY | Signature is `int main(int argc, char* const argv[])` (`app_main.cpp:173`). `argv[j] = argv[j+1]` assigns through a `char* const`. Everything after the class name is already forwarded to Java (`app_main.cpp:292`). |
| 3 | `setenv("ANDROID_TARGET_ISA"…)`, `ANDROID_FORCE_NATIVE_BRIDGE` | WRONG (invented hooks) | Neither string exists in `art/`, `frameworks/base/`, `system/`, or `bionic/`. |
| 4 | `runtime.cc` reads an env var to force bridging | ALREADY IMPLEMENTED | AOPC does this correctly from a property: `persist.aopc.nb.cli` adds `-XX:NativeBridge=` and `-Xforce-nb-testing` (`frameworks/base/core/jni/AndroidRuntime.cpp:1151-1156`). |
| 5 | Normalise the ISA in `native_bridge.cc` | WRONG FILE | `PreInitializeNativeBridge(app_data_dir, instruction_set)` ignores `instruction_set` (`[[maybe_unused]]`, `art/libnativebridge/native_bridge.cc:301`). The ISA is consumed at `cbs->initialize(...)` (`native_bridge.cc:410`). The real fix is one line in `runtime.cc`, already patched here. |
| 6 | A daemon detects unmanaged/untranslated processes and fixes them | WRONG PREMISE | A zygote-forked app arms the bridge at fork from its own `primaryCpuAbi` (`art/runtime/native/dalvik_system_ZygoteHooks.cc:427-437`: `isa != kRuntimeISA` -> `kInitialize`). There is no untranslated ARM-only app process to find. |
| 7 | The daemon launches APKs via `app_process --arm` | WRONG MECHANISM | `app_process` runs a Java `main`; it has no Context, resources, or manifest, so it cannot start an Activity. APKs go through zygote + `am start` (`AndroidRuntime.cpp:1151`, zygote leg). |
| 8 | `NativeLibraryHelper.findSupportedAbi(File[], String, boolean)` | WILL NOT COMPILE | Real signature: `findSupportedAbi(Handle, String[]) -> int` (`frameworks/base/core/java/com/android/internal/content/NativeLibraryHelper.java:234`). It never receives a package name. |
| 9 | Return `INSTALL_FAILED_CPU_ABI_INCOMPATIBLE` to force armeabi-v7a | WRONG SEMANTICS | That constant is `-16` (`PackageManager.java:2322`) and means install failed. The documented returns are an index into `supportedAbis`, `NO_NATIVE_LIBRARIES = -114`, or `INSTALL_FAILED_NO_MATCHING_ABIS = -113`. |
| 10 | Patch PMS to drop unneeded ABIs | ALREADY THE DEFAULT | `copyNativeBinariesForSupportedAbi` resolves one ABI index and copies only `lib/<abi>/` (`NativeLibraryHelper.java:350-382`). |
| 11 | A PMS hook is the way to choose an ABI per app | UNNECESSARY | Upstream already has a per-install override: `pm install --abi <ABI_NAME>` (`PackageManagerShellCommand.java:3647`, help text `:5034`), flowing into `derivePackageAbi(..., cpuAbiOverride, …)` (`PackageAbiHelperImpl.java:349`). |
| 12 | Boot-time `curl -s -o …` | COMMAND DOES NOT EXIST | `/system/bin/curl` is not in the product, and toybox has `# CONFIG_WGET is not set` (`external/toybox/config-device:335`). Only `nc` is enabled (`CONFIG_NETCAT=y`), with no TLS. |
| 13 | "Boot-time fetch delays boot" | FALSE PREMISE | init's `exec` forks and does not block init (`system/core/init/README.md:616`). |
| 14 | `-r` sends SIGHUP, the daemon reloads | WOULD KILL THE DAEMON | `libctrlc` is built without the `termination` feature (`external/rust/android-crates-io/crates/ctrlc/Android.bp:17-31`); SIGHUP is only hooked under that feature (`ctrlc/src/lib.rs:44-46`, `src/platform/unix/mod.rs:112`). Default SIGHUP action is terminate. |
| 15 | Hand-rolled `line.contains("\"package\"")` JSON parsing | DON'T | `libserde_json` is vendored and available (`external/rust/android-crates-io/crates/serde_json/Android.bp:17`). |
| 16 | A Rust daemon as a vendor binary | VERIFIED (feasible) | `rust_binary` modules exist in-tree (`system/core/init/libprefetch/prefetch/Android.bp`); `libctrlc` and `libserde_json` are available. |
| 17 | "Compile using `mmm`" | STALE | `unset m`, `mm`, `mmm`, `mmma` in `build/envsetup.sh:1179-1183`; they are standalone scripts in `build/soong/bin/` now. |
| 18 | `services/core/java/com/android/server/pm/NativeLibraryHelper.java` | WRONG PATH | Real file: `frameworks/base/core/java/com/android/internal/content/NativeLibraryHelper.java`. ABI policy is `services/core/java/com/android/server/pm/PackageAbiHelperImpl.java`. |

## What to build instead

Three parts, in this order:

1. Arm the CLI bridge with one baked property.
2. Use one JSON file with two consumers (`apps.json`: `abi` and `props`).
3. Leave graphics where they are (`/data/aopc/dric/*.conf`, see [19 - Per-game GL identity spoofing](19-gl-spoofing.md)).

No daemon, no PMS fork, no HTTP client, no second configuration language.

### Raw dex and CLI tools

Patches already in the tree:

```
patches/android/frameworks/base/aopc-native-bridge-for-app-process-cli.patch
patches/android/art/aopc-native-bridge-cli.patch
```

Verified in the tree at `frameworks/base/core/jni/AndroidRuntime.cpp:1147-1158` and `art/runtime/runtime.cc:1177-1195`.

Parked as of 2026-10-23. Some apps ship their own `x86_64` libraries and install as `primaryCpuAbi=x86_64`, so no known tool needs this path today. The code remains in the tree and is inert unless `persist.aopc.nb.cli` is set. It is still unverified on hardware.

Usage:

```bash
app_process -cp /data/local/tmp/tool.dex com.example.Tool arg1
#           ^ classpath             ^ class name is mandatory (app_main.cpp:292)
```

`persist.aopc.nb.cli` is currently off and set nowhere; the JNI read is the only reference. It must be baked, not seeded:

```make
# device/aopc/aopc/device.mk, beside persist.sys.strictmode.disable
PRODUCT_SYSTEM_PROPERTIES += persist.aopc.nb.cli=true
```

Use `PRODUCT_SYSTEM_PROPERTIES` rather than a boot-time `setprop`: `aopc_seed.sh` runs as `seclabel u:r:shell:s0`, and an unmatched `persist.*` name has no `property_contexts` entry. It falls to the `*` -> `default_prop` catchall (`system/sepolicy/private/property_contexts:163`), which `shell` may not set once SELinux is enforcing. Baked properties are also live before the first process exists, unlike a seeded property.

Cost of default-on: each non-zygote `app_process` pays one Houdini init. A CLI that never loads a guest library is unaffected; zygote apps take the `zygote` leg of the same `if` and are unchanged.

`--arm` (32-bit) is not implementable: there is no `lib/arm` guest set, no `TARGET_NATIVE_BRIDGE_2ND_ABI`, and the patch hardcodes the guest ISA `"arm64"` at `runtime.cc:1193`.

### APKs require no code

Install with `pm install app.apk`; launch with `am start -n <pkg>/<activity>` or `monkey -p <pkg> 1`. Translation is decided at fork. Nothing here needs a daemon, a JSON file, or a PMS patch.

### Per-package ABI preference (`apps.json`)

File `/data/aopc/apps.json`, seeded by `aopc_seed.sh` beside `dric/`. Do not use `/data/local/tmp`: init's own comment says to keep it empty, and the label is `shell_data_file`. Shape:

```json
{
  "version": 1,
  "apps": {
    "com.rovio.baba":        { "abi": "arm64" },
    "com.nekki.shadowfight": { "abi": "arm64" }
  }
}
```

Not implemented. The shipped mechanism for per-package ABI is upstream's `pm install --abi`, plus `persist.aopc.nb.cli` for CLI use.

## Tools with x86_64 libraries need no bridge

Check an app's `lib/x86_64/`. If present, the app can install as `primaryCpuAbi=x86_64` and run natively, so the CLI bridge is irrelevant to it.
