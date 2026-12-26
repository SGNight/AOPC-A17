# 10 — Is there an AMD blocker in `libhoudini.so`?

**Question.** This port runs ARM64 games through Intel's Houdini translator. The
host is an Intel PC today. If the port is to run on an **AMD APU**, does
`libhoudini.so` have a blocker that makes it work only on an Intel CPU?

**Answer. Yes, and it is not subtle.** The donor blob compares the host CPU's
vendor string against **`"GenuineIntel"`** in **four** places, and there is
**no** `"AuthenticAMD"` anywhere in the binary — not as a constant, not as a
string. On a non-Intel CPU the translator does not fall back to a slower path
or a reduced feature set: it **reports an error and stops**, and in the first
of the four it **hangs before it translates a single block**.

The rest of this page is the evidence, the four sites with their addresses,
what each one does on a non-Intel CPU, and a **24-byte patch** that removes
the gate — expressed in libnb's own patch-table format, and verified offline
against the pristine donor.

| Artefact | Value |
|---|---|
| Donor blob | sha256 `a252c506ea7435d99839f8ae741908f8c19e2d67a445919146128eabe7fee9cb` |
| Size | 7 391 632 B (`.text` = 0xB9B60 + 0x3DC995 = **4 049 301 B**) |
| Analysis copy + IDB | `/run/media/lenovo/Dev/libhoudini/lib64/` (`libhoudini.so.i64`) |
| IDA | 9.4, headless (`idat -A -S…`), 5042 functions |
| Scripts + raw output | `/run/media/lenovo/Dev/libhoudini/cpu-vendor-gate/` |
| Host CPU of the analysis machine | `GenuineIntel`, Intel Core i7-14650HX |

---

## 1. The census: every vendor comparison in the whole blob

A byte-level sweep of the entire `.text` for the three CPUID-leaf-0 vendor
dwords, cross-checked against IDA's instruction list, is **exhaustive** — the
constants are distinctive enough that a raw search cannot miss them:

| constant | meaning | raw hits in `.text` | sites |
|---|---|---:|---|
| `0x756E6547` | `"Genu"` (EBX) | 4 | 4, all accounted for below |
| `0x49656E69` | `"ineI"` (EDX) | 4 | 4 |
| `0x6C65746E` | `"ntel"` (ECX) | 4 | 4 |
| `0x68747541` | `"Auth"` (AMD EBX) | **0** | — |
| `0x69746E65` | `"enti"` (AMD EDX) | **0** | — |
| `0x444D4163` | `"cAMD"` (AMD ECX) | **0** | — |

So the blob knows exactly one vendor string. There is no AMD branch, no
"unknown vendor" branch, and no feature-table entry for AMD.

The same sweep on the **strings**: no `"GenuineIntel"`, no `"AuthenticAMD"`,
no `vendor_id`. The only `Intel` strings in 7.4 MB are `"INTEL_ISA_DISABLE"`
and the `Intel(R) oneAPI DPC++/C++ Compiler` banner of the disassembler it
embeds.

### The shape of the check

Every one of the four sites is the same code, three times over:

```
    cpuid                      ; leaf 0: EAX = max leaf, EBX/ECX/EDX = vendor
    cmp  ebx, 0x756E6547       ; "Genu"
    jnz  <mismatch>            ; <- one branch per register
    cmp  edx, 0x49656E69       ; "ineI"
    jnz  <mismatch>
    cmp  ecx, 0x6C65746E       ; "ntel"
    jnz  <mismatch>
```

and the **first** three of the four are wrapped in a self-decaying counter:

```
    if ( ++counter > threshold ) {
        counter = 10;
        threshold = min(10 * threshold, 0xF4240);
        cpuid;  ...compare...  ...mismatch...
    }
```

The counter/threshold pairs live in **`.data`**, not `.bss`, and are
**pre-initialised to 10**:

| counter | threshold | initial value |
|---|---|---|
| `0x67BBAC` | `0x67BBB0` | `0x0A` |
| `0x67BC00` | `0x67BC04` | `0x0A` |
| `0x674670` | `0x674674` | `0x0A` |

