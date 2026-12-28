# 13 — Troubleshooting

## "Is it hung?"

- Quiet GRUB entry has no `console=` — a healthy boot looks dead until the
  launcher. Use the verbose entry or check `sys.boot_completed` over adb.
- First thing after picking a GRUB entry is the `Starting Android x86_64 ...`
  echo, then kernel messages. No script runs in between.
- `console:/ $` on the physical display is the userdebug console shell, not
  a crash.
- **The verbose entry ("AOPC x86 (Verbose Mode)") is the one that looks
  hung, and it is the one that is least likely to be hung.** It runs
  `loglevel=7` with `earlycon=efifb`: every printk is written straight into
  the EFI framebuffer, and a scroll moves the whole buffer through uncached
  MMIO — about 35 ms a line on a 1920x1200 panel and roughly **two seconds a
  line** on a 2560x1600 one. The port boots **permissive**, so SELinux emits
  thousands of `avc: denied` lines, and at loglevel=7 they all reach the
  console. A few hundred of them is minutes; thousands is hours of a machine
  that is only painting. It reads as "stuck at the GRUB screen", and it was
  reported that way — as a boot that never got past GRUB — when it was
  painting all along. That is why the verbose entry is **not** the default
  any more (`set default=0`, the quiet entry; `GRUB_TIMEOUT=20` to pick
  another).
- The evidence that a boot *panicked* is not on the screen: it is in
  `/sys/fs/pstore` (the EFI backend keeps every panic, and adb can read it
  back — `adb shell 'cat /sys/fs/pstore/*'`). A boot that only painted leaves
  **no** record there, because it never panicked. "No pstore record" is
  therefore evidence *against* a hang and *for* the painting explanation.
- When a boot really is dead, the cheap capture is `androidboot.aopc_logs=1`
  (the kernel ring buffer lands in `/data/vendor/pc/kmsg.txt` once Android is
  up) — no console painting, no two seconds a line.

## Build failures, by signature

- `Prebuilt apk found in PRODUCT_COPY_FILES ... use BUILD_PREBUILT instead`
  (kati): APKs cannot ride copy rules — use `android_app_import` (system
  package) or `prebuilt_etc` (opaque data, e.g. vendor preload).
- `Check presigned apk` / `check_prebuilt_presigned_apk.py`: presigned needs
  stored+page-aligned JNI (`preprocessed: true`); `preprocessed: false` is a
  hard error for targetSdk≥30.
- `check-selinux-treble-labeling ... Vendor's file_contexts must not label
  files in platform partitions`: vendor policy labels `/vendor` (+`/odm`)
  only — move the file or the label (`sepolicy/private/file_contexts` is the
  platform side; it already documents the `/system/bin` precedent).
- `Failed to scan ... No APK Signature Scheme v2 signature` (runtime PM):
  v1-only system APKs are rejected. No workaround — change the install form.
- `out/.lock` timeout in 10 s: orphaned Soong/ninja from a killed build.
  Clear strays, never leave two builds running.

## The display never goes to sleep

- `stay_on_while_plugged_in` is a bitmask that is tested against the plug type,
  so **any** non-zero value keeps the display on whatever `screen_off_timeout`
  says — *on a device that reports a plug type*. AOSP seeds
  `BATTERY_PLUGGED_ANY` (15) into the settings database, and an unset value
  falls back to `BATTERY_PLUGGED_AC` (1) inside `PowerManagerService` — so
  "not set" is not the same as "off".
- **This target reports no plug type at all**, so that route does not work
  here. Measured 2026-10-30 on the ThinkPad: `dumpsys power` reads
  `mPlugType=0`, and `updateStayOnLocked()` asks
  `mBatteryManagerInternal.isPowered(mask)`, which is
  `(mPlugType != 0 || just-changed) && (mPlugType & mask) != 0`. With
  `mPlugType=0` the answer is false whatever the mask says — so
  `stay_on_while_plugged_in=15` leaves `mStayOn=false` and the display still
  blanks. The only lever that works on this port is `screen_off_timeout`.
- `aopc_seed.sh` clears `stay_on_while_plugged_in` at every boot, and it has to
  clear it for **any** value other than 0. It used to clear only the 7 that the
  long-dead `aopc_stay_awake.sh` wrote, so the 15 that AOSP seeds survived it.
- `adb shell settings get global stay_on_while_plugged_in` must read `0`, and
  `adb shell dumpsys power | grep mStayOn` must read `mStayOn=false`.
- A running fullscreen game holds the display awake on its own, so the
  timeout never fires while a game is in front. The drawer's own **Lock**
  button is the way to reach the lock screen there.
- **The port's own default is 15 minutes** — 900000 ms — for the display
  (`screen_off_timeout`) and for the sleep timer (`sleep_timeout`), and
  `aopc_seed.sh` writes it at every boot. It was 10 minutes before, and the
  seed script now repairs the old 600000 too: that value is a default the
  script wrote, not a choice anyone made in Settings, and it is replaced with
  the new one. A timeout the user picked by hand survives.
- **The lock screen follows the display timeout** and has no timeout of its own:
  the port's SystemUI overlay takes the stock
  `config_lockScreenDisplayTimeout` (10000) to **-1**, the "no override"
  sentinel, so the keyguard cannot put a shorter timer on the screen than the
  one the user chose. `locksettings set-timeout` refuses on this device ("The
  device does not support lock screen"), and there is nothing to set.

## The machine freezes and reboots by itself

- **It is not a crash.** The crash buffer is empty, there are no
  `FATAL EXCEPTION`s, no watchdog kill and no tombstone, and `system_server`
  and `com.android.systemui` are still alive. `bootreason` reads plain
  `reboot` and pstore has no panic: the box was **frozen**, and only a
  power-cycle could get it back. Over adb it shows up as `device offline`
  or `No route to host`, not as a disconnect.
- The signature in the kernel log is the last line, with nothing after it:

      PM: suspend entry (s2idle)

  and **no** `suspend exit`. The kernel entered suspend-to-idle and never came
  back. `dumpsys SurfaceFlinger` still shows `Cursor plane frames: N`, the
  cursor is on the DRM hardware plane, and a `screencap` never contains it —
  so "the cursor is gone" and "the screen is blank" look identical from here.
- The cause is auto-suspend. `config_useAutoSuspend` is AOSP `true`, so the
  moment the screen goes off `PowerManagerService` calls
  `setHalAutoSuspendModeLocked(true)` → `nativeSetAutoSuspend` →
  `enableAutoSuspend()` → `ISuspendControlServiceInternal::enableAutosuspend()`,
  and the `system_suspend` service writes to `/sys/power/state`. The kernel is
  built with *"Low-power S0 idle used by default for system suspend"*, so that
  write is an s2idle. Suspend/resume on real hardware is untested on this port
  (`docs/14-hals.md`), so it must not be entered by accident.
- The port overlay now sets `config_useAutoSuspend` to **false**
  (`device/aopc/aopc/overlay/frameworks/base/core/res/res/values/config.xml`).
  The display still blanks on its own timer; the CPU stays awake and adb keeps
  working, which is what `init.aopc.rc` promises.
- **What let the screen time out in the first place:** the lock-screen test in
  `tools/test-aopc-ui.sh` writes `screen_off_timeout=15000` to force the
  display off. When the device could not be reached afterwards to put the value
  back, 15000 stayed in the settings database and survived every boot. A
  15-second display timeout that blanks the panel while you are still reading
  is the visible half of the bug; the suspend is the fatal half.
  `aopc_seed.sh` now repairs any timeout under a minute at every boot.
- To check a live device: `adb shell settings get system screen_off_timeout`
  must not be a small number, and `adb shell dumpsys power | grep mUseAutoSuspend`
  must read `false` on a fixed image.

## The stock shade panel is cropped at the top, or a click outside it does nothing

- **The QS date is cut off.** The date is centred in the QS header, which sits at
  the very top of the shade window, so the top of the text is *above* the
  window's content and the window clips it. A full-screen shade has the band
  inside the window, so the date is drawn there; a panel that starts at the
  status bar's bottom edge does not.
- Measure it rather than guess: take a screencap and look at the rows. A cropped
  date renders in the first few rows of the window and nothing above it:

      python3 - <<'EOF'
      from PIL import Image
      im = Image.open('/tmp/shade.png').convert('RGB'); px = im.load()
      for y in range(0, 50):
          xs = [x for x in range(1000, 1140) if sum(px[x, y]) / 3 > 110]
          if xs: print(f"y={y:3} x={min(xs)}..{max(xs)}")
      EOF

  `dumpsys window windows` gives the window's frame (`mAttrs={(0,24)(960x540)}`)
  and the status bar's (`fillx24`), so the two can be compared directly.
- **A click outside the panel does nothing.** `ACTION_OUTSIDE` is delivered to
  the window's `OnTouchOutsideListener` and does **not** enter the scene's touch
  dispatch, so a handler placed in `SceneContainerViewModel` never sees it.
  The listener belongs on the shade window's root view.
- The tap still has to reach the app under the panel: the shade window is
  `TRANSLUCENT` and does not set `FLAG_NOT_TOUCH_MODAL`. That is the point of a
  panel — the desktop stays usable underneath it.

## The lock screen unlocks on the wrong input

- The lock screen is unlocked by **Enter**, or by a swipe that **starts in the
  band at the bottom of the screen** and travels half the screen. Nothing
  else does.
- The band is 240 dp tall, so on a 1920x1080 display at density 160 it starts
  240 px up from the bottom, at y = 840. The swipe has to travel 540 px, so it
  ends at the middle of the display.
- `KeyEvent.isConfirmKey` matches SPACE and DPAD_CENTER as well as ENTER, and
  on a desktop those are ordinary game keys — the key mapper can map either
  of them, and the machine used to unlock in the middle of a game. The
  keyguard's own key handling is in `KeyguardKeyEventInteractor`.
- The keyguard has **no credential** on this port (`locksettings verify` says
  the device does not support a lock screen), so it has nothing to ask for
  and every key that reaches it would unlock it. That is why the other keys
  are swallowed rather than merely "not confirm".
- A swipe used to unlock from anywhere: `Swipe.Up` has a null `fromSource`,
  which the scene framework reads as "matches a swipe from anywhere", and the
  scene container's detector accepts every drag.
- If a PIN or a pattern is ever set, the keys are **not** swallowed — a
  secure keyguard still needs them to fill its credential field.
- `adb shell dumpsys window | grep isKeyguardShowing` is the authority for
  "the keyguard is up"; `dumpsys activity`'s copy of it lags the transition.

## The port boots into "Tablet is starting..." and never leaves

- **The user is stuck in `RUNNING_LOCKED`** and `FallbackHome` holds the
  screen. The port looks alive — the display shows the clock — and adb comes
  up, so it does not read as a crash.
- **The zygote abort is a symptom, not the fault.** The boot log reads

      ZygoteProcess: Got error connecting to zygote, retrying. msg= Connection refused
      JNI FatalError called: frameworks/base/core/jni/com_android_internal_os_ZygoteCommandBuffer.cpp:82:
          session socket read failed: Connection reset by peer

  and the zygote's pid changes every few seconds (646 → 1695 → 2470 → 3238 →
  4571 → 5341). That is `system_server` dying under it: the zygote's session
  socket resets, the zygote aborts, init restarts it. Read further up the
  same log.
- **The real cause is the keystore's synthetic password**:

      LockSettingsService: Unwrapping synthetic password for unsecured user 0
      SyntheticPasswordCrypto: Failed to decrypt blob
      KeyStoreException: Invalid key blob (internal Keystore code: -33)
      *** FATAL EXCEPTION IN SYSTEM_PROCESS: android.display

  the port has no lockscreen credential, so the framework stores the user's
  keys behind a synthetic password, and the SP protector's blob is the file
  that fails to decrypt.
- **The signature to look for:** a healthy boot has **0** "read barrier state
  mismatch" errors and **0** zygote aborts; the failing boot had 7 and 5+.
  The mismatch errors come first and are the cheaper signal.
- **Why the blob is torn.** The keystore's key *blobs* are written by the
  keymint HAL, not by the daemon, so the daemon cannot repair them. The port's
  **userdata partition was mounted read-write on the build host while the
  port was running** (it reaches this host as a real `/dev/sdX` over a
  JMS578 USB-SATA bridge), and two read-write writers on the same file tear
  it.
- **The rule, which keeps biting:** never mount the port's userdata
  partition on the build host while the port is running, and never leave the
  disk attached to the host while the port boots.
- **The host does it for you, so the rule is about the *disk*, not about a
  command.** The port's disk reaches this host as a real `/dev/sdX` over a
  JMS578 USB-SATA bridge, and when it is attached here the desktop mounts the
  **userdata** partition read-write by itself — `udisks2` mounts it and
  `nautilus` holds it open. Nothing is typed and nothing looks wrong, and the
  port is booting the same partition at the same time. Measured on 2026-11-03:
  the partition was `/dev/sda5` (the stick's layout is `sda1` ANDROIDESP,
  `sda2` `/`, `sda3` vendor, `sda4` metadata, `sda5` userdata), mounted at
  `/run/media/lenovo/userdata`, and the port was in its crash loop while it
  was mounted. Before the port boots, check `findmnt -S /dev/sdX5` and unmount
  it — `nautilus -q` first, because the file manager holds the mount open and
  `umount` answers *"target is busy"*.
- **The repair** is `tools/reset-lock-key.sh`, run with the partition
  **unmounted** (the tool refuses to run while it is mounted) and the port
  powered off: `sp-handle` → 0, the migration flag → 0, the super keys /
  LSKF-bound keys / FRP keys / dead `synthetic_password_*` protector key
  deleted, the `spblob/` entries moved aside. Backups land in
  `/tmp/aopc-lockfix/`. The framework's own boot-time migration then builds a
  fresh protector and the port comes up.
- **The repair's own trap:** moving the `spblob/` entries aside has to be
  done **one file at a time**. `mv "$dir/." "$other/"` refuses to move a
  directory onto itself, the error is swallowed, and the step silently does
  nothing — it has done that twice.
- **The rule is now a script: `tools/port-disk-hotswap.sh`.** The failures
  above are all one failure — the disk is on the host while the port wants
  it — and the script makes that state impossible to reach by accident:
  - `attach` finds the disk by its partition layout (esp, system, vendor,
    metadata, userdata), refuses while the port is answering (pulling the
    disk out of a running port panics the kernel: *"EXT4-fs (device sda5):
    panic forced after error"*), and mounts the system and userdata
    partitions under `/run/aopc-hotswap`.
  - `release` unmounts **every** partition of the disk — including the one
    `udisks2` mounted on its own, which is why `nautilus -q` comes first —
    and refuses to finish while anything still holds the userdata
    partition. That is the whole point: the port must not boot while it is
    mounted here.
  - `check` is the go/no-go verdict and changes nothing: is the port up, is
    the userdata partition mounted here, who holds it.
  - `release` also looks at the two things that wedge a boot on their own:
    the keystore's blobs (the `spblob/` state and the keystore database) and
    `ro.hw_timeout_multiplier=16` in `/data/local.prop`, which multiplies
    every framework timeout and makes the boot itself crawl.
- If the port is wedged with no adb at all, the way back is the `/data`
  partition on a USB host: a `disable` file inside the offending module's
  directory makes KernelSU skip it at the next boot (see
  the root `AGENTS.md`).

## `system_server` dies at boot, in the font path, and the port comes back

**Symptom:** the boot **stutters**. `system_server` takes a SIGSEGV, the
zygote restarts the framework, and a few seconds later the port is up:
`sys.boot_completed` reads `1` and `system_server`, `zygote64` and
`surfaceflinger` are alive. **This is not the wedge below** — the port comes
back by itself.

**The signature** is a null font collection, on the UI thread:

    signal 11 (SIGSEGV), code 128 (SI_KERNEL), fault addr 0x0 (read)
    #00  libminikin.so  minikin::FontCollection::baseFontFaked(minikin::FontStyle)+36
    #01  libhwui.so     android::PaintGlue::getMetricsInternal(long, SkFontMetrics*, bool)+120

It has been happening since **2026-12-20** and it is the port's own boot
message that races the framework's font manager. The page is
[52-the-font-crash-in-system-server](52-the-font-crash-in-system-server.md).

## A file has to reach the running port, and the disk is on the other PC

**Symptom:** a rebuild produced a file, and the port has to run it — but the
port's disk is a separate physical PC, and moving it means an afternoon of
hardware.

**The files do not have to travel with the disk.** The port is reachable over
adb, and its partitions are plain ext4 with **no dm-verity** (measured
2026-11-28), so a partition can be remounted read-write and the file written
into it. `tools/port-hotswap.sh` does that:

```sh
./tools/port-hotswap.sh <local-file> <device-path> [<local-file> <device-path> ...]
./tools/port-hotswap.sh --reboot <local-file> <device-path> ...
```

Per pair it finds the mount point the path lives on (the port's `/` is one
partition and `/vendor` is another), remounts **that** one read-write, reads
the owner, the mode and the SELinux context of the file that is there now,
pushes the new file and renames it over the old one, restores the three, and
**compares the digest on the device with the digest of what was pushed**. It
does not reboot unless `--reboot` is given.

**The rename is the point.** The new file is written beside the old one and
renamed over it, so a process that has the old file mapped keeps the old
inode instead of faulting on a file that was truncated in place.

**Four traps. The first two were hit on 2026-11-28, the third on
2026-12-13, the fourth on 2026-12-19.**

- **The mode is not what `ls` prints.** `ls` prints `-rw-r--r--`, and handing
  THAT to `chmod` makes chmod read the leading dash as an option — which
  leaves the file at **mode 000**. A file at mode 000 that the framework has
  to read is a broken device, and the failure looks like something else
  entirely. The mode comes from `stat -c %a`, which is the number chmod wants.
- **The SELinux context is not the last column of `ls -laZ`.** The last column
  is the *name*. The context is the field that looks like one (`u:object_r:…`),
  and it is compared with the one the file had — a vendor library with the
  wrong context is one the framework refuses to load.
- **A bare type is not a context.** `chcon same_process_hal_file:s0` writes
  a string the policy cannot resolve: the file is **unlabeled** to it, and
  every access to it is denied. The full form is `u:object_r:<type>:s0`, and
  the type the *policy* wants for a path is what `restorecon` gives
  (`vendor_file_contexts` answers it). The port runs SELinux
  **permissive** (`androidboot.selinux=permissive` on every GRUB entry), so
  a wrong label does not stop anything — it is only visible in the audit, and
  the audit is the only place it shows up:

      adb shell dmesg | grep avc

  The port's own `tools/port-hotswap.sh` does it the right way (restorecon
  first, then the old context if the policy disagrees, then the digest) — a
  hand-rolled swap that writes the label itself has to do the same, and the
  label the file *had* can itself be wrong: a mislabelled driver left behind
  by an earlier swap cost 18 avc denials per boot, invisible in permissive
  mode, until `restorecon` over the Mesa files cleared them.
- **A jar does not travel alone.** The boot classpath is compiled ahead of
  time, and the build ships three things that belong to `framework.jar`: the
  jar, its vdex (`boot-framework.vdex`) and its AOT image
  (`x86_64/boot-framework.art`/ `.oat`) -- **and the boot image profile**
  (`/system/etc/boot-image.prof`), which records the jar's checksum. Swap
  the jar and leave the profile, and the profile's checksum no longer matches:
  at boot `odrefresh` hands it to dex2oat, dex2oat rejects it ("Dex checksum
  mismatch while verifying profile dex location /system/framework/framework.jar"),
  and the boot image is compiled **without** the profile. The profile is what
  puts the generated `android.app.admin.metadata.*Policies` classes into the
  image, so their static initializers never run, and
  `DevicePolicyManagerService` throws `Policy identifier
  TASK_CONTINUITY_HANDOFF could not be found` -- system_server restarts every
  five seconds and the port sits at the boot animation with no adb and no way
  in. Measured on 2026-12-19: the port's profile was the December 17 build
  (`1049478891`) while the deployed jar computed `2806228726`, and the
  build's own profile recorded `2806228726`. The profile travels with the
  jar, or the port is a boot animation.

**What it is not:** a way to change a file the build owns without rebuilding.
The port's partition is not the image; a file written here is not in
`android-pc.img` and does not survive the next flash. It is a way to **measure**
a rebuilt file in seconds instead of moving a disk to find out whether the
build produced the right bytes.

## A property set in the device tree does not reach the device

**Symptom:** `getprop` shows a value the device tree clearly sets, and the
value is not the one in `build.prop`. Or the value is *truncated* at the
first space.

**Both causes are in the build, and both are silent.**

### The product partition is loaded last, and it wins

`init` loads the build-time properties in this order
(`system/core/init/property_service.cpp`, `PropertyLoadBootDefaults`):

```
system -> system_ext -> system_dlkm -> vendor -> vendor_dlkm -> odm_dlkm -> odm -> product
```

"Order matters here. The more the partition is specific to a product, the
higher its precedence is." The port has a **product partition**, so
`/product/etc/build.prop` is read **after** `/system/build.prop` and its
values win.

So a property set in `PRODUCT_SYSTEM_PROPERTIES` (which lands in
`/system/build.prop`) is **overridden** by the same property in
`/product/etc/build.prop`, which the build writes from the product's own
build configuration. Measured on the port:

| property | `/system/build.prop` says | `/product/etc/build.prop` says | the device reports |
|---|---|---|---|
| `ro.build.tags` | `release-keys` | `test-keys` | **`test-keys`** |
| `ro.build.flavor` | `generic_system-userdebug` | `aopc-userdebug` | **`aopc-userdebug`** |

`init` says so in the boot log:

```
W init: Overriding previous property 'ro.build.tags':'release-keys' with new value 'test-keys'
```

**The fix is not another `PRODUCT_SYSTEM_PROPERTIES` line.** `ro.build.tags`
is written by the build as an *optional* assignment
(`build/soong/scripts/gen_build_prop.py:225`) but `post_process_props.py`
resolves it to a plain one in the product partition, so a second plain
assignment would be a duplicate sysprop assignment — the same hard build
error `ro.build.type` causes. `ro.build.flavor` and `ro.build.type` are
written as **mandatory** assignments (`gen_build_prop.py:220,229`) and cannot
be set from a device tree at all.

### A value with a space cannot go through `PRODUCT_*_PROPERTIES` at all

The build turns a make variable into property lines with
`collapse-pairs` (`build/make/common/strings.mk:116`) and then a
`$(foreach)` over the result (`build/make/core/sysprop.mk:143`). The
`foreach` splits on **whitespace**, so a value with a space is split too.

Measured with the tree's own `collapse-pairs`, in a `make` run:

```
PLAIN line: [ro.display.series=Samsung]
PLAIN line: [Galaxy]
PLAIN line: [Tab]
PLAIN line: [S9]
PLAIN line: [Ultra]
```

which is exactly what the port's `/system/build.prop` contains. The property
service skips the lines without an `=` (`property_service.cpp:770`,
`if (!value) continue;`), so nothing breaks — but the property is
**silently truncated to its first word**, and the build has written four junk
lines into `build.prop`.

**Escaping the spaces does not help.** `ro.display.series=Samsung\ Galaxy\`
still splits, with the backslash left on the word:

```
ESC line: [ro.display.series=Samsung\]
```

**A property with a space has to be written by something that is not a make
variable** — the build's own generators write such values directly (that is
how `ro.build.description` has spaces). For a device-tree property, the
options are a value without spaces or a runtime setter.

**What the port does about it (2026-12-28).** Two of the port's own properties
were of this kind, and both were broken in the shipped image of 2026-12-28.
The system partition carried

```
ro.display.series=Samsung
Galaxy
Tab
S9
Ultra
```

and the product partition carried `ro.build.description=gts9uwifixx-userdebug`
plus four junk lines — which also displaced the build's own one-line value, so
the product partition (the one init reads last) reported the truncated one.

* `ro.display.series` is set at runtime now. `init.aopc.rc` sets it in
  `on early-init` with a quoted token —
  `setprop ro.display.series "Samsung Galaxy Tab S9 Ultra"` — and init's
  tokenizer keeps a quoted token as one value
  (`system/core/init/tokenizer.cpp:67`). It has to be there and not in
  build.prop: a `ro.*` property is write-once, and the partition properties
  are loaded before any rc file is parsed
  (`property_service.cpp:1436`, before `init.cpp:1220`), so a value in
  build.prop would be the only value that could ever exist.
* `ro.build.description` is written by the build's own generator now
  (`patches/android/build/soong/0003`): `gen_build_prop.py` composes it from
  `ro.product.name`, the release number and `ro.build.tags` — values that
  carry no space — and writes it on one line, so the device reports
  `gts9uwifixx-userdebug 17 CP2A.260605.016 b3f1a92c07 release-keys`, the
  string the identity table carries.

`tools/precheck.sh` fails the build now when a `PRODUCT_*_PROPERTIES` value
carries a space, so this cannot come back unnoticed.

## The game's own artefacts survive `pm clear`

**Symptom:** a run reads a verdict out of a log file that a previous run
wrote, and two runs disagree about the verdict for a reason that has
nothing to do with the run.

`pm clear` removes the app's **data** directory but **not** its **external**
files directory on this port. Call of Duty's device-profile log lives there:

```
/storage/emulated/0/Android/data/com.activision.callofduty.shooter/cache/Cache/Log/codm_<date>.log
```

and it survived several `pm clear`s. Since the verdict
(`EmulatorType is LeiDianX86`) is read out of **exactly that file**, a stale
log is read as this run's answer.

`tools/game-launch.sh` and `tools/codm-prop-exp.py` now remove the app's
external `cache` and `files` directories and the Mesa shader cache, and then
**prove** the log directory is empty before the run instead of assuming it.

## An install that pushed nothing looks exactly like an install that worked

**Symptom:** a change to a Zygisk module is on disk, the install prints its
usual progress, the module loads, the app runs — and the new behaviour is
simply **absent**. Every measurement taken afterwards is of the *old* build.

**Cause:** the port is on wifi and its address moves, so the tooling keeps a
list of candidate addresses. `tools/adbx.sh` used to keep its **own** list,
separately from `tools/port-device.sh`, and the two went out of step: the
port had moved to `192.168.0.5:33445` while `adbx.sh` still probed
`192.168.1.51:33445` and `192.168.0.3:33445`. The install therefore pushed
to **no device at all**, printed no error, and the device kept the previous
`.so`.

**Fixed, twice over:**

* `tools/adbx.sh` now **sources `tools/port-device.sh`** — one candidate
  list, in one place — and its reconnect falls back to the subnet scan the
  rest of the tooling uses.
* `tools/aopc-spoof/install.sh` compares the **digest** of the `.so` it just
  pushed with the digest of the build it just made, and **dies** when they
  differ. A push that did not land is a failed install.

**The rule:** a module that loads is not proof that the module you built is
the one that loaded. Compare the digests:

```sh
sha256sum tools/aopc-spoof/dist/zygisk/x86_64.so
adb -s "$ADB_SERIAL" shell 'sha256sum /data/adb/modules/aopc-spoof/zygisk/x86_64.so'
```

The tell in the module's own log is the same thing from the other side: a
feature that should have logged a line logged nothing.

## The kernel's path table cannot be written back from its own dump

**Symptom:** `dd: /proc/aopc/policy: write error: Invalid argument`, and the
table the port had stays (the refusal is atomic).

**Why:** a rule that carries **no uid** is dumped as `<package> 4294967295 <path>`,
and the parser refuses that uid with EINVAL -- so the dump cannot be written back.

**Fix:** write the table in the daemon's own format -- the uid is there when the
publisher resolved it, and the field is absent when it did not:

```
<package> <uid> <path>      the package's uid was resolved
<package> <path>            the package has no uid yet: matched by name alone
```

One write, as always: `dd if=<file> of=/proc/aopc/policy bs=1048576`.
Measured on the port, 2026-12-19.

## Known gaps

- `rtl_nic/rtl8168h-2.fw` was missing → r8169 wired came up without EEE,
  ASPM or green ethernet. **Pinned and in `CONFIG_EXTRA_FIRMWARE` now**
  (`docs/03-kernel.md`); the kernel and the image have not been rebuilt
  since, so the running image still lacks it.
- `init_dev_config` exited 127 on every boot since 2026-10-26:
  `cannot execv('/vendor/bin/aopc_noop.sh') ... No such file or directory`.
  **The file was there** — 0755, labelled, with a valid interpreter — and the
  same service run by hand after boot exited 0. It is a missing *linker*:
  `/system/bin/sh` is dynamically linked and its `PT_INTERP` is
  `/system/bin/linker64`, which on this device is a symlink into the runtime
  APEX (`/apex/com.android.runtime/bin/linker64`), and the APEX is mounted in
  `on post-fs-data` — long after `early-init`. Upstream's contract is that
  this path "must point to a binary built with bootstrap bionic", because the
  bootstrap linker is in the ramdisk. **Fixed** by moving the exec to
  `on post-fs-data` (`patches/android/system/core`); the image has not been
  rebuilt since.
- `PACKAGE_USAGE_STATS` / `WRITE_SETTINGS` need a manual Settings grant each
  (special-access, ungrantable by defaults files).
- KSU root grants persist per install; a userdata wipe needs re-taps.
- `doc/README.md` + root `README.md` are stale (kernel 7.2-rc6, "one patch",
  "enforcing" SELinux). Scripts win; fix docs on contact.
