# Mesa graphics

Mesa is pinned to 26.3.3. The mirror archive sha256 is `4bc4d2e6...` in
`tools/sync-sources.sh`; the tree is byte-for-byte the official release tarball,
whose own sha256 is `36d5dd6f...`. AOPC carries 13 patches on top of Mesa.

## Building Mesa

Run `./build.sh mesa` before `./build.sh android`.

AOSP's `android_17/external/mesa3d` contains only source, and its `Android.bp`
builds only gfxstream/virtio guest modules with no Gallium driver.
`tools/build-mesa.sh` cross-builds Mesa out-of-tree with meson and the NDK into
`out/mesa/`, then stages it as device prebuilts under
`android_17/device/aopc/aopc/mesa/` (`lib64/...`, `lib/...`). The recipe is
versioned; the roughly 20 MB of `.so` files are gitignored.

Defaults and constraints:

- `DRIVERS=iris,crocus,radeonsi,r600,nouveau,virgl,softpipe,zink`.
- `VULKAN_DRIVERS="nouveau intel amd"` (`none` entries are dropped when no
  rustc 1.82 or newer is available for NAK; `zink` is dropped with nouveau in
  that case). The renderer is the card's own driver: iris, crocus, radeonsi,
  r600, or virgl. Zink is used only for nouveau because NVIDIA's own GL driver
  is not available on Turing and newer.
- `ABIS="x86_64 x86"`: both ABIs are required. With 64-bit Mesa alone,
  SurfaceFlinger renders while every 32-bit app aborts.
- Mesa is installed as `cc_prebuilt_library_shared`, never
  `PRODUCT_COPY_FILES`, which the build rejects for ELF files:
  - `libEGL_mesa` and `libGLESv2_mesa`, installed under `egl/` with `_mesa`
    SONAMEs so they resolve as `libEGL_${ro.hardware.egl}.so`.
  - `libgallium_dri`, directly `NEEDED` on the vendor library path.
  - `vulkan.nouveau` (NVK Android HAL).
- radeonsi is built without LLVM (`-Damd-use-llvm=false`, using ACO).
- softpipe is the mandatory fallback. Without ANGLE or SwiftShader GL on the
  image, no matching driver makes zygote crash-loop with
  `couldn't find an OpenGL ES implementation`.
- A failed Mesa build leaves the previous `.so` in place and `android` still
  succeeds, so check Mesa's own exit code.

## Patches

Mesa has 13 patches:

- `0001`: PC EGL support for any KMS device, without DRM master, and selection
  of the GPU driving the display.
- `0002`: softpipe advertises dmabuf import when the winsys has a DRM fd.
- `0003`: nouveau display target and pushbuf dump.
- `0004`: zink applies the dma-buf plane offset when binding a single-plane
  import.
- `0005`: the driver reads the app's name from Android.
- `0006`: vendor meson subprojects so the build needs no network.
- `0007`: drop upstream's `android/Android.mk` (Soong blocks `Android.mk`
  under `external/`).
- `0008`: carry AOSP's Soong conversion to 26.3.3, including emulator gfxstream
  and virtgpu glue that Soong parses but this product does not build.
- `0009`: zink survives a missing validation layer instead of calling a NULL
  `vkDestroyInstance`.
- `0010`: per-app identity in the driver's drirc; see
  [GL spoofing](19-gl-spoofing.md).
- `0011`: shader cache on by default on Android.
- `0012`: drirc comments point at the patches carrying the work.
- `0013`: share per-app Vulkan identity options, including device type, across
  ANV, RADV, and NVK.

`patches/android/external/minigbm/` has six patches covering the PC platform,
virgl context, amdgpu dumb/GTT buffers, simpledrm fallback, display-node
selection, the vendor library name, and allocator service startup.
`patches/android/frameworks/native/` includes SurfaceFlinger compositing on the
display GPU under PRIME render offload.

## Vulkan on Android x86

Android's Vulkan loader comes from AOSP (`frameworks/native`), but every
hardware Vulkan driver for an x86 GPU comes from Mesa. The loader picks a HAL by
name: it dlopens `/vendor/lib64/hw/vulkan.<name>.so` and calls `hw_get_module`.
An AOPC framework patch puts `vendor.aopc.vulkan_hal` first, so the machine's
GPU chooses the HAL at runtime.

