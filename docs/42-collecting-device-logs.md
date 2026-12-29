# Collecting logs

There are two ways to get logs off an AOPC machine, chosen by one question:
is the machine answering?

| | Live route | Disk route |
|---|---|---|
| Use when | the machine is up and reachable | the machine is wedged, has no network, or adb does not answer |
| Needs | the machine's address and `adb` | the machine's disk, moved to another PC, and `sudo` |
| Command | `tools/adbx.sh` (or plain `adb connect <ip>:33445`) | `./build.sh logs` |
| Gives | everything, live | what the boot wrote to disk before it stopped |
| Cost | seconds | minutes, and the machine must be off |

A machine that does not answer is diagnosed from its disk, not over the
network. When a boot wedges there is no network and no adb, so the disk route
is the only evidence.

## Log files AOPC writes

AOPC collects logs on every boot into two directories as plain text.

| File | Location | Contents |
|---|---|---|
| `kmsg.txt` | `/data/local/tmp/kmsg.txt` | Hardware inventory: PCI and USB hardware with bound drivers, input hardware, sound cards, backlight, power supply. Not the kernel log; see below |
| `kmsg.prev.txt` | `/data/local/tmp/kmsg.prev.txt` | Previous boot's inventory |
| `bootlog.txt` | `/data/local/tmp/bootlog.txt` | logcat stream, all buffers |
| `bootlog.prev.txt` | `/data/local/tmp/bootlog.prev.txt` | Previous boot's logcat |
| `bootlog.1.txt` | `/data/local/tmp/bootlog.1.txt` | Rotation copy of `bootlog.txt` after it passes the cap |
| `props.txt` | `/data/local/tmp/props.txt` | GPU, Mesa and init state |
| `aopc_install.log` | `/data/local/tmp/aopc_install.log` | Sideload install transcript |
| `kmsg.txt` (vendor) | `/data/vendor/pc/kmsg.txt` | `/dev/kmsg` stream, written by `vendor_shell` |
| `pstore.txt` | `/data/vendor/pc/pstore.txt` | Kernel panics, written on every boot |
| `screencap.png` | `/data/local/tmp/screencap.png` | Screen capture |
| `aopc-seed/` | `/data/local/tmp/aopc-seed/` | First-boot seed markers |

Two more locations:

| What | Where |
|---|---|
| Native crash tombstones | `/data/tombstones/` |
| Game's own log (XOR 0x73) | `/storage/emulated/0/Android/data/<pkg>/cache/Cache/Log/` |

The logcat file is capped at 100 MiB. The collector writes about 109 lines per
second, so an uncapped file fills the userdata partition: on 2026-12-20 it
reached 93% full, with 4.7 GB for one boot and 8.4 GB for the previous boot.
A full partition is a broken system: the package manager refuses to stage
anything (`Requested internal only, but not enough space`), and nothing can be
installed until logs are cleared by hand. The collector now rotates
`bootlog.txt` to `bootlog.1.txt` after the cap, trims that copy and the previous
boot's log to the same cap, and checks the size every second. A slower check
overshot the cap by 600 MB against a log being written at 40 MB/s.
`AOPC_LOG_MAX_BYTES` changes the cap.

`kmsg.txt` is not the kernel log. The kernel ring buffer is restricted:
`dmesg_restrict=1` puts both `syslog(2)` and `/dev/kmsg` behind `CAP_SYSLOG`,
and the shell that writes the file has no capabilities. The file ends with
`=== kernel log follows ===` and
`=== /dev/kmsg unreadable (dmesg_restrict, needs CAP_SYSLOG) ===`, and carries
the hardware inventory instead, because sysfs needs no capability and answers
the hardware questions. Read the kernel's messages with `dmesg` as root
(`su 0 sh -c 'dmesg'`); the `/dev/kmsg` stream written as `vendor_shell` is in
`/data/vendor/pc/kmsg.txt`.

Read the kernel log and `bootlog.txt` together. init's messages are split
across two streams: the kernel side early, the logd side after logd starts, so
a message is often split between them.

AOPC's daemons log to logcat, not to these files: the control daemon (tag
`aopc_control`), the seed script (`aopc_seed`), the translator shim (`libnb`),
the graphics selector (`aopc_select_egl`, which runs before logd exists, so its
decision appears only in the kernel log), the KernelSU check (`pc_ksu`) and the
screen capture (`aopc-screencap`).

One log lives outside Android. The shim's boot log is captured by
`libnb/release/install.sh` into
`android_17/device/aopc/aopc/libnb/release/logs/libnb-boot.log`, because the
Android logcat buffer is 256 KiB and the boot fills it within a couple of
minutes.

## Live route

### Finding the machine

