# AOPC UI

AOPC UI is the desktop shell: dock/taskbar, app drawer, Action Center
(notifications and Quick Settings), calendar and clock, battery panel, focused
window caption, and desktop settings. It is Compose/Material 3 code compiled
into SystemUI. Launcher3 stays underneath as HOME for the wallpaper and
workspace icons.

## Build shape

The tracked source is `aopc-ui/`. `tools/stage-aopcui.sh` copies it into
`android_17/vendor/aopc/aopcui/` before the Android build. The staged tree is a
copy, not a symlink, because Soong's Blueprint globber does not descend into a
symlinked `vendor/aopc/aopcui`. `stage-aopcui.sh` records a manifest and
refuses to overwrite hand edits in the generated tree unless `--force` is
given.

`app/Android.bp` defines `AOPCUIShared` as an `android_library` with
`platform_apis: true`. `frameworks/base/packages/SystemUI/Android.bp` adds it to
`static_libs`, and `AopcUiStartable` is bound as a `CoreStartable` in
`SystemUIModule`. There is no plugin APK and no second classloader.

This is required. A Compose plugin compiled separately from SystemUI dies with
`NoSuchFieldError: $stable` or `NoSuchMethodError: setContent`, because AOSP
resolves `androidx.compose.*` from the host for plugin instances, and the
host's Compose dex lacks the markers expected by separately compiled code.
Linking the library into SystemUI gives both halves one context and one
runtime.

`aopc-ui.mk` sets:

```text
persist.aopc_ui.enabled=1
persist.aopc.launcher_qsb=0
persist.aopc.disable_launcher_taskbar=1
persist.aopc.disable_launcher_all_apps=1
persist.aopc.disable_system_statusbar=1
```

It also includes `AopcLauncherOverlay` (strips the Launcher3 hotseat) and
`AopcStatusBarOverlay` (collapses the stock status bar height to zero by
default). There is deliberately no `PRODUCT_PACKAGES` entry for `AOPCUIShared`.

## Startup and windows

`AopcUiStartable.start()` logs and invokes `SystemUIOverlay.onCreate()` inside a
`try/catch (Throwable)`. The shell runs on SystemUI's main thread, so an
uncaught startup exception would take down SystemUI and the KeyguardService.
The catch logs the error and leaves SystemUI running without the desktop.

`SystemUIOverlay` owns:

- `TaskbarWindow`: a bottom `TYPE_NAVIGATION_BAR_PANEL` window that is also a
  `navigationBars` inset provider. It publishes the dock's height plus gap so
  apps and Launcher3 lay out above it.
- `AllAppsWindow`: the Start/app-drawer window, built once and reused.
- `ActionCenterWindow`, `CalendarClockWindow`, `BatteryWindow`, and
  `SettingsWindow`: dock-anchored panels. `PanelWindow` supplies
  `TYPE_APPLICATION_OVERLAY`, `FLAG_NOT_TOUCH_MODAL`,
  `FLAG_WATCH_OUTSIDE_TOUCH`, `FLAG_NOT_FOCUSABLE`, and hardware acceleration
  by default.
- `WindowCaptionController`: the focused-window title bar.
- Receivers and listeners for package changes, navigation keys, keyguard state,
  and window restoration.

`TYPE_NAVIGATION_BAR_PANEL` is used by the taskbar and the Action Center so
they coexist with SystemUI's own surfaces and, for the Action Center, stay
above the keyguard's `TYPE_NOTIFICATION_SHADE` window when opened from the lock
screen. A `TYPE_NAVIGATION_BAR` window would collide with SystemUI's
navigation-bar window.

`PanelWindow` uses Compose lifecycle owners (`PluginLifecycleOwner` and the
saved-state registry) attached to the view tree because these are bare
WindowManager windows with no Activity. `AllAppsWindow` keeps its hierarchy and
lifecycle owner across open and close; rebuilding it each time caused
already-parented crashes and made the drawer unopenable. A re-entrancy guard
prevents one tap from opening and immediately dismissing the drawer through
its own outside-touch event.

The dock and its panels use `weldY`: the taskbar advertises a `navigationBars`
inset including `panel_taskbar_gap`, and dock-anchored panels negate that gap
so their bottom edge meets the dock without a dead band. The nav-bar inset is
used by Launcher3 for hotseat spacing and is not shrunk to fake the weld.

## Desktop gating

The shell is late, not early. On AOPC the lock screen appears after SystemUI
starts, and the system server sets `sys.aopc.keyguard_shown` once the keyguard
has been shown or once it knows there is no keyguard to show. Until that
property is set, the desktop windows stay down. The keyguard also hides the
taskbar and caption so a `navigationBars` panel does not draw over the lock
screen, and dismisses an open Action Center on lock.