The Mesa drivers behind that name are:

- `vulkan.intel.so`: ANV, for Intel Gen8 and newer.
- `vulkan.nouveau.so`: NVK, for NVIDIA Turing and newer, requiring the nouveau
  kernel driver and NVIDIA GSP firmware, both of which the image carries.
- `vulkan.adreno.so`: the same ANV binary under the name the device claims.
  The reported Adreno 740 / Qualcomm identity comes from the drirc `force_vk_*`
  options, not a Qualcomm driver.
- AMD: RADV on the x86_64 ABI. Mesa 26 RADV does not need LLVM; AMD shaders use
  Mesa's ACO compiler in `src/amd/compiler/`.

The only non-Mesa Vulkan implementation on x86 is software SwiftShader
(`vulkan.pastel`), which is deliberately not installed. A software Vulkan HAL
makes apps probe Vulkan successfully and then render in software, which is
worse than having no Vulkan: without it, apps fall back to OpenGL ES on the real
GPU. Zink is the opposite direction, GLES implemented over Vulkan, and is
enabled by the `AOPC (Vulkan mode)` GRUB entry.

## GPU selection at boot

`pc_select_egl.sh` runs as `pc-select-egl` during `early-init` and blocks init
while it selects the GPU. It publishes `vendor.pc.gpu` (to `ro.hardware.egl`),
`vendor.pc.vulkan_hal`, and `vendor.pc.hwc.pf_unreliable` based on sysfs.

Sysfs reports the transport name `virtio-pci`, while Mesa matches
`virtio_gpu`. The script translates the name. Without this, QEMU rejects its
only GPU on every EGL retry, swrast fails with `fd=-1`, and AOPC enters a
5-second texture-abort reboot loop. With the translation, `renderer: virgl
(...host GPU...)` is reported, there are 0 rejects, and the launcher appears in
about 82 seconds.

## Architecture

```text
        SurfaceFlinger / apps
                 |
    +------------+-------------+
    |                          |
gralloc (AIDL)          EGL / GLES / Vulkan
minigbm                 Mesa: iris | radeonsi
-DRV_I915                     ANV   | RADV
-DRV_XE
-DRV_AMDGPU
    |                             |
    +------------+----------------+
                 |
        drm_hwcomposer (HWC3 AIDL)
                 |
            /dev/dri/card0
                 |
      kernel: i915 | xe | amdgpu
```

The kernel DRM configuration is described in [the kernel](03-kernel.md).
drm_hwcomposer is ready. minigbm and Mesa needed the work below.

### One image for Intel and AMD

minigbm selects its backend at runtime from the DRM driver name
(`external/minigbm/drv.c:101`):

```c
drm_version = drmGetVersion(fd);
...
    if (!strcmp(drm_version->name, b->name)) {
```

A single `libgralloc.qcom` with `DRV_I915`, `DRV_XE`, and `DRV_AMDGPU` compiled
in serves Intel and AMD. The library keeps the vendor file name because it is
linked into armed apps and its name appears in the game's process maps; see
[doc 50](50-the-driver-choice-and-the-name-of-the-mapper.md).

Mesa works the same way: the DRI loader chooses iris, crocus, or radeonsi from
the PCI ID if those drivers are built into the shipped library. AOPC builds one
universal image.

## minigbm

### Do not ship platform `generic`

The `generic` platform defines no `DRV_*` flags:

```blueprint
generic_cflags = ["-DHAS_DMABUF_SYSTEM_HEAP"]
```

`backend_virtgpu` is registered unconditionally in `drv.c`, so `generic`
allocates correctly under QEMU's virtio-gpu and passes VM bring-up, then fails
on real GPUs. On Meteor Lake:

```
E ...allocator-service.minigbm: Failed to initialize Minigbm AIDL allocator.
avc: denied { ioctl } path="/dev/dri/card0" ioctlcmd=0x6400   (DRM_IOCTL_VERSION)
     scontext=hal_graphics_allocator_default tcontext=graphics_device
```

minigbm asks the kernel for the driver name, gets `i915`, finds no matching
backend, and exits. init restarts it every five seconds, and nothing logs the
reason. SurfaceFlinger logs that it is initializing graphics, then stops without
publishing `SurfaceFlingerAIDL`, blocking every other process on
`Waited one second for SurfaceFlingerAIDL`. There are no crashes, watchdog
kills, or DRM errors; i915 is bound, firmware is loaded, and `/dev/dri/card0`
exists.

