# The wallpaper widgets

Four macOS-style widgets on the wallpaper: a **calendar**, a **world clock**, a
**reminders** list and a **weather** reading. They live in one app,
`com.aopc.widgets`, and the launcher hosts them.

They are **not** on the wallpaper any more. The desktop starts empty: the
default workspace
(`device/aopc/aopc_ui_overlay/res/xml/default_workspace_6x5.xml`) seeds
nothing, so a fresh install is a clean desktop with the wallpaper on it. The
four cards were the only thing on the desktop, and they took the space the
desktop did not have — a calendar with one number in the middle of it, a
reminders list with one row — and the world clock could not even load.

The widget picker is still reachable (long press the wallpaper → **Widgets**),
which is where they belong now: put where the user wants them, not where a grid
put them. The providers are still installed and a widget added from the picker
still works.

A default workspace is only read when the launcher **creates** its database, so
a desktop that already carries the widgets keeps them until they are taken off
it — by hand, or by clearing the launcher's data, which makes it read the
default workspace again.

## What they are made of

A widget is not an app window. The launcher inflates a `RemoteViews` in **its
own** process, and the widget can only change it by sending new `RemoteViews`
back. That has three consequences that shape the whole thing:

- **No Compose.** A widget's public API in this tree is View based, and there is
  no material module in it to build a Compose widget with. Plain Views and
  `RemoteViews` only.
- **No `<include>`.** `RemoteViews` cannot inflate an `<include>` tag, so the
  shared shell and each widget's body are two `RemoteViews` that are put
  together in code (`AopcWidgetsProvider.buildShell` plus `addView`).
- **No live views.** Anything that has to keep ticking on its own has to be
  something the framework ticks. That is why the world clock's times are
  `TextClock`s.

The design tokens are in `aopc-widgets/app/src/main/res/values/`: a Material You
tonal palette spelled out by hand (there is no material library to ask), taken
from the platform's own Android 16 widgets — a pale sage card, a darker sage for
the pills inside it, near-black green text, and one green for the number a widget
is about.

The shape matters as much as the colour: the card is a **pill** (28dp radius, no
outline), anything inside it that is a row, an hour or a city is a smaller pill
(`AopcWidgetPill`), and every text block is a **small bold muted label over a
bold value** (`AopcWidgetLabel` / `AopcWidgetValue` / `AopcWidgetDisplay`). The
previews in `res/layout/*_preview.xml` use the same styles, so the widget picker
shows what the desktop will.

The dark scheme is a second token set in `values-night/colors.xml`, **not an
inversion**: the card stays a surface (very dark, low chroma green), the text
roles stay light, and `aopc_widget_primary` flips to a light green because it has
to carry on a dark card. Every role clears 4.5:1 against the surface in both
schemes. The layouts reference the colours by name, so nothing else changes when
the user toggles night mode — and a colour the widget sets from Java is set on
**every** update, on the non-matching branch too, because the launcher reuses the
view tree.

Each widget declares its honest minimum size and resize floor in
`res/xml/aopc_widgets_info_*.xml` rather than shipping compact layout variants:
`RemoteViews` has no measurement API, so a widget cannot know how small it has
been made. Those dp floors are the **resize minimum**. The size a widget
actually gets is its **span** — `targetCellWidth` by `targetCellHeight` cells —
and the launcher turns the floors into spans with the real cell size and clamps
them to the default span, so a floor can never make a widget unplaceable — it
only stops the launcher shrinking it into clipped content.

## The four widgets

| Widget | What it shows |
|---|---|
| **Calendar** | Today's date: the day as the one number a card is about, the weekday, the month, and a dot when the day has an event in the device's calendar. |
| **World Clock** | One city at a time — its time and its offset from the device's own zone — sliding to the next every twelve seconds. |
| **Reminders** | A short list of things to do. The tick boxes work. |
| **Weather** | A city, its temperature, the condition, and the hours ahead. |

All four are **one cell wide** now, and the world clock and the calendar are one
cell tall as well. A widget's size on the desktop is the span the launcher
gives it — `targetCellWidth` by `targetCellHeight` cells — and not the dp floor
in the provider info, which is only how far the launcher may shrink it. The
two are easy to confuse, and the wrong one is easy to believe is the right one.

The grid's cell pitch on this desktop was 554 px and a widget is inset about
50 px on each side, so one cell was a **453 × 150 px** card and two cells were
1007 px wide. The world clock and the calendar were two cells wide, which is
half the screen: the clock's four city pills were rowed across it and the
calendar's month grid filled it. The reminders and the weather were already one
cell wide.

**The grid is twice as dense now, so every widget is half the size.** The
launcher's `6_by_5` profile was 6 columns by 5 rows; it is **12 by 10**, with the
cell's minimum size halved to match (102×120 → 51×60 dp). A widget's span is
unchanged — the reminders and the weather are still two cells wide, the world
clock and the calendar still one — so each of them is **half the width and half
the height** it was. The database file is still `launcher_6_by_5.db`, so the
workspace that is already on the wallpaper survives the change; only the cell
pitch moves.

