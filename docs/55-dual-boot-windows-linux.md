# Dual-booting AOPC with Windows and Linux

This guide installs an AOPC build next to an existing UEFI Windows and Linux
install. It shares the existing EFI system partition (ESP), creates separate
ext4 partitions for AOPC, extracts the AOPC image into those partitions instead
of writing the whole image with `dd`, and adds a GRUB2 boot entry.

## Why not one ext4 folder like Bliss OS?

Bliss OS and other Android-x86 builds use an initrd with `SRC=/AndroidOS` that
finds `system.sfs`, the kernel and `data.img` inside a folder on an ext4 or
NTFS partition. AOPC is not an Android-x86 ramdisk. Its first-stage init reads
`fstab.aopc` from `ramdisk.img` and mounts GPT partitions on the boot disk:

```text
/dev/block/by-name/system    -> /system
/dev/block/by-name/vendor    -> /vendor
/dev/block/by-name/metadata  -> /metadata
/dev/block/by-name/userdata  -> /data
```

It finds the disk through `androidboot.boot_part_uuid=<PARTUUID>`: the GPT
PARTUUID of the partition holding the kernel. A single ext4 partition
containing extracted folders will not boot AOPC without a custom first-stage
initramfs that loop-mounts or bind-mounts those folders. This guide therefore
gives AOPC its real partition layout, but populates the filesystems with
`rsync` from the image so the contents remain inspectable and editable.

## Layout

The existing Windows/Linux GPT disk gets five new partitions. The ESP is left
in place and shared.

| Role | GPT partition name | Type | Size | Contents |
|---|---|---|---|---|
| Existing ESP | existing | `EF00` | existing | Windows and Linux boot files; optionally `/EFI/aopc/` |
| AOPC boot | `aopc-boot` | `8300` | 1024 MiB | ext4 with `bzImage`, `ramdisk.img`, `gpufw.img`, `grub.cfg` |
| System | `system` | `8300` | 6144 MiB | extracted image `system` partition |
| Vendor | `vendor` | `8300` | 2048 MiB | extracted image `vendor` partition |
| Metadata | `metadata` | `8300` | 64 MiB | fresh empty ext4 |
| Userdata | `userdata` | `8300` | at least 4096 MiB; 8192 MiB recommended | fresh empty ext4 |

Allow about 17 GiB of unallocated space for the default sizes. If your build's
image is bigger, read its layout with `sgdisk -p <image>` and size the new
partitions to match or exceed it.

Rules that matter:

- All AOPC partitions and the partition named by `androidboot.boot_part_uuid`
  must be on the **same physical disk**. Android init creates
  `/dev/block/by-name/*` only for partitions on the boot device.
- The partition names must be exactly `system`, `vendor`, `metadata` and
  `userdata`, lower-case. `aopc-boot` is only for GRUB and is ignored by Android.
- The system/vendor/metadata/userdata filesystems must be ext4.
- Use GPT, not MBR.
- Only one AOPC layout per disk: duplicate `system`/`vendor` GPT names would
  make `/dev/block/by-name` ambiguous. Keep multiple AOPC builds on separate
  disks, or update the same partitions. If another disk already has a partition
  named `system`, `vendor`, `metadata`, `userdata` or `aopc-boot`, the
  `/dev/disk/by-partlabel/...` commands below could select the wrong one; rename
  that partition or use its `/dev/disk/by-partuuid/...` path instead.
- Secure Boot must be off; the AOPC kernel and GRUB loader are not signed.
- Do not format or recreate the existing ESP. The Windows boot files under
  `/EFI/Microsoft/` must not be touched; only add `/EFI/aopc/` if you use
  Option B.

## Before changing anything

Back up important data, suspend or disable BitLocker, disable Windows Fast
Startup, and keep a Windows recovery drive or BitLocker recovery key available.
Partition changes must be done from a Linux live USB when the target disk holds
the running Linux root filesystem.

Check the disk layout and make a partition-table backup:

```bash
lsblk -o NAME,SIZE,FSTYPE,LABEL,PARTLABEL,PARTUUID,UUID,MOUNTPOINTS
sudo sgdisk -p /dev/nvme0n1
sudo sgdisk --backup=/root/aopc-gpt-backup.bin /dev/nvme0n1
sudo sfdisk -d /dev/nvme0n1 | sudo tee /root/aopc-disk-backup.sfdisk
```

Copy those backup files off the disk. Replace `/dev/nvme0n1` below with your
disk (for example `/dev/sda`).

