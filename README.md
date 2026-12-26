<p align="center">
  <img src="docs/aopc-icon.svg" width="132" alt="AOPC logo" />
</p>

<h1 align="center">AOPC — Android on PC</h1>

<p align="center">
  <b>Native Android 17 (x86_64) for bare-metal PCs</b><br/>
  Real hardware · Real GPUs · Mainline Linux kernel — not an emulator, not a VM image.
</p>

<p align="center">
  <a href="https://github.com/SGNight/AOPC-A17/releases/latest">
    <img src="https://img.shields.io/github/v/release/SGNight/AOPC-A17?label=Release&color=6d28d9&style=for-the-badge" alt="Latest release" />
  </a>
  <img src="https://img.shields.io/badge/Android-17%20(x86__64)-3DDC84?style=for-the-badge&logo=android&logoColor=white" alt="Android 17 x86_64" />
  <img src="https://img.shields.io/badge/Kernel-7.3.11%20%2B%2020%20patches-FCC624?style=for-the-badge&logo=linux&logoColor=black" alt="Linux Kernel 7.3.11" />
  <img src="https://img.shields.io/badge/Mesa-26.3.3-0071C5?style=for-the-badge&logo=opengl&logoColor=white" alt="Mesa 26.3.3" />
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Root-KernelSU%20v3.3.1-ef4444?style=flat-square" alt="KernelSU v3.3.1" />
  <img src="https://img.shields.io/badge/ARM64%20Apps-Intel%20Houdini-2563eb?style=flat-square" alt="Intel Houdini" />
  <img src="https://img.shields.io/badge/License-Apache--2.0%20(port)-059669?style=flat-square" alt="Port license Apache-2.0" />
  <img src="https://img.shields.io/badge/Apps-AOPC--NC--SA%201.0-d97706?style=flat-square" alt="Apps license AOPC-NC-SA 1.0" />
</p>

<p align="center">
  <img src="docs/aopc-desktop.png" width="920" alt="AOPC desktop with app drawer, quick settings, and bottom dock" />
</p>

---

## ✨ What is AOPC?

**AOPC** (*Android on PC*) is a clean, reproducible **port layer** that brings **native Android 17** to standard `x86_64` PCs and laptops.

Instead of committing gigabytes of upstream source code or binaries, this repository keeps only what belongs to the port:
- 🎯 **Device target** (`android_17/device/aopc/`) — init scripts, SELinux policy, overlays, and hardware configs
- 🧩 **Patch series** (`patches/`) — out-of-tree deltas for AOSP, the Linux kernel, and `libnb`
- 🎨 **Desktop apps & shell** — taskbar/dock, app drawer, game keymapper, widgets, setup wizard, help app, and build tester
- 🛠️ **Build & debug tooling** (`tools/`, `build.sh`) — fetches pinned upstream sources & verifies third-party artifacts with SHA-256

> 📌 **The scripts are the executable source of truth.** When documentation and a script disagree, `build.sh` and `tools/*.sh` win.

---

## ⚡ Features & Current Status

| Category | Status | Details |
|---|---|---|
| 🐧 **Kernel** | ✅ Ready | Mainline Linux **7.3.11** + 20 patches, **KernelSU v3.3.1** built in (`CONFIG_KSU=y`) |
| 🎮 **Graphics** | ✅ Ready | **Mesa 26.3.3** (`iris`, `radeonsi`, `nouveau`, `virgl`, `softpipe`, `zink`) for Intel / AMD / NVIDIA |
| 🧩 **Desktop UI** | ✅ Ready | Custom **AOPC UI** dock linked into SystemUI (taskbar, app drawer, pinned apps, quick settings) over Launcher3 |
| 🕹️ **Game Manager** | ✅ Ready | Built-in **AOPC Keymapper** with keyboard/mouse/gamepad bindings, overlays, and per-game profiles |
| 📦 **ARM64 Apps** | ✅ Ready | **Intel Houdini** native bridge (`arm64-v8a`) loaded via the `libnb` shim |
| 🔐 **Root** | ✅ Ready | Built-in **KernelSU** dispatcher + manager app — no LKM or Zygisk injector needed |
| 🛡️ **Identity Layer** | ✅ Ready | In-tree `aopc-spoof` identity system synced and checked via `aopc-spoof/tools/check-drift.sh` |
| 📱 **Preloaded Apps** | ✅ Ready | Minimal GApps + Termux, Aurora Store, MPV, DuckDuckGo, KernelSU, Material Files, AOPC Help & Build Tester |
| 🔌 **USB & UEFI Boot** | ✅ Ready | GPT disk image with custom 1080p GRUB theme (`grub-theme/`) |

---

## 📥 Download & Flash (Fastest Way)

