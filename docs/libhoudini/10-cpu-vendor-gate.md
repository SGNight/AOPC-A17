# CPU vendor gate in `libhoudini.so`

Question: AOPC runs ARM64 games through Intel Houdini on an Intel x86_64 PC.
If AOPC is to run on an AMD APU, does `libhoudini.so` have a blocker that makes
it work only on Intel CPUs?

Answer: yes. The donor blob compares the CPU vendor string against
`"GenuineIntel"` in four places, and there is no `"AuthenticAMD"` anywhere in
the binary, neither as a constant nor as a string. On a non-Intel CPU the
translator does not fall back to a slower path or reduced feature set; it
reports an error and stops, and in the first of the four it hangs before
translating a single block.

The rest of this note covers the evidence, the four sites and their addresses,
what each does on a non-Intel CPU, and a 24-byte patch that removes the gate,
expressed in libnb's patch-table format and verified offline against the
pristine donor.

| Artifact | Value |
|---|---|
| Donor blob | sha256 `a252c506ea7435d99839f8ae741908f8c19e2d67a445919146128eabe7fee9cb` |
| Size | 7 391 632 B (`.text` = 0xB9B60 + 0x3DC995 = 4 049 301 B) |
| Analysis copy + IDB | `/run/media/lenovo/Dev/libhoudini/lib64/` (`libhoudini.so.i64`) |
| IDA | 9.4, headless (`idat -A -S…`), 5042 functions |
| Scripts + raw output | `/run/media/lenovo/Dev/libhoudini/cpu-vendor-gate/` |
| Analysis machine CPU | `GenuineIntel`, Intel Core i7-14650HX |

## 1. Vendor comparison census

A byte-level sweep of the entire `.text` for the three CPUID-leaf-0 vendor
dwords, cross-checked against IDA's instruction list, is exhaustive because the
constants are distinctive:

| Constant | Meaning | Raw hits in `.text` | Sites |
|---|---|---:|---|
| `0x756E6547` | `"Genu"` (EBX) | 4 | 4, all accounted for below |
| `0x49656E69` | `"ineI"` (EDX) | 4 | 4 |
| `0x6C65746E` | `"ntel"` (ECX) | 4 | 4 |
| `0x68747541` | `"Auth"` (AMD EBX) | 0 | - |
| `0x69746E65` | `"enti"` (AMD EDX) | 0 | - |
| `0x444D4163` | `"cAMD"` (AMD ECX) | 0 | - |

The blob knows exactly one vendor string. There is no AMD branch, no "unknown
vendor" branch, and no feature-table entry for AMD.

The string sweep finds no `"GenuineIntel"`, no `"AuthenticAMD"`, and no
`vendor_id`. The only `Intel` strings in 7.4 MB are `"INTEL_ISA_DISABLE"` and
the `Intel(R) oneAPI DPC++/C++ Compiler` banner of the embedded disassembler.

### Shape of the check

All four sites use the same three comparisons:

```
    cpuid                      ; leaf 0: EAX = max leaf, EBX/ECX/EDX = vendor
    cmp  ebx, 0x756E6547       ; "Genu"
    jnz  <mismatch>            ; <- one branch per register
    cmp  edx, 0x49656E69       ; "ineI"
    jnz  <mismatch>
    cmp  ecx, 0x6C65746E       ; "ntel"
    jnz  <mismatch>
```

The first three of the four are wrapped in a decaying counter:

```
    if ( ++counter > threshold ) {
        counter = 10;
        threshold = min(10 * threshold, 0xF4240);
        cpuid;  ...compare...  ...mismatch...
    }
```

The counter/threshold pairs live in `.data`, not `.bss`, and are
pre-initialized to 10:

| Counter | Threshold | Initial value |
|---|---|---|
| `0x67BBAC` | `0x67BBB0` | `0x0A` |
| `0x67BC00` | `0x67BC04` | `0x0A` |
| `0x674670` | `0x674674` | `0x0A` |

