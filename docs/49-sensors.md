# The sensors HAL

Status: built and measured on AOPC. The source offers 19 sensors matching a
Samsung tablet; the reference-PC measurements and the 2026-12-31 83LC report
are in [Verification](#verification). The 83LC report confirmed its ISH
firmware loads but still saw the modelled accelerometer, which exposed an
ISH client-driver registration race fixed by kernel patch `0036` (not yet
built or re-measured).

## What it is

AOPC's `android.hardware.sensors` HAL: an AIDL service, version 3, in
`android_17/device/aopc/aopc/sensors/`.

| File | Contents |
|---|---|
| `aopc_sensors.cpp` | Service: sensor list, sampling thread, fast message queue |
| `sensor_source.{h,cpp}` | Raw value source: kernel IIO devices, or the model; applies the mount matrix |
| `60-sensor.hwdb` | systemd sensor database, installed to `/vendor/etc/sensors/hwdb.d/` |
| `sensor_fusion.{h,cpp}` | Derived sensors: gravity, rotation vectors, orientation, triggers |
| `Android.bp` | Packaging: `/vendor/bin/hw/aopc_sensors`, init rc, VINTF fragment |
| `aopc_sensors.rc` | init service |
| `aopc_sensors.xml` | VINTF fragment (`ISensors/default`, version 3) |

## Why it exists

Two reasons:

The framework requires the HAL. Its compatibility matrix carries
`android.hardware.sensors`, `ISensors/default`, versions 2–3:

```
hardware/interfaces/compatibility_matrices/compatibility_matrix.202604.xml
    <hal format="aidl">
        <name>android.hardware.sensors</name>
        <version>2-3</version>
        <interface><name>ISensors</name><instance>default</instance></interface>
    </hal>
```

AOPC previously had no service and `dumpsys sensorservice` showed no sensors.
The framework does not crash: `AidlSensorHalWrapper` calls
`AServiceManager_isDeclared()` first and proceeds without a HAL, so the gap is
silent.

AOPC's identity is a tablet. The spoofed model is a Samsung Galaxy Tab S9
Ultra (`SM-X910`), which has an accelerometer, gyroscope, compass and light
sensor. A tablet with no sensors would not match the claimed tablet.

## Why not Celadon's HAL

Celadon's [Enabling Sensors in Celadon](https://projectceladon.github.io/celadon-documentation/tutorials/enabling-sensors-in-celadon.html)
describes a mediation HAL: `vendor/intel/hardware/interfaces/sensors/2.0`,
reading the PC's IIO devices through `libiio` over a network backend, with the
`iiod` daemon on the other side.

That design suits Celadon because Celadon runs Android as a guest on another
operating system: sensors live in the outer kernel, the guest cannot touch
them, and a daemon bridges them over the network.

AOPC runs Android natively on the same kernel that drives the hardware. There
is no intermediate OS and nothing to bridge, so the HAL reads
`/sys/bus/iio/devices/` directly. No libiio, no iiod and no new upstream
dependency.

## Sensor list

The HAL offers 19 sensors matching a Samsung tablet: the same names, makers,
versions, rates and modes. The list is from a Galaxy Tab S8 Ultra (`SM-X800`,
`gts8pwifi`, stock Android 15) via `adb shell dumpsys sensorservice`; AOPC
claims to be a Galaxy Tab S9 Ultra (`SM-X910`), which has the same three motion
chips.

A different sensor list would be the one part of AOPC that did not match the
claimed device. The list previously came from a Xiaomi tablet (`bmi26x`,
`qmc630x`, `tcs3701`, `XiaoMi(V2.14)`), which disagreed with the rest of the
identity; it has been replaced.

| # | Name | Vendor | Type | Mode | Rate |
|---|---|---|---|---|---|
| 1 | `lsm6dso LSM6DSO Accelerometer` | STMicro | accelerometer | continuous | 1–415.97 Hz |
| 2 | `ak0991x AK09918 Magnetometer` | akm | magnetic field | continuous | 1–100 Hz |
| 3 | `lsm6dso LSM6DSO Gyroscope` | STMicro | gyroscope | continuous | 1–415.97 Hz |
| 4 | `STK31610 Light Ambient Light Sensor` | SENSORTEK | light | on-change | - |
| 5 | `lsm6dso LSM6DSO Accelerometer-Uncalibrated` | STMicro | accel. uncal. | continuous | 1–415.97 Hz |
| 6 | `lsm6dso LSM6DSO Gyroscope-Uncalibrated` | STMicro | gyro. uncal. | continuous | 1–415.97 Hz |
| 7 | `ak0991x AK09918 Magnetometer-Uncalibrated` | akm | mag. uncal. | continuous | 1–100 Hz |
| 8 | `gravity` | QTI | gravity | continuous | 5–200 Hz |
| 9 | `gravity linear_acceleration` | QTI | linear accel. | continuous | 5–200 Hz |
| 10 | `Rotation Vector` | QTI | rotation vector | continuous | 5–200 Hz |
| 11 | `Game Rotation Vector` | QTI | game rot. vector | continuous | 5–200 Hz |
| 12 | `Orientation Sensor` | Samsung Electronics | orientation | continuous | max 200 Hz |
| 13 | `smd` | Samsung | significant motion | one-shot | - |
| 14 | `step_detector` | Samsung | step detector | special | - |
| 15 | `step_counter` | Samsung | step counter | on-change | - |
| 16 | `Tilt Detector` | Samsung | tilt detector | special | - |
| 17 | `Pick Up Gesture` | Samsung | pick-up gesture | one-shot | - |
| 18 | `auto_rotation Screen Orientation Sensor` | Samsung | device orientation | on-change | - |
| 19 | `Persistent Motion Detector motion_detect` | QTI | motion detect | one-shot | - |

The versions are also the tablet's: 15933 for the ST pair, 146988 for the AKM
magnetometer, 256 for the light sensor, 3088 for the screen orientation sensor
and 1 for the rest. The step detector and step counter require
`android.permission.ACTIVITY_RECOGNITION`, matching the tablet. Rates come from
the tablet's min/max rates: advertised `minDelayUs` is 1 000 000 ÷ maxRate and
`maxDelayUs` is 1 000 000 ÷ minRate.

The light sensor matches the claimed S9 Ultra: a Sensortek STK31610, where the
S8 carries a Vishay VEML3328. The S9 part has no mainline driver, so AOPC reads
the light from the PC's ACPI sensor (see "Kernel side").

Three things are deliberately omitted:

- Samsung vendor sensors: auto brightness, light colour temperature, grip
  sensors, sensor hub and interrupt gyro. These are `com.samsung.sensor.*`
  types, and the HAL answers with the standard set.
- The wake-up flag on triggers: the real tablet's `smd`, `Tilt Detector` and
  `Pick Up Gesture` are wake-up sensors, and AOPC's kernel has no
  `CONFIG_ANDROID_WAKELOCK`. A sensor that claims to wake the system and cannot
  is worse than one that does not exist.
- The proximity sensor, geomagnetic rotation vector and stationary detector:
  the claimed tablet has none of them, so AOPC does not declare them, and
  `android.hardware.sensor.proximity.xml` is no longer among AOPC's features.

## Where values come from

Three raw motion sensors are read from the kernel's IIO subsystem when the PC
has the sensor and the kernel has the driver, and from the model otherwise. The
light sensor is read the same way. Each sensor is decided on its own: a real
accelerometer, gyroscope or magnetometer is used when its IIO device exists,
and the model answers only for the kinds the PC does not have. When a real
device does exist, the model's values for that kind are never used.

Real vector readings are rotated into the display's coordinates before they
reach the fusion and the framework. `sensor_source.cpp` looks the sensor up in
the systemd-format `60-sensor.hwdb` installed at
`/vendor/etc/sensors/hwdb.d/60-sensor.hwdb` (and the legacy
`/vendor/etc/hwdb.d/60-sensor.hwdb`), matching both the sensor parent's
`modalias` and `/sys/class/dmi/id/modalias` (`sensor:<label>:modalias:...` and
`sensor:modalias:...`). The kernel's own mount-matrix attributes are
`in_accel_mount_matrix`, `in_anglvel_mount_matrix` and `in_magn_mount_matrix`
(plus `in_mount_matrix` / `mount_matrix`). The accelerometer prefers the hwdb
`ACCEL_MOUNT_MATRIX` and falls back to its kernel matrix; the gyroscope and
magnetometer prefer their own kernel matrix and use `ACCEL_MOUNT_MATRIX` only
as a fallback, so all three stay in one frame when a machine has no separate
entry for the others. If no entry or kernel matrix matches, the identity is
used.

The shipped hwdb is systemd's `60-sensor.hwdb` (GPL-2.0/LGPL-2.1, see systemd);
the Yoga 9 83LC has no entry in it yet, so its rotation needs a measured entry
or the kernel's matrix rather than a guess.

Android's rotation policy only uses the accelerometer. The SettingsProvider
overlay sets `def_accelerometer_rotation=true` (AOSP's phone default is
`false`), and `aopc_seed.sh` migrates a database created with the old default
once. A real accelerometer is still required: the model sways only about 1°
around portrait and never reaches landscape.

| Sensor | Model value | Real source |
|---|---|---|
| Accelerometer | The weight, tilted with the tablet | `in_accel_{x,y,z}_raw` |
| Gyroscope | The rate the tablet is turning at | `in_anglvel_{x,y,z}_raw` |
| Magnetic field | `(0, 25.0, −43.3)` µT, north and down | `in_magn_{x,y,z}_raw` |
| Light | 250 lux | `in_illuminance_raw` |

`sensor_fusion.cpp` derives the rest:

- Gravity is the accelerometer low-pass filtered with a 0.1 s time constant,
  quick enough to show a step and slow enough not to wobble with every sample.
- Linear acceleration is the accelerometer minus gravity.
- Tilt (pitch and roll) comes from gravity; heading comes from the gyroscope,
  pulled slowly toward the magnetometer's heading.
- The two rotation vectors are the attitude as quaternions. The rotation vector
  has the gyroscope's heading corrected by the magnetometer; the game rotation
  vector uses the gyroscope's heading alone. The geomagnetic rotation vector is
  gone with the Xiaomi list.
- Orientation is heading, pitch and roll in the framework's conventions.

The conventions are the framework's: the quaternion carries the scalar part
last (x, y, z, w), the rotation vector's fifth number is heading accuracy in
radians, and the PC-side test checks the attitude against the framework's
`getRotationMatrix` and `getOrientation`.

## Model: a tablet held in a hand

Where the PC has no sensor, `sensor_source.cpp` supplies values for a tablet
held in a hand. A held tablet is never still; a model returning the same number
forever would make every motion-aware app see a tablet that never moves.

- Sway: the tablet's face tilts 0.5–1.4° on three axes with three periods
  (5.1 s, 7.3 s, 11.7 s) so they never align again. The accelerometer reads
  weight tilted with the face: about 9.8 m/s² on Z and a couple of tenths on X
  and Y.
- Gyroscope: the rate of that tilt, a few hundredths of a radian per second,
  at most about 0.05 rad/s (≈3 °/s), matching hand tremor. It is not zero.
- Hand bob: about 0.14 m/s² of linear acceleration, reported by the linear
  acceleration sensor.
- Grip shift: every 67 seconds the hand shifts its grip. The wrist turns the
  tablet 0.7° in a 1.5 s movement (≈0.05 rad/s) and lifts it: weight drops by
  2.6 m/s² for about a third of a second.
- Magnetometer: a plausible local field of 50 µT at −60° inclination, north
  and down, turning with the tablet.
- Light sensor: 250 lux for a lit room, used only when the PC has no light
  sensor. The reference PC has a real ACPI light sensor.

The model also jitters like a real sensor: about 0.05 m/s² on the
accelerometer, 0.008 rad/s on the gyroscope, 0.2 µT on the magnetometer and
3 lux on the light. The jitter is measured from the reference phone: lying flat
on a desk it reads `-0.04, 0.51, 9.78` and then `-0.01, 0.56, 9.79`.

Triggers:

- Motion detector fires when the hand shifts grip and not otherwise (threshold
  0.5 m/s²).
- Pick-up gesture fires when the tablet is lifted and set down: weight drops
  below 8 m/s² and returns. It is counted rather than latched because the
  gesture happens between two samples.
- Significant motion stays quiet: it requires a deliberate 2 m/s² shake, and a
  held tablet does not get one.
- Tilt detector stays quiet: the tablet is held nearly flat.
- Step counter counts no steps: nobody is walking.
- Device orientation reports portrait.

Consequences:

- The tablet is not being moved by anything. The model's motion is a small
  fiction of a hand: a game that shakes the tablet will move it a little.
- Anti-cheat can see that values are modelled. ACE calls
  `getSensorList(TYPE_ALL)` and has `sensor_detect` and `fake_token_sensor`
  paths (`docs/codm/data/ace-strings.tsv`, `ace-function-summary.tsv`). What
  ACE makes of it has not been measured.
- Names and makers match the claimed tablet rather than a Xiaomi tablet.
- Reported accuracy is `ACCURACY_MEDIUM`, never `ACCURACY_HIGH`, because
  nothing in AOPC calibrates the sensors.

## Kernel side

`config/aopc.fragment` enables:

```
CONFIG_IIO=y
CONFIG_IIO_BUFFER=y
CONFIG_IIO_TRIGGER=y
CONFIG_HID_SENSOR_HUB=y
CONFIG_HID_SENSOR_IIO_COMMON=y
CONFIG_HID_SENSOR_IIO_TRIGGER=y
CONFIG_HID_SENSOR_ACCEL_3D=y
CONFIG_HID_SENSOR_GYRO_3D=y
CONFIG_HID_SENSOR_MAGNETOMETER_3D=y
CONFIG_HID_SENSOR_ALS=y
CONFIG_INTEL_ISH_HID=y
CONFIG_ACPI_ALS=y
CONFIG_IIO_ST_LSM6DSX=y
CONFIG_AK8975=y
```

The HID sensor framework covers laptop sensor hubs (Intel ISH and HID sensor
hubs over I2C or USB). `ACPI_ALS` covers ACPI ambient light sensors; its driver
evaluates the ACPI method on every read, so the HAL can poll it over sysfs.

The last two symbols are the claimed tablet's own chips: an ST LSM6DSO
(accelerometer and gyroscope) and an AKM AK09918 (magnetometer). Their drivers
are built so the kernel matches the claimed tablet; a PC with either chip is
read through the same channels the HAL uses. The S9 Ultra's ambient light
sensor (Sensortek STK31610) has no mainline driver, so light comes from the
ACPI sensor while the HAL still names the sensor after the S9 part.

On the first machine where this was investigated, `/sys/bus/iio/devices` was
empty and the ten `ACPI0007` devices published by firmware were not ambient
light sensors (ALS is `ACPI0008`). That observation was generalised incorrectly
to the reference PC.

On the reference PC the ACPI ALS works. With the 2026-12-19 kernel
(`CONFIG_ACPI_ALS=y`), the PC publishes an ambient light sensor: the HAL logs
`the light has an IIO device (als)` and the framework reports the real
illuminance, about 1765 lux, rather than the model's 250. The other three raw
motion sensors have no IIO device and remain modelled.

A PC puts IIO devices under the PCI bus, so their sysfs nodes carry the PCI
subtree label (`sysfs_pci`), not plain `sysfs`. AOPC's vendor policy grants the
HAL that subtree, similar to how the tree's `private/hal_usb.te` grants the USB
HAL `sysfs_usb`.

## Reading values

The HAL polls sysfs attributes: `<channel>_raw` for the value, `<channel>_scale`
for the scale, and `name` for the log. A driver implementing polled reads
(the ACPI ALS and most I2C sensors) answers.

HID sensor drivers answer too: `read_raw()` handles `IIO_CHAN_INFO_RAW` by
issuing a synchronous HID request (`sensor_hub_input_attr_get_raw_value(...,
SENSOR_HUB_SYNC, ...)`), so the same sysfs path works once the sensor hub is
running. Intel ISH is built in (`CONFIG_INTEL_ISH_HID=y`) and the Lunar Lake
images (`intel/ish/ish_lnlm*`, generic plus the vendor/name/sku variants) ship
in `gpufw.img` (`tools/mkdisk.sh`) because ISH probes before `/vendor` is
mounted. The loader tries vendor-specific names first and falls back to
`ish_lnlm.bin`; the Yoga 9 83LC matches
`intel/ish/ish_lnlm_53c4ffad_81ef44b8.bin`, which is not in linux-firmware yet
(see "ISH firmware on Intel Lunar Lake").

The model sits behind the IIO source only for a kind the PC does not have: if
a sensor device exists but its read fails, the source repeats its last real
sample (zero before the first answer) and never invents model values for it. If
the driver begins answering, the real samples resume automatically. The model
is used only when no device of that kind exists at all.

IIO devices are looked up again every five seconds, so a sensor hub plugged in
after startup is picked up. This is a directory listing of a small directory,
with negligible cost.

## Verification

PC-side checks without Android:

- `tools/host-tests/sensors-model-test.sh` tests classification, model,
  fallback, scaling, re-lookup, mount-matrix parsing/rotation (hwdb and kernel
  attributes), label-prefixed and adjacent hwdb records, silent-device last
  value, a real sensor discovered after startup replacing the model, and fusion
  against the framework's own mathematics: for ten poses, the calculated
  attitude is compared with the legacy `getRotationMatrix` matrix for the same
  gravity and magnetic field, and with the quaternions the matrix produces.
  117 checks pass.
- `aopc_sensors.cpp`, `sensor_source.cpp` and `sensor_fusion.cpp` compile clean
  with `-Wall -Wextra -Werror`, using hand-written stubs of the AIDL headers
  because the real ones exist only after a build.
- `./tools/precheck.sh` runs the PC-side test as part of its checks.

Measured on AOPC on 2026-12-20 with the kernel and image of that day:

```
adb shell dumpsys sensorservice     # the sensor list
adb shell ls /sys/bus/iio/devices/   # iio:device0 -- the ALS
adb logcat -d -s aopc_sensors       # "has an IIO device (als)" / "is modelled"
```

- The 2026-12-20 measurement verified the framework list, names, makers and
  rates of the then-current set; the source now defines 19 sensors (the
  Samsung list in this page).
- Values are live: the accelerometer read `-0.04, 0.02, 9.80` (model jitter
  around 9.80665), and light read about 1765 lux from the ACPI ALS.
- The HAL log says which raw sensors are real on the reference PC: the light
  has an IIO device (`als`); the accelerometer, gyroscope and magnetometer are
  modelled.
- The 2026-12-31 83LC report loaded ISH firmware
  (`intel/ish/ish_lnlm_53c4ffad_81ef44b8.bin`, 526,848 bytes, base version
  5.8.0.7720) and still logged `aopc_sensors: the accelerometer is modelled:
  the kernel has no IIO device for it` and `aopc_sensors: initialized, 19
  sensors`. Kernel patch `0036` addresses the registration race; the result
  is not yet measured.

To re-measure after a change:

```
./build.sh kernel            # the IIO config lands in the kernel
./build.sh android           # the HAL lands in the image
./build.sh image             # the disk image
adb shell dumpsys sensorservice     # the list and values
adb shell ls /sys/bus/iio/devices/   # what the kernel found
adb logcat -d -s aopc_sensors       # "is modelled" or "has an IIO device"
```

## Limitations

- The HAL offers 19 sensors; the 2026-12-31 83LC report logged `initialized,
  19 sensors`, and the 2026-12-20 reference-PC measurements verified the list
  and values of the then-current set.
- The values are not identical to the reference phone's. Names, makers, modes
  and rates were copied; on the reference PC three of the four raw sensors are
  modelled (the ACPI light sensor is real). The modelled accelerometer reads
  9.80–9.80665 against the reference phone's 9.78, with 0.05 jitter in both.
  The light is a real value from AOPC's own room, not the reference phone's.
- ACE's verdict is not known to be unchanged. Adding 19 sensors to a system
  that had none changes what anti-cheat reads; rounds need to be re-run
  (`docs/codm/README.md`).
- A real HID IIO sensor on another laptop is untested for useful data. The
  polled path has been tested with the ACPI ALS; the HID sensor path still
  needs the buffered reader.

## Traps

- The framework drops its own virtual sensors when the HAL offers the same type
  (`SensorService.cpp`: `virtualSensorsNeeds &= ~(1 << list[i].type)`). That is
  why the HAL computes composites itself: the reference phone's list uses the
  HAL's names, while the framework's own copies would use names like
  `Gravity Sensor | AOSP`.
- Do not also declare the HAL in `manifest.xml`. The service ships its own
  VINTF fragment; a second declaration without a version conflicts and breaks
  the build.
- The FMQ is a memfd, and a memfd carries the SELinux label of the process
  that created it. The framework created this one, so the type is
  `system_server_tmpfs`, not the plain `tmpfs` the camera rule names.
  `allow hal_sensors_default tmpfs:file { read write map };` denies the map:
  `avc: denied { map } ... tcontext=u:object_r:system_server_tmpfs:s0`. The rule
  must name the actual type:
  `allow hal_sensors_default system_server_tmpfs:file { getattr map read write };`.
  That type is public, like the audio HAL's (`private/hal_audio.te`).
- A vendor HAL may read plain sysfs; a core domain may not. The neverallow in
  `coredomain.te` applies to coredomains, and this is a vendor service.
- A PC places IIO devices under the PCI bus, so they carry `sysfs_pci`: the
  path is `/sys/devices/pci0000:00/.../iio:device0`, and the answering
  attribute is `in_illuminance_raw`. The HAL needs that subtree, whose type is
  known to vendor policy.
- The binary needs its exec bit and its own label. A HAL pushed as `644` is a
  service init cannot run; one labelled `vendor_file` instead of
  `hal_sensors_default_exec` cannot be executed by the domain.
- The service must start and must not crash. The framework waits for a declared
  HAL (`AServiceManager_waitForService`), and after 20 failed attempts calls
  `LOG_ALWAYS_FATAL_IF` (`AidlSensorHalWrapper.cpp:127`), which kills
  `system_server` and prevents boot. A declared but absent HAL is worse than an
  undeclared one, which is skipped.
- A sampling period of zero spins the loop. Every requested period is clamped
  to what the sensor claims and never below the framework's fastest rate.

## ISH firmware on Intel Lunar Lake

The built-in ISH loader (`drivers/hid/intel-ish-hid/ishtp/loader.c`) asks for a
DMI-CRC-qualified filename first (`intel/ish/ish_lnlm_<vendor>_<family>_<name>_<sku>.bin`
and shorter variants), then `ish_lnlm_<vendor>.bin`, and finally the generic
`ish_lnlm.bin`. For the Yoga 9 2-in-1 14ILL10 (83LC) the loader requests
`intel/ish/ish_lnlm_53c4ffad_81ef44b8.bin`. `tools/mkdisk.sh` packs every
`intel/ish/ish_lnlm*` file from the build host's `/lib/firmware` into
`gpufw.img` (dereferencing symlinks, so the `LENOVO/ish`, `HP/ish` and
`dell/ish` targets travel under their requested names). `gpufw.img` is a
generated cpio archive, not a fixed-size image: the 2026-12-31 build was about
356 MiB and the 1 GiB ESP had about 619 MiB free, so the 526,848-byte blob
fits without enlarging anything.

The pinned linux-firmware has no 83LC-specific ISH blob; the generic
`ish_lnlm.bin` is version 5.8.0.7716, and an 83LC report says that image fails
to load (`cmd 2 failed 10`). The Windows driver for the 83LC extracts
`ishS_SI_5.8.0.7727.bin` and `ishS_MEU_aligned.bin` (not redistributable). A
2026-12-31 test boot with a separate initramfs containing the 526,848-byte
Lenovo image confirmed the kernel loaded it:

```
ISH loader: load firmware: intel/ish/ish_lnlm_53c4ffad_81ef44b8.bin
ISH loader: firmware loaded. size:526848
ISH loader: FW base version: 5.8.0.7720
ISH loader: FW project version: 1.0.6.12644
```

The same report still showed `the accelerometer is modelled: the kernel has no
IIO device for it` and `initialized, 19 sensors`. The built-in ISH client
registration race was the cause: `ishtp_cl_driver_register()` returned
`-ENODEV` until firmware enumeration had added a client device, but the
built-in `ish_hid_init()` runs at `late_initcall` before the asynchronous
firmware load finishes, and nothing retried. Kernel patch `0036` removes the
gate and registers the ISHTP bus at `subsys_initcall`, so the client driver
registers before devices exist and binds when enumeration registers them.
That fix has not yet been built or re-measured on the 83LC.

To try a local drop-in, copy the extracted image to the build host as
`/lib/firmware/intel/ish/ish_lnlm_53c4ffad_81ef44b8.bin` (or `.xz`), then
rebuild the image with `./build.sh image`; the loader will pick it before the
generic fallback.
