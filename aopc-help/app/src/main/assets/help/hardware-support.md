## What this port expects from your PC

This is Android 17 running natively on a PC. It uses the PC's own drivers —
the ones already in the machine — rather than pretending to be a phone with
an emulator underneath.

It has been measured on ThinkPad, HP and desktop machines with Intel or AMD
graphics, on both laptop generations old and new. NVIDIA is **not** a target:
the code for it exists, but no measurement was ever taken on one.

The one rule that explains most of what you will read here: **this system
has no module loading.** There are no driver modules to load at runtime, so
every driver is either compiled into the kernel or it does not exist at all.
If a device is missing, the fix is always in the kernel configuration, never
in a file you can copy somewhere.

## WiFi

**What you see:** no wireless network in the settings, or a card that is
listed but never connects.

**Why:** the radio's driver has to be one the kernel was built with. Intel
cards, Realtek cards and MediaTek cards are all included, and so is the
driver for WiFi 7 hardware — but each of those has its own separate driver
in the kernel, and they are not interchangeable.

**What to do:** check the kernel log for the radio's driver name. If the
driver binds, the wireless stack is working and the problem is above it. If
there is no line for the card at all, the driver for that family was not
built in.

One more thing worth knowing: this system does not offer peer-to-peer
wireless, "aware" networking, or the round-trip-time measurement. The
settings for those are simply not there, on purpose — declaring a feature
that does not work is worse than not offering it.

## The wired network

**What you see:** the machine has no wired connection at all, or the
connection is there but never comes up.

**Why:** two different halves have to agree. The kernel has to bind the
network card, and the system has to be told that this device *has* a wired
network. On the newest Intel network cards, a missing driver entry means
there is no network interface in the system at all — not a slow one, none.

**What to do:** look at the kernel log. If you see the interface being
created, the machine's hardware is fine and the system's own configuration
is what is missing. If no interface is created at all, it is the driver.

USB network adapters and phone tethering work here too, but they need their
own driver entry enabled — it was off by accident once, and it took the
adapter *and* tethering down together.

## Sound

**What you see:** no sound at all, or sound from one speaker only, or a
laptop whose extra amplifier stays silent.

**Why:** modern Intel laptops drive their audio through a small DSP that the
kernel has to load firmware into, and the choice of which codec driver
speaks to it is made from the machine's own topology table. That table is
read from the firmware, so the right driver cannot be chosen in advance for
every machine.

**What to do:** the port's own setup runs once the system is up and
configures the mixer. It writes what it did to a file rather than to the
screen, so an empty file and a "the mixer was not set" are the same
observation — read the file.

Two speakers that are wired through a small amplifier chip need the amplifier
driver as well, and there are two kinds of amplifier and two ways of wiring
them. The kernel carries all four combinations, because which one your
laptop uses cannot be told from here.

## The touchpad

**What you see:** the touchpad does not work, or it works as a mouse but not
as a touchpad.

**Why:** there are three different ways a laptop's touchpad is wired, and
they need three different drivers. The kernel carries all three, plus the
touchscreen drivers, because a touchpad and a touchscreen are two different
devices that are often on the same machine.

**What to do:** the touchpad needs the low-power controller that laptops
use, and so does the sound chip — they are the same piece of hardware. That
is worth knowing, because "fixing" one by turning the other off takes both
down.

## From the terminal

Every answer to "did the driver bind?" is in the port's own **hardware
inventory**, and the terminal is where you read it. The port writes that inventory
to its own disk on every boot, so it is there even after a reboot:

```
su 0 sh -c 'grep -A 30 "PCI devices" /data/local/tmp/kmsg.txt'
su 0 sh -c 'grep -A 10 "USB devices" /data/local/tmp/kmsg.txt'
su 0 sh -c 'grep -A 20 "input devices" /data/local/tmp/kmsg.txt'
su 0 sh -c 'grep -A 5 "sound cards" /data/local/tmp/kmsg.txt'
```

Each line is one device: its address, its ids, its class, and **the driver it is
bound to**. A device with a driver is present and claimed; a device with an empty
driver is present and nothing took it.

The kernel's own messages are a separate thing, and the shell cannot reach them by
default — so take them as root:

```
su 0 sh -c 'dmesg | grep -iE "iwlwifi|amdgpu|i915|nouveau|rtw88|mt76"'
su 0 sh -c 'dmesg | head -2'
```

The second command is worth knowing on its own: its first line is the kernel's own
version, and its second is the **command line the port booted with** — the graphics
choice, the release string the armed apps are told, and the port's own parameters
are all in it.

And the system's own view of the hardware is a directory listing:

```
su 0 sh -c 'ls /sys/class/net'
su 0 sh -c 'ls /sys/class/sound'
su 0 sh -c 'ls /sys/class/input'
```

A line that binds the device means the hardware and the kernel are fine, and the
problem is above them.

## A device that does not appear at all

The order to work in is the same every time, and it goes from cheap to
expensive:

- **Did the driver bind?** The kernel log says so, one line per device.
  A line that binds the device means the hardware and the kernel are fine,
  and the problem is in the system's own configuration above it.
- **Is the driver in the kernel?** The port ships its kernel configuration
  as a readable file, and the build can print the configuration the kernel
  actually has. A driver that is not compiled in is not there.
- **Is the firmware there?** The graphics and wireless firmware blobs are
  pinned by their own checksums, and the tools that manage them can say
  what is missing without downloading anything.
- **Is the system's own declaration there?** The wireless and wired
  network declarations have to be present. A missing one is not a missing
  feature: the system fails while it is coming up.
- **Only then** is it worth looking at the port's own code.

Two things that are not on the list, because they look like they should be:

- **There is no serial console.** The kernel is built without the old serial
  driver on purpose, so a null-modem cable and a second machine will show
  you nothing.
- **The wireless debugging port is 33445, and the address moves.** The
  address the port answers on is not fixed, so a hard-coded address stops
  working when the network changes. Use the port's own helper script, which
  finds it.
