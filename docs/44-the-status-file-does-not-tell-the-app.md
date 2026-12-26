# 44. The status file does not tell the app that it is traced

**`/proc/<pid>/status` carries `TracerPid`, and an anti-cheat that reads its own
status file learns from it that a debugger is attached.** The value is a **kernel
value**: no name, no file and no process list can change it, and the port's own
tracer is a ptrace tracer, so the app it traces was told about it.

    aopc_status_filter=10146    hide the tracer from that uid only
    aopc_status_filter=1        hide it from every app (uid >= 10000)
    aopc_status_filter=off      off

## What the port answers now

Two lines of the status file, for the app that is being traced:

| line | the app is told |
|---|---|
| `TracerPid:` | **0** - nobody is watching |
| `State:` | **S (sleeping)** - a task a tracer has stopped says "t (tracing stop)", and a task traced in the slow mode is stopped at every syscall |

The rule is the **reader's** uid, the rule the maps filter already uses: the app
that reads the file is the one that is answered. The port's own tooling reads as
root, and the rest of the system reads as itself - both keep the truth, so the
port's own measurement of a traced process is not blinded by its own filter.

The line is printed in **exactly one place** - `fs/proc/array.c`, in
`task_state()`, which only `proc_pid_status()` calls - so the patch is one
place and one rule. The patch is `patches/linux/0028`.

## What it is for, and what it is not

