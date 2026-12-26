# AOPC UI

The desktop shell for **AOPC (Android on PC)**: a taskbar/dock, app drawer,
Action Center (notifications + Quick Settings), calendar/clock, battery panel,
window captions, and desktop settings — built with **Jetpack Compose** and
**Material 3**.

Inspired by **[Boringdroid](https://github.com/boringdroid)**, ported and
rebuilt for Android 17 with Material 3 tokens and dynamic Material You theming.
`Launcher3QuickStep` stays underneath as the HOME layer (wallpaper and desktop
icons), while AOPC UI provides the dock and desktop panels.

## Architecture

AOPC UI is compiled **directly into SystemUI** as the `AOPCUIShared`
`android_library` (`app/Android.bp`, linked via `static_libs`), **not** shipped
as a separate plugin APK.

- Running in SystemUI's classloader avoids Compose `$stable` `NoSuchFieldError`
  crashes caused by plugin classloader isolation.
- `AopcUiStartable` (`CoreStartable`) catches startup errors so a shell failure
  cannot crash-loop SystemUI.
- The taskbar window uses `TYPE_NAVIGATION_BAR_PANEL` rather than
  `TYPE_NAVIGATION_BAR` so it coexists cleanly with SystemUI.
- `aopc-ui.mk` enables the shell (`persist.aopc_ui.enabled=1`), hides the
  stock Launcher3 taskbar/all-apps/QSB, collapses the stock status bar, and
  includes `AopcLauncherOverlay` and `AopcStatusBarOverlay`.

## Components

| Area | Key files | What it does |
|---|---|---|
| Startup & windowing | `AopcUiStartable.kt`, `SystemUIOverlay.kt`, `PanelWindow.kt`, `PluginComposeView.kt` | Starts the shell inside SystemUI, hosts Compose overlay windows with lifecycle/saved-state wiring |
| Taskbar / dock | `TaskbarWindow.kt`, `taskbar/Taskbar.kt`, `taskbar/DesktopWindows.kt`, `taskbar/IconHover.kt`, `taskbar/PinOrder.kt` | Pinned and running apps, pin reordering, hover window switcher, snap layouts (halves/quarters), tray icons |
| App drawer | `AllAppsWindow.kt`, `AllAppsLayout.kt`, `AppLoaderTask.kt`, `AppActions.kt` | Single-column 540dp window with search pill, 5-column grid, transparent tiles at rest (hover/focus highlight), pin/info/uninstall menu. `PACKAGE_*` receiver registers in `init` so preloaded and newly installed apps appear without missing broadcasts |
| Action Center | `actioncenter/ActionCenterWindow.kt`, `ActionCenterLayout.kt`, `NotificationFeed.kt`, `ShortcutCatalogue.kt`, `QsHostBridge.kt`, `StockShadeBridge.kt` | Material 3 adaptive list-detail shade (720dp × 552dp, matching the drawer height): notifications on the left, bottom-anchored **3-column** Quick Settings grid on the right (including Alarm and Mute), bottom-pinned brightness slider, edit pencil at the top |
| Calendar & battery | `calendar/CalendarClockLayout.kt`, `CalendarEventFeed.kt`, `battery/BatteryLayout.kt` | Adaptive month grid + agenda panel (720dp) and battery status popover |
| Window captions | `caption/WindowCaptionController.kt`, `WindowCaptionWindow.kt` | Freeform window titlebar/controls |
| Settings & tweaks | `settings/SettingsPanel.kt`, `AppearancePage.kt`, `TweaksPage.kt`, `Tweaks.kt` | Drill-down panel with *Appearance* (accent color, palette style, light/dark), *Taskbar*, and *AOPC-Tweaks* |
| Theme | `theme/AopcTheme.kt`, `SystemAccent.kt`, `AccentPalette.kt`, `AdaptivePane.kt` | Material 3 2025 typography/shapes and `MotionScheme.standard()`, dynamic wallpaper/accent palette backed by Android's Theme Service |
| Window actions | `wm/AppLaunch.kt`, `DesktopPin.kt`, `TaskActions.kt`, `TaskFullscreenMonitor.kt`, `Launcher3Recents.kt` | App launching, desktop pinning, fullscreen tracking, freeform snapping, recents |

## Theming & Accent Sync

Colors come from Android 17's own Theme Service
(`Settings.Secure.THEME_CUSTOMIZATION_OVERLAY_PACKAGES`), so AOPC UI matches
the system palette instead of computing a separate HCT palette.

Because the Theme Service applies a new overlay asynchronously, `SystemAccent`
watches the **10 internal tone-500 resources** (`com.android.internal.R.color.system_*`)
and refreshes Compose's color scheme once the platform actually applies them.

## Build, Stage & Verify

`aopc-ui/` is the source of truth tracked in git. Before building Android, stage
a real copy (not a symlink) into `android_17/vendor/aopc/aopcui/`:

```sh
./tools/stage-aopcui.sh         # stage sources into android_17/vendor/aopc/aopcui/
./tools/check-aopc-rules.sh     # offline unit checks for pure rules (fast, no device)
./tools/typecheck-aopc-ui.sh    # compile-check with Soong's classpath and flags
./tools/precheck.sh             # full repo preflight gate
```

On a live device (adb TCP port `33445`, resolved via `tools/port-device.sh`):

```sh
./tools/test-aopc-ui.sh
```

The shipping path is `./build.sh android`, because AOPC UI links into SystemUI.

## Related Documentation

- [`docs/17-aopc-ui.md`](../docs/17-aopc-ui.md) — full architecture, panels, and layout notes
- [`docs/27-the-compose-surface.md`](../docs/27-the-compose-surface.md) — Compose/Material 3 compatibility notes
- [`docs/40-the-accent-the-tweaks-and-the-desktop-windows.md`](../docs/40-the-accent-the-tweaks-and-the-desktop-windows.md) — accent sync, AOPC-Tweaks, snapping, and window previews

## Credits & License

- Inspired by **[Boringdroid](https://github.com/boringdroid)**.
- Licensed under the **AOPC Non-Commercial Share-Alike License, Version 1.0** — see [`LICENSE`](LICENSE).
