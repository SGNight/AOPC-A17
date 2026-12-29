# Frida on AOPC

Frida works on AOPC for system and native x86_64 processes, but its agent cannot be injected into a Houdini-translated ARM64 game. This page records the measured evidence, the failure modes, the tooling commands, and the only instrumentation path that can run inside a game before the anti-cheat scans.

| Tool | Purpose |
|---|---|
| [`tools/frida/frida-guest-check.sh`](../tools/frida/frida-guest-check.sh) | Runs the controlled experiment and prints the verdict |
| [`tools/frida/frida.sh`](../tools/frida/frida.sh) | Server control: `up`, `down`, `status`, `ps`, `trace`, `repl`, `run`, `objection` |
| [`tools/frida/frida-run.py`](../tools/frida/frida-run.py) | Standalone JavaScript runner |

## The controlled experiment

```bash
./tools/frida/frida-guest-check.sh
```

The script compares two halves:

| Half | What it does | What it answers |
|---|---|---|
| B | Attaches the agent to `system_server` and installs real hooks | Is the agent itself healthy? |
| A | Attaches a zero-hook payload to the game | Does the agent's presence alone kill a guest? |

A crash without the control only shows that something failed. The control isolates the cause.

## Verdict

Measured on 2026-12-02 with kernel `7.3.7-android17-9-00042-GSM.gc2a9c6a6d4b9-abi64`:

| Case | Result |
|---|---|
| A: control payload against Call of Duty: Mobile | The game dies at about 2 seconds: `SIGSEGV`, `SEGV_MAPERR`, fault address `0x58` (a null read), frame `#00` in `/memfd:frida-agent-64.so`, 13 frames in the crashing thread and 12 inside the agent's own mapping. The injector reports only: "process with pid N either refused to load frida-agent, or terminated during injection" |
| B: same agent against `system_server` | All 13 hooks of the bypass script install and the event loop answers for 40 seconds. The script's own payload installs 5 hooks and the event loop answers |
| Conclusion | The agent's presence in a Houdini guest process kills it, not a hook and not the script |

A payload that installs nothing produces the same crash byte for byte: same fault address, same `rip` offset `0xf9d920`, same registers, same 13 frames. A patched "undetected" server only renames the mapping to `/memfd:jit-cache`; it does not change the outcome.

The undetected forks do not provide a workaround. `zer0def/undetected-frida` (a merge of `strongR-frida-android` and `Florida`, shipped as a Magisk/KernelSU module) changes the mapping name and patches strings. The crash is caused by the agent's presence in a Houdini guest, and the zero-hook control reproduces it. Renaming the mapping changes what an anti-cheat can read, not what the translator can survive.

For anti-cheat work, use IDA on `libanogs.so` (analysed at `out/codm/lib/libanogs.so.i64`, with addresses in [the single CODM page](codm/README.md)) and jadx for the Java side. The AOPC identity module's census is the only instrument that runs inside the game.

The only instrument that can be in place before the anti-cheat scans is the module (`tools/aopc-spoof`). A Zygisk module is loaded into the app's process before the app's first instruction; nothing else on AOPC is.

## What Frida can do

SELinux is permissive on the kernel command line and `frida-server` runs as uid 0, so no KernelSU grant or Magisk switch is needed.

| Target | Result |
|---|---|
| `system_server` | Works: Java bridge and hooks install |
| `com.android.launcher3` | Works |
| `com.android.systemui` | Works |
| A normal x86_64 app | Works |
| An ARM64 game (a Houdini guest) | Fails: the agent kills the guest |

## Failure modes

### Agent presence kills a Houdini guest

The crash occurs at any attach time and with any payload. The tombstone shows faulting frames inside the agent's own mapping.

### Attaching before Houdini settles

Attaching while Houdini is still initialising kills the process with a different signature:

```
F DEBUG: #00 pc ...  /apex/com.android.runtime/bin/linker64 (__dl_solist_get_head()+0)
F DEBUG: #01 pc ...  /system/lib64/libhoudini.so
```