Make enough unallocated space using GParted from a live USB or Windows Disk
Management. Do not delete the EFI, Microsoft Reserved, Windows, Recovery or
Linux partitions. Notes for shrinking:

- Windows: shrink the Windows partition from Windows Disk Management after
  disabling Fast Startup and suspending BitLocker, or from GParted.
- Linux: ext4 can be shrunk offline with `e2fsck` and `resize2fs` before
  shrinking the partition; XFS cannot be shrunk. LVM, LUKS and Btrfs require
  their own resize steps. When in doubt, move data or use a spare disk.

For the rest of the partitioning steps, unmount every partition on the disk.

## 1. Create the AOPC GPT partitions

From the live USB, with the target disk unmounted:

```bash
DISK=/dev/nvme0n1

# Next GPT partition number after the current highest.
P=$(sudo sgdisk -p "$DISK" | awk '/^ *[0-9]+ /{n=$1} END{print n+1}')

sudo sgdisk -n "${P}:0:+1024M" -t "${P}:8300" -c "${P}:aopc-boot" "$DISK"
P=$((P + 1))
sudo sgdisk -n "${P}:0:+6144M" -t "${P}:8300" -c "${P}:system" "$DISK"
P=$((P + 1))
sudo sgdisk -n "${P}:0:+2048M" -t "${P}:8300" -c "${P}:vendor" "$DISK"
P=$((P + 1))
sudo sgdisk -n "${P}:0:+64M"   -t "${P}:8300" -c "${P}:metadata" "$DISK"
P=$((P + 1))
sudo sgdisk -n "${P}:0:+8192M" -t "${P}:8300" -c "${P}:userdata" "$DISK"

sudo partprobe "$DISK"
sudo udevadm settle

ls -l /dev/disk/by-partlabel/aopc-boot \
      /dev/disk/by-partlabel/system \
      /dev/disk/by-partlabel/vendor \
      /dev/disk/by-partlabel/metadata \
      /dev/disk/by-partlabel/userdata
sudo sgdisk -v "$DISK"
```

If any command fails, stop and inspect `sudo sgdisk -p "$DISK"`; do not
continue with missing or misnamed partitions. `sgdisk -v` should say
`No problems found`.

## 2. Format the AOPC ext4 partitions

```bash
sudo mkfs.ext4 -F -L aopc-boot /dev/disk/by-partlabel/aopc-boot
sudo mkfs.ext4 -F -L system    /dev/disk/by-partlabel/system
sudo mkfs.ext4 -F -L vendor    /dev/disk/by-partlabel/vendor
sudo mkfs.ext4 -F -L metadata  /dev/disk/by-partlabel/metadata
sudo mkfs.ext4 -F -L userdata  /dev/disk/by-partlabel/userdata
```

`metadata` and `userdata` are fresh runtime filesystems. Do not copy the
image's `metadata`/`userdata` for a clean install; the built image's partitions
are empty anyway, and copying userdata between machines can carry stale
keystore state.

## 3. Extract an AOPC image into the new partitions

Use the release image directly, or uncompressed from the `.zst`:

```bash
# example for a release build; the checksum file is next to the .zst
(cd release && sha256sum -c AOPC-x86_64_30-12-2026.img.zst.sha256)
unzstd release/AOPC-x86_64_30-12-2026.img.zst
IMG=$PWD/release/AOPC-x86_64_30-12-2026.img
```

Attach the image and inspect its partitions. The AOPC image layout is always
`p1` ESP, `p2` system, `p3` vendor, `p4` metadata, `p5` userdata.

```bash
LOOP=$(sudo losetup --find --show --partscan "$IMG")
echo "$LOOP"
sudo lsblk -f "$LOOP"
```

Mount the source image's ESP, system and vendor read-only, and the new boot,
system and vendor partitions read-write:

```bash
sudo mkdir -p /mnt/aopc-img/{esp,system,vendor}
sudo mkdir -p /mnt/aopc-new/{boot,system,vendor}

sudo mount -o ro "${LOOP}p1" /mnt/aopc-img/esp
sudo mount -o ro "${LOOP}p2" /mnt/aopc-img/system
sudo mount -o ro "${LOOP}p3" /mnt/aopc-img/vendor

sudo mount /dev/disk/by-partlabel/aopc-boot /mnt/aopc-new/boot
sudo mount /dev/disk/by-partlabel/system    /mnt/aopc-new/system
sudo mount /dev/disk/by-partlabel/vendor    /mnt/aopc-new/vendor
```

Copy the filesystems with ownership, ACLs, xattrs and SELinux labels intact:

```bash
sudo rsync -aHAX --numeric-owner --delete /mnt/aopc-img/system/ /mnt/aopc-new/system/
sudo rsync -aHAX --numeric-owner --delete /mnt/aopc-img/vendor/ /mnt/aopc-new/vendor/
```

Copy the kernel, ramdisk and GPU firmware from the image's ESP into the root of
the ext4 boot partition:

```bash
sudo cp -a /mnt/aopc-img/esp/bzImage \
           /mnt/aopc-img/esp/ramdisk.img \
           /mnt/aopc-img/esp/gpufw.img \
           /mnt/aopc-new/boot/
```

If an older/custom AOPC image has no `gpufw.img`, omit it from the copy and
from the `initrd` lines below.

Read the boot partition's filesystem UUID and GPT PARTUUID. The UUID is for
GRUB's `search`; the PARTUUID goes into the kernel command line. Use
`aopc-boot` because that is where the kernel lives:

```bash
BOOT_FS_UUID=$(sudo blkid -s UUID -o value /dev/disk/by-partlabel/aopc-boot)
BOOT_PARTUUID=$(sudo blkid -s PARTUUID -o value /dev/disk/by-partlabel/aopc-boot)
printf 'filesystem UUID: %s\nPARTUUID: %s\n' "$BOOT_FS_UUID" "$BOOT_PARTUUID"
```

Create the GRUB menu on the ext4 boot partition:

```bash
sudo tee /mnt/aopc-new/boot/grub.cfg >/dev/null <<EOF
insmod part_gpt
insmod ext2
insmod search
insmod search_fs_uuid
insmod linux
search --no-floppy --fs-uuid --set=root ${BOOT_FS_UUID}
set timeout=10
set default=0

menuentry "AOPC (Default Vulkan)" --class aopc {
    echo "Starting AOPC ..."
    linux /bzImage root=/dev/ram0 rw androidboot.hardware=qcom androidboot.boot_part_uuid=${BOOT_PARTUUID} androidboot.serialno=R5CX70A1BCD androidboot.selinux=permissive androidboot.fstab_suffix=aopc loglevel=4
    initrd /ramdisk.img /gpufw.img
}

menuentry "AOPC (Default Vulkan, verbose)" --class aopc {
    echo "Starting AOPC (verbose) ..."
    linux /bzImage root=/dev/ram0 rw androidboot.hardware=qcom androidboot.boot_part_uuid=${BOOT_PARTUUID} androidboot.serialno=R5CX70A1BCD androidboot.selinux=permissive androidboot.fstab_suffix=aopc loglevel=7 printk.devkmsg=on androidboot.aopc_logs=1 earlycon=efifb console=tty0
    initrd /ramdisk.img /gpufw.img
}
EOF
```

The values are the same ones `tools/mkdisk.sh` writes into the image's
`grub.cfg`. The only change is that the kernel is now on the ext4 `aopc-boot`
partition, so `androidboot.boot_part_uuid` is that partition's PARTUUID rather
than the image ESP's fixed UUID. `androidboot.fstab_suffix=aopc` is required;
without it first-stage init finds no fstab and panics before Android starts.

