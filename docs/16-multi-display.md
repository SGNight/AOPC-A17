# 16 — Multi-display: a second monitor as an extended desktop

Android 17 implements an extended desktop on a second display end to end,
provided four things are true. **The framework, HAL and kernel needed no
change at all** for this port — every blocker was in the application and
device layers.

**Status.** The device-layer half is **shipped and verified** (see §1). The
application-layer half — the secondary home actually appearing on the second
monitor — was verified in an earlier revision of this port, and this port
**ships AOSP Launcher3's own `SecondaryDisplayLauncher`**, not the custom
launcher that was used then. What is *not* verified on the current image is
called out explicitly in §6.

**Hardware.** An HP laptop with an **HP 527pq** (2560×1440 @ 59.94) on
**HDMI-A-1**; the built-in panel is 1920×1080 @ 60 Hz (AUO). The live device
today is the Kaby Lake i7-8550U (Intel UHD 620 / Iris), but the original
write-up (2026-09-24, the `CHANGELOG.md` "Second monitor" entry) named the
CPU "Meteor Lake" — so treat the exact CPU of that first run as unconfirmed.
`device.mk` records the same HP 527pq scenario for this port.

---

## 1. The short version

| # | Required change | Where | State |
|---|---|---|---|
| 1 | A `SECONDARY_HOME` activity that is **not** `singleTask` | AOSP Launcher3 `SecondaryDisplayLauncher` | shipped (upstream) |
| 2 | …with **its own `taskAffinity`** | same | shipped (upstream) |
| 3 | The device feature **`android.software.activities_on_secondary_displays`** | `device.mk` → `/vendor/etc/permissions/` | **shipped + verified** |
| 4 | The other three desktop-mode parts (freeform, overlays, WM Shell) | `device.mk`, `overlay/`, `display_settings.xml` | shipped |

Without **3**, nothing is ever placed on a second display — no home, no app,
and a launch aimed at it is silently redirected to the first — regardless of
1 and 2. It was the last one found and the only real blocker.

`device.mk` carries the reasoning in full (the block that ships the feature
file, with the on-device evidence in the comment):

```
frameworks/native/data/etc/android.software.activities_on_secondary_displays.xml:
    $(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.software.activities_on_secondary_displays.xml
```

## 2. The stack, and who already did their part

```
   Launcher3    SecondaryDisplayLauncher → CATEGORY_SECONDARY_HOME      ← 1, 2
   (our HOME)   com.android.launcher3/.uioverrides.QuickstepLauncher

   WindowManager    startHomeOnDisplay(N) ──► canStartHomeOnDisplayArea ──► mSupportsMultiDisplay ← 3
   (system_server)  DisplayContent.updateContentMode → system decorations → freeform at hotplug
                    │
   SystemUI         status bar on display N; auto-enables the display for desktop (no dialog)
                    │
   DisplayManager   LogicalDisplay N: canHostTasks = !MIRROR_BUILT_IN_DISPLAY   (extended by default)
                    DisplayTopology: where N sits relative to 0 (cursor crossing)
                    │
   drm_hwcomposer   every connected connector → an HWC display; primary = INTERNAL, rest = EXTERNAL
                    │
   kernel (DRM)     i915 / xe / amdgpu / nouveau, all CRTCs, DP helper (MST)
```

Everything below the launcher was already correct in this port. The proof is
what the monitor showed *before* the fix: a SystemUI status bar over black —
decorations on, display extended, and no home.

## 3. Layer by layer — mechanism and evidence

### 3.1 Kernel — nothing to change

All four DRM drivers are built in with `CONFIG_DRM_DISPLAY_DP_HELPER` (which
carries DP-MST). Nothing limits connectors or CRTCs. The laptop's external
ports (`HDMI-A-1`, `DP-1..4`) are on `card0` (i915), which is where they must
be — the discrete NVIDIA part has no outputs.

### 3.2 drm_hwcomposer — nothing to change

`ResourceManager::UpdateFrontendDisplays()` walks every connector and binds
each connected one; `DrmHwc::BindDisplay()` hands a second one
`++last_display_handle_` and raises a hotplug event.
`HwcDisplay::GetDisplayType()` reports the primary as `INTERNAL`
unconditionally ("otherwise SF will be unhappy") and any further display as
`EXTERNAL`. The port is `(drmIdx << 5) | connectorIdx`.

Observed on the HP: `Display 15866911391876419509 (HWC display 1):
port=1 pnpId=HPN displayName="HP 527pq"`, `2560x1440 @ 59.94`.

### 3.3 DisplayManager — nothing to change, one flag matters

`enable_display_content_mode_management` is **ENABLED** in `trunk_staging` and
in the built image (`aconfig dump` on `all_aconfig_declarations.pb`). With it:

- an external display gets `FLAG_ALLOWS_CONTENT_MODE_SWITCH`
  (`LocalDisplayAdapter.java:843`);
