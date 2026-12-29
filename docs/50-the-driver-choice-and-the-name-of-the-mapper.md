# Mesa driver selection and the gralloc mapper name

Three property-plane signs indicated that Mesa was running on a PC:
`debug.mesa.loader.driver.override`, the gralloc mapper's name, and the shader
cache knobs. This page records the measurements and the resulting changes.

## The properties and their costs

| Name | What the game reads | Cost of hiding it |
|---|---|---|
| `debug.mesa.loader.driver.override` | Nothing: AOPC sets no driver | None; AOPC chooses no driver now, so the name is an ordinary tell |
| `debug.mesa.shader.cache.max.size` | `256M`, AOPC's own cap | None; Mesa's default is 1 GB and the cache stays on |
| `debug.mesa.shader.cache.disable` | `false`, AOPC's own switch | 1054 ms/frame cold against 150 ms warm; the cache is off by default on Android |
| `ro.hardware.gralloc` | `minigbm`, the PC's mapper | The app opens gralloc by this name, so the module must exist under the new name |

## Loader order: property first, drirc second

`src/loader/loader.c`, `loader_get_driver_for_fd()`:

```c
   if (__normal_user()) {
      const char *override = os_get_option("MESA_LOADER_DRIVER_OVERRIDE");
      if (override && strlen(override))
         return strdup(override);
   }

#if defined(USE_DRICONF)
   driver = loader_get_dri_config_driver(fd);
   if (driver)
      return driver;
#endif
```

The property wins; the drirc is the fallback once the property is gone.
`loader_get_dri_config_driver()` reads the `dri_driver` option from drirc, an
existing upstream Mesa option (`src/util/driconf.h`:
`DRI_CONF_OPT_S_NODEF(dri_driver, "Override the DRI driver to load")`). AOPC's
patches already match drirc to the application: `0009` reads the package name
from `/proc/self/cmdline`, `0010` strips the `:suffix`, and `0015` reads the
runtime drirc after the image's.

No Mesa patch is needed for driver selection. The drirc mechanism already
supports it; the missing pieces were the option in drirc and removing the name
from the property table.

On 2026-12-25 the drirc stopped naming a driver. The `dri_driver` option was
AOPC's choice of zink and was never required: drirc carries the identity
(vendor, renderer, extension list, Vulkan fields), applied where every Gallium
driver passes, so the result is the same on iris as it was on zink. AOPC now
uses the card's own driver (iris on Intel, radeonsi on AMD, zink on NVIDIA
cards where upstream requires it), and Mesa's loader selects it per GPU.
`tools/check-mesa-driver-selection.sh` fails the tree if the image's drirc, the
spoof mirror or the seed stops preserving that.

## Measurements

AOPC's probe (`tools/eglprobe.c`, built with the NDK the Mesa build uses)
re-executes itself with a bare `argv[0]`, so a copy named after a package
matches that package for drirc. With the system-wide override emptied so the
property cannot answer:

```
no drirc entry      GL_RENDERER  Mesa Intel(R) Iris(R) Xe Graphics (RPL-P)
the drirc's entry   GL_RENDERER  zink Vulkan 1.3(Intel(R) Iris(R) Xe Graphics (RPL-P) (INTEL_OPEN_SOURCE_MESA)
the property        GL_RENDERER  zink Vulkan 1.3(Intel(R) Iris(R) Xe Graphics (RPL-P) (INTEL_OPEN_SOURCE_MESA)
```

The drirc and property answers are identical: per-application
`dri_driver=zink` delivered what the property delivered, so the property could
be removed from the armed view.

The same probe on 2026-12-25 with the option removed, using a runtime drirc
entry that names only a driver (a package not in the image's copy, so no
identity option interferes):

```
dri_driver=zink    GL_RENDERER  zink Vulkan 1.3(Intel(R) Iris(R) Xe Graphics (RPL-P) (INTEL_OPEN_SOURCE_MESA)   the Vulkan HAL mapped
dri_driver=iris    GL_RENDERER  Mesa Intel(R) Iris(R) Xe Graphics (RPL-P)                                        the Vulkan HAL not mapped
no driver at all   GL_RENDERER  Mesa Intel(R) Iris(R) Xe Graphics (RPL-P)                                        the Vulkan HAL not mapped
```

The option was what put games on zink. Without it the loader uses the card's
own driver, and the identity the game reads is unchanged:
`gl: vendor=Qualcomm renderer=Adreno (TM) 740 version=OpenGL ES 3.2 V@0610.0
(GIT@5e2a3c1)`, measured the same day with `aopc.osarch.probe`.

