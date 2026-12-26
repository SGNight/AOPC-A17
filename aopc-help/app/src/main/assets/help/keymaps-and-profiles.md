## A layout is a file

Every game's layout is a **file**, and the file is the whole truth: there is no
membership list to keep in step, which is why the state chip on the tile and the
file can never disagree.

Each game has two slots:

- **desktop** — for a keyboard, a mouse and a touchpad. The file is `desktop.json`.
- **gamepad** — for a gamepad. The file is `gamepad.json`.

They live under the app's own directory:

```
/data/data/com.aopc.keymapper/files/maps/<package>/desktop.json
/data/data/com.aopc.keymapper/files/maps/<package>/gamepad.json
```

The `<package>` is the game's own package name, for example `com.rovio.baba`.

## The catalogue of presets

A game with no layout of its own falls back to the catalogue's **default** entry,
which carries eight working controls: the WASD stick, F for attack, the mouse's
fire, the look and the zoom.

The catalogue is two files:

- the copy that **ships with the app**, which is always there;
- the copy that was **fetched or imported**, in `files/keymaps.json`, which replaces
  the shipped one when it is there.

The library screen has three buttons for it:

- **Fetch** downloads a catalogue and checks it whole before it replaces the old
  one. A download that fails or a catalogue that does not validate leaves the
  previous one in place.
- **Import** takes a catalogue from a file you choose, and it is checked the same
  way. A file that is not a catalogue is refused.
- **Reset** throws the fetched copy away and goes back to the shipped one.

## Backing a layout up by hand

The app has no "export this layout" button, so the terminal is the way. Copy the
file out, and **compare the checksums** — a copy that silently did not happen is the
failure that costs the most:

```
su 0 sh -c 'md5sum /data/data/com.aopc.keymapper/files/maps/com.rovio.baba/desktop.json'
su 0 sh -c 'cp /data/data/com.aopc.keymapper/files/maps/com.rovio.baba/desktop.json /storage/emulated/0/aopc/baba-desktop.json'
su 0 sh -c 'md5sum /storage/emulated/0/aopc/baba-desktop.json'
```

The two digests must be the same. To put it back:

```
su 0 sh -c 'cp /storage/emulated/0/aopc/baba-desktop.json /data/data/com.aopc.keymapper/files/maps/com.rovio.baba/desktop.json'
su 0 sh -c 'md5sum /data/data/com.aopc.keymapper/files/maps/com.rovio.baba/desktop.json'
```

The digest after the copy must be the digest before it. **Copying a file is not
proof that the copy happened**, and the check is one command.

## The identities

The library of identities is a second set of files, one per identity:

```
/data/data/com.aopc.keymapper/files/identities/<name>.env
/data/data/com.aopc.keymapper/files/identities/<name>.cpuinfo.txt
```

The `.env` file is the identity's property table; the `.cpuinfo.txt` is the guest
CPU file that goes with it, so that an identity which claims a chip the guest does
not name is still a whole identity.

The **Device Manager** page has two buttons for the whole set:

- **Export all** writes every identity — the port's own, the ones that ship with
  the app, and the ones you made — into one file at
  `/storage/emulated/0/aopc/aopc-identities.env`.
- **Import all** reads that file back, and checks every identity in it against the
  port's own rules before it keeps any of them. An identity that fails the check is
  not written, and the page says how many came in.

The file is plain text and it is worth opening once, because it is how the whole set
travels to another machine:

```
# aopc identity library: 1
# identities: 3
#
@identity oneplus-hd1907
# name: oneplus-hd1907
ro.product.model=HD1907
...

@cpuinfo samsung-s22-ultra
Hardware : Qualcomm Technologies, Inc SM8450
```

An `@identity` block is the property table of one identity, and an `@cpuinfo` block
is the guest CPU file that goes with it. A file with no marker in it is a single
identity, and it still reads.

## The mouse's own settings

The mouse's density and its inversion are **the mouse's**, not a game's, so they
live in the app's own preferences and not in a layout. They are on the overlay's
**Mouse sensitivity** sheet, and the file is:

```
/data/data/com.aopc.keymapper/shared_prefs/games_manager.xml
```

The density is the one number you have to give the system: the framework has no way
to know how many dots your mouse counts in an inch.

## The graphics configuration of a game

A game's graphics identity is a third file, and it is **not** in the app's
directory: it is in your own folder, one file per package.

```
/storage/emulated/0/aopc/<package>.conf
```

The port's daemon projects those files into `/data/aopc/dric/`, which is the
directory the graphics driver reads, because a game cannot open the shared storage
without a permission and it can open the port's own directory. The game reads its
own file at its next start.

The three lines an identity owns in that file are the graphics vendor, the renderer
and the tail of the version. Everything else in it is yours, and it stays yours
when the identity is applied.