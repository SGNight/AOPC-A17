# 17 — AOPC UI

The desktop shell: a taskbar/dock, an app drawer with pinned apps, a quick
settings panel and a calendar, ported from Boringdroid's M3 UI to Android 17 and
**enabled by default**. Launcher3QuickStep stays the desktop layer underneath
(HOME), providing wallpaper and icons; AOPCUI is the dock.

## Architecture: a SystemUI library, not a plugin

Originally an `OverlayPlugin` shipped as its own APK. That does not work here
and the failure is not obvious:

- A plugin loads classes through a **different classloader** than the host, so
  Compose's `$stable` fields are absent and the first composition throws
  `NoSuchFieldError`. Even when it survives, a plugin crash takes SystemUI's
  main thread with it and restarts SystemUI.
- So the shell is an `android_library` (`AOPCUIShared`) built as a
  **`static_libs` dependency of SystemUI**, started by `AopcUiStartable`
  (`CoreStartable`, bound in `SystemUIModule`). Same classloader, and
  `AopcUiStartable` catches `Throwable` at startup so a shell failure can no
  longer restart SystemUI.
- `TaskbarWindow` must be **`TYPE_NAVIGATION_BAR_PANEL`**, not
  `TYPE_NAVIGATION_BAR`. Two windows of type 2019 cannot coexist: the second
  `addView` threw `BadTokenException`, blacking out the desktop and tripping a
  **144-fatal** `KeyguardService` restart storm across boots.

Port-layer files:

- Sources: repo-root `aopc-ui/`, never inside the AOSP tree.
- `tools/stage-aopcui.sh` copies it to `android_17/vendor/aopc/aopcui/` before
  the android build; `device.mk` inherits `vendor/aopc/aopcui/aopc-ui.mk`.
- `frameworks/base` patch 0001 carries the SystemUI integration (Android.bp,
  `pods/Android.bp` visibility, `SystemUIModule.java`). A second patch,
  `aopc-the-action-centers-tiles-come-from-the-stock-qstiles.patch` (0005),
  adds `AopcQsBridge` and its `SystemUIModule` binding — see "QS tiles" below.
- `android_17/device/aopc/aopc_ui_overlay/` — `runtime_resource_overlay`
  for the Launcher3 workspace (hotseat removal, icons moved to the top row).

## The theme is Material 3's own, and the colours follow the wallpaper

The shell's theme is `aopc-ui/app/src/main/java/com/aopc/systemui/theme/AopcTheme.kt`,
and every surface is wrapped in `AopcMaterialTheme` at its root -- the taskbar, the
drawer, the Action Center, the calendar, the battery panel and the window
caption.

**The tokens are Material's own.** The type scale is the library's `Typography()`,
which in the tree's `material3` **1.5.0-alpha16** is the **2025 scale**: the
fifteen base styles plus their *emphasized* twins. The shape scale is the
library's `Shapes()`, the 2025 scale as well -- the five base steps (4, 8, 12,
16, 28dp) plus the *increased* variants and the 36dp `extraExtraLarge`. The
motion scheme is Material's own `MotionScheme.standard()`. Nothing is
hand-rolled: the port's own token table (sixteen durations and eight
cubic-beziers) is gone with it, and the call sites read
`MaterialTheme.motionScheme.<slot>Spec<T>()` instead of naming an easing.

**The colours are Material You.** The scheme is derived from the user's wallpaper
where the platform can do it (API 31+), and falls back to Material's baseline
palette -- seed `#6750A4` -- below that. The two baseline schemes are written out
in the theme file because the library exposes no public constructor for the
baseline palette (`expressiveLightColorScheme()` is expressive-only and
light-only), and they are Material's published baseline, value for value.

**`MaterialExpressiveTheme` is not used, and must not be.** In this version it
sets one internal flag (`LocalUsingExpressiveTheme`) that **nothing else in the
library reads**, so it is the five-argument `MaterialTheme` call with an extra
`@OptIn` on top. See `docs/27-the-compose-surface.md`.

## The accent is the platform's, and the settings panel is a drill-down

**The shell does not compute a palette.** Android 17 ships a **Theme Service**
(`com.android.server.theming`) that owns the Material You palette: it takes a seed
colour and a palette style, runs Google's own Monet engine over them, and applies the
result as a runtime resource overlay on the framework. The palette lands on
`android.R.color.system_*` — exactly where Compose's `dynamicLightColorScheme()` reads
it from — so the shell wears Material You because it **asks the platform for it**. There
is no second implementation of HCT in the shell and no way for the shell's colours and
the system's colours to disagree.

The service keeps the user's theme settings as a JSON blob in
`Settings.Secure.THEME_CUSTOMIZATION_OVERLAY_PACKAGES` and watches that setting, so the
shell writes it (SystemUI holds `WRITE_SECURE_SETTINGS`) and observes it back. The
theme is **keyed on the accent**: a shell that cached the palette it was built with would
still be wearing yesterday's accent after the user picked a new one.

**The settings panel is three sections**, and the root page is the list of them:
*Appearance* (the accent, the palette style, the light/dark choice), *Taskbar* (the dock's
own rows, unchanged) and **AOPC-Tweaks** (the desktop settings the stock Settings app
buries). The panel measures itself and scrolls when it outgrows the screen.

Every AOPC-Tweaks row is a real system setting, read out of the framework before it was
offered, and the ones that are deliberately **not** offered are named there too — the
desktop-windowing developer options that no Settings write can revive, the key that
defeats `FLAG_SECURE`, and the dead one.

The full account, with the JSON contract and the measurements, is
[40-the-accent-the-tweaks-and-the-desktop-windows](40-the-accent-the-tweaks-and-the-desktop-windows.md).

## The desktop windows: snapping and the preview

The context menu of a running app carries the **snap layouts** — six small pictures of
the display, each with the window's new home filled in: the two halves and the four
quarters. A snapped window is a *window*: the mode goes to FREEFORM in the same
transaction as the bounds, because a fullscreen task ignores a bounds request.

Resting the pointer on a running app's icon opens a **window preview**: the app's
windows, each with its own name and size, and the two things a user wants to do to a
window they cannot see. It is a window switcher and not a picture, and that is
deliberate: the framework hands a SystemUI-hosted process no thumbnail of a running
task.

## The panels are Material 3 adaptive

The tree ships `androidx.compose.material3:material3-adaptive-layout`
**1.3.0-alpha09**, which is Material's own answer for large screens, and the
three big panels use it:

| panel | list pane (left) | detail pane (right) | width |
|---|---|---|---|
| Action Center | the notification list | the quick settings and the brightness slider | 720dp |
| Calendar | the month grid | the agenda for the selected day | 720dp |

The list is on the left and the detail on the right, with Material's 24dp gutter
between them. **The list is the pane that survives a narrow panel**, which is
why it is the list in both: a compact Action Center still shows the
notifications and a compact calendar panel is still a month picker.

**The app drawer is NOT one of them.** It was a list-detail scaffold too -- the
search, the grid and the rail on the left, the selected app on the right -- and
the detail pane was half of a 760dp window that the columns of icons did
not need: the grid sat in the left third of the drawer and the right half said
"Select an app to see its details" until the pointer happened to be on a tile.
The pane is gone, the drawer is **one column** (the search pill, the 5-column
grid and the bottom row) and its window is **540dp**, which is what the grid
needs. The tile's own highlight still follows the pointer, the keyboard focus
and the long press, and the pin, app-info and uninstall actions are still in the
tile's menu -- so the drawer lost the preview, not the actions.

**The width follows the column count.** The drawer's width is not a number of
its own: it is the grid's own width, which is 20dp of padding on each side and
then **100dp per column**, so a tile is 100dp wide whatever the count is and an
app name keeps its 88dp of label room. The fifth column therefore costs 100dp
of *window*, not a narrower tile -- and 540dp is still well under the 760dp the
split version needed.

**The size class comes from the panel's own width, not the display's.** A panel
is a floating overlay window, not an Activity, so there is no
`WindowMetricsCalculator` to ask -- and the pane split is about the panel, not
about the display behind it. `theme/AdaptivePane.kt` holds the rule: one pane
below 600dp, two above it.

**The directive is built by hand, on purpose.** The library's
`calculatePaneScaffoldDirective()` reads
`WindowAdaptiveInfo.windowSizeClass.minWidth`, and the `androidx.window:window-core`
the tree ships (**1.6.0-alpha02**) has **no such property** -- the adaptive library
was compiled against a newer window-core. Calling it throws
`NoSuchMethodError` the first time a panel opens. The port builds the
`PaneScaffoldDirective` itself instead; its constructor is self-contained and
nothing in the library calls the incompatible function internally.

**A panel's width is capped to the display.** `PanelWindow` clamps the width it
was asked for to what the display can show, so a panel widened for the
desktop's two-pane layout is still too wide for a small display.

## Layout of the dock

Left to right: **Start** (app drawer) · **one centred cluster** of pinned apps
and running apps · spacer · tray (battery, recents, notifications, clock, quick
settings).

- Pinned apps persist in `SharedPreferences`; a pinned app that is also running
  shows once, rather than twice.
