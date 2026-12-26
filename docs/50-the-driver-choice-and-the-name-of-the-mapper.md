# The driver choice and the name of the mapper

The port's own marks were on the property plane, and three of them said the
same thing: **this device runs Mesa on a PC**.  The name
`debug.mesa.loader.driver.override` is the loudest of them, and the two
others are the mapper's name and the shader cache's own knobs.

This page is what the measurements said, and what changed because of them.

## The three names, and what each one costs

| the name | what the game reads | the cost of hiding it |
|---|---|---|
| `debug.mesa.loader.driver.override` | **nothing** -- the port sets no driver | none: the port picks no driver at all now, so the name is a mark like any other |
| `debug.mesa.shader.cache.max.size` | `256M` -- the port's own cap | none: Mesa's own default is 1 GB and the cache stays on |
| `debug.mesa.shader.cache.disable` | `false` -- the port's own switch | **1054 ms/frame against 150 ms warm**: the cache is off by default on Android |
| `ro.hardware.gralloc` | `minigbm` -- the PC's own mapper | the app opens the gralloc **by this name**, so the module has to exist under the new name |

## The loader reads the property first, and the drirc second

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

So the property wins, and the drirc is what is left when the property is
gone.  `loader_get_dri_config_driver()` reads the `dri_driver` option out
of the drirc -- an option upstream Mesa already has
(`src/util/driconf.h`: *DRI_CONF_OPT_S_NODEF(dri_driver, "Override the DRI
driver to load")*) -- and the port's own patches already make the drirc
match the application (`0009` reads the package name out of
`/proc/self/cmdline`, `0010` drops the `:suffix`, `0015` reads the
runtime drirc after the image's).

**No Mesa patch is needed for the driver choice.**  The port's own drirc
mechanism already carries it; what was missing was the option in it and a
table that no longer names the property.

**And on 2026-12-25 the drirc stopped naming a driver at all.**  The
option was the port's own choice of zink, and the choice was never needed:
the drirc carries the *identity* -- the vendor, the renderer, the extension
list, the Vulkan fields -- and those are applied where every Gallium driver
passes, so they answer the same on iris as they did on zink.  The port's
rule is the card's own driver (iris on Intel, radeonsi on AMD, zink on the
NVIDIA cards where upstream requires it), and Mesa's loader picks it per
device.  `tools/check-mesa-driver-selection.sh` now fails the tree if the
image's drirc, the spoof's mirror of it, or the seed stops keeping that
true.

## The measurement, on the port

The port's own probe (`tools/eglprobe.c`, built with the NDK the Mesa
build uses) re-executes itself with a bare `argv[0]`, so a copy named after
a package is that package as far as the drirc is concerned.  With the
system-wide override emptied so that the property cannot answer:

```
no drirc entry      GL_RENDERER  Mesa Intel(R) Iris(R) Xe Graphics (RPL-P)
the drirc's entry   GL_RENDERER  zink Vulkan 1.3(Intel(R) Iris(R) Xe Graphics (RPL-P) (INTEL_OPEN_SOURCE_MESA)
the property        GL_RENDERER  zink Vulkan 1.3(Intel(R) Iris(R) Xe Graphics (RPL-P) (INTEL_OPEN_SOURCE_MESA)
```

The drirc's answer and the property's answer are the same string: the
per-application `dri_driver=zink` delivers exactly what the property
delivered, so the property can go from the armed view.

**The same probe, on 2026-12-25, with the option gone.**  The measurement
needs an entry that names a driver and nothing else, so it was a runtime
dric entry of its own -- a package the image's copy does not carry, so no
identity option is in the way -- and the same three answers:

```
dri_driver=zink    GL_RENDERER  zink Vulkan 1.3(Intel(R) Iris(R) Xe Graphics (RPL-P) (INTEL_OPEN_SOURCE_MESA)   the Vulkan HAL mapped
dri_driver=iris    GL_RENDERER  Mesa Intel(R) Iris(R) Xe Graphics (RPL-P)                                        the Vulkan HAL not mapped
no driver at all   GL_RENDERER  Mesa Intel(R) Iris(R) Xe Graphics (RPL-P)                                        the Vulkan HAL not mapped
```

So the option was what put the games on zink, and without it the loader
answers with the card's own driver -- and the identity the game reads is the
same either way: `gl: vendor=Qualcomm renderer=Adreno (TM) 740 version=OpenGL
ES 3.2 V@0610.0 (GIT@5e2a3c1)`, measured on the port the same day with the
port's own instrument (`aopc.osarch.probe`).

The armed app's own instrument agrees (2026-12-20, on the port, after the
table changed): `gl: vendor=Qualcomm renderer=Adreno (TM) 740`, the Vulkan
device `Adreno (TM) 740`, and `verdict: THE IDENTITY IS WORKING`.

## What changed in the tree

