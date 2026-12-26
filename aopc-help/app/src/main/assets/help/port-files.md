## A map of the port's own files

The port keeps its own state in a few places, and every one of them is worth knowing
by heart before you change anything. All of them are root-owned, and all of them are
under `/data`, which is the user data partition.

## The port's own area: `/data/aopc`

This is the port's own directory. It is not the system's and it is not an app's.

```
/data/aopc/identity/      the identity: the table, the app list, the uids, the run log
/data/aopc/dric/          the graphics configuration Mesa reads, one file per package
/data/aopc/control.sock   the control daemon's socket
/data/aopc/control.uids   who may talk to the daemon
```

Nothing here is written by an app directly. The daemon owns it, and the daemon is
root.

## The logs the port keeps for you

```
/data/local/tmp/bootlog.txt      the system log
/data/local/tmp/kmsg.txt         the kernel log
/data/local/tmp/props.txt        the graphics state and the properties it read
/data/vendor/pc/pstore.txt       the kernel panic of the last boot
```

The first two have the previous boot beside them (`bootlog.prev.txt`, `kmsg.prev.txt`).
These are written on every boot, which means they are there even when the port never
reaches the desktop.

## The crash records

```
/data/tombstones/            one file per native crash
/data/system/dropbox/        one file per system-process crash
```

The tombstones are the native crashes; the dropbox is the framework's own history of
the system process and of the apps.

## Your own folder: `/storage/emulated/0/aopc`

This is the one folder on the device that is yours. It is what a file manager opens,
what the Game Manager exports into, and what the port's own tools read.

```
/storage/emulated/0/aopc/               your own copies
/storage/emulated/0/aopc/*.conf         the graphics configuration, one file per package
/storage/emulated/0/aopc/aopc-identities.env   the exported identity library
/storage/emulated/0/aopc/logs/          the logs you saved
```

The `.conf` files are the ones the system projects into `/data/aopc/dric/`, which is
where the graphics driver reads them. A game reads its own file at its next start.

## The Game Manager's files

The app is `com.aopc.keymapper`, and its own directory holds everything it owns:

```
/data/data/com.aopc.keymapper/files/maps/<package>/desktop.json   a game's keyboard layout
/data/data/com.aopc.keymapper/files/maps/<package>/gamepad.json   a game's gamepad layout
/data/data/com.aopc.keymapper/files/keymaps.json                  the fetched catalogue of layouts
/data/data/com.aopc.keymapper/files/identities/<name>.env         an identity's property table
/data/data/com.aopc.keymapper/files/identities/<name>.cpuinfo.txt the guest CPU file beside it
/data/data/com.aopc.keymapper/files/mapper-crash.log              the overlay's own crash trace
/data/data/com.aopc.keymapper/shared_prefs/games_manager.xml      the mouse's own settings
```

## The desktop's files

The desktop shell is part of the system's own window process, so its settings live in
that process's own data directory:

```
/data/user/0/com.android.systemui/shared_prefs/aopc_taskbar_pins.xml   the dock's order
/data/user/0/com.android.systemui/shared_prefs/aopc_taskbar_ui.xml      the taskbar's own settings
```

The wallpapers are a separate app, `aopc-widgets`' sibling, with its own directory
and its own picture picker.

## The system's own copies

Three files in the image are the **source** of what runs, and the system copies them
into place at every boot:

```
/system/etc/aopc/identity.env      the property table
/system/etc/aopc/identity.apps     the first app list
/system/etc/aopc/policy.paths      the path policy
```

A change to the image's own copy is a change to the image: it survives a wipe of the
user data, and it does not survive a change of the image.

> **The rule underneath all of it.** The system's own files are refreshed at every
> boot, and the port's own directory is not yours to edit by hand. Change your own
> copy in `/storage/emulated/0/aopc`, and let the system's own tools — the Game
> Manager, the control daemon — install it. A hand edit in `/data/aopc` is a change
> that the next boot erases.