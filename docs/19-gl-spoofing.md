# Per-game GL identity spoofing with Mesa drirc

Mobile Unity titles commonly branch on the GL vendor and renderer strings rather than the GPU they run on. On an x86_64 PC with an Intel iGPU, a title that expects an Adreno or Mali string may render magenta or select its lowest-quality path. AOPC spoofs the GL and Vulkan identity per package through Mesa's `drirc` mechanism.

This page covers the shipped configuration, the required Mesa patches, and the failure modes that make the spoof silently ineffective.

Sources of truth:

- Shipped configuration: `android_17/device/aopc/aopc/drirc/drirc`
- Editable user copy: `/storage/emulated/0/aopc`
- Daemon that projects it: `android_17/device/aopc/aopc/aopc_control.c`
- Seed logic: `android_17/device/aopc/aopc/aopc_seed.sh`
- Mesa patches: `patches/android/external/mesa3d/0001…0013`
- Measured A/B: [libhoudini/05-mesa-drirc.md](libhoudini/05-mesa-drirc.md)

The extension list is copied into every game's drirc entry and the copies are checked. Mesa's drirc parser reads a flat file of `device`, `application`, and `option` elements; it has no `profile` or include mechanism, so the list cannot be shared. The source of truth is [games-debugging/data/adreno-extension-list.txt](games-debugging/data/adreno-extension-list.txt). `tools/check-dric-extensions.py`, run by precheck, verifies every copy: editing one game and leaving eleven copies behind is treated as a fault.

## What ships

| Piece | Location | Role |
|---|---|---|
| `drirc` (XML) | `android_17/device/aopc/aopc/drirc/drirc` -> `/system/etc/drirc` | AOPC's per-package defaults in the image |
| User copy | `/storage/emulated/0/aopc/*.conf` | Editable configuration: a file manager can open it, a text editor can change it, and Game Manager writes it |
| Projection | `/data/aopc/dric/*.conf` | The daemon's copy, which is what Mesa parses |
| Daemon | `android_17/device/aopc/aopc/aopc_control.c` | Writes the user folder and projects it into the runtime directory |
| Mesa patches | `patches/android/external/mesa3d/0001…0013` | Make `drirc` parse on Android, read the runtime directory, add per-game GLES version, advertise an unbounded extension list, set the `GL_VERSION` tail, answer `EGL_VENDOR` and `EGL_VERSION`, replace the extension list, and give the app its own Vulkan identity and device type across ANV, RADV, and NVK |
| Build flag | `--sysconfdir /system/etc` in `tools/build-mesa.sh` | Bakes `SYSCONFDIR/drirc` so the image's file resolves at runtime |

The parse order is part of the design. Mesa parses `/system/etc/drirc` first and the runtime directory second. A later value wins for the option it names, so the user's file overrides the image defaults for the games it names and leaves other games as the image defines them.

A projection is needed because emulated storage is a FUSE mount and is closed to apps without `READ_EXTERNAL_STORAGE`. A game cannot read `/storage/emulated/0/aopc`. `/data/aopc` is readable by apps under AOPC's policy, so the daemon copies the user's file there for Mesa. The copy is mechanical and refreshes when the source changes, so a file edited in a text editor is picked up within two seconds.

The shipped file currently names twelve packages, all spoofed to vendor `Qualcomm` and renderer `Adreno (TM) 740`:

- `com.rovio.baba` (Angry Birds 2)
- `com.nekki.shadowfightarena`
- `com.nekki.shadowfight` (Shadow Fight 2)
- `com.king.candycrushsaga`
- `com.innersloth.spacemafia` (Among Us)
- `com.activision.callofduty.shooter`
- `com.epicgames.fortnite`
- `com.dts.freefiremax`
- `com.supercell.brawlstars`
- `com.critical.strike2`
- `com.gamedevltd.modernstrike`
- `com.edkongames.mobs`

`tools/check-dric-extensions.py` verifies every extension copy and reports any armed game the drirc does not name.

## Required Mesa patch series

Stock Mesa cannot implement this spoof on Android. Most patches in the series are unrelated to spoofing: `0001`–`0007`, `0009`, `0011`, and `0012` cover drivers, the Soong build, a zink fix, and bookkeeping. The spoof-specific patches are:

| Patch | Problem fixed |
|---|---|
| `0005-aopc-the-driver-reads-the-app-s-own-name-out-of-Android.patch` | On Android, `getprogname()` returns `app_process` for every app, so `drirc` could never match a package. The patch reads `/proc/self/cmdline` instead. |
| `0008-aopc-bring-AOSP-s-Soong-conversion-across-to-26-3-3.patch` | The Android build enables `xmlconfig` (the `drirc` parser) and ships the Soong rules that compile it in. |
| `0010-aopc-the-app-s-own-identity-in-the-driver-s-drirc.patch` | Implements the per-app identity. It matches an app while ignoring its `:suffix` process suffix (upstream had no suffix handling, so `com.pkg:plugin` or `com.pkg:push` processes silently missed their own config). On Android it reads the image file first and the runtime directory second and removes the `DRIRC_CONFIGDIR`/`debug.mesa.drirc.configdir` path that would replace the image file instead of merging. It adds per-app `force_gles_version`, `force_gl_version_suffix` (replaces only the `GL_VERSION` tail, not the version number), `force_gl_extensions` (replaces the extension list outright), and an unbounded extension-name list (the old fixed array of 16 is gone, and faked names are not logged). It answers `EGL_VENDOR` and `EGL_VERSION` from the app's drirc entry. It also gives the driver's Vulkan properties the app's vendor, device id/name, and driver version/id/name/info from the same entry. |
| `0013-aopc-the-Vulkan-identity-options-are-common-to-every.patch` | The Vulkan identity fields were Intel-only and had no device-type option. The patch moves all eight options, including `force_vk_device_type`, into the common Vulkan drirc table and applies them in ANV, RADV, and NVK, so Vulkan and GL agree on every driver. |

The suffix rule is easy to miss: without it, a PUBG-style title with a `:push` process runs unspoofed with no error.