**The drirc** (`android_17/device/aopc/aopc/drirc/drirc`): every
application entry carries the identity -- the vendor, the renderer, the
version suffix, the extension list, the EGL version and the Vulkan fields
-- and **no driver**.  It carried `<option name="dri_driver" value="zink" />`
from 2026-12-20 to 2026-12-25, and that option is gone: the driver is the
card's own.  The two armed packages the drirc did not name at all --
`com.android.vending` and `com.supercell.clashofclans` -- have entries, so
they keep the identity.

**The table** (`android_17/device/aopc/aopc/identity/identity.env`):
`debug.mesa.loader.driver.override` and `debug.mesa.shader.cache.max.size`
are declared absent.  `debug.mesa.shader.cache.disable` stays, and the
comment says why: Mesa's own default on Android is the cache OFF
(`src/util/disk_cache_os.c`: `disable_by_default = true`), and the port's
own numbers say what that costs.

## The shader cache: the one knob that needs a Mesa patch

Mesa's own comment on the Android default:

> Disk cache is not enabled by default for android, for most applications
> the EGL layer uses EGL_ANDROID_blob_cache to manage the cache itself,
> however those that wish to use the cache directly can set
> `mesa.shader.cache.disable=false` property.

So the port's own property is the documented way to turn the cache on, and
the name is a Mesa tell.  Closing it needs the *driver's* default to
change, and that is a one-line patch in the upstream tree:

```diff
--- a/src/util/disk_cache_os.c
+++ b/src/util/disk_cache_os.c
@@
-#if defined(SHADER_CACHE_DISABLE_BY_DEFAULT) || DETECT_OS_ANDROID
+#if defined(SHADER_CACHE_DISABLE_BY_DEFAULT)
    bool disable_by_default = true;
```

With that, the cache is on by default on Android -- which is what the
port's own seed says for the system anyway -- and the table can declare
`debug.mesa.shader.cache.disable` absent without paying the cold start.

## The mapper's name: the app opens the gralloc BY that name

Measured on the port, 2026-12-20, with the armed view answering
`ro.hardware.gralloc=qcom` and the two modules copied into
`/vendor/lib64/hw`:

```
/proc/<pid>/maps of the armed app:
  /vendor/lib64/hw/gralloc.qcom.so      <- the app's own load, by the name
  /vendor/lib64/hw/mapper.minigbm.so    <- inherited from the zygote
```

The app loads the **gralloc** by the name, and inherits the **mapper** from
the zygote.  So the gralloc is the one that needs a module under the new
name, and the mapper's name is not the app's business.

The module is a copy of the port's own gralloc under the vendor's name, so
the recipe is one module in `external/minigbm/Android.bp`:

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

The library the gralloc links is renamed with it (`libgralloc.qcom`, external/minigbm
patch 0014): the file's name is in the armed app's maps too, because the
gralloc links it.

and the table's value:

```
-ro.hardware.gralloc=minigbm
+ro.hardware.gralloc=qcom
```

**The two land together.**  A table that answers `qcom` without the module
is a table that takes the armed apps' graphics away, because the app opens
the gralloc by that name.

## What the tree carries now (2026-12-20)

Both upstream patches are written, committed in their own trees and
exported, and the port's own side of them is in the tree with them:

| the change | where |
|---|---|
| the `gralloc.qcom` module | `patches/android/external/minigbm/0013-aopc-a-gralloc-under-the-vendor-s-name-so-the-app-s-.patch` |
| the shader cache's Android default | `patches/android/external/mesa3d/0023-aopc-the-shader-cache-is-on-by-default-on-Android-to.patch` |
| the table's value | `identity/identity.env`: `ro.hardware.gralloc=qcom` |
| the packaging | `device.mk`: `gralloc.qcom` in `PRODUCT_PACKAGES`; the system's own value stays `minigbm` |
| the label | `sepolicy/file_contexts`: `gralloc.qcom.so` is `same_process_hal_file`, like its neighbours |
| the key mapper's own profiles | four profiles carried the port's `minigbm`; a profile carries the table's value, so they say `qcom` now |

The Mesa patch is one line, and it is not a no-op: the port's meson
options leave `shader-cache-default` at its default (true), so
`SHADER_CACHE_DISABLE_BY_DEFAULT` is **not** defined and the Android
branch is the one that changes.

## What is left, and in which order

1. **The build.**  The module is a Soong module and the table is baked
   into the image, so the name and the module behind it reach the device
   together -- and the two have to: a table that answers `qcom` without
   the module is a table that takes the armed apps' graphics away.
2. **Then the shader cache's knob.**  The Mesa patch is in the tree, but
   the table still carries `debug.mesa.shader.cache.disable=false` and
   keeps it until the rebuilt image is measured: the patch's effect is
   that the cache is on by default, and that is only worth having if the
   port's own numbers (1054 ms per frame cold against 150 ms warm) are
   re-measured on the new image.  Then the table declares the name absent
   and the last Mesa name goes.
