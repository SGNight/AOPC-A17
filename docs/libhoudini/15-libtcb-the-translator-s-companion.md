# `libtcb.so`: the translator's companion and its rename

## Summary

AOPC renamed the translator's own files: the runner became `aopchd64`, the bridge became `libnb.so`, and the path policy refuses `/system/lib64/libhoudini.so` and `/system/lib64/libnb.so` to games. The donor ships a third file, `libtcb.so`, which AOPC's name list did not carry. This page covers how `libhoudini.so` uses it and whether it leaks an x86_64 indicator to translated apps.

`libtcb.so` is the translator's x86_64-side companion, loaded by name, and it is now renamed: the donor's own string is patched in memory and AOPC installs the file under the new name, so the name the anti-cheat rule set knows is no longer present.

- It is loaded by name. `libhoudini.so` carries the string `libtcb.so` and `dlopen()`s it, and the library it loads needs `libhoudini.so` back (`DT_NEEDED`), so the two form a pair. The handshake is one exported function, `ibt_get_version`; without the file the translator takes its own trap and every ARM process dies (measured 2026-12-08, page 14).
- Its job is the x86_64 CPU's capability set. It runs `CPUID`, checks the vendor against `"GenuineIntel"` (the same four-site gate page 10 removed from the donor, in the donor only), and reads `/proc/self/environ` for `GENERIC_IA32` and `INTEL_ISA_DISABLE`, the two switches that force the generic path and disable named Intel features.
- It carries Intel's build flags as data: the exported `_Maze_flags_start_…` symbols, whose hex decodes to `x86_64-unknown-linux-android`, the obfuscator's seed and switches, and the donor's own build path.
- The name is the whole indicator. The file is an x86-64 ELF carrying Intel's and Houdini's own build strings, so a reader of it learns the system is x86_64. A reader must know the name to open it, and the old name is one the anti-cheat rule set knows.

## The file

