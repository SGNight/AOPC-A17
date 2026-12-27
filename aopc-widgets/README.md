# AOPC Widgets

Four Launcher3 widgets for the AOPC desktop, in one app (`com.aopc.widgets`,
module `AopcWidgets`):

- **Calendar** — today's date and an event dot.
- **World Clock** — four cities (Bengaluru, London, New York, Tokyo), one at a
  time, sliding every 12 seconds.
- **Reminders** — up to three tickable items stored in the app's
  `SharedPreferences` as a JSON array.
- **Weather** — current conditions and the next four hours from Open-Meteo,
  using the machine's location or public IP to choose the place.

The desktop workspace starts empty; the widgets are added from the launcher's
widget picker. They are remote views inflated by Launcher3, so the app is
View-based (no Compose) and has one receiver per widget.

## Permissions and signing

The app is platform-signed and not privileged. It declares ordinary
permissions: `READ_CALENDAR` (calendar), `INTERNET`, `ACCESS_NETWORK_STATE`
and `ACCESS_COARSE_LOCATION` (weather). The default-permissions file grants
`READ_CALENDAR` and `ACCESS_COARSE_LOCATION`; without the calendar grant the
calendar widget still renders, just without the event dot.

## Layout

| Path | Responsibility |
|---|---|
| `app/src/main/java/com/aopc/widgets/AopcWidgetsProvider.java` | Shared shell, `RemoteViews` composition, broadcast `PendingIntent` helper. |
| `CalendarWidget.java` | Today's date; queries events overlapping today for the dot. |
| `WorldClockWidget.java`, `WorldClockService.java` | Flipper widget and its `RemoteViewsService` adapter. |
| `RemindersWidget.java` | List rendering and tick handling. |
| `WeatherWidget.java` | Place resolution, Open-Meteo fetch, cache and rendering. |
| `app/src/main/res/xml/aopc_widgets_info_*.xml` | Provider metadata, minimum sizes and 30-minute update period. |
| `app/src/main/res/values/`, `values-night/` | Tonal light/dark colour tokens and dimensions. |

## Build

```sh
./tools/stage-aopcwidgets.sh   # copy the app into android_17/vendor/aopc/aopcwidgets
./build.sh android             # shipping image build
```

The `aopc-widgets.mk` product makefile is inherited from `device.mk`.
The staged copy is generated and ignored; `./tools/precheck.sh` reports drift.

## License

[AOPC Non-Commercial Share-Alike 1.0](LICENSE) — source-available,
non-commercial, share-alike; not OSI open source.