The upstream `intel` platform fixes Intel and Xe without a patch:

```makefile
$(call soong_config_set,minigbm,platform,intel)
```

`i915.c` and `xe.c` include only `xf86drm.h`, so this covers i915 through Meteor
Lake and Xe on Lunar Lake and newer. `backend_virtgpu` remains compiled in.

### The `pc` platform

`external/minigbm/Android.bp` defines platforms `generic`, `intel`, `meson`,
`msm`, `mt8186`, `mt8188`, and `mt8196`. `amdgpu.c` and `backend_amdgpu` are
guarded by `#ifdef DRV_AMDGPU`, which only the ChromeOS Makefile defines.

A custom `pc` platform is needed for two reasons. First, stock `intel` lights the
panel (eDP-1 at 60 Hz) and then kills SurfaceFlinger repeatedly:

```
E surfaceflinger: Mapping failed.
W Gralloc5: lock(0x..., ...) failed: 3            <- BAD_VALUE
E surfaceflinger: Buffer was not locked.
E skia   : ** ERROR ** Could not create EGL image, err = (0x300c)   <- EGL_BAD_PARAMETER
F SurfaceFlinger: Failed to create a valid texture. [...]:[384,384] isWriteable:1 format:1
```

`i915_add_combinations()` adds linear combinations at priority 1 and overrides
them with X-tiled and Y/4-tiled for usages without `BO_USE_SW_*` or
`BO_USE_LINEAR`, which is how SurfaceFlinger allocates GPU textures.
`i915_bo_map()` only uses the mmap path when tiling is
`I915_TILING_NONE`:

```c
if (bo->meta.tiling == I915_TILING_NONE) {
        if (i915->has_mmap_offset) {
```

A tiled buffer cannot be locked for CPU access. That is desirable under Mesa
but fatal under SwiftShader, which reads and writes pixels on the CPU.

The `pc` platform adds a linear-only allocation policy:

```blueprint
pc_cflags = intel_cflags + [
    "-DHAS_DMABUF_SYSTEM_HEAP",
    "-DDRV_PC_FORCE_LINEAR",
]
```

```blueprint
] + select(soong_config_variable("minigbm", "platform"), {
    "generic": generic_cflags,
    "intel":   intel_cflags,
    "meson":   meson_cflags,
    "pc":      pc_cflags,
    "msm":     msm_cflags,
    ...
```

`DRV_PC_FORCE_LINEAR` makes `*_get_modifier_order()` return a one-entry
`DRM_FORMAT_MOD_LINEAR` array and makes `*_add_combinations()` return before
registering tiled combinations. Both matter: the first covers
`create_with_modifiers`, the second the plain create path. This costs
performance on the GPU, which is acceptable while SwiftShader renders.
`DRV_PC_FORCE_LINEAR` should be removed once Mesa is the renderer, reverting to
`intel` (with AMD support), because tiling then costs nothing.

No new library module is needed. The AIDL allocator service and
`mapper.minigbm` hard-code `libgralloc.qcom`, so a parallel
`libminigbm_gralloc_pc` module would be built but never loaded:

```blueprint
cc_binary {
    name: "android.hardware.graphics.allocator-service.minigbm",
    defaults: ["minigbm_cros_gralloc_defaults"],
    shared_libs: [ ..., "libgralloc.qcom", ... ],
```

The `soong_config_variable` select is in `minigbm_defaults`, which these modules
inherit, so the product platform setting reaches all of them. The existing
`libminigbm_gralloc_*` variants are for the legacy gralloc0 HAL.

`libgralloc.qcom` also sets `cflags: generic_cflags` on itself. Soong appends
those to the defaults rather than replacing them, which is why `pc_cflags`
repeats `-DHAS_DMABUF_SYSTEM_HEAP` and switching platforms keeps the dma-buf
heap path.

The AMD work adds `-DDRV_AMDGPU` to `pc_cflags` and `libdrm_amdgpu` to
`libgralloc.qcom` shared libraries. `libdrm_amdgpu` already has a Soong module
at `external/libdrm/amdgpu/Android.bp`. `amdgpu.c` includes `<amdgpu.h>` and
`<amdgpu_drm.h>` and uses minigbm's `dri.c`, which dlopens a Mesa Gallium
driver, so AMD gralloc depends on Mesa.