`++counter > threshold` is `11 > 10`, true on the first call. The check runs as
the first action in each of these functions. It then repeats at calls 11, 101,
1001, …, with the threshold growing tenfold each time capped at 1 000 000.

The fourth site, in the CPU-feature library, has the same comparison but also
has an escape hatch: the caller's first argument lands in `ebp`
(`mov ebp, eax` at `0x494756`) and the vendor compares are skipped when
`ebp == 0`. The only caller passes zero (`xor eax, eax` at `0x43E624` before
the call at `0x43E648`), so the escape hatch is not used.

## 2. The four sites and their non-Intel behavior

| # | Function | Purpose | On a non-Intel CPU |
|---|---|---|---|
| 1 | `sub_291CF0` (`0x291CF0`) | pool / CPU bring-up | reports an error, then returns early, skipping pool work |
| 2 | `sub_292B40` (`0x292B40`) | per-CPU pool init, called once per core via the `s_000024…s_000041` chain | reports an error, then returns early; that core's pool is not initialized |
| 3 | `sub_445B70` (`0x445B70`) | translation dispatcher, hot path | reports an error, then `sub_D9F80` → `sub_446AF0(3,1)` → `sub_1A0520` → `sub_D2700(3,1,0)` (`__noreturn`) → `jmp short loc_D9FA0`, a self-loop: fatal error and infinite spin |
| 4 | `sub_4946B1` (`0x4946B1`) | CPU-feature library feeding the translator's CPU-capability tier | returns without publishing the feature bitmap, so its caller spins forever |

### Site 4 bites first, as a hang

The feature library publishes its result into `xmmword_9F9C90` (`.bss`) only on
the success path:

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

The mismatch path writes a different global and returns:

```
loc_494CD4:                              ; the vendor mismatch lands here
0x494CD4  movaps xmm0, [rsp+var_3A8]
0x494CD8  movaps cs:xmmword_9F9C80, xmm0   ; a different global
0x494CDF  xor   eax, eax
0x494CE1  <restore xmm0..xmm15> ... retn
```

`xmmword_9F9C90` is never written on a non-Intel CPU. Its caller is a spin
loop:

```
0x43E639  lea  rcx, xmmword_9F9C90
0x43E640  mov  rax, [rcx]
0x43E643  test rax, rax
0x43E646  jnz  short loc_43E64F          ; published -> done
0x43E648  call sub_495461                ; ask the feature library again
0x43E64D  jmp  short loc_43E640          ; <- and again, forever
```

On an AMD APU the translator hangs in CPU-feature detection, calling the
feature library in a tight loop, and never reaches translation. This is a
100% CPU spin, not a crash.

### Nested waits and init-time failure

The spin is two nested loops:

```
sub_43E610:   while (*(qword*)&xmmword_9F9C90 == 0)  feature_library();   ; the bitmap
sub_43E4E0:   while (dword_9F9C00[0] == 0)           sub_43E610();       ; the tier
sub_43E560:   while (dword_9F9C00[0] == 0)           sub_43E610();       ; the tier
```

`dword_9F9C00` is the CPU capability tier, which selects the translator's
code-generation strategy; the tier table is indexed directly:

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
CPU, because both are published only on the feature library's success path. The
tier dispatchers live in the translator's init path (`off_70D080` /
`off_70D0C0` are installed function-pointer slots), so the hang happens before
any translation, not per block.

### Site 3 is the next failure after site 4

`sub_445B70` is the dispatcher every translated block goes through. Its
mismatch path is terminal:

```
loc_4466ED:
0x4466ED  call sub_D9F40                 ; build the error object
0x4466F2  mov  rdi, rax
0x4466F5  call sub_47B050                ; report it
0x4466FA  call sub_D9F80                 ; -> the trap below
```

The trap ends in a self-jump:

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
`__noreturn`: it builds an internal error object with a handler and passes it
to the translator's exception machinery (`sub_D2730`).

### Why the blob cannot call `abort()`