- Long-press a drawer tile to pin/unpin it.
- **The pins and the rail are one cluster, centred on the bar.** They used to be
  two groups: the pins were centred on their own and the rail was centred in the
  room that was left of them, so a running app floated far to the right of the
  pins with a gap between them, and the two groups never lined up. The rail now
  sits immediately to the right of the pins — one gap — and the whole group is
  centred on the bar, so it moves as a whole when an app is pinned or opened
  instead of one half of it moving while the other stayed put. The rail's width
  is capped at what is left of the bar after the pins, so a long list of running
  apps scrolls *inside* the cluster rather than pushing the pins off the bar.
- **Quick settings is the last tray slot**, where the calendar/clock was. The
  Action Center *is* the QS panel (network, Wi-Fi, Bluetooth, brightness,
  volume…), so this is a relocation plus a clearer testTag.
- Start is left-anchored. It was briefly centred Windows-11-style and read as
  stranded on a left-anchored dock.

## One icon per app, and what clicking it does

The rail shows **one icon per app**, not one per window. It used to show one per
window, so the same app looked like one thing in the pinned group and N things in
the rail, and the window count only ever appeared on the left half of the bar.
The rail's icon now carries the count, exactly like the pinned group's does, and
the two halves of the bar agree on what an app is.

Clicking an icon behaves the way a desktop does:

- A **pinned** app that is already running comes to the front. It is not launched
  again: an app whose launch activity is `standard` would get a second window,
  and the user would be looking at a window they did not ask for. An app that is
  not running is launched.
- A **running** app comes to the front, and clicking it again cycles through the
  app's windows. The next window is the one after the app's *current* front
  window, not the one after whatever was front last time the icon was clicked: a
  counter goes stale as soon as the user brings a window forward by another
  route — the app switcher, another app's intent — and then clicks the icon,
  and it would take them somewhere unexpected.

An app with several windows used to lose them: the rail's entry for a pinned app
was a separate object from the pinned entry, so closing the window the rail
pointed at left the rail showing an icon for a task that was gone. The rail and
the pinned group now share one entry per app, and the window list in the
right-click menu reaches every window of the app.

**Which window comes forward is the one you are looking at.** The rail keeps its
own order, and a window opened later lands at the *end* of it, so the first
window of an app in the rail is the one that appeared first — not the one in
front. Both the pinned icon and the rail icon therefore bring forward the app's
**focused** window, and the context menu's Maximize / Minimize / Close act on
that same window. Taking the first one in the rail instead meant that an app
with two windows sent you to the wrong one: you opened the second window, and
clicking the icon took you back to the first.

## The launch path: a game gets the whole display

**A click on the desktop used to give a game a window, not the display.** The
port's built-in panel is in **FREEFORM** -- `device/aopc/aopc/display_settings.xml`
puts the root task display area in `windowingMode="5"` -- so a plain
`startActivity` puts the app into a freeform window inside the "Desk" root
task, and the app is given **that window** and not the display. Measured on
the port on 2026-12-05, the same game launched two ways:

```
plain `am start`               -> Task{... #691 mode=freeform}   (a child of Desk)
`am start --windowingMode 1`  -> Task{... #692 mode=fullscreen} (top level)
```

**A game measures its own screen.** Call of Duty asks the platform for the
screen size and whether the screen is "too large", so the window it is given
is part of what it decides about the device -- and a freeform window is a
different device from the panel.

**So the windowing mode is set IN THE LAUNCH.** The desktop now has **one**
launch path, `launchFromDesktop()` in
`aopc-ui/app/src/main/java/com/aopc/systemui/wm/AppLaunch.kt`, and for a
game it carries the mode in the `ActivityOptions`:

```kotlin
ActivityOptions.makeBasic()
    .apply { setLaunchWindowingMode(WindowConfiguration.WINDOWING_MODE_FULLSCREEN) }
    .toBundle()
```

