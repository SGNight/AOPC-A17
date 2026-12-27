# AGENTS.md

Native **Android 17** on bare-metal x86_64 PCs — a port layer of out-of-tree patches, device recipes and build tooling over a pinned AOSP tree and a mainline Linux kernel. Lunch target: **`aopc-trunk_staging-userdebug`**. Real hardware (Intel iGPU + AMD), not Cuttlefish, not the emulator.

**The scripts are the executable truth.** `build.sh` and `tools/*.sh` outrank every doc, including this file; when they disagree, fix the doc (and append to `docs/log.md`).

Live versions: kernel **v7.3.11** + `patches/linux/`, **Mesa 26.3.3**, adb over TCP on guest port **33445** (the host IP moves — resolve it with `tools/port-device.sh`; `ADB_SERIAL` overrides).

## Rules that matter most

- **Ask the owner before expensive or destructive operations**: `./build.sh android|image|kernel|mesa|sync`, rebooting the port, or writing the port's disk. Full `./build.sh android` takes **3–5 h**, incremental `m` **1–2 h**, and `soong_build` OOMs around 28 GB RSS — **one build at a time**, `JOBS=4` on this host (soong clamped to 4, kernel to 16). Never pass `-j$(nproc)`. **Cheap local checks need no permission**: precheck, typechecks, rules checks, host tests, keymap validator and spoof drift.
- **Go incremental first.** App-only builds, shell checks and hot-swap scripts are seconds–minutes vs hours. An app-only APK is *not* the image — `./build.sh android` remains the shipping path.
- **A change in an upstream tree is a patch, not an edit.** `android_17/` and `linux/` are pinned upstream checkouts. Commit inside the tree, then export with `git format-patch` into `patches/android/<manifest project path>/NNNN-*.patch` or `patches/linux/NNNN-*.patch` (sequential per directory; the relative path to the repo root depends on tree depth — see `patches/README.md`). `./build.sh sync patches` applies them and skips subjects already in git log. A hand edit is deleted by the next sync; an applied patch must be tracked in git.
- **Commit only your own work.** Read `git status` before starting and before committing; this tree is shared. Stage explicit paths (`git add <path> ...`), never `git add -A` or `git add .` — under an ignored directory those exit 0 having silently dropped files. Never `git checkout`/`restore`/`stash`/`reset --hard`/`clean` over paths you did not change. Never rebase, amend, squash or reword another author's commit. Branch from `main`; never push to `main`; ask the owner before pushing anywhere.
- **Every change ships with two records**: a line in `CHANGELOG.md` (newest at the bottom) and an append to `docs/log.md` (append-only — never edit history).
- **Never touch the port's userdata partition while the port runs**, and never leave its disk attached to the host while the port boots — two read-write writers tear the keystore key blobs and wedge the boot. Use `tools/port-disk-hotswap.sh attach|release|check`; check `findmnt -S /dev/sdX5` before boot.
- **Verify, don't assume.** Run `./tools/precheck.sh` before a build or review; run `./tools/check-patch-series.sh` after touching `patches/`; measure runtime behaviour on the live device (or QEMU boot test where applicable). A green build, a loaded module or a patch that adds a method is **not** evidence the code is reached. Do not quote `logs/...` paths as evidence (`logs/` and `out/` are pruned); quote the command and its output.
- **Do not edit a script while it is running** — bash re-reads it from its offset and can die with unexpected EOF.
- **Run long builds detached** (`nohup ./build.sh android > /tmp/build-android.log 2>&1 &` or the harness's background task), tail the log, and write the `CHANGELOG.md` / `docs/log.md` entries while it runs.

## Build and verification

Order is mandatory: **`sync → mesa → kernel → android → image → run`**. `mesa` must precede `android` (without `libgallium_dri.so` Soong stops); `sync` precedes everything.

```sh
./build.sh deps        # host prerequisites (dnf, never apt)
./build.sh sync        # fetch pinned AOSP + kernel, apply patches (needs network)
./build.sh mesa        # cross-build Mesa (iris,radeonsi,nouveau,virgl,softpipe,zink)
./build.sh kernel      # configure + build bzImage
./build.sh android     # build aopc-trunk_staging-userdebug
./build.sh image       # assemble GPT image + .zst/.sha256 in release/
./build.sh run|test    # boot in QEMU / smoke-test launcher
./build.sh usb [/dev/sdX]
./build.sh logs [/dev/sdX]
./build.sh kernel-config
```

Env overrides: `JOBS`, `KERNEL_JOBS` (≤16), `SOONG_JOBS` (≤4), `ANDROID_TARGET` (a wrong target *succeeds* into another product directory — check the printed `TARGET_PRODUCT`), `USE_LLVM=1`, `DRIVERS`, `VULKAN_DRIVERS`, `ABIS`, `KSU=0`, `DEBUG=1`, `GOMEMLIMIT` (off by default).

`./tools/precheck.sh` is fast and runs automatically as `--all` in `kernel`/`android`/`image` builds. Modes: changed vs `HEAD` (default), `--all`, explicit files. It catches XML errors (including `--` in comments), bad/stale patch or staged copies, broken keymaps/identities, spoof drift, framework-API misuse and more. `WARN` does not fail; `FAIL` does.

**Stage root-level apps into the tree before building** — `aopc-ui`, `aopc-keymapper`, `aopc-help`, `aopc-widgets`, `aopc-wallpapers`, `aopc-setupwizard`, `aopc-build-tester` each have a `tools/stage-*.sh` script; a forgotten stage silently builds the old copy, and precheck reports drift.

Incremental paths:

- **Keymapper**: `tools/build-keymapper-apk.sh` → `out/aopc-keymapper/GamesManager.apk`; device tests `tools/build-keymapper-tests.sh`; host tests `tools/host-tests/run-host-tests.sh`; preset validator `aopc-keymapper/tools/check-keymaps.py`. Read `aopc-keymapper/AGENTS.md` before touching it.
- **Help**: `tools/build-aopchelp-apk.sh` → `out/aopc-help/AopcHelp.apk`.
- **Setup Wizard**: `tools/build-aopcsetupwizard-apk.sh` → `out/aopc-setupwizard/AopcSetupWizard.apk`.
- **Build Tester**: `aopc-build-tester/build.sh --abi arm64-v8a|armeabi-v7a` → `out/aopc-build-tester/`. See `aopc-build-tester/AGENTS.md`.
- **Native engine (`libinputflinger`)**: `tools/build-native-module.sh --device libinputflinger`.
- **Desktop shell**: `tools/typecheck-aopc-ui.sh`, `tools/typecheck-java.sh`, `tools/check-aopc-rules.sh` (all offline); device check `tools/test-aopc-ui.sh`.
- **Identity at runtime**: `tools/identity-hotswap.sh`, `tools/hot-swap-keymapper.sh` (push to live port, no image).
- **eBPF tracer**: `tools/aopc-ebpf/build.sh` (artifacts gitignored).
- **Keymapper tests on host** need the AOSP tree built (`prebuilts/jdk`, `prebuilts/sdk`, `external/kotlinc`).
- **Other checks**: `tools/host-tests/run-setupwizard-tests.sh`, `tools/check-app-list-view.sh`, `tools/aopc-path-policy.sh --check`, `aopc-spoof/tools/check-drift.sh`, `tools/check-houdini-blob.sh`, `tools/check-kernel-fixes.sh`.
- **Kernel config audit**: `./build.sh kernel-config` — a DROPPED-symbol baseline is expected; anything else is a regression.
- **Games**: `tools/games/game-startup-test.sh`, `tools/games/game-long-test.sh` (launcher, tests, health check and log/crash readers all live in `tools/games/`).

**QEMU**: `./build.sh test` boots the image and asserts the launcher/`pc_ksu` came up; `GPU=virgl` now boots to a finished boot (the old `drm_crtc.c:161` panic is fixed by `patches/linux/0001`), and a fresh image may show GMS SetupWizard over the launcher. Real hardware over adb is still the strongest evidence for behaviour, and one run is not a measurement for intermittent issues.

## Repository layout

Port trees tracked here and edited in place:

| path | what it is |
|---|---|
| `android_17/device/aopc/` | device target: init rc, sepolicy, overlays, `aopc.mk`, identity tables, control daemon, libnb bridge |
| `android_17/vendor/` | tracked **recipes** only; APKs and blobs are fetched and pinned by `tools/fetch-apps.sh` / `fetch-*` |
| `aopc-ui/` | Compose desktop shell linked into SystemUI (not a plugin APK); `aopc-ui/README.md` |
| `aopc-keymapper/` | game keymapper app (Kotlin/Compose screens, framework overlay, C model); `aopc-keymapper/AGENTS.md` |
| `aopc-help/` | static offline port guide app, no permissions; `aopc-help/README.md` |
| `aopc-widgets/`, `aopc-wallpapers/`, `aopc-setupwizard/` | Launcher3 widget provider, partner wallpaper app, first-boot setup wizard |
| `aopc-build-tester/` | ARM probe/instrument app, own `README.md` + `AGENTS.md` |
| `aopc-spoof/` | identity mirror — **plain tracked directory** (a `.git` inside makes git record a gitlink); `aopc-spoof/AGENTS.md` |
| `patches/` | kernel, AOSP, libnb and GRUB deltas; `patches/README.md` is authoritative |
| `tools/`, `docs/`, `manifests/`, `config/`, `firmware/`, `grub-theme/` | scripts, knowledge base (`docs/index.md`), AOSP pins, kernel fragment, GPU blobs, GRUB theme |
| `build.sh`, `qemu.sh` | entry points |

Fetched or generated (never committed): `android_17/` (pinned AOSP), `linux/` (v7.3.11), `android_17/device/aopc/aopc/libnb/` (its own git repo, gitignored), `.../mesa/` (Mesa build output), `out/`, `release/`, `logs/`, `android-pc.img`, `*.img`, `*.iso`, `*.zst`, `*.7z`.

`aopc-spoof/` mirrors the identity source; after changing identity files run `aopc-spoof/tools/check-drift.sh` and fix drift with one of the sync scripts (never a merge, never hand-copying one side). The spoof's patch series is linked into `patches/`.

## Code style

- **Shell**: `set -euo pipefail`, 4-space indent, `info/ok/warn/die` helpers; fail loudly.
- **Never shadow `grep`/`egrep`/`fgrep`** — AOSP's kati/Soong parse its output and fail with a misleading "Cannot locate config makefile". Scripts should `unset -f`/`unalias` them like `build.sh`.
- **Search with `rg`, narrow the path first.** `android_17/` is huge (~350 GB, `out/` ~130 GB): always pass the narrowest directory or file; never bare `rg` over `android_17/`. Prefer reading a known file to searching.
- **Python**: 3.11 must be first on `PATH` (host 3.14 breaks AOSP tooling).
- **XML: no comments at all.** A `--` inside a comment is illegal and `tools/precheck.sh` rejects the whole file; reasoning belongs in commit messages and `docs/`.
- **Patches**: descriptive filename, per-directory sequential `NNNN-` prefixes, applied sorted; see `patches/README.md`. Amend a patch while nothing downstream is applied: rewrite the commit and re-export with `git format-patch -1 --no-signature`.
- **App code**: AOSP conventions — `android.bp` modules, no new dependencies without a reason, Compose for AOPC apps, framework views for the keymapper overlay, C for its model. AOPC apps are licensed `AOPC-NC-SA 1.0` (source-available, non-commercial, share-alike; not OSI).

## Hard-won rules

### Identity (what the port claims to be)

- **The identity lives in the port's own source**: bionic, framework and kernel patches plus `android_17/device/aopc/aopc/identity/` (`identity.env`, `identity.apps`, `meminfo.arm64.txt`, `policy.paths`, `hidden.packages`) and the control daemon (`aopc_control.c`). KernelSU is built in (`CONFIG_KSU=y`); `/data/adb/modules*` are empty and the guest's Zygisk probes (`/system/lib*/libzygisk_*.so`) are absent — that is load-bearing for the anti-cheat verdict.
- **An in-process shadow cannot reach `android.os.Build`** — it is initialized in the zygote before the app exists. Changing what apps read means changing the port's reader in the runtime APEX `libc.so` and the zygote's `libandroid_runtime.so` before it starts (`tools/identity-hotswap.sh` pushes both, then reboot). `setprop ctl.restart zygote` ends in rescueparty.
- **The image owns the identity basics; the table owns the rest.** Device basics/fingerprints/tags live in `aopc.mk` (`PRODUCT_PRODUCT_PROPERTIES`); the table keeps build-owned values and `ro.hardware` (kernel cmdline). `ro.product.locale` is in neither — the owner's choice is `persist.sys.locale`, and the table is re-seeded from `/system/etc/aopc/` every boot. Product partition loads last and wins; `post_process_props.py` runs per file, and a duplicate mandatory assignment in one file is a hard build error. `ro.build.type` must stay `userdebug` or `adb root` stops working.
- **Do not write `ro.build.version.all_codenames` or the platform codename from the table.** The platform is named `AOPC` via the tree's release config; it lands in `ro.build.version.codename`, `all_codenames` and APEX `targetSdkVersion` together. Making the platform claim `REL` mismatches its APEXes (at worst `PackageManagerService` crashes in its constructor → repeating `FATAL EXCEPTION IN SYSTEM PROCESS` in `/data/local/tmp/bootlog.txt`; the other wedge is keystore `Invalid key blob (internal Keystore code: -33)`).
- **Measure an identity change without a full build**: `tools/product-build-prop.py` regenerates `product/etc/build.prop` exactly as the build would; push after a verified root remount, reboot, measure.
- **The guest's `/proc/cpuinfo` is the port's own file**, served by Houdini from `/system/etc/aopccpu/cpuinfo.arm64.txt` (precheck validates it). Keep it self-consistent with the tablet properties (SM-X910/kalama) and the DRM identity (Qualcomm / Adreno 740). The `Features` line must match precheck's 14-token set (`fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp lrcpc dcpop asimddp`), stay ≤116 chars (the donor's 128-byte buffer) and never contain `cpuid`.
- **A wedged port that will not answer is measured from disk**: `tools/port-disk-hotswap.sh attach` mounts userdata; `bootlog.txt`, `kmsg.txt`, `/data/vendor/pc/pstore.txt` are plain files. `tools/reset-lock-key.sh` (partition unmounted) is the only keystore repair.

