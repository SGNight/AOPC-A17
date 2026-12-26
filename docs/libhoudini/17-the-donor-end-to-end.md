# The donor, end to end

**What this page is.** A complete map of the Intel Houdini build the port
carries: what it is, what it exports, **where its exports really go**,
what it asks the host for, what it does to the host's memory protections,
where its syscalls come from, and which of its places the port's own patches
touch. Everything here was read out of the blob with IDA, and the commands
are given so it can be repeated.

The pages that carry the *reasoning* are separate: the CPU vendor gate is
[10-cpu-vendor-gate.md](10-cpu-vendor-gate.md), the guest's cpuinfo is
[11-the-guest-cpuinfo.md](11-the-guest-cpuinfo.md), the companion is
[15-libtcb-the-translator-s-companion.md](15-libtcb-the-translator-s-companion.md),
and the host's loader is
[16-the-host-s-loader-and-the-frida-agent.md](16-the-host-s-loader-and-the-frida-agent.md).
This page is the map they all sit on.

## The blob

| | |
|---|---|
| build | Intel Houdini 17.0.0_z.39885.g |
| build id | `2747b95bd407148e139ca403d595f9f954561741` |
| sha256 | `a252c506ea7435d99839f8ae741908f8c19e2d67a445919146128eabe7fee9cb` |
| size | 7 391 632 B, x86-64 |
| soname | `libhoudini.so` |
| needs | libdl.so, libdl_android.so, libc.so, libc++.so, libstdc++.so, libm.so |
| functions | 4 316 |

The image is in three pieces that matter:

| segment | range | what is in it |
|---|---|---|
| text | `0x0` - `0x4964f5` | the translator: the code, the PLT, the rodata and the eh_frame |
| data | `0x640798` - `0x9fee08` | the globals: the pools, the ring, the vendor check's counters |
| bss | `0x70d180` - `0x9fee08` | the anonymous part -- see [04-measurement-addressing.md](04-measurement-addressing.md) |

The first LOAD segment has `p_offset == p_vaddr == 0`, so a vaddr is also a
file offset in this blob -- but the shim does not rely on that (it resolves
every address through the program headers), because the next blob may not be
laid out that way.

## The public surface: twenty callbacks and one table

ART asks the bridge for exactly one symbol, `NativeBridgeItf`, and it is a
pointer to a table of twenty callbacks and a version:

| | |
|---|---|
| symbol | `NativeBridgeItf` at `0x6f8920` (in .data, a 168-byte **OBJECT**) |
| version | 8 |
| table | 20 pointers, at `0x6f8928` and up |

The twenty are ART's whole native-bridge API, and the donor implements all
twenty -- the count matches the tree's own `NativeBridgeCallbacks`
(`include/nativebridge.h` in the shim), whose last entry,
`isNativeBridgeFunctionPointer`, is the one "introduced in: version 8".
So the donor's table *is* ART's ABI, in order.

Every slot points into a narrow band of the donor's own code, `0x348fc0` to
`0x352a30`. That band is **not** where the donor's work is: it is where the
donor's *stubs* are. See the next section.

Slot 1 is worth a note: `0x348fc0` is the donor's `initialize`, and it is
also the address the port's own records name as "the donor's own trap" --
the place every game died when the donor's companion was moved aside
(measured 2026-12-08, in `src/nb_guest.cpp`).

The donor exports four more symbols with names of their own:
`ExtendItf`, `ibt_get_version`, `ibt_get_expire_date` and
`LoadGuestStateRegisters`. `ExtendItf` at `0x70ce48` is a 24-byte
**OBJECT** (data), not a function; `ibt_get_expire_date` is the interesting
one -- the donor carries an expiry date in itself.

## The obfuscation: one function, many entry points

**This is the donor's single biggest trick, and it is why a naive read of the
blob shows nothing.** Every public entry point is a *stub* that computes its
real target at run time, and the real code is never reached by a direct
branch -- so IDA's auto-analysis never disassembles it and the donor's real
functions sit in IDA's **data**.

Here is the whole pattern, from `ibt_get_expire_date` at `0x348c90`:

