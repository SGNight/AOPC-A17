# 16 — The host's loader, and the Frida agent

**One page, one finding, and a correction.** The translator carries its own
copy of the Android linker. The **host's** `dlsym()` in a guest process is
**not** answered by it, the host's loader is **intact** in a guest process,
and the Frida agent's crash is therefore **not** the loader's fault. The
discriminator that does live in the translator's loader path, and what the
measurement says about it.

| | |
|---|---|
| **the crash** | `SIGSEGV`, `SEGV_MAPERR`, **fault addr `0x58`**, frame #00 in `/memfd:frida-agent-64.so` |
| **the faulting instruction** | `agent+0xf9d920` — `mov (%rdi),%rax` with `%rdi = 0x58` |
| **the agent's ELF** | carved out of the port's own frida-server (offset 9,148,556, 39,722,320 B, NDK r29, stripped) — **and it is the build that crashes**: the base computes the same twice |
| **the NULL** | the agent's **own object** at `NULL+0x58`, on its own module-list path — not the loader |
| **the chain the agent walks** | `dlsym(RTLD_DEFAULT,"exit")` → `dladdr()` → `dlopen()` → `dlsym(handle,"dl_iterate_phdr")` |
| **the translator's own linker** | `dlopen` at `+0x3147b0`, `dlsym` at `+0x314ca0`, `dlclose` at `+0x314fa0` |
| **the discriminator in that path** | a **per-thread state** at **TLS+0x20**, set to **6** around the donor's `dlsym` |
| **the measurement** | the host's loader is **intact** in a guest process: the chain above **works** |
| **the patch** | **none** — the loader patch stays **withdrawn** |

## The translator's loader path, as IDA reads it

The donor is a whole linker: it carries `CANNOT LINK EXECUTABLE`, `error
linking namespaces`, `libsigchain.so`, `LD_LIBRARY_PATH`, `__cfi_init`
and its own `dlsym()` with its own error strings — **"dlsym symbol name is
null"** (`0x5020b2`) and **"dlsym failed: invalid handle: %p"**
(`0x5020cc`). Three entry points, all in the same place:

| | |
|---|---|
| `0x3147b0` | the donor's `dlopen` ("dlopen enter, name: %s; flag: %d") |
| `0x314ca0` | the donor's `dlsym` |
| `0x314fa0` | the donor's `dlclose` |

**The donor's `dlsym` is reached through exactly two callers**, both
wrappers around the same body:

```
0x314c20  sub_314C20   the wrapper
0x315030  sub_315030   the same wrapper, one instruction different
```

and both of them mark the call, on the **thread's own state**:

```c
int saved = *(_DWORD *)(tls_block + 32);     // the donor's per-thread state
*(_DWORD *)(tls_block + 32) = 6;             // "inside the linker"
v = sub_314CA0(handle);
*(_DWORD *)(tls_block + 32) = saved;         // and back
```

The field at **TLS+0x20** is a per-thread state with a small value space:
**2** is written by 789 functions, **3** by 329, **5** by 83, **0** by 22,
**6** by 14 (the two wrappers among them), and **4** and **7** by one each;
the readers compare it against **8**. It is the translator's own "what
am I doing" word, not a host/guest flag.

**⇒ the host/guest discriminator in the loader path is the per-thread state
at TLS+0x20.** The guest's `dlsym` arrives through the translator's own
linker (the state says 6); a host call would arrive without it.

## What the measurement says about that discriminator

**The host's `dlsym` never reaches the donor's linker at all**, so there is
nothing to discriminate. Three measurements, on the port, 2026-12-23:

**1. The donor does not hijack the host's loader code.** In a running guest
app process (`com.panda.mouse`), the host's `linker64` (512 KB of
`r-xp`) and the host's `libdl.so` (4 KB of `r-xp`) were read out of
`/proc/<pid>/mem` and compared with the files on disk:

```
linker64  mapping eec48c0e…28  file  eec48c0e…28   (the same)
libdl.so  mapping 625c8c41…e4  file  625c8c41…e4   (the same)
```

**Byte-identical.** The donor patches the linker's *data* (it says so
itself: "mprotect x86 linker(%p), skipped"), but its **code** is the
host's, and the host's `dlsym` is the host's.

**2. The chain the agent walks works, in the guest process.** The shim now
asks the question itself, once per process, at the bridge's `initialize`
(`src/nb_loader.cpp`), and the answer is in logcat:

