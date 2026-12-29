# Symbol lookup and packed libraries

## The fault

`SIGFPE`, `code 1 (FPE_INTDIV)`, at `libhoudini.so+0x30cc64`: a `div %esi` with a zero divisor. Measured on AOPC three times (2026-12-08), the registers were identical every run:

| register | value | meaning |
|---|---|---|
| `r12` | `0x…3024bf` | the string `"__cfi_check"` in the blob's `.rodata` |
| `r13` | `0x000000000f3cb25b` | the symbol's hash |
| `r14` | `0x0000000040000000` | the context's flag word (`ctx+0x30`) |
| `rsi` | `0x0` | the divisor: the bucket count, zero |
| `rbx` | `0x…05441cc0` | the ELF context (heap) |

`com.epicgames.fortnite` dies 0.4 s after its process starts, in the zygote's fork child, while the translator resolves a symbol for the translated app.

## The lookup code

The lookup is `sub_30CC10`, reached through `sub_30CAA0`. Its two branches are the two hash formats an ELF can carry:

```
30cc1e  44 8b 77 30        mov 0x30(%rdi),%r14d     ; the context's flags
30cc38  41 f6 c6 40        test $0x40,%r14b        ; "this ELF has a GNU hash"
30cc46  75 2a              jne 30cc72              ; -> the GNU-hash branch
30cc48  e8 c3 30 01 00     call 31fd10             ; the SysV hash
30cc4d  48 8b 73 48        mov 0x48(%rbx),%rsi     ; the bucket count  <- 0
30cc51  48 8b 4b 58        mov 0x58(%rbx),%rcx     ; the bucket array
30cc5d  48 39 f0           cmp %rax,%rsi
30cc60  72 06              jb  30cc68              ; hash < count: use it as is
30cc62  31 d2              xor %edx,%edx
30cc64  f7 f6              div %esi                ; <- SIGFPE when the count is 0
30cc66  89 d0              mov %edx,%eax            ; the remainder is the index
30cc68  48 8b 54 24 18     mov 0x18(%rsp),%rdx
30cc6d  8b 2c 81           mov (%rcx,%rax,4),%ebp   ; buckets[index]
30cc70  eb 71              jmp 30cce3              ; the chain walk
30cc72  …                  the GNU-hash branch: its own hash, its own bloom
                                filter at ctx+0x178, and its own division
                                at 30cccf (div %esi again)
```

The flag word decides the format, and the SysV branch divides by the bucket count with no zero test.

## The parse context

The context is built by the parser `sub_311F00`, which walks the ELF program headers, finds `PT_DYNAMIC`, and fills the context from the dynamic entries:

| offset | filled from | meaning |
|---|---|---|
| `+0x30` | the parser | the flag word: `0x40000000`, and `0x40` = "has a GNU hash" |
| `+0x38` | `DT_STRTAB` | the string table |
| `+0x40` | `DT_SYMTAB` | the symbol table |
| `+0x48` | `DT_HASH` (first word) | the SysV bucket count, the divisor |
| `+0x58` | `DT_HASH` | the bucket array |
| `+0x158`/`+0x160` | `DT_GNU_HASH` | the GNU buckets and chains |
| `+0x170`/`+0x174`/`+0x178` | `DT_GNU_HASH` | the bloom size, the bloom shift, the bloom array |

The GNU branch of the parser ends like this:

```c
if (*(v15 - 1) == 0x6ffffef5) {          // DT_GNU_HASH
  v25 = *(uint32_t *)(*v15 + v19);       // nbuckets
  v26 = *(uint32_t *)(*v15 + v19 + 8);   // the bloom size, in words
  …
  if (((v26 - 1) & v26) != 0) return 0; // the bloom size must be a power of two
  v17 |= 0x40u;                         // "this ELF has a GNU hash"
  *(uint32_t *)(a3 + 48) = v17;         // the flag word
}
```

The order matters. The power-of-two test comes before the flag is written. A parse that fails there returns with the context half-built: the GNU tables are in it, the flag is not, and the SysV bucket count is still zero, which is the context in the tombstone.

## Why the parse first appeared to fail: Epic's packed libraries

The parser converts a dynamic entry's value (a vaddr) into a file offset with one bias:

```c
v10 = the lowest PT_LOAD's p_vaddr;
v14 = v10 & ~0xfff;
v19 = a1 - v14;               // the bias: image base - the page-aligned base
…
v25 = *(uint32_t *)(*v15 + v19);   // a dynamic value, read as vaddr + bias
```

That is correct only while `p_vaddr == p_offset`. Epic's libraries do not satisfy that condition:

