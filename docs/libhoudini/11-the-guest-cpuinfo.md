# What libhoudini does with the ARM cpuinfo, and what it leaks

Three questions asked on 2026-12-03 about the donor blob
(`/run/media/lenovo/Dev/libhoudini/lib64/libhoudini.so`, sha256
`a252c506ea7435d99839f8ae741908f8c19e2d67a445919146128eabe7fee9cb`, 7 391 632 B,
x86-64, stripped):

1. How does the translator use `/system/etc/houdini/cpuinfo.arm64.txt` to fake
   the ARM process's CPU?
2. Are there leaks that expose the real Intel CPU to a game (COD Mobile and
   friends)?
3. Can the processor count be assigned dynamically instead of using the fixed
   number in the file?

Short answers:

1. The file is not served verbatim by the translator. It is a template: the
   translator reads it, takes the text before the first `processor\t: ` plus
   the first processor block, and replicates that block once per online x86_64
   CPU into a 16 KB buffer, served to the ARM process through a `memfd`. The
   file's `Features:` line separately becomes the process's AT_HWCAP /
   AT_HWCAP2 / AT_HWCAP3.
2. `/proc/cpuinfo` itself is covered. Remaining leaks are `AT_PLATFORM` (the
   ARM process is told `"x86_64"`, measured on the system) and the x86
   `AT_HWCAP` in the process's `/proc/self/auxv`. The translator patches HWCAP
   in that file but not AT_PLATFORM.
3. It is already dynamic: the count comes from
   `/sys/devices/system/cpu/online`, not from the file. AOPC's own
   `aopc_seed.sh` computes the count with `nproc` and clamps it to 8 for
   identity reasons; the clamp is what makes it fixed.

The measurements are below. AOPC's own module (`aopc-spoof`) closes what the
translator leaks.

## 1. Map: six functions, one file

Everything the translator does about the translated CPU is in six functions, all in
the blob's `.text`:

| Function | Purpose | Strings used |
|---|---|---|
| `sub_2B6340` | open hook: on an ARM app calling `open("/proc/cpuinfo")`, opens the template read-only and records its path | `/proc/cpuinfo`, `/system/etc/houdini/cpuinfo.arm64.txt`, `/system/lib64/arm64/cpuinfo` |
| `sub_2C19C0` | parser: reads the x86_64 topology, then builds the ARM cpuinfo | `/sys/devices/system/cpu/online`, `cpu%d/cpu_capacity`, `cpu%d/cache/index2/id`, `cpu%d/cache/index3/id`, `processor\t: `, `cpu info parse failed!\n` |
| `sub_2B6480` | feature parser: file's `Features:` line to ARM HWCAP bits | `Features` |
| `sub_2C1540` | fakes `/sys/devices/system/cpu/cpu<N>/cpu_capacity` | `/sys/devices/system/cpu/cpu`, `cpu_capacity` |
| `sub_2AEF10` | fakes `uname()` | `x86_64`, `aarch64`, `3.8.0` |
| `sub_2B6000` + `sub_2B5EF0` | copies the x86_64 auxv for the ARM process and patches feature bits | `/proc/self/auxv`, `proc_auxv` |

Interception happens at the ARM process's `open`/`fopen`, not at the syscall:

```c
sub_2B4320(a1 = path, a2 = flags, a3 = &out_fd):        // the guest's open()
    v6 = sub_2C14D0(a1);          // "/proc/cpuinfo"  -> memfd with the FAKE cpuinfo
    if (v6 < 0) {
        v6 = sub_2C1540(a1, ...); // ".../cpu<N>/cpu_capacity" -> memfd with "1024\n"
        if (v6 < 0)
            return sub_2B5E40(a1);  // the generic path tables (auxv / exe / cpuinfo)
    }
    if ((a2 & 3) != 0) { ...; return sub_2B5E40(a1); }   // O_WRONLY/O_RDWR -> the real file
    *a3 = v6;
    return 0;
```

Two consequences:

- **The path match is an exact `strcmp`** (`sub_B9B60` is `strcmp`). Only the
  literal `"/proc/cpuinfo"` is faked. `"/proc/./cpuinfo"`,
  `"/proc/self/../cpuinfo"`, and `"//proc/cpuinfo"` are not, and reach the real
  x86_64 `/proc/cpuinfo` with the Intel model name. A game opening the
  canonical path is safe; one opening a non-canonical path is not.