The import table constrains the failure mode: 82 imports, and not one of
`abort`, `exit`, `_exit`, `raise`, `kill`, `abort_message`, `exit_group` or
`quick_exit`. It does import `syscall@@LIBC` (used only by three thunks near
the feature library), `__cxa_throw`, `std::terminate`, `__system_property_get`,
`dlopen`/`dlsym`, and `setenv`.

The mismatch path cannot abort the process normally. It reports through the
translator's internal error framework and spins.

## 3. Non-Intel-specific parts

The rest of the blob is vendor-neutral:

- **No MSR access.** A byte sweep finds seven `0F 32` (`rdmsr`) and three
  `0F 30` (`wrmsr`) candidates, and IDA decodes none as an instruction; every
  hit is an immediate operand, jump-table entry, or data. There is no
  Intel-only MSR dependency: no `IA32_TSC_ADJUST` (0x3B),
  `IA32_MISC_ENABLE` (0x1A0), `IA32_PERF_CTL` (0x199),
  `IA32_TSC_DEADLINE` (0x6E0), or `APERF`/`MPERF` (0xE7/0xE8), none of which
  AMD implements and each would raise `#GP` on an AMD part. The translator never
  touches a model-specific register.
- **No x86 CPU identity parsing.** The blob opens `/proc/cpuinfo` in two places
  (`sub_2B6340`, `sub_2C14D0`), both for ARM process interception: they answer the
  ARM process's `open("/proc/cpuinfo")` with `/system/etc/houdini/cpuinfo.arm64.txt`.
  Neither reads `vendor_id`. A third `/proc/cpuinfo` string (`0x67F728`) has
  zero code references.
