# 49 — The sensors HAL: what the port claims to feel

**Status: built, and measured on the port.**
The kernel of 2026-12-19 and the image of that day are on the port; the
sensor list, the live values and the HAL's own log are in §9. The list is a
**Samsung** tablet's, and the values move the way a tablet in a hand moves.

---

## 1. What it is

The port's own `android.hardware.sensors` HAL: an AIDL service, version 3,
in `android_17/device/aopc/aopc/sensors/`.

| file | what it holds |
|---|---|
| `aopc_sensors.cpp` | the service: the sensor list, the sampling thread, the fast message queue |
| `sensor_source.{h,cpp}` | where a raw value comes from: the kernel's IIO devices, or the model |
| `sensor_fusion.{h,cpp}` | what the port's own sensors are made of: the gravity, the rotation vectors, the orientation, the triggers |
| `Android.bp` | the packaging: `/vendor/bin/hw/aopc_sensors`, its init rc, its VINTF fragment |
| `aopc_sensors.rc` | the init service |
| `aopc_sensors.xml` | the VINTF fragment (`ISensors/default`, version 3) |

## 2. Why it exists

Two reasons, and they are different in kind.

**The framework asks every device for it.** The framework's own compatibility
matrix carries `android.hardware.sensors`, `ISensors/default`, version 2-3,
and it is not optional:

    hardware/interfaces/compatibility_matrices/compatibility_matrix.202604.xml
        <hal format="aidl">
            <name>android.hardware.sensors</name>
            <version>2-3</version>
            <interface><name>ISensors</name><instance>default</instance></interface>
        </hal>

The port had no answer at all: no service, and `dumpsys sensorservice` with
no sensor in it. The framework does not crash — `AidlSensorHalWrapper` asks
`AServiceManager_isDeclared()` first and simply goes without a HAL — so the
gap is silent, which is exactly why it survived so long.

**The port's identity is a tablet.** The spoofed device is a Samsung Galaxy
Tab S9 Ultra (`SM-X910`), and a tablet has an accelerometer, a gyroscope, a
compass and a light sensor. The port's job is to be that tablet, and a
tablet with no sensors is not that tablet.

## 3. Celadon's version, and why this one is not it

The Celadon project's
[Enabling Sensors in Celadon](https://projectceladon.github.io/celadon-documentation/tutorials/enabling-sensors-in-celadon.html)
page describes a **mediation HAL**: `vendor/intel/hardware/interfaces/sensors/2.0`,
reading the host's IIO devices through **libiio** over a network back end,
with the **iiod** daemon running on the host OS.

That shape is right for Celadon and wrong for this port, because Celadon runs
Android as a **guest** on another operating system (Windows or Linux): the
sensors live in the host's kernel and the guest cannot touch them, so a daemon
on the host side has to serve them over the network.

This port runs **Android natively on the same kernel** that drives the
hardware. There is no host OS in between, so there is nothing for a daemon to
bridge: the HAL reads `/sys/bus/iio/devices/` itself. No libiio, no iiod, no
new upstream dependency in the tree.

## 4. The sensors: a Samsung tablet's list

The HAL offers **nineteen** sensors, and they are a **Samsung tablet's**
list — the same names, the same makers, the same versions, the same rates,
the same modes. The list is a real Galaxy Tab S8 Ultra's (`SM-X800`,
`gts8pwifi`, stock Android 15), read out of its own
`adb shell dumpsys sensorservice`; the port claims to be a Galaxy Tab **S9**
Ultra (`SM-X910`), which carries the same three motion chips.

The reason is the same one as everywhere else in the port: a sensor list that
said anything else would be the one part of the port that did not look like
the device it claims to be. **The port's list used to be a Xiaomi's**
(`bmi26x`, `qmc630x`, `tcs3701`, `XiaoMi(V2.14)`), and that was the
one place where the port's two identities did not agree. It is fixed.

