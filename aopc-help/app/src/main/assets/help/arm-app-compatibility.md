## Why a translator is needed

x86_64 Android cannot run ARM native code without a translator. The bridge on this port is
Intel Houdini, which replaced an earlier Berberis experiment. ARM64 guest code runs on the
x86_64 host through Android's native-bridge interface.

There is no 32-bit ARM path. The target declares `TARGET_NATIVE_BRIDGE_ABI := arm64-v8a` and
the 32-bit ABI list is empty, so an armeabi-v7a-only app has no route here.

## How it is loaded

The framework reads one property, `ro.dalvik.vm.native.bridge`, and the zygote passes it on
as the native bridge to load. The bridge library is opened from the system namespace and one
symbol is resolved from it, `NativeBridgeItf`; its interface version must be at least 3 or the
zygote aborts.

A second path handles arm64 native executables rather than libraries. An init script mounts
`/proc/sys/fs/binfmt_misc` early and registers the two entries that point at the translator's
runner, `houdini64`. Both paths are chosen at boot and only one bridge is active.

On this port the property names `libnb.so`. That library is a shim: it loads the Intel
translator, patches it in memory, and forwards every callback to it. The Intel blob itself
ships unmodified, and the patch lives in source next to a table that says what each byte
does. One of those patches removes a real gate: the translator compares the host CPU against
"GenuineIntel" in four places and contains no "AuthenticAMD" at all, so on an AMD processorit hung before it ever translated. That gate is now removed in the shim's own patch table.

## What is prebuilt

Three modules are prebuilt and everything else is built from the tree:

1. `libhoudini` installs to `/system/lib64/libhoudini.so`. This is the translator itself, a
   proprietary Intel blob.
2. `aopchd64` installs to `/system/bin/aopchd64`. This is the binfmt runner; the module
   that installs it is still named `houdini64`.
3. `houdini_guest_libc` installs to `/system/lib64/arm64/libc.so`. This is the guest libc.

Everything else is compiled, about 411 guest libraries in `/system/lib64/arm64/`.

## Which apps need it

Any app whose native libraries are arm64 only. On this port that is most of the modern
games: Angry Birds 2 and Modern Ops are arm64-v8a only, and Call of Duty: Mobile is an
arm64 APK under the translator.

An app that ships its own x86_64 libraries needs no bridge at all. It installs as
`primaryCpuAbi=x86_64` and runs natively.

Translation is decided when the app is forked, from the ABI the app was installed with. So
installing an APK and launching it is all there is to do. There is no daemon to detect
untranslated processes, and no per-app switch.

## The identity an ARM app is shown

For the games the port has armed, the app is shown a phone's identity rather than the host's.
Two files carry it, and the framework reads them at every fork:

- `/data/aopc/identity/identity.apps` lists the packages that carry the identity, one name
  per line. The zygote's child arms itself with its own process name before the app's first
  instruction. A package that enters the list while it is running is closed.
- `/data/aopc/identity/identity.env` holds the property values, and `absent.<name>` entries
  for the properties that must not be there at all.

The table carries the S9 Ultra identity and the properties the game's own code reads,
thirteen of them. Nothing else that was merely copied off a reference device is in it. The
locale and the carrier are en-US.

What an armed app answers:

- a property read by name gives the table's value;
- the property area it maps is its own copy, with the table's values in it;
- `android.os.Build` is written in the child before the app's first instruction, so the ABI
  and CPU fields are right from the first instruction;
- the CPU information file the guest reads is the tablet's, not the host's;
- the core count is eight, the identity's, not the host's;
- the enumeration of the property area is hooked.

Two more layers own the rest. The kernel's path policy hides a table of paths from one named
process. And the shim, inside the translator's dispatcher, rewrites the guest's view of its
own maps so the host's x86 modules are dropped. The kernel cannot do that, because the
guest's read and the translator's read are the same file, in the same task, under the same
user.

The graphics identity is separate and comes from the port's own graphics configuration.

## Known limits

- **The identity is delivered at the fork.** It is in force at the next launch of a game, not
  at the next reboot, and a running game cannot be given it.
- **The third anti-cheat scan is not answered.** ACE's remaining scan reads the process's own
  memory, and nothing in the port's tree answers that.
- **The graphics identity cannot move the anti-cheat's verdict**, for the reasons above.
- **Nothing is injected at run time.** The interception is compiled into the tree; no module
  is installed and no hook is written into another process's memory.
- **The command-line bridge half is parked and unverified on hardware.** It is inert unless a
  property is baked, and no known tool needs it today. The per-package ABI preference file
  is not implemented either; the system's own per-install ABI override does that job.
- **32-bit ARM is not implementable** here: there is no guest library set for it and the
  patch hardcodes the guest ISA as arm64.
- **Translation is single-threaded by construction**, and Android's own 15 second
  start-up watchdog can kill a game that is still translating a large library on first
  launch. The app is slow there, not blocked.
