## The machine looks stuck at the GRUB screen

**What you see:** the screen sits on the boot menu, or on a black screen, for minutes. The port may be fine.

**Why:** the quiet boot entry prints nothing to the display, so a healthy boot looks dead until the launcher appears. The *verbose* entry is the one that looks hung and the one least likely to be hung: it writes every kernel message straight into the framebuffer, and because the port boots with SELinux permissive, thousands of `avc: denied` lines reach the screen. On a 2560x1600 panel that is roughly two seconds per line. A few hundred lines is minutes; thousands is hours of a machine that is only painting.

**What to do:** wait, and if you must see what is happening, pick the verbose entry deliberately. The first thing on screen after choosing an entry is `Starting Android x86_64 ...`, then kernel messages. A `console:/ $` prompt on the physical display is the userdebug console shell, not a crash.

> A boot that really panicked leaves a record in `/sys/fs/pstore`. No record there is evidence *against* a hang. Read it with `adb shell 'cat /sys/fs/pstore/*'`, or from the terminal with `su 0 sh -c 'ls -l /sys/fs/pstore/'` and `su 0 sh -c 'cat /sys/fs/pstore/*'`.

## The display never goes to sleep

**What you see:** the screen stays on.

**Why:** this machine reports no charger or power source at all, so the "keep the screen on when plugged in" setting has no effect here. The only control that works is the screen timeout.

**What to do:** the port's own default is 15 minutes, for both the display and the sleep timer, and it is rewritten at every boot. A timeout you set by hand in Settings survives; a leftover value under a minute is repaired back to 15 minutes at every boot. The lock screen follows the display timeout and has no timeout of its own — the system sets the stock lock-screen timeout to the "no override" value so it cannot impose a shorter one. There is no separate lock-screen timeout to set.

One thing to know: a game running fullscreen in the foreground holds the display awake by itself, so the timeout never fires while it is in front. Use the drawer's own **Lock** button to reach the lock screen in that case.

## The machine freezes and reboots by itself

**What you see:** the picture goes blank and the machine stops answering. Over the network the port shows as `device offline` or `No route to host`. Only a power-cycle brings it back.

**Why:** it is not a crash. There is no crash record, no watchdog kill, no tombstone, and `bootreason` reads plain `reboot`. The kernel log ends with `PM: suspend entry (s2idle)` and no `suspend exit`: the machine entered suspend-to-idle and never came back. The trigger is usually the screen timing out, because AOSP turns on auto-suspend the moment the screen goes off, and suspend on this hardware was never tested.

**What to do:** the port's own overlay now turns auto-suspend off, so on a current image the display still blanks on its timer while the machine stays awake and adb keeps working. If you hit this, check that the image is current, and check the screen timeout is not a small leftover number.

## The lock screen unlocks on the wrong input

**What you see:** a keypress you meant for the game unlocks the lock screen instead.

**Why:** the lock screen is unlocked by Enter, or by a swipe that starts in the band at the very bottom of the screen and travels half the display. The band is 240 dp tall. The key handler also treats Space and the D-pad centre as confirm keys, and on a desktop those are ordinary game keys — so a game could unlock the screen mid-play.

**What to do:** on a current image the other keys are swallowed rather than treated as a confirmation, and a swipe from anywhere no longer unlocks. Note that the lock screen has no credential on this port — the system reports that it does not support a lock screen — so it has nothing to ask for. If you ever set a PIN or a pattern, the keys are no longer swallowed, because a secure lock screen needs them to fill the credential field.

## The port boots into "Tablet is starting..." and never leaves

**What you see:** the clock shows, the device answers on adb, and the screen never gets past the "Tablet is starting..." splash.

**Why:** the keystore's synthetic password cannot be decrypted — the log says `Invalid key blob (internal Keystore code: -33)` and a fatal exception in the system process. The user is stuck in `RUNNING_LOCKED` with the fallback home screen in front, which reads as alive rather than as a crash. The repeated zygote abort in the log is a consequence of the system process dying underneath it, not the cause.

**What to do:** this is almost always damage from the port's own disk being open on another machine at the same time. The keystore's key blobs are written by the keymint HAL, so a second writer on the same partition tears them and no repair can run while the system is up. Keep the disk detached from the build machine before the port boots, and never leave the userdata partition mounted there while the port is running.

The fix is done with the port powered off and the disk unattached, by `tools/reset-lock-key.sh` — it refuses to run while the partition is mounted. `tools/port-disk-hotswap.sh` exists to make the mistake impossible: `attach` refuses while the port is answering, `release` unmounts every partition of the disk including the one the desktop mounted by itself, and `check` is a read-only go/no-go verdict.

The early tell is a count: a healthy boot has zero "read barrier state mismatch" errors and zero zygote aborts. The failing boot had 7 and 5 or more.

## The port goes back to the start message again and again

**What you see:** the machine reaches the desktop, and then it is back at "Tablet is
starting…", and then the desktop again, several times a minute.

**Why:** the system's own process is dying and being started again. The log shows
the same fatal error repeated, once every few seconds, and the cause is in the line
above it. Two different things produce this shape:

- a component of the system that is missing or of the wrong version, which the
  framework refuses to load;
- **a file of the system that was replaced while the system was running.** A file
  the running system has open in memory must not be rewritten underneath it — the
  running copy can end up reading a half-written file, and the error that follows
  takes the system's own process down with it.

**What to do:** read the log, and do not swap anything into a running port. The
count is the tell:

```
su 0 sh -c 'grep -c "FATAL EXCEPTION IN SYSTEM PROCESS" /data/local/tmp/bootlog.txt'
su 0 sh -c 'grep -B 5 "FATAL EXCEPTION IN SYSTEM PROCESS" /data/local/tmp/bootlog.txt | head -40'
```

The fix for the second kind is the opposite of what it looks like: **apply the
change with the port down**, write the file to a temporary name and move it into
place, and boot the port afterwards. A file that the running system has mapped is
never rewritten in place.

## The shade panel is cropped at the top

**What you see:** the date in the quick-settings header is cut off, or a click outside the panel does nothing.

**Why:** the date is centred in the header, which sits at the very top of the shade window, so the top of the text is above the window's content and the window clips it. A full-screen shade has that band inside the window and draws the date there; a panel starting at the status bar's bottom edge does not. The dead click is separate: a touch outside the panel is delivered to the window's own outside-touch handler and never reaches the scene's touch dispatch.

**What to do:** measure rather than guess. Compare the shade window's frame and the status bar's frame from `dumpsys window windows`; a cropped date renders in the first few rows of the window with nothing above it.

## Known gaps

These are real and not yet fixed. They are stated here so nothing is promised that the port does not deliver.

- **Not yet:** the Realtek wired-network firmware blob was missing, so the wired driver came up without energy-efficient ethernet, ASPM or green ethernet. The blob is now pinned and in the kernel config, but the kernel and the image have not been rebuilt since, so a running image may still lack it.
- **Not yet:** a boot-time configuration service exited with status 127 on every boot since 2026-10-26. The file it wanted was present, correctly marked and correctly labelled; what was missing was the dynamic linker, which lives in a runtime component mounted later than the service ran. The fix moves the execution to a later boot stage, but the image has not been rebuilt since.
- **Not yet:** two special permissions — usage access and writing system settings — need a manual grant in Settings each time. They cannot be pre-granted by a defaults file.
- **Not yet:** root grants given to apps persist per install, so a wipe of the userdata partition means granting them again.
- **Not yet:** the repository's own README files still describe an older kernel and claim the system runs with enforcing SELinux. They are out of date.