- **A write-mode open is not faked.** `(flags & 3) != 0` falls through to the
  real open.

The fake is served by a `memfd` (`sub_2C1370`: `memfd_create("cpuinfo",
MFD_CLOEXEC)`, write, `lseek` to 0), not a file. The memfd is cached in a
global behind a compare-and-swap, so it is created once per process.

## 2. Parser: source of the processor count

`sub_2C19C0` is 4 605 bytes and does two jobs.

**Job one: x86_64 topology.** It opens `/sys/devices/system/cpu/online` and
parses it as a CPU-id list (expands `"0-15"` into sixteen ids) into a 256-byte
array. For each id it:

- pins itself to that CPU (`sched_setaffinity` + `sched_getcpu`, syscalls
  203 / 309) and checks it landed there; retries three times and gives up on
  the whole thing if affinity does not take;
- reads `/sys/devices/system/cpu/cpu<N>/cpu_capacity` and keeps the CPU with the
  highest capacity as `dword_6813B0` (the "big" core);
- reads `.../cache/index3/id` and `.../cache/index2/id` and buckets CPUs by
  cache-id grouping;
- executes `cpuid` leaf 4 inline to walk the x86_64 cache hierarchy.

**Job two: ARM cpuinfo.** After the topology pass it opens the template and
rebuilds it:

```c
v119 = strstr(file, "processor\t: ");        // the FIRST one
v122 = strstr(v119, "\n\n");                 // the end of the FIRST block
memcpy(&guest_buf, file, v119 - file);       // the preamble before the tag
for (i = 0; i < N; i++) {                    // N = number of online x86_64 CPUs
    sprintf(&guest_buf[pos], "processor\t: %d", i);
    memcpy(&guest_buf[pos], first_block_body, body_len);   // the SAME body, N times
}
```

Therefore:

- **N is the number of online x86_64 CPUs**, read from
  `/sys/devices/system/cpu/online`, not the number of `processor` blocks in the
  file.