- `canHostTasks = !MIRROR_BUILT_IN_DISPLAY` (`DisplayManagerService.java:2990`),
  and that Secure setting defaults to `0` — **extended, not mirrored, by
  default**;
- `InputManagerService.setDisplayTopology()` feeds the arrangement to native
  input, so the cursor crosses displays. The default arrangement puts the
  monitor **above** the panel (`position=top`); Settings → Connected devices
  has the arrangement view.

Do **not** touch `config_localDisplaysMirrorContent` (default `true` is the
right polarity: `shouldOwnContentOnly() = !config_localDisplaysMirrorContent`).

### 3.4 SystemUI — nothing to change

A newly connected external display is disabled pending consent
(`ExternalDisplayPolicy.shouldAutoEnable`), *unless* SystemUI enables it.
`ConnectingDisplayViewModel.handleNewPendingDisplay` computes
`isInExtendedMode = isDesktopModeSupportedOnDisplay(DEFAULT_DISPLAY)`, which
is **true** here because of the product overlay (`config_isDesktopModeSupported`,
`config_canInternalDisplayHostDesktops`), and takes `enableForDesktop()` + a
toast. **No dialog.** Do not add
`persist.sys.display.enable_on_connect.external` — userdebug-only and
unnecessary.

### 3.5 WindowManager — nothing to change; this is where the silence was

- `DisplayContent.updateContentMode()`: when `canHostTasks()` turns on, it
  calls `setShouldShowSystemDecorsLocked(true)` →
  `startSystemDecorations()` → **`startHomeOnDisplay(N)`**
  (`RootWindowContainer.java:2820`). The log line marking that moment is
  `WindowManager: Set shouldShowSystemDecors for display: displayId=N,
  shouldShow=true`.
