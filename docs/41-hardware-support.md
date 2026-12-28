# 41 — Hardware support

What this port does with the hardware in your PC, which parts are known to
work, and what to do when a device does not appear. Every claim here is
either a measurement or a line in the tree's own kernel config fragment
(`config/aopc.fragment`) — the fragment is the authority, and the
measurement is the evidence that the fragment was right.

The short version: **the port is an Intel-and-AMD laptop port.** It has been
measured on ThinkPad, HP and bare-metal desktop machines with Intel or AMD
graphics. **NVIDIA is a path, not a measurement**: the driver, the Vulkan
driver (NVK) and the GSP firmware it needs are all in the image, and the
audit checked every link in that chain — but the machine they were written
for (an RTX 4060 laptop) has never been the subject of a measurement, so
treat the NVIDIA rows below as *built, not proven*.

## The rule that shapes the whole config

**This image has no module loading.** There is no `/lib/modules`, no
`modprobe` in the ramdisk, and the fragment carries 185 `=y` symbols and not
one `=m`. A driver that is not compiled in is a driver that does not exist,
and the symptom is always the same: the device is not there, and nothing in
the log says why.

So every hardware question is a question about the **kernel config**, not
about a module to load. When a device does not appear, the answer is a symbol
that is missing from `config/aopc.fragment`, and the fix is to add it there,
rebuild the kernel, and flash it.

The fragment's own section for generic PC hardware (`:770`) says so in as
many words, and adds the two things it deliberately leaves out: no SDIO WiFi
variants (tablet parts) and no `B43`/`RTL8XXXU_UNTESTED` (the first needs
firmware that is not in linux-firmware, the second claims USB IDs the
maintained rtw88 drivers also claim, so enabling it takes devices *away* from
a working driver).

## The machines that are known to work

| Machine | What it proved |
|---|---|
| ThinkPad E14 Gen 2 (Tiger Lake-LP) | WiFi (Intel AX211), sound (ALC257 over SOF IPC3), touchpad, LAN, the reference machine for the whole port |
| HP 15q (Kaby Lake) | Sound over ALC245 + a **CS35L41** amplifier on SPI, under the ACPI id `CSC3551` |
| Meteor Lake laptop | SOF **IPC4**, the Intel `"ma"` WiFi card (`8086:7e40`), a SYNA311A touchpad |
| Alder Lake laptop | The generation between the two above |
| AMD Ryzen laptop | An **MT7922** radio, a SYNA3115 touchpad, a CS35L41 on **I2C** |

The added **Intel Xe** driver path (Lunar Lake, Battlemage, Panther Lake,
Wildcat Lake, Nova Lake, plus the force-probed ATS-M/Crescent Island/Nova
Lake-P IDs, with their GUC/GSC firmware mapped in patch `0034` to the
linux-firmware blobs) and the additional **AMD Zen** platform/audio options are built
into the image but have not yet been booted on hardware in this tree; treat
them as built, not measured.

The AMD laptop is the important row: it is the machine that forced the
fragment to stop being "whatever the Intel laptop needed" and start being the
distro answer — every vendor a PC actually ships, the way Ubuntu's generic
kernel does.

## WiFi

The fragment builds the drivers for the radios a PC actually has, and it
builds **two families of Intel driver** because they are not
interchangeable:

```
config/aopc.fragment:345   CONFIG_IWLWIFI=y
config/aopc.fragment:346   CONFIG_IWLMVM=y
config/aopc.fragment:801   CONFIG_IWLMLD=y
```

**Why `IWLMLD` is there.** `iwl-drv.c` routes any device whose
`device_family` is at least `IWL_DEVICE_FAMILY_BZ` with an RF type of
`FM` into `MLD_OP_MODE`, and that enum entry only exists when
`CONFIG_IWLMLD` is set. Without it those cards fall back to `iwlmvm`, which
upstream no longer maintains for them. That is every BE200/BE201/BE202/BE211
and the Killer BE1750/BE1790 — that is, **WiFi 7**.

