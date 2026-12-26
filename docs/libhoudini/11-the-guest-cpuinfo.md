# 11 — What libhoudini does with the guest cpuinfo, and what it leaks

**Question.** Three of them, asked on 2026-12-03 about the donor blob
(`/run/media/lenovo/Dev/libhoudini/lib64/libhoudini.so`, sha256
`a252c506ea7435d99839f8ae741908f8c19e2d67a445919146128eabe7fee9cb`, 7 391 632 B,
x86-64, stripped):

1. How does the translator use `/system/etc/houdini/cpuinfo.arm64.txt` to fake
   the guest's CPU?
2. Are there leaks that hand a game (COD Mobile and friends) the **real Intel
   CPU**?
3. Can the **number of processors** be assigned dynamically instead of being
   the fixed number in the file?

**Answers, in one line each.**

1. The file is **not served verbatim** by the translator. It is a **template**:
   the translator reads it, takes the text *before* the first `processor\t: `
   plus the **first processor block**, and **replicates that one block once per
   online host CPU** into a 16 KB buffer, which it then serves to the guest
   through a `memfd`. The file's `Features:` line separately becomes the
   guest's **AT_HWCAP / AT_HWCAP2 / AT_HWCAP3**.
2. `/proc/cpuinfo` itself is well covered. The leaks that remain are
   **`AT_PLATFORM`** (the guest is told `"x86_64"`, measured on the device)
   and the **host's x86 `AT_HWCAP`** in the guest's `/proc/self/auxv`. The
   translator patches HWCAP in that file but **not** AT_PLATFORM.
3. **It already is dynamic** — the count comes from
   `/sys/devices/system/cpu/online`, not from the file. The port's own
   `aopc_seed.sh` computes the count with `nproc` and then **clamps it to 8**
   for identity reasons; the clamp is the only thing that makes it fixed.

The measurements behind all three are on this page, and the port's own module
(`aopc-spoof`) already closes what the translator leaks.

---

## 1. The map: six places, one file

Everything the translator does about the guest's CPU is in **six functions**,
all in the blob's `.text`:

| function | what it does | the strings it uses |
|---|---|---|
| `sub_2B6340` | the **open hook**: on a guest `open("/proc/cpuinfo")` it opens the template **read-only** and records its path | `/proc/cpuinfo`, `/system/etc/houdini/cpuinfo.arm64.txt`, `/system/lib64/arm64/cpuinfo` |
| `sub_2C19C0` | the **parser**: reads the host topology, then builds the guest's cpuinfo | `/sys/devices/system/cpu/online`, `cpu%d/cpu_capacity`, `cpu%d/cache/index2/id`, `cpu%d/cache/index3/id`, `processor\t: `, `cpu info parse failed!\n` |
| `sub_2B6480` | the **feature parser**: the file's `Features:` line → the guest's HWCAP bits | `Features` |
| `sub_2C1540` | fakes `/sys/devices/system/cpu/cpu<N>/cpu_capacity` | `/sys/devices/system/cpu/cpu`, `cpu_capacity` |
| `sub_2AEF10` | fakes **`uname()`** | `x86_64`, `aarch64`, `3.8.0` |
| `sub_2B6000` + `sub_2B5EF0` | copies the host's **auxv** for the guest and patches the feature bits in it | `/proc/self/auxv`, `proc_auxv` |

The interception point is the **guest's `open`/`fopen`**, not the syscall:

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

Two consequences worth writing down, because they are easy to get wrong:

* **The path match is an exact `strcmp`** (`sub_B9B60` *is* `strcmp`). Only
  the literal `"/proc/cpuinfo"` is faked — `"/proc/./cpuinfo"`,
  `"/proc/self/../cpuinfo"` and `"//proc/cpuinfo"` are **not**, and those
  reach the **host's real** `/proc/cpuinfo` with the Intel model name in it.
  A game that opens the canonical path is safe; a game that opens a
  non-canonical path is not.
* **A write-mode open is not faked.** `(flags & 3) != 0` falls through to the
  real open.

The fake is served by a **`memfd`** (`sub_2C1370`: `memfd_create("cpuinfo",
MFD_CLOEXEC)`, write, `lseek` to 0), not by a file. The memfd is cached in a
global behind a compare-and-swap, so it is created once per process.

## 2. The parser: where the processor count really comes from