```
libUnreal.so   LOAD  offset=0x0        vaddr=0x0         delta=0x0
               LOAD  offset=0x5e6c000  vaddr=0x5e70000   delta=0x4000
               LOAD  offset=0x135cc340 vaddr=0x135d4340  delta=0x8000
               LOAD  offset=0x15679180 vaddr=0x15685180  delta=0xc000
libEOSSDK.so   the same shape
libeac.so      the same shape (five LOADs, deltas 0x0 … 0x10000)
```

Each segment's vaddr is its offset plus the segment index times `0x4000`, the layout an anti-analysis packer uses. The parser therefore reads those libraries' hash tables from the wrong file offsets: the bloom size comes out as garbage, the power-of-two test fails, the parse returns early, and the context is left with a zero bucket count and no GNU flag. The lookup then divides by zero.

Every other library on AOPC has the conventional layout. Measured on the machine: `rovio`'s `libcrashlytics.so`, `lib_burst_generated.so`, `libcrashlytics-handler.so`, `libFirebaseCppAnalytics.so`, and Fortnite's own `libpsoservice.so`, `libstartupmovie.so`, `libvkquality.so` all have `p_vaddr == p_offset`. Only the three Epic libraries in the arm64 split carry the packed shape: `libUnreal.so` (430 MB), `libEOSSDK.so` (38 MB), and `libeac.so` (3 MB). That is why only Fortnite dies of this fault and other games do not.

A later measurement with a synthetic library falsifies this layout premise; see "Synthetic packed library" below.

## Two candidate patches, measured

AOPC's shim table (`libnb/src/patches/houdini_17_39885/`) has the analysis for this fault but no table entry for it. The patch was designed on 2026-12-05 and never wired in. Both designs were built and measured on the machine (four bytes: `48 39 f0` -> `48 85 f6` and the branch at `0x30cc60`):

| variant | what it does | measured result |
|---|---|---|
| A: `je 30cc72` (the GNU path) | the zero-count case jumps into the GNU branch | the GNU branch reads the bloom pointer at `ctx+0x178` (NULL) and divides again at `0x30cccf`; the app dies in the fork child at `0x348fc0` |
| B: `je 30ccae` (the not-found exit) | the zero-count case answers "not found" | the translator's start-up then fails: the app dies in the fork child at `0x348fc0`, the same address seen when `libtcb.so` is missing (measured) |

Neither is a fix. The trap is a symptom: the translator cannot read those libraries' symbol and hash tables, so the CFI start-up it attempts for them cannot complete and fails at the translator's "a library I need is not usable" trap.

## A parser rewrite, built and withdrawn

The parser has to convert a dynamic entry's vaddr with the segment's delta: find the `PT_LOAD` containing the vaddr and use `p_offset + (vaddr - p_vaddr)`. That is a code change, not a byte patch: `libnb`'s table patches one byte per site, and `tools/patch-houdini-pool.py` patches known byte sequences. Neither can rewrite the loader's arithmetic. The other lever is the libraries themselves, which belong to Epic.

The change was therefore made in the shim, which runs the translator's parser. The donor tail-calls its parser:

```
28f83b  mov rsi, r15          ; the size
28f83e  mov rdx, r14          ; the context
28f841  mov rdi, rbx          ; the image
28f844  pop rbx
28f845  pop r14
28f847  pop r15
28f849  jmp sub_311F00        ; <- the tail call
```

The three arguments are already in place, the frame is already unwound, and the result goes straight back to the loader. `libnb` could rewrite the displacement of that jump so it landed in the shim (the `elf_parse` site). The shim called the donor's parser and, when the donor could not read the library, repaired the context itself: it read the program headers, converted every dynamic value with the segment that holds it (`p_offset + (vaddr - p_vaddr)`), and wrote the result at the offsets the donor's own parser would have used, with the same values. The engine gained one site kind for this: a **rel32 displacement**, which is relative and therefore only known at process runtime; a target a 32-bit displacement does not reach is refused.

The build was pushed to the machine and broke every arm64 app, so it was withdrawn on 2026-12-25 (AOPC commit `7d35c53`; the patch series returned to 23 libnb patches). Three measurements established this.

### A/B measurement

Three shims were built from one source tree with one NDK (`27.2.12479018`, `-DANDROID_ABI=x86_64 -DANDROID_PLATFORM=android-30`) and one set of flags, differing only in the rel32 site:

| shim | sha256 | result on AOPC |
|---|---|---|
| without the rel32 site | `1fea2bb6…` | clean: `com.panda.mouse`, `aopc.osarch.probe`, and `com.google.android.gms` stayed up, no `Fatal signal` in logcat |
| with the rel32 site | `ae88d70b…` | every arm64 app died: `Fatal signal 11 (SIGSEGV)`, fault addr `0xdead1007` |
| with the rel32 site and the repair on a copy | `6eb8d64c…` | the same crash, byte for byte |