`++counter > threshold` is therefore `11 > 10` — **true on the very first
call**. The check is not something the translator might reach only later; it
is the first thing each of these functions does. (After that it repeats at
calls 11, 101, 1001, … — the threshold grows tenfold each time and is capped
at 1 000 000.)

The fourth site, in the CPU-feature library, is the same comparison but it
**already has an escape hatch**: the caller's first argument lands in `ebp`
(`mov ebp, eax` at `0x494756`) and the vendor compares are skipped when
`ebp == 0`. The only caller passes **zero** (`xor eax, eax` at `0x43E624`
before the call at `0x43E648`), so the escape hatch is **not** used.

---

## 2. The four sites, and what each does on a non-Intel CPU

| # | function | what it is | on a non-Intel CPU |
|---|---|---|---|
| 1 | `sub_291CF0` (`0x291CF0`) | pool / CPU bring-up | reports an error, then **returns early** — the pool work is skipped |
| 2 | `sub_292B40` (`0x292B40`) | per-CPU pool init, called once per core through the `s_000024…s_000041` chain | reports an error, then **returns early** — that core's pool is not initialised |
| 3 | `sub_445B70` (`0x445B70`) | **the translation dispatcher** — the hot path | reports an error, then `sub_D9F80` → `sub_446AF0(3,1)` → `sub_1A0520` → `sub_D2700(3,1,0)` (`__noreturn`) → `jmp short loc_D9FA0`, a **self-loop**: fatal error and an infinite spin |
| 4 | `sub_4946B1` (`0x4946B1`) | the CPU-feature library that feeds the translator's CPU-capability tier | returns **without publishing the feature bitmap**, so its caller spins forever — see below |

### Site 4 is the first one that bites, and it is a hang

The feature library publishes its result into `xmmword_9F9C90` (`.bss`) on the
**success** path only:

```
0x495267  mov  rax, qword ptr [rsp+var_3A8+8]
0x49526C  test ebp, ebp
0x49526E  jz   short loc_495295          ; ebp == 0 -> publish 9F9C90 only
...
loc_495295:
0x495295  lea  rcx, xmmword_9F9C90
0x49529C  mov  [rcx+8], rax
0x4952A4  mov  [rcx], rax
0x4952A7  jmp  loc_494CDF               ; -> epilogue
```

The **mismatch** path writes a *different* global and returns:

```
loc_494CD4:                              ; the vendor mismatch lands here
0x494CD4  movaps xmm0, [rsp+var_3A8]
0x494CD8  movaps cs:xmmword_9F9C80, xmm0   ; a different global
0x494CDF  xor   eax, eax
0x494CE1  <restore xmm0..xmm15> ... retn
```

`xmmword_9F9C90` is therefore **never written** on a non-Intel CPU. Its
caller is a spin loop:

```
0x43E639  lea  rcx, xmmword_9F9C90
0x43E640  mov  rax, [rcx]
0x43E643  test rax, rax
0x43E646  jnz  short loc_43E64F          ; published -> done
0x43E648  call sub_495461                ; ask the feature library again
0x43E64D  jmp  short loc_43E640          ; <- and again, forever
```

So on an AMD APU the translator **hangs in CPU-feature detection**, calling
the feature library in a tight loop, and never reaches translation at all.
That is the first of the four failures, and it is not a crash — it is a
100 %-CPU spin.

### The wait is doubled, and it is at init

The spin is not one loop but **two**, nested:

```
sub_43E610:   while (*(qword*)&xmmword_9F9C90 == 0)  feature_library();   ; the bitmap
sub_43E4E0:   while (dword_9F9C00[0] == 0)           sub_43E610();       ; the tier
sub_43E560:   while (dword_9F9C00[0] == 0)           sub_43E610();       ; the tier
```

`dword_9F9C00` is the **CPU capability tier**, and it is what selects the
translator's code-generation strategy — the tier table is indexed directly:

```
0x43E4E0  sub_43E4E0:
            v8 = dword_9F9C00[0];
            if (v8 == 0) { do { sub_43E610(...); } while (dword_9F9C00[0] == 0); }
            v9 = 11; if (v8 < 11) v9 = v8;
            v10 = off_66E880[v9];            ; <- eleven CPU tiers, chosen by index
            _InterlockedCompareExchange64(&off_70D080, v10, 0);
            return off_70D080();
```

Neither `xmmword_9F9C90` nor `dword_9F9C00` is ever written on a non-Intel
CPU, because both are published only on the feature library's **success**
path. The tier dispatchers live in the translator's init path
(`off_70D080` / `off_70D0C0` are installed function-pointer slots), so the
hang happens **before any translation happens at all** — it is not a
per-block failure, it is a failure to start.

### Site 3 is the one that would bite if site 4 were fixed

`sub_445B70` is the dispatcher every translated block goes through. Its
mismatch path is terminal:

```
loc_4466ED:
0x4466ED  call sub_D9F40                 ; build the error object
0x4466F2  mov  rdi, rax
0x4466F5  call sub_47B050                ; report it
0x4466FA  call sub_D9F80                 ; -> the trap below
```

and the trap ends in a jump to itself:

```
sub_D9F80:
0xD9F80  push rax
0xD9F81  mov  edi, 2Eh                    ; '.'
0xD9F86  call sub_2AC640                  ; -> sub_2AD380 -> sub_446AF0(3,1)
0xD9F8B  mov  edi, 219Eh
0xD9F90  mov  esi, 17Bh
0xD9F95  call s_000061                    ; the error log
0xD9F9A  nop  word ptr [rax+rax]
0xD9FA0  jmp  short loc_D9FA0             ; <- spin forever
```

`sub_446AF0(3,1)` calls `sub_1A0520` → `sub_D2700(3,1,0)`, which IDA marks
`__noreturn`: it builds an internal error object with a handler and hands it
to the translator's own exception machinery (`sub_D2730`).

### Why the blob cannot simply call `abort()`

The import table is worth quoting because it constrains what the failure can
look like: 82 imports, and **not one** of `abort`, `exit`, `_exit`,
`raise`, `kill`, `abort_message`, `exit_group` or `quick_exit`. What it does
import is `syscall@@LIBC` (used only by three thunks next to the feature
library), `__cxa_throw`, `std::terminate`, `__system_property_get`,
`dlopen`/`dlsym` and `setenv`.

So the mismatch path cannot abort the process the ordinary way. It reports
through the translator's internal error framework and then **spins**. Which
is exactly what the machine code says.

---

## 3. What is **not** Intel-specific (so the fix is not a dead end)

A gate that can be removed is only useful if the rest of the blob is
vendor-neutral. Measured, not assumed:

* **No MSR access at all.** A raw byte sweep finds seven `0F 32` (`rdmsr`)
  and three `0F 30` (`wrmsr`) candidates, and **IDA decodes none of them as
  an instruction** — every hit is an immediate operand, a jump-table entry or
  data. There is therefore **no Intel-only MSR dependency**: no
  `IA32_TSC_ADJUST` (0x3B), `IA32_MISC_ENABLE` (0x1A0), `IA32_PERF_CTL`
  (0x199), `IA32_TSC_DEADLINE` (0x6E0), `APERF`/`MPERF` (0xE7/0xE8) — none of
  which AMD implements, and each of which would raise `#GP` on an AMD part.
  The translator never touches a model-specific register.
* **No host CPU identity parsing.** The blob opens `/proc/cpuinfo` in two
  places (`sub_2B6340`, `sub_2C14D0`), and **both are the guest
  interception**: they answer the *guest's* `open("/proc/cpuinfo")` with
  `/system/etc/houdini/cpuinfo.arm64.txt`. Neither reads `vendor_id`. A third
  `/proc/cpuinfo` string (`0x67F728`) has **zero** code references.