The task is **created** fullscreen: the game never spends a frame in a
freeform window, and there is no after-the-fact windowing flip to race the
game's own start-up. The framework honours the option on a desktop-first
display -- the desktop-mode launch modifier reads the option first ("Activity
Options comes first",
`DesktopModeLaunchParamsModifier.getWindowingModeForDesktopFirstPolicy`) --
and it is the same thing the port's own scripts do with `am start
--windowingMode 1`.

**One path, so a game cannot be fullscreen from one place and windowed from
another.** The drawer's grid and the dock's pinned icons both go through
`launchFromDesktop()`, and the launch is only counted as done when it
happened: a refused launch (the activity is gone, or the framework denies it)
leaves the drawer open instead of dismissing it over a launch that never
was.

**How a game is recognised**, in this order:

1. the `persist.aopc.fullscreen_packages` override -- a list the player
   controls (comma, space, tab or semicolon separated), and it **wins**;
2. a **Unity split name** (`split_UnityDataAssetPack.apk` and the like) --
   free, `splitNames` is already in the cached `ApplicationInfo`;
3. an **engine marker** in the extracted `nativeLibraryDir`:
   `libunity.so`/`libil2cpp.so` for Unity, `libUnreal.so`/`libUE4.so` for
   Unreal.

The last two are the signals the shell already used, and they caught all
four games and none of the three non-games on the tested image. They are
**build artefacts and not a contract** -- anything that merely ships an
engine library counts, so a port or an emulator using one would be
misdetected -- and the override list is the answer to that. The answer is
cached per package, because it cannot change for an installed package.

**The bars are the game's own business.** The system bars are hidden by the
game's own request, not by a setting of ours: Call of Duty calls
`setSystemUiVisibility(5894)` (FULLSCREEN | HIDE_NAVIGATION |
IMMERSIVE_STICKY and the two layout flags) from its own activity.

**`Settings.Global.policy_control` is inert on this tree**, and the port's
scripts and the spoof module's daemon both still write it. The Android 17
framework has no `PolicyControl` class any more -- the string is nowhere in
`frameworks/base` outside `Settings.java`, the window manager's observer for
it ignores the change, and the built `services.jar` carries no such class
(measured 2026-12-05). Nothing in the shell writes it, and nothing depends
on it.

The taskbar's own flip (`TaskFullscreenMonitor`) stays as the **fallback**
for a task that was not started by this path -- a relaunch from the recents,
a game opened by another app -- and it now asks the same
`isGamePackage()` the launch path does, so the two cannot disagree about
which packages are games.

## What says "focused" and what says "running"

The bar under an icon used to be the primary colour on **every** rail icon,
whatever its state; only the focused one was a few pixels wider. That is not a
state a person can read at a glance.

Now the focused app gets the primary colour and nearly the full width of the
icon, and the merely-running ones get a muted bar. The pinned group keeps its
own bar, which says "running" — the pinned group is about what is pinned, and
the rail is about what is in front.

## The pointer, and the tooltip

Every icon in the bar answers the pointer: the drawer glyph, the pinned icons,
the rail icons, the bell, the sound and the network glyph grow a little under
the mouse. The nav cluster keeps its own treatment, which is a halo that blooms
where the pointer landed — it already had one, and it is a different and
deliberate one.

The **pinned** icons also carry a tooltip with the app's name; before, the name
was only visible after right-clicking the icon. The rail's tooltip follows the
pointer as well.

Both tooltips are driven by the hover state and Material's own long-press
handling is switched off (`enableUserInput = false`), because in this bar a long
press is already spoken for: it opens the context menu on a rail icon, and it
drags a pinned icon. A tooltip that popped up over the bar while something was
being dragged would be worse than no tooltip at all.

## Reordering the pinned apps

A pinned app is dragged to a new slot by long-pressing it and moving. The
reorder has two rules, and both of them were broken:

- **A reorder never loses a pin.** The old code re-resolved the pinned list
  after every swap, and a pin that did not resolve — an app that had been
  uninstalled, a profile that was not there — was quietly dropped from the
  order that was written back. The order is now derived from what is persisted
  and the full order is written back, so a pin cannot disappear on the way
  through.
- **A reorder does no binder work per swap.** The old code re-resolved every
  pin and reloaded every icon on each swap, which is N binder calls and N icon
  loads for one icon's width of movement. The list is now updated in place.

The dragged icon also **settles** back into its slot when it is released, rather
than snapping there: the offset tracks the pointer exactly while the finger is
down and springs home when it is let go.

The rule that decides the new order is pure data and lives in
`aopc-ui/app/src/main/java/com/aopc/systemui/taskbar/PinOrder.kt`, with no
Android in it. `./tools/check-pin-order.sh` compiles that file with the tree's
own Kotlin compiler and checks it against the cases that matter — a package
that did not resolve staying in the order, a package on either side of the
moved one staying put, and every way the move can be refused. It needs
neither a device nor a build, so the data loss cannot come back unnoticed.

## How many windows an app has open

There is **no bar under an icon** -- neither under a pinned app nor under one of
the rail's. The bars were a Windows-ism: a 14dp x 3dp pill under every running
pinned app, and under the rail's icons a wider one in the primary colour for
the active app and a muted one for the rest, so the dock wore a row of
underlines and the active one was the loudest thing on the bar. They said
"running", and not how many: an app with three windows open looked exactly
like an app with one, and the only way to tell them apart was to open the rail
and count.

The icon now carries the number when there is more than one window — a number
rather than the stack of squares Windows draws, because a mouse-only user has
no tooltip to read. The unread dot moves to the other corner when the badge is
there, so the two do not overlap. The badge sits inside the icon's own box, so
it is not separately clickable and does not change the hit target.

The rail's icons carry it too, for the same reason: the rail is the group that
shows the running apps, and it is where the count belongs now that the rail
shows one icon per app.

## QS tiles drive the real stock `QSTile`s

The Action Center's **airplane, Bluetooth, rotation lock and battery saver**
tiles were reimplementations living in the shell. They rendered fine and did
nothing, because three of the four cannot work from that process: airplane
mode needs the framework change-broadcast alongside the settings write,
battery saver needs a non-public `PowerManager` path, and Bluetooth goes
through an adapter call deprecated since API 33 that can silently return
false. A tile that looks right and does nothing is worse than an absent one.

They are now the genuine articles. `AopcQsBridge` (a `CoreStartable` in
SystemUI, patch `aopc-qs-tiles-from-stock-qstiles.patch`, bound in
`SystemUIModule` via `@ClassKey(AopcQsBridge.class)`):

- registers a `QSTile.Callback` on the stock tiles the Action Center shows, and
  flattens each `QSTile.State` into the shell's `QsTileInfo`, and publishes it;
- delegates every toggle to `QSTile.click()`.

Ten specs are published: airplane, bluetooth, battery saver, rotation lock,
wifi, screen record, dark theme, cast and reduce brightness, plus DND, which
the shell drives itself. The shell's catalogue decides which of them the user
has pinned, and it lists only the specs the bridge really serves — night light
and hotspot publish no state at all on this device, so the Action Center drew
them dimmed and refused the tap, and they are not offered.

Being in `quick_settings_tiles_stock` means AOSP *can* build the tile, not
that this device has one: a tile is only constructed when its spec is in the
user's tile list, and on this device that list is the stock default
(`internet,bt,dnd,cast,flashlight,airplane,rotation,wallet,alarm,controls,screenrecord,battery`).
`battery` is in it and **`dark` is not**, so the dark theme has no stock tile
instance on this machine at all. That is why its state is not read from a
`QSTile.State`.

Three details that are load-bearing, not incidental:

- **Why a bridge at all.** `AOPCUIShared` is a `static_libs` dependency of
  SystemUI, so the dependency runs one way: the shell cannot hold a `QSHost`.
  The bridge is the SystemUI-side half, reached through the same static
  registry pattern `ActionCenterBridge` already uses.
- **`setListening()` is called by the bridge, deliberately.** That is what
  triggers a tile's first `refreshState()` and starts the controllers it
  reads. Nothing else calls it on these tiles, because the stock shade that
  normally would is suppressed on this device — so omitting it leaves every
  tile permanently in its un-refreshed initial state.
- **State is flattened inside the callback, never retained.**
  `QSTileImpl` rewrites the *same* `QSTile.State` instance in place on its
  worker looper and hands that instance to every callback; holding it would
  keep a live view that mutates with no callback, so the UI would show stale
  values and nothing would ever tell it otherwise.

### The battery saver and the dark theme are driven directly (patch 0037)

Two of the eleven are not stock tiles on this device, and the reason is the
stock tiles' own policy about when a toggle is worth offering:

- `BatterySaverTile` reports `STATE_UNAVAILABLE` while the machine is plugged
  in. This is a PC that is always on AC, so the tile was permanently dimmed.
- `UiModeNightTile` reports `STATE_UNAVAILABLE` while the system is in power
  save mode — which is exactly when the user wants the dark theme back off.

A dimmed tile that does nothing is a decoration, so both are driven against the
real settings instead: `PowerManager.isPowerSaveMode` /
`setPowerSaveModeEnabled` for the battery saver, and `UiModeManager`'s night
mode for the dark theme. The state comes from the real system, so the tile says
what the system is doing. The stock shade's own copies of these two tiles stay
dimmed — they refuse to act while the machine is on AC — and that is not fixed
here.

The night mode is read the way the stock tile reads it: `UiModeManager` holds
the *choice* the user made, and "auto" is a choice, not an answer, so the
configuration is asked where the manager is not an answer. With the night mode
on auto the screen goes dark at sunset while a tile that asked the manager
alone would still say the theme is off.

**The dark theme republishes itself when the configuration changes.** It has no
stock tile here (see above), so there is no tile callback to tell it the night
mode changed, and the configuration only catches up once the change has been
broadcast: publishing straight after the toggle publishes the old state, and
without a callback the tile would sit there unchanged until some unrelated tile
happened to change. `AopcQsBridge` implements `ConfigurationController.ConfigurationListener`
and republishes, which is the mechanism the stock tile uses for the same reason.

## The notification area is one grid, and the shortcuts can be pinned

The grid was the reason "add a shortcut" was impossible. It was a
`LazyVerticalGrid` with `GridCells.Fixed(4)` and one tile per slot — eight
slots, no way to add a ninth, and two of them (night light, hotspot) rendering
a fixed dimmed "off" with no toggle at all: visibly inert rather than faked,
but inert.

- **`ShortcutCatalogue` holds ten shortcuts**, every one of them a spec the
  device really serves. Night light and hotspot are not among them, and they
  are not placeholders waiting for a fix: they are not tiles on this device,
  and the catalogue does not offer what the panel would draw dimmed.
- **The grid is ONE grid** of every pinned shortcut, three tiles to a row and
  as many rows down as the pinned set needs. It was a `HorizontalPager` with
  eight tiles to a page and dots under the pages; the swipe pages and the dots
  are gone, because a pinned shortcut is a row taller, not a page away.
- **The tiles sit at the BOTTOM of the shade's quick-settings pane, directly
  above the brightness slider**, which is the very bottom of the pane. The
  grid block is anchored to the bottom of the space it is given, so a pinned
  shortcut makes it grow UPWARD into the empty space above it.
- **The panel's own height does not change** — it is a fixed 552dp, the app
  drawer's height — so a grid
  that outgrows the space it is given scrolls inside it rather than pushing
  the brightness slider off the pane. The notification list beside it is a
  scrolling list in the same fixed height, so the two panes keep their
  proportions whatever the user has pinned.
- **The pencil opens an editor over the whole catalogue**, drawn over the
  panel rather than in a second window: the Action Center hosts one Compose
  surface in one window, and a second `PluginComposeView` would mean a second
  `PluginLifecycleOwner` and its own focus handling for no gain.
- **The pinned set is stored** in the `aopc_ui_shortcuts` preferences file under
  the key `pinned_specs`, as a comma-separated string, because the order
  matters and a `StringSet` does not keep it. The order is the catalogue's,
  not the order the user clicked in. An unset key means the default; a key
  that is set but empty means the user unpinned everything, which is a choice
  and is kept.
- **The tiles that existed keep their tags and their captions.** `qs_wifi`,
  `qs_bluetooth`, `qs_dnd`, `qs_auto_rotate`, `qs_airplane` and
  `qs_battery_saver` are unchanged, and the caption under each tile is still
  "Rotate" and "Airplane" and not the catalogue's longer "Auto-rotate" and
  "Airplane mode": a tile is about 72dp wide and those words do not fit on one
  line, so the catalogue carries both names — `label` for the editor list,
  `caption` for the tile.

**The screen recorder is the framework's own `screenrecord` tile.** AOSP builds
it on every boot of this device — it is in `quick_settings_tiles_stock` — and
the port never showed it, because the shade that would have shown it is
suppressed. Publishing the tile is the whole change; the tile, the recorder and
its dialog are the framework's.

**`Flags.screen_reactions()` must stay off.** `ScreenRecordModule` binds
`ScreenRecordUxControllerImpl` when that flag is on, and that class is a stub
whose `createScreenRecordDialog()` is `TODO("Not yet implemented")` — clicking
the tile there throws `NotImplementedError` and takes SystemUI down. The flag
is off by default, the legacy controller is the live one, and the legacy dialog
is a real dialog, so the recorder works.

## The drawer: build the hierarchy once

Two bugs, one root cause — `show()` rebuilt the view tree from scratch on every
open.

- The fresh `AllAppsLayout` came back from its own constructor **already
  parented**, so `wrapper.addView(inner)` threw
  `IllegalStateException: The specified child already has a parent` on the
  *first* tap and the drawer never appeared. A defensive
  `(inner.parent as? ViewGroup)?.removeView(inner)` did not help: the cast is
  a no-op when the parent is anything else, so it silently did nothing.
- Fix: build the hierarchy **once** and keep it. `show()` only
  `windowManager.addView()`, `dismiss()` only `removeViewImmediate()`. Less
  code than rebuilding, and the failure mode is gone rather than papered over.
- The `PluginLifecycleOwner` has to survive for the same reason — a
  `LifecycleRegistry` parked at `DESTROYED` can never return to `RESUMED` — so
  `dismiss()` no longer destroys it.
- The open guard is just `shown`. `windowContentView` stays non-null after the
  first build, so testing it would have made the drawer permanently
  un-openable.
- A re-entrancy guard on `onClick` matters: one tap reaches the toggle twice
  (taskbar button + the drawer's own `ACTION_OUTSIDE` racing with it), and
  show-then-dismiss in one gesture is indistinguishable from "button broken".

Geometry: `Gravity.BOTTOM or CENTER_HORIZONTAL`, `y = taskbar_height +
panel_taskbar_gap` (16dp), height **50%** of the space above the dock.

## Launcher3

`persist.aopc.launcher_qsb=0` hides the QSB (patch 0003). The runtime overlay
alone could not: it installs to `/system/product` while Launcher3 lives in
`/system/system_ext`, and a static overlay cannot cross that partition boundary,
so by-name silently resolved to nothing. Gating at the source also makes the
bar toggleable without a rebuild. The overlay keeps doing the workspace cleanup,
which has no source-side equivalent.

## Recents: Launcher3's, not ours

The taskbar's recents button opens **Launcher3's own recents** through the
launcher's `TouchInteractionService` (`wm/Launcher3Recents.kt`). In desktop mode
that is the stock Android 17 overview with the open windows as small previews.

AOPC's own overview — the `overview/` package, a `TYPE_APPLICATION_OVERLAY`
window with its own service, receiver and layout — was **deleted** (2026-10-26).
It was a second recents UI with its own animation, and that animation was the
jittery one. The switch used to be `persist.aopc.recents_launcher3` (0 = ours,
1 = Launcher3's); the property is gone with the code, because there is only one
recents UI left.

The overview window also **ate the HOME key**: it holds the input focus, so an
injected `KEYCODE_HOME` died in it and the button did nothing. With Launcher3's
recents, HOME is the launcher's own business and works.

## The taskbar's glyphs

- The sound glyph follows the media stream: `ic_volume_off` when muted or zero,
  `ic_volume_down` under half, `ic_volume_up` above. It is driven by
  `AudioManager.VOLUME_CHANGED_ACTION`, not by the clock tick (10 s is far too
  slow to see a volume key press). The three vectors are local files in
  `res/drawable/` — Material Symbols, Apache 2.0 — not the
  `material-icons-extended` dependency, which is gone.
- The nav cluster is the **outlined** trio: `ic_nav_back_24` (chevron),
  `ic_nav_home_24` (hollow circle), `ic_nav_recents_24` (hollow square) —
  Material Symbols Outlined, and the set the taskbar wore before the stock
  AOSP `ic_sysbar_*` vectors were put in. The stock ones are the 2024
  **filled** redesign and read as heavy next to the outlined tray glyphs.
- The network glyph is `stat_sys_ethernet_fully` / `ic_wifi` /
  `ic_no_internet`, chosen from the transport. `stat_sys_ethernet_fully` is the
  plain plug; the sibling stock `stat_sys_ethernet` has the "no internet"
  exclamation mark **baked into its path data**, so a live wire still read as
  broken.
- The bell is the **outlined** Material Symbols `notifications`, and
  `notifications_active` (the bell with the two motion arcs) while the
  notification mirror holds something unread. Both are local files in
  `res/drawable/`, fetched from fonts.gstatic.com; the stock AOSP bells were
  filled and did not sit with the rest of the tray.
- A rule separates the tray readouts from the clock: the battery is device
  state, the clock is time, and without it the two run together as one block of
  numbers.
- **The clock takes its colours from the theme, not from the widget family's
  night palette.** `ClockStack` used to paint the time with
  `nightPrimary` and the date with `nightOnSurfaceVariant` —
  the light green of a *dark* surface — whatever the bar's theme was. That
  palette is right for the lock screen's notification cards and wrong for the
  bar: on the light theme the time was a pale green on a pale grey, and the
  clock did not change colour when the theme changed. The bar is Material
  chrome, so the clock follows the bar's own scheme (`colorScheme.primary` for
  the time, `colorScheme.onSurfaceVariant` for the date). The time is on top
  and the date under it.

## The taskbar's labels are resources

Every label the shell shows was a literal in the Kotlin: "Start", "Minimize",
"App info", "Skip to next", "Previous month", "Taskbar size". None of them
could be translated, and none of them could be changed without touching code.
They are string resources now, in `res/values/strings.xml`.

The bell's label is the one that was already there for it — "Open action
center" — rather than a second string for the same button. The app's label in
the system app list was "Boringdroid SystemUI overlay", which is upstream's
branding; it is "AOPC UI" now.

The window *titles* are left as literals on purpose: WMS uses them for
debugging, and a translatable title is a bug waiting to happen.

## What counts as the launcher

`TaskFilter.shouldIgnoreTopTask` asks two questions about a task: is it one of
ours, and is it the launcher? The second one used to call
`queryIntentActivities` for the home activities **on every check**, and the
check runs for every task on every poll tick — a binder round trip to the
package manager several times a second, for an answer that cannot change
between package events.

The home components are resolved once and kept in a set. A `ComponentName`
compares its raw package and class strings, and `activityInfo.name` is the
fully-qualified class name, which is the same form
`RunningTaskInfo.topActivity.className` uses — so the set answers exactly what
the old loop answered. The four `LauncherApps` callbacks drop the cache when a
package comes or goes, so a launcher installed after boot is still recognised
as the launcher.

**The home package is the one HOME resolves to, not every package that
publishes a HOME filter.** The set of home *packages* used to be built from the
same query that finds the home *components*, which returned **two** activities on
this device: `com.android.launcher3/.uioverrides.QuickstepLauncher` and
`com.android.settings/.FallbackHome` — AOSP Settings ships a FallbackHome HOME
activity (priority -1000) for the case where the user's home app cannot read
credential-encrypted storage. So `com.android.settings` counted as a home app,
and the rule that hides the launcher hid **every Settings task**: the app ran,
its window was on screen, it was in recents with a valid launcher activity and an
icon, and the taskbar had no icon for it. The Clock app was not a home package,
which is why it appeared.

`homePackages()` now resolves the single activity the HOME intent lands on
(`PackageManager.resolveActivity(ACTION_MAIN + CATEGORY_HOME,
MATCH_DEFAULT_ONLY)`) and takes only that package. The launcher3 package stays
hidden two ways — the explicit `isSpecialLauncherPackage` list and the resolved
home package — and `SecondaryDisplayLauncher` (SECONDARY_HOME, same package) is
covered by the package rule.

## The taskbar gets out of the way of a fullscreen window

A fullscreen or maximised window fills the display, and the taskbar is drawn
over it — the app's bottom rows were unreachable.

**One rule, two triggers.** `TaskbarState.applyPinRule()` is the only thing
that decides whether the taskbar is showing:

```
pinned = drawerOpen || !foregroundCoversScreen || !autoHideFullscreen
```

`foregroundCoversScreen` is true when the task in front is fullscreen, or is a
freeform window the user maximised to the display bounds. Two things feed it,
and neither decides on its own:

- The **task-stack callback**. A windowing-mode change comes with a task-stack
  event, so a fullscreen task is seen immediately.
- The **maximise poll**, every 500 ms. The caption's maximise button resizes a
  task and the system does **not** report that as a task-stack change
  (`notifyTaskStackChanged` fires for visibility changes, not for bounds
  changes), so without the poll the taskbar would sit on top of a maximised
  window — the reported "hides for fullscreen but not for maximise" symptom.

The poll reports the change and lets the shared rule decide. A parameter on
the rule would let the two triggers drift apart.

**"Maximised" means the whole display, and it means the same thing on both
sides.** The caption's maximise button and the taskbar's own "Maximise" item
have to ask for the *same* rectangle, or the caption cannot tell a maximised
window from a freeform one and the restore button has nothing to restore.

That rectangle is the display below the stock status bar, with **no bottom
inset** — patch 0026. The bottom inset is the taskbar, and the taskbar is a
*dynamic* `navigationBars` inset: 88 px while it is on screen and 0 once it
auto-hides under a maximised window. A rectangle that included it changed
shape under the user's feet. The maximised window stopped one taskbar-height
short of the bottom of the screen — a dead band with the taskbar's shadow in
it — and the moment the taskbar hid, the shell's rectangle stopped matching
the task's bounds: the caption's button kept offering to maximise a window
that was already maximised, and the restore button asked for a *taller* window
instead of the freeform one. `DisplayLayout.getDesktopModeWindowBounds()` is
the one place that rectangle is computed, and both `calculateMaximizeBounds()`
and `isTaskMaximized()` read it, so the two cannot disagree.
`stableDisplayBounds()` in the AOPC UI returns the same rectangle: the raw
display bounds with the status bar's inset taken off the top. The status bar
*is* part of it — the window manager shifts a request that starts above the
stable area down to it, so asking for the raw top would push the window below
the bottom of the screen.

**The Windows key is the way back.** The taskbar no longer pops back over a
fullscreen game on a hover, and there is no bottom-edge reveal strip or swipe
band any more: both were separate windows that floated over the app. The
top-right corner menu — Close / Exit fullscreen / Minimize, dropped in on a
hover — is gone as well. The Win key opens the app drawer, and the drawer
holds the taskbar up while it is there — the drawer is the only way back once
the taskbar has gone. The drawer window tells the state when it opens and
closes, and that goes through the same rule.

**The taskbar comes back by itself when the app closes.** The rule above is
the whole of the taskbar's own decision, and it is right: when the fullscreen
app is gone, the task in front is the launcher, the rule says *show*, and the
taskbar comes back. It did not, and the reason was in the framework, not in
the rule.

The taskbar is a `navigationBars` **inset provider**: it publishes the
navigation-bar inset so that apps lay themselves out above it. A window that
provides a controllable inset is **leashed** by the window manager — the
leash is a container layer around the window, and the window's surface is a
child of it. The leash carries the source's visibility: it is created hidden
when the source is not client visible, and **its alpha is never changed
afterwards** (`SurfaceAnimator.createAnimationLeash`: `t.setAlpha(leash,
hidden ? 0 : 1)`). SurfaceFlinger multiplies the parent's alpha into the
child (`LayerSnapshotBuilder`: `snapshot.color.a = parentSnapshot.color.a *
requested.color.a`), so a leash at alpha 0 makes the taskbar's own layer
invisible — not drawn, no touches, and no longer in the accessibility tree.

The leash is only re-created when the insets source's **control target**
changes, and the control target is the app in front. So the sequence that
lost the taskbar was:

1. the fullscreen game is immersive, so it asks for the system bars to be
   hidden — the source is not client visible;
2. the game is closed with **Alt+F4**, which removes the task rather than
   backgrounding it: the launcher becomes the control target, the leash is
   re-created — and the source is *still* not client visible at that moment,
   so the fresh leash is born hidden;
3. the taskbar's own rule then says *show*, half a second later, and nothing
   re-creates the leash: the taskbar's surface stays at alpha 0 and the bar
   never comes back. The Win key changed the control target again, which is
   why it brought the taskbar back.

Measured on the port in that state: `dumpsys SurfaceFlinger` reported the
taskbar's layer as `invisible reason=alpha = 0 and no blur`, while
`dumpsys window windows` reported the same window as visible, 72 px tall,
with a drawn surface — the two disagreed, and the screenshot had no taskbar
on it. The framework's own bookkeeping was no help: `mShownAlpha` and
`mAlpha` were both 1, so the window manager had no reason to re-apply the
alpha.

The fix is in the framework, in `InsetsSourceProvider.setClientVisible()`
(patch 0046): when the source becomes client visible again, the leash is
un-faded, because the source is visible and the window that provides it has
to be visible too. It is a one-place change, and it is the framework's own
invariant — *the provider window follows the source* — that the leash's
baked-in alpha was breaking.

**Measured on the port.** The patched framework was hot-swapped onto the port
and the port rebooted onto it; the file on the device
(`/system/framework/services.jar`) hashes to the build's. Angry Birds 2 was
launched fullscreen and immersive and closed with **Alt+F4** — no Win key
anywhere: the taskbar's layer came back as `visible reason= buffer=…` and
not as `invisible reason=alpha = 0 and no blur`, and the screenshot has the
whole bar on it (the drawer button, the running-app rail, the tray and the
clock). The bar came back by itself in the other shape of the same event
too: the game's process died while it was immersive, which removes the task
the same way Alt+F4 does.

**The lock screen never shows the taskbar.** The lock screen outranks the pin:
the taskbar is a navigation-bar panel and would sit on top of the keyguard.
`ACTION_SCREEN_OFF` takes it away the moment the display goes dark, and
`ACTION_SCREEN_ON` / `ACTION_USER_PRESENT` put it back. A one-second poll
covers the two lock paths that announce nothing — the drawer's own "Lock"
button and the power menu's "Lock" both raise the keyguard while leaving the
display on, so neither sends a broadcast.

**Hiding the taskbar must not lose it.** The accessibility window list is
rebuilt when a window is relaid out, and a window that is `INVISIBLE` at that
moment is left out of it. The taskbar used to be re-expanded while it was
still invisible and only made visible at the end of the slide, so the relayout
that would have published it happened while it was hidden — and the taskbar's
buttons dropped out of the accessibility tree until some other window was
created or removed. Measured on the device: after one hide and show, the
taskbar was gone from the uiautomator dump; opening the app drawer, which
creates a window, brought it back. The window is now made visible *before* it
is re-expanded, so the relayout that publishes it sees it visible. It keeps
`FLAG_NOT_TOUCHABLE` for the length of the slide: its frame is on the screen
from then on, but its contents are still below the edge.

This matters more now than it did. The taskbar hides for every fullscreen app,
so the broken state would have been the normal one.

**Switches**, in the taskbar settings panel:

- **Hide the taskbar for fullscreen apps** — the `auto_hide_fullscreen`
  preference. Off, the taskbar stays on screen whatever is in front.
- **Auto size** and the two sliders under it — the bar's scale.
- **Stock notification shade** — see [Status bar](#status-bar) below.
- **Restore the default dock apps** — a button, not a switch. The dock's three
  factory defaults (browser, terminal, store) are seeded once and gated on a
  version key, so a pin the user removed never comes back on its own. That is
  right for a normal boot, but it left a user whose dock had been emptied with
  no way back. This is that way back: it re-seeds the three defaults at the
  front of the dock and leaves the apps the user pinned themselves alone. The
  version gate stays, so the defaults do not return at every boot after the
  user removes them again.

The running-app rail used to be **centred** in what was left of the bar between
the pinned cluster and the tray, so it read as the list of running apps rather
than as part of the pinned cluster. It used to be a switch ("Centre running
apps"), and the switch did the opposite of its name: with it on — the default —
the rail sat right against the pinned icons, and the centred layout was the off
state. The switch is gone, and the rail is now part of the pinned cluster
instead of a group of its own: it sits immediately to the right of the pins and
the whole cluster is centred on the bar. See [Layout of the dock](#layout-of-the-dock).

The panel is as wide as its content, with a 320dp floor and a 520dp cap. It
was a fixed 360dp, which is narrower than its longest label, and the rows that
hold a label and a switch used `Arrangement.SpaceBetween` — which cannot put
two children side by side when their widths add up to more than the row, so
the label ran under the switch and was clipped and the switch was squeezed
into a sliver.

The pin itself is persisted, so the taskbar comes back the way it was left.

## The stock desktop-mode caption on a floating window

The desktop-mode caption is a thin macOS-style strip: 36 dp tall (was 48 dp),
with 28 dp of content (was 40 dp) and 36x28 dp window buttons (was 44x40 dp).
The app icon and the expand chevron are gone — the name identifies the window,
and the chevron was a second way into a menu the name already opens. Both
views stay in the layout: the view holder resolves them by id and throws
without them. See the `aopc-desktop-mode-macos-caption` patch.

This is WMShell's caption, and it only appears when the stock desktop-mode
prototypes are on (`persist.wm.debug.desktop_mode`). The shell's own caption
below stands down when they are, so the two never answer the same question
twice.

## The window in front has a title bar

The shell draws the caption of the window in front: the app's icon, its name,
and the three buttons a desktop's title bar has — **minimise, maximise/restore
and close**. It is on the focused window whatever its windowing mode.

**It is the window's own frame, so it sits ABOVE the window.** The task's
bounds are the app's area and the caption is the strip on top of them, so
nothing of the app is covered — an overlay would sit on the app's own
toolbar. The one exception is a window that reaches the top of the display:
there is no room above it, so the caption lies on its top edge instead. A
fullscreen game keeps the whole display that way.

**It is also the window's drag handle.** Dragging the caption moves the
window. The rectangle that goes to the window manager is absolute, not a
delta: the task's own bounds reach the shell on a poll, and the poll is up to
half a second behind a drag that is still in flight, so a delta applied to the
polled rectangle would move the window back and forth. The caption follows
the pointer itself and takes the poll's rectangle as its anchor again once
the two agree — and a maximise or a restore, which change the window's size
without a drag, is told apart by the windowing mode.

**Esc leaves fullscreen, and the task comes back as a window.** The key is
caught in the framework (`PhoneWindowManager`), but the window's geometry is
the shell's business, so the framework asks the shell to do the restore: the
shell puts the task in freeform mode *and* gives it a rectangle, four fifths
of the display, centred. Both halves are needed. The mode alone leaves the
task where it was — a task that was fullscreen keeps its fullscreen bounds
when it becomes freeform, so the app stayed exactly the same size and nothing
on the screen changed. That was the old behaviour, and it is why Esc looked
like it did nothing at all.

The action is not a protected broadcast, so the shell checks the sender's uid
before it acts on the token the broadcast carries.

**The taskbar's Maximize/Restore item is the same toggle**, so the taskbar and
the title bar agree on what a window is.

**The caption goes down with the keyguard.** The shell's panels sit *above* the
lock screen — the Action Center has to be dismissed for exactly that reason —
so the caption is hidden when the keyguard comes up and comes back when it
goes down.

**…but only if this shell owns the caption.** The keyguard state changes on its
own, and that path does not go through the collector that hides the caption
again — so it has to ask the same question the collector asks. It did not, and
that was the **orphan caption**: a title bar for a window that was not there,
left lying on the desktop at the top of the display.

The way it happened is the desktop-mode prototypes' doing. When they are on
(`persist.wm.debug.desktop_mode_2`), the shell's caption **stands down** —
WMShell draws its own caption, and two captions would be two answers to the
same question — so the collector never starts. The keyguard path did not know
about that stand-down: it asked for the focused task and put a caption up
anyway. Nothing could take it away afterwards, because the collector that hides
it was never running. Measured on the port (2026-12-11): the lock screen came
up and went down, the caption appeared with the title of the app that was in
front, the app was closed with Back — and the caption stayed, a 1920x40 strip
across the top of the desktop with a dead app's name on it. The buttons on it
answered `no task <id> to act on`, which is the tell.

The fix is one flag: the controller knows whether it is the one drawing the
caption, and the keyguard path asks it first. A controller that is not running
owns no caption, so it must not show one either.

**The shell's windows survive an immersive app.** The taskbar replaces the
navigation bar on this port, so its window *is* the navigation-bar insets
provider — and a window that provides insets is hidden together with them: an
app that asks for the navigation bars to be hidden (immersive) hides the
source, and the source's window with it. That is right for a phone's
navigation bar and wrong for a desktop's taskbar.

Measured on the port (2026-12-10): with a fullscreen game in front, the
navigation-bar insets source was invisible, the taskbar window was
`isVisible=false` even though the shell had it expanded — and the Win key
opened the app drawer onto a screen with **no taskbar at all**.

The fix is in the framework (`aopc-the-shell-panels-survive-an-immersive-app`):
the shell's windows — the ones titled `AOPC*` and typed
`TYPE_NAVIGATION_BAR_PANEL` — are exempt from that binding. Only the
source's *visibility* is decoupled: the app still gets the whole display
while it is immersive, and the shell's window is simply allowed to stay on
screen.

## The cursor follows the theme

A black arrow on a dark desktop is a cursor you cannot see, so the cursor takes
the theme's colours: a **white arrow with a black outline** on the dark shell,
and the platform's own **black arrow with a white outline** on the light one.

**The cursor is not the shell's to draw.** It is the platform's pointer icon,
and SurfaceFlinger renders it onto the **DRM hardware cursor plane** — which is
why a screencap never contains it (`docs/13-troubleshooting.md`). The platform
paints the *vector* pointer icons from theme attributes, and two settings pick
the colours:

| setting | what it is |
|---|---|
| `Settings.System.pointer_fill_style` | the body of the arrow |
| `Settings.System.pointer_stroke_style` | its outline |

The input service watches both and reloads the icons when either changes, so
writing them is the whole mechanism: there is nothing to draw, nothing to hook,
and the reload is the platform's own. The shell writes them when the
configuration's night bit changes — the same signal the shell's own surfaces
follow (`isSystemInDarkTheme()`), and the port's default is night
(`config_defaultNightMode` = 2 in the device overlay).

**The white is the port's own addition to the platform's palette.** The
platform's fill colours were black, green, red, pink, blue and purple: every
device the platform shipped on has a light pointer, so white was never needed.
The patch `aopc-the-cursor-palette-gets-a-white-fill` adds it **at the end of
the range**, so the settings provider's validator (which reads `FILL_END`)
accepts it without a change of its own.

Two things to know:

- **The shell spells the number out.** The module is compiled against the last
  build's framework jar, and that jar predates the patch, so the new constant
  is a literal in `CursorStyle.kt` — the patch is what pins the number.
- **The two flags have to be on.** `enable_vector_cursors` and
  `enable_vector_cursor_a11y_settings` are `is_fixed_read_only` aconfig flags,
  and both are `ENABLED` on this port
  (`build/release/aconfig/trunk_staging/android.view.flags/`).

To see it on the device:

```sh
adb shell settings get system pointer_fill_style   # 6 = white, 0 = black
adb shell settings get system pointer_stroke_style # 1 = black outline, 0 = white
adb logcat -s AOPCUICursor                        # the shell's own line
```

## The mouse: a right-click is a menu, not a launch

The right button opens the same menu the long press opens — on a drawer tile,
on the taskbar's running-task icon, and on a pinned icon.

It has to be handled explicitly, because Compose does **not** ignore a
secondary button press on Android. The tap detector's down test
(`TapGestureDetector.isChangedToDown`) only insists on the primary button
where `firstDownRefersToPrimaryMouseButtonOnly()` is true, and on Android that
is **false** (`TapGestureDetector.android.kt`) — unlike on Desktop. So a
right-click is an ordinary "down" for `combinedClickable`: the gesture
completes on the release, and the app under the pointer launches.

`Modifier.onSecondaryClick` watches the raw pointer stream for a press that
carries `PointerButtons.isSecondaryPressed` and consumes it — **in the Initial
pass**, which runs from the outermost modifier inwards. The Main pass runs the
other way: the clickable underneath sees the press first, and by the time the
press is consumed the tap has already started. The tap detector's down test
fails on a consumed change (`changedToDown()` is `!isConsumed && ...`), so no
tap starts and the menu opens instead.

## A click away closes a panel, a pointer gesture does not

Every panel that floats over the desktop (the app drawer, the Action Center, the
calendar, the battery, the taskbar's own settings) is a window with
`FLAG_WATCH_OUTSIDE_TOUCH`, so the framework hands it an `ACTION_OUTSIDE` when
a press lands outside it. That is how "a click away closes it" works.

**A pointer gesture is not a press, and it was closing the panels anyway.** The
touchpad's gestures — a two-finger scroll, a three- or four-finger swipe, a
pinch — reach the apps as a *synthetic* touch, and the framework turns the first
touch of such a gesture into an `ACTION_OUTSIDE` for every window above the one
under the pointer. So a gesture closed the drawer exactly like a click did,
although the user had clicked nothing.

The state that made it visible: a two-finger scroll leaves the input stack with
a fling that may still be running, and the **next** touch of the pad is turned
into a synthetic touch (a DOWN and a CANCEL) to stop that fling. The user only
rested a finger on the pad, the app drawer was gone, and a tap first made the
problem disappear — the tap consumed the stale fling. This is the input stack's
own doing, not the shell's: `UncapturedGestureConverter.handleFling` sends that
DOWN and CANCEL pair because there is no API to stop a fling
(`b/326056750`).

Those synthetic touches carry `FLAG_NO_FOCUS_CHANGE`, which the framework sets
for exactly those three gesture classifications and for nothing else, so the
flag is the marker. `isRealOutsidePress()` (`OutsideTouch.kt`) is the one place
that knows it, and all five panels ask it before they dismiss. A real press — a
mouse click, a tap on the pad, a finger on a screen — does not carry the flag,
and still closes the panel.

The stock shade has the same handler (patch `0027`), but it is a dead path on
this port: patch `0005` redirects every stock expand path to the Action Center.

## Brightness lives in the Action Center

The stock AOSP volume panel is opened by the taskbar's sound button (and by a
volume key). It carries **only** the volume. The brightness slider that used to
be injected there — a `VolumeDialogBrightnessViewBinder` in `frameworks/base`,
a ComposeView in two layouts — was removed again (2026-10-26): a volume key
press must not change the screen brightness.

Brightness is now a slider at the **bottom of the Action Center's
quick-settings pane**, with the quick-settings tiles directly above it. The
tiles grow upward as shortcuts are pinned, and the slider stays where it is,
at the pane's bottom edge: it is the one control in the pane that never
moves, so it is the one control a hand can find without looking.

It used to read and write `Settings.System.SCREEN_BRIGHTNESS`, and that is
what put a floor under it: the framework maps that setting onto the display's
brightness range and clamps it. Stock Android 17's shade slider never touches
that setting. It works in the framework's gamma space over the display's own
`brightnessMinimum .. brightnessMaximum` and writes the **virtual** brightness
through `DisplayManager.setBrightness()`.

`BrightnessController` takes exactly that path: the same `DisplayManager` calls
the stock slider makes, the same `BrightnessInfo` bounds, the same HLG transfer
function from `com.android.settingslib.display.BrightnessUtils` (the gamma
space is the framework's int range 0..65535, not a float fraction), and the
same "temporary while dragging, definite on release" split.

**Where the floor is.** The slider's left end is the display's *declared*
minimum, and that is a framework policy number, not the panel's: the HAL turns
it into the panel's backlight through the HLG OETF, and AOSP's own minimum
(0.0354) came out as **32.6 % of the panel** — the "30 %" the slider stopped
at, in this slider and in the platform's own brightness row alike. The port's
overlay lowers the declared minimum to the value that puts the panel at **5 %**,
so the slider's left end is the panel's 5 % and the two sliders agree again.
The measurement, the curve and the traps are in
[25-brightness.md](25-brightness.md).

Two consequences worth knowing:

- **A display with no brightness info keeps the old path.** `getBrightness()`
  returns −1, so the panel-brightness setting is all it can write, and the
  slider falls back to it instead of going dead at zero.
- **The position survives a reboot through the framework, not through the
  shell.** The framework persists the brightness in
  `Settings.System.SCREEN_BRIGHTNESS` and restores it at boot. The shell keeps
  its own copy in `aopc_ui_brightness` as the fallback for a display that
  reports no brightness — and it is a *gamma*, so it is clamped into the gamma
  space (it used to be clamped into the linear 0..1 range, which threw a
  remembered position of 40000 away).

## Status bar

The stock `TYPE_STATUS_BAR` window — the clock and battery row — is not
created at all while the switch below is off. The device's own overlay takes
`status_bar_height_default` to **0dp**, so `SystemBarUtils.getStatusBarHeight`
resolves to nothing and the bar is collapsed. It was **12dp** in the framework
(patch 0005); the RRO is what makes it 0.

**The stock top bar comes back on a switch** (patch 0024). The suppressed
window is also what delivers the pull-down gesture from the top edge, so
removing it took the stock notifications out of reach for anyone who wanted
them. The drawer's settings panel has a switch for it, and the choice is
written to `Settings.Global` under `aopc_stock_shade_enabled`, so it survives
a reboot.

- **The policy lives in the shell, not in the framework.** `StockShadePolicy`
  is an object in `AOPCUIShared` next to the switch that writes it, so there is
  one value and one owner. The published `enabled` flag is what the framework
  reads on the gesture path — a `Settings.Global` read is a binder call to
  system_server, and a pull-down must not make one on the main thread. The
  setting is read in exactly two places: the window controller's `attach()` and
  the bridge's `start()`.
- **The height follows the switch, in the window *and* in the content.** Off,
  the port's collapsed height. On, the stock `status_bar_height` (24dp) — the
  very dimen the stock `status_bar.xml` sizes its content with. The window is
  sized by the window controller; the content is sized by
  `PhoneStatusBarView`, which lays itself out with
  `SystemBarUtils.getStatusBarHeight()` — the height the overlay takes to
  zero. **The content has to be told about the switch**: the height is read
  when the view is inflated, long before the user reaches the switch, so
  `PhoneStatusBarView` listens for the policy and lays itself out again when
  the answer changes. Without that the bar is a blank strip: the window is
  there at the right size and the view inside it is zero pixels tall, so
  there is no clock, no battery, and no touch target at the top edge — which
  is why the stock shade would not open either. The cutout and waterfall
  maths in the window controller is the framework's own, copied line for line
  from `SystemBarUtils.getStatusBarHeightForRotation`.
- **The window controller had to become re-attachable.** It was written for a
  window that is created once and never again. `attach()` now guards against
  attaching a view twice (adding a view that still has a parent throws), and
  `stop()` removes the content-insets callback and clears `mIsAttached` — a
  controller that believes it is attached calls `updateViewLayout()` on a view
  that is no longer in the window manager, which throws.
- **Both expand gates read the policy live**, not from a field: a runtime
  switch can change while the system runs. The half-on state — the top bar
  gone but the stock shade still opening over the desktop — is not reachable,
  because the window and the gesture read the same policy.

## Notification shade

The stock shade is a phone-shaped, full-screen surface. Expanding it from the
top edge of the desktop took over the whole 1920×1080 screen — the quick
settings grid on the left, the notifications on the right, and a large empty
band across the middle — and read as a phone UI takeover rather than as a
panel.

It is a panel now (patch 0024): **half the display in each axis**, anchored to
the **top-right corner**, under the status-bar icons that open it. On this
desktop that is 960×540.

### The stock notification shelf is not drawn

There was a **big black mark in the top-right corner**, on top of the status
icons: a dark rounded rectangle, about 74×48 px, sitting exactly where the
shade panel opens.

It is the **stock notification shelf** — the header that holds the icons of the
notifications scrolled off the top of the list. On a phone it is the collapsed
shade's header: you pull the shade down a little and the notification you are
about to open sits in a small bar at the top. **This port has no collapsed
shade**: the shade is a panel of the top-right corner and the lock screen
draws its notifications in the stock column on the right, so nothing ever
scrolls into a shelf.

What the shelf left behind was its **background** (`NotificationBackgroundView`),
painted opaque, because the notification rows around it are drawn with the blur
and the shelf's own blur drawable is never created there. Its icon container
was empty, so nothing was drawn in it but the background. Measured 2026-11-28 on
the port: the uiautomator dump puts the view at bounds `[1806,0][1880,48]`, and
the pixels there are `#1B181F` — SystemUI's own `surface_effect_1` in the dark
theme.

