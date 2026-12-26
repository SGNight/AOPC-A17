## What a second monitor gives you

A second display is an **extended desktop**, not a copy. The built-in panel and the monitor are two separate desktops, the cursor crosses between them, and each has its own windows.

Mirroring is the alternative, and it is off by default: the setting that would turn it on, `mirror_built_in_display`, is `0` out of the box. You can turn it on yourself in Settings → Connected devices → display → Mirror.

## Attaching it

Plug the monitor into the PC's HDMI or DisplayPort port and turn it on. For the common case there is nothing to configure on the AOPC side: the graphics stack picks the connector up, the display appears, and the system **turns it on by itself for desktop mode**, with a toast and no dialog.

The default arrangement puts the monitor **above** the built-in panel. Settings → Connected devices has the arrangement view.

The port has been measured on an HP laptop with an HP 527pq (2560×1440 at 59.94 Hz) on HDMI-A-1, with a 1920×1080 built-in panel.

## The feature flag that gates it

One device feature decides whether a second display can hold anything at all:

```
android.software.activities_on_secondary_displays
```

Without it, the refusals are silent:

- no home is placed on any display other than the first,
- no app may be placed there,
- **a launch aimed at the second display is redirected to the first** — it appears to work and lands on display 0.

The flag ships in the image, under `/vendor/etc/permissions/`, and is verified.

## How to verify it

```sh
adb shell pm has-feature android.software.activities_on_secondary_displays
adb shell dumpsys activity activities | grep -E "Display #|SecondaryHome"
adb shell dumpsys SurfaceFlinger | grep "HWC display"
```

The first must answer `true`. The second should show a `SecondaryHome` under display 2. The third should show two physical displays. To capture the second one, use `screencap -d` with the **physical** id from that line, not the logical one.

Two checks look right and prove nothing:

- **Pressing HOME on the monitor.** The framework refuses to start home on an external display and says so only in a log line.
- **`am start` with a SECONDARY_HOME intent.** That is not the framework's home path; it makes an ordinary task and never runs the code that decides about a second display.

To make the framework start its home on the second display again without unplugging the monitor, flip the mirror setting off and on.

## What the second display gets

- It is put into **freeform at hotplug**, so windows on it behave the way windows behave here.
- It can hold **its own home screen**, which makes it a second desktop rather than an empty panel.

## Not yet

- The **application-layer half — a secondary home actually appearing on the second monitor — has not been re-verified on the current image.** The current image runs AOSP Launcher3 with the AOPC UI rather than the custom launcher that was used when it was verified. The device-layer half, the feature file itself, is shipped and verified.
- **The AOPC UI does not draw on a second monitor.** The taskbar and the panels have no per-display handling; the stock SystemUI status bar is what appears there.
- **Present in the image but not yet exercised on this port**: dragging a freeform window across the boundary between displays, the Meta+Ctrl+D shortcut that moves a window to the next display, and the mirror path. The mirror setting is in Settings and the framework's switch is live, but the path itself has not been exercised here.