- `ACTION_SCREEN_OFF`, `ACTION_SCREEN_ON`, `ACTION_USER_PRESENT`, the drawer's
  Lock action, and the power menu's Lock have different broadcast behaviour.
  `SystemUIOverlay` combines broadcasts with a one-second `KeyguardManager`
  poll so locks and unlocks are not missed.
- The setup wizard resolves through `ACTION_MAIN` plus `CATEGORY_SETUP_WIZARD`
  and is exempt from normal window rules: it gets the display without a caption
  or close affordance.

## Taskbar and dock

`TaskbarState` aggregates pinned apps, running tasks, the active task, tray
state, and chrome scale. It subscribes to `TaskStackChangeListeners`,
`LauncherApps` package callbacks, battery/network/volume broadcasts, and the
audio manager.

Layout:

- Start is left-anchored. Pinned and running apps form one centred cluster;
  pinned apps appear once even when running. The tray is on the right.
- One icon per app in the running rail, carrying window count when more than
  one window is open. The rail and pinned group share app entries.
- Clicking a running app brings its focused window forward; repeated clicks
  cycle through that app's windows. A pinned app that is already running is
  brought forward rather than launched again.
- Pinned apps can be reordered by long-press drag. `PinOrder` and
  `tools/check-pin-order.sh` keep the pure ordering rule testable: unresolved
  pins stay in persisted order and a swap does not do binder work per frame.
- The bell and the clock/QS area open the Action Center, the sound button opens
  the stock volume panel, and the nav cluster sends Back, Home, and Recents.
  Recents uses Launcher3's own overview through `TouchInteractionService`, not
  a second overview UI.
- Pinned app order, default-pin seeding, auto-hide, size, and icon-scale
  preferences live in SharedPreferences. Defaults are seeded once and can be
  restored from the Taskbar settings page.

### Auto-hide and fullscreen

`TaskbarState` applies one rule:

```text
pinned = drawerOpen || !foregroundCoversScreen || !autoHideFullscreen
```

`foregroundCoversScreen` is updated by task-stack changes and by a 500 ms
maximize/geometry poll, because resizing a freeform window to full display
bounds does not always produce a task-stack event. Both feed the same rule.

The Win/Meta key opens the app drawer and raises the taskbar. There is no hover
strip or bottom-edge reveal window. The drawer holds the taskbar up while open.

`TaskbarWindow` hides by moving and clearing visibility rather than detaching
and reattaching the view. It makes the window visible before re-expanding so
relayout keeps buttons in the accessibility tree. The taskbar's
`navigationBars` inset source must be restored when it becomes visible again.
Framework patch `0015` un-fades the control leash in
`InsetsSourceProvider.setClientVisible()` so a taskbar hidden during an
immersive task returns when the task exits. Patch `0019` keeps the shell's
`TYPE_NAVIGATION_BAR_PANEL` windows alive while an app is immersive.

### Launching apps

`wm/AppLaunch.kt` is the single launch path for the drawer and dock. The root
task display area is `FREEFORM`, so a plain launch gives an app a freeform
window. For games, the launch sets `setLaunchWindowingMode(FULLSCREEN)` in
`ActivityOptions`, creating the task fullscreen from its first frame. Games
are detected by, in order:

1. A `persist.aopc.fullscreen_packages` override: comma, space, tab, or
   semicolon separated.
2. A Unity split in `splitNames`.
3. Engine markers in `nativeLibraryDir`: `libunity.so` or `libil2cpp.so`,
   `libUnreal.so` or `libUE4.so`.

`TaskFullscreenMonitor` applies the same `isGamePackage` decision as the
fallback for tasks launched elsewhere. System bars inside a game are controlled
by the game's own immersive request. `Settings.Global.policy_control` is not
used; Android 17 no longer has that policy path.

## App drawer

`AllAppsWindow` hosts `AllAppsLayout` in a 540 dp wide window, five columns of
100 dp tiles. The hierarchy is built once. Package changes trigger a debounced
reload through `AppLoaderTask`, and the package receiver is registered during
initialization so preloaded and newly installed apps appear.

The grid key (`AppGridKey`) uses the component name when present and falls back
to package plus label. Duplicate keys throw inside SystemUI, so the rule is
tested offline. Tiles expose hover and focus highlight, search, and a menu for
pin/unpin, app info, uninstall, and add-to-desktop. Desktop pins are a broadcast
request to the Launcher3 overlay, not direct launcher database writes.