The armed app's own probe agrees (2026-12-20, after the table change):
`gl: vendor=Qualcomm renderer=Adreno (TM) 740`, Vulkan device
`Adreno (TM) 740`, and `verdict: THE IDENTITY IS WORKING`.

## Tree changes

The drirc (`android_17/device/aopc/aopc/drirc/drirc`): every application entry
carries the identity (vendor, renderer, version suffix, extension list, EGL
version and Vulkan fields) and no driver. It carried
`<option name="dri_driver" value="zink" />` from 2026-12-20 to 2026-12-25;
that option is gone. The two armed packages the drirc did not name
(`com.android.vending` and `com.supercell.clashofclans`) now have entries, so
they keep the identity.

The property table (`android_17/device/aopc/aopc/identity/identity.env`):
`debug.mesa.loader.driver.override` and `debug.mesa.shader.cache.max.size` are
declared absent. `debug.mesa.shader.cache.disable` remains, because Mesa's
Android default is cache off (`src/util/disk_cache_os.c`:
`disable_by_default = true`) and AOPC's measurements show the cost.

## Shader cache: the one knob needing a Mesa patch

Mesa's own comment on the Android default:

> Disk cache is not enabled by default for android, for most applications
> the EGL layer uses EGL_ANDROID_blob_cache to manage the cache itself,
> however those that wish to use the cache directly can set
> `mesa.shader.cache.disable=false` property.

AOPC's property is therefore the documented way to turn the cache on, and the
name is a Mesa tell. Removing it requires changing the driver's default with a
one-line upstream patch:

```diff
--- a/src/util/disk_cache_os.c
+++ b/src/util/disk_cache_os.c
@@
-#if defined(SHADER_CACHE_DISABLE_BY_DEFAULT) || DETECT_OS_ANDROID
+#if defined(SHADER_CACHE_DISABLE_BY_DEFAULT)
    bool disable_by_default = true;
```

With that, the cache is on by default on Android, matching what the seed already
sets for the system, and the table can declare
`debug.mesa.shader.cache.disable` absent without a cold start.

## Gralloc mapper name

Measured on 2026-12-20 with the armed view answering `ro.hardware.gralloc=qcom`
and both modules copied into `/vendor/lib64/hw`:

```
/proc/<pid>/maps of the armed app:
  /vendor/lib64/hw/gralloc.qcom.so      <- the app's own load, by the name
  /vendor/lib64/hw/mapper.minigbm.so    <- inherited from the zygote
```

The app loads gralloc by name and inherits the mapper from the zygote. The
gralloc needs a module under the new name; the mapper's name is not opened by
the app.

The module is a copy of AOPC's gralloc under the vendor name, added in
`external/minigbm/Android.bp`:

```diff
 cc_library_shared {
     name: "gralloc.minigbm",
     defaults: ["minigbm_cros_gralloc0_defaults"],
     shared_libs: ["libgralloc.qcom"],
 }

+cc_library_shared {
+    name: "gralloc.qcom",
+    defaults: ["minigbm_cros_gralloc0_defaults"],
+    shared_libs: ["libgralloc.qcom"],
+}
```

The library the gralloc links is renamed with it (`libgralloc.qcom`,
`external/minigbm` patch 0014), because its filename also appears in the armed
app's maps. The table value changes from
`ro.hardware.gralloc=minigbm` to `ro.hardware.gralloc=qcom`.

The two changes must land together: a table answering `qcom` without the module
removes graphics from armed apps because they open gralloc by that name.

## Current tree state (2026-12-20)

Both upstream patches are committed and exported, along with AOPC's side:

| Change | Location |
|---|---|
| `gralloc.qcom` module | `patches/android/external/minigbm/0005-aopc-the-gralloc-and-the-library-carry-the-vendor-s-name.patch` |
| Shader cache default on Android | `patches/android/external/mesa3d/0011-aopc-the-shader-cache-is-on-by-default-on-Android-too.patch` |
| Table value | `identity/identity.env`: `ro.hardware.gralloc=qcom` |
| Packaging | `device.mk`: `gralloc.qcom` in `PRODUCT_PACKAGES`; the system's own value stays `minigbm` |
| SELinux label | `sepolicy/file_contexts`: `gralloc.qcom.so` is `same_process_hal_file`, like its neighbours |
| Key mapper profiles | Four profiles carried AOPC's `minigbm`; profiles carry the table value, so they now say `qcom` |

The Mesa patch is one line and not a no-op: AOPC's meson options leave
`shader-cache-default` at its default (true), so
`SHADER_CACHE_DISABLE_BY_DEFAULT` is not defined and the Android branch changes.

## Remaining work

1. The build. The module is a Soong module and the table is baked into the
   image, so the name and module reach the system together. They must: a table
   answering `qcom` without the module removes graphics from armed apps.