### Device, disk and boot

- **Move the disk only with `tools/port-disk-hotswap.sh`.** `attach` mounts it (refuses while the port is up — removal panics ext4); `release` unmounts every partition (including udisks2 automounts), checks keystore blobs and `ro.hw_timeout_multiplier=16` in `/data/local.prop`, and refuses while anything still holds userdata. Disconnecting a running port's USB stick caused an `EXT4-fs` journal abort panic with no Android trace.
- **A panic is in EFI pstore and survives reboot**: `adb shell 'cat /sys/fs/pstore/*'`; the boot script also copies it to `/data/vendor/pc/pstore.txt`. `CONFIG_NETCONSOLE=y` is built in (`netconsole=udp://<host>:6666@<iface>`) for capturing a reproducible crash. A panic can also tear a keystore blob, so the *next* boot crash-loops in `SyntheticPasswordCrypto.decryptBlob()` behind the boot animation.
- **`adb` address moves** (DHCP). Use `tools/port-device.sh`; every connect goes through bounded `port_adb_connect` (a stale address otherwise hangs the TCP connect). `adbx.sh` uses the same list.
- **Never leave the port asleep or locked** — it is the user's own PC. Do not use `KEYCODE_SLEEP` (the port maps it to power toggle); lock for a test via a short `screen_off_timeout`, then `KEYCODE_WAKEUP` + Enter (66). Leave it awake, unlocked, on the desktop.
- **Games must run fullscreen and immersive**: use `launch_fullscreen()` in `tools/port-device.sh` (`--windowingMode 1` plus `immersive.full=*`); a freeform window measures a different screen.
- **Never flip `ro.product.cpu.abilist` to arm64-first** — the port boot-loops in the boot animation and never comes up on wifi/adb. The image owns the value (`TARGET_NATIVE_BRIDGE_ABI`); `ro.*` is write-once.
- **Adbd returns as shell after a reboot.** For remounts: `adb root`, wait until `adb shell id -u` prints `0`, run the remount, and verify the result (a failed root shell answers "not user mountable in fstab"); restore `/` to `ro` afterwards.
- **Never overwrite a file the running system has mapped in place.** Copying over ART boot images / `.vdex` / framework while ART has them mmapped killed system_server and looped the boot animation. Use a temp file + `mv` (rename), or swap boot classpath partitions with the port down via `./build.sh image`. Image, `.vdex` and `oat` files must move together.
- **toybox `ls` prints `Invalid argument` for a missing path** (ENOENT→EINVAL). Use `stat` or `[ -e path ]`.
- **No app makes an SELinux domain transition here**: all apps run in `u:r:zygote:s0` (sepolicy is permissive on the cmdline by design; app domains are inert). Do not read a working app as proof its domain is applied.
- **An app's data dir starts with only `cache/` and `code_cache/`** — seeders must create nested dirs themselves.
- **Hidden API permission is separate from compiling.** Calls such as `UiModeManager.setNightModeActivated` or `PowerManager.setPowerSaveModeEnabled` may silently return false when the caller lacks the permission; check the holder. A QS tile only exists if its spec is in the user's tile list (the stock `dark` tile is absent here).
- **The lock screen must arrive before the desktop.** `sys.aopc.keyguard_shown` (set by `KeyguardServiceDelegate`, including when no keyguard will appear) gates launcher3's root view and the AOPC taskbar; it is absent after every boot. Read boot order from logcat before changing it.
- **Never let the discrete GPU enter D3**: `amdgpu.runpm=0` is on every GRUB entry; `aopc_gpu_pm.sh` is opt-in and skips cards without a PCI `reset_method`.