```
0x348c90  endbr64
0x348c94  lea     rax, sub_34C7C0      ; a code address, used as a number
0x348c9b  mov     ecx, eax
0x348c9d  or      ecx, 2
0x348ca0  xor     eax, 2
0x348ca3  xor     edx, edx
0x348ca5  add     eax, ecx            ; (X|2) + (X^2) -- never zero
0x348ca7  setz    dl                  ; so dl is always 0
0x348caa  mov     eax, edx
0x348cac  or      eax, 60Ch
0x348cb1  xor     rdx, 9F3h
0x348cb8  and     eax, 60Dh
0x348cbd  lea     r10, [rdx+rax*2]
0x348cc1  lea     rcx, sub_34DCA0
0x348cc8  imul    ecx, ecx
0x348ccb  and     ecx, 3
0x348cce  lea     rdx, unk_3478F9     ; the other code address
0x348cd5  mov     rsi, rdx
0x348cd8  xor     rsi, r10
0x348cdb  and     edx, r10d
0x348cde  lea     rdx, [rsi+rdx*2]     ; (a^b) + 2*(a&b) == a + b
0x348ce2  jmp     rdx
```

Three things are going on.

**The arithmetic.** `(a^b) + 2*(a&b)` is `a + b` -- the xor and the and are
there only to hide the addition. So the stub's target is
`unk_3478F9 + 0x160B = 0x348f04`. The constants are **the donor's own code
addresses**: `lea rax, sub_34C7C0` puts `0x34c7c0` in a register and uses it
as a number. The blob's own layout is part of the key, so the addresses
cannot be moved without re-deriving every target.

**The opaque predicate.** `((X|2) + (X^2)) == 0` is never true, so the
`setz` is dead -- that is the build's own `-cfg-junk`, and the `imul`/`and 3`
pair is `-cfg-indirect`: a value computed and thrown away, so that the
constant that matters cannot be read off the code by eye.

**The chain.** The stub's target is not the function; it is the *next
fragment*. The fragment computes its own target the same way -- from the
value the previous fragment left in a register -- and tail-calls it. The
last fragment pops the frame the first fragment pushed and returns. One
logical function is therefore split into a chain of tail-call fragments,
which is the build's `-bbfragmentation`.

**The signature that proves it.** Every real fragment begins with
`f3 0f 1e fa` -- `endbr64`, the CET landing pad. All **22** of the resolved
targets carry it -- the 20 callbacks' chains and the two exported
functions. That is the check that turns
this from a guess into a measurement: a wrong target would land in the
middle of an instruction, and 22 out of 22 landing pads is not a
coincidence.

### The complete map

Every callback, from ART's name to the fragment that returns:

| slot | ART's name | the public stub | fragments | the last fragment |
|---|---|---|---|---|
| 1 | `initialize` | `0x348fc0` | 8 | `0x34b968`, `0x34a5a8`, `0x349e8b`, `0x34b575`, `0x34bacd`, `0x34af8a`, `0x349bf3`,  | `0x34b349` |
| 2 | `loadLibrary` | `0x34bdc0` | 3 | `0x34c31c`, `0x34c480`,  | `0x34c098` |
| 3 | `getTrampoline` | `0x34c7c0` | 5 | `0x34c81e`, `0x351a70`, `0x35248f`, `0x351fa8`,  | `0x3527b3` |
| 4 | `isSupported` | `0x34c840` | 3 | `0x34cee2`, `0x34cb73`,  | `0x34cac0` |
| 5 | `getAppEnv` | `0x34d2f0` | 4 | `0x34d8d7`, `0x34d6c1`, `0x34d454`,  | `0x34d416` |
| 6 | `isCompatibleWith` | `0x34dca0` | 5 | `0x34de5c`, `0x34dd1b`, `0x34dddb`, `0x34de29`,  | `0x34ddd3` |
| 7 | `getSignalHandler` | `0x34dec0` | 2 | `0x34df21`,  | `0x47b0f0` |
| 8 | `unloadLibrary` | `0x34df50` | 3 | `0x34e36c`, `0x34e264`,  | `0x34e08b` |
| 9 | `getError` | `0x34e420` | 8 | `0x34f50a`, `0x34f355`, `0x34e671`, `0x34e909`, `0x34f119`, `0x34f5df`, `0x34ec2b`,  | `0x34e8ff` |
| 10 | `isPathSupported` | `0x34f690` | 4 | `0x34f92e`, `0x34fdf6`, `0x34fe60`,  | `0x34fbc8` |
| 11 | `initAnonymousNamespace` | `0x34ff60` | 2 | `0x34ffb3`,  | `0x353680` |
| 12 | `createNamespace` | `0x34ffe0` | 2 | `0x35003b`,  | `0x353880` |
| 13 | `linkNamespaces` | `0x350060` | 2 | `0x3500c0`,  | `0x353770` |
| 14 | `loadLibraryExt` | `0x3500f0` | 2 | `0x350155`,  | `0x3539c0` |
| 15 | `getVendorNamespace` | `0x350180` | 4 | `0x3505d5`, `0x3508fc`, `0x35095d`,  | `0x3502c4` |
| 16 | `getExportedNamespace` | `0x350be0` | 2 | `0x350c42`,  | `0x315340` |
| 17 | `preZygoteFork` | `0x350c70` | 4 | `0x351582`, `0x350edf`, `0x350fbd`,  | `0x3518c8` |
| 18 | `getTrampolineWithJNICallType` | `0x351a70` | 3 | `0x35248f`, `0x351fa8`,  | `0x3527b3` |
| 19 | `getTrampolineForFunctionPointer` | `0x3529a0` | 1 |  | `0x352a01` |
| 20 | `isNativeBridgeFunctionPointer` | `0x352a30` | 2 | `0x352a96`,  | `0x352afb` |

