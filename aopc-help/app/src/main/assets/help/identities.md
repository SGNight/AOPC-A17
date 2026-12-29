## What the identity is

The identity is the set of answers AOPC gives to an app that is allowed to have them. Three parts:

- **The property table**: the answers themselves: the model, the brand, the build, the chip, the graphics strings, and a long list of names that must not be there at all.
- **The app list**: the packages that carry the identity. Every other app gets AOPC's own answers.
- **The path policy**: the files and directories that are hidden from the apps on that list.

The identity is **not** a disguise for the whole machine. It is the layer that answers questions, and AOPC is an x86 PC running Android underneath it.

## The Device Manager

The page is under **More** in the library's menu. It shows two things at once: AOPC's own identity - the one it answers as today - and the **library** of identities you can use.

Every identity in the library says where it came from:

- **The port's own identity**: the default. It is what AOPC answers as, and **Revert to default** puts it back.
- **Ships with the app**: the ones that came with the Game Manager.
- **Yours**: the ones you made or imported.
- **Captured off a phone**: the ones read out of a real phone.
- **Made on this port**: the ones AOPC built for you.

The page shows each identity's own facts in rows: brand, manufacturer, model, the `device` field, product, board and platform, and the GPU's model and the GPU's name.

## Making a new identity

**New** makes one from the catalogue of real phones AOPC knows. The model's own names are taken from the catalogue, and the build layer is **made**: a new build ID, a new incremental and today's date, on a build that never existed. The result looks like a real phone but is not a copy of anyone's.

Every name in it is editable afterwards.

## Applying one

**Apply** installs the identity you have selected. The daemon reads the table, checks it against AOPC's own rules, merges AOPC's own hygiene into it - the names that must be absent stay absent - and installs the result.

> The identity is delivered **when the process is created**. An applied identity is
> in force at the **next start** of every app that carries it, not at the next
> reboot of the PC. An app that is already running keeps the answers it was
> started with.

**Revert to default** puts AOPC's own table back, and it is complete: the graphics configuration goes with it, so a game reads one consistent answer either way.

## What an identity cannot change

- **The Android version.** The framework does not let the property table write `Build.VERSION.SDK_INT` or `Build.VERSION.RELEASE`, so no identity can claim another Android version. The page says so, and the platform row shows AOPC's own.
- **The graphics version's number.** An identity owns the graphics vendor, the renderer and the tail of the version string. It does not own the number, because forcing the number is what breaks games that draw their own shaders.
- **A running app.** See above.

## The graphics half

An identity that names a GPU also has to write the graphics strings the game reads in its own process. That is a per-package configuration file, and the daemon projects it into the directory the graphics driver reads.

The file is yours, in your own folder:

```
/storage/emulated/0/aopc/<package>.conf
```

The identity's three lines replace the ones that are there, and every other option in the file - your own tuning - stays. That is what makes a revert complete.

## The chip half

An identity that claims a chip the guest's CPU file does not name needs a CPU file of its own, and the page says so when it happens. The file sits beside the identity in the app's own directory, and the identity travels with it: the export writes both into the one file, and the import reads both back.

## The boundary, and why it is there

**The app never writes AOPC's own table.** It writes a file of its own and asks the daemon to install it, and the daemon merges and refuses invalid input. That boundary is the reason a mistake in the app cannot cost you the identity, and it is why the table in `/data/aopc/identity/` belongs to AOPC and not to the app.

The same holds for the list: the app owns the list of packages, and AOPC owns the table they are answered from.

## The terminal route

Every one of these buttons is a request to the control daemon, and the daemon's socket can be spoken to directly. The article on the identity from the terminal gives the commands: reading the list, adding a package to it, installing a table of your own, and putting AOPC's own table back.
