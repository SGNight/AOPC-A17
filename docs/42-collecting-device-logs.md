# 42 — Collecting device logs

There are **two** ways to get logs off this port, and which one you use is
decided by one question: **is the port answering?**

| | The live route | The disk route |
|---|---|---|
| Use it when | the port is up and reachable | the port is wedged, has no network, or adb does not answer |
| Needs | the port's address, and `adb` | the port's **disk**, moved to this host, and `sudo` |
| Command | `tools/adbx.sh` (or plain `adb connect <ip>:33445`) | `./build.sh logs` |
| Gives | everything, live | what the boot wrote to disk before it died |
| Cost | seconds | minutes, and the port has to be **off** |

The rule that decides it: **a port that will not answer is measured from the
disk, not from the port.** When the boot wedges, there is no network and no
adb, so the live route does not exist and the disk route is the only
evidence.

## The files the port writes for you

This is the part a user never gets told: the port already collects its own
logs on every boot, in two directories, and they are plain text.

| File | On the device | What it is |
|---|---|---|
| `kmsg.txt` | `/data/local/tmp/kmsg.txt` | the **hardware inventory**: the PCI and USB devices with the driver each is bound to, the input devices, the sound cards, the backlight, the power supply. **Not the kernel log** -- see below |
| `kmsg.prev.txt` | `/data/local/tmp/kmsg.prev.txt` | the previous boot's inventory |
| `bootlog.txt` | `/data/local/tmp/bootlog.txt` | the logcat stream, all buffers |
| `bootlog.prev.txt` | `/data/local/tmp/bootlog.prev.txt` | the previous boot's logcat |
| `bootlog.1.txt` | `/data/local/tmp/bootlog.1.txt` | the copy `bootlog.txt` is rotated to when it passes the cap |
| `props.txt` | `/data/local/tmp/props.txt` | GPU, Mesa and init state |
| `aopc_install.log` | `/data/local/tmp/aopc_install.log` | the sideload install transcript |
| `kmsg.txt` (vendor) | `/data/vendor/pc/kmsg.txt` | the `/dev/kmsg` **stream**, written by `vendor_shell` |
| `pstore.txt` | `/data/vendor/pc/pstore.txt` | **kernel panics**, written on every boot |
| `screencap.png` | `/data/local/tmp/screencap.png` | a screen capture |
| `aopc-seed/` | `/data/local/tmp/aopc-seed/` | the first-boot seed markers |

And two more that are not in `local/tmp`:

| What | Where |
|---|---|
| native crash tombstones | `/data/tombstones/` |
| the game's own log (XOR 0x73) | `/storage/emulated/0/Android/data/<pkg>/cache/Cache/Log/` |

**The logcat file is capped at 100 MiB.** The collector writes about 109
lines per second, so an uncapped file fills the userdata partition: on
2026-12-20 it stood at 93% — 4.7 GB for one boot and 8.4 GB for the boot
before it — and a full partition is a broken port, not a slow one: the
package manager refuses to stage anything (`Requested internal only, but
not enough space`) and nothing can be installed until the logs are cleared
by hand. The collector now rotates `bootlog.txt` to `bootlog.1.txt` when it
passes the cap, trims that copy and the previous boot's log to the same cap,
and checks the size every second — a longer check overshot the cap by
600 MB against a log that was being written at 40 MB/s.
`AOPC_LOG_MAX_BYTES` moves the cap.

**`kmsg.txt` is not the kernel log on this port.** The kernel's ring buffer
is gated: `dmesg_restrict=1` puts both `syslog(2)` and `/dev/kmsg` behind
`CAP_SYSLOG`, and the shell that writes the file holds no capability at all.
The file says so in its last three lines -- *"=== kernel log follows ===",
"=== /dev/kmsg unreadable (dmesg_restrict, needs CAP_SYSLOG) ==="* -- and
carries the **inventory** instead, because sysfs needs no capability and it is
what answers the hardware questions. **The kernel's own messages are read with
`dmesg` as root** (`su 0 sh -c 'dmesg'`), and the `/dev/kmsg` **stream** the
collector writes as `vendor_shell` is in `/data/vendor/pc/kmsg.txt`.

**Read the kernel log and `bootlog.txt` together.** init's own messages are
split across two streams — the kernel side early, the logd side once logd is
up — so a message is often half in one and half in the other.

**The port's own daemons log to logcat, not to these files**: the control
daemon (tag `aopc_control`), the seed script (`aopc_seed`), the translator
shim (`libnb`), the graphics selector (`aopc_select_egl`, which runs
*before* logd exists, so **its decision is in the kernel log and nowhere
else**), the KernelSU check (`pc_ksu`) and the screen capture
(`aopc-screencap`).

**One log lives on the host, not on the device.** The shim's boot log is
captured by `libnb/release/install.sh` into
`android_17/device/aopc/aopc/libnb/release/logs/libnb-boot.log`, because
the device's own logcat buffer is 256 KiB and the boot fills it within a
couple of minutes.

## The live route

### Finding the port

The address moves. `tools/port-device.sh` is the one list of candidates, and
every script that talks to the port sources it — that is the fix for the
traps this port keeps paying for.

