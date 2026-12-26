# 37. The kernel's own name

**The port's kernel names itself everywhere a kernel names itself, and every
one of those answers was the port's own.** The kernel's version string says
`7.3.11-android17-9-00042-GSM.gc2a9c6a6d4b9-abi64`, and the parts of it that are
not a phone's are the give-away: the kernel version (7.3.11 — no phone ships
it), the build number, the git hash, and the **`abi64` suffix, which is the
Android emulator's kernel suffix**.

## Where it was

| where | what the app read |
|---|---|
| `/proc/sys/kernel/osrelease` | the port's own kernel string |
| `/proc/sys/kernel/version` | the same string, and the **build host's** name |
| `uname -r` | the port's own kernel string |
| `uname -m` | **x86_64** |
| `/proc/sys/kernel/arch` | **x86_64** |
| the `os.version` property | the port's own kernel string |

## What the port answers now

A phone's answers are its own kernel's name, in the shape Android builds them:
a release like `6.6.75-android17-11-00034-g8f3c1d9a2b-ab12345678` and the
machine `aarch64`. The port answers with those, **to the port's own apps
only** — the packages on the identity list — and with the port's own truth to
everything else.

Two command line parameters:

    aopc_release=6.6.75-android17-11-00034-g8f3c1d9a2b-ab12345678
    aopc_fake_uname

The second one is the port's own knob, and it was **inert** until now. It
came in with the kernel patch `0005`, which the series no longer carries --
that patch's code was deleted again by `0021`, so it was dead weight -- and
the knob lives in `kernel/aopc_release.c` now, with `0021`: one place owns
the port's answers for the kernel's name.

## Why the apps only

The rule is the port's own — the path policy's armed set, the same list the
meminfo body and the cpuinfo redirect use — and it is the only safe one:

* **every app on the port would break.** The framework, ART, the WebView and
  the translator itself read the machine and the release, and an answer that
  says `aarch64` to all of them is the OS breaking itself.
* **the port's own tools have to keep the port's own truth**: the answer has
  to stay readable to the person who is debugging it. `adb shell uname -r`
  still answers the port's own string.

The **guest** is covered by that rule: the translator runs *inside* the game's
own process, so the guest's reads carry the game's name and the game's uid,
and the guest is armed with the game.

## The rest of the answers

* **`/proc/sys/kernel/version` is root only** (0400). It is the same content
  as `/proc/version`, which patch 0018 made root only: the build host's name
  — the machine the kernel was compiled on — and the port's own kernel string.
  A phone denies `/proc/version` to apps (AOSP's SELinux has a neverallow for
  `proc_version`).
* **The `os.version` property** is the identity table's answer
  (`identity.env`), and `ro.kernel.version` is its major.minor. The two have
  to agree with each other: the table said `5.10` (the capture of the tablet
  on Android 13) while the port claims Android 17, so it is `6.6` now.

## Measured on the port

The port's own instrument (the leak census) reads the files from the app's
side and from the guest's side:

    port files: 2 leak(s)          (was 15 before this round, 3 yesterday)
    /proc/sys/kernel/osrelease guest=6.6.75-android17-11-00034-g8f3c1d9a2b-ab12345678  clean
    /proc/sys/kernel/version   guest=(the guest cannot read it) clean
    /proc/sys/kernel/arch      guest=aarch64  clean
    port name: 0 leak(s)
    uname.release 6.6.75-android17-11-00034-g8f3c1d9a2b-ab12345678 clean
    uname.machine aarch64 clean
    props: 37 accepted, 0 rejected, of 37 asked
    verdict: THE IDENTITY IS WORKING

The two file leaks that are left are the `/proc/mounts` ones — **host only**,
the translator's own mount and the port's own mounts.

## The one that is left

**`System.getProperty("os.version")` still answers the port's own string.**
The JVM fills `os.name`, `os.arch` and `os.version` from `uname()` **when the
VM starts**, and the VM starts in the **zygote** — which is not one of the
port's own apps, so it gets the port's truth and every app inherits it. The
same wall the port already knows as the zygote's: `android.os.Build` is
filled in by the zygote too, and the port answers that one in the framework
(patch 0050), not in the table. The **native** answer — the one a game's own
arm64 code reads, `__system_property_get("os.version")` — is the table's,
and it is the phone's ✓.

## The parameters

They are off unless the command line says so, and the command line is out of
the app's reach: `/proc/cmdline` is root only (patch 0018) and the kernel log
is `dmesg_restrict=1`. `tools/mkdisk.sh` puts both on every GRUB entry.