## Action Center

`ActionCenterWindow` is a 720 x 552 dp panel anchored bottom-right beside the
dock. Its composition uses Material 3 adaptive list-detail with a 600 dp
panel-width breakpoint: notifications on the left, Quick Settings and the
brightness slider on the right. The adaptive scaffold is built with a local
`PaneScaffoldDirective` because the tree's `window-core` version lacks the
`minWidth` API that `calculatePaneScaffoldDirective` expects.

Notifications are maintained in-process by `NotificationFeed` and
`NotificationMirrorService` (a `NotificationListenerService`). The service
reads `StatusBarNotification`s on a background dispatcher and publishes
summaries with content intents preserved, so clicking a notification opens its
activity. The listener grant is runtime state rather than an image file.
`aopc_seed.sh` re-issues it every boot, repairing a wiped policy file, and
`tools/grant-notification-listener.sh` issues it manually. The panel exposes
an unread state to the taskbar bell.

### Quick Settings

`AopcQsBridge` lives SystemUI-side because `AOPCUIShared` compiles only against
`com.android.systemui_api`. It registers `QSTile.Callback`s on real stock
tiles, flattens each `QSTile.State` into `QsTileInfo`, and delegates toggles to
`QSTile.click()`. The shell reads that snapshot through `QsHostBridge`. The
bridge calls `setListening()` so tiles refresh their controllers even while the
stock shade is suppressed, and flattens state in the callback rather than
retaining mutable `QSTile.State` objects.

`ShortcutCatalogue` lists the specs this machine serves and excludes tiles that
publish no usable state (night light, hotspot). Stock entries cover Wi-Fi,
Bluetooth, screen record, airplane mode, auto-rotate, battery saver, dark
theme, alarm, cast, and reduce brightness. DND and music mute are local shell
controls (`QsTileStore`/`QsController`) using system broadcasts for state.
Battery saver and dark theme are handled by the bridge directly where stock
tile policies would otherwise make them unavailable on this always-on AC
machine. The rotation tile is intercepted the same way: instead of the stock
lock toggle, each click locks `USER_ROTATION` to the next quarter turn
(0→1→2→3→0), which the framework rotates with its standard display-change
transition.

The grid has three tiles per row, grows upward above the brightness slider, and
can be edited with the pencil. Pins persist in `aopc_ui_shortcuts`/`pinned_specs`
as an ordered comma-separated string. An empty stored value is a valid choice
(no shortcuts), distinct from unset (defaults).

### Stock top bar and stock shade switch

By default the stock `TYPE_STATUS_BAR` window is collapsed and stock shade
paths route to the Action Center. The Taskbar settings page has a Stock
notification shade switch. `StockShadePolicy` owns the choice in
`Settings.Global` under `aopc_stock_shade_enabled`, falls back to the
`persist.aopc.disable_system_statusbar` build property before the first write,
and publishes a live `StateFlow`/listener so the window and header re-layout
immediately without a reboot. SystemUI-side `StockShadeBridge` creates or
removes the stock bar window; the policy object lives once in the shell so both
sides read the same value.

When enabled, the stock top bar and shade return. Height calculations include
the switch in both the window and `PhoneStatusBarView` content. When disabled,
the status bar overlay and system dimen resolve the bar to zero height. The
lock-screen pull-down is special: Android 17's Compose scene routes it as a
user action rather than calling the expand method, so patch `0011` targets an
`Overlays.ActionCenter` scene overlay instead of mutating the keyguard scene.
The Action Center window uses `TYPE_NAVIGATION_BAR_PANEL` to stay above the
keyguard.

## Calendar, battery, and captions

- `CalendarClockWindow` (720 x 540 dp) shows a month grid and day agenda from
  `CalendarContract.Instances`. Calendar month arithmetic lives in
  `CalendarGridHelpers` and is covered by `tools/check-aopc-rules.sh`.
- `BatteryWindow` shows battery percentage and state and is a non-focusable
  panel.
- `WindowCaptionController`/`WindowCaptionWindow` draw a title bar above the
  focused window, or at the top edge for a fullscreen window, with app icon,
  name, minimize, maximize/restore, and close. Dragging moves the task using
  absolute bounds. When the desktop-mode prototypes are enabled, the shell
  caption stands down so WMShell's caption owns the decoration. It is hidden on
  the keyguard and for the setup wizard. A framework broadcast asks the shell
  to restore a fullscreen task to a centred freeform window on Esc; the receiver
  validates the sender uid and task token before acting.

## Settings, theme, and cursor