Device wiring in `device/aopc/aopc/device.mk`:

```make
$(call soong_config_set,minigbm,platform,pc)

PRODUCT_PACKAGES += \
    android.hardware.graphics.allocator-service.minigbm \
    mapper.minigbm
```

The AMD platform change is small and belongs upstream. `DRV_PC_FORCE_LINEAR`
does not belong upstream and should be kept local until Mesa is used.

## Mesa integration history

AOSP's `external/mesa3d/Android.bp` has 701 lines and builds only gfxstream and
virtio guest modules, with zero native GPU drivers. The full source is present,
including `src/gallium/drivers/{iris,crocus,radeonsi,llvmpipe,zink}`,
`src/intel` (ANV), and `src/amd` (RADV). AOSP 17's Mesa integration serves only
virtualized guests.

Two approaches were considered:

- Regenerate `Android.bp` with the external `meson2hermetic` fork. This stays
  inside the AOSP build but depends on a third-party meson fork and an
  `aosp_mesa3d` preset not in the tree, and it was only exercised for the
  gfxstream subset. Mesa 26.2 and later require LLVM for iris, radeonsi, and
  llvmpipe because `with_driver_using_cl` forces CLC on. `-Dmesa-clc=system`
  avoids cross-compiling LLVM, at the cost of building host binaries
  `mesa_clc` and `vtn_bindgen2` with `-Dinstall-mesa-clc=true`.
- Build Mesa out-of-tree with meson and the NDK and import prebuilts into
  `out/mesa/` and the AOPC prebuilt directory. This decouples Mesa from the
  AOSP build, allows control of LLVM, and matches how other Mesa-on-Android
  projects work. The costs are prebuilt binaries, manual refresh, and ABI
  compatibility. AOPC uses this approach (`tools/build-mesa.sh`).

Driver selection:

| Hardware | Gallium (GL) | Vulkan |
|---|---|---|
| Intel Gen8-Gen12 (Broadwell to Alder Lake) | iris | ANV (`intel`) |
| Intel Gen4-Gen7 | crocus | none |
| Intel Xe / Arc / Lunar Lake+ | iris via `xe` | ANV |
| AMD GCN / RDNA | radeonsi | RADV (`amd`) |
| Software fallback | llvmpipe or softpipe | SwiftShader (not installed) |

Mesa 26.3.3 does not require LLVM on the target when built with
`-Dmesa-clc=system`; LLVM remains a host dependency. Intel needed attention
first because minigbm's i915 backend works while `amdgpu.c` requires Mesa's DRI
loader.

## SwiftShader and QEMU bring-up

`external/swiftshader/` provides a software Vulkan/GLES implementation that
needs no GPU. Cuttlefish enables it with:

```make
BOARD_VENDOR_SEPOLICY_DIRS += device/google/cuttlefish/shared/swiftshader/sepolicy
PRODUCT_REQUIRES_INSECURE_EXECMEM_FOR_SWIFTSHADER := true
```

SwiftShader JITs code, so it needs writable-executable memory and a matching
SELinux exception. AOPC used SwiftShader to boot a full UI before native Mesa
drivers were available.

Three fixes were needed for the QEMU display, each hiding the next:

1. `drm/virtio` accepted only `DRM_FORMAT_HOST_XRGB8888` and
   `DRM_FORMAT_HOST_ARGB8888`. SurfaceFlinger composites to `RGBA_8888`, which
   is `DRM_FORMAT_ABGR8888`, so every `ADDFB2` failed with `ENOENT`. The
   transport supports `VIRTIO_GPU_FORMAT_R8G8B8A8_UNORM`, but the driver did not
   offer it. virtio names formats by memory byte order and DRM by little-endian
   word, so `ABGR8888` maps to `R8G8B8A8_UNORM`; swapping them causes red/blue
   exchange.
2. Pixels never reached the PC:
   `vrend_renderer_transfer_iov: context error reported 6 "BootAnimation" Illegal resource 9`.
   On a context-init host, the kernel does not create a virgl context in
   `gem_object_open()`, so `context_created` is false and buffers are never
   attached. The context is created later by the first transfer ioctl, after
   buffers already missed attach. minigbm's `cross_domain` backend calls
   `CONTEXT_INIT`, but its `virgl` backend did not. Nothing fails in the guest.
