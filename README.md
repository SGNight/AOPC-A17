<p align="center">
  <img src="docs/aopc-icon.svg" width="132" alt="AOPC logo" />
</p>

<h1 align="center">AOPC — Android on PC</h1>

<p align="center">
  <b>Android 17 r2 (x86_64) for bare-metal PCs</b><br/>
  Real hardware · Real GPUs · Mainline Linux kernel — not an emulator, not a VM image.
</p>

<p align="center">
  <a href="https://github.com/SGNight/AOPC-A17/releases/latest">
    <img src="https://img.shields.io/github/v/release/SGNight/AOPC-A17?label=Release&color=6d28d9&style=for-the-badge" alt="Latest release" />
  </a>
  <img src="https://img.shields.io/badge/Android-17%20(x86__64)-3DDC84?style=for-the-badge&logo=android&logoColor=white" alt="Android 17 x86_64" />
  <img src="https://img.shields.io/badge/Kernel-7.3.11%20%2B%2024%20patches-FCC624?style=for-the-badge&logo=linux&logoColor=black" alt="Linux Kernel 7.3.11" />
  <img src="https://img.shields.io/badge/Mesa-26.3.3-0071C5?style=for-the-badge&logo=opengl&logoColor=white" alt="Mesa 26.3.3" />
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Root-KernelSU%20v3.3.2-ef4444?style=flat-square" alt="KernelSU v3.3.2" />
  <img src="https://img.shields.io/badge/ARM64%20Apps-Digitalis-2563eb?style=flat-square" alt="Digitalis ARM64-to-x86_64 translator" />
  <img src="https://img.shields.io/badge/License-Apache--2.0%20(port)-059669?style=flat-square" alt="Port license Apache-2.0" />
  <img src="https://img.shields.io/badge/Apps-AOPC--NC--SA%201.0-d97706?style=flat-square" alt="Apps license AOPC-NC-SA 1.0" />
</p>

<p align="center">
  <img src="docs/aopc-desktop.png" width="920" alt="AOPC desktop with app drawer, quick settings, and bottom dock" />
</p>

---

AOPC is a native **Android 17 (x86_64)** system for bare-metal PCs, built
from a pinned AOSP tree with a mainline Linux kernel and Mesa graphics. It
runs on real hardware with a UEFI bootloader; it is not an emulator or a VM
image. ARM64 apps run through Digitalis, a source-built Berberis
ARM64-to-x86_64 native bridge in `frameworks/libs/binary_translation`.

This repository contains the AOPC-specific layer: the device target, patch
series, system apps, build tooling and documentation. Upstream source trees
(`android_17/`, `linux/`) are fetched at pinned revisions during `sync` and
are not tracked here. The scripts (`build.sh`, `tools/*.sh`) are the
authoritative source for build behaviour; when documentation disagrees with
a script, the script wins.

## Install a release image

