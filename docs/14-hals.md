# HAL long tail

Everything outside graphics and boot. Each item is small, but together they are
the largest remaining area. Copy from `device/google/cuttlefish/shared/` when
possible; it is the most complete AIDL-HAL device in the tree.

## Priority order

| Order | HAL | Difficulty | Notes |
|---|---|---|---|
| 1 | SELinux vendor policy | High, tedious | Blocks everything; ongoing |
| 2 | Input | Low | evdev works out of the box |
| 3 | Audio | High | No generic ALSA AIDL HAL in the tree |
| 4 | Power and health | Medium | sysfs-backed, depends on real hardware |
| 5 | WiFi | Medium | wpa_supplicant works; plumbing needed |
| 6 | Bluetooth | Medium | Floss over btusb HCI |
| 7 | Camera | Medium | UVC through the external camera HAL |
| 8 | Sensors, vibrator, NFC | Low | Sensors are done in AOPC; vibrator and NFC are omitted |

## SELinux

`BOARD_VENDOR_SEPOLICY_DIRS += device/aopc/aopc/sepolicy`

Start from `device/google/cuttlefish/shared/sepolicy/` and prune it. It is the
largest single head start Cuttlefish provides.

```bash
# boot permissive, collect denials
adb shell dmesg | grep avc: > denials.txt
# generate candidate rules
audit2allow -i denials.txt
```

Do not blanket-allow. Each denial points to a missing label or a genuinely wrong
access.

Flip to enforcing early on a throwaway branch to size the remaining work.
Discovering the true scope at the end is the usual failure mode. SwiftShader
specifically needs `PRODUCT_REQUIRES_INSECURE_EXECMEM_FOR_SWIFTSHADER` and the
matching policy from
`device/google/cuttlefish/shared/swiftshader/sepolicy/`.

AOPC currently boots permissive through `androidboot.selinux=permissive`.

## Input

Android's `EventHub` reads evdev directly. With `CONFIG_INPUT_EVDEV`,
`CONFIG_HID_GENERIC`, `CONFIG_USB_HID`, and `CONFIG_I2C_HID` set, USB and
built-in keyboards, mice, and touchpads work without a HAL.

AOPC supplies keylayout and IDC files:

```text
device/aopc/aopc/
├── keylayout/
│   ├── Generic.kl
│   └── AT_Translated_Set_2_keyboard.kl
└── idc/
    └── Synaptics_Touchpad.idc
```

```make
PRODUCT_COPY_FILES += \
    device/aopc/aopc/keylayout/Generic.kl:$(TARGET_COPY_OUT_VENDOR)/usr/keylayout/Generic.kl
```

Laptop touchpads usually need an `.idc` for gestures and pointer scaling. Use
Android-x86 or ChromeOS as references. Special keys such as lid switch,
brightness, volume, and airplane mode are mapped through `.kl` files and need
iteration.

## Audio

There is no ready-made generic ALSA AIDL audio HAL in AOSP 17. Available
pieces:

- `hardware/libhardware/modules/audio/` - legacy stub HAL (`audio_hw.c`)
- `hardware/libhardware/modules/usbaudio/` - USB audio
- `external/tinyalsa/` - the ALSA library Android uses
- `hardware/interfaces/audio/` - AIDL interface definitions

Cuttlefish's audio HAL is virtio-snd based and does not transplant.

The work is an AIDL audio HAL over tinyalsa targeting `snd_hda_intel`, which
covers essentially all Intel and AMD PC audio. It needs card and device
enumeration, jack detection through `/dev/input/event*`, HDMI audio routing,
and per-machine mixer paths. Codecs differ widely across laptops. Build
`alsa_ctl` and `alsa_amixer` for debugging on AOPC. Expect this section to
take more time than it appears to need.

## Power, battery, thermal

Android's health AIDL HAL has a generic sysfs implementation that reads
`/sys/class/power_supply/`, where ACPI battery drivers publish. Most of this
works.

```make
PRODUCT_PACKAGES += android.hardware.health-service.example
```

Needed pieces:

- Battery and AC: `CONFIG_ACPI_BATTERY`, `CONFIG_ACPI_AC`; verify
  `/sys/class/power_supply/BAT0/`.
- Lid switch: evdev `SW_LID`, wired in `init.aopc.rc`.
- Suspend: `CONFIG_SUSPEND`, `CONFIG_PM_WAKELOCKS`. `SystemSuspend` writes
  `/sys/power/state`; s2idle versus S3 differs by machine.
- Thermal: an AIDL thermal HAL over `/sys/class/thermal/`; stub it initially.
- CPU frequency: `schedutil` and Android's power HAL hints.

Suspend/resume on real hardware can take weeks and cannot be validated in a VM.
Schedule it as bare-metal work.

## WiFi

The standard Android WiFi stack works over mac80211:

```text
wpa_supplicant -> nl80211 -> mac80211 -> iwlwifi / ath / rtw
```

```make
PRODUCT_PACKAGES += \
    android.hardware.wifi-service \
    wpa_supplicant \
    hostapd

BOARD_WLAN_DEVICE := generic
WPA_SUPPLICANT_VERSION := VER_0_8_X
```

Needed pieces:

- Kernel driver for the chip (`iwlwifi` for Intel, `ath10k` or `ath11k` for
  Qualcomm, `rtw88` or `rtw89` for Realtek).
- Firmware in `/vendor/firmware/`; most WiFi chips need blobs.
- `wpa_supplicant.conf` and the interface name (`wlan0`).
- `android.hardware.wifi` feature XML in `permissions/`.

Intel WiFi (`iwlwifi`) is the best-documented path and pairs with Intel iGPU
machines.

## Bluetooth

Android's Floss stack talks HCI over `/dev/hci*` through `btusb`.