And the three exported functions -- the fourth export, `ExtendItf`, is 24 bytes of data
and has no chain:

| export | the public symbol | fragments | the last fragment |
|---|---|---|---|
| `ibt_get_expire_date` | `0x348c90` | 4 | `0x348f04`, `0x348da2`, `0x348dd8`, `0x348f49` | `0x348f49` |
| `ibt_get_version` | `0x43fc90` | 1 | `0x43fce0` | `0x43fce0` |
| `LoadGuestStateRegisters` | `0x352b80` | 0 | -- (not obfuscated) | -- |

Two things fall out of that table.

**Slot 18 is a fragment of slot 3.** `getTrampolineWithJNICallType`'s public
stub, `0x351a70`, is the *second* fragment of `getTrampoline`'s chain.
The donor reuses one code path for the old and the new trampoline API --
which is what ART's header says ("this replaces previous getTrampoline call
starting with version 7"), written in the donor's own way.

**The four namespace callbacks are cheap to look at.** `initAnonymousNamespace`,
`createNamespace`, `linkNamespaces` and `loadLibraryExt` are each two
fragments, and their second fragment is not an `endbr64` prologue -- the
chain lands directly in the body. The donor implements the namespace API
in the smallest number of pieces it could.

### What the fragments do when they get there

The last fragment is usually the epilogue, because the work is spread along
the chain:

| callback | the last fragment reads |
|---|---|
| `isCompatibleWith` | `endbr64; pop rbx; pop r14; ret` -- and the *second* fragment is where the version check lives: `lea r8d, [rdi-2]`, i.e. the argument minus 2 compared against 6 |
| `isPathSupported` | `endbr64; mov rcx, fs:28h; cmp rcx, [rsp+8530h]; jnz ...` -- the stack-canary check, and the `0x8538`-byte frame matches the `sub rsp, 8538h` in its own stub |
| `isSupported` | a compare-and-swap loop on the one-byte global `byte_6F8B03`: the donor's lazy one-time-init flag, set with `__sync_val_compare_and_swap` |
| `getError` | `endbr64; pop rbx; pop r14; pop r15; ret` -- the error string is assembled in the earlier fragments |

### The two exports that answer with a value

`ibt_get_version` is one fragment and answers with the literal
`"17.0.0_z.39885.g"` -- the same build string the Maze flags decode to.

`ibt_get_expire_date` is four fragments and answers with a **pointer**, not
a string: `lea rax, unk_907450; ret`. The buffer at `0x907450` is `0xff`
throughout in the file and has no code reference in the blob, so the donor's
expiry date is filled in at run time -- it is not a date sitting in the
binary. The port does not read it, and nothing in the port's own identity
depends on it.

## The donor's own build provenance

The donor ships **nine exported symbols whose names are hex-encoded build
records**. They decode like this:

```
_Maze_flags_start_64_7838365f36342d756e6b6e6f776e2d6c696e75782d616e64726f6964_...
```