- **Only the first block is used.** Blocks 2..N and everything after the first
  block are ignored, which on AOPC includes the `Hardware:` line. AOPC's file
  gives each core a different `CPU part` (0x001 / 0x002 / 0x004 for the
  SM8550's three clusters); the translator replicates block 0's `CPU part` to
  every core and drops the `Hardware` line.
- The **preamble** (before the first `processor\t: `) is copied verbatim.
  AOPC's file has none, so the ARM cpuinfo starts at `processor\t: 0`. The
  staging copy in `/run/media/lenovo/Dev/libhoudini/etc/houdini/cpuinfo.arm64.txt`
  has the preamble `Processor\t: AArch64 Processor rev 1 (aarch64)`, which is
  the Android emulator's cpuinfo that AOPC's `aopc_seed.sh` removed.

### Three gates and fallback behavior

The fake is built only if all three hold:

| Gate | Location | On failure |
|---|---|---|
| more than 4 online CPUs (`v10 > 4`) | `sub_2C19C0` | `byte_8DC308` stays 0 → no fake |
| at least 2 CPUs with readable `cpu_capacity` (`v139 >= 2`) | `sub_2C19C0` | same |
| generated buffer stays under 16 KB (`v138 + v134 + 1 > 0x3FFF`) | `sub_2C19C0` | loop breaks with `byte_8DC308 = 0` → no fake |

When the fake is not built, the ARM process falls through to `sub_2B5E40`, whose
`cpuinfo` table slot 60 is `sub_2B6460`, which returns the template file's path.
The fallback is the file verbatim (whatever blocks it has), not the x86_64
`/proc/cpuinfo`. The real `/proc/cpuinfo` is reachable only through a
non-canonical path, as described in section 1.

**On AOPC, the fallback is the path the ARM process takes.** Measured on 2026-12-25
with `tools/guest-cpuinfo-probe.c`, a static arm64 binary reading
`/proc/cpuinfo` inside the translator so its open hits the donor's hook: the
ARM app sees AOPC's file verbatim, 1557 bytes, eight `processor` blocks, and the
`Hardware` line present. The rebuild would have produced sixteen blocks (one
per online x86_64 CPU), all block 0, and no `Hardware` line. So on AOPC the file
is the ARM process's cpuinfo byte for byte, and every change to it reaches the ARM process
unchanged. Which of the three gates closes is not yet read out of the code; the
gate inputs are all present on AOPC (`cpu_capacity` reads 1024, cache ids are
there, 16 CPUs are online).

**The 16 KB ceiling** is the practical limit. A block is ~190 bytes, so the
translator can carry about 80 cores before the mechanism gives up. The
`Features:` line has a second, tighter limit: `sub_2B6480` reads the file with a
1024-byte buffer (`sub_2A50A0(1024)`), so the `Features:` line must be inside
the first 1 KB or the ARM process gets no HWCAP at all.

## 3. The `Features:` line is AT_HWCAP

`sub_2B6480` scans the file for the first line starting with `Features`,
tokenizes it, and maps each token to a bit through three tables in `.data`:

**AT_HWCAP** (32 names, `0x680910`, one bit each):

| Bit | Name | Bit | Name | Bit | Name | Bit | Name |
|---|---|---|---|---|---|---|---|
| 0 | `fp` | 8 | `atomics` | 16 | `dcpop` | 24 | `dit` |
| 1 | `asimd` | 9 | `fphp` | 17 | `sha3` | 25 | `uscat` |
| 2 | `evtstrm` | 10 | `asimdhp` | 18 | `sm3` | 26 | `ilrcpc` |
| 3 | `aes` | 11 | `cpuid` | 19 | `sm4` | 27 | `flagm` |
| 4 | `pmull` | 12 | `asimdrdm` | 20 | `asimddp` | 28 | `ssbs` |
| 5 | `sha1` | 13 | `jscvt` | 21 | `sha512` | 29 | `sb` |
| 6 | `sha2` | 14 | `fcma` | 22 | `sve` | 30 | `paca` |
| 7 | `crc32` | 15 | `lrcpc` | 23 | `asimdfhm` | 31 | `pacg` |

**AT_HWCAP2** (9 names, `0x681010`): `dcpodp` `sve2` `sveaes` `svepmull`
`svebitperm` `svesha3` `svesm4` `flagm2` `frint`, bits 0..8.

**AT_HWCAP3** (4 names, `0x681210`): `mte_far` `mte_store_only` `lsfe` `ls64`,
bits 0..3.

Two names need care: `cpuid` (HWCAP bit 11) is a legitimate ARM64 feature
(EL0 access to the CPUID space), not the x86 instruction; and 32-bit names
(`neon`, `vfp`, `thumb`, …) are not in the tables and are ignored, as AOPC's
`aopc_seed.sh` comment notes.

AOPC's Features line
(`fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp lrcpc dcpop asimddp`)
is **0x1187FF**. AOPC's retired module used to compute 0x1FF from the old
ten-token line, bit for bit, which cross-checked the table above; today the
donor is the only implementation (the module is retired and nothing in AOPC's
patches touches auxv). The table says what the donor knows, not what it
survives; section 3.1 has measurements of the line's length limit, the refused
name, and mis-executed instructions.

Two bits are masked off by the translator if the x86_64 CPU cannot support them
(`sub_382210` and the `unk_87AFD4` / `unk_87AFC8` flags), so the ARM HWCAP is
"what the file says, minus what this CPU cannot do".

### 3.1 Line limits and instructions, measured on AOPC (2026-12-25)

The line has a length limit, one of the 32 names is refused outright, and one
more is executed incorrectly.

**Length.** `sub_2B6480` copies every line into `char v33[128]` on its stack
(`sub_486010(v33, line, len + 1)`, then `v33[len] = 0`), so a line may be at
most 127 characters. With the kernel's `Features\t: ` prefix that leaves 116 for
the value. One character more is fatal through the donor's own marker:

```
houdini : [18731] dead: 0x1001, 1229
F libc  : Fatal signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), fault addr 0xdead1001
```

`dead: 0x%x, %d` is the donor's fatal path (`s_000061`): it prints the code,
writes a byte to `0xDEAD0000 + code` (which faults, making the fault address the
marker), then sends itself SIGILL and SIGABRT.

Measured on AOPC: a value of 116 characters runs, 117 dies; the limit is the
line, not the value (the same 116-character value with three extra spaces after
the colon dies too), and not the file (a 300-byte line elsewhere is harmless).

**Refused name.** `cpuid` is the one token that kills the ARM process by itself: with
it in the line the app dies with `Fatal signal 4 (SIGILL), code 0 (SI_USER)`, a
deliberate kill, before the donor's first log line; without it the same app
runs. The donor's own marker is not printed, so this is a different path from
the length limit.

**Instructions the donor can execute.** A token is a promise to the ARM process, and
AOPC's rule is that the line carries only promises the translator can keep.
`tools/feat-probe.c` tests this: a static, libc-free arm64 binary that runs one
instruction per test, each in its own forked child, so a SIGILL in one child
does not hide other results. (It takes no arguments: the donor calls the ARM entry point
with `argc = 0`, so there is no argv.)

Measured on AOPC:

| Token | Instruction | Translator |
|---|---|---|
| `aes` | `AESD` | executes, correct |
| `sha1` | `SHA1C` | executes, correct |
| `sha2` | `SHA256H` | executes, correct |
| `asimdhp` | `FCVT` / `FADD h` | executes, correct (1.0 + 2.0 = 3.0) |
| `fphp` | `STR h` / `LDR h` | executes, correct (7.0 round trip) |
| `asimdrdm` | `FRINTX` | executes wrongly: 2.5 answers 2, ARM says 3 |
| `lrcpc` | `LDAPR` | executes, correct |
| `asimddp` | `SDOT` | executes, correct |
| `atomics` | `LDADD` | executes, value is not ARM's (below) |
| `sha3` | `EOR3` | SIGILL |
| `sm3` | `SM3SS1` | SIGILL |
| `sm4` | `SM4E` | SIGILL |
| `sha512` | `SHA512H` | SIGILL |
| `sb` | `SB` | SIGILL |
| `paca` | `PACIA` | SIGILL |

The line therefore carries `fphp`, `asimdhp`, `lrcpc`, and `asimddp`, and
omits `cpuid` (fatal) and `asimdrdm` (mis-executed).

**The line cannot grow.** The rest of the real phone's vocabulary is refused
(`cpuid`, killed at startup), unexecutable (`sha3`, `sm3`, `sm4`, `sha512`,
`sb`, `paca`: six instructions, six SIGILLs), or not measurable with AOPC's
toolchain (`jscvt`, `asimdfhm`, `ilrcpc`, `bti`, `frint`, `i8mm`: the assembler
knows no extension for them, so the probe cannot state them). A missing token
is safe because an ARM app that sees no SHA3 takes the slower path; an extra token
is not, because the ARM process believes the instruction exists and its next use
causes SIGILL in the middle of a game. That asymmetry is AOPC's rule and why
the line stops at fourteen tokens.

**LSE atomic open issue.** `LDADD` with addend 7 on a cell holding `0x11223344`
returns the old value correctly and leaves the cell at `0x22446688`, doubling
the cell instead of adding. This reproduced twice, byte for byte; a third run
with two atomics in a row did not reproduce it, so the picture is unsettled.
The token `atomics` stays in the line because AOPC's games ask for
`AT_HWCAP_ATOMICS`; this is about the translator's LSE path, not the line.

## 4. Leaks

### 4.1 Not leaks

- `/proc/cpuinfo` - faked (exact path), with a file-verbatim fallback.
- `uname()` - `sub_2AEF10` rewrites `utsname.machine` to `"aarch64"` and
  `utsname.domainname` too, and forces `utsname.release` to at least `3.8.0`.
  It does not touch `utsname.version`, the kernel build string.
- `/sys/devices/system/cpu/cpu<N>/cpu_capacity` - faked to `"1024\n"`.
- The ARM process's own `getauxval(AT_HWCAP)` - the translator's HWCAP is what it
  answers with.

### 4.2 Actual leaks and their size

**The x86_64 auxv reaches the ARM process.** `sub_2B6000` copies the x86_64
`/proc/self/auxv` into `<app>/cache//proc_auxv` and points the ARM process's
`/proc/self/auxv` at that copy. The copy is the x86_64 auxv with four entries
patched by `sub_2B5EF0`:

| auxv tag | Patched to |
|---|---|
| `AT_HWCAP` (16) | the ARM bits from the file's `Features:` line |
| `AT_HWCAP2` (26) | the ARM bits from the file's `Features:` line |
| `AT_HWCAP3` (29) | the ARM bits from the file's `Features:` line |
| `AT_HWCAP4` (30) | 0 |
| `AT_PLATFORM` (15) | NOT PATCHED |

`AT_PLATFORM` stays `"x86_64"`. The copy also keeps every other x86 tag
(`AT_EXECFN`, `AT_PHDR`, `AT_BASE`, `AT_SYSINFO_EHDR`, …).

**Measured on AOPC**, from the module's probe log
(`/data/user/0/aopc.osarch.probe/files/aopc-spoof.log`, AOPC's ARM64 probe app):

```
[probe] getauxval(AT_PAGESZ)=4096 getauxval(AT_PLATFORM)=x86_64
[auxv] the AT_HWCAP entry is added: 0x1ff, from "fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics"
[auxv] AT_HWCAP2 is now 0 (was 0x2)
[auxv] AT_HWCAP3 is now 0 (was 0x21)
[auxv] the process's getauxval(AT_HWCAP) is now 0xbfebfbff
[auxv] AT_PLATFORM is now "aarch64" (entry at 0x7ffe16af2fc8, was 0x7ffe16af3019)
```

Interpretation:

- the ARM process's `getauxval(AT_PLATFORM)` returns `"x86_64"` (the probe printed it
  before the module repointed the entry);
- the x86_64 `AT_HWCAP` is `0xbfebfbff`: SSE2, SSSE3, SSE4.1, SSE4.2, POPCNT,
  MOVBE, AES, AVX, F16C, RDRAND, AVX2, FMA, BMI1, BMI2, RDSEED, ADX, SMAP,
  SHA-NI, … the x86_64 CPU's instruction set in one word. The module replaces
  it with `0x1ff`, the ARM set;
- the x86_64 `AT_HWCAP2 = 0x2` (BMI1) and `AT_HWCAP3 = 0x21` are zeroed.

This answers question 2. A game reading `getauxval(AT_HWCAP)` or
`/proc/self/auxv` with the ARM64 layout gets the x86 feature word. That is not
an Intel CPU model name, but it is more precise: it identifies which SIMD
extensions the x86_64 machine has and is not an ARM feature word. The model
name (`"13th Gen Intel(R) Core(TM) i5-1340P"`) is not reachable; it lives only in
the x86_64 `/proc/cpuinfo`, which is faked, and the ARM process's own `/proc/cpuinfo`
never carries it.

**AOPC's module closes both halves**, as the log shows: the `AT_HWCAP` entry is
set to `0x1ff` and the `AT_PLATFORM` entry is repointed from `"x86_64"` to
`"aarch64"`. The probe's line is printed before that repointing, so the leak
window is real: a race between the ARM process's first `getauxval` and the module's
init. That is not closed: an ARM app reading `AT_PLATFORM` in its first
milliseconds still gets `"x86_64"`.

### 4.3 Other surfaces the translator does not touch

The translator's interception list is short: `/proc/cpuinfo`,
`/proc/<anything>/auxv`, `/proc/<anything>/exe`,
`/sys/devices/system/cpu/cpu<N>/cpu_capacity`. Everything else is the x86_64
system's own file:

- `/proc/version` - AOPC's kernel line naming the build machine (`lenovo@fedora`).
  The module substitutes it; the translator does not.
- `/proc/self/maps` - the translator rewrites the ARM process's `/proc/self/maps`
  into `/proc/<pid>/maps` at `houdini+0x2a5d37`, and the census
  ([the single CODM page](../codm/README.md)) records that as a live leak: the
  ARM app reads the real maps.
- `/proc/stat`, `/proc/meminfo`, `/sys/devices/system/cpu/*`, the PCI tree,
  `/proc/self/status`.

The module's `guest_paths` table covers the relevant ones: `/proc/cpuinfo`,
`/proc/meminfo`, `/proc/version`, plus `prefix` rules hiding
`/sys/firmware/*`, `/sys/bus/virtio`, `/proc/acpi`, `/proc/kcore`,
`/proc/mdstat`, and the rest.

## 5. Question 3: the processor count is already dynamic

Three levels:

| Level | Count source | Where |
|---|---|---|
| translator | number of online x86_64 CPUs (`/sys/devices/system/cpu/online`) | `sub_2C19C0` |
| image seed script | `nproc`, clamped to 8 | `aopc_seed.sh`, `CI_N` |
| module | static 8 blocks of `assets/cpuinfo.sm8550` | `tools/aopc-spoof` |

The image generator already does the work:

```sh
CI_N=$(nproc 2>/dev/null)
case "$CI_N" in ''|*[!0-9]*) CI_N=8 ;; esac
[ "$CI_N" -le 8 ] || CI_N=8          # <- the clamp: the claim is a Tab S9 Ultra
[ "$CI_N" -ge 1 ] || CI_N=8
...
while [ "$i" -lt "$CI_N" ]; do ci_block "$i" >> "$CI.tmp"; i=$((i + 1)); done
```

The clamp is what makes the count fixed, for a reason worth keeping: AOPC
claims to be a Galaxy Tab S9 Ultra, which has eight cores, and
`ro.product.cpu.abilist`, the ARM cpuinfo, and the properties must agree. A
ARM process counting sixteen processors on a claimed eight-core tablet has found a
seam.

**But the module overrides both on this system.** Its `guest_paths` rule
answers the ARM process's `/proc/cpuinfo` with
`/data/local/tmp/aopc-guest/cpuinfo.arm64`, and its log shows:

```
[guest] /system/etc/houdini/cpuinfo.arm64.txt is answered with /data/local/tmp/aopc-guest/cpuinfo.arm64
[guest] /proc/cpuinfo is answered with /data/local/tmp/aopc-guest/cpuinfo.arm64
```

The ARM app sees the module's file verbatim: 8 blocks, with the `Hardware` line
and per-cluster `CPU part` values. The translator's synthesis (16 blocks, block
0 repeated, no `Hardware` line) never reaches it. The module's rule is the
effective one, and it is a static file, so the count is fixed at 8 by the file.

