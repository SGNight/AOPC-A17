# Hardware support

What AOPC supports on PC hardware, which paths are measured, and how to diagnose
a component that does not appear. Every claim here is either a measurement or
a line in the kernel config fragment (`config/aopc.fragment`), which is the
authority; the measurements are the evidence that the fragment is correct.

AOPC targets Intel and AMD laptops and desktops. It has been measured on
ThinkPad, HP and bare-metal desktop machines with Intel or AMD graphics.
NVIDIA support is built but not measured: the driver, the Vulkan driver (NVK)
and the GSP firmware are in the image, and the chain has been audited, but no
machine with an RTX 4060 laptop GPU has been tested. Treat the NVIDIA rows
below as built, not proven.

## No module loading

The image has no `/lib/modules`, no `modprobe` in the ramdisk, and the config
fragment has 185 `=y` symbols and no `=m`. A driver that is not compiled in
does not exist, and the symptom is always the same: the hardware is absent and
nothing in the log explains why.

Every hardware question is therefore a question about the kernel config. When
a component does not appear, the cause is a symbol missing from
`config/aopc.fragment`; add it there, rebuild the kernel and flash the image.

The fragment's generic PC hardware section (`:770`) states this and documents
two deliberate omissions: no SDIO WiFi variants (tablet parts), and no `B43`
or `RTL8XXXU_UNTESTED`. The first needs firmware not present in linux-firmware;
the second claims USB IDs also claimed by the maintained rtw88 drivers, so
enabling it takes hardware away from a working driver.

## Machines known to work

| Machine | What it proved |
|---|---|
| ThinkPad E14 Gen 2 (Tiger Lake-LP) | WiFi (Intel AX211), sound (ALC257 over SOF IPC3), touchpad, LAN; the reference machine for AOPC |
| HP 15q (Kaby Lake) | Sound over ALC245 + a CS35L41 amplifier on SPI, under ACPI ID `CSC3551` |
| Meteor Lake laptop | SOF IPC4, the Intel `"ma"` WiFi card (`8086:7e40`), a SYNA311A touchpad |
| Alder Lake laptop | The generation between the two above |
| AMD Ryzen laptop | An MT7922 radio, a SYNA3115 touchpad, a CS35L41 on I2C |

The added Intel Xe driver path (Lunar Lake, Battlemage, Panther Lake, Wildcat
Lake, Nova Lake, plus the force-probed ATS-M/Crescent Island/Nova Lake-P IDs,
with their GUC/GSC firmware mapped in patch `0034` to linux-firmware blobs) and
the additional AMD Zen platform/audio options are built into the image but have
not been booted on hardware in this tree; treat them as built, not measured.

The AMD laptop is the important row: it forced the fragment to become a
generic PC config covering every vendor rather than only what the Intel laptop
needed, like Ubuntu's generic kernel.

## WiFi

The fragment builds drivers for radios common on PCs. It builds two Intel
driver families because they are not interchangeable:

```
config/aopc.fragment:345   CONFIG_IWLWIFI=y
config/aopc.fragment:346   CONFIG_IWLMVM=y
config/aopc.fragment:801   CONFIG_IWLMLD=y
```

`IWLMLD` is required because `iwl-drv.c` routes any card whose
`device_family` is at least `IWL_DEVICE_FAMILY_BZ` with an RF type of `FM` into
`MLD_OP_MODE`, and that enum entry only exists when `CONFIG_IWLMLD` is set.
Without it those cards fall back to `iwlmvm`, which upstream no longer
maintains for them. This covers every BE200/BE201/BE202/BE211 and the Killer
BE1750/BE1790 (WiFi 7). The Wi-Fi 7 FM cards request core-107 firmware
(`iwlwifi-gl-c0-fm-c0-c107.ucode` or `iwlwifi-bz-b0-fm-c0-c107.ucode`); those
and the BZ PNVM are shipped from `device/aopc/aopc/firmware/iwlwifi/`, while
AOSP supplies the older `gl` c101 and the GL PNVM.

`CONFIG_IWLWIFI_OPMODE_MODULAR` is not in the fragment and cannot be: it has
no prompt, so it is `default y if IWLWIFI=m / IWLMVM=m / IWLMLD=m`, and a
fragment cannot set a symbol without a prompt (`:348`). The same trap applies
to `CONFIG_I2C_HID`, which does not exist in 7.x at all; the symbols are
`I2C_HID_CORE` + `I2C_HID_ACPI`.

Other vendors are covered by the Realtek families that the AMD laptop needed:
`RTW89` (`8852BE`, the most common WiFi 6 card in current AMD laptops), `RTW88`
for 802.11ac, and the MediaTek MT79xx drivers. Broadcom and Realtek USB
families common on desktops are also in the fragment.

