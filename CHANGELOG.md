# AOPC — Changelog

Short day-by-day summary of the port (newest at the bottom). Detailed notes and measurements live in `docs/log.md` and the linked docs. The repo was `aosp-pc-x86_64` (`pc_x86_64`) until the 2026-10-08 rename.

## 2026-08-12
- Started the bare-metal x86_64 Android port: build scripts, disk/QEMU/USB tooling, first firmware and notes.

## 2026-09-13
- Fixed audio card selection across hardware; cleaned up the duplicate Bluetooth audio config.

## 2026-09-14
- Fixed Zink dma-buf plane offsets, picked the Vulkan HAL from the active GPU, and added Mesa debug instrumentation.

## 2026-09-24
- Added second-monitor support and hardened build/firmware scripting.

## 2026-10-06
- Built and verified the GPT-hybrid ISO, fixed the QEMU display regression, updated Mesa and refreshed AMD firmware.

## 2026-10-07
- Added Termux, KernelSU manager, browsers and media/file apps; settled app signing rules.

## 2026-10-08
- First-boot setup for Termux/SmartDock, fixed Termux native-library handling.
- Added virtual consoles, right-click as long-press, removed the Alt-Tab switcher and recent-app snapshots.
- Added crash-log persistence, enlarged userdata, reduced boot noise.
- Fixed ThinkPad E14 KSU/IBT and Tiger Lake firmware; cleaned up docs and repo layout.
- Testing was still pending for the Yorun OS rename and first UI version.

## 2026-10-10/11
- Moved AOPC UI from a SystemUI plugin into a library linked into SystemUI; fixed the taskbar window crash and drawer not opening.
- Updated dock, status bar height, storage policy (read-only external volumes) and Intel Houdini ARM translation.
- Fixed Houdini's build install collision and missing init import.
- Build and QEMU checks passed; the Houdini swap still needed a full build and boot.

## 2026-10-13
- Removed large app binaries from git and added a verified download script.
- Added DuckDuckGo as the default browser; removed F-Droid, LibreTube and WebLibre.
- Updated kernel to 7.2.10 and KernelSU to v3.3.1; made preload app upgrades version-aware.
- Fixed QS tiles to use Android's real tiles and added real build job limits.
- Fresh QEMU verification was still pending.

## 2026-10-25
- Removed dated/superseded docs and renumbered the docs tree; repaired Product/Architecture docs.

## 2026-10-27
- Applied Material 3 to the shell and Game Manager; fixed overlay layout, density and hidden-API crash handling.
- Fixed XML/build breakage in framework patches and added XML/Java/Kotlin checks to preflight.
- Moved Mesa 26.2.5 and libdrm 2.4.134 to pinned upstream tarballs; added Mesa debug build option.
- Made Zink survive a missing validation layer; recorded that the Angry Birds freeze was app-side.
- QEMU boot verified; no hardware run yet.

## 2026-10-28
- Found the game freeze was in Houdini's translation pool; fixed it with a small binary patch and made game loading reliable.
- Fixed the magenta game screen: shipped the patched Houdini blob and build-checked it; fixed Shadow Fight 2's GLSL pin and the drirc lookup.
- Corrected the earlier GLSL finding: a warm shader cache had hidden the real result; any pinned GLSL version breaks Shadow Fight 2 video.
- Added real status icons and a dark default theme to the shell; improved Game Manager launch/fullscreen behaviour.
- Added a build check that refuses an unpatched Houdini blob.

## 2026-10-29
- Fixed Game Manager engine tests, key hold/release bugs, focus handling and editor dialogs.
- Stopped the taskbar reappearing over fullscreen games; kept it out of the lock screen and added taskbar settings.
- Added multi-window count badges, sleep timeout handling, Enter-only unlock and the swipe unlock gesture.
- Added a paged notification area, pinned shortcuts, the stock screen recorder tile, a lower brightness floor and an optional stock top bar.
- Fixed the boot message font-map crash that was restarting system_server.

## 2026-10-30
- Fixed lock-screen text and stock status bar sizing; restored the drawer button and widened settings.
- Advertised OpenGL ES 3.2, removed the 3.1 cap, fixed uninstall permissions, right-click menus and device naming.
- Made the stock notification shade a half-screen panel anchored top-right; fixed its top clipping and outside-click dismissal.
- Removed the unused serial console; made adb over the fixed TCP port the debugging path.
- Updated kernel to 7.2.13, Mesa to 26.2.6, refreshed firmware and cleaned up the boot menu.
- Fixed spontaneous reboot/freeze on display-off by disabling auto-suspend into s2idle and repairing the test timeout.
- Made maximized windows fill the screen; fixed heads-up notification crash and shade patch build issues.

