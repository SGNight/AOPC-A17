## What happens when you switch the PC on

Your firmware hands over to a boot menu, the boot menu loads the kernel, and the kernel starts Android. There is no Windows boot manager in the way, and no separate installation wizard to step through.

## The boot menu

The menu is a full-screen 1080p theme — wave, window, right, dark — with the AOPC robot as its icon. It has **seven entries**, all of them AOPC:

1. The default entry, which is the quiet one.
2. A verbose entry that prints far more of what the kernel is doing.
3. An entry that boots with the mitigations off.
4. Two A/B GPU entries.
5. An entry for NVIDIA graphics and an entry for AMD graphics.

The menu waits **20 seconds** and then boots the default entry. After you pick an entry, the first thing on the screen is the line `Starting Android x86_64 ...`.

## The kernel, init and the framework

After the menu: the kernel and its ramdisk, then Android's init. The first stage of init mounts `/system` and `/vendor`. Then init picks the graphics driver — it blocks early-init while it does that — and the zygote starts, the system server starts, and the system announces that it has booted. The audio setup and the app preloader start at that point.

Two things that look wrong and are not:

- On a userdebug build the **physical console shows a `console:/ $` shell prompt**. That is expected on this port and is not a failed boot.
- There is **no serial console**. The 8250 driver is not built, so there is no `ttyS0` to plug a cable into. The debugging channel is the network and `adb`.

## The desktop

AOSP Launcher3 is the HOME layer: it owns the wallpaper and the icons on it. The AOPC UI draws the desktop shell on top of that — the taskbar along the bottom edge, the app drawer, and the panels. See the desktop article for what each of them does.

## How long it takes

About **3.5 minutes** from power-on to the launcher on the tested Intel machines (Meteor Lake, Alder Lake, Kaby Lake R). The 20-second menu wait is on top of that.

If the machine sits on "Tablet is starting..." and never reaches the desktop, that is not a slow boot. Two faults put the system there, and the log tells them apart. A **keystore** fault says `Invalid key blob (internal Keystore code: -33)`; its repair is the script `tools/reset-lock-key.sh`, which must be run with the disk unmounted and never while the system is running. A **framework** fault says `FATAL EXCEPTION IN SYSTEM PROCESS` over and over, with the cause named above it — that is a different repair, and the troubleshooting page has it.

## The first boot

- **There is no lock-screen credential on a fresh install.** The framework keeps the user's keys behind a synthetic password, so the lock screen shows the clock and your notifications and there is nothing to type.
- **On a fresh image the Google setup wizard can appear on top of the first boot.** Dismiss it; the launcher is underneath.
- **Eight apps are installed for you** once the system reports that it has booted: the KernelSU manager, Material Files, Termux, Aurora Store, F-Droid, LibreTube, DuckDuckGo and mpv. They are ordinary user apps — you can uninstall any of them, and an uninstall stays until the data partition is wiped. DuckDuckGo is the default browser.
- **The dock starts with three factory defaults** — browser, terminal and store. The taskbar settings panel has a "Restore the default dock apps" button that puts them back at the front of the dock if you empty it.

## What to do first

1. **Set the screen.** Brightness lives in the Action Center, at the bottom of the panel, under the quick-settings tiles. The sound button in the taskbar opens the volume panel.
2. **Pin what you use.** Open the drawer with the Start button (or the Win key), long-press a tile to pin it, and long-press a pinned icon and move it to reorder.
3. **Grant root where you want it.** The KernelSU manager is already installed, but root is granted per app, one tap per app, and the grants survive a reboot — they do not survive a wipe of the data partition.
4. **Give the first boot a minute.** The preloaded apps install in the background after the desktop appears, and the Termux prefix is seeded after that.

## Getting the image onto a stick

```sh
./build.sh usb /dev/sdX
```

Add `--wipe-data` to erase the stick's data partition first, and `--dry-run` to see what the command would do. Then boot the PC from the stick.

Two things to know about the machine that boots it: **Secure Boot has to be off**, and the image carries **no "Install" entry** in the boot menu — the installer inside the image refuses to run unless a boot flag is set by hand, so you always boot into the running system on the disk.
