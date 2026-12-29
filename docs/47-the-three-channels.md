# The three channels: tracing, adb and root

An app checks whether it is being watched through three channels: whether
something traces it, whether a debugger is attached, and whether the system is
rooted. Each has a surface, and on AOPC every one of them was exposed. This
page records what was measured, what was closed, and what remains open.

## How the path policy hides a path

AOPC's path policy is implemented in the kernel (`linux/fs/aopc_path_policy.c`):
the daemon publishes a table of `<package> <uid> <path>` rules, and the kernel
hides each path from that uid in three places: resolution (`stat`), `open`, and
the parent's listing (`getdents64`). The framework and shell are not armed, so
they retain normal access.

Rules come from `android_17/device/aopc/aopc/identity/policy.paths`, one path
per line, read from the image at `/system/etc/aopc/policy.paths`. Packages come
from the app list at runtime, so the table follows the current app list.

## Exposed surfaces measured on AOPC

Measured on 2026-12-14 as the game's own uid (10146):

| Path or property | Answer before | A phone's answer |
|---|---|---|
| `/sys/kernel/debug` | Listable - "acpi, asoc, bdi, …" | Not mounted for apps |
| `/sys/kernel/tracing` | Listable - "available_events, available_tracers, …" | `root:tracefs` |
| `/sys/fs/bpf` | Includes AOPC's own `"aopc"` directory beside Android's five | No such directory |
| `/data/adb` | Exists (KernelSU's own `ksud` and `ksu/`) | Does not exist |
| `/data/data/me.weishu.kernelsu` | Exists | Does not exist |
| `/data/user/0/me.weishu.kernelsu` | Exists | Does not exist |
| `init.svc_debug_pid.adbd` | adbd's pid (5097) | Not there |
| `ro.boottime.adbd` | The time adbd came up | Not there |
| `ro.recovery.usb.adb.pid` | The recovery adbd's pid | Not there |

## Why each surface matters

`/sys/kernel/debug` and `/sys/kernel/tracing` are the tracing channel. AOPC
mounted debugfs read-write and world-readable and tracefs at 0755, so a game
could list both and read the available tracers. A phone does not expose them.

`/sys/fs/bpf/aopc` is AOPC's own instrumentation. bpffs was world-writable and
the tracer's pinned objects sat in a directory named after AOPC. The tracer was
invisible in `/proc`, but not in the filesystem, and anti-cheat reads the
filesystem too.

`/data/adb` and the two KernelSU paths are the root channel. AOPC uses KernelSU
and installs its manager app. The anti-cheat's own root scanner (`sub_2B182C`)
carries `/data/data/me.weishu.kernelsu` in its list
(`docs/codm/data/ace-strings.tsv`, offset 35668). The directories are 0700, so
a game cannot read them, but it can `stat` them; on a phone the answer is "not
there".

The three adb properties are the adb channel. The table already answered
`init.svc.adbd=stopped`, `persist.adb.*`, `service.adb.*` and `ro.adb.secure=1`.
What remained were adbd's bookkeeping properties: its pid, the time it started
and the recovery adbd's pid.

## Changes made

- `identity/policy.paths`: six paths added - `/sys/kernel/debug`,
  `/sys/kernel/tracing`, `/sys/fs/bpf/aopc`, `/data/adb`,
  `/data/data/me.weishu.kernelsu`, `/data/user/0/me.weishu.kernelsu`.
- `identity/identity.env`: three properties declared absent -   `init.svc_debug_pid.adbd`, `ro.boottime.adbd`, `ro.recovery.usb.adb.pid`.
- `tools/precheck.sh`: the six paths added to the gate's list of AOPC's own
  paths, because the gate accepts a shipped path only when it is measured or
  AOPC's own.

The same two files are mirrored in `aopc-spoof/identity/` (real copies, not
symlinks), and `aopc-spoof/tools/check-drift.sh` must pass cleanly.

The rule budget holds: the kernel keeps 512 rules, the daemon refuses to
publish more, and the table is now 11 packages × 44 paths = 484.

## Verification

AOPC's own tool with the table published on the running system:

```
tools/aopc-path-policy.sh --pkg com.supercell.clashofclans --check

-- armed
   /sys/kernel/debug stat=absent open=absent listing=absent
   /sys/kernel/tracing stat=absent open=absent listing=absent
   /sys/fs/bpf/aopc stat=absent open=absent listing=absent
   /data/adb stat=absent open=absent listing=absent
   /data/data/me.weishu.kernelsu stat=absent open=absent listing=absent
   /data/user/0/me.weishu.kernelsu stat=absent open=absent listing=absent
-- not armed
   /sys/kernel/debug stat=there open=there listing=there
   … (all six are there)
```

The game sees bpffs without AOPC's own directory:

```
$ su 10146 sh -c 'ls /sys/fs/bpf'
cpucycleperuid  cputimeinstate  dmabuf  kernelwakelockduration  loader
```

The table takes effect without a reboot: the daemon re-reads the file on its
next publish and republishes when the app list changes. The property half
needs a zygote restart because the table is read in the zygote before the fork,
so it lands on the next boot.

It landed on the boot of 2026-12-14. The Build Tester, armed like a game, asks
the three names with `__system_property_find`, which checks presence rather
than reading an empty value, so it cannot pass if the property exists:

```
AOPC-OSARCH: props: 37 accepted, 0 rejected, of 37 asked; 15 of 15 absent properties are absent
AOPC-OSARCH: verdict: THE IDENTITY IS WORKING
```

(15 = the twelve names it asked before plus the three adb properties.) The same
run answers the path half from the app side: 42 of 42 paths hidden, AOPC's list
with the six new entries. The probe's copy of the path list is checked against
AOPC's list at build time (`aopc-build-tester/check-policy-copy.py`), so drift
fails the build rather than the measurement.

## Open channels

1. The packer's watchdog child probes `ptrace` from inside the process, and the
   patch written for it does not close it. The way to close it is to avoid
   ptrace entirely: AOPC's eBPF tracer (removed from the tree; the tool was
   kernel-side) ran outside ptrace, so a child probing ptrace finds nothing.

