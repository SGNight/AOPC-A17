<p align="center">
  <img src="docs/aopc-icon.svg" width="140" alt="AOPC logo" />
</p>

<h1 align="center">AOPC — Android on PC</h1>

<p align="center">
  <b>Native Android 17 (x86_64) for bare-metal PCs.</b><br/>
  Real hardware · real GPUs · mainline kernel — not an emulator, not a VM image.
</p>

---

## ✨ What is AOPC?

AOPC is a **port layer** for running Android 17 on real PC hardware: patches, a device target, build tooling, and documentation.  
AOSP, the Linux kernel, and the Intel translator payload are **fetched by the build** (pinned by revision/SHA), not committed to this repository.

## ✅ Status

| Area | State |
|---|---|
| 🐧 Kernel | Mainline **7.3.11** + 20 patches, with **KernelSU v3.3.1** built in |
| 🎮 Graphics | Mesa **26.3.3** (iris/radeonsi/virgl); Intel / AMD / NVIDIA GPU support |
| 🧩 Desktop | AOPC UI dock linked into SystemUI (taskbar, app drawer, pins, quick settings) over Launcher3 |
| 🕹️ Game Manager | AOPC Game Manager with built-in keymapper and game spoofing support |
| 📦 ARM64 apps | Intel Houdini native bridge (arm64-v8a only) |
| 🔐 Root | KernelSU (latest integrated build) |
| 🛡️ Identity / spoofing | `aopc-spoof` system-integrated module to bypass certain emulator checks |
| 📱 Minimal apps | Minimal GApps setup with Termux, Aurora Store, MPV, DuckDuckGo, KernelSU, and Material Files preloaded |

## 🚀 Quick Start

> **Host:** Fedora Linux, `JOBS=4`, Python 3.11 first on `PATH`.  
> **Order matters:** run `mesa` before `android`. Build one target at a time.  
> On this host, a full `./build.sh android` takes ~3–4 hours; an incremental `m` takes ~1–2 hours.

```sh
git clone https://github.com/SGNight/AOPC-A17.git
cd AOPC-A17
./build.sh sync && ./build.sh mesa && ./build.sh kernel && ./build.sh android
```

| Step | Command |
|---|---|
| 📥 Fetch sources | `./build.sh sync` |
| 🎨 Build GL drivers | `./build.sh mesa` |
| 🐧 Build kernel | `./build.sh kernel` |
| 🤖 Build Android | `./build.sh android` |
| 💿 Build disk image | `./build.sh image` |
| ▶️ Run in QEMU | `./build.sh run` |
| ✅ Run test | `./build.sh test` |
| 🔌 Flash to USB | `./build.sh usb /dev/sdX` |

The image is ~17 GB with 8 GB userdata — use a **32 GB** USB stick.

## 📁 Project Layout

| Path | What it contains |
|---|---|
| `android_17/device/aopc/` | Device target (init, sepolicy, helpers, overlays) |
| `android_17/vendor/` | App recipes (APKs are fetched at build time, not committed) |
| `patches/` | Kernel + AOSP deltas + libnb patches, applied by `sync patches` |
| `tools/` | Build, image, QEMU, USB, debug, and verification scripts |
| `config/` | Kernel config fragments |
| `firmware/` | GPU firmware blobs linked **into** the kernel |
| `manifests/` | AOSP manifests pinned to exact SHAs |
| `docs/` | Guides and append-only project history |
| `aopc-spoof/` | Identity mirror + `tools/check-drift.sh` |

`android_17/` and `linux/` are fetched and never committed. App binaries, the native-bridge shim, the Intel translator payload, and the Widevine tree are also fetched by the build and pinned by SHA-256. **The scripts are the executable source of truth.**

## 📖 Documentation

Start here: [`docs/index.md`](docs/index.md)

