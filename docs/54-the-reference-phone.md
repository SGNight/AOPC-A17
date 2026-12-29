# The reference phone: what a real Android system answers

The reference phone is `5eb355b9`, connected over USB: a POCO F5 (Xiaomi
`23049PCD8I`), `marble_in_global` / `marblein`, MediaTek Dimensity 9000
(`taro`), LineageOS 24 nightly, Android 17 / SDK 37, arm64. It was read on
2026-12-25, read-only: no property written, no app installed, nothing changed,
and AOPC was not queried from it.

AOPC's identity table carries a Galaxy Tab S9 Ultra (`SM-X910`), with
deliberate choices and comments asking for measurements where none existed
("To close it: take a getprop from a phone that carries the family, and publish
its values"). This page compares what a real phone answers with AOPC's answers.

Subscriber identifiers are excluded: the phone's `getprop` carries SIM and
account identifiers (`gsm.operator.numeric`, `cache_key.telephony.*`,
`ro.boot.serialno`). None is reproduced here, and none goes into AOPC's table.

## CPU info comparison

| | AOPC (`/system/etc/aopccpu/cpuinfo.arm64.txt`) | Reference phone |
|---|---|---|
| Processors | 8 | 8 |
| `BogoMIPS` | 38.40 | 38.40 |
| `CPU implementer` / `CPU architecture` | 0x41 / 8 | 0x41 / 8 |
| `model name` / `Processor` lines | None | None |
| `Features` tokens | 14 (the ARMv8.2 set the translator can support) | 35 (the ARMv8.2 set) |
| `Hardware` line | `Qualcomm Technologies, Inc SM8550` | None (MediaTek kernels omit it) |
| Core parts | 0xd46 / 0xd47 / 0xd4d / 0xd4e (SM8550's) | 0xd46 / 0xd47 / 0xd48 (Dimensity 9000's) |

The shape matches, and AOPC's file is already a real dump: from a Galaxy S23
Ultra, same SoC vendor and family as the claimed tablet. The core identity is
therefore not taken from the reference phone: `0xd46` means Cortex-A510 on
Snapdragon but something else on Dimensity, and AOPC's `ro.board.platform`
(`kalama`), `dalvik.vm.isa.arm64.variant` (`kryo300`) and `Hardware` line all
say Qualcomm. A MediaTek dump in that file would contradict AOPC's identity.

The feature vocabulary is adopted up to the translator's two limits. AOPC's
line was the ARMv8.0 baseline even though the claimed chip is ARMv8.2. The
translator builds the guest's `AT_HWCAP` from the tokens it knows (about forty
arm64 names). Every one of the reference phone's 35 tokens except the two newer
than the claimed chip (`i8mm`, `bti`) is in the translator's table, so the
guest could not be told about a feature the translator cannot handle.

Built and measured, the longer line was fatal because of its length: every
arm64 app died as the translator started with
`Fatal signal 11 (SIGSEGV), fault addr 0xdead1001`, the translator's own
marker. The cause: the translator copies the `Features` line into a 128-byte
buffer (`sub_2B6480`, the feature parser), so the line may be at most 127
characters - 116 for the value after the `Features\t: ` prefix - while the
reference phone's list is 200 characters. The words were not the problem: a
116-character line runs, as does the same value with three extra spaces after
the colon, and a file with a 300-byte line elsewhere. The limit is the
translator's line buffer; the `dead: 0x1001` marker is its fatal path.

The second limit is the translator's refusal of `cpuid`: that token alone kills
the guest with `SIGILL` raised deliberately before the translator's first log
line. AOPC's `tools/feat-probe.c` measured the rest: half-precision arithmetic
and load/store, `LDAPR` and `SDOT` execute and return correct results, so
`fphp`, `asimdhp`, `lrcpc` and `asimddp` are in the line. `asimdrdm` executes
incorrectly (`FRINTX` returns 2 for 2.5 where ARM specifies 3), so it is not
included.

The line now carries 14 tokens:

```
fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp lrcpc dcpop asimddp
```

`atomics` is included because AOPC's games require `AT_HWCAP_ATOMICS`. The
measurement is in [libhoudini/11](libhoudini/11-the-guest-cpuinfo.md), and
precheck enforces the line, its length and the rule.

The earlier argument was wrong in both directions: it assumed the translator
would have to emulate everything outside its table, while the translator
actually knows those tokens; and it assumed the translator could not execute
half-precision and dot-product instructions, when it can, so AOPC's line was too
short, not too long. Measuring decided it.

## BogoMIPS: measured, already correct, not a speed setting

The reference phone's BogoMIPS is 38.40 in all eight blocks, read over USB on
2026-12-25, and AOPC's file already says 38.40 because that is what the claimed
Snapdragon 8 Gen 2 reports.

Raising BogoMIPS does not make AOPC faster, as measurement shows:

- The number is the guest's, not the x86_64 side's. AOPC's file is served to
  armed processes; the x86_64 kernel scheduler reads the real `/proc/cpuinfo`,
  and the translator reads only the `Features` line from the file.
- Measured A/B with `tools/cpu-bench.c`, a static arm64 binary timing a fixed,
  dependency-carrying arithmetic loop, run three times with AOPC's file and
  three times with the same file and `BogoMIPS : 999.00` bind-mounted over it:

| File | Three runs (ns) |
|---|---|
| AOPC's (38.40) | 190 652 156 / 195 039 411 / 190 561 782 |
| Same, BogoMIPS 999.00 | 190 420 784 / 190 335 634 / 199 951 306 |

The results are the same within noise. The translator does not read the
BogoMIPS line, so it stays at the silicon's value; raising it would misstate
the claimed chip and gain nothing.

## What the guest actually sees

`tools/guest-cpuinfo-probe.c` is a static arm64 binary that reads
`/proc/cpuinfo` from inside the translator, so its open goes through the
translator's hook. Measured on AOPC:

| | Guest's answer | AOPC's file |
|---|---|---|
| Bytes | 1557 | 1557 |
| `processor` blocks | 8 | 8 |
| `Hardware` line | Present | Present |

The translator serves AOPC's file verbatim on x86_64: its rebuild path (preamble
plus block 0 replicated once per online CPU) does not run there, and the
fallback is the file itself. The guest receives the Hardware line, eight cores
with their own parts, and AOPC's Features line; every change to the file
reaches the guest unchanged.

The text is 1557 bytes against the translator's 16383-byte ceiling, so there is
nothing to gain by shrinking it: eight cores match the Galaxy Tab S9 Ultra, and
AOPC's identity says eight. The guest does not get the auxiliary vector's
`AT_PLATFORM`; the translator leaves it as `x86_64` (see the libhoudini page,
§4), which is a translator fact, not a file fact, and AOPC's patches do not
touch it.

## x86_64-specific adaptations

AOPC runs an ARM translator on x86_64 and must account for it in these places:

| Where | What it is |
|---|---|
| `libnb/src/patches/houdini_17_39885/guest_cpuinfo_path.cpp:30` | Guest cpuinfo path: "houdini" → "aopccpu" |
| `libnb/src/patches/houdini_17_39885/companion_name.cpp:33` | Companion name: "libtcb.so" → "libdvb.so" |
| `libnb/src/patches/houdini_17_39885/pool_workspace.cpp:36` | Pool-B workspace count 1 → 16 |
| `libnb/src/patches/houdini_17_39885/ring_path.cpp:40` | Shared-ring translation path made unreachable |
| `libnb/src/patches/houdini_17_39885/syscall_dispatch.cpp:98` | Four syscall bodies as four trampolines |
| `libnb/src/nb_maps.cpp:475`, `:534` | Maps filter: x86 modules removed from the guest's view; one module given a non-existent path |
| `libnb/src/main.cpp:55` | PC ISA handed to the translator: the guest's "arm64", not the real "x86_64" |
| `patches/linux/0030`, `0021`, `0017`, `0008`, `0029`, `0006`, `0018`, `0028` | Kernel side: phone cpuinfo, release string and machine, memory, maps filter, kallsyms and boot record |
| `tools/mkdisk.sh:1067`, `BoardConfig.mk:10` | Command line and product: `aopc_fake_uname`, `aopc_fake_cpuinfo`, `TARGET_NATIVE_BRIDGE_ABI := arm64-v8a` |

## Properties the reference phone exposes and AOPC does not

Ordered by likely value. None is published yet: each is a name AOPC would have
to answer, and AOPC's rule is to answer a name only when the answer does not
contradict its identity or its disk.

| Reference phone | AOPC | Decision |
|---|---|---|
| `ro.product.<partition>.{brand,manufacturer,model}` for all six partitions (15 names) | Only `system` has the triple; the other five answer nothing | Publishable: AOPC already carries the `system` triple, and a phone has all six |
| `ro.product.mod_device` (`marble_global`) | Absent | Publishable |
| `ro.build.uuid` | Declared absent | Publishable: AOPC publishes no Samsung-shaped UUID anywhere, so nothing contradicts it |
| `ro.boot.hardware.sku`, `ro.boot.hardware.revision` | Absent | Publishable; they name the board |
| `ro.gfx.driver.1` | Absent; GPU identity is carried through the per-app drirc | Publishable |
| `ro.media.xml_variant.*` | Absent | Publishable |
| `dev.mnt.*` family (48 names) | Declared absent with the comment "to close it: take a getprop from a phone that carries the family" | Values are measured now, but AOPC's init answers the PC's names (`sda5`, `sda4`, `sda`), so publishing phone mapper names requires matching the mount table |
| `ro.lineage.*` | AOPC carries `ro.build.PDA` and `ro.build.version.oneui` instead | Deliberate: AOPC is a Samsung ROM |
| `Features` line (35 tokens) | 14 | Adopted up to the translator's two limits: line length (116 characters) and `cpuid` refusal |

## Properties AOPC already matches

`ro.product.cpu.abi`/`abilist`, `ro.hardware=qcom`,
`ro.soc.manufacturer=QTI`, `ro.hardware.egl=adreno`,
`ro.hardware.vulkan=adreno`, `dalvik.vm.isa.arm.variant=cortex-a75`,
`dalvik.vm.isa.arm64.variant=kryo300`, `ro.zygote=zygote64_32`,
`ro.build.version.sdk=37`, `ro.build.version.release=17`,
`ro.build.display.id`, `ro.build.tags=release-keys`,
`ro.build.version.codename=REL`, `ro.dalvik.vm.native.bridge=0`,
`BogoMIPS=38.40`, eight processors, `CPU implementer=0x41`,
`CPU architecture=8`, and no `model name` or `Processor` line.
