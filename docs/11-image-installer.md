# Image, GRUB, and installer

## Building the image

`./build.sh image` runs `tools/mkdisk.sh` without root and creates the GPT image
`android-pc.img` (16976 MiB by default). It contains an ESP (FAT32 with the
standalone GRUB loader, `bzImage`, ramdisk, and `gpufw.img`), `system`, `vendor`,
`metadata`, and `userdata`. Product and system_ext are folded into `/system`.
`COMPRESS=1` produces `android-pc.img.zst` and its sha256 file for release. The default is `zstd -19` (override with `ZSTD_LEVEL`, e.g. `ZSTD_LEVEL=-3` for a faster build); `SEVENZ=1` additionally writes a `.7z` archive.

For an existing ext4 partition (including a dual-boot Linux disk or a USB
stick), `./build.sh folder` assembles the alternative folder layout described
below without writing a disk.

The ISO target was dropped because optical boot cannot work (`sr.c`
`GENHD_FL_NO_PART`).

## GRUB menu

The ESP holds a standalone GRUB loader that finds the ESP by the label
`ANDROIDESP` and loads `grub.cfg` from it. Keeping the menu in a plain file lets
the kernel command line be edited on a written drive without rebuilding the
image.

There are three top-level submenus:

| Index | Menu | Description |
|---|---|---|
| 0 | AOPC (Default Vulkan) | Vulkan (ANV, NVK, or RADV) with native GLES |
| 1 | AOPC (OpenGL) | OpenGL ES on the card's own driver, no Vulkan |
| 2 | AOPC (AMD/Nvidia GPU) | Render offload onto the discrete AMD or NVIDIA card |

Each submenu contains "Normal Boot" (`loglevel=4`) and "Verbose Boot"
(`loglevel=7`, with `printk.devkmsg=on androidboot.aopc_logs=1 earlycon=efifb
console=tty0`). The staged `/data/local/tmp/bootlogs` record runs on every boot;
Verbose Boot additionally enables the legacy `/data` log collectors and early
console. `GRUB_DEFAULT` defaults to 0; use
`GRUB_DEFAULT=2` for the discrete GPU entry. `GRUB_TIMEOUT` defaults to 5 in the script (the comment suggests 20 to
give time to read the menu). Each entry begins with
`echo "Starting AOPC (<menu>) ..."`.

The boot disk is located with `androidboot.boot_part_uuid=<ESP PARTUUID>`.
Static flags (`dmesg_restrict`, `proc_mem.force_override`, `log_buf_len`,
`ibt=off`, `nouveau.atomic`, `amdgpu.dcdebugmask`, `amdgpu.runpm`, and the
`aopc_release`, `fake_uname`, `fake_cpuinfo`, and `maps_filter` options) are
compiled into the kernel through `config/aopc.fragment` and kernel patches, so
custom dual-boot entries stay short.

### Themed menu