### Graphics and Mesa

- **One drirc, in the image.** `DRIRC_CONFIGDIR` replaces `/system/etc/drirc`, it does not merge; the old runtime copy/property (`debug.mesa.drirc.configdir`) is gone and a leftover property silently unspoofs every game.
- **drirc `executable=` matches the bare process name read from `/proc/self/cmdline`.** Apps from zygote match; a shell-started probe has a path and does not — use `MESA_PROCESS_NAME` or `tools/eglprobe.c` (it re-execs).
- **`eglQueryString(EGL_VENDOR)` through the platform loader is always `"Android"`** (that is what a real phone says). `eglGetProcAddress` answers registry names from `/system/lib64/libGLESv2.so` before Mesa is asked, so Mesa stubs for those names are dead code.
- **Mesa shader cache is off by default**; knobs (`debug.mesa.shader.cache.*`, dots not underscores) live in `aopc_seed.sh`. A warm cache can hide a GLSL-version failure: clear `/data/aopc/mesa` and the app's data before any A/B.
- **A uniform magenta game screen is usually a missing shader/resource.** Causes seen: wrong `libhoudini.so` blob, or a pinned `force_glsl_version` breaking Unity's video shader (Shadow Fight 2 must not pin the version; others may). Verify the blob with `tools/check-houdini-blob.sh`; the shipped blob is the unmodified donor and libnb patches it in memory (`ro.dalvik.vm.native.bridge=libnb.so`). What proves the shim is live: `adb logcat -d -s libnb` shows three sites applied and `pool_b_count = 0x0` before initialize.
- **Mesa hot-swap needs a reboot** (zygote preloads it); prove with sha256 and a runtime marker. Never reconfigure the Mesa build dir by hand (`meson --reconfigure` picks host deps and breaks Android); use `tools/build-mesa.sh`. `VIDEO_CODEC_*` are Mesa's Vulkan-video codecs, not Android codecs. DRM-format-modifier plane offset is already carried by `VkSubresourceLayout`, so apply it at bind time only from the buffer (applying it twice produces chroma noise).
- `ro.*` properties are `exported_default_prop`; a vendor shell may not be able to set them.

