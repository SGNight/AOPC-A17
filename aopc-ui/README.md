# AOPC UI

Desktop shell for AOPC: a taskbar and app rail, app drawer, Action Center,
calendar/clock, battery panel, window captions and desktop settings. It is
written in Kotlin with Jetpack Compose and Material 3.

AOPC UI is not a standalone APK and not a SystemUI plugin. It is the
`AOPCUIShared` `android_library` compiled into SystemUI with `static_libs`,
started by `AopcUiStartable` (`CoreStartable`). Running in SystemUI's
classloader is deliberate: a separately compiled Compose plugin crashes against
SystemUI's Compose runtime (`NoSuchFieldError: $stable`,
`NoSuchMethodError: setContent`).

Launcher3 remains the HOME/workspace layer underneath. The product overlays
`AopcLauncherOverlay` and `AopcStatusBarOverlay` remove the stock hotseat and
collapse the stock status bar, leaving one dock and one notification/QS
surface.

## Runtime structure

| Area | Files | Responsibility |
|---|---|---|
| Startup | `AopcUiStartable.kt`, `SystemUIOverlay.kt` | Starts the shell from SystemUI; owns windows, keyguard gating, nav keys and broadcast receivers. Startup failures are logged and contained. |
| Window plumbing | `PanelWindow.kt`, `PluginComposeView.kt`, `AllAppsWindow.kt`, `TaskbarWindow.kt` | WindowManager containers, Compose lifecycle owners, WindowInsets provider for the taskbar, outside-touch handling. |
| Taskbar / dock | `taskbar/` | Pinned apps, running-app rail, app/window grouping, focus and window count, hover previews, pin ordering, tray glyphs, auto-hide rule. |
| App drawer | `AllAppsLayout.kt`, `AllAppsWindow.kt`, `AppLoaderTask.kt`, `AppActions.kt`, `AppGridKey.kt` | Searchable launcher grid, pin/info/uninstall/desktop-pin actions, installed-package refresh. |
| Action Center | `actioncenter/` | Adaptive notifications + Quick Settings panel, notification listener mirror, stock-tile bridge, shortcut catalogue and persistence. |
| Other panels | `calendar/`, `battery/`, `caption/` | Calendar/agenda, battery status, focused-window title bar and controls. |
| Settings | `settings/` | Appearance, Taskbar and AOPC-Tweaks pages backed by real platform settings. |
| Theme | `theme/` | Material 3 tokens, Android Theme Service accent synchronisation, pointer colours. |
| Window actions | `wm/` | Launch path, desktop pinning, fullscreen monitor, snap/freeform actions, Launcher3 recents, setup-wizard handling. |

`aopc-ui.mk` sets the product properties (`persist.aopc_ui.enabled=1`,
launcher QSB/taskbar/all-apps disabled, stock status bar disabled) and includes
the two overlays above. There is no `PRODUCT_PACKAGES` entry for AOPC UI.

## Integration contracts

- `AOPCUIShared` compiles against `com.android.systemui_api`, not SystemUI
  internals. SystemUI depends on the library, never the other way around.
- SystemUI-side bridges implement `QsHostBridge`, `ActionCenterBridge` and
  `StockShadeBridge`; the shell reaches them through static holders. The stock
  QS bridge lives in the SystemUI tree (`AopcQsBridge`) and delegates tile
  state and clicks to real `QSTile` instances instead of reimplementing radios.
- The taskbar window is `TYPE_NAVIGATION_BAR_PANEL` and publishes the
  navigation-bar inset. This is also the type the Action Center uses when it
  must stay above the keyguard.
- Notifications are mirrored by `NotificationMirrorService`, declared in the
  library manifest but running as
  `com.android.systemui/com.aopc.systemui.actioncenter.NotificationMirrorService`.
  Notification-listener access is system state; `aopc_seed.sh` re-issues the
  grant at boot and `./tools/grant-notification-listener.sh` does it manually.
- SystemUI holds the hidden/platform permissions the shell needs
  (`WRITE_SECURE_SETTINGS`, package/activity/task queries, notification,
  calendar and frame access). The manifest documents each permission's use.
- Settings and UI state that must survive reboot live in `Settings.Global`,
  `Settings.System`, `Settings.Secure` or module `SharedPreferences`, according
  to the table the platform requires.

## Build and checks

`aopc-ui/` is the tracked source of truth. Build the AOSP tree against a real
copy staged into `android_17/vendor/aopc/aopcui/` (a symlink is invisible to
Soong's globber):

```sh
./tools/stage-aopcui.sh         # copy sources; refuses to overwrite local edits without --force
./tools/check-aopc-rules.sh     # offline pure-rule tests (grid keys, calendar, catalogue)
./tools/typecheck-aopc-ui.sh    # compile with Soong's Kotlin flags; needs a prior build
./tools/precheck.sh             # repository preflight
```

On a running system, `./tools/test-aopc-ui.sh` drives the shell over adb and
asserts on system state and rendered windows. The shipping path is
`./build.sh android`: SystemUI changes require a rebuilt image.

See [`docs/17-aopc-ui.md`](../docs/17-aopc-ui.md) for the runtime design and
platform interactions, and
[`docs/40-the-accent-the-tweaks-and-the-desktop-windows.md`](../docs/40-the-accent-the-tweaks-and-the-desktop-windows.md)
for accent/tweaks/window details.

## Credits and license

The UI is derived from the Boringdroid project's Material 3 shell. Original
files retain their Apache 2.0 headers. AOPC application code is covered by the
AOPC Non-Commercial Share-Alike License 1.0; see [`LICENSE`](LICENSE).
