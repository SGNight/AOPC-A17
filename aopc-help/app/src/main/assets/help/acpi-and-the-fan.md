## What you see

Some laptops - Lenovo ThinkPads and Yogas - boot with three lines in the log that other machines do not show:

```
ACPI Error: Unknown class in reference(0000000078cd3731) - 0x00
ACPI Error: Aborting method \_SB.PC00.LPCB.H_EC.ECRD due to previous error (AE_TYPE)
thinkpad_acpi: ThinkPad ACPI EC access misbehaving, fan status and control unavailable
```

The last line matters: the fan is no longer under the system's control. On the machine where this was found - a Lenovo Yoga Slim 6 14IRP8, BIOS LGCN26WW - the fan kept running, but the system could not read its speed or set it.

## Why it happens

The firmware on these machines has its own method for talking to the embedded controller: the EC, the chip that holds the fan and the temperatures. The method is called `ECRD`, and it expects a *reference*. The kernel's ThinkPad driver passed an integer - a register offset - and the ACPI interpreter tried to dereference that integer, which is not possible. Every EC transaction aborted, and the driver gave up on the fan with it.

Nothing is broken in the machine's firmware. The firmware is consistent with itself; the kernel's calling convention does not match it. The same defect is known upstream as ACPI bugzilla 220796.

## How to fix it on your PC

**If your kernel is the one this tree builds, the fix is already in it.** Two of AOPC's own patches carry it:

- `0014` teaches the ACPI interpreter to report the actual error instead of printing a class that does not exist.
- `0015` stops the driver from making the failing call at all: the kernel's own EC interface - the one the ACPI specification defines, and the one every other laptop driver uses - is tried first, and the vendor's method stays as the fallback for machines that need it.

So the fix is a kernel change, not a setting. To put it on your PC:

```
./build.sh kernel                     # build it
./tools/port-kernel-update.sh         # install it on the PC, keeping the old one
```

The second script pushes the kernel over adb, mounts the ESP on the PC itself, keeps the previous kernel as `/bzImage.bak`, and compares the digests on the PC. A kernel that does not boot can be undone with one `e` edit in the GRUB menu. If you build the whole image instead, `./build.sh android` and `./build.sh image` include the same kernel.

**A BIOS update helps too.** Lenovo fixed the firmware on affected machines, so a vendor BIOS update can remove the broken method entirely. The kernel side is the part AOPC changes; the firmware side comes from the vendor.

## How to check that it worked

```
adb shell dmesg | grep -c "ACPI Error"     # 0 lines, not two
adb shell cat /proc/acpi/ibm/fan           # status, speed and level
adb shell ls /sys/class/hwmon/             # a hwmon with fan1_input and pwm1
```

On the affected machine, the boot log went from two ACPI errors to none, the driver reported `using the standard EC interface`, and `/proc/acpi/ibm/fan` returned `status: disabled / speed: 6500 / level: 0`.

## What the fix does not do

It does not restore the **thermal sensors** on a machine whose EC AOPC does not recognise. On the Yoga above, the kernel reports `EC unknown` and the firmware exposes no temperature methods at all, so no sensor appears - it did not appear before the fix either. The fix is for the fan, not for the temperature sensors.