2. The KernelSU manager package. The path channel is closed, and the package
   channel is addressed by
   `patches/android/frameworks/base/0023-aopc-the-package-manager-hides-a-package-from-the-apps.patch`,
   which filters the framework's package-visibility filter
   (`AppsFilterBase.shouldFilterApplication`). Every app-facing package answer
   goes through that filter, so apps are answered "no such package" for a
   package on AOPC's list while the system, shell and root keep their view; the
   package itself also keeps its view so the manager can read its own version.
   The list is deliberately empty (decided 2026-12-18): the manager app was the
   only entry, and it was made visible in the app drawer. The package channel
   is therefore open on purpose. Put the name on a line of
   `/system/etc/aopc/hidden.packages` (which the path policy already hides from
   apps on AOPC's list) to close it again; the framework reads that file once
   at startup, so the change needs a reboot. The path channel is unaffected:
   `/data/data/me.weishu.kernelsu` and `/data/user/0/me.weishu.kernelsu` remain
   in the path policy, so a root scanner finds nothing there.

Two channels are handled on the kernel command line:

- `TracerPid` in `/proc/self/status`. The kernel filter
  (`aopc_status_filter=<uid>`) rewrites the status file so the app cannot see
  it. It is off by default, and AOPC's boot command line carries it:
  `aopc_status_filter=10146`, read from the running system's `/proc/cmdline` on
  2026-12-14. The game's status file answers `TracerPid: 0` (measured as uid
  10146). It is closed for that uid only; another app's tracer would remain
  visible. See [The status file does not tell the app that it is traced](44-the-status-file-does-not-tell-the-app.md).
- `/proc/sys/kernel/perf_event_paranoid`. This is a sysctl, not a property, so
  no table can answer it; it belongs on the kernel command line, like
  `dmesg_restrict=1`. It is now on every menu entry (`tools/mkdisk.sh`):
  `sysctl.kernel.perf_event_paranoid=-1`, and the running system answers `-1`.
  The related eBPF gate is also set:
  `sysctl.kernel.unprivileged_bpf_disabled=0`; the kernel default is 2 on a
  kernel built from this tree (`CONFIG_BPF_UNPRIV_DEFAULT_OFF=y`). Those two
  options were what AOPC's eBPF tracer (since removed) ran on.

