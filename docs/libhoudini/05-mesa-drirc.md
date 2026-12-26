# 05 — Mesa, `drirc`, and the GPU-identity experiments

The user-visible request was: *change the drirc OpenGL/GLSL version, remove
the fake QCOM extensions, and switch to an older Adreno.* All three were
implemented and measured. The result is a **clean negative**: none of them
changes the splash freeze, because the freeze is upstream of rendering.

## 1. Where the effective config actually lives

**Now: in one place — `/system/etc/drirc`.** It is the compiled-in
`SYSCONFDIR` (the string is present in `/vendor/lib64/libgallium_dri.so`, the
build passes `--sysconfdir /system/etc`), and nothing redirects Mesa away
from it.

**Until 2026-10-28 it was not.** `DRIRC_CONFIGDIR` **replaces** `SYSCONFDIR`
rather than merging with it (`src/mesa/main/config.c` / `xmlconfig.c` is an
if/else, not a merge), and the port used that to keep a writable copy:

* `DRIRC_CONFIGDIR` is read with `os_get_option()`, i.e. from the Android
  property **`debug.mesa.drirc.configdir`**.
* `aopc_seed.sh` seeded `/data/aopc/dric/aopc.conf` from `/system/etc/drirc`
  at boot and set `setprop debug.mesa.drirc.configdir /data/aopc/dric`.

⇒ **The effective runtime config was `/data/aopc/dric/aopc.conf`.** Editing
`/system/etc/drirc` alone did nothing while that property was set, and a
missing or unreadable copy silently unspoofed **every** game (see
[19-gl-spoofing.md](../19-gl-spoofing.md) §4 for the three traps).

The copy and the property are **gone** (2026-10-28): one config, in the image.
`aopc_mesa_debug.sh` still reports `debug.mesa.drirc.configdir` and warns
when it is set, because a leftover property from an older image silently
unspoofs every game.

`tools/dric-gl-version-ab.sh` writes its candidate to a scratch directory
(`/data/local/tmp/dric-gl-ab`) and points the property at it for the duration
of the measurement — that is a **measurement**, not a configuration. The
property is cleared when the run ends, because `DRIRC_CONFIGDIR` *replaces* the
image config: a leftover property means every app keeps the last candidate
instead of the shipped drirc. The harness also clears the app's data before
each run, because a warm shader cache makes a failing shader look like a
working one.

## 2. `mesa_extension_override` *enables*, it does not disable