`os_get_option()` (Mesa's Android property reader) resolves `DRIRC_CONFIGDIR`. That property makes Mesa read only the directory it names and skip the image file. Patch 0010 removes that path from the Android build, so a leftover property can no longer make Mesa skip `/system/etc/drirc`.

## Invariants

### Identity strings come from the driver

`force_gl_vendor`, `force_gl_renderer`, and `force_gl_version_suffix` are answered in `getstring.c` and `version.c`. `glGetString`, a Houdini-translated guest, and Unity's own `libunity.so` all read the same Mesa. The suffix replaces only the tail (`OpenGL ES 3.2 V@0610.0 (GIT@5e2a3c1)`). The `3.2` still comes from the context, so it cannot disagree with `force_gles_version` or `GL_SHADING_LANGUAGE_VERSION`.

Patch 0010 makes the driver's EGL vendor and EGL version report the same strings. libEGL asks the driver for the app's drirc entry, so an app without an entry keeps "Mesa Project" and the driver's own version.

The eight Vulkan identity fields (vendor, device id, device type, driver version, driver id, device name, driver name, and driver info) come from the same app entry. Patch `0010` covers ANV; patch `0013` makes all eight options common to ANV, RADV, and NVK. `force_vk_device_type` uses `-1` (outside the valid `0..4` range) to leave the driver's value alone. The shipped drirc sets `1` (integrated GPU) for the Adreno 740 tablet identity.

### Two EGL vendor strings, only one from the driver

An application links the platform's loader (`/system/lib64/libEGL.so`), which owns `eglQueryString` and answers `EGL_VENDOR` with the hardcoded `"Android"` (`frameworks/native/opengl/libs/EGL/egl_display.cpp`, `sVendorString`). That is standard Android behavior, not an AOPC change: a real phone reports the same regardless of driver.

The driver's own answer comes from `EGL_ANDROID_query_string` (`eglQueryStringImplementationANDROID`), which the platform loader serves from the string cached from the driver at `eglInitialize`. Patch 0010 closes the disagreement between the two: without it, `EGL_ANDROID_query_string` reported "Mesa Project" while `GL_VENDOR` reported "Qualcomm".

Never measure the EGL vendor through `eglQueryString(EGL_VENDOR)` on Android; it can only return "Android". A measurement that reports otherwise queried the wrong library. `tools/eglprobe.c` prints both strings and the process name, which is what the drirc matches.

### Both sides must read the same config

libEGL has no driver name, kernel driver name, device name, or screen number. Its parse therefore reads every `<device>` section regardless of `driver=`, `kernel_driver=`, `device=`, or `screen=`. Bypassing only some of those filters splits the two sides: a config naming a kernel driver would be read by the GL side and skipped by the EGL side, recreating the disagreement patch 0010 removes. The flag is `driConfigFileParseParams::ignoreDeviceFilters`, and it covers all four.

The EGL side parses the config once and the GL side parses it again. The parses are microseconds apart in the same process and normally read the same files. If the control daemon's two-second sweep of `/data/aopc/dric` lands between them (requiring the user to edit a config in the same millisecond a game starts), a launch can see `EGL_VENDOR` from the older file and `GL_VENDOR` from the newer one. A restart clears it.

### GL version is per game and sometimes must not be pinned

`force_glsl_version` is set per package in the XML. There is no global GL-version knob in `drirc`, and `300` is not a safe default. The value must match what the title actually asks for, and some titles cannot have a pin at all.

Shadow Fight 2 is the measured case. Its intro video is drawn by a Unity shader that fails to compile when the GLSL version is forced, drawing Unity's pink missing-shader quad over the whole video. Measured 2026-10-28 on an Intel TGL with `pm clear` before each run:

| Setting | Result |
|---|---|
| `force_glsl_version=300` | Magenta |
| `force_glsl_version=310` | Magenta |
| Not forced | Video plays |

The vendor and renderer spoof is harmless; only the version pin breaks it. Shadow Fight 2 pins the identity and leaves the version unset. Other titles measured working with a pin (Candy Crush and Bad Piggies render correctly with 300 and 310) keep their pins.

An earlier A/B concluded 310 was the culprit and 300 was fine. That run measured a warm shader cache, not the driver: a second run without clearing app data came back clean. Clear app data before trusting any GLSL result.

The GL-only `driconf` options do not affect Vulkan. Vulkan identity fields are applied separately in the Vulkan drivers by patch `0013`.

### Known extensions are enabled; unknown ones are advertised

A name in `_mesa_extension_table` flips the driver's capability bit. A name outside the table is appended to the string and to the indexed list `glGetStringi(GL_EXTENSIONS, i)` enumerates, without changing a capability. None of the eight `GL_QCOM_*` names is in Mesa's table, so AOPC's list is text, not a feature. Since patch 0010 there is no length cap (previously 16, silently) and nothing is logged.

The entry points for an advertised extension name come from the platform's GLES loader (`/system/lib64/libGLESv2.so`), not Mesa. Extension names live in the drirc; functions a game asks `eglGetProcAddress` for have different names (`GL_QCOM_tiled_rendering` -> `glStartTilingQCOM`). The platform loader exports the whole Khronos registry, including all nineteen entry points of the five advertised extensions that have functions, plus four more, using its own stubs. `eglGetProcAddress` finds them through `findBuiltinWrapper()` in `frameworks/native/opengl/libs/EGL/egl_platform_entries.cpp` and never asks the driver.

Measured 2026-11-17 on AOPC: `glStartTilingQCOM` returns non-NULL, calling it raises no GL error, and an unknown name (`glNotAnExtensionQCOM`) returns NULL, so pointer-based feature detection still works. An earlier version of patch 0010 added a stub for these names inside Mesa's own `eglGetProcAddress`; the platform loader answered every one first, so the Mesa stub never ran and was removed.

### Scope is per process with a package entry

`xmlconfig.c` matches the name patch 0005 reads from `/proc/self/cmdline` against `executable=`. SurfaceFlinger, SystemUI, and launcher3 have no `<application>` entry, so they keep the Intel strings and AOPC's UI is never spoofed.

The extension list is installed once per process from the first GL context created; later contexts in that process keep it.

The name must be a bare package name. The zygote starts apps with `argv[0]` set to the package name, but a program started from a shell keeps the path it was invoked with, and `xmlconfig.c` compares the whole string. `/data/local/tmp/com.rovio.baba` does not match `com.rovio.baba`, and the process keeps the driver's strings with no error. If a measurement suggests the drirc is not applying, rule this out first by printing the name or setting `MESA_PROCESS_NAME`, which overrides the lookup (`os_get_option` reads the environment before the Android property).

A malformed `<pkg>.conf` must not break other apps. The parser skips invalid files rather than aborting; a file missing its `<?xml …?>` header is skipped.

## Files and parse order

Two sources are in force, parsed in one order.

`/system/etc/drirc` is in the image and holds AOPC's defaults. Mesa finds it because the build sets `--sysconfdir /system/etc`, so `SYSCONFDIR "/drirc"` resolves to `/system/etc/drirc`.

`/storage/emulated/0/aopc` is the user's editable copy. Game Manager's Graphics card writes it, and any file manager or text editor can edit it.

Mesa parses the image file first and the runtime directory second (patch 0010). A later parse overwrites an earlier value for the option it names through `parseOptConfAttr()` and `parseValue()`. The user's file overrides the image for the games it names; other games keep the image entry.

An empty value is a value. The user's file can cancel what the image sets: `force_gl_renderer=""` leaves the renderer alone (Mesa only overrides with a non-empty string), and `force_glsl_version=0` means "no pin" (Mesa applies the option only when greater than zero). That is how a game gets the image's identity without the image's GLSL pin.

### Removed redirect arrangement

An older design had `aopc_seed.sh` seed `/data/aopc/dric/aopc.conf` from `/system/etc/drirc` at every boot and point Mesa at it with `debug.mesa.drirc.configdir`, allowing edits on a read-only system. It was removed for measured reasons.

- The redirect replaces rather than merges. `xmlconfig.c` is an if/else with no merge, and `parseConfigDir` returns silently when `scandir` fails. Pointing `debug.mesa.drirc.configdir` at a missing or empty directory silently unspoofs every game.
- Directory permissions matter, not just file permissions. Mesa's `parseConfigDir` needs READ on the directory and fails silently without it, so the directory was `0755`, not `0771`. The parent also needs `0755`: `mkdir -p` created `/data/aopc` under the init service's `077` umask, and a `0700` parent denies the search bit, so a game (`untrusted_app`, non-root) could not traverse into `dric/`. Verified 2026-10-16 as `Invalid argument` from `ls`, leaving every game unspoofed.
- Two copies produced two answers to "what does this game see?", only one of which was in the image. The seed was also not auto-refreshed, so a revised image kept running old values, with only a `dric seed stale: …` log line.
- A leftover `debug.mesa.drirc.configdir` from an older image still broke spoofing. Patch 0010 ignores the property on Android so it cannot, and `aopc_mesa_debug.sh` still reports and warns when it is set.

Edit `/storage/emulated/0/aopc` through Game Manager's Graphics card or a text editor. Change the image defaults by editing the shipped drirc and rebuilding the image.

## Vulkan trap

`vulkan.pastel` (SwiftShader, a CPU rasterizer) used to be in `PRODUCT_PACKAGES`. Vulkan-capable games mapped `vulkan.pastel.so` and never reached Mesa's GL path, making the `driconf` spoof inert. `force_gl_vendor`, `force_gl_renderer`, `force_glsl_version`, and `mesa_extension_override` were all ignored by anything using Vulkan.

`vulkan.pastel` is no longer installed (`device.mk`), so there is no Vulkan HAL and apps fall back to Mesa GLES on the Intel GPU. `vulkan.nouveau` remains for the NVIDIA GRUB entry. `ro.hardware.vulkan` still reads `pastel`; the dlopen misses and `ro.board.platform` is empty, so the fallback misses too.

Any experiment run while SwiftShader Vulkan was installed is not evidence about the GL path.

## Measured A/B (2026-10-25)

A five-way A/B on a translated Unity title (baseline, no-QCOM-ext, Adreno 540, Adreno 630, no entry) measured `ctxRead`, RSS, and main-thread PC: identical across all five.

Two conclusions:

1. The spoof changes the reported identity, not the rendering path. It is a compatibility gate, not a performance feature.
2. This A/B retires the earlier "extension A/B was a no-op" claim, which was taken while SwiftShader Vulkan masked every GL path.

Full numbers: [libhoudini/05-mesa-drirc.md](libhoudini/05-mesa-drirc.md).

## Adding a package

On AOPC, Game Manager's game page has a **Graphics** card under the launch card. It sets the vendor, renderer, OpenGL ES version (2.0, 3.0, 3.1, 3.2; default 3.2), GLSL version, and extension list for that game, and writes them to `/storage/emulated/0/aopc/aopc.conf`. The change applies the next time that game starts.

For AOPC's defaults, append an `<application name="…" executable="<package>">` block to `android_17/device/aopc/aopc/drirc/drirc`, keep the XML header intact, and rebuild the image.

In either case:

1. `force_gl_vendor`, `force_gl_renderer`, and `force_gl_version_suffix` are the identity the title expects. An empty value keeps Mesa's own. `force_glsl_version` is the version the title actually needs, or not forced when the title cannot cope with a pin (Shadow Fight 2). A GLSL version of `0` means not forced.
2. `force_gl_extensions` names the extensions the title must see. It replaces the list rather than adding to it (patch 0010's option; the older `mesa_extension_override` appends, so a game sees Mesa's own names first). A name Mesa knows is switched on as a capability; an unknown name is only advertised, with entry points answered by the platform GLES loader's no-op stubs. A name prefixed with `-` turns an extension off.
3. The OpenGL ES version is AOPC's own `force_gles_version` option. Forcing it upward is dangerous: a game that asked for 3.0 and is told 3.2 may use features it does not have. Measured 2026-11-06: `force_gles_version=20` for `com.gamedevltd.modernstrike` makes the game refuse to start with "Your device does not match the hardware requirements of this application", proving the per-game entry reaches the game.
4. Verify the app received the spoof, not just that the process started. `dumpsys SurfaceFlinger | grep GLES` prints the GL identity of the compositor's own context, a text observable for the entire chain. Measured 2026-11-06: `GLES: AOPCVendor, AOPC Probe Renderer, OpenGL ES 3.0` with a `force_gles_version=30` entry in the runtime file.
5. If a game shows a uniform magenta screen, check the GLSL version first. Clear app data first or a warm shader cache will mislead. Then check the libhoudini blob (`tools/check-houdini-blob.sh`), then the graphics driver. For the driver, there are four trace scripts in order of use on 2026-10-28:
   - `tools/frida/mesa-gralloc-import-trace.js`: what the DRI frontend is told about the video buffer (fourcc, plane offsets, strides)
   - `tools/frida/mesa-yuv-vk-trace.js`: Vulkan-side image creation and layout
   - `tools/frida/mesa-gbm-bo-trace.js`: gralloc buffer geometry
   - `tools/frida/gl-video-texture-trace.js`: what the game does with the resulting texture

   These are Frida scripts: use `frida -U`, attach to the running app, and attach early because the counter and first frames are gone within the first second.

## Drirc file rules

Mesa reads the drirc with expat, and expat stops at the first error. A non-numeric option value is also accepted as the leading number. A file is therefore read up to the mistake, and everything after it is not in force.

| Rule | Mesa behavior without it |
|---|---|
| The file is XML that expat reads to the end | Entries after the error are not in force |
| Every `<application>` names its program | An application without `executable` applies to every program |
| The name has no colon | Mesa cuts the process name at its colon, so a colon matches nothing |
| Every `<option>` is inside an `<application>` | An option outside one applies to every program |
| A version is a plain decimal number | Mesa parses with `strToI` and base zero: `032` is 26, `0x20` is 32, `3.2` is 3 |
| A string is at most 1024 characters | Mesa truncates silently |
| An extension name starts with `GL_` | Mesa reports it as an unknown extension |

Game Manager enforces these rules before writing and refuses to overwrite a file that breaks one. The file is in user storage, so a text editor can fix it; the app reports which rule was broken and where the file is.

The rules were measured, not inferred. `aopc-keymapper/app/tests/DricMesaTest.java` runs files through Mesa's own parser (`src/util/xmlconfig.c`, built for the PC by `tools/host-tests/build-dric-probe.sh`) and compares Mesa's reading with the file's intent. This mirrors Mesa's own test (`src/util/tests/xmlconfig.cpp`). The octal `032` behavior and the "application without executable applies to every program" rule were discovered that way.

## Measured GLSL pin (2026-11-06)

`tools/dric-gl-version-ab.sh` A/B'd the GLSL version for `com.gamedevltd.modernstrike` on the system, with app data cleared before each run:

| `force_glsl_version` | Frame | Meaning |
|---|---|---|
| 300 | Mean (255, 0, 255), spread 0 | Unity magenta failure screen |
| 320 | Mean (127, 136, 134), spread 115 | Rendering |
| 0 (not forced) | Mean (127, 136, 135), spread 115 | Rendering |

A pin overrides a shader's own `#version`, so a mismatched pin produces a magenta screen. This repeats the Shadow Fight 2 failure on a second title and is why the Graphics card leaves the GLSL version unset by default and only follows the OpenGL ES version when requested.