`sub_2C19C0` is 4 605 bytes of code and does two unrelated jobs.

**Job one — the host topology.** It opens
`/sys/devices/system/cpu/online` and parses it as a **CPU-id list** (it
expands `"0-15"` into sixteen ids), into a 256-byte array. Then, for **each
id**, it:

* pins itself to that CPU (`sched_setaffinity` + `sched_getcpu`, syscalls
  203 / 309) and checks it really landed there — it retries three times and
  **gives up on the whole thing** if the affinity does not take;
* reads `/sys/devices/system/cpu/cpu<N>/cpu_capacity` and keeps the CPU with
  the **highest** capacity as `dword_6813B0` (the "big" core);
* reads `.../cache/index3/id` and `.../cache/index2/id` and buckets the CPUs
  by their cache-id grouping;
* executes **`cpuid` leaf 4** inline, to walk the host's cache hierarchy.

**Job two — the guest's cpuinfo.** After the topology pass it opens the
template file and **rebuilds** it:

```c
v119 = strstr(file, "processor\t: ");        // the FIRST one
v122 = strstr(v119, "\n\n");                 // the end of the FIRST block
memcpy(&guest_buf, file, v119 - file);       // the preamble before the tag
for (i = 0; i < N; i++) {                    // N = number of online host CPUs
    sprintf(&guest_buf[pos], "processor\t: %d", i);
    memcpy(&guest_buf[pos], first_block_body, body_len);   // the SAME body, N times
}
```

So:

* **N is the number of online host CPUs**, read from
  `/sys/devices/system/cpu/online`. **Not** the number of `processor` blocks
  in the file.