**The promptless symbol.** `CONFIG_IWLWIFI_OPMODE_MODULAR` is **not** in the
fragment, and it cannot be: it has no prompt, so it is `default y if IWLDVM=m
/ IWLMVM=m / IWLMLD=m`, and a fragment cannot set a symbol that has no
prompt. The fragment says so at `:348`. The same trap caught
`CONFIG_I2C_HID` (which does not exist in 7.x at all — it is
`I2C_HID_CORE` + `I2C_HID_ACPI`).

**The rest of the vendors** are the Realtek families, which is what the AMD
laptop needed: `RTW89` (`8852BE` is the most common WiFi 6 card in current
AMD laptops), `RTW88` for 802.11ac, and the MediaTek MT79xx drivers. The
Broadcom and Realtek USB families that a desktop often carries are in the
fragment too.

**What the framework needs on top of the driver.** The radio being present
is not enough. The port copies the framework's own feature declaration into
the vendor partition:

```
config/aopc.fragment:816   frameworks/native/data/etc/android.hardware.wifi.xml
```

(the same file, from `device.mk:816`) and declares **no**
`android.hardware.wifi.direct` (peer-to-peer), `.aware` (NAN), `.rtt` or
`.location` — the port does not offer those, and declaring a feature the
device does not implement is worse than not declaring it.

If the feature XML is missing, the framework does not merely lose WiFi: it
NPEs while the framework is coming up. **That is a boot wedge, not a missing
feature**, and it is measured (`docs/13-troubleshooting.md`).

## Wired network (LAN)

```
config/aopc.fragment:296   CONFIG_IGC=y
config/aopc.fragment:297   CONFIG_IGB=y
config/aopc.fragment:589   CONFIG_E1000E=y
config/aopc.fragment:1068  CONFIG_USB_USBNET=y
```

**The I225/I226 trap.** Intel's newest server and desktop NICs are I225 and
I226, and they are driven by `igc`. If `CONFIG_IGC` is not `=y`, **there
is no `eth0` at all** — not a slow one, not a down one: no interface, so
nothing to configure, and the Ethernet service has nothing to configure it
with.

**USB ethernet and tethering.** `USB_USBNET` was off in the fragment at one
point, and it takes down every USB ethernet adapter *and* phone tethering
with it. It is on now (`:1068`), with the reason written down next to it.

**The framework half.** The same as WiFi: the feature declaration has to
reach the vendor partition (`device.mk:1139`, the `android.hardware.ethernet.xml`
file), or EthernetService never configures `eth0` and the interface stays
down even though the driver bound it.

**How to tell which half is missing.** In `dmesg`: if the driver binds
(`igc 0000:00:00.0 eth0`), the kernel is fine and the framework is not; if
there is no `eth0` line at all, it is a config symbol.

## Sound

The audio stack is the part of the fragment with the most history in it, and
the most measured. The short version:

```
config/aopc.fragment:464   CONFIG_SND_SOC=y
config/aopc.fragment:657   CONFIG_SND_SOC_SOF_TOPLEVEL=y
config/aopc.fragment:658   CONFIG_SND_SOC_SOF_PCI=y
config/aopc.fragment:659   CONFIG_SND_SOC_SOF_INTEL_TOPLEVEL=y
config/aopc.fragment:660   CONFIG_SND_SOC_SOF_METEORLAKE=y
config/aopc.fragment:661   CONFIG_SND_SOC_SOF_INTEL_SOUNDWIRE=y
config/aopc.fragment:667   CONFIG_SND_SOC_SOF_HDA_LINK=y
config/aopc.fragment:668   CONFIG_SND_SOC_SOF_HDA_AUDIO_CODEC=y
config/aopc.fragment:683   CONFIG_SND_SOC_INTEL_MACH=y
config/aopc.fragment:698   CONFIG_SND_SOC_INTEL_SKL_HDA_DSP_GENERIC_MACH=y
config/aopc.fragment:733   CONFIG_SND_HDA_SCODEC_CS35L41_I2C=y
config/aopc.fragment:734   CONFIG_SND_HDA_SCODEC_CS35L41_SPI=y
config/aopc.fragment:735   CONFIG_SND_HDA_SCODEC_CS35L56_I2C=y
config/aopc.fragment:736   CONFIG_SND_HDA_SCODEC_CS35L56_SPI=y
config/aopc.fragment:744   CONFIG_SERIAL_MULTI_INSTANTIATE=y
config/aopc.fragment:766   CONFIG_SPI_PXA2XX=y
```

