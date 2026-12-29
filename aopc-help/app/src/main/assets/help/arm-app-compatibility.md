## Why a translator is needed

x86_64 Android cannot run ARM native code without a translator. AOPC uses Intel Houdini, which replaced an earlier Berberis experiment. ARM64 guest code runs on the x86_64 CPU through Android's native-bridge interface.

There is no 32-bit ARM path. The target declares `TARGET_NATIVE_BRIDGE_ABI := arm64-v8a` and the 32-bit ABI list is empty, so an armeabi-v7a-only app has no way to run.

## How it is loaded

The framework reads one property, `ro.dalvik.vm.native.bridge`, and the zygote passes it on as the native bridge to load. The bridge library is opened from the system namespace and one symbol is resolved from it, `NativeBridgeItf`; its interface version must be at least 3 or the zygote aborts.

A second path handles arm64 native executables rather than libraries. An init script mounts `/proc/sys/fs/binfmt_misc` early and registers the two entries that point at the translator's runner, `houdini64`. Both paths are chosen at boot, and only one bridge is active.

On AOPC the property names `libnb.so`. That library is a shim: it loads the Intel translator, patches it in memory, and forwards every callback to it. The Intel blob itself ships unmodified, and the patch lives in source next to a table that explains what each byte does. One patch removes a real gate: the translator compares the CPU against `GenuineIntel` in four places and contains no `AuthenticAMD` check at all, so on an AMD processor it hung before translating anything. That gate is now removed in the shim's own patch table.

## What is prebuilt

Three modules are prebuilt; everything else is built from the tree:

1. `libhoudini` installs to `/system/lib64/libhoudini.so`. This is the translator itself, a proprietary Intel blob.
2. `aopchd64` installs to `/system/bin/aopchd64`. This is the binfmt runner; the module that installs it is still named `houdini64`.
3. `houdini_guest_libc` installs to `/system/lib64/arm64/libc.so`. This is the guest libc.

Everything else is compiled, including about 411 guest libraries in `/system/lib64/arm64/`.

## Which apps need it

Any app whose native libraries are arm64 only. On AOPC that is most modern games: Angry Birds 2 and Modern Ops are arm64-v8a only, and Call of Duty: Mobile is an arm64 APK running under the translator.

An app that ships its own x86_64 libraries needs no bridge. It installs as `primaryCpuAbi=x86_64` and runs natively.

Translation is decided when the app is forked, from the ABI the app was installed with. Installing an APK and launching it is all you need to do. There is no daemon to detect untranslated processes, and no per-app switch.

## The identity an ARM app is shown

For games AOPC has armed, the app is shown a phone's identity rather than the PC's. Two files carry it, and the framework reads them at every fork:

- `/data/aopc/identity/identity.apps` lists the packages that carry the identity, one name per line. The zygote's child arms itself with its own process name before the app's first instruction. A package added to the list while it is running is closed.
- `/data/aopc/identity/identity.env` holds the property values, and `absent.<name>` entries for properties that must not exist at all.

The table carries the S9 Ultra identity and the properties the game's own code reads, thirteen of them. Nothing that was merely copied from a reference phone is in it. The locale and carrier are en-US.

What an armed app sees:

- a property read by name returns the table's value;
- the property area it maps is its own copy, with the table's values in it;
- `android.os.Build` is written in the child before the app's first instruction, so the ABI and CPU fields are correct from the first instruction;
- the CPU information file the guest reads is the tablet's, not the PC's;
- the core count is eight, the identity's value, not the PC's;
- the enumeration of the property area is hooked.

Two more layers handle the rest. The kernel's path policy hides a table of paths from one named process. And the shim, inside the translator's dispatcher, rewrites the guest's view of its own memory maps so the PC's x86 modules are dropped. The kernel cannot do that, because the guest's read and the translator's read are the same file, in the same task, under the same user.

The graphics identity is separate and comes from AOPC's own graphics configuration.

## Known limits

- **The identity is delivered at the fork.** It takes effect on the next launch of a game, not at the next reboot, and a running game cannot be given it.
- **The third anti-cheat scan is not answered.** ACE's remaining scan reads the process's own memory, and nothing in AOPC's tree answers that.
- **The graphics identity cannot change the anti-cheat verdict**, for the reasons above.
- **Nothing is injected at run time.** The interception is compiled into the tree; no module is installed and no hook is written into another process's memory.
- **The command-line bridge half is parked and unverified on hardware.** It is inert unless a property is baked, and no known tool needs it today. The per-package ABI preference file is not implemented either; the system's own per-install ABI override does that job.
- **32-bit ARM is not implementable** here: there is no guest library set for it, and the patch hardcodes the guest ISA as arm64.
- **Translation is single-threaded by construction**, and Android's own 15-second start-up watchdog can kill a game that is still translating a large library on first launch. The app is slow there, not blocked.
