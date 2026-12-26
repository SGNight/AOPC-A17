# 18 — Frida on this port

**One page, one command.** What Frida can and cannot do on this port, the
three landmines that make a run fail, and the script that measures it — so a
question about Frida is answered in one command instead of thirty payloads.

| | |
|---|---|
| **the one script** | [`tools/frida/frida-guest-check.sh`](../tools/frida/frida-guest-check.sh) — runs the whole experiment and prints the verdict |
| **the one server** | [`tools/frida/frida.sh`](../tools/frida/frida.sh) — `up`/`down`/`status`/`ps`/`trace`/`repl`/`run`/`objection` |
| **the client** | [`tools/frida/frida-run.py`](../tools/frida/frida-run.py) — the standalone JS runner |
| **the instrument that works** | [`tools/frida/frida-guest-check.sh`](../tools/frida/frida-guest-check.sh) — it puts the agent in place before the anti-cheat scans |

## The one command

```bash
./tools/frida/frida-guest-check.sh
```

It does the only experiment worth doing on this port, and it does it **with a
control**:

| half | what it does | what it answers |
|---|---|---|
| **B** | the agent against `system_server`, with real hooks installed | is the agent itself healthy? |
| **A** | a **zero-hook** payload attached to the game | is it the agent's *presence* that kills a guest? |

A crash without the control only says "something failed". With it, the crash
says **which thing**.

## The verdict

Measured on the port, 2026-12-02, kernel
`7.3.7-android17-9-00042-GSM.gc2a9c6a6d4b9-abi64`:

| | result |
|---|---|
| **A — the control against Call of Duty: Mobile** | the game is **dead at t=2 s**: `SIGSEGV`, `SEGV_MAPERR`, **fault addr `0x58`** (a null read), **frame #00 in `/memfd:frida-agent-64.so`**, 13 frames in the crashing thread's backtrace and **12 of them in the agent's own mapping**. The injector says only *"process with pid N either refused to load frida-agent, or terminated during injection"* |
| **B — the same agent against `system_server`** | **all thirteen hooks** of the ported bypass script install and the event loop answers for 40 s (the script's own payload installs 5 hooks and the event loop answers) |
| **⇒** | it is the **agent's presence** in a Houdini guest process that kills it — not a hook, and not the script. **Frida is out for a game on this port** |

The same crash, byte for byte, comes from a payload that installs **nothing**:
the same fault address, the same `rip` offset `0xf9d920`, the same
registers, the same 13 frames. A patched ("undetected") server only renames
the mapping (`/memfd:jit-cache`); it does not change the outcome.

**And the "undetected" forks are not a way in here.** The fork that is
asked about most — `zer0def/undetected-frida` (a merge of
`strongR-frida-android` and `Florida`, shipped as a Magisk/KSU module) —
works on the **naming**: the agent's mapping is called `/memfd:jit-cache`
instead of `/memfd:frida-agent-64.so`, and its strings are patched. The
port's measurement is not about a name: the crash is the agent's
**presence** in a Houdini guest process, and the **zero-hook control**
reproduces it byte for byte. A renamed mapping is still a mapping, so the
fork changes what the anti-cheat can *read* and not what the translator can
*survive*. **For a game on this port it buys nothing** — and it is not a
route to the anti-cheat work either: the fast way into `libanogs.so` is
**IDA** (the library is analysed at `out/codm/lib/libanogs.so.i64`, with
the addresses in [the single CODM page](codm/README.md)), and
**jadx** for the Java side. The module's own census is the third instrument,
and it is the only one that runs *in* the game.

**⇒ The only instrument that can be in place before the anti-cheat scans is
the module** (`tools/aopc-spoof`): a zygisk module is loaded into the app's
process before the app's first instruction, and nothing else here is.

## What Frida *can* do here

Frida works on this port. SELinux is already permissive on the cmdline and
`frida-server` runs as uid 0 — no KernelSU grant, no Magisk switch.

| Target | Result |
|---|---|
| `system_server` | ✅ the Java bridge, hooks install |
| `com.android.launcher3` | ✅ |
| `com.android.systemui` | ✅ |
| a normal x86_64 app | ✅ |
| **an arm64 game (a Houdini guest)** | ❌ **the agent kills the guest** — see above |

## The three landmines

### 1. The agent's presence kills a Houdini guest

The crash above. It happens **at any attach time**, with any payload, and the
tombstone is the evidence: the faulting frames are the agent's own mapping.

### 2. Attaching too early to a Houdini app

Attaching while Houdini is still initialising kills the process with a
*different* signature, and it looks like a game crash:

```
F DEBUG: #00 pc ...  /apex/com.android.runtime/bin/linker64 (__dl_solist_get_head()+0)
F DEBUG: #01 pc ...  /system/lib64/libhoudini.so
```

`libhoudini` walks the linker's `so_list` when the guest libraries load, and
the agent is an extra entry in that list. `tools/game-launch.sh` therefore
**waits for Houdini before it attaches** (`--no-houdini-gate` to skip it,
`--houdini-settle N` to widen the window). Attaching *after* Houdini has
settled does not trip it — but see landmine 1.

### 3. A spawn, or the server's preload, poisons the zygote

**A SIGSEGV with `SEGV_ACCERR` in `/system/lib64/libstagefright.so` (or
`libmedia.so`) is not a bug in the app** — it is the zygote's own text page,
made unwritable by an injector. Three things cause it, and none of them
needs the app to do anything: a frida **spawn** (`frida -f`), the
frida-server's **preload** (the server's own startup), and **NeoZygisk**'s
zygote injection. **Never attach to `zygote64`**, and **reboot the port
before trusting a run** that shows that signature. The measurement is in the
port's log (`docs/log.md`, 2026-11-01).

