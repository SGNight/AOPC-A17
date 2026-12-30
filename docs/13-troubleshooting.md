# Troubleshooting

## Is the boot hung?

- A quiet GRUB entry has no serial console and can look dead until the
  launcher appears. Use a verbose entry or check `sys.boot_completed` over adb.
- After selecting an entry, the first line is
  `Starting AOPC (<menu>) ...`, then kernel messages. No script runs between
  them.
- A `console:/ $` prompt on the physical display is the userdebug console shell,
  not a crash.
- A verbose entry (`loglevel=7`, `earlycon=efifb`) can look hung when it is not.
  Every printk is written into the EFI framebuffer, and scrolling moves the
  whole buffer through uncached MMIO, taking about 35 ms per line on a 1920x1200
  panel and about 2 seconds per line on a 2560x1600 panel. SELinux is permissive,
  so thousands of `avc: denied` lines appear at loglevel 7. A few hundred lines
  take minutes and thousands take hours while the machine is only painting. It
  looks like a hang at the GRUB screen, but no panic occurred. This is why the
  default boot entry is not verbose (`set default=0`, quiet; `GRUB_DEFAULT`
  selects another submenu).
- Proof of a panic is not on the screen. EFI pstore keeps every panic, and adb
  can read it with `adb shell 'cat /sys/fs/pstore/*'`. A boot that only painted
  has no pstore record, which is evidence against a hang and for slow console
  painting.
- When a boot is truly dead, reproduce with **Verbose Boot** and read
  `/data/local/tmp/bootlogs/` from the disk (debuggable builds; Normal Boot does
  not run this logger): `dmesg_full_early.txt` is the ring buffer captured at
  `post-fs-data`, `dmesg_<stage>.txt` splits it at the `BOOTLOG end <stage>`
  markers, and `kmsg_stream.txt`/`logcat_stream.txt` stream from there to
  `boot_completed`; the previous verbose boot is `bootlogs.prev/`. Markers
  before `post-fs-data` appear only in the early ring buffer because `/data`
  is not writable yet. The same `androidboot.aopc_logs=1` flag also enables the
  legacy collectors (`/data/vendor/pc/kmsg.txt`, `/data/local/tmp/bootlog.txt`),
  without slow console painting.

## Build failures by error

- `Prebuilt apk found in PRODUCT_COPY_FILES ... use BUILD_PREBUILT instead`
  (kati): APKs cannot use copy rules. Use `android_app_import` for system
  packages or `prebuilt_etc` for opaque data such as vendor preload.
- `Check presigned apk` or `check_prebuilt_presigned_apk.py`: presigned APKs
  need stored, page-aligned JNI (`preprocessed: true`). `preprocessed: false` is
  an error for targetSdk 30 or higher.
- `check-selinux-treble-labeling ... Vendor's file_contexts must not label files
  in platform partitions`: vendor policy may label only `/vendor` and `/odm`.
  Move the file or put the label in `sepolicy/private/file_contexts` on the
  platform side.
- `Failed to scan ... No APK Signature Scheme v2 signature` from PackageManager:
  v1-only system APKs are rejected. Change the install method.
- `out/.lock` timeout after 10 seconds: orphaned Soong or Ninja processes from a
  killed build. Stop the strays and never run two builds at once.

## The display never sleeps

- `stay_on_while_plugged_in` is a bitmask tested against the plug type, so any
  nonzero value keeps the display on regardless of `screen_off_timeout` on a
  device that reports a plug type. AOSP seeds `BATTERY_PLUGGED_ANY` (15), and an
  unset value falls back to `BATTERY_PLUGGED_AC` (1) in `PowerManagerService`.
- AOPC reports no plug type. Measured on 2026-10-30 on a ThinkPad:
  `dumpsys power` showed `mPlugType=0`. `updateStayOnLocked()` calls
  `mBatteryManagerInternal.isPowered(mask)`, which is
  `(mPlugType != 0 || just-changed) && (mPlugType & mask) != 0`. With
  `mPlugType=0` the result is false regardless of the mask, so
  `stay_on_while_plugged_in=15` leaves `mStayOn=false`. Only
  `screen_off_timeout` works.