**SOF, not HDA.** Modern Intel laptops drive their codec through **SOF**
(Sound Open Firmware): the DSP is loaded with a firmware blob, and the
topology decides which machine driver binds. The pair that matters on the
reference machine is the IPC3 one — `sof-tgl.ri` plus
`sof-hda-generic-2ch.tplg` — and both live in `firmware/sof/` and
`firmware/sof-tplg/` in the repository, staged by
`tools/fetch-sof-firmware.sh` and pinned by `tools/sof-firmware.sha256`.

**`SND_SOC_SOF_HDA_LINK` is a plain bool that defaults to `n`.** It has no
prompt, so a fragment that does not set it loses it **silently** — the driver
is there, the topology asks for a codec on the HDA link, and the link is not
there. The fragment sets it explicitly (`:667`) for that reason.

**`MFD_INTEL_LPSS` is a dependency of two unrelated things.** It arrived
with the touchpad work (it is how the I2C touchpad is exposed) and it is
*also* what the SOF SoundWire machine driver needs (`:679`). Turning it off
to "fix" something else takes the touchpad and the SoundWire audio with it.

**The CS35L41 amplifier.** Both CS35L41 and CS35L56 are enabled, and **both
bus variants of each** (I2C and SPI), because which bus a given laptop puts
the amplifier on is not knowable from here — the same reason all 189 SOF
topologies are shipped. CS35L41 needs EFI (it reads its calibration from an
EFI variable), both need ACPI and `SND_SOC`, and the bus variants need
`I2C` or `SPI_MASTER`.

**Two symbols that are not optional in practice.**
`CONFIG_SERIAL_MULTI_INSTANTIATE` (the amplifier driver opens a second
serial port, and without it the second port never opens) and
`CONFIG_SPI_PXA2XX` (the Intel LPSS SSP driver, which is what
`MFD_INTEL_LPSS` exposes the SSP ports as). `SPI_PXA2XX_PCI` follows
automatically from `PCI && COMMON_CLK`, both already on.

**The one thing in the tree that touches the mixer.**
`aopc_audio_setup` runs in `vendor_shell` at `sys.boot_completed`
(`init.aopc.rc`) and is the only thing in the tree that writes to the
mixer. Its output goes to **a file, not to stdout**, so "the mixer was not
set" and "the log is empty" are the same observation.

## Touchpad and pointing devices

```
config/aopc.fragment:324   CONFIG_HID_MULTITOUCH=y
config/aopc.fragment:328   CONFIG_MOUSE_PS2_ELANTECH=y
config/aopc.fragment:329   CONFIG_MOUSE_PS2_ELANTECH_SMBUS=y
config/aopc.fragment:330   CONFIG_MOUSE_ELAN_I2C=y
config/aopc.fragment:452   CONFIG_I2C_HID_CORE=y
config/aopc.fragment:453   CONFIG_I2C_HID_ACPI=y
config/aopc.fragment:455   CONFIG_MOUSE_PS2=y
```

**The name that moves.** `CONFIG_I2C_HID` **does not exist** in 7.x — it is
`I2C_HID_CORE` + `I2C_HID_ACPI`. A fragment that still says
`CONFIG_I2C_HID=y` configures a symbol that is not there, and modern laptop
touchpads do not enumerate. The fragment says so twice (`:447`, `:785`).