## When the server's injector goes bad

```
Failed to attach: unexpected crash while trying to allocate memory
```

This is **not** a Frida bug, not a kernel bug and not a target bug: frida
17 keeps the injector in a separate helper process, and a server whose helper
has gone bad still serves **enumeration** perfectly while every **attach**
fails. `frida.sh down` sends `SIGTERM`, the server closes its socket but
lingers as a live pid, and the old `up` trusted `pidof` — so it did
nothing and every attach failed until the port was rebooted.

**The rule:** if frida reports *"unexpected crash while trying to allocate
memory"*, run `./tools/frida/frida.sh up` — it replaces a server that does not
answer. If that does not do it, **reboot the port**. Do not debug the
kernel, do not retry, do not change the frida version. And **never
`kill -9` a frida-server that is still serving**: taking a live server down
under a live zygote is how the framework goes with it.

## Two traps that make a working Frida look broken

**Frida 17 removed three APIs** the old scripts use — `Module.findExportByName`,
`Module.findBaseAddress`, `Memory.readCString`/`readUtf8String`/`writeUtf8String`.
Every hook that calls one of them fails to **install**, silently, and "nothing
happened" looks exactly like "the check does not fire". The replacements are
`Module.getGlobalExportByName()` and the pointer methods
(`ptr.readUtf8String()`).

**`-q` is not a liveness test.** It quits as soon as the expression is
evaluated, so the agent's event loop never gets a turn and the timer never
fires. Keep the CLI alive (feed it stdin, or use `-l` with a script) — and
hook a function the target actually calls.

## Recipes

```bash
export ADB_SERIAL=192.168.31.182:33445

# the repo does not fetch the server: put the pinned build (the sha256 is
# under "The pins" below) at out/frida/frida-server, or point
# AOPC_FRIDA_SERVER at another build
./tools/frida/frida.sh up                     # adb root, push if changed, start
./tools/frida/frida.sh status                 # pid, version, log tail
./tools/frida/frida.sh ps                     # process list
./tools/frida/frida.sh trace -i open -n com.android.launcher3
./tools/frida/frida.sh run <pid> hook.js      # a JS file, Java bridge wired up
./tools/frida/frida.sh objection -n com.android.launcher3 run env
./tools/frida/frida.sh down                   # stops it AND takes the binary away
```

Anything unrecognised is passed straight to `frida`/`frida-ps`/`frida-trace`
with the device already selected.

## The pins

frida **17.24.3**, `android-x86_64` (an app process here is arm64 in intent
and x86_64 at the OS level — houdini translates the guest inside an otherwise
normal x86_64 process, so the x86_64 server is the one that attaches):

```
xz     sha256 44aead87103ab9738771e5eff659640fb6bf566fe83b8629444c1be99f87ce68
binary sha256 1c32715d6c00fb16a80cc5578625c0c194dbed12dd9d9623018e74c7764733c4
size  171,811,832 B
```

**The repo does not fetch it.** The binary is expected at
`out/frida/frida-server` (the default `frida.sh` pushes), and
`AOPC_FRIDA_SERVER` points `frida.sh` at any other build. The pin is
written down so that a build is **checked**, not **assumed**.

The client is a python3.11 venv (python3.14 is the host default and is not
what the scripts use):

```bash
python3.11 -m venv ~/.venvs/frida
~/.venvs/frida/bin/pip install 'frida==17.24.3' frida-tools objection
```

## Why host-side only

`frida-server` gives root-level ptrace into any process. Shipping it would
put a root instrumentation daemon listening on TCP 27042 on every flashed
device. Instead `tools/frida/frida.sh up` pushes it to `/data/local/tmp` and
starts it detached; **a reboot removes it**. There is no `Android.bp` module
and no init service.