```sh
./tools/adbx.sh                      # the wrapper: finds the port, adb root, retries once
adb connect <ip>:33445               # the raw form; guest port 33445
```

**adb is over TCP on guest port 33445** (`device.mk:1269`, set in init at
`init.aopc.rc:307`), so adbd answers as soon as it starts.

Two traps, both measured:

- **`adb connect` to an address that is not there does not fail fast.** It
  sits in the TCP connect until the kernel gives up, which is minutes — and
  one of those was enough to wedge a whole install. `port-device.sh` wraps
  every connect in a 5-second timeout.
- **A stale candidate list makes every push go nowhere.** The port had moved
  to `192.168.0.5:33445` while the script still probed
  `192.168.1.51:33445`; the install pushed to **no device at all**, printed
  no error, and the device kept the previous `.so`. The rule that follows
  from it: **a module that loads is not proof that the library you built is
  the one that loaded** — compare the digests after any install that changes
  a library (`tools/identity-hotswap.sh` prints every file's sha256 before
  and after it pushes).

### Pulling the logs

```sh
./tools/logcat-capture.py out/devicetest/logcat.txt     # line-buffered, flushed as it comes
adb -s "$S" shell dmesg > out/devicetest/dmesg.txt
adb -s "$S" shell 'cat /sys/fs/pstore/*'                 # the pstore, live
adb -s "$S" shell 'cat /proc/cmdline'
adb -s "$S" logcat -d -s libnb                           # the shim
adb -s "$S" logcat -d -s aopc_control                    # the control daemon
```

**Do not use plain `adb logcat > file`.** It is block-buffered, and the part
that matters — the crash, the spinning process, the last words before the
kernel spins — is exactly what is missing. `logcat-capture.py` flushes line
by line.

**`dmesg` needs root.** `dmesg_restrict=1` is on every GRUB entry, and the
port's adbd comes back as the *shell* user after every reboot. `adb root`
first; then `adb shell dmesg` is a root shell with `CAP_SYSLOG`.

### Two readers that turn a log into a verdict

| Tool | What it answers |
|---|---|
| `tools/games/codm-log.py` | the anti-cheat's verdict, decoded from the XOR-0x73 game log |
| `tools/games/ace-crashes.py` | **who killed each game** — the signal, the fault address, and the deciding frame |
| `tools/games/game-health-check.sh` | survival, fatal signals, and the identity the game saw |
| `tools/collect-logs.sh` | a one-screen verdict on the boot: which DRM driver bound, which GPU each component picked |
| `tools/port-disk-hotswap.sh check` | go/no-go: is the port up, is the disk mounted here, who holds it |

## The disk route

**`./build.sh logs`** (or `./build.sh logs /dev/sdX`) is the one command.
It:

1. finds the disk by **partition label**, not by index — the userdata
   partition is the one labelled `userdata`;
2. mounts it **read-only** (`sudo mount -o ro`) — nothing is written to the
   device;
3. copies the logs out into `out/hw-logs/<YYYYMMDD-HHMMSS>/`;
4. prints a summary: the DRM driver that bound, firmware errors, the
   `/dev/dri` nodes, the three GPU choices side by side, the network lines,
   and a histogram of the interesting errors.

```sh
./build.sh logs                 # auto-detect
./build.sh logs /dev/sdX        # or name it
```

**Two things the disk route does not do today**, so that nobody expects more
of it than it gives:

- It does not copy `pstore.txt`, even though `/data/vendor/pc` is one of
  the directories it looks in. If you are here because the kernel panicked,
  take it by hand: `sudo mount -o ro /dev/sdX5 /mnt`, then
  `/mnt/vendor/pc/pstore.txt`.
- `/data/local/tmp/kmsg.txt` **shadows** `/data/vendor/pc/kmsg.txt`: the
  script takes the first hit and stops, so the `/dev/kmsg` stream file is
  not copied when the `local/tmp` one exists. The two are different files
  (one is the **inventory**, one is the **stream**) — grab both by hand if
  you need the stream, and read the kernel log with `dmesg` as root.

### Moving the disk

**Never leave the disk attached to the host while the port boots.** Two
read-write writers tear the keystore's key blobs, and the port wedges in the
boot animation. Worse: pulling the disk out of a *running* port panics the
kernel (`EXT4-fs (device sda5): panic forced after error`) with no
Android-level trace at all.

The host does it for you, and refuses to do it while the port is answering:

```sh
./tools/port-disk-hotswap.sh attach [DISK]    # mount userdata and system
./tools/port-disk-hotswap.sh release [DISK]   # unmount EVERYTHING
./tools/port-disk-hotswap.sh check [DISK]     # the go/no-go verdict
```

`attach` **refuses while the port is up** — the port's disk is found by its
partition layout (1 = fat32 ESP, 2 = ext4 system, 3 = ext4 vendor, 4 = ext4
metadata, 5 = ext4 userdata), and the message is the one to remember:
*"pulling it out of a running port panics the kernel. Power the port off
first."* `release` unmounts every partition of the disk, **including the one
`udisks2` mounted by itself** — `nautilus` holds the mount open, so it
quits the file manager first — and then dies if anything is still mounted.

