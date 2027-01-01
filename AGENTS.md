# AGENTS.md

Native **Android 17** on bare-metal x86_64 PCs: a port layer of out-of-tree patches, device recipes and build tooling over pinned AOSP (`android_17/`) and mainline Linux (`linux/`). Lunch target `aopc-trunk_staging-userdebug`; real hardware, not Cuttlefish or the emulator.

**The scripts are the executable truth.** `build.sh` and `tools/*.sh` outrank every doc, including this file; when they disagree, fix the doc and append to `docs/log.md`.

**Branch context.** `test/digitalis-a17-r2` uses the Digitalis ARM64-to-x86_64 bridge (`libberberis_arm64.so`, `patches/android/frameworks/libs/binary_translation/`); `main` still uses Intel Houdini + `libnb.so`. Many docs and app help pages still describe Houdini; on the Digitalis branch trust `device.mk`, `BoardConfig.mk`, `tools/precheck.sh` and the `binary_translation` series.

**Versions.** Kernel **v7.3.11** + `patches/linux/` (24 patches), **Mesa 26.3.3**, KernelSU built in (`CONFIG_KSU=y`). ADB is TCP guest port **33445**; the host address moves under DHCP — resolve it with `tools/port-device.sh` (`ADB_SERIAL` overrides).

## Rules that matter most

- **Ask the owner before expensive or destructive operations**: `./build.sh android|image|kernel|mesa|sync`, rebooting the port, or writing the port's disk. Full `android` takes **3–5 h**, incremental `m` **1–2 h**, and `soong_build` OOMs near 28 GB RSS. **One build at a time**, `-j16` on this host (Soong and kernel clamped to 16); never pass `-j$(nproc)`. Cheap local checks need no permission.
- **Go incremental first.** App-only APKs, shell checks and hot-swap scripts take seconds–minutes; an app-only APK is **not** the image — `./build.sh android` remains the shipping path.
- **A change in an upstream tree is a patch, not an edit.** Commit inside `android_17/<project>` or `linux/`, then export with `git format-patch` into `patches/android/<manifest project path>/NNNN-*.patch` or `patches/linux/NNNN-*.patch`. Patch directories map to trees by path; keep `NNNN-` sequential. `./build.sh sync patches` applies plain `git am`, skips subjects already in git log, and dies on conflicts. A hand edit is deleted by the next sync; an applied patch must be tracked in git.
- **Commit only your own work.** Read `git status` before starting and committing; this tree is shared. Stage explicit paths (`git add <path> ...`), never `git add -A` or `git add .` (under an ignored directory those exit 0 and silently drop files). Never `checkout`/`restore`/`stash`/`reset --hard`/`clean` paths you did not change. Never rebase, amend, squash or reword another author's commit. Branch from `main`; never push to `main`; ask before pushing anywhere.
- **Every change ships with two records**: a line in `CHANGELOG.md` (newest at the bottom) and an append to `docs/log.md` (append-only; never edit history).
- **Disk safety**: never touch userdata while the port runs, and never leave its disk attached while the port boots — two writers tear keystore blobs and wedge boot. Use `tools/port-disk-hotswap.sh attach|release|check`; check `findmnt -S /dev/sdX5` before boot.
- **Verify, don't assume.** Run `./tools/precheck.sh` before a build or review and `./tools/check-patch-series.sh` after touching `patches/`. Measure runtime behaviour on the live device (or QEMU where applicable); a green build or loaded module is not proof the code path ran. Do not quote `logs/...` paths as evidence (`logs/` and `out/` are pruned); quote the command and output.
- **Do not edit a script while it is running** (bash re-reads from its offset and can die with unexpected EOF). Run long builds detached (`nohup ./build.sh android > /tmp/build-android.log 2>&1 &`), tail the log, and write the records while it runs.

## Build and verification

Mandatory order: **`sync → mesa → kernel → android → image → run`**. `mesa` must precede `android` (Soong stops without `libgallium_dri.so`); `sync` precedes everything.

