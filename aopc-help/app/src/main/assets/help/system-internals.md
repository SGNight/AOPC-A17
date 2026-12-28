## The kernel

The kernel is **mainline Linux v7.3.11**, cloned into `linux/` and built with AOSP's prebuilt clang (`USE_LLVM=1` must stay 1). The configuration is `config/aopc.fragment`, merged over Android's own `kernel/configs/b/android-6.12/android-base.config` through `x86_64_defconfig + merge_config + olddefconfig`. `./build.sh kernel-config` audits the result: 9 DROPPED symbols and nothing wrongly enabled is the known-good baseline, and anything else is a real regression.

The port's own series lives in `patches/linux/` and is applied by `./build.sh sync patches`. Twenty patches, each aimed at something a phone has and a PC does not:

- `0001` lets virtio-gpu accept ABGR8888 and XBGR8888 framebuffers.
- `0002` drops the firmware loader's fallback timeout to 5 seconds.
- `0003` guards nouveau against headless 3D controllers.
- `0004` makes SELinux report permissive mode to userspace av queries as well, so libselinux's own decision agrees with the kernel.
- `0006` keeps `/proc/kallsyms`, `iomem`, `ioports` and `misc` out of an app's reach — a phone's policy denies all four; a PC has no such policy.
- `0007` is an opt-in tracer for the file syscalls an app makes, and `0028` hides the tracer's own status file from the app, so being traced does not show.
- `0008` keeps the x86 modules out of one app's maps; the filter keeps the host's libraries and hides its binaries.
- `0009` gives mt76's USB tracepoint class its own name, fixing an upstream defect that the 7.3 series made fatal to the build.
- `0010` is the path policy: a path is hidden from a named process, including its open and its listing. `0022` takes the rule's uid from the publisher, so a process that renames itself does not slip out of it.
- `0014` makes the ACPI interpreter report a `DerefOf` of a non-reference as a type error rather than as an unknown class.
- `0015` makes the ThinkPad ACPI driver use the kernel's own EC interface instead of the firmware's vendor method, which is what brought the fan interface back.
- `0016` gives the path policy's table room for 1024 rules.
- `0017` makes an armed app read the tablet's memory, not the host's.
- `0018` hides the port's own boot from the apps.
- `0021` tells the apps the phone's own release string and machine.
- `0029` makes the maps filter answer a reader that is not the app the rule was written for with the phone's own answer.
- `0030` makes an armed app read the phone's CPU file and not the host's.
- `0031` hides the debugging socket from the armed apps, so a walk of the system's own socket table does not find it.

Two rules about the kernel are worth stating plainly. First, the 7.3 series is fine **because** the port keeps its APEXes uncompressed, which keeps init on one mount namespace; re-compressing them brings back a boot stall on `servicemanager.ready`. Second, the port's kernel is permissive SELinux, and that is a deliberate decision of the port, not an oversight.

## Firmware

`firmware/` holds the measured GPU blobs — the Intel MTL/TGL i915 set and the AMD Raphael set — plus `dcn_3_1_5_dmcub` and the Realtek NIC blob, compiled **into** the kernel image through `CONFIG_EXTRA_FIRMWARE`. The full `nvidia`, `amdgpu`, `i915`, `xe` and `radeon` firmware trees are packed compressed into `gpufw.img`, passed as a second initrd in every GRUB entry, so built-in GPU drivers can load firmware for other generations at probe time. The Realtek blob is there for the same reason as the GPU blobs: `r8169` is built in and asks for its firmware during its own probe, before init runs and before `/vendor` is mounted, so the blob has to be in the image. Without it the NIC still comes up, but without energy-efficient ethernet, ASPM or green ethernet.

The iwlwifi blobs take a different path: `device.mk` copies them into `/vendor/firmware/iwlwifi/`, so a refreshed blob only ships when the Android half is rebuilt. The SOF runtime image and the IPC4 topologies are not upstream and are maintained by hand.

## The graphics stack

Mesa is the port's GL stack, and it is **cross-built out of tree** by `tools/build-mesa.sh` with meson and the NDK into `out/mesa/`, then installed as device prebuilts under `android_17/device/aopc/aopc/mesa/`. The defaults are `DRIVERS=iris,radeonsi,nouveau,virgl,softpipe,zink`, `VULKAN_DRIVERS=nouveau` and `ABIS="x86_64 x86"` — both ABIs are required, because a 64-bit-only Mesa renders the surface flinger while every 32-bit app aborts. The libraries ship as `cc_prebuilt_library_shared`: `libEGL_mesa` and `libGLESv2_mesa`, `libgallium_dri`, and the Vulkan HAL. `radeonsi` is built LLVM-free with the ACO backend, and `softpipe` is the mandatory safety net: there is no ANGLE or SwiftShader GL on the image, so a missing match is a zygote crash-loop.