**Three generations of touchpad, all present.** The PS/2 Elantech path
(`:328`, `:329`), the Elan over I2C path (`:330`, `:331`) and the generic
HID path (`:452`) — the SYNA311A and SYNA3115 of the measured laptops are
HID devices, and the Elan entries cover the older ones.

**The touchscreen drivers** are all in (`HID_ELAN`, `TOUCHSCREEN_ELAN`,
`TOUCHSCREEN_GOODIX`, `TOUCHSCREEN_ILITEK`,
`TOUCHSCREEN_USB_COMPOSITE`, `HID_MICROSOFT`, `SERIO_RAW`), because a
touchscreen and a touchpad are two different devices on the same machine and
the port should not have to know which is which.

## Graphics: which driver, and which Vulkan

The port ships one Mesa build for every machine, and the **loader picks the
driver by the hardware's own identity** — the PCI ID for the gallium driver,
the kernel driver name for the Vulkan one. Nothing here is a per-board
setting, which is what makes "one image for every x86 machine" work.

| the GPU | the GL driver | the Vulkan driver | the GLES path | Vulkan? |
|---|---|---|---|---|
| Intel Gen8+ (Broadwell and newer) | `iris` | `ANV` | native | **yes** |
| Intel Gen3–7 (Sandy Bridge … Haswell) | `crocus` | none | native | no |
| AMD GCN+ (Radeon HD 7000 and newer) | `radeonsi` | `RADV` (no LLVM needed) | native | **yes** |
| AMD pre-GCN (Radeon HD 5000/6000) | `r600` | none (RADV is GCN and newer) | native | no |
| NVIDIA Fermi … Pascal | `nouveau` | none (NVK needs Turing+) | native | no |
| NVIDIA Turing and newer | `nouveau` | `NVK` | **zink** | **yes** |
| virtio-gpu (QEMU) | `virgl` | none | native | no |
| no driver at all | `softpipe` | none | software | no |

The **kernel** side matches the same table: `i915` binds Intel Gen8–12 (Tiger
Lake through Meteor Lake/Arrow Lake), `xe` binds Xe/Xe2/Xe3 (Lunar Lake,
Battlemage, Panther Lake, Wildcat Lake, Nova Lake) and force-probes the Xe-only
pre-release IDs ATS-M, Crescent Island and Nova Lake-P; both Intel drivers
build display support built-in (patch `0033`). `amdgpu` covers GCN and newer
(with `SI`/`CIK` enabled for older GCN parts), `radeon` covers pre-GCN. Firmware
comes from `gpufw.img` (full compressed `i915`, `xe`, `amdgpu`, `radeon` and
`nvidia` trees in the second initrd, packed from the build host's
`/lib/firmware` — not pinned by this repo; `tools/mkdisk.sh` warns if the Xe
force-probe blobs are missing), with the 27 pinned measured blobs also in
`CONFIG_EXTRA_FIRMWARE` and checked by `tools/fetch-firmware.sh`.

Two rows in that table are gaps, and they should be read as gaps:

* **AMD has a Vulkan driver now, and it cost nothing.** RADV is Mesa's
  AMD Vulkan driver, and it used to be LLVM-only -- that is why this page
  said AMD had no Vulkan, and why `llvmpipe` was out of reach: a guest
  LLVM is a second LLVM in the vendor partition, a versioned SONAME
  (`libLLVM.so.22`) that Android's linker resolves by file name, and
  about two hours of build time. Mesa 26 removes the wall. RADV compiles
  AMD shaders with Mesa's own ACO compiler (`src/amd/compiler/`, with
  the gfx9, gfx10, gfx11 and gfx12 paths), so the driver needs no LLVM at
  all -- `radv_shader.c` picks it whenever `AMD_LLVM_AVAILABLE` is
  undefined. RADV is **x86_64 only**, like the driver itself: Mesa's own
  default Vulkan list for a 32-bit x86 target has no `amd` in it.