## 2026-10-31
- Fixed frida spawn by enabling the kernel's proc-mem override, then investigated Call of Duty Mobile's startup quit.
- Reworked taskbar icons/actions, focus handling, density scaling, pin centering and app drawer behavior.
- Fixed lock-screen pull-down opening Action Center; added calendar, clock, reminders and weather widgets.
- Moved the device identity closer to a Galaxy Tab S9 Ultra; fixed the build's duplicate `ro.build.type`.
- Made preflight run automatically during kernel, Android and image builds; made the widget app part of the build.
- Added keymapper mouse side buttons, standalone mouse-look lock, cursor hiding and touchscreen tap support.
- Improved game-launch tooling with fullscreen mode, clean data and explicit adb device selection.

## 2026-11-01
- Fixed the spoof module wedging boot: no JNI in the fork child, fork-safe JSON, no malloc/dlopen/proc reads, and uid-based app detection.
- Repaired corrupt keystore/synthetic-password state with a recovery script and added out-of-band recovery instructions.
- Fixed guest platform reporting (`aarch64`) and made all game launchers start fullscreen and find the port's changing adb address.
- Added keymapper mouse presets and lock controls; fixed unlock-hint placement.

## 2026-11-02
- Rebuilt Game Manager as a Compose app with its own root/control service and mouse ownership; fixed multiple device issues.
- Fixed two boot-time failures and a build script that ran frida during image creation.
- Updated kernel to 7.2.15 and expanded lock-screen/widget design.

## 2026-11-03
- Fixed keymapper mouse model, host tests, catalogue and editing flow; added review fixes.
- Restored lock-screen padlock position and real notifications; fixed stock shade sizing and clock/widget settings.
- Fixed drawer closing on pointer gestures, empty desktop start, weather location and dock/rail layout.
- Exposed external display settings.

## 2026-11-04
- Added control IDs to keymapper layouts and engine reporting.

## 2026-11-05
- Analyzed anti-cheat emulator checks; switched Zygisk provider to ZygiskNext and fixed the keymapper overlay/HUD.
- Restored F-Droid/LibreTube, re-pinned AuroraStore and fixed permission grants.
- Fixed keymapper input injection, hardware detection, overlay lifecycle and 0.1 Beta polish.

## 2026-11-06
- Refined keymapper picker, movement-touch behavior and per-game GPU identity editing with Mesa validation.

## 2026-11-13
- Updated Mesa to 26.2.7 and kernel 7.3.4; fixed the Mesa source path and the panic script.
- Moved identity basics into the image and documented property precedence rules.

## 2026-11-14
- Fixed a kernel-name boot panic: the kernel release must start with its version number.
- Made the desktop wait for the lock screen; bounded stale adb connections; demoted third-party apps to installable user apps.
- Added runtime spoof measurement, kernel-based guest read tracing, maps filtering and anti-cheat property research.

## 2026-11-15
- Closed remaining maps/GPU/CPU identity leaks; fixed six review findings in the spoof module.
- Moved keymapper model into its C library and improved free-look, aim and diagnostics.

## 2026-11-16
- Fixed home-screen label clipping and keymapper labels; expanded drirc GL/EGL identity control and zero-safety for fake extension functions.

## 2026-11-17
- Added keymapper multiply/order actions, Material 3 overlay, picker and launcher polish; fixed mapper engine timing.
- Fixed EGL vendor reporting and game/identity test tooling.

## 2026-11-18
- Fixed launcher icon labels counting the navigation bar twice.
- Fixed spoof maps rewriting corrupting translation buffers.

## 2026-11-21
- Moved the device identity into the port source; added Galaxy S20/tablet identities, locale choice and framing-proof storage.
- Updated firmware, Mesa 26.3.1, kernel 7.3.5 and trimmed manifest projects; fixed Mesa/KSU build issues.
- Fixed `androidboot.hardware` breaking fstab/device config, and installed sideload-only apps during boot.
- Completed several keymapper audits/fixes and patched one missing email header in a patch series.

## 2026-11-22
- Made preload installs skip Play verification and isolated install failures.
- Fixed the spoof switch to use the real app uid; unified loader+spoof modules and virtualization/root hiding.
- Added libnb init script, properties and SELinux policy; cleaned stale tools/addresses.
- Measured the switch matrix; remaining failure was the port's lock screen.

## 2026-11-23
- Documented LDPlayer's build.prop/Houdini/framework tricks and tested Android ABI/API spoofing per app.
- Rebuilt identity plan and anti-cheat target list.

## 2026-11-28
- Added per-app Adreno extension and EGL version spoofing; fixed drirc coverage and dark lock-screen shelf.
- Reworked hot-swap tools to restore partitions and refuse unsafe runs; added build checks for image Mesa/version drift.
- Investigated Brawl Stars and Call of Duty crashes; identity changes moved the COD verdict.

## 2026-11-29
- Removed finished debugging docs/tools; documented that libhoudini was hard-wired to Intel and patched that gate in libnb.
- Reworked spoof log cap, drirc writer and Brawl Stars packer analysis.

## 2026-11-30
- Fixed graphics properties so loaders read the device's real driver identity; added spoof verification output and fingerprint analysis.

## 2026-12-01
- Extended spoofing to the app's Build class and runtime identity; built Pixel profiles; fixed release fingerprint/name handling.
- Lowered brightness floor; fixed identity boot failure and made platform name AOPC.
- Audited and fixed the desktop shell (drawer crash, dock, dead shortcuts, dead code).
- Renamed the project directory to AOPC-A17 with a compatibility symlink.

## 2026-12-02
- Built and hot-swapped the missing image while keeping data; fixed taskbar returning after fullscreen.
- Fixed kernel 7.3.7 build/boot and module identity/logging; analyzed translator crashes and anti-cheat behavior.
- Added a clean game-slot launcher and removed obsolete Frida investigation material.

## 2026-12-03
- Analyzed MuMu/LDPlayer/BlueStacks bypasses and refined profiles/per-app GPU identity; fixed GLSL string handling.
- Added loader exports, profile-aware preflight and drirc coverage for all armed games.
- Switched to ReZygisk, cleaned 12 GB from git, and documented anti-cheat logging.

## 2026-12-04
- Added touchscreen and input masking patches plus keyboard/mouse hiding; verified the spoof did not change the verdict.
- Integrated per-app Vulkan identity in Mesa; fixed test app/Drm/Widevine L3 issues.
- Made Android Build Tester report DRM/Widevine details and snapshots.

## 2026-12-05
- Hid port root/debug/tooling files from games; declared the touchscreen and Qualcomm-style hardware properties.
- Fixed emulator rule matching; made desktop launch games fullscreen directly.
- Designed identity-in-the-tree and audited Compose libraries, arming flow and kernel path policy.

## 2026-12-06
- Implemented identity table reader, zygote arming, Build fields and kernel path policy; fixed crashes and patch/export tooling.
- Found and corrected the anti-cheat verdict source; documented kernel maps filtering and game behavior.

## 2026-12-07
- Built kernel path/maps/name/flag hiding and measured the anti-cheat's reads; retired the module in favor of image-side policy.
- Fixed sepolicy build failures, symlink/list handling and review findings.
- Added themed GRUB menu.

## 2026-12-08
- Fixed path-policy boot panic, restarted/shipped image and measured verdict rate.
- Added GRUB Normal/Verbose submenus and theme cleanup; fixed package-manager launch recipe.
- Hooked property descriptor reads and JNI Build identity; fixed libhoudini symbol-lookup division-by-zero work.

## 2026-12-09
- Closed property-area leaks and made the Build Tester verify identity; fixed post-splash game crash.
- Traced remaining x86 verdict causes and keyboard fallback wall.

## 2026-12-10
- Fixed blindfold breaking virtual keyboard; rebuilt framework and verified.
- Improved keymapper launch-into-running-game, clean-data erase, mouse sensitivity/lock and material UI.
- Added AOPC Help app, Setup Wizard groundwork and many UI fixes.
- Fixed EC/fan transaction kernel bug and moved spoof into the port tree with audit fixes.

## 2026-12-11
- Fixed build compile failures and completed full Android/image build.
- Made mouse click act as touchscreen tap; fixed GRUB build, partition verification, drawer/shade/taskbar details.
- Removed ReZygisk/provider dependency; kept KernelSU only.
- Improved identity arming at first instruction and app/root file hiding; audited input hardware.
- Measured identity/rules inside games via instrumented probe.

## 2026-12-12
- Added fake memory/cpuinfo/identity for armed apps and clamped claimed RAM to real host memory.
- Tightened AGENTS.md, docs and help app accuracy.
- Fixed arm64 app installation from store; blocked packer renaming by keying on uid.
- Fixed property-area access, kernel/bionic/framework audits and UI palette; verified several fixes on device.

## 2026-12-13
- Built and measured uid rule publisher; fixed Soong Go heap limit.
- Published the port repo and verified fresh-clone buildability.
- Improved native graphics driver selection (native GL, Vulkan HALs), removed forced Zink, added tracer hiding patches.
- Fixed wallpaper picker, packer tracing and several spoof audits.

## 2026-12-14
- Added keymapper recoil, precise aim, device manager identity profiles and custom profile apply/revert.
- Added eBPF syscall tracer; fixed package visibility, Setup Wizard, memory units bug and boot script issues.
- Fixed libnb executable mapping; fixed several identity/game tests and audits.

## 2026-12-15
- Finished Setup Wizard UI, accent/theme, timezone and device-name flows; improved Help app accuracy.
- Hid translator libraries and updated kernel to 7.3.9; measured spoof on the port.
- Added new device identities and GPU strings; verified aim/device profiles.
- Fixed keymapper picker crash, catalogue layout, chips, accents and device-manager placement.

## 2026-12-16
- Rebased the whole port onto AOSP `android-17.0.0_r2`, updated patch series/tooling and fixed rebase compile issues.
- Got SOF sound working with correct firmware/codec/PHY drivers.
- Restored AOPC apps and Build Tester to the image; added desktop icon/taskbar tweaks.
- Added XML/patch safety checks and improved preflight base handling.

## 2026-12-17
- Fixed remaining r2 compile issues: font map/typeface imports, lock-icon scope, Settings Kotlin parse and stray lint findings.
- Added Kotlin/Java parse checks before full builds.

## 2026-12-18
- Fixed netd BPF boot loop and virtual-device-manager crash; removed stock Setup Wizard duplicate.
- Added clean userdata tool, ccache cap and image verification.
- Updated KernelSU to 3.3.2, hid port paths from games, fixed lock-screen date and drawer visibility.

## 2026-12-19
- Fixed boot wedge caused by stale boot-image profile; shipped and verified new image.
- Added mouse-lock switch and fixed blindfold/package visibility leaks.
- Added sensors HAL with host IIO sensors and reference-phone sensor list.
- Fixed gamepad axes in keymapper; decoded anti-cheat brand list and tested identity claim.

## 2026-12-20
- Fixed build/runtime policy issues for sensors HAL and inputflinger; built and shipped updated image.
- Renamed gralloc libraries to vendor-style names and removed Mesa debug knobs from armed view.
- Pruned path policy to real port paths; capped boot log at 100 MiB; fixed light sensor/ALS reading.
- Improved Action Center row, Settings popup and F12 keymapper launch.

## 2026-12-21
- Documented anti-cheat emulator verdict logic and verified local computation.
- Built and shipped removal of libnb link-word patch (no writes into game address space).
- Fixed boot image timing, traced remaining x86 tells, added network-enabled cold/warm game rounds.
- Updated GoogleBook recovery/Widevine analysis; confirmed uid cannot be changed by app.

## 2026-12-22
- Fixed GRUB submenu tool, kernel path filter building and review findings.
- Blocked x86 tells with path policy; tested CPU info, socket checks and translator companion library.
- Renamed libtcb companion and trimmed patch list; measured game remains `UnknownX86`.

## 2026-12-23
- Investigated Frida guest crash, libnb loader behavior and font crash root cause.
- Split libnb patches into individual files, fixed audits and remeasured loader path.
- Fixed typeface lifetime issue, mouse-tap interference and added robust blindfold cleanup.
- Built full image and verified build artifacts.

## 2026-12-24
- Fixed boot-classpath hot-swap hazard; verified font crash and mouse-tap fixes on port.
- Hid adb key/socket from games; updated LiteGapps package and expanded Help app.
- Folded the AOSP patch series (185 → 92), fixed mapper defects and optimized boot scripts.
- Updated kernel to 7.3.11, Mesa 26.3.3 and firmware blobs; shipped new identity/UI details.
- Converted Build Tester to standalone MIT repo and published both APK releases.

## 2026-12-25
- Built the new kernel/Mesa/firmware image, hot-swapped the port disk, and verified boot/network/adb hiding.
- Removed forced zink driver selection from drirc; verified native graphics path.
- Added per-ABI dexopt folder naming patch and continued libhoudini ELF/Feature-line repairs.
- Fixed POV/free-look keymapper behavior and prepared new image build.

## 2026-12-26
- Fixed OAT patch test build failure and completed image build.
- Merged patch series into main, gitignored local-only docs, tracked preflight fixtures and added license/docs updates.
- Added LiteGapps ABI guard, fixed Setup Wizard timezone behavior, updated output paths and release packaging.
- Simplified GRUB boot menu by moving static kernel flags into config.

## 2026-12-27
- Rewrote app/root docs to match current source; restored README images/badges.
- Added Widevine L3 provisioning and fuller DRM report to Build Tester.
- Fixed AMD APU graphics allocator startup by declaring service interface; exported keymapper patch.

## 2026-12-28
- Capped Soong Go heap (`GOMEMLIMIT`) and fixed properties containing spaces (`ro.display.series`, build description).
- Added Intel Xe / AMD Zen graphics support and shared Vulkan identity spoof across ANV/RADV/NVK.
- Added supported-driver Vulkan options, Xe firmware checks and kernel eBPF experiments.
- Rebuilt release image; later eBPF removal was reverted on Dec 29 after netd failed.

## 2026-12-29
- Reverted eBPF removal after netd failed; kernel BPF and stock loader restored. Removed only user-space eBPF tracing tool.
- Rebuilt kernel and image with final Linux patch series; documented release assets.
- Fixed rfkill EC soft-block on Legion Pro 5 (83DF) and Yoga 9 (83LC); added BE201 Wi-Fi 7 FM firmware.
- Added 83LC touchscreen/THC/QuickI2C and Lenovo YMC tablet-mode drivers; updated Setup Wizard apply spinner and preflight fixtures.
- Added the Digitalis ARM64-to-x86_64 native bridge on `test/digitalis-a17-r2`: source-built Berberis backend, ARM64 guest libraries and device/path-policy/probe integration replace Houdini/libnb on that branch.

## 2026-12-30
- Fixed aconfigd boot failure from zero-length boot flag files and made copies durable/fsynced.
- Added boot-stage snapshots under `/data/local/tmp/bootlogs` with rotation and pstore capture; initially gated to verbose boot.
- Enabled HID Wacom touchscreen classification and shipped portrait/landscape features so rotation works; added ISH firmware for Lunar Lake.
- Updated docs for new boot logs, sensors and hardware details.
- Built the Digitalis Android image on the test branch and fixed an armed-process property-area crash on re-init; refreshed the Digitalis backend to `475dbdf1`.
- Added the Windows/Linux dual-boot guide on the test branch.

## 2026-12-31
- Enabled boot-stage logging on every boot and bounded kernel log rotation to about 40 MiB.
- Added sensor mount-matrix handling from systemd hwdb and kernel matrices; expanded ISH firmware packing for vendor names.
- Restored missing bionic patch, renamed discrete-GPU GRUB entry to AMD/Nvidia GPU, updated help/docs.
- Added folder-backed `/AOPC` boot: first-stage init mounts an ext4 folder with `SRC=`, loops `system.img`/`vendor.img`, and bind-mounts `metadata/` and `userdata/`; `fs_mgr` handles bind mounts and skips the missing by-name wait.
- Added `tools/mk-aopc-src.sh`, `./build.sh folder`, non-destructive `--install`/`--esp` options and folder-layout docs.
- Condensed this changelog into one plain-language entry per day; detailed notes stay in `docs/log.md`.
- Folder-layout QEMU boot verified with the production init and `fs_mgr`: `system.img`/`vendor.img` loop-mounted from `/AOPC`, `/metadata` and `/data` bind-mounted from `/AOPC`, and `late-fs` finished in under a second with no 20s `/data` wait.
- Replaced `Camoufox <camoufox@local>` patch authors with `SGNight <sgnight@users.noreply.github.com>` and removed the leftover Claude trailer from the `firmware_loader` patch.
- Reset `frameworks/libs/binary_translation` from the Digitalis branch to its pinned AOSP revision so the main tree no longer carries Digitalis native-bridge code.
- Rebuilt `aopc-trunk_staging-userdebug` and the release image `AOPC-x86_64_30-12-2026.img` after the reset; compressed image checksum verified.
- 83LC hardware sensor verification still pending.

- Fixed slow preload app installs: the verifier-off setting was written before the settings service existed, so the Play verifier timed out each install; the write now runs after package manager wait and is read back.
- Started `aopc-control` after `debug.aopc.seed.done=1` so it no longer publishes zero path rules for the first ~70 seconds of boot.
- Stopped dereferencing top-level iwlwifi firmware symlinks in the image firmware initramfs; this removed 95 MB of duplicate firmware from `gpufw.img` and brings the compressed image back to its earlier size after the next image build.
- Rebuilt Android and the release image after the boot fixes; release `AOPC-x86_64_31-12-2026.img.zst` is 2,089,600,247 bytes (back down from 2.19 GB).
- Made a mouse drag on a blindfolded game move the injected touch with the pointer while the primary button is held, so press-hold-drag controls like Angry Birds 2's slingshot work; movement with the button up stays a mouse movement.
- Verified the 83LC sensor report: the test initramfs loaded the ISH firmware but built-in ISHTP client drivers still missed the async firmware load; added kernel patch `0036` to let them register before enumeration, documented the exact 83LC firmware name and the 19-sensor HAL list, and added a host test for a real sensor appearing after startup.
- Enabled auto-rotation in the SettingsProvider overlay with a one-time seed migration, and made the Action Center rotation tile cycle `USER_ROTATION` through 0→1→2→3→0 instead of only toggling rotation lock (framework patch `0036`).
- Completed the full kernel (#146), Android and image build with the ISH registration fix, auto-rotation defaults and four-way rotation tile; release `AOPC-x86_64_31-12-2026.img.zst` is 2,089,628,850 bytes with sha256 `819624bef137fa29616037db6c28020122ca7d788cc9dcf4f2b50ba56e9cab2a`.
- Merged `main` into `test/digitalis-a17-r2` and refreshed the Digitalis backend to `84f377ae` (AT_RANDOM placement on the guest main stack and CI commit-length lint).

## 2027-01-01
- Audited the Digitalis ARM64-to-x86_64 bridge, added host CPU feature guards and translation-cache/profile-counter fixes (patches 0008-0010), and documented the bridge in its README (patch 0011).
- Updated Build Tester for Digitalis: it now reports bridge configuration under `translator:` (including `berberis.mode`, `ro.berberis.flags`, tracing/profiling/entry-point and LLNDK API level), scans for `berberis`/`digitalis` marks, and documents the Digitalis runner/binfmt paths.
- Rebuilt Android and the release image with the updated Build Tester (staged APK sha256 `f04b16fd87ef7e14…`); prepared the `v2027-01-01-digitalis` draft release with the compressed image and checksum.
- Reviewed the Digitalis live-boot logs: the translator initialized as `libberberis_arm64.so`, the Build Tester reported `translator: Digitalis` and a 4-second DRM timeout, and the CPU load came from Angry Birds 2 (`com.rovio.baba`) under JIT translation (6.27M guest dispatches in 3.5 minutes) plus first-boot `dex2oat` and GMS setup, not a runaway daemon.
- Fixed the Widevine init rc: `persist.drm.forcel3.enabled=1` was inside the `service` block where init rejected it (`Invalid keyword 'setprop'`), so the CDM retried L1 (1.3–2.1 s binder calls) on every session; it is now set from `on post-fs-data`, and `tools/fetch-widevine.sh` moves it there after fetching the pinned tree.
- Fixed ART secondary-dex artifact naming (`0004`): only anonymous dex files in app data directories follow the app's ABI while named secondary-dex artifacts keep the code ISA (matching artd), and non-app paths skip filesystem probes.
- Removed Play Store (`com.android.vending`) from the armed identity app list; its drirc entry remains.
- Precheck: skip `patches/grub` in the git-tree patch-series check (GRUB is a fetched tarball applied by `tools/build-grub.sh`) and report identity-profile cpuinfo notes as info rather than warnings (warnings 13 -> 8, all remaining are the intentionally skipped retired-module checks).
- Precheck: removed the retired-module identity checks that always warned about `tools/aopc-spoof` being gone, keeping the live serial/BUILD_ID/release-codename/API-level/path-policy/cpuinfo checks; precheck now reports 0 warnings.
- Build defaults: raised the Soong job clamp from 4 to 16, so `./build.sh android` now runs `-j16` (kernel and Soong both capped at 16; never use `-j$(nproc)`).
- Image packaging: default `zstd` compression raised from `-3` to `-19`; the 31-12-2026 image shrinks from 2,054,009,242 to 1,843,569,404 bytes (under 2 GB) for about 80 s more compression time.