```
libnb: loader probe: dlsym(RTLD_DEFAULT, "exit") = 0x781e718c4390
libnb: loader probe: dladdr -> /apex/com.android.runtime/lib64/bionic/libc.so
libnb: loader probe: dlopen(/apex/…/bionic/libc.so) = 0x9fbacddfbfc1f89d (ok)
libnb: loader probe: dlsym(handle, "dl_iterate_phdr") = 0x781e6d295070
```

The host's libc is what the default handle answers, `dladdr` reports the
host's libc, the `dlopen` succeeds, and `dl_iterate_phdr` is **there**.
The same chain works in a plain host process with the donor preloaded, and
in the exec path (an arm64 guest under the translator).

**3. The agent still dies.** With the shim that says all this installed, the
attach still fails — *"process with pid 4550 either refused to load
frida-agent, or terminated during injection"* — and the tombstone is the
same one: `fault addr 0x58`, `rip = agent+0xf9d920`, frame #01 at
`agent+0xf9d5af`.

**⇒ the agent's crash is not the host's `dlsym`.** The loader is healthy;
something else in the agent's own start-up is not.

## What the patch was, and why it stays withdrawn

The patch of 2026-12-23 took the donor's **default-handle** branch over
(`0x314ddb`, thirteen bytes: `test %r13,%r13 / je 0x314ec4 / lea
0x28(%rsp),%rsi`) and answered it from the host's loader, for every
caller. Installed on the port, it **killed every arm64 app**: the guest
calls `dlsym(RTLD_DEFAULT, …)` too, and a translated guest that gets a
host address traps (`fault addr 0xdead1007`, a write).

The rule was wrong, and now the measurement says the **site** was wrong as
well: the host's `dlsym` does not travel that path. So the patch is
**out of the series** and stays out, and the site it patched is left alone.

## The agent's own module list, and the NULL at NULL+0x58

**The item this page left open is now measured.** The agent's ELF was lifted
out of the frida-server the port runs, and IDA read the crash chain in it.

### The agent that runs on the port

The server the port runs is `/data/local/tmp/.aopc/svc`, sha256
`1c32715d6c00fb16a80cc5578625c0c194dbed12dd9d9623018e74c7764733c4`,
171,811,832 B — the pin in [18-frida](../18-frida.md). The **agent is inside
it**: an ELF at file offset **9,148,556**, **39,722,320 B**, *ELF 64-bit LSB
shared object, x86-64, for Android 21, built by NDK r29*, stripped (it
carries the string `libfrida-agent-raw.so`).

**And it is the build that crashes.** The guest tombstone of 2026-12-23
18:25:39 gives `rip = 0x71aeeaa75920` and frame #01 `= 0x71aeeaa755af`;
subtracting the file's own offsets gives the **same base twice**:

```
rip        - 0xf9d920 = 0x71ae9ab08000
frame #01  - 0xf9d5af = 0x71ae9ab08000
```

So the offsets below are the offsets that run.

### The crash, re-measured

```
signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), fault addr 0x0000000000000058 (read)
Cause: null pointer dereference
com.panda.mouse (pid 4606), tid 10423

rdi 0000000000000058   r14 0000000000000058   r15 0000000000000000   rbx 0000000000000000
#00 agent+0xf9d920   #01 agent+0xf9d5af
```

### The chain, as IDA reads it

