# 35: The memory AOPC claims

Measured on AOPC, 2026-12-12.

The game's device block named the memory it found, and originally that number was the PC's:

    systemMemorySize:15679

15679 MB is the PC's 16 GB (16056160 kB of `/proc/meminfo`, read as 15679 MB), while the Tab S9 Ultra AOPC presents has 12288 MB. It was the one value in the device block that came from the PC's hardware rather than the tablet's; the properties, CPU file and core count were already the tablet's.

## Where the number comes from

The kernel tracer was armed for the game's uid (`aopc_trace=10124`). It recorded exactly two opens of `/proc/meminfo` by the game, both `nr=257` (`openat`) and both from one call site, `ip=0x7547c54af28a`. Resolved against the game's `/proc/<pid>/maps` (4679 lines), that address is:

    r-xp /apex/com.android.runtime/lib64/bionic/libc.so   (file offset 0x628a)

This is the PC's libc, called once from `comm=lofduty.shooter` and once from `comm=MSDK-Engine-3`. The same trace shows AOPC's CPU redirect active in the same process: the game opens `/system/etc/houdini/cpuinfo.arm64.txt` at that address.

The game reads `/proc/meminfo` through the PC's libc and takes the `MemTotal` line. The identity table cannot carry it because it is not a property, and the bionic redirect cannot answer it either: the running `libc.so` lives inside the signed runtime APEX (`/system/apex/com.android.runtime.apex`, erofs), and because AOPC's APEXes are uncompressed so apexd can mount them before `/data`, changing libc requires an image rebuild rather than a live push.

