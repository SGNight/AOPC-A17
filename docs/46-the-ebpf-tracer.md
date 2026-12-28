# 46. The eBPF tracer

The port's second syscall tracer: an **eBPF program** and a small static user side, in
`tools/aopc-ebpf/`. It is armed at **runtime**, it watches **every** syscall, and it is
**invisible** to the app the way the port's own kernel tracer is — and, unlike that one, it
needs no reboot.

> **Status since 2026-12-28:** the kernel is built without `CONFIG_BPF_EVENTS`, so this
> tracer cannot attach to pre-existing tracepoints on current images. Stock ftrace and
> `perf_event` remain for Android Perfetto; the measurements below were taken on the
> 2026-12-14 kernel.

## Why it exists

The port already has a syscall tracer: `kernel/aopc_trace.c`, a kprobe on the syscall
entry, described in [36](36-the-tracer.md). It is the instrument that answered "what does
the guest actually read?", and nothing about it is wrong. Two things about **how it is
armed** are wrong for the work that was open:

1. **it is armed by the kernel command line.** Every measurement wants an edit of the
   ESP's `grub.cfg` and a **reboot** of the port — minutes of dead time for a question
   that a map write can answer in a millisecond;
2. **it watches a fixed list of nine syscalls.** That list was wrong once: the first
   version watched `openat`, `openat2`, `statx` and `readlinkat`, and none of the
   four calls the anti-cheat actually makes was in it. A blind spot like that reads as
   "the game never touches that path" — the wrong conclusion drawn from the wrong
   measurement.

This one watches **every** syscall, of every process, and can be armed and disarmed while
the port is running.

## What bpftrace would have been, and why it is not that

The question "is bpftrace better than our tracer?" has a clean answer, and it is not the
one the name suggests. bpftrace is **eBPF**, and eBPF does not use ptrace at all: it
attaches to a kernel hook, so the traced process never gets a `TracerPid`, never enters
the `t (tracing stop)` task state, and leaves no tracer process behind. That is exactly
the shape the port wants, and it is the reason this tracer is written in eBPF at all.

But bpftrace **the program** cannot be shipped here:

- it is not on the port, and the port has **no package manager**;
- a cross build for Android x86_64 means LLVM **plus** libbpf **plus** libelf — three
  host toolchains for one measurement tool;
- and the port's own `bpftool` (v5.16, libbpf 1.4) is the only BPF loader present.

So the port gets a **small purpose-built tracer** that uses the kernel's own `bpf()` and
`perf_event_open()` syscalls and **no library at all**. `bpftool` is used only to load
the object, and it is already on the port.

## Where it attaches, and why it is a raw tracepoint

The attachment is the kernel's own syscall tracepoint, `raw_syscalls/sys_enter`. Its
context carries the syscall number and the six arguments, and the arguments are the app's
own values — so the path a call carries can be read out of the app's address space.

An **fentry** program would also carry the user-space instruction pointer, which is what
the port's kernel tracer prints as `ip=` (it is what says whether the caller was the
translator or the app itself). But an fentry program names its target in the kernel's
**BTF**, and the port's bpftool carries libbpf 1.4, which **cannot read this kernel's BTF**:
the kind field is seven bits and the vlen twenty-four here, and the old reader walks off
the end of it. The raw tracepoint needs no BTF at all — it is named by its own name, and
the kernel resolves it. What is given up is the instruction pointer: the records carry
`ip=0x0`.

## One event, one link, every cpu

The attach is one perf event and one BPF link, and the kernel's own source says why that
is enough:

- a perf event belongs to **one cpu** — the kernel binds it to that cpu's perf context and
  refuses `cpu = -1` with EINVAL for want of a context to bind to;
- but the BPF program array belongs to the **tracing event**, not to the event and not to
  the cpu (`perf_event_attach_bpf_prog()` writes `event->tp_event->prog_array`). So one
  attach covers **every cpu and every process**, and a second attach of the same program
  is refused with **EEXIST** — which is the kernel's way of saying "one is enough".

The link is **pinned** (`/sys/fs/bpf/aopc/link`), and the pin is what keeps the
attachment alive after the process that made it is gone: the tracer stays armed with
**nothing of ours running**, and nothing for the app to find.

## The two kernel channels it runs on

The tracer needs **two** kernel channels, and both are **shut by default** on a kernel
built from this tree:

- the **eBPF channel** — the `bpf()` syscall. Its gate is
  `kernel.unprivileged_bpf_disabled`, and the gate's default follows the config:
  `sysctl_unprivileged_bpf_disabled = IS_BUILTIN(CONFIG_BPF_UNPRIV_DEFAULT_OFF) ? 2 : 0`
  (`linux/kernel/bpf/syscall.c:68`). The tree's config has
  `CONFIG_BPF_UNPRIV_DEFAULT_OFF=y`, so a kernel built from it comes up with the channel
  **at 2** — no unprivileged BPF at all;