The third shim ran the donor's parser and returned the donor's own result, while repairing the context on a copy so it could not change the donor's behaviour beyond the redirect itself. The crash survived it, so the repair was not the cause; the redirect was.

### The crash chain

The donor's own handler reports:

```
meet illegal address: 72e20e0978f0 without executable permission.
dead: 0x1007, 69
```

`0xdead1007` is `0xDEAD0000 | 0x1007`, the donor's marker for an address it could not resolve (built at `0x2a2e88`, `mov ecx, 0DEAD0000h`). The pair `0x1007, 69` is printed by the code that rejects the address at `0x446a5c`:

```
446a01  mov rdi, r14              ; the address the translated code jumped to
446a04  call s_000054              ; four other predicates
…
446a38  mov rdi, r14
446a3b  call sub_2A4980            ; <- "can this address be executed?"
446a40  test eax, eax
446a42  jz  446a70                 ; no -> "meet illegal address"
…
446a5c  mov edi, 1007h
446a61  mov esi, 45h
446a66  call j_s_000061            ; "dead: 0x%x, %d"
```

`sub_2A4980` is `sub_384CE0(2, addr)`: it looked the address up in the donor's own table of its own address space and asked whether the type there was 2, "executable". (The later measurement in "The donor's table" corrected the first reading of that table.)

The address queried was `donor+0x4458f0`, which the maps show as `r-xp`. The donor said no. The address is in page `0x445000`, which carries two of this shim's own patches (`0x445ba3`, `0x445d11`), so the donor's answer about its own text was decided by this shim's patching.

### Effect of patching the donor's image

The shim writes into the donor's text with `mprotect`, and the kernel splits the donor's mapping where it writes. Measured on AOPC (`/proc/<pid>/maps`, working shim):

```
748023a00000-748023c91000 r-xp 00000000   ; the text, unbroken
748023c91000-748023c93000 r-xp 00291000   ; 0x291357 0x2917cc 0x291d91 0x292b67
748023c93000-748023d21000 r-xp 00293000
748023d21000-748023d22000 r-xp 00321000   ; the four syscall bodies
748023d22000-748023e45000 r-xp 00322000
748023e45000-748023e46000 r-xp 00445000   ; 0x445ba3 0x445d11
748023e46000-748023e94000 r-xp 00446000
748023e94000-748023e95000 r-xp 00494000   ; 0x4947af
748023e95000-748023f00000 r-xp 00495000
748023f00000-748023f02000 r-xp 00500000   ; 0x500761 0x501412
748023f02000-74802403f000 r-xp 00502000
```

Every split is a page this shim patches. The rel32 site at `0x28f84a` is the first one that is not: it sits in the donor's first mapping, which the other patches left whole. The rel32 write therefore took a page out of that mapping, and the donor's table of its own address space got one more mapping than it had. The consequence was an incorrect answer for the donor's own text, and the translated call into the translator was rejected.

### The hook was on the wrong function

The translator has one parser, not three:

| function | reached from | what it is |
|---|---|---|
| `sub_30E4C0` | `sub_47C2C0` at `0x47c373` | the walk: the only function that reads the dynamic section. The `DT_GNU_HASH` test is at `0x30fedf`, the power-of-two test that fails at `0x30ff5a` |
| `sub_312290` | `sub_30E4C0` at `0x30f548` | the context initialiser: sets the flag word (`0x40000000`) at `a1+48`, the library's name at `a1+408` (`ctx+0x198`), and copies a few header fields. It reads no dynamic entry |
| `sub_31E510` | `sub_310C40` at `0x3110e3` | the dispatcher: `mprotect(ctx+0xE00, ctx+0xE08, PROT_READ|PROT_EXEC)`, or `sub_31EE30`. It parses nothing |
| `sub_311F00` | `sub_28F7E0`, whose only caller is the loader `sub_2AF130` at `0x2af4cb` | the loader's own path; called only when the mapping's flags are 5 and its size is page-aligned (`cmp r15, 5`, `and eax, 0FFFh`) |

The withdrawn hook was on `sub_311F00`, while the function the capture hooked (`sub_31E510`) was a dispatcher. The function that parses the app's libraries is the walk inside `sub_30E4C0`; there is no call to hook in it, because it is the body of the function the loader calls.

Measured on AOPC: two hooks were installed, the loader's call at `0x2af4cc` and the parser's tail call at `0x28f84a`, and the shim reported `rel32 summary: 2 applied`. The withdrawn hook never logged, so "it never fired" was an inference from silence. The parse the app's libraries go through never touched the shim at all. The capture below puts a log on the right path and shows it firing once per translated library.

## Capture measurements

### Parser capture

