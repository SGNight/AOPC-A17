# 14 — The symbol lookup, and the libraries that hide their own tables

**The fault.** `SIGFPE`, `code 1 (FPE_INTDIV)`, at `libhoudini.so+0x30cc64`
— a `div %esi` whose divisor is **zero**. Measured on the live port three
times (2026-12-08), the registers are identical every run:

| register | value | what it is |
|---|---|---|
| `r12` | `0x…3024bf` | the string `"__cfi_check"` in the blob's `.rodata` |
| `r13` | `0x000000000f3cb25b` | the symbol's hash |
| `r14` | `0x0000000040000000` | the context's flag word (`ctx+0x30`) |
| `rsi` | `0x0` | the divisor — the bucket count, **zero** |
| `rbx` | `0x…05441cc0` | the ELF context (heap) |

`com.epicgames.fortnite` dies **0.4 s** after its process starts, in the
zygote's fork child, while the translator resolves a symbol for the guest.

## The code

The lookup is `sub_30CC10`, reached through `sub_30CAA0`. Its two
branches are the two hash formats an ELF can carry:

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
                                filter at ctx+0x178, and **its own division**
                                at 30cccf (div %esi again)
```

So the flag word decides the format, and the SysV branch divides by the
bucket count with **no zero test**.

## The context

The context is built by the parser `sub_311F00`, which walks the ELF's
program headers, finds `PT_DYNAMIC`, and fills the context from the
dynamic entries:

| offset | filled from | meaning |
|---|---|---|
| `+0x30` | the parser | the flag word: `0x40000000`, and `0x40` = "has a GNU hash" |
| `+0x38` | `DT_STRTAB` | the string table |
| `+0x40` | `DT_SYMTAB` | the symbol table |
| `+0x48` | `DT_HASH` (first word) | the **SysV bucket count** — the divisor |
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

**The order matters.** The power-of-two test comes *before* the flag is
written. A parse that fails there returns with the context half-built: the
GNU tables are in it, the flag is not, and the SysV bucket count is still
**zero** — exactly the context in the tombstone.

## Why the parse fails: Epic's libraries hide their own tables

The parser converts a dynamic entry's value (a vaddr) into a file offset
with **one** bias:

```c
v10 = the lowest PT_LOAD's p_vaddr;
v14 = v10 & ~0xfff;
v19 = a1 - v14;               // the bias: image base - the page-aligned base
…
v25 = *(uint32_t *)(*v15 + v19);   // a dynamic value, read as vaddr + bias
```

That is correct only while `p_vaddr == p_offset`. Epic's libraries do not:

```
libUnreal.so   LOAD  offset=0x0        vaddr=0x0         delta=0x0
               LOAD  offset=0x5e6c000  vaddr=0x5e70000   delta=0x4000
               LOAD  offset=0x135cc340 vaddr=0x135d4340  delta=0x8000
               LOAD  offset=0x15679180 vaddr=0x15685180  delta=0xc000