```sh
./build.sh deps        # host packages (Fedora dnf, never apt)
./build.sh sync        # fetch pinned AOSP + kernel, apply patches (needs network)
./build.sh mesa        # cross-build Mesa (iris,radeonsi,nouveau,virgl,softpipe,zink)
./build.sh kernel      # configure + build bzImage
./build.sh android     # build aopc-trunk_staging-userdebug
./build.sh image       # GPT image + .zst (+ optional SEVENZ=1 .7z) and .sha256 in release/
./build.sh run|test    # boot / smoke-test in QEMU
./build.sh usb [/dev/sdX]   # write image to USB (--wipe-data for full write)
./build.sh logs [/dev/sdX]  # pull kernel log + logcat from device or disk
./build.sh kernel-config    # kernel config audit
./build.sh grub        # build pinned GRUB loader
```

Env overrides: `JOBS`, `KERNEL_JOBS` (≤16), `SOONG_JOBS` (≤16), `ANDROID_TARGET` (wrong target *succeeds* into another product directory — check printed `TARGET_PRODUCT`), `USE_LLVM` (default 1), `DRIVERS`, `VULKAN_DRIVERS`, `ABIS`, `KSU` (default 1; `KSU=0` disables KernelSU), `DEBUG=1`, `GOMEMLIMIT` (off by default), `SEVENZ=1`, `COMPRESS=0`, `ZSTD_LEVEL` (default `-19`).

`./tools/precheck.sh` is fast and also runs as `--all` automatically before `kernel`/`android`/`image`. Modes: changed vs `HEAD` (default), `--all`, explicit files. It checks XML (a `--` in a comment is illegal), patch series, staged-copy drift, keymaps, identities, spoof drift, framework API use and more. `WARN` does not fail; `FAIL` does.

**Stage root-level apps before building.** Scripts are `tools/stage-aopcui.sh`, `stage-keymapper.sh`, `stage-aopcwidgets.sh`, `stage-aopcwallpapers.sh`, `stage-aopchelp.sh`, `stage-aopcsetupwizard.sh`, `stage-aopcbuildtester.sh` (the build runs them; a forgotten manual stage silently builds the old copy, and precheck reports drift).

- **Keymapper**: `tools/stage-keymapper.sh` -> `tools/build-keymapper-apk.sh` -> `out/aopc-keymapper/GamesManager.apk`; native tests `tools/build-keymapper-tests.sh`; keymap validator `python3 aopc-keymapper/tools/check-keymaps.py`. Read `aopc-keymapper/AGENTS.md` before editing.
- **Help / Setup Wizard**: `tools/build-aopchelp-apk.sh` -> `out/aopc-help/AopcHelp.apk`; `tools/build-aopcsetupwizard-apk.sh` -> `out/aopc-setupwizard/AopcSetupWizard.apk`.
- **Build Tester**: `aopc-build-tester/build.sh --abi arm64-v8a|armeabi-v7a` -> `out/aopc-build-tester/`; read `aopc-build-tester/AGENTS.md`.
- **Desktop shell** (compiled into SystemUI, not an APK): `tools/typecheck-aopc-ui.sh`, `tools/typecheck-java.sh`, `tools/check-aopc-rules.sh` are offline; device check `tools/test-aopc-ui.sh`.
- **Native engine (`libinputflinger`)**: `tools/build-native-module.sh --device libinputflinger`.
- **Identity at runtime**: `tools/identity-hotswap.sh` and `tools/hot-swap-keymapper.sh` push to live port; see `aopc-spoof/AGENTS.md`.
- **Other checks**: `tools/test-control-daemon.sh`, `tools/test-identity-reader.sh`, `tools/check-app-list-view.sh`, `tools/aopc-path-policy.sh --check`, `aopc-spoof/tools/check-drift.sh`, `tools/check-kernel-fixes.sh`, `tools/check-patch-placement.py`, `tools/test-help-markdown.sh`, `tools/test-keymapper-native.sh`. `tools/check-houdini-blob.sh` applies only to the Houdini bridge on `main`.
- **Kernel config audit**: `./build.sh kernel-config` — a DROPPED-symbol baseline is expected; anything else is a regression.
- **QEMU**: `./build.sh test` asserts launcher/`pc_ksu` came up; `GPU=virgl` boots to a finished boot. A fresh image may show GMS SetupWizard over the launcher. Real hardware over adb is still the strongest evidence, and one run is not a measurement for intermittent issues.
- **Local-only dirs** (gitignored, may be absent in a fresh clone): `tools/host-tests/`, `tools/games/`, `tools/frida/`, `tools/keymapper/`, `tools/aopc-view/`, `docs/codm/`, `docs/games-debugging/`, `docs/reviews/`, `docs/superpowers/`. Do not assume their scripts exist; check before referencing them.