`libhoudini` walks the linker's `so_list` as guest libraries load, and the agent is an extra entry in that list. `tools/game-launch.sh` waits for Houdini before attaching. Use `--no-houdini-gate` to skip the wait or `--houdini-settle N` to widen the window. Attaching after Houdini settles avoids this failure but still hits the agent-presence crash.

### Zygote corruption from spawn, preload, or NeoZygisk

A `SIGSEGV` with `SEGV_ACCERR` in `/system/lib64/libstagefright.so` or `/system/lib64/libmedia.so` is not an app bug. It is the zygote's own text page made unwritable by an injector. Three sources cause it:

- a Frida spawn (`frida -f`);
- the Frida server's preload;
- NeoZygisk's zygote injection.

Never attach to `zygote64`. Reboot the machine before trusting a run that shows this signature. The measurement is in `docs/log.md`, 2026-11-01.

## Server injector failures

```
Failed to attach: unexpected crash while trying to allocate memory
```

This is not a Frida, kernel, or target bug. Frida 17 keeps the injector in a separate helper process. A server whose helper has gone bad still serves enumeration while every attach fails. `frida.sh down` sends `SIGTERM`; the server closes its socket but can linger as a live pid. An older `up` trusted `pidof`, did nothing, and every attach failed until reboot.

If Frida reports "unexpected crash while trying to allocate memory", run `./tools/frida/frida.sh up`. It replaces a server that does not answer. If that fails, reboot the machine. Do not debug the kernel, retry, or change the Frida version. Never `kill -9` a Frida server that is still serving: taking a live server down under a live zygote can take the framework with it.

## Frida 17 API traps

Frida 17 removed three APIs used by older scripts:

- `Module.findExportByName`
- `Module.findBaseAddress`
- `Memory.readCString`, `readUtf8String`, `writeUtf8String`

A hook that calls a removed API fails to install silently, so "nothing happened" looks like "the check did not fire". Use `Module.getGlobalExportByName()` and pointer methods such as `ptr.readUtf8String()`.

`-q` is not a liveness test. It quits as soon as the expression is evaluated, so the event loop never runs and timers never fire. Keep the CLI alive by feeding it stdin or using `-l` with a script, and hook a function the target actually calls.

## Commands

```bash
export ADB_SERIAL=192.168.31.182:33445

# The repository does not fetch the server. Put the pinned build at
# out/frida/frida-server, or point AOPC_FRIDA_SERVER at another build.
./tools/frida/frida.sh up                     # adb root, push if changed, start
./tools/frida/frida.sh status                 # pid, version, log tail
./tools/frida/frida.sh ps                     # process list
./tools/frida/frida.sh trace -i open -n com.android.launcher3
./tools/frida/frida.sh run <pid> hook.js      # JS file with the Java bridge wired
./tools/frida/frida.sh objection -n com.android.launcher3 run env
./tools/frida/frida.sh down                   # stop and remove the binary
```

Unrecognised arguments are passed to `frida`, `frida-ps`, or `frida-trace` with the target already selected.

## Pinned versions

Frida **17.24.3**, `android-x86_64`. An app process is ARM64 in intent and x86_64 at the OS level: Houdini translates the guest inside an otherwise normal x86_64 process, so the x86_64 server is the one that attaches.

```
xz     sha256 44aead87103ab9738771e5eff659640fb6bf566fe83b8629444c1be99f87ce68
binary sha256 1c32715d6c00fb16a80cc5578625c0c194dbed12dd9d9623018e74c7764733c4
size  171,811,832 B
```

The repository does not fetch the binary. The default path is `out/frida/frida-server`; `AOPC_FRIDA_SERVER` points `frida.sh` at another build. The pin exists to verify a build, not assume it.

The client is a python3.11 virtual environment (the system default is python3.14 and is not what the scripts use):

```bash
python3.11 -m venv ~/.venvs/frida
~/.venvs/frida/bin/pip install 'frida==17.24.3' frida-tools objection
```

## Why the server is not shipped in the image

`frida-server` gives root-level ptrace access to any process. Shipping it would put a root instrumentation daemon listening on TCP 27042 on every installed system. Instead `tools/frida/frida.sh up` pushes it to `/data/local/tmp` and starts it detached; a reboot removes it. There is no `Android.bp` module and no init service.