The framework also needs a feature declaration, copied into the vendor
partition:

```
config/aopc.fragment:816   frameworks/native/data/etc/android.hardware.wifi.xml
```

(the same file, from `device.mk:816`). AOPC declares no
`android.hardware.wifi.direct` (peer-to-peer), `.aware` (NAN), `.rtt` or
`.location`, because it does not implement those features and declaring an
unimplemented feature is worse than omitting it.

If the feature XML is missing, the framework does not just lose WiFi: it throws
a null-pointer exception during startup. That is a boot wedge, not a missing
feature, and it is documented in `docs/13-troubleshooting.md`.

## Wired networking (LAN)

```
config/aopc.fragment:296   CONFIG_IGC=y
config/aopc.fragment:297   CONFIG_IGB=y
config/aopc.fragment:589   CONFIG_E1000E=y
config/aopc.fragment:1068  CONFIG_USB_USBNET=y
```

Intel I225 and I226 NICs are driven by `igc`. If `CONFIG_IGC` is not `=y`,
there is no `eth0` at all: not a slow or down interface, but no interface for
the Ethernet service to configure.

`USB_USBNET` was previously disabled and took every USB Ethernet adapter and
phone tethering down with it. It is now enabled (`:1068`) with the reason
recorded next to it.

As with WiFi, the framework needs the feature declaration in the vendor
partition (`device.mk:1139`, `android.hardware.ethernet.xml`), or
EthernetService never configures `eth0` and the interface stays down even after
the driver binds.

To tell which half is missing, check `dmesg`: if the driver binds
(`igc 0000:00:00.0 eth0`), the kernel is fine and the issue is in the
framework; if there is no `eth0` line, a config symbol is missing.

## Sound

The audio stack is the most measured part of the fragment:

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

Modern Intel laptops drive their codec through SOF (Sound Open Firmware): the
DSP loads a firmware blob and the topology determines which machine driver
binds. On the reference machine the relevant pair is the IPC3 set,
`sof-tgl.ri` plus `sof-hda-generic-2ch.tplg`. Both live in `firmware/sof/` and
`firmware/sof-tplg/` in this repository, staged by `tools/fetch-sof-firmware.sh`
and pinned by `tools/sof-firmware.sha256`.

`SND_SOC_SOF_HDA_LINK` is a plain bool that defaults to `n`. It has no prompt,
so a fragment that omits it loses it silently: the driver is present, the
topology asks for a codec on the HDA link, and the link is absent. The fragment
sets it explicitly (`:667`).

`MFD_INTEL_LPSS` is a dependency of two unrelated subsystems. It arrived with
the touchpad work (it exposes the I2C touchpad) and is also required by the
SOF SoundWire machine driver (`:679`). Disabling it removes both the touchpad
and SoundWire audio.

Both CS35L41 and CS35L56 are enabled, with both bus variants of each (I2C and
SPI), because which bus a laptop uses cannot be known in advance; for the same
reason all 189 SOF topologies are shipped. CS35L41 needs EFI (it reads its
calibration from an EFI variable), both need ACPI and `SND_SOC`, and the bus
variants need `I2C` or `SPI_MASTER`.

Two symbols are required in practice: `CONFIG_SERIAL_MULTI_INSTANTIATE` (the
amplifier driver opens a second serial port, which never opens without it) and
`CONFIG_SPI_PXA2XX` (the Intel LPSS SSP driver, exposed by `MFD_INTEL_LPSS`).
`SPI_PXA2XX_PCI` follows automatically from `PCI && COMMON_CLK`, both enabled.

The only component that writes to the mixer is `aopc_audio_setup`, run in
`vendor_shell` at `sys.boot_completed` (`init.aopc.rc`). Its output goes to a
file, not stdout, so "the mixer was not set" and "the log is empty" look the
same.

## Touchpad and pointing hardware

```
config/aopc.fragment:324   CONFIG_HID_MULTITOUCH=y
config/aopc.fragment:328   CONFIG_MOUSE_PS2_ELANTECH=y
config/aopc.fragment:329   CONFIG_MOUSE_PS2_ELANTECH_SMBUS=y
config/aopc.fragment:330   CONFIG_MOUSE_ELAN_I2C=y
config/aopc.fragment:452   CONFIG_I2C_HID_CORE=y
config/aopc.fragment:453   CONFIG_I2C_HID_ACPI=y
config/aopc.fragment:455   CONFIG_MOUSE_PS2=y
```