## Repository layout

| path | what it is |
|---|---|
| `android_17/device/aopc/` | device target: init rc, sepolicy, overlays, `aopc.mk`, identity tables, control daemon, native-bridge integration (`houdini/`, `libnb/`; Digitalis is a patch series) |
| `android_17/vendor/` | tracked **recipes** only; APKs and blobs are fetched and pinned by `tools/fetch-apps.sh` / `fetch-*` |
| `aopc-ui/` | Compose desktop shell linked into SystemUI (not a plugin APK); `aopc-ui/README.md` |
| `aopc-keymapper/` | game keymapper app (Kotlin/Compose screens, framework overlay, C model); `aopc-keymapper/AGENTS.md` |
| `aopc-help/` | static offline port guide app, no permissions; `aopc-help/README.md` |
| `aopc-widgets/`, `aopc-wallpapers/`, `aopc-setupwizard/` | Launcher3 widget provider, partner wallpaper app, first-boot setup wizard |
| `aopc-build-tester/` | ARM probe/instrument app, own `README.md` + `AGENTS.md` |
| `aopc-spoof/` | identity mirror — **plain tracked directory** (a `.git` inside makes git record a gitlink); `aopc-spoof/AGENTS.md` |
| `patches/` | kernel, AOSP and GRUB deltas; `patches/README.md` is authoritative |
| `tools/`, `docs/`, `manifests/`, `config/`, `firmware/`, `grub-theme/` | scripts, knowledge base (`docs/index.md`), AOSP pins, kernel fragment, GPU/firmware blobs, GRUB theme |
| `build.sh`, `qemu.sh` | entry points |

Fetched or generated (never committed): `android_17/` upstream trees, `linux/` (v7.3.11), `.../mesa/` (Mesa build output), `out/`, `release/`, `logs/`, `android-pc.img`, `*.img`, `*.iso`, `*.zst`, `*.7z`. `android_17/device/aopc/aopc/libnb/` is tracked directly in the device tree. `aopc-spoof/` mirrors the identity source: after identity changes run `aopc-spoof/tools/check-drift.sh` and fix with one of its sync scripts, never a merge or hand-copy.

## Code style

- **Shell**: `set -euo pipefail`, 4-space indent, `info/ok/warn/die` helpers; fail loudly. **Never shadow `grep`/`egrep`/`fgrep`** — AOSP kati/Soong parse its output and fail with a misleading "Cannot locate config makefile"; scripts `unset -f`/`unalias` like `build.sh`.
- **Search with `rg`, narrow path first.** `android_17/` and `out/` are huge; always pass the narrowest directory/file, never bare `rg` over `android_17/`. Prefer reading a known file.
- **Python**: 3.11 must be first on `PATH` (host 3.14 breaks AOSP tooling).
- **XML: no comments at all.** `--` inside a comment is illegal and precheck rejects the file; reasoning belongs in commits and docs.
- **Patches**: descriptive filename, per-directory sequential `NNNN-` prefixes applied sorted; see `patches/README.md`. Amend/re-export with `git format-patch -1 --no-signature` only while nothing downstream is applied.
- **App code**: AOSP conventions — `android.bp` modules, no new dependency without reason, Compose for AOPC apps, framework views for keymapper overlay, C for its model. AOPC apps are licensed `AOPC-NC-SA 1.0` (source-available, non-commercial, share-alike; not OSI).

## Hard-won rules

### Identity (what the port claims to be)

