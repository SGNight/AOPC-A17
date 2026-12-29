## What this repository is

AOPC is a set of patches and build files: roughly 2 MB of versioned files that turn native **Android 17 (Trunk Staging)** into an operating system for bare-metal x86_64 PCs - real hardware with Intel or AMD graphics. It is not Cuttlefish, not the emulator, not Android-x86.

Neither upstream tree is committed here. `./build.sh sync` fetches both:

- **AOSP** into `android_17/` (about 350 GB), pinned to exact SHAs in `manifests/aosp-android17-pinned.xml`.
- **Mainline Linux** into `linux/`, at tag `5e357b17c0c27529e0b1b9f1cf9abac3050b4d6f` = **v7.3.11**, with AOPC's own patches from `patches/linux/` applied on top.

Everything AOPC adds lives in `android_17/device/aopc/aopc/`, `android_17/vendor/`, `patches/`, `tools/`, `config/`, `firmware/`, `docs/` and `manifests/`. The third-party **binaries** are not in the repository: since 2026-10-13, `tools/fetch-apps.sh` downloads them, pinned by version and sha256, as part of `./build.sh android`.

The lunch target is **`aopc-trunk_staging-userdebug`**, always. A wrong `ANDROID_TARGET` still succeeds and writes into another product's output directory, so check the `TARGET_PRODUCT` line.

## The layout

```text
repo root = AOPC source tree (versioned; ~2 MB + vendored firmware/APKs)
  build.sh ......... sync | mesa | kernel | android | image | run | test | usb | logs | clean
  tools/ ........... mkdisk.sh, build-mesa.sh, run-qemu.sh, test-vm.sh,
                     sync-sources.sh, write-usb.sh, collect-logs.sh, precheck.sh, ...
  config/ .......... aopc.fragment (kernel config over android-base)
  firmware/ ........ i915 + amdgpu blobs, compiled INTO bzImage
  patches/ ......... linux/ + android/<manifest-path>/ (see docs/10-patches.md)
  manifests/ ....... aosp-android17-pinned.xml
  docs/ ............ the knowledge base (00-37 guides + log)
       |
       +-- linux/ (fetched mainline v7.3.11 + patches -> bzImage)
       +-- android_17/ (fetched AOSP checkout, ~350 GB)
             device/aopc/aopc/ .. target: device.mk, BoardConfig.mk, init rc,
                                         fstab, overlays, sepolicy, pc_*.sh helpers
             vendor/litegapps/ ......... native x86_64 GMS
             vendor/termux/ ............ platform-signed shell (uid 0)
             vendor/x86/{aurorastore,mpv,duckduckgo,fdroid,libretube}
             external/minigbm/ ......... gralloc + 5 patches
             external/mesa3d/ .......... GL build source + 12 patches
```

Two apps sit at the top of the tree beside AOPC itself: `aopc-ui/` (the AOPC desktop shell, linked into SystemUI, not a plugin APK) and `aopc-keymapper/` (the game key mapper and Games Manager). `aopc-spoof/` is the identity, held as a nested git repository that mirrors AOPC's copies of the same files; `aopc-spoof/tools/check-drift.sh` says whether the two still agree. `aopc-build-tester/` is AOPC's own arm64 instrument.

## Pinned upstream revisions

- **AOSP**: the `android17-release` branch, project by project, by SHA, in `manifests/aosp-android17-pinned.xml`.
- **Linux**: **v7.3.11** (`5e357b17c0c27529e0b1b9f1cf9abac3050b4d6f`, 2026-12-23). This is a **stable-tree** tag and is absent from `torvalds/linux`; `tools/sync-sources.sh` fetches it from the `stable` remote, which a fresh clone must add first.
- **Firmware**: linux-firmware `main` at `b81d2b4f15d39e6f16cce2ff953b29e7dd41ff2c` (tip of `main`, 2026-12-24). `tools/fetch-firmware.sh --check` proves every blob still hashes to the recorded digest. Five of the 27 blobs moved with this pin - Intel rebuilt its WiFi firmware.
- **Third-party apps**: pinned in `tools/fetch-apps.sh` by version and sha256 - Termux v0.118.3, Material Files v1.7.5, KernelSU manager v3.3.1 (32680), Aurora Store 4.8.4 nightly, mpv 2026-09-17, DuckDuckGo 5.295.3, F-Droid 2.0.2, LibreTube v32.1.