The shelf is gone with `config_showNotificationShelf=false`, an overlay in the
port's own source (`device/aopc/aopc/overlay/frameworks/base/packages/SystemUI/res/values/config.xml`).
With the flag false the shelf is gone from the moment it is inflated
(`NotificationShelf.onFinishInflate`) and stays hidden on every update
(`NotificationShelf.updateStack` tests the same flag), so the corner is the
wallpaper and the status icons again.

**Where the overlay ends up is not where it is written.** The port's overlay
tree is `DEVICE_PACKAGE_OVERLAYS`, and AOSP 17 does not merge a device overlay
into the package it targets: it builds it as a **runtime overlay** in the
vendor partition, `/vendor/overlay/SystemUI__aopc__auto_generated_rro_vendor.apk`
(`com.android.systemui.auto_generated_rro_vendor__`, `isStatic='true'`,
`priority='0'`). The APK keeps its own `config_showNotificationShelf () true`
and the overlay wins at runtime. **So `aapt2 dump resources` on SystemUI.apk is
the wrong place to look** — the right place is the RRO:

```
$ aapt2 dump resources vendor/overlay/SystemUI__aopc__auto_generated_rro_vendor.apk
  type bool id=01 entryCount=2
    resource 0x7f010000 bool/config_isDesktopForFalsingPurposes
      () true
    resource 0x7f010001 bool/config_showNotificationShelf
      () false
```