The kernel can answer it: it owns `/proc/meminfo`, it already owns the per-process armed state (the path policy's answer), and it ships through an ESP write with no image build and no disk move.

## How AOPC answers the read

AOPC answers the read the same way it answers the CPU file: with the tablet's own values.

- The body is AOPC's file, `/data/aopc/meminfo.arm64.txt`, a capture of a tablet's `/proc/meminfo` (the `ram/12gb` capture in the tool directory: `MemTotal: 12582912 kB`, 31 lines, and none of the x86-only lines in the PC's meminfo: no `DirectMap*`, no `Balloon`, no `GPUActive`, no `GPUReclaim`).
- The body is served only to armed processes: the packages on AOPC's app list, as defined by the path policy. The whole system reads `/proc/meminfo`, including framework memory info, lmkd decisions and AOPC's instruments, so a global rewrite would lie to all of them. The answer is per process, as with the CPU redirect.
- The file is read when `/proc/meminfo` is opened, in the reader's context, as AOPC's own read (`override_creds`). The file is 0600 and lives in a directory the app cannot list, so the kernel reads it for the app.
- The read happens on open, not on show: it may sleep while faulting the file in, and a seq_file's show is called with the file's own lock held.
- The path policy never hides that file. Because the read happens in the app's context, a rule for `/data/aopc` would hide AOPC's answer from the app it is for.
- The CR from the capture's CRLF line endings is stripped. The kernel's own meminfo has none, and a reader that splits on LF would carry the CR into the value.

The shipping path matches the CPU file's: the image carries the capture (`device.mk` → `/system/etc/aopc/meminfo.arm64.txt`), and the seed script copies it to `/data/aopc/meminfo.arm64.txt` at every boot, once. An existing file is not overwritten, so a hand-edited body survives every boot, the same rule as the app list.

## Measurement

AOPC was rebooted onto the new kernel (patch **0017**; the ESP's `/bzImage` is `4c554650902f…`, and the old image is kept as `/bzImage.previous`). The tracer was removed in the same boot: the command line no longer carries `aopc_trace=`.

The probe is AOPC's instrument for this. It re-executes itself with the game's name in `argv[0]`, which arms it, because the policy matches the name a process answers to and a child process (`ls`, `cat`) is not armed.

    -- plain --
    process name   /data/local/tmp/aopc-path-probe
    memory        MemTotal:       16056152 kB
    sysconf       4014038 pages of 4096 bytes = 15679 MB

    -- armed as com.activision.callofduty.shooter --
    process name   com.activision.callofduty.shooter
    memory        MemTotal:       12582912 kB
    sysconf       4014038 pages of 4096 bytes = 15679 MB

The game, launched fullscreen and immersive, wrote this device block:

    Pandora Init DeviceModel=samsung SM-X910&DeviceName=<unknown>&DeviceType=Handheld&
    OperatingSystem=Android OS 17 / API-37 (CP2A.260605.016/b3f1a92c07) |
    &ProcessorType=ARM64 FP ASIMD AES&**SystemMemorySize=12288**&
    GraphicsDeviceName=Adreno (TM) 740

The value changed from **15679 to 12288**. The rest of the device block was unchanged: `DeviceId:b2a6a1b1ca2e664ff78f249e06a86097`, `deviceType:Handheld`, `processorCount:8`, `Adreno (TM) 740`.

## Limits and traps

- The kernel's `sysconf()` is not changed by this work. A PC process's `sysconf(_SC_PHYS_PAGES)` still returns 4014038 pages (15679 MB), because that comes from the global `sysinfo()` call. The guest's `sysconf` is answered by the guest's libc, which reads `/proc/meminfo`, one of the two opens the tracer recorded; the game's own 12288 confirms this path for games. It is not claimed that every possible memory query from every guest is covered; only the path the game uses is measured.
- The two totals differ on purpose. `system_server` is not armed, so `ActivityManager.getMemoryInfo()` still reports the PC's 16 GB to an app asking the framework, while the app's own `/proc/meminfo` reports 12 GB. That asymmetry is the cost of a per-process answer, the same trade as the CPU file. Whether any anti-cheat compares the two is not claimed.
- The kernel's read is AOPC's read in the app's context. The path-policy exception for that one path makes it possible; without it, the `/data/aopc` rule would hide the body from the app and the fix would be a silent no-op.
- AOPC takes time to answer after a reboot. After the swap nothing on the network answered for about eighteen minutes, and AOPC came back on the new kernel with the tracer out of the command line. What it was doing during those eighteen minutes is not claimed; nobody was at the screen, and the GRUB timeout is the likely explanation.
- A reboot empties kernel memory, but the body lives in a file. The file is in `/data` and read again on every open, so a hand-edited body takes effect at the next read and a reboot changes nothing.

## Machines with less memory than the claim

The body claims 12288 MB. On a machine with 8 GB or 4 GB, that claim cannot be delivered: an app that believes it has 12 GB allocates against 12 GB, and the kernel's OOM killer takes the app or the machine. AOPC must never claim more memory than the machine has.

Patch `0017` adds that check. The claim is the body's `MemTotal`; the PC's total is the kernel's `si_meminfo()`; both are compared in kB. The body is served only when the PC really has that much memory.

On a smaller machine there is no body, and the armed app reads the PC's own numbers in the phone's shape: the x86-only lines (balloon, GPU counters, CPU `DirectMap` tree) are dropped for an armed reader because no phone has them.

Scaling the body down was the other option and is wrong. A scaled body would also lie about free memory, and a game allocating against a claim the machine cannot deliver over-allocates. AOPC claims nothing rather than claiming less.

## Where the pieces live

| what | where |
|---|---|
| kernel change and clamp | `patches/linux/0017-fs-an-armed-app-reads-the-tablets-memory-not-the-hosts.patch` |
| body capture | `android_17/device/aopc/aopc/identity/meminfo.arm64.txt` |
| image copy | `device.mk` → `/system/etc/aopc/meminfo.arm64.txt` |
| seed | `aopc_seed.sh` → `/data/aopc/meminfo.arm64.txt` |
| instrument | `tools/aopc-path-probe.c` (`memory` and `sysconf` lines) |
| armed answer | `linux/fs/aopc_path_policy.c` → `aopc_path_policy_armed_current()` |

## See also

- [codm/README.md](codm/README.md): what the game sees
- [26-the-platform-is-called-aopc](26-the-platform-is-called-aopc.md): the platform's own name
- [34-the-mouse-lock-and-the-tap](34-the-mouse-lock-and-the-tap.md): the input hardware games cannot read
