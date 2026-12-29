# 38: The UID is a name a packer cannot change

AOPC's process arming key was the process name, and Clash of Clans's packer renames its process. The game left AOPC's arming and saw the PC. The fix is the UID: it is assigned at install time and cannot be changed by the process that owns it.

## The rename

Measured on AOPC by polling a fresh process's `/proc/<pid>/comm` and `/proc/<pid>/cmdline` every 20 ms:

| ms | comm | cmdline |
|---|---|---|
| 0 | `ll.clashofclans` | `com.supercell.clashofclans` |
| 6 | `com.android.nfc` | `com.android.nfc` |
| 8 | gone | gone |

The packer rewrites both `argv[0]` and `comm` about 0.12 s into the process's life. The game's load-time check runs at about 2 s, so the rename is in place before anything the game measures. Across runs the name was `com.android.nfc`, `m.android.phone` and `ndroid.settings`: the packer takes the name of a system package.

Brawl Stars does not rename itself (measured for 8 s, name unchanged), so this behaviour comes from the ijiami packer. The payload is `assets/khbieklakjmh.dat` (529 137 bytes), and the Java side is obfuscated (`xgzdheklz.G` → `System.loadLibrary("supercell_clashofclans")`).

## Effect of the rename

AOPC's path policy matched a process by name (patch 0010). The renamed game was not armed and saw the PC. AOPC's probe (`tools/aopc-path-probe.c`), the same binary one second apart:

| probe name | `/sys/bus/virtio` | `/data/aopc` | `MemTotal` |
|---|---|---|---|
| `com.supercell.clashofclans` | absent | absent | **12 582 912 kB** (tablet) |
| `com.android.nfc` | present | present | **16 037 716 kB** (PC) |

With the PC's numbers came the PC's kernel identity: `uname.release` was `7.3.11-android17-9-00042-GSM.gc2a9c6a6d4b9-abi64`, `machine=x86_64`, and `/proc/sys/kernel/osrelease` was the same. Under the package name the answers were the phone's: `6.6.75-android17-11-00034-g8f3c1d9a2b-ab12345678` and `aarch64`.

## Matching by UID or name

`patches/linux/0022` makes the rule carry the package's UID as well as its name, and the kernel matches a process by UID or name:

- The UID is assigned at install time, does not change during the process's life, and cannot be changed by the process because that requires privileges. A packer renaming itself does not touch it.
- The UID comes from the publisher, not the kernel. The rule names the package, its UID and the path (`<package> <uid> <path>`), and AOPC's control daemon resolves the UID of every package on the app list from the package manager's list and writes it into the rule. The kernel takes the given UID.
- The fast path is a compact list of UIDs (at most 64) beside the table, published with a release store. The check compares the current task's UID first and does not read the command line at all for a UID-armed process.
- The list is rebuilt on every write: armed UIDs are exactly the ones the publisher named, and a UID that leaves the table stops being armed.
- The daemon republishes the policy when the package manager's list changes (`android_17/device/aopc/aopc/aopc_control.c`), so a reinstalled game with a new UID is picked up without a reboot. It reads the knob back afterwards and compares the kernel's armed UIDs with the ones it published.

## Where the UID comes from

The first version took the UID from two places, both wrong.

**The kernel read the package manager's list.** `/data/system/packages.list` (`<package> <uid> ...`) is the package manager's file, and its format is not stable. `Settings.java` says "DO NOT MODIFY THIS FORMAT UNLESS YOU CAN ALSO MODIFY ITS USERS FROM NATIVE CODE" and names one reader, `system/core/libpackagelistparser`. The kernel was a second, undocumented reader, and it worked only because AOPC runs SELinux permissive: the file is 0600 root, and the kernel opened it for every user.

**The kernel learned the UID from the first process using the name.** A rule whose package had no UID yet was given the UID of any process answering to that name. AOPC's own probe does exactly that, because it answers to a game's name to measure what the game sees. The UID list only grew, so a wrong binding stayed for the rest of the boot.