The Mesa series is thirteen patches. The first nine are the drivers, the build and AOSP's Soong conversion; the last four are the per-game identity work described below. `minigbm` carries five patches of its own, adding the `pc` gralloc platform for bare-metal x86, the virgl context, the amdgpu and simpledrm backends and the rules for picking the display node.

The GPU is chosen at boot by `aopc_select_egl.sh`, which runs as the `aopc-select-egl` service on `early-init` and blocks init while it decides. It publishes `vendor.aopc.gpu`, `vendor.aopc.vulkan_hal`, `vendor.aopc.mesa_renderer` and `vendor.aopc.hwc.pf_unreliable` from sysfs, and the kernel log records the choice in four lines.

## The per-game driver configuration

Many mobile-graphics games branch on the GL **vendor and renderer strings** they are given, not on the GPU actually running them, and refuse anything but a phone's answer. The port answers that with Mesa's `drirc` mechanism, and the shipped configuration is `android_17/device/aopc/aopc/drirc/drirc`, which installs to `/system/etc/drirc`.

The order is the design. Mesa parses `/system/etc/drirc` **first** and the runtime directory **second**, and a later value wins for the option it names. The person's own editable copy is `/storage/emulated/0/aopc/*.conf`, and the daemon projects it into `/data/aopc/dric/*.conf`, which is the copy Mesa parses. The projection exists because the emulated storage is a FUSE mount that a game without `READ_EXTERNAL_STORAGE` cannot open, while `/data/aopc` is readable under the port's own policy. The shipped file carries twelve game packages, all spoofed to vendor `Qualcomm` and renderer `Adreno (TM) 740`.

Two Mesa patches make this work. `0005` reads the real package name out of `/proc/self/cmdline` instead of `getprogname()`, which returns `app_process` for every app. `0010` is the whole per-app configuration in one piece: it compiles the `drirc` parser in on Android, which upstream excludes; it matches an app while ignoring its `:suffix` process suffix; it reads the image's file before the runtime directory instead of one or the other; it adds a per-app `force_gles_version` and `force_gl_version_suffix`; it replaces the extension list outright rather than appending to it; and it answers the EGL vendor, the EGL version and the Vulkan identity from the app's own entry and not from the driver's build. Patch `0013` shares the Vulkan identity options (including device type) across ANV, RADV and NVK.

> A name Mesa knows is *enabled*; a name it does not know is only *advertised*, as text. The eight `GL_QCOM_*` names are all in the second group, so the port's list is a string, not a feature.

## The ARM translator and the native bridge

x86_64 Android cannot run ARM native code without a translator, and the port uses **Intel Houdini**. There is no 32-bit ARM path, which matches `TARGET_NATIVE_BRIDGE_ABI := arm64-v8a`.

The translator is reached through the native bridge. ART reads `ro.dalvik.vm.native.bridge` and the zygote passes it as `-XX:NativeBridge=libnb.so`; `LoadNativeBridge()` then `dlopen`s it from the system namespace and looks for the single symbol `NativeBridgeItf`, whose interface version must be at least 3 or the zygote aborts. A second path handles arm64 *native executables* through `binfmt_misc`, registered by `init.houdini.rc` on `early-init`.

**`libnb`** is the port's own in-memory patcher, held in `android_17/device/aopc/aopc/libnb/`. It loads the real translator, patches **7 bytes** of it in memory, and forwards every ART callback to it. The Intel blob ships unmodified; the patch lives in source next to a table that says what each byte does, and the shim checks the byte before it writes it, so a blob the table was not written for is detected and left alone. The first three patches are what makes the games run at all — the pool-B workspace count goes from 1 to 16, and the shared-ring translation path is made unreachable. The other four remove the translator's Intel-only CPU gate, so the same blob runs on an AMD APU.

Three modules are prebuilt and no more: `libhoudini` (the translator itself, at `/system/lib64/libhoudini.so`), `aopchd64` (the binfmt runner, at `/system/bin/aopchd64`; the module that installs it is still named `houdini64`) and `houdini_guest_libc` (the guest libc). Everything else builds from `TARGET_NATIVE_BRIDGE_*` in `BoardConfig.mk` — about **411 guest libraries** in `/system/lib64/arm64/`. The init rc comes from the libnb repository rather than the translator's, because it has to register on `ro.dalvik.vm.native.bridge=libnb.so`; the translator's own rc registers on the old name and would register nothing.

