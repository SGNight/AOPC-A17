# 01 — Is there a Google-only blocker in `libhoudini.so`?

**Question.** The donor blob came from a Lenovo Googlebook 15 ("ruby", a
Pixelbook-derived device). Does the shipped `libhoudini.so` refuse to work on
anything that is not a genuine Google/GoogleBook OS?

**Answer. No.** The freeze is not a gate. This file records the sweep that
established that, because "we looked and did not find one" is a much weaker
claim than the one below.

| Artefact | Value |
|---|---|
| Donor blob | sha256 `a252c506ea7435d99839f8ae741908f8c19e2d67a445919146128eabe7fee9cb` |
| Size | 7 391 632 B |
| Analysis copy + IDB | `/run/media/lenovo/Dev/libhoudini/lib64/` |
| Port-layer copy | `android_17/device/aopc/aopc/houdini/lib64/libhoudini.so` |
| Donor image | `/home/lenovo/Downloads/GoogleBook_Recovery/system_a.img` |

---

## 1. The property census — exactly two, and both are benign

Every printable run ≥ 5 characters was extracted from the raw blob and matched
against Android property syntax:

```
$ python3 -c "…re.match(r'^(ro|persist|debug|sys|dalvik|service|vendor|gsm|net|init|external)\.[a-zA-Z0-9_.]+$', s)…"
  0x0050309f ro.hardware.egl
  0x0061aa60 ro.product.device
```

Two. Not twenty. Not "a handful of suspicious ones".

### `ro.product.device` — the "fugu" (Pixelbook) check

`sub_2A4860` (`0x2A4860`), byte-accurate:

```c
__int64 sub_2A4860()
{
  char v4[8]; char v5[32]; _BYTE v6[104];
  if ( byte_87B7F0 != 1
    && (byte_87B7F0 = 1,
        strcpy(v4, "fugu"),
        strcpy(v5, "ro.product.device"),
        (v0 = dlopen("libc.so", 2)) != nullptr
     && (v1 = dlsym(v0, "__system_property_get")) != nullptr
     && (v1(v5, v6), sub_B9C14(v6, v4, 4) == 0) )   // first 4 bytes == "fugu"
  {
    byte_87B7F4 = 1;      // "I am a Pixelbook"
    return 1;
  }
  return byte_87B7F4 & 1;
}
```

`"fugu"` is the Pixelbook's codename. The only caller is `sub_3425F0`, which
on a non-Pixelbook takes a different branch and runs a one-time per-CPU
initialisation (`sub_2A37E0` → `s_000012`, cached in `dword_87B160`) that a
Pixelbook never does.

