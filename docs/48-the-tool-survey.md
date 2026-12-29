# Tool survey

This survey evaluated existing tools for the work behind AOPC's tracing and its
three channels ([The three channels](47-the-three-channels.md)), and what each
is good for on x86_64 Android. Sources were the projects' own documentation,
and each verdict is specific to AOPC: a tool that is excellent but cannot run
on this system is not usable here.

## Tracer tools

| Tool | What it is | Verdict for AOPC |
|---|---|---|
| bpftrace | eBPF tracer, no ptrace | Right shape, wrong artefact: not present, no package manager, and a cross build needs LLVM + libbpf + libelf |
| perfetto / atrace | ftrace-based syscall tracing | Same tracing model as bpftrace with the same shipping problem, and it needs a trace daemon running |
| AOPC's own kernel tracer | kprobe on syscall entry, armed from the command line | Best instrument, worst workflow: a GRUB edit and reboot per measurement, and a fixed syscall list |
| ftrace / trace-cmd | Kernel's own tracer | No `trace-cmd` on AOPC, and raw events are not a per-app table |
| Frida | Instrumentation by injection | Kills the Houdini guest process: its agent faults (`/memfd:frida-agent-64.so`, `SEGV_MAPERR`). Works on `systemui` and is useful for detection research, but cannot instrument a game here |
| unicorn / unidbg | Emulation of the guest | Right tool for the cipher, not the tracer: the white-box state was recovered offline with it, so a live tracer is unnecessary once the state is known |
| ShadowHook | Inline hooking of a running function | x86 is not supported (ARM only); AOPC is x86_64 |
| Dobby | Inline hooking | Import-table replacement is Mach-O only; the rest is ARM-oriented |
| LIEF | Binary rewriting, symbol editing | Offline work (patching a binary, adding a symbol), not live tracing |
| radare2 | Disassembly | Offline work; existing IDA sessions cover the same ground |

The conclusion was that eBPF is the right technology and bpftrace is the wrong
program. That led to a small tracer using the kernel's `bpf()` syscall directly.
It was removed from the tree on 2026-12-29, while the kernel's stock BPF support
stays for Android's own BPF users.

## Spoof tools and mechanisms

| Tool or mechanism | What it is | Verdict for AOPC |
|---|---|---|
| Magisk DenyList | Per-package mount namespace: named packages do not see the mounts | Right model (a per-package view), but it does not hide processes and does not filter `/proc/self/maps` or `/proc/self/status` |
| KernelSU | AOPC's root implementation | AOPC's root is KernelSU, but its manager app is a visible package; AOPC's own source does the identity work, so nothing is injected into the guest |
| AOPC's path policy | Kernel hides paths per uid | Mechanism that closed the six paths; needs no new machinery |
| AOPC's property table | Armed process sees its own property area | Mechanism that closed the adb properties; needs no new machinery |
| A `PackageManagerService` filter | Hide packages from a uid | Did not exist; this is the one channel requiring a new patch in `frameworks/base` |

## Decryption

The cipher was solved offline on another PC against the binary's own data: the
white-box state (16752 bytes) and the RSA public-key table (270 bytes) were
recovered without running the game. The tools were ordinary: a disassembler
with cross-references, a small emulator over the recovered state, and the
binary's strings as the map.

The tracer was never needed for the cipher. It was needed for detection: to see
what the game reads and to see it without the game noticing.

## What the survey changed

1. The tracer moved to eBPF; that tracer was later removed from the tree.
2. The tracer became runtime-armed, because a measurement that costs a reboot is
   not made.
3. AOPC stopped using ptrace to measure the game, because ptrace is what the
   anti-cheat can see.
4. The three channels were closed in AOPC's own tables (see
   [The three channels](47-the-three-channels.md)); the machinery already
   existed and the channels were simply not covered.