* **Old Intel and old NVIDIA have no Vulkan either.** ANV needs Gen8, NVK
  needs Turing, and there is no software Vulkan to fall back on:
  `vulkan.pastel` (SwiftShader) is deliberately not installed, because a
  software Vulkan HAL makes every app that probes Vulkan succeed and then
  render in software — the port removed it for that reason (see device.mk).

**NVIDIA's GL path is zink, and that is not a choice.** On Turing and
later, nouveau's own GL driver raises GSP engine exceptions under ordinary
drawing and `eglCreateContext` starts returning `EGL_BAD_ALLOC`; upstream
Mesa's loader therefore picks zink for those cards by itself
(`src/loader/pci_id_driver_map.h`, `nouveau_zink_predicate`). So on an
NVIDIA card the GLES path is zink over NVK whether the port asks for it or
not.

### The two boot modes

| GRUB entry | the Vulkan HAL | the GLES path | for |
|---|---|---|---|
| `AOPC (Default Vulkan)` | ANV / NVK / RADV | the card's own driver | **the default**: Vulkan games run, GLES games run fast |
| `AOPC (OpenGL)` | none | the card's own driver | GLES only, and the AMD dGPU offload case |

The measured difference between the two is the price of zink: on the live
Intel port the card's own driver beat zink-over-ANV by **25–35 % on
vertex-bound work** and by about 2 % on fill-bound work
(the review note is local-only and gitignored). That is
why the default entry is the card's own driver and not zink -- and why
zink survives only on the NVIDIA rows, where upstream's loader requires
it.

**The old hardware is enabled but unmeasured.** `crocus` and `r600` were in
Mesa's tree and not in the build; they are in the build now (neither needs
LLVM, and the loader picks them by PCI ID), but no Gen3-7 or pre-GCN machine
has been run on them, so that is a claim about the build and not about a
Haswell laptop.

## What to do when a device does not appear

The order is the same every time, and it goes from cheap to expensive:

1. **Is the driver bound?** `dmesg | grep -i <driver>` — for the network
   `eth0`, for the radio `iwlwifi`/`rtw89`/`mt7921e`, for the audio
   `snd_soc_sof`/`snd_hda_intel`, for the touchpad the HID name. A line
   that binds the device means the **kernel** is fine and the problem is
   above it: the framework's feature declaration, the mixer, the policy.
2. **Is the symbol in the fragment?** `./build.sh kernel-config` prints the
   config the tree actually has, and `./build.sh kernel` writes the
   fragment into it. A driver that is not `=y` is not there.
3. **Is the firmware there?** The GPU blobs, the WiFi ucode, the SOF pair.
   `tools/fetch-firmware.sh` and `tools/fetch-sof-firmware.sh` both have a
   `--check` mode that says what is stale without downloading anything.
4. **Is the framework declaration there?** The WiFi and Ethernet feature XMLs
   have to be in the vendor partition. A missing one is not a missing
   feature: the framework NPEs.
5. **Only then** look at the port's own code — the control daemon, the
   policy, the identity.

Two things that are **not** on that list, because they are traps:

- **`CONFIG_SERIAL_8250` is deliberately not set** (`:632`). The port has
  no serial console, and the on-metal alternative to a serial console is
  `netconsole`, which needs `6666@<ip>/eth0` on the kernel command line
  and a machine with a network that comes up early.
- **adb is over TCP, on guest port 33445.** The address moves, so use
  `tools/adbx.sh` (which finds the port) rather than a hard-coded address —
  and see [42 — Collecting device logs](42-collecting-device-logs.md) for what
  to do when the port does not answer.

## The one number that is not a config symbol

The port's kernel config is not the only thing that decides whether a machine
works. **`ro.hardware` comes from the kernel command line**, not from a
property and not from the build: `tools/mkdisk.sh` writes it into the GRUB
entry. It is one of the five values the build owns that live in the identity
table rather than in the image (`AGENTS.md`, *The identity*).