### Changing the count

- **To move the count consistently:** edit the module's cpuinfo
  (`tools/aopc-spoof/assets/cpuinfo.sm8550` and the profile's
  `cpu.arm64.txt`), the image generator (`CI_N` clamp), and properties claiming
  a core count. `tools/precheck.sh` compares the image's `CI_FEAT` with the
  profile's `Features:` line and the profile layout with the image's, but does
  not yet compare block count.
- **To let the translator count:** drop the module's `/proc/cpuinfo` rule. The
  translator then synthesizes N blocks, but N = 16 on this machine, block 0's
  `CPU part` on every core, and no `Hardware:` line. That is a different
  device, not just a different core count.
- **To pin the count without touching the file:** the x86_64 online CPU set is
  the input the translator reads. `/sys/devices/system/cpu/online` is writable
  by root and the translator reads it at every process start, so the count
  follows the CPU set with no rebuild. That is the translator's dynamic knob;
  AOPC does not use it because its identity is a fixed eight-core tablet.

## 6. Measurement method

- **IDA 9.5**, headless through the ida-mcp server, against the existing IDB
  `/run/media/lenovo/Dev/libhoudini/lib64/libhoudini.so.i64` (75 MB, built by
  earlier rounds; see [08-methodology.md](08-methodology.md) for traps).