`CONFIG_I2C_HID` does not exist in 7.x; the symbols are `I2C_HID_CORE` +
`I2C_HID_ACPI`. A fragment that still sets `CONFIG_I2C_HID=y` configures a
symbol that does not exist, and modern laptop touchpads do not enumerate. The
fragment notes this twice (`:447`, `:785`).

Three generations of touchpad support are present: the PS/2 Elantech path
(`:328`, `:329`), the Elan over I2C path (`:330`, `:331`) and the generic HID
path (`:452`). The SYNA311A and SYNA3115 in the measured laptops are HID
devices; the Elan entries cover older hardware.

Touchscreen drivers are also included: `HID_ELAN`, `TOUCHSCREEN_ELAN`,
`TOUCHSCREEN_GOODIX`, `TOUCHSCREEN_ILITEK`, `TOUCHSCREEN_USB_COMPOSITE`,
`HID_MICROSOFT`, `SERIO_RAW`. A touchscreen and a touchpad are separate hardware
on the same machine, and AOPC should not need to know which is present.

Intel Touch Host Controller (THC) touchscreens are built in too:
`CONFIG_INTEL_THC_HID=y` and `CONFIG_INTEL_QUICKI2C=y`. The Lunar Lake Yoga 9
83LC touchscreen is THC I2C port 1 (`8086:A848`, handled by `intel-quicki2c`);
without the `INTEL_THC_HID` gate the controller has no driver and no touchscreen
input device appears. The 83LC panel is a Wacom HID device (`056A:53E6`);
`CONFIG_HID_WACOM=y` makes the wacom driver claim it and mark the finger input
`INPUT_PROP_DIRECT`, which Android requires to classify it as a touchscreen
instead of a pointer. Lenovo Yoga tablet mode is `CONFIG_LENOVO_YMC=y` alongside
`IDEAPAD_LAPTOP`, which reports the WMI tablet-mode switch as `SW_TABLET_MODE`.

`device.mk` also copies `android.hardware.screen.portrait.xml` and
`android.hardware.screen.landscape.xml`; `RotationPolicy.isRotationSupported()`
requires both before the Rotate tile is available. The sensors HAL applies the
`60-sensor.hwdb` `ACCEL_MOUNT_MATRIX` (shipped in
`/vendor/etc/sensors/hwdb.d/`) and falls back to the kernel `in_mount_matrix`
attributes, so a machine's accelerometer/gyroscope/magnetometer are rotated to
the display frame before fusion; the ISH loader and the Lunar Lake firmware
naming are described in `docs/49-sensors.md`.

## Graphics: GL and Vulkan driver selection

AOPC ships one Mesa build for every machine. The loader selects the driver from
the hardware's own identity: PCI ID for the Gallium driver, kernel driver name
for the Vulkan one. No per-board setting is involved, which is what makes one
image work across x86 machines.

| GPU | GL driver | Vulkan driver | GLES path | Vulkan |
|---|---|---|---|---|
| Intel Gen8+ (Broadwell and newer) | `iris` | `ANV` | native | yes |
| Intel Gen3–7 (Sandy Bridge through Haswell) | `crocus` | none | native | no |
| AMD GCN+ (Radeon HD 7000 and newer) | `radeonsi` | `RADV` (no LLVM needed) | native | yes |
| AMD pre-GCN (Radeon HD 5000/6000) | `r600` | none (RADV is GCN and newer) | native | no |
| NVIDIA Fermi through Pascal | `nouveau` | none (NVK needs Turing+) | native | no |
| NVIDIA Turing and newer | `nouveau` | `NVK` | `zink` | yes |
| virtio-gpu (QEMU) | `virgl` | none | native | no |
| no driver | `softpipe` | none | software | no |

On the kernel side, `i915` binds Intel Gen8–12 (Tiger Lake through Meteor
Lake/Arrow Lake); `xe` binds Xe/Xe2/Xe3 (Lunar Lake, Battlemage, Panther Lake,
Wildcat Lake, Nova Lake) and force-probes the Xe-only pre-release IDs ATS-M,
Crescent Island and Nova Lake-P. Both Intel drivers build display support
in-tree (patch `0033`). `amdgpu` covers GCN and newer (with `SI`/`CIK` enabled
for older GCN parts), and `radeon` covers pre-GCN.

Firmware comes from `gpufw.img`: full compressed `i915`, `xe`, `amdgpu`,
`radeon` and `nvidia` trees in the second initrd, packed from the build
machine's `/lib/firmware` (not pinned by this repository; `tools/mkdisk.sh`
warns if the Xe force-probe blobs are missing). The 30 pinned measured blobs
are checked by `tools/fetch-firmware.sh`; the 21 measured GPU/NIC blobs are
also in `CONFIG_EXTRA_FIRMWARE`.

Two rows in the table are gaps:

- AMD now has a Vulkan driver at no extra cost. RADV is Mesa's AMD Vulkan
  driver and used to require LLVM, which made it impractical: a guest LLVM would
  add a second LLVM in the vendor partition, a versioned SONAME
  (`libLLVM.so.22`) that Android's linker resolves by file name, and about two
  hours of build time. Mesa 26 removes that requirement. RADV compiles AMD
  shaders with Mesa's own ACO compiler (`src/amd/compiler/`, with gfx9, gfx10,
  gfx11 and gfx12 paths), so no LLVM is needed; `radv_shader.c` selects ACO
  whenever `AMD_LLVM_AVAILABLE` is undefined. RADV is x86_64 only, like the
  driver itself: Mesa's default Vulkan list for a 32-bit x86 target does not
  include `amd`.
- Old Intel and old NVIDIA have no Vulkan. ANV needs Gen8, NVK needs Turing,
  and there is no software Vulkan fallback: `vulkan.pastel` (SwiftShader) is
  deliberately not installed because a software Vulkan HAL makes every app
  probing Vulkan succeed and then render in software. AOPC removed it for that
  reason (see `device.mk`).

NVIDIA's GL path is zink by upstream requirement. On Turing and newer,
nouveau's own GL driver raises GSP engine exceptions during ordinary drawing
and `eglCreateContext` starts returning `EGL_BAD_ALLOC`; upstream Mesa's loader
therefore selects zink for those cards itself (`src/loader/pci_id_driver_map.h`,
`nouveau_zink_predicate`). On NVIDIA hardware the GLES path is zink over NVK
regardless.

### Boot modes

| GRUB entry | Vulkan HAL | GLES path | Use |
|---|---|---|---|
| `AOPC (Default Vulkan)` | ANV / NVK / RADV | the card's own driver | default: Vulkan games run, GLES games run fast |
| `AOPC (OpenGL)` | none | the card's own driver | GLES only, no Vulkan |
| `AOPC (AMD/Nvidia GPU)` | follows the render GPU | the card's own driver on AMD, zink on NVIDIA | render offload onto the discrete AMD or NVIDIA card |

The measured difference is the cost of zink: on the live Intel machine, the
card's own driver beat zink-over-ANV by 25–35% on vertex-bound work and by
about 2% on fill-bound work (the review note is local-only and gitignored).
That is why the default entry uses the card's own driver rather than zink, and
why zink remains only on NVIDIA, where upstream's loader requires it.

`crocus` and `r600` were in Mesa's tree but not in the build; they are now
built (neither needs LLVM, and the loader selects them by PCI ID). No Gen3–7 or
pre-GCN machine has been run on them, so this is a claim about the build, not
about a Haswell laptop.

## Diagnosing a missing component

Work from cheap to expensive:

1. Is the driver bound? Run `dmesg | grep -i <driver>`: look for `eth0` for
   networking, `iwlwifi`/`rtw89`/`mt7921e` for wireless, `snd_soc_sof` or
   `snd_hda_intel` for audio, or the HID name for the touchpad. A line binding
   the hardware means the kernel is fine and the problem is above it: framework
   feature declaration, mixer or policy.
2. Is the symbol in the fragment? `./build.sh kernel-config` prints the config
   the tree actually has, and `./build.sh kernel` writes the fragment into it.
   A driver that is not `=y` is not present.
3. Is the firmware there? Check the GPU blobs, WiFi ucode and SOF pair.
   `tools/fetch-firmware.sh` and `tools/fetch-sof-firmware.sh` both have
   `--check` mode to report stale files without downloading anything.
4. Is the framework declaration there? The WiFi and Ethernet feature XMLs must
   be in the vendor partition. A missing one is not a missing feature; the
   framework throws during startup.
5. Only then inspect AOPC's own code: the control daemon, policy and identity.

Two traps are not on that list:

- `CONFIG_SERIAL_8250` is deliberately not set (`:632`). AOPC has no serial
  console; the on-metal alternative is `netconsole`, which needs
  `6666@<ip>/eth0` on the kernel command line and a machine whose network comes
  up early.
- adb runs over TCP on guest port 33445. The address changes, so use
  `tools/adbx.sh` (which discovers it) instead of a hard-coded address. See
  [Collecting logs](42-collecting-device-logs.md) for recovery when adb
  does not answer.

## `ro.hardware` comes from the kernel command line

The kernel config is not the only thing that decides whether a machine works.
`ro.hardware` comes from the kernel command line, not from a property and not
from the build: `tools/mkdisk.sh` writes it into the GRUB entry. It is one of
the five build-owned values kept in the identity table rather than the image
(`AGENTS.md`, "The identity").
