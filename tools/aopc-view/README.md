# aopc-view

The port's own **syscall layer**, as an out-of-tree kernel module.

It is the prototype behind
[the single CODM page](../../docs/codm/README.md):
the interception point the port cannot reach from userspace, built with
no third-party code, loaded with `insmod` — no reboot, no root stack, no
injector.

## What it does

It watches the file syscalls one app makes and can answer them with the
port's own content instead of the system's.

The part that is not obvious is **who made the call**. The guest's
`openat("/proc/self/maps")` and the translator's own
`openat("/proc/<pid>/maps")` arrive through the same dispatcher body
with the same rewritten path, and answering the wrong one hangs the
translator in its own maps parser. The kernel can tell them apart
because it can resolve an address to a mapping:

* the syscall's own IP says which world the call came from — inside
  `libhoudini.so` it went through the translator's dispatcher; in an
  anonymous mapping it is the guest's own translated code; anywhere else
  it is the host side;
* for a dispatcher call the **call site** is on the user stack
  (`[sp+16]`), and `find_vma()` says which mapping holds it: the
  guest's call sites are in the **guest's own libraries**, the
  translator's are in `libhoudini.so`.

So the rule is automatic:

> the call site is **not** inside `libhoudini.so` → the guest's syscall.

## Building and loading

```sh
./build.sh                 # build against the port's own kernel tree
./build.sh --install       # build, push and insmod it
./build.sh --uninstall     # rmmod aopc_view
./build.sh --clean
```

The module is built out of tree against `linux/` with the same
`KERNELRELEASE` the running kernel reports, so its vermagic matches and
it loads without a kernel rebuild:

```
vermagic: 7.3.11-android17-9-00042-GSM.gc2a9c6a6d4b9-abi64 SMP preempt mod_unload modversions
```

The port's kernel has `CONFIG_MODULES=y`, `CONFIG_MODVERSIONS=y` and
`CONFIG_MODULE_SIG` **not set**, so an unsigned module loads.

## The parameters

| parameter | default | what it does |
|---|---|---|
| `uid_filter` | `-1` | the uid to watch; `-1` means every app (uid >= 10000) |
| `intercept` | `0` | 1 answers the intercepted opens; 0 only observes them |
| `guest_only` | `1` | 1 answers only the calls whose call site is not the translator's own |
| `match` | `/maps` | comma separated substrings; an open whose path holds one of them is watched |
| `proc_only` | `1` | 1 watches only the paths under `/proc/` |

They are writable at runtime:

```sh
adb shell 'echo 1 > /sys/module/aopc_view/parameters/intercept'
```

## What it exposes

```
/proc/aopc_view/stats   the counters
/proc/aopc_view/log     the last events: the ip, the call site, the
                        mapping the caller is in, guest or host, the path
/proc/aopc_view/view    the file an intercepted open resolves to
```

## What it is not

It is a **measurement instrument with a hook in it**, not a shipping
module:

* it is not in the image, not loaded at boot, and has no sepolicy;
* it has no host test;
* the end-to-end answer (the guest served a filtered maps) is **not yet
  measured** — the counters for answered opens stayed at 0, because the
  guest's maps traffic is in the **reads**, not the opens. The read-side
  rewrite is the next piece of code.

And it **cannot be switched on beside the Zygisk module**: the module
patches the translator's dispatcher in the app's own address space, so
every guest syscall reaches the kernel with its IP inside the module's
own `.so` and the call site is gone. Measured on the port, 2026-12-04 —
see the page, §5 and §6.

## The code

`aopc-view.c` is one file:

* the probes (the syscall entry, `do_file_open`, the read);
* the task table (one slot per thread, a hash on the task pointer);
* the caller classification (`av_call_is_guest()`);
* the view: `/proc/aopc_view/view`, a `seq_file` whose lines are the
  maps with the x86 modules dropped — the same test the anti-cheat
  makes (the ELF header's `e_machine` at offset 18), served through
  `seq_file` so that every read ends on a line boundary, the way the
  kernel's own proc file does.

## Licence

GPL-2.0, like the kernel it loads into.

## What was measured, and the two rules it bought

Call of Duty Mobile (`uid_filter=10124 mode=2`), a clean run, fullscreen:

```
watched opens      18      the guest's        14
reads of maps     8820     of those, guest's  8407
reads rewritten    94      paths rewritten   268
```

The rewrite is **length preserving** and it is visible in the log: the
paths it changed are the port's own x86 mappings in a phone's shape,
`/system/framework/oat/arm64/android.hidl.base-V1.0-javax.vdex` and
`/system/lib64/libclang_rt.ubsan_standalone-arm64-androidx.so` among them.
The trailing `x` is the character the rule gives back when it turns
`x86_64` into `arm64`.

Two rules came out of two crashes on the live port, and they are worth
more than the numbers:

1. **A kernel pointer that comes back from a function is an `ERR_PTR`**
   until `IS_ERR_OR_NULL()` says otherwise. `do_file_open()` returns
   `ERR_PTR(-ENOENT)` on a failed open -- `0xfffffffffffffffe`, not NULL --
   and reading through it oopses; on this port an oops is a panic. The same
   is true of the filename `do_file_open()` is handed: it can be an error
   pointer too, and it checks that itself.
2. **A helper that takes the lock must never be called with the lock
   held.** Taking a spinlock twice in one path deadlocks the CPU: the
   port stops answering and **nothing** is written to the pstore, which
   is the one failure the port's own rules cannot explain.

The rewrite is gated on the **content** as well as on the descriptor: a
maps listing starts with an address range and a permission word, and
nothing else does. A descriptor number that was reused after the maps was
closed therefore cannot make the module rewrite somebody else's file.

The measurement is in
[the single CODM page](../../docs/codm/README.md).