### Anti-cheat, games, Frida and tracing

- **The anti-cheat verdict is not in logcat.** It is in the game's own external-cache log, XORed with `0x73`; read it with `tools/games/codm-log.py`, and attribute crashes with `tools/games/ace-crashes.py` (translator vs game marker vs port). The verdict is intermittent — compare **rates**, not one run.
- **The GPU identity is not what the anti-cheat reads** (it reads memory maps, `/proc/cpuinfo`, brand strings); do not re-run the GPU lever for the verdict.
- **Frida's agent kills a Houdini guest process** (`/memfd:frida-agent-64.so`, `SEGV_MAPERR` at `0x58`, even with zero hooks) but works on system processes. For guest work, instrumentation must be in place from the app's first instruction (port source/patches), not attached later. One command checks it: `tools/frida/frida-guest-check.sh`; see `docs/18-frida.md`.
- **Frida Java traps**: multi-overload methods reject `.implementation` (iterate `cls[name].overloads`); `this[name].apply(this, arguments)` calls the original once; `Java.enumerateLoadedClasses()` only sees loaded classes (enumerate from a list with `Java.use`); install hooks in small batches with event-loop turns (hooking ~1700 methods kills apps); the control daemon has no Java bridge (read statically); use `tools/frida/frida-run.py`, not `frida -e`.
- **Tracers**: the kernel file-syscall tracer is off by default (`aopc_trace=` on the command line); the runtime-armed eBPF tracer lives in `tools/aopc-ebpf/` and hooks raw tracepoint `raw_syscalls/sys_enter` (no libbpf BTF). Keep `/proc/cmdline`, `/proc/version` and tracing paths hidden from armed apps, and remember `TracerPid` in `/proc/<pid>/status` is visible unless the kernel filter is enabled.

