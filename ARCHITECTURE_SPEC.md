# AOPC Architecture

This document is a map of how AOPC is put together. It covers the repository
layout, build pipeline, boot flow, graphics stack, Android system layer, and
the main AOPC components. For detailed procedures and measurements, follow the
links into `docs/`.

AOPC is a customized AOSP Android 17 r2 system for bare-metal x86_64 PCs. It
boots from UEFI with a mainline Linux kernel and Mesa graphics, runs native
x86_64 Android apps, translates ARM64 apps with Intel Houdini, and includes
patches for game and app compatibility, the Game Manager key mapper, and
per-app identity spoofing.

The scripts (`build.sh`, `tools/*.sh`) are the executable source of truth. If a
page disagrees with a script, the script is correct.

## Repository layout

| Path | Contents |
|---|---|
| `build.sh` | Main build entry point: `sync`, `mesa`, `kernel`, `kernel-config`, `android`, `image`, `run`, `test`, `usb`, `logs`, `deps`. |
| `tools/` | Build scripts, image and USB tools, diagnostics, host tests, app staging/build scripts, and validation checks. |
| `patches/` | Kernel, AOSP, libnb, and GRUB patch series. The directory path is the patch destination. |
| `config/aopc.fragment` | Kernel configuration fragment merged over Android's base config. |
| `firmware/` | Firmware blobs linked into the kernel image. |
| `manifests/` | Pinned AOSP manifest. |
| `android_17/device/aopc/` | AOPC target: product and board makefiles, init scripts, SELinux policy, overlays, firmware, identity tables, control daemon, sensors HAL, and the native bridge module. |
| `android_17/vendor/` | Tracked recipes for third-party apps; binary payloads are fetched and verified by hash. |
| `aopc-ui/` | Desktop shell compiled into SystemUI. |
| `aopc-keymapper/` | Game Manager app and native control model. |
| `aopc-help/` | Offline user guide app. |
| `aopc-widgets/` | Launcher widgets. |
| `aopc-wallpapers/` | Wallpaper picker provider app. |
| `aopc-setupwizard/` | First-boot setup app. |
| `aopc-build-tester/` | Standalone ARM probe app. |
| `aopc-spoof/` | Identity system mirror, daemon source, tests, and drift checks. |
| `grub-theme/` | GRUB boot menu theme. |
| `docs/` | Engineering guides, references, measurements, and append-only log. |
| `ARCHITECTURE_SPEC.md` | This document. |
| `AGENTS.md` | Repository rules for contributors and coding agents. |

Upstream trees are not committed. `./build.sh sync` fetches AOSP into
`android_17/` at the pinned manifest and the Linux kernel into `linux/` at
`v7.3.11`.

## Build pipeline

The required order is:

```text
sync -> mesa -> kernel -> android -> image -> run/usb
```

- `sync` fetches AOSP, the kernel, and patches, then applies the patch series.
- `mesa` cross-builds Mesa and installs its libraries into the target tree.
  This must run before `android`; Soong stops without `libgallium_dri.so`.
- `kernel` configures and builds `bzImage` with AOSP's prebuilt clang
  (`USE_LLVM=1`) and KernelSU built in.
- `android` builds the `aopc-trunk_staging-userdebug` target.
- `image` assembles the GPT disk image, ESP, GRUB configuration, and
  installable release archives.
- `run` and `test` boot the image in QEMU/KVM; `usb` writes it to a drive.

`tools/precheck.sh` runs fast offline checks before builds, including XML,
staging, patch series, keymaps, and identity drift. Full build output lands in
`out/`, release images in `release/`, and logs in `logs/`; none of these are
tracked in git.

## Kernel and boot

- The kernel is mainline Linux `v7.3.11` plus 24 patches in `patches/linux/`.
- Configuration starts from `x86_64_defconfig`, merges Android's
  `b/android-6.12/android-base.config`, then `config/aopc.fragment`, and runs
  `olddefconfig`. `./build.sh kernel-config` audits the result against the
  expected dropped-symbol baseline.
- Intel i915 and AMD firmware blobs are linked into `bzImage` through
  `CONFIG_EXTRA_FIRMWARE`. NVIDIA GSP firmware ships in a separate initramfs
  (`gpufw.img`) beside the kernel on the ESP.
- KernelSU is built in (`CONFIG_KSU=y`), never built as a loadable module.
- GRUB on the FAT32 ESP loads `bzImage` and the Android ramdisk. The first-stage
  init mounts `system`, `vendor`, and `metadata`, then execs `/system/bin/init`.
  `data` is mounted later. Partitions are identified by GPT partition name and
  the ESP partition UUID.
- SELinux runs permissive on the kernel command line by deliberate project
  choice.
- The disk image defaults to 16976 MiB: 6144 MiB system, 2048 MiB vendor,
  64 MiB metadata, an ESP, and the remainder in userdata. Image creation uses
  `sgdisk`, `mtools`, `e2fsprogs`, and GRUB tools without root privileges.