| Topic | Link |
|---|---|
| 🧭 Docs index | [`docs/index.md`](docs/index.md) |
| 🚀 Introduction | [`docs/00-introduction.md`](docs/00-introduction.md) |
| 🏗️ Design | [`docs/01-design.md`](docs/01-design.md) |
| 🔨 Building | [`docs/02-building.md`](docs/02-building.md) |
| 🐧 Kernel | [`docs/03-kernel.md`](docs/03-kernel.md) |
| 🎮 Mesa / graphics | [`docs/05-mesa-graphics.md`](docs/05-mesa-graphics.md) |
| 🧩 Patches workflow | [`docs/10-patches.md`](docs/10-patches.md) |
| 💿 Image / installer | [`docs/11-image-installer.md`](docs/11-image-installer.md) |
| 🧰 Hardware support | [`docs/41-hardware-support.md`](docs/41-hardware-support.md) |
| 🪵 Collecting logs | [`docs/42-collecting-device-logs.md`](docs/42-collecting-device-logs.md) |
| 📝 Day-wise history | [`CHANGELOG.md`](CHANGELOG.md) |
| 📓 Append-only log | [`docs/log.md`](docs/log.md) |

> Note: adb is exposed over TCP on guest port **33445**. The host IP can change, so use [`tools/port-device.sh`](tools/port-device.sh) to resolve the device.

## 🛠️ Tools

The [`tools/`](tools/) directory contains the scripts used to build, package, debug, and verify the port.

| Script / area | Purpose |
|---|---|
| [`tools/sync-sources.sh`](tools/sync-sources.sh) | Fetch AOSP/kernel sources and apply patches |
| [`tools/build-mesa.sh`](tools/build-mesa.sh) | Cross-build Mesa drivers |
| [`tools/build-grub.sh`](tools/build-grub.sh) | Build the GRUB bootloader used by the image |
| [`tools/mkdisk.sh`](tools/mkdisk.sh) | Assemble the bootable GPT disk image / release artifacts |
| [`tools/run-qemu.sh`](tools/run-qemu.sh) | Boot the image in QEMU |
| [`tools/test-vm.sh`](tools/test-vm.sh) | Boot/test the image in QEMU |
| [`tools/write-usb.sh`](tools/write-usb.sh) | Write the image to a USB disk |
| [`tools/port-device.sh`](tools/port-device.sh) | Resolve the live device adb address (port 33445) |
| [`tools/collect-logs.sh`](tools/collect-logs.sh) | Collect logs from a device |
| [`tools/build-aopcsetupwizard-apk.sh`](tools/build-aopcsetupwizard-apk.sh) | Build the Setup Wizard APK outside Soong |
| [`tools/build-aopchelp-apk.sh`](tools/build-aopchelp-apk.sh) | Build the Help APK outside Soong |
| [`tools/build-keymapper-apk.sh`](tools/build-keymapper-apk.sh) | Build the Keymapper APK outside Soong |
| `tools/check-*.sh` / `tools/check-*.py` | Preflight and verification checks (run by `./tools/precheck.sh`) |

For the full list, see the [`tools/`](tools/) folder.

## 🙏 Special Thanks

- [Bliss OS](https://github.com/BlissRoms-x86)
- [Boringdroid](https://github.com/boringdroid)
- [SupremeGamers](https://github.com/supremegamers)
- [XTR / XtMapper](https://github.com/Xtr126/XtMapper)
- TEAM BR
- [Panda Gaming Studio](https://pandagame.app/)

## 📄 License

- **Port layer** (device target, recipes, tools, docs): [Apache-2.0](LICENSE).
- **AOPC apps** (`aopc-ui`, `aopc-keymapper`, `aopc-help`, `aopc-widgets`, `aopc-wallpapers`, `aopc-setupwizard`, `aopc-build-tester`): [AOPC Non-Commercial Share-Alike 1.0](LICENSE-AOPC-APPS.md) — free for non-commercial use; modified versions must publish their source under the same license. *Not OSI open source.*
- **Patches**: see [patches/README.md](patches/README.md#licensing) — each patch inherits the upstream project's license.
- Third-party APKs and firmware keep their original signatures and licenses.
