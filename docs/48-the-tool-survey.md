# 48. The tool survey

The survey behind the port's (now removed) eBPF tracer and the three channels
([47](47-the-three-channels.md)): **which existing tools could do this work on this
port**, and what each of them is actually good for. The sources were the projects'
own documentation (read through a code-index service), and the verdict for each is
"what it means **here**" — a tool that is excellent and cannot run on this port is not a
tool.

## For the tracer

| tool | what it is | the verdict here |
|---|---|---|
| **bpftrace** | eBPF tracer, no ptrace | the right **shape**, wrong **artefact** — not on the port, no package manager, and a cross build is LLVM + libbpf + libelf |
| **perfetto / atrace** | ftrace-based syscall tracing | the same tracing story as bpftrace, with the same shipping problem, and it needs a trace daemon running |
| **the port's own kernel tracer** | a kprobe on the syscall entry, armed by the command line | the best **instrument**, the worst **workflow** — a grub edit and a reboot per measurement, and a fixed list of syscalls |
| **ftrace / trace-cmd** | the kernel's own tracer | no `trace-cmd` on the port, and the raw events are not a per-app table |
| **frida** | instrumentation by injection | **kills the guest** on this port: its agent faults in the Houdini guest process (`/memfd:frida-agent-64.so`, `SEGV_MAPERR`). It works against `systemui`, and it is excellent for the *detection* research, but it cannot instrument a game here |
| **unicorn / unidbg** | emulation of the guest | the right tool for the **cipher**, not for the tracer: the white-box state was recovered offline with it, and a live tracer is not needed once the state is known |
| **ShadowHook** | inline hooking of a running function | **x86 is not supported** (ARM only) — and the port is x86_64 |
| **Dobby** | inline hooking | the import-table replace is **Mach-O only**; the rest is ARM-oriented |
| **LIEF** | binary rewriting, symbol editing | for the **offline** work (patching a binary, adding a symbol), not for a live trace |
| **radare2** | disassembly | for the **offline** work; the port's own IDA sessions cover the same ground |

The conclusion the survey reached: **eBPF is the right technology and bpftrace is the
wrong program.** That led to a small tracer of its own that spoke the kernel's
`bpf()` syscall and nothing else; it has since been removed from the tree (2026-12-29),
while the kernel's stock BPF support stays for Android's own BPF users.

## For the spoof

| tool / mechanism | what it is | the verdict here |
|---|---|---|
| **Magisk's DenyList** | per-package mount namespace: the packages named are unmounted from their own view | the right **model** — a per-package view — but it does not hide processes, and it does not filter `/proc/self/maps` or `/proc/self/status` |
| **KernelSU** | the port's own root | the port's root **is** KernelSU, but its manager app is a visible package, and the port's own source does the identity work, so nothing is injected into the guest |
| **the port's path policy** | the kernel hides paths per uid | the mechanism that closed the six paths, and it needs no new machinery |
| **the port's property table** | the armed process gets its own property area | the mechanism that closed the adb properties, and it needs no new machinery |
| **a `PackageManagerService` filter** | hide packages from a uid | **does not exist here** — this is the one channel that would need a new patch in `frameworks/base` |

## For the decryption

The cipher itself was solved **offline**, on the host, against the binary's own data —
the white-box state (16752 bytes) and the RSA public-key table (270 bytes) were
recovered without running the game at all. The tools that made that possible were the
ordinary ones: a disassembler with cross-references, a small emulator over the
recovered state, and the binary's own strings as the map.

The lesson worth keeping: **the tracer was never needed for the cipher.** It was needed
for the *detection* — to see what the game reads, and to see it without the game
noticing.

## What the survey changed about the port

1. the tracer became **eBPF** (that tracer was later removed from the tree);
2. the tracer was **armed at runtime**, because a measurement that costs a reboot is a
   measurement that is not made;
3. the port stopped using **ptrace** for the game's own measurement, because ptrace is
   the one thing the anti-cheat can see;
4. the three channels were closed in the port's **own** tables ([47](47-the-three-channels.md)),
   because the port already had the machinery and the channels were simply not covered.