## The build order

The order is mandatory:

```sh
./build.sh sync      # fetch AOSP + kernel at the pinned revisions (needs network)
./build.sh mesa      # cross-build Mesa (the GL driver) for the guest
./build.sh kernel    # configure + build bzImage
./build.sh android   # build the AOSP target
./build.sh image     # assemble a bootable GPT disk image
./build.sh run       # boot that image in QEMU/KVM as a generic PC
```

`mesa` before `android`: without `libgallium_dri.so`, Soong stops. `sync` before everything. A full build is about 216k targets and roughly 4h45m; an incremental Android build is around 1-2 hours.

Other targets:

```sh
./build.sh deps         # check build machine prerequisites
./build.sh kernel-config # configure only, and audit the result
./build.sh test         # boot the image and report whether it came up cleanly
./build.sh usb /dev/sdX # write to a USB stick (--wipe-data for a full write)
./build.sh logs /dev/sdX # pull kernel log + logcat back off that disk
./build.sh clean        # remove build artefacts (does not touch android_17/out/)
```

Environment overrides: `JOBS`, `KERNEL_JOBS` (clamped to at most 16), `SOONG_JOBS` (clamped to at most 4), `ANDROID_TARGET`, `USE_LLVM=1` (must stay 1), `KSU=0`, `DEBUG=1`, `DRIVERS`, `VULKAN_DRIVERS`, `ABIS`. The clamps are enforced in code, not only in the help text, and `build.sh` prints them.

## The preflight gate

`./build.sh kernel`, `./build.sh android` and `./build.sh image` run the lint and XML checks first and stop on a FAIL:

```sh
./tools/precheck.sh          # the files changed against HEAD
./tools/precheck.sh --all    # the whole AOPC tree - what the build runs
./tools/precheck.sh <file>…  # the files you name
```

It takes about ten seconds and catches the class of fault that aapt2 and Soong only report after a multi-minute compile: an XML comment containing `--`, a resource reference nothing declares, a manifest naming a component with no declaring class, a Java or Kotlin file with unbalanced braces or a package that does not match its directory, a call to a framework API that only exists behind one of AOPC's own patches with no `NoSuchMethodError` guard, a patch series that does not land exactly on the tree being built, a tree carrying changes no patch accounts for, and a staged copy that has drifted from its source. Exit 0 means clean, exit 1 means at least one FAIL; a WARN never fails the build.

## Build machine prerequisites

The build machine runs Fedora 44. Use **`dnf`, never `apt`** - some scripts print apt advice, and that advice does not apply.

- Python 3.11 must be first on `PATH`, because the build machine defaults to 3.14 and AOSP tooling needs 3.11: `export PATH="$HOME/.local/bin/py311:$PATH"`.
- There is no GitHub SSH key on the build machine, so the global `url."https://github.com/".insteadOf "git@github.com:"` rewrite is required.
- Mesa wants `~/.cargo/bin/bindgen` (0.73.2). Never overwrite `out/soong/host/linux-x86/bin/bindgen` - Soong needs its own.
- `soong_build` runs out of memory at around 28 GB RSS. It needs swap, `JOBS=4` and `GOMEMLIMIT` unset.
- Never `-j$(nproc)`. The maximum is `-j16`, and only one build at a time.
- Fresh stable tags need the `stable` remote, which `torvalds/linux` does not have.
- Long jobs: `setsid … < /dev/null > logs/<name>.log 2>&1 &`. Never delete or overwrite logs - date-suffix new ones.

## The image, the disk and GRUB

`./build.sh image` (`tools/mkdisk.sh`, rootless) builds the GPT `android-pc.img`: 16976 MiB by default, holding an ESP (FAT32: GRUB standalone, bzImage, ramdisk), then system, vendor, metadata and userdata. The product and system_ext partitions fold into `/system`. There is no AVB and no A/B. Mounts are by GPT PARTNAME, and the boot disk is found through `androidboot.boot_part_uuid`, never a hardcoded `/dev` node path. `COMPRESS=1` produces the release set: `android-pc.img.zst` plus a sha256.

