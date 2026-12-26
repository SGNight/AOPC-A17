# 06 — ARM translation (Intel Houdini)

x86_64 Android cannot run ARM native code without a translator. The bridge is
**Intel Houdini**, replacing an earlier **Berberis** / `libndk_translation`
experiment. ARM64 (aarch64) guest code runs on x86_64 through Android's
native-bridge interface. There is **no 32-bit ARM path**, which matches
`TARGET_NATIVE_BRIDGE_ABI := arm64-v8a` (empty `abilist32`).

## How Android loads it

Verified against zygote/ART source:

- `AndroidRuntime.cpp:1143` reads `ro.dalvik.vm.native.bridge` and — **zygote
  only** — passes it as `-XX:NativeBridge=libnb.so`.
- `runtime.cc:2284` → `LoadNativeBridge()` → `native_bridge.cc` `dlopen`s it
  from the **system namespace** (`/system/lib64/libnb.so`) and `dlsym`s
  the single required symbol **`NativeBridgeItf`** (interface version must be
  ≥ 3, or zygote aborts).
- The **binfmt** path handles arm64 *native executables* (`e_machine 0xb7`):
  `init.houdini.rc` — installed from the **libnb** repo, not from the
  translator's — mounts `/proc/sys/fs/binfmt_misc` on `early-init` and
  registers the two entries on `ro.dalvik.vm.native.bridge=libnb.so` →
  `/system/bin/aopchd64`. init parses it on its own: `LoadBootScripts` walks
  `/system/etc/init`, so it needs no `import`.

Both are selectable per-boot; only one `ro.dalvik.vm.native.bridge` is active.

**The rc has to follow the bridge name, and the policy has to let init write.**
The translator's own rc registers on `ro.dalvik.vm.native.bridge=libhoudini.so`,
so once the bridge is renamed it registers **nothing** — the arm64 exec path
stops working and the JNI path carries on, which reads as "arm64 binaries are
not translated" and not as a config error. And init needs two SELinux
permissions it does not have by default (`proc:dir mounton` to mount
`binfmt_misc`, `binfmt_miscfs:file write` to write the registration strings);
without them the exec path is silently not registered **on an enforcing
build**. The port measures in permissive mode, where the denials are logged and
ignored. Both live in the libnb repo: `etc/init/init.libnb.rc` and
`sepolicy/libnb_binfmt.te`.

## What is prebuilt

**Three** modules, and no more:

| Module | Installs to | Why prebuilt |
|---|---|---|
| `libhoudini` | `/system/lib64/libhoudini.so` | the translator; proprietary Intel blob |
| `aopchd64` | `/system/bin/aopchd64` | the binfmt runner (the module keeps the name `houdini64`) |
| `houdini_guest_libc` | `/system/lib64/arm64/libc.so` | guest libc, `stem: "libc"` + `relative_install_path: "arm64"` |

Everything else auto-builds from `TARGET_NATIVE_BRIDGE_{ARCH,ARCH_VARIANT,
CPU_VARIANT,ABI}` in `BoardConfig.mk` — about **411 guest libs** in
`/system/lib64/arm64/`.

- `houdini/Android.bp` — `cc_prebuilt_*` with `compile_multilib: "64"`,
  `strip: {none: true}`, `check_elf_files: false`. ELFs must be `cc_prebuilt_*`;
  the build refuses ELF binaries installed via `PRODUCT_COPY_FILES`.
- `houdini/etc/…` — non-ELF support (`cpuinfo.arm64.txt`, the two
  `binfmt_misc` registration strings), installed with `PRODUCT_COPY_FILES`.
  The init rc is **not** here any more: it comes from the libnb repo, because
  it has to register on `ro.dalvik.vm.native.bridge=libnb.so` and the
  translator's does not.
- `houdini/build.prop.reference` — the `build.prop` these were extracted from;
  records `ro.system.product.cpu.abilist=x86_64,arm64-v8a`.
- `ndk/` — **gone** (2026-11-21). The berberis bridge's `Android.bp`, its blobs
  and its two staging tools were deleted; see below for why the disabled file
  was there in the first place.

## Two traps, both hit

**Install collision is worse than a duplicate-module error.** Renaming
`ndk_guest_libc` to `houdini_guest_libc` avoided the *module name* clash, so
Soong stayed quiet — but both still installed `/system/lib64/arm64/libc.so`, and
kati failed 11 minutes in:

```
error: overriding commands for target
`out/target/product/aopc/system/lib64/arm64/libc.so', previously defined at ...
```

A same-path prebuilt of a source-built module is a hard **install-collision**; a
same-**name** one is a **duplicate-module** error. They are different failures
and only the second is caught early. Soong scans every `Android.bp` under
`device/aopc` regardless of whether anything references it, so keeping a
disabled bridge's build file in the tree is enough to collide. It was renamed
to `Android.bp.disabled` for years, and on 2026-11-21 it was deleted instead:
nothing referenced the bridge but the bridge's own staging tools, and a file
that is renamed to be invisible is still a file somebody has to remember not
to rename back.

**An rc file that is copied but never imported is dead code.**
`init.houdini.rc` was installed correctly and never referenced, so the
binfmt_misc registrations never ran and arm64 native executables were silently
not translated. The ART/dalvik path was unaffected, which is exactly why a boot
looked healthy and hid it. `init.rc` imports `init.${ro.hardware}.rc`; that file
must import anything else it depends on.

## SELinux

The device boots **permissive** (`androidboot.selinux=permissive` in
`mkdisk.sh`, both GRUB entries) and berberis shipped with zero sepolicy and
worked, so Houdini ships none for parity. If ever flipped to enforcing,
`aopchd64` needs an `_exec` label — binfmt_misc execs it.

## Verify on first boot

```bash
getprop ro.dalvik.vm.native.bridge          # -> libhoudini.so
logcat | grep -i nativebridge               # watch for "Unsupported native bridge API"
cat /proc/sys/fs/binfmt_misc/arm64_exe      # registered — the binfmt path
```

`libhoudini.so` is **stripped**, so `NativeBridgeItf.version` cannot be read
statically; the logcat line is what confirms it is ≥ 3.

Full analysis + staging copy: `/run/media/lenovo/Dev/libhoudini/`
(`README.md`, `gen-houdini-bp.sh`, `fix_permissions.sh`).
