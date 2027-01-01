# Building AOPC

## Build order

Run steps in this order: `sync -> mesa -> kernel -> android -> image -> run`.
`mesa` is required before `android`; without `libgallium_dri.so`, Soong stops.

| Step | Command | Environment variables and defaults |
|---|---|---|
| sync | `./build.sh sync [aosp\|kernel\|patches\|verify]` | `JOBS=32`, `REFERENCE=<path>` (reuse git objects), `PINNED=0` |
| mesa | `./build.sh mesa` | `DRIVERS=iris,radeonsi,nouveau,virgl,softpipe,zink`, `VULKAN_DRIVERS=nouveau`, `ABIS="x86_64 x86"`, `BINDGEN=<path>`, `JOBS` |
| kernel | `./build.sh kernel [kernel-config]` | clamped to `min(JOBS,16)`; override with `KERNEL_JOBS`; `USE_LLVM=1` mandatory |
| android | `./build.sh android` | `ANDROID_TARGET=aopc-trunk_staging-userdebug`; clamped to `min(JOBS,16)`, override with `SOONG_JOBS` |
| image | `./build.sh image` | `DISK_SIZE_MB=14336`, `SYSTEM_MB=6144`, `GRUB_DEFAULT=2` (the verbose entry is default), `KERNEL_EXTRA_ARGS`; `COMPRESS=1`, `ZSTD_LEVEL=-19`, `SEVENZ=0` |
| run | `./build.sh run` or `qemu.sh` | `GPU=virgl`, `DISPLAY_MODE=auto\|gtk\|vnc\|none`, `ADB_PORT=5555`, `CPUS=8`, `MEM=8G` |
| test | `./build.sh test` | `TIMEOUT=600` |
| usb/logs | `./build.sh usb /dev/sdX` | `--wipe-data`, `--dry-run` |
| clean | `./build.sh clean` | does not delete `android_17/out/`, deliberately |

On the 24-core, 31 GB build machine, a full build handles about 216,000 targets
and takes about 4 h 45 min. An incremental `m` takes 1 to 2 hours (measured
runs: 02:21:30 and 01:47:59). The 30 to 45 minute figure in older PC notes
belongs to a 192-core, 246 GB machine, not this one.

The job clamps are enforced in `build.sh`: `KERNEL_JOBS` and `SOONG_JOBS` are
both capped at 16, and the effective values are printed under `jobs`. The owner
chose `-j16` for both targets on 2026-12-31; `soong_build` can still run out of
memory at about 28 GB RSS, so the 63 GB swap must stay available. Never use
`-j$(nproc)`.

## What a fresh clone does not have

This repository is the AOPC integration layer: about 2 MB of recipes, patches,
and tools. Several large components are fetched rather than committed.

| Component | Size | Source | Fetched by |
|---|---|---|---|
| AOSP | about 350 GB, 1084 projects | `manifests/aosp-android17-pinned.xml`, exact revisions | `./build.sh sync` |
| Kernel | about 4 GB | mainline tag `v7.3.11` | `./build.sh sync` |
| Intel translator payload | about 138 MB, 424 files | `github.com/SGNight/vendor_intel_proprietary_houdini` | `tools/fetch-houdini.sh` |
| Third-party APKs | about 350 MB | upstream release URLs | `tools/fetch-apps.sh` |
| Widevine CDM (optional) | about 25 MB | `github.com/SGNight/vendor_google_proprietary_widevine-prebuilt` | `tools/fetch-widevine.sh` |
| GPU and WiFi firmware | about 30 MB | `linux-firmware`, pinned per file | tracked in `firmware/`, refreshed by `tools/fetch-firmware.sh` |

`./build.sh sync` fetches AOSP and the kernel. `./build.sh android` fetches the
translator payload (including running `tools/fetch-houdini.sh`), the APKs, and,
if missing, Widevine. The libnb source is tracked in
`android_17/device/aopc/aopc/libnb/`.

Every download is pinned and offline-safe after the first run. Pins are the
sha256 values in `tools/houdini-payload.sha256`, the `SHA` values in
`tools/fetch-apps.sh`, and the digests inside each firmware tree. A second run
hashes the files already present and avoids the network. The offline guarantee
is that the installed file matches its pin.

Two fetches do more than copy files:

- `tools/fetch-houdini.sh` writes 415 files and applies AOPC's one-instruction
  fix to `libwebviewchromium_plat_support.so`; the vendor copy traps in
  `JNI_OnLoad` and crashes Candy Crush. It also bridges `bin/houdini64` through
  the shim with libnb's own tool. It verifies the vendor bytes before patching,
  so a changed upstream file fails loudly.
