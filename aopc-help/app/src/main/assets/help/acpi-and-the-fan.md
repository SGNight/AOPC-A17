## What you see

Some laptops -- Lenovo ThinkPads and Yogas -- boot with two lines in the log that
nobody else gets:

```
ACPI Error: Unknown class in reference(0000000078cd3731) - 0x00
ACPI Error: Aborting method \_SB.PC00.LPCB.H_EC.ECRD due to previous error (AE_TYPE)
thinkpad_acpi: ThinkPad ACPI EC access misbehaving, fan status and control unavailable
```

The last line is the one that matters: the fan is no longer under the system's
control. On the machine this was found on -- a Lenovo Yoga Slim 6 14IRP8, BIOS
LGCN26WW -- the fan itself kept running, but the system could not read its speed
or set it.

## Why it happens

The firmware of those machines carries its own method for talking to the
embedded controller: the EC, the chip that holds the fan and the temperatures.
The method is called `ECRD`, and it expects to be handed a *reference*.
The kernel's ThinkPad driver handed it an integer -- a register offset -- and the
ACPI interpreter tried to dereference an integer, which is not a thing that can be
dereferenced. Every EC transaction aborted, and the driver gave up on the fan
with it.

Nothing in the machine is broken by this. The firmware is consistent with itself;
it is the kernel's calling convention that does not match it. The same defect is
known upstream as ACPI bugzilla 220796.

## How to fix it on your machine

**If your kernel is the one this tree builds, the fix is already in it.** Two of
the port's own patches carry it:

- `0014` teaches the ACPI interpreter to say what is actually wrong,
  instead of printing a class that does not exist.
- `0015` stops the driver from making the failing call at all: the
  kernel's own EC interface -- the one the ACPI specification defines, and the one
  every other laptop driver uses -- is tried first, and the vendor's method stays
  as the fallback for the machines that need it.

So the fix is a kernel, not a setting. To put it on the machine:

```
./build.sh kernel                     # build it
./tools/port-kernel-update.sh         # put it on the port, and keep the old one
```

The second script pushes the kernel over adb, mounts the ESP on the port itself,
keeps the kernel that was there as `/bzImage.bak`, and compares the
digests on the device. A kernel that does not boot is one "e"-edit of the GRUB menu
away from being undone. If you build the whole image instead, `./build.sh
android` and `./build.sh image` carry the same kernel.

**Updating the BIOS helps too.** Lenovo fixed the firmware of the machines it
affects, so a BIOS update from the vendor can remove the broken method outright.
The kernel side is the part this port changes, because the firmware side is the
vendor's to ship.

## How to check that it worked

```
adb shell dmesg | grep -c "ACPI Error"     # 0 lines, not two
adb shell cat /proc/acpi/ibm/fan           # status, speed and level
adb shell ls /sys/class/hwmon/             # a hwmon with fan1_input and pwm1
```

On the machine this was found on, the boot log went from two ACPI errors to none,
the driver said it was `using the standard EC interface`, and
`/proc/acpi/ibm/fan` came back with `status: disabled / speed:
6500 / level: 0`.

## What the fix does not do

It does not bring back the **thermal sensors** on a machine whose EC the port does
not recognise. On the Yoga above the kernel reports `EC unknown` and the
firmware exposes no temperature methods at all, so no sensor appears -- and it did
not appear before the fix either. The fix is about the fan, not about the
thermometers.