* **Only the first block is used.** The file's blocks 2..N are ignored, and so
  is everything after the first block — which on this port includes the
  `Hardware:` line. The port's file gives each core a different
  `CPU part` (0x001 / 0x002 / 0x004 for the SM8550's three clusters); **the
  translator replicates block 0's `CPU part` to every core** and drops the
  `Hardware` line entirely.
* The **preamble** (everything before the first `processor\t: `) is copied
  verbatim. The port's file has none, so the guest's cpuinfo starts straight
  at `processor\t: 0`. The **staging** copy in
  `/run/media/lenovo/Dev/libhoudini/etc/houdini/cpuinfo.arm64.txt` *does* have
  the preamble `Processor\t: AArch64 Processor rev 1 (aarch64)` — and that is
  the **Android emulator's** cpuinfo, which is what the port's
  `aopc_seed.sh` deliberately removed.

### The three gates, and what happens when they fail

The fake is only built if **all three** hold:

| gate | where | what happens if it fails |
|---|---|---|
| **more than 4 online CPUs** (`v10 > 4`) | `sub_2C19C0` | `byte_8DC308` stays 0 → **no fake at all** |
| **at least 2 CPUs** with a readable `cpu_capacity` | `v139 >= 2` | same |
| the generated buffer stays **under 16 KB** | `v138 + v134 + 1 > 0x3FFF` | the loop breaks with `byte_8DC308 = 0` → **no fake at all** |

When the fake is not built, the guest falls through to `sub_2B5E40`, whose
`cpuinfo` table's slot 60 is `sub_2B6460` — and that returns the **template
file's path**. So the fallback is the file **verbatim** (whatever blocks it
has), not the host's cpuinfo. The host's real `/proc/cpuinfo` is only
reachable through a **non-canonical path**, as in `1.

**And on this port, that fallback is the path the guest takes.** Measured on
2026-12-25 with `tools/guest-cpuinfo-probe.c` — a static arm64 binary that
reads `/proc/cpuinfo` *inside* the translator, so its open lands on the
donor's hook — the guest sees the port's file **verbatim**: **1557 bytes**,
**eight** `processor` blocks, and the `Hardware` line **present**. The
rebuild would have given sixteen blocks (one per online host CPU), all of
them block 0, and no `Hardware` line at all. So on this port the port's
file **is** the guest's cpuinfo, byte for byte, and every change to the file
reaches the guest unchanged. Which of the three gates closes is not read out
of the code yet; the gate's own inputs are all present on the port
(`cpu_capacity` reads 1024, the cache ids are there, 16 CPUs are online).

**The 16 KB ceiling** is the practical one. A block is ~190 bytes, so the
translator can carry about **80** cores before the whole mechanism gives up.
And the `Features:` line has a **second, tighter** limit the port does not
know about: `sub_2B6480` reads the file with a **1024-byte** buffer
(`sub_2A50A0(1024)`), so **the `Features:` line must be inside the first
1 KB of the file** or the guest gets **no** HWCAP at all.

## 3. The `Features:` line is the guest's AT_HWCAP

`sub_2B6480` scans the file for the first line that starts with `Features`,
tokenises it, and maps each token to a bit through three tables in `.data`:

**AT_HWCAP** (32 names, `0x680910`, one bit each):

| bit | name | bit | name | bit | name | bit | name |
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
`svebitperm` `svesha3` `svesm4` `flagm2` `frint` — bits 0..8.

**AT_HWCAP3** (4 names, `0x681210`): `mte_far` `mte_store_only` `lsfe`
`ls64` — bits 0..3.

Two names are worth a second look: **`cpuid`** (HWCAP bit 11) is a **legit
ARM64 feature** — the EL0 access to the CPUID space — not the x86
instruction; and **32-bit** names (`neon`, `vfp`, `thumb`, …) are simply
**not in the tables** and are ignored, which is why the port's
`aopc_seed.sh` comment says so.

The port's Features line
(`fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp lrcpc dcpop asimddp`)
is **0x1187FF**. The port's own retired module used to compute the same
**0x1FF** from the old ten-token line, bit for bit, which was a useful
cross-check on the table above; today the donor is the only implementation
(the module is retired and nothing in the port's own patches touches the
auxv). **What the table says is not what the donor survives**, and the two
are not the same: §3.1 has the measurement behind the line — the length it
may be, the one name it refuses, and the instructions it mis-executes.

Two of the bits are **masked off** by the translator if the host cannot
support them (`sub_382210` and the `unk_87AFD4` / `unk_87AFC8` flags), so
the guest's HWCAP is "what the file says, minus what this CPU cannot do".

### 3.1 The line's two limits, and the instructions it promises, measured on the port (2026-12-25)

The table above says what the donor **knows**. It does not say what the donor
**survives**, and the two are not the same. The line has a length limit, one
of the 32 names is refused outright, and one more is executed wrongly.

**The length.** `sub_2B6480` copies every line of the file into a
`char v33[128]` on its stack (`sub_486010(v33, line, len + 1)`, then
`v33[len] = 0`), so a line may be at most **127** characters. With the
kernel's `Features\t: ` prefix that leaves **116** for the value. One
character more is fatal, and it is the donor's own marker:

```
houdini : [18731] dead: 0x1001, 1229
F libc  : Fatal signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), fault addr 0xdead1001
```

`dead: 0x%x, %d` is the donor's fatal path (`s_000061`): it prints the code,
writes a byte to `0xDEAD0000 + code` — that write is what faults, and the
fault address *is* the marker — and then sends itself SIGILL and SIGABRT.

Measured on the port: a value of **116** characters runs, **117** dies, and
the limit is the **line**, not the value (the same 116-character value with
three extra spaces after the colon dies as well), and not the file (a
300-byte line elsewhere in the file is harmless).

**The refused name.** `cpuid` is the one token that kills the guest on its
own: with it in the line the app dies with `Fatal signal 4 (SIGILL), code 0
(SI_USER)` — a *deliberate* kill — before the donor's first log line, and
without it the same app runs. The donor's own marker is **not** printed in
that case, so this is a different path from the length limit.

**What the donor can execute.** A token is a promise to the guest, and the
port's rule is that the line carries only the promises the translator can
keep. `tools/feat-probe.c` is the port's own instrument for that: a static,
libc-free arm64 binary that runs one instruction per test, each in its own
forked child, so an instruction the translator cannot execute (SIGILL in the
child) does not hide the answers to the others. (It takes no arguments: the
donor calls the guest's entry with `argc = 0`, so there is no argv to read.)

Measured on the port:

| token | the instruction | the translator |
|---|---|---|
| `aes` | `AESD` | executes, right |
| `sha1` | `SHA1C` | executes, right |
| `sha2` | `SHA256H` | executes, right |
| `asimdhp` | `FCVT` / `FADD h` | executes, right (1.0 + 2.0 = 3.0) |
| `fphp` | `STR h` / `LDR h` | executes, right (7.0 round trip) |
| `asimdrdm` | `FRINTX` | executes, **wrongly**: 2.5 answers 2, ARM says 3 |
| `lrcpc` | `LDAPR` | executes, right |
| `asimddp` | `SDOT` | executes, right |
| `atomics` | `LDADD` | executes, and the value is **not** ARM's (below) |
| `sha3` | `EOR3` | **SIGILL** |
| `sm3` | `SM3SS1` | **SIGILL** |
| `sm4` | `SM4E` | **SIGILL** |
| `sha512` | `SHA512H` | **SIGILL** |
| `sb` | `SB` | **SIGILL** |
| `paca` | `PACIA` | **SIGILL** |

So the line carries `fphp`, `asimdhp`, `lrcpc` and `asimddp`, and leaves
out `cpuid` (fatal) and `asimdrdm` (mis-executed).

**The line cannot grow.** The rest of the real phone's vocabulary is
**refused** (`cpuid`, killed at start-up), **unexecutable** (`sha3`,
`sm3`, `sm4`, `sha512`, `sb`, `paca` — six instructions, six SIGILLs
in the translator) or **not measurable** with the toolchain the port has
(`jscvt`, `asimdfhm`, `ilrcpc`, `bti`, `frint`, `i8mm`: the assembler
knows no extension for them, so the probe cannot even state them). A
**missing** token is safe — a guest that sees no SHA3 takes the slower path —
while an **extra** one is not: the guest believes the instruction exists and
the next use of it is a SIGILL in the middle of a game. That asymmetry is
the port's rule, and it is why the line stops at fourteen tokens.

**The LSE atomic is still open.** `LDADD` with the addend 7 on a cell that
holds `0x11223344` returns the old value right and leaves the cell at
`0x22446688` — the cell **doubled** instead of taking the addend. That was
reproduced twice, byte for byte; a third run, with two atomics in a row, did
not reproduce it, so the picture is not settled. The token `atomics` stays in
the line because the port's games ask for `AT_HWCAP_ATOMICS`; this finding
is about the translator's LSE path, not about the line.

## 4. The leaks

### 4.1 What is **not** a leak

* **`/proc/cpuinfo`** — faked (exact path), with a *file-verbatim* fallback.
* **`uname()`** — `sub_2AEF10` rewrites `utsname.machine` to
  **`"aarch64"`** and `utsname.domainname` too, and forces
  `utsname.release` to at least **3.8.0**. (It does **not** touch
  `utsname.version`, which is the kernel's build string.)
* **`/sys/devices/system/cpu/cpu<N>/cpu_capacity`** — faked to `"1024\n"`.
* **The guest's own `getauxval(AT_HWCAP)`** — the translator's HWCAP is what
  it answers with.

### 4.2 What **is** a leak, and how big it is

**The host's auxv reaches the guest.** `sub_2B6000` copies the host's
`/proc/self/auxv` into `<app>/cache//proc_auxv` and points the guest's
`/proc/self/auxv` at that copy. The copy is the **host's auxv with four
entries patched** by `sub_2B5EF0`:

| auxv tag | patched to |
|---|---|
| `AT_HWCAP` (16) | the ARM bits from the file's `Features:` line |
| `AT_HWCAP2` (26) | the ARM bits from the file's `Features:` line |
| `AT_HWCAP3` (29) | the ARM bits from the file's `Features:` line |
| `AT_HWCAP4` (30) | 0 |
| **`AT_PLATFORM` (15)** | **NOT PATCHED** |

**`AT_PLATFORM` stays `"x86_64"`.** And the copy keeps every other x86 tag
(`AT_EXECFN`, `AT_PHDR`, `AT_BASE`, `AT_SYSINFO_EHDR`…).

**Measured on the port**, from the module's own probe log
(`/data/user/0/aopc.osarch.probe/files/aopc-spoof.log`, the port's ARM64
probe app):

```
[probe] getauxval(AT_PAGESZ)=4096 getauxval(AT_PLATFORM)=x86_64
[auxv] the AT_HWCAP entry is added: 0x1ff, from "fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics"
[auxv] AT_HWCAP2 is now 0 (was 0x2)
[auxv] AT_HWCAP3 is now 0 (was 0x21)
[auxv] the process's getauxval(AT_HWCAP) is now 0xbfebfbff
[auxv] AT_PLATFORM is now "aarch64" (entry at 0x7ffe16af2fc8, was 0x7ffe16af3019)
```