- `tools/fetch-widevine.sh` is optional. Widevine is inherited with
  `inherit-product-if-exists`, so AOPC builds with or without it. Without it,
  Widevine DRM is unavailable (Netflix and similar apps report an unsupported
  device), while other apps work and AOSP's ClearKey factory still works.

Budget about 500 GB of disk for a full build: 350 GB for AOSP, 4 GB for the
kernel, about 130 GB for build output, and the rest for payloads and images.
See [hardware support](41-hardware-support.md) for known-working machines and
troubleshooting for WiFi, wired network, sound, and touchpad.

## Preflight checks

`./build.sh kernel`, `./build.sh android`, and `./build.sh image` run
`./tools/precheck.sh --all` first and stop on a failure. It takes about ten
seconds and catches faults that aapt2 and Soong otherwise report after a
multi-minute compile:

- XML comments containing `--`, which is illegal inside `<!-- -->`.
- `@drawable/...` or `R....` references to resources that are not declared.
- A manifest component with no declaring class.
- A Java or Kotlin file with unbalanced braces or a package that does not match
  its directory.
- A call to a framework API that exists only through an AOPC patch, without a
  `NoSuchMethodError` guard.
- A patch series that does not apply exactly to the tree being built.
- Changes in a tree that no patch accounts for.
- A staged copy such as `android_17/vendor/aopc/...` that has drifted from its
  source.

`tools/precheck.sh` can be run alone:

| Command | Scope |
|---|---|
| `./tools/precheck.sh` | files changed from HEAD (default) |
| `./tools/precheck.sh --all` | the whole integration layer, as the build runs it |
| `./tools/precheck.sh <file>...` | the named files |

Exit 0 is clean; exit 1 means at least one failure. Warnings never fail the
build. The build uses `--all` because a build compiles the whole tree, not only
today's diff; an early version of the gate accidentally stripped `--all` and
checked only working-tree changes.

Two lint rules were adjusted when `--all` widened the sweep:

- Test source sets may keep the package of the code under test because those
  classes are package-private and compiled into the test harness. The package
  check skips test directories.
- `import static a.b.C.member` names a member, not a type, so reading `static`
  as the name incorrectly flagged static imports as unused.

## App artifacts: `tools/fetch-apps.sh`

`build.sh android` calls `./tools/fetch-apps.sh` before `stage-aopcui.sh`. It
populates `android_17/vendor/` with the third-party APKs, which have not been
committed since 2026-10-13 (about 350 MB). Run it alone to check a pin without
starting a long build:

```bash
./tools/fetch-apps.sh              # all seven
./tools/fetch-apps.sh mpv termux   # just these two
```

The pins:

| Key | Version | Destination |
|---|---|---|
| `termux` | v0.118.3 (`+github-debug_x86_64`) | `vendor/termux/termux.apk` |
| `termux_bootstrap` | `bootstrap-2026.10.11-r1+apt.android-7` | `vendor/termux/bootstrap-x86_64.zip` |
| `materialfiles` | v1.7.5 | `vendor/x86/materialfiles/MaterialFiles.apk` |
| `kernelsu_manager` | v3.3.2 (32767) | `vendor/x86/kernelsu/KernelSU.apk` |
| `aurorastore` | 4.8.5 nightly (`2026-12-13`) | `vendor/x86/aurorastore/AuroraStore.apk` |
| `mpv` | `2026-09-17` | `vendor/x86/mpv/Mpv.apk` |
| `duckduckgo` | F-Droid `52953000` (5.295.3, 181 MB universal) | `vendor/x86/duckduckgo/DuckDuckGo.apk` |
| `fdroid` | `2000052` (2.0.2) | `vendor/x86/fdroid/F-Droid.apk` |
| `libretube` | `v32.1` (32.1) | `vendor/x86/libretube/LibreTube.apk` |

Behavior and constraints:

- A cold cache needs network access. There is no committed fallback or second
  source. If github.com or f-droid.org is unreachable, the step fails and
  `android` stops before Soong runs.
- Every error is fatal: an unreachable server, sha256 mismatch, APK without
  `lib/x86_64/` entries, or unwritable destination exits non-zero instead of
  installing an unverified file. A wrong-ABI app otherwise appears only after
  the app is opened. `NO_JNI` names artifacts with no native code (currently
  only LibreTube), for which the ABI check is skipped.
- The offline guarantee is the installed file, not a cache. `out/apps/` is only
  download staging; a successful download moves into the vendor tree, and a
  leftover from a failed run is deleted rather than reused. A second run hashes
  the destination against its pin and avoids the network.