### Desktop shell

- **Measure the launcher profile from `dumpsys activity top`** (it prints the full `DeviceProfile` and grid name). The port's launcher is `isTablet: true`, so it uses the `6_by_5` **Tablet** display-option; the `desktop_6_by_5` option is dead code.
- **A screenshot is only comparable if the launcher starts the same way**: restart (`am force-stop` → `KEYCODE_HOME` → wait → swipe → `screencap`) rather than comparing a boot-time start behind the keyguard with a foreground start.
- **Cropped launcher labels are a page-height bug, not cell size.** The navigation bar arriving after the keyguard ends up counted twice (profile insets + padding), shrinking the page below `getCellLayoutHeight()`; compare those two numbers first. Patch `0011` keeps the page height stable.
- **The desktop has three pages and the game icons are on the second**; reloading launcher3 resets to page 1 and looks like the icons vanished. Do not "restore" them by writing launcher databases.
- AOPC UI is compiled into SystemUI (Compose library, not an APK): stage, typecheck and rules-check offline, then `./tools/test-aopc-ui.sh` on device; a full image build is needed for SystemUI changes.

### Keymapper bridge and engine

- **AIDL in `frameworks/base` is Java-only** (no `aidl_interface` with a C++ backend). C++ callers in `libinputflinger` cannot call a Java AIDL stub; follow the existing native→Java JNI upcall pattern (`NativeInputManager` in `com_android_server_input_InputManagerService.cpp`, `InputFilterPolicyInterface.h`).
- **`system_server` does not host SurfaceFlinger** (separate init service). Frame timeline lives server-side; per-task FPS is `SurfaceComposerClient::addFpsListener(taskId, ...)`, task id stamped as `METADATA_TASK_ID` by `Task.makeAnimationLeash()`.
- **The engine's timer thread is event-driven, not periodic**: `TICK_MS = 16` is a minimum tap duration/swipe step, not a loop period. Coalesce on wake-up; snapshot under the mutex and push after releasing it.
- **On-screen controls are an indicator, not a touch target** (`FLAG_NOT_TOUCHABLE`; `setGameKeyMapperBindingPressed` has no caller). Do not design features assuming taps reach them.
- **A key code is not a control's identity**: sticks use four codes, one code may own several bindings, and the app's `toSpec()` and the engine's filtering differ. Match across the bridge with an explicit id in the record.
- App-side details (files, build, tests, model schema) are in `aopc-keymapper/AGENTS.md`.