decoded, piece by piece:

| piece | what it says |
|---|---|
| `x86_64-unknown-linux-android` | the target triple |
| `256` | a parameter |
| `-no-msgbox;-seed=38743926;-consthide;-reopt;-fclone;-bbfragmentation;-bbclone;-cfg-indirect;-bbshuffle;-cfg-junk;-threshold=0.5;` | the "Maze" build's flags: control-flow hiding, block fragmentation, indirect branches, junk code |
| the last piece | the **source file and the build directory** |

The last piece is the find. The nine records name the source files this
blob was compiled from:

| source file | what the port knows about it |
|---|---|
| `src/common/impl/cpuid.c` | the CPU vendor gate ([10](10-cpu-vendor-gate.md)) |
| `src/sl/android/impl/fake_maps_file.c` | **the donor fakes the maps file itself** |
| `src/sl/android/impl/nb_itf.c` | the native bridge interface (the table above) |
| `src/sl/android/impl/sl_workaround.c` | the workarounds |
| `src/sl/shared/impl/sl_ip_protection.c` | the IP protection |
| `src/ubt-ia/bt/autoversion_parse.c`, `src/ubt-ia/bt/translate/opt/impl/str_ob.c`, `cpuid_ob_check.c` | the translator's own build |

with the build directory `/localdisk/HoudiniBinary/TEMP/0x1.50932a4f50728p-2/temporary/libubt_so_userelease_x64/Houdini_17.0/`.

Two things follow from that list.

**The donor has its own maps faking.** `fake_maps_file.c` is the same
problem the port solved by hand in `src/nb_maps.cpp`: the guest must not
see the host's x86 modules. The donor's answer is a directory of fake
library files -- the string `/system/fake-libs64` is in the blob and is
read by the function at `0x315e50`. The port's answer is the opposite
shape: it rewrites the maps in the translator's own buffer, in place, after
the kernel has filled it (see [the maps policy](../../aopc-spoof/README.md)
and `include/nb_maps.h`). Both work; the port's is the one it can measure.

**`ubt-ia` is the donor's name for the host side.** "UBT IA" -- the
translator that runs on the Intel host, as opposed to the guest code it
translates. So the donor is not one program: it is a guest-side loader
(`sl` = "system loader"?) plus a host-side translator (`ubt-ia`), and
the file the port patches hardest is in the host-side half.

**The flag list explains the missing cross-references.** `-consthide` is the
donor hiding its *constants*, which is why the property names below have no
code reference in the disassembly even though they are plainly there.

## What the donor asks the host for

Eighty-two imported symbols. Most are libc++ (the donor links it
statically) and are noise. The ones that say something:

| import | what the donor is doing |
|---|---|
| `android_dlopen_ext` | the companion load, in its own private namespace |
| `dlopen` / `dlsym` / `dlclose` / `dlerror` / `dladdr` / `dl_iterate_phdr` | its own loader work |
| `__system_property_get` | the properties: the identity surface |
| `android_get_application_target_sdk_version` | the guest's target SDK |
| `android_set_application_target_sdk_version` | and it SETS it |
| `android_get_LD_LIBRARY_PATH` / `android_update_LD_LIBRARY_PATH` | the library path |
| `syscall` | the raw syscall path (the companion's) |
| `setenv` / `setprogname` / `sysconf` / `time` | the small stuff |

The donor imports `__system_property_get` at `0x9fef20` -- and **not**
`__system_property_set` and **not** `__system_property_find`. It reads
properties; it never writes them and never looks one up by name. So the
only property surface the donor has is a read.

The donor loads **ICU itself**, through its own `dlopen`
(`0x3147b0`): `/system/lib64/libicui18n.so` and `/system/lib64/libicuuc.so`
(`0x50203a`, `0x502078`). That is the loader path the port measured in
[16](16-the-host-s-loader-and-the-frida-agent.md) -- and the answer there
was that the host's loader is **not** hijacked: in a guest process the
donor's `dlsym` resolves against the host's libc, and `dladdr` answers
with `/apex/com.android.runtime/lib64/bionic/libc.so`.

The donor also looks for the host's linker by name, in two places:
`/system/bin/linker64` (`0x50078f`) and
`/apex/com.android.runtime/bin/linker64` (`0x5007a4`), both read by the
function at `0x2a49f0`.

## What the donor does to the host's memory protections

The donor rewrites the memory protection of the host's own loader and
libraries. Four strings say what:

| string | where | what it means |
|---|---|---|
| `mprotect x86 linker(%p), skipped` | `0x500c20` | the host linker could not be re-protected |
| `mprotect x86 lib(%p)` | `0x500c41` | a host library is being re-protected |
| `mprotect %p, len: %d, 0x%x->0x%x` | `0x500c74` | the generic path: address, length, old protection to new |
| `can't enable/disable GNU RELRO protection for "%s"` | `0x501a3c`, `0x501ba6` | the donor **toggles GNU RELRO** on a library and cannot always |

So the donor wants the host's libraries writable at run time -- which is
what a translator that rewrites guest code in place needs -- and it manages
the RELRO bit while doing it. This is the same class of problem the port's
own shim runs into with the x86 modules it has to keep patched in memory,
and it is why the port's maps policy has to hand the guest's arm64 code back
the executable flag (below).

## The syscalls: six bodies, one family

Every syscall the donor makes -- the host's and the guest's -- goes through
one of six small bodies in the middle of its text. There is one body per
**argument count**, not one per syscall, and the syscall number is the
first argument (`%rdi`):

| body | arguments | what reaches it |
|---|---|---|
| `0x321bc0` | 0 | 6 callers |
| `0x321bd0` | 1 | 1 caller |
| `0x321be0` | 2 | 2 callers |
| `0x321bf0` | 3 | 9 callers |
| `0x321c10` | 4 | 2 callers |
| `0x321c50` | 6 | 13 callers |

(The one-argument body is the odd one out: one caller. The guest's calls
that carry one argument do not go through the family at all.)

Each body is reached through a small **thunk** that `jmp`s to it, and the
thunk is reached by a `call`. So the return address of that `call` is on
the stack when the body starts -- and it says **which call site** made the
syscall. That is the only thing that tells the guest's read of the maps
apart from the donor's own.

### The two readers of the maps

The donor reads the maps in **two** places, and the port's shim has to
know about both:

| | the open | the read |
|---|---|---|
| reader 1 | `0x2a5d03`: `openat(AT_FDCWD, "/proc/%d/maps", O_RDONLY, 0)` | `0x2a5d96`: `read(fd, buf, 4096)` |
| reader 2 | | `0x2a66fd`: `read(fd, buf, 4096)` (the three-argument body) |

Reader 1 is the function at `0x2a5ce0`. Its `call` to the four-argument
body returns to `0x2a5d37` -- which is exactly the constant the shim
carries as `kTranslatorMapsSite` (`src/nb_maps.cpp`).

**Measured on the port** (2026-12-23, the shim's own log, the port's own
probe app):

```
the maps open: site=0x2a5d37 path=/proc/11448/maps guest=0
a maps read that is not the guest's: fd=84 site=0x2a5d96
```

So the constant is confirmed by measurement, not only by the disassembly,
and the read's site is a **different** one (`0x2a5d96`). The shim
therefore cannot tell the two readers apart by the read's site alone: it
learns the fd at the open, where the site is known, and recognises the
read by the fd. That is why the fd table exists, and why its forgetting an
fd is a real failure and not a detail.

### What the guest sees

The guest's own read of `/proc/self/maps` comes through the three-argument
body too, from the guest's stubs -- one site, `0x3685c8`, the donor's
guest stub and not its own reader. The same run, on the port:

```
the maps the guest reads: 63 line(s) kept, 0 x86 line(s) dropped, 3 arm64
line(s) with the executable flag fixed (read 3980 of 3989 byte(s), site=0x3685c8)
the maps the guest reads: 32 line(s) kept, 15 x86 line(s) dropped, 0 arm64
line(s) with the executable flag fixed (read 2351 of 4066 byte(s), site=0x3685c8)
```

The host's x86 modules are **out** of the guest's view (15, 28 and 26 lines
dropped across the chunks) and the guest's own arm64 code loads carry the
executable flag **back** (3, 5 and 5 lines) -- while the translator's own
four reads, at `0x2a5d96`, went through untouched.

That last half is the donor's own `mprotect` work showing through: the
donor makes the host's libraries writable for itself, and the guest's own
arm64 mappings need the executable flag put back, or the guest cannot run
its own code.

## The identity surface

The donor asks the host about the device in several ways, and the port's
identity work has to answer all of them:

| what | where in the donor |
|---|---|
| the properties | `__system_property_get` (imported at `0x9fef20`) |
| the target SDK | `android_get_application_target_sdk_version` (and `..._set_...`) |
| the aux vector | `/proc/self/auxv` (`0x680358`, read by `0x2b5e40` and `0x2b6000`) |
| the cpuinfo | `/proc/cpuinfo` and the template `/system/etc/houdini/cpuinfo.arm64.txt` (`0x501406`) |
| the process's own name | `/proc/self/comm` (`0x5006d8`) and `/proc/self/cmdline` (`0x500728`) |
| the process's status | `/proc/%d/status` (`0x5008c7`) |
| the host's CPU | `/sys/devices/system/cpu/cpu%d` (`0x5004ca`) and the cpuid leaves |

The cpuinfo template is the donor's own file: the port rewrites the string
that names it (`houdini` -> `aopccpu`, the patch `guest_cpuinfo_path`) and
the port ships its own file under that name.
[11-the-guest-cpuinfo.md](11-the-guest-cpuinfo.md) has the mechanism.

### The filter names are property names

The blob carries twelve names that look like an app-filter mechanism:

| name | where |
|---|---|
| `arm64_app_filter`, `arm64_app_filter_size` | `0x5d15e1`, `0x5d15f2` |
| `arm64_app_zygote_filter`, `arm64_app_zygote_filter_size` | `0x5d1608`, `0x5d1620` |
| `arm64_system_filter`, `arm64_system_filter_size` | `0x5d163d`, `0x5d1651` |
| `arm_app_filter`, `arm_app_filter_size` | `0x5d166a`, `0x5d1679` |
| `arm_app_zygote_filter`, `arm_app_zygote_filter_size` | `0x5d168d`, `0x5d16a3` |
| `arm_system_filter`, `arm_system_filter_size` | `0x5d16be`, `0x5d16d0` |

They are **system property names**, and that is settled by their
neighbours: the twelve sit inside the donor's property-name table, between
`afm_parser_funcs` (`0x5d15d0`) and `atrace_enabled_tags` (`0x5d16e7`) --
ICU's and fontconfig's property names, which the donor links statically.
They are names in a table, not a mechanism in the code.

So the honest statement is two-sided. The names are there, and the donor's
only property call is a **read**. But IDA finds **no cross-reference** to
any of them, and that is not evidence that they are dead: the build's own
flag list says `-consthide`, which hides exactly this -- the constants are
encoded in the blob and decoded at run time, so the reference never appears
as a reference. Whether this build consults them at run time is not
established by the static read, and nothing in the port depends on it.

## `LoadGuestStateRegisters`: the state layout

This export is the donor's own, and it is the one place where the donor
hands the translator a guest's register state. It is **not** obfuscated --
it is the one entry point whose address appears verbatim in the blob -- and
it decompiles cleanly:

```
0x352b80  push    r14
0x352b82  push    rbx
0x352b84  mov     r14, rdi              ; the source state
0x352b87  mov     rbx, rdx              ; the destination buffer
0x352b8a  mov     qword ptr [rdx], 2    ; the state-format version: 2
0x352b91  lea     rdi, [rdx+10h]
0x352b95  mov     edx, 0F8h             ; 248 bytes
0x352b9a  mov     rsi, r14
0x352b9d  call    sub_486010            ; memcpy
0x352ba2  lea     rdi, [rbx+108h]
0x352ba9  lea     rsi, [r14+0F8h]
0x352bb0  mov     edx, 8                ; 8 bytes
0x352bb5  call    sub_486010
0x352bba  lea     rdi, [rbx+110h]
0x352bc1  lea     rsi, [r14+100h]
0x352bc8  mov     edx, 8                ; 8 bytes
0x352bcd  call    sub_486010
0x352bd2  add     rbx, 120h
0x352bd9  add     r14, 110h
0x352be0  mov     edx, 200h             ; 512 bytes
0x352be5  mov     rdi, rbx
0x352be8  mov     rsi, r14
0x352beb  call    sub_486010
```

The destination layout:

| offset | size | what |
|---|---|---|
| `0x00` | 8 | the state-format version, `2` |
| `0x10` | `0xf8` (248) | the general registers |
| `0x108` | 8 | the stack pointer |
| `0x110` | 8 | the program counter |
| `0x120` | `0x200` (512) | the FPU/SIMD state |

800 bytes in total. The source layout is the same thing without the version
word: registers at `+0x00`, SP at `+0xf8`, PC at `+0x100`, FPU at `+0x110`.

## Every place the port patches, and what owns it

Thirteen sites, in nine files, and each one is in a function this page
names:

| site | the donor's place | the port's patch |
|---|---|---|
| `0x291357`, `0x2917cc` | the pool-B initialiser | the workspace count 1 -> 16 ([06](06-pool-b-deadlock.md)) |
| `0x445d11` | the translation dispatcher | the shared-ring path, made unreachable ([07](07-translation-mode-switch.md)) |
| `0x291d91`, `0x292b67`, `0x445ba3`, `0x4947af` | four `GenuineIntel` gates | the gate is skipped ([10](10-cpu-vendor-gate.md)) |
| `0x501412` | the cpuinfo path (`0x2b6340`) | `houdini` -> `aopccpu` |
| `0x500761` | the companion's name (`0x2a3ef0`, `0x2a7d60`) | `libtcb.so` -> `libdvb.so` ([15](15-libtcb-the-translator-s-companion.md)) |
| `0x321be0`, `0x321bf0`, `0x321c10`, `0x321c50` | the syscall bodies | four trampolines to the shim's own dispatcher |

The companion's name has exactly **two** users in the blob (`0x2a3ef0`
and `0x2a7d60`) -- the load and the comparison against the donor's own
table of loaded images -- which is what the port's patch file says, and it
is now measured rather than assumed.