## The two adb doors

The property half of the adb channel is closed: the identity table answers
`init.svc.adbd=stopped` and hides adbd's bookkeeping properties, and the Build
Tester reports `47 of 47 absent properties are absent` and `ro.debuggable=0`.
Two doors remained, both measured on 2026-12-24.

### `Settings.Global.ADB_ENABLED`

`Settings.Global.ADB_ENABLED` reports whether adb debugging is enabled, and
AOPC's own value is 1 because adb is how the system is administered.

The public API already returns the phone answer. The key carries the
framework's own promise (`core/java/android/provider/Settings.java:14776`):

```java
/**
 * Whether ADB over USB is enabled. (0 = false, 1 = true).
 * This will always return 0 for all third-party apps.
 */
@Readable(redactedValue = "0")
public static final String ADB_ENABLED = "adb_enabled";
```

The provider redacts it for callers that are not root, system or
platform-signed (`SettingsProvider.getEffectiveValue`). Measured on AOPC as a
real app (the Build Tester, armed like a game), it reads `adb_enabled=0`.

The provider's direct call did not redact. Redaction lives in the answer the
framework cache requests; a caller querying the provider directly with the same
key receives the raw value. Measured by the same app in the same second:

```
settings: adb_enabled=0 direct=1
```

The patch
`patches/android/frameworks/base/0029-aopc-an-app-does-not-read-that-the-port-has-adb-debugging-on.patch`
answers 0 to callers that are not root, system or shell in both paths. The key
itself is not changed: the framework writes it at boot (`AdbService.systemReady`),
watches it (`AdbSettingsObserver`), and starts and stops adbd from it, so
AOPC's own side must keep the real value (see
[The accent, the tweaks and the desktop windows](40-the-accent-the-tweaks-and-the-desktop-windows.md)).

### `/proc/net/unix`

`/proc/net/unix` carries the socket path. On AOPC it is `/dev/socket/adbd`:
the listener and the framework's connection to it. Measured as the game's uid
(10131), two lines named it.

The path policy cannot close this. `/proc/net` is a magic symlink that the
kernel resolves into the reader's own `/proc/<pid>/net`, so the compared path
carries the reader's pid and no table rule can name it. The three rules for
`/proc/net/unix`, `/proc/net/tcp` and `/proc/net/tcp6` were published on
2026-12-24 and hid nothing: the game still read its own view, while
`/proc/sys/fs/binfmt_misc` (a rule that does apply) was absent for the same uid.
The rules were removed rather than kept in a table that claims what it does not
do.

The kernel handles it instead:
`patches/linux/0031-net-unix-an-armed-app-does-not-see-the-adbd-s-socket.patch`
removes the entry from the table armed processes read while the system's table
still carries it for framework services and AOPC's own tools.

### Verification

Both doors measured on 2026-12-24 after the reboot carrying kernel #123 and the
new provider:

```
$ tools/verify-adb-hiding.sh --serial 192.168.31.182:33445 \
      --package com.activision.callofduty.shooter
  port 192.168.31.182:33445
  game com.activision.callofduty.shooter, uid 10131
  the app reads: adb_enabled=0 direct=0
  ok: the app is told the port has no adb debugging on
  the port reads Settings.Global.ADB_ENABLED = '1'
  ok: the port's own side still knows it has adb
  the game reads /proc/net/unix: 0 line(s) name the adbd
  ok: the game does not see the adbd's socket
  the system's own table has 2 line(s) that name the adbd
  ok: the port's own table still carries the adbd
  ok: the port's adb debugging is hidden from the games
```

Before the change, the app read `adb_enabled=0 direct=1` and the game read two
lines naming `/dev/socket/adbd`; AOPC's own side read 1 and the system table
carried adbd, which must not change because adb is how AOPC is administered.

The identity is unaffected: the same run reports 52 accepted, 0 rejected
properties, 47 of 47 absent properties absent, and `THE IDENTITY IS WORKING`.