The server file is a detection surface. ACE checks four paths:

- `/data/local/tmp/frida-server`
- `/data/local/tmp/re.frida.server`
- `/system/bin/frida-server`
- `/data/local/tmp/12re.34frida.56server78`

`frida.sh down` therefore moves the binary out of the default path instead of only stopping the process. A stopped server whose file remains on disk is still a file a game can open, read, and name.

### Hidden storage location

Measured 2026-12-05: the old hiding place, `/data/local/tmp/aopc-no-frida/`, was mode `0777`, so every app could list it and read the names `frida-server`, `gadget-x86_64.so`, and `aopc-svc`. `/data/local/tmp` itself is `drwxrwx--x`, so an app cannot list it but can traverse a known name.

The hiding place is now `/data/local/tmp/.aopc`, mode `0700`, with neutral names (`svc`, `svc-a64`, `gadget.so`). An app cannot enter the dot-named directory, and no file inside identifies itself. `tools/frida/frida.sh` pushes and sweeps there.

A running server is also detectable by its process name. The ARM64 build's command line was:

```
/system/bin/aopchd64 ./frida-server-arm64 ./frida-server-arm64 -l 127.0.0.1:27044
```

Any guest can read that from `/proc`. Do not run a server while a game runs, and use the neutral name.

### ARM64 server under libhoudini

Measured 2026-12-05: the ARM64 server loads and runs but cannot inject. `binfmt_misc` points `arm64_exe` at `/system/bin/aopchd64`, so the translator executes the ARM64 binary. It binds its port and answers RPC, but:

| Operation | ARM64 server (Houdini guest) | x86_64 server |
|---|---|---|
| Enumerate processes | `unable to load libart.so: dlopen failed` | Same error; this is an AOPC property, not an architecture issue |
| Attach | `unable to perform ptrace getregs: Device or resource busy` even against a plain `sleep` | `tools/frida/frida.sh check` passes (attaches to `system_server`) |

The ARM64 server provides no mapping of Houdini games. Even when the x86_64 server attaches, it sees the native process, and the agent's presence kills a Houdini guest.

## Guest-side gadget loaded from an app

The Frida release ships no Android APK. Release 17.31.0 (2026-12-05) provides `frida-gadget-<v>-android-arm64.so`, `frida-server-<v>-android-arm64`, `frida-inject`, `frida-portal`, and devkits, plus equivalents for other platforms. ART can load only the gadget, and its binary name can be anything.

An app can therefore carry the agent itself. A minimal arm64-v8a APK whose only native library is the gadget, loaded with `System.loadLibrary("probe")`, goes through the native bridge (`libnb.so`) into `libhoudini`, the same ART path a game uses for its native code. The gadget's JavaScript runs inside the translated guest.

Measured 2026-12-05:

- `Process.arch` is `arm64`, and `Process.enumerateModules()` returns the guest's 11 modules under `/system/lib64/arm64/`.
- `dl_iterate_phdr` called from inside the guest returns the guest linker's list: the same 11 plus the app's own library.
- The agent sees what a game sees, unlike the x86_64 server (native process) and the ARM64 server (cannot attach).

Two AOPC behaviors determine how the gadget is driven:

- An app cannot open a socket without the inet group (gid 3003). Without it, both the gadget's `socket()` and a plain Java `ServerSocket` return `EPERM`. The `listen` interaction cannot start. Use the `script` interaction: the gadget loads a JS file at startup and the script writes its own report.
- The config file must be named like the binary with `.config`: `libprobe.so` needs `libprobe.config.so` beside it, because PackageManager copies only `lib*.so` out of the app's `/lib`.

The trap: enumerating the guest's own libc with `enumerateExports()` over roughly 3000 symbols inside the guest killed the process, with Houdini backtraces showing the program counter inside the gadget. Light operations such as `dl_iterate_phdr`, `open`/`read`, property reads, and directory listings are safe. ELF parsing is unsafe in a translated guest, the same class of failure as the agent's presence killing a guest from outside.

The probe is in [AOPC Build Tester](../aopc-build-tester/). The gadget is not in the tree and must be downloaded; its version must match the client (17.24.3).

