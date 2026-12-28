# 05 — Mesa graphics

Upstream Mesa is pinned at **26.3.3** (the mirror's archive sha256 is
`4bc4d2e6…` in `tools/sync-sources.sh`; its tree is byte-for-byte the official
release tarball, whose own sha256 `36d5dd6f…` upstream publishes in the release
notes), and the port carries **13** patches on top of it.

## Building Mesa (`./build.sh mesa`, BEFORE `android`)

Upstream `android_17/external/mesa3d` is only the **source** — Soong's
`Android.bp` builds just gfxstream/virtio guest modules, no gallium driver.
`tools/build-mesa.sh` cross-builds out-of-tree with meson + NDK into
`out/mesa/`, installed as device prebuilts under
`android_17/device/aopc/aopc/mesa/` (`lib64/…`, `lib/…`; recipe
versioned, the ~20 MB of `.so` gitignored).

- Defaults: `DRIVERS=iris,crocus,radeonsi,r600,nouveau,virgl,softpipe,zink`,
  `VULKAN_DRIVERS="nouveau intel"` (dropped with zink if no rustc ≥1.82 for NAK),
  and the renderer is the card's OWN driver -- iris, crocus, radeonsi, r600,
  virgl -- with zink only on nouveau, where NVIDIA's own GL driver is not an
  option on Turing and later (measured; the review note is local-only and
  gitignored).
  `ABIS="x86_64 x86"` — **both ABIs required** (64-bit Mesa alone renders SF
  while every 32-bit app aborts).
- Shipped as `cc_prebuilt_library_shared` (never `PRODUCT_COPY_FILES` — the
  build rejects ELF there): `libEGL_mesa` + `libGLESv2_mesa` (installed under
  `egl/`, `_mesa` SONAME so they resolve as `libEGL_${ro.hardware.egl}.so`),
  `libgallium_dri` (direct NEEDED on the vendor lib path), `vulkan.nouveau`
  (NVK Android HAL).
- radeonsi builds LLVM-free (`-Damd-use-llvm=false`, ACO); softpipe is the
  mandatory safety net (no ANGLE/SwiftShader GL on the image — no match =
  zygote `couldn't find an OpenGL ES implementation` crash-loop).
- A failed `mesa` build leaves the previous `.so` in place and `android`
  still succeeds — always check mesa's own exit code.

## Patches

The series is thirteen patches, and the numbering is the series' own:

- `0001`: the PC's EGL — any KMS device, no DRM master, and the GPU that
  drives the display.
- `0002`: softpipe advertises dmabuf import when the winsys has a DRM fd.
- `0003`: the nouveau display target and the pushbuf dump.
- `0004`: zink applies the dma-buf plane offset when binding a single-plane
  import.
- `0005`: the driver reads the app's own name out of Android.
- `0006`: vendor the meson subprojects, so the build needs no network.
- `0007`: drop upstream's `android/Android.mk` (Soong blocks `Android.mk`
  under `external/`).
- `0008`: carry AOSP's Soong conversion across to 26.3.3 — the emulator's
  gfxstream and virtgpu glue, which Soong parses but this product never builds.
- `0009`: let zink survive a missing validation layer instead of calling a
  NULL `vkDestroyInstance` (see "The validation-layer trap" below).
- `0010`: the app's own identity in the driver's drirc — the per-app options
  (see [19-gl-spoofing](19-gl-spoofing.md)).
- `0011`: the shader cache is on by default on Android too.
- `0012`: the drirc's own comments point at the patches that carry the work.
- `0013`: the common per-app Vulkan identity options (including device type) are shared by ANV, RADV and NVK.
- `patches/android/external/minigbm/0001–0012`: pc platform, virgl context,
  amdgpu dumb/GTT, simpledrm fallback, display-node selection, …
- `frameworks/native` 0001: SurfaceFlinger composites on the display GPU
  under PRIME render offload.

## Vulkan on Android x86, and why it is Mesa's

**Android's Vulkan loader is not Mesa's, but every hardware Vulkan driver
for an x86 GPU is.** The loader is AOSP's (`frameworks/native`), and it
picks a HAL **by name**: it dlopens `/vendor/lib64/hw/vulkan.<name>.so` and
calls `hw_get_module`. The port's patch 0033 puts the port's own name
(`vendor.aopc.vulkan_hal`) first, so the choice is per machine and not per
build.

What is behind that name is Mesa:

* `vulkan.intel.so` — **ANV**, Intel's Vulkan driver (Gen8 and newer)
* `vulkan.nouveau.so` — **NVK**, NVIDIA's (Turing and newer; it needs the
  nouveau kernel driver and the NVIDIA GSP firmware, and the image carries
  both)