The menu uses GRUB's `gfxmenu` with the
[Elegant-grub2-themes](https://github.com/vinceliuice/Elegant-grub2-themes)
wave/window/right/dark theme at 1080p, modified for AOPC. The theme is stored in
`grub-theme/`, and `tools/mkdisk.sh` copies it to the ESP at
`/themes/grub-theme`. Upstream ships 78 distro icons and a mountain logo; AOPC
has one vendor, so the icons directory contains one file, `aopc.png` (the green
Android robot), and the logo uses the same drawing. Other artwork is upstream's
byte for byte.

The theme is enabled in the ESP's `grub.cfg`, not in the standalone loader:

```
if [ -f ($root)/themes/grub-theme/theme.txt ]; then
    insmod all_video
    insmod gfxterm
    insmod gfxmenu
    insmod font
    insmod png
    insmod jpeg
    loadfont ($root)/themes/grub-theme/terminus-14.pf2
    loadfont ($root)/themes/grub-theme/unifont-16.pf2
    set gfxmode=1920x1080
    set theme=($root)/themes/grub-theme/theme.txt
    terminal_output gfxterm console
fi
```

Why each line is needed:

- `insmod gfxterm` and `terminal_output gfxterm console`: `gfxmenu` takes over
  only when a fullscreen terminal output is active. `menu_init` walks active
  terminals and calls `grub_gfxmenu_try_hook` only for a fullscreen one
  (`grub-core/normal/menu.c`). Text-only output never draws the theme. `console`
  remains as a fallback.
- `insmod gfxmenu`: draws the theme. `menu_init` loads it when it finds the
  `theme` variable, but the explicit line fails loudly if the module is missing.
- `insmod font` and `loadfont`: `theme.txt` requests fonts by name (`Terminus
  Regular 14` and `Unifont Regular 16`). An unloaded font is not drawn.
- `insmod png` and `insmod jpeg`: the artwork uses `background.jpg` (JPEG) and
  PNG files.
- `set gfxmode=1920x1080`: selects the theme's 1080p variant. Without it, GRUB
  asks firmware for a text mode. gfxterm falls back to text when the display
  cannot do 1920x1080.
- `set theme=...`: `gfxmenu` reads `theme` as the path to `theme.txt`, not a
  directory. Relative paths inside it resolve against the file's directory
  (`grub-core/gfxmenu/theme_loader.c`).

Menu entries use `--class aopc`. The icon manager finds
`<theme-dir>/icons/<class>.png` (`grub-core/gfxmenu/icon_manager.c`), so
`icons/aopc.png` is the 32x32 robot. The whole block is guarded by the theme
file, so an ESP without `/themes/grub-theme` shows the plain text menu instead
of an error.

## Installer

`aopc_install.sh` in `/system_ext/bin` is dormant in images built by this tree.
It refuses to run unless `ro.boot.aopc_install=1` is on the kernel command line,
and `tools/mkdisk.sh` writes no Install menu entry, so nothing sets that flag.
It can be reached by adding the flag manually. The init half
(`service aopc-installer` and install-boot triggers) is in `init.aopc.rc`.

When it runs, it stops surfaceflinger, zygote, and console (the userdebug shell
would steal installer keystrokes on `/dev/console`), then copies the running
system onto the internal disk with userdata using the remaining space.
Partition sizes for the copy are read from the source drive, not hardcoded. The
header comment in the script explains the stop-ordering rationale (post-fs-data
versus boot triggers).

## USB and logs

`./build.sh usb /dev/sdX` writes a drive (`--wipe-data`, `--dry-run`).
`./build.sh logs` collects logs. `qemu.sh` at the repository root is a plain,
editable QEMU command line.

## Boot chain and storage

The boot chain from UEFI to Android init:

```text
UEFI firmware
   -> ESP (FAT32, /EFI/BOOT/BOOTX64.EFI)
        -> GRUB2
             -> bzImage        (kernel, from 03-kernel.md)
             -> ramdisk.img    (Android first-stage init)
             -> cmdline
                  -> Android init
                       -> first_stage_mount -> /system, /vendor
```

This is the Android-x86 approach and avoids `boot.img` and AVB during
bring-up.

### Partition layout

The GPT partition names match the fstab `by-name` entries:

| # | Name | Type | Size | Contents |
|---|---|---|---|---|
| 1 | `esp` | FAT32 | 1024 MiB | GRUB, `bzImage`, `ramdisk.img`, `gpufw.img` |
| 2 | `system` | ext4 | 6 GiB | `system.img` |
| 3 | `vendor` | ext4 | 2 GiB | `vendor.img` |
| 4 | `metadata` | ext4 | 64 MiB | aconfig flag storage, APEX data |
| 5 | `userdata` | ext4/f2fs | remaining | Userdata |

The layout can be created with:

```bash
sgdisk -n 1:1MiB:+1024MiB    -t 1:ef00 -c 1:esp      "$DISK"
sgdisk -n 2:0:+6144MiB       -t 2:8300 -c 2:system   "$DISK"
sgdisk -n 3:0:+2048MiB       -t 3:8300 -c 3:vendor   "$DISK"
sgdisk -n 4:0:+64MiB         -t 4:8300 -c 4:metadata "$DISK"
sgdisk -n 5:0:0              -t 5:8300 -c 5:userdata "$DISK"
```

`by-name` symlinks come from GPT partition labels through ueventd. If they do
not appear under `/dev/block/by-name/`, check `ueventd.aopc.rc` and confirm
`CONFIG_EFI_PARTITION=y` in the kernel.

### Kernel command line parameters

| Parameter | Purpose |
|---|---|
| `androidboot.hardware=<identity name>` | Sets `ro.hardware`, copied by init from `ro.boot.hardware`. It is the identity name (`kalama` for the Galaxy Tab S9 Ultra) and selects `init.<name>.rc` in the vendor partition. |
| `androidboot.fstab_suffix=aopc` | Selects `fstab.aopc`. libfstab checks `fstab_suffix` before `hardware` (`system/fs/fs_mgr/libfstab/fstab.cpp:472`), so the fstab keeps the AOPC name while `ro.hardware` carries the identity name. |
| `androidboot.selinux=permissive` | Enables permissive SELinux. It is required before vendor sepolicy is complete. |
| `console=tty0` | Screen console. There is no serial console: the 8250 driver is not built in `config/aopc.fragment`, so there is no `ttyS0`. |

`androidboot.selinux=permissive` must be removed before a production image, and
switching to enforcing exposes many denials at once. Using an enforcing test
branch early helps measure the work.

There must be no `console=ttyS0`: a bare-metal PC has no serial header, and every
write to a 16550 port starves the guest enough to trigger Android's watchdog
(measured, with no deadlock behind it). Debugging uses the fixed adb port 33445
and the on-disk kernel log from `aopc_kmsg_file.sh`.

Installing GRUB manually on an ESP:

```bash
sudo mount "$ESP" /mnt/esp
sudo grub-install --target=x86_64-efi --efi-directory=/mnt/esp \
     --bootloader-id=BOOT --removable --boot-directory=/mnt/esp/boot
sudo cp arch/x86/boot/bzImage /mnt/esp/
sudo cp $OUT/ramdisk.img /mnt/esp/
sudo cp grub.cfg /mnt/esp/boot/grub/
```

`--removable` writes `/EFI/BOOT/BOOTX64.EFI`, which UEFI boots without an NVRAM
entry. This matters for USB drives and VMs with fresh NVRAM.

### Writing images to a disk

```bash
OUT=$REPO/android_17/out/target/product/aopc

sudo dd if=$OUT/system.img of=/dev/disk/by-partlabel/system bs=4M status=progress
sudo dd if=$OUT/vendor.img of=/dev/disk/by-partlabel/vendor bs=4M status=progress
sudo mkfs.ext4 -L data /dev/disk/by-partlabel/data
```

If `TARGET_USERIMAGES_SPARSE_EXT_DISABLED := false`, the images are in Android
sparse format and need conversion first:

```bash
simg2img $OUT/system.img /tmp/system.raw
```

For the QEMU loop, script this against a loopback mount of `android-pc.img` so
rebuilding and booting is one command.

### Folder layout on an ext4 partition

`./build.sh folder` (or `tools/mk-aopc-src.sh` directly) builds the folder
layout under `out/aopc-src/`:

```text
AOPC/
  findme                 marker searched by GRUB
  kernel                 bzImage
  initrd.img             ramdisk.img
  gpufw.img              GPU/radio/ISH firmware initramfs
  system.img             raw unsparsed ext4 image, loop-mounted read-only
  vendor.img             raw unsparsed ext4 image, loop-mounted read-only
  metadata/              directory bind-mounted at /metadata
  userdata/              directory bind-mounted at /data
  grub.cfg               six menu entries (three submenus, Normal/Verbose)
  themes/grub-theme/     themed menu assets
EFI/AOPC/grubx64.efi     standalone GRUB loader
```

The loader searches for `/AOPC/findme` on any block device and executes
`/AOPC/grub.cfg`. Each menu entry boots `/AOPC/kernel` and `/AOPC/initrd.img`
(plus `/AOPC/gpufw.img`) with `SRC=/AOPC`, `androidboot.fstab_suffix=aopc`, and
no `androidboot.boot_part_uuid`. First-stage init probes ext4 block devices
read-only (with `noload`) for `SRC/findme`, mounts the matching ext4 filesystem
at `/oem`, attaches `system.img`/`vendor.img` through loop devices, and
bind-mounts `metadata` and `userdata`. The dedicated GPT image above is
unchanged and still works.

Format and mount an ext4 partition, then install only the `/AOPC` tree:

```bash
sudo mkfs.ext4 -L AOPC /dev/sdXN          # only for a new/empty partition
sudo mount /dev/sdXN /mnt/data
sudo ./build.sh folder --install /mnt/data
```

`--install` creates or updates `/AOPC` on the mounted partition; it never
removes other files, so a Linux installation can share the same ext4
filesystem as long as it does not already have an `/AOPC` directory. Existing
`metadata/` and `userdata/` contents are preserved. Boot AOPC down before
replacing `system.img` or `vendor.img`: the installer refuses if the target
image is attached to a loop device. `metadata/` and `userdata/` are ordinary
directories, not image files, so they use the free space of the ext4
partition and grow/shrink with it.

Install the EFI loader on the EFI filesystem (which can be separate from the
ext4 partition):

```bash
sudo mount /dev/sdX1 /mnt/esp
sudo ./build.sh folder --esp /mnt/esp
# or for a USB stick / removable path that firmware boots without NVRAM:
sudo ./build.sh folder --esp /mnt/esp --removable
```

`--esp` copies the loader to `/EFI/AOPC/grubx64.efi` by default, leaving
`/EFI/BOOT/BOOTX64.EFI` untouched on a shared ESP. Add an EFI boot entry with
`efibootmgr` (for example
`efibootmgr --create --disk /dev/sdX --part 1 --label AOPC --loader '\EFI\AOPC\grubx64.efi'`)
or select it from the firmware boot menu. `--removable` writes
`/EFI/BOOT/BOOTX64.EFI` instead, which is what a USB stick needs when firmware
has no NVRAM entry for it.

`WORK=/path ./build.sh folder` changes the staging directory;
`GRUB_DEFAULT` and `GRUB_TIMEOUT` apply to the generated menu as in the GPT
image. `tools/mkdisk.sh`'s `GPUFW_ONLY=1` mode is reused internally to build
`gpufw.img` from the host's firmware directories.

### Secure Boot and deferred features

Turn Secure Boot off on test machines. Signing a custom kernel and GRUB with
enrolled keys is a distraction during development and only needed if a
production goal requires it.

The following features are disabled for simplicity. Restoring them is real
work:

| Feature | Why deferred | Cost to restore |
|---|---|---|
| AVB / verified boot | Needs signed `vbmeta` and a chain of trust from a bootloader AOPC does not control | High; UEFI Secure Boot plus AVB on a PC is difficult |
| dm-verity | Requires AVB metadata | Medium |
| Dynamic partitions (`super.img`) | Adds `liblp` and resize logic | Medium |
| A/B updates | Needs slot metadata and `dm-user` in the kernel | High |
| Recovery | Separate ramdisk and UI | Medium |
| OTA | Depends on the above | High |

### Debugging first boot

For QEMU, `-serial mon:stdio` provides a console. On physical hardware, use a
USB-TTL adapter or `netconsole`:

```
netconsole=6666@192.168.1.50/eth0,6666@192.168.1.1/
```

The netconsole address is compiled into the GRUB entry by `tools/mkdisk.sh`
(`KERNEL_EXTRA_ARGS`). The machine's IP changes on WiFi, and the kernel reads
the parameter once at boot, so an address that was right when the image was
built stops working after a network change. Rebuild the image with the current
address or omit the parameter. The adb address is resolved at run time by
`tools/port-device.sh`, but netconsole is not.

Useful early checks:

```bash
# did the kernel find the disk?
cat /proc/partitions

# did by-name symlinks appear?
ls -l /dev/block/by-name/

# what did first-stage init do?
dmesg | grep -i 'init\|first_stage\|selinux'
```

Common first-boot failures:

1. Missing `by-name` symlinks: check GPT labels and `CONFIG_EFI_PARTITION`.
2. Missing or wrong `androidboot.fstab_suffix`: first-stage finds an empty fstab,
   mounts nothing, and panics before init starts with
   `First stage mount skipped (missing/incompatible/empty fstab in device tree)`.
3. ext4 feature mismatch: `mkfs.ext4` defaults can be newer than the kernel
   supports.
4. SELinux denials: `permissive` was omitted.