Read that carefully, because it is the whole leak in three lines:

* the guest's `getauxval(AT_PLATFORM)` returns **`"x86_64"`** — the probe
  printed it before the module had repointed the entry;
* the host's `AT_HWCAP` is **`0xbfebfbff`** — SSE2, SSSE3, SSE4.1, SSE4.2,
  POPCNT, MOVBE, AES, AVX, F16C, RDRAND, AVX2, FMA, BMI1, BMI2, RDSEED, ADX,
  SMAP, SHA-NI … **the host CPU's entire instruction set, in one word**. The
  module replaces it with **`0x1ff`**, the ARM set;
* the host's `AT_HWCAP2 = 0x2` (BMI1) and `AT_HWCAP3 = 0x21` are zeroed.

**This is the answer to question 2.** A game that reads `getauxval(AT_HWCAP)`
or `/proc/self/auxv` and knows the ARM64 layout gets the **x86 feature word**
— which is not "an Intel CPU model name", but it is *far* more precise: it
says exactly which SIMD extensions the host has, and it is **not** an ARM
feature word. The **model name** itself (`"13th Gen Intel(R) Core(TM)
i5-1340P"`) is **not** reachable — it lives only in the host's
`/proc/cpuinfo`, which is faked, and the guest's own `/proc/cpuinfo` never
carries it.

**The port's module closes both halves**, and the log shows it doing so:
the `AT_HWCAP` entry is set to `0x1ff` and the `AT_PLATFORM` entry is
repointed from the string `"x86_64"` to `"aarch64"`. The probe's line is
printed **before** that repointing, so the leak window is real — it is a race
between the guest's first `getauxval` and the module's init. That is the one
thing in this page the port has **not** closed: a guest that reads
`AT_PLATFORM` in its first milliseconds still gets `"x86_64"`.

### 4.3 The other surfaces the translator does not touch

The translator's interception list is **short**: `/proc/cpuinfo`,
`/proc/<anything>/auxv`, `/proc/<anything>/exe`,
`/sys/devices/system/cpu/cpu<N>/cpu_capacity`. Everything else the guest
asks for is the **host's own file**:

* `/proc/version` — the port's own kernel line, naming the **build host**
  (`lenovo@fedora`). The module substitutes it; the translator does not.
* `/proc/self/maps` — the translator itself rewrites the guest's
  `/proc/self/maps` into `/proc/<pid>/maps` at `houdini+0x2a5d37`, and the
  census ([the single CODM page](../codm/README.md)) records that as a
  live leak: the guest reads the **real** maps.
* `/proc/stat`, `/proc/meminfo`, `/sys/devices/system/cpu/*`, the PCI
  tree, `/proc/self/status`.

The module's `guest_paths` table covers the ones that matter:
`/proc/cpuinfo`, `/proc/meminfo`, `/proc/version`, plus a list of
`prefix` rules that hide `/sys/firmware/*`, `/sys/bus/virtio`,
`/proc/acpi`, `/proc/kcore`, `/proc/mdstat` and the rest.

## 5. Question 3: the processor count is already dynamic

Three levels, and the port is on the **third**:

| level | what the count is | where |
|---|---|---|
| **the translator** | **the number of online host CPUs** (`/sys/devices/system/cpu/online`) | `sub_2C19C0` |
| **the image's seed script** | `nproc`, **clamped to 8** | `aopc_seed.sh`, `CI_N` |
| **the module** | the **static 8 blocks** of `assets/cpuinfo.sm8550` | `tools/aopc-spoof` |

The image's generator already does the work:

```sh
CI_N=$(nproc 2>/dev/null)
case "$CI_N" in ''|*[!0-9]*) CI_N=8 ;; esac
[ "$CI_N" -le 8 ] || CI_N=8          # <- the clamp: the claim is a Tab S9 Ultra
[ "$CI_N" -ge 1 ] || CI_N=8
...
while [ "$i" -lt "$CI_N" ]; do ci_block "$i" >> "$CI.tmp"; i=$((i + 1)); done
```