The provider infos' dp floors were halved with it (the calendar 150×130 → 75×65 dp,
the reminders 180×220 → 90×110, the weather 220×150 → 110×75, the world clock
200×130 → 100×65), because the floor is what the launcher turns into a span: a
floor wider than the new cell would push the widget back to two cells and undo
the halving. The **type scale inside the widgets was not halved** — a 6.5 sp
label is unreadable, and the widgets say less rather than say it small.

**A widget that is already on the wallpaper keeps the span it was placed at.**
The provider info does not resize it: the widget has to be taken off the
wallpaper and put back, or dragged to the new size by hand.

### The calendar shows today, not the month

The month grid was three quarters of the card and said less than the lock
screen already says. What is left is the **today**: the day as the number the
card is about, the weekday under it, the month under that, and the event dot —
the one thing a date-only card can still say about the day.

The dot is the one query left from the grid: `onUpdate` runs on the main
thread, and a query per day was an ANR waiting for a calendar with events in
it. Now it is one day, one query, and it asks for the events that **overlap**
the day rather than the ones that start on it, so an event that began yesterday
evening and runs into today still dots today. Its limit is worth knowing: an
all-day event is stored at UTC midnight and can land on the previous day west
of UTC, and a recurring event is dotted only at its first instance.
`CalendarContract.Instances` is the API that expands that last one, and it is
the upgrade if those dots ever matter.

### The world clock shows one city, and slides to the next

Four cities side by side in half the screen meant four pills, none of them
wide enough to read as a clock. The widget shows **one city** now, filling the
card, and slides to the next every twelve seconds.

The card is one cell — 453 × 150 px before the grid was doubled, half of that
after — and the pill inside it is centred in what the title row leaves. That is
not automatic: the flipper puts each city in its own frame, and a frame puts a
child that does not ask for a gravity in the top corner, so the face asks for
`layout_gravity="center"` by name. The card's floor was 130 dp, not 120: the
pill needs about 76 dp of height and the card's own padding, title row and gap
take another 48 dp of it, and a 120 dp card would clip the offset under the
time. The floor is **65 dp** now, with the grid — and the content still wants
the height it wanted, so the world clock's card is the one that will be tightest
in the smaller cell. That is the one thing in this change that a device has to
confirm.

The slide is an `AdapterViewFlipper`: `android:autoStart`, `android:flipInterval`
and the in/out animations are all XML attributes on it, so the flipper animates
itself with no help from the widget. A flipper is a **collection widget**, and
a collection widget in a `RemoteViews` is filled by an adapter over a
**service** — `WorldClockService` — not by `addView()`. That is why the city
views are built in the service and not in the provider: the flipper asks for
them one at a time as it scrolls, and the provider is not running by then.

The service is bound with `BIND_REMOTEVIEWS`, a signature permission, so only
the system can fill the widget with its own views.

### The world clock's times

Each face is a `TextClock` told which zone to show, so what it shows is the time
of day there, and it keeps ticking between the widget's updates. It is not a
`Chronometer`: a Chronometer shows the time *elapsed* since a base, and its
format string is applied to that elapsed value, so `HH:mm` comes out literally as
`HH:mm`.

The offset next to it is the city's offset from the **device's** zone, computed
from the zone rules at the moment of the update. That is the one thing that
needs the update: a zone that changes its offset (daylight saving) shifts the
clock face by an hour until the next update catches up. The widget updates
every 30 minutes, which is also the shortest period the platform allows.

The face is built in the **service**, not in the provider, because the flipper
asks for the next city as it slides and the provider is not running by then.
The city's own zone is the one worth emphasising: it is the one the user is in,
and the reference's widget set does the same thing, one accent card among
neutral ones. The background and the colours are set on *every* face, not only
on the local one, because the launcher reuses the views between updates and a
face that was the accent would keep the accent after the user travels into
another zone.

### The reminders list

The list lives in the provider's own `SharedPreferences`, as a JSON array of
`{"text": ..., "done": ...}`. There is **no editing screen yet**, so the list
is only changed by the tick boxes — but the storage is the shape an editing
screen would use.

The tick boxes work through a `PendingIntent` that carries the provider's
receiver. The intent's data URI is unique per row: without that, every tick
box in the widget collapses into one intent and toggles the same item. That is
the classic `RemoteViews` bug.

### The weather widget

The only one that needs the network. The source is **Open-Meteo**, which needs
no account and no key — a widget that needs a key is a widget that stops
working the day the key expires. Its terms are CC BY 4.0, with a free
non-commercial tier, which is what this port is.

The city is **not fixed in the code any more**. It was Bengaluru, which made
the widget wrong for everyone who is not in Bengaluru. The place comes from the
machine now:

