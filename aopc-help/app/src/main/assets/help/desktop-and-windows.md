## Where the shell lives

The AOPC UI is not an app you can open. It is compiled into SystemUI as a library, so the desktop shell — taskbar, drawer and panels — is part of the system and does not appear in the app list. Underneath it, AOSP Launcher3 is the HOME layer: it owns the wallpaper and the icons on it. The shell draws its own windows; there is no activity in it at all.

## The taskbar

Left to right:

1. **Start**, which opens the app drawer.
2. **One centred cluster**: your pinned apps, and immediately to their right the running apps.
3. **The tray**: battery, recents, notifications (the bell), the clock, and quick settings in the last slot.

What the icons do:

- **One icon per app, not one per window.** When an app has more than one window open, the icon carries the number of them, and an unread dot moves to the other corner so the two do not overlap.
- **Clicking a pinned app that is already running brings it to the front.** It does not launch a second window. Clicking a running app brings it forward as well, and clicking it again cycles through that app's windows.
- **The window that comes forward is the one you were looking at**, not the first one in the list.
- **The focused app** gets the primary colour under its icon and nearly the full width of it; the merely running ones get a muted bar. The pinned group keeps its own bar, which says "running".
- **The pointer is answered**: the icons grow a little under the mouse, and the pinned ones also show a tooltip with the app's name.
- **Pins persist.** Long-press a drawer tile to pin or unpin it; long-press a pinned icon and move it to reorder the cluster. A reorder never loses a pin.

## The app drawer

- Start opens a grid of every installed app, **five columns** wide and four rows tall. The rest scrolls.
- It sits above the dock, as tall as the search box and the four rows of apps it shows, and a click away closes it.
- The **Win key** opens it too, and the drawer is what holds the taskbar up: if the bar has hidden itself for a fullscreen app, the drawer is the way back.
- **An app can be put on the desktop.** Right-click a tile (or long-press it) and choose "Pin to desktop", or drag the tile out of the drawer with the mouse and let go outside it. The icon joins the ones on the wallpaper, on the first free spot.

## Windows

- The built-in panel is in **freeform**, so an ordinary app opens as a freeform window inside the "Desk" root task.
- A **game is launched fullscreen** instead. The shell puts the windowing mode into the launch itself, so the game never spends a frame inside a window and there is no after-the-fact flip to race its own start-up. This matters because a game measures its own screen: a freeform window is a different device from the full screen.
- A floating window carries a **thin caption strip** along its top edge — 36 dp tall — with the app's name and the window buttons. Maximize makes the window the whole display below the status bar; restore puts it back the way it was.
- The **right mouse button** opens a menu — on a drawer tile, on a running app's icon, on a pinned icon. It carries Maximize, Minimize and Close for the focused window, and the app's other windows in a list.

## The taskbar gets out of the way

- A fullscreen or maximised window **hides the taskbar**. There is no hover reveal and no edge strip: both were separate windows and they are gone.
- The taskbar **comes back by itself** when the app closes.
- The **lock screen never shows the taskbar** — it would sit on top of the keyguard.

## The Action Center

The bell in the tray opens the **Action Center**, a panel with two halves: your notifications on the left, and the quick settings on the right.

- The left half is your **notification list** — what the apps have posted. A **Clear all** button at the foot of the list dismisses them for real, so the stock shade shows the same.
- The tiles are the framework's own, so they change the system and not merely their own label: airplane mode, Bluetooth, rotation lock, battery saver, Wi-Fi, screen record, dark theme, cast, reduce brightness, and do-not-disturb, which the shell drives itself.
- **Eight of them are pinned to begin with**: Wi-Fi, Bluetooth, do-not-disturb, screen record, airplane mode, rotation lock, battery saver and dark theme. Cast and reduce brightness are in the catalogue as well, and the pencil adds them.
- **Night light and hotspot are not offered.** They are not tiles on this device, so the panel does not draw them dimmed and refuse the tap.
- The grid is **one grid** — four tiles to a row, and as many rows down as you have pinned. It sits at the **bottom of the panel**, directly above the brightness slider, and it grows upward as you pin more.
- A **pencil in the corner** opens an editor over the whole list of shortcuts.
- The **brightness slider** under the tiles moves the screen's own brightness. The **sound button in the taskbar** opens the stock volume panel, which carries volume only.

## The calendar panel

The shell carries a calendar panel with a **month grid**: a month header, previous and next month buttons, and a dot on the days that have an event in the device's calendar. It is one of the floating panels, so a click away closes it.

On this device the calendar provider holds **no calendars and no events**, so the grid shows no events until an app adds some.

## Notifications

- The **stock top bar is collapsed by default** on this port — the device's own overlay takes the status bar height to zero, and the clock lives in the taskbar's tray instead.
- A switch in the taskbar settings panel, "Stock notification shade", **brings the stock top bar back**. Then a pull-down from the top edge opens the stock notifications panel, which is a panel in the top-right corner, half the display in each axis — 960×540 on a 1920×1080 screen.
- The **lock screen** draws its own notification column on the right, 30% of the screen wide (576 px of 1920), and the clock stays in the middle.

## The overview

The recents button in the tray opens **Launcher3's own recents**: the stock Android 17 overview, with the open windows as small previews. AOPC's own overview screen was removed in October 2026, and there is now only one recents view.

## On a second monitor

The AOPC UI has **no per-display handling**. It is not expected to draw on a second monitor; what appears there is the stock SystemUI status bar. See the second-monitor article for what a second display does get.