**The server's own file is a detection surface**: ACE reads four paths for
it (`/data/local/tmp/frida-server`, `/data/local/tmp/re.frida.server`,
`/system/bin/frida-server`, `/data/local/tmp/12re.34frida.56server78`), so
`frida.sh down` **moves the binary** out of the default path instead of only
stopping the process. A stopped server whose file is still on the disk is
still a file the game can open, read and name.

**Where "out of the way" has to be, measured 2026-12-05.** The old hiding
place was `/data/local/tmp/aopc-no-frida/`, and it was **0777** — so every
app could list it and read the names `frida-server`, `gadget-x86_64.so`
and `aopc-svc` out of it. `/data/local/tmp` itself is `drwxrwx--x`, so an app
cannot *list* it, but it can traverse a name it knows. The hiding place is
now **`/data/local/tmp/.aopc`, mode 0700, with neutral names** (`svc`,
`svc-a64`, `gadget.so`): a dot-named directory an app cannot enter, and no
file in it says what it is. `tools/frida/frida.sh` pushes and sweeps there.

**And a running server is a detection surface in the process name.** The
arm64 build's own cmdline was

    /system/bin/aopchd64 ./frida-server-arm64 ./frida-server-arm64 -l 127.0.0.1:27044

which is what any guest can read out of `/proc`. So: **no server runs while
a game runs**, and the name it runs under is the neutral one.

**The arm64 server under libhoudini: it loads, it runs, and it cannot
inject.** (2026-12-05.) The port's `binfmt_misc` points `arm64_exe` at
`/system/bin/aopchd64`, so the arm64 `frida-server` binary is executed by
the translator — the process's cmdline names `aopchd64`, and the server runs,
binds its port and answers RPC. It is still useless for the job:

| what | the arm64 server (a houdini guest) | the x86_64 server (the port's own) |
|---|---|---|
| enumerate processes | `unable to load libart.so: dlopen failed` | the same error — that is the port, not the arch |
| attach | `unable to perform ptrace getregs: Device or resource busy` — **against a plain `sleep`**, so not the anti-cheat | `tools/frida/frida.sh check` **passes** (it attaches to system_server) |

⇒ **The arm64 server gives no internal mapping of the houdini games**: the
agent never gets in. And even when it does get in (with the x86_64 server),
what it sees is the **host** process — and the agent's presence is what kills
a houdini guest (see above). The fast route into the anti-cheat stays **IDA
+ jadx + the module's census**.

## The guest-side agent: an arm64 app that loads the gadget from ART

**The release ships no application.** The GitHub release (17.31.0,
2026-12-05) carries, for Android, `frida-gadget-<v>-android-arm64.so`,
`frida-server-<v>-android-arm64` (an executable), `frida-inject`,
`frida-portal` and the devkits — and the same set for every other
platform. **There is no APK to install.** The only one of those that ART
can load is the **gadget**, and the release's own documentation says the
binary **may be named anything**, which is the whole point of it.

**So an app can carry the agent itself.** A minimal arm64-v8a APK whose only
native library is the gadget, loaded by the app's own Java code with
`System.loadLibrary("probe")`, goes through the port's native bridge
(`libnb.so`) into **libhoudini** — the ART path a real game uses for its
own native code — and the gadget's JavaScript then runs **inside the
translated guest**. Measured on the port (2026-12-05):

- `Process.arch` is `arm64` and `Process.enumerateModules()` returns the
  **guest's** eleven modules, every one under `/system/lib64/arm64/`;
- `dl_iterate_phdr`, **called from inside the guest**, returns the guest
  linker's own list — the same eleven plus the app's own library;
- so the agent sees what a game sees, which the x86_64 server (the host
  process) and the arm64 server (which cannot even attach) never did.

**Two port facts decide how it is driven.** An app on this port **cannot
open a socket without the inet group**: without gid 3003 both the gadget's
`socket()` and a plain Java `ServerSocket` answer **EPERM**, so the
**listen** interaction cannot start and the **script** interaction (the
gadget loads a JS file at startup and the script writes its own report) is
the one that works. And the config file must be named like the binary with
`.config`: `libprobe.so` needs `libprobe.config.so` beside it, because
the package manager only copies `lib*.so` out of the app's `/lib`.

**The trap.** Enumerating the guest's own libc (`enumerateExports()` over
~3000 symbols) **inside the guest killed the process** — houdini
backtraces with the program counter inside the gadget. The light
operations (`dl_iterate_phdr`, `open`/`read`, the property reads, the
directory listings) are fine. It is the ELF-parsing work that is unsafe in
a translated guest, which is the same class of problem as the agent's
presence killing a guest from the outside.

**The instrument and the measurements** are in
[the single CODM page](codm/README.md),
and the probe itself is in
[the AOPC Build Tester](../aopc-build-tester/).
The gadget is **not** in the tree — it is a download, and its version has to
match the client's (the port's client is **17.24.3**).

## The port's answer, measured again on 2026-12-23

