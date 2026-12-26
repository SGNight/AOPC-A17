# 36. The tracer

The tracer is the port's own instrument: it answers the one question no other layer of the
port can answer — **what does the guest actually read?**

## Why it exists

The port's runtime spoof hooks libc's `open`/`openat`, so it sees the file reads a process
makes *through libc*. An arm64 guest under Houdini does not go through libc: its file
syscalls are issued by the translator's own trampoline, which calls the kernel directly.
That is why the emulator check still read 'LeiDianX86' while the property layer, `uname`
and the maps filter all answered phone-shaped: the spoof never saw the read that decided
it.

The kernel is the one layer that cannot be bypassed. A kprobe on the syscall entry sees
**every** attempt — successful or not — from libc or from the translator, and it sees the
path the same way in both.

## What it prints

    aopc_trace: openat uid=10131 pid=4406 tid=4406 comm=shooter nr=257 \
                ip=0x7f9c4a2b1c30 path="/proc/self/maps" n=1

`ip` is the user-space address of the caller, and that is what tells the two worlds apart:
inside `libhoudini.so` it is the translator making a syscall for the guest, in an anonymous
(JIT) mapping it is the guest's own translated code, anywhere else it is the host side of
the process. `tools/codm-trace.py` resolves it against the process's maps.

## The syscalls it watches

The list is the one the anti-cheat uses. Read in the anti-cheat's own code (`libanogs.so`,
measured 2026-12-06): it imports `access`, `stat`, `fstatat`, `opendir`, `readdir`,
`fopen`, `open`, `readlink` and `popen`, and bionic turns them into `faccessat`,
`newfstatat`, `open` and `getdents64`.

The first version of the tracer watched `openat`, `openat2`, `statx` and `readlinkat`, and
none of the four calls the anti-cheat actually makes was in it. A blind spot like that
reads as 'the game never touches that path', which is exactly the wrong conclusion to draw
from it.

## Turning it on and off

    aopc_trace=1        trace every app (uid >= 10000)
    aopc_trace=10131    trace only that uid
    aopc_trace=off      explicitly off

Without the parameter nothing is probed, no probe is registered, and the kernel behaves
exactly as it did before the file existed. `tools/aopc-trace.sh` turns it on and off by
editing the GRUB entries on the ESP.

The menu waits **five seconds** and boots the **first** entry on its own (`set timeout=5`,
`set default=0`): the port takes minutes to come back, so a long wait at the menu is
dead time on every boot — and five seconds is still enough to press a key, get into the
menu and press `e` for `/bzImage.previous`, which is the repair path.

## It must not be visible to the game

The owner said it plainly: the trace should be hidden from any game or anti-cheat. The
tracer's **name** is therefore not a secret — `aopc_trace` says what it is, and the port's
own tools use it. What must not leak is the **presence** of the trace and what it says.
Three things carried it, and all three are closed:

1. **The command line.** `/proc/cmdline` was world readable, and it carries
   `aopc_trace=10124` — the tracer's own token, and with it the port's boot (the display
   adapter's mode, the GPU's options, the ramdisk root, the SELinux state). The file is
   now **0400, root only**, the same mechanism as `/proc/kallsyms` (patch 0006) and the
   same answer a phone gives: AOSP's SELinux policy grants `proc_cmdline` to init,
   dumpstate, incidentd, adbd, radio, modprobe, lpdumpd and fastbootd — and to no app.
   `/proc/version` is the same story: it carried the **build host's** name and the port's
   kernel string.

2. **The kernel log.** Every app on a PC can read the kernel log through `syslog(2)`, and
   the tracer's lines are in it. The GRUB entries carried
   `sysctl.kernel.dmesg_restrict=0`, which opened it to every app. They now carry `=1`,
   which is the phone's answer, and which the developer does not lose: `adb root` reads the
   log as root, `/dev/kmsg` is not gated by `dmesg_restrict` (mode 0640, root:log), and the
   panics are in `/data/vendor/pc/pstore.txt`.

3. **The log's own size.** The kernel's default ring buffer is 256 KB
   (`CONFIG_LOG_BUF_SHIFT=18`), and the tracer's limit was 20000 lines — far more than the
   buffer holds. A busy game would wrap the buffer and lose the early lines, which is the
   silent failure the tracer exists to avoid. The GRUB entries now carry `log_buf_len=4M`,
   which holds the whole trace.

## The listing

`getdents64()` takes no path: it takes a file descriptor, a buffer and a count. What the
process wants to know is **which** directory it is listing, so the descriptor is resolved
to the path of the file it stands for. The listing is collapsed and limited like every
other call: a game that walks a directory in a loop printed a line per walk, and the ring
buffer wrapped and lost the early lines.

## What the tracer cannot say

- It is an **entry** probe: it says that a call was made and what path it carried. It
  cannot say what the call **returned**. A path that exists but answers with the wrong
  contents is invisible to it.
- It does not watch `syslog(2)`, so a game that reads the kernel log that way is invisible
  in the trace.
- The `ip=` is the raw user-space address. It says which *world* the call came from only
  when it is resolved against the process's maps, which `tools/codm-trace.py` does.

## What it looks like on the port

Measured on the port with the game running (2026-12-12). The collapse is the point:
a path in a loop is printed when its count **doubles**, not on every call.

    aopc_trace: openat uid=10124 pid=4833 tid=4918 comm=RenderThread nr=257 \
                ip=000077454849028a path="/proc/meminfo" n=1
    aopc_trace: openat uid=10124 pid=4833 tid=5043 comm=MSDK-Engine-3 nr=257 \
                ip=000077454849028a path="/proc/meminfo" n=2
    aopc_trace: getdents64 uid=10124 pid=4833 tid=4864 comm=Thread-144 nr=217 \
                ip=000077428d12d117 fd=229 dir="/proc/4833/fd" n=1

The listing is collapsed the same way — before the fix it printed a line per walk. And
the log held **everything**: the oldest line in the ring buffer was still the one at
`[    0.000000]`, so the trace was not cut off at either end.

What the trace shows of the port's own work: the game opens
`/system/etc/houdini/cpuinfo.arm64.txt` (the port's CPU redirect, live in the game's
process), `libanogs.so` (the anti-cheat), and `/proc/kallsyms` — which the port's patch
0006 denies to an app, so the attempt is visible and the answer is empty.

## The audit

The tracer's audit is its own page:
[`reviews/2026-12-12-ponytail-audit-the-tracer.md`](reviews/2026-12-12-ponytail-audit-the-tracer.md).
The short version — four findings were **must fix** (the command line, the kernel log, the
listing that printed a line per call, and a limit that sat above the log's capacity) and all
four are fixed; the rest are recorded with what they would cost.