Prebuilt images are published on the
[releases page](https://github.com/SGNight/AOPC-A17/releases/latest). The
release provides `AOPC-x86_64_<DD-MM-YYYY>.img.zst` and its `.sha256`
checksum.

Requirements:

- x86_64 PC or laptop with UEFI boot (Secure Boot disabled)
- Intel, AMD or supported NVIDIA GPU
- USB drive at least large enough for the decompressed image (around 8 GB
  userdata plus system partitions)

```sh
sha256sum -c AOPC-x86_64_<date>.img.zst.sha256
zstd -d AOPC-x86_64_<date>.img.zst
sudo dd if=AOPC-x86_64_<date>.img of=/dev/sdX bs=4M status=progress conv=fsync
```

With a clone of this repository, `./build.sh usb /dev/sdX` writes the built
image to a USB device (keeping existing userdata by default;
`--wipe-data` writes a full image). Boot the machine from the USB drive.

ADB is exposed over TCP on guest port **33445**. The host address can change
over DHCP; use [`tools/port-device.sh`](tools/port-device.sh) to find and
connect to the running device rather than hard-coding an address.

## Build from source

The build order is fixed:

```text
sync -> mesa -> kernel -> android -> image -> usb/run
```

`mesa` must precede `android`: the Android build needs `libgallium_dri.so`.
`sync` must come first and needs network access.

Host prerequisites (Fedora; install with `./build.sh deps`): Python 3.11
first on `PATH` (3.14 breaks AOSP tooling), JDK/toolchain packages, and
enough RAM/disk for AOSP. Use `JOBS=4` for the Android build; Soong is
clamped to 4 and the kernel build to 16. A full `./build.sh android` takes
roughly 3–5 hours; incremental `m` builds take 1–2 hours.

```sh
git clone https://github.com/SGNight/AOPC-A17.git
cd AOPC-A17

./build.sh deps
./tools/precheck.sh

./build.sh sync
./build.sh mesa
./build.sh kernel
./build.sh android
./build.sh image
```

| Command | What it does |
|---|---|
| `./build.sh deps` | Check/install host packages (Fedora `dnf`). |
| `./tools/precheck.sh` | Fast offline checks: XML, patch series, staged copies, keymaps, identity/spoof drift and more. |
| `./build.sh sync` | Fetch AOSP at the pinned manifest and Linux at the pinned version; apply `patches/`. |
| `./build.sh mesa` | Cross-build Mesa for AOPC (`iris`, `radeonsi`, `nouveau`, `virgl`, `softpipe`, `zink`). |
| `./build.sh kernel` | Configure and build the kernel (`bzImage`) from the fragment plus patches. |
| `./build.sh kernel-config` | Run the kernel config audit. |
| `./build.sh android` | Build the `aopc-trunk_staging-userdebug` target. |
| `./build.sh image` | Assemble the GPT disk image, compress it to `.zst` (or `.7z` with `SEVENZ=1`), and write `.sha256` in `release/`. |
| `./build.sh usb [/dev/sdX]` | Write the image to a USB stick (`--wipe-data` for a full write). |
| `./build.sh logs [/dev/sdX]` | Pull kernel log and logcat from a device or disk. |
| `./build.sh run` / `test` | Boot or smoke-test the image in QEMU/KVM. |

Environment overrides include `JOBS`, `KERNEL_JOBS`, `SOONG_JOBS`,
`ANDROID_TARGET`, `USE_LLVM`, `KSU=0`, `DEBUG=1` and `GOMEMLIMIT`.

### Fast app-only builds

These build a single app without a full AOSP build; they are iteration
paths, not the shipping path (`./build.sh android` puts apps in the image):

| App | Command | Output |
|---|---|---|
| Keymapper (`GamesManager`) | `./tools/build-keymapper-apk.sh` | `out/aopc-keymapper/GamesManager.apk` |
| AOPC Help | `./tools/build-aopchelp-apk.sh` | `out/aopc-help/AopcHelp.apk` |
| Setup Wizard | `./tools/build-aopcsetupwizard-apk.sh` | `out/aopc-setupwizard/AopcSetupWizard.apk` |
| Build Tester | `./aopc-build-tester/build.sh` | `out/aopc-build-tester/probe-signed.apk` |

Root-level app sources must be staged into the AOSP tree before building;
each app has a `tools/stage-*.sh` script (run by the build, or manually).
`./tools/precheck.sh` reports staged/source drift.

Offline checks:

```sh
./tools/typecheck-java.sh          # Kotlin apps against the platform jar
./tools/typecheck-aopc-ui.sh       # desktop shell
./tools/check-aopc-rules.sh        # desktop shell rules
./tools/test-help-markdown.sh
./tools/test-keymapper-native.sh
./tools/test-control-daemon.sh
./tools/test-identity-reader.sh
python3 aopc-keymapper/tools/check-keymaps.py
aopc-spoof/tools/check-drift.sh
```

## Repository layout

| Path | Contents |
|---|---|
| `android_17/device/aopc/` | Device target: init scripts, SELinux, overlays, permissions, product makefiles, control daemon, identity data and native-bridge integration. |
| `android_17/vendor/` | Third-party app recipes and fetched artifacts (binaries are not tracked). |
| `aopc-ui/` | AOPC desktop shell (Compose, linked into SystemUI). |
| `aopc-keymapper/` | Game Manager: game key mapping app and native C model. |
| `aopc-help/` | Offline AOPC user guide app. |
| `aopc-widgets/` | Calendar, world clock, reminders and weather widgets for Launcher3. |
| `aopc-wallpapers/` | Partner wallpaper provider images. |
| `aopc-setupwizard/` | First-boot setup wizard. |
| `aopc-build-tester/` | Standalone ARM identity/GPU/native-bridge probe app. |
| `aopc-spoof/` | Identity system mirror, control daemon source, tests and drift tooling. |
| `patches/` | Kernel, AOSP (including Digitalis `binary_translation`) and GRUB patch series. |
| `config/`, `firmware/`, `manifests/` | Kernel config fragment, firmware/GPU blobs, pinned AOSP manifest. |
| `tools/` | Build, staging, device, disk, diagnostic and verification scripts. |
| `docs/` | Engineering guides, app references and append-only log. |
| `CHANGELOG.md`, `docs/log.md` | Change records (newest lines / append-only). |

Not tracked in git: fetched upstream trees (`android_17/`, `linux/`),
`out/`, `release/`, `logs/`, disk images and archives, APKs/JARs/ZIPs,
keystores and local research directories.

## Documentation

Start at [`docs/index.md`](docs/index.md). App documents:

| App | README | Reference |
|---|---|---|
| AOPC UI desktop shell | [`aopc-ui/README.md`](aopc-ui/README.md) | [`docs/17-aopc-ui.md`](docs/17-aopc-ui.md) |
| Game Manager / keymapper | [`aopc-keymapper/README.md`](aopc-keymapper/README.md) | [`docs/21-keymapper.md`](docs/21-keymapper.md) |
| AOPC Help | [`aopc-help/README.md`](aopc-help/README.md) | [`docs/31-aopc-help.md`](docs/31-aopc-help.md) |
| Widgets | [`aopc-widgets/README.md`](aopc-widgets/README.md) | [`docs/23-widgets.md`](docs/23-widgets.md) |
| Wallpapers | [`aopc-wallpapers/README.md`](aopc-wallpapers/README.md) | [`docs/45-the-wallpapers.md`](docs/45-the-wallpapers.md) |
| Setup Wizard | [`aopc-setupwizard/README.md`](aopc-setupwizard/README.md) | — |
| Build Tester | [`aopc-build-tester/README.md`](aopc-build-tester/README.md) | [`aopc-build-tester/PORT-RECORD.md`](aopc-build-tester/PORT-RECORD.md) |
| Identity layer | [`aopc-spoof/README.md`](aopc-spoof/README.md) | [`aopc-spoof/docs/how-it-works.md`](aopc-spoof/docs/how-it-works.md) |

Build and system guides: [`docs/02-building.md`](docs/02-building.md),
[`docs/03-kernel.md`](docs/03-kernel.md),
[`docs/05-mesa-graphics.md`](docs/05-mesa-graphics.md),
[`docs/10-patches.md`](docs/10-patches.md),
[`docs/11-image-installer.md`](docs/11-image-installer.md),
[`docs/13-troubleshooting.md`](docs/13-troubleshooting.md),
[`docs/19-gl-spoofing.md`](docs/19-gl-spoofing.md),
[`docs/41-hardware-support.md`](docs/41-hardware-support.md),
[`docs/42-collecting-device-logs.md`](docs/42-collecting-device-logs.md).

## Contributing

- Changes to `android_17/` or `linux/` are patches: commit in the upstream
  tree and export with `git format-patch` into the matching `patches/`
  directory with the next sequential `NNNN-` prefix. Do not leave hand edits
  in the fetched trees.
- Never commit APKs, JARs, ZIPs, disk images, keystores, secrets or personal
  data.
- Run `./tools/precheck.sh` before builds/reviews and
  `aopc-spoof/tools/check-drift.sh` after identity changes.
- Record changes in `CHANGELOG.md` and append to `docs/log.md` (never edit
  history).
- Follow the rules in [`AGENTS.md`](AGENTS.md) for this tree.

## Credits

Thanks to [Bliss OS](https://github.com/BlissRoms-x86),
[Boringdroid](https://github.com/boringdroid),
[SupremeGamers](https://github.com/supremegamers),
[XTR / XtMapper](https://github.com/Xtr126/XtMapper), TEAM BR, and
[Panda Gaming Studio](https://pandagame.app/).

## License

- AOPC system layer (device target, recipes, tools, docs): [Apache-2.0](LICENSE).
- AOPC apps (`aopc-ui`, `aopc-keymapper`, `aopc-help`, `aopc-widgets`,
  `aopc-wallpapers`, `aopc-setupwizard`, `aopc-build-tester`):
  [AOPC Non-Commercial Share-Alike 1.0](LICENSE-AOPC-APPS.md) — source-available,
  non-commercial, share-alike; not OSI open source.
- Patches inherit the upstream project's license; see
  [`patches/README.md`](patches/README.md#licensing).
- Third-party APKs and firmware retain their original signatures and licenses.