**Verified on the port, 2026-11-28**, after the RRO was pushed into the running
port's vendor partition and the port rebooted: the uiautomator dump has **no
view at all** at the old `[1806,0][1880,48]` — the only things in the top-right
are `status_icon_area`, `wifi_combo` and the battery — and the pixels there are
the wallpaper (`96,88,97`), not the old `#1B181F`.

**A resource overlay is only as good as the build that applied it.** The overlay
was committed on 2026-11-28 (`b222a24`), and the android build that was already
running had started before the overlay file existed, so the image had no RRO at
all. A build started after the file exists picks it up.

### The lock screen's pull-down opens the Action Center (patch 0031)

The lock screen's pull-down used to open the **stock split shade**, and it
rendered broken: the quick-settings header's date was clipped off the top of
the screen, the brightness slider sat at y=6, and the phone-shaped tiles
filled the left pane of a PC display.

It opens the **Action Center** now, like every other request to expand the
shade on this port.

The reason the lock screen was the one path that escaped the routing is
structural, and worth knowing before anyone tries to "fix" it another way: the
pull-down is a Compose Scene **user action**, and a user action result can
only **change the scene**. The shade scene was never asked for — the scene was
simply moved — so the request never reached
`ShadeInteractorSceneContainerImpl.expandNotificationsShade()`, which is where
the routing lives.

