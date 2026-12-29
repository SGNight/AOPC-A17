# 47. The three channels: tracing, adb, root

The owner's question — "use the spoof to block trace and adb or root checking from the
app" — is a question about **channels**, not about a list of names. A game that wants to
know whether it is being watched looks at three things: whether something is tracing it,
whether a debugger is attached to the device, and whether the device is rooted. Each of
those has a surface, and on this port every one of them answered.

This page is the measurement that was taken, what was closed, and what is still open.

## How the spoof hides a path

The port's path policy is the kernel's own (`linux/fs/aopc_path_policy.c`): the daemon
publishes a table of `<package> <uid> <path>` rules, and the kernel hides each path from
that uid in **three** places — it is not resolved (`stat`), it cannot be opened
(`open`), and it is not in the listing of its parent (`getdents64`). The framework and
the shell are not armed, so they keep everything they need.

The rules come from `android_17/device/aopc/aopc/identity/policy.paths`, one path per
line, and the file is read from the **image** at `/system/etc/aopc/policy.paths`. The
packages come from the app list at run time, so the table follows the player's own list.

## What the game could see, measured on the port

Measured on 2026-12-14 as the game's own uid (10146), on the running port:

| what | the answer before | a phone's answer |
|---|---|---|
| `/sys/kernel/debug` | **listable** — "acpi, asoc, bdi, …" | not mounted for apps |
| `/sys/kernel/tracing` | **listable** — "available_events, available_tracers, …" | root:tracefs |
| `/sys/fs/bpf` | the port's own **"aopc"** directory beside Android's five | no such directory |
| `/data/adb` | **exists** (KernelSU's own `ksud` and `ksu/`) | does not exist |
| `/data/data/me.weishu.kernelsu` | **exists** | does not exist |
| `/data/user/0/me.weishu.kernelsu` | **exists** | does not exist |
| `init.svc_debug_pid.adbd` | the adbd's **pid** (5097) | not there |
| `ro.boottime.adbd` | the moment adbd came up | not there |
| `ro.recovery.usb.adb.pid` | the recovery adbd's pid | not there |

Two of these are the port's own name and two are the port's own root, and the other two
are the port's own kernel answering where it should not.

## Why each of them matters

**`/sys/kernel/debug` and `/sys/kernel/tracing` are the tracing channel.** The port
mounts debugfs read-write and world-readable, and tracefs at 0755, so a game can list
both and read the list of available tracers. That is a device where someone is watching,
and a phone does not offer it.

**`/sys/fs/bpf/aopc` is the port's own instrument.** The bpffs is world-writable and
the tracer's pinned objects sit in a directory whose name is the port's name. The
tracer is invisible in `/proc`; it is not invisible in the filesystem, and the
anti-cheat reads the filesystem too.

**`/data/adb` and the two KernelSU paths are the root channel.** The port's root is
KernelSU, and its manager app is installed — the anti-cheat's own root scanner
(`sub_2B182C`) carries `/data/data/me.weishu.kernelsu` in its own list
(`docs/codm/data/ace-strings.tsv`, offset 35668). The directories are 0700, so the
game cannot read them — but it can **stat** them, and on a phone the answer is "not
there".

**The three adb properties are the adb channel.** The table already answers
`init.svc.adbd=stopped`, `persist.adb.*`, `service.adb.*` and `ro.adb.secure=1`;
what was left was the adbd's own bookkeeping — its pid, the moment it came up, and the
recovery adbd's pid.

## What was changed

- `identity/policy.paths` — six paths: `/sys/kernel/debug`, `/sys/kernel/tracing`,
  `/sys/fs/bpf/aopc`, `/data/adb`, `/data/data/me.weishu.kernelsu`,
  `/data/user/0/me.weishu.kernelsu`;
- `identity/identity.env` — three properties, absent: `init.svc_debug_pid.adbd`,
  `ro.boottime.adbd`, `ro.recovery.usb.adb.pid`;
- `tools/precheck.sh` — the six paths added to the gate's list of the port's own paths,
  because the gate accepts a shipped path only when it is measured or the port's own.

The same two files are mirrored in `aopc-spoof/identity/` (they are real copies, not
symlinks), and `aopc-spoof/tools/check-drift.sh` must come back clean.

The rule budget holds: the kernel keeps **512** rules, the daemon refuses to publish
more, and the table is now 11 packages × 44 paths = **484**.

## How it was verified

The port's own tool, with the table published on the running port:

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

and the game sees the bpffs without the port's own name in it:

    $ su 10146 sh -c 'ls /sys/fs/bpf'
    cpucycleperuid  cputimeinstate  dmabuf  kernelwakelockduration  loader

The table takes effect **without a reboot**: the daemon re-reads the file on its next
publish, and it republishes when the app list moves. The property half needs the zygote
to be restarted (the table is read in the zygote, before the fork), so it lands on the
next boot of the port.

**It landed on the boot of 2026-12-14, and it is measured.** The port's own probe — the
Build Tester, which is armed like a game — asks the three names with
`__system_property_find`, which is a **find** and not a get: a property that is there
and empty would still be *there*, so it cannot pass as "not there". Its verdict:

    AOPC-OSARCH: props: 37 accepted, 0 rejected, of 37 asked; 15 of 15 absent properties are absent
    AOPC-OSARCH: verdict: THE IDENTITY IS WORKING

(15 = the twelve names it asked before, plus the three adb ones.) The same run answers the
path half from the app's own side: **42 of 42** paths hidden, which is the port's list
with the six new ones in it. The probe's own copy of the path list is checked against the
port's list at build time (`aopc-build-tester/check-policy-copy.py`), so a list that
drifts fails the build rather than the measurement.

## What is still open

Two of the four are the **kernel's** and the **tree's**. The tree's one has its **patch**
and wants a rebuild; the kernel's one wants a patch of its own:

1. **The packer's watchdog child.** It probes `ptrace` from the inside, and the patch
   written for it does not close it. The way to close it is to **not use ptrace at all**:
   the port's eBPF tracer (removed from the tree; the tool was kernel-side) ran outside
   ptrace, so a child that probes ptrace finds nothing to find.
2. **The KernelSU manager *package*.** The *path* channel is closed above, and the
   *package* channel — the last one — is now a **patch**:
   `patches/android/frameworks/base/0032-aopc-the-package-manager-hides-a-package-from-the-apps.patch`
   filters the framework's own package-visibility filter
   (`AppsFilterBase.shouldFilterApplication`), which is where every app-facing answer
   about a package is already made — so every app is answered "there is no such
   package" for a package on the port's own list, while the system, the shell and root
   keep their view — and so does the package itself, so the manager app can still read
   its own version. **The list is empty, on the owner's decision (2026-12-18).** The
   manager app was the only name on it, and the owner asked for it to be **visible** — in
   the app drawer, like any other app. So this channel is now **open on purpose**: an app
   that asks the package manager whether `me.weishu.kernelsu` is installed gets "yes, and
   here it is", and the anti-cheat's own string table carries that name. The *path* channel
   is untouched — `/data/data/me.weishu.kernelsu` and `/data/user/0/me.weishu.kernelsu`
   are still in the port's path policy, so a root scanner still finds nothing at those
   paths. Put the name back on a line of the port's own file
   (`/system/etc/aopc/hidden.packages`, which the path policy already hides from the
   apps on the port's list) to close the package channel again; the framework reads that
   file once, when it starts, so the change needs a reboot.

And the two that the **command line** has answered:

- **`TracerPid` in `/proc/self/status`.** The kernel's own filter
  (`aopc_status_filter=<uid>`) rewrites the status file so the app cannot see it. It is
  off by default, and the port's boot command line **carries it** —
  `aopc_status_filter=10146`, read off the running port's `/proc/cmdline` (2026-12-14) —
  so the game's own status file answers `TracerPid: 0` (measured, as uid 10146). It is
  closed **for that uid**: another app's tracer would still be visible. This is
  [44](44-the-status-file-does-not-tell-the-app.md).
- **`/proc/sys/kernel/perf_event_paranoid`.** It is a **sysctl**, not a property, so no
  table can answer it — it belongs in the kernel command line, the same way
  `dmesg_restrict=1` is already there. It is there now, on every entry of the menu
  (`tools/mkdisk.sh`): `sysctl.kernel.perf_event_paranoid=-1`, and the running port
  answers **-1**. The eBPF channel's own gate came with it:
  `sysctl.kernel.unprivileged_bpf_disabled=0` — the kernel's default is **2** on a kernel
  built from this tree (`CONFIG_BPF_UNPRIV_DEFAULT_OFF=y`). The two of them are what the
  port's eBPF tracer (removed from the tree) ran on.

## The two doors of the adb channel (2026-12-24)

The adb channel above is closed in the **property** half: the identity table answers
`init.svc.adbd=stopped` and hides every one of the adbd's own bookkeeping properties,
and the port's own instrument — the Build Tester, armed like a game — says so
(`47 of 47 absent properties are absent`, `ro.debuggable=0`). Two doors were left in
it, and both were measured on the port on 2026-12-24.

### The key an app can ask for

`Settings.Global.ADB_ENABLED` is the key that says whether the device has adb
debugging on, and the port's own answer is **1** — the port's adb is the port's own
door, and the owner drives the port over it.

**The public API is already the phone's answer.** The key carries the framework's own
promise (`core/java/android/provider/Settings.java:14776`):

    /**
     * Whether ADB over USB is enabled. (0 = false, 1 = true).
     * This will always return 0 for all third-party apps.
     */
    @Readable(redactedValue = "0")
    public static final String ADB_ENABLED = "adb_enabled";

and the provider redacts it for every caller that is not root, the system or a
platform-signed app (`SettingsProvider.getEffectiveValue`). Measured on the port, as a
real app — the Build Tester, armed like a game — it reads `adb_enabled=0`.

**The provider's own call is not.** The redaction lives in the answer the framework's
own cache asks for; a caller that asks the provider directly — the same key, the same
provider, no generation tracking — gets the raw value. Measured, the same app, the
same second:

    settings: adb_enabled=0 direct=1

That is the leak: a third-party app can ask for the value and be told "1". The patch
(`patches/android/frameworks/base/0050-aopc-an-app-does-not-read-that-the-port-has-adb-debugging-on.patch`)
answers **0** to every caller that is not root, the system or the shell, in both paths.
The key itself is not written: the framework writes it at boot
(`AdbService.systemReady`) and watches it (`AdbSettingsObserver`), and it starts adbd
and stops it, so the port's own side has to keep the truth
([40](40-the-accent-the-tweaks-and-the-desktop-windows.md)).

### The socket table an app can read

`/proc/net/unix` carries the socket's path, and on this port the path is
`/dev/socket/adbd` — the listener, and the framework's own connection to it. Measured
on the port, as the game's own uid (10131): **two** lines name it.

**The path policy cannot close this one, and the reason is worth writing down.**
`/proc/net` is a **magic symlink**, and the kernel resolves it into the reader's own
`/proc/<pid>/net` — so the path the policy compares carries the reader's own pid, and
no rule in a table can name it. The three rules for `/proc/net/unix`,
`/proc/net/tcp` and `/proc/net/tcp6` were published on the port on 2026-12-24 and hid
**nothing**: the game's own read still answered, while `/proc/sys/fs/binfmt_misc` — a
rule that does apply — was absent for the same uid. The rules were taken out again
rather than left in a table that claims something it does not do.

So the answer is the kernel's
(`patches/linux/0031-net-unix-an-armed-app-does-not-see-the-adbd-s-socket.patch`): the
entry is not in the table the armed processes read, and the system's own table still
carries it — the framework's own services and the port's own tools read it too, and
they are not the port's secret.

### How it was verified

Both doors, measured on the port on 2026-12-24, after the reboot that carried the new
kernel (#123) and the new provider:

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

The **before** state, the same instrument on the same port: the app read
`adb_enabled=0 direct=1` (the provider's own call handed it the raw value), and the
game read **two** lines that named `/dev/socket/adbd`. The port's own side read `1`
and the system's own table carried the adbd — and it still does, because that is the
half that must not change: the port's adb is the port's own door.

The identity is untouched by any of it. The same run says **52 accepted, 0 rejected**
of the properties it asked, **47 of 47 absent properties are absent**, and *THE
IDENTITY IS WORKING*.