- **The `AMD3DNOW` / `AMD_K10` / `SYSCALL_AMD` / `WRMSRNS` strings are not
  gates.** They are Intel XED name tables used by the embedded disassembler
  (`AMD3DNOW` and `AMD_K10` are XED CPU-model names; `SYSCALL_AMD` is XED's
  name for AMD's `SYSCALL` alias). They are referenced from `.data.rel.ro` name
  tables at `0x646E60`, `0x649050`, `0x643BE0`, `0x4961AB` as data, not
  decisions.
- **One `xgetbv`** (`0x494F8F`) is the standard XCR0 read, guarded by `OSXSAVE`.
- **ISA floor** is a feature question, not a vendor question: SSE4.2, SSSE3,
  MOVBE, and POPCNT are used unconditionally (see
  `/run/media/lenovo/Dev/libhoudini/ANALYSIS-2026-10-23.md` §4 in the donor's
  own directory), and every AMD APU of the last decade has all four. The vendor
  string is the only blocker.

## 4. The patch: 24 bytes in libnb format

Status: in the table. These 24 sites are in
`android_17/device/aopc/aopc/libnb/src/patches/houdini_17_39885/` (one file
per patch; the table was one file until 2026-12-23), built, installed on AOPC,
and measured; see section 5.

The gate is removed the same way AOPC removes other changes from this blob: a
byte patch applied in memory by `libnb.so`, with the table documenting each
byte.

### Why these bytes

Each of the twelve branches is `jnz rel32` (`0F 85`). Writing `rel32` to zero
turns it into `jnz $+0`, which jumps to the next instruction, the same place
as the not-taken path. The branch becomes a no-op and the "Intel" path is taken
unconditionally on any CPU.

Alternatives rejected:

| Candidate | Reason |
|---|---|
| flip `jnz` → `jz` (`0F 85` → `0F 84`) | inverts the sense: on Intel the comparison is equal, so `jz` would take the mismatch path and break AOPC on Intel |
| NOP the leading `0F` (`0F 85` → `90 85 …`) | becomes `test eax, [rbp+disp32]`, a memory read at an unpredictable address that can fault |
| rewrite the `cmp` immediates to `"AuthenticAMD"` | makes the patch vendor-specific: works on AMD and breaks AOPC on Intel |
| NOP the whole 6-byte `jnz` | correct, but 12 × 6 = 72 bytes and destroys alignment padding; `rel32 = 0` has the same effect in 24 bytes and preserves instruction layout |

### Patch table

`rel32` is little-endian, and only non-zero bytes need writing, so each `jnz`
costs two single-byte edits. The patch is 24 bytes and fits libnb's existing
`PatchSite` struct (`vaddr`, `expect`, `replace`, `name`, `what`) unchanged:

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

The twelve `jnz` instructions and targets before the patch:

| vaddr | Target | Meaning |
|---|---|---|
| `0x291DBF` / `0x291DCB` / `0x291DD7` | `0x292008` | pool init, EBX/EDX/ECX |
| `0x292B95` / `0x292BA1` / `0x292BAD` | `0x292E29` | per-CPU pool init, EBX/EDX/ECX |
| `0x445BD1` / `0x445BDD` / `0x445BE9` | `0x4466ED` | translation dispatcher, EBX/EDX/ECX |
| `0x4947B9` / `0x4947C7` / `0x4947D5` | `0x494CD4` | CPU feature library, EBX/EDX/ECX |

### Offline verification

`/run/media/lenovo/Dev/libhoudini/cpu-vendor-gate/verify-patch.py` applies the
table to the pristine donor and checks with capstone:

1. every one of the twelve sites is `0F 85` in the pristine file (asserted);
2. after the patch, each jumps to the next instruction (a no-op);
3. surrounding instructions still decode, and the three `cmp`s remain, just
   unable to decide anything;
4. the three vendor constants remain untouched; only branches changed.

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

The expected bytes are the pristine donor's, so `libnb/tools/check-patches.py`
keeps its meaning: a new Intel blob lacking these bytes fails the build instead
of shipping an unpatchable bridge. The patch does not touch the file on disk;
the shipped blob remains the donor byte for byte.

## 5. Patch built, installed, and measured (2026-11-29)

The 24 sites are in libnb's patch table
(`android_17/device/aopc/aopc/libnb/src/patches/houdini_17_39885/`), the shim
was rebuilt, installed on AOPC, and measured.

### In the tree

| Item | Value |
|---|---|
| Table | `libnb/src/patches/houdini_17_39885/` - one file per patch; the four vendor sites are in `vendor_gate.cpp` |
| Names | `vnd_pool_*`, `vnd_cpu_*`, `vnd_disp_*`, `vnd_feat_*` - the four sites, three registers |
| Build gate | `libnb/tools/check-patches.py` - all 27 sites match the shipped blob |
| PC-side tests | `libnb/test/` - `patchhex_test` and `patch_engine_test`, both pass |
| Shim size | rebuilt: 53 512 B → 69 904 B; `DT_NEEDED` unchanged (`liblog`, `libhoudini`, `libc`, `libm`, `libdl`) |
| Export surface | unchanged: `NativeBridgeItf` and nothing else - zero exported functions |

The build gate matters most. Expected bytes are the donor's own, so a new Intel
blob that moves any fails the build instead of shipping a bridge nobody
patched, the same guarantee the first three sites have.

### On AOPC

Installed with `tools/libnb-install.sh install`, rebooted, verified with
`tools/libnb-verify.sh`. The file on the system is still the stock donor
(`a252c506…`) and the mapping holds the patched bytes; the two differ at all
27 sites, proving the patch is memory-only:

```
    ok       @0x291357  file=01 (stock blob)  memory=10 (patched)
    ok       @0x2917cc  file=01 (stock blob)  memory=10 (patched)
    ok       @0x445d11  file=02 (stock blob)  memory=ff (patched)
    ok       @0x00291dc1  file=43 (stock blob)  memory=00 (patched)
    ok       @0x00291dc2  file=02 (stock blob)  memory=00 (patched)
    … 24 of the new sites, all ok …
    ok       @0x004947d8  file=04 (stock blob)  memory=00 (patched)
```

Shim log from the zygote at boot:

```
libnb: patch summary: 27 applied, 0 already present, 0 failed, 27/27 verified live
libnb: pool_b_count   = 0x0 (expected before initialize: 0x0)
```

27 applied, 0 failed, 27/27 verified live. `pool_b_count = 0x0` still holds:
the pool was not sized by unpatched code before the patch landed.

### AOPC still works

The 24 new bytes should be inert on Intel because the comparison already
matches and the branch was never taken. That was measured: Angry Birds 2
(`com.rovio.baba`) was launched fullscreen and immersive with
`tools/game-first-load.sh`:

```
  ok  com.rovio.baba fully drawn in ? (first try, clear=none)
==>  poolBmap=0xffff cpu=216 screenshot=/tmp/first-load.png
```

Exit status 0 (UI reached and still alive), `poolBmap=0xffff` is the known-good
signature, and the screenshot is the game's animated menu scene. Translation
works with all 27 patches in place.

### Still unproven

- **Not run on an AMD APU.** There is no AMD machine on this bench; the one
  system is `GenuineIntel` (i7-14650HX). The patch is proven to land and be
  harmless; it is not yet proven to enable translation on AMD, which requires
  AMD silicon. Section 7 has the bundle for that test: the shim, an installer,
  and a verifier, so testing is a hot-swap on an AMD machine and a log, not a
  rebuild.
- **The four sites are complete for this blob.** The census covered the entire
  `.text` for the only vendor constants the comparison can use. A future Intel
  build could add a fifth; `check-patches.py` catches that.
- **AMD performance is separate.** The translator's ISA floor (SSE4.2, SSSE3,
  MOVBE, POPCNT) is met by every AMD part of the last decade, but translation
  throughput was measured on Intel and nothing here says those numbers transfer.

