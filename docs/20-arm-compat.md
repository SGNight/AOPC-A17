# 20 — ARM compatibility: what the tree actually does

A verdict record. An external "autonomous ARM compatibility framework"
proposal (a daemon that would detect untranslated processes, force a
per-app ABI, and fetch APKs at boot) was checked claim by claim against
**this** tree on 2026-10-23. Most of it does not describe how AOSP works.

This page keeps the verdict table and the corrected design so the reasoning
survives without the original proposal.

**Status:** the CLI-bridge half is **parked and unverified on hardware**; the
rest is **not implemented**. What is actually shipped for ARM64 guests is
[06 — ARM translation (Intel Houdini)](06-ndk-translation.md).

---

## 1. Verdict table

Verdicts: **WRONG** (the code does something else), **WILL NOT COMPILE**,
**ALREADY IMPLEMENTED**, **UNNECESSARY**, **VERIFIED** (feasible, not built).

| # | Claim | Verdict | What the code actually does |
|---|---|---|---|
| 1 | Avoid the `-Xforce-nb-testing` flag | **WRONG (inverted)** | A non-zygote `app_process` reaches `kInitialize` **only** when `force_native_bridge_` is set (`art/runtime/runtime.cc:1182`), and that flag is set **only** by `-Xforce-nb-testing` (`parsed_options.cc:406` → `runtime.cc:1829`). The flag is the mechanism, not something to avoid. |
| 2 | `app_main.cpp` parses `--arm` / `--arm64` and rewrites `argv` | **WILL NOT COMPILE + UNNECESSARY** | `int main(int argc, char* const argv[])` — `app_main.cpp:173`. `argv[j] = argv[j+1]` assigns through a `char* const`. Everything after the class name is already forwarded to Java (`app_main.cpp:292`). |
| 3 | `setenv("ANDROID_TARGET_ISA"…)`, `ANDROID_FORCE_NATIVE_BRIDGE` | **WRONG (invented hooks)** | Neither string exists in `art/`, `frameworks/base/`, `system/` or `bionic/`. |
| 4 | runtime.cc reads an env var to force bridging | **ALREADY IMPLEMENTED** | This port does it from a property, correctly: `persist.aopc.nb.cli` adds `-XX:NativeBridge=` **and** `-Xforce-nb-testing` (`frameworks/base/core/jni/AndroidRuntime.cpp:1151-1156`). |
| 5 | Normalise the ISA in `native_bridge.cc` | **WRONG FILE** | `PreInitializeNativeBridge(app_data_dir, instruction_set)` **ignores** `instruction_set` (`[[maybe_unused]]`, `art/libnativebridge/native_bridge.cc:301`); the ISA is consumed at `cbs->initialize(...)` (`native_bridge.cc:410`). The real fix is one line in `runtime.cc` — and it is already a patch here. |
| 6 | A daemon detects unmanaged/untranslated processes and fixes them | **WRONG PREMISE** | A zygote-forked app arms the bridge at fork from its own `primaryCpuAbi` (`art/runtime/native/dalvik_system_ZygoteHooks.cc:427-437`: `isa != kRuntimeISA` → `kInitialize`). There is no untranslated-but-arm-only app process to find. |
| 7 | The daemon launches APKs via `app_process --arm` | **WRONG MECHANISM** | `app_process` runs a Java `main`; it has no Context, resources or manifest, so it cannot start an Activity. APKs go through zygote + `am start` (`AndroidRuntime.cpp:1151`, zygote leg). |
| 8 | `NativeLibraryHelper.findSupportedAbi(File[], String, boolean)` | **WILL NOT COMPILE** | Real signature: `findSupportedAbi(Handle, String[]) → int` (`frameworks/base/core/java/com/android/internal/content/NativeLibraryHelper.java:234`). It never receives a package name. |
| 9 | Return `INSTALL_FAILED_CPU_ABI_INCOMPATIBLE` to force armeabi-v7a | **WRONG SEMANTICS** | That constant is `-16` (`PackageManager.java:2322`) and means *install failed*. The documented returns are an index into `supportedAbis`, `NO_NATIVE_LIBRARIES = -114`, or `INSTALL_FAILED_NO_MATCHING_ABIS = -113`. |
| 10 | Patch PMS to drop unneeded ABIs | **ALREADY THE DEFAULT** | `copyNativeBinariesForSupportedAbi` resolves one ABI index and copies only `lib/<abi>/` (`NativeLibraryHelper.java:350-382`). |
| 11 | A PMS hook is the way to choose an ABI per app | **UNNECESSARY** | Upstream already has a per-install override: `pm install --abi <ABI_NAME>` (`PackageManagerShellCommand.java:3647`, help text `:5034`), flowing into `derivePackageAbi(..., cpuAbiOverride, …)` (`PackageAbiHelperImpl.java:349`). |
| 12 | Boot-time `curl -s -o …` | **COMMAND DOES NOT EXIST** | `/system/bin/curl` is not in the product, and toybox has `# CONFIG_WGET is not set` (`external/toybox/config-device:335`). Only `nc` is enabled (`CONFIG_NETCAT=y`), with no TLS. |
| 13 | "Boot-time fetch delays boot" | **FALSE PREMISE** | init's `exec` forks and does not block init (`system/core/init/README.md:616`). |
| 14 | `-r` sends SIGHUP, the daemon reloads | **`-r` WOULD KILL THE DAEMON** | `libctrlc` is built **without** the `termination` feature (`external/rust/android-crates-io/crates/ctrlc/Android.bp:17-31`); SIGHUP is only hooked under that feature (`ctrlc/src/lib.rs:44-46`, `src/platform/unix/mod.rs:112`). Default SIGHUP action is terminate. |
| 15 | Hand-rolled `line.contains("\"package\"")` JSON parsing | **DON'T** | `libserde_json` is vendored and available (`external/rust/android-crates-io/crates/serde_json/Android.bp:17`). |
| 16 | A Rust daemon as a vendor binary | **VERIFIED (feasible)** | `rust_binary` modules exist in-tree (`system/core/init/libprefetch/prefetch/Android.bp`); `libctrlc` and `libserde_json` are available. |
| 17 | "Compile using `mmm`" | **STALE** | `unset m`, `mm`, `mmm`, `mmma` in `build/envsetup.sh:1179-1183`; they are standalone scripts in `build/soong/bin/` now. |
| 18 | `services/core/java/com/android/server/pm/NativeLibraryHelper.java` | **WRONG PATH** | Real file: `frameworks/base/core/java/com/android/internal/content/NativeLibraryHelper.java`. ABI *policy* is `services/core/java/com/android/server/pm/PackageAbiHelperImpl.java`. |

