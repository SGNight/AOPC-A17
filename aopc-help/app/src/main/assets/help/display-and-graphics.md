## Which cards are supported

The graphics stack is **Mesa**, and one image covers both Intel and AMD.

- **Intel** integrated graphics run on `iris`.
- **AMD** cards run on `radeonsi`.
- **NVIDIA** cards run on `nouveau`.
- `virgl` is for a virtual GPU, `softpipe` is the software fallback, and `zink` puts OpenGL on top of Vulkan.

Every one of these is built into the same driver library. Nothing is chosen at build time by the vendor of your card: the loader looks at the PCI ID at run time and picks the driver, and the memory allocator picks its backend from the name of the kernel driver that claimed the card. That is why the same stick boots on an Intel laptop and on an AMD workstation.

## How the card is chosen at boot

A small script runs before the framework starts — during early init, and it holds init up while it decides. It looks at which kernel driver has actually claimed the card (`i915`, `xe`, `amdgpu`, `nouveau`) and publishes what it found.

On a hybrid machine the choice follows the panel: a laptop's screen hangs off the integrated part, so the integrated card is preferred. A desktop with a discrete card driving the monitor inverts that, and there the discrete card is the one to pick.

The boot menu carries the choice as well. Alongside the default entry there is an **OpenGL** entry, an **NVIDIA GPU** entry and an **AMD GPU** entry. The GPU-specific entries ask for render offload: the card with no connectors at all does the rendering, and the card with the screen keeps scanning out.

## Seeing which driver is running

```sh
dumpsys SurfaceFlinger | grep GLES
cat /sys/kernel/debug/dri/0/name
```

On the port itself, from the terminal, the same two answers with root:

```
su 0 sh -c 'dumpsys SurfaceFlinger | grep -E "GLES|renderer"'
su 0 sh -c 'cat /sys/kernel/debug/dri/0/name'
su 0 sh -c 'cat /sys/class/drm/card*/device/uevent'
```

The first prints the GL identity the compositor is using; on AMD it should name `radeonsi`, on NVIDIA `nouveau`. The second prints the kernel driver that bound the card. `modetest -c` lists the connectors and the modes.

One trap when you read a value yourself: the platform's EGL loader answers `eglQueryString(EGL_VENDOR)` with the fixed string `Android`, on every Android device, phone or port. A measurement that says otherwise measured the wrong library.

## The identity a game is told

Many mobile games decide what to draw from the graphics vendor and renderer strings they are given, and refuse anything that is not a phone's answer. On this port a set of games is told it is running on a **Qualcomm Adreno (TM) 740** — Angry Birds 2, Shadow Fight 2 and Shadow Fight Arena, Candy Crush Saga, Among Us, Call of Duty Mobile, Fortnite, Free Fire Max, Brawl Stars, Critical Strike 2, Modern Ops and Mob Control.

The change is a **reported identity, not a different rendering path**. A five-way comparison on a translated Unity title found no effect at all on the game's memory, its frame time and its main-thread cost. It is a compatibility gate, not a performance lever.

Two files are in force, in one order. The image carries `/system/etc/drirc`; your own copy is `/storage/emulated/0/aopc/*.conf`. Mesa reads the image's file first and your file second, and a later value wins for the option it names. Your copy is yours to edit: open it with any file manager, change it with any text editor, and the port's daemon copies it into the place Mesa reads within a couple of seconds. The copy has to be projected because the shared storage is closed to a game that has not asked for permission to read it.

The Games Manager used to carry a Graphics card for this. That card was removed on 2026-12-10, so the file is the route now.

## Traps when you edit it

- **Raising the OpenGL ES version is the dangerous direction.** A game that asked for 3.0 and is told 3.2 can refuse to start, with the message that the device does not meet the hardware requirements.
- **A pinned GLSL version can give a uniform magenta screen.** That is the game's own "missing shader" colour, and it is a version problem rather than a missing driver.
- **A warm shader cache can make a broken file look like it works.** Clear the game's data before you believe any result.

## Not yet

- The AMD and NVIDIA paths are built into the image but were **not verified on that hardware** as of the roadmap's last revision in October 2026. Intel is the path that was measured.
- The **software Vulkan** fallback is not installed. An app that goes through Vulkan finds no Vulkan driver and falls back to Mesa's OpenGL on your real GPU.
