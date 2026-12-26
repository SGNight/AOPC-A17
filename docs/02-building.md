# 02 — Building guide

## Order (matters)

`sync → mesa → kernel → android → image → run`. `mesa` is REQUIRED before
`android`: without `libgallium_dri.so`, Soong stops.

| Step | Command | Key env (defaults) |
|---|---|---|
| sync | `./build.sh sync [aosp\|kernel\|patches\|verify]` | `JOBS=32`, `REFERENCE=<path>` (borrow git objects: minutes not days), `PINNED=0` |
| mesa | `./build.sh mesa` | `DRIVERS=iris,radeonsi,nouveau,virgl,softpipe,zink`, `VULKAN_DRIVERS=nouveau`, `ABIS="x86_64 x86"`, `BINDGEN=<path>`, `JOBS` |
| kernel | `./build.sh kernel [kernel-config]` | clamped to `min(JOBS,16)`, override `KERNEL_JOBS`; `USE_LLVM=1` (mandatory) |
| android | `./build.sh android` | `ANDROID_TARGET=aopc-trunk_staging-userdebug`; clamped to `min(JOBS,4)`, override `SOONG_JOBS` |
| image | `./build.sh image` | `DISK_SIZE_MB=14336`, `SYSTEM_MB=6144`, `GRUB_DEFAULT=2` (the verbose entry is the default), `KERNEL_EXTRA_ARGS` |
| run | `./build.sh run` / `qemu.sh` | `GPU=virgl`, `DISPLAY_MODE=auto\|gtk\|vnc\|none`, `ADB_PORT=5555`, `CPUS=8`, `MEM=8G` |
| test | `./build.sh test` | `TIMEOUT=600` |
| usb/logs | `./build.sh usb /dev/sdX` | `--wipe-data`, `--dry-run` |
| clean | `./build.sh clean` | Does NOT touch `android_17/out/` (deliberate) |

Full build on this host (24 cores, 31 GB): ~216k targets, 0 errors, **~4h45m**.
Incremental `m`: **1-2 h** (the measured runs are 02:21:30 and 01:47:59). The
`30-45 minutes` figure that appears in the host-setup section below belongs to the
**192-core, 246 GB** machine that section describes -- not to this one.

The clamps are enforced in code, not just documented: `build.sh` resolves
`KERNEL_JOBS=$(( JOBS < 16 ? JOBS : 16 ))` and
`SOONG_JOBS=$(( JOBS < 4 ? JOBS : 4 ))` and prints them under `jobs`. Before
that they existed only in the help text, so a bare `./build.sh android` with
the default `JOBS` still OOMed `soong_build` at ~28 GB RSS.

## What a fresh clone does not have

This repository is the **port layer**, not the port: it is ~2 MB of recipes,
patches and tooling, and the three big things it builds against are fetched
rather than committed. A clone that has never been built has **none** of the
following, and the build stops on each one:

| What | Size | Where it comes from | Fetched by |
|---|---|---|---|
| **AOSP** | ~350 GB, 1084 projects | `manifests/aosp-android17-pinned.xml`, exact SHAs | `./build.sh sync` |
| **the kernel** | ~4 GB | mainline, tag `v7.3.11` | `./build.sh sync` |
| **the native-bridge shim** (libnb) | ~1 MB of source | `github.com/SGNight/libnb` | `tools/fetch-libnb.sh` |
| **the Intel translator payload** | ~138 MB, 424 files | `github.com/SGNight/vendor_intel_proprietary_houdini` | `tools/fetch-houdini.sh` |
| **the third-party APKs** | ~350 MB | upstream release URLs | `tools/fetch-apps.sh` |
| **the Widevine CDM** (optional) | ~25 MB | `github.com/SGNight/vendor_google_proprietary_widevine-prebuilt` | `tools/fetch-widevine.sh` |
| **the GPU and WiFi firmware** | ~30 MB | `linux-firmware`, pinned per blob | tracked in `firmware/`, refreshed by `tools/fetch-firmware.sh` |

**`./build.sh sync` fetches the first two, and `./build.sh android` fetches
the rest** — the shim, the translator payload, the APKs and (if it is missing)
the Widevine tree. So the order below is enough to go from a clone to an
image; there is no step to forget.

