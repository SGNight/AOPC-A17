# 19 — Per-game GL identity spoofing (Mesa `drirc`)

Android games that ship a mobile-graphics path (mobile-Unity titles) branch on
the GL **vendor and renderer strings** they get back, not on the GPU they are
actually running on. On this port the real GPU is an Intel iGPU, so a title
that refuses anything but an Adreno/Mali string renders magenta or takes its
lowest-quality path.

This page records the shipped mechanism, the eleven Mesa patches it depends on,
and the traps that make it silently do nothing.

**Sources of truth:** the shipped config
`android_17/device/aopc/aopc/drirc/drirc`, the person's own copy in
`/storage/emulated/0/aopc`, the daemon that projects it
(`android_17/device/aopc/aopc/aopc_control.c`), the seed logic in
`android_17/device/aopc/aopc/aopc_seed.sh`, the Mesa patches in
`patches/android/external/mesa3d/0008…0021`, and the measured A/B in
[libhoudini/05-mesa-drirc.md](libhoudini/05-mesa-drirc.md).

**The extension list is copied into every game in the drirc, and the copies are
checked.** Mesa's drirc parser reads a flat file of `device`, `application` and
`option` elements — there is no `profile` and no include, so the list cannot be
written once and shared. The source of truth is
[games-debugging/data/adreno-extension-list.txt](games-debugging/data/adreno-extension-list.txt),
and `tools/check-dric-extensions.py` (run by the precheck) holds every copy to
it: one game edited and eleven left behind is a fault, not a difference.

---

## 1. What ships

| Piece | Where | Role |
|---|---|---|
| `drirc` (XML) | `android_17/device/aopc/aopc/drirc/drirc` → `/system/etc/drirc` | the port's per-package defaults, in the image |
| The person's copy | `/storage/emulated/0/aopc/*.conf` | the editable config: a file manager can open it, a text editor can change it, and the Game Manager writes it |
| The projection | `/data/aopc/dric/*.conf` | the daemon's copy of the person's file: this is the one Mesa parses |
| The daemon | `android_17/device/aopc/aopc/aopc_control.c` | writes the person's folder and projects it into the runtime directory |
| Mesa patches | `patches/android/external/mesa3d/0008…0022` | make `drirc` parse on Android, read the runtime directory, add a per-game GLES version, advertise an unbounded extension list, name the `GL_VERSION` tail, answer `EGL_VENDOR`, replace the extension list outright, answer `EGL_VERSION`, and give the app its own Vulkan identity |
| Build flag | `--sysconfdir /system/etc` in `tools/build-mesa.sh` | bakes `SYSCONFDIR/drirc` so the image's file resolves on-device |

**The order is the whole design.** Mesa parses `/system/etc/drirc` **first**
and the runtime directory **second**, and a later value wins for the option it
names. So the person's file overrides the image's for the games it names and
leaves every other game exactly as the image has it.