## 6. Measurement method

IDA Pro 9.4, headless, against the existing IDB
(`/run/media/lenovo/Dev/libhoudini/lib64/libhoudini.so.i64`, copied to `/tmp`
so the original is untouched; never run two IDA instances on the same IDB).
Scripts and raw output are in
`/run/media/lenovo/Dev/libhoudini/cpu-vendor-gate/`:

| Script | What it answered |
|---|---|
| `s1_sites.py` | every `cpuid` / `rdmsr` / `wrmsr` / `xgetbv` site, with leaf or MSR number |
| `s2_decomp.py` | decompilation of the three vendor-check functions and bridge callbacks |
| `s3_reporters.py` | who reports the error (`sub_47B050`) and what it calls |
| `s4_fatal.py` | counter globals' initial values and the reporter's callees |
| `s5_report.py` | the reporting framework |
| `s6_trap.py` | the trap and the feature library's bypass flag |
| `s7_census.py` | exhaustive vendor-constant census and `/proc/cpuinfo` readers |
| `s8_final.py` | the feature library's caller and trap handlers |
| `s9_fatalpath.py` | the import table and the trap's call graph |
| `s10_trap2.py` | `syscall()` users and feature-bitmap writers |
| `s11_fatal.py` | `sub_D2700`, the fatal-error handler |
| `s12_feat.py` | the feature library's publish path (the hang) |
| `s13_order.py` | the two nested spin loops and CPU-tier dispatch table |
| `verify-patch.py` | offline proof of the patch table |

The IDA listing is de-obfuscated and can disagree with executed bytes, so the
byte-accurate reference is `objdump`/capstone on the donor file. The patch table
in section 4 was generated from the file, not IDA.

## 7. Hot-swap bundle for AMD testing

The patch is proven to land and be inert on Intel. It is not proven to enable
translation on AMD, and cannot be on this bench. The shim repository carries a
bundle for testing the patch on an AMD machine without rebuilding an image:

```
release/
├── install.sh              hot-swap the shim onto a running system
├── rollback.sh             put everything back
├── verify.sh               prove the patch is live IN MEMORY
├── collect-logs.sh         gather everything needed to diagnose a failure
├── make-bundle.sh          assemble the tarball
├── README.md               the bundle's own readme
├── RELEASE-NOTES.md        what the release says (the GitHub body)
└── PORTING.md              how to add the shim to another tree
```