**Every fetch is pinned and every fetch is offline-safe after the first
run.** The pin is a sha256 file: `tools/houdini-payload.sha256` for the
translator payload, the `SHA[` lines in `tools/fetch-apps.sh` for the APKs,
and the digests inside each tree for the firmware. The second run hashes the
files that are already in the tree and returns without touching the network —
so **the offline guarantee is "the installed file matches its pin"**, and a
tree that has been populated once builds with the network cable pulled.

Two of those fetches are worth reading before you run them:

- **`tools/fetch-houdini.sh`** writes 415 files and then does two things
  that are not a plain copy: it applies the port's own one-instruction fix to
  `libwebviewchromium_plat_support.so` (the vendor's copy traps in
  `JNI_OnLoad` and takes Candy Crush with it), and it bridges
  `bin/houdini64` through the shim with **libnb's own tool** — which is why
  the shim has to be fetched first. The script verifies the vendor's bytes
  before it patches, so a changed upstream blob is a loud failure rather than
  a silently wrong library.
- **`tools/fetch-widevine.sh`** is optional in the truest sense: Widevine
  is inherited with `inherit-product-if-exists`, so the port builds with it
  and without it. Without it there is no Widevine DRM (Netflix and friends
  say the device is unsupported); every other app is unaffected, and AOSP's
  own ClearKey factory still works.

**Disk:** budget **500 GB** for a full build — 350 GB of AOSP, 4 GB of
kernel, ~130 GB of build output, and the rest for the payload and the
image.

**Will this machine work?** [41 — Hardware support](41-hardware-support.md) says
which machines are known to work and what to do when a device does not
appear — WiFi, wired network, sound and touchpad, with the traps that cost
the port a boot each.

## Preflight: the lint and the XML checks run before every build

`./build.sh kernel`, `./build.sh android` and `./build.sh image` run
`./tools/precheck.sh --all` first and **stop on a FAIL**. It takes about ten
seconds and it catches the class of fault that aapt2 and Soong only report
after a multi-minute compile:

- an XML comment containing `--` (illegal inside `<!-- -->`, and the parse
  error points at a column in the middle of an otherwise fine file)
- a `@drawable/…` or `R.…` reference to a resource nobody declares
- a manifest that names a component with no declaring class
- a Java or Kotlin file with unbalanced braces, or a package that does not
  match its directory
- a call to a framework API that only exists behind one of our patches, with
  no `NoSuchMethodError` guard around it
- a patch series that does not land exactly on the tree being built
- a tree carrying changes that no patch accounts for
- a staged copy (`android_17/vendor/aopc/…`) that has drifted from its source

`tools/precheck.sh` on its own does the same report without building. Its
modes:

| Command | What it checks |
|---|---|
| `./tools/precheck.sh` | the files changed vs HEAD (the default) |
| `./tools/precheck.sh --all` | the whole port layer — **what the build runs** |
| `./tools/precheck.sh <file>…` | the files you name |

Exit 0 = clean. Exit 1 = at least one FAIL. A WARN never fails the build.

The check is `--all` and not "changed" because a build compiles the tree as it
stands, not the diff: a file committed yesterday is as much a part of the
build as one edited today. The first version of this gate had that bug — it
shifted the `--all` flag away before handing it to the lint, so the lint fell
back to its own default and checked only the working tree's changes.

Two lint rules were corrected when the gate was widened, because the wider
sweep found them:

- a test source set may keep the package of the code it tests (the classes
  under test are package-private and the harness compiles them into itself),
  so the "package matches the directory" rule skips test directories
- `import static a.b.C.member` names a member, not a type; reading `static`
  as the name flagged every static import as unused

## App artifacts: `tools/fetch-apps.sh`

`build.sh android` calls `./tools/fetch-apps.sh` **before**
`stage-aopcui.sh`. This is not an optional convenience step — it is what
populates `android_17/vendor/` with the third-party APKs, which have not been
committed to this repo since 2026-10-13 (~350 MB of blobs). Run it standalone
to check a pin without starting a 20-minute build:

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

What to know before you touch it:

- **A cold cache needs network.** There is no committed fallback and no second
  source. On a machine with no route to github.com / f-droid.org, the step
  fails and `android` stops before Soong runs.
- **Everything is a hard fail.** An unreachable host, a sha256 mismatch, an
  APK carrying no `lib/x86_64/` entries, or an unwritable destination exits
  non-zero instead of installing something unverified. The reasoning: a
  silently-wrong-ABI app produces a device that boots and looks fine until the
  app is opened, so the check belongs before the install, not after. The one
  exemption is `NO_JNI` in that script: an artifact with no native code at all
  (LibreTube is the only one) runs on any ABI, so there is nothing for the check
  to find and it is skipped by name rather than by accident.
- **The offline guarantee is the installed file, not a cache.** `out/apps/`
  is download staging only — the success path moves the blob into the vendor
  tree, and a blob left behind by a failed run is deleted rather than reused
  (a half-downloaded file that later hashes correctly is a state you cannot
  reason about). A second run hashes the destination against its pin and
  returns without touching the network, so once the tree is populated
  `build.sh android` works offline.
- `termux` is special: the JNI libs are extracted to
  `vendor/termux/lib/x86_64/` on every run even when the APK itself is skipped,
  because a cached APK whose libs were never extracted breaks kati with a
  confusing missing-file error (system apps do not get their native libs
  extracted — termux/termux-app#2445).
- **Bumping a pin** means editing `VERSION`/`URL`/`SHA` together in
  `tools/fetch-apps.sh` — that script holds the canonical pin, and each
  `Android.bp` quotes it in a provenance comment. Update the comment too, or
  it becomes the thing that lies. For KernelSU, set `KSU_GIT_VERSION` in
  `build.sh:kernel` to the **manager's versionCode minus 30000** at the same
  time (see [04-kernelsu](04-kernelsu.md)).
- AuroraStore's date in the filename is a **mirror** date, not a build date:
  nightlies dated 2026-10-09 through 2026-10-13 all return the same sha256. A
  date change alone is not news; the hash changing is the signal that upstream
  rebuilt.

## Host (Fedora 44, 24T / 31 GB / 120 GB free)

- **`dnf`, never `apt`** (scripts print apt advice; ignore it).
- python3 is 3.14; AOSP needs 3.11 first on PATH:
  `export PATH="$HOME/.local/bin/py311:$PATH"`.
- No GitHub SSH key: the global
  `url."https://github.com/".insteadOf "git@github.com:"` rewrite is required.
- bindgen: Mesa wants `~/.cargo/bin/bindgen` (0.73.2); never overwrite
  `out/soong/host/linux-x86/bin/bindgen` (Soong needs its own).
- `soong_build` OOMs ~28 GB: needs swap, `JOBS=4` (the default clamp now
  applies it), `GOMEMLIMIT` unset.
- Never `-j$(nproc)`; max `-j16`; one build at a time.
- Fresh stable tags need the `stable` remote (`torvalds/linux` has none).
- Long jobs: `setsid … < /dev/null > logs/<name>.log 2>&1 &`. Never
  delete/overwrite logs — date-suffix new ones.

## Silent-failure traps (all verified the hard way)

- Wrong `ANDROID_TARGET` succeeds into `out/target/product/<other>`.
- Failed `mesa` leaves the old `libgallium_dri.so`; `android` still succeeds.
  Check mesa's own exit code.
- Interrupted `repo sync` leaves empty trees (`sync verify` repairs).
- `olddefconfig` silently drops symbols; `kernel-config` audits (9 DROPPED
  expected on mainline — anything else is a regression).
- Killing a build wrapper orphans Soong/ninja children holding `out/.lock`;
  the next build dies in 10 s on the lock. `ps` for strays before restarting.
- Never `pkill -f <pattern>` (matches your own shell) — `ps` + `kill <pid>`.
- Removing an app from the image can leave a **dangling `PRODUCT_PACKAGES`
  entry or preferred-apps row**, and the failure surfaces as a runtime oddity
  rather than a build error. WebLibre's `pc.xml` browser row dangles when the
  app is removed; a device flashed before the removal still has it in
  `/data/app`, which makes the browser set **three** components where
  `preferred-apps/pc.xml` names two — `PreferredComponent.isSuperset()` fails,
  ComputerEngine drops the preferred filter ("Result set changed, dropping
  preferred activity") and every http(s) link opens a chooser.
  `aopc_preload.sh` now `pm uninstall`s `eu.weblibre.gecko` on every boot
  to close that.


---

<!-- Deep detail merged from doc/02-host-setup.md (2026-10-08 docs merge) -->

# 02 — Host and Development VM Setup

Your build host: 192 cores, 246 GB RAM, 3.2 TB free on `/home`, `/dev/kvm`
present. This is an excellent AOSP machine — a clean `aosp_cf_x86_64_phone`
build should land in roughly 30–45 minutes.

> **This section describes a different machine than the port's own host.**
> The 192-core, 246 GB build host above is where the 30–45 minute figure comes
> from. The port's own host is 24 cores and 31 GB, and there a full
> `./build.sh android` is **3-4 hours** and an incremental `m` is **1-2 hours**
> — see the timings at the top of this page.

---

## 1. Host packages

AOSP ships its own clang, ninja and Soong, so system `clang`/`cmake`/`ninja`
are irrelevant. What you do need:

```bash
sudo apt-get install -y \
  git-core gnupg flex bison build-essential zip curl zlib1g-dev \
  libc6-dev-i386 x11proto-dev libx11-dev lib32z1-dev libgl1-mesa-dev \
  libxml2-utils xsltproc unzip fontconfig rsync ccache
```

For the kernel build and disk-image work:

```bash
sudo apt-get install -y \
  libelf-dev libssl-dev bc dwarves \
  qemu-system-x86 qemu-utils ovmf \
  grub-efi-amd64-bin grub-common dosfstools mtools parted
```

`qemu-system-x86_64`, `VBoxManage`, `docker`, `ninja`, `cmake` and `clang` were
all absent at audit time. Only the QEMU/OVMF/GRUB set above actually matters.

---

## 2. First build — the Cuttlefish reference

Build this **before** writing any device code. It validates your toolchain and
gives you the reference implementation to read and diff against.

```bash
cd $REPO/android_17
source build/envsetup.sh
lunch aosp_cf_x86_64_phone-trunk_staging-userdebug
m -j192
```

Keep the output tree. You will diff your device's `vendor/` against
Cuttlefish's constantly.

### ccache

Soong benefits little from ccache, but the kernel builds benefit a lot:

```bash
export USE_CCACHE=1
export CCACHE_DIR=$REPO/.ccache
ccache -M 200G
```

---

## 3. The development VM — QEMU/KVM as a *generic PC*

This is the key distinction from Cuttlefish. You are **not** using
`launch_cvd` or crosvm. You are booting your Android images the way a physical
PC boots them: UEFI firmware → GRUB → kernel → GPT disk → DRM/KMS.

### 3.1 Create the disk

```bash
cd $REPO
qemu-img create -f raw android-pc.img 32G

# GPT with an ESP + system + vendor + userdata
parted -s android-pc.img mklabel gpt
parted -s android-pc.img mkpart ESP    fat32 1MiB   513MiB
parted -s android-pc.img set 1 esp on
parted -s android-pc.img mkpart system ext4  513MiB 6657MiB
parted -s android-pc.img mkpart vendor ext4  6657MiB 8705MiB
parted -s android-pc.img mkpart data   ext4  8705MiB 100%
```

Partition sizes are a starting point; see [11-image-installer.md](11-image-installer.md).

### 3.2 Copy the UEFI firmware

OVMF vars must be writable per-VM:

```bash
cp /usr/share/OVMF/OVMF_CODE.fd  $REPO/OVMF_CODE.fd
cp /usr/share/OVMF/OVMF_VARS.fd  $REPO/OVMF_VARS.fd
```

### 3.3 Launch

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

### 3.4 Why each flag matters

| Flag | Why |
|---|---|
| `-machine q35` | Modern PCIe chipset, not the ancient i440fx. Matches real hardware. |
| `pflash` OVMF | Real UEFI. Exercises the true ESP + GRUB boot path. |
| `virtio-vga-gl` | Presents a genuine DRM/KMS node at `/dev/dri/card0`. Same interface `i915`/`amdgpu` expose. |
| `intel-hda` | Real ALSA device — exercises the actual audio HAL path, not virtio-snd. |
| `usb-tablet`/`usb-kbd` | Real evdev input, not virtio-input. |
| `virtio-blk` | Fast. Swap for `-device ahci` if you want to exercise SATA discovery. |

This covers roughly 90% of a physical PC boot. What it **cannot** tell you:
real i915/amdgpu behaviour, WiFi firmware loading, ACPI quirks, lid/suspend,
and thermal. Those need metal — see §5.

### 3.5 GPU passthrough (VFIO) — closing the last 10%

If your dev box has a spare GPU, pass it through and you get real `i915` or
`amdgpu` in the VM:

```bash
# bind the device to vfio-pci, then:
  -device vfio-pci,host=0000:03:00.0,multifunction=on
```

⚠️ Your host has an NVIDIA GPU (`~/.nvidia-settings-rc`). **NVIDIA is not a
viable Android target** — there is no proprietary NVIDIA Android driver for
PC, and NVK/nouveau is not ready for a display stack. For passthrough
testing you want a spare Intel Arc / AMD card, or an Intel iGPU you can
dedicate.

---

## 4. VirtualBox — does not work on this host

VirtualBox emulates a plain PC, so in principle it is a useful second opinion:
different firmware, different device set. In practice it cannot boot anything
here, and that was measured rather than assumed.

VirtualBox 7.2.14 installs, loads `vboxdrv`, and initialises the hypervisor —
`VBox.log` reports `HM: HMR3Init: AMD-V w/ nested paging`, and `VBoxManage
startvm` reports success with `VMState="running"`. None of that means the guest
runs. Every guest sits at a 0x0 framebuffer and executes nothing:

```
ERROR [COM]: Unsupported resolution for screen shot: 0x0 (screen 0)
```

Tested with this image under EFI+VBoxVGA, EFI+VMSVGA and BIOS+VBoxVGA, with
`console=ttyS0` captured to a file: **zero bytes of serial output** in every
case, so the kernel never started. The control that settles it is a stock
Alpine 3.21 ISO — nothing to do with this project — which fails identically.
Even the BIOS never paints its own boot screen.

(The `console=ttyS0` in that paragraph is history: the port has no serial
console any more. The 8250 driver is not built — see `config/aopc.fragment` —
so this kernel has no `ttyS0` to attach a console to.)

So `VMState="running"` is not evidence of a working VM here, and neither is a
successful `startvm`. Check for a non-zero framebuffer or actual serial output.

**Use QEMU/KVM.** `tools/run-qemu.sh` is the supported loop, and DISPLAY_MODE=vnc
covers the remote case.

This is why the kernel does not enable `CONFIG_DRM_VBOXVIDEO`. The driver binds
to `PCI_DEVICE(0x80ee, 0xbeef)` and neither supported target presents it —
QEMU is virtio-gpu, bare metal is i915/amdgpu — so it would compile in and
never bind. A `drm/vboxvideo` patch to accept ABGR8888 (the analogue of the
virtio-gpu one in `patches/linux/`) was written and then dropped for the same
reason, plus one of its own: VirtualBox's `struct vbva_infoscreen` carries only
`bits_per_pixel` and no byte order, so the host assumes BGRA and colours come
out with red and blue exchanged regardless. It could not have fixed VirtualBox
even if VirtualBox ran.

---

## 5. Bare-metal test target

Keep one physical machine available from Phase 3 onward. Requirements:

- **Intel iGPU (Gen9+, i.e. Skylake or newer) or AMD (GCN/RDNA)** — see the
  NVIDIA warning above
- UEFI firmware with Secure Boot switchable off
- A spare NVMe/SATA disk, or boot from USB
- Serial console if possible (USB-TTL adapter); otherwise `netconsole` over
  Ethernet. Early-boot debugging without a console is painful.

An Intel NUC or a mainstream business laptop is ideal — well-documented ACPI,
mature `i915`, no exotic firmware.

---

## 6. Group membership

```bash
sudo usermod -aG kvm,render,video $USER
# log out and back in
```

`render` and `video` matter once you start doing DRM work on the host.