libEOSSDK.so   the same shape
libeac.so      the same shape (five LOADs, deltas 0x0 … 0x10000)
```

Each segment's vaddr is its offset **plus the segment index times 0x4000** —
the layout an anti-analysis packer wants, and the reason the parser reads
those libraries' hash tables from the wrong file offsets. The bloom size
comes out as garbage, the power-of-two test fails, the parse returns early,
and the context is left with a zero bucket count and no GNU flag. The lookup
then divides by zero.

**Every other library on the port has the conventional layout.** Measured on
the device: `rovio`'s `libcrashlytics.so`, `lib_burst_generated.so`,
`libcrashlytics-handler.so`, `libFirebaseCppAnalytics.so` and Fortnite's
own `libpsoservice.so`, `libstartupmovie.so`, `libvkquality.so` all have
`p_vaddr == p_offset`. Only the three Epic libraries (all in the arm64
split: `libUnreal.so` 430 MB, `libEOSSDK.so` 38 MB, `libeac.so` 3 MB)
carry the packed shape — which is why only Fortnite dies of this and the
other games do not.

## The two candidate patches, measured on the device

The port's own shim table (`libnb/src/patches/houdini_17_39885/`) has
the analysis for this fault but **no table entry** for it — the patch was
designed on 2026-12-05 and never wired in. Both designs were built and
measured here (four bytes: `48 39 f0` → `48 85 f6` and the branch at
`0x30cc60`):

| variant | what it does | measured result |
|---|---|---|
| A: `je 30cc72` (the GNU path) | the zero-count case jumps into the GNU branch | the GNU branch reads the bloom pointer at `ctx+0x178` (NULL) and divides again at `0x30cccf`; the app dies in the fork child at `0x348fc0` |
| B: `je 30ccae` (the not-found exit) | the zero-count case answers "not found" | the translator's start-up then fails: the app dies in the fork child at `0x348fc0` — **the same address the port sees when `libtcb.so` is missing** (measured) |

So neither is a fix. The trap is a *symptom*: the translator cannot read
those libraries' symbol and hash tables at all, so the CFI start-up it
attempts for them cannot be completed, and the start-up fails at the
translator's "a library I need is not usable" trap.

## What was built, and why it was withdrawn

The parser has to convert a dynamic entry's vaddr with the **segment's**
delta — find the `PT_LOAD` that contains the vaddr, and use
`p_offset + (vaddr - p_vaddr)`. That is a change of *code*, not of bytes:
`libnb`'s table patches one byte per site and
`tools/patch-houdini-pool.py` patches known byte sequences; neither can
rewrite the loader's arithmetic. The other lever is the libraries'
themselves, and those belong to Epic.

**So the code is not changed in the translator: it is changed in the shim,
which runs the translator's parser.** The donor TAIL-CALLS its parser:

```
28f83b  mov rsi, r15          ; the size
28f83e  mov rdx, r14          ; the context
28f841  mov rdi, rbx          ; the image
28f844  pop rbx
28f845  pop r14
28f847  pop r15
28f849  jmp sub_311F00        ; <- the tail call
```

The three arguments are already in place, the frame is already unwound,
and the result goes straight back to the loader. `libnb` rewrote the
**displacement of that jump** so that it landed in the shim (the
`elf_parse` site), and the shim called the donor's parser and, when the
donor could not read the library, **repaired the context itself**: the
program headers were read, every dynamic value was converted with the
segment that holds it (`p_offset + (vaddr - p_vaddr)`), and the result was
written into the context at the offsets the donor's own parser would have
written, with the same values. The engine grew one site kind for it — a
**rel32 displacement**, which is relative, so it is only known when the
process runs, and a target a 32-bit displacement does not reach is
refused.

**It was built, it was pushed to the port, and it broke every arm64 app
on it.** So it was withdrawn on 2026-12-25 (port commit `7d35c53`, the
patch series is back to 23 libnb patches). The three measurements that
say so, and the reason.

### The A/B, on the port

Three shims were built from one source tree with one NDK
(`27.2.12479018`, `-DANDROID_ABI=x86_64 -DANDROID_PLATFORM=android-30`)
and one set of flags, and they differ only in the rel32 site:

| shim | sha256 | what the port did |
|---|---|---|
| without the rel32 site | `1fea2bb6…` | **clean**: `com.panda.mouse`, `aopc.osarch.probe` and `com.google.android.gms` all stayed up, no `Fatal signal` in logcat |
| with the rel32 site | `ae88d70b…` | **every arm64 app died**: `Fatal signal 11 (SIGSEGV)`, fault addr `0xdead1007` |
| with the rel32 site and the repair on a copy | `6eb8d64c…` | the same crash, byte for byte |

The third shim is the important one: it runs the donor's parser and
returns the donor's own result, and it repairs the context **on a copy**,
so it cannot change the donor's behaviour beyond the redirect itself. The
crash survived it — so the repair was not the cause, and the redirect was.

### The crash's own chain

The donor's own handler says what happened, and it says it twice:

```
meet illegal address: 72e20e0978f0 without executable permission.
dead: 0x1007, 69
```

`0xdead1007` is `0xDEAD0000 | 0x1007` — the donor's marker for an address
it could not resolve (built at `0x2a2e88`, `mov ecx, 0DEAD0000h`) — and
the pair `0x1007, 69` is printed by the very code that rejects the
address, at `0x446a5c`:

```
446a01  mov rdi, r14              ; the address the guest jumped to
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

`sub_2A4980` is `sub_384CE0(2, addr)`: it looks the address up in the
donor's **own table of its own address space** and asks whether the type
it finds there is 2, "executable". (What that table really is, and what
it said on the port, was measured afterwards — see *What the capture
measured* below. The first reading of it, here, was wrong.)

**And the address it was asked about is `donor+0x4458f0`, which the maps
say is `r-xp`.** The donor said no. The address is in page `0x445000`,
and that page carries **two of this shim's own patches** (`0x445ba3`,
`0x445d11`) — so the donor's answer about its own text is decided by
this shim's patching.

### What the patch does to the donor's own image

The shim writes into the donor's text with `mprotect`, and the kernel
splits the donor's mapping where it writes. Measured on the port
(`/proc/<pid>/maps`, the working shim):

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

