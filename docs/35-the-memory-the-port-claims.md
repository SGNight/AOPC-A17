# 35 — The memory the port claims

*Measured on the port, 2026-12-12.*

The game's device block names the memory it found, and on this port that
number was the **host's**:

    systemMemorySize:15679

15679 MB is this PC's sixteen gigabytes (16056160 kB of `/proc/meminfo`,
read as 15679 MB), and the Tab S9 Ultra the port claims to be has
**12288 MB**. It was the one value in the device block that was **the
port's hardware and not the tablet's** — the properties, the CPU file and
the core count were all the tablet's already.

## 1. Where the number comes from

The tracer was armed for the game's own uid (`aopc_trace=10124`) and it
saw **exactly two** opens of `/proc/meminfo` by the game, both of them
`nr=257` (openat) and both from **one call site**, `ip=0x7547c54af28a`.
Resolved against the game's own `/proc/<pid>/maps` (4679 lines) that
address is:

    r-xp /apex/com.android.runtime/lib64/bionic/libc.so   (file offset 0x628a)

— the **host's** libc, called once from `comm=lofduty.shooter` and once
from `comm=MSDK-Engine-3`. The same trace shows the port's own CPU
redirect is live in the same process (the game opens
`/system/etc/houdini/cpuinfo.arm64.txt` at that same address).

So the game reads `/proc/meminfo` through the host's libc, and the value
it takes is the **`MemTotal` line**. The identity table cannot carry it
(it is not a property), and the **bionic** redirect cannot answer it
either: the running `libc.so` lives **inside the signed runtime APEX**
(`/system/apex/com.android.runtime.apex`, erofs, and the port's APEXes
are uncompressed so apexd can mount them before `/data`), so a libc
change is an **image rebuild**, not a live push.

The **kernel** is the layer that can answer it: it owns `/proc/meminfo`,
it already owns the per-process "armed" state (the path policy's answer),
and it ships by an **ESP write** — no image, no disk move.

## 2. What the port does now

The port answers that read the way it answers the **CPU file**: with the
**tablet's own**.

* The **body** is the port's own file, `/data/aopc/meminfo.arm64.txt` — a
  capture of a tablet's `/proc/meminfo` (the `ram/12gb` capture of the
  tool directory: `MemTotal: 12582912 kB`, 31 lines, and **none** of the
  x86-only lines the host's own meminfo carries — no `DirectMap*`, no
  `Balloon`, no `GPUActive`, no `GPUReclaim`).
* The **body is served to the armed processes only**: the packages on the
  port's app list, which is the path policy's own answer. The whole system
  reads `/proc/meminfo` — the framework's own memory info, lmkd's
  decisions, the port's own instruments — and a **global** rewrite would lie
  to all of them. The answer is per process, exactly as the CPU redirect is.
* The **file is read when `/proc/meminfo` is opened**, in the reader's own
  context, **as the port's own read** (`override_creds`): the file is
  0600 and lives in a directory the app cannot list, so the app could not
  read it — the kernel reads it *for* the app.
* The read happens in the **open** and not in the **show**: it may sleep
  (it faults the file in) and a seq_file's show is called with the file's
  own lock held.
* The **path policy never hides that file**. The read happens in the app's
  context, so a rule for `/data/aopc` would hide the port's own answer
  from the very app it is for.
* The **CR** of the capture's CRLF line endings goes: the kernel's own
  meminfo has none, and a reader that splits the lines on LF would carry
  the CR into the value.

The shipping path is the CPU file's path: the image carries the capture
(`device.mk` → `/system/etc/aopc/meminfo.arm64.txt`) and the seed copies
it to `/data/aopc/meminfo.arm64.txt` at every boot, **once** — an existing
file is not overwritten, so a body edited by hand survives every boot (the
same rule as the app list).

## 3. The measurement

The port was rebooted onto the new kernel (patch **0017**, the ESP's
`/bzImage` is `4c554650902f…` and the old one is kept as
`/bzImage.previous`), and the **tracer went out in the same boot**: the
command line carries no `aopc_trace=` any more.

The **probe** is the port's own instrument for this: it re-executes itself
with the game's name in `argv[0]`, which is what arms it (the policy
matches the **name a process answers to**, so a child — `ls`, `cat` — is
not armed and measures the wrong thing).

    -- plain --
    process name   /data/local/tmp/aopc-path-probe
    memory        MemTotal:       16056152 kB
    sysconf       4014038 pages of 4096 bytes = 15679 MB

    -- armed as com.activision.callofduty.shooter --
    process name   com.activision.callofduty.shooter
    memory        MemTotal:       12582912 kB
    sysconf       4014038 pages of 4096 bytes = 15679 MB

