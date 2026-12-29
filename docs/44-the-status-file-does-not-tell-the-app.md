# The status file does not tell the app that it is traced

`/proc/<pid>/status` carries `TracerPid`, and an anti-cheat that reads its own
status file learns from it that a debugger or tracer is attached. The value is
a kernel value: no name, file or process list can change it, and AOPC's own
tracer is a ptrace tracer, so a traced app saw it.

Kernel command line options:

```
aopc_status_filter=10146    hide the tracer from that uid only
aopc_status_filter=1        hide it from every app (uid >= 10000)
aopc_status_filter=off      off
```

## What AOPC answers

Two lines of the status file for the app being traced:

| Line | What the app is told |
|---|---|
| `TracerPid:` | `0` - nobody is watching |
| `State:` | `S (sleeping)` - a task stopped by a tracer says `t (tracing stop)`, and a task traced in slow mode stops at every syscall |

The rule is keyed on the reader's uid, matching the maps filter: the app that
reads the file is the one answered. AOPC's own tooling reads as root, and the
rest of the system reads as itself; both keep the real values, so AOPC's own
measurement of a traced process is not blinded by the filter.

The line is printed in exactly one place, `fs/proc/array.c` in `task_state()`,
which only `proc_pid_status()` calls, so the patch is one place and one rule.
The patch is `patches/linux/0028`.

## Purpose and measurement