- `DesktopDisplayEventHandler.onDisplayAdded` → `updateExternalDisplayWindowingMode`
  sets the external display **FREEFORM at hotplug** ("An external display
  should always be a freeform display when desktop mode is enabled"). No
  `display_settings.xml` `port:N` entry is needed. (Without that path an
  unlisted display would default FULLSCREEN, since
  `disable_display_force_freeform_on_pc` is ENABLED and this product does not
  declare `android.hardware.type.pc`.)
- `startHomeOnDisplay(N)` → `startHomeOnTaskDisplayArea` →
  `resolveSecondaryHomeActivity`:
  1. looks for `CATEGORY_SECONDARY_HOME` **in the primary home's package**;
  2. `canStartHomeOnDisplayArea` → `shouldPlaceSecondaryHomeOnDisplayArea` →
     checks `mSupportsMultiDisplay`, provisioned, CE unlocked,
     `isHomeSupported()`, `canHostTasks()`; then **refuses a
     `singleTask`/`singleInstance` home** ("if it requested to be single
     instance");
  3. else falls back to `config_secondaryHomePackage` = `com.android.launcher3`.

  Every failure in that chain returns `null` **without logging**. That is why
  "decorations on, no home" looked like nothing at all.

### 3.6 The secondary home in *this* port

This port's HOME is **AOSP Launcher3** (`com.android.launcher3/.uioverrides.QuickstepLauncher`)
with the AOPC UI dock over it — see [17-aopc-ui](17-aopc-ui.md). The tree
already contains upstream's
`packages/apps/Launcher3/src/com/android/launcher3/secondarydisplay/SecondaryDisplayLauncher.java`,
which is the activity that answers `CATEGORY_SECONDARY_HOME`, so step 1 of
the chain in §1 resolves inside the home package with **no port change**.

What the port *does* have to ship is the device feature (§1, item 3) and the
four desktop-mode parts, recorded in `device.mk`:

1. the framework config booleans, in `overlay/`
   (`config_isDesktopModeSupported` and friends);
2. `android.software.freeform_window_management`, without which the window
   manager will not put a task in freeform at all;
3. `window_extensions`, via `large_screen_common.mk`, which is what activity
   embedding and the large-screen settings layout key off;
4. `android.software.activities_on_secondary_displays`, without which nothing
   is ever placed on a second monitor.

Plus WM Shell Desktop Mode 2.0 (`persist.wm.debug.desktop_mode_2=true` and
friends) and `display_settings.xml`, which puts the built-in panel in
`WINDOWING_MODE_FREEFORM`.

### 3.7 What the feature flag gates

`ActivityTaskManagerService.java:943` derives `mSupportsMultiDisplay` from
`FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS`, and three refusals hang off that
boolean, all silent:

| gate | effect when the feature is absent |
|---|---|
| `RootWindowContainer.shouldPlaceSecondaryHomeOnDisplayArea` | no home on any non-default display |
| `ActivityTaskSupervisor.canPlaceEntityOnDisplay` | no activity may be placed there |
| `LaunchParamsUtil` | a launch aimed at display N is **redirected** to the default display |

The third row is why `am start --display 2 …` appeared to work and landed on
display 0. On the HP laptop with the HP 527pq on HDMI-A-1, every other layer
had done its part — drm_hwcomposer bound the connector, DisplayManager enabled
display 2 extended, SystemUI put a status bar on it, WM Shell created freeform
desk roots for it, the cursor crossed to it — and `Set shouldShowSystemDecors
for display: displayId=2, shouldShow=true` fired, which is the exact call
that starts the home on a new display. No START ever followed.
`pm has-feature android.software.activities_on_secondary_displays` said
false. The monitor showed a status bar over black, and `am start --display 2`
of anything landed on display 0.

## 4. The affinity trap (why a secondary home needs its own affinity)

With the package-default affinity, `ActivityStarter` found display 0's
existing home task and put the new activity *there*:

```
ActivityTaskManager: DesktopModeLaunchParamsModifier: … task=Task{8a7e964 #9 type=home …
VRI[SecondaryHomeActivity]: WindowInsets changed: 1920x1200 …        ← the panel, not the monitor
```

and `dumpsys activity` showed both activities stacked in task `#9` on
display 0. Launcher3 solves the same collision from the other side
(`taskAffinity=""` on its primary); a distinct affinity on the secondary
leaves the primary untouched. Upstream `SecondaryDisplayLauncher` already
does this — it is a `singleTop` subclass declaring `MAIN` +
`SECONDARY_HOME` + `DEFAULT`, and per-display behaviour is decided at runtime
from `Activity.getDisplay()`, with no ports and no config.

## 5. What is present in the image but not yet exercised

- **Dragging a freeform window across the boundary** —
  `MultiDisplayVeiledResizeTaskPositioner`, the default desktop-mode
  positioner while `persist.wm.debug.desktop_veiled_resizing` (default true).
  `enable_cross_display_snap_support` is ENABLED.
- **`Meta+Ctrl+D`** — `KEY_GESTURE_TYPE_MOVE_TO_NEXT_DISPLAY`, registered
  unconditionally in `InputGestureManager`, handled by
  `DesktopTasksController.moveToNextDisplay` (cycles displays). The aconfig
  flag `move_to_external_display_shortcut=DISABLED` has no consumer in the
  tree. From adb:
  `dumpsys activity service SystemUIService WMShell desktopmode moveToNextDisplay <taskId>`.
- **Mirror (duplicate)** — Settings → Connected devices → display → Mirror
  (`Mirroring.kt`, backed by `Settings.Secure.MIRROR_BUILT_IN_DISPLAY`, live).
  Or `settings put secure mirror_built_in_display 1`.
- **Launcher menu items** — "Open on display N" is public API
  (`ActivityOptions.setLaunchDisplayId`); "Move to display" for an existing
  window is WM-Shell-internal.

## 6. How to verify, and the diagnostics that lie

```sh
adb shell pm has-feature android.software.activities_on_secondary_displays   # must be true
adb shell dumpsys activity activities | grep -E "Display #|SecondaryHome"    # SecondaryHome under Display #2
adb shell dumpsys SurfaceFlinger | grep "HWC display"                        # two physical displays
adb shell screencap -d <physical id from the line above> /data/local/tmp/m.png   # NOT the logical id
```

Two natural checks are **dead ends on an external display** and cost time
here:

- **Pressing HOME on the monitor proves nothing.**
  `PhoneWindowManager.startDockOrHome` checks `TYPE_EXTERNAL` and emits
  `KEY_GESTURE_TYPE_REJECT_HOME_ON_EXTERNAL_DISPLAY` instead of starting
  home; the only log is "Attempting to move non-focused display N to top
  because a key is targeting it".
- **`am start … SECONDARY_HOME` is not the framework's home path.** It makes a
  `type=standard` task through the ordinary starter and never runs
  `canStartHomeOnDisplayArea`. Its one use: a
  `DesktopModeLaunchParamsModifier: … task=Task{#N type=home}` line means the
  launch was reused into an existing home task — the affinity collision's
  tell.

To re-run the framework's own home start without replugging, flip decorations
off and on: `settings put secure mirror_built_in_display 1`, then `0`.
(`cmd display disable-display N` / `enable-display N` does *not* re-run it —
decorations stay true across it.)

## 7. Open items

- The **application-layer** half (a secondary home actually appearing on the
  second monitor) has **not** been re-verified on the current image, which
  uses AOSP Launcher3 + the AOPC UI rather than the custom launcher that was
  verified earlier. The device-layer half (§1 item 3) **is** shipped and
  verified.
- The AOPC UI is a SystemUI library drawing the taskbar and panels; **it has
  no per-display handling**. On a second monitor it is not expected to draw.
  The stock SystemUI status bar is what appears there.
- The items in §5 are present in the image but have not been exercised on
  this port.