Every split is a page this shim patches. **The rel32 site at `0x28f84a`
is the first one that is not**: it sits in the donor's *first* mapping,
which the other patches left whole. So the rel32 write takes a page out
of that mapping, and the donor's table of its own address space gets one
mapping more than it had. What the donor does with one mapping more is
not known here; what is known is that the answer it then gives for its
own text is wrong, and the guest's call into the translator is rejected.

### The hook was on the wrong function — and the page's reading of it was wrong too

The page said the translator has **three** parsers. Read out of the code
(2026-12-25, the donor's own disassembly), it has **one**, and the other
two are not parsers at all:

| function | reached from | what it really is |
|---|---|---|
| `sub_30E4C0` | `sub_47C2C0` at `0x47c373` | **the walk**: the only function that reads the dynamic section. The `DT_GNU_HASH` test is at `0x30fedf`, the power-of-two test that fails at `0x30ff5a` |
| `sub_312290` | `sub_30E4C0` at `0x30f548` | the context **initialiser**: it sets the flag word (`0x40000000`) at `a1+48`, the library's name at `a1+408` (`ctx+0x198`) and copies a few header fields. It reads no dynamic entry |
| `sub_31E510` | `sub_310C40` at `0x3110e3` | the **dispatcher**: `mprotect(ctx+0xE00, ctx+0xE08, PROT_READ|PROT_EXEC)`, or `sub_31EE30`. It parses nothing |
| `sub_311F00` | `sub_28F7E0`, whose only caller is the loader `sub_2AF130` at `0x2af4cb` | the loader's own path, and it only calls it when the mapping's flags are 5 and its size is page-aligned (`cmp r15, 5`, `and eax, 0FFFh`) |

So the withdrawn hook was not merely on "the wrong parser": `sub_312290`
is an initialiser, and the function the capture hooked (`sub_31E510`) is
a dispatcher. The function that parses the app's libraries is the walk
**inside** `sub_30E4C0`, and there is no call to hook in it — it is not a
call, it is the body of the function the loader calls.

Measured on the port: two hooks were installed — the loader's call at
`0x2af4cc` and the parser's tail call at `0x28f84a` — and the shim
reported `rel32 summary: 2 applied`. The withdrawn hook **never logged**,
so "it never fired" was an inference from silence, not a measurement;
what is known is that the parse the app's libraries go through never
touched the shim at all, because it goes through a third parser. (The
capture below puts a log on the right one and shows it firing once per
guest library.)

## What the capture measured

The instrument is in the libnb tree, on the branch `feature/elf-capture`
(commit `48234af`). It is **not** in the port's series: the tree the port
builds stays at `e151027`, and `tools/check-patch-series.sh` is green with
23 libnb patches.

### The parser, captured

The hook is the **call** at `0x3110e3` (`call sub_31E510`) — the parser the
app's libraries go through, and the one the withdrawn patch did not touch.
The shim's wrapper calls the donor's parser and returns its result, so the
donor's behaviour is unchanged; the wrapper only reads the context.

Measured on the port (pid 3166, `com.panda.mouse`): the parser is called
**once per guest library**, and the context it carries says:

| field | offset | what it read |
|---|---|---|
| the flag word | `ctx+0x30` | `0x40000040` on every library — `0x40` is "this ELF has a GNU hash" |
| the string table | `ctx+0x38` | the guest's `DT_STRTAB` |
| the symbol table | `ctx+0x40` | the guest's `DT_SYMTAB` |
| the SysV bucket count | `ctx+0x48` | **0 on every library** — the divisor of the SIGFPE |
| the GNU buckets | `ctx+0x158` | 1 … 120 |
| the bloom mask | `ctx+0x170` | 3 … 127 — always `2^n − 1`, so the power-of-two test passed |
| the load bias | `ctx+0x100` | the guest's image base |
| the name | `ctx+0x198` | the guest's name of the library |

**Every library on the port parses well.** The flag word carries the GNU
bit, the bloom mask is a power of two minus one, and the GNU buckets are
there — so the SysV branch, the one that divides by zero, is never taken
for these libraries. The library that breaks is the one whose parse
*fails*: Epic's three packed libraries, whose segments are not laid out the
conventional way ("Why the parse fails" above). The capture's next job is
to watch those three and see the flag word without `0x40`.

### The donor's table, read out of a running process

The first reading of the donor's table — from the disassembly alone — was
wrong twice over. Measured on the port:

* The donor keeps **three** tables, one per type, at `unk_700540 + 0x4080 *
  type`. Each holds an array of **page starts**, and the type of a page is
  not in the table: it is stored **in the page**, as a DWORD at `page + 23`
  — the builder `sub_383DD0` writes it there, and the lookup `sub_384730`
  reads it from there.
* In the port's processes **all three are empty**: `ready = 0`, no pages,
  no buckets. The `32` that the first reading took for "the number of
  mappings the donor read" is the *divisor* the builder computes its
  bucket count from (`0x1000 / 32` buckets), not a count of mappings.
* So the type tables cannot answer "can this address be executed?" — they
  have nothing in them. The check that answers it in the crash is the
  **bitmap**: `unk_8929C0`, one pointer per 4 GB region, and in each region
  0x20000 bytes with **one bit per 4 KB page** — the host pages the guest
  may jump to. It is asked *first*, at `0x44685d`, and a "no" is the
  "meet illegal address" line.

### The split was the crash

The write that puts a hook in place has two ways: with `mprotect()`, which
**splits** the donor's mapping where it writes, and through
`/proc/self/mem`, which does not. The capture build writes the hook the
second way; a second build takes the donor's **first** mapping apart on
purpose, without changing a byte.

| build | what it is | the port |
|---|---|---|
| `65259629…` | the capture, **and** the donor's first mapping taken apart | **every arm64 app died**: 20 × `Fatal signal 11`, fault addr `0xdead1007` |
| `d8b5161d…` | the same capture, no split | **clean**: `com.panda.mouse` (3397) and `aopc.osarch.probe` (3314) up, **0** `Fatal signal` |
| `ce46e713…` | the tree's own shim (`e151027`), no capture at all | **clean**: both apps up, **0** `Fatal signal` |

**Nothing else differs.** Not one byte of the donor changed in the first
build: the page `0x28f000` was made writable and put back, and the kernel
split the VMA all the same. And the crash is the crash — the donor's own
handler says

```
meet illegal address: 7a8a658968f0 without executable permission.
dead: 0x1007, 69
```

and the address is **`donor+0x4968f0`**: the donor's own base was
`0x7a8a65400000`. `0x4968f0` is in the donor's **`.rodata`**, next to a
jump table (`jpt_BAC3C`) — the donor called a *data* address. Its
image-relative entry resolved to the wrong place, and the guest's call
went into the donor's own data instead of into the host function it asked
for.

So the blame is not on the redirect. **The redirect can be right — the hook
has to be on `sub_31E510` — and the write still has to leave the donor's
first mapping whole.** The `mprotect()` write takes a page out of it;
`/proc/self/mem` does not.

### Where that leaves the fault

Both conditions are measured now:

1. the hook has to be on the parser the guest's libraries go through —
   `sub_31E510`, not `sub_311F00`; and
2. the hook must not take a page out of the donor's own image — measured:
   the split alone, with no byte changed, kills every arm64 app.

What is still open is the *last step* of the mechanism: how a split of the
donor's first mapping moves its jump-table entry. The donor reads
`/proc/<pid>/maps` (the translator's own read is at `0x2a5d37`), and the
other patches of this shim — which do split, in pages the others left
whole — do no harm, so the **first** mapping is the one that matters. That
is what the capture below measures: what the donor computes its image base
from, and what a split does to it.

**The port is back on the shim the tree ships** (`ce46e713…`, built from
`e151027`), and it runs its arm64 apps clean. The blob on the device is
still the pristine donor (sha256
`a252c506ea7435d99839f8ae741908f8c19e2d67a445919146128eabe7fee9cb`,
verified after the experiments), and `libtcb.so` is back in place
(sha256 `be74e0bda4630f81166fa835fe81f8691c5534b19a8053503a5d7330b8eff531`).

### The image-base calculation, captured

The ask was to instrument the donor's image-base calculation and to capture
the values it reads for a split mapping. The instrument is in the libnb
tree, on the branch `feature/elf-capture` (commits `970c2d2` and `427e9dc`),
and it is
**not** in the port's series: the tree the port builds stays at `e151027`,
and `tools/check-patch-series.sh` is green with 23 libnb patches.

**The calculation is `sub_32C2E0` (0x32c2e0).** It reads two mode flags
(`unk_8ECE98` and `unk_8ECE9C`) and, depending on them, either takes a
base out of the donor's own map of the host's modules (`unk_8ECFC8`) or a
constant, and stores three globals: the base (`qword_8EEFF0`), the size
(`qword_8EEFF8`) and a copy of the base (`qword_8EF000`).

**It cannot be hooked at its call site.** It runs in the donor's ELF
initialiser, and the initialiser runs inside the donor's `dlopen()` — before
the shim has patched a byte of the donor. A call site cannot be rewritten
before the code that reaches it exists.

So the capture takes it from the other side:

* the values it reads and writes, read out of the donor's memory after the
  fact;
* the **lookup** it makes — the call to `sub_48CB70` (0x48cb70), the
  donor's map of the host's modules — hooked at **all eighteen** call sites,
  so running the calculation again from the shim shows what it reads: the
  key, and the value the donor's map holds for it;
* the maps the donor reads for its own image, as it reads them; and
* the registration of a mapping into the donor's shadow (`sub_31C080`),
  which the donor does for every mapping it finds, at every app launch.

The calculation is run again and the three globals are put back afterwards:
**the capture must not change what it measures.**

#### What the calculation actually computes

**It is not about the donor's own image.** It computes the **guest's**
app-self-load pool. Measured on the port, the donor's first mapping whole
against split at `0x28f000`:

| what | whole | split at `0x28f000` |
|---|---|---|
| the mode flags, after `initialize` | `0` / `0` | `0` / `0` |
| the mode flags, at the first guest library | `1` / `2` | `1` / `2` |
| the base it stored (`qword_8EEFF0`) | `0x400000000000` | `0x400000000000` |
| the size it stored (`qword_8EEFF8`) | `0x20000000` | `0x20000000` |
| the copy of it (`qword_8EF000`) | `0x400000000000` | `0x400000000000` |
| the calculation, run again | the same three | the same three |

The base comes out of two entries of the donor's map:
`MM::app_self_load_lib_pool_start_addr` (`0x400000000000`) and
`MM::app_self_load_lib_pool_size` (`0x20000000`). The same map holds
`MM::app_tia_pool_start_addr` (`0x400060000000`),
`MM::app_linker_load_lib_pool_start_addr` (`0x400020000000`) and
`MM::app_linker_load_lib_pool_size` (`0x40000000`) — the **guest's** own
address-space layout, not the host's.

**A split does not move any of it.** Same mode flags, same base, same size,
same copy, and the same lookups with the same values, with the donor's first
mapping whole and with it taken apart. The donor's own mapping layout is not
what this calculation reads, so the calculation has nothing to say about it:
**the image-base calculation is not where the split does its damage.**

#### What a split does change: the maps

The donor's own image is **not one mapping on the port** — it is *eleven*:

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

because **this shim's own patches split it**: every `mprotect()` write takes
a page out of the mapping, and the shim patches pages all over the donor's
text. The first piece ends at `0x291000` — the page of the shim's first
patch (`0x291357`) — and the capture's own hook at `0x3110e4` splits
nothing, because it is written through `/proc/self/mem`.

A split at `0x28f000` moves that first boundary: the first piece becomes
`base … base+0x28f000`, and the page `0x28f000` becomes a piece of its own.

#### The number the split does NOT move

The crash's own address says what is going on, and it says it twice. In
**every** split build the donor rejects **`donor_base + 0x4968f0`**, and
the guest wanted `donor_base + 0x46d8f0` — a *code* address, 0xc30 below
the `.rodata` that starts at `0x496520`.

The first reading of that difference was "the split offset", 0x28f000. The
page the split is taken at is a build-time choice now
(`AOPC_CAPTURE_SPLIT_PAGE`), so the reading could be tested: the same
capture, split at `0x100000` instead of `0x28f000`.

| build | the split is at | the donor's own image starts | the rejected address |
|---|---|---|---|
| `b8173a8a…` | `0x28f000` | `base … base+0x28f000`, then the page alone | `donor_base + 0x4968f0` |
| `b3b93307…` | `0x100000` | `base … base+0x100000`, then the page alone | `donor_base + 0x4968f0` |
| `65e98c36…` | none (whole) | `base … base+0x291000` | — (no crash) |

**The fault does not move with the split.** The same image offset,
`0x4968f0`, is rejected in both, with the donor's image cut in two
completely different places. So the split is not "the donor's base moved by
the split offset" — the split breaks something that does not care *where* it
is cut, only that the image is in pieces at all.

#### The same map, read from outside the port

The donor was also read with **Frida** (17.24.3 then; the host and the
device are on **17.32.3** now), attached to a live process — `system_server` and
`com.android.phone` — with the port running the shim **the tree ships**.
No shim capture involved: Frida finds the translator in the process's own
module list.

The donor's map, from Frida, in `com.android.phone`:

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

**The same eleven pieces, with the same offsets, as the shim's capture
read out of the port.** Two instruments, one shim and one debugger, on the
same blob: they agree.

And the two things the donor knows about itself, read the same way:

* the **mode flags** are `0`/`0` and the calculation's stored base, size
  and copy are all **0** in those processes — the calculation has not run
  there, because the donor only takes its lookup path when it loads the
  guest's libraries;
* the donor has **no bitmap at all** for its own region
  (`qword_8929C0[0x7fb0] = 0`), which is the table the crash's "without
  executable permission" line comes from.

Two things Frida taught that the shim's capture could not:

* **a hook on the donor's code splits the donor's mapping.** Frida patches
  the prologue, and patching the page takes it out of the mapping — the
  very thing this page is about. Attaching to `system_server` with hooks on
  the donor killed it, which is the port saying the same thing the split
  build says;
* **a read of a wild pointer inside the target kills the target.** The
  agent's read faults the *target*, not Frida. Every pointer the capture
  reads is checked against the process's own ranges first.

## The donor's own image: the ten mappings it keeps

**The fault, named.** The address the donor rejects arrives as `[r14+0x100]`
(`mov rdi, [r14+100h]` at `0x446ad0`), and `r14` is the interpreter's
state: `+0x100` is its **EIP**. So the rejected address is not a symbol and
not a data pointer — it is the **instruction the donor's ARM interpreter was
about to execute**. The check that rejects it is `sub_477730` (the bitmap,
asked first, at `0x44685d`), and that bitmap is the donor's own table of the
pages the guest may jump to.

**The bitmap.** `unk_8929C0`: one pointer per 4 GB region, `0x20000` bytes
per region, one bit per 4 KB page. A region is allocated lazily, so a region
nobody ever asked about has no pointer at all — which is what Frida saw for
the donor's own region in the port's processes.

**Where the bits come from.** The donor reads `/proc/<pid>/maps` at
start-up (`sub_2AFD00`, called once at `0x2ad20f`) and fills the bitmap
from the mappings it finds (`sub_2AFDD0` → `sub_477640`). The reader is
`sub_2A5CE0`, and **it keeps at most ten** of the mappings whose path
matches its filter: the loop stops at ten (`cmp r12, 0Ah` at `0x2a5df8`,
`cmp r12, 9` at `0x2a5e23`) and the list is built back to front, so the
mapping the donor believes is its own image (`qword_8929B0`/`qword_8929B8`)
is the **tenth** of them.

**The count, measured.** The donor's image is in pieces because the shim's
own patches split it, and the pieces are what the reader counts:

| build | the donor's image, in pieces | the donor's believed own image | the piece with the SVC thunks |
|---|---|---|---|
| the working build | **11** | `base+0x500000 … base+0x502000` (the 10th) | the 9th → **kept**, and marked |
| the split build | **13** | `base+0x494000 … base+0x495000` (the 10th) | the 11th → **dropped**, and never marked |

Those two numbers are the whole fault. The piece that holds the donor's
**ARM64 code** — the table of `svc` thunks at `0x496880`, which is how the
guest reaches the functions the donor packs into its own image — is the ninth
piece in the working build and the **eleventh** in the split build, and the
reader keeps ten.

**The rejected address is one of those thunks.** `donor_base + 0x4968f0` is
an AArch64 `svc` in the donor's own `.rodata`: the thunks run from
`0x496880` in steps of four bytes (`svc #214`, `svc #215`, …) and the
pointer table that names them is at `0x668d00`. The guest called a function
the donor packs into its own image, the interpreter reached the thunk, and
the page was not marked — so the donor refused to execute its own code.

(The earlier reading of this address on this page — "the guest wanted
`donor_base + 0x46d8f0`" — is not supported by the measurement. The
rejected address **is** the entry point the guest wanted.)

**The repair.** The pages are executable — the donor's own text is `r-x` —
so the bitmap is *missing* them, not wrong about them. So the donor's own
function that fills the bitmap (`sub_477640`) is called with the donor's own
executable image, and the record the truncated reader lost is made good.
Nothing in the donor's code is changed: the donor is asked the same question
it asks itself, with the same answer.

It runs on the call the loader makes for every library the app loads — the
call to `sub_31E510` at `0x3110e3` — which happens before that library's
code runs, and therefore before the interpreter reaches a thunk. **The call's
displacement is rewritten through `/proc/self/mem`**: a write with
`mprotect()` takes the page out of the mapping it was in, and that split is
what makes the donor's image eleven pieces in the first place.

**Measured, on the port.** The build that takes the donor's first mapping
apart on purpose — the build that killed every arm64 app — now runs clean:

| build | what it is | the port |
|---|---|---|
| `31f9ed09…` | the repair, **and** the donor's first mapping taken apart | **clean**: three apps up, **0** `Fatal signal`, **0** `meet illegal address` |
| `bd53ce9c…` | the repair, the donor's image whole | **clean**: three apps up, **0** `Fatal signal` |
| `ce46e713…` | the tree's own shim (`e151027`), no repair | **clean** (the reference) |

The instrument is on the libnb branch `feature/elf-capture` (commit
`152ac13`), **not** in the port's series: the tree the port builds stays at
`e151027`, and `tools/check-patch-series.sh` is green with 23 libnb
patches.

## What the synthetic packed library measured (2026-12-25, later the same day)

**The premise of this page is falsified.** The repair this page's last
section describes was written, tested on the host, and **installed on the
port** — the shim that carried it (`2ad70048…`) was the one running while the
synthetic was measured — and it **never fired**: its guard looks for a
half-built context, and the context the donor built was not half-built. And
the fault the repair was written for **cannot be reproduced** with a library
in the shape this page describes.

The test: a synthetic arm64 `.so` built in Epic's exact shape — the ELF
header and the dynamic section in the first segment, the tables (the symbol
table, the string table, the SysV hash and the GNU hash) in a **second**
segment whose vaddr is its file offset **plus 0x4000** — installed over the
game's own `libmain.so` on the port, with the capture running.

| what | measured |
|---|---|
| the donor's parse | **succeeded**: `flags=0x40000040` (the GNU bit set), `sysv_buckets=4`, `gnu_buckets=1`, `bloom_mask=0` — every one of them the synthetic library's own values |
| the string table | `bias + 0x5000` — the table's **vaddr**, not its file offset (`0x1000`) |
| the symbol table | `bias + 0x5040` — the same |
| the dlopen | **ok** |
| the fault | **none**: no SIGFPE, no `Fatal signal` — the app died later on the JNI symbol the synthetic library does not carry, in Java, not in the translator |

**What it means.** The translator does **not** read the tables through the
file's offsets. It reads them in the **guest's address space**: the value
in the dynamic entry is a guest vaddr, and the donor adds the guest's load
base (`ctx+0x100`, which the capture shows as `0x4000309c0000` for the
synthetic library). The vaddr space of a shared object is the loader's
layout, so the tables are found whether they sit in the first segment or in
one whose vaddr is its file offset plus 0x4000 — which is what *every*
ordinary `.so` on the port has, and what Epic's three libraries have too.

So the "packed layout" this page measured (the deltas 0x0, 0x4000, 0x8000,
0xc000) is **not** what breaks the donor's parser: those deltas are the
ordinary alignment holes between the segments, and an ordinary library on
the port (`libmain.so` itself, and every system library the capture
logged) has exactly the same shape and parses fine.

**What is still open, and where the fault has to be.** The tombstone is
still the best evidence: the context's flag word is `0x40000000` (no GNU
bit) and the SysV bucket count is zero, so **the donor's walk filled
nothing**. For that to happen on a library whose vaddr space is a normal
one, the walk must have stopped before the tables — or never started. The
three candidates the measurement leaves open:

* the walk stops on a **bound** — a limit on the number of dynamic
  entries. Epic's libraries have a dynamic section with far more entries
  than an ordinary one, and the hash tables' tags come *after* the
  `DT_NEEDED`/`DT_RPATH` ones;
* the library does not fit — `libUnreal.so` is 430 MB and the guest's
  self-load pool is 512 MB (`MM::app_self_load_lib_pool_size`), and the
  pool is shared with the app's other libraries;
* the parse is skipped altogether for a library that takes another path.

**And the repair is withdrawn, not kept.** It was written for a fault this
measurement shows does not come from the layout, and it was wrong in a second
way the same measurement exposed: it wrote **host** addresses (the image's
base plus a file offset) into the context, where the donor's own walk writes
**guest** addresses. Had it ever fired, it would have replaced a zero divisor
with a wild pointer — a worse fault than the one it was written for. So it
went the same day (libnb `0fceb7f`): the parser, its test, its declaration and
its call site are gone.

What is **kept** is the instrument that produced the measurement: the
capture, the hook site (`0x3110e3`, written through `/proc/self/mem`) and the
engine test's link fix. The tree the port builds stays at `e151027`, and
`tools/check-patch-series.sh` is green with **23** libnb patches.

**The port, restored and checked.** The shim is the tree's own again
(`ce46e713…`), `/system` is read-only, the game's own library is back
(`5f3f3774…`), and the game comes up with **no** guest crash — the one
`Fatal signal` in the crash buffer is GMS's own **x86_64** TFLite library at
boot, the host's code and not the guest's.

## The repair, rewritten: the context, in place, at the loader's own call

> **Withdrawn on 2026-12-25 (libnb `0fceb7f`).** The measurement above
> falsifies the premise this repair was written for, and the repair's own
> address arithmetic was wrong: it wrote host addresses where the donor
> writes guest addresses. This section is kept as the record of what was
> tried and why it went — **none of it is in the tree now.**

The repair described below was written after the first repair failed, and it
failed too, for the reason the measurement above gives. It was written on the
libnb branch `feature/elf-capture` (commit `fca0d80`) and it has since been
**removed** from that branch (`0fceb7f`); it was never in the port's series:
the tree the port builds stays at `e151027`, and `tools/check-patch-series.sh`
is green with **23** libnb patches.

**Where it runs.** The repair does not hook a parser — there is no call to
hook in the walk, because the walk is the body of the function the loader
calls. It runs at the call the loader makes for every library the app
loads, the call to `sub_31E510` at `0x3110e3`, which is:

| | |
|---|---|
| after | the walk has filled the context (`sub_30E4C0`, from `sub_47C2C0` at `0x47c373`) |
| before | the lookup that divides by zero (`sub_30DC50` at `0x3112ba`, which resolves `"__cfi_check"` — the name in the tombstone) |

**How it is written.** The displacement of that call is rewritten **through
`/proc/self/mem`**, the site the capture already uses. A write with
`mprotect()` takes the page out of the mapping it was in, and that split
is what makes the donor's image eleven pieces — which is what killed the
withdrawn patch, and what the measurement in *The split was the crash*
proved.

**What it does.** The donor's parser has already run and left the context
half-built: no GNU hash flag and a zero SysV bucket count. The repair reads
the guest library the way a loader does — every address through the program
headers, `file_offset(v) = p_offset + (v - p_vaddr)` of the `PT_LOAD`
that holds `v` — and writes the fields the donor's own parser would have
written, with the same values, at the same offsets. The image and its size
come out of the context itself (`ctx+0x10` and `ctx+0x18`), and every
read is bounds-checked against that size.

**In place.** The context the lookup reads *is* the context the donor
filled, so the repair writes into it; a repair on a copy would leave the
lookup with the same zero divisor it had.

**The guard.** The repair only runs when the flag word has no GNU bit
**and** the SysV bucket count is zero — the exact context the tombstone
shows. A library the donor could read is never touched, and the host test
checks that the context of such a library comes out byte for byte as it
went in.

**The check.** The host regression test builds a guest library in Epic's
shape (every segment's vaddr is its file offset plus its index times
`0x4000`) and reads the context the repair writes, field by field: the
string table and the symbol table point at the **file offsets**, not at the
vaddrs; the SysV and the GNU bucket counts are the real ones; the bloom
mask is the size, less one. The same library in the conventional layout
comes out exactly as the donor's own parser would have written it, and a
library with no GNU hash, an image that is not an ELF, an image that is cut
short and a context the donor filled itself are all refused, leaving the
context alone. The whole host suite is green (6 tests).

**Not claimed.** That the fault is fixed: it is not, and the repair is gone.
The repair **was** pushed to the port (it was the build running while the
synthetic library was measured) and it never fired — the guard never matched,
because the donor had filled the context. The port has no Epic library to
fault with either, so the fault's cause is still unknown; the three
candidates the measurement leaves open are above. And the donor's walk fills
more than the hash tables — the relocation arrays and the guest's init
functions come out of the same dynamic section — so a walk that fails leaves
more of the context empty than the hash tables alone.

## `libtcb.so`: the FILE is not removable, but its NAME is

`libtcb.so` (1 277 376 B, **x86-64**, a SysV-hash ELF with 63 dynamic
symbols) is the translator's own host-side support library: the blob
carries its name and opens it by name. It exports `cos`, `expf`, `powf`,
`ibt_get_version` and Intel's `_Maze_flags_start_*` markers.

Measured on the port (2026-12-08): with `libtcb.so` moved aside, **every**
game dies in the fork child during `InitializeNativeBridge` with the same
`SIGSEGV` at `0x348fc0` — the translator's trap for a library it cannot
use. It is restored, and the digest matches the donor's.

That measurement is also why variant B above cannot be a fix: it produces
*the same* trap as a missing `libtcb.so`.

**What the measurement does NOT say is that the name cannot change.** The
file is needed; the name is not. The port renamed it on 2026-12-22: the
donor's own string is patched in memory to `"libdvb.so"` and the tree
installs the file under that name, because `"libtcb.so"` is a name the
anti-cheat's own rule set knows. The page is
[15-libtcb-the-translator-s-companion.md](15-libtcb-the-translator-s-companion.md).