The settings panel is a drill-down root with three pages: Appearance, Taskbar,
and AOPC-Tweaks. `Tweaks.kt` is a typed wrapper over the correct
`Settings.Secure`/`Global`/`System` table. Every row maps to a setting the
framework reads; unavailable or unsafe keys, including the dead
`policy_control`, are omitted.

`theme/AopcTheme.kt` wraps the Material 3 2025 typography and shapes and
`MotionScheme.standard()`. Colours come from the platform Theme Service through
`Settings.Secure.THEME_CUSTOMIZATION_OVERLAY_PACKAGES`. `SystemAccent` writes
the platform JSON contract and watches the framework's applied palette rather
than caching its own. The Appearance page uses the platform Monet library for
swatch previews.

The pointer is the platform's vector pointer icon, not a Compose-drawn cursor.
`CursorStyle` writes `Settings.System.POINTER_FILL_STYLE` and
`POINTER_STROKE_STYLE` when the night configuration changes: white fill with
black stroke in dark theme, black fill with white stroke in light theme. The
white fill is added by patch `0020`. The shell spells the constant `6` because
the module compiles against the tree's prebuilt framework jar. The cursor is
rendered on the DRM hardware plane, so screenshots do not contain it.

## Panels and input details

- Every floating panel watches outside touch. `isRealOutsidePress()` filters
  out synthetic no-focus touches from touchpad gestures so scrolling or swiping
  away from a panel does not dismiss it, while a real click outside does.
- Secondary pointer presses (right-click) are detected in Compose's Initial
  pass with `onSecondaryClick`, before `combinedClickable` can turn the release
  into a launch. Right-click opens the same context menu as long-press.
- `secondaryClick`/outside touch and panel lifecycle are shared helpers rather
  than per-window special cases.
- `TaskbarWindow` hides touch targets during slide animation and updates the
  inset provider together with visibility.

## Framework and AOPC pieces

Key framework patches under `patches/android/frameworks/base/`:

| Patch | Role |
|---|---|
| `0001` | Links `AOPCUIShared` into SystemUI and binds `AopcUiStartable` |
| `0002` | Redirects stock shade expansion and adds SystemUI-side `AopcQsBridge`/QS integration |
| `0007` | Desktop window policy and caption integration |
| `0009` | Stock top bar and shade switch support |
| `0011` | Lock-screen pull-down opens the Action Center; keyguard layout changes |
| `0015` | Restores the insets-control leash when a source becomes client-visible again |
| `0019` | Keeps shell panel windows alive under immersive apps |
| `0020` | Adds the white vector-pointer fill used by dark cursor mode |
| `0024` | Audited UI patch set and display naming fixes |
| `0035` | Adds the alarm tile to the catalogue |
| `0036` | Makes the rotation tile cycle the four user rotations |

AOPC side: `device/aopc/aopc_ui_overlay/` defines `AopcLauncherOverlay`;
`device/aopc/aopc_statusbar_overlay/` defines `AopcStatusBarOverlay`.
`device/aopc/aopc/aopc_seed.sh` seeds device-side settings such as the
notification listener grant and display defaults.

## Build and verification

Offline checks:

```sh
./tools/stage-aopcui.sh         # real copy into android_17/vendor/aopc/aopcui
./tools/check-aopc-rules.sh     # pure Kotlin rules: grid key, calendar, catalogue
./tools/typecheck-aopc-ui.sh    # compile with Soong's classpath/flags from last build
./tools/precheck.sh             # repo preflight: XML, staged drift, APIs, etc.
```

`typecheck-aopc-ui.sh` needs prior build output under
`out/soong/.intermediates/vendor/aopc/aopcui/app/AOPCUIShared/...`. It generates
a stub `R` from live resources and uses `-Xbuild-file`, not raw `-classpath`, to
avoid false unresolved Android references.

On a live machine:

```sh
./tools/test-aopc-ui.sh
```

The script checks taskbar buttons and navigation, app drawer open and close,
Action Center and stock-backed tile behaviour, fullscreen auto-hide and Win-key
return, lock-screen hiding, panel outside-touch behaviour, and persisted
settings. It talks to whatever image is running. A rebuilt SystemUI image
(`./build.sh android`) is required for source changes to ship.

See also:

- [The Compose surface](27-the-compose-surface.md): Compose/Material 3
  compatibility notes
- [The accent, the tweaks, and the desktop windows](40-the-accent-the-tweaks-and-the-desktop-windows.md)
 - accent sync, tweaks, and window geometry
- [Brightness](25-brightness.md): brightness curve and Action Center slider