- the machine's own **location**, when it has one and the app is allowed to ask
  (`ACCESS_COARSE_LOCATION`, granted by the port's default permission grants
  next to the calendar's). On this port the network location provider is off
  and the passive provider has never seen a fix, so this path does not fire
  today;
- otherwise the place the machine's **public address** resolves to, through
  `get.geojs.io`: keyless, HTTPS, and it answers with the coordinates and the
  city of the address the request came from;
- otherwise the place that was found last time, so a network that is down does
  not throw the reading away.

**Without a place the widget shows nothing.** No dash, no message: a reading
for the wrong city is worse than no reading, and a widget that shows the
weather of somewhere else is a widget that is lying.

**The service's failure is shown, not thrown.** When the weather service cannot
be reached the status line says "Can't reach the weather service"; when it
answers with something that is not a reading, "The weather service sent an
error". That error is *rendered* and not raised: an exception in a widget takes
the launcher down with it.

The reading is **cached**, so a widget that cannot reach the network shows the
last reading and says when it was taken. A widget that renders nothing is
indistinguishable from a broken one. After two hours the same line changes from
"Updated 12:45" to "Last reading: 12:45": a reading that old is not today's
weather, and a widget that keeps saying "Updated" is lying. The network work
happens off the main thread, with `goAsync()`.

The cache belongs to a place: the reading is stored with the coordinates it was
taken at, and a reading taken somewhere else (more than about eleven kilometres
away) is not shown. A machine that moved to the next town does not keep showing
the old town's weather.

`updatePeriodMillis` is 30 minutes on all four: the platform clamps anything
shorter to 30 minutes anyway.

## The calendar permission

The calendar widget reads the device's calendars, so it declares
`READ_CALENDAR`, which is granted to it in the port's default permissions
file (`device/aopc/aopc/permissions/aopc-default-permissions.xml`).

Without the grant the widget still renders: it catches the refusal and shows
the date without the event dot.

## The app

| | |
|---|---|
| Sources | `aopc-widgets/` at the repo root — the only copy that is in git |
| Staged to | `android_17/vendor/aopc/aopcwidgets/` by `tools/stage-aopcwidgets.sh` |
| Module | `AopcWidgets`, an `android_app` signed with the platform key |
| Product wiring | `aopc-widgets/aopc-widgets.mk`, included from `device.mk` |

The app is signed with the platform key because it reads the calendar. It is
deliberately **not** privileged: `READ_CALENDAR` and `INTERNET` are ordinary
permissions, and a privileged app without an allowlist entry fails the
manifest check. There is no privapp allowlist entry.

One receiver per widget: a receiver carries exactly one
`android.appwidget.provider` metadata entry, so a package that offers four
kinds of widget needs four receivers. They share their code through
`AopcWidgetsProvider`.

## The seed

The widgets are bound into the seeded workspace, so they are there on a fresh
install. That is `<appwidget>` entries in the port's own launcher overlay
(`device/aopc/aopc_ui_overlay/res/xml/default_workspace_6x5.xml`) — the
overlay already overrides every grid variant, and only the 6x5 one is seeded,
because that is the grid this device's 1920×1080 desktop layout uses.

`x` and `y` are counted from the bottom right, so `x=2 y=3` is the top left
corner of the four leftmost columns. The bottom row is left free: the taskbar
lives there.

## What is not verified

**Nothing here has been built or run on a device.** The Java was compiled
against the platform jar, which catches API mistakes but says nothing about
how the widgets look. The grid was measured on the running port (a cell is
453 × 150 px), and the sizes in the provider info were read against it, but
nothing of this change has been on a device. The things that still need one:

- that the widgets appear on the wallpaper on a fresh install
  (`adb shell pm clear com.android.launcher3`),
- that a widget added after this change comes out one cell wide, and that the
  old instances can be taken off the wallpaper and put back at the new size,
- that the calendar's event dot shows up with the permission granted,
- that the world clock slides to the next city, and that the faces show the
  right times — **check against the real time**, because a hardcoded offset
  only shows up at a daylight-saving boundary,
- that a reminders tick box toggles **only that row**, and that the state
  survives a reboot,
- that the weather widget renders with the network up and its "no reading yet"
  state with the network down (`adb shell svc wifi disable`),
- that the dark scheme is the tonal one, not a fallback
  (`adb shell cmd uimode night yes`),
- that the cards still fit at font scale 1.3
  (`adb shell settings put system font_scale 1.3`, then back to `1.0`), and
- that the widget picker's previews look like the widgets.
- **that the doubled grid does what it is supposed to do.** The launcher keeps its
  workspace database (`launcher_6_by_5.db`), so the grid change is a *density*
  change and not a new workspace — but the launcher may migrate the workspace on
  the first boot with the new grid, and the desktop icons are hidden behind the
  aopc-ui shell, so the first thing to look at is whether the icons are still
  where they were. The cells are half the size, and the widget content was **not**
  scaled with them: a card that clips is a card that has to be re-laid out.
