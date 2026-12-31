# AOPC Documentation

AOPC is a customized AOSP Android 17 r2 system for bare-metal x86_64 PCs. It
boots from UEFI with a mainline Linux kernel and Mesa graphics, adds patches
for game and app compatibility, and ships the Game Manager key mapper and
per-app identity spoofing.

This folder contains the engineering documentation, build and system guides,
app references, measurements, and troubleshooting notes. The scripts in the
repository (`build.sh`, `tools/*.sh`) are the executable source of truth; if a
page disagrees with a script, the script is correct.

Current versions: Android 17 r2, Linux kernel v7.3.11 with 25 patches, Mesa
26.3.3, KernelSU built in. ADB runs over TCP at port 33445; the PC's address
changes under DHCP, so use `tools/port-device.sh` instead of hard-coding it.

## Getting started and architecture

- [Introduction](00-introduction.md): what AOPC is and what this repository contains.
- [System design](01-design.md): repository layout, partition layout, boot flow, and components.
- [Hardware support](41-hardware-support.md): supported graphics and PC hardware, drivers, and troubleshooting.
- [Roadmap](15-roadmap.md): current state and open work.

## Building and producing an image

- [Building](02-building.md): build order, commands, environment variables, and build requirements.
- [Kernel](03-kernel.md): kernel configuration, patches, and firmware.
- [KernelSU](04-kernelsu.md): built-in KernelSU integration.
- [Mesa graphics](05-mesa-graphics.md): Mesa build, graphics drivers, and GPU selection.
- [Patches](10-patches.md): patch layout, workflow, and numbering.
- [Disk image, GRUB and installer](11-image-installer.md): disk image creation, boot menu, installer, and USB writing.
- [Dual-booting with Windows and Linux](55-dual-boot-windows-linux.md): sharing an ESP, adding GRUB2 entries, and extracting an AOPC image into separate ext4 partitions.
- [Testing](12-testing.md): QEMU boot tests and runtime checks.
- [Troubleshooting](13-troubleshooting.md): common failures, diagnostics, and fixes.
- [Collecting logs](42-collecting-device-logs.md): getting kernel and Android logs from a running or unbootable system.
- [Third-party apps](09-third-party-apps.md): preloaded apps, signature rules, and pinned downloads.
- [Google apps](07-gapps.md): LiteGapps integration.

## Android system and hardware

- [ARM translation with Intel Houdini](06-ndk-translation.md): how ARM64 apps and libraries run on x86_64.
- [ARM compatibility verdict](20-arm-compat.md): what the system supports and what external proposals were rejected.
- [Hardware abstraction layers](14-hals.md): HAL coverage and implementation notes.
- [Sensors HAL](49-sensors.md): sensor service implementation and behavior.
- [Multiple displays](16-multi-display.md): secondary display support.
- [Brightness control](25-brightness.md): brightness floor, HAL curve, and overlay fix.
- [Platform name](26-the-platform-is-called-aopc.md): how the AOPC platform codename is built into the system.
- [HALs and firmware EC](29-the-firmware-ec-method-and-the-kernels-own.md): ACPI and ThinkPad EC fixes.
- [Reference phone measurements](54-the-reference-phone.md): CPU, feature, and identity measurements taken from a real ARM phone.

## Game Manager, input, and spoofing

- [Game Manager and key mapper](21-keymapper.md): input engine, bridge, control surface, and wire format.
- [Key mapper reference](../aopc-keymapper/README.md): app structure, profiles, layouts, and build commands.
- [Mouse model](24-panda-mouse-pro.md): control behavior derived from Panda Mouse Pro.
- [WASD movement key](30-the-movement-key-and-what-panda-mouse-does.md): stick movement and diagonal behavior.
- [Mouse sensitivity and shoot key](32-the-mouse-sensitivity-and-the-shoot-key.md): sensitivity scale, save behavior, and fire key.
- [Screen mapping and control catalogue](33-the-screen-and-the-catalogue.md): screen measurement and editor layout.
- [Mouse lock and tap injection](34-the-mouse-lock-and-the-tap.md): mouse button lock and touch injection.
- [Panda Mouse Pro keymaps](53-panda-mouse-16-2-and-our-keymapper.md): keymap comparison and imported layouts.
- [Per-app GL identity spoofing](19-gl-spoofing.md): Mesa `drirc` configuration and per-game graphics identity.
- [Game GLES version testing](22-game-gl-version-ab.md): A/B testing a game's OpenGL ES version.
- [Memory identity](35-the-memory-the-port-claims.md): `/proc/meminfo` answers for armed apps.
- [Syscall tracer](36-the-tracer.md): opt-in kernel tracer for app filesystem access.
- [Kernel identity](37-the-kernel-s-own-name.md): kernel release and machine answers for armed apps.
- [UID-based identity arming](38-the-uid-is-the-name-a-packer-cannot-change.md): matching packages by UID.
- [Play Store and armed properties](39-the-play-store-and-the-armed-property-area.md): property visibility and Play Store behavior.
- [Hiding TracerPid](44-the-status-file-does-not-tell-the-app.md): `/proc/<pid>/status` filtering.
- [Tracing, ADB, and root visibility](47-the-three-channels.md): what is hidden and what remains visible.
- [Mesa driver and gralloc names](50-the-driver-choice-and-the-name-of-the-mapper.md): loader names and graphics configuration.
- [Tool survey](48-the-tool-survey.md): tracing and instrumentation tools evaluated for AOPC.
- [Identity layer reference](../aopc-spoof/README.md): identity tables, daemon, patches, and limits.
- [Identity implementation](../aopc-spoof/docs/how-it-works.md): layer-by-layer implementation.
- [Identity and Game Manager integration](../aopc-spoof/docs/keymapper-integration.md): profile and daemon flows.
- [Frida](18-frida.md): Frida usage, limitations, and crashes with ARM apps.

## Desktop UI and apps

- [AOPC UI](17-aopc-ui.md): desktop shell, taskbar, app drawer, Action Center, and integration.
- [AOPC UI reference](../aopc-ui/README.md): source layout and build checks.
- [Compose surface](27-the-compose-surface.md): Compose and Material 3 versions shipped by the tree.
- [Shell theme and windows](40-the-accent-the-tweaks-and-the-desktop-windows.md): accent colors, tweaks, and desktop windows.
- [Chromium WebView](28-the-chromium-webview-and-the-support-lib.md): WebView provider and support library.
- [Wallpapers](45-the-wallpapers.md): default wallpaper and wallpaper picker provider.
- [Widgets](23-widgets.md): Calendar, World Clock, Reminders, and Weather widgets.
- [Setup Wizard](../aopc-setupwizard/README.md): first-boot setup flow.
- [AOPC Help](31-aopc-help.md): in-image offline user guide.
- [Build Tester](../aopc-build-tester/README.md): ARM probe app and measurement report.
- [Google recovery images](51-the-googlebook-recovery-image.md): Intel translator and Widevine provenance.
- [Font crash in system_server](52-the-font-crash-in-system-server.md): boot crash investigation.

## Research notes

- [Intel Houdini notes](libhoudini/README.md): translator internals, startup freeze investigation, and compatibility fixes.

## Maintenance

- [Change log](log.md): append-only documentation history. Do not rewrite old entries.
- Update the relevant page when a script or hardware measurement changes the documented behavior.
- `docs/reviews/`, `docs/superpowers/`, `docs/codm/` and `docs/games-debugging/` are local-only notes and are not part of the published tree.