**A/B proof that it is not the blocker.** The patcher has a `--fugu` switch
that replaces the function entry with `mov eax,1 ; ret` ("yes, this is a
Pixelbook"). The resulting blob was **behaviourally identical** to the
unpatched one, to the millisecond, on the same run:

| Build | Pool A | Pool B | `ctxRead` after 16 s | Verdict |
|---|---|---|---|---|
| v2 | 1 | 4 | ~400 k | `STARTUP-TIMEOUT, ANR` |
| v3 (`--fugu`) | 1 | 4 | ~400 k | `STARTUP-TIMEOUT, ANR` |

Forcing the Pixelbook path changes nothing.

### `ro.hardware.egl` — ANGLE detection

`sub_341F90` (`0x341F90`) loads the stock EGL/GLES libraries, and then:

```c
if ( qword_8ECD88 == nullptr )
{
  if ( (__system_property_get)("ro.hardware.egl", v10) >= 0
    && sub_B9B60("angle", v10) == 0 )            // value contains "angle"
  {
    qword_8ECD88 = sub_314BE0("libEGL_angle.so");
    …
  }
}
```

This picks Google's ANGLE EGL instead of the platform one. On this port
`ro.hardware.egl=kalama`, so the stock path is taken. Not a gate.

### The second `__system_property_get` site

`0x30F410` `dlopen`s `libc.so`, `dlsym`s `__system_property_get` and calls it
with `v257` — a **runtime-built** property name, invisible to a string sweep.
This is inside `sub_30E4C0`, a large ART-integration routine, and the property
it reads is not a device identity check. For completeness the blob contains
**no** `ro.build.*`, `ro.product.*` (other than `ro.product.device`),
`ro.boot.*`, `ro.serialno`, `ro.debuggable` or `ro.secure` strings at all.

---

## 2. No anti-tamper

* **No APK/certificate check.** No `PackageManager`, no `signatures`, no
  `META-INF`, no `CERT.RSA`. (The Panda Mouse Pro injector *does* hash the APK
  signing block — but that is the **app's own** anti-tamper, not the bridge's;
  see [05](05-mesa-drirc.md) for why that matters.)
* **No `/proc/self/maps` scan for injected libraries.** The blob has two
  readers of `/proc/<pid>/maps` — `sub_2A5CE0` and `sub_2A6650` — and both
  are generic map enumerators (used to find a loaded object's base).
* **No `gDebuggerPresent`-style checks.** The string `gDebuggerPresent` exists
  in `.rodata` at `0x5D19CF` but is a symbol name, not a comparison.
* **No `LD_PRELOAD` gate.** `setenv("LD_PRELOAD", …)` at `0x31B5B0` is the
  loader's own plumbing for translated child processes.

---

## 3. No trap-based anti-tamper either

The blob has **207 `ud2`** and **120 `int3`** instructions. They are all
benign:

* The dense cluster at `0x486043`–`0x486546` is glibc-style SIMD
  `memcpy`/`memmove` variant tails — the surrounding code is `palignr` /
  `movaps` sequences, and `ud2` marks the unreachable size class.
* The remainder sit at the end of `noreturn` paths.

There is no "compute a secret, branch to `ud2` if it fails" pattern.

---

## 4. The obfuscated string table is **provably dead**

The donor is Tigress-obfuscated. It carries ~5 100 encoded strings such as

```
0x0052c08c  1RebfZ9GQTFPajgFasn3V//gPnXHECFZyc^^
0x00536cc6  dFJit+9VlY/3IxkQMhimGjnFf+Vr2IEvF/0hgMRhdT+o6NFIFaBOHkXW
0x00591a30  opkbzfkJiT/ieG0QsE6QL^
0x00558117  7R6B4dkJiTCP+^
```

They sit in `.rodata` and are referenced only from a **pointer array in
`.data`** (pages `0x68B000`–`0x68D000`). The decisive test: every
instruction in the whole `.text` was walked and every code→`.data`
reference collected. 1 302 references exist, touching **24 distinct `.data`
pages — and pages `0x68B000`, `0x68C000` and `0x68D000` are not among them.**

```
  page 0x674000 : 180 refs      page 0x70c000 :  99 refs
  page 0x67b000 : 408 refs      page 0x70d000 : 285 refs
  …
  (no page 0x68b000 / 0x68c000 / 0x68d000)
```

So no instruction ever loads that array. The encoded strings are never
decoded, never compared, never gated on. They are an artefact of the
obfuscation pass, left in the binary.

A single XOR sweep (`ro.` with key `0x28` / `0xa1`) produced two hits, both
random 3-byte coincidences inside unrelated data — no key recovers a
property name from the table.

### Runtime cross-check

The removed `tools/houdini-decstr.py` used to dump the live `libhoudini.so` `.data`/`.bss`
segment (651 KB) and the 3 MB anonymous heap that follows it in **zygote64**
(which has the bridge loaded permanently) and diffs every printable run
against the strings already present in the file:

```
houdini_data: 0 strings NOT in the .so file
houdini_heap: 4 strings NOT in the .so file   (none interesting)
```

No decoded property names, no `fugu`, no hidden gate strings. The
`anon22` region *does* contain hundreds of `ro.*`/`debug.*`/`persist.*`
strings, but those are the **Android framework's** own property list (ART,
SQLite, SystemUI), not Houdini's.

---

## 5. Other candidate strings, all accounted for

| String | Site | What it really is |
|---|---|---|
| `houdini.` (as an 8-byte immediate, `0x32067B`) | `sub_3205D0` | ELF program-header computation for the guest binary; also matches the guest's `/proc/self/comm`. Not a device check. |
| `houdini.elf` (`0x502968`) | `sub_3205D0` | The guest ELF marker name. |
| `/proc/self/environ` (`0x61A7FB`) | `sub_496305` | A generic environment parser. |
| `/system/etc/houdini/cpuinfo.arm64.txt` | `sub_2B6340`, `sub_2B6480`, `sub_2C19C0` | The guest CPU-feature description (see below). |
| `/system/lib64/houdini` | `sub_4802E0` | Checks whether a guest ELF's `PT_INTERP` lives under that path. This directory does **not** exist on this port and is not required — the guest libraries carry no custom interpreter. |
| `/system/lib/arm/libast.so`, `/system/lib/arm/xstdata` | `0x61A11F` | The **32-bit ARM** runtime. This port is arm64-only (`TARGET_NATIVE_BRIDGE_ABI := arm64-v8a`), so this path is dead. |
| `/dev/dri`, `/sys/devices/system/cpu/…` | `sub_4569F0` | GPU node discovery and CPU topology, for JIT scheduling. |

### The CPU-feature gate

`sub_445B70` gates on `unk_67C40C`, `unk_87AFC3`, `unk_87AFC8` and
`byte_763C30`. These are **CPUID/HWCAP-derived**, not device-string-derived,
and they pass on this host (the guest runs fine far enough to translate
hundreds of thousands of blocks). The `getauxval` call at `0x2A5009` is the
HWCAP probe.

---

## 6. The behavioural argument, which is the strongest one

A device gate produces **zero progress**: the guest would never start, or
would trap on its first translated instruction. What actually happens on this
port is:

* `ctxRead` (the translation-request counter) climbs at **30 000–65 000
  blocks/s**,
* the process RSS grows steadily from ~230 MB to ~345 MB,
* the main thread's PC moves across the translator, the region-hash lookup
  and the guest entry points,
* and then Android kills it at 10–15 s with
  `Process com.rovio.baba failed to complete startup`.

That is a program making progress and being interrupted, not a program being
refused. **The freeze was the watchdog all along** — see
[03-startup-timeout.md](03-startup-timeout.md).

---

## 7. A side finding: `cpuinfo.arm64.txt` — the port layer deviates from the donor *on purpose*

`sub_2B6340` reads the guest CPU description from
`/system/etc/houdini/cpuinfo.arm64.txt` (falling back to
`/system/lib64/arm64/cpuinfo`) and uses it to pick JIT strategies and cache
sizes; `sub_2C19C0` parses `processor\t:` out of it. It is **not** a device
gate — it is a CPU-feature description, and the values are consumed by the
translator's own feature detection.

The GoogleBook donor's own file (extracted with
`dump.erofs --cat --nid=13591936 system_a.img`) is **1 523 B**, sha256
`331d9e4caf2329c3ec580093557d65ca641b56e41fa2e51d06fa43156ebae084`:

```
Processor : ARMv8 processor rev 1
… implementer : 0x4e   part : 0x000   variant : 0x02
… features : fp asimd aes pmull sha1 sha2 crc32 atomics     (no evtstrm)
Hardware : placeholder
```

The port layer instead advertises a **Qualcomm SM8550** — and, since
2026-11-15, with the identity a real SM8550 kernel reports:

```
… implementer : 0x51   part : 0x001 / 0x002 / 0x004   variant : 0xd   revision : 1
… features : fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics
Hardware : Qualcomm Technologies, Inc SM8550
```

**There is no `Processor` line, and that is the point.** The file used to
start with `Processor : AArch64 Processor rev 1 (aarch64)` and carry
implementer `0x41` (ARM Ltd) and part `0xd46` — **the Android emulator's
`/proc/cpuinfo`, verbatim**. No phone reports any of it, and a guest that
parses the file reads the emulator's name out of it (ACE does: `sub_2375CC`
matches `Processor` before anything else). What is left here is deliberate:

* `AGENTS.md` → *Hard-won rules* → *"The guest never reads the kernel's
  `/proc/cpuinfo`"*: the identity fields are cosmetic for the translator, but
  they are exactly what a guest parses, so they are set to agree with the
  `BoardConfig.mk` claim (`samsung` / `Samsung Tab S9 Ultra` / `kalama`) — and
  with what a real Snapdragon 8 Gen 2 reports.
* `android_17/device/aopc/aopc/aopc_seed.sh` **regenerates the file on every
  boot** — eight blocks, one per core of the device the port claims to be —
  and bind-mounts it over the image copy, because `/system` is read-only in
  `fstab.aopc` and a mount does not survive a reboot.

The live device therefore serves the **seed-generated** file (1557 B, sha256
`98e00213…`), and the image copy is only a fallback. The GoogleBook donor's
file is an *older* capture (an ARMv8.0 msm8998-era dump with no `evtstrm`),
not the manufacturer-tested set the port layer wants.

One real constraint from this area: **Houdini drops the file outright above
16 KB** (`cmp` against `0x3FFE` — the text is discarded, not truncated), so
the block count is capped well below that (the seed script caps at 8 now —
the claimed device's core count).

---

## 8. Summary of the sweep

| Question | Method | Result |
|---|---|---|
| Hidden property gate? | exhaustive string census | **only 2 properties, both benign** |
| `fugu` gate? | A/B with forced Pixelbook path | **no effect** |
| APK / signature check? | string + PLT sweep | none |
| Anti-tamper traps? | `ud2`/`int3` census | all benign SIMD/noreturn tails |
| Obfuscated string table? | full code→`.data` xref census | **never referenced — dead** |
| Runtime-decoded strings? | live zygote memory diff | none |
| Env-var gate? | PLT + `environ` sweep | generic parser only |
| CPU feature gate? | static + observed progress | passes |

**Conclusion: `libhoudini.so` has exactly one device-identity check
(`ro.product.device == "fugu"`), and it is not what is stopping the games.**