### libnb / native bridge traps

- **Never read an address the patch engine has not proved mapped.** Copy anything a callback lends you (never keep `dl_phdr_info*` after `dl_iterate_phdr` returns), and only read a patch site after its segment is found. Host tests: `cd android_17/device/aopc/aopc/libnb && cmake -S test -B /tmp/libnb-test && cmake --build /tmp/libnb-test && ctest --test-dir /tmp/libnb-test --output-on-failure`.
- **`adb shell` inside a `while read` loop eats the loop's stdin** (adb forwards stdin). Add `</dev/null` to every `adb` call in a loop and count checks so verifying fewer than N fails.
- **toybox `sed` needs the `s` command** and exits 0 when nothing matches: write `s|a|b|`, and confirm the edit with `grep`.
- **The install backup is written only if absent** (a second install must not overwrite the restore point). **Test device paths on the device** via `adb shell "test -f ..."`, not on the host.
- **A prefix may only be added once**: `USE_NATIVEBRIDGE` differs between `Android.bp` and `CMakeLists.txt`; check the built artifact (`llvm-strings .../libnb.so | grep houdini`), not just source.
- **A bind mount does not change running apps**: zygote passes its mapping to children, so restart the framework (`stop; start`); `tools/houdini-swap.sh` does both and verifies patched bytes in the zygote's mapping.