So the pull-down now aims at a new overlay that renders nothing
(`Overlays.ActionCenter`). Showing it does not change the scene, so the
keyguard stays exactly where it was and the stock shade never appears. The
port's shade interactor watches for the overlay and opens the Action Center
window, and takes the overlay down again when the window is closed, so the
next pull-down has something to open.

The overlay is deliberately **not modal**: a modal overlay hides the scene it
is drawn over, which would hide the keyguard.

And the Action Center's own window had to change: it was
`TYPE_APPLICATION_OVERLAY`, which is layer 11, and WMS hides every window
below the keyguard's own window (`TYPE_NOTIFICATION_SHADE`, layer 17) while
the keyguard is up. It is `TYPE_NAVIGATION_BAR_PANEL` now — layer 25, the
same type the dock uses.

**Not verified:** no build, no device run. The change is in the tree
(`frameworks/base` commit `d61de136949a`, patch 0018) and the port's side is
typechecked, but the SystemUI half is not compiled yet.

- **The size is a fraction of the display, not a pixel size.** The fraction is
  the resource `config_shadePanelFraction` (0.5) applied to the display
  metrics, so the panel grows with the screen it is on instead of being
  pinned to one resolution: a 4K desktop gets a panel twice as big in every
  direction.
- **The keyguard is drawn in the same window, so the window is the whole
  display while the lock screen is on it.** An earlier attempt at half a shade
  window (reverted in `3dda96b65099`) confined the lock screen to the
  top-right quadrant, where it read as a broken clock widget floating over
  the desktop. The window is the whole display for the lock screen and a
  panel otherwise. The signal for "the lock screen is on this window" is the
  scene container's `keyguardShowing`, which stays true for the whole of the
  unlock transition, and the doze state. The phone-path keyguard's own flags
  are **not** used: the scene container does not drive that keyguard, so it
  reports "showing" for the whole life of the process, and the window would
  never become a panel at all.
