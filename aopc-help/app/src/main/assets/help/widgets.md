## The four widgets

There are four widgets, and they live in one app that the launcher hosts:

- **Calendar** — today's date: the day as the one number the card is about, the weekday, the month, and a dot when the day has an event.
- **World Clock** — one city at a time, with its time and its offset from your own zone, sliding to the next city every twelve seconds.
- **Reminders** — a short list of things to do. The tick boxes work.
- **Weather** — a city, its temperature, the condition, and the hours ahead.

## Adding and removing them

**The desktop starts empty.** The wallpaper is the wallpaper, and the widgets are one long press away.

1. Long-press the wallpaper.
2. Choose **Widgets**.
3. Pick the widget and place it.

To take one off the desktop, remove it the way you would remove any launcher widget. If you would rather go back to an empty desktop in one step, clearing the launcher's own data makes it read the default workspace again — and the default workspace is empty.

Each widget is **one cell wide**, and the calendar and the world clock are one cell tall as well. The grid is twice as dense as it was, so every widget is half the size it used to be. A widget that is already on the wallpaper keeps the size it was placed at: take it off and put it back, or drag it to a new size. The bottom row of the desktop is left free, because the taskbar lives there.

## What each one needs

- **Calendar** reads the device's calendars, so it asks for calendar access — which the port grants it by default. Without that grant the widget still draws: it shows the date and leaves out the event dot.
- **Weather** is the only one that needs the network. It has no account and no key of its own. The place comes from the machine itself: its own location when it has one and the widget is allowed to ask, otherwise the place the machine's public address resolves to, otherwise the last place it found. **On this port the network location provider is off and the passive provider has never seen a fix, so the location route does not fire — the public address is what answers.** Without a place the widget shows nothing at all: no dash and no message, because a reading for the wrong city is worse than no reading.
- **Reminders** needs nothing, but there is **no editing screen yet**. The list is changed with its tick boxes and nothing else.
- **World Clock** needs nothing either.

## When the weather service misbehaves

The failure is shown, not thrown — an exception inside a widget takes the launcher down with it.

- The status line reads **"Can't reach the weather service"** when the service cannot be reached, and **"The weather service sent an error"** when it answers with something that is not a reading.
- The reading is **cached**, so a widget that cannot reach the network shows the last reading and says when it was taken. After two hours the line changes from "Updated 12:45" to "Last reading: 12:45", because a reading that old is not today's weather.
- The cache belongs to a place. A reading taken more than about eleven kilometres from where the machine now is is not shown, so moving to the next town does not leave you looking at the old town's forecast.

## What you can change about the desktop

The desktop is made of two layers. **Launcher3** owns the wallpaper and the icons on it. The **AOPC shell** draws the taskbar, the drawer and the panels over the top.

- **The dock**: long-press a drawer tile to pin or unpin it, and long-press a pinned icon and move it to reorder. The taskbar settings panel has a button that puts the factory defaults back at the front of the dock without touching the pins you made yourself.
- **Dark theme**: there is a tile for it in the Action Center, and it changes the system rather than only its own label.
- **Widgets**: their light and dark looks are two separate sets of colours rather than one inverted into the other, so they follow the system's light or dark setting.

## Not yet

- **Nothing about the current widget change has been run on a device.** The code was compiled against the platform's own libraries, which catches API mistakes and says nothing about how a widget looks. What still needs a device: that a widget added from the picker comes out one cell wide, that the calendar's event dot appears once the permission is granted, that the world clock slides and shows the right time, that a tick box toggles only its own row and survives a reboot, and that the weather widget renders with the network up and shows nothing with it down.
- On this device the **calendar provider holds no calendars and no events**, so the calendar widget's event dot has nothing to show until an app adds some.