| # | name | vendor | type | mode | rate |
|---|---|---|---|---|---|
| 1 | `lsm6dso LSM6DSO Accelerometer` | STMicro | accelerometer | continuous | 1–415.97 Hz |
| 2 | `ak0991x AK09918 Magnetometer` | akm | magnetic field | continuous | 1–100 Hz |
| 3 | `lsm6dso LSM6DSO Gyroscope` | STMicro | gyroscope | continuous | 1–415.97 Hz |
| 4 | `STK31610 Light Ambient Light Sensor` | SENSORTEK | light | on-change | — |
| 5 | `lsm6dso LSM6DSO Accelerometer-Uncalibrated` | STMicro | accel. uncal. | continuous | 1–415.97 Hz |
| 6 | `lsm6dso LSM6DSO Gyroscope-Uncalibrated` | STMicro | gyro. uncal. | continuous | 1–415.97 Hz |
| 7 | `ak0991x AK09918 Magnetometer-Uncalibrated` | akm | mag. uncal. | continuous | 1–100 Hz |
| 8 | `gravity` | QTI | gravity | continuous | 5–200 Hz |
| 9 | `gravity linear_acceleration` | QTI | linear accel. | continuous | 5–200 Hz |
| 10 | `Rotation Vector` | QTI | rotation vector | continuous | 5–200 Hz |
| 11 | `Game Rotation Vector` | QTI | game rot. vector | continuous | 5–200 Hz |
| 12 | `Orientation Sensor` | Samsung Electronics | orientation | continuous | max 200 Hz |
| 13 | `smd` | Samsung | significant motion | one-shot | — |
| 14 | `step_detector` | Samsung | step detector | special | — |
| 15 | `step_counter` | Samsung | step counter | on-change | — |
| 16 | `Tilt Detector` | Samsung | tilt detector | special | — |
| 17 | `Pick Up Gesture` | Samsung | pick-up gesture | one-shot | — |
| 18 | `auto_rotation Screen Orientation Sensor` | Samsung | device orientation | on-change | — |
| 19 | `Persistent Motion Detector motion_detect` | QTI | motion detect | one-shot | — |

The **versions** are that tablet's too (`15933` for the ST pair, `146988`
for the AKM magnetometer, `256` for the light sensor, `3088` for the screen
orientation sensor, `1` for the rest), the step detector and the step
counter ask for `android.permission.ACTIVITY_RECOGNITION` as that tablet's
do, and the **rates** come out of its own min/max rate: the advertised
`minDelayUs` is 1 000 000 ÷ maxRate and `maxDelayUs` is 1 000 000 ÷ minRate.

The light sensor is the one that follows the **S9** Ultra, the model the
port claims: a Sensortek `STK31610` where the S8 carries a Vishay
`VEML3328`. The S9's part has no mainline driver, so the port reads the
light from the PC's ACPI sensor (§7).

Three things are **left out on purpose**:

- **Samsung's own vendor sensors** — the auto brightness, the light's colour
  temperature, the grip sensors, the sensor hub, the interrupt gyro. They are
  `com.samsung.sensor.*` types, and the port answers with the standard set.