## What is still open

| question | where |
|---|---|
| why the donor's own fake-maps mechanism was not used by the port | this page, "the donor's own build provenance" |
| what the donor's `sl_ip_protection.c` does to the guest | not read |
| whether this build consults the twelve filter property names at run time | not established: the names are there, the read is the only property call, and `-consthide` hides the reference |
| what fills the expiry buffer at `0x907450` | not found: no reference in the blob, and the buffer is `0xff` in the file |
| whether the donor's two maps readers can both be live at once | open |
| whether the donor's own `mprotect`/RELRO work ever touches the port's patched images | open, and it is where a port-side problem would show up first |

## How to repeat this

The blob is at `android_17/device/aopc/aopc/houdini/lib64/libhoudini.so`.
With IDA 9.5's Python:

```python
import idapro, idc, idautils, ida_bytes, ida_funcs
idapro.open_database("/tmp/ida/libhoudini.so.i64", False)

# the public table
for x in idautils.Names():
    if x[1] == "NativeBridgeItf":
        ea = x[0]
ptr = ida_bytes.get_qword(ea)
for i in range(1, 21):
    p = ida_bytes.get_qword(ptr + 8 * i)
    print(i, hex(p), ida_funcs.get_func_name(p))

# the two readers of the maps
for x in idautils.XrefsTo(0x5008df, 0):     # "/proc/%d/maps"
    print(hex(x.frm))
```

The chain is resolved by **emulating** a stub, not by reading it: run the
stub's arithmetic with a register state, take the `jmp`'s target, and keep
going with the same register state until the chain stops at a `ret`. The
two things that make this work are the identity `(a^b) + 2*(a&b) == a + b`
and the `endbr64` signature -- every real fragment starts with
`f3 0f 1e fa`, and every resolved target was checked for it (22 of 22). `LoadGuestStateRegisters` is the
one export that is **not** obfuscated.

Two IDA details cost time and are worth writing down:

* `lea reg, label` is operand type `o_mem` with the label as text, and
  `lea reg, [base+index*2]` is type **`o_phrase`** (3). A parser that only
  handles `o_mem` and `o_displ` sees "unsupported" on every one of them.
* an operand's text can be an IDA hex literal (`30h`), which `int(x, 0)`
  does **not** parse -- `int(x[:-1], 16)` does.

and the build flags are plain hex:

```sh
readelf --dyn-syms -W libhoudini.so | grep -o '_Maze_flags_start_64_[0-9a-f_]*' | head -1
```