The GRUB menu carries four entries, each opening a submenu with a normal and a verbose boot. The default is the quiet one; the verbose entry runs `loglevel=7` and is the one that looks hung while it is only painting. `GRUB_TIMEOUT` defaults to 20 seconds. The menu itself is themed, drawn by gfxmenu, and the theme lives in the repository under `grub-theme/`.

The installer (`aopc_install.sh`, in `/system_ext/bin`) is dormant in every image this tree builds: it refuses to run unless `ro.boot.aopc_install=1` is on the kernel command line, and nothing sets that flag today.

## The patch series

No edits are made inside upstream trees. Out-of-tree changes live as patch files, and the directory a patch sits in is its destination:

```text
patches/linux/*.patch ......................... -> linux/ (the kernel clone)
patches/android/<manifest project path>/*.patch -> android_17/<same path>
```

```sh
./build.sh sync patches   # apply the series; re-runnable
```

Applying is re-runnable and deduplicates by patch subject. A patch that neither applies nor is already applied is a **hard error**, not a warning: it means the project is at a revision the patch was not written against. To add one, commit inside the project, export with `git format-patch` into the right directory, and keep the `NNNN-` prefixes sequential per directory. To disable one without deleting it, rename it to `*.patch.disabled`.

The current set: 21 kernel patches, 12 for Mesa, 6 for minigbm, 35 for frameworks/base, 20 for frameworks/native, 3 for bionic, and smaller series for Launcher3 (7), Settings (4), hardware/interfaces (1), system/core (1), art (1) and system/vold (1).

## Testing

`./build.sh test` (`tools/test-vm.sh`, `TIMEOUT=600`) boots the image in QEMU and asserts on the result, including that the launcher resumed and that the KernelSU driver is present in the log. `tools/test-aopc-ui.sh [serial]` drives a running PC over adb and asserts on the taskbar, the app drawer, the recents view, the Action Center and the volume panel - no build needed.

> QEMU is not yet a test target. The default `GPU=virgl` guest kernel-panics in the virtio-gpu fence path before the launcher, and `GPU=simple` boots past GRUB but never gets a network lease, so adb never comes up. A live PC on adb TCP (guest port 33445) is the strongest signal available, and it should be checked before a QEMU run is started.

## The tools worth knowing

- `tools/precheck.sh` - the lint and XML gate. Run it on its own to see the report without building.
- `tools/fetch-apps.sh` - the third-party APK pins. Run it standalone to check a pin without starting a 20-minute build. A cold cache needs the network, and every failure is a hard fail.
- `tools/fetch-firmware.sh` - the firmware blobs, with a `--check` mode that proves the digests.
- `tools/mkdisk.sh` - the disk image and GRUB.
- `tools/run-qemu.sh` - the development loop; `DISPLAY_MODE=vnc` covers the remote case.
- `tools/port-device.sh` - the single list of candidate adb addresses. `ADB_SERIAL` overrides it.
- `tools/reset-lock-key.sh` - the keystore repair. It refuses to run while the partition is mounted.
- `tools/port-disk-hotswap.sh` - `attach`, `release` and `check` for the PC's disk.

## Silent-failure traps

These are worth stating because each of them lets a build or an install look successful while it is not.

- A wrong `ANDROID_TARGET` succeeds into another product's output directory.
- A failed `mesa` build leaves the previous `libgallium_dri.so` in place, and the Android build still succeeds. Check Mesa's own exit code.
- An interrupted `repo sync` leaves empty trees; `sync verify` repairs them.
- `olddefconfig` silently drops symbols. The `kernel-config` audit expects 9 DROPPED symbols and nothing else; anything else is a regression.
- Killing a build wrapper orphans Soong and ninja children holding `out/.lock`, and the next build dies on the lock. Look for strays with `ps` before restarting, and never `pkill -f <pattern>` - it matches the shell running it.
- Removing an app from the image can leave a dangling package entry or preferred-apps row, and the failure surfaces at runtime rather than at build time.