## 2. What to build instead

Three moving parts, in this order: **arm the CLI bridge with one baked
property**, **one JSON file with two consumers** (`apps.json` — `abi` and
`props`), and **graphics left where they are** (`/data/aopc/dric/*.conf`,
see [19 — Per-game GL identity spoofing](19-gl-spoofing.md)). No daemon, no
PMS fork, no HTTP client, no second config language.

### 2.1 Raw dex / CLI tools — already in tree, needs switching on

```
patches/android/frameworks/base/aopc-native-bridge-for-app-process-cli.patch
patches/android/art/aopc-native-bridge-cli.patch
```

Verified in the tree at `frameworks/base/core/jni/AndroidRuntime.cpp:1147-1158`
and `art/runtime/runtime.cc:1177-1195`.

**Parked (2026-10-23).** Panda Mouse's vendor APK ships its own `x86_64` libs
and installs as `primaryCpuAbi=x86_64`, so no known tool needs this path
today. The code stays in the tree and is **inert** unless
`persist.aopc.nb.cli` is set; it is still **unverified on hardware**.

Usage:

```bash
app_process -cp /data/local/tmp/tool.dex com.example.Tool arg1
#           ^ classpath             ^ class name is mandatory (app_main.cpp:292)
```

`persist.aopc.nb.cli` is currently **off and set nowhere** — the JNI read is
the only occurrence. It must be **baked**, not seeded:

```make
# device/aopc/aopc/device.mk, beside persist.sys.strictmode.disable
PRODUCT_SYSTEM_PROPERTIES += persist.aopc.nb.cli=true
```

`PRODUCT_SYSTEM_PROPERTIES` and not a boot-time `setprop`: `aopc_seed.sh`
runs as `seclabel u:r:shell:s0`, and an unmatched `persist.*` name has no
`property_contexts` entry — it lands on the `*` → `default_prop` catchall
(`system/sepolicy/private/property_contexts:163`), which `shell` may not set
once SELinux is enforcing. Baked props are also live before the first
process exists, which a seeded one is not.

Cost of default-on: each non-zygote `app_process` pays one houdini init. A
CLI that never loads a guest lib is unaffected; zygote apps take the `zygote`
leg of the same `if` and are unchanged.

`--arm` (32-bit) remains **not implementable**: there is no `lib/arm` guest
set, no `TARGET_NATIVE_BRIDGE_2ND_ABI`, and the patch hardcodes the guest ISA
`"arm64"` at `runtime.cc:1193`.

### 2.2 APKs — zero code

Install `pm install app.apk`; launch `am start -n <pkg>/<activity>` or
`monkey -p <pkg> 1`. Translation is decided at fork. Nothing here needs a
daemon, a JSON file or a PMS patch.

### 2.3 `apps.json` — per-package ABI preference

File `/data/aopc/apps.json`, seeded by `aopc_seed.sh` beside `dric/` (not
`/data/local/tmp`: init's own comment says keep it empty, and the label is
`shell_data_file`). Shape:

```json
{
  "version": 1,
  "apps": {
    "com.rovio.baba":        { "abi": "arm64" },
    "com.nekki.shadowfight": { "abi": "arm64" }
  }
}
```

Not implemented. The shipped mechanism for per-package ABI is upstream's own
`pm install --abi`, plus `persist.aopc.nb.cli` for CLI use.

## 3. Worked example: Panda Mouse's `app_process` injector (measured)