3. Buffers had to be linear while SwiftShader rendered on the CPU.

The QMP `screendump` trap: it samples QEMU's `DisplaySurface`, which is not
updated for a dmabuf/GL scanout, so it returns a black frame. The cursor plane
takes the non-GL path and does appear, making the capture look like a black
screen with a cursor, which is also what a real scanout failure looks like.
Use `./build.sh run` (VNC on `127.0.0.1:5901` over SSH),
`DISPLAY_MODE=gtk ./build.sh run` for a local window, or `./build.sh test`,
which takes a `screencap` inside the guest and works headlessly.

`blob=on` resources segfault QEMU 10.2.1. `blob=on` shares buffers between guest
and host, but made no measurable difference, because virgl already keeps large
buffers on the PC side, and it crashes the PC:

```
qemu-system-x86[189101]: segfault at 0 ip ... error 4 in libc.so.6[1aa362]

#0  __strcmp_evex          rsi = 0x0
#1  cpr_delete_fd ()
#2  qemu_ram_free ()       <- a virtio-gpu worker thread
```

`qemu_ram_free()` gets a NULL name from `memory_region_name()` for an unparented
object, and `cpr_delete_fd()` calls `strcmp` with it. It requires both `blob=on`
and `-object memory-backend-memfd` (so `cpr_state.fds` is non-empty). Set
`BLOB=on` only when host QEMU has the fix. The crash was diagnosed from an
apport core dump in `/var/crash` with `apport-unpack` and
`libvirglrenderer1-dbgsym`.

`GPU=plain` is broken separately:
`RenderEngine::validateOutputBufferUsage()` is a `LOG_ALWAYS_FATAL_IF` on
`USAGE_HW_RENDER`, so SurfaceFlinger aborts with
"output buffer not gpu writeable".

### GTK with a forwarded X display

`DISPLAY_MODE=auto` originally treated any set `DISPLAY` as local and used
`gtk,gl=on`. Over SSH X11 forwarding (MobaXterm, PuTTY), `gl=on` wants a local GL
context and GTK lacks a `GdkMonitor`, so each frame logs:

```
qemu: Gdk: gdk_monitor_get_refresh_rate: assertion 'GDK_IS_MONITOR (monitor)' failed
```

The assertion is harmless, but the message floods stdout shared with
`-serial mon:stdio`, interleaving and cutting guest log lines.

Now `auto` opens a GTK window whenever `DISPLAY` or `WAYLAND_DISPLAY` is set,
whether local `:0` or forwarded `localhost:10`, with `gl=on`. VNC is opt-in
through `DISPLAY_MODE=vnc`: QEMU uses `egl-headless` on the PC GPU and sends
finished frames. `DISPLAY_MODE=gtk` forces a window with `gl=on`; without GL,
GTK takes the non-GL scanout and shows the black-screen-with-cursor failure.

## drm_hwcomposer

Add to `device.mk`:

```make
PRODUCT_PACKAGES += com.android.hardware.graphics.composer.drm_hwcomposer

PRODUCT_VENDOR_PROPERTIES += \
    vendor.hwc.drm.device=/dev/dri/card0
```

Do not copy Cuttlefish's
`ro.vendor.hwc.drm.present_fence_not_reliable=true` or
`ro.vendor.hwcomposer.pmem=/dev/block/pmem1`, both of which are crosvm
workarounds. Intel and AMD use the generic atomic KMS path; vendor backends for
Imagination, HiSilicon, Amlogic, and MediaTek are not needed.

`/dev/dri/card0` is hardcoded. Laptops with external monitors or desktops with
multiple outputs require connector enumeration work.

## Bring-up sequence

1. Kernel boots, `/dev/dri/card0` exists, and `modetest` enumerates connectors.
2. SwiftShader displays the UI without a GPU driver.
3. minigbm `pc` builds, loads, and allocates buffers.
4. drm_hwcomposer composites with hardware planes and real vsync.
5. Mesa GL iris runs, using `-Dmesa-clc=system`.
6. Mesa GL radeonsi runs.
7. Vulkan ANV, then RADV.

## Debugging