| agent offset | what it is |
|---|---|
| `0xf9d920` | `mov (%rdi),%rax / test %rax,%rax / je` — a **get-or-initialise on a cell**: if the cell is set, return it; otherwise compute it and `lock cmpxchg` it in |
| `0xf9d5a6` | the wrapper around it — `%rdi` goes through **unchanged**, and the lock is taken at `0xf9d5b8` |
| `0xe152cb`, `0xe15315`, `0xe15491` | the **three** places that form the cell's address: `lea 0x58(%rdi),%r14 / mov %r14,%rdi / call 0xf9d5a6` — **the object at `%rdi`, plus 0x58** |
| `0xe152cb` | the accessor: after the lazy init it calls `*(obj+0x38)(obj, obj+0x40)` and caches the result at `obj+0x68`, behind the flag at `obj+0x70` |
| `0xe15406` | the constructor that fills the object's function table (`[rdi+0x10]` … `[rdi+0x70]`) — so `0xe156d5` is a **virtual method at slot 0x70** |
| `0xe156d5` | that virtual method: it compares its first argument with `0xe104b9()` and, when they differ, **hands the argument to `0xe152cb` with no null check** |
| `0xe104b9` | `0xe1186a()` then `[rax+8]` — the list's **second entry** |
| `0xe1186a` | **the list builder**: once-initialised (`qword_25E9A10`); it parses **`/proc/self/maps`** (the line whose start address equals the main module's base, with `"%*x-%*x %*c%*c%*c%*c %*x %*s %*d %[^\n]"`), reads **`/proc/self/cmdline`**, and walks the argv entries |
| `0xe104e8` | the name walk: `strcmp` over the names in that list, then `dlsym(RTLD_DEFAULT, name)` |
| `0xe1536c` | the agent's own `dlsym` wrapper: the pointer is a global (`dlsym_ptr`), and since `0xe10439` returns 0 it always takes the slow path (`0xe108be`) |
| `0xe11397` | the "locate the libc" helper: it calls the list builder **first**, then names `dl_iterate_phdr` (`0x21a6a0`) at `0xe115a7` |

### What that says

**The NULL is the agent's own object.** The cell that faults is at
**NULL+0x58**: the object the accessor was handed is **null**, and the agent
forms the cell as `object + 0x58` before it asks for the lazy value.
Exactly three places in the agent build that pointer, all with the same
shape, and the crash's registers are that shape exactly — `%rdi = %r14 =
0x58` is what `lea 0x58(%rdi),%r14 / mov %r14,%rdi` leaves behind when
`%rdi` is 0.

**The loader is not on this path.** The chain touches the agent's **own
module list** — built from `/proc/self/maps` and `/proc/self/cmdline` —
and not the translator's linker. The host's `dlsym` is healthy in a guest
(measured above), and the faulting code contains no reference to it.

### The guest and the host are not the same input

The attach works against a **host** process (system_server: five hooks,
59 hits, the earlier round) and dies against a **guest**. The two inputs
the list builder reads are measurably different:

| | host (system_server) | guest (com.panda.mouse) |
|---|---|---|
| `/proc/self/maps` | 4,000-odd lines | **4,195** lines, **382** distinct `.so` |
| the guest's own arm64 libraries | none | **55 mappings** of `/system/lib64/arm64/*.so` (`libdl.so`, `ld-android.so`, …) at the translator's `0x4000200…` region |
| `/proc/self/cmdline` | `system_server` | `com.panda.mouse` |
| the main module | `/system/bin/app_process64`, the same first mappings as the guest | the same |

So the guest's map carries **55 mappings the host's does not** — the
translator's arm64 guest libraries — and they are the first difference to
test against the list builder.

### What is not claimed

- **Not the agent's upstream names.** The agent is stripped; IDA gives
  addresses and shapes, not the names Frida gives them.
- **Not why the object is null.** The virtual method's caller is deeper in
  the chain, and the list's own contents in a guest have not been dumped —
  the agent dies before it can report them. The **55 arm64 mappings** are
  the first difference to test, not a cause.
- **Not that the agent would survive a guest** if that object were non-null.
  The fault is downstream of it.

## What is not claimed

| | |
|---|---|
| **not claimed** | that the agent survives a guest — it does not, and the loader is not the reason |
| **not claimed** | that the per-thread state at TLS+0x20 is a host/guest flag — it is the translator's own state, and the wrappers set it for **every** caller |
| **not claimed** | that the donor never touches the host's loader — it patches the linker's **data**; what is measured is that its **code** is untouched, and that the host's chain works |
| **the agent's own module list** | **looked at**: the agent was lifted out of the port's frida-server and read with IDA — the lazy initialiser at `agent+0xf9d920` reads a cell at **NULL+0x58**, because the **object** it was given is null; the list itself is built from `/proc/self/maps` and `/proc/self/cmdline` |

## The harness

**Python, not JavaScript, on the host side.** `frida-python` 17.24.3 drives
the port over the adb transport (`frida.get_device("192.168.31.182:33445")`);
JavaScript stays only where Frida requires it, in the in-target payload.
Two traps this page's run kept hitting: the frida-server's injector **wedges
after a guest crash** (`frida.TransportError: timeout was reached` — both
the CLI and the Python API), and `./tools/frida/frida.sh restart` clears it.