`make-bundle.sh` writes `libnb-amd-v0.2.0.tar.gz` (32 KB, 11 files): the patched
shim, the binfmt runner, the ARM cpuinfo, the two binfmt registration strings,
`patch-sites.txt`, the four scripts, the readme, and the digests.

**Binaries only, no source.** An earlier bundle included the shim's source
tree (`src/`, `include/`, `test/`, `tools/`, `docs/`) next to the payload,
which invited reading the program instead of testing the binary. Source stays
in the shim repository.

`verify.sh` previously read patch sites out of the C++ table it shipped, so the
sites are exported as data: `patch-sites.txt`, one line per site (address,
stock byte, patched byte), generated by `make-bundle.sh` from the same table.
The table in `src/` remains the single source of truth.

**The Intel blob is not included.** It is Intel's proprietary binary and
already on the system. The installer checks the installed copy against the
stock digest (`a252c506…`) and refuses to continue on a mismatch, because a
blob rejected by byte checks would fail the test for reasons unrelated to
CPU.

### Installer behavior and checks

It requests a root shell and waits for it (`adb root` restarts adbd, and a
command sent before it finishes runs as shell and fails quietly), remounts
`/system` read-write and checks that it is writable, backs up replaced files
into `/data/local/tmp/libnb-amd-backup` (keeping an existing backup rather
than overwriting it), writes the shim and neighbours, sets SELinux labels,
points `ro.dalvik.vm.native.bridge` at `libnb.so` in `/system/build.prop` and
in the init script that registers binfmt entries, remounts `/system`
read-only, and checks that too.

Every step checks the result, not the exit status: a `sed` that matches nothing
still exits 0, and a failed remount leaves `/system` writable for the session.

Under `set -e`, a failed `test` inside command substitution is fatal, so
`RC_NB=$(shq 'test -f … && echo yes')` aborted the installer on the first
missing file. A query that finds nothing is an answer, not an error.

### Boot log captured on the PC

The shim logs its patch summary from its constructor while the zygote starts at
boot. logcat's main buffer is 256 KiB and the boot fills it in a couple of
minutes, so by the time `verify.sh` runs the summary is usually gone. The
installer captures it on the PC across the reboot:

```
11-29 04:08:21.184   621   621 I libnb   : real bridge /system/lib64/libhoudini.so loaded, NativeBridgeItf version 8
11-29 04:08:21.195   621   621 I libnb   : patch summary: 27 applied, 0 already present, 0 failed, 27/27 verified live
11-29 04:08:21.196   621   621 I libnb   : pool_b_count   = 0x0 (expected before initialize: 0x0)
```

The evidence is `verify.sh`: it reads all 27 sites from the running zygote's
memory and from the file on disk, and they must differ in the expected way.

### Requirements for an AMD tester

Two requirements come from the translator:

- **No hypervisor.** The feature library refuses to run when CPUID leaf 1 ECX
  bit 30 is set, so testing must be on bare metal, not in a VM.
- **BMI1 and BMI2 present, SGX / HLE / RTM absent.** Every AMD CPU of the last
  decade has the first two and none of the other three. The translator requires
  BMI1/BMI2 and refuses the other three.

Uncertainty: on AMD the translator takes Intel's code path. The patch does not
make it AMD-aware; it stops it refusing to run. The translator reads the same
CPUID leaves as on Intel, but it also queries AMD-specific leaves `0x80000001`
and `0x80000008` and has quirk handling for them, so its feature detection was
never Intel-only, only its refusal. A feature bit with different meaning on AMD
could still select an optimization that is wrong there.

Related: [01-google-device-gate.md](01-google-device-gate.md) (device/OS gate,
negative), [09-libnb-the-runtime-shim.md](09-libnb-the-runtime-shim.md) (the
shim this patch belongs in), [07-translation-mode-switch.md](07-translation-mode-switch.md)
(the other three bytes the shim patches).