### Kernel

- **Kernel pin v7.3.11**; keep APEXes uncompressed (`PRODUCT_COMPRESSED_APEX := false`) so init stays in one mount namespace (`validate_fs_switch()`'s old 7.3 wedge on `servicemanager.ready` is fixed upstream but the config is still the port's own rule).
- **Do not remove `patches/linux/0009`** (mt76 USB tracepoint class rename): it is what lets the kernel build with `CONFIG_WERROR` and `resolve_btfids`' fatal warnings.
- **Patch authorship is not provenance**: "is this upstream?" is answered by `git merge-base --is-ancestor <pin> HEAD`, never a `From:` line.

## Security

- **Never commit APKs, jars, zips, images or other binaries** — `git ls-files | grep -cE '\.(apk|jar|zip)$'` must be 0. Third-party artifacts are fetched and sha256-pinned by `tools/fetch-apps.sh` (hard-fails on mismatch, unreachable host, or an APK with no `lib/x86_64/`; `NO_JNI` names are exempt).
- `android_17/vendor/` is git-ignored by design; only recipes are tracked. Add a new recipe with `git add -f` or a `!<path>` rule below the wildcard, then confirm it is staged.
- Preserve upstream app signatures (`presigned: true`, no `certificate:`); re-signing breaks GMS↔Play signature checks.
- Never commit secrets, keys or personal data. `*.img`, `*.zst`, `OVMF_*.fd`, `demo-capture/` and local research dirs are ignored for a reason.
- SELinux is **permissive on the kernel command line** by deliberate port decision; KernelSU is built in (`CONFIG_KSU=y`), never an LKM.

## Documentation

`docs/index.md` is the entry point; every page is live — if a build or hardware run contradicts a page, fix the page and append to `docs/log.md`. Useful starting points: `docs/02-building.md`, `docs/03-kernel.md`, `docs/05-mesa-graphics.md`, `docs/10-patches.md`, `docs/13-troubleshooting.md`, `docs/19-gl-spoofing.md`, `docs/26-the-platform-is-called-aopc.md`, `docs/42-collecting-device-logs.md`, `docs/54-the-reference-phone.md`.

`docs/codm/`, `docs/games-debugging/`, `docs/reviews/` and `docs/superpowers/` are **local-only and gitignored** (research, measurements, dated reviews, in-flight plans); a fresh clone does not have them. The fixtures precheck needs are tracked in `tools/check-data/`. `CHANGELOG.md` and `docs/log.md` are tracked; `docs/log.md` is append-only.