The instrument is in the libnb tree on branch `feature/elf-capture` (commit `48234af`). It is not in AOPC's series: the tree AOPC builds stays at `e151027`, and `tools/check-patch-series.sh` is green with 23 libnb patches.

The hook is the call at `0x3110e3` (`call sub_31E510`), the parser the app's libraries go through that the withdrawn patch did not touch. The shim's wrapper calls the donor's parser and returns its result, so donor behaviour is unchanged; the wrapper only reads the context.

Measured on AOPC (pid 3166, `com.panda.mouse`): the parser is called once per translated library, and the context carries:

| field | offset | value read |
|---|---|---|
| the flag word | `ctx+0x30` | `0x40000040` on every library; `0x40` is "this ELF has a GNU hash" |
| the string table | `ctx+0x38` | the library's `DT_STRTAB` |
| the symbol table | `ctx+0x40` | the library's `DT_SYMTAB` |
| the SysV bucket count | `ctx+0x48` | 0 on every library, the divisor of the SIGFPE |
| the GNU buckets | `ctx+0x158` | 1 … 120 |
| the bloom mask | `ctx+0x170` | 3 … 127, always `2^n - 1`, so the power-of-two test passed |
| the load bias | `ctx+0x100` | the translated image base |
| the name | `ctx+0x198` | the library's name |

Every library on AOPC parses well: the flag word carries the GNU bit, the bloom mask is a power of two minus one, and the GNU buckets are present. The SysV branch that divides by zero is never taken for these libraries. The library that breaks is the one whose parse fails: Epic's three packed libraries. The capture's next job is to watch those three and see the flag word without `0x40`.

### The donor's address table

The first reading of the donor's table from disassembly was wrong twice. Measured on AOPC:

- The donor keeps three tables, one per type, at `unk_700540 + 0x4080 * type`. Each holds an array of page starts, and the type of a page is stored in the page itself as a DWORD at `page + 23`: the builder `sub_383DD0` writes it there and the lookup `sub_384730` reads it there.
- In AOPC processes all three are empty: `ready = 0`, no pages, no buckets. The `32` first taken for "the number of mappings the donor read" is the divisor the builder computes its bucket count from (`0x1000 / 32` buckets), not a mapping count.
- The type tables therefore cannot answer "can this address be executed?" because they have nothing in them. The check that answered it in the crash is the bitmap `unk_8929C0`: one pointer per 4 GB region, and in each region 0x20000 bytes with one bit per 4 KB page, marking the x86_64 pages the translated code may jump to. It is queried first at `0x44685d`, and a "no" produces the "meet illegal address" line.

### The split was the crash

Writes that install a hook have two ways: with `mprotect()`, which splits the donor's mapping where it writes, and through `/proc/self/mem`, which does not. The capture build uses the second way; a second build splits the donor's first mapping deliberately without changing a byte.

| build | what it is | result on AOPC |
|---|---|---|
| `65259629…` | the capture, and the donor's first mapping taken apart | every arm64 app died: 20 x `Fatal signal 11`, fault addr `0xdead1007` |
| `d8b5161d…` | the same capture, no split | clean: `com.panda.mouse` (3397) and `aopc.osarch.probe` (3314) up, 0 `Fatal signal` |
| `ce46e713…` | the tree's own shim (`e151027`), no capture | clean: both apps up, 0 `Fatal signal` |

Nothing else differs: no byte of the donor changed in the first build; page `0x28f000` was made writable and put back, and the kernel split the VMA anyway. The crash is the same one:

```
meet illegal address: 7a8a658968f0 without executable permission.
dead: 0x1007, 69
```

The address is `donor+0x4968f0`, with the donor's base at `0x7a8a65400000`. `0x4968f0` is in the donor's `.rodata`, next to a jump table (`jpt_BAC3C`): the donor called a data address. Its image-relative entry resolved to the wrong place, and the translated call went into the donor's own data instead of the x86_64 function it requested.

The redirect can be correct, and the hook has to be on the right function. The write still has to leave the donor's first mapping whole: the `mprotect()` write takes a page out of it, while `/proc/self/mem` does not.

### Where the fault stood

Two conditions were measured:

1. The hook has to be on the parser the app's libraries go through (`sub_31E510`, not `sub_311F00`).
2. The hook must not take a page out of the donor's own image: the split alone, with no byte changed, kills every arm64 app.

What remained open was the last step of the mechanism: how a split of the donor's first mapping moves its jump-table entry. The donor reads `/proc/<pid>/maps` (its own read is at `0x2a5d37`), and the other patches of this shim, which do split in pages the others left whole, do no harm. The first mapping is the one that matters.