See `docs/02-building.md`, `docs/03-kernel.md`, and
`docs/11-image-installer.md`.

## Graphics stack

- Mesa `26.3.3` is cross-built with `tools/build-mesa.sh` for `x86_64` and
  `x86`. Default Gallium drivers are `iris`, `crocus`, `radeonsi`, `r600`,
  `nouveau`, `virgl`, `softpipe`, and `zink`. Vulkan drivers include `intel`,
  `amd`, and `nouveau` (NVK), subject to the Rust toolchain available at build
  time.
- `aopc_select_egl.sh` runs at early boot, detects display and render GPUs,
  and publishes the EGL/Vulkan/gralloc choices through Android properties.
  Under PRIME offload, SurfaceFlinger composites on the display GPU.
- `minigbm` provides gralloc with AOPC patches for the `pc` platform, AMD dumb
  buffers, DRM node selection, and vendor naming.
- Mesa `drirc` supplies per-application GL/Vulkan vendor, renderer, version,
  and extension overrides. The Game Manager writes per-package configuration
  files, and the control daemon projects them into `/data/aopc/dric`.

See `docs/05-mesa-graphics.md` and `docs/19-gl-spoofing.md`.

## Android system layer

`android_17/device/aopc/aopc/` contains the AOPC target:

- `aopc.mk`, `device.mk`, `BoardConfig.mk`, `handheld_system_ext.mk` define
  the product, packages, properties, partitions, and board options.
- `init.aopc.rc`, `fstab.aopc`, and `aopc_*.sh` scripts handle boot, mounts,
  graphics selection, logging, preload, and first-boot setup.
- `sepolicy/` defines AOPC domains, file labels, and property rules.
- `overlay/` supplies framework and SystemUI resources such as desktop mode,
  freeform windows, cursor size, and the default wallpaper.
- `identity/` holds the identity property table, armed packages, hidden paths,
  hidden packages, memory body, and CPU body.
- `houdini/`, `libnb/`, and the scripts around them configure Intel Houdini
  ARM64 translation; `libnb` is a separate repository fetched at a pinned
  commit.
- `identity/`, `aopc_control.c`, and `aopc_seed.sh` implement the identity
  runtime and its root control daemon.
- `sensors/` implements the AIDL sensors HAL and sensor fusion.
- `aopc_preload.sh`, `aopc_install.sh`, and related scripts seed data and
  install preloaded apps on first boot.

## Identity and game compatibility

Identity is compiled into the system and applied per armed package:

- bionic answers property reads, property descriptors, property-area walks, and
  libc `/proc/cpuinfo` reads.
- `frameworks/base` arms packages at zygote fork, sets `android.os.Build`
  fields, and filters hidden packages.
- Kernel patches handle `/proc` restrictions, file path policy, memory and CPU
  bodies, kernel release and machine answers, UID-based matching, and
  `TracerPid` filtering.
- The root daemon `/vendor/bin/aopc_control` applies identity tables and
  profiles, refreshes policy tables, writes per-package graphics configs, and
  performs package operations the Game Manager cannot do itself.
- Intel Houdini translates ARM64 apps, with `libnb.so` patching the donor
  translator in memory to hide x86_64 details from translated apps.

See `docs/19-gl-spoofing.md`, `docs/20-arm-compat.md`,
`docs/21-keymapper.md`, and `aopc-spoof/docs/how-it-works.md`.

## AOPC apps

- **AOPC UI** (`aopc-ui/`) is compiled into SystemUI as `AOPCUIShared` and
  provides the taskbar, app drawer, Action Center, calendar, battery panel,
  window captions, and desktop settings. Launcher3 remains the HOME layer.
- **Game Manager** (`aopc-keymapper/`, package `com.aopc.keymapper`, module
  `GamesManager`) manages game layouts, key mapping, overlays, identity
  profiles, and launching games. The input engine is native code in
  `libinputflinger`.
- **AOPC Help** (`aopc-help/`) is a static offline guide built from Markdown
  assets.
- **Widgets**, **Wallpapers**, **Setup Wizard**, and **Build Tester** are
  separate AOPC apps; their README files describe their builds and checks.

Apps are compiled as AOSP modules. Their fast app-only scripts are for
iteration; the shipping path is `./build.sh android`.

## Verification

Run these checks after changes:

```sh
./tools/precheck.sh
./tools/check-patch-series.sh          # after changing patches/
./tools/host-tests/run-host-tests.sh
./tools/host-tests/run-setupwizard-tests.sh
./tools/typecheck-java.sh
./tools/typecheck-aopc-ui.sh
./tools/check-aopc-rules.sh
aopc-spoof/tools/check-drift.sh        # after identity changes
```

Boot behaviour is verified with `./build.sh test` in QEMU and by running on
real x86_64 hardware over ADB. See `docs/12-testing.md` and
`docs/42-collecting-device-logs.md`.
