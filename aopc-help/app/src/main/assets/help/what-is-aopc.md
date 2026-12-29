## What AOPC is

AOPC is the name of the operating system you are looking at. It is Android 17 - the tree's release config is "Trunk Staging" - running natively on a bare-metal x86_64 PC. It boots from your own UEFI firmware, uses your own disk, and draws with your own graphics card.

Three things it is not:

- It is **not the Android emulator**. The emulator runs Android inside a virtual machine, with a software renderer or a GPU on the PC translated for the guest. AOPC boots on the metal.
- It is **not Cuttlefish**, Google's virtual test system. AOPC borrowed some of Cuttlefish's system code while it was being written and then cut the virtual hardware out.
- It is **not Android-x86**. That is a different community Android build with its own kernel and its own board configuration. The one thing AOPC shares with it is the shape of the boot chain.

## What runs natively

- The **kernel** is mainline Linux 7.3.11, built with AOSP's configuration. Nothing Android-specific sits between your hardware and the kernel.
- The **graphics** are Mesa, built for the card in the machine: `iris` on Intel, `radeonsi` on AMD, with `nouveau`, `virgl`, `softpipe` and `zink` also built. `drm_hwcomposer` and minigbm handle the display and the memory. No translation happens in the graphics path.
- The **framework**, SystemUI, the launcher and the Google apps (Play Services, Play Store) are native x86_64 builds. The Google apps ship x86_64 libraries of their own, so they need no translator.
- The **storage** is a plain GPT disk on your own machine: an EFI partition, system, vendor, metadata and a data partition that takes the rest.

One exception worth knowing: a mobile game that refuses to draw on anything but a phone GPU gets a different GL vendor and renderer string on AOPC. That change is made per game, from a file, and it does not change what actually runs.

## What is translated

ARM apps. **Intel Houdini** translates arm64 machine code into x86_64 while the app runs, so an app published only for ARM phones still runs here.

Two paths reach the translator:

- An app with native libraries: ART loads the translator through the native bridge, and the bridge is `libnb.so` - AOPC's own shim, which loads the Intel translator and patches it in memory.
- A native arm64 executable: init registers a binfmt entry at boot, so the kernel hands the file to the translator's runner, `/system/bin/aopchd64`.

There is **no 32-bit ARM path**. Only arm64-v8a is registered, so an app that ships only 32-bit ARM code has nothing to run on.

To see which bridge is active on the running machine:

```sh
getprop ro.dalvik.vm.native.bridge
```

The answer is `libnb.so`. The translator it loads is the unmodified Intel donor, at `/system/lib64/libhoudini.so`.

## What the name means

AOPC comes out of the tree's release config, not from a setting you can change while the system runs. It lands in three build properties - `ro.build.version.codename`, `ro.build.version.all_codenames` and `ro.build.version.known_codenames` - and in the target SDK version that every APEX declares. Because it is baked into the image when the image is built, the name cannot be changed on a running machine: the two halves have to change together, or the system refuses its own packages and sits on the boot animation.

On a phone the platform's codename reads `REL`, because a phone is a release platform. AOPC is a development platform, so its codename reads AOPC.

## Why it matters to you

- An app that ships x86_64 runs natively, at the speed of the machine.
- An app that ships only ARM runs through the translator. It works, but it is slower, and an app that measures its own hardware or its own screen sees something different from a phone.
- There is no virtual machine layer in the way, and no separate installer to step through: firmware, boot loader, kernel, init, framework, desktop: one chain, on your own hardware.