- the **perf-event channel** — the `perf_event_open()` syscall the attach goes through.
  Its gate is `kernel.perf_event_paranoid`, whose default is **2**
  (`linux/kernel/events/core.c:496`), and `perf_event_open()` is refused for an
  unprivileged user above 0 (`linux/kernel/events/core.c:14934`).

Both gates are **on the port's command line** now, on every entry of the menu
(`tools/mkdisk.sh`):

    sysctl.kernel.unprivileged_bpf_disabled=0
    sysctl.kernel.perf_event_paranoid=-1

The kernel parses `sysctl.*` **itself**, before init starts
(`fs/proc/proc_sysctl.c`, `process_sysctl_arg`), so neither gate depends on init — and
unlike `kptr_restrict`, which init writes back to 2 (measured), nothing writes these two
again.

Measured on the port after the reboot of 2026-12-14:

    $ adb shell cat /proc/cmdline
    ... aopc_trace=10146 aopc_status_filter=10146 \
       sysctl.kernel.unprivileged_bpf_disabled=0 sysctl.kernel.perf_event_paranoid=-1
    $ adb shell cat /proc/sys/kernel/unprivileged_bpf_disabled /proc/sys/kernel/perf_event_paranoid
    0
    -1

and on that same boot the tracer was loaded, attached and armed again: `bpftool link
show` lists the `perf_event` link on the `sys_enter` tracepoint, and the dump carried
**4096** records — the slot buffer full, from the port's own shell traffic.

## The bug that cost the first measurement

The first version keyed the record counter by the cpu, and the counter map holds **one**
entry. Every syscall that ran on any cpu but the first one therefore found no slot and
dropped the record — and the game's threads run wherever they run. The first game run
produced **zero** records, and it read as "the game makes no syscalls", which is the same
wrong conclusion the port's own tracer produced once.

The counter is now **one slot that every cpu bumps atomically**, and every record takes
an index of its own. The records carry the cpu, so the coverage is visible in the output
rather than assumed:

    aopc_ebpf: nr=257 uid=10146 pid=14595 tid=14595 cpu=4 comm=main ip=0x0 \
               path="/proc/14595/timerslack_ns"

## What it measured on the port

Measured on the port (2026-12-14), armed for the game's uid (10146), the game's own
start-up:

- **1302 records** in the first 25 seconds — the game's syscalls, with their paths;
- the records come from **several cpus** (1, 2, 4, 6, 8, 13, 15 in the runs above), which
  is the proof that the attach is system-wide;
- the paths are the app's own: `/dev/cpuctl/top-app/tasks`, `/dev/cpuset/top-app/tasks`,
  `/dev/blkio/tasks`, `/proc/<pid>/timerslack_ns`.

## Building and running it

The build is the host's, and it is in the cheap category — no tree, no Soong:

    cd tools/aopc-ebpf && ./build.sh

Two artefacts, neither of them committed: `aopc-ebpf.o` (the BPF program, `clang -target
bpf -O2 -g`) and `aopc-ebpf` (the user side, **statically linked** — the port has no gcc
and no package manager, and a static Linux x86_64 binary runs on it as it is).

The build is also a **gate**: the syscall-number table is checked against the host's own
`/usr/include/asm/unistd_64.h` and the `pt_regs` layout against the kernel tree, so a
table that drifts is a **build error** and not a silent blind spot.

On the port:

    adb push aopc-ebpf aopc-ebpf.o aopc-ebpf.sh /data/local/tmp/
    adb shell 'sh /data/local/tmp/aopc-ebpf.sh load'      # load and pin
    adb shell 'sh /data/local/tmp/aopc-ebpf.sh attach'    # attach to the tracepoint
    adb shell 'sh /data/local/tmp/aopc-ebpf.sh arm 10146' # trace that uid only
    adb shell 'sh /data/local/tmp/aopc-ebpf.sh dump'      # the records
    adb shell 'sh /data/local/tmp/aopc-ebpf.sh unload'    # take it away again

The script runs under `sh`: the port has **no bash**, and a `#!/usr/bin/env bash`
shebang fails there with "No such file or directory".

## What it does not see

- **the user-space instruction pointer** (`ip=0x0`), so it cannot say translator-vs-app
  the way the port's kernel tracer does. That remains the kernel tracer's job;
- **the syscall's return value**, and the failed calls' paths when the path pointer is
  not readable;
- and, like every kernel-side instrument, it is invisible in `/proc` — which is the
  point, and which is why the *filesystem* half of the hiding is a separate job:
  [47](47-the-three-channels.md).