- **the wake-up flag** on the triggers: the real tablet's `smd`, `Tilt
  Detector` and `Pick Up Gesture` are wake-up sensors, and the port's
  kernel has no `CONFIG_ANDROID_WAKELOCK`. A sensor that claims to wake the
  device and cannot is worse than one that does not exist.
- **the proximity sensor**, the **geomagnetic rotation vector** and the
  **stationary detector**: the tablet the port claims to be has none of the
  three, so the port does not claim them, and
  `android.hardware.sensor.proximity.xml` is no longer among the port's
  features.

## 5. Where the values come from

**Three raw motion sensors** are read from the kernel's IIO subsystem when
the PC has that sensor and the kernel has the driver, and from the model
otherwise. The **light sensor** is read the same way, and the port's own PC
has one:

| sensor | model value | a real one comes from |
|---|---|---|
| accelerometer | the weight, tilted with the tablet | `in_accel_{x,y,z}_raw` |
| gyroscope | the rate the tablet is turning at | `in_gyro_{x,y,z}_raw` |
| magnetic field | `(0, 25.0, −43.3)` µT, north and down | `in_mag_{x,y,z}_raw` |
| light | `250` lux | `in_illuminance_raw` |

**The rest is worked out of those** by `sensor_fusion.cpp`:

- the **gravity** is the accelerometer, low-pass filtered with a time constant
  of a tenth of a second — quick enough that a step shows up, slow enough
  that the gravity does not wobble with every sample;
- the **linear acceleration** is the accelerometer without the gravity;
- the **tilt** (the pitch and the roll) comes from the gravity, and the
  **heading** from the gyroscope, pulled slowly towards the magnetometer's;
- the two **rotation vectors** are that attitude as quaternions, and they
  differ in exactly the way they differ on a real tablet: the rotation vector
  has the gyroscope's heading corrected by the magnetometer, the **game**
  rotation vector has the gyroscope's heading alone. The **geomagnetic**
  rotation vector is gone with the Xiaomi list — that tablet has none;
- the **orientation** is the heading, the pitch and the roll, in the
  framework's own conventions.

The conventions are the framework's, not this port's invention: the
quaternion carries the scalar part last (x, y, z, w), the rotation vector's
fifth number is the heading's accuracy in radians, and the host test checks
the whole attitude against the framework's own `getRotationMatrix` and
`getOrientation` (§9).

## 6. The model: a tablet held in a hand

Where the PC has no sensor, the value comes from the model in
`sensor_source.cpp`: **a tablet held in a hand**.

A device in a hand is never still, and a model that reported the same number
for ever would not be a sensor: every app that watches for movement would see
a device that never moved and never will. So the model moves, and it moves
**slowly**, the way a held tablet does.

- the **sway**: the tablet's face tilts by **0.5–1.4°**, on three axes with
  three different periods (**5.1 s**, **7.3 s**, **11.7 s**), so that no two
  of them come back together. The accelerometer reads the weight **tilted
  with the face**: about **9.8 m/s²** on Z and a couple of tenths on X and Y;
- the **gyroscope** reads the **rate** of that tilt — a few hundredths of a
  radian per second, at most about **0.05 rad/s** (≈3 °/s), which is what a
  hand's tremor really is. It is **not** zero: a tablet in a hand turns a
  little, all the time;
- the **hand's own bob** adds about **0.14 m/s²** of linear acceleration,
  which is what the **linear acceleration** sensor reports;
- the **grip shift**: every **67 seconds** the hand shifts its grip. The
  wrist turns the tablet by **0.7°** (a quick **1.5 s** movement, ≈0.05
  rad/s) and the tablet is **lifted** for a moment — its weight drops by
  **2.6 m/s²** for about a third of a second, which is what being lifted
  looks like;
- the **magnetometer** reads a plausible local field: **50 µT** at an
  inclination of **−60°**, so it points north and down, and it turns with the
  tablet, because the field does not move and the tablet does;
- the **light sensor** reads **250 lux**, a lit room — only when the PC has
  no light sensor of its own, which the port's PC does not (it has a real
  one, §7).

The model **jitters** as well, the way a real sensor does: about **0.05
m/s²** on the accelerometer, **0.008 rad/s** on the gyroscope, **0.2 µT** on
the magnetometer and **3 lux** on the light. The jitter is the reference
phone's own, measured off it: lying flat on a desk it reads `-0.04, 0.51,
9.78` and then `-0.01, 0.56, 9.79`.

**What the triggers do with that:**

- the **motion detector** fires when the hand shifts the grip, and not
  otherwise (the threshold is 0.5 m/s²);
- the **pick-up gesture** fires when the tablet is lifted and set down again:
  the weight drops below 8 m/s² and comes back (it is **counted**, not
  latched, because the gesture happens between two samples);
- the **significant motion** detector stays quiet — it wants a deliberate
  shake (2 m/s²), and a tablet in a steady hand does not get one;
- the **tilt detector** stays quiet: the tablet is held nearly flat;
- the **step counter** counts **no steps**, which is right: nobody is
  walking;
- the **device orientation** says **portrait**.

**What this means, stated plainly:**

- the tablet is **not being moved by anything**. The model's motion is a
  fiction of a hand, and it is a fiction that is *small* on purpose: a game
  that shakes the device will see the device move a little, not a lot.
- the anti-cheat **can** see that the values are modelled. ACE calls
  `getSensorList(TYPE_ALL)` and has both a `sensor_detect` and a
  `fake_token_sensor` path (`docs/codm/data/ace-strings.tsv`,
  `ace-function-summary.tsv`). A modelled sensor is not a broken sensor,
  but it is a modelled one. **No measurement has been made of what ACE makes
  of it** — see §9.
- the **names and the makers are now the claimed device's**, not a Xiaomi's:
  the port claims to be a Samsung tablet and its sensor list says so too.
- the status the HAL reports is `ACCURACY_MEDIUM`, never `ACCURACY_HIGH`:
  nothing in the port calibrates, so nothing has earned the right to say more.

## 7. The kernel side

The HAL can only find a real sensor if the kernel has the driver.
`config/aopc.fragment` gained:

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

The HID sensor framework is what a laptop's sensor hub speaks (Intel ISH, and
the HID sensor hubs over I2C or USB); the ACPI ambient light sensor is the
other kind of light sensor a laptop has, and its driver evaluates the ACPI
method on every read — which is why the HAL can poll it over sysfs.

The last two are the **claimed tablet's own chips**: a ST LSM6DSO (the
accelerometer and the gyroscope) and an AKM AK09918 (the magnetometer). Their
drivers are in the kernel so that the kernel is the claimed tablet's kernel:
a PC with one of those chips on it would be read as the real thing, through
the same channels the HAL reads. The S9 Ultra's ambient light sensor (a
Sensortek STK31610) has **no mainline driver**, so the light comes from the
ACPI sensor instead — and the port names the sensor after the S9's part
anyway, because that is the device it claims to be.

**On the machine this page was written on, none of it fires.** Its
`/sys/bus/iio/devices` is **empty**, and the ten `ACPI0007` devices the
firmware publishes are **not** ambient light sensors — ALS is `ACPI0008`. That
was generalised to the port's own PC, and the generalisation was wrong.

**On the port's own PC, the ACPI ALS fires.** With the kernel of 2026-12-19
(`CONFIG_ACPI_ALS=y` above), the port's PC publishes an ambient light sensor:
the HAL logs `the light has an IIO device (als)` and the framework answers
with the **real** illuminance — about **1765 lux**, the room's own light,
where the model would have said 250. The other three raw motion sensors have
no IIO device on that PC and stay modelled.

A PC hangs its IIO devices off the PCI bus, so the device and its attributes
carry the PCI subtree's label (`sysfs_pci`) and not the plain `sysfs` one, and
the port's own vendor policy grants the HAL that subtree — the way the tree's
own `private/hal_usb.te` grants the USB HAL `sysfs_usb`.

## 8. How the values are read

The HAL **polls** the sysfs attributes: `<channel>_raw` for the value,
`<channel>_scale` for the scale, `name` for the log. A driver that
implements a polled read (the ACPI ALS does, most I2C sensors do) answers.

The **HID sensor drivers do not**: they fill an IIO buffer through a trigger
and implement no `read_raw`, so reading their raw attribute fails with
`ENODEV`. The buffered path — what libiio does — is **not** implemented.

That is why the model sits behind the IIO source: when the device is there
but does not answer, the model answers for that sample, and if the driver ever
starts answering, it takes over on its own. A sensor that is present and
silent would be worse than one that is present and modelled.

The IIO devices are looked up **again every five seconds**, so a sensor hub
plugged in after the HAL has started is picked up. The look is a directory
listing of a small directory; the cost is nothing.

## 9. What has been checked, and what has to be measured

**Checked on the host** (no device):

- `tools/host-tests/sensors-model-test.sh` — the classification, the model,
  the fallback, the scaling, the re-lookup, and **the fusion against the
  framework's own mathematics**: for ten poses the attitude the fusion works
  out is compared with the matrix the framework's legacy
  `getRotationMatrix` builds out of the same gravity and the same magnetic
  field, and with the quaternions that matrix becomes. **100 checks, all pass.**
- `aopc_sensors.cpp`, `sensor_source.cpp` and `sensor_fusion.cpp` compile
  clean with `-Wall -Wextra -Werror`. (The service was compiled against
  hand-written stubs of the AIDL headers, because the real ones only exist
  after a build.)
- `./tools/precheck.sh` — the port's own gate, which runs the host test
  above as part of itself.

**Measured on the port** (2026-12-20, the kernel and the image of that day):

    adb shell dumpsys sensorservice     # 21 h/w sensors, 21 running
    adb shell ls /sys/bus/iio/devices/   # iio:device0 -- the ALS
    adb logcat -d -s aopc_sensors       # "has an IIO device (als)" / "is modelled"

- the framework answers with **twenty-one** sensors — the reference phone's
  list, with its names, its makers and its rates;
- the values are live: the accelerometer reads `-0.04, 0.02, 9.80` (the
  model's own jitter around 9.80665) and the light reads the real
  illuminance of the room, about **1765 lux**, from the ACPI ALS device;
- the HAL's own log says which of the five is real: the light **has an IIO
  device (als)**, the other four **are modelled**.

**To measure again, after a change:**

    ./build.sh kernel            # the IIO config lands in the kernel
    ./build.sh android           # the HAL lands in the image
    ./build.sh image             # the disk image
    adb shell dumpsys sensorservice     # the list, and the values
    adb shell ls /sys/bus/iio/devices/   # what the kernel found
    adb logcat -d -s aopc_sensors       # "is modelled" or "has an IIO device"

**Not claimed:**

- that the HAL has not been on a device. It has: the port answered with
  twenty-one sensors on 2026-12-20, and the values were read out of the
  framework's own dump.
- that the numbers agree with the reference phone's. The names, the makers,
  the modes and the rates were copied from it; the **values** are the model's
  for four of the five raw sensors — the model's is a tablet lying flat on a
  desk while the reference phone was lying flat on a desk too — and the
  comparison to make is the accelerometer's `9.78` against the model's
  `9.80665`, and the jitter's 0.05 against 0.05. The light is the one real
  value, and it is the port's own room, not the reference phone's.
- that ACE's verdict is unchanged. Adding twenty-one sensors to a device that
  had none is a change to what the anti-cheat reads; the rounds have to be
  re-run (`docs/codm/README.md`).
- that a real IIO sensor on a real laptop would give useful data. The polled
  path has now met one — the ACPI ALS of the port's own PC — and it answers
  with the room's own light; the HID sensor path still needs the buffered
  reader.

## 10. The traps

- **The framework drops its own virtual sensors when the HAL offers the same
  type** (`SensorService.cpp`: `virtualSensorsNeeds &= ~(1 << list[i].type)`).
  That is why the HAL computes the composites itself: the reference phone's
  list has the HAL's names on them, and the framework's own copies would
  carry the framework's names (`Gravity Sensor | AOSP` and the rest) — which
  is exactly what the reference phone shows as well, on top of its own.
- **Do not declare the HAL in `manifest.xml` as well.** The service ships its
  own VINTF fragment; a second declaration with no version conflicts with it
  and breaks the build (the port's `manifest.xml` says why).
- **The FMQ is a memfd, and a memfd carries the label of the process that
  created it.** The framework created this one, so the type is
  `system_server_tmpfs` and **not** the plain `tmpfs` the camera's rule names:
  `allow hal_sensors_default tmpfs:file { read write map };` denies the map,
  and the measured denial says so — `avc: denied { map } ... tcontext=u:object_r:system_server_tmpfs:s0`.
  The rule has to name the type that is there
  (`allow hal_sensors_default system_server_tmpfs:file { getattr map read write };`),
  and that type is a **public** one, the way the audio HAL's is
  (`private/hal_audio.te`).
- **A vendor HAL may read plain sysfs; a core domain may not.** The
  neverallow in `coredomain.te` is about coredomains, and this is a vendor
  service.
- **A PC hangs its IIO devices off the PCI bus**, so the device and its
  attributes carry the PCI subtree's label (`sysfs_pci`) and not the plain
  `sysfs` one: the path is `/sys/devices/pci0000:00/.../iio:device0`, and the
  attribute that answers is `in_illuminance_raw`. The HAL needs that subtree
  too, and the type is one the **vendor** policy knows — the way the tree's
  own `private/hal_usb.te` grants the USB HAL `sysfs_usb`.
- **The binary needs its exec bit and its own label.** A HAL pushed onto the
  port as `644` is a service init cannot run, and one that carries
  `vendor_file` instead of `hal_sensors_default_exec` is a file the domain
  may not execute.
- **The service must start, and it must not crash.** The framework waits
  for a declared HAL (`AServiceManager_waitForService`), and if it cannot
  connect after 20 attempts it calls `LOG_ALWAYS_FATAL_IF`
  (`AidlSensorHalWrapper.cpp:127`) — that is **system_server** dying, and
  the port does not come up. A HAL that is declared and absent is worse than
  one that is not declared at all: an undeclared one is simply skipped.
- **A sampling period of zero is a spin.** The framework may ask for a rate
  the sensor does not have; every period is clamped to what the sensor
  claims, and never below the framework's own fastest rate.