- **Live AOPC system**, `192.168.31.182:33445`, root, module installed and
  armed. The x86_64 machine is a 13th Gen Intel(R) Core(TM) i5-1340P with 16
  online CPUs (`/sys/devices/system/cpu/online` = `0-15`),
  `ro.dalvik.vm.native.bridge=libnb.so`.
- The module's own probe log is the source of the AT_PLATFORM / AT_HWCAP
  measurements.

### Not claimed

- No ARM64 program was run against the translator to read its `/proc/cpuinfo`
  byte for byte. The synthesis was read from decompilation; the module's log
  shows the module's rule winning on this system, so the translator's own output
  was never observed end to end.
- The `AT_PLATFORM` window (an ARM app reading it before the module's init) was not
  closed and not timed. It is a window, not a measurement.
- The 1024-byte `Features:` limit was read from code; no file was made to hit
  it.
- The translator's fallback (template served verbatim when the fake cannot be
  built) was not exercised on the system; this machine has 16 CPUs, so the fake
  is built.

## See also

- [10-cpu-vendor-gate.md](10-cpu-vendor-gate.md): the other half of the
  CPU-identity story: the blob's four `GenuineIntel` comparisons.
- [09-libnb-the-runtime-shim.md](09-libnb-the-runtime-shim.md): the shim that
  loads and patches the blob.
- [the single CODM page](../codm/README.md): what the anti-cheat reads,
  measured, the phone AOPC claims to be, the meminfo substitute, and the
  `ro.arch` finding (page 47 was deleted in the 2026-12-05 cleanup; its content
  is in the pages that survived).