Measured on AOPC on 2026-12-13 with Clash of Clans 19.32.18 (using the
publisher's own packer, Promon ShieldSDK):

- The guest reads its own `/proc/self/status` twice, 129 microseconds apart,
  about 430 ms after the process appears. These are the kernel's own
  timestamps, taken with AOPC's kernel tracer (`aopc_trace=`), which needs no
  ptrace.
- With a tracer attached the protector kills itself with `SIGILL (SI_USER)` at
  that millisecond.
- A tracer that attaches at any other moment is also seen: one millisecond of
  attach is enough. The window in which an attached tracer is invisible is
  about twenty milliseconds wide and moves by forty milliseconds from run to
  run. The protector also makes itself nondumpable (`PR_SET_DUMPABLE 0`) around
  the same moment, so a later attach is refused with `EPERM` even to root.

The tracer cannot hide itself from the app. The kernel is the only place that
can.

The filter works, but it is not sufficient. Measured on AOPC on 2026-12-13
with the filter armed and a tracer attached, the app reads `TracerPid: 0` from
its status file and the file has the same length as an untraced one. The app
still dies at the same millisecond, with `SIGKILL` instead of the translator's
`SIGSEGV at 0xdead241f`:

| Run | App's own `TracerPid` | How it died |
|---|---|---|
| No tracer | 0 | `SIGSEGV at 0xdead241f` (translator's fatal path) |
| Tracer attached, filter armed | 0 | `SIGKILL` at the protector's check |
| Tracer attached, filter off | its real pid | The protector's own death |

The cause is a second channel, not the status file: the protector forks a
watchdog child, and the child asks the kernel whether its parent can be
ptraced. The child's call is visible when the tracer follows every process of
the app's uid:

```
ptrace(PTRACE_ATTACH, <the parent>)   ->  EPERM
kill(<the parent>, SIGKILL)
kill(<itself>, SIGKILL)
```

The refusal is not the answer. A task can have only one tracer, so the attach
fails whenever anything traces the parent, but it also fails when nothing
traces the app. Measured on 2026-12-13 with the filter armed, a probe running
as the app's uid (10146) got:

```
ptrace(PTRACE_ATTACH, <the app>)  ->  -1, errno 1 (Operation not permitted)
/proc/<app>/mem                   ->  EACCES
```

in both the traced and untraced runs, while the app's status file said
`TracerPid: 0` in both. The reason is the app's own state, not the tracer: an
Android app makes itself nondumpable (`PR_SET_DUMPABLE 0` after `setresuid`,
`com_android_internal_os_Zygote.cpp:2740`), and a child of the app's own uid has
no capabilities of its own, so the dumpable rule in `__ptrace_may_access()`
refuses the attach before the one-tracer rule. Root's attach was also refused
at every attempt from 3 ms to 591 ms after the app started (that run had the
tracer on the app, and a task has one tracer), while root could attach to a
plain process and to a `PR_SET_DUMPABLE 0` child of its own. The child receives
the same refusal with and without a tracer.

The filter is therefore necessary but not sufficient, and the second channel
is still open. What the watchdog child uses to decide is not measured: the
attach errno is the same in both runs, the two status reads are unperturbed
(the gap is 137 µs untraced and 124 µs traced), and the two lines the filter
rewrites are rewritten. See "The second channel" below for what is ruled out.

## The second channel: the tracer is seen through `ptrace`

The status file is not the only way an app can detect a tracer. AOPC has
measured the second channel.

The protector forks a child that tries to attach to the parent, then kills the
parent and itself.

Measured on AOPC on 2026-12-13 with AOPC's kernel tracer following every
process of the game's uid, not only its main thread:

```
== pid 14752 (uid 10146) attached ==          <- the game
== pid 14771 (uid 10146) attached ==          <- the watchdog child
CALL tid=14771 nr=101 ptrace a1=10 a2=39a0    <- PTRACE_ATTACH, pid = the parent
CALL tid=14771 nr=62  kill   a1=39a0 a2=9     <- SIGKILL to the parent
CALL tid=14771 nr=62  kill   a1=39b3 a2=9     <- SIGKILL to itself
TRACEE 14752 KILLED BY SIGNAL 9 (Killed)
```

The same run without a tracer has a different death: the app survives the
check and later dies from the translator's `SIGSEGV at 0xdead241f`
(`I houdini : dead: 0x241f, 2523`,
`F libc : Fatal signal 11 (SIGSEGV) ... fault addr 0xdead241f`). The child's
attach does not succeed there either; it gets the same `EPERM` because the app
is nondumpable either way. The child has nothing to learn from its own errno
and still kills the app.

For the filter, the status file's `TracerPid` is one channel and the filter
closes it. The second channel is not closed. The patch written for it
(`patches/linux/0029`, in `kernel/ptrace.c`) does not close it: it intercepts
the one-tracer rule in `ptrace_attach()`, and the watchdog child's attach never
reaches that rule because `__ptrace_may_access()` refuses it first. The patch
is installed and running on AOPC (kernel #101), and the game still dies from
the child's `SIGKILL` instead of the translator's `SIGSEGV`. AOPC's own tracer
is seen by the game and the filter does not change that.

Ruled out by measurement: the attach errno (`EPERM` with and without a tracer),
the timing of the app's two status reads (137 µs untraced, 124 µs traced), and
the status file's `TracerPid` and `State:` lines (both rewritten by the
filter). Not ruled out: the stat file's state character, which the filter does
not touch, comes from `get_task_state()` at `fs/proc/array.c:546`, while the
filter rewrites the status file's lines at `:225` and `:239`; and the watchdog
child's view of the parent, which the kernel tracer (patch 0011) does not watch
at all because it follows ten file syscalls and neither `ptrace` nor `kill`, so
the child's decisive call is invisible in dmesg.

The filter does not change what an untraced app sees: the untraced game still
dies from its own `SIGSEGV at 0xdead241f`.

## Limitations

- It does not hide the tracer's own files. AOPC's `aopc_maps_filter`
  (patch 0008) is still what keeps x86 modules out of the app's maps.
- It does not make a nondumpable process readable. The app is made nondumpable
  by the protector itself, and `/proc/<pid>/mem` remains refused; the tracer
  reads guest memory with ptrace instead.
- It is off unless the command line requests it, and the shipped image's
  command line does not carry it:

      tools/port-cmdline.sh --set aopc_status_filter=10146

  The kernel tracer is armed the same way:

      tools/aopc-trace.sh on 10146
