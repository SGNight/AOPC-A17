# libhoudini research notes

Everything in this folder is the working record of the investigation into
**why ARM64 games freeze at the splash window** on this port, and of the
questions asked along the way:

> *"Does `libhoudini.so` contain a blocker that only lets it run on a genuine
> Google / GoogleBook OS?"*

**Short answer: no.** The freeze is not a device gate — it is a timeout.
See [01-google-device-gate.md](01-google-device-gate.md) for the evidence
and [03-startup-timeout.md](03-startup-timeout.md) for the actual blocker.

| File | Subject |
|---|---|
| [01-google-device-gate.md](01-google-device-gate.md) | Full sweep for hidden device/OS gates. **Negative result, positively proven.** |
| [02-translation-pools.md](02-translation-pools.md) | The translation-context pool deadlock: root cause, patch design, bisection. |
| [03-startup-timeout.md](03-startup-timeout.md) | The remaining blocker: Android's 15 s `bindApplication` watchdog. |
| [04-measurement-addressing.md](04-measurement-addressing.md) | **Read this before trusting any `libhoudini` global dump.** The `.bss` is anonymous. |
| [05-mesa-drirc.md](05-mesa-drirc.md) | Mesa / `drirc` findings: the effective config path, and a 5-way A/B that was a no-op. |
| [06-pool-b-deadlock.md](06-pool-b-deadlock.md) | The pool-B workspace deadlock: mechanism, why only a restart clears it, and why every pool enlargement is a regression. |
| [07-translation-mode-switch.md](07-translation-mode-switch.md) | **The translation-mode switch (`0x67466C`): why a patched blob never draws, and the fix that works.** Read this before touching the patcher. |
| [08-methodology.md](08-methodology.md) | **How the fix was found**: the instruments, the order they were used in, and the traps that cost the most time. Read this before repeating any of it. |
| [09-libnb-the-runtime-shim.md](09-libnb-the-runtime-shim.md) | **The runtime shim (`libnb.so`)**: the pristine blob that ships, the two paths into the translator, and the boot loop the first version of the shim caused. Read this before touching the shim. |
| [10-cpu-vendor-gate.md](10-cpu-vendor-gate.md) | **The AMD blocker**: the blob compares the host CPU against `"GenuineIntel"` in four places and there is no `"AuthenticAMD"` anywhere — so on an AMD APU it hangs before it translates. The 24-byte patch that removes the gate, in `libnb`'s own table format. |
| [11-the-guest-cpuinfo.md](11-the-guest-cpuinfo.md) | **The guest's cpuinfo**: how the translator uses `cpuinfo.arm64.txt` (it is a *template*, not a file it serves), how the `Features:` line becomes the guest's AT_HWCAP, the leaks that are left (AT_PLATFORM, and the host's x86 AT_HWCAP in the guest's auxv), and why the processor count is already dynamic. |
| [12-bst-aosp-native-bypass.md](12-bst-aosp-native-bypass.md) | **BlueStacks' AOSP fork as a bypass reference**: which of its four patch trees is the authority (the git history says), the eight native-bridge and framework mechanisms it holds, why its ART cpuinfo bind-mount re-adds what AOSP removed on purpose, and the four picks -- three properties to close, one value that is not ours to take, and the core count that is measured and whose obvious fix crashes a game. |
| [14-the-symbol-lookup-and-the-packed-libraries.md](14-the-symbol-lookup-and-the-packed-libraries.md) | **The symbol lookup that divides by zero**: the fault at `libhoudini.so+0x30cc64`, the context the translator builds and the zero it divides by, and the three libraries that hide their own tables from the parser (Epic's) -- with both candidate patches measured and neither of them a fix. |
| [15-libtcb-the-translator-s-companion.md](15-libtcb-the-translator-s-companion.md) | **The translator's companion**: what `libtcb.so` is (the host CPU's capability gate, Intel's build flags, the version handshake) and how the translator loads it by name — and the **rename** that closed it: the donor's own string is patched in memory to `"libdvb.so"`, the tree installs the file under that name, and the guest cannot find it at all. The four traced rounds are the **donor's own** name resolution, not the game's probe (one of them is `/system/lib64/libnb.so`, a name that exists only on this port). |
| [16-the-host-s-loader-and-the-frida-agent.md](16-the-host-s-loader-and-the-frida-agent.md) | **The host's loader, and the Frida agent**: the translator's own copy of the Android linker (`dlopen` `0x3147b0`, `dlsym` `0x314ca0`, `dlclose` `0x314fa0`) and the per-thread state at **TLS+0x20** that marks a call as "inside the linker"; the measurement that the **host's loader is intact** in a guest process (the donor patches the linker's *data*, not its *code*); and the agent's own crash, read out of the agent's own ELF — a **NULL of its own object** at `NULL+0x58`, on its own module-list path. |
| [17-the-donor-end-to-end.md](17-the-donor-end-to-end.md) | **The donor, end to end**: the complete map of the blob — the 20-slot `NativeBridgeItf` table and the donor function behind each slot, the **nine exported symbols that decode to the donor's own build records** (the target triple, the Maze flags, and the *source files* it was compiled from — including `fake_maps_file.c`, the donor's own maps faking), what it asks the host for, the **six syscall bodies** and the two places it reads the maps (the open's call site is the shim's constant; the read's is a different one), the identity surface, and every site the port patches with the function that owns it. |
| [13-the-module-against-blueStacks.md](13-the-module-against-blueStacks.md) | **The module against BlueStacks**: the module's 34 commits since the analysis read against page 12's eight mechanisms and checked against the live port -- the property list is closed, the translator-level hook answers the guest's own syscalls, the profile system has outgrown the one-phone oracle, and the kernel's maps filter (the layer a guest cannot bypass) is switched off. |

## The one-paragraph version

`libhoudini.so` (donor blob, sha256 `a252c506ea7435d99839f8ae741908f8c19e2d67a445919146128eabe7fee9cb`,
7 391 632 B) contains exactly **two** Android property strings in its whole
7.4 MB: `ro.hardware.egl` and `ro.product.device`. The second is compared with
`"fugu"` (the Pixelbook codename) in a single function, `sub_2A4860`; forcing
that check to succeed changes nothing measurable, so it is not the blocker.
There is no signature check, no anti-tamper, and the Tigress-obfuscated string
table in `.rodata` is **provably dead** — not one instruction in `.text`
references it.

What *looked* wrong was the translation-context pool: the donor ships **one**
pool-B workspace while the request ring can hold **four** contexts. Enlarging
pool B was tried and is a **regression, not a fix** — see
[06-pool-b-deadlock.md](06-pool-b-deadlock.md). The donor blob is what ships.
The deadlock is real but it is an *event* that exhausts the single workspace
part-way through play, and only a new process clears it.

With the deadlock gone, the games no longer deadlock — they **translate**, at
30 000–65 000 blocks/s on a single thread — and are then killed by Android's
own startup watchdog while the translator is still working:

```
ANR in com.rovio.baba
Reason: Process com.rovio.baba failed to complete startup
```

`ActivityManagerService.BIND_APPLICATION_TIMEOUT` is `15 * 1000 *
Build.HW_TIMEOUT_MULTIPLIER`, and `Build.HW_TIMEOUT_MULTIPLIER` is
`SystemProperties.getInt("ro.hw_timeout_multiplier", 1)`. On this port the
guest has to JIT a ~30 MB `libunity.so` from ARM64 to x86_64, which takes far
longer than 15 s. **The app is slow, not blocked** — and that is the whole
difference between "a Google-only blocker" and "not enough time".

The four translator worker threads (`dTi`) cannot help here: the parallel
path is reached only through `sub_472E10`, which the handler calls once every
eight requests, and in this workload it always exits before its
inline-vs-worker decision. Translation is single-threaded **by
construction**, not by accident — so the fix is patience, not parallelism.

## One gate that IS real: the CPU vendor

The sweep in [01](01-google-device-gate.md) proved there is no *device* gate.
There **is** a *CPU* gate, and it was found later, for a different question:
**can this port run on an AMD APU?** Not as the blob stands.
`libhoudini.so` compares the host's CPUID vendor string against
`"GenuineIntel"` in **four** places, and the binary contains **no**
`"AuthenticAMD"` at all. On a non-Intel CPU the first of the four — the
CPU-feature library — **hangs**, spinning without ever publishing its
feature bitmap, and the translation dispatcher itself traps into a
self-loop.

The gate is 24 bytes wide, and it is now **removed**: the 24 sites are in
**libnb's patch table**, alongside the other three, and the shim patches
them in memory with everything else. Built, installed and measured on the
port on 2026-11-29 — **27 applied, 0 failed, 27/27 verified live**, the file
on the device still the stock donor, and Angry Birds 2 still drawing its
menu scene. See [10-cpu-vendor-gate.md](10-cpu-vendor-gate.md).

## Tooling added by this investigation

| Tool | What it does |
|---|---|
| `tools/houdini_addr.py` | Resolves a `libhoudini.so` **vaddr** to its runtime address in a live process. Mandatory — see [04](04-measurement-addressing.md). |
| `tools/poolprobe.py` | Live dump of the context rings and the pool bitmaps, read from `/proc/<pid>/mem` with correct `.bss` addressing. |
| ~~`tools/houdini-hashdump.py`~~ | Removed with the 2026-10-28 tool cleanup. It dumped the `sub_473BE0` region-hash table (bucket occupancy, chain lengths, cycle detection); the finding it produced is recorded in [03-startup-timeout.md](03-startup-timeout.md) and the live view is `tools/poolprobe.py`. |
| ~~`tools/houdini-decstr.py`~~ | Removed with the 2026-10-28 tool cleanup. It scanned a live process for strings that Houdini decodes at runtime; the only use was the device-gate sweep in [01-google-device-gate.md](01-google-device-gate.md). |
| ~~`tools/dric-ab.py`~~ | Removed with the 2026-10-28 tool cleanup. It measured translation throughput and RSS against a drirc candidate, which is a question about the *translator*; the drirc question that is still open is a rendering one, and `tools/dric-gl-version-ab.sh` is the instrument for that. |
| ~~`tools/patch-houdini-pools.py`~~ | Removed with the 2026-10-28 tool cleanup. The first pool patcher; `tools/patch-houdini-pool.py` replaced it, and the `--force-parallel` / `--capacity N` diagnostics it carried are recorded in [03](03-startup-timeout.md). |
| `tools/patch-houdini-pool.py` | **The patcher.** `--pool-b N` grows the pool-B workspace count, `--no-ring-path` disables the shared-ring translation path. It finds its sites **semantically**, so a new Intel blob can be patched without a fresh manual analysis; `--verify` re-checks a blob against the manifest it wrote. See [07](07-translation-mode-switch.md). |
| `tools/apply-houdini-patch.sh` | Produces the **static-patched** blob, for A/B testing against libnb. It writes **outside** the tree — the shipping blob is the unmodified donor now, and this script must never be able to put a patched blob where the donor belongs. |
| `tools/check-houdini-blob.sh` | Verifies that the blob in the tree is the **unmodified donor**. `build.sh android` calls it. |
| `libnb/tools/check-patches.py` | Verifies that **libnb's patch table still matches** the blob that ships — every site has to hold the byte the unpatched build has there. `build.sh android` calls it, so a new Intel blob fails the build instead of shipping an unpatched bridge. |
| `tools/houdini-donors.json` | The registry of every donor blob that has ever shipped, with the digests of the donor and of the patched result. |
| `tools/game-first-load.sh` | The acceptance instrument: launches one game, waits for Android's `Fully drawn` marker, and reports DRAWN+ALIVE / NEVER-DREW / DREW-THEN-DEADLOCK / KEYGUARD. `clear=none\|cache\|data`. |
| `tools/game-repeat-load.sh` | Repeats the first-try load N times and summarises the verdicts. |
| `android_17/device/aopc/aopc/libnb/` | **The native bridge that ships.** `libnb.so` is what ART loads (`ro.dalvik.vm.native.bridge=libnb.so`); it loads `libhoudini.so`, patches the three bytes of this page **in memory at load time**, and forwards every callback. The Intel blob therefore ships unmodified, and the patch lives in source with a table that says what each byte does. See `libnb/README.md`. |
| `tools/houdini-progress.sh` | Samples RSS and the contexts-ring read pointer, to tell "translating" from "stuck". |
| `tools/houdini-thread-dump.sh` | Dumps every native thread of a running game with `debuggerd -b`. |
| `tools/frida/houdini-mode-trace.js` | Frida script: hooks the pool initialiser, the dispatcher, the ring consumer, the mode check and the six mode-2 stores (located at runtime with `Memory.scan`). |
| `tools/frida/houdini-mode-pin.js` | Frida script: forces the translation-mode counter to a value read from the device — the control experiment that proves the counter is the cause. |

## Tooling constraint: no dynamic instrumentation inside a translated app

`com.rovio.baba` is **not** Frida-attachable (`frida.TimedOutError` waiting
for stop; reproducible through both the Python API and objection — see the
attach matrix in [`../18-frida.md`](../18-frida.md)). A Houdini process
cannot be attached to, so **objection cannot trace the translator** in the
translated app, and no amount of retrying changes that.

The instruments that do work are injection-free:

* `/proc/<pid>/mem` via `tools/houdini_addr.py` — read any global, safely.
* `debuggerd -b <pid>` — every thread's frame #00, without killing the app.
* **Targeted binary patches** — a 1-byte branch change is often a better
  experiment than a hook, and it cannot perturb the dynamic linker.

## Ground rules for this area

* **`objdump` on the raw donor file is the byte-accurate reference.** IDA's
  listing for this binary is de-obfuscated and occasionally disagrees with the
  bytes that actually execute.
* The donor contains **Tigress "Maze" data blobs** (e.g. the
  `_Maze_flags_start_64_…` symbol at `0x472ee0`). A linear `objdump` starting
  inside one desyncs for ~48 bytes; start at a real instruction boundary.
* **Never run two IDA instances on the same IDB.** Use the scratch copy at
  `/tmp/scratch.i64`.
* A **framework restart** (`adb shell stop; start`) is mandatory after any
  `libhoudini` bind-mount: apps are forked from zygote and inherit zygote's
  mapping, so a bind-mount alone leaves the old blob running.
* Plain `umount` returns `EBUSY` while the file is still mapped and the mounts
  **silently stack**. Use `umount -l` in a loop and verify the count.
