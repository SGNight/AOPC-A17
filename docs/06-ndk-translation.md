# ARM translation with Intel Houdini

x86_64 Android cannot run ARM native code without a translator. AOPC uses Intel
Houdini, which replaced an earlier Berberis / `libndk_translation` experiment.
ARM64 (aarch64) guest code runs on x86_64 through Android's native-bridge
interface. There is no 32-bit ARM path, matching
`TARGET_NATIVE_BRIDGE_ABI := arm64-v8a` and an empty `abilist32`.

## How Android loads the bridge

Verified against zygote and ART source:

- `AndroidRuntime.cpp:1143` reads `ro.dalvik.vm.native.bridge` and, in zygote
  only, passes it as `-XX:NativeBridge=libnb.so`.
- `runtime.cc:2284` calls `LoadNativeBridge()`. `native_bridge.cc` then
  `dlopen`s the library from the system namespace (`/system/lib64/libnb.so`) and
  resolves the single required symbol `NativeBridgeItf`. The interface version
  must be at least 3 or zygote aborts.
- The binfmt path handles arm64 native executables (`e_machine 0xb7`). The init
  script comes from the libnb source, not from the translator, and registers
  the entries for `ro.dalvik.vm.native.bridge=libnb.so` to run through
  `/system/bin/aopchd64`. Init finds the script without an `import` because
  `LoadBootScripts` walks `/system/etc/init`.

The bridge can be selected per boot, but only one
`ro.dalvik.vm.native.bridge` value is active.

The init script must follow the bridge name. The translator's own init script
registers on `ro.dalvik.vm.native.bridge=libhoudini.so`; once the bridge is
renamed, it registers nothing, so arm64 executables silently stop working while
the JNI path continues. This looks like broken translation rather than a
configuration error. Init also needs two SELinux permissions it does not have
by default: `proc:dir mounton` for `binfmt_misc` and
`binfmt_miscfs:file write` for the registration strings. Without them the
executable path is not registered on an enforcing build. AOPC runs in permissive
mode, where denials are logged and ignored. Both files are in the libnb source:
`etc/init/init.libnb.rc` and `sepolicy/libnb_binfmt.te`.

## Prebuilt modules

There are three prebuilt modules:

| Module | Installs to | Purpose |
|---|---|---|
| `libhoudini` | `/system/lib64/libhoudini.so` | Proprietary Intel translator |
| `aopchd64` | `/system/bin/aopchd64` | binfmt runner; the module keeps the name `houdini64` |
| `houdini_guest_libc` | `/system/lib64/arm64/libc.so` | Guest libc with `stem: "libc"` and `relative_install_path: "arm64"` |

Everything else is built automatically from
`TARGET_NATIVE_BRIDGE_{ARCH,ARCH_VARIANT,CPU_VARIANT,ABI}` in `BoardConfig.mk`,
including about 411 guest libraries in `/system/lib64/arm64/`.

- `houdini/Android.bp` declares `cc_prebuilt_*` modules with
  `compile_multilib: "64"`, `strip: {none: true}`, and
  `check_elf_files: false`. ELF files must use `cc_prebuilt_*`; the build
  rejects ELF binaries installed through `PRODUCT_COPY_FILES`.
- `houdini/etc/...` holds non-ELF support files (`cpuinfo.arm64.txt` and the
  two `binfmt_misc` registration strings), installed with
  `PRODUCT_COPY_FILES`. The init script is no longer here; it comes from the
  libnb source because it must register on `libnb.so`.
- `houdini/build.prop.reference` records the `build.prop` the files were
  extracted from, including `ro.system.product.cpu.abilist=x86_64,arm64-v8a`.
- `ndk/` was removed on 2026-11-21. The Berberis bridge's `Android.bp`, its
  blobs, and its two staging tools were deleted.

## Build traps

An install collision is not the same as a duplicate-module error. Renaming
`ndk_guest_libc` to `houdini_guest_libc` avoided the module-name clash, so Soong
stayed quiet, but both modules still installed `/system/lib64/arm64/libc.so`.
Kati failed after 11 minutes:

```
error: overriding commands for target
`out/target/product/aopc/system/lib64/arm64/libc.so', previously defined at ...
```

A same-path prebuilt of a source-built module causes an install collision; a
same-name module causes a duplicate-module error. Only the duplicate-module
error is caught early. Soong scans every `Android.bp` under `device/aopc` even
when nothing references it, so a disabled bridge's build file is enough to
collide. The file was renamed to `Android.bp.disabled` for a long time and
deleted on 2026-11-21. Nothing used the bridge except its own staging tools, and
a disabled file still had to be remembered and kept disabled.

An init script that is copied but never imported is dead code. `init.houdini.rc`
was installed correctly but never referenced, so the binfmt registrations never
ran and arm64 native executables were silently not translated. The ART/dalvik
path still worked, which is why boot appeared healthy. `init.rc` imports
`init.${ro.hardware}.rc`, and that file must import any additional script it
needs.

## SELinux

AOPC boots permissive (`androidboot.selinux=permissive` in `mkdisk.sh`, on both
GRUB entries). Berberis shipped with no sepolicy and worked, so Houdini ships
none as well. If the build switches to enforcing, `aopchd64` needs an `_exec`
label because binfmt_misc executes it.

## Verify on first boot

```bash
getprop ro.dalvik.vm.native.bridge          # -> libnb.so (or libhoudini.so with the old bridge)
logcat | grep -i nativebridge               # watch for "Unsupported native bridge API"
cat /proc/sys/fs/binfmt_misc/arm64_exe      # registered: the binfmt path is active
```

`libhoudini.so` is stripped, so `NativeBridgeItf.version` cannot be read
statically; the logcat line confirms that it is at least 3.

The full analysis and staging copy are in
`/run/media/lenovo/Dev/libhoudini/` (`README.md`, `gen-houdini-bp.sh`,
`fix_permissions.sh`).