- `aopc_seed.sh` clears `stay_on_while_plugged_in` at every boot for any value
  other than 0. It previously cleared only 7, written by the removed
  `aopc_stay_awake.sh`, so AOSP's 15 survived.
- `adb shell settings get global stay_on_while_plugged_in` must read `0`, and
  `adb shell dumpsys power | grep mStayOn` must read `mStayOn=false`.
- A fullscreen game keeps the display awake while in front. Use the drawer's
  Lock button to reach the lock screen.
- AOPC's default timeout is 15 minutes (900000 ms) for `screen_off_timeout` and
  `sleep_timeout`, written by `aopc_seed.sh` at boot. It was previously 10
  minutes. The script replaces the old 600000 value because it was a default,
  not a user choice; a manually chosen timeout survives.
- The lock screen uses the display timeout and has no independent timeout. The
  SystemUI overlay sets `config_lockScreenDisplayTimeout` to -1 (the "no
  override" sentinel), so keyguard cannot enforce a shorter timeout.
  `locksettings set-timeout` is rejected with "The device does not support lock
  screen".

## The machine freezes and reboots by itself

- It is not a crash. The crash buffer is empty, there are no `FATAL EXCEPTION`
  entries, watchdog kills, or tombstones, and `system_server` and
  `com.android.systemui` are alive. `bootreason` reads `reboot` and pstore has
  no panic: the machine froze and needed a power cycle. Over adb it appears as
  `device offline` or `No route to host`.
- The kernel log ends at:

  ```
  PM: suspend entry (s2idle)
  ```

  with no `suspend exit`. The kernel entered suspend-to-idle and never resumed.
  `dumpsys SurfaceFlinger` still shows `Cursor plane frames: N`; the cursor is
  on a DRM hardware plane and `screencap` never includes it, so a missing cursor
  and a blank screen look the same.
- The cause is auto-suspend. `config_useAutoSuspend` is `true` in AOSP, so when
  the screen turns off, `PowerManagerService` calls
  `setHalAutoSuspendModeLocked(true)` -> `nativeSetAutoSuspend` ->
  `enableAutoSuspend()` -> `ISuspendControlServiceInternal::enableAutosuspend()`,
  and `system_suspend` writes to `/sys/power/state`. The kernel uses "Low-power
  S0 idle used by default for system suspend", so the write enters s2idle.
  Suspend/resume is untested on AOPC hardware ([HALs](14-hals.md)), so it must
  not happen accidentally.
- The AOPC overlay sets `config_useAutoSuspend` to `false` in
  `device/aopc/aopc/overlay/frameworks/base/core/res/res/values/config.xml`. The
  display still turns off on its timer, but the CPU stays awake and adb remains
  available, matching `init.aopc.rc`.
- The screen originally timed out because the lock-screen test in
  `tools/test-aopc-ui.sh` writes `screen_off_timeout=15000`. If AOPC became
  unreachable afterward, 15000 remained in settings and survived boots, turning
  the display off after 15 seconds. `aopc_seed.sh` now repairs any timeout under
  one minute at every boot.
- On a running AOPC, `adb shell settings get system screen_off_timeout` must not
  be a small number, and `adb shell dumpsys power | grep mUseAutoSuspend` must
  read `false` on a fixed image.

## The stock shade is cropped, or clicking outside it does nothing

- The QS date is centred in the QS header at the top of the shade window. If the
  panel starts at the bottom of the status bar, the top of the text is above the
  window content and gets clipped. A full-screen shade has a band inside the
  window, so the date is drawn there.
- Measure with a screenshot and inspect pixel rows:

  ```python
  from PIL import Image
  im = Image.open('/tmp/shade.png').convert('RGB'); px = im.load()
  for y in range(0, 50):
      xs = [x for x in range(1000, 1140) if sum(px[x, y]) / 3 > 110]
      if xs: print(f"y={y:3} x={min(xs)}..{max(xs)}")
  ```

  `dumpsys window windows` shows the window frame (`mAttrs={(0,24)(960x540)}`)
  and the status bar frame (`fillx24`).
- A click outside delivers `ACTION_OUTSIDE` to the window's
  `OnTouchOutsideListener`, not to the scene's touch dispatch, so a handler in
  `SceneContainerViewModel` never sees it. The listener belongs on the shade
  window's root view.
- The tap must still reach the app below. The shade window is `TRANSLUCENT` and
  does not set `FLAG_NOT_TOUCH_MODAL`, keeping the desktop usable underneath.

## The lock screen unlocks on the wrong input

- The lock screen unlocks only with Enter, or with a swipe starting in the
  bottom band of the screen and travelling half the screen.
- The band is 240 dp tall. On a 1920x1080 display at density 160, it starts
  240 px from the bottom at y = 840, and the swipe travels 540 px to the middle.
- `KeyEvent.isConfirmKey` matches SPACE and DPAD_CENTER as well as ENTER. On a
  desktop those are ordinary game keys, and the key mapper can map them, which
  previously unlocked the machine during a game. Keyguard key handling is in
  `KeyguardKeyEventInteractor`.
- Keyguard has no credential on AOPC (`locksettings verify` reports no
  lock-screen support), so it cannot request one and any key reaching it would
  unlock it. Other keys are swallowed.
- A swipe previously unlocked from anywhere because `Swipe.Up` has a null
  `fromSource`, which the scene framework treats as matching anywhere.
- If a PIN or pattern is ever set, keys are not swallowed because a secure
  keyguard needs them for its credential field.
- `adb shell dumpsys window | grep isKeyguardShowing` is authoritative;
  `dumpsys activity` can lag the transition.

## Boot stays at "Tablet is starting..."

- The user is stuck in `RUNNING_LOCKED` with `FallbackHome` on top. The display
  shows the clock and adb works, so it does not look like a crash.
- The zygote abort is a symptom, not the cause:

  ```
  ZygoteProcess: Got error connecting to zygote, retrying. msg= Connection refused
  JNI FatalError called: frameworks/base/core/jni/com_android_internal_os_ZygoteCommandBuffer.cpp:82:
      session socket read failed: Connection reset by peer
  ```

  The zygote PID changes every few seconds (646, 1695, 2470, 3238, 4571, 5341)
  because `system_server` dies, resetting the session socket, and init restarts
  zygote. Read farther up the log for the real cause.
- The cause is the keystore synthetic password:

  ```
  LockSettingsService: Unwrapping synthetic password for unsecured user 0
  SyntheticPasswordCrypto: Failed to decrypt blob
  KeyStoreException: Invalid key blob (internal Keystore code: -33)
  *** FATAL EXCEPTION IN SYSTEM_PROCESS: android.display
  ```

  AOPC has no lock-screen credential, so the framework stores user keys behind a
  synthetic password. The protection blob fails to decrypt.
- Signature: a healthy boot has 0 "read barrier state mismatch" errors and 0
  zygote aborts; the failing boot had 7 and at least 5. The mismatch errors
  appear first and are the cheaper signal.
- Why the blob is torn: keystore key blobs are written by the keymint HAL, and
  the AOPC userdata partition was mounted read-write on another computer while
  AOPC was running. The disk reaches the PC as `/dev/sdX` through a JMS578
  USB-SATA bridge, and two read-write writers tear the file.
- Never mount AOPC's userdata partition on another computer while AOPC runs, and
  never leave the disk attached there while AOPC boots.
- The automatic mount makes this easy to hit. When the disk is attached,
  `udisks2` mounts userdata read-write and `nautilus` holds it open. Measured on
  2026-11-03: the partition was `/dev/sda5` (layout: `sda1` ANDROIDESP, `sda2`
  `/`, `sda3` vendor, `sda4` metadata, `sda5` userdata), mounted at
  `/run/media/lenovo/userdata`, while AOPC was in a crash loop. Before booting
  AOPC, check `findmnt -S /dev/sdX5` and unmount it; run `nautilus -q` first
  because the file manager keeps it busy.
- Repair with `tools/reset-lock-key.sh`, with the partition unmounted (the tool
  refuses otherwise) and AOPC powered off. It sets `sp-handle` and the migration
  flag to 0, deletes the super keys, LSKF-bound keys, FRP keys, and dead
  `synthetic_password_*` protector keys, and moves `spblob/` entries aside.
  Backups go to `/tmp/aopc-lockfix/`. The framework's boot-time migration builds
  a new protector and AOPC boots.
- Move `spblob/` entries one file at a time. `mv "$dir/." "$other/"` refuses to
  move a directory onto itself, the error is swallowed, and the step silently
  does nothing; this has happened twice.
- `tools/port-disk-hotswap.sh` prevents the disk state that causes these
  failures:
  - `attach` finds the disk by partition layout (esp, system, vendor, metadata,
    userdata), refuses while AOPC is answering (removing a disk from a running
    AOPC panics the kernel with `EXT4-fs (device sda5): panic forced after
    error`), and mounts system and userdata under `/run/aopc-hotswap`.
  - `release` unmounts every partition of the disk, including the one udisks2
    mounted, and refuses to finish while anything holds userdata. Run
    `nautilus -q` first.
  - `check` reports whether AOPC is up, whether userdata is mounted on the PC,
    and who holds it.
  - `release` also checks the keystore blobs (`spblob/` state and the keystore
    database) and `ro.hw_timeout_multiplier=16` in `/data/local.prop`, which
    enlarges framework timeouts and slows boot.
- If AOPC has no adb, put the `/data` partition on a USB host and create a
  `disable` file in the offending KernelSU module's directory so KernelSU skips
  it on the next boot (see the root `AGENTS.md`).

## `system_server` dies in the font path and AOPC restarts

The boot stutters: `system_server` takes a SIGSEGV, zygote restarts the
framework, and a few seconds later AOPC is up with `sys.boot_completed=1` and
`system_server`, `zygote64`, and `surfaceflinger` alive. This is not the locked
boot above; it recovers by itself.

The signature is a null font collection on the UI thread:

```
signal 11 (SIGSEGV), code 128 (SI_KERNEL), fault addr 0x0 (read)
#00  libminikin.so  minikin::FontCollection::baseFontFaked(minikin::FontStyle)+36
#01  libhwui.so     android::PaintGlue::getMetricsInternal(long, SkFontMetrics*, bool)+120
```

It has occurred since 2026-12-20 and is caused by an AOPC boot message racing
the framework's font manager. See
[the font crash](52-the-font-crash-in-system-server.md).

## Copying a file to a running AOPC while the disk is elsewhere

A rebuilt file can be tested on a running AOPC without moving the disk. AOPC
is reachable over adb, and its partitions are plain ext4 with no
dm-verity (measured 2026-11-28), so they can be remounted read-write.
`tools/port-hotswap.sh` does this:

```sh
./tools/port-hotswap.sh <local-file> <remote-path> [<local-file> <remote-path> ...]
./tools/port-hotswap.sh --reboot <local-file> <remote-path> ...
```

For each pair, it finds the mount point containing the path (`/` and `/vendor`
are separate partitions), remounts that partition read-write, reads the existing
file's owner, mode, and SELinux context, pushes the new file, renames it over
the old one, restores those attributes, and compares the digest on AOPC with the
pushed digest. It reboots only with `--reboot`.

The rename matters: a process holding the old file mapped keeps the old inode
instead of faulting on a truncated file.

Four traps:

- `ls` prints modes like `-rw-r--r--`, which `chmod` interprets as an option
  and leaves the file at mode 000. Read the numeric mode with `stat -c %a`.
- The SELinux context is not the last column of `ls -laZ`; that is the name.
  The context looks like `u:object_r:...`.
- A bare type is not a context. `chcon same_process_hal_file:s0` writes an
  unresolvable string, making the file unlabeled. Use
  `u:object_r:<type>:s0`; `restorecon` applies the policy's type for the path.
  Because SELinux is permissive, a wrong label does not block access; it only
  appears in the audit with `adb shell dmesg | grep avc`. A mislabelled driver
  left by an earlier swap caused 18 AVC denials per boot until `restorecon`
  cleared the Mesa files.
- A jar does not travel alone. The boot classpath is compiled ahead of time,
  and `framework.jar` has a matching vdex (`boot-framework.vdex`), AOT image
  (`x86_64/boot-framework.art` and `.oat`), and boot image profile
  (`/system/etc/boot-image.prof`), which records the jar checksum. Swapping the
  jar without the profile makes `odrefresh` pass a mismatched profile to
  dex2oat; dex2oat rejects it with
  `Dex checksum mismatch while verifying profile dex location /system/framework/framework.jar`,
  and the boot image is compiled without the profile. Generated
  `android.app.admin.metadata.*Policies` classes then lack static initializers,
  `DevicePolicyManagerService` throws
  `Policy identifier TASK_CONTINUITY_HANDOFF could not be found`, and
  `system_server` restarts every five seconds with no adb. Measured on
  2026-12-19: the profile was from the December 17 build (`1049478891`) while
  the deployed jar computed `2806228726`. Ship the profile with the jar.

This is only for measuring a rebuilt file quickly. A file written this way is
not in `android-pc.img` and does not survive reflashing.

## A property set in the device tree does not reach Android

`getprop` may show a different value than `build.prop` sets, or a value may be
truncated at the first space. Both causes are silent build issues.

### The product partition loads last and wins

Init loads build-time properties in this order (`system/core/init/property_service.cpp`,
`PropertyLoadBootDefaults`):

```
system -> system_ext -> system_dlkm -> vendor -> vendor_dlkm -> odm_dlkm -> odm -> product
```

AOPC has a product partition, so `/product/etc/build.prop` is read after
`/system/build.prop` and its values win. A property in
`PRODUCT_SYSTEM_PROPERTIES` (which writes `/system/build.prop`) can be
overridden by the same property in `/product/etc/build.prop`. Measured:

| Property | `/system/build.prop` | `/product/etc/build.prop` | Actual value |
|---|---|---|---|
| `ro.build.tags` | `release-keys` | `test-keys` | `test-keys` |
| `ro.build.flavor` | `generic_system-userdebug` | `aopc-userdebug` | `aopc-userdebug` |

Init logs:

```
W init: Overriding previous property 'ro.build.tags':'release-keys' with new value 'test-keys'
```

Another `PRODUCT_SYSTEM_PROPERTIES` line is not the fix. `ro.build.tags` is
generated as an optional assignment (`build/soong/scripts/gen_build_prop.py:225`)
but `post_process_props.py` resolves it to a plain assignment in the product
partition, so a second plain assignment is a duplicate sysprop build error.
`ro.build.flavor` and `ro.build.type` are mandatory assignments
(`gen_build_prop.py:220,229`) and cannot be set from the device tree.

### Values with spaces cannot go through `PRODUCT_*_PROPERTIES`

The build turns the variable into property lines with `collapse-pairs`
(`build/make/common/strings.mk:116`) and a `$(foreach)` over the result
(`build/make/core/sysprop.mk:143`). `foreach` splits on whitespace. Measured
with the tree's `collapse-pairs`:

```
PLAIN line: [ro.display.series=Samsung]
PLAIN line: [Galaxy]
PLAIN line: [Tab]
PLAIN line: [S9]
PLAIN line: [Ultra]
```

Property service skips lines without `=` (`property_service.cpp:770`), so the
property is truncated to its first word and four junk lines are written to
`build.prop`. Backslash escaping does not help:

```
ESC line: [ro.display.series=Samsung\]
```

A value with spaces must come from something other than a make variable, such
as a generator that writes the value directly (used for `ro.build.description`)
or a runtime setter.

AOPC fixed two such properties on 2026-12-28. The system partition had
`ro.display.series=Samsung` followed by four junk lines, and the product
partition had `ro.build.description=gts9uwifixx-userdebug` plus four junk lines,
displacing the build's own value.

- `ro.display.series` is set at runtime in `init.aopc.rc`:
  `setprop ro.display.series "Samsung Galaxy Tab S9 Ultra"`. Init's tokenizer
  keeps a quoted token as one value (`system/core/init/tokenizer.cpp:67`). It
  must be set there because `ro.*` is write-once and partition properties load
  before any rc file is parsed (`property_service.cpp:1436` before
  `init.cpp:1220`).
- `ro.build.description` is generated by the build through
  `patches/android/build/soong/0003`: `gen_build_prop.py` composes it from
  `ro.product.name`, the release number, and `ro.build.tags` on one line,
  producing `gts9uwifixx-userdebug 17 CP2A.260605.016 b3f1a92c07 release-keys`.

`tools/precheck.sh` now fails when a `PRODUCT_*_PROPERTIES` value has a space.

## Game artifacts survive `pm clear`

`pm clear` removes an app's data directory but not its external files directory.
Call of Duty's device-profile log lives at:

```
/storage/emulated/0/Android/data/com.activision.callofduty.shooter/cache/Cache/Log/codm_<date>.log
```

It survived several `pm clear` runs. Because the anti-cheat verdict
(`EmulatorType is LeiDianX86`) is read from that file, a stale log can be
reported as the current run's result. `tools/game-launch.sh` and
`tools/codm-prop-exp.py` now remove the app's external `cache` and `files`
directories and the Mesa shader cache, then verify the log directory is empty
before running.

## A push that did nothing looks like a successful install

A module change can be on disk, the install can print normal progress, the
module can load, and the app can run, while the new behavior is absent. Every
later measurement is of the old build.

AOPC runs on WiFi and its address changes, so the tooling keeps candidate
addresses. `tools/adbx.sh` used to keep its own list separately from
`tools/port-device.sh`, and they diverged. When AOPC moved to `192.168.0.5:33445`,
`adbx.sh` still probed `192.168.1.51:33445` and `192.168.0.3:33445`, so the
install pushed to no machine and printed no error, leaving the previous `.so`.

Fixes:

- `tools/adbx.sh` now sources `tools/port-device.sh`, so there is one candidate
  list, and reconnect falls back to the subnet scan.
- `aopc-spoof`'s `install.sh` compares the digest of the pushed `.so` with the
  digest of the build and fails when they differ.

A module that loads is not proof that the newly built module loaded. Compare
digests:

```sh
sha256sum tools/aopc-spoof/dist/zygisk/x86_64.so
adb -s "$ADB_SERIAL" shell 'sha256sum /data/adb/modules/aopc-spoof/zygisk/x86_64.so'
```

A missing log line for a feature that should log one is another sign.

## Writing the kernel path table from its own dump fails

Symptom: `dd: /proc/aopc/policy: write error: Invalid argument`, and the
existing table stays (the refusal is atomic).

A rule with no uid is dumped as `<package> 4294967295 <path>`, and the parser
rejects that uid with EINVAL, so the dump cannot be written back. Write the
table in the daemon's format instead:

```
<package> <uid> <path>      the package's uid was resolved
<package> <path>            no uid yet; matched by name alone
```

Write it in one operation:
`dd if=<file> of=/proc/aopc/policy bs=1048576`. Measured on 2026-12-19.

## Known gaps

- `rtl_nic/rtl8168h-2.fw` was missing, so r8169 wired networking had no EEE,
  ASPM, or green ethernet. It is now pinned and in `CONFIG_EXTRA_FIRMWARE`
  ([kernel](03-kernel.md)); the kernel and image have not been rebuilt since, so
  the running image still lacks it.
- `init_dev_config` exited 127 on every boot since 2026-10-26 with
  `cannot execv('/vendor/bin/aopc_noop.sh') ... No such file or directory`. The
  file existed (mode 0755, correct label, valid interpreter) and the same
  service run by hand after boot exited 0. The missing piece was the linker:
  `/system/bin/sh` is dynamically linked to `/system/bin/linker64`, which on
  AOPC is a symlink into the runtime APEX
  (`/apex/com.android.runtime/bin/linker64`), and the APEX mounts in
  `post-fs-data`, after `early-init`. Upstream requires that path to point to a
  binary built with bootstrap bionic because the bootstrap linker is in the
  ramdisk. Fixed by moving the exec to `on post-fs-data`
  (`patches/android/system/core`); the image has not been rebuilt since.
- `PACKAGE_USAGE_STATS` and `WRITE_SETTINGS` each need a manual grant in
  Settings; they are special-access permissions that defaults files cannot grant.
- KernelSU root grants persist per install; wiping userdata requires granting
  them again.
- `doc/README.md` and the root `README.md` can lag the scripts. The scripts take
  precedence.