**Why there is a projection at all.** The emulated storage is a FUSE mount,
and it is closed to an app without `READ_EXTERNAL_STORAGE` — a game is such an
app, so the game process cannot read `/storage/emulated/0/aopc`. `/data/aopc`
is readable by an app (the port's policy), so the daemon copies the person's
file there and Mesa parses that. The copy is mechanical and it is refreshed
when the source changes, so a file edited with a text editor is picked up too
(within two seconds).

The shipped file currently carries **twelve** packages: `com.rovio.baba` (Angry
Birds 2), `com.nekki.shadowfightarena`, `com.nekki.shadowfight` (Shadow Fight
2), `com.king.candycrushsaga`, `com.innersloth.spacemafia` (Among Us),
`com.activision.callofduty.shooter`, `com.epicgames.fortnite`, and the five
games the module arms and the drirc used to miss: `com.dts.freefiremax`,
`com.supercell.brawlstars`, `com.critical.strike2`,
`com.gamedevltd.modernstrike` and `com.edkongames.mobs` — all spoofed to
vendor `Qualcomm`, renderer `Adreno (TM) 740`. The check
(`tools/check-dric-extensions.py`) holds every copy to the list and reports
every armed game the drirc does not name.

## 2. Why it needs eleven Mesa patches

Stock Mesa cannot do this on Android at all. Each problem is a separate
patch (the rest of the series, 0001–0007 and 0011–0014, is the port's drivers
and its Soong build, not the spoof):

| Patch | Problem it fixes |
|---|---|
| `0008-aopc-enable-xmlconfig-drirc-on-Android.patch` | `meson.build` excludes Android from `use_xmlconfig`, so the `drirc` parser is not even compiled in. The patch drops Android from that exclusion. |
| `0009-aopc-report-the-real-package-name-on-Android.patch` | On Android `getprogname()` returns `app_process` for every app, so `drirc` could never match a package. The patch reads `/proc/self/cmdline` instead. |
| `0010-aopc-match-drirc-apps-ignoring-the-suffix.patch` | Upstream has **no** process-suffix handling, so a `com.pkg:plugin` / `com.pkg:push` process silently misses its own config. The patch truncates at the first `:` before the compare. |
| `0015-aopc-read-the-runtime-drirc-after-the-image-s-on-Android.patch` | On Android, `driParseConfigFiles()` reads either `$DRIRC_CONFIGDIR` **or** `SYSCONFDIR "/drirc"` — an if/else, never a merge. The patch makes Android read the image's file first and the runtime directory second, and ignores the property outright so a stale one cannot skip the image's file. |
| `0016-aopc-a-per-app-force_gles_version-drirc-option.patch` | Mesa has **no** drirc option for the OpenGL ES version: `MESA_GLES_VERSION_OVERRIDE` is an environment variable, and on Android a global property, so it cannot tell one game from another. The patch adds `force_gles_version`, per game, and applies it after the real version is computed. |
| `0017-aopc-advertise-any-number-of-drirc-extension-names.patch` | `mesa_extension_override` kept the names Mesa does not recognise in a fixed array of **16** and dropped the rest with one line on stderr, and it logged every faked name (`MESA: Trying to enable unknown extension: …`). The patch makes the list grow, keeps the order the drirc wrote, and logs nothing. |
| `0018-aopc-a-per-app-force_gl_version_suffix-drirc-option.patch` | `force_gl_vendor` and `force_gl_renderer` name two of the three strings, but `GL_VERSION` still ends in `Mesa 26.3.3 (git-…)` — the one word a title can read to know it is not on a phone. The patch adds `force_gl_version_suffix`, which replaces **only** the vendor-specific tail; the number still comes from `ctx->Version`, so it agrees with `force_gles_version` and with `GL_SHADING_LANGUAGE_VERSION`. |
| `0019-aopc-answer-EGL_VENDOR-from-the-app-s-drirc.patch` | The EGL **driver's** vendor string was hardcoded to "Mesa Project", so a spoofed app told GL one vendor and EGL another: `GL_VENDOR` said "Qualcomm" and `EGL_ANDROID_query_string` said "Mesa Project", and a title that reads both sees a machine that is neither. LibEGL now asks the driver for the app's drirc vendor. The string that reaches the application is the one `EGL_ANDROID_query_string` gives out — the core `eglQueryString(EGL_VENDOR)` is answered by the platform's loader and is "Android" on every Android device, phone or port. |
| `0020-aopc-a-per-app-force_gl_extensions-dric-option.patch` | `mesa_extension_override` **appends** names to the list the driver reports, and it caps what it does not recognise at sixteen; the port needs the driver's list to be **replaced** by the phone's own ninety-eight names, in the phone's order. The patch adds `force_gl_extensions`, which replaces the list outright — a name prefixed with `-` still turns an extension off. |
| `0021-aopc-answer-EGL_VERSION-from-the-app-s-drirc.patch` | The EGL version was whatever the driver computed, so a spoofed app reported one EGL version to GL and another to the host's loader. The patch makes LibEGL answer `EGL_VERSION` from the app's drirc, so the two agree. |
| `0022-aopc-a-per-app-Vulkan-identity-in-the-driver-s-drirc.patch` | The **Vulkan** half answered nothing: the driver's `vkGetInstanceProperties` reported the real device, so a title that asks Vulkan what it is running on got the host's answer while GL got the phone's. The patch gives the app's own Vulkan identity out of the same drirc, so the two halves of the identity agree. |

The third one is the quiet one: without it a PUBG-style title with a
`:push` process runs **unspoofed and reports no error**.

`os_get_option()` (Mesa's Android property reader) resolves
`DRIRC_CONFIGDIR`, and that is exactly the trap: the property makes Mesa read
**only** the directory it names and skip the image's file. Patch 0015 removes
that path from the Android build altogether, so a leftover property can no
longer make Mesa skip the image's file.

## 3. The rules that must not be broken

- **The three identity strings come from one place: the driver.** `force_gl_vendor`,
  `force_gl_renderer` and `force_gl_version_suffix` are answered in `getstring.c`
  and `version.c`, so `glGetString`, a houdini-translated guest, and Unity's own
  `libunity.so` all read the same spoof — they are all asking the same Mesa. The
  suffix replaces the tail only (`OpenGL ES 3.2 V@0610.0 (GIT@5e2a3c1)`); the
  `3.2` still comes from the context, so it cannot disagree with
  `force_gles_version` or with `GL_SHADING_LANGUAGE_VERSION`. Patch 0019 makes
  the **driver's** EGL vendor the same string: libEGL asks the driver for the
  app's drirc entry, so an app with no entry keeps "Mesa Project". What `drirc`
  still does not cover: `EGL_VERSION` (only `"%d.%d"`), and the Vulkan device
  name.
- **There are two EGL vendor strings, and only one of them is the driver's.**
  An application links the **platform's** loader (`/system/lib64/libEGL.so`),
  which owns `eglQueryString` and answers `EGL_VENDOR` with the hardcoded
  `"Android"` (`frameworks/native/opengl/libs/EGL/egl_display.cpp`,
  `sVendorString`). That is not the port's invention: it is what a real phone
  answers too, whatever driver it has. The **driver's** own answer is what
  `EGL_ANDROID_query_string` gives out — `eglQueryStringImplementationANDROID`,
  which the platform loader serves from the string it cached from the driver at
  `eglInitialize`. So the driver is asked for the vendor at init, and the
  platform keeps the answer. The gap patch 0019 closes is the disagreement
  *between* the two: without it, `EGL_ANDROID_query_string` says "Mesa Project"
  while `GL_VENDOR` says "Qualcomm", and a title that reads both sees a
  machine that is neither. **Never measure the EGL vendor through
  `eglQueryString(EGL_VENDOR)` on Android** — it cannot be anything but
  "Android", and a measurement that says otherwise measured the wrong library.
  `tools/eglprobe.c` prints both, and prints the name the
  process presents, because the drirc matches on that.
- **The two sides must read the same conf.** libEGL has no driver name, no
  kernel driver name, no device name and no screen number to give, so its parse
  reads **every** `<device>` section, whatever `driver=`, `kernel_driver=`,
  `device=` or `screen=` says. Bypassing one of those four and not the others
  splits the two sides, and a conf that names a kernel driver would then be
  read by the GL side and skipped by the EGL side — which is exactly the
  disagreement patch 0019 exists to remove. The flag is
  `driConfigFileParseParams::ignoreDeviceFilters`, and it covers all four.
- **The EGL side parses the conf once, and the GL side parses it again.** The
  two parses are microseconds apart in the same process, so they read the same
  files — unless the control daemon's two-second sweep of `/data/aopc/dric`
  lands between them, which needs the person to edit a conf in the same
  millisecond the game starts. A launch that rare can see `EGL_VENDOR` from the
  older file and `GL_VENDOR` from the newer one; it needs a restart to clear.
- **The GL version is per-game, and for some titles it must not be pinned at
  all.** `force_glsl_version` is set per package in the XML. There is **no
  global** GL-version knob in `drirc`, and **300 is not a safe default** — the
  value has to match what the title actually asks for, and some titles cannot
  have one at all. Shadow Fight 2 is the measured case: its intro video is
  drawn by a Unity shader that does not compile when the GLSL version is
  forced, so the game draws Unity's pink "missing shader" quad over the whole
  video. Measured 2026-10-28 on an Intel TGL, `pm clear` before every run:
  forced to **300** → magenta, forced to **310** → magenta, **not forced** →
  the video plays. The identity spoof (vendor + renderer) is harmless; only
  the version pin breaks it, so SF2 pins the identity and leaves the version
  alone. The other titles are measured working with a pin (Candy Crush and
  Bad Piggies render correctly with 300 and 310), so they keep theirs.
  - **The earlier reading of this was wrong and it is worth keeping the
    correction.** A first A/B said 310 was the culprit and 300 was fine.
    That run measured a **warm shader cache**, not the driver: a second run
    without clearing the app's data came back clean, which is exactly the
    trap AGENTS.md warns about. Clear the app's data before believing any
    GLSL result.
- **`driconf` options only affect GL/GLES contexts.** They do **not** touch
  Vulkan. See §5.
- **A name Mesa knows is *enabled*; a name it does not know is only
  *advertised*.** That is the whole difference, and it decides whether a drirc
  line is a string or a feature. A name in `_mesa_extension_table` flips the
  driver's own capability bit; a name outside it is appended to the string, and
  to the indexed list `glGetStringi(GL_EXTENSIONS, i)` enumerates, without
  touching a capability. The eight `GL_QCOM_*` names are all in the second
  group — none is in Mesa's table — so the port's list is text, not a feature.
  Since patch 0017 there is no cap on it (it used to be 16, silently) and
  nothing is logged.
- **An advertised name's entry points are callable, and it is not Mesa that
  makes them so.** The extension names live in the drirc; the functions a game
  asks `eglGetProcAddress` for have different names
  (`GL_QCOM_tiled_rendering` → `glStartTilingQCOM`). On Android the answer
  comes from the **platform's** GLES loader (`/system/lib64/libGLESv2.so`),
  which exports the whole Khronos registry — all nineteen entry points of the
  five advertised extensions that have functions, and four more — with its own
  stubs. `eglGetProcAddress` finds them there (`findBuiltinWrapper()` in
  `frameworks/native/opengl/libs/EGL/egl_platform_entries.cpp`) and never
  asks the driver. Measured 2026-11-17 on the port: `glStartTilingQCOM` comes
  back non-NULL, calling it raises **no** GL error, and a name no registry
  knows (`glNotAnExtensionQCOM`) comes back NULL, so pointer-based feature
  detection keeps working. **A patch that adds a method is not evidence the
  method is reached**: an earlier version of patch 0019 added a stub for these
  names inside Mesa's own `eglGetProcAddress`, and the platform's loader
  answered every one of them first, so the stub never ran. It was removed
  rather than kept as decoration.
- **The spoof is per process, for a package that has an entry.** `xmlconfig.c`
  matches the name that patch 0009 reads out of `/proc/self/cmdline` against
  `executable=`, so SurfaceFlinger, SystemUI and launcher3 — none of which has
  an `<application>` entry — keep the Intel strings, and the port's own UI is
  never spoofed. The one scope wider than a package is the **process**: the
  extension list is installed once per process, from the first GL context it
  creates, and every later context in that process keeps it.
  **The name has to be a bare name.** The zygote gives every app it starts an
  `argv[0]` of the package name alone, but a program started from a shell keeps
  the path it was called with, and `xmlconfig.c` compares the whole string:
  `/data/local/tmp/com.rovio.baba` does not match an entry that says
  `com.rovio.baba`, and the process keeps the driver's own strings with no
  error anywhere. A measurement that says "the drirc does not apply" has to
  rule this out first — print the name, or set `MESA_PROCESS_NAME`, which
  overrides the lookup outright (`os_get_option` reads the environment before
  the Android property).
- **A malformed `<pkg>.conf` must not break other apps.** The parser skips,
  it does not abort. A file missing its `<?xml …?>` header is skipped.

## 4. The two files, and the order they are read in

There are two files in force, and one order.

**`/system/etc/drirc`** is in the image and holds the port's defaults. Mesa
finds it because the build sets `--sysconfdir /system/etc`, so
`SYSCONFDIR "/drirc"` is `/system/etc/drirc`.

**`/storage/emulated/0/aopc`** is the person's own copy, and it is where the
editing happens: the Game Manager's Graphics card writes it, and a person can
open it with any file manager and change it with any text editor.

Mesa parses the image's file first and the runtime directory second (patch
0015). A later parse overwrites an earlier one for the option it names —
`parseOptConfAttr()` calls `parseValue()` on the option's cached value — so
the person's file overrides the image's for the games it names, and every
other game keeps the image's entry.

**An empty value is a value.** The person's file can cancel what the image's
file set: `force_gl_renderer=""` leaves the renderer alone (Mesa only uses a
non-empty string as an override), and `force_glsl_version=0` means "no pin"
(Mesa only applies the option when it is greater than zero). That is how a
game gets the image's identity without the image's GLSL pin.

There used to be a third arrangement: `aopc_seed.sh` seeded
`/data/aopc/dric/aopc.conf` from `/system/etc/drirc` at every boot and pointed
Mesa at it with `debug.mesa.drirc.configdir`, so the config could be edited on
a read-only system. That is gone, for three measured reasons.

**Trap 1 — the redirect REPLACES, it does not merge.** `xmlconfig.c` is an
if/else with no merge, and `parseConfigDir` returns *silently* when
`scandir` fails. Pointing `debug.mesa.drirc.configdir` at a missing or empty
directory therefore **silently unspoofs every game** — strictly worse than
the shipped file.

**Trap 2 — directory permissions, not file permissions.** Mesa's
`parseConfigDir` needs **READ** on the directory, and it fails silently
without it, so the dir was `0755` (not `0771`). The **parent** needs `0755`
too: `mkdir -p` creates `/data/aopc` under the init service's `077` umask, and
a `0700` parent denies the search bit, so a game (`untrusted_app`, non-root)
cannot even traverse into `dric/` — verified 2026-10-16 as `Invalid argument`
from `ls`, and it left **every game silently unspoofed**.

**Trap 3 — two answers to one question.** With a copy in `/data` and the
original in `/system`, "what does this game see?" had two possible answers,
and only one of them was in the image. The seed was also deliberately **not**
auto-refreshed, so a revised image kept running the old values and the only
sign was a `dric seed stale: …` line in the log.

**Trap 4 — the property is still the trap it was.** A leftover
`debug.mesa.drirc.configdir` from an older image silently unspoofs every game,
because the property makes Mesa read *only* that directory. Patch 0015 ignores
the property on Android, so it cannot do that any more, and
`aopc_mesa_debug.sh` still reports it and warns when it is set, because a
leftover property on an *older* image still does.

**Editing the config now means editing `/storage/emulated/0/aopc`** — with the
Game Manager's Graphics card, or with a text editor. The image's file is the
port's default layer and is changed by rebuilding the image.

## 5. The Vulkan trap (why the earlier A/B was invalid)

`vulkan.pastel` (SwiftShader — a **CPU** rasterizer) used to be in
`PRODUCT_PACKAGES`. Every Vulkan-capable game therefore mapped
`vulkan.pastel.so` and never touched Mesa's GL path at all, which made the
whole `driconf` spoof **inert**. `force_gl_vendor`, `force_gl_renderer`,
`force_glsl_version` and `mesa_extension_override` were all being ignored by
anything running through Vulkan.

`vulkan.pastel` is now **not installed** (`device.mk`), so no Vulkan HAL
exists and apps fall back to Mesa GLES on the real Intel GPU. `vulkan.nouveau`
stays for the NVIDIA GRUB entry. `ro.hardware.vulkan` still reads `pastel`;
the dlopen misses and `ro.board.platform` is empty, so the fallback misses
too.

Consequence for anyone re-running an experiment: a conclusion drawn while
SwiftShader Vulkan was installed is **not evidence** about the GL path.

## 6. The measured A/B (2026-10-25)

A five-way A/B on the translated Unity title (baseline, no-QCOM-ext, Adreno
540, Adreno 630, no entry at all) measured `ctxRead`, RSS and the main-thread
PC: **no effect whatsoever** — identical across all five.

Two things follow:

1. The spoof changes the **reported identity**, not the rendering path. It
   is a compatibility gate, not a performance lever.
2. This A/B **retires** the earlier "extension A/B was a no-op" claim, which
   had been taken while SwiftShader Vulkan still masked every GL path.

Full numbers: [libhoudini/05-mesa-drirc.md](libhoudini/05-mesa-drirc.md).

## 7. Adding a package

**For a person, on the device:** the Game Manager's game page has a
**Graphics** card under the launch card. It sets the vendor, the renderer, the
OpenGL ES version (2.0 / 3.0 / 3.1 / 3.2, default 3.2), the GLSL version and
the extension list for that one game, and writes them to
`/storage/emulated/0/aopc/aopc.conf`. The change is in force the next time
that game starts.

**For the port's own defaults:** append one
`<application name="…" executable="<package>">` block to
`android_17/device/aopc/aopc/drirc/drirc`, with the XML header intact, and
rebuild the image.

In both cases:

1. `force_gl_vendor`, `force_gl_renderer` and `force_gl_version_suffix` are the
   identity the title wants (an empty value keeps Mesa's own), and
   `force_glsl_version` is the version it actually needs — or
   **not forced** when the title cannot cope with a pin (Shadow Fight 2, §3).
   A GLSL version of 0 is how "not forced" is written.
2. `force_gl_extensions` names the extensions the title must see, and it **replaces**
   the list rather than adding to it (the port's own option, Mesa patch 0020: the
   older `mesa_extension_override` appends, so a game that reads the list sees Mesa's
   own names first). A name Mesa knows is switched on as a capability; one it does
   not know is only advertised, with its entry points answered by the no-op stub of
   patch 0019. A name with a `-` in front turns an extension **off**.
3. The OpenGL ES version is this port's own option (`force_gles_version`).
   Forcing it **up** is the dangerous direction: a game that asked for 3.0 and
   is told 3.2 may use features it does not have. Measured 2026-11-06:
   `force_gles_version=20` for `com.gamedevltd.modernstrike` makes the game
   refuse to start with "Your device does not match the hardware requirements
   of this application" — which is the proof that the per-game entry reaches
   the game.
4. Verify the app really took the spoof, not just that the process started:
   `dumpsys SurfaceFlinger | grep GLES` prints the GL identity of the
   compositor's own context, which is a text observable for the whole chain
   (measured 2026-11-06: `GLES: AOPCVendor, AOPC Probe Renderer, OpenGL ES
   3.0` with a `force_gles_version=30` entry in the runtime file).
6. If the game shows a **uniform magenta screen**, it is not the spoof:
   Unity draws its `Default-Pink` when a shader or a resource is missing.
   Check the GLSL version first (§3) — and clear the app's data first, or the
   warm shader cache will tell you the opposite — then the libhoudini blob
   (`tools/check-houdini-blob.sh`), and only then the graphics driver.
   For that last step there are four trace scripts, in the order they were
   used on 2026-10-28: `tools/frida/mesa-gralloc-import-trace.js` (what the DRI
   frontend is told about the video buffer — fourcc, plane offsets and
   strides), `tools/frida/mesa-yuv-vk-trace.js` (the Vulkan-side image creation
   and its layout), `tools/frida/mesa-gbm-bo-trace.js` (the gralloc buffer
   geometry) and `tools/frida/gl-video-texture-trace.js` (what the game does with
   the resulting texture). They are Frida scripts: `frida -U`, attach to the
   running app, and be early — the counter and the first frames are gone in
   the first second.

## 8. The rules a file has to keep

Mesa reads the `drirc` with expat, and expat **stops at the first thing it cannot
read**. An option whose value is not a number is not refused either: it is read as the
number in front of it. So a file is not "read with a warning" — it is read up to the
mistake, and everything after it is not in force.

| Rule | What Mesa does without it |
|---|---|
| the file is XML that expat reads to the end | the entries after the mistake are not in force |
| every `<application>` names its program | an application with no `executable` is given to **every** program |
| the name has no colon in it | Mesa cuts the *process* name at its colon, so a colon here matches nothing |
| every `<option>` is inside an `<application>` | an option outside one is given to **every** program |
| a version is a plain decimal number | Mesa reads it with `strToI` and a base of zero: `032` is 26, `0x20` is 32, `3.2` is 3 |
| a string is at most 1024 characters | Mesa cuts it there, without a word |
| an extension name starts with `GL_` | Mesa reports it to the game as an unknown extension |

The Game Manager enforces these before it writes, and it refuses to write over a file
that breaks one of them. The file is in the person's own storage, so the way to fix it
is a text editor — the app says which rule was broken and where the file is.

The rules were **measured**, not read off the source and hoped for.
`aopc-keymapper/app/tests/DricMesaTest.java` puts a file through **Mesa's own parser**
(Mesa's `src/util/xmlconfig.c`, built for the host by `tools/host-tests/build-dric-probe.sh`)
and compares what Mesa made of it with what the file says. That is the shape of Mesa's
own test for the same thing (`src/util/tests/xmlconfig.cpp`). The octal `032` and the
"an application with no executable is given to every program" rule were both found that
way, not by reading.

## 9. The measured GLSL pin (2026-11-06)

`tools/dric-gl-version-ab.sh` A/B'd the GLSL version for
`com.gamedevltd.modernstrike` on the device, each run with the app's data cleared
(a warm shader cache fakes a pass):

| `force_glsl_version` | the frame | what it means |
|---|---|---|
| 300 | mean (255, 0, 255), spread 0 | Unity's magenta failure screen |
| 320 | mean (127, 136, 134), spread 115 | rendering |
| 0 (not forced) | mean (127, 136, 135), spread 115 | rendering |

A pin overrides a shader's own `#version`, so a pin that does not match what the
title's shaders were written for is a magenta screen and nothing else. This is the
Shadow Fight 2 failure of §3, measured on a second title — and the reason the Graphics
card leaves the GLSL version alone by default and follows the OpenGL ES version only
when the person asks for it.