AOPC returned to the shim the tree ships (`ce46e713…`, built from `e151027`), which runs arm64 apps clean. The blob on the machine is the pristine donor (sha256 `a252c506ea7435d99839f8ae741908f8c19e2d67a445919146128eabe7fee9cb`, verified after the experiments), and `libtcb.so` is back in place (sha256 `be74e0bda4630f81166fa835fe81f8691c5534b19a8053503a5d7330b8eff531`).

### Image-base calculation capture

The image-base calculation was instrumented in the libnb tree on branch `feature/elf-capture` (commits `970c2d2` and `427e9dc`), not in AOPC's series; the tree AOPC builds stays at `e151027`, with 23 libnb patches.

The calculation is `sub_32C2E0` (`0x32c2e0`). It reads two mode flags (`unk_8ECE98`, `unk_8ECE9C`) and, depending on them, takes a base from the donor's own map of its modules (`unk_8ECFC8`) or a constant. It stores three globals: the base (`qword_8EEFF0`), the size (`qword_8EEFF8`), and a copy of the base (`qword_8EF000`).

It cannot be hooked at its call site. It runs in the donor's ELF initialiser, inside the donor's `dlopen()`, before the shim has patched a byte of the donor. The capture therefore took it from the other side:

- reads and writes of the values out of donor memory after the fact;
- the lookup it makes, `sub_48CB70` (`0x48cb70`), the donor's map of its modules, hooked at all eighteen call sites, so rerunning the calculation from the shim shows the key and the value the donor's map holds;
- the maps the donor reads for its own image;
- registration of a mapping into the donor's shadow (`sub_31C080`), done for every mapping at every app launch.

The calculation was rerun and the three globals restored afterwards so the capture did not change what it measured.

#### What the calculation computes

It is not about the donor's own image; it computes the translated app's self-load pool. Measured on AOPC with the donor's first mapping whole versus split at `0x28f000`:

| what | whole | split at `0x28f000` |
|---|---|---|
| mode flags after `initialize` | `0` / `0` | `0` / `0` |
| mode flags at the first library | `1` / `2` | `1` / `2` |
| the stored base (`qword_8EEFF0`) | `0x400000000000` | `0x400000000000` |
| the stored size (`qword_8EEFF8`) | `0x20000000` | `0x20000000` |
| the copy (`qword_8EF000`) | `0x400000000000` | `0x400000000000` |
| the calculation, rerun | the same three | the same three |

The base comes from two entries of the donor's map: `MM::app_self_load_lib_pool_start_addr` (`0x400000000000`) and `MM::app_self_load_lib_pool_size` (`0x20000000`). The same map holds `MM::app_tia_pool_start_addr` (`0x400060000000`), `MM::app_linker_load_lib_pool_start_addr` (`0x400020000000`), and `MM::app_linker_load_lib_pool_size` (`0x40000000`): the translated app's address-space layout, not the x86_64 system's.

A split moves none of it: same mode flags, base, size, copy, and the same lookups with the same values. The donor's own mapping layout is not what this calculation reads, so the image-base calculation is not where the split does damage.

#### What a split changes: the maps

The donor's own image is not one mapping on AOPC; it is eleven:

```
79d8de801000-79d8dea92000 r-xp 00000000 08:02 3103  /system/lib64/libhoudini.so
79d8dea92000-79d8dea94000 r-xp 00291000 08:02 3103  /system/lib64/libhoudini.so
79d8dea94000-79d8deb22000 r-xp 00293000 08:02 3103  /system/lib64/libhoudini.so
79d8deb22000-79d8deb23000 r-xp 00321000 08:02 3103  /system/lib64/libhoudini.so
79d8deb23000-79d8dec46000 r-xp 00322000 08:02 3103  /system/lib64/libhoudini.so
79d8dec46000-79d8dec47000 r-xp 00445000 08:02 3103  /system/lib64/libhoudini.so
79d8dec47000-79d8dec95000 r-xp 00446000 08:02 3103  /system/lib64/libhoudini.so
79d8dec95000-79d8dec96000 r-xp 00494000 08:02 3103  /system/lib64/libhoudini.so
79d8dec96000-79d8ded01000 r-xp 00495000 08:02 3103  /system/lib64/libhoudini.so
79d8ded01000-79d8ded03000 r-xp 00500000 08:02 3103  /system/lib64/libhoudini.so
79d8ded03000-79d8dee40000 r-xp 00502000 08:02 3103  /system/lib64/libhoudini.so
```

because this shim's own patches split it: every `mprotect()` write takes a page out of the mapping, and the shim patches pages across the donor's text. The first piece ends at `0x291000`, the page of the shim's first patch (`0x291357`). The capture's own hook at `0x3110e4` splits nothing because it is written through `/proc/self/mem`.

A split at `0x28f000` moves the first boundary: the first piece becomes `base … base+0x28f000`, and page `0x28f000` becomes its own piece.