Want to try AOPC without compiling AOSP? Grab the prebuilt compressed image from **[Releases](https://github.com/SGNight/AOPC-A17/releases/latest)**.

### Requirements
- 💻 `x86_64` PC/laptop with **UEFI boot** (Secure Boot disabled)
- 🎨 Intel, AMD, or supported NVIDIA GPU
- 💾 **32 GB+ USB drive** (image is ~17 GB uncompressed with 8 GB userdata; ~1.94 GiB compressed)

### Verify, decompress, and flash

```sh
# 1. Verify the downloaded archive checksum
sha256sum -c AOPC-x86_64_26-12-2026.img.zst.sha256

# 2. Decompress with zstd (fast multi-threaded decompression)
zstd -d AOPC-x86_64_26-12-2026.img.zst

# 3. Flash to your USB drive (double-check /dev/sdX first!)
sudo dd if=AOPC-x86_64_26-12-2026.img of=/dev/sdX bs=4M status=progress conv=fsync
```

If you cloned this repository, you can also flash directly with:

```sh
./build.sh usb /dev/sdX
```

> ⚠️ **Important:** `adb` is exposed over TCP on guest port **`33445`**. Because DHCP addresses can move, use [`tools/port-device.sh`](tools/port-device.sh) to locate the live device automatically.

---

## 🚀 Build From Source

> **Host setup:** Fedora Linux, **Python 3.11** first on `PATH`, `JOBS=4` (Soong is clamped to `≤4` and kernel to `≤16` to avoid OOM on 31 GB RAM).  
> **Build time:** Full `./build.sh android` takes ~3–4 hours; incremental `m` takes ~1–2 hours.  
> **Order is mandatory:** `sync → mesa → kernel → android → image → usb/run`. Running `mesa` before `android` is required.

```sh
git clone https://github.com/SGNight/AOPC-A17.git
cd AOPC-A17

# Check dependencies and preflight checks
./build.sh deps
./tools/precheck.sh

# Full build pipeline
./build.sh sync && ./build.sh mesa && ./build.sh kernel && ./build.sh android && ./build.sh image
```

| Step | Command | What it does |
|---|---|---|
| 🔍 **Preflight** | `./tools/precheck.sh` | Fast offline checks (headers, XML, lint, drift, themes, app syntax) |
| 📥 **Sync** | `./build.sh sync` | Fetches pinned AOSP (`manifests/`) + Linux `v7.3.11` and applies `patches/` |
| 🎨 **Mesa** | `./build.sh mesa` | Cross-builds Mesa 26.3.3 drivers into the device tree |
| 🐧 **Kernel** | `./build.sh kernel` | Configures and compiles `bzImage` with KernelSU & firmware |
| 🤖 **Android** | `./build.sh android` | Builds lunch target `aopc-trunk_staging-userdebug` |
| 💿 **Image** | `./build.sh image` | Creates dated GPT disk image + `.img.zst` + `.sha256` in `release/` |
| 🔌 **Flash USB** | `./build.sh usb /dev/sdX` | Writes the bootable image to a USB stick |
| ▶️ **QEMU** | `./build.sh run` / `./build.sh test` | Boots or smoke-tests the image in QEMU/KVM |

### ⚡ Fast App-Only Builds (Seconds, Not Hours)

You don't need a full AOSP rebuild to iterate on AOPC apps:

| App | Command |
|---|---|
| 🕹️ Keymapper | `./tools/build-keymapper-apk.sh` |
| 📖 AOPC Help | `./tools/build-aopchelp-apk.sh` |
| 🪄 Setup Wizard | `./tools/build-aopcsetupwizard-apk.sh` |
| 🧪 Build Tester | `./aopc-build-tester/build.sh` |

---

## 🗂️ Repository Layout

| Path | Description |
|---|---|
| `android_17/device/aopc/` | Device target: init rc, sepolicy, overlays, `aopc.mk`, identity data, firmware |
| `android_17/vendor/` | Third-party app recipes only (APKs are fetched & SHA-256 verified at build time) |
| `aopc-ui/` | AOPC desktop shell (Compose, linked into SystemUI) |
| `aopc-keymapper/` | Game keymapper app (Kotlin + Compose UI, framework overlay, native C model) |
| `aopc-help/` | Offline port guide app (Markdown assets, zero permissions) |
| `aopc-widgets/` | Desktop widgets provider app for Launcher3 |
| `aopc-wallpapers/` | Bundled AOPC wallpapers |
| `aopc-setupwizard/` | First-boot setup wizard |
| `aopc-build-tester/` | Standalone ARM probe & compatibility tester |
| `aopc-spoof/` | Identity mirror + [`tools/check-drift.sh`](aopc-spoof/tools/check-drift.sh) |
| `patches/` | All kernel, AOSP, and `libnb` patches (sequential `NNNN-*.patch`) |
| `config/` | Kernel config fragments |
| `firmware/` | GPU firmware blobs linked into the kernel |
| `grub-theme/` | Custom 1080p GRUB boot menu theme |
| `manifests/` | Pinned AOSP manifest with exact commit SHAs |
| `tools/` | Build, disk, flashing, diagnostics, and verification scripts |
| `docs/` | Guides, design notes, and append-only project log |

*Fetched trees (`android_17/`, `linux/`, `libnb/`) and build outputs (`out/`, `release/`, `*.img`, `*.zst`) are intentionally excluded from git.*

---

## 📖 Documentation

Start at the **[Documentation Index](docs/index.md)**:

| Topic | Guide |
|---|---|
| 🧭 Overview & index | [`docs/index.md`](docs/index.md) |
| 🚀 Introduction | [`docs/00-introduction.md`](docs/00-introduction.md) |
| 🏗️ Architecture & design | [`docs/01-design.md`](docs/01-design.md) |
| 🔨 Building step-by-step | [`docs/02-building.md`](docs/02-building.md) |
| 🐧 Kernel & KernelSU | [`docs/03-kernel.md`](docs/03-kernel.md) |
| 🎮 Mesa & graphics | [`docs/05-mesa-graphics.md`](docs/05-mesa-graphics.md) |
| 🧩 Patch workflow | [`docs/10-patches.md`](docs/10-patches.md) |
| 💿 Disk image & installer | [`docs/11-image-installer.md`](docs/11-image-installer.md) |
| 🧰 Troubleshooting | [`docs/13-troubleshooting.md`](docs/13-troubleshooting.md) |
| 🪪 GL identity & spoofing | [`docs/19-gl-spoofing.md`](docs/19-gl-spoofing.md) |
| 🧱 Desktop widgets | [`docs/23-widgets.md`](docs/23-widgets.md) |
| 📖 AOPC Help app | [`docs/31-aopc-help.md`](docs/31-aopc-help.md) |
| 🖥️ Hardware support | [`docs/41-hardware-support.md`](docs/41-hardware-support.md) |
| 🪵 Collecting device logs | [`docs/42-collecting-device-logs.md`](docs/42-collecting-device-logs.md) |
| 📝 Changelog | [`CHANGELOG.md`](CHANGELOG.md) |
| 📓 Append-only log | [`docs/log.md`](docs/log.md) |

---

## 🛠️ Key Tools

| Tool | Purpose |
|---|---|
| [`tools/precheck.sh`](tools/precheck.sh) | Fast preflight validator run before builds and reviews |
| [`tools/sync-sources.sh`](tools/sync-sources.sh) | Fetches pinned AOSP/kernel sources and applies patch series |
| [`tools/build-mesa.sh`](tools/build-mesa.sh) | Cross-builds Mesa drivers with pinned `PKG_CONFIG_LIBDIR` |
| [`tools/build-grub.sh`](tools/build-grub.sh) | Builds the UEFI GRUB bootloader |
| [`tools/mkdisk.sh`](tools/mkdisk.sh) | Assembles the bootable GPT image + `.img.zst` + `.sha256` |
| [`tools/write-usb.sh`](tools/write-usb.sh) | Writes the disk image safely to USB media |
| [`tools/port-device.sh`](tools/port-device.sh) | Resolves the live device's `adb` TCP address (port `33445`) |
| [`tools/collect-logs.sh`](tools/collect-logs.sh) | Collects logcat, kmsg, and diagnostic info from the device |
| [`tools/run-qemu.sh`](tools/run-qemu.sh) / [`tools/test-vm.sh`](tools/test-vm.sh) | QEMU launcher and boot test harness |

---

## 🤝 Contributing & PR Hygiene

- Export any upstream AOSP or kernel edits as sequential patches in `patches/` rather than leaving dirty upstream trees.
- Never commit APKs, jars, zips, disk images, keys, or personal data.
- Keep [`aopc-spoof/tools/check-drift.sh`](aopc-spoof/tools/check-drift.sh) and [`./tools/precheck.sh`](tools/precheck.sh) clean.
- Append new entries to [`CHANGELOG.md`](CHANGELOG.md) and [`docs/log.md`](docs/log.md).

---

## 🙏 Special Thanks

- [Bliss OS](https://github.com/BlissRoms-x86)
- [Boringdroid](https://github.com/boringdroid)
- [SupremeGamers](https://github.com/supremegamers)
- [XTR / XtMapper](https://github.com/Xtr126/XtMapper)
- TEAM BR
- [Panda Gaming Studio](https://pandagame.app/)

---

## 📄 License

- **Port layer** (device target, recipes, tools, docs): [Apache-2.0](LICENSE)
- **AOPC apps** (`aopc-ui`, `aopc-keymapper`, `aopc-help`, `aopc-widgets`, `aopc-wallpapers`, `aopc-setupwizard`, `aopc-build-tester`): [AOPC Non-Commercial Share-Alike 1.0](LICENSE-AOPC-APPS.md) — free for non-commercial use; modified versions must publish their source under the same license (*not OSI open source*).
- **Patches**: see [`patches/README.md`](patches/README.md#licensing) — each patch inherits the upstream project's license.
- Third-party APKs and firmware retain their original signatures and licenses.