**The clamp is the only thing that makes the count fixed**, and it is there for
a reason worth keeping: the port claims to be a **Galaxy Tab S9 Ultra**, which
has **eight** cores, and `ro.product.cpu.abilist`, the guest's cpuinfo and
the properties have to agree — a guest that counts sixteen processors on a
claimed eight-core tablet is a guest that has found the seam.

**But the module overrides both of the above on this device.** Its
`guest_paths` rule answers the guest's `/proc/cpuinfo` with
`/data/local/tmp/aopc-guest/cpuinfo.arm64`, and its log says so:

```
[guest] /system/etc/houdini/cpuinfo.arm64.txt is answered with /data/local/tmp/aopc-guest/cpuinfo.arm64
[guest] /proc/cpuinfo is answered with /data/local/tmp/aopc-guest/cpuinfo.arm64
```

So the guest sees the module's file **verbatim** — 8 blocks, with the
`Hardware:` line and the per-cluster `CPU part` values — and the
translator's own synthesis (16 blocks, block 0 repeated, **no** `Hardware`
line) never reaches it. **The module's rule is the effective one**, and it is
a *static file*, so the count is fixed at 8 by the file and not by anything
in the translator.

### What to change if the count has to move

* **To move the count and keep it consistent**: edit the **module's** cpuinfo
  (`tools/aopc-spoof/assets/cpuinfo.sm8550` and the profile's
  `cpu.arm64.txt`) **and** the image's generator (`CI_N`'s clamp) **and**
  the properties that claim a core count. `tools/precheck.sh` already
  compares the image's `CI_FEAT` with the profile's `Features:` line and
  the profile layout with the image's — the **block count** is the one thing
  it does not compare yet.
* **To let the translator do the counting** (i.e. to make the guest see the
  host's real core count, with the template's block 0 repeated): **drop the
  module's `/proc/cpuinfo` rule**. Then the translator's synthesis takes
  over and produces N blocks — but **N = 16** on this host, **block 0's
  `CPU part` on every core**, and **no `Hardware:` line**. That is a
  *different device*, not a different core count.
* **To pin the count without touching the file**: **the host's online CPU
  set** is the input the translator reads. `/sys/devices/system/cpu/online`
  is writable by root, and the translator reads it **at every process start**,
  so the count follows the host's CPU set with no rebuild. That is the
  *translator's* dynamic knob; the port does not use it, because the port's
  identity is a fixed eight-core tablet.

## 6. What was measured, and how

* **IDA 9.5**, headless through the ida-mcp server, against the existing IDB
  `/run/media/lenovo/Dev/libhoudini/lib64/libhoudini.so.i64` (75 MB,
  already built by the earlier rounds — see
  [08-methodology.md](08-methodology.md) for the traps).
* **The live port**, `192.168.31.182:33445`, root, with the module installed
  and armed. The host is a **13th Gen Intel(R) Core(TM) i5-1340P**, **16**
  online CPUs (`/sys/devices/system/cpu/online` = `0-15`),
  `ro.dalvik.vm.native.bridge=libnb.so`.
* The module's own probe log is the source of the AT_PLATFORM / AT_HWCAP
  measurements; it is the port's own instrument, not a new one.

### Not claimed

* **No ARM64 program was run against the translator to read its
  `/proc/cpuinfo` byte for byte.** The synthesis was read out of the
  decompilation; the module's log shows the *module's* rule winning on this
  device, so the translator's own output was never observed end to end.
* The **`AT_PLATFORM` window** — a guest that reads it before the module's
  init — was **not** closed and **not** timed. It is a window, not a
  measurement.
* The **1024-byte `Features:` limit** was read out of the code; no file was
  made to hit it.
* The translator's **fallback** (the template served verbatim when the fake
  cannot be built) was not exercised on the device — this host has 16 CPUs,
  so the fake is built.

## See also

* [10-cpu-vendor-gate.md](10-cpu-vendor-gate.md) — the other half of the
  host-CPU story: the blob's four `GenuineIntel` comparisons.
* [09-libnb-the-runtime-shim.md](09-libnb-the-runtime-shim.md) — the shim that
  loads and patches the blob.
* [the single CODM page](../codm/README.md) —
  what the anti-cheat actually reads, measured.
* [the single CODM page](../codm/README.md) —
  the phone the port claims to be, the meminfo substitute, and the
  \`ro.arch\` finding (page 47 was deleted in the 2026-12-05 cleanup; its
  content is in the pages that survived).