* `vulkan.adreno.so` — the **same ANV binary under the name the device
  claims**, so the Vulkan identity the port reports (Adreno 740, Qualcomm)
  comes from the drirc's `force_vk_*` options and not from a Qualcomm
  driver
* AMD -- **RADV**, on the x86_64 ABI. In Mesa 26 RADV does NOT need LLVM:
  the AMD shaders go through Mesa's own ACO compiler
  (`src/amd/compiler/`), so there is no guest LLVM in the vendor partition
  and nothing else has to change.

The only Vulkan implementation on an x86 machine that is *not* Mesa is
SwiftShader (`vulkan.pastel`), which is software and is deliberately not
installed: a software Vulkan HAL makes every app that probes Vulkan succeed
and then render in software, which is worse than having no Vulkan at all
(the app falls back to OpenGL ES and renders on the real GPU).

So **Vulkan on Android x86 needs Mesa**, and the port needs three of Mesa's
Vulkan drivers (ANV, NVK and RADV) for the vendors a PC can present.
Zink is the other direction — GLES implemented on top of that same Vulkan
driver — and it is what the `AOPC (Vulkan mode)` GRUB entry turns on.

## GPU selection at boot

`pc_select_egl.sh` runs as `pc-select-egl` on `early-init` (BLOCKS init) and
publishes `vendor.pc.gpu` (→ `ro.hardware.egl`), `vendor.pc.vulkan_hal`,
`vendor.pc.hwc.pf_unreliable` from sysfs. Hard-won mapping: sysfs says
`virtio-pci` (transport), Mesa matches `virtio_gpu` — the script translates,
else QEMU rejects its only GPU on all EGL retries → swrast `fd=-1` → 5 s
texture-abort reboot loop. Verified: `renderer: virgl (…host GPU…)`, 0
rejects, launcher in ~82 s.


---

<!-- Deep detail merged from doc/05-graphics.md (2026-10-08 docs merge) -->

# 05 — Graphics: Intel iGPU + AMD GPU

**This is the hard part of the project.** Read [01-design.md](01-design.md) §3
first for the evidence behind the claims here.

---

## 1. The target stack

```
        SurfaceFlinger  /  apps
                 │
    ┌────────────┴─────────────┐
    │                          │
 gralloc (AIDL)          EGL / GLES / Vulkan
 minigbm                 Mesa: iris | radeonsi
 -DDRV_I915                    ANV   | RADV
 -DDRV_XE                         │
 -DDRV_AMDGPU                     │
    │                             │
    └────────────┬────────────────┘
                 │
        drm_hwcomposer (HWC3 AIDL)
                 │
            /dev/dri/card0
                 │
      kernel: i915 | xe | amdgpu
```

Three of these four layers are ready or nearly ready. **Mesa is not.**

| Layer | State | Work |
|---|---|---|
| kernel DRM | config only | [03-kernel.md](03-kernel.md) §3 |
| drm_hwcomposer | ✅ ready | none |
| minigbm | Intel ✅ (needs `platform=intel`, §3.0) / AMD ❌ | §3 below — small |
| Mesa | ❌ not built at all | §4 below — **large** |

---

## 2. One image, both vendors

minigbm selects its backend **at runtime** by DRM driver name.
`external/minigbm/drv.c:101`:

```c
drm_version = drmGetVersion(fd);
...
    if (!strcmp(drm_version->name, b->name)) {
```

So a single `libgralloc.qcom` with `DRV_I915`, `DRV_XE` and `DRV_AMDGPU`
all compiled in serves Intel and AMD from one build. That is exactly what a
generic PC image wants.

