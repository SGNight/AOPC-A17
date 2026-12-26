# 11 — Image, GRUB, installer

## `./build.sh image` (`tools/mkdisk.sh`, rootless)

Builds the GPT `android-pc.img` (16976 MiB by default): ESP (FAT32: GRUB
standalone, bzImage, ramdisk, gpufw.img) + system + vendor + metadata +
userdata. Product and
system_ext fold into `/system`. `COMPRESS=1` → `android-pc.img.zst` + sha256
(the release set). The ISO target was dropped — optical can never work
(`sr.c` `GENHD_FL_NO_PART`).

## GRUB

Seven entries, all of them AOPC: the default one (`GRUB_DEFAULT=0`, `loglevel=4`),
the verbose one (`loglevel=7`, no longer the default since 2026-11-13), the
mitigations-off one, the two A/B GPU ones and the NVIDIA and AMD GPU ones.
Each starts with `echo "Starting Android x86_64 ..."` — the first thing seen
after picking an entry; before that there is no script, only the kernel.
`GRUB_TIMEOUT=20`. Boot disk located by
`androidboot.boot_part_uuid=<ESP PARTUUID>`.

The menu itself is **themed** — see [the themed menu](#the-themed-menu) below.

### The themed menu

The menu is drawn by **gfxmenu** with the
[Elegant-grub2-themes](https://github.com/vinceliuice/Elegant-grub2-themes)
**wave / window / right / dark** theme at the **1080p** screen size, cut down to
this port: the theme lives in the repository under `grub-theme/` and
`tools/mkdisk.sh` copies it onto the ESP as `/themes/grub-theme`. Upstream ships
78 distro icons and a mountain logo; this port has one vendor, so the icons
directory holds one file (`aopc.png`, the green Android robot) and the logo is
the same drawing. Everything else is upstream's own artwork, byte for byte.

The theme is switched on in the ESP's `grub.cfg`, not in the standalone loader:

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

| Line | Why |
|---|---|
| `insmod gfxterm` + `terminal_output gfxterm console` | `gfxmenu` only takes the menu over when a **fullscreen** terminal output is active: `menu_init` walks the active terminals and calls `grub_gfxmenu_try_hook` for a fullscreen one only (`grub-core/normal/menu.c`). With the text console alone the theme is never drawn. `console` stays in the list as the fallback. |
| `insmod gfxmenu` | the module that draws the theme. `menu_init` loads it by itself when it finds the `theme` variable, so this line is belt and braces: it makes the dependency explicit and it fails loudly if the module is not there. |
| `insmod font` + `loadfont` | `theme.txt` asks for its fonts **by name** — `Terminus Regular 14` for the terminal, `Unifont Regular 16` for the items — and a font that is not loaded is not drawn. |
| `insmod png` / `insmod jpeg` | the theme's own artwork: `background.jpg` is JPEG, everything else is PNG. |
| `set gfxmode=1920x1080` | the theme is the 1080p variant. Without it GRUB asks the firmware for a **text** mode and paints the menu at whatever that mode is. gfxterm falls back to text on its own when the display cannot do 1920x1080. |
| `set theme=...` | `gfxmenu` reads `theme` as the path of the **theme.txt file** (not of a directory), and every relative path inside it resolves against the directory the file is in (`grub-core/gfxmenu/theme_loader.c`). |

The menu entries carry `--class aopc`, and that is how the entry icon is found:
the icon manager looks for `<theme-dir>/icons/<class>.png`
(`grub-core/gfxmenu/icon_manager.c`), so `icons/aopc.png` is the 32x32 robot.

The whole block is guarded by the theme's own presence, so an ESP without
`/themes/grub-theme` still gets the plain text menu instead of an error.

## Installer (`aopc_install.sh`, `/system_ext/bin`)

Dormant in every image this tree builds: it refuses to run unless
`ro.boot.aopc_install=1` is on the kernel command line, and `tools/mkdisk.sh`
writes no "Install" menuentry, so nothing sets that flag today. Reach it by
adding the flag to a kernel command line by hand, or not at all; the init half
(`service aopc-installer` and the install-boot triggers) is already in place in
`init.aopc.rc`. When it does run it stops surfaceflinger/zygote/**console** (the
userdebug shell would steal installer keystrokes on the same `/dev/console`),
then copies the running system onto the internal disk with userdata taking the
remainder. Partition sizes for the copy are read off the source stick, never
hardcoded, so the target always fits what is copied. See its header comment for
the stop-ordering rationale (post-fs-data vs boot triggers).

## USB / logs

`./build.sh usb /dev/sdX` (`--wipe-data`, `--dry-run`), `./build.sh logs`.
`qemu.sh` at root is the plain hand-editable QEMU command line.


---

<!-- Deep detail merged from doc/06-boot-and-storage.md (2026-10-08 docs merge) -->

# 06 — Boot and Storage

Getting from UEFI firmware to Android `init` on a real PC disk.

Android's normal boot flow assumes a fastboot-capable bootloader,
`boot.img`/`vbmeta` partitions, and AVB. A PC has UEFI and a GPT disk. This
document bridges that gap.

---

## 1. Boot chain

```
UEFI firmware
   └── ESP (FAT32, /EFI/BOOT/BOOTX64.EFI)
         └── GRUB2
               ├── bzImage        (kernel, from 03-kernel.md)
               ├── ramdisk.img    (Android first-stage init)
               └── cmdline
                     └── Android init
                           └── first_stage_mount → /system, /vendor
```

This is the Android-x86 approach and it remains the most practical for a PC.
You are deliberately bypassing `boot.img` and AVB during bring-up.

---

## 2. Partition layout

GPT, with **partition names matching the fstab `by-name` entries** from
[01-design.md](01-design.md):

| # | Name | Type | Size | Contents |
|---|---|---|---|---|
| 1 | `esp` | FAT32 | 1024 MiB | GRUB, `bzImage`, `ramdisk.img`, `gpufw.img` |
| 2 | `system` | ext4 | 6 GiB | `system.img` |
| 3 | `vendor` | ext4 | 2 GiB | `vendor.img` |
| 4 | `metadata` | ext4 | 64 MiB | aconfig flag storage, APEX data |
| 5 | `userdata` | ext4/f2fs | rest | userdata |

```bash
sgdisk -n 1:1MiB:+1024MiB    -t 1:ef00 -c 1:esp      "$DISK"
sgdisk -n 2:0:+6144MiB       -t 2:8300 -c 2:system   "$DISK"
sgdisk -n 3:0:+2048MiB       -t 3:8300 -c 3:vendor   "$DISK"
sgdisk -n 4:0:+64MiB         -t 4:8300 -c 4:metadata "$DISK"
sgdisk -n 5:0:0              -t 5:8300 -c 5:userdata "$DISK"
```

`by-name` symlinks come from GPT partition labels via `ueventd`. Confirm they
appear under `/dev/block/by-name/` — if not, check
`ueventd.aopc.rc` and that `CONFIG_EFI_PARTITION=y` is set in the kernel.

---

## 3. GRUB configuration

```
set timeout=3
set default=0

menuentry "Android x86_64" {
    linux  /bzImage root=/dev/ram0 androidboot.hardware=aopc \
           androidboot.fstab_suffix=aopc \
           androidboot.selinux=permissive \
           console=tty0 \
           loglevel=7
    initrd /ramdisk.img
}

menuentry "Android x86_64 (SwiftShader, verbose)" {
    linux  /bzImage root=/dev/ram0 androidboot.hardware=aopc \
           androidboot.fstab_suffix=aopc \
           androidboot.selinux=permissive \
           androidboot.hardware.gralloc=default \
           console=tty0 \
           loglevel=8 ignore_loglevel initcall_debug
    initrd /ramdisk.img
}
```

### Critical cmdline parameters

| Parameter | Why |
|---|---|
| `androidboot.hardware=<identity name>` | The device's `ro.hardware` (init copies it from `ro.boot.hardware`), so it is the **identity** name — `kalama` for the Galaxy Tab S9 Ultra — and it selects `init.<name>.rc` in the vendor partition. |
| `androidboot.fstab_suffix=aopc` | Selects `fstab.aopc`. libfstab asks for `fstab_suffix` **before** `hardware` (`system/fs/fs_mgr/libfstab/fstab.cpp:472`), so the fstab keeps the port's own name while `ro.hardware` carries the identity's. |
| `androidboot.selinux=permissive` | **Bring-up only.** You will not boot with enforcing policy before writing vendor sepolicy. |
| `console=tty0` | The console, on the screen. There is no serial console: the 8250 driver is not built (`config/aopc.fragment`), so there is no `ttyS0` to attach to. |

> ⚠️ `androidboot.selinux=permissive` must be removed before anything ships,
> and re-enabling enforcing will surface a large batch of denials at once.
> Consider flipping to enforcing early on a branch, just to size the work.

> ⚠️ **No `console=ttyS0` on this port.** It used to be here, and it was the
> most expensive line in the file: a bare-metal PC has no serial header, so the
> port goes nowhere, and every byte written to a 16550 is a port write that
> starves the guest badly enough to trip Android's watchdog (measured, with no
> real deadlock behind it). Debugging is the fixed adb port (33445) and the
> on-disk kernel log from `aopc_kmsg_file.sh`.

### Installing GRUB

```bash
sudo mount "$ESP" /mnt/esp
sudo grub-install --target=x86_64-efi --efi-directory=/mnt/esp \
     --bootloader-id=BOOT --removable --boot-directory=/mnt/esp/boot
sudo cp arch/x86/boot/bzImage /mnt/esp/
sudo cp $OUT/ramdisk.img /mnt/esp/
sudo cp grub.cfg /mnt/esp/boot/grub/
```

`--removable` writes `/EFI/BOOT/BOOTX64.EFI`, which UEFI will boot without an
NVRAM entry. Essential for USB-stick testing and for VMs with fresh NVRAM.

---

## 4. Writing images to disk

```bash
OUT=$REPO/android_17/out/target/product/aopc

sudo dd if=$OUT/system.img of=/dev/disk/by-partlabel/system bs=4M status=progress
sudo dd if=$OUT/vendor.img of=/dev/disk/by-partlabel/vendor bs=4M status=progress
sudo mkfs.ext4 -L data /dev/disk/by-partlabel/data
```

If `TARGET_USERIMAGES_SPARSE_EXT_DISABLED := false`, the images are Android
sparse format — convert first:

```bash
simg2img $OUT/system.img /tmp/system.raw
```

For the QEMU loop, script this against a loopback mount of `android-pc.img`
so a rebuild-and-boot cycle is one command.

---

## 5. Secure Boot

Turn it **off** on the test machine. Signing your own kernel and GRUB with
enrolled keys is a distraction during bring-up. Revisit only if the product
goal requires it.

---

## 6. Deferred: the things you turned off

These are all disabled in [01-design.md](01-design.md) for
bring-up. Each is real work to restore:

| Feature | Why deferred | Cost to restore |
|---|---|---|
| **AVB / verified boot** | Needs signed `vbmeta`, chain of trust from a bootloader you do not control | High — UEFI Secure Boot + AVB integration is genuinely hard on PC |
| **dm-verity** | Requires AVB metadata | Medium |
| **Dynamic partitions (`super.img`)** | Adds `liblp`, resize logic | Medium |
| **A/B updates** | Needs slot metadata, `dm-user` in kernel | High |
| **Recovery** | Separate ramdisk, UI | Medium |
| **OTA** | Depends on all of the above | High |

**If the goal is learning or kernel development, you may never need any of
them.** If the goal is a product, they are unavoidable and should be
scheduled explicitly rather than discovered late.

---

## 7. Debugging first boot

Serial console is not optional. In QEMU it is `-serial mon:stdio`. On metal,
use a USB-TTL adapter, or `netconsole`:

```
netconsole=6666@192.168.1.50/eth0,6666@192.168.1.1/
```

**The address is baked into the image, and the host's address moves.** The
`netconsole=` parameter is a kernel command line, so it is written into the
GRUB entry when the image is built (`tools/mkdisk.sh`, `KERNEL_EXTRA_ARGS`), and
the host is on wifi: an address that was right when the image was made is wrong
after the network changes, and the panic mirror then goes nowhere. The port's
own address is resolved at the time of the run by `tools/port-device.sh`; the
netconsole target is not, because the kernel reads it once, at boot. Rebuild
the image with the current address, or drop the parameter.

Useful early checks:

```bash
# did the kernel find the disk?
cat /proc/partitions

# did by-name symlinks appear?
ls -l /dev/block/by-name/

# what did first-stage init do?
dmesg | grep -i 'init\|first_stage\|selinux'
```

The most common first-boot failures, in order:
1. `by-name` symlinks missing → GPT labels or `CONFIG_EFI_PARTITION`
2. `androidboot.fstab_suffix` missing or wrong → the first stage finds an empty fstab,
   mounts nothing, and the kernel panics before init starts
   (`First stage mount skipped (missing/incompatible/empty fstab in device tree)`)
3. ext4 feature mismatch → `mkfs.ext4` defaults newer than kernel support
4. SELinux denials → you forgot `permissive`