Source: the vendor APK + `assets/`, decompiled with jadx r2736
(`assets/com.panda.mouseinject.dex`), cross-checked with `dexdump -d`, the
`.so`s opened in IDA, and then exercised end to end under QEMU on the
2026-10-16 image. This is the case that motivates §2.1 — and it shows why an
`x86_64` device can still fail after the loader question is settled.

### 3.1 The launch chain

```
nohup_activate.sh
 └─ sh /sdcard/Android/data/com.panda.mouse/files/scripts/activate.sh
     ├─ settings put global block_untrusted_touches 0
     ├─ rm -f /data/local/tmp/2/*.so *.dex *.sh        # stale-artifact guard
     ├─ cp -r {gamepad,touch,mouse}/files/scripts/* /data/local/tmp/2/
     ├─ chmod -R 777 /data/local/tmp/2 ; chmod 555 /data/local/tmp/2/*.so
     └─ sh /data/local/tmp/2/inject2.sh
         └─ nohup app_process -Djava.class.path=/data/local/tmp/2/com.panda.mouseinject.dex \
                  /data/local/tmp/2/ com.chaozhuo.gameassistant.inject.InjectService \
                  >/dev/null 2>&1 &
```

`inject2.sh` repeats that line for up to three dexes (gamepad / mouse /
touch), **all with the same class name**, and discards every byte of output.

The command shape is already correct for this tree, which is worth knowing
before "fixing" it:

- `-Djava.class.path=` is an ART option (`art/runtime/parsed_options.cc:94`).
- the positional `/data/local/tmp/2/` is the parent-dir argument `app_main.cpp`
  explicitly skips (`++i; // Skip unused "parent dir" argument`).
- the third token must be the class name (`app_main.cpp:292`) — a dex path
  there would be looked up as a class.
- the dex is architecture-neutral. Only the `.so` needs a bridge.

### 3.2 What the dex does on load

`InjectService.java:657-690` (jadx; byte-identical to `dexdump` at
`0x2356c-0x2365a`): if `Process.is64Bit()`, try
`x64com.panda.mouselibinject.so` and fall back to
`x86_64com.panda.mouselibinject.so`; otherwise load
`com.panda.mouselibinject.so`.

| file | ELF machine | size | role |
|---|---|---|---|
| `x64com.panda.mouselibinject.so` | `EM_AARCH64` | 61 496 | first choice, 64-bit |
| `x86_64com.panda.mouselibinject.so` | `EM_X86_64` | 60 712 | 64-bit fallback |
| `com.panda.mouselibinject.so` | `EM_ARM` (32-bit) | 40 844 | the *only* 32-bit path |

So on an x86-64 device the first `System.load` **must** throw —

```
dlopen failed: "/data/local/tmp/2/x64com.panda.mouselibinject.so"
  is for EM_AARCH64 (183) instead of EM_X86_64 (62)
```

— and that message is **not the bug**. It is the designed probe, caught one
frame up. Two ways forward, and only two:

1. **Arm the bridge** (§2.1): the AArch64 lib loads under houdini and the
   fallback never runs.
2. **Let the fallback run**: the x86-64 lib loads natively.

`Process.is64Bit()` is unconditionally `true` on this port — there is no
32-bit `app_process` and `abilist32` is empty — so the `EM_ARM` branch is
dead code here, and the "32-bit Android-x86 has no fallback" failure mode
cannot occur.

### 3.3 The x86-64 fallback is a real build, not a stub

The decisive check was IDA, not file size. Both 64-bit libs have the same
NEEDED set (`liblog libm libdl libc`), 53 `FUNC` dynsyms, an exported
`JNI_OnLoad`, and register the **same five natives on the same class**:
`JNI_OnLoad` (arm64 `0x9b84`, x86-64 `0x9adf`) → `GetEnv(JNI 1.6)` →
`FindClass("com/chaozhuo/gameassistant/inject/GetEventService")` →
`RegisterNatives(table, 5)` → returns `0x10006`, or `-1` on any failure.

### 3.4 The conclusion that matters

**A tool that ships its own `x86_64` libs needs no bridge at all.** Panda
Mouse's vendor APK declares arm64-v8a + armeabi-v7a + **x86_64**, so on this
port it installs as `primaryCpuAbi=x86_64` and runs natively; its injector
starts (`bootstrapNative=0`, prints `OK`, `HSServer` LISTENs on 9378).

Before spending a rebuild on `persist.aopc.nb.cli`, check the app's
`lib/x86_64/`. If it has one, the CLI bridge is irrelevant to it.

### 3.5 The counter-example: a re-signed APK

A re-signed APK **cannot** use that injector, and it fails **silently**.
`bootstrapNative` SHA-256s the first certificate of the APK's v2/v3 signing
block and compares it with a constant stored beside the `"APK Sig Block 42"`
literal. A "Mod" is re-signed (`CN=IN`) and returns **-5**, after which
`main()` calls `System.exit(-1)` — exit **255**, no output, because the
logging is licence-gated. This is the app's own anti-tamper, not an ABI,
loader or port problem: the same Mod fails on an arm64 phone.