| | |
|---|---|
| Path on AOPC | `/system/lib64/libdvb.so` (renamed; was `/system/lib64/libtcb.so`) |
| sha256 | `be74e0bda4630f81166fa835fe81f8691c5534b19a8053503a5d7330b8eff531` (the donor's, byte for byte) |
| Size / shape | 1,277,376 B, x86-64 ELF, shared object, stripped, SysV hash |
| `DT_NEEDED` | `libhoudini.so`, `libdl.so`, `libc.so`; `libhoudini.so` does not need it, so the pair is closed by a `dlopen`, not by a link |
| Exports | `ibt_get_version` (version handshake), `cos`, `expf`, `powf`, sixty `s_0000xx` stubs, and two data symbols (`_Maze_flags_start_…` blocks) |
| Strings of interest | `Intel(R) oneAPI DPC++/C++ Compiler 2025.1.0`, `version: 17.0.0_z.39885.g`, `GENERIC_IA32`, `INTEL_ISA_DISABLE`, `/proc/self/environ` |

The exports' names appear in the file's own symbol table. The two `_Maze_flags_start_` symbols are hex:

    _Maze_flags_start_64_7838365f36342d756e6b6e6f776e2d6c696e75782d616e64726f6964_256_2d6e6f2d6d7367626f783b2d736565643d33383734333932363b...

    64_ 7838365f36342d756e6b6e6f776e2d6c696e75782d616e64726f6964_ 256_
         -> "x86_64-unknown-linux-android"                -> 256
    2d6e6f2d6d7367626f783b2d736565643d33383734333932363b...
         -> "-no-msgbox;-seed=38743926;-consthide;-reopt;-fclone;
             -bbfragmentation;-bbclone;-cfg-indirect;-bbshuffle;-cfg-junk;
             -threshold=0.5;"

and the second one ends in the donor's build path:

    /localdisk/HoudiniBinary/TEMP/0x1.50932a4f50728p-2/temporary/
    libubt_so_user_release_x64/Houdini_17.0/src/ubt-ia/bt/autoversion_parse.c1784703324

A reader of the file gets an ELF whose machine is 62 (`EM_X86_64`), a symbol table saying x86_64, the string `Intel`, the string `Houdini`, and the donor's x64 build directory.

## Code in the library

The IDA pass (AOPC's database, `idapro`; the MCP worker dies on a broken `assist.so`) gives the structure:

| what | where | what it does |
|---|---|---|
| the constructor | `sub_F5B10` (`.init_array`) | `s_000001(&off_1379D0)`, the obfuscated init chain |
| the version handshake | `ibt_get_version` (`0xFBDF0`) | arithmetic jumps into a computed address and returns the version; the donor calls it through the PLT |
| the CPU-feature gate | `sub_1086E7` (`0x1086E7`) | `CPUID` leaf 0, then the vendor compared against `0x756E6547` / `0x49656E69` / `0x6C65746E` (`"Genu"`/`"ineI"`/`"ntel"`), the same vendor gate page 10 removed from the donor, in a second library |
| the feature mask | `sub_10A27A` (`0x10A27A`) | called ninety times from the gate: "is this Intel feature enabled?" |
| `GENERIC_IA32` | `sub_1094D1` (`0x1094D1`) | the switch that forces the generic path |
| `INTEL_ISA_DISABLE` | the same gate, via `sub_10A27A` | the switch that disables named Intel features |
| the environment | `sub_10A33B` (`0x10A33B`) | opens `/proc/self/environ` and scans it; the two switches are read from the process's own environment, not from `getenv` |

The vendor gate is present here too, and the donor's patch does not reach it. The page 10 patch is four bytes in `libhoudini.so`; `libtcb.so` has its own copy of the check. On this machine (an Intel CPU) the two answers are the same, so nothing is broken today, but on an AMD APU the donor's copy would still take the non-Intel branch. Not measured on AMD (this machine has no AMD CPU); the claim rests on the code, and the code is the same comparison.

Nothing in the library talks to translated apps. Its exports are the version handshake and vector math; the app's view of CPU features comes from the translator's answers and AOPC's own `cpuinfo` (page 11). The leak is not the library's data reaching the app; it is the file itself.

## Trace interpretation

AOPC's kernel tracer, armed for the game's uid (10131), game launched fullscreen, `dmesg` after every round, 2026-12-22, kernel #121. Four rounds gave the same five opens every round (pids 6237, 7041, 7643, 8518), from the game's own protection thread and from a worker thread:

    [  177.270991] openat uid=10131 pid=6237 tid=6237 comm=lofduty.shooter ip=00007be4c2a0b078 path="/system/lib64/libhoudini.so"
    [  177.314094] openat uid=10131 pid=6237 tid=6237 comm=lofduty.shooter ip=00007be79244ecfa path="/system/lib64/libtcb.so"
    [  178.974794] openat uid=10131 pid=6237 tid=6260 comm=Thread-11    ip=00007be7780b212a path="/system/lib64/libtcb.so"
    [  179.169131] openat uid=10131 pid=6237 tid=6260 comm=Thread-11    ip=00007be79244ecfa path="/system/lib64/libhoudini.so"
    [  179.169822] openat uid=10131 pid=6237 tid=6260 comm=Thread-11    ip=00007be7780b212a path="/system/lib64/libnb.so"

These are the donor's own name resolutions, not the game's probe. The last line is decisive: `/system/lib64/libnb.so` exists only on AOPC; the donor's bridge is `libhoudini.so`, and `libnb.so` is AOPC's rename. The game cannot know that name. The only code on the system holding all three names is the translator, which resolves its three libraries by name at init.

Interpretation:

| what the trace shows | what it is |
|---|---|
| the open of `libhoudini.so` | the donor's own name resolution, in the app process |
| the open of `libtcb.so` | the donor's own companion, in the app process |
| the open of `libnb.so` | AOPC's bridge name: donor name resolution, proving the trace sees the translator and not the game |
| the two caller addresses | two different sites in the donor's own code |

AOPC's path probe, armed as the game, reports what each open gets (the native view, with the game's uid):

    /system/lib64/libtcb.so      stat=there  open=there  listing=there   <- the x86-64 ELF, readable
    /system/lib64/libhoudini.so  stat=absent open=absent listing=absent  <- refused
    /system/lib64/libnb.so       stat=absent open=absent listing=absent  <- refused

The name is one the anti-cheat rule set knows. AOPC's table of anti-cheat rules (`docs/codm/data/ace-emulator-rules.tsv`) carries, in the Tencent brand:

    builtin_tencent  74  …  /system/lib/arm711/nb/libtcb.so

It is a full-path rule for a different layout, so it does not fire on `/system/lib64/libtcb.so`, but the name is in the anti-cheat's vocabulary, and AOPC's instrument did not carry it.

## Why the path policy cannot hide the file

The translator loads the file in the app process under the app's uid. Measured on AOPC, 2026-12-22:

| process | `libnb.so` | `libhoudini.so` | `libtcb.so` |
|---|---|---|---|
| `zygote64` | 4 mappings | mapped | 0 |
| `com.android.vending` (uid 10072, on the app list) | | | mapped |
| `com.google.android.gms` (uid 10069) | | | mapped |

The zygote carries the bridge and the donor, but not the companion; it is loaded later, per process, when the translator first needs it. The app process therefore opens the file itself with the game's uid, and the path policy is keyed on that uid.

A rule for `/system/lib64/libtcb.so` would refuse the translator's own load. With the file moved aside, every game dies in the fork child during `InitializeNativeBridge` with the same `SIGSEGV` at `0x348fc0` (page 14, 2026-12-08). Such a rule would disable the games, not remove the indicator.

## The rename and the hide

### Choosing a nine-byte name

AOPC's existing approach is a rename: the runner became `aopchd64` and the bridge became `libnb.so`, and the old names are gone because "the old name goes: it is the one the anti-cheat's rule set knows" (`tools/libnb-install.sh`).

The name has to be nine bytes. The donor's string is nine bytes long, and a tenth byte shifts everything behind it in `.rodata`; the donor then opens a file that is not there. Measured 2026-12-22: with a ten-byte name (`libuuid.so`) the donor opened `/system/lib64/libuuidso` and every ARM process died with the donor's own trap, `Fatal error (ID:0x0190017f)`.

`libdvb.so` is nine bytes, free in AOPC's `/system/lib64` and `/system/lib64/arm64`, and the name of an ordinary system library. Rejected names: `libnetd.so`, `libuuid.so`, `libjson.so`, `libwebp.so`, `libgzip.so`, `libtiff.so` (ten bytes), and `libicu.so`, `libvpx.so`, `libart.so` (already present on AOPC).

### Patching the donor string in memory

The donor's own string is patched in memory like the rest of the donor. `libnb`'s patch table carries the companion's name as a string site, a mechanism AOPC's shim gained for this: a string rewrite is compared and written as a whole, so a blob differing in one byte gets nothing written rather than five of six bytes. The table:

| site | what |
|---|---|
| `cpuinfo_path` (0x501412) | `"houdini"` -> `"aopccpu"`, the app cpuinfo directory |
| `companion_name` (0x500761) | `"libtcb.so"` -> `"libdvb.so"`, the companion |

The tree installs the companion under the new name: the file is `houdini/lib64/libdvb.so` in the tree and `/system/lib64/libdvb.so` on the machine; the Soong module is `houdini_companion` with `stem: "libdvb"`, and the old name is gone. The bytes are the donor's byte for byte. Its `DT_SONAME` still says `libtcb.so`; the donor uses the name string a second time in a comparison against its own table of loaded images, and the measured run shows the two agreeing does not break anything.

The translated app must not find the file at all. The kernel path policy cannot hide it (it would refuse the translator's own load), so the hide lives at the app-syscall layer in AOPC's shim (`libnb`'s `nb_guest.cpp`): the default filter answers `ENOENT` for the companion's base name for `open`, `stat`, `access`, `openat`, `newfstatat`, `readlinkat`, `faccessat`, `statx`, and `faccessat2`, and "not handled" for everything else. The donor's own load is the x86_64 bionic opening the file, so it never crosses the translator's dispatcher and never pays for the rule.

## Measurement after the rename

On AOPC, with the new `libnb.so` and `/system/lib64/libdvb.so` installed and the machine rebooted:

- AOPC's log carries the two name sites and the summary: `tcb_name_1 0x74 -> 0x64 at vaddr 0x500764`, `tcb_name_2 0x63 -> 0x76 at vaddr 0x500765`, `patch summary: 15 applied, 0 already present, 0 failed, 15/15 verified live`, and the four dispatch trampolines are installed;
- CODM launched and ran for more than ten minutes (trace rounds at t=54 s and t=594 s, two different game pids) with zero `Fatal error (ID:0x0190017f)` since the corrected boot;
- the tracer shows the same structure with the new name: the donor's resolution of `libdvb.so`, `libhoudini.so`, and `libnb.so` from one site, and the donor's `dlopen` site on the main thread.

The count in that log line is the table as measured at the time: fifteen sites, before this page's shim work reduced the table to nine (the six bytes of the cpuinfo path are one string site now, and the companion's two bytes are another). The reduction is in the tracked libnb source under `android_17/device/aopc/aopc/libnb/` (commit `ad69cc7`, "libnb: the companion is renamed, and the guest must not find it").

Two failed rounds, part of the record:

1. A ten-byte name (`libuuid.so`): the donor's string is nine bytes, the load broke, and every ARM process died with `Fatal error (ID:0x0190017f)`. The machine dropped off the network.
2. A stale `libnb.so`: a `rm -f` inside an `adb shell` was refused by the permission gate, a rebuild was skipped silently, and the old library ran for one cycle. Compare digests after any install that changes a library.

## Live mapping under the new name

The file is mapped under its new name in the process where it belongs. Measured on AOPC 2026-12-23 from process maps:

| process | `libhoudini.so` | `libdvb.so` |
|---|---|---|
| `zygote64` (2842) | mapped | not mapped |
| `com.android.settings` (an x86_64 app) | mapped | not mapped |
| `com.panda.mouse` (an arm64 app) | mapped | mapped at `0x400060000000` |

The donor loads the companion when there is ARM code to translate and not before: the new name is what the donor's own `dlopen` asks for, the old name is gone from the system, and the mapped file is the tree's `houdini/lib64/libdvb.so` (1,277,376 bytes, the vendor's bytes under AOPC's name). The translated app cannot find it because of the app-side filter, and the anti-cheat does not know the name.

## Not claimed

- That translated apps read the file's contents: the tracer shows the open, and AOPC's probe shows the open succeeds; what the game does with the bytes is not measured.
- That the app-side refusal is directly observable: the app-side filter refuses before the syscall, so no tracer entry appears; a refusal and "the game never tried" look the same in the trace. An app-side probe of the hidden path is still missing.
- That the leak moves the verdict: it did not. Every round says `UnknownX86`, the same as every other round.
- That the native view is closed: AOPC's path policy cannot hide the companion from a native reader (a rule would kill the translator's per-app `dlopen`), so an app that knows the name can still open `/system/lib64/libdvb.so`. What changed is that the anti-cheat does not know the name, and the translated app cannot find it at all.
- That the library's data reaches translated apps: it has no channel to them; their CPU features come from the translator and AOPC's `cpuinfo` (page 11).
- That the vendor gate in the companion breaks an AMD machine: the code is the same comparison the donor has, and this machine is an Intel CPU, so it is not measured.
