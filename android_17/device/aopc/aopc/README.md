# AOPC x86_64 PC target

AOSP Android 17 on bare-metal x86_64 PCs with Intel iGPU and AMD graphics. It
is not Cuttlefish and not the goldfish emulator.

Full documentation is in `docs/`; in particular `01-design.md` for this
directory and `15-roadmap.md` for project phases.

## Build

```bash
cd <repo-root>
./build.sh android
```

The lunch target is `aopc-trunk_staging-userdebug`. The kernel is built
separately and is not part of this target (`TARGET_NO_KERNEL := true`):

```bash
./build.sh kernel      # -> linux/arch/x86/boot/bzImage
```

Mesa is also built separately and must precede the Android build:

```bash
./build.sh mesa
```

## Current state

The system runs on real PC hardware with a pinned mainline kernel (v7.3.11)
and Mesa 26.3.3. KernelSU is built into the kernel (`CONFIG_KSU=y`), and
SELinux is permissive on the kernel command line by design.

The following remain disabled:

| Feature | State |
|---|---|
| AVB / verified boot | off |
| Dynamic partitions (`super.img`) | off |
| Recovery | off |

See `docs/05-mesa-graphics.md` for the graphics stack and `docs/02-building.md`
for the build workflow.

## Layout

| File | Purpose |
|---|---|
| `../AndroidProducts.mk` | Registers the lunch combo |
| `aopc.mk` | Product definition |
| `BoardConfig.mk` | Board/partition/image configuration |
| `device.mk` | Packages, properties, copied files |
| `fstab.aopc` | Non-dynamic ext4 mounts by GPT label |
| `init.aopc.rc` | Device init |
| `ueventd.aopc.rc` | Device node ownership |
| `manifest.xml` | VINTF: only HALs actually provided |
| `sepolicy/` | Vendor SELinux policy |
| `identity/` | Identity tables, policy paths and hidden packages |
| `permissions/` | Privileged permission allowlists |
| `overlay/` | Product resource overlays |