**The shipped drirc no longer uses this option** (Mesa patch 0020 replaced it
with `force_gl_extensions`, which *replaces* the driver's list with the
phone's own ninety-eight names in every one of the twelve entries). The
option is still in the tree, and its behaviour is what made it useless for
this job:

```xml
<option name="mesa_extension_override" value="GL_QCOM_alpha_test GL_QCOM_binning_control …" />
```

In `src/mesa/main/extensions.c`, `_mesa_one_time_init_extension_overrides()`
treats a **bare (unprefixed) name as ENABLED**. A name prefixed with `+` is
forced on, one prefixed with `-` is forced off.

**Corrected 2026-11-16: "enabled" only bites on a name Mesa knows.** The entry
is looked up in `_mesa_extension_table` first; a name that is not there gets no
capability bit at all — it is collected and **appended to the extension string
Mesa reports**, which is exactly what the spoof wants. None of the eight
`GL_QCOM_*` names is in Mesa's table, so the shipped line is a **string, not a
feature**: nothing on the Intel driver is switched on, and the earlier reading
of this section ("it actively turns them on on a driver that has never heard of
them") was wrong — the warning it produced was about a list that *would* have
that effect, and this one does not. The hazard that is real is the other half:
a name Mesa **does** know, e.g. `GL_EXT_texture_compression_s3tc` from the
reference toolkit's hard-coded list, would be enabled as a capability the
driver may not implement. The list is also unbounded now (patch 0017) and
nothing is logged for it, so a longer line is not silently truncated and
logcat does not name the faked extensions.

## 3. What options this Mesa build actually has

Upstream Mesa has four (`u_driconf.c`): `force_gl_vendor`,
`force_gl_renderer`, `force_glsl_version` and `mesa_extension_override`.
**This build has eight**: the port's Mesa patches add `force_gles_version`
(0016), `force_gl_version_suffix` (0018), `force_gl_extensions` (0020) and
`force_egl_version` (0021), and patches 0019 and 0021 make the EGL vendor and
version answers follow the app's drirc.

The **shipped drirc uses six** of them — `force_gl_vendor`,
`force_gl_renderer`, `force_gl_version_suffix`, `force_glsl_version`,
`force_gl_extensions` and `force_egl_version`. It does not use
`mesa_extension_override` (patch 0020 made it redundant) and it does not use
`force_gles_version`.

**There is no `force_gl_version` option.** The GL version can only be
overridden through the environment variables `MESA_GL_VERSION_OVERRIDE` /
`MESA_GLES_VERSION_OVERRIDE`, and the GLSL version through
`MESA_GLSL_VERSION_OVERRIDE` (which is what `force_glsl_version` drives).
There is also no way to set a *global* GL version from `drirc` — the
per-application form is the only one.

## 4. The A/B matrix — five configurations, one outcome

All runs: Angry Birds 2 (`com.rovio.baba`), 14–16 s each, live device, v4
`libhoudini`.

| # | Configuration | `ctxRead` @16 s | RSS | Main thread | Verdict |
|---|---|---|---|---|---|
| 1 | baseline — Adreno 740, GLSL 310, QCOM ext **on** | ~400 k | ~333 MB | `0x473C3E`/`0x473C43` (region lookup) | `STARTUP-TIMEOUT, ANR` |
| 2 | no `mesa_extension_override` | ~400 k | ~333 MB | same | `STARTUP-TIMEOUT, ANR` |
| 3 | Adreno 540, GLSL 310 | ~400 k | ~333 MB | same | `STARTUP-TIMEOUT, ANR` |
| 4 | Adreno 630, GLSL 300 | ~400 k | ~333 MB | same | `STARTUP-TIMEOUT, ANR` |
| 5 | **no AB2 entry at all** (stock Intel identity) | ~400 k | ~333 MB | same | `STARTUP-TIMEOUT, ANR` |

**Every configuration is identical.** The GPU identity, the GL/GLSL version
and the extension set have *zero* influence on the stall, because the stall
happens inside the translator, long before anything is rendered.

### A correction to the record

An earlier note claimed "the extension A/B measured as a no-op". That
measurement was taken while `vulkan.pastel` (SwiftShader — a **software**
rasteriser) was still installed, so the app was running through Vulkan and
`driconf`'s GL options were never consulted at all. The matrix above is the
re-run after `vulkan.pastel` was removed from `PRODUCT_PACKAGES`, so the
no-op result is now properly established — but the original claim was, at the
time, invalid.

## 5. Device GPU state (measured)

```
ro.hardware.egl     = adreno          # the image, device.mk:411
ro.hardware.vulkan  = adreno          # the image, device.mk:413
ro.product.device   = SM-X910
ro.product.model    = SM-X910          # Samsung Tab S9 Ultra
```

Measured on the live port (2026-12-03). The two GPU properties are **static in
the image** — `android_17/device/aopc/aopc/device.mk` sets both to `adreno` —
and the module's caller-aware table keeps the *host's* readers on the real
value (see [the single CODM page](../codm/README.md)
§4.1), which is what stops the spoof from costing the game its driver.

* Mesa lives in `/vendor/lib64`: `libgallium_dri.so`, `egl/libEGL_mesa.so`,
  `egl/libGLESv2_mesa.so`.
* `/vendor/lib64/hw/vulkan.nouveau.so` exists but there is **no Vulkan
  manifest**, so there is no Vulkan ICD at all.
* `ro.hardware.vulkan` reads `adreno` now, so the Vulkan loader looks for
  `vulkan.adreno.so` in the sphal namespace and does not find it — the port
  ships no Vulkan ICD at all, and the outcome is right by the same accident:
  the loader's dlopen misses and the fallback misses too.
* Angry Birds 2 **does** reach Mesa — `libgallium_dri.so`,
  `libEGL_mesa.so` and `libGLESv2_mesa.so` are all mapped in the process.
  GL is reached; it is simply reached far too late.

## 6. Mesa's on-disk shader cache is dead in this build

Not "disabled" — it never writes. The code is compiled in
(`MESA_SHADER_CACHE_DIR`, `MESA_SHADER_CACHE_MAX_SIZE`,
`MESA_SHADER_CACHE_SHOW_STATS` are all in `libgallium_dri.so`) and there are
no `LP_*` compile-threading knobs, so parallel compilation is not tunable
either.

Root cause of the default being off: **zygote gives apps no `HOME` and no
`XDG_CACHE_HOME`**, so Mesa's default `$HOME/.cache/` is unusable. But fixing
that is not enough: with an explicit writable `MESA_SHADER_CACHE_DIR` (the
app cache dir *and* `/data/local/tmp`, both `0777`, `MAX_SIZE=512M`,
`SHOW_STATS=1`, env verifiably present in `/proc/<pid>/environ` via a
`wrap.<pkg>` wrapper) Mesa wrote **zero files** and emitted no stats. Next
thing to check, needs a rebuild: whether `util/disk_cache` is stubbed under
`-Dplatforms=android`.

It is also **not** a Unity engine cache: Unity does not persist a compiled
shader cache on GLES/Android. Measured app data — `files/` 72 K (all
UnityAds bookkeeping), `cache/` 1 580 K (WebView 840 K, supersonicads,
sentry, oat_primary), `code_cache/` 9.2 M (Android ART). Nothing
shader-related.

## 7. The renderer list

`/run/media/lenovo/Dev/android17/emu_data/render` (8 342 B, 307 lines) is a
YAML-ish `render: baseset: pkglist:` mapping package regex → GPU
device / vendor, e.g.

```yaml
com.tencent.tmgp.fmgame            -> Adreno (TM) 830      / QUALCOMM
com.miHoYo.GenshinImpact.*        -> Mali-G77MC9          / ARM
```

It also lists `Adreno (TM) 750` and `Mali-G72`. This is the natural source
for extending the port-layer drirc to more packages — but note the A/B above:
on this port the renderer identity does not affect whether a title starts.

## 8. Recommended drirc changes — what landed, and what is left

**Landed (2026-12-03).**  The bare `mesa_extension_override` entries are
**gone**: Mesa patch 0020 replaced that option with `force_gl_extensions`,
which replaces the driver's list with the phone's own ninety-eight names in
**every** entry — so the three entries that lacked the option are consistent
with the five that had it, and no fake `GL_QCOM_*` name is "enabled" on the
Intel driver any more.  `ro.hardware.vulkan` reads `adreno`; the image sets
it (`device.mk:413`).

**Still open.**  `force_gl_renderer = "Adreno (TM) 740"` for every title, and
the GLSL version with it: GLSL 310 is the highest version tested and it is
*not* a safe default — a title written for an Adreno 630 (GLSL 300) will
misbehave on a GLSL 310 context and vice versa.  The per-title values from
`emu_data/render` are a better source of truth than one global value, and
that is the **profile** work: the GPU identity becomes part of the device
profile the module installs (the design is
`docs/superpowers/specs/2026-12-03-device-profiles-and-gpu-identity-design.md`).

None of the above fixes the splash freeze. That is
[03-startup-timeout.md](03-startup-timeout.md).