* **The `AMD3DNOW` / `AMD_K10` / `SYSCALL_AMD` / `WRMSRNS` strings are not
  gates.** They are the **Intel XED** name tables that the embedded
  disassembler uses (`AMD3DNOW` and `AMD_K10` are XED *CPU-model* names,
  `SYSCALL_AMD` is XED's name for AMD's `SYSCALL` alias). They are
  referenced from `.data.rel.ro` name tables at `0x646E60`, `0x649050`,
  `0x643BE0`, `0x4961AB` — data, not decisions.
* **The one `xgetbv`** (`0x494F8F`) is the standard XCR0 read, guarded by
  `OSXSAVE` exactly as it should be.
* The **ISA floor** the translator needs is a feature question, not a vendor
  question: SSE4.2, SSSE3, MOVBE and POPCNT are used unconditionally
  (see `/run/media/lenovo/Dev/libhoudini/ANALYSIS-2026-10-23.md` §4, in the
  donor's own directory), and every AMD APU of the last decade has all four.
  The **vendor string is the only thing standing in the way**.

---

## 4. The patch: 24 bytes, in libnb's own format

> **Status: in the table.** These 24 sites are in
> `android_17/device/aopc/aopc/libnb/src/patches/houdini_17_39885/`
> (one file per patch; the table was one file until 2026-12-23), built,
> installed on the port and measured — see
> [§5](#5-the-patch-built-installed-and-measured-2026-11-29).

The gate can be removed the same way the port removes everything else from
this blob: **a byte patch applied in memory by `libnb.so`**, with the table
saying what each byte does.

### Why these bytes

Each of the twelve branches is a `jnz rel32` (`0F 85`). Writing the `rel32`
to **zero** turns it into `jnz $+0`, which jumps to the instruction
immediately after it — **exactly where the not-taken path goes**. The branch
becomes a no-op, the comparison stops deciding anything, and the "Intel"
path is taken unconditionally on whatever CPU the host has.

That was chosen over the alternatives deliberately:

| candidate | why not |
|---|---|
| flip `jnz` → `jz` (`0F 85` → `0F 84`) | it inverts the sense: on **Intel** the comparison *is* equal, so `jz` would be taken and the Intel host would take the mismatch path. It breaks the port as it stands today. |
| NOP the leading `0F` (`0F 85` → `90 85 …`) | the instruction becomes `test eax, [rbp+disp32]`: a **memory read at an unpredictable address**. It decodes cleanly, but it can fault. |
| rewrite the `cmp` immediates to `"AuthenticAMD"` | it makes the patch **vendor-specific**: it would work on AMD and break the port on Intel. |
| NOP the whole 6-byte `jnz` | correct, but 12 × 6 = 72 bytes and it destroys the instruction's alignment padding; `rel32 = 0` is the same effect in 24 bytes and keeps every instruction in place. |

### The table

`rel32` is little-endian, and only the **non-zero** bytes need to be written,
so each `jnz` costs exactly **two** single-byte edits. The whole patch is
**24 bytes**, and it fits `libnb`'s existing `PatchSite` struct
(`vaddr`, `expect`, `replace`, `name`, `what`) unchanged:

```c
// vaddr, expect, replace, name, what
{0x00291DC1, 0x43, 0x00, "vnd_pool_ebx", "pool init: GenuineIntel branch neutralised"},
{0x00291DC2, 0x02, 0x00, "vnd_pool_ebx", "pool init: GenuineIntel branch neutralised"},
{0x00291DCD, 0x37, 0x00, "vnd_pool_edx", "pool init: GenuineIntel branch neutralised"},
{0x00291DCE, 0x02, 0x00, "vnd_pool_edx", "pool init: GenuineIntel branch neutralised"},
{0x00291DD9, 0x2B, 0x00, "vnd_pool_ecx", "pool init: GenuineIntel branch neutralised"},
{0x00291DDA, 0x02, 0x00, "vnd_pool_ecx", "pool init: GenuineIntel branch neutralised"},
{0x00292B97, 0x8E, 0x00, "vnd_cpu_ebx", "per-CPU pool init: GenuineIntel branch neutralised"},
{0x00292B98, 0x02, 0x00, "vnd_cpu_ebx", "per-CPU pool init: GenuineIntel branch neutralised"},
{0x00292BA3, 0x82, 0x00, "vnd_cpu_edx", "per-CPU pool init: GenuineIntel branch neutralised"},
{0x00292BA4, 0x02, 0x00, "vnd_cpu_edx", "per-CPU pool init: GenuineIntel branch neutralised"},
{0x00292BAF, 0x76, 0x00, "vnd_cpu_ecx", "per-CPU pool init: GenuineIntel branch neutralised"},
{0x00292BB0, 0x02, 0x00, "vnd_cpu_ecx", "per-CPU pool init: GenuineIntel branch neutralised"},
{0x00445BD3, 0x16, 0x00, "vnd_disp_ebx", "translation dispatcher: GenuineIntel branch neutralised"},
{0x00445BD4, 0x0B, 0x00, "vnd_disp_ebx", "translation dispatcher: GenuineIntel branch neutralised"},
{0x00445BDF, 0x0A, 0x00, "vnd_disp_edx", "translation dispatcher: GenuineIntel branch neutralised"},
{0x00445BE0, 0x0B, 0x00, "vnd_disp_edx", "translation dispatcher: GenuineIntel branch neutralised"},
{0x00445BEB, 0xFE, 0x00, "vnd_disp_ecx", "translation dispatcher: GenuineIntel branch neutralised"},
{0x00445BEC, 0x0A, 0x00, "vnd_disp_ecx", "translation dispatcher: GenuineIntel branch neutralised"},
{0x004947BB, 0x15, 0x00, "vnd_feat_ebx", "cpu feature library: GenuineIntel branch neutralised"},
{0x004947BC, 0x05, 0x00, "vnd_feat_ebx", "cpu feature library: GenuineIntel branch neutralised"},
{0x004947C9, 0x07, 0x00, "vnd_feat_edx", "cpu feature library: GenuineIntel branch neutralised"},
{0x004947CA, 0x05, 0x00, "vnd_feat_edx", "cpu feature library: GenuineIntel branch neutralised"},
{0x004947D7, 0xF9, 0x00, "vnd_feat_ecx", "cpu feature library: GenuineIntel branch neutralised"},
{0x004947D8, 0x04, 0x00, "vnd_feat_ecx", "cpu feature library: GenuineIntel branch neutralised"},
```

The twelve `jnz` instructions and their targets, before the patch:

| vaddr | target | meaning |
|---|---|---|
| `0x291DBF` / `0x291DCB` / `0x291DD7` | `0x292008` | pool init, EBX/EDX/ECX |
| `0x292B95` / `0x292BA1` / `0x292BAD` | `0x292E29` | per-CPU pool init, EBX/EDX/ECX |
| `0x445BD1` / `0x445BDD` / `0x445BE9` | `0x4466ED` | translation dispatcher, EBX/EDX/ECX |
| `0x4947B9` / `0x4947C7` / `0x4947D5` | `0x494CD4` | CPU feature library, EBX/EDX/ECX |

### The offline verification

`/run/media/lenovo/Dev/libhoudini/cpu-vendor-gate/verify-patch.py` applies the
table to the **pristine donor** and checks the result with capstone:

1. every one of the twelve sites is a `0F 85` in the pristine file (the
   script asserts it);
2. after the patch, every one of them is a jump to **the next instruction**
   — a no-op;
3. the surrounding instruction stream still decodes, and the three `cmp`s are
   still there, just no longer able to decide anything;
4. the three vendor constants are still in the binary, untouched — only the
   branches were.

```
  0000000000291DBF  pool init #1 / vendor ebx    jne 0x291dc5   no-op (falls through)
  0000000000291DCB  pool init #1 / vendor edx    jne 0x291dd1   no-op (falls through)
  0000000000291DD7  pool init #1 / vendor ecx    jne 0x291ddd   no-op (falls through)
  0000000000292B95  per-CPU pool init / ebx      jne 0x292b9b   no-op (falls through)
  0000000000292BA1  per-CPU pool init / edx      jne 0x292ba7   no-op (falls through)
  0000000000292BAD  per-CPU pool init / ecx      jne 0x292bb3   no-op (falls through)
  0000000000445BD1  translation dispatcher / ebx  jne 0x445bd7   no-op (falls through)
  0000000000445BDD  translation dispatcher / edx  jne 0x445be3   no-op (falls through)
  0000000000445BE9  translation dispatcher / ecx  jne 0x445bef   no-op (falls through)
  00000000004947B9  cpu feature library / ebx     jne 0x4947bf   no-op (falls through)
  00000000004947C7  cpu feature library / edx     jne 0x4947cd   no-op (falls through)
  00000000004947D5  cpu feature library / ecx     jne 0x4947db   no-op (falls through)
```

The bytes the patch expects are the bytes of the **pristine donor**, so
`libnb/tools/check-patches.py` keeps its meaning: a new Intel blob that does
not hold these bytes **fails the build** instead of shipping an unpatchable
bridge. The patch also does not touch the file on disk — the blob that ships
stays the donor, byte for byte.

---

## 5. The patch, built, installed and measured (2026-11-29)

The 24 sites are in **libnb's patch table**
(`android_17/device/aopc/aopc/libnb/src/patches/houdini_17_39885/`), the
shim was rebuilt, installed on the port and measured. This is what happened.

### In the tree

| | |
|---|---|
| The table | `libnb/src/patches/houdini_17_39885/` — one file per patch; the four vendor sites are in `vendor_gate.cpp` |
| The names | `vnd_pool_*`, `vnd_cpu_*`, `vnd_disp_*`, `vnd_feat_*` — the four sites, the three registers |
| The build gate | `libnb/tools/check-patches.py` — **all 27 sites** match the blob that ships |
| The host tests | `libnb/test/` — `patchhex_test` and `patch_engine_test`, both pass |
| The shim | rebuilt: 53 512 B → **69 904 B**; `DT_NEEDED` unchanged (`liblog`, `libhoudini`, `libc`, `libm`, `libdl`) |
| The export surface | unchanged: `NativeBridgeItf` and nothing else — **zero** exported functions |

The build gate is the important one. The expected bytes are the **donor's own**
bytes, so a new Intel blob that moves any of them **fails the build** instead
of shipping a bridge nobody patched — the same guarantee the first three
sites have.

### On the device

Installed with `tools/libnb-install.sh install`, rebooted, and verified with
`tools/libnb-verify.sh`. The file on the device is still the **stock donor**
(`a252c506…`) and the **mapping** holds the patched bytes — the two disagree
at all 27 sites, which is the proof that the patch is in memory only:

```
    ok       @0x291357  file=01 (stock blob)  memory=10 (patched)
    ok       @0x2917cc  file=01 (stock blob)  memory=10 (patched)
    ok       @0x445d11  file=02 (stock blob)  memory=ff (patched)
    ok       @0x00291dc1  file=43 (stock blob)  memory=00 (patched)
    ok       @0x00291dc2  file=02 (stock blob)  memory=00 (patched)
    … 24 of the new sites, all ok …
    ok       @0x004947d8  file=04 (stock blob)  memory=00 (patched)
```

and the shim's own log, from the zygote at boot:

```
libnb: patch summary: 27 applied, 0 already present, 0 failed, 27/27 verified live
libnb: pool_b_count   = 0x0 (expected before initialize: 0x0)
```

**27 applied, 0 failed, 27/27 verified live.** The `pool_b_count = 0x0` line
still holds, so the pool was not sized by the unpatched code before the patch
landed.

### The port still works

The 24 new bytes are supposed to be **inert on Intel** — the comparison
already matches there, so the branch was never taken. That is now measured
rather than argued: Angry Birds 2 (`com.rovio.baba`) was launched fullscreen
and immersive with `tools/game-first-load.sh`:

```
  ok  com.rovio.baba fully drawn in ? (first try, clear=none)
==>  poolBmap=0xffff cpu=216 screenshot=/tmp/first-load.png
```

Exit status **0** (the UI was reached and was still alive), `poolBmap=0xffff`
is the known-good signature, and the screenshot is the game's **animated menu
scene**. The translation is working with all 27 patches in place.

### What is still unproven

* **It has not been run on an AMD APU.** There is no AMD machine on this
  bench — the port's one host is `GenuineIntel` (i7-14650HX). The patch is
  proven to *land* and to be *harmless*; it is not yet proven to *enable*
  translation on AMD, because that needs AMD silicon. §7 has the bundle that
  settles it: the shim, an installer and a verifier, so the test is a
  hot-swap on an AMD machine and a log, not a rebuild.
* **The four sites are the complete set** for *this* blob, because the census
  was over the whole `.text` for the only vendor constants the comparison can
  use. A future Intel build could add a fifth — the `check-patches.py` gate
  is what catches that.
* **Whether an AMD APU is fast enough** for this port is a separate question.
  The translator's ISA floor (SSE4.2, SSSE3, MOVBE, POPCNT) is met by every
  AMD part of the last decade, but the port's measurement of translation
  throughput was taken on an Intel CPU, and nothing here says the numbers
  transfer.

---

## 6. How this was measured

IDA Pro 9.4, headless, against the existing IDB
(`/run/media/lenovo/Dev/libhoudini/lib64/libhoudini.so.i64`, copied to
`/tmp` so the original is not touched — **never run two IDA instances on
the same IDB**). Every script and its raw output are in
`/run/media/lenovo/Dev/libhoudini/cpu-vendor-gate/`:

| script | what it answered |
|---|---|
| `s1_sites.py` | every `cpuid` / `rdmsr` / `wrmsr` / `xgetbv` site, with the leaf or MSR number |
| `s2_decomp.py` | the decompilation of the three vendor-check functions and the bridge callbacks |
| `s3_reporters.py` | who reports the error (`sub_47B050`) and what it calls |
| `s4_fatal.py` | the counter globals' initial values and the reporter's callees |
| `s5_report.py` | the reporting framework |
| `s6_trap.py` | the trap and the feature library's bypass flag |
| `s7_census.py` | the exhaustive vendor-constant census and the `/proc/cpuinfo` readers |
| `s8_final.py` | the feature library's caller and the trap handlers |
| `s9_fatalpath.py` | the import table and the trap's call graph |
| `s10_trap2.py` | `syscall()` users, the feature bitmap's writers |
| `s11_fatal.py` | `sub_D2700`, the fatal-error handler |
| `s12_feat.py` | the feature library's publish path — the hang |
| `s13_order.py` | the two nested spin loops and the CPU-tier dispatch table |
| `verify-patch.py` | the offline proof of the patch table |

The IDA listing is de-obfuscated and occasionally disagrees with the bytes
that actually execute, so the byte-accurate reference for every claim above
is `objdump`/capstone on the donor file itself — the patch table in §4 was
generated from the **file**, not from IDA.

---

## 7. The hot-swap bundle: how the patch gets tested on AMD

The patch is proven to *land* and to be *inert on Intel*. It is not proven to
*enable* translation on AMD, and it cannot be, on this bench. So the shim's
repository carries a **bundle**: everything somebody needs to put the patch on
an AMD machine and see whether it works, without rebuilding an image.

```
release/
├── install.sh              hot-swap the shim onto a running device
├── rollback.sh             put everything back
├── verify.sh               prove the patch is live IN MEMORY
├── collect-logs.sh         gather everything needed to diagnose a failure
├── make-bundle.sh          assemble the tarball
├── README.md               the bundle's own readme
├── RELEASE-NOTES.md        what the release says (the GitHub body)
└── PORTING.md              how to add the shim to another tree
```

`make-bundle.sh` writes `libnb-amd-v0.2.0.tar.gz` (**32 KB, 11 files**): the
patched shim, the binfmt runner, the guest cpuinfo, the two binfmt
registration strings, `patch-sites.txt`, the four scripts, the readme and the
digests.

**Binaries only — no source.** The first bundle carried the shim's whole
source tree (`src/`, `include/`, `test/`, `tools/`, `docs/`) next to the
payload, and that was wrong: the tester is hot-swapping files onto a device,
and a source tree invites him to read the program instead of testing the
binary. The source stays in the shim's repository, where it belongs.

`verify.sh` used to read the patch sites out of the C++ table it shipped, so
the sites are exported as **data** now: `patch-sites.txt`, one line per site
(address, stock byte, patched byte), generated by `make-bundle.sh` from the
same table. The table in `src/` stays the one source of truth.

**The Intel blob is not in it.** It is Intel's proprietary binary, the device
already has it, and the installer checks the device's copy against the stock
digest (`a252c506…`) and **refuses to continue** if it is not that build —
because a blob the byte checks reject would fail the test for a reason that
has nothing to do with the CPU.

### What the installer does, and what it checks

It asks for a root shell **and waits for it** (`adb root` restarts adbd, and a
command sent before that finishes runs as the shell user and fails quietly),
remounts `/system` read-write and **checks that it is writable**, backs the
files it is about to replace up into
`/data/local/tmp/libnb-amd-backup` — keeping an existing backup rather than
overwriting it with the files the last run installed — writes the shim and
its neighbours, sets the SELinux labels, points
`ro.dalvik.vm.native.bridge` at `libnb.so` **in `/system/build.prop` and in
the init script that registers the binfmt entries**, remounts `/system` back
read-only and checks that too.

Every step checks its **result**, not its exit status: a `sed` that matched
nothing still exits 0, and a remount that silently failed leaves `/system`
writable for the rest of the session.

One trap the scripts had to be taught: under `set -e`, a failed `test` inside
a command substitution is **fatal**, so `RC_NB=$(shq 'test -f … && echo yes')`
aborted the installer on the first file that was not there. A query that finds
nothing is an answer, not an error.

### The boot log has to be captured on the host

The shim logs its patch summary from its constructor, which runs while the
**zygote** starts — at boot. logcat's main buffer on this device is 256 KiB
and the boot fills it within a couple of minutes, so by the time a human runs
`verify.sh` the summary is usually **gone**. The installer therefore captures
it on the **host** across the reboot:

```
11-29 04:08:21.184   621   621 I libnb   : real bridge /system/lib64/libhoudini.so loaded, NativeBridgeItf version 8
11-29 04:08:21.195   621   621 I libnb   : patch summary: 27 applied, 0 already present, 0 failed, 27/27 verified live
11-29 04:08:21.196   621   621 I libnb   : pool_b_count   = 0x0 (expected before initialize: 0x0)
```

The **evidence** is not that line, though. It is `verify.sh`: it reads every
one of the 27 sites out of the **running zygote's memory** and out of the
**file on disk**, and the two must disagree in the right way.

### What the AMD tester has to know

Two host requirements are the translator's own, and they are not obvious:

* **no hypervisor.** The feature library refuses to run when CPUID leaf 1 ECX
  bit 30 is set, so the test must be on bare metal, not in a VM.
* **BMI1 and BMI2 present, SGX / HLE / RTM absent.** Every AMD CPU of the
  last decade has the first two and none of the other three — the translator
  *requires* BMI1/BMI2 and *refuses* the other three, so this is the one
  place where the AMD part happens to be exactly right.

And the one thing nobody can promise: on AMD the translator takes **Intel's**
code path. The patch does not make it AMD-aware, it stops it refusing to run.
The translator then reads the same CPUID leaves it reads on Intel — but it
*also* queries the AMD-specific leaves `0x80000001` and `0x80000008` and
carries quirk handling for them, so it was never Intel-only in its feature
detection, only in its refusal. A feature bit that means something different
on AMD could still select an optimisation that is wrong there.

Related: [01-google-device-gate.md](01-google-device-gate.md) (the device/OS
gate — negative), [09-libnb-the-runtime-shim.md](09-libnb-the-runtime-shim.md)
(the shim this patch belongs in), [07-translation-mode-switch.md](07-translation-mode-switch.md)
(the other three bytes the shim patches).