```bash
# on AOPC
modetest -c                       # connectors, modes, planes
cat /sys/kernel/debug/dri/0/name  # bound kernel driver
dumpsys SurfaceFlinger
logcat -s SurfaceFlinger:V hwc-drm:V gralloc:V

# Mesa
setprop vendor.mesa.debug 1
MESA_LOADER_DRIVER_OVERRIDE=iris   # force a driver
LIBGL_ALWAYS_SOFTWARE=1            # bisect GPU vs. stack
```

On the kernel side use `dmesg | grep -iE 'i915|amdgpu|drm'`. AMD firmware
load failures are quiet, so check explicitly.

## On-disk shader cache

Mesa disables the shader cache on Android by default. In
`src/util/disk_cache_os.c`, `disable_by_default = true` is compiled under
`DETECT_OS_ANDROID`, because Android apps are expected to use
`EGL_ANDROID_blob_cache`. A translated ARM game is a normal x86_64 Mesa client
and can use the disk cache once it is enabled.

No Mesa patch or rebuild is needed: the settings are ordinary Android
properties. `os_get_option_secure()` skips `secure_getenv` and falls through to
`os_get_android_option()`, which lowercases the variable, replaces `_` with `.`,
and searches `debug.`, then `vendor.`, then the bare name:

| Mesa variable | Android property |
|---|---|
| `MESA_SHADER_CACHE_DISABLE` | `debug.mesa.shader.cache.disable` |
| `MESA_SHADER_CACHE_DIR` | `debug.mesa.shader.cache.dir` |
| `MESA_SHADER_CACHE_MAX_SIZE` | `debug.mesa.shader.cache.max.size` |

`aopc_seed.sh` sets them every boot because the properties are volatile and
there is no `persist.` prefix. The cache is
`/data/aopc/mesa/mesa_shader_cache`, capped at 256M instead of Mesa's 1 GB
default because it is shared on a 14 GB `/data`.

### The bucket trap

Mesa shards cache entries into `"%s/%c%c"` of the cache key: 256 buckets, each
created on demand. An Android app's umask is `077`, so the first app to create a
bucket makes it `0700`, and other apps silently fail to write there. The seed
script pre-creates all 256 buckets as `1777` (sticky, so one app cannot unlink
another's entry). Hardware tests confirm the buckets stay `1777` after a game
runs because `find_or_mkdir_if_needed()` does not re-chmod existing
directories.

Cache files stay `0600` owned by the writing app. Another app gets a cache miss
and recompiles, which is the same as running without the cache and is harmless.

### Measured effect

Same level and device, only the cache differing:

| Run | Launch to `Fully drawn` | New cache entries |
|---|---|---|
| Cold (cache cleared) | 21.81 s | 56 |
| Warm (163 entries) | 20.84 s | 0 |

The warm run writing zero entries shows that the cache is read. The roughly one
second gain is small because startup is bound by Houdini translation, not shader
compilation; the benefit appears on later scene and material loads. The logcat
line `Fully drawn <activity>: +NNs` measures launch to first frame and is more
useful than screenshot polling.

### Validation-layer trap

`debug.mesa.zink.debug=validation` looks like the shader-cache properties but
is dangerous because no validation layer is installed. zink's reaction to a
missing layer used to kill the process:

1. `zink_create_instance()` creates the Vulkan instance, checks
   `ZINK_DEBUG_VALIDATION`, finds neither `VK_LAYER_KHRONOS_validation` nor
   `VK_LAYER_LUNARG_standard_validation`, logs
   `Failed to load validation layer`, and jumps to `fail`.
2. `zink_destroy_screen()` finds `screen->instance` set, but the instance
   dispatch table is loaded after the validation check, so
   `screen->vk.DestroyInstance` is still NULL.
3. Teardown calls through that slot (`call *0x56e0(%rbx)` in the shipped
   library at `rip = 0`), causing SIGSEGV on the app's RenderThread.

Mesa patch `0009` makes a missing layer non-fatal (logs it and continues
without validation) and destroys the instance through the loader's
`vkGetInstanceProcAddr` instead of an unloaded slot. With the property still
set, both games ran and `/data/tombstones` stayed empty.

`aopc_mesa_debug.sh` never sets `debug.mesa.zink.debug`; setting it by hand
means running without validation.