#### The number the split does not move

In every split build the donor rejects `donor_base + 0x4968f0`. The first reading called the difference from the requested address "the split offset" (0x28f000). Since the split page was made a build-time choice (`AOPC_CAPTURE_SPLIT_PAGE`), the reading was tested with the same capture split at `0x100000` instead:

| build | split at | donor image starts | rejected address |
|---|---|---|---|
| `b8173a8a…` | `0x28f000` | `base … base+0x28f000`, then the page alone | `donor_base + 0x4968f0` |
| `b3b93307…` | `0x100000` | `base … base+0x100000`, then the page alone | `donor_base + 0x4968f0` |
| `65e98c36…` | none (whole) | `base … base+0x291000` | no crash |

The fault does not move with the split. The same image offset `0x4968f0` is rejected in both, with the donor's image cut in two different places. The split does not move the donor's base by the split offset; it breaks something that depends only on the image being in pieces, not on where it is cut.

#### The same map read with Frida

The donor was also read with Frida (17.24.3 then; system and machine are on 17.32.3 now), attached to a live process (`system_server` and `com.android.phone`) with AOPC running the shim the tree ships. No shim capture was involved; Frida finds the translator in the process's own module list.

The donor's map from Frida in `com.android.phone`:

```
702879c01000-702879e92000 r-x  size=0x291000
702879e92000-702879e94000 r-x  size=0x2000
702879e94000-702879f22000 r-x  size=0x8e000
702879f22000-702879f23000 r-x  size=0x1000
702879f23000-70287a046000 r-x  size=0x123000
70287a046000-70287a047000 r-x  size=0x1000
70287a047000-70287a095000 r-x  size=0x4e000
70287a095000-70287a096000 r-x  size=0x1000
70287a096000-70287a101000 r-x  size=0x6b000
70287a101000-70287a103000 r-x  size=0x2000
70287a103000-70287a240000 r-x  size=0x13d000
70287a241000-70287a270000 r--  size=0x2f000
70287a270000-70287a30f000 rw-  size=0x9f000
```

The same eleven pieces, with the same offsets, as the shim's capture read on AOPC. Two instruments, one shim and one debugger, on the same blob agree.

The two things the donor knows about itself, read the same way:

- the mode flags are `0`/`0`, and the calculation's stored base, size, and copy are all 0 in those processes; the calculation has not run there, because the donor takes its lookup path only when loading the app's libraries;
- the donor has no bitmap at all for its own region (`qword_8929C0[0x7fb0] = 0`), the table the crash's "without executable permission" line comes from.

Two findings from Frida:

- A hook on the donor's code splits the donor's mapping. Frida patches the prologue, and patching the page takes it out of the mapping. Attaching to `system_server` with hooks on the donor killed it, the same result as the split build.
- A read of a wild pointer inside the target kills the target. The agent's read faults the target, not Frida. Every pointer the capture reads is checked against the process's own ranges first.

## The donor's own image: the ten mappings it keeps

The rejected address arrives as `[r14+0x100]` (`mov rdi, [r14+100h]` at `0x446ad0`), where `r14` is the interpreter's state: `+0x100` is its EIP. The rejected address is not a symbol or a data pointer; it is the instruction the donor's ARM interpreter was about to execute. The rejecting check is `sub_477730` (the bitmap, queried first at `0x44685d`), the donor's own table of pages the translated code may jump to.

The bitmap `unk_8929C0`: one pointer per 4 GB region, `0x20000` bytes per region, one bit per 4 KB page. A region is allocated lazily, so an unqueried region has no pointer at all. That is what Frida saw for the donor's own region in AOPC processes.

The bits come from `/proc/<pid>/maps`. The donor reads it at start-up (`sub_2AFD00`, called once at `0x2ad20f`) and fills the bitmap from the mappings it finds (`sub_2AFDD0` -> `sub_477640`). The reader is `sub_2A5CE0`, and it keeps at most ten mappings whose path matches its filter: the loop stops at ten (`cmp r12, 0Ah` at `0x2a5df8`, `cmp r12, 9` at `0x2a5e23`), and the list is built back to front, so the mapping the donor believes is its own image (`qword_8929B0`/`qword_8929B8`) is the tenth.

The image is split by the shim's own patches, and the pieces are what the reader counts:

| build | donor image pieces | donor's believed own image | piece with the SVC thunks |
|---|---|---|---|
| working build | 11 | `base+0x500000 … base+0x502000` (the 10th) | the 9th, kept and marked |
| split build | 13 | `base+0x494000 … base+0x495000` (the 10th) | the 11th, dropped and never marked |

The piece holding the donor's ARM64 code, the table of `svc` thunks at `0x496880` through which the translated code reaches functions the donor packs into its own image, is the ninth piece in the working build and the eleventh in the split build. The reader keeps ten.

