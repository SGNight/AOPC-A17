# 23 — Widgets

`aopc-widgets` provides four Launcher3 widgets in package `com.aopc.widgets`
(module `AopcWidgets`): **Calendar**, **World Clock**, **Reminders** and
**Weather**. The desktop workspace starts empty; the widgets are available
from the picker (long press the wallpaper → Widgets). Existing desktops keep
any widget already placed until it is removed, since a default workspace is
only read when the launcher creates its database.

## How the widgets are built

A widget is a `RemoteViews` tree inflated by the launcher in the launcher's
own process. The app cannot hold live views or use Compose; it sends new
`RemoteViews` on updates and event broadcasts.

- `AopcWidgetsProvider` builds the shared shell (title, icon, empty body) and
  then adds the widget body with `addView()`. `RemoteViews` cannot inflate
  `<include>`, so the shell and body are separate layouts composed in code.
  The body container is cleared before each add because the launcher reuses
  the view tree across updates and `addView()` appends.
- One receiver per widget is registered with `android.appwidget.provider`
  metadata (`res/xml/aopc_widgets_info_*.xml`). All four set
  `updatePeriodMillis=1800000` (30 minutes, the platform minimum) and
  `resizeMode="horizontal|vertical"`.
- Interaction broadcasts use `PendingIntent`s with a unique data URI
  (`com.aopc.widgets://<action>/<widgetId>/<index>`) so rows do not collapse
  into one intent.
- Colours are fixed tonal tokens in `res/values/colors.xml` and re-derived for
  dark mode in `res/values-night/colors.xml`; text roles clear 4.5:1 against
  the opaque surface. Any colour set from Java is set on every update because
  the launcher reuses views.

The default workspace
(`device/aopc/aopc_ui_overlay/res/xml/default_workspace_6x5.xml`) seeds no
widgets. The launcher grid is doubled from 6×5 to 12×10 cells, and widget
spans come from `targetCellWidth`/`targetCellHeight` in the provider info;
`minWidth`/`minHeight` set the resize floor.

## The widgets

| Widget | Target cells | Minimum | Behaviour |
|---|---|---|---|
| Calendar | 1×1 | 75×65 dp | Today's day number, weekday, month and year; a dot if an event overlaps today. |
| World Clock | 1×1 | 100×65 dp | One of four cities at a time; slides every 12 s with a flipper. |
| Reminders | 1×2 | 90×110 dp | Up to three rows from shared `SharedPreferences` JSON; tick boxes toggle and re-render all instances. |
| Weather | 1×2 | 110×75 dp | Current temperature/condition and the next four hourly readings. |

### Calendar

`CalendarWidget` shows today's date and a dot when a calendar event
**overlaps** today (including events that began earlier). It queries
`CalendarContract` events for the day; `READ_CALENDAR` is a normal permission
granted by the default-permissions file. If the permission is refused, the
date still renders without the dot. All-day events are stored as UTC midnight
and may dot the previous day west of UTC; recurrence is not expanded.

### World Clock

`WorldClockWidget` hosts an `AdapterViewFlipper` with `autoStart` and
`flipInterval=12000`; the city faces are supplied by `WorldClockService`
(`RemoteViewsService`, bound with `BIND_REMOTEVIEWS`) from the zones
`Asia/Kolkata`, `Europe/London`, `America/New_York` and `Asia/Tokyo`. Each
face uses a `TextClock` set to the city zone plus an offset from the device's
zone calculated at update time. The local city gets the accent styling, set on
every face each update.

### Reminders

`RemindersWidget` stores up to three items in `SharedPreferences` (`reminders`,
key `items`) as `[{text, done}, …]`. There is no editor UI yet; tick toggles
update the store and refresh every widget instance.

### Weather

`WeatherWidget` fetches Open-Meteo (`current` plus hourly temperature,
`forecast_days=1`) after resolving the place in this order:

1. Device location from `LocationManager` if a fix exists and the app has
   permission.
2. Public-address geolocation via `https://get.geojs.io/v1/ip/geo.json`.
3. The last resolved place cached in `SharedPreferences` (`weather`).

Without a place the widget renders nothing. The latest reading is cached with
its coordinates; a reading more than ~11 km (`PLACE_EPSILON = 0.1` degrees)
from the current place is discarded. If the network fails, the cached reading
is shown with `Last reading: …` once it is older than two hours
(`STALE_MS`), otherwise `Updated …`. Fetch errors are rendered as text, not
thrown. Network work runs off the main thread through `goAsync()`.

## Permissions and packaging

`AndroidManifest.xml` declares `READ_CALENDAR`, `INTERNET`,
`ACCESS_NETWORK_STATE` and `ACCESS_COARSE_LOCATION`. The app is
platform-signed (`certificate: "platform"`) but not privileged, so there is
no privapp allowlist entry. `device/aopc/aopc/permissions/aopc-default-permissions.xml`
grants `READ_CALENDAR` and `ACCESS_COARSE_LOCATION`.

Source lives at `aopc-widgets/`, staged into
`android_17/vendor/aopc/aopcwidgets/` by `tools/stage-aopcwidgets.sh` and
included through `device.mk` → `aopc-widgets/aopc-widgets.mk`. The staged copy
is generated and gitignored; precheck reports drift.
