## What the identity is

The identity is the set of answers this port gives to an app that is allowed to have
them. Three parts:

- **The property table** — the answers themselves: the model, the brand, the build,
  the chip, the graphics strings, and a long list of names that must not be there at
  all.
- **The app list** — the packages that carry the identity. Every other app gets the
  port's own answers.
- **The path policy** — the files and directories that are hidden from the apps on
  that list.

The identity is **not** a disguise of the whole machine. It is the layer that answers
questions, and the port is an x86 PC running Android under it.

## The Device Manager

The page is under **More** in the library's menu. It shows two things at once: the
**port's own identity** — the one the port answers as today — and the **library** of
identities you can wear.

Every identity in the library says where it came from:

- **The port's own identity** — the default. It is what the port answers as, and
  **Revert to default** puts it back.
- **Ships with the app** — the ones that came with the Game Manager.
- **Yours** — the ones you made or imported.
- **Captured off a phone** — the ones read out of a real device.
- **Made on this port** — the ones this port built for you.

The page shows each identity's own facts in rows: brand, manufacturer, model, device,
product, board and platform, and the GPU's model and the GPU's name.

## Making a new identity

**New** makes one from the catalogue of real devices the port knows. The device's
own names are taken from the catalogue, and the build layer is **made**: a new build
id, a new incremental and today's date, on a build that never was on a shelf. The
result is a device that looks like a real one and is not a copy of anybody's.

Every name in it is editable afterwards.

## Applying one

**Apply** installs the identity you have selected. The daemon reads the table,
checks it against the port's own rules, merges the port's own hygiene into it — the
names that must be absent stay absent — and installs the result.

> The identity is delivered **when the process is created**. An applied identity is
> in force at the **next start** of every app that carries it, not at the next
> reboot of the device. An app that is already running keeps the answers it was
> started with.

**Revert to default** puts the port's own table back, and it is whole: the
graphics configuration goes with it, so a game reads one consistent answer either
way.

## What an identity cannot change

- **The Android version.** The framework does not let the property table write
  `Build.VERSION.SDK_INT` or `Build.VERSION.RELEASE`, so no identity can claim
  another Android version. The page says so, and the platform row shows the port's
  own.
- **The graphics version's number.** An identity owns the graphics vendor, the
  renderer and the tail of the version string. It does not own the number, because
  forcing the number is what breaks the games that draw their own shaders.
- **A running app.** See above.

## The graphics half

An identity that names a GPU also has to write the graphics strings the game reads
in its own process. That is a per-package configuration file, and the daemon
projects it into the directory the graphics driver reads.

The file is yours, in your own folder:

```
/storage/emulated/0/aopc/<package>.conf
```

The identity's three lines replace the ones that are there, and every other option
in the file — your own tuning — stays. That is what makes a revert whole.

## The chip half

An identity that claims a chip the guest's CPU file does not name needs a CPU file
of its own, and the page says so when it happens. The file sits beside the identity
in the app's own directory, and the identity travels with it: the export writes both
into the one file, and the import reads both back.

## The boundary, and why it is there

**The app never writes the port's own table.** It writes a file of its own and asks
the daemon to install it, and the daemon merges and refuses. That boundary is the
reason a mistake in the app cannot cost you the identity, and it is why the table in
`/data/aopc/identity/` is the port's business and not the app's.

The same holds for the list: the app owns the list of packages, and the port owns
the table they are answered from.

## The terminal route

Every one of these buttons is a request to the control daemon, and the daemon's
socket can be spoken to directly. The article on the identity from the terminal
gives the commands: reading the list, adding a package to it, installing a table of
your own, and putting the port's own table back.