# Multi-display: a second monitor as an extended desktop

Android 17 implements an extended desktop on a second display end to end,
provided four conditions hold. The framework, HAL, and kernel needed no change;
every blocker was in the application and device layers.

Status: the device-layer half is shipped and verified. The application-layer
half, where the secondary home appears on the second monitor, was verified in
an earlier revision of AOPC. The current image ships AOSP Launcher3's own
`SecondaryDisplayLauncher` rather than the custom launcher used then. What is
not verified on the current image is listed in "Verification".

Hardware: an HP laptop with an HP 527pq (2560x1440 at 59.94 Hz) on HDMI-A-1,
and a built-in 1920x1080 at 60 Hz AUO panel. The live machine is a Kaby Lake
i7-8550U (Intel UHD 620 / Iris). The original write-up (2026-09-24, the
"Second monitor" entry in `CHANGELOG.md`) named a Meteor Lake CPU, so the exact
CPU of that first run is unconfirmed. `device.mk` records the same HP 527pq
scenario.

## Summary

| # | Required change | Where | State |
|---|---|---|---|
| 1 | A `SECONDARY_HOME` activity that is not `singleTask` | AOSP Launcher3 `SecondaryDisplayLauncher` | Shipped upstream |
| 2 | Its own `taskAffinity` | Same | Shipped upstream |
| 3 | The feature `android.software.activities_on_secondary_displays` | `device.mk` to `/vendor/etc/permissions/` | Shipped and verified |
| 4 | The other three desktop-mode parts: freeform, overlays, WM Shell | `device.mk`, `overlay/`, `display_settings.xml` | Shipped |

Without item 3, nothing is placed on a second display: no home, no app, and a
launch aimed at it is silently redirected to the first display regardless of
items 1 and 2. It was the last piece found and the only real blocker.

`device.mk` carries the reasoning:

```make
frameworks/native/data/etc/android.software.activities_on_secondary_displays.xml: \
    $(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.software.activities_on_secondary_displays.xml
```

## Stack

```text
   Launcher3    SecondaryDisplayLauncher -> CATEGORY_SECONDARY_HOME      <- 1, 2
   (HOME)       com.android.launcher3/.uioverrides.QuickstepLauncher

   WindowManager    startHomeOnDisplay(N) -> canStartHomeOnDisplayArea -> mSupportsMultiDisplay <- 3
   (system_server)  DisplayContent.updateContentMode -> system decorations -> freeform at hotplug
                    |
   SystemUI         status bar on display N; auto-enables display for desktop (no dialog)
                    |
   DisplayManager   LogicalDisplay N: canHostTasks = !MIRROR_BUILT_IN_DISPLAY (extended by default)
                    DisplayTopology: where N sits relative to 0 (cursor crossing)
                    |
   drm_hwcomposer   every connected connector -> an HWC display; primary = INTERNAL, rest = EXTERNAL
                    |
   kernel (DRM)     i915 / xe / amdgpu / nouveau, all CRTCs, DP helper (MST)
```

Everything below the launcher was already correct. Before the fix, the monitor
showed a SystemUI status bar over black: decorations on, display extended, no
home.

## Layer by layer

### Kernel

Nothing to change. All four DRM drivers are built in with
`CONFIG_DRM_DISPLAY_DP_HELPER`, which carries DP-MST. Nothing limits
connectors or CRTCs. The laptop's external ports (`HDMI-A-1`, `DP-1..4`) are on
`card0` (i915), where they must be; the discrete NVIDIA GPU has no outputs.

### drm_hwcomposer

Nothing to change. `ResourceManager::UpdateFrontendDisplays()` walks every
connector and binds each connected one. `DrmHwc::BindDisplay()` gives a second
display `++last_display_handle_` and raises a hotplug event.
`HwcDisplay::GetDisplayType()` reports the primary as `INTERNAL`
unconditionally ("otherwise SF will be unhappy") and further displays as
`EXTERNAL`. AOPC uses `(drmIdx << 5) | connectorIdx`.

Observed on the HP: `Display 15866911391876419509 (HWC display 1):
port=1 pnpId=HPN displayName="HP 527pq"`, 2560x1440 at 59.94 Hz.

### DisplayManager

Nothing to change. One flag matters:
`enable_display_content_mode_management` is enabled in `trunk_staging` and in
the built image (`aconfig dump` on `all_aconfig_declarations.pb`). With it:

- An external display gets `FLAG_ALLOWS_CONTENT_MODE_SWITCH`
  (`LocalDisplayAdapter.java:843`).
- `canHostTasks = !MIRROR_BUILT_IN_DISPLAY` (`DisplayManagerService.java:2990`),
  and that Secure setting defaults to 0: extended, not mirrored, by default.
- `InputManagerService.setDisplayTopology()` passes the arrangement to native
  input so the cursor crosses displays. The default puts the monitor above the
  panel (`position=top`). Settings -> Connected devices has the arrangement
  view.

Do not change `config_localDisplaysMirrorContent`: its default `true` is the
right polarity (`shouldOwnContentOnly() = !config_localDisplaysMirrorContent`).

### SystemUI

Nothing to change. A newly connected external display is disabled pending
consent (`ExternalDisplayPolicy.shouldAutoEnable`) unless SystemUI enables it.
`ConnectingDisplayViewModel.handleNewPendingDisplay` computes
`isInExtendedMode = isDesktopModeSupportedOnDisplay(DEFAULT_DISPLAY)`, which is
true here because of the product overlay (`config_isDesktopModeSupported`,
`config_canInternalDisplayHostDesktops`), then calls `enableForDesktop()` and
shows a toast. There is no dialog. Do not add
`persist.sys.display.enable_on_connect.external`; it is userdebug-only and
unnecessary.

### WindowManager

Nothing to change. This is where the silence was.

- `DisplayContent.updateContentMode()`: when `canHostTasks()` turns on, it calls
  `setShouldShowSystemDecorsLocked(true)` -> `startSystemDecorations()` ->
  `startHomeOnDisplay(N)` (`RootWindowContainer.java:2820`). The log line is
  `WindowManager: Set shouldShowSystemDecors for display: displayId=N,
  shouldShow=true`.