The rejected address is one of those thunks. `donor_base + 0x4968f0` is an AArch64 `svc` in the donor's own `.rodata`: the thunks run from `0x496880` in steps of four bytes (`svc #214`, `svc #215`, …), and the pointer table naming them is at `0x668d00`. The translated code called a function the donor packs into its own image, the interpreter reached the thunk, and the page was not marked, so the donor refused to execute its own code.

An earlier reading that the code wanted `donor_base + 0x46d8f0` is not supported by the measurement. The rejected address is the entry point requested.

### The bitmap repair

The pages are executable (the donor's text is `r-x`), so the bitmap is missing them, not wrong about them. The donor's function that fills the bitmap (`sub_477640`) is called with the donor's own executable image, restoring the record the truncated reader lost. Nothing in the donor's code changes; the donor is asked the same question with the same answer.

It runs on the call the loader makes for every library the app loads, the call to `sub_31E510` at `0x3110e3`, which happens before that library's code runs and therefore before the interpreter reaches a thunk. The call's displacement is rewritten through `/proc/self/mem`, because an `mprotect()` write takes the page out of its mapping, and that split makes the donor's image eleven pieces.

Measured on AOPC, the build that deliberately splits the donor's first mapping now runs clean:

| build | what it is | result on AOPC |
|---|---|---|
| `31f9ed09…` | the repair, and the donor's first mapping taken apart | clean: three apps up, 0 `Fatal signal`, 0 `meet illegal address` |
| `bd53ce9c…` | the repair, the donor's image whole | clean: three apps up, 0 `Fatal signal` |
| `ce46e713…` | the tree's own shim (`e151027`), no repair | clean (reference) |

The instrument is on libnb branch `feature/elf-capture` (commit `152ac13`), not in AOPC's series: the tree AOPC builds stays at `e151027`, and `tools/check-patch-series.sh` is green with 23 libnb patches.

## Synthetic packed library measurement (2026-12-25)

The premise of the packed-layout fault was falsified. The repair described above was written, tested on the x86_64 machine, and installed on AOPC. The shim carrying it (`2ad70048…`) was running when the synthetic library was measured, and the repair never fired: its guard looks for a half-built context, and the context the donor built was not half-built. The fault cannot be reproduced with a library shaped as described.

The test: a synthetic arm64 `.so` built in Epic's shape, with the ELF header and dynamic section in the first segment and the tables (symbol table, string table, SysV hash, GNU hash) in a second segment whose vaddr is its file offset plus `0x4000`. Installed over the game's own `libmain.so` on AOPC, with the capture running:

| what | measured |
|---|---|
| the donor's parse | succeeded: `flags=0x40000040` (GNU bit set), `sysv_buckets=4`, `gnu_buckets=1`, `bloom_mask=0`; every value was the synthetic library's own |
| the string table | `bias + 0x5000`, the table's vaddr, not its file offset (`0x1000`) |
| the symbol table | `bias + 0x5040` |
| the dlopen | ok |
| the fault | none: no SIGFPE, no `Fatal signal`; the app died later on the JNI symbol the synthetic library does not carry, in Java, not in the translator |

The translator does not read the tables through the file's offsets. It reads them in the translated app's address space: the dynamic entry value is an app vaddr, and the donor adds the app's load base (`ctx+0x100`, which the capture shows as `0x4000309c0000` for the synthetic library). A shared object's vaddr space is the loader's layout, so the tables are found whether they sit in the first segment or in a segment whose vaddr is its file offset plus `0x4000`. Every ordinary `.so` on AOPC has that shape, and so do Epic's three libraries.

The measured "packed layout" deltas (`0x0`, `0x4000`, `0x8000`, `0xc000`) are ordinary alignment holes between segments. An ordinary library on AOPC (`libmain.so` itself and every system library the capture logged) has the same shape and parses fine.

What remains open, and where the fault must be. The tombstone is the best evidence: the context's flag word is `0x40000000` (no GNU bit) and the SysV bucket count is zero, so the donor's walk filled nothing. For that to happen on a library whose vaddr space is normal, the walk stopped before the tables or never started. Three candidates remain:

- the walk stops on a bound, such as a limit on the number of dynamic entries. Epic's libraries have far more dynamic entries than ordinary ones, and the hash table tags come after `DT_NEEDED`/`DT_RPATH`;
- the library does not fit: `libUnreal.so` is 430 MB, the app self-load pool is 512 MB (`MM::app_self_load_lib_pool_size`), and the pool is shared with the app's other libraries;
- the parse is skipped for a library that takes another path.

The repair was withdrawn, not kept. It was written for a fault that does not come from the layout, and it was wrong in a second way: it wrote x86_64 addresses (image base plus file offset) into the context where the donor's walk writes app addresses. Had it fired, it would have replaced a zero divisor with a wild pointer. It was removed the same day (libnb `0fceb7f`): the parser, its test, its declaration, and its call site are gone.

The instrument that produced the measurement is kept: the capture, the hook site (`0x3110e3`, written through `/proc/self/mem`), and the engine test's link fix. The tree AOPC builds stays at `e151027`, and `tools/check-patch-series.sh` is green with 23 libnb patches.

AOPC was restored and checked: the shim is the tree's own again (`ce46e713…`), `/system` is read-only, the game's own library is back (`5f3f3774…`), and the game comes up with no app-side crash. The one `Fatal signal` in the crash buffer is GMS's own x86_64 TFLite library at boot, x86_64 code rather than ARM code.

## The second repair, withdrawn

The repair described here was written after the first repair failed and failed for the same reason. It was written on libnb branch `feature/elf-capture` (commit `fca0d80`) and removed from that branch (`0fceb7f`); it was never in AOPC's series, and the tree AOPC builds stays at `e151027`, with 23 libnb patches.

Where it ran: it did not hook a parser, because there is no call to hook in the walk; the walk is the body of the function the loader calls. It ran at the call the loader makes for every library the app loads, the call to `sub_31E510` at `0x3110e3`, which is:

| | |
|---|---|
| after | the walk filled the context (`sub_30E4C0`, from `sub_47C2C0` at `0x47c373`) |
| before | the lookup that divides by zero (`sub_30DC50` at `0x3112ba`, resolving `"__cfi_check"`, the name in the tombstone) |

How it was written: the call's displacement was rewritten through `/proc/self/mem`, the site the capture already used. An `mprotect()` write takes the page out of its mapping, and that split makes the donor's image eleven pieces, which is what killed the withdrawn patch and what "The split was the crash" proved.

What it did: the donor's parser had already run and left the context half-built (no GNU hash flag, zero SysV bucket count). The repair read the library the way a loader does, with every address through the program headers, `file_offset(v) = p_offset + (v - p_vaddr)` for the `PT_LOAD` containing `v`, and wrote the fields the donor's own parser would have written, with the same values, at the same offsets. The image and size came from the context itself (`ctx+0x10`, `ctx+0x18`), and every read was bounds-checked against that size.

In place: the lookup reads the same context the donor filled, so the repair wrote into it; repairing a copy would leave the lookup with the same zero divisor.

The guard: the repair ran only when the flag word had no GNU bit and the SysV bucket count was zero, the exact context in the tombstone. A library the donor could read was never touched, and the x86_64-side test checked that such a context came out byte-for-byte unchanged.

The check: the x86_64 regression test built a library in Epic's shape (each segment's vaddr is its file offset plus its index times `0x4000`) and checked the context field by field: the string and symbol tables pointed at file offsets, not vaddrs; the SysV and GNU bucket counts matched; the bloom mask was the size less one. The same library in conventional layout came out as the donor's parser would have written it. A library with no GNU hash, a non-ELF image, a truncated image, and a context the donor filled itself were all refused, leaving the context alone. The suite passed (6 tests).