(The library is minigbm's `libminigbm_gralloc` under the vendor's name: it is
linked into every armed app, so its file name is in the game's own maps, and
the file's name is what the game reads -- `docs/50`.)

Mesa works the same way — the DRI loader picks `iris`, `crocus` or `radeonsi`
based on the PCI ID, provided all are built into the shipped library.

**Design decision: build one universal image.** Do not fork per-vendor.

---

## 3. minigbm — adding AMD

### 3.0 First, do not ship platform `generic`

Before any of the AMD work below, make sure the product actually selects a
platform that compiles GPU backends in. `generic` defines **no** `DRV_*` at
all:

```blueprint
generic_cflags = ["-DHAS_DMABUF_SYSTEM_HEAP"]
```

This is a trap, because `drv.c` registers `backend_virtgpu` *unconditionally*,
outside any `#ifdef`. So `generic` allocates fine against QEMU's virtio-gpu and
the entire VM bring-up passes — then fails on every real GPU. On Meteor Lake:

```
E ...allocator-service.minigbm: Failed to initialize Minigbm AIDL allocator.
avc: denied { ioctl } path="/dev/dri/card0" ioctlcmd=0x6400   (DRM_IOCTL_VERSION)
     scontext=hal_graphics_allocator_default tcontext=graphics_device
```

minigbm asks the kernel for the driver name, gets `i915`, finds no matching
entry in its backend table and exits. init restarts it every five seconds
forever, and **nothing ever logs the actual reason**.

The symptom looks nothing like gralloc. SurfaceFlinger reaches

```
I SurfaceFlinger: SurfaceFlinger's main thread ready to run. Initializing graphics H/W...
D SurfaceFlinger: Threaded RenderEngine with SkiaGL Backend (Ganesh)
```

and then goes silent for the rest of the boot. It never publishes
`SurfaceFlingerAIDL`, so every other process blocks behind
`Waited one second for SurfaceFlingerAIDL`, and the boot stalls with **zero
crashes, zero watchdog kills and zero DRM errors** — the kernel side is
perfectly healthy, i915 bound, firmware loaded, `/dev/dri/card0` present.
Debugging starts at SurfaceFlinger and the cause is two services away.

Use `intel`, which is already upstream and needs no patch:

```makefile
$(call soong_config_set,minigbm,platform,intel)
```

`i915.c` and `xe.c` are self-contained — they include only `xf86drm.h` — so
this covers i915 (through Meteor Lake) and Xe (Lunar Lake and newer) at the
cost of a flag. `backend_virtgpu` stays compiled in, so the QEMU loop is
unaffected. AMD is the part that genuinely needs work; that is the rest of §3.

### 3.1 The gap

`external/minigbm/Android.bp` defines platforms `generic`, `intel`, `meson`,
`msm`, `mt8186`, `mt8188`, `mt8196`. Intel maps to:

```blueprint
intel_cflags = [
    "-DDRV_I915",
    "-DDRV_XE",
]
```

`amdgpu.c` and `backend_amdgpu` exist and are guarded by `#ifdef DRV_AMDGPU`,
but **nothing in Soong ever defines it** — only the ChromeOS `Makefile` does.

### 3.2 The `pc` platform

**Status: implemented, Intel only.** The AMD half below is still to do.

There is a second reason for a custom platform beyond AMD, and it bites first.
Stock `intel` boots far enough to light the panel — eDP-1 connects at 60 Hz,
drm_hwcomposer sets power mode 2 — and then kills SurfaceFlinger 41 times over:

```
E surfaceflinger: Mapping failed.
W Gralloc5: lock(0x…, …) failed: 3            ← BAD_VALUE
E surfaceflinger: Buffer was not locked.
E skia   : ** ERROR ** Could not create EGL image, err = (0x300c)   ← EGL_BAD_PARAMETER
F SurfaceFlinger: Failed to create a valid texture. […]:[384,384] isWriteable:1 format:1
```

`i915_add_combinations()` adds linear combinations at priority 1 and then
overrides them with X-tiled (2) and Y/4-tiled (3) for every usage that carries
no explicit `BO_USE_SW_*` or `BO_USE_LINEAR` flag — which is precisely how
SurfaceFlinger allocates a GPU texture. And `i915_bo_map()` only takes the mmap
path when `tiling == I915_TILING_NONE`:

```c
if (bo->meta.tiling == I915_TILING_NONE) {
        if (i915->has_mmap_offset) {
```

So a tiled buffer cannot be locked for CPU access at all. Under Mesa that is
correct and desirable. Under SwiftShader — which reads and writes every pixel
with the CPU — it is fatal, and the renderer really is software:

```
ANGLE (Google, Vulkan 1.3.0 (SwiftShader Device (LLVM 16.0.0)), SwiftShader driver-5.0.0)
```

Hence `pc` = `intel` + a linear-only allocation policy:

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
    "pc":      pc_cflags,          // <-- bare-metal x86, linear-only
    "msm":     msm_cflags,
    ...
```

`DRV_PC_FORCE_LINEAR` does two things in each of `i915.c` and `xe.c`: it points
`*_get_modifier_order()` at a one-entry `DRM_FORMAT_MOD_LINEAR` array, and it
returns early from `*_add_combinations()` before any tiled combination is
registered. Both paths matter — the first covers `create_with_modifiers`, the
second the plain create path.

Linear costs real performance, but nothing is rendering on the GPU yet, so
there is none to lose. **Drop the flag (revert the product to `intel`) as soon
as Mesa is shipping** — §4 — since by then tiling is pure gain and the CPU is
no longer touching these buffers.

**No new library module is required**, and adding one would be a mistake. An
earlier draft of this document proposed a `libminigbm_gralloc_pc` /
`gralloc.minigbm_pc` pair mirroring the `_intel` block. That is dead weight
here: the AIDL allocator service and `mapper.minigbm` both hard-code
`libgralloc.qcom`, so a parallel library would be built and never loaded.

```blueprint
cc_binary {
    name: "android.hardware.graphics.allocator-service.minigbm",
    defaults: ["minigbm_cros_gralloc_defaults"],
    shared_libs: [ …, "libgralloc.qcom", … ],
```

The `soong_config_variable` select sits in `minigbm_defaults`, which every one
of those modules inherits, so setting the product's platform reaches all of
them at once. The existing `libminigbm_gralloc_*` variants only exist for the
legacy gralloc0 HAL.

One wrinkle worth knowing: `libgralloc.qcom` also sets `cflags:
generic_cflags` on itself. Soong *appends* those to whatever the defaults
contribute rather than replacing them, so the library ends up with both — which
is why `pc_cflags` repeats `-DHAS_DMABUF_SYSTEM_HEAP` rather than relying on it,
and why switching platforms does not silently drop the dma-buf heap path.

For the AMD half, add `-DDRV_AMDGPU` to `pc_cflags` and `libdrm_amdgpu` to the
shared libs of `libgralloc.qcom`. `libdrm_amdgpu` is already a buildable
Soong module (`external/libdrm/amdgpu/Android.bp`).

> `amdgpu.c` includes `<amdgpu.h>` and `<amdgpu_drm.h>` and pulls in minigbm's
> `dri.c`, which dlopens a Mesa gallium driver. AMD gralloc therefore depends on
> §4 landing first — it is not a flag flip, unlike the Intel side.

### 3.3 Device wiring

In `device/aopc/aopc/device.mk`, following the idiom used by
`device/linaro/dragonboard/shared/graphics/minigbm_msm/device.mk:18`:

```make
$(call soong_config_set,minigbm,platform,pc)

PRODUCT_PACKAGES += \
    android.hardware.graphics.allocator-service.minigbm \
    mapper.minigbm
```

### 3.4 Upstreaming

Split this in two before sending anything.

The AMD half — a platform that compiles `DRV_AMDGPU` alongside the Intel
backends — is small, generally useful and belongs upstream; sending it reduces
the long-term rebase burden.

`DRV_PC_FORCE_LINEAR` does **not** belong upstream. It is a bring-up crutch that
trades correctness-under-SwiftShader for performance, and it should be deleted
from this tree rather than upstreamed once §4 lands. Keeping it local also keeps
the reminder visible.

---

## 4. Mesa — the critical path

### 4.1 The problem restated

`external/mesa3d/Android.bp` is 701 lines and builds **only** gfxstream /
virtio guest modules. Zero native GPU drivers. The full upstream source is
present — `src/gallium/drivers/{iris,crocus,radeonsi,llvmpipe,zink}`,
`src/intel` (ANV), `src/amd` (RADV) — but Soong never compiles any of it.

AOSP 17's Mesa integration exists purely to serve virtualized guests.

### 4.2 Option A — regenerate `Android.bp` via meson2hermetic

The documented path. From `external/mesa3d/README.aosp.md`:

```sh
git clone -b meson2hermetic https://github.com/gurchetansingh/mesonbuild.git
cd external/mesa3d
python3 ~/meson/meson.py convert android aosp_mesa3d
```

You would regenerate with the driver set you want, roughly:

```
-Dgallium-drivers=iris,crocus,radeonsi,llvmpipe,zink
-Dvulkan-drivers=intel,amd
-Dplatforms=android
-Dandroid-libbacktrace=disabled
```

**Pros:** stays inside the AOSP build; hermetic; matches Google's intent.

**Cons:**
- Depends on a **third-party fork of meson** that is not in your tree
- The `aosp_mesa3d` preset is not in the tree either — it ships with that fork
- Unknown whether the converter handles the full native driver set; it was
  plainly exercised for the gfxstream subset only
- LLVM dependency: `radeonsi`, `llvmpipe` **and `iris`** need LLVM in Mesa 26.2
  and later — 26.3.3 included (see §4 — `with_driver_using_cl` forces CLC).
  AOSP's prebuilt LLVM is not
  packaged as a Mesa-consumable library. **This was the sharpest edge in the
  whole approach**, and `-Dmesa-clc=system` is what blunts it: LLVM is needed to
  *build* the CL compiler on the host, never to link the target driver.

**Verdict:** try this first, timebox it hard (a week). If the converter
chokes on `radeonsi`/LLVM, switch to Option B without sunk-cost hesitation.

### 4.3 Option B — out-of-tree meson build, import as prebuilts

Build Mesa the way every other Android GPU vendor does: separately, with the
NDK, then drop the `.so` files into `vendor/`.

```
mesa (meson + NDK cross-file)  →  libgallium_dri.so
                                  libEGL_mesa.so
                                  libvulkan_intel.so
                                  libvulkan_radeon.so
                                       │
                                       ▼
                          vendor/aopc/proprietary/lib64/
                                       │
                                       ▼
                          prebuilt_* modules in Android.bp
```

Cross-file sketch (`android-x86_64.cross`):

```ini
[binaries]
c = 'x86_64-linux-android34-clang'
cpp = 'x86_64-linux-android34-clang++'
ar = 'llvm-ar'
strip = 'llvm-strip'
pkg-config = 'pkg-config'

[host_machine]
system = 'android'
cpu_family = 'x86_64'
cpu = 'x86_64'
endian = 'little'
```

**Pros:**
- Decoupled from AOSP's build entirely — iterate on Mesa independently
- You control LLVM: build or vendor your own, no AOSP LLVM fight
- Well-trodden — this is how Android-x86 and the various Mesa-on-Android
  efforts have always done it
- Upstream Mesa has genuine Android support (`-Dplatforms=android`), actively
  maintained for ARM SoCs; the x86 drivers are the same codebase

**Cons:**
- Prebuilt blobs in your tree — worse hygiene, manual refresh
- You own the NDK/AOSP ABI-compatibility question
- Vendor/system ABI boundaries need care (`LOCAL_PROPRIETARY_MODULE`)

**Verdict:** the pragmatic path, and where I expect you to end up.

### 4.4 Recommendation

Timebox Option A to one week. Default to Option B. Either way, **do not put
Mesa on the critical path for first boot** — use SwiftShader (§5).

### 4.5 Driver selection per vendor

| Hardware | Gallium (GL) | Vulkan |
|---|---|---|
| Intel Gen8–Gen12 (Broadwell → Alder Lake) | `iris` | ANV (`intel`) |
| Intel Gen4–Gen7 (older) | `crocus` | — |
| Intel Xe / Arc / Lunar Lake+ | `iris` (via `xe` kernel driver) | ANV |
| AMD GCN / RDNA | `radeonsi` | RADV (`amd`) |
| Software fallback | `llvmpipe` | SwiftShader |

Build them all in. Runtime PCI-ID matching handles selection.

⚠️ **`iris` requires LLVM too, in Mesa 26.2 and later** (26.3.3 included).
This section said it did not,
and that was true of older Mesa. `meson.build` now puts `with_gallium_iris` in
`with_driver_using_cl`, which forces `with_clc` on, and `with_clc` enables LLVM
unconditionally:

```
meson.build:935: ERROR: Feature llvm cannot be disabled: CLC requires LLVM
```

There is no option to turn that off — it is computed from the driver list, not
read from user input.

The way through is `-Dmesa-clc=system`, which takes the other branch of that
`if`: `with_clc` collapses to `with_gallium_rusticl` (off here), so **no LLVM is
cross-compiled for Android at all** — it stays a build-host dependency, which is
the part that actually mattered. The price is two native binaries, `mesa_clc`
and `vtn_bindgen2`, built once from the same tree with `-Dinstall-mesa-clc=true`
against the host's LLVM. `tools/build-mesa.sh` does this.

So Intel-first is still right, but not for the reason given here. It is right
because `iris` needs no LLVM *on the target*, and because minigbm already has an
`i915` backend while `amdgpu.c` does not work without the Mesa DRI loader.

---

## 5. SwiftShader — the bring-up unblock

`external/swiftshader/` is present with a working `Android.bp`. It is a pure
software Vulkan/GLES implementation needing no GPU driver at all.

Cuttlefish's usage, from `device/google/cuttlefish/shared/swiftshader/`:

```make
BOARD_VENDOR_SEPOLICY_DIRS += device/google/cuttlefish/shared/swiftshader/sepolicy
PRODUCT_REQUIRES_INSECURE_EXECMEM_FOR_SWIFTSHADER := true
```

Note `INSECURE_EXECMEM` — SwiftShader JITs, so it needs writable-executable
memory and a matching SELinux exception. Copy Cuttlefish's sepolicy directory.

**Use SwiftShader to reach a booting Android UI on bare metal before Mesa
works at all.** This is what keeps a 1–3 month Mesa effort off your critical
path, and it means you debug the HAL long tail against a working display
instead of blocked behind a GPU driver.

---

### 5.1 Making the QEMU display work

The VM renders the boot animation and UI. Getting there took three fixes, all
carried in `patches/`, and each one hid the next.

**1. virtio-gpu would not accept Android's format.** `drm/virtio` advertised a
single plane format and rejected everything else:

```c
if (mode_cmd->pixel_format != DRM_FORMAT_HOST_XRGB8888 &&
    mode_cmd->pixel_format != DRM_FORMAT_HOST_ARGB8888)
        return ERR_PTR(-ENOENT);
```

SurfaceFlinger composes into `RGBA_8888` → `DRM_FORMAT_ABGR8888`, so every
`ADDFB2` failed. The transport could always carry it —
`VIRTIO_GPU_FORMAT_R8G8B8A8_UNORM` is in the uapi header and QEMU maps it — the
driver simply never offered it. Note virtio names formats by memory byte order
and DRM by little-endian word, so `ABGR8888 → R8G8B8A8_UNORM` looks reversed
and is correct; swapping them compiles and shows as red/blue exchanged.

**2. Pixels never reached the host.** With framebuffers finally being created,
the screen was still black, and the host was logging:

```
vrend_renderer_transfer_iov: context error reported 6 "BootAnimation" Illegal resource 9
```

On a context-init host the kernel does not create a virgl context in
`gem_object_open()`, so `context_created` is false and **no buffer is ever
attached**. The context is created later by the first transfer ioctl, after
every buffer already missed its attach. minigbm's `cross_domain` backend calls
`CONTEXT_INIT`; its `virgl` backend never did. Nothing fails in the guest —
allocation, commits and presents all succeed and the host receives nothing.

**3. Buffers had to be linear**, since the renderer is SwiftShader on the CPU
(§3.2).

### 5.2 The screendump trap

`ENOENT` for a refused format cost a lot of time — it reads as a missing GEM
handle, so the search starts at buffer imports rather than the format list. But
the worse trap was the measuring instrument:

**QMP `screendump` cannot read a GL scanout.** It samples QEMU's
`DisplaySurface`, which is not updated for a dmabuf/GL scanout, so it returns an
all-black frame no matter what is genuinely on screen. Worse, the *cursor* plane
takes the non-GL path and does appear — so the capture looks plausible and is
wrong: a black screen with a lone cursor, which is also exactly what a real
scanout failure looks like.

This produced a false negative that survived several correct fixes and led to
the conclusion that the display still did not work when it did. To actually
look at the guest:

```sh
./build.sh run                      # over SSH: picks VNC on 127.0.0.1:5901
DISPLAY_MODE=gtk ./build.sh run     # force a GTK window on a local display
```

Trying to guess which display the user *meant* got this wrong twice, in
opposite directions: keying off `SSH_CONNECTION` took away the attached monitor,
and then keying off the shape of `DISPLAY` took away the forwarded window. Both
work. Do not guess (§5.4). Verified end-to-end with an RFB client: a full 2560x1600 frame
of the launcher, wallpaper and all.

`./build.sh test` captures the UI from *inside* the guest with `screencap`
(written base64 over a virtio-console port), which is independent of scanout and
works headlessly. That is the check to trust.

### 5.3 Blob resources segfault QEMU 10.2.1

`blob=on` lets the guest and host share buffers instead of copying every frame
through the virtqueue, so it looks like the obvious win at 2560x1600. It is off
by default anyway, for two reasons: it made no measurable difference — Mesa's
virgl already keeps the heavy buffers host-side — and it crashes the host.

Three crashes, all byte-identical, and all in the same place:

```
qemu-system-x86[189101]: segfault at 0 ip ... error 4 in libc.so.6[1aa362]

#0  __strcmp_evex          rsi = 0x0
#1  cpr_delete_fd ()
#2  qemu_ram_free ()       <- a virtio-gpu worker thread, not the main loop
```

`error 4` is a userspace *read* of address 0, and the faulting instruction is
the second load of `strcmp` — so this is `strcmp(valid, NULL)`, a plain missing
NULL check rather than memory corruption. `qemu_ram_free()` does:

```
mov  0x10(%r12),%rdi      ; block->mr
call <memory_region_name>
mov  %rax,%rdi            ; name -- NULL here
call <cpr_delete_fd>      ; -> strcmp(elem->name, NULL)
```

The block being freed is a 1 MiB `RAMBlock` with an empty `idstr` — a
host-visible blob resource — and its `MemoryRegion` has a NULL QOM parent
(`Object::parent` at `mr+0x20` reads 0). `memory_region_name()` falls back to
`object_get_canonical_path_component()`, which returns NULL for an unparented
object. So the name is NULL and `cpr_delete_fd()` walks its list comparing
against it. That is a QEMU bug, not a misconfiguration.

It needs *both* halves of what `blob=on` turns on, which is why it appeared only
once Mesa started driving virgl for real:

- `blob=on` — so blob resources are allocated and freed at all. SwiftShader
  never created one, which is why this was invisible for the whole bring-up.
- `-object memory-backend-memfd` — so `cpr_state.fds` is non-empty. The first
  thing `cpr_delete_fd()` does is `test %rbx,%rbx; je <ret>` on the list head,
  so with an empty list the NULL name is never dereferenced.

Set `BLOB=on` to opt back in once the host QEMU carries a fix.

Worth repeating the method, because guessing was losing: the crash would not
reproduce under load, and what settled it was the core dump apport had already
written to `/var/crash` — `apport-unpack` plus `libvirglrenderer1-dbgsym` gave
the backtrace directly. Ubuntu ships no `qemu-system-x86-dbgsym` matching the
`-updates` point release, but the frames that mattered were exported symbols.

`GPU=plain` remains broken for an unrelated reason:
`RenderEngine::validateOutputBufferUsage()` is a `LOG_ALWAYS_FATAL_IF` on
`USAGE_HW_RENDER`, so SurfaceFlinger aborts with "output buffer not gpu
writeable". No format change affects it.

---

### 5.4 GTK onto a forwarded X display

`DISPLAY_MODE=auto` used to treat any set `DISPLAY` as a local screen and pick
`gtk,gl=on`. Over SSH X11 forwarding (MobaXterm, PuTTY) that display is
forwarded, and `gtk,gl=on` is wrong twice over: `gl=on` wants a local GL
context, and GTK cannot find a `GdkMonitor` for a window it does not really
own, so QEMU's per-frame refresh-rate query fails on every frame:

```
qemu: Gdk: gdk_monitor_get_refresh_rate: assertion 'GDK_IS_MONITOR (monitor)' failed
```

The assertion is harmless in itself — a `g_return_if_fail` yielding a 0 refresh
rate — but it floods stdout, which `-serial mon:stdio` shares, so it interleaves
with the guest console and cuts log lines in half:

```
[    6.699643] servicemanager: Notifying media.codeclist.genqemu: Gdk: ...
erator they don't (previously: do) have clients ...
```

`auto` is deliberately simple: if `DISPLAY` or `WAYLAND_DISPLAY` is set, open a
GTK window on it, wherever it points. Both a local `:0` (the monitor attached to
this machine, which an sshed-in shell can still use) and a forwarded
`localhost:10` (your MobaXterm/PuTTY X server) work -- `qemu -display gtk` opens
on either, `gl=on` included. VNC is opt-in via `DISPLAY_MODE=vnc`, because it
costs a client and a tunnel every time:
QEMU renders with `egl-headless` on the host GPU and ships finished frames
instead of pushing X11 traffic per frame. `DISPLAY_MODE=gtk` still forces the
window, and `gtk` carries `gl=on` explicitly — without it the plain GTK path
takes the non-GL scanout and shows the black-screen-with-a-cursor failure
of §5.2.

## 6. drm_hwcomposer

Ready as-is. Add to `device.mk`:

```make
PRODUCT_PACKAGES += com.android.hardware.graphics.composer.drm_hwcomposer

PRODUCT_VENDOR_PROPERTIES += \
    vendor.hwc.drm.device=/dev/dri/card0
```

Do **not** copy Cuttlefish's
`ro.vendor.hwc.drm.present_fence_not_reliable=true` or
`ro.vendor.hwcomposer.pmem=/dev/block/pmem1` — both are crosvm workarounds.
Real i915/amdgpu present fences are reliable.

Vendor backends exist for Imagination, HiSilicon, Amlogic and MediaTek.
**Intel and AMD need none** — the generic atomic KMS path covers them.

### Multi-display

`/dev/dri/card0` is hardcoded above. A laptop with an external monitor, or a
desktop with multiple outputs, will need connector enumeration work. Defer,
but know it is there.

---

## 7. Bring-up sequence

1. Kernel boots, `/dev/dri/card0` exists, `modetest` enumerates connectors
2. SwiftShader UI — display path proven without any GPU driver
3. minigbm `pc` platform builds and loads; gralloc allocations succeed
4. drm_hwcomposer composites — hardware planes, real vsync
5. Mesa GL (`iris` first — needs host LLVM via `-Dmesa-clc=system`, not target)
6. Mesa GL `radeonsi` (LLVM required on the target; still unsolved)
7. Vulkan ANV, then RADV

Steps 1–4 are tractable. Step 5 is where the schedule risk lives.

---

## 8. Debugging

```bash
# on device
modetest -c                       # connectors, modes, planes
cat /sys/kernel/debug/dri/0/name  # which kernel driver bound
dumpsys SurfaceFlinger
logcat -s SurfaceFlinger:V hwc-drm:V gralloc:V

# Mesa
setprop vendor.mesa.debug 1
MESA_LOADER_DRIVER_OVERRIDE=iris   # force a driver
LIBGL_ALWAYS_SOFTWARE=1            # bisect GPU vs. stack
```

`dmesg | grep -iE 'i915|amdgpu|drm'` on the kernel side. AMD firmware load
failures are quiet — check explicitly.

---

## 9. On-disk shader cache

**Off by default on Android, upstream, by design.** `src/util/disk_cache_os.c`
compiles `disable_by_default = true` under `DETECT_OS_ANDROID`, and its own
comment says Android apps are expected to use `EGL_ANDROID_blob_cache`
instead. A translated ARM game is a normal x86_64 Mesa client, so it can use
the disk cache directly — it just has to be switched on.

**No Mesa patch and no rebuild is needed: all three knobs are ordinary
properties.** `os_get_option_secure()` only skips `secure_getenv`; when the
env var is unset it still falls through to `os_get_android_option()`, which
lowercases the name, turns every `_` into `.`, and searches `debug.` then
`vendor.` then the bare name:

| Mesa variable | Android property |
|---|---|
| `MESA_SHADER_CACHE_DISABLE` | `debug.mesa.shader.cache.disable` |
| `MESA_SHADER_CACHE_DIR` | `debug.mesa.shader.cache.dir` |
| `MESA_SHADER_CACHE_MAX_SIZE` | `debug.mesa.shader.cache.max.size` |

`aopc_seed.sh` sets them every boot (the properties are volatile and
`os_get_android_option` has no `persist.` prefix), into
`/data/aopc/mesa/mesa_shader_cache`, capped at **256M** rather than Mesa's
1 GB default because it is one shared directory on a 14 GB `/data`.

### The bucket trap

Mesa shards entries into `"%s/%c%c"` of the cache key — **256 buckets** — and
`mkdir`s each one on demand. An Android app's umask is `077`, so the first app
to touch a bucket creates it `0700`, and **every other app then silently fails
to cache into that bucket**. The seed script therefore pre-creates all 256
buckets `1777` (sticky, so one app cannot unlink another's entry). Verified on
hardware: buckets stay `1777` after a game runs, because
`find_or_mkdir_if_needed()` never re-chmods a directory that already exists.

Cache *files* stay `0600` owned by the writing app. That is benign — a second
app finding another app's entry gets a cache miss and recompiles, which is the
pre-cache behaviour, not an error.

### Measured effect

Same level, same device, only the cache differing:

| run | launch → `Fully drawn` | new cache entries |
|---|---|---|
| cold (cache cleared) | **21.81 s** | 56 |
| warm (163 entries) | **20.84 s** | **0** |

The warm run writing **zero** entries is the proof the cache is read, not just
written. The ~1 s gain is small because startup here is bound by houdini
translation, not shader compilation — the payoff is on later scene and
material loads, not on the first frame.

`Fully drawn <activity>: +NNs` in logcat is the launch → first-frame metric
worth reusing; screenshot polling is too coarse (it catches the launcher
before the game is even foreground).

### The validation-layer trap

`debug.mesa.zink.debug=validation` is a plain property, so it looks as
harmless as the shader-cache knobs above. It is not. This device has **no
validation layer installed**, and zink's reaction to a missing one used to
kill the process:

1. `zink_create_instance()` creates the Vulkan instance, then checks
   `ZINK_DEBUG_VALIDATION` and finds that neither `VK_LAYER_KHRONOS_validation`
   nor `VK_LAYER_LUNARG_standard_validation` is available — it logs
   `Failed to load validation layer` and does `goto fail`.
2. `fail:` calls `zink_destroy_screen()`. The instance exists
   (`screen->instance` is set), but the instance dispatch table is loaded
   *after* that check, so `screen->vk.DestroyInstance` is still **NULL**.
3. The teardown calls through that slot: `call *0x56e0(%rbx)` in the shipped
   library, `rip = 0`, `SIGSEGV`. The whole app dies on its RenderThread.

Patch 0014 changes both halves: a missing layer is no longer fatal (it is
logged and the screen comes up without validation), and the teardown never
calls through an unloaded slot — it asks the loader's own
`vkGetInstanceProcAddr` for `vkDestroyInstance`, so the instance is destroyed
rather than leaked. Verified on hardware with the property still set: both
games run, and `/data/tombstones` stays empty.

**The lesson is general for this port:** a driver option that names a layer
the image does not ship is a footgun, and the property route makes it
one keystroke away. `aopc_mesa_debug.sh` deliberately never sets
`debug.mesa.zink.debug`; if you set it by hand, expect the validation layer
to be missing and the run to be unvalidated.