```make
PRODUCT_PACKAGES += android.hardware.bluetooth-service.default
BOARD_HAVE_BLUETOOTH := true
```

Requires `CONFIG_BT`, `CONFIG_BT_HCIBTUSB`, and firmware. It generally works
once the kernel driver binds, with lower risk than audio or WiFi.

## Camera

Laptop webcams are UVC. The external camera HAL speaks V4L2:

```make
PRODUCT_PACKAGES += android.hardware.camera.provider-service.external
```

Kernel: `CONFIG_USB_VIDEO_CLASS=y`, `CONFIG_MEDIA_SUPPORT=y`.

The external camera HAL handles enumeration and format negotiation with less
capability reporting than a phone ISP: no manual controls and no multi-camera.
That is adequate for video calls.

## Sensors, vibrator, NFC, GNSS

Desktops and most laptops have none of these. Omit them rather than stubbing
them, and remove the matching feature XML from `permissions/` so apps do not
expect them.

Sensors are the exception and are implemented. AOPC has its own
`android.hardware.sensors` HAL in `device/aopc/aopc/sensors/`: the framework
matrix asks every device for it, and AOPC claims the identity of a tablet that
has an accelerometer, gyroscope, compass, light sensor, and proximity sensor.
The HAL reads kernel IIO devices when the PC has them and models them when it
does not. It derives gravity, rotation vectors, orientation, and triggers
itself so the sensor list matches the reference phone's rather than mixing HAL
names with framework names. It exposes 19 sensors with the reference tablet's
names and makers. See [49-sensors](49-sensors.md).

Vibrator and NFC remain omitted: no PC has a vibration motor, and an NFC reader
is a phone feature.

## VINTF and feature declarations

Every HAL is declared in `manifest.xml`, and features in `permissions/`.
Missing entries cause boot failures that look unrelated to the missing HAL.

```bash
# on AOPC: validate the manifest
vintf --check-compat
adb shell dumpsys package features
```

Start from `device/google/cuttlefish/shared/permissions/` and prune it to actual
hardware. Declaring a feature that does not exist is worse than omitting it:
apps call into it and crash.

## SELinux enforcing notes

Denials went from 453 to 378, but the count is less useful than the causes.
Almost none of the original 453 needed new rules; AOPC's own files carried no
label. One mislabel accounted for 136 of them: `mapper.minigbm.so` and
`libgallium_dri.so` are same-process HALs loaded into every GL client, and at
plain `vendor_file` nothing could map or execute them. `vulkan.pastel.so` had
the same problem on the ANGLE path, where SurfaceFlinger could not read it and
EGL failed with "no suitable EGLConfig found, giving up".

Most of the work was not writing `allow` rules. It was discovering where the
design was wrong, because neverallows fail the build, not the boot:

| Attempt | Refused by |
|---|---|
| `shell` entrypointing a `/vendor` script | `neverallow coredomain { file_type -system_file_type }:file entrypoint` |
| moving the helpers to `vendor_shell` | 9 neverallows: vendor domains may not execute system files or touch core properties |
| labelling them on `/system` from device sepolicy | `Vendor's file_contexts must not label files in platform partitions` |
| `/system_ext` plus `shell_exec` | builds |

The same happened with `ro.hardware.egl`. It is a
`system_vendor_config_prop`, and
`neverallow { domain -init -vendor_init } exported_default_prop:property_service set`
admits no script domain. `persist.graphics.egl` is no better, allowing only
init, vendor_init, and gpuservice. An earlier design split detection from
assignment: `aopc_select_egl.sh` published `vendor.pc.gpu`, and
`init.aopc.rc` mapped it to `ro.hardware.egl`. That relay is gone because every
branch resolved to `mesa` and `ro.*` is write-once. `ro.hardware.egl=mesa` is
now a `PRODUCT_VENDOR_PROPERTIES` entry in `device.mk`, which also removed one
SurfaceFlinger abort per boot caused by the late assignment. The script now
publishes only values a build property cannot: `drm.gpu.*`, the Vulkan HAL
name, and the `vendor.aopc.hwc.*` values.

`coredomain.te` states the rule behind much of the remaining work: "Core
domains are not permitted to use kernel interfaces which are not explicitly
labeled." The GPU's PCI uevent, which libdrm needs, could not be granted as
plain `sysfs`; labelling the subtree `sysfs_pci` made it grantable.

### Known-good residue

378 denials remain while the machine boots cleanly: 13/13 in `./build.sh test`,
Mesa/virgl on the PC GPU, no crashes or restart loops. They are left in place
deliberately:

- `system_suspend -> sysfs_pci` (300): reads a wakeup source's name.
  `system_suspend` is a private type so vendor policy cannot name it, and
  system_ext private policy cannot see `sysfs_pci` from vendor policy.
- `system_server -> vendor_default_prop`: a coredomain reading a vendor
  property, restricted by Treble.
- `shell`, `mediaprovider_app`, and `platform_app` oddments: probes that fail
  closed and are retried or ignored.

### Traps

- `user root` in the `shell` domain does not work. Root's DAC bypass is
  `CAP_DAC_OVERRIDE`, and `app_neverallows.te` forbids app domains every
  capability, so helpers restart-looped 33 times in one boot until changed to
  `user shell`.
- `/dev/kmsg` cannot be read from the shell domain regardless of node
  permissions: `kernel.dmesg_restrict` requires `CAP_SYSLOG`. The kernel log is
  on the screen and on hvc0 under QEMU. AOPC has no serial console because the
  8250 driver is not built.
- A denial left in place is a decision, not a default. The gatekeeper HAL's
  `ISharedSecret` instance looked cosmetic and stayed unlabelled; it took down
  `BiometricService`, and with it system_server, on every boot.