Measured on the port on 2026-12-13 with **Clash of Clans 19.32.18** (the
publisher's own packer, Promon ShieldSDK):

* the guest reads its own `/proc/self/status` **twice, 129 microseconds apart**,
  about **430 ms** after the process appears - the kernel's own timestamps, taken
  with the port's own tracer (`aopc_trace=`), which needs no ptrace at all;
* with a tracer attached the protector kills itself with **SIGILL (SI_USER)** at
  that millisecond;
* a tracer that attaches at **any** other moment is seen as well - **one
  millisecond** of attach is enough - and the window in which an attached tracer
  is invisible is about **twenty milliseconds** wide, and moves by forty
  milliseconds from run to run. The protector also makes itself **nondumpable**
  (`PR_SET_DUMPABLE 0`) around the same moment, so a later attach is refused
  with **EPERM** even to root.

So the tracer cannot be hidden from the app by the tracer itself. The kernel is
the only place that can hide it, and this is that place.

**The filter works, and it is not enough.** Measured on the port on
2026-12-13, with the filter armed and a tracer attached: the app's own read
of its status file answers `TracerPid: 0`, and the file is the same length
as an untraced one. The app still dies - and it dies at the same millisecond,
with a **SIGKILL** instead of the translator's `SIGSEGV at 0xdead241f`:

| run | the app's own `TracerPid` | how it died |
|---|---|---|
| no tracer | 0 | `SIGSEGV at 0xdead241f` (the translator's fatal path) |
| tracer attached, filter armed | **0** | **SIGKILL**, at the protector's check |
| tracer attached, filter off | (its real pid) | the protector's own death |

The reason is a **second channel**, and it is not the status file: the
protector forks a **watchdog child**, and the child asks the kernel whether
its parent can be ptraced. The child's own call is visible when the tracer
follows every process of the app's uid:

    ptrace(PTRACE_ATTACH, <the parent>)   ->  EPERM
    kill(<the parent>, SIGKILL)
    kill(<itself>, SIGKILL)

**The refusal is not the answer.** It was taken to be, and that was wrong: a
task can have one tracer, so the attach fails whenever anything is tracing
the parent - but the attach fails **whether or not anything is tracing the
app**. Measured on 2026-12-13, with the filter armed and the app in the
tracer's hands, a probe running as the app's own uid (10146) got

    ptrace(PTRACE_ATTACH, <the app>)  ->  -1, errno 1 (Operation not permitted)
    /proc/<app>/mem                   ->  EACCES

in the **traced** run and in the **untraced** one, and the app's own status
file said `TracerPid: 0` in both. The reason is the app's own state, not the
tracer: an Android app makes itself **nondumpable** (`PR_SET_DUMPABLE 0`
after `setresuid`, `com_android_internal_os_Zygote.cpp:2740`), and a child
of the app's own uid has no capabilities of its own, so the dumpable rule in
`__ptrace_may_access()` refuses the attach - and it refuses it **before**
the one-tracer rule that the patch below intercepts. Root's attach was
refused too, at every attempt from 3 ms to 591 ms after the app started (that
run had the tracer on the app, and a task has one tracer), while root could
attach to a plain process and to a `PR_SET_DUMPABLE 0` child of its own.
The child's own answer is what matters, and it is the same refusal with and
without a tracer.

So the filter is necessary and not sufficient, and the second channel is
**still open**. What the watchdog child uses to decide is **not measured**:
the attach's errno cannot be it (it is the same in both runs), the status
file's two reads are unperturbed (the gap between them is 137 us untraced
and 124 us traced), and the two lines the filter rewrites are rewritten.
See [The second channel](#the-second-channel-the-tracer-is-seen-through)
below for what is ruled out and what is not.

## The second channel: the tracer is seen through `ptrace`

The tracer's own file is not the only way an app can learn that it is
traced, and this port has the second one measured.

**The watchdog child.** The protector forks a child of its own and the child
tries to attach to the parent. The child then kills the parent and itself.

Measured on the port on 2026-12-13, with the port's own tracer following
every process of the game's uid (not only its main thread):

    == pid 14752 (uid 10146) attached ==          <- the game
    == pid 14771 (uid 10146) attached ==          <- the watchdog child
    CALL tid=14771 nr=101 ptrace a1=10 a2=39a0    <- PTRACE_ATTACH, pid = the parent
    CALL tid=14771 nr=62  kill   a1=39a0 a2=9      <- SIGKILL to the parent
    CALL tid=14771 nr=62  kill   a1=39b3 a2=9      <- SIGKILL to itself
    TRACEE 14752 KILLED BY SIGNAL 9 (Killed)

The same run without a tracer is a different death: the app lives past the
check, and it dies later of the translator's own `SIGSEGV at 0xdead241f`
(`I houdini : dead: 0x241f, 2523`, `F libc : Fatal signal 11 (SIGSEGV) ...
fault addr 0xdead241f`). The child's attach does **not** succeed there
either - it is refused with the same `EPERM`, because the app is
nondumpable either way - so the child has nothing to learn from its own
errno, and it kills the app all the same.

**What this means for the filter.** The status file's `TracerPid` is one
channel and the filter closes it. The second channel is **not closed**, and
the patch that was written for it (`patches/linux/0029`, in
`kernel/ptrace.c`) does not close it: it intercepts the one-tracer rule in
`ptrace_attach()`, and the attach of the watchdog child never reaches that
rule, because `__ptrace_may_access()` refuses it first (the app is
nondumpable). The patch is installed and running on the port - it is the
kernel **#101** the port is on now - and the game still dies of the child's
SIGKILL instead of the translator's SIGSEGV, so **the port's own tracer is
seen by the game** and the filter does not change that.

**What is ruled out, and what is not.** Ruled out by measurement: the
attach's errno (EPERM with and without a tracer), the timing of the app's
two status reads (137 us untraced, 124 us traced), the status file's
`TracerPid` and `State:` lines (both rewritten by the filter). Not ruled
out: the **stat file's** state character, which the filter does not touch -
it comes from `get_task_state()` at `fs/proc/array.c:546`, while the
filter rewrites the status file's own lines at `:225` and `:239` - and the
watchdog child's own view of the parent, which the port's kernel tracer
(patch 0011) does not watch at all: it follows ten file syscalls and not
`ptrace` or `kill`, so the child's decisive call is invisible in dmesg.

**What it does not change.** The untraced game still dies of its own
`SIGSEGV at 0xdead241f`, and the filter still does not change what an
untraced app sees.

---
## What it is not for

* It does not hide the **tracer's own files**: the port's `aopc_maps_filter`
  (patch 0008) is still what keeps the host's binaries out of the app's maps.
* It does not make a **nondumpable** process readable: the app is made
  nondumpable by the protector itself, and `/proc/<pid>/mem` stays refused -
  the tracer reads the guest's memory with ptrace instead.
* It is **off unless the command line asks for it**, and the shipped image's
  command line does not carry it:

      tools/port-cmdline.sh --set aopc_status_filter=10146

  and the port's own kernel tracer is armed the same way:

      tools/aopc-trace.sh on 10146