- **The size is applied where the window's layout params are built**
  (`ShadeWindowLayoutParams`), which is the single place the shade window is
  created, so it covers both the initial add and any later window move. The
  window controller sets it again on every state change, and sizes the window
  *before* it is added, so the first frame is already the right size.
- **The collapsed shade never ate touches.** `applyVisibility()` sets the
  window's root view to `INVISIBLE` when the panel is not showing, so the
  window takes no input while it is collapsed. The pull-down gesture is
  delivered by the status bar window, which is full width, so making the
  shade smaller does not narrow the gesture that opens it.

### The lock screen shows the notifications, and the clock stays put

The lock screen showed **no notifications at all**, and the one it did show
pushed the clock out of the middle.

Upstream's keyguard has two shapes for a wide screen. With nothing posted it
puts the clock in the middle; the moment **anything** is posted it switches to
a two-column scene, with the clock in the left half and the notification stack
in the right one. The stack was also the wrong half of the screen — 905 px of
1920 — and it only ever showed the notifications above the *default*
importance, so on this port it showed nothing at all while the clock sat at
x≈487 instead of 960.

**2026-12-18 (patch 0041): the port's own column is gone.** The port drew
the lock screen's notifications itself, in a window of its own above the
keyguard (`lockscreen/LockScreenNotificationWindow.kt`), 30% of the screen
wide on the right. That kept the clock in the middle, and it created two
new problems:

- **The same notification was drawn twice.** AOSP's own stack was still
  there, in the whole right half of the screen, and the port's window sat on
  top of it: the stock card was half covered by the port's card.
- **The two columns overlapped.** The port's column was 576 px wide from
  x=1344, the stock one 936 px wide from x=960, and the clock — 230 px wide
  and centred — had its right edge inside the stock column.

The lock screen is AOSP's own keyguard, and the port's own surfaces on top
of it were the conflict. Now:

- **AOSP's own stack draws the notifications**, and the port's window is
  gone with its card design. The cards on the lock screen are stock cards.
- **The column is capped at the right 30%** of the screen
  (`SharedNotificationContainerViewModel`, `LOCK_SCREEN_COLUMN_FRACTION`), so
  it cannot reach the clock: the stock column is the whole right half, and
  its cards start 112 px inside the clock. The cap puts the column where the
  port's own column used to be, 233 px after the clock's right edge. The
  stock shade is not shown on this port — the Action Center is — so the cap
  only ever changes the lock screen.
- **There is one date, and it is above the clock**, in the stock format.
  The stock keyguard draws its date in its slice, at the top left of the
  screen ("Fri, 18 Dec"), and the port drew a second one above the clock
  ("18 DEC 2026"). The slice is not drawn any more, and the date above the
  clock is formatted the way the slice formatted it: the same ICU skeleton
  (`EEEMMMd`, the resource the AOD uses), the same locale and the same
  capitalization, which is what `KeyguardSliceProvider` does.

The clock stays in the middle because **patch 0018** takes the notification
out of the keyguard's layout decision: `WideLayout` no longer switches to the
two-column scene because something is posted. The media carousel still asks for
that scene — it is what makes the clock small — so the clock only moves when
music is playing.

### The clock sits on the wallpaper (patch 0033)

The lock screen's clock and date sit on the **wallpaper**, in the **wallpaper's own
colour**, the way the stock keyguard draws them. They used to sit on a pale sage
card — the AOPC widget card's surface — with the accent green on it, and the card
was there to make a fixed green readable. It was not needed: the wallpaper already
colours the clock for its own background, and a pale card in the middle of the lock
screen is a hole in the design. The clock face takes the stock
`ThemeConfig.getDefaultColor()` again, and the port's own palette file
(`plugin/.../clocks/AopcWidgetPalette.kt`) is gone with it.

The **taskbar's** clock reads the other way round, and it is the desktop reading: the
**time is the value on top**, in the light green of the night palette, and the **date
is the small muted label below it**. It used to be the other way round — date above,
time below — which is the widget card's reading, not the one a desktop tray has.

The lock screen's **notification cards** are AOSP's own now (patch 0041), so
they wear the stock notification colours and not the shell's night palette.

### The panel's top is not cropped (patch 0038)

The panel's quick-settings header is the clock and the date, and it is **measured**
against the status bar's height — the band it is drawn in, at the top of the panel.
The port's own status bar height is **zero**: the device overlay takes the
framework's `status_bar_height_default` to 0dp, and `SystemBarUtils` reads that
dimen, so the header was measured to no height at all. The date was then centred
on the panel's top edge and the window clipped it: measured 2026-11-03, the date's
fourteen pixel rows started at **-9**, so five of them were visible and the rest
was gone.

With the stock top bar on, that bar is the stock bar and has the stock height, so
the band is the stock height too — the same height the stock bar's own window is
given (`PhoneStatusBarView.updateStatusBarHeight` asks for
`com.android.internal.R.dimen.status_bar_height`, and
`status_bar_header_height_keyguard` resolves to the same dimen). The header's
height follows the switch at runtime: `StockShadePolicy` publishes the choice as a
flow for the SystemUI side.

### The panel is not touch modal, so a click away closes it (patches 0027 and 0038)

The stock way out of the shade is a tap on the scrim. A panel has no scrim: the
window carries `FLAG_WATCH_OUTSIDE_TOUCH`, so a click that misses the panel
arrives as `ACTION_OUTSIDE` — and the click still reaches the app below.

The stock rule for that event does not apply here. It hides the **overlays of
the dual shade**, and only when AOSP's desktop status bar is on: this port has
no desktop status bar, and the `dual_shade` flag is off, so the shade is a
**scene** (`Scenes.Shade`) and there are no overlays to hide. Nothing
collapsed the shade, so a click away left it open until it was swiped away.

The port collapses it: an `ACTION_OUTSIDE` that lands while the shade is open
and the scene is idle closes the shade — the same call the stock scrim makes.
Both collapse calls check the scene that is on screen and do nothing when it
is not the shade, so the click is a no-op when the shade is closed or the lock
screen is up.

**The panel must not be touch modal for that to happen.** A touch modal window
takes every touch on the display: a touch that misses the panel is delivered to
the panel instead of to the app under it. That is not only why the outside
touch never arrived — a touch modal window is never sent an `ACTION_OUTSIDE` at
all, the touch outside its bounds arrives as an ordinary touch at coordinates
outside the window — it is also why **the whole desktop went dead** while the
panel was open: nothing could be clicked, and no swipe reached the app either.
Measured on the device: a tap on the desktop beside the open panel left the
panel exactly where it was, and the log showed the scene container receiving an
`ACTION_UP` at x≈-560, which the scene's swipe detector ignores.

So the panel is not touch modal (`NotificationShadeWindowControllerImpl.applyModalFlag`
and `ShadeWindowLayoutParams.applySize`): the touch reaches the app under the
panel — the whole point of a panel, the desktop stays usable underneath — and
the panel still gets the outside touch that dismisses it. While the lock screen
is on the window it is the whole display, and the stock rule (touch modal) is
kept, so the lock screen keeps the touches.

## Storage policy

vold exposes the host's GPT basic-data and MBR FAT partitions as Android storage
— on a dual-boot PC that is typically a shared Data partition. Two patches close
that off:

- `system/vold` 0001 — volumes not on the boot disk are mounted **read-only**
  and lose `kVisibleForWrite`. The boot disk is found from
  `/dev/block/by-name/userdata`; Linux gives every partition of one disk the
  same major, so a major comparison is enough. Fails open to stock behaviour.
- `frameworks/base` 0002 — no auto-mount of public volumes until boot
  completes. Free on this device: the fstab is entirely private partitions, so
  nothing we boot from is a public volume. A USB stick plugged in at boot will
  not auto-mount until tapped.

## Verify

- Build: `AOPCUIShared` in `out/.../aopc/`; SystemUI.apk regenerated.
- **Typecheck without the build.** `./tools/precheck.sh` only *lints* Kotlin —
  it never compiles it. `./tools/typecheck-aopc-ui.sh` compiles the module on
  its own with the same compiler, classpath and flags the build uses, which
  catches a type error in about ten seconds instead of after a full build. It
  reads what the last build left behind, so run `./build.sh android` once
  first.

  Two things catch people out if the script is written by hand. The classpath
  must come from `-Xbuild-file`, **not** `-classpath`: the `.rsp` holds
  space-separated paths that Soong's `GenKotlinBuildFileCmd` turns into the
  build file's `<classpath>` entries, and kotlinc never sees the `.rsp` —
  passing `-classpath` instead gives "unresolved reference 'android'". And
  `R.jar` is a build artifact from the last build, so it does not know about
  resources added since; the script generates a stub `R` from the live
  resource files instead, so a new string resolves and a misspelled one does
  not.

  A **dependency** added since the last build is missing from the classpath for
  the same reason. For a Soong source module the script adds the jar the build
  left behind; for a **prebuilt** — the androidx AARs in the SDK's maven
  repository — there is no jar until the module is built, so the script finds
  the artifact's generated `Android.bp`, reads its `aars`, and extracts the
  AAR's own `classes.jar` instead. That is what lets a new dependency be
  typechecked **before** the first build that would have installed it.
- QEMU: `./build.sh test` 13 passed / 0 failed, 1920×1080, `ui.png` shows the
  dock with Start left, QS last, no Google bar, no hotseat.
- Drawer: `adb shell input tap <start>`; must open, sit above the dock at 50%,
  and close on Win/Meta.
- QS tiles: open the Action Center and toggle Bluetooth / airplane mode /
  battery saver. Each must be visible in the **system UI itself** —
  `adb shell settings get global airplane_mode_on`, `dumpsys bluetooth_manager`,
  `dumpsys deviceidle` — not just changing its own label. A tile that toggles
  its own state and no system setting is the old no-op behaviour.
- Device: `./tools/test-aopc-ui.sh` covers the taskbar's buttons, navigation,
  the drawer, recents, the Action Center, the volume panel, the taskbar's
  settings panel, the calendar, the battery panel, the network panel, the
  pinned apps, the running-app rail, and the taskbar's hide-and-show and
  lock-screen behaviour. The panels are told apart by their own Compose test
  tags (`battery_panel_percent`, `calendar_grid`,
  `internet_dialog_title`), because every panel window is the same
  `com.android.systemui` package and the window list cannot say which one is
  on screen.
- Window caption: the focused window must carry a title bar with the three
  window buttons, Esc must turn a fullscreen app back into a window, and the
  Win key must bring the taskbar up with the drawer over a fullscreen app.
  The caption's own test tag is `window_caption_icon`.
- Cursor: `settings get system pointer_fill_style` must answer **6** on the
  dark shell and **0** on the light one (`pointer_stroke_style` answers **1**
  and **0** with them), and `logcat -s AOPCUICursor` must show the shell
  writing them when the theme changes. The cursor itself is on the DRM
  hardware plane, so **a screencap cannot show it** — the settings are the
  evidence.
- Known unverified: mouse pointer in QEMU (guest enumerates
  `QEMU QEMU USB Mouse` as `Sources: MOUSE`, but a visible pointer was never
  confirmed).