- **Identity lives in port source**: bionic/framework/kernel patches plus `android_17/device/aopc/aopc/identity/` (`identity.env`, `identity.apps`, `meminfo.arm64.txt`, `policy.paths`, `hidden.packages`) and control daemon `aopc_control.c`. KernelSU is built in; `/data/adb/modules*` are empty and guest Zygisk probes (`/system/lib*/libzygisk_*.so`) are absent — load-bearing for the anti-cheat verdict.
- **An in-process shadow cannot reach `android.os.Build`** — initialized in zygote before the app exists. Changing what apps read means changing the port's reader in runtime APEX `libc.so` and zygote's `libandroid_runtime.so` before it starts (`tools/identity-hotswap.sh` pushes both, then reboot). `setprop ctl.restart zygote` ends in rescueparty.
- **Image owns identity basics; table owns the rest.** Device basics/fingerprints/tags live in `aopc.mk` (`PRODUCT_PRODUCT_PROPERTIES`); table keeps build-owned values and `ro.hardware` (kernel cmdline). `ro.product.locale` is in neither — owner's choice is `persist.sys.locale`; table is re-seeded from `/system/etc/aopc/` every boot. Product partition loads last and wins; `post_process_props.py` runs per file, and a duplicate mandatory assignment in one file is a hard build error. `ro.build.type` must stay `userdebug` or `adb root` stops working.
- **Do not write `ro.build.version.all_codenames` or the platform codename from the table.** Platform is `AOPC` via release config; it lands in `ro.build.version.codename`, `all_codenames` and APEX `targetSdkVersion` together. Claiming `REL` mismatches APEXes (at worst `PackageManagerService` crashes in its constructor -> repeating `FATAL EXCEPTION IN SYSTEM PROCESS` in `/data/local/tmp/bootlog.txt`; the other wedge is keystore `Invalid key blob (internal Keystore code: -33)`).
- **Measure identity changes without a full build**: `tools/product-build-prop.py` regenerates `product/etc/build.prop` exactly as the build would; push after a verified root remount, reboot, measure.
- **Guest `/proc/cpuinfo` is the port's own file**, served by the native bridge from `/system/etc/aopccpu/cpuinfo.arm64.txt` (precheck validates it). Keep it consistent with tablet properties (SM-X910/kalama) and DRM identity (Qualcomm/Adreno 740). `Features` must match precheck's 14 tokens (`fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp lrcpc dcpop asimddp`), stay ≤116 chars (donor's 128-byte buffer) and never contain `cpuid`.
- **Wedged port that will not answer is measured from disk**: `tools/port-disk-hotswap.sh attach` mounts userdata; `bootlog.txt`, `kmsg.txt`, `/data/vendor/pc/pstore.txt` are plain files. `tools/reset-lock-key.sh` (partition unmounted) is the only keystore repair.

### Device, disk and boot

- **Move the disk only with `tools/port-disk-hotswap.sh`.** `attach` mounts it (refuses while port runs — removal panics ext4); `release` unmounts all partitions (including udisks2 automounts), checks keystore blobs and `ro.hw_timeout_multiplier=16` in `/data/local.prop`, and refuses while anything holds userdata. Disconnecting a running port's USB stick caused an `EXT4-fs` journal abort panic with no Android trace.
- **A panic is in EFI pstore and survives reboot**: `adb shell 'cat /sys/fs/pstore/*'`; boot script also copies to `/data/vendor/pc/pstore.txt`. `CONFIG_NETCONSOLE=y` is built in (`netconsole=udp://<host>:6666@<iface>`) for reproducible crashes. A panic can tear a keystore blob, so the *next* boot crash-loops in `SyntheticPasswordCrypto.decryptBlob()` behind boot animation.
- **ADB address moves** (DHCP). Use `tools/port-device.sh`; every connect goes through bounded `port_adb_connect` (stale address otherwise hangs TCP connect). `adbx.sh` uses same list.
- **Never leave the port asleep or locked** — it is the user's own PC. Do not use `KEYCODE_SLEEP` (mapped to power toggle); lock for a test via short `screen_off_timeout`, then `KEYCODE_WAKEUP` + Enter (66). Leave it awake, unlocked, on desktop.
- **Games must run fullscreen and immersive**: use `launch_fullscreen()` in `tools/port-device.sh` (`--windowingMode 1` plus `immersive.full=*`); freeform measures a different screen.
- **Never flip `ro.product.cpu.abilist` to arm64-first** — boot-loops in boot animation and never reaches wifi/adb. Image owns the value (`TARGET_NATIVE_BRIDGE_ABI`); `ro.*` is write-once.
- **Adbd returns as shell after reboot.** For remounts: `adb root`, wait until `adb shell id -u` prints `0`, run remount, verify result (failed root shell answers "not user mountable in fstab"); restore `/` to `ro` afterwards.
- **Never overwrite a file the running system has mapped in place.** Copying over ART boot images/`.vdex`/framework while ART maps them killed system_server and looped boot animation. Use temp file + `mv` (rename), or swap partitions with port down via `./build.sh image`. Image, `.vdex` and `oat` files move together.
- **toybox `ls` prints `Invalid argument` for a missing path** (ENOENT→EINVAL): use `stat` or `[ -e path ]`. Toybox `sed` needs the `s` command and exits 0 when nothing matches; confirm edits with `grep`.
- **No app makes an SELinux domain transition here**: all apps run `u:r:zygote:s0` (permissive on cmdline by design; app domains inert). Working app is not proof its domain is applied.
- **An app's data dir starts with only `cache/` and `code_cache/`** — seeders create nested dirs themselves.
- **Hidden API permission is separate from compiling.** Calls like `UiModeManager.setNightModeActivated` or `PowerManager.setPowerSaveModeEnabled` may silently return false without permission; check holder. A QS tile exists only if its spec is in the user's tile list (stock `dark` tile is absent here).
- **Lock screen must arrive before desktop.** `sys.aopc.keyguard_shown` (set by `KeyguardServiceDelegate`, including when no keyguard appears) gates launcher3's root view and AOPC taskbar; absent after every boot. Read boot order from logcat before changing.
- **Never let discrete GPU enter D3**: `amdgpu.runpm=0` is on every GRUB entry; `aopc_gpu_pm.sh` is opt-in and skips cards without PCI `reset_method`.

### Graphics and Mesa

- **One drirc, in the image.** `DRIRC_CONFIGDIR` replaces `/system/etc/drirc`, does not merge; old runtime copy/property (`debug.mesa.drirc.configdir`) is gone and a leftover property silently unspoofs every game.
- **drirc `executable=` matches bare process name from `/proc/self/cmdline`.** Zygote apps match; shell-started probe has a path and does not — use `MESA_PROCESS_NAME` or `tools/eglprobe.c` (re-execs).
- **`eglQueryString(EGL_VENDOR)` through platform loader is always `"Android"`** (real phone answer). `eglGetProcAddress` answers registry names from `/system/lib64/libGLESv2.so` before Mesa, so Mesa stubs for those names are dead code.
- **Mesa shader cache is off by default**; knobs (`debug.mesa.shader.cache.*`, dots not underscores) live in `aopc_seed.sh`. Warm cache hides GLSL-version failures: clear `/data/aopc/mesa` and app data before any A/B.
- **Uniform magenta game screen is usually a missing shader/resource.** Causes seen: wrong `libhoudini.so` blob (Houdini/main only; `tools/check-houdini-blob.sh`) or pinned `force_glsl_version` breaking Unity's video shader (Shadow Fight 2 must not pin; others may). On Houdini, `adb logcat -d -s libnb` showing three applied sites and `pool_b_count = 0x0` before initialize proves the shim is live.
- **Mesa hot-swap needs reboot** (zygote preloads it); prove with sha256 and runtime marker. Never reconfigure Mesa build dir by hand (`meson --reconfigure` picks host deps and breaks Android); use `tools/build-mesa.sh`. `VIDEO_CODEC_*` are Mesa Vulkan-video codecs, not Android codecs. DRM-format-modifier plane offset is already in `VkSubresourceLayout`; apply at bind time only from buffer (applying twice gives chroma noise).
- `ro.*` properties are `exported_default_prop`; vendor shell may not be able to set them.

### Anti-cheat, games, Frida and tracing

- **Anti-cheat verdict is not in logcat.** It is in game's external-cache log, XORed with `0x73`; read with local-only `tools/games/codm-log.py` (if present) and attribute crashes with `tools/games/ace-crashes.py` (translator vs game marker vs port). Verdict is intermittent — compare **rates**, not one run.
- **GPU identity is not what anti-cheat reads** (it reads memory maps, `/proc/cpuinfo`, brand strings); do not re-run GPU lever for the verdict.
- **Frida's agent kills a Houdini guest process** (`/memfd:frida-agent-64.so`, `SEGV_MAPERR` at `0x58`, even with zero hooks) but works on system processes; guest instrumentation on Digitalis is unmeasured. For guest work, instrumentation must be in place from app's first instruction (port source/patches), not attached later. Local-only `tools/frida/frida-guest-check.sh` checks this; see `docs/18-frida.md`.
- **Frida Java traps**: multi-overload methods reject `.implementation` (iterate `cls[name].overloads`); `this[name].apply(this, arguments)` calls original once; `Java.enumerateLoadedClasses()` only sees loaded classes (enumerate from a list with `Java.use`); install hooks in small batches with event-loop turns (~1700 methods kills apps); control daemon has no Java bridge (read statically); use local-only `tools/frida/frida-run.py`, not `frida -e`.
- **Tracers**: kernel file-syscall tracer is off by default (`aopc_trace=` on command line); userspace eBPF tracer was removed from tree on 2026-12-29, and kernel keeps stock BPF because Android's `netd`/`bpfloader` need it. Keep `/proc/cmdline`, `/proc/version` and tracing paths hidden from armed apps; `TracerPid` in `/proc/<pid>/status` is visible unless kernel filter is enabled.

### Desktop shell

- **Measure launcher profile from `dumpsys activity top`** (prints full `DeviceProfile` and grid name). Port's launcher is `isTablet: true`, so it uses `6_by_5` **Tablet** display-option; `desktop_6_by_5` is dead code.
- **A screenshot is only comparable if launcher starts same way**: restart (`am force-stop` → `KEYCODE_HOME` → wait → swipe → `screencap`) rather than comparing boot-time start behind keyguard with foreground start.
- **Cropped launcher labels are a page-height bug, not cell size.** Navigation bar arriving after keyguard ends up counted twice (profile insets + padding), shrinking page below `getCellLayoutHeight()`; compare those numbers first. Patch `0011` keeps page height stable.
- **Desktop has three pages and game icons are on the second**; reloading launcher3 resets to page 1 and looks like icons vanished. Do not "restore" them by writing launcher databases.
- AOPC UI is compiled into SystemUI (Compose library, not APK): stage, typecheck and rules-check offline, then `tools/test-aopc-ui.sh` on device; full image build needed for SystemUI changes.

### Keymapper bridge and engine

- **AIDL in `frameworks/base` is Java-only** (no `aidl_interface` with C++ backend). C++ callers in `libinputflinger` cannot call Java AIDL stub; follow native→Java JNI upcall pattern (`NativeInputManager` in `com_android_server_input_InputManagerService.cpp`, `InputFilterPolicyInterface.h`).
- **`system_server` does not host SurfaceFlinger** (separate init service). Frame timeline lives server-side; per-task FPS is `SurfaceComposerClient::addFpsListener(taskId, ...)`, task id stamped as `METADATA_TASK_ID` by `Task.makeAnimationLeash()`.
- **Engine timer thread is event-driven, not periodic**: `TICK_MS = 16` is minimum tap duration/swipe step, not loop period. Coalesce on wake-up; snapshot under mutex and push after releasing it.
- **On-screen controls are an indicator, not a touch target** (`FLAG_NOT_TOUCHABLE`; `setGameKeyMapperBindingPressed` has no caller). Do not design features assuming taps reach them.
- **A key code is not a control's identity**: sticks use four codes, one code may own several bindings, and app's `toSpec()` and engine's filtering differ. Match across bridge with an explicit id in the record. App-side details: `aopc-keymapper/AGENTS.md`.

### Native bridge (Digitalis / libnb / Houdini)

- **Digitalis branch**: ART loads `ro.dalvik.vm.native.bridge=libberberis_arm64.so`; `berberis.rc`'s binfmt mount and `arm64_exe`/`arm64_dyn` registration are gated on that property. Houdini/libnb Soong modules are disabled (`device/aopc/aopc/houdini/Android.bp`, `libnb/Android.bp`) while their blobs/rollback scripts remain. `frameworks/libs/binary_translation` changes are patch commits (`patches/android/frameworks/libs/binary_translation/0001`-`0007`), not hand edits.
- **libnb (used on `main`)**: never read an address the patch engine has not proved mapped. Copy anything a callback lends you (never keep `dl_phdr_info*` after `dl_iterate_phdr` returns), and only read a patch site after its segment is found. Host tests: `cd android_17/device/aopc/aopc/libnb && cmake -S test -B /tmp/libnb-test && cmake --build /tmp/libnb-test && ctest --test-dir /tmp/libnb-test --output-on-failure`.
- **`adb shell` inside a `while read` loop eats loop stdin** (adb forwards stdin): add `</dev/null` to every `adb` call in a loop and count checks so fewer than N fails.
- **Install backup is written only if absent** (second install must not overwrite restore point). **Test device paths on device** via `adb shell "test -f ..."`, not host.
- **A prefix may only be added once**: `USE_NATIVEBRIDGE` differs between `Android.bp` and `CMakeLists.txt`; check built artifact (`llvm-strings .../libnb.so | grep houdini`), not source.
- **A bind mount does not change running apps**: zygote passes its mapping to children, so restart framework (`stop; start`); `tools/houdini-swap.sh` does both and verifies patched bytes in zygote's mapping.

### Kernel

- **Kernel pin v7.3.11**; keep APEXes uncompressed (`PRODUCT_COMPRESSED_APEX := false`) so init stays in one mount namespace (`validate_fs_switch()`'s old 7.3 wedge on `servicemanager.ready` is fixed upstream but config remains the port's rule).
- **Do not remove `patches/linux/0009`** (mt76 USB tracepoint class rename): it is what lets kernel build with `CONFIG_WERROR` and `resolve_btfids`' fatal warnings.
- **Patch authorship is not provenance**: "is this upstream?" is answered by `git merge-base --is-ancestor <pin> HEAD`, never a `From:` line.

## Security

- **Never commit APKs, jars, zips, images or other binaries** — `git ls-files | grep -cE '\.(apk|jar|zip)$'` must be 0. Third-party artifacts are fetched and sha256-pinned by `tools/fetch-apps.sh` (hard-fails on mismatch, unreachable host, or APK with no `lib/x86_64/`; `NO_JNI` names exempt).
- `android_17/vendor/` is git-ignored by design; only recipes are tracked. Add a recipe with `git add -f` or a `!<path>` rule below wildcard, then confirm it is staged.
- Preserve upstream app signatures (`presigned: true`, no `certificate:`); re-signing breaks GMS↔Play signature checks.
- Never commit secrets, keys or personal data. `*.img`, `*.zst`, `OVMF_*.fd`, `demo-capture/` and local research dirs are ignored for a reason.
- SELinux is **permissive on kernel command line** by deliberate port decision; KernelSU is built in (`CONFIG_KSU=y`), never an LKM.

## Documentation

`docs/index.md` is entry point; every page is live — if build/hardware contradicts a page, fix page and append to `docs/log.md`. Useful starts: `docs/02-building.md`, `docs/03-kernel.md`, `docs/05-mesa-graphics.md`, `docs/10-patches.md`, `docs/13-troubleshooting.md`, `docs/19-gl-spoofing.md`, `docs/26-the-platform-is-called-aopc.md`, `docs/42-collecting-device-logs.md`, `docs/54-the-reference-phone.md`, `docs/55-dual-boot-windows-linux.md`. Precheck fixtures are tracked in `tools/check-data/`. `CHANGELOG.md` newest at bottom; `docs/log.md` append-only.