## The identity the port presents

The port answers an app's questions about the machine at three different layers, and the split is not a preference:

- A **property** read by name is libc's. The translator imports `__system_property_get` from the host's libc, so **bionic** answers it. The implementation is `libc/system_properties/aopc_identity.cpp`, with the header in `libc/private/aopc_identity.h`. Patches `0001`–`0005` cover the ordinary read and the descriptor path, the core count, the enumeration of the area's own table, the guest CPU file and the app's own copy of the property area.
- **`android.os.Build`** is the zygote's. The fields are written out of the table at the fork, in `frameworks/base` patch `0025`. `Build.IS_DEBUGGABLE` is the property layer's answer: the table carries `ro.debuggable=0`, so the app reads false in its own copy of the property area, while the framework keeps `true` -- the image stays `userdebug`, `adb root` still works, and the framework's own debug gates stay open.
- A **file read** is the kernel's, because the guest's libc makes the syscall itself and the host's libc is nowhere on that path. `uname`, the `/proc` surfaces, the maps filter and the path policy are all kernel patches.

The data behind this is three flat files in `android_17/device/aopc/aopc/identity/`: `identity.env` (the property table, `name=value` per line, plus `absent.name` for the properties that must not exist), `identity.apps` (the packages that carry the identity) and `policy.paths` (the paths the kernel hides from those packages). The formats are flat because bionic has no JSON parser, so the reader is a few hundred lines of C. The image carries the table and the paths in `/system/etc/aopc/`, and `aopc_seed.sh` copies them into `/data/aopc/identity/` at every boot — directory `0700`, files `0600`, root-owned. That boundary is the point: the table is the port's own policy and the game must not be able to read it.

The identity itself is a Samsung Galaxy Tab S9 Ultra (`SM-X910`), with the corresponding product name, device, brand and manufacturer, an `arm64-v8a` ABI list and a matching fingerprint. The image owns the identity's basics — the model, the per-partition names, the fingerprints and the tags — so they survive the identity layer being switched off. The remaining values are the ones the build owns.

The **memory** an armed app reads is the **tablet's**, not the machine's: 12288 MB where a 16 GB PC has its own number. And the port never claims more memory than the machine really has, so on a smaller PC that number is clamped down rather than left lying.

The path policy is armed at run time rather than by the command line: the daemon writes it to `/proc/aopc/policy` for every package on the app list, at every boot.

The **debugging channel is closed to the apps** as well, in two places at once. The framework's own setting answers `0` to every caller that is not root, the system or the shell — so an app that asks whether debugging is on is told it is off — and the kernel hides the channel's socket from the armed apps, so a walk of the system's own socket table does not find it either. The port's own side still sees its own channel: it is the port's own door, and it is what the person using the port debugs with.

The kernel command line carries three of the port's own parameters, and the shipped one has all three:

- `aopc_release=<string>` — the release string the **armed apps** are told, so a game reads a phone's answer.
- `aopc_fake_uname` — the machine is reported as `aarch64` to those same apps.
- `aopc_trace=<uid>` — arms the tracer for that one uid.

The kernel says so in its own log at boot:

```
aopc_release: the apps are told 6.6.75-android17-11-00034-g8f3c1d9a2b-ab12345678
aopc_trace: armed (uid 10139), 10 syscall(s)
```

**The port's own tools keep the port's own truth.** The kernel still calls itself `7.3.11-android17-9-00042-GSM.gc2a9c6a6d4b9-abi64`, and that is what a shell on the port reports. The two answers are deliberately different: faking the port's name for the port's own tools would break the port's own measurements.

One more kernel feature stays opt-in and is **not** on the shipped command line: `aopc_maps_filter=<uid>`.

What this does not cover is stated as plainly as what it does: the anti-cheat's third scan reads the process's own memory, and nothing here answers it.

## SELinux, init and the device overlays