- `DesktopDisplayEventHandler.onDisplayAdded` ->
  `updateExternalDisplayWindowingMode` sets the external display to FREEFORM
  at hotplug ("An external display should always be a freeform display when
  desktop mode is enabled"). No `display_settings.xml` `port:N` entry is
  needed. Without that path an unlisted display would default to FULLSCREEN,
  since `disable_display_force_freeform_on_pc` is enabled and this product does
  not declare `android.hardware.type.pc`.

- `startHomeOnDisplay(N)` -> `startHomeOnTaskDisplayArea` ->
  `resolveSecondaryHomeActivity`:
  1. Looks for `CATEGORY_SECONDARY_HOME` in the primary home's package.
  2. `canStartHomeOnDisplayArea` -> `shouldPlaceSecondaryHomeOnDisplayArea` ->
     checks `mSupportsMultiDisplay`, provisioned state, CE unlocked,
     `isHomeSupported()`, and `canHostTasks()`; then refuses a
     `singleTask`/`singleInstance` home ("if it requested to be single
     instance").
  3. Otherwise falls back to `config_secondaryHomePackage =
     com.android.launcher3`.

Every failure in that chain returns `null` without logging, which is why
"decorations on, no home" looked like nothing at all.

### Secondary home in AOPC

AOPC's HOME is AOSP Launcher3
(`com.android.launcher3/.uioverrides.QuickstepLauncher`) with the AOPC UI dock
over it; see [AOPC UI](17-aopc-ui.md). The tree contains upstream's
`packages/apps/Launcher3/src/com/android/launcher3/secondarydisplay/SecondaryDisplayLauncher.java`,
which answers `CATEGORY_SECONDARY_HOME`, so step 1 resolves inside the home
package with no AOPC change.

AOPC ships the device feature (summary item 3) and four desktop-mode parts,
recorded in `device.mk`:

1. Framework config booleans in `overlay/` (`config_isDesktopModeSupported` and
   related).
2. `android.software.freeform_window_management`, without which WindowManager
   will not put a task in freeform.
3. `window_extensions` through `large_screen_common.mk`, used by activity
   embedding and the large-screen settings layout.
4. `android.software.activities_on_secondary_displays`, without which nothing
   is placed on a second monitor.

It also ships WM Shell Desktop Mode 2.0 (`persist.wm.debug.desktop_mode_2=true`
and related settings) and `display_settings.xml`, which puts the built-in panel
in `WINDOWING_MODE_FREEFORM`.

### What the feature flag gates

`ActivityTaskManagerService.java:943` derives `mSupportsMultiDisplay` from
`FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS`. Three silent refusals depend on it:

| Gate | Effect when the feature is absent |
|---|---|
| `RootWindowContainer.shouldPlaceSecondaryHomeOnDisplayArea` | No home on any non-default display |
| `ActivityTaskSupervisor.canPlaceEntityOnDisplay` | No activity may be placed there |
| `LaunchParamsUtil` | A launch aimed at display N is redirected to the default display |

The third row explains why `am start --display 2 ...` appeared to work and
landed on display 0. On the HP laptop with the HP 527pq on HDMI-A-1, every
other layer did its part: drm_hwcomposer bound the connector, DisplayManager
enabled display 2 extended, SystemUI put a status bar on it, WM Shell created
freeform desk roots, the cursor crossed to it, and
`Set shouldShowSystemDecors for display: displayId=2, shouldShow=true` fired.
No START followed. `pm has-feature
android.software.activities_on_secondary_displays` said false. The monitor
showed a status bar over black, and `am start --display 2` of anything landed
on display 0.

## The affinity trap

With the package-default affinity, `ActivityStarter` found display 0's
existing home task and put the new activity there:

```text
ActivityTaskManager: DesktopModeLaunchParamsModifier: ... task=Task{8a7e964 #9 type=home ...
VRI[SecondaryHomeActivity]: WindowInsets changed: 1920x1200 ...        <- the panel, not the monitor
```

`dumpsys activity` showed both activities stacked in task `#9` on display 0.
Launcher3 solves the same collision from the other side (`taskAffinity=""` on
its primary); a distinct affinity on the secondary leaves the primary
untouched. Upstream `SecondaryDisplayLauncher` already does this: it is a
`singleTop` subclass declaring `MAIN`, `SECONDARY_HOME`, and `DEFAULT`, with
per-display behaviour decided at runtime from `Activity.getDisplay()`, without
ids or config.

## Present in the image but not exercised

- Dragging a freeform window across the boundary:
  `MultiDisplayVeiledResizeTaskPositioner`, the default desktop-mode
  positioner while `persist.wm.debug.desktop_veiled_resizing` is true.
  `enable_cross_display_snap_support` is enabled.
- `Meta+Ctrl+D`: `KEY_GESTURE_TYPE_MOVE_TO_NEXT_DISPLAY`, registered
  unconditionally in `InputGestureManager`, handled by
  `DesktopTasksController.moveToNextDisplay`, which cycles displays. The
  aconfig flag `move_to_external_display_shortcut=DISABLED` has no consumer in
  the tree. From adb:
  `dumpsys activity service SystemUIService WMShell desktopmode moveToNextDisplay <taskId>`.
- Mirroring: Settings -> Connected devices -> display -> Mirror
  (`Mirroring.kt`, backed by `Settings.Secure.MIRROR_BUILT_IN_DISPLAY`, live),
  or `settings put secure mirror_built_in_display 1`.
- Launcher menu items: "Open on display N" is public API
  (`ActivityOptions.setLaunchDisplayId`); "Move to display" for an existing
  window is WM-Shell-internal.

## Verification and misleading diagnostics

```sh
adb shell pm has-feature android.software.activities_on_secondary_displays   # must be true
adb shell dumpsys activity activities | grep -E "Display #|SecondaryHome"    # SecondaryHome under Display #2
adb shell dumpsys SurfaceFlinger | grep "HWC display"                        # two physical displays
adb shell screencap -d <physical id from the line above> /data/local/tmp/m.png   # not the logical id
```

Two natural checks are dead ends on an external display:

- Pressing HOME on the monitor proves nothing.
  `PhoneWindowManager.startDockOrHome` checks `TYPE_EXTERNAL` and emits
  `KEY_GESTURE_TYPE_REJECT_HOME_ON_EXTERNAL_DISPLAY` instead of starting home.
  The only log is "Attempting to move non-focused display N to top because a
  key is targeting it".
- `am start ... SECONDARY_HOME` is not the framework's home path. It creates a
  `type=standard` task through the ordinary starter and never runs
  `canStartHomeOnDisplayArea`. Its one use: a
  `DesktopModeLaunchParamsModifier: ... task=Task{#N type=home}` line means the
  launch was reused into an existing home task, the affinity collision's sign.

To re-run the framework's home start without replugging, turn decorations off
and on: `settings put secure mirror_built_in_display 1`, then `0`.
`cmd display disable-display N` and `enable-display N` do not re-run it;
decorations stay true across them.

## Open items

- The application-layer half (a secondary home appearing on the second monitor)
  has not been re-verified on the current image, which uses AOSP Launcher3 plus
  AOPC UI rather than the earlier custom launcher. The device-layer half is
  shipped and verified.
- AOPC UI is a SystemUI library drawing the taskbar and panels; it has no
  per-display handling. On a second monitor it is not expected to draw. The
  stock SystemUI status bar appears there.
- The items in "Present in the image but not exercised" have not been tested on
  this image.