The port came back from the storage failure, and the whole Frida story was
re-measured with the repo's own tooling.

**The server on the device was a truncated file.** The push had been cut
short by the USB abort: 71,303,168 of 171,811,832 bytes, sha256
`97470bff…` where the pin says `1c32715d…`. It was re-pushed in 16 MiB
chunks, each chunk verified **on the device** before the next one, and the
joined file verified whole against the pin above. **A file that is the
wrong size is not a Frida problem; it is a transfer problem, and the
digest is what says so.**

**The tooling could not run on this port at all, and now does.** Two
defects, both in the scripts and both fixed:

| defect | what it did |
|---|---|
| `X86_ROOT` was one directory short (`/..` where the script lives in `tools/frida/`) | the server was looked for at `tools/out/frida/frida-server`, so `up` died before it did anything |
| the root check demanded `adb root` | this port's adbd refuses it — its root is `su 0` — so the script died before it started anything |

The root now goes through one helper (`root_sh`): a phone's `adb root`
still works, and this port's `su 0` is used instead. The push lands in a
staging path and root moves it into the hidden directory, because the
shell cannot write into a 0700 directory. `./tools/frida/frida.sh up`
answers `ok frida-server running and answering`, `status` answers `ok
frida-server pid … (17.24.3)`, and the server runs as **root** with
`--disable-preload` under its neutral name at `/data/local/tmp/.aopc/svc`.

**The controlled experiment, today.** `tools/frida/frida-guest-check.sh`:

| half | today |
|---|---|
| **B** — the agent against `system_server` | **5 hooks installed, 59 hits in the window** |
| **A** — the zero-hook control against CODM | the guest dies: `SIGSEGV`, `SEGV_MAPERR`, **fault addr `0x58`** |

Same verdict as 2026-12-02, same fault address.

**And the crash is the translator, not the port's arming.** It reproduces
in an **unarmed** arm64 app (`com.panda.mouse`) exactly as it does in the
armed game, by **attach** and by **spawn**, with the same fault address and
the same `rip` page offset every time. So neither the path policy nor the
identity is in this path: what the translator cannot survive is **an x86_64
library injected into a translated process**.

**One measurement is weaker than it looks.** Today's tombstone prints
`frame #00 is in <unknown>` and the script reports `0 of them in the
agent's own mapping`. That is the tombstone's **map section**, not the
crash: the port gives every process 391 property areas, and they fill the
1965-entry cap before the libraries are printed, so the crashing page is
not in the map at all. The 2026-12-02 run had the frames in the agent's own
mapping; the signal, the fault address and the page offset are the same
either way.

**What still stands.** Frida is out for a game on this port. The route into
the anti-cheat stays **IDA + jadx + the module's census**, and the only
instrument that can be in place before the anti-cheat scans is the module
(`tools/aopc-spoof`). The guest-side gadget still works **from inside an
app** — the Build Tester carries it and sees the guest's own modules — but
for CODM the gadget has to come from outside the app, and the port's path
policy hides `/data/local/tmp` from an armed package.

## The trace, and what the measurement says

The crash above was traced on 2026-12-23, and the trace pointed at the
translator's **own linker**: the translator carries a copy of the Android
linker, and the Frida agent locates the host's libc with
`dlsym(RTLD_DEFAULT,"exit")` → `dladdr()` → `dlopen()` →
`dlsym(handle,"dl_iterate_phdr")`, so the chain was believed to die at its
first step, and the agent dereferences the NULL: `agent+0xf9d920`,
`mov (%rdi),%rax` with `%rdi = 0x58`.

**The step that dies is not the loader's, and the measurement says so.**
On the port, the host's `linker64` and `libdl.so` are **byte-identical to
the files on disk** in a guest process — the translator does not hijack the
host's loader code — and the chain above **works** there: the host's libc
is what the default handle answers, `dladdr()` reports the host's libc
path, the `dlopen()` succeeds and `dl_iterate_phdr` is there. The shim
says so itself, once per process (`libnb: loader probe: …`).

So the patch that took the translator's branch over
(`libhoudini.so+0x314ddb`) is **withdrawn**: it broke every arm64 app on
the port, and the site turns out to be a path the host never takes. The
page is [16](libhoudini/16-the-host-s-loader-and-the-frida-agent.md).

**The agent still fails to load in a guest** — the same tombstone, the same
fault address — so the crash is **not** the loader's. **And it is not the
agent's libc lookup either:** the agent's ELF was lifted out of the port's
own frida-server and read with IDA, and the NULL is the agent's **own
object** at `NULL+0x58` — its own module list, built from
`/proc/self/maps` and `/proc/self/cmdline`, whose guest map carries
**55 arm64 mappings** the host's map does not. The chain is in page
[16](libhoudini/16-the-host-s-loader-and-the-frida-agent.md).