The port boots **permissive**, and its own sepolicy lives in `android_17/device/aopc/aopc/sepolicy/`, with the private half in `sepolicy/private/`. That half carries `aopc_runtime.te` (the identity files' own type, the daemon's socket, the path-policy knob, the daemon's `ctl.restart` property), `aopc_keymapper.te` (the Games Manager's own domain, because AOSP neverallows every privileged app from connecting to init's socket) and the `property_contexts`, `file_contexts` and `seapp_contexts` that label the pieces.

One rule there is worth knowing because it is easy to get backwards: libselinux takes the **last** matching specification, so a more specific file-contexts rule has to come after the more general one, and the build does not sort that file.

The init script is `android_17/device/aopc/aopc/init.aopc.rc`. It carries the port's boot stages, its helpers and its services, among them `aopc-select-egl`, `aopc-ksu-check`, `aopc-seed`, `aopc-preload`, `aopc-audio-setup`, the log collectors and the `aopc-control` service that starts the control daemon. The device overlays are `android_17/device/aopc/aopc/overlay/`, with the framework values in `frameworks/base/core/res/res/values/config.xml` and the SystemUI values in `frameworks/base/packages/SystemUI/res/values/config.xml`. The framework overlay is where the desktop-mode switches live, where `config_useAutoSuspend` is turned off, where the power menu is reduced to lock, power and restart, and where the brightness floor is set.

## The Control Daemon

`/vendor/bin/aopc_control` is the port's privileged half. It runs in **init's domain**, and that is forced rather than chosen: the Games Manager app is a core domain and may not connect to a vendor-domain socket, and only init may write `/dev/__properties__`. It is started by `init.aopc.rc` as a class-core service running as root, and it is not a oneshot — it serves connections for the life of the boot.

The socket's mode is `0666` and the authorisation is **in the daemon, not in the socket's mode**: every connection is checked with `SO_PEERCRED` against a uid map in `/data/aopc/control.uids`, which the seed refreshes at every boot. Only the packages the port authorises are listed — `com.aopc.keymapper` today, and root, because root is how the port's own tools ask — because listing every installed package would let every app on the device drive the daemon. The map is re-read on every accept.

The wire format is one request and one reply per connection: a verb line, a length line, and the body. The length line is always present, even for an empty body. The verbs are `PING`, `READ`, `LIST`, `WRITE`, `APPLY`, `REVERT`, `CLOSE` and `CLEAR`. `APPLY` installs a property table the caller names and `REVERT` puts the port's own table back; `CLOSE` and `CLEAR` are the two that need root's power, the last of which erases a package's data and waits for it.

The Games Manager — `aopc-keymapper/` — is the player's half of the same arrangement. It owns the app list, turns the identity on and off per game, and asks the daemon for the two things only root can do. The identity is delivered **at the fork**, so it is in force at the next launch of a game rather than at the next reboot of the device.

## The WebView

The WebView is Google's own project in the tree: `android_17/external/chromium-webview`, whose `METADATA` says *WebView AOSP Prebuilt*. It carries a WebView APK per architecture. On the device the provider is `com.android.webview`, and the APK's `classes.dex` **carries the support library** — the boundary interfaces under `org/chromium/support_lib_boundary/`, twenty-five of them.

The port's own guest half is not in that tree. It is the WebView glue a *translated* app loads, `/system/lib64/arm64/libwebviewchromium_plat_support.so`, and it carries the port's one-instruction patch: the `svc #0x100f` JNI marker at vaddr `0x4b3c` is nopped, which is what stopped a null-object failure and the bad-JNI-version failure behind it. That blob must not be re-imported unpatched.

The interfaces are in two places on purpose. An app that uses `androidx.webkit` needs the boundary interfaces in its own APK, and it needs a provider that implements them. The two copies are different classes in different class loaders, and the call is bridged by reflection over the interface's name and signature — so both are required, and the port has both.

> Not claimed: that every app's `androidx.webkit` version matches this provider. The interfaces are additive, so a newer provider is the safe direction, but a mismatch shows up as `WebViewCompat` features silently missing rather than as a crash — and that was not measured.

## The firmware's own EC method

One example of the kernel series is worth reading, because it shows the port's method. The boot log carried `ACPI Error: Unknown class in reference(...)` and an aborted `\_SB.PC00.LPCB.H_EC.ECRD`, and the cause turned out to be a **calling convention**, not a hardware fault.

The firmware's `ECRD` method dereferences its argument — `DerefOf (Arg0)` — so it expects a reference, and the firmware's own calls pass `RefOf (LSTE)`. The driver called it with an integer register offset, so the dereference was of a thing that was not a reference, every embedded-controller transaction aborted in the interpreter, and the fan went with it.

The interpreter's own part was that `acpi_ex_deref_of()` read the operand's reference class without checking that the object was a reference, so an integer's low byte was reported as a class the object never had. There was no upstream fix to port, so this is the port's own change.

Two patches answer it: `0014` makes the interpreter report the real error (`DerefOf target is not a reference`), and `0015` stops the driver from making the failing call at all, by trying the kernel's own EC interface first and keeping the vendor's method as a fallback. The interface is decided once, on a probe, and the standard interface gets three tries, because a transaction that fails for a moment must not decide the interface for the rest of the machine's life. The priority is not inverted: trying the vendor's method first would leave one error per boot, and the clean log comes from not making the call.
