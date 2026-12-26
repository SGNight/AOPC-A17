# 54 — The reference phone on USB: what a real device answers

**The device.** `5eb355b9`, over USB: a POCO F5 (Xiaomi `23049PCD8I`),
`marble_in_global` / `marblein`, MediaTek Dimensity 9000 (`taro`),
LineageOS 24 nightly, Android 17 / SDK 37, arm64. Read on 2026-12-25,
**read-only**: no property was written, no app was installed, nothing on the
device was changed, and the port was not queried from it.

**Why.** The port's identity table carries a Galaxy Tab S9 Ultra
(`SM-X910`) and every name in it is a deliberate choice — the table's own
comments ask for measurements where there are none ("*To close it: take a
getprop from a phone that carries the family, and publish its values*").
This page is that measurement: what a real phone answers, against what the
port answers.

**One thing is not carried: the subscriber.** The device's `getprop` carries
SIM and account identifiers (`gsm.operator.numeric`,
`cache_key.telephony.*`, `ro.boot.serialno`). None of them is written
here, and none of them goes into the port's table.

## The cpuinfo, compared

| | the port (`/system/etc/aopccpu/cpuinfo.arm64.txt`) | the device |
|---|---|---|
| processors | 8 | 8 |
| `BogoMIPS` | 38.40 | 38.40 |
| `CPU implementer` / `CPU architecture` | 0x41 / 8 | 0x41 / 8 |
| `model name` / `Processor` lines | none | none |
| `Features` tokens | **14** (the ARMv8.2 set the translator can back) | **35** (the ARMv8.2 set) |
| `Hardware` line | `Qualcomm Technologies, Inc SM8550` | none (MediaTek kernels omit it) |
| core parts | 0xd46 / 0xd47 / 0xd4d / 0xd4e (the SM8550's) | 0xd46 / 0xd47 / 0xd48 (the D9000's) |

**The shape is the same**, and the port's file is already a real device's
dump: the Galaxy S23 Ultra's, which is the same SoC and the same vendor as
the tablet the port claims to be. That is why the **core identity is not
taken from this device**: `0xd46` means a Cortex-A510 on the Snapdragon and
something else on the Dimensity, and the port's own `ro.board.platform`
(`kalama`), `dalvik.vm.isa.arm64.variant` (`kryo300`) and the
`Hardware` line all say Qualcomm. A MediaTek dump pasted into that file
would make the port contradict itself.

**The feature vocabulary is adopted — up to the donor's two limits.** The
port's line was the ARMv8.0 baseline, where the chip the port claims is
ARMv8.2, and the argument for the longer list looked good: **the translator
builds the guest's `AT_HWCAP` from the tokens it knows** (about forty arm64
names), and the donor's own table was read — every one of the device's 35
tokens except the two that are *newer* than the chip the port claims (`i8mm`,
`bti`) is in it, so the guest could not have been told about a feature the
donor cannot execute.

**It was built and measured, and it was fatal — because of its LENGTH.**
With the device's ARMv8.2 list in the file, every arm64 app died the moment
the translator started: `Fatal signal 11 (SIGSEGV), fault addr 0xdead1001` —
the donor's own marker. The cause is now named: the donor copies the
`Features` line into a **128-byte buffer** (`sub_2B6480`, the feature
parser), so the line may be at most **127** characters — **116** for the
value after the `Features\t: ` prefix — and the device's list is 200
characters. The words were never the problem: a 116-character line runs, and
so does the same value with three extra spaces after the colon, and so does
a file with a 300-byte line elsewhere in it. The limit is the donor's
**line buffer**, and the marker it leaves (`dead: 0x1001`) is the donor's
own fatal path.

**The second limit is the donor's own refusal.** `cpuid` is the one token
that kills the guest on its own — `SIGILL`, deliberately raised, before the
donor's first log line — and the port's own probe (`tools/feat-probe.c`)
measures the rest: the half-precision arithmetic and load/store, `LDAPR` and
`SDOT` all execute and answer right, so `fphp`, `asimdhp`, `lrcpc` and
`asimddp` are in the line; `asimdrdm` is executed wrongly (`FRINTX`
answers 2 for 2.5, where ARM says 3), so it is not.

**The line now carries 14 tokens** — `fp asimd evtstrm aes pmull sha1 sha2
crc32 atomics fphp asimdhp lrcpc dcpop asimddp` — and **`atomics` is in
it**, because the port's games ask for `AT_HWCAP_ATOMICS`. The page
[libhoudini/11](libhoudini/11-the-guest-cpuinfo.md) carries the measurement,
and the precheck holds the line, its length and the rule.

The gap between the port's own argument and the measurement is worth
keeping: the line was limited because the translator "would have to
emulate" the rest, and the donor's table says the translator *knows* them —
but knowing a token is not the same as surviving it, and the device's
measurement is what decides. It also decided the opposite way: the donor
*does* execute the half-precision and the dot-product instructions, so the
port's line was **too short**, not too long.

## BogoMIPS: measured, already right, and not a speed knob

The phone's own BogoMIPS is **38.40** — read over USB on 2026-12-25, the
same number in all eight of its blocks — and the port's file already says
**38.40**, because that is the value the chip the port claims (the
Snapdragon 8 Gen 2) reports.

The hypothesis that a higher BogoMIPS would make the port faster does not
hold, and the port's own instrument says why:

* **The number is the guest's, not the host's.** The port's file is served
  to the armed processes; the host's own scheduler reads the host's real
  `/proc/cpuinfo`, and the donor reads only the `Features` line out of the
  file.
* **Measured A/B.** `tools/cpu-bench.c` — a static arm64 binary that times
  a fixed, dependency-carrying arithmetic loop — was run three times with
  the port's own file and three times with the same file and
  `BogoMIPS : 999.00` bind-mounted over it:

| the file | three runs (ns) |
|---|---|
| the port's own (38.40) | 190 652 156 / 195 039 411 / 190 561 782 |
| the same file, BogoMIPS 999.00 | 190 420 784 / 190 335 634 / 199 951 306 |

The two are the same number inside the noise. The donor does not read the
BogoMIPS line at all, so the line stays at the silicon's own value:
raising it would be a lie about the chip the port claims and it would buy
nothing on the port.

## What the guest actually gets, measured from inside the translator

`tools/guest-cpuinfo-probe.c` is a static arm64 binary that reads
`/proc/cpuinfo` from *inside* the translator, so its open lands on the
donor's hook. Measured on the port:

| | the guest's answer | the port's file |
|---|---|---|
| bytes | 1557 | 1557 |
| `processor` blocks | 8 | 8 |
| `Hardware` line | present | present |

The donor serves the port's file **verbatim** on this host: its rebuild path
(the preamble plus block 0 replicated once per online host CPU) does not
run here, and the fallback is the file itself. So the guest's cpuinfo
carries everything the file has — the Hardware line, the eight cores with
their own parts, and the port's Features line — and **every change to the
file reaches the guest unchanged**.

The text is **1557 bytes** against the donor's **16383-byte** ceiling, so
there is nothing to gain by shrinking it: eight cores are the Galaxy Tab S9
Ultra's own, and the port's identity says eight. The one thing the guest
does **not** get is the auxiliary vector's `AT_PLATFORM`, which the donor
leaves at `x86_64` (the libhoudini page, §4): that is a donor fact, not a
file fact, and nothing in the port's own patches touches it.

## The x86 the port has to carry

Every one of these is a place where the port runs an ARM translator on an
x86_64 host and has to say so, or not say it:

| where | what it is |
|---|---|
| `libnb/src/patches/houdini_17_39885/guest_cpuinfo_path.cpp:30` | the guest's cpuinfo path: "houdini" → "aopccpu" |
| `libnb/src/patches/houdini_17_39885/companion_name.cpp:33` | the companion's name: "libtcb.so" → "libdvb.so" |
| `libnb/src/patches/houdini_17_39885/pool_workspace.cpp:36` | the pool-B workspace count 1 → 16 |
| `libnb/src/patches/houdini_17_39885/ring_path.cpp:40` | the shared-ring translation path made unreachable |
| `libnb/src/patches/houdini_17_39885/syscall_dispatch.cpp:98` | the four syscall bodies, as four trampolines |
| `libnb/src/nb_maps.cpp:475`, `:534` | the maps filter: the x86 modules are removed from the guest's view, and one module is given a path that does not exist |
| `libnb/src/main.cpp:55` | the host isa handed to the translator: the guest's "arm64", not the host's "x86_64" |
| `patches/linux/0030`, `0021`, `0017`, `0008`, `0029`, `0006`, `0018`, `0028` | the kernel side: the phone's cpuinfo, the phone's release string and machine, the phone's memory, the maps filter, kallsyms and the boot's own record |
| `tools/mkdisk.sh:1067`, `BoardConfig.mk:10` | the command line and the product: `aopc_fake_uname`, `aopc_fake_cpuinfo`, `TARGET_NATIVE_BRIDGE_ABI := arm64-v8a` |

## What the device shows that the port does not carry

Ordered by how much it would mean. None of it is published yet: each one is
a *name the port has to answer*, and the port's rule is that a name is
answered only when the answer does not contradict the port's own identity or
its own disk.

| what the device carries | what the port does | the call |
|---|---|---|
| `ro.product.<partition>.{brand,manufacturer,model}` for **all six** partitions (15 names) | only `system` has the triple; the other five answer nothing | publishable — the port already carries the `system` triple, and a phone always has all six |
| `ro.product.mod_device` (`marble_global`) | absent | publishable |
| `ro.build.uuid` | declared absent | publishable (the port publishes a Samsung-shaped one nowhere, so nothing contradicts it) |
| `ro.boot.hardware.sku`, `ro.boot.hardware.revision` | absent | publishable — they name the board |
| `ro.gfx.driver.1` | absent (the port carries the GPU through the per-app drirc) | publishable |
| `ro.media.xml_variant.*` | absent | publishable |
| the `dev.mnt.*` family (48 names) | declared absent, with the comment "*to close it: take a getprop from a phone that carries the family*" | **the values are measured now** — but the port's own init answers the PC's names (`sda5`, `sda4`, `sda`), so publishing a phone's device-mapper names would have to be matched by the port's own mount table |
| `ro.lineage.*` | the port carries `ro.build.PDA` and `ro.build.version.oneui` instead | deliberate: the port is a Samsung ROM |
| the `Features` line (35 tokens) | 14 | **adopted up to the donor's two limits** — the line's length (116 characters) and the one name the donor refuses (`cpuid`), above |

## What the port already matches exactly

`ro.product.cpu.abi`/`abilist`, `ro.hardware=qcom`,
`ro.soc.manufacturer=QTI`, `ro.hardware.egl=adreno`,
`ro.hardware.vulkan=adreno`, `dalvik.vm.isa.arm.variant=cortex-a75`,
`dalvik.vm.isa.arm64.variant=kryo300`, `ro.zygote=zygote64_32`,
`ro.build.version.sdk=37`, `ro.build.version.release=17`,
`ro.build.display.id`, `ro.build.tags=release-keys`,
`ro.build.version.codename=REL`, `ro.dalvik.vm.native.bridge=0`,
`BogoMIPS=38.40`, eight processors, `CPU implementer=0x41`,
`CPU architecture=8`, and no `model name` or `Processor` line.