## Re-measurement 2026-12-23

After a storage failure, the Frida setup was measured again.

The server on the system was truncated: 71,303,168 of 171,811,832 bytes, SHA-256 `97470bff…` instead of `1c32715d…`. It was re-pushed in 16 MiB chunks, each verified on the system before the next, and the joined file verified against the pin. A wrong-size file is a transfer problem; the digest identifies it.

Two script defects prevented the tooling from running at all:

| Defect | Effect |
|---|---|
| `X86_ROOT` was one directory short because the script lives in `tools/frida/` | The server was looked for at `tools/out/frida/frida-server`, so `up` died before doing anything |
| The root check required `adb root` | AOPC's adbd uses `su 0`, so the script died before starting anything |

Root now goes through one helper, `root_sh`: `adb root` still works on a phone, and `su 0` is used on AOPC. The push lands in a staging path and root moves it into the hidden directory, because the shell cannot write into a `0700` directory. `./tools/frida/frida.sh up` reports `ok frida-server running and answering`, `status` reports `ok frida-server pid … (17.24.3)`, and the server runs as root with `--disable-preload` at `/data/local/tmp/.aopc/svc`.

The controlled experiment on 2026-12-23:

| Half | Result |
|---|---|
| B: agent against `system_server` | 5 hooks installed, 59 hits in the window |
| A: zero-hook control against CODM | Guest dies: `SIGSEGV`, `SEGV_MAPERR`, fault address `0x58` |

The verdict and fault address match 2026-12-02.

The crash is caused by the translator, not by AOPC's identity arming. It reproduces in an unarmed ARM64 app (`com.panda.mouse`) exactly as in the armed game, by attach and by spawn, with the same fault address and same `rip` page offset. Neither the path policy nor the identity is on this path: the translator cannot survive an x86_64 library injected into a translated process.

One measurement is weaker than it appears. The 2026-12-23 tombstone prints `frame #00 is in <unknown>` and the script reports `0 of them in the agent's own mapping`. That refers to the tombstone's map section, not the crash: AOPC gives every process 391 property areas, which fill the 1965-entry cap before libraries are printed, so the crashing page is absent from the map. The 2026-12-02 run had frames in the agent's mapping; the signal, fault address, and page offset match.

What still holds:

- Frida is not usable against a game on AOPC.
- The route into the anti-cheat remains IDA, jadx, and the module's census.
- The only instrument loaded before the anti-cheat scans is the module (`tools/aopc-spoof`).
- The guest-side gadget works from inside an app (Build Tester carries it and sees the guest's own modules), but for CODM the gadget would have to come from outside the app, and AOPC's path policy hides `/data/local/tmp` from an armed package.

## Crash trace

The crash was traced on 2026-12-23. The Frida agent locates the native libc with `dlsym(RTLD_DEFAULT,"exit")` -> `dladdr()` -> `dlopen()` -> `dlsym(handle,"dl_iterate_phdr")`. The agent dereferences NULL at `agent+0xf9d920`, `mov (%rdi),%rax` with `%rdi = 0x58`.

The step that fails is not the loader's. In a guest process on AOPC, the system's `linker64` and `libdl.so` are byte-identical to the files on disk; the translator does not hijack the loader code. The chain works: the default handle resolves the system libc, `dladdr()` reports its path, `dlopen()` succeeds, and `dl_iterate_phdr` is present. The shim prints this once per process (`libnb: loader probe: …`).

The patch that took the translator branch at `libhoudini.so+0x314ddb` is withdrawn: it broke every ARM64 app on AOPC, and the site is a path the system never takes. See [page 16](libhoudini/16-the-host-s-loader-and-the-frida-agent.md).

The agent still fails to load in a guest with the same tombstone and fault address, so the crash is neither the loader's nor the agent's libc lookup. The agent's ELF was extracted from AOPC's Frida server and read in IDA: the NULL is the agent's own object at `NULL+0x58`, its module list built from `/proc/self/maps` and `/proc/self/cmdline`. The guest map carries 55 ARM64 mappings that the native map does not. See [page 16](libhoudini/16-the-host-s-loader-and-the-frida-agent.md).