3. **Then the system's own graphics route.**  The rename closes the
   gralloc's own name in the game's maps, and the library the gralloc
   links was renamed with it (`libgralloc.qcom.so`, external/minigbm
   patch 0014), so the one name left in the game's maps is the mapper's
   -- `mapper.minigbm.so`, inherited from the zygote.  Closing that one
   means the SYSTEM ships and loads the vendor's mapper, and the system
   answers `ro.hardware.gralloc=qcom` too.  That is a bigger step than
   the table: it changes what the port's own system says, not only what
   the armed view says, and it is the owner's call.

**Why the earlier plan was wrong.**  It said the two `minigbm` paths
could be hidden by adding them to `identity/policy.paths`.  The port's
own path policy says the opposite, and it was written from the
measurement:

> the graphics mapper (/vendor/lib64/hw/gralloc.minigbm.so and
> /vendor/lib64/hw/mapper.minigbm.so): the guest's own process opens them
> BY PATH, so a rule that reached them would take the game's graphics with
> it.

So those paths cannot be hidden by a rule -- the game's graphics would go
with them -- and the names can only be closed by shipping files under the
vendor's names.  The path policy stays as it is.

## The measurement, on the game itself (2026-12-20)

The earlier measurement of the rename was on the port's own instrument.
This one is on the game, with the armed view answering `qcom` and the
port's `/vendor/lib64/hw` carrying both `.qcom` modules:

```
/proc/<the game's pid>/maps, before the library's rename:
  /vendor/lib64/hw/gralloc.qcom.so      <- the game's own load, by the name
  /vendor/lib64/hw/mapper.minigbm.so    <- inherited from the zygote
  /vendor/lib64/libminigbm_gralloc.so  <- the library the gralloc links
  /vendor/lib64/hw/vulkan.adreno.so
```

The game rendered (its own SDK line still says `Adreno (TM) 740`), the
anti-cheat's verdict did not move (`UnknownX86`), and the game quit by
its own hand exactly as it does with the port's own name -- so the rename
costs the game nothing.

What it does **not** do is close the tell: "minigbm" was still in that
maps twice, and the vendor directory still lists the port's own files.
The library is renamed with it (`libgralloc.qcom.so`, patch 0014), so
the mapper's inherited name is the one left in the maps -- and closing
that one needs the system's own route to change.

**The part of this tell that stays open.**  The mapper is the other half
of the route, and it is **not** renamed: measured on the port, the armed
app inherits `mapper.minigbm.so` from the zygote and never opens a
mapper by name.  That inherited name is still the port's own, and it is
in the armed app's maps.

## The verification, on the port (2026-12-20)

The port came back from a reboot with the corrected policy, the runtime drirc
and the two `.qcom` modules intact, and the tells stayed hidden:

| what | the answer |
|---|---|
| the path view | **every package on the app list is blind to the port's own paths** (83 paths; the three exceptions are seen only by the package that holds them) |
| the property view | **5 of the 7** port-only names the game enumerates are absent -- was 3 of 7 |
| the port's own instrument | "properties 52/52, area 0 of 7, policy 77/77 paths hidden" and **THE IDENTITY IS WORKING** |
| the driver's choice | with **no** property and **no** drirc driver, the loader answers with the card's own: `Mesa Intel(R) Iris(R) Xe Graphics (RPL-P)` |
| the game's own report | `DeviceModel=samsung SM-X910`, `ProcessorType=ARM64 FP ASIMD AES`, `processorCount=8`, `GraphicsDeviceName=Adreno (TM) 740`, `GraphicsDeviceVendor=Qualcomm` |
| the anti-cheat's verdict | **UnknownX86** -- unchanged, and the port's known baseline |

The two names still carried are the two that need a build: the mapper's name
(`ro.hardware.gralloc`) and the shader cache's switch.

**What `VERDICT=clean` means in this record**, because it is not a pass: it
is a log with **no** verdict line, and the page's own trap says so twice --
"a cold run that ends without a verdict is not a clean run -- it is a run
whose watch ended before the scan answered" (the cold round's verdict lands
about 4-1/2 minutes in, a warm round about 20 s).  The one genuine clean
round in the record is 2026-12-19: the anti-cheat's polls carried no name,
the rule package came down, there was **no `TssIoCtl.emm:1` line at all**,
the game lived eight minutes and was removed by the task manager -- the scan
never ran.  The goal in the spec (three clean runs of three) has never been
met: 2026-12-08 measured 3 of 3 **with** the verdict.

## The compatibility argument

Every one of these is **per armed package**.  The table is the port's
answer to the packages on the app list, and the drirc is matched against
the process name, so:

* the system keeps its own values -- `ro.hardware.gralloc=minigbm`,
  `debug.mesa.shader.cache.max.size=256M` -- measured on the port after
  the table changed;
* a real x86 system app is not on the app list, so it is not armed, so it
  reads the port's own values and nothing changes for it;
* the real hardware is not touched: the path policy filters by uid, the
  table is the reader's answer for an armed process, and the drirc is
  matched by name.

The one thing that touches the hardware is the module copy, and that is a
file in the vendor partition, not a change to the kernel.
