## How the system is updated

There is **no over-the-air update**. An update is a new image, built and written to the disk.

```sh
./build.sh image                 # build the image
./build.sh usb /dev/sdX          # write it to a stick, keeping your data
./build.sh usb /dev/sdX --wipe-data   # write it, and start the data partition empty
```

The default write rewrites the boot, system and vendor partitions in place and **leaves the data partition alone**. Your installed apps, your files, your Wi-Fi settings and your developer options all survive it. Adding `--wipe-data` replaces everything, and the data partition comes up empty.

Two things follow from that layout. The partitions are found by name, so the machine's own partition table stays as it is. And the boot partition's identity has to match, because the new boot menu's configuration names that partition by its identifier — a write is refused if it does not match, rather than guessed at.

An installer inside the image can copy a running system onto an internal disk, but it is **dormant**: it refuses to run unless a boot flag is set by hand, and the image writes no menu entry that sets it. So you always boot into the running system on the disk.

Over-the-air update is on the list of things not yet built. It depends on verified boot, verified partitions, A/B slots and a recovery partition, and each of those is real work on a PC.

## Where the port stands

The last full revision of the roadmap is dated **2026-10-25**, so read the phases against that date:

- Phases 0 to 5 are done: the tree, the kernel, the device target, the boot to a desktop, and the Intel GPU.
- Phase 6 — one image for every desktop GPU — is **built but not verified on AMD and NVIDIA hardware**.
- Phase 7 — the hardware layer — is **partial**: audio and wireless firmware are in flight, and the system still runs with **permissive** security.
- Phase 8 — verified boot, A/B, over-the-air update, the compatibility tests — has **not started**.

Since then the port has moved: the kernel is 7.3.11 and boots, the image was rebuilt and written to the port's disk in December 2026, and the identity layer that used to be a root module moved into the port's own source.

Two pieces of the December work are worth naming, because both change what a game sees. The kernel now tells the **armed apps** a phone's release string and machine, while the port's own tools keep the port's truth — the two answers are deliberately different. And an armed app reads the **tablet's** memory, 12288 MB, never more than the machine really has.

The platform is called **AOPC**. The name comes out of the tree's release config and cannot be changed on a running machine — it is baked into the image, and it lands in the version every runtime component declares. The name is not a setting you can change in the Settings app.

## The honest list of gaps

- **The wired network firmware is missing from the running image.** The blob is pinned in the kernel configuration now, but the kernel and the image have not been rebuilt since, so a machine running the current image has a wired driver without energy-efficient ethernet, ASPM or green ethernet.
- **The boot-time service that used to fail now works.** It wanted a file the system had, but it ran before the component holding its dynamic linker was mounted, so it failed on every boot. The port's own service runs at a later stage of the boot instead, and on the current image it starts and does its work — the kernel log records the GPU it chose.
- **Two permissions need a manual grant in Settings** — usage access and writing system settings. They cannot be handed over by a defaults file, so they are asked for each time.
- **Root grants persist per install.** They are lost when the data partition is wiped and each app has to be granted root again.
- **SELinux is permissive.** Turning it on is the gate on the rest of the hardware work being real.
- **The audio HAL is not wired**, the Bluetooth radio needs its firmware half, the camera is external only, and power, battery, lid and suspend-resume have not been tested.
- **The port's own identity module is retired.** The identity now lives in the port's source rather than in a module you install.

## What happens next

The order the roadmap sets out:

1. Flash the current image and re-run the hardware checks. Until that happens, every claim newer than the last flash is unverified.
2. Measure the cold start of a translated app and find out why a translated title reports a five-second wait when the leash on those apps is ten minutes.
3. Boot the image on the AMD and NVIDIA machines to close the graphics phase.
4. Audio and Bluetooth, then enforcing security.
5. Only then the hardening phase: verified boot, dynamic partitions, A/B, over-the-air update and the compatibility tests.

One thing sits outside that list. The most recent framework work was pushed onto the running port as files rather than as an image, because a full rebuild was cancelled in favour of a partial one. **The next full `build.sh android` has to run before the next `build.sh image`**, so that work is on the port but is not yet in an image.
