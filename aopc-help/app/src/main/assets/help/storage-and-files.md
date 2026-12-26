## How the disk is laid out

The disk is a plain GPT disk with five partitions, and each one is found by name rather than by a device path:

- **esp** — a FAT32 partition of 1024 MiB holding GRUB, the kernel, the ramdisk and the GPU firmware.
- **system** — ext4, 6 GiB, holding the system image.
- **vendor** — ext4, 2 GiB, holding the vendor image.
- **metadata** — ext4, 64 MiB, holding the configuration flags and the runtime component data.
- **userdata** — the rest of the disk, holding everything that changes.

The product and system-ext partitions are folded into `/system`, and there is no verified boot and no A/B slot. The image the port builds is 16976 MiB by default.

## Where your files live

Three places, and they behave differently:

- **Shared storage** is at `/storage/emulated/0`. It is what the Files app shows you, and what a game writes its own files into — a game's cache and logs, for instance, live under a folder of its own there.
- **An app's private data** is under `/data/data/`, in a directory named after its package. Only the app itself can read it.
- **The files you will want to keep** are the ones in the shared storage.

**Material Files** is the file manager, and it comes with the system.

One behaviour is worth knowing because it surprises people: **clearing an app's data removes its private data directory and leaves the shared-storage folder alone**. A game's own log files survive a clear, which is how a stale reading can be mistaken for a fresh one.

## From the terminal

The shared storage is yours, and the terminal is the quickest way to see what is on
it and how much room is left:

```
ls -la /storage/emulated/0
du -sh /storage/emulated/0/aopc
df -h
```

`df -h` is the one to read first when something refuses to install: a full data
partition is not a slow device, it is a broken one, and the package manager cannot
stage anything until there is room.

A copy you want to keep belongs on your own machine, and the terminal is how you
move it:

```
cp /storage/emulated/0/aopc/file.json /sdcard/
```

## Copying files in and out

The port is reached over **adb**, and that is the way to move a file between it and another machine:

```sh
adb pull /storage/emulated/0/aopc /tmp/aopc
adb push file.apk /storage/local/tmp/
```

**A USB stick plugged into the port is read-only.** The storage layer mounts every volume that is not on the disk the machine booted from read-only, so a stick stays browsable but nothing can be written to it. A copy you want to keep belongs on your own machine.

## What a reset removes

A reset means erasing the **data partition**. The port's own tooling does it from the build host:

```sh
./build.sh usb /dev/sdX --wipe-data
```

Everything on the device is replaced and the data partition comes up empty. That removes:

- every app you installed, and every app's data and settings
- your files in the shared storage
- your Wi-Fi and developer settings
- every root grant you gave

What comes back is the set of preloaded apps, because their markers live on the data partition too, so a wipe reinstalls them. **Root grants do not come back**: each app has to be granted root again, one tap per app.

The same command without `--wipe-data` is the opposite: it rewrites the system, vendor and boot partitions in place and **leaves your data alone**, so your installed apps, your Wi-Fi and your developer options survive the write.

## The rule that keeps biting

**Never mount the port's data partition on another machine while the port is running, and never leave the disk attached to that machine while the port boots.**

The reason is the keystore. Your keys are stored in blobs on the data partition, and those blobs are written by the key service in the kernel, not by the daemon that manages them — so when the blob is torn, nothing running on the device can repair it. Two readers and writers on the same file tear it.

The failure looks like this: the port comes up to the "Tablet is starting..." screen and never leaves it, the clock is showing and the machine still answers on adb, and the boot log repeats `Invalid key blob (internal Keystore code: -33)` and `Failed to decrypt blob`. The early tell is a count — a healthy boot has **zero** "read barrier state mismatch" errors and zero zygote aborts, and the failing one had seven and five or more.

The trap is that **you do not have to do anything** for this to happen. When the disk is attached to the other machine, the desktop mounts the data partition read-write by itself and the file manager holds the mount open. Nothing is typed and nothing looks wrong, and the port is booting the same partition at the same time.

The repair is done with the port powered off and the disk detached: a script on the build host resets the keystore's synthetic password, and it refuses to run while the partition is mounted. It keeps its backups on the build host. A second script, `tools/port-disk-hotswap.sh`, exists to make the mistake impossible — its `attach` refuses while the port is answering, its `release` unmounts every partition of the disk including the one the desktop mounted by itself, and its `check` gives you a go/no-go answer and changes nothing.

> Pulling the disk out of a running port panics the kernel. Move it with the script, not by hand.