The address changes. `tools/port-device.sh` is the single candidate list, and
every script that talks to AOPC sources it.

```sh
./tools/adbx.sh                      # wrapper: finds the machine, adb root, retries once
adb connect <ip>:33445               # raw form; guest port 33445
```

adb runs over TCP on guest port 33445 (`device.mk:1269`, set in init at
`init.aopc.rc:307`), so adbd answers as soon as it starts.

Two measured traps:

- `adb connect` to a non-existent address does not fail quickly. It waits in
  the TCP connect until the kernel gives up, which takes minutes; one such hang
  wedged an entire install. `port-device.sh` wraps every connect in a 5-second
  timeout.
- A stale candidate list makes every push go nowhere. A machine had moved to
  `192.168.0.5:33445` while the script still probed `192.168.1.51:33445`; the
  install pushed to no machine, printed no error, and Android kept the previous
  `.so`. A module that loads is not proof that the built library loaded:
  compare digests after any install that changes a library
  (`tools/identity-hotswap.sh` prints each file's sha256 before and after).

### Pulling logs

```sh
./tools/logcat-capture.py out/devicetest/logcat.txt     # line-buffered, flushed as it comes
adb -s "$S" shell dmesg > out/devicetest/dmesg.txt
adb -s "$S" shell 'cat /sys/fs/pstore/*'                 # pstore, live
adb -s "$S" shell 'cat /proc/cmdline'
adb -s "$S" logcat -d -s libnb                           # translator shim
adb -s "$S" logcat -d -s aopc_control                    # control daemon
```

Do not use plain `adb logcat > file`. It is block-buffered, and the part that
matters (the crash, the spinning process, the last words before the kernel
stops) is exactly what is missing. `logcat-capture.py` flushes line by line.

`dmesg` needs root. `dmesg_restrict=1` is on every GRUB entry, and adbd comes
back as the shell user after every reboot. Run `adb root` first; then
`adb shell dmesg` is a root shell with `CAP_SYSLOG`.

### Log readers

| Tool | What it answers |
|---|---|
| `tools/games/codm-log.py` | The anti-cheat verdict, decoded from the XOR-0x73 game log |
| `tools/games/ace-crashes.py` | Who killed each game: signal, fault address, deciding frame |
| `tools/games/game-health-check.sh` | Survival, fatal signals, and the identity the game saw |
| `tools/collect-logs.sh` | Boot verdict: which DRM driver bound, which GPU each component picked |
| `tools/port-disk-hotswap.sh check` | Go/no-go: is the machine up, is the disk mounted here, who holds it |

## Disk route

`./build.sh logs` (or `./build.sh logs /dev/sdX`) is the command. It:

1. finds the disk by partition label rather than index (the userdata
   partition is labelled `userdata`);
2. mounts it read-only (`sudo mount -o ro`), writing nothing to the disk;
3. copies the logs into `out/hw-logs/<YYYYMMDD-HHMMSS>/`;
4. prints a summary: DRM driver that bound, firmware errors, `/dev/dri` nodes,
   the three GPU choices side by side, network lines, and a histogram of
   interesting errors.

```sh
./build.sh logs                 # auto-detect
./build.sh logs /dev/sdX        # or name it
```

Two current limitations:

- It does not copy `pstore.txt`, even though `/data/vendor/pc` is one of the
  directories it checks. After a kernel panic, copy it manually:
  `sudo mount -o ro /dev/sdX5 /mnt`, then read `/mnt/vendor/pc/pstore.txt`.
- `/data/local/tmp/kmsg.txt` shadows `/data/vendor/pc/kmsg.txt`: the script
  takes the first match and stops, so the `/dev/kmsg` stream file is not copied
  when the `local/tmp` inventory exists. The two files differ (inventory vs
  stream); copy both by hand if needed, and read the kernel log with `dmesg`
  as root.

### Moving the disk

Never leave the disk attached to another PC while AOPC boots. Two read-write
writers tear the keystore's key blobs, and the machine wedges in the boot
animation. Removing the disk from a running system also panics the kernel
(`EXT4-fs (device sda5): panic forced after error`) with no Android-level
trace.

The scripts handle this and refuse while AOPC is answering:

```sh
./tools/port-disk-hotswap.sh attach [DISK]    # mount userdata and system
./tools/port-disk-hotswap.sh release [DISK]   # unmount everything
./tools/port-disk-hotswap.sh check [DISK]     # go/no-go verdict
```

`attach` refuses while AOPC is up. The disk is identified by its partition
layout (1 = fat32 ESP, 2 = ext4 system, 3 = ext4 vendor, 4 = ext4 metadata,
5 = ext4 userdata), with a message that removing the disk from a running AOPC panics
the kernel and requires powering the PC off first. `release` unmounts every partition,
including any mounted by `udisks2` itself (the desktop file manager can hold
the mount open; close it first), and fails if anything remains mounted.

On another PC, `udisks2` mounts the userdata partition read-write by itself
and the file manager holds it open. That is the most common way the disk gets
mounted while AOPC is running.

## Boot wedges

Two wedges look alike externally (the screen sits at "Tablet is starting…")
and are distinguished by the log.

### `system_server` crash loop

The signature is a repeating `FATAL EXCEPTION IN SYSTEM PROCESS` in
`/data/local/tmp/bootlog.txt`, with the cause above it.

When it is the platform cause, `PackageParser` refuses every APEX:
"Requires development platform Baklava but this is a release platform".
`PackageManagerService` throws in its constructor, `system_server` crash-loops
every five seconds, and AOPC has no framework, WiFi or adb; it disappears from
the network. The fix is in the tree's release config, not in a property; see
[The platform is called AOPC](26-the-platform-is-called-aopc.md).

Do not check the keystore first; that is the other wedge.

### Keystore failure

The signature is:

```
*** FATAL EXCEPTION IN SYSTEM PROCESS: android.display
java.lang.IllegalStateException: Failed to decrypt blob
    at SyntheticPasswordCrypto.decryptBlob
    at SyntheticPasswordManager.unwrapSyntheticPasswordBlob
    at LockSettingsService.unlockUserKeyIfUnsecured
Caused by: java.security.InvalidKeyException: Keystore operation failed
    ... Invalid key blob (internal Keystore code: -33)
```

It cannot be repaired at runtime. `locksettings clear` needs the old synthetic
password to unwrap, and no old synthetic password remains. The repair is
offline: `pkexec tools/reset-lock-key.sh [partition]`, with the partition
unmounted and the machine powered off. It sets `sp-handle` to 0, clears the
migration flag, deletes the super keys and the dead protector key, and moves
`spblob/` entries aside one file at a time, because `mv "$dir/." "$other/"`
refuses to move a directory onto itself, the error is swallowed, and the step
otherwise silently does nothing. Backups go to `/tmp/aopc-lockfix/`.

### Healthy boot baseline

Zero `read barrier state mismatch` errors and zero zygote aborts. The failing
boot had 7 and 5+ respectively.

## Known traps

1. `adb connect` to a stale address hangs; always use the 5-second timeout.
2. A stale candidate list makes pushes go nowhere; compare digests.
3. A pinned `ADB_SERIAL` that does not answer is reported as such rather than
   ignored. A /24 sweep costs four minutes and once made a run report "the
   port did not boot in 5 minutes" while AOPC was up.
4. Plain `adb logcat > file` loses the part that matters; use
   `logcat-capture.py`.
5. Plain `adb logcat` loses the buffer on reboot; pull `dmesg` too when the
   failure is in the kernel.
6. toybox `ls` reports a missing path as "Invalid argument"; under `pipefail`
   that ends a script silently when error output goes to `/dev/null`.
7. `adb shell` inside a `while read` loop consumes stdin, so only the first
   item was ever checked while the script still printed "OK". Add `</dev/null`
   to each call inside the loop.
8. `dmesg_restrict=1` is on every GRUB entry; `dmesg` needs root.
9. `/proc/version`, `/proc/cmdline` and `/proc/sys/kernel/version` are root-only
   (0400), matching a phone.
10. SELinux is permissive, so `avc: denied` lines are noise: thousands appear
    at loglevel=7, which makes the verbose GRUB entry look hung.
11. The boot trigger that starts the collectors does not reliably fire. Five
    consecutive boots on the AMD workstation produced an empty
    `/data/vendor/pc` and an empty `/data/local/tmp`. The collectors also start
    from `post-fs-data`, but an empty log directory is not a clean boot.
12. Continuous log capture is off unless `androidboot.aopc_logs=1`, and it is
    not free: it writes about 109 lines per second, and a 98% drop in missed
    frames was caused by the logging, not the GPU.
13. A missing log is not a clean log. A log that does not exist means the game
    never wrote one.
14. Game artifacts survive `pm clear`: it removes the app's data directory but
    not its external files directory, so a stale verdict can be read as the
    current run's result.
15. Do not quote a `logs/…` or `out/…` path as evidence; both are pruned.
    Quote the command and its output.
16. `/proc/last_kmsg` does not exist on AOPC; no script reads one.

## What to attach to a bug report

The command and its output, not a pruned path. The minimum useful set is the
`kmsg.txt` and `bootlog.txt` pair from one boot, `pstore.txt` if the kernel
panicked, and the reader verdicts:

```sh
./build.sh logs                          # or the live route
./tools/games/ace-crashes.py --serial <addr> --all
./tools/games/codm-log.py --serial <addr>
```