Measured on AOPC on 2026-12-12, the armed UID list was:

    # uid 10143 10071 10124 10131 10142 10140 10129 10144 10089 10115

UID **10089** (`com.android.launcher3`) and **10115** (`com.android.cts.priv.ctsshim`) were on no rule and no package of the app list; they could only have arrived through learning.

The UID now comes from the publisher (`patches/linux/0026`):

- The daemon reads the package manager's list in userspace, where a failure can be reported, and publishes the UID with the rule.
- The kernel takes the given UID and does not learn. A process answering to a package's name cannot acquire the rule.
- The kernel's fast-path list is rebuilt on every write (`patches/linux/0027`), so the armed set is the publisher's set, not the union of every set ever published.
- The daemon reads the knob back (`/proc/aopc/policy`) after every publish, compares the kernel's armed UIDs with the published ones, and reports any difference. A game that is not covered must not be silently uncovered.

A rule without a UID, the old `<package> <path>`, is still accepted and matched by name alone. The offline test (`tools/test-control-daemon.sh`) uses a fake kernel for the knob, so both agreement and disagreement are tested.

## Measurements on AOPC (2026-12-13)

AOPC ran the new kernel (build **#97**) and the new daemon; the following were measured.

**The daemon verifies agreement.** It publishes the table, reads the knob back and compares:

    published the path policy: 405 rules, 8 armed uid(s), and the kernel agrees

**The armed set matches the publisher.** `/proc/aopc/policy` returns:

    # uid 10143 10071 10124 10131 10142 10140 10129 10144

These are exactly the app list's UIDs, with nothing missing and nothing that belongs to no package. Three packages on the list are not in the package manager's list at all (`com.critical.strike2`, `com.edkongames.mobs`, `com.supercell.brawlstars`), so their rules are matched by name alone, and the daemon reports that instead of matching silently.

**The set is rebuilt, not only grown.** Adding `com.android.cts.priv.ctsshim` (UID 10115) to the app list added 10115 to the armed set; removing it took 10115 out.

**Learning is gone.** The probe answering to a game's name under a foreign UID, the arrangement that added the launcher's 10089 and the test shim's 10115 on 2026-12-12, now changes nothing. That is the direct regression test; the absence of 10089 and 10115 from the line above is not proof, because those processes were not running at the time.

`tools/check-kernel-fixes.sh --uid` runs all four checks on AOPC and reports them.

## Unchanged behaviour

- The property half was already rename-proof: the zygote arms the fork once (`aopc_identity_arm`), before the app's first instruction.
- `/proc/sys/kernel/version` remains root-only, and the fake release and fake machine remain limited to armed apps. Faking them for every app would break AOPC's own tools.
- The crash is not fixed by this. The game still dies at about 2 s with `SIGSEGV` at `0xdead241f` inside its own `JNI_OnLoad`, and the second candidate cause is missing ijiami runtime libraries: the game asks for `libijm_linker.so`, `libmsaoaidsec.so`, `libcompatible.so` and `libunity.so`, and none is in the install (`docs/codm/README.md` §3.7, `tools/games/check-apk-set.py`).

## Bug in the first build of the patch

Kernel **#91** armed every root process. The rule's `uid` field was never initialized in the parser: every rule carried stack garbage (0), the resolver only fills rules marked `UNKNOWN` so it filled none, and UID 0 entered the fast-path list. Measured on AOPC:

```
$ su 0 sh -c 'ls -d /data/aopc'
ls: /data/aopc: Invalid argument          # the hidden path's stub
$ su 0 sh -c 'grep MemTotal /proc/meminfo'
MemTotal:       12582912 kB              # the tablet's, not the PC's
```

AOPC's `su` takes a UID and a command, not a flag. `su -c id` answers `su: invalid uid/gid '-c'` (measured), while `su 0 sh -c '…'` works. AOPC's own daemon was therefore armed. The fix is one line in the parser, initializing the rule's UID to `UNKNOWN`; the A/B below shows the result.

## Measured A/B

Kernel **#93** at 192.168.31.182. AOPC's probe (`tools/aopc-path-probe.c`) run as root with `--uid`:

| probe name | UID | `/sys/bus/virtio` | `/data/aopc` | `MemTotal` |
|---|---|---|---|---|
| `com.supercell.clashofclans` | 10144 | absent | absent | **12 582 912 kB** (tablet) |
| `com.android.nfc` (renamed game) | 10144 | absent | absent | **12 582 912 kB** (tablet) |
| probe's own path | 0 | present | present | 16 037 692 kB (PC) |

On kernel **#91**, the same probe at the same second showed the middle row as present with the PC's memory and the third row as armed, including AOPC's daemon. The middle row is the fix; the third row is the parser bug.

Kernel name measured the same way, decided by UID rather than name:

| UID | `uname -r` | `uname -m` |
|---|---|---|
| **10144** (the game) | `6.6.75-android17-11-00034-g8f3c1d9a2b-ab12345678` | `aarch64` |
| 10145 (unarmed UID) | `7.3.11-android17-9-00042-GSM.gc2a9c6a6d4b9-abi64` | `x86_64` |
| 0 (root) | the same | `x86_64` |

## The game on AOPC, two runs

| run | AOPC's counters | game result |
|---|---|---|
| 1 | checked +2 264, **hidden +38**, entries +148 | no crash; `failed to attach` → `Killing … start timeout` at 10 s |
| 2 | checked +13 581, **hidden +38**, entries +148 | the same, byte for byte |

Before the fix the game died with `SIGSEGV` at `0xdead241f` inside its own `JNI_OnLoad` two seconds into the process, the same fault address every run, and the kernel log recorded the segfault. Now it does not crash: it survives ten seconds, the packer retries `/proc/self/maps` with exponential backoff (the trace counter doubles: 1, 2, 4, 8, 16, 32, 64, 128, with the delay doubling), the process never attaches to the framework, and the system kills it for the start timeout.

The crash went away because the packer reads the kernel's own name, and AOPC's real name carries the emulator marker, the `abi64` suffix (page 37). The renamed game was not armed and read that name. Armed by UID, it reads the phone's name and the check passes.

## What remains outside AOPC

The game still does not run, and the reason is in the install:

    /data/app/~~pXFkBS15niWbO7CPDE1a-w==/com.supercell.clashofclans-…/
      base.apk  split_config.arm64_v8a.apk  split_config.en.apk
      split_config.xxhdpi.apk  split_install_time_asset_pack.apk
      lib/arm64/  →  14 libraries

None of the fourteen libraries is one the packer asks for: `libijm_linker.so`, `libmsaoaidsec.so`, `libcompatible.so`, `libunity.so`. There is no packer split in the install. The packer reaches for its own runtime, does not find it, and waits; the retry loop with exponential backoff is that wait. `tools/games/check-apk-set.py` checks an install set before it is installed, and the fix is the full split set.

## Tools

- `tools/aopc-path-probe.c` - AOPC's probe. It gained `--uid N`: it re-executes itself and sets the UID after the re-exec, so an A/B needs one binary and one second between runs.
- `tools/games/check-apk-set.py` - checks a game's install set before it is put on AOPC: it lists the splits and their libraries and fails when a requested library (the ijiami runtime) is absent.

## Traps

- `adb root` does not work on AOPC: adbd answers "adbd cannot run as root in production builds". The root shell is KernelSU's `su`, the only root path. It takes a UID and a command, not a `-c` flag: `su -c id` answers `su: invalid uid/gid '-c'`, while `su 0 sh -c id` answers `uid=0(root) gid=0(root) ... context=u:r:su:s0` (both measured on AOPC, 2026-12-24).
- AOPC's adb TCP port moves. It normally answers on 33445 (`service.adb.tcp.port`), and once after a reboot answered on 5555 and rejected the PC's key ("failed to authenticate", then `unauthorized`) before accepting it again. `tools/port-device.sh` tries the addresses and scans the subnet; a pinned `ADB_SERIAL` must be the one answering.
- AOPC takes 15–25 minutes to answer after a reboot, and the answer appears as `device` on a TCP port that was closed a minute earlier.