The default entry is for the Default Vulkan path. If you need the image's
OpenGL or discrete-GPU entries, copy those entries from the generated
`out/disk/grub.cfg` (or the image's ESP `/grub.cfg`) and keep the same
`/bzImage`, `/ramdisk.img`, `/gpufw.img` paths and `BOOT_PARTUUID`. The extra
arguments are `androidboot.vulkan_hal=none androidboot.aopc_render_gpu=offload`
for OpenGL and `androidboot.aopc_render_gpu=offload` for the dGPU offload entry.

Check the result, then unmount and detach everything:

```bash
test -s /mnt/aopc-new/system/bin/init
test -s /mnt/aopc-new/system/build.prop
grep -n 'native.bridge' /mnt/aopc-new/system/build.prop
ls -lh /mnt/aopc-new/boot/
command -v grub-script-check >/dev/null && \
    grub-script-check /mnt/aopc-new/boot/grub.cfg || \
    grub2-script-check /mnt/aopc-new/boot/grub.cfg

sync
sudo umount /mnt/aopc-new/system /mnt/aopc-new/vendor /mnt/aopc-new/boot
sudo umount /mnt/aopc-img/esp /mnt/aopc-img/system /mnt/aopc-img/vendor
sudo losetup -d "$LOOP"
```

`/aopc-boot` now holds the boot files. The target `system` partition has the
AOPC filesystem root (`bin`, `etc`, `system`, `product`, etc.) exactly as the
image's `system.img` did, and `vendor` has the vendor root.

## 4. Add the GRUB2 boot entry

### Option A: Add to your existing Linux GRUB (recommended)

Boot into the installed Linux system. Add this entry to
`/etc/grub.d/40_custom`, keeping the existing `exec tail` line at the top:

```grub
menuentry 'AOPC (Android 17 x86_64)' --class aopc {
    insmod part_gpt
    insmod ext2
    insmod search
    insmod search_fs_uuid
    insmod configfile
    search --no-floppy --fs-uuid --set=root REPLACE_WITH_BOOT_FS_UUID
    configfile /grub.cfg
}
```

Get the value with:

```bash
sudo blkid -s UUID -o value /dev/disk/by-partlabel/aopc-boot
```

Make the file executable and regenerate the GRUB menu using your distro's
command:

```bash
sudo chmod +x /etc/grub.d/40_custom
# Debian/Ubuntu:
sudo update-grub
# Fedora/RHEL:
# sudo grub2-mkconfig -o /boot/grub2/grub.cfg
# Arch:
# sudo grub-mkconfig -o /boot/grub/grub.cfg
```

Then check that the generated GRUB configuration contains the AOPC entry and
still contains the Windows/Linux entries before rebooting. This method does not
overwrite the Windows boot files on the ESP. If the firmware currently boots
Windows directly instead of through Linux's GRUB, either select the Linux GRUB
entry from the firmware boot menu or use Option B for a direct AOPC entry.

The existing Windows entry should remain in the menu; if it is missing, add a
chainload entry with the ESP's filesystem UUID:

```grub
menuentry 'Windows' --class windows {
    insmod part_gpt
    insmod fat
    insmod search
    insmod search_fs_uuid
    insmod chain
    search --no-floppy --fs-uuid --set=root REPLACE_WITH_ESP_FS_UUID
    chainloader /EFI/Microsoft/Boot/bootmgfw.efi
}
```

### Option B: Add a dedicated UEFI boot entry

This creates `/EFI/aopc/BOOTX64.EFI` on the shared ESP and registers a
firmware entry named `AOPC`. It does not replace
`/EFI/BOOT/BOOTX64.EFI`, `/EFI/Microsoft/` or Linux's own EFI files.

Run from Linux with the ESP mounted. Set `ESP` to the real mountpoint (usually
`/boot/efi`; some distros mount it at `/efi` or `/boot`):

```bash
ESP=/boot/efi
# This must show a vfat mount on the ESP. If it does not, fix ESP first.
findmnt -no SOURCE,FSTYPE "$ESP"

BOOT_FS_UUID=$(sudo blkid -s UUID -o value /dev/disk/by-partlabel/aopc-boot)

sudo tee /tmp/aopc-grub-embed.cfg >/dev/null <<EOF
search --no-floppy --fs-uuid --set=root ${BOOT_FS_UUID}
configfile (\$root)/grub.cfg
EOF

sudo mkdir -p "$ESP/EFI/aopc"
sudo grub-mkstandalone -O x86_64-efi \
    -o "$ESP/EFI/aopc/BOOTX64.EFI" \
    --modules="part_gpt ext2 normal search search_fs_uuid configfile linux echo gzio" \
    --fonts= --themes= --locales= \
    "boot/grub/grub.cfg=/tmp/aopc-grub-embed.cfg"
```

If your distro calls the command `grub2-mkstandalone`, use that name. If it
cannot find modules, add `-d /usr/lib/grub/x86_64-efi` (or use the tree's
built loader tools: `./out/grub/bin/grub-mkstandalone
--grub-mkimage=./out/grub/bin/grub-mkimage -d ./out/grub/modules`). Register
the firmware entry:

```bash
ESP_SRC=$(findmnt -no SOURCE "$ESP")
ESP_DISK=/dev/$(lsblk -no PKNAME "$ESP_SRC" | head -1)
ESP_NUM=$(cat "/sys/class/block/$(basename "$ESP_SRC")/partition")

sudo efibootmgr --create \
    --disk "$ESP_DISK" --part "$ESP_NUM" \
    --label "AOPC" --loader '\EFI\aopc\BOOTX64.EFI'
efibootmgr -v
```

Use the firmware boot menu (often F12/F11/F8) to choose `AOPC` or Linux. If
`efibootmgr` refuses because the firmware is not in UEFI mode, reboot in UEFI
mode with Secure Boot off. With Option B the Linux GRUB entry is untouched
unless you also choose Option A.

## First boot and checks

1. Reboot and pick the AOPC entry. Start with the verbose entry if anything
   fails.
2. The screen should show the AOPC boot menu/text and then Android's boot
   animation. First boot is slower because the image's first-boot setup runs.
3. On the running system, verify the bridge identity matches the image you
   extracted (the Digitalis build shows `libberberis_arm64.so`; older builds may
   show another bridge). On this port ADB is over TCP on port 33445, so connect
   to the PC's address first (see `docs/11-image-installer.md`):

   ```bash
   adb connect <pc-ip>:33445
   adb shell getprop ro.dalvik.vm.native.bridge
   adb shell getprop ro.boot.fstab_suffix
   adb shell cat /proc/cmdline
   ```

4. If it does not boot, use the failures below before trying random GRUB
   arguments.

## Troubleshooting

### `First stage mount skipped` or a kernel panic before Android starts

The kernel never found the fstab. Check every `linux` line has:

- `androidboot.fstab_suffix=aopc`
- `androidboot.hardware=qcom`
- `androidboot.boot_part_uuid=<PARTUUID of aopc-boot>`
- `root=/dev/ram0 rw`

Also check `/dev/block/by-name/system` would have a partition to resolve: GPT
names must be exact, and all AOPC partitions must be on the same disk as
`aopc-boot`.

### `/dev/block/by-name/system` is missing

Android creates by-name links only for partitions on the boot device, and the
boot device is found from `androidboot.boot_part_uuid`. Confirm:

```bash
sudo blkid -s PARTUUID -o value /dev/disk/by-partlabel/aopc-boot
```

That printed value must be the one in the GRUB `linux` line. Also confirm GPT
(not MBR) and that `sgdisk -p "$DISK"` shows the partition names without typos.

### Boot reaches an error about `execv("/system/bin/init")` or missing files

The `system` or `vendor` extraction is incomplete or went into the wrong
folder. Mount the target partitions from Linux and check that
`/mnt/aopc-new/system/bin/init` and `/mnt/aopc-new/system/build.prop` exist, and
that the copy used a trailing slash on both rsync paths.

### Stuck at boot animation or `system_server` crash-looping

Reformat `metadata` and retry; `metadata` must be a writable ext4 mount for
aconfig. If you copied a userdata partition from another machine, start with a
fresh `mkfs.ext4` on `userdata` as shown above. Also re-copy `system` and
`vendor` with `-aHAX --numeric-owner` so ownership and xattrs are preserved.

### Windows entry disappears from GRUB

Do not reinstall or wipe the ESP. Add the Windows chainload entry shown in
Option A using the ESP's filesystem UUID, or check `os-prober`/the distro's
`GRUB_DISABLE_OS_PROBER` setting. Keep the Windows recovery drive available.

### Secure Boot error

Turn Secure Boot off. Signing GRUB, the kernel and modules with a locally
enrolled key is possible but outside this guide.

## Updating or removing AOPC

To update to another AOPC image later, do it from Linux while AOPC is not
running:

```bash
# attach the new image as $LOOP again, mount its p1/p2/p3 read-only,
# and mount the AOPC partitions read-write
sudo rsync -aHAX --numeric-owner --delete /mnt/aopc-img/system/ /mnt/aopc-new/system/
sudo rsync -aHAX --numeric-owner --delete /mnt/aopc-img/vendor/ /mnt/aopc-new/vendor/
sudo cp -a /mnt/aopc-img/esp/bzImage /mnt/aopc-img/esp/ramdisk.img \
           /mnt/aopc-img/esp/gpufw.img /mnt/aopc-new/boot/
```

`userdata` is preserved. Keep your custom `grub.cfg` unless the new image's
kernel/initrd paths or arguments changed. If you reformat `aopc-boot`, update
the filesystem UUID in GRUB's `search` line (and in `/tmp/aopc-grub-embed.cfg`
before rebuilding the Option B loader) and update `androidboot.boot_part_uuid`
if the `aopc-boot` GPT PARTUUID changed. Never mount AOPC's userdata
read-write from another OS while AOPC is running.

To remove AOPC, remove the `40_custom` entry (or the `AOPC` efibootmgr entry and
`/EFI/aopc/`), regenerate GRUB or run `efibootmgr -b <BOOTNUM> -B`, then delete
the five GPT partitions with `sgdisk -d <N>` after confirming their numbers with
`sgdisk -p "$DISK"`. Do not touch the ESP until you have verified Windows and
Linux still boot.