- `termux` is special: its JNI libraries are extracted to
  `vendor/termux/lib/x86_64/` on every run even when the APK is already
  present. A cached APK without extracted libraries breaks kati with a missing
  file error because system apps do not have their native libraries extracted
  (termux/termux-app#2445).
- To bump a pin, change `VERSION`, `URL`, and `SHA` together in
  `tools/fetch-apps.sh`, which is the canonical pin. Each `Android.bp` copies it
  in a provenance comment, which must also be updated. For KernelSU, update
  `KSU_GIT_VERSION` in `build.sh:kernel` to the manager's versionCode minus
  30000 ([KernelSU](04-kernelsu.md)).
- AuroraStore's date in the filename is a mirror date, not a build date.
  Nightlies dated 2026-10-09 through 2026-10-13 have the same sha256. A date
  change alone is not meaningful; a changed hash indicates a new upstream build.

## Build machine setup

The tested build machine runs Fedora 44 with 24 threads, 31 GB RAM, and 120 GB
free. Use `dnf`, not `apt`; some scripts print apt advice that does not apply.

- `python3` is 3.14 on the system, while AOSP needs 3.11 first on `PATH`:
  `export PATH="$HOME/.local/bin/py311:$PATH"`.
- Without a GitHub SSH key, configure the URL rewrite:
  `git config --global url."https://github.com/".insteadOf "git@github.com:"`.
- Mesa uses `~/.cargo/bin/bindgen` (0.73.2) through `BINDGEN`. Do not overwrite
  `out/soong/host/linux-x86/bin/bindgen`, which Soong needs.
- `soong_build` runs out of memory at about 28 GB RSS, so use swap, keep
  the default `-j16` clamp (choose `JOBS=16`), and leave `GOMEMLIMIT` unset.
- Never use `-j$(nproc)`; use at most `-j16` and run one build at a time.
- New stable kernel tags need the `stable` remote (`torvalds/linux` has none).
- Run long jobs detached, for example
  `setsid ... < /dev/null > logs/<name>.log 2>&1 &`. Do not overwrite logs;
  use a new date-suffixed name.

### Development VM packages

AOSP supplies clang, ninja, and Soong, so system versions of those tools do not
matter. The packages needed on a Debian-style system are:

```bash
sudo apt-get install -y \
  git-core gnupg flex bison build-essential zip curl zlib1g-dev \
  libc6-dev-i386 x11proto-dev libx11-dev lib32z1-dev libgl1-mesa-dev \
  libxml2-utils xsltproc unzip fontconfig rsync ccache

sudo apt-get install -y \
  libelf-dev libssl-dev bc dwarves \
  qemu-system-x86 qemu-utils ovmf \
  grub-efi-amd64-bin grub-common dosfstools mtools parted
```

Only the QEMU, OVMF, and GRUB set is needed for booting and disk images.
`VBoxManage`, Docker, and PC clang/cmake/ninja are not needed. `ccache`
benefits kernel builds:

```bash
export USE_CCACHE=1
export CCACHE_DIR=$REPO/.ccache
ccache -M 200G
```

## QEMU/KVM development VM

AOPC is booted like a physical PC: UEFI firmware, GRUB, kernel, GPT disk, and
DRM/KMS. It does not use `launch_cvd` or crosvm.

Create a disk and copy writable OVMF variables:

```bash
cd $REPO
qemu-img create -f raw android-pc.img 32G

parted -s android-pc.img mklabel gpt
parted -s android-pc.img mkpart ESP    fat32 1MiB   513MiB
parted -s android-pc.img set 1 esp on
parted -s android-pc.img mkpart system ext4  513MiB 6657MiB
parted -s android-pc.img mkpart vendor ext4  6657MiB 8705MiB
parted -s android-pc.img mkpart data   ext4  8705MiB 100%

cp /usr/share/OVMF/OVMF_CODE.fd  $REPO/OVMF_CODE.fd
cp /usr/share/OVMF/OVMF_VARS.fd  $REPO/OVMF_VARS.fd
```

Launch example:

```bash
qemu-system-x86_64 \
  -machine q35,accel=kvm -cpu host -smp 8 -m 8G \
  -drive if=pflash,format=raw,unit=0,readonly=on,file=$HOME/amar/x86/OVMF_CODE.fd \
  -drive if=pflash,format=raw,unit=1,file=$HOME/amar/x86/OVMF_VARS.fd \
  -drive file=$HOME/amar/x86/android-pc.img,format=raw,if=none,id=disk0 \
  -device virtio-blk-pci,drive=disk0 \
  -device virtio-vga-gl -display gtk,gl=on \
  -device intel-hda -device hda-duplex \
  -device virtio-net-pci,netdev=n0 \
  -netdev user,id=n0,hostfwd=tcp::5555-:5555 \
  -device qemu-xhci -device usb-tablet -device usb-kbd \
  -serial mon:stdio
```

Then `adb connect localhost:5555`.

Key flags:

| Flag | Purpose |
|---|---|
| `-machine q35` | Modern PCIe chipset instead of i440fx |
| `pflash` OVMF | Real UEFI and ESP/GRUB boot path |
| `virtio-vga-gl` | Provides a DRM/KMS node at `/dev/dri/card0`, like `i915`/`amdgpu` |
| `intel-hda` | Real ALSA device for the audio HAL path instead of virtio-snd |
| `usb-tablet`/`usb-kbd` | Real evdev input instead of virtio-input |
| `virtio-blk` | Fast block device; `-device ahci` can exercise SATA discovery |

This covers about 90% of a physical PC boot. It cannot test real i915/amdgpu
behavior, WiFi firmware loading, ACPI quirks, lid/suspend, or thermal behavior.
Those require physical hardware.

For the remaining GPU-specific behavior, a spare Intel Arc or AMD card can be
passed through with VFIO. NVIDIA is not a viable Android target: there is no
proprietary NVIDIA Android driver for PC, and NVK/nouveau is not ready for a
display stack.

### VirtualBox

VirtualBox 7.2.14 was tested on this PC. It installs, loads `vboxdrv`, and
reports `HM: HMR3Init: AMD-V w/ nested paging`; `VBoxManage startvm` reports
`VMState="running"`. But every guest stays at a 0x0 framebuffer:

```
ERROR [COM]: Unsupported resolution for screen shot: 0x0 (screen 0)
```

Tests with AOPC under EFI+VBoxVGA, EFI+VMVGA, and BIOS+VBoxVGA, capturing
`console=ttyS0`, produced zero bytes of serial output, so the kernel never
started. A stock Alpine 3.21 ISO failed identically; even the BIOS did not
paint a boot screen. (`console=ttyS0` is historical: AOPC's kernel does not
enable the 8250 driver, so it has no `ttyS0` console.) `VMState="running"` and
successful `startvm` are therefore not proof of a working VM. Use QEMU/KVM;
`tools/run-qemu.sh` is the supported path, and `DISPLAY_MODE=vnc` covers remote
access.

For the same reason, the kernel does not enable `CONFIG_DRM_VBOXVIDEO`. It binds
only to `PCI_DEVICE(0x80ee, 0xbeef)`, which neither QEMU nor bare metal
provides. A `drm/vboxvideo` patch to accept ABGR8888 was dropped because
VirtualBox's `struct vbva_infoscreen` carries only `bits_per_pixel` and no byte
order, so VirtualBox assumes BGRA and red/blue are exchanged regardless.

## Physical test machine

Keep one physical test machine from phase 3 onward:

- Intel iGPU (Gen9 or newer, Skylake or later) or AMD (GCN/RDNA). No NVIDIA.
- UEFI firmware with Secure Boot able to be turned off.
- A spare NVMe/SATA disk or USB boot.
- A serial console if possible (USB-TTL adapter), otherwise `netconsole` over
  Ethernet. Early-boot debugging without a console is difficult.

An Intel NUC or mainstream business laptop is suitable because of its
well-documented ACPI, mature `i915`, and ordinary firmware.

Add the user to the relevant groups:

```bash
sudo usermod -aG kvm,render,video $USER
# log out and back in
```

## Silent-failure traps

- A wrong `ANDROID_TARGET` succeeds and writes into
  `out/target/product/<other>`.
- A failed `mesa` build leaves the old `libgallium_dri.so`, and `android` still
  succeeds. Check Mesa's exit code.
- An interrupted `repo sync` can leave empty trees; `sync verify` detects this.
- `olddefconfig` silently drops symbols; `kernel-config` audits them. On
  mainline, 9 dropped symbols are expected; anything else is a regression.
- Killing a build wrapper can orphan Soong or Ninja children that hold
  `out/.lock`, making the next build fail after 10 seconds. Check `ps` for
  strays before restarting.
- Never use `pkill -f <pattern>`, which can match your own shell. Use `ps` and
  `kill <pid>`.
- Removing an app from the image can leave a dangling `PRODUCT_PACKAGES` entry
  or preferred-apps row, causing a runtime failure instead of a build error.
  WebLibre's browser row in `pc.xml` dangles after removal. An AOPC installation flashed
  before the removal also has the app in `/data/app`, giving three browser
  components while `preferred-apps/pc.xml` names two. Then
  `PreferredComponent.isSuperset()` fails, ComputerEngine drops the preferred
  filter with "Result set changed, dropping preferred activity", and every
  http(s) link opens a chooser. `aopc_preload.sh` now runs
  `pm uninstall eu.weblibre.gecko` on every boot to prevent this.