2. The shader cache knob. The Mesa patch is in the tree, but the table still
   carries `debug.mesa.shader.cache.disable=false` until the rebuilt image is
   measured. The patch makes the cache on by default; that is only useful if
   AOPC's numbers (1054 ms cold per frame against 150 ms warm) are re-measured
   on the new image. Then the table declares the name absent and the last Mesa
   property tell is gone.
3. The system's own graphics route. The rename removes the gralloc's name from
   the game's maps, and the linked library was renamed with it
   (`libgralloc.qcom.so`, external/minigbm patch 0014). The remaining name in
   the game's maps is the mapper's, `mapper.minigbm.so`, inherited from the
   zygote. Removing that requires the system to ship and load the vendor mapper
   and answer `ro.hardware.gralloc=qcom` itself. That is a larger change than
   the table: it changes the system's own values, not only the armed view.

Hiding the two `minigbm` paths through `identity/policy.paths` does not work.
The path policy containers were written from measurement:

> the graphics mapper (/vendor/lib64/hw/gralloc.minigbm.so and
> /vendor/lib64/hw/mapper.minigbm.so): the guest's own process opens them
> BY PATH, so a rule that reached them would take the game's graphics with
> it.

The rule would break graphics. The names can only be closed by shipping files
under vendor names; the path policy remains unchanged.

## Measurement on the game (2026-12-20)

With the armed view answering `qcom` and `/vendor/lib64/hw` carrying both
`.qcom` modules, before the library rename:

```
/proc/<the game's pid>/maps, before the library's rename:
  /vendor/lib64/hw/gralloc.qcom.so      <- the game's own load, by the name
  /vendor/lib64/hw/mapper.minigbm.so    <- inherited from the zygote
  /vendor/lib64/libminigbm_gralloc.so   <- the library the gralloc links
  /vendor/lib64/hw/vulkan.adreno.so
```

The game rendered (its SDK line still reported `Adreno (TM) 740`), the
anti-cheat verdict did not change (`UnknownX86`), and the game exited on its
own as it does with AOPC's own name, so the rename costs the game nothing.

It does not close the tell: "minigbm" still appeared twice in those maps. The
linked library was renamed (`libgralloc.qcom.so`, patch 0014), leaving the
mapper's inherited name in the maps; closing that requires the system's own
route to change.

The mapper is not renamed. Measured on AOPC, the armed app inherits
`mapper.minigbm.so` from the zygote and never opens a mapper by name. That
inherited name is still visible in the armed app's maps.

## Verification after reboot (2026-12-20)

After reboot with the corrected policy, runtime drirc and both `.qcom` modules:

| Check | Result |
|---|---|
| Path view | Every package on the app list is blind to AOPC's paths (83 paths; the three exceptions are visible only to the package holding them) |
| Property view | 5 of 7 AOPC-only names the game enumerates are absent; was 3 of 7 |
| AOPC's own probe | "properties 52/52, area 0 of 7, policy 77/77 paths hidden" and `THE IDENTITY IS WORKING` |
| Driver choice | With no property and no drirc driver, the loader answers the card's own: `Mesa Intel(R) Iris(R) Xe Graphics (RPL-P)` |
| Game report | `DeviceModel=samsung SM-X910`, `ProcessorType=ARM64 FP ASIMD AES`, `processorCount=8`, `GraphicsDeviceName=Adreno (TM) 740`, `GraphicsDeviceVendor=Qualcomm` |
| Anti-cheat verdict | `UnknownX86`, unchanged baseline |

Two names still present require a build: `ro.hardware.gralloc` and the shader
cache switch.

`VERDICT=clean` in the record is not a passing verdict. It means a log with no
verdict line. A cold run that ends without a verdict is not clean; its scan did
not answer (a cold round's verdict lands around 4.5 minutes in, a warm round
around 20 s). The one genuine clean round in the record is 2026-12-19: anti-cheat
polls carried no name, the rule package came down, there was no
`TssIoCtl.emm:1` line, the game lived eight minutes and was removed by the task
manager; the scan never ran. The target of three clean runs of three has never
been met; 2026-12-08 measured 3 of 3 with the verdict.

## Compatibility

All of these changes are per armed package. The table answers for packages on
the app list, and drirc is matched by process name:

- The system keeps its own values: `ro.hardware.gralloc=minigbm`,
  `debug.mesa.shader.cache.max.size=256M`, measured after the table changed.
- A real x86 system app is not on the app list, is not armed, and reads the
  system's values; nothing changes for it.
- Hardware is not modified: the path policy filters by uid, the table is the
  reader's answer for an armed process, and drirc is matched by name.

The only change touching the vendor partition is the module copy, not a kernel
change.