Also on the host: **`udisks2` mounts the userdata partition read-write by
itself**, and the desktop's file manager holds it open. That is the most
common way the rule gets broken without anybody typing anything.

## The boot wedge

Two boot wedges look alike from the outside — the machine sits at "Tablet is
starting…" — and they are told apart by the log, not by guesswork.

### Wedge 1: `system_server` crash-loops

**The signature** is a repeating `FATAL EXCEPTION IN SYSTEM PROCESS` in
`/data/local/tmp/bootlog.txt`, with the cause named above it.

The cause, when it is the platform one, is `PackageParser` refusing every
APEX: *"Requires development platform Baklava but this is a release
platform"*. `PackageManagerService` throws inside its own constructor,
`system_server` crash-loops every five seconds, and the port has **no
framework, no wifi and no adb** — it simply vanishes from the network. The
fix is in the tree's release config, not in a property, and the whole story
is in [26 — The platform is called AOPC](26-the-platform-is-called-aopc.md).

**Do not go looking for the keystore first.** That is the other wedge.

### Wedge 2: the keystore

**The signature** is:

```
*** FATAL EXCEPTION IN SYSTEM PROCESS: android.display
java.lang.IllegalStateException: Failed to decrypt blob
    at SyntheticPasswordCrypto.decryptBlob
    at SyntheticPasswordManager.unwrapSyntheticPasswordBlob
    at LockSettingsService.unlockUserKeyIfUnsecured
Caused by: java.security.InvalidKeyException: Keystore operation failed
    ... Invalid key blob (internal Keystore code: -33)
```

**It cannot be repaired at runtime.** `locksettings clear` needs the old
synthetic password to unwrap, and there is no old synthetic password left.
The repair is **offline**: `pkexec tools/reset-lock-key.sh [partition]`,
run with the partition **unmounted** and the port **powered off**. It sets
`sp-handle` to 0, clears the migration flag, deletes the super keys and the
dead protector key, and moves the `spblob/` entries aside — **one file at a
time**, because `mv "$dir/." "$other/"` refuses to move a directory onto
itself, the error is swallowed, and the step silently does nothing. Backups
land in `/tmp/aopc-lockfix/`.

### A healthy boot, for comparison

Zero `read barrier state mismatch` errors and zero zygote aborts. The
failing boot had 7 and 5+. That is the number to look for.

## The traps, in one place

1. **`adb connect` to a stale address hangs** — 5-second timeout, always.
2. **A stale device list means every push goes nowhere** — compare digests.
3. **A pinned `ADB_SERIAL` that does not answer is reported as such**, not
   papered over — the /24 sweep costs four minutes, and it once made a run
   report "the port did not boot in 5 minutes" while the port was up.
4. **Plain `adb logcat > file` loses the part that matters** — use
   `logcat-capture.py`.
5. **Plain `adb logcat` also loses the device-side buffer on reboot** —
   pull `dmesg` too if the failure is in the kernel.
6. **toybox `ls` answers a missing path with "Invalid argument"**, and under
   `pipefail` that ends the script silently, with the error output sent to
   `/dev/null`.
7. **`adb shell` inside a `while read` loop eats stdin** — the loop's list
   was the stdin, so only the first item was ever checked, and the script
   still printed "OK". A green result that measured a third of what it
   claimed.
8. **`dmesg_restrict=1` is on every GRUB entry** — `dmesg` needs root.
9. **`/proc/version`, `/proc/cmdline` and `/proc/sys/kernel/version` are
   root-only** (0400) on this port. A phone's own answer.
10. **SELinux is permissive**, so `avc: denied` lines are noise: thousands
    of them at loglevel=7, and it is what makes the verbose GRUB entry look
    hung.
11. **The boot trigger that starts the collectors does not reliably fire.**
    Five boots in a row on the AMD workstation produced an empty
    `/data/vendor/pc` **and** an empty `/data/local/tmp`. The collectors
    are started from `post-fs-data` as well, but the trap is real: an empty
    log directory is not a clean boot.
12. **Continuous log capture is off unless `androidboot.aopc_logs=1`** — and
    it is not free: it writes roughly 109 lines per second, and a 98 % drop
    in missed frames was the *logging*, not the GPU.
13. **A missing log is not the same as a clean log.** A log that is not there
    at all means the game never wrote one.
14. **The game's artefacts survive `pm clear`.** It removes the app's data
    directory but **not** its external files directory, so a stale verdict
    gets read as this run's answer.
15. **Do not quote a `logs/…` or `out/…` path as evidence.** Both are
    pruned. Quote the command and its output.
16. **`/proc/last_kmsg` does not exist on this port** — there is no such
    file, and no script in the tree reads one.

## What to attach to a bug report

Not a path — a path is pruned. **The command and its output.** The minimum
useful set is the `kmsg.txt` + `bootlog.txt` pair from one boot, plus
`pstore.txt` if the kernel panicked, plus the readers' verdicts:

```sh
./build.sh logs                          # or the live route
./tools/games/ace-crashes.py --serial <addr> --all
./tools/games/codm-log.py --serial <addr>
```
