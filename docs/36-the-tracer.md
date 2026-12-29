# 36: The syscall tracer

The tracer is AOPC's kernel-side instrument for answering what an app actually reads. Runtime libc hooks see reads made through libc, but an arm64 guest under Houdini issues file syscalls through the translator's own trampoline directly to the kernel.

## Why it exists

AOPC's runtime spoof hooks libc's `open`/`openat`, so it sees file reads a process makes through libc. An arm64 guest under Houdini does not go through libc: its file syscalls are issued by the translator's trampoline, which calls the kernel directly. That is why the emulator check still read `LeiDianX86` while the property layer, `uname` and the maps filter looked phone-shaped: the spoof never saw the read that decided it.

The kernel cannot be bypassed this way. A kprobe on syscall entry sees every attempt, successful or not, from libc or the translator, and sees the path the same way in both.

## Output format

    aopc_trace: openat uid=10131 pid=4406 tid=4406 comm=shooter nr=257 \
                ip=0x7f9c4a2b1c30 path="/proc/self/maps" n=1

`ip` is the user-space address of the caller. It distinguishes the three call sources: inside `libhoudini.so` it is the translator making a syscall for the guest; in an anonymous (JIT) mapping it is the guest's own translated code; anywhere else it is the PC side of the process. `tools/codm-trace.py` resolves it against the process's maps.

## Watched syscalls

The watched list comes from the anti-cheat's syscall use. In `libanogs.so` (measured 2026-12-06), imports include `access`, `stat`, `fstatat`, `opendir`, `readdir`, `fopen`, `open`, `readlink` and `popen`, and bionic turns them into `faccessat`, `newfstatat`, `open` and `getdents64`.

The first version watched `openat`, `openat2`, `statx` and `readlinkat`, none of which the anti-cheat actually calls. A blind spot like that looks like "the game never touches that path", which is the wrong conclusion.

## Enabling and disabling

    aopc_trace=1        trace every app (uid >= 10000)
    aopc_trace=10131    trace only that uid
    aopc_trace=off      explicitly off

Without the parameter nothing is probed, no probe is registered, and the kernel behaves as before this feature existed. `tools/aopc-trace.sh` enables and disables it by editing the GRUB entries on the ESP.

The GRUB menu waits five seconds and boots the first entry (`set timeout=5`, `set default=0`). AOPC takes minutes to come back after a boot, so a long menu wait is wasted time on every boot. Five seconds is enough to press a key, enter the menu, and press `e` to select `/bzImage.previous`, the recovery path.

## Hiding the tracer from apps

The tracer's name is not secret: `aopc_trace` says what it is, and AOPC's tools use it. What must not leak is the presence of a trace and its contents. Three leak paths were closed:

1. **The command line.** `/proc/cmdline` was world-readable and carried `aopc_trace=10124`, the tracer token, plus AOPC's boot arguments (display adapter mode, GPU options, ramdisk root, SELinux state). It is now **0400, root only**, using the same mechanism as `/proc/kallsyms` (patch 0006) and matching a phone: AOSP's SELinux policy grants `proc_cmdline` to init, dumpstate, incidentd, adbd, radio, modprobe, lpdumpd and fastbootd, and to no app. `/proc/version` had the same problem: it carried the build machine's name and AOPC's kernel string.
2. **The kernel log.** Any app on a PC can read the kernel log through `syslog(2)`, and the tracer's lines are in it. The GRUB entries carried `sysctl.kernel.dmesg_restrict=0`, which allowed this. They now carry `=1`, the phone setting. Developers do not lose access: `adb root` reads the log as root, `/dev/kmsg` is not gated by `dmesg_restrict` (mode 0640, root:log), and panics are in `/data/vendor/pc/pstore.txt`.
3. **The log's own size.** The kernel's default ring buffer is 256 KB (`CONFIG_LOG_BUF_SHIFT=18`), while the tracer's limit was 20000 lines, far more than the buffer holds. A busy game would wrap the buffer and lose early lines, a silent failure the tracer exists to prevent. The GRUB entries now carry `log_buf_len=4M`, which holds the whole trace.

## Directory listings

`getdents64()` takes no path; it takes a file descriptor, a buffer and a count. To report which directory is being listed, the descriptor is resolved to the path of the file it refers to. Listings are collapsed and limited like other calls: a game walking a directory in a loop printed a line per walk, and the ring buffer wrapped and lost early lines.

## Limits

- It is an **entry** probe: it records that a call was made and what path it carried, not what the call returned. A path that exists but returns the wrong contents is invisible.
- It does not watch `syslog(2)`, so a game reading the kernel log that way is invisible in the trace.
- The `ip=` value is a raw user-space address. It identifies the call source only when resolved against the process's maps, which `tools/codm-trace.py` does.

## Measured output on AOPC

Measured on AOPC with the game running, 2026-12-12. Collapse is deliberate: a repeated path is printed when its count doubles, not on every call.

    aopc_trace: openat uid=10124 pid=4833 tid=4918 comm=RenderThread nr=257 \
                ip=000077454849028a path="/proc/meminfo" n=1
    aopc_trace: openat uid=10124 pid=4833 tid=5043 comm=MSDK-Engine-3 nr=257 \
                ip=000077454849028a path="/proc/meminfo" n=2
    aopc_trace: getdents64 uid=10124 pid=4833 tid=4864 comm=Thread-144 nr=217 \
                ip=000077428d12d117 fd=229 dir="/proc/4833/fd" n=1

The listing is collapsed the same way; before the fix it printed a line per walk. The log held everything: the oldest line in the ring buffer was still `[    0.000000]`, so the trace was cut at neither end.

The trace also showed AOPC's own work: the game opens `/system/etc/houdini/cpuinfo.arm64.txt` (the CPU redirect, active in the game's process), `libanogs.so` (the anti-cheat), and `/proc/kallsyms`, which patch 0006 denies to an app, so the attempt is visible and the result empty.

## Audit

The tracer audit is at [`reviews/2026-12-12-ponytail-audit-the-tracer.md`](reviews/2026-12-12-ponytail-audit-the-tracer.md). Four findings were must-fix (command line, kernel log, listing line per call, and a limit above the log capacity) and all four are fixed; the rest are recorded with their cost.