and the **game**, launched fullscreen and immersive, wrote its device block:

    Pandora Init DeviceModel=samsung SM-X910&DeviceName=<unknown>&DeviceType=Handheld&
    OperatingSystem=Android OS 17 / API-37 (CP2A.260605.016/b3f1a92c07) |
    &ProcessorType=ARM64 FP ASIMD AES&**SystemMemorySize=12288**&
    GraphicsDeviceName=Adreno (TM) 740

**15679 → 12288.** The game's own number is the tablet's, and the rest of
the device block is untouched (`DeviceId:b2a6a1b1ca2e664ff78f249e06a86097`,
`deviceType:Handheld`, `processorCount:8`, `Adreno (TM) 740`).

## 4. The traps

* **The kernel's `sysconf()` is not this change's business.** A **host**
  process's `sysconf(_SC_PHYS_PAGES)` still answers the host's 4014038
  pages (15679 MB): that answer comes from the kernel's `sysinfo()` call,
  which is global, and this change does not touch it. The **guest's**
  `sysconf` is answered by the guest's own libc, which reads
  `/proc/meminfo` — that is one of the two opens the tracer saw — and the
  game's own number (12288) is the proof that this path is covered for the
  games. *Not claimed:* that every possible memory answer of every guest is
  covered; the one the game uses is measured.
* **The two totals are now different on purpose.** The framework
  (`system_server`) is not armed, so `ActivityManager.getMemoryInfo()`
  still answers the host's 16 GB to an app that asks the framework, while
  the app's own `/proc/meminfo` says 12 GB. That asymmetry is the price of
  a per-process answer, and it is the same trade the CPU file makes.
  *Not claimed:* that any anti-cheat compares the two.
* **The kernel's read is the port's read, in the app's context.** The
  policy exception for that one path is what makes it possible; without it
  the rule for `/data/aopc` would hide the body from the very app it is
  for, and the fix would be a silent no-op.
* **The port takes its time to answer after a reboot.** After the swap
  nothing on the network answered for about eighteen minutes, and the port
  came back on the new kernel with the tracer out of the command line.
  *Not claimed:* what it was doing in those eighteen minutes — nobody was
  at the screen, and the GRUB menu's own timeout is the likely answer.
* **A reboot empties the kernel's memory.** The body lives in a **file**,
  not in the kernel: the file is in `/data` and it is read again at every
  open, so a body edited by hand is in force at the next read, and a
  reboot changes nothing.

## 5. A host with less memory than the claim

The body says **12288 MB**. On a machine with 8 GB or 4 GB that claim cannot
be delivered: an app that believes it has twelve gigabytes allocates
against twelve gigabytes, and the kernel's OOM killer takes the app, or the
machine, instead. **The port must never claim more memory than the machine
has.**

**What the kernel does now (patch 0019).** The claim is the body's own
`MemTotal` line; the host's is the kernel's `si_meminfo()`; the two are
compared in kB, the unit both are in. The body is served **only when the
host really has that much**.

On a smaller host there is **no body**, and the armed app reads the **host's
own numbers, in the phone's shape**: the x86-only lines — the balloon, the
GPU counters and the CPU's `DirectMap` tree — are dropped for an armed
reader, because no phone has them.

**Scaling the body down was the other answer, and it is wrong.** A scaled
body would lie about the *free* memory too, and a game that allocates
against a claim the machine cannot deliver over-allocates. The port's
answer is to claim nothing rather than to claim less.

## 6. Where the pieces live

| what | where |
|---|---|
| the kernel change | `patches/linux/0017-fs-an-armed-app-reads-the-tablets-memory-not-the-hosts.patch` |
| the body (the capture) | `android_17/device/aopc/aopc/identity/meminfo.arm64.txt` |
| the image copy | `device.mk` → `/system/etc/aopc/meminfo.arm64.txt` |
| the seed | `aopc_seed.sh` → `/data/aopc/meminfo.arm64.txt` |
| the instrument | `tools/aopc-path-probe.c` (the `memory` and `sysconf` lines) |
| the armed answer | `linux/fs/aopc_path_policy.c` → `aopc_path_policy_armed_current()` |
| the clamp (a smaller host) | `patches/linux/0019-fs-the-port-never-claims-more-memory-than-the-machine-has.patch` |

## See also

- [codm/README.md](codm/README.md) — what the game sees
- [26-the-platform-is-called-aopc](26-the-platform-is-called-aopc.md) — the
  platform's own name
- [34-the-mouse-lock-and-the-tap](34-the-mouse-lock-and-the-tap.md) — the
  input hardware the games cannot read