Not claimed: that the fault is fixed. It is not, and the repair is gone. The repair was pushed to AOPC (it was the build running while the synthetic library was measured) and never fired: the guard never matched because the donor had filled the context. AOPC has no Epic library to fault with, so the cause is still unknown; the three candidates above remain. The donor's walk also fills more than hash tables: relocation arrays and init functions come from the same dynamic section, so a failing walk leaves more of the context empty than the hash tables alone.

## `libtcb.so`: the file is not removable, but its name is

`libtcb.so` (1,277,376 B, x86-64, a SysV-hash ELF with 63 dynamic symbols) is the translator's own x86_64-side support library: the blob carries its name and opens it by name. It exports `cos`, `expf`, `powf`, `ibt_get_version`, and Intel's `_Maze_flags_start_*` markers.

Measured on AOPC (2026-12-08): with `libtcb.so` moved aside, every game dies in the fork child during `InitializeNativeBridge` with the same `SIGSEGV` at `0x348fc0`, the translator's trap for a library it cannot use. It was restored, and the digest matched the donor's.

That measurement also explains why variant B above cannot be a fix: it produces the same trap as a missing `libtcb.so`.

The measurement does not say the name cannot change. The file is needed; the name is not. AOPC renamed it on 2026-12-22: the donor's own string is patched in memory to `"libdvb.so"` and the tree installs the file under that name, because `"libtcb.so"` is a name the anti-cheat rule set knows. See [15-libtcb-the-translator-s-companion.md](15-libtcb-the-translator-s-companion.md).
