# 37: The kernel's own name

AOPC's kernel named itself everywhere a kernel exposes its identity, and every one of those answers exposed the PC. The kernel version string was `7.3.11-android17-9-00042-GSM.gc2a9c6a6d4b9-abi64`. The parts that do not match a phone are the kernel version (7.3.11, which no phone ships), the build number, the git hash, and the `abi64` suffix, which is the Android emulator's kernel suffix.

## Where the identity leaked

| location | what an app read |
|---|---|
| `/proc/sys/kernel/osrelease` | AOPC's kernel string |
| `/proc/sys/kernel/version` | the same string plus the build machine's name |
| `uname -r` | AOPC's kernel string |
| `uname -m` | `x86_64` |
| `/proc/sys/kernel/arch` | `x86_64` |
| `os.version` property | AOPC's kernel string |

## Current answers

A phone-like answer uses the shape Android builds: a release such as `6.6.75-android17-11-00034-g8f3c1d9a2b-ab12345678` and the machine `aarch64`. AOPC returns those values only to AOPC's own apps, the packages on the identity list, and returns the real values to everything else.

Two kernel command-line parameters control this:

    aopc_release=6.6.75-android17-11-00034-g8f3c1d9a2b-ab12345678
    aopc_fake_uname

The second parameter was inert until now. It came with kernel patch 0005, which the series no longer carries because patch 0021 deleted that code as dead weight. The knob now lives in `kernel/aopc_release.c` with patch 0021, so one place owns all the kernel-name answers.

## Why only apps see the fake values

The rule uses AOPC's path-policy armed set, the same list used by the meminfo body and CPU info redirect. It is the only safe scope:

- Answering every process would break the system. The framework, ART, WebView and the translator itself read the machine and release, and answering `aarch64` to all of them breaks the OS.
- AOPC's own tools must keep the real values so debugging remains possible. `adb shell uname -r` still returns AOPC's kernel string.

The guest process is covered by the same rule: the translator runs inside the game's process, so the guest's reads carry the game's name and uid, and the guest is armed with the game.

## Other kernel identity files

- `/proc/sys/kernel/version` is root-only (0400), matching `/proc/version`, which patch 0018 made root-only. Both expose the build machine's name and AOPC's kernel string. A phone denies `/proc/version` to apps; AOSP's SELinux policy has a neverallow for `proc_version`.
- The `os.version` property comes from the identity table (`identity.env`), and `ro.kernel.version` is its major.minor. They must agree. The table said `5.10` from a tablet capture on Android 13 while AOPC claims Android 17, so it is `6.6` now.

## Measurement

AOPC's leak census reads the files from the app side and from the guest side:

    port files: 2 leak(s)          (was 15 before this round, 3 yesterday)
    /proc/sys/kernel/osrelease guest=6.6.75-android17-11-00034-g8f3c1d9a2b-ab12345678  clean
    /proc/sys/kernel/version   guest=(the guest cannot read it) clean
    /proc/sys/kernel/arch      guest=aarch64  clean
    port name: 0 leak(s)
    uname.release 6.6.75-android17-11-00034-g8f3c1d9a2b-ab12345678 clean
    uname.machine aarch64 clean
    props: 37 accepted, 0 rejected, of 37 asked
    verdict: THE IDENTITY IS WORKING

The two remaining file leaks are PC-side `/proc/mounts` entries: the translator's mount and AOPC's mounts.

## What is still exposed

`System.getProperty("os.version")` still returns AOPC's kernel string. The JVM fills `os.name`, `os.arch` and `os.version` from `uname()` when the VM starts, and the VM starts in the zygote, which is not one of AOPC's apps, so it gets the real values and every app inherits them. This is the same zygote limitation as `android.os.Build`, which AOPC answers in the framework (patch 0050) rather than in the identity table. The native answer, `__system_property_get("os.version")` read by a game's arm64 code, comes from the table and is phone-shaped.

## Parameters

The parameters are off unless present on the kernel command line, and the command line is out of an app's reach: `/proc/cmdline` is root-only (patch 0018) and the kernel log has `dmesg_restrict=1`. `tools/mkdisk.sh` adds both parameters to every GRUB entry.
