# Games Manager and the identity

`aopc-keymapper` is the player-facing control surface for the identity. It
does four things:

1. owns which installed packages carry the identity (`identity.apps`);
2. shows the current property table and the device profile list;
3. asks the root control daemon for operations the app cannot perform itself;
4. writes per-package Mesa GL/Vulkan identity configs for armed games.

It never writes `identity.env` directly and never keeps the authoritative
property table in its own storage.

## Ownership split

| file / path | owner | app access |
|---|---|---|
| `/data/aopc/identity/identity.apps` | Games Manager (player) | read and write through daemon `READ` / `WRITE` |
| `/data/aopc/identity/identity.env` | image/daemon | read through daemon; writes refused by daemon |
| `/data/aopc/identity/applied.env` | daemon | daemon-only saved applied profile |
| `/data/aopc/identity/identity.uids` | daemon | generated from package list and app list |
| `/data/user/0/com.aopc.keymapper/files/identities/` | Games Manager | local profile files and applied tables |
| `/storage/emulated/0/aopc/*.conf` | player / Games Manager | user-editable drirc configs through daemon |

The app has no direct write access to `/data/aopc` (appdomain has read-only
access there) and cannot read `/storage/emulated/0/aopc` without a storage
permission, so all operations on those paths go through the control daemon.

## Client classes

### `Identity.kt`

Document and validation rules for the package list. It has no `Context` or
framework dependency, so the offline test runner can verify it.

- format: one package name per line; `#` comments and blank lines ignored;
- allowed name characters: letters, digits, `.` and `_`;
- limit: 1 MiB;
- writes the header `# the packages that carry the identity`;
- reads `identity.env` only to display the current model/brand identity line.

The package list is written wholesale after adding or removing one package,
preserving all other entries.

### `ControlClient.kt`

Unix-domain client for `/data/aopc/control.sock` using `LocalSocket`. Each
request uses a new connection; the daemon handles one request per connection.

| call | verb | deadline |
|---|---|---|
| `daemonUp()` | `PING` | 2 s |
| `read(path)` | `READ` | 2 s |
| `write(path, body)` | `WRITE` | 2 s |
| `list(dir)` | `LIST` | 2 s |
| `close(pkg)` | `CLOSE` | 2 s |
| `clear(pkg)` | `CLEAR` | 10 min |
| `apply(path)` | `APPLY` | 2 s |
| `revert()` | `REVERT` | 2 s |
| `restartDaemon()` | set `ctl.restart` to `aopc-control` | 2 s |

The 10-minute clear timeout exists because the daemon waits for `pm clear`
to finish deleting downloaded game data. A 2-second timeout on ordinary
requests protects the UI thread from a wedged or full-backlog daemon; each
request runs on a worker thread whose deadline closes the socket.

`restartDaemon()` is init's control interface, used when the daemon is not
answering. Under the current permissive SELinux policy it is allowed; the
sepolicy files also carry the intended `aopc_keymapper` domain rules.

### `ControlWire.kt`

Implements the daemon protocol: status line, length line, body. Every reply
has a length line, including empty bodies.

### `ProfileLibrary.kt`, `IdentityProfile.kt`, `IdentitySet.kt`

- Built-in profiles ship as assets under `assets/identities/*.env` (with
  optional `.cpuinfo.txt`). They are copied once into the app's
  `files/identities/` directory.
- Player profiles and imported profiles live in the same directory.
- `IdentityProfile` renders a profile's facts into a full property table based
  on the image's current `identity.env`, validates changed device names and
  computes fingerprints.
- Profile facts cover brand, manufacturer, model, device, product, board,
  platform, SoC, GPU/GL strings, display series, build id, incremental,
  security patch and build date.
- Several properties are deliberately immutable in a profile:
  `ro.build.version.all_codenames` (platform APEX compatibility) and
  `ro.product.locale` (the user's language).
- `IdentitySet` imports/exports all profiles plus CPU bodies as one
  `aopc identity library: 1` document.
- Applying writes the built table to
  `files/identities/<name>.applied` (not `.env`, so it is not treated as a
  profile) and passes that path to the daemon's `APPLY`.
- Revert calls daemon `REVERT`, then rereads the restored table and rewrites
  the default GPU configs.

### `DeviceCatalog.kt`

Provides the built-in default (Samsung Galaxy Tab S9 Ultra, SM-X910) and the
device templates used to create a new identity: OnePlus 15, Samsung Galaxy S22,
Samsung Galaxy Z Fold3 and Xiaomi 14 Pro. A new profile starts from the image
table and moves only documented device/build names.

### `IdentityDric.kt`

Builds per-package Mesa drirc XML for armed packages. For each package in
`identity.apps`, Device Manager writes `/storage/emulated/0/aopc/<pkg>.conf`
through the daemon. The file sets only:

- `force_gl_vendor`
- `force_gl_renderer`
- `force_gl_version_suffix` (when non-empty)

Existing player options in the same file are preserved. The daemon projects
all `.conf` files from `/storage/emulated/0/aopc` into `/data/aopc/dric`,
which Mesa reads. The version number is not forced; doing so breaks shaders
in some games.

The GPU half must match the property table: when a profile is applied or
reverted, the same app pass rewrites these per-package configs for every
armed package.

## Game page flows

`GameActivity.kt` is the game's detail page: input profile (desktop/gamepad),
fullscreen, identity switch, clean-data switch and Launch.

### Identity switch

1. Read `identity.apps` through the daemon; read `identity.env` only to show
   the current identity line.
2. Switch is on iff the package is in the list.
3. Toggling rewrites `identity.apps` through `WRITE` with the package added
   or removed.
4. The daemon republishes the path policy and input blindfold, and force-stops
   any package that just entered the list while running.

The identity takes effect at the process's **next launch** because the zygote
delivers it at fork. A running process cannot be changed retroactively, which
is why the daemon closes newly listed running packages.

### Clean-data switch

The app toggles its preference, then launch runs `CLEAR` through the daemon
before starting the game. The daemon executes `pm clear` as root and replies
only when erasure is complete, because the app does not hold
`CLEAR_APP_USER_DATA` for store-installed games and starting halfway through
an erase corrupts the game's data.

### Launch

Launching an already running game does not close it: the input mapping is
pushed to the running process and its task is brought to the front. Closing
would discard progress, downloads and the already-forked identity. The
identity switch owns the close-on-list-change case. When clean data is
enabled, the erase runs first and then launch continues.

## Daemon authorisation and reinstall

The daemon checks `SO_PEERCRED` against `/data/aopc/control.uids`. Today the
only allowed package is `com.aopc.keymapper`. The daemon re-reads the map on
every accept, so refreshing the map after an APK reinstall updates the uid
without restarting the daemon:

```sh
./tools/refresh-control-uids.sh com.aopc.keymapper
```

If the map names a stale uid, the daemon silently closes the connection and
the app shows "daemon not responding", the same symptom as a missing daemon.

## Device Manager application flow

1. `DeviceManagerActivity` opens and reads the image's current table through
   `READ /data/aopc/identity/identity.env`.
2. Profiles are loaded from the app library; the default profile is synthesized
   from the current image table and `DeviceCatalog.defaultEntry()`.
3. Player edits a profile fact or creates one from the catalogue; the table is
   rendered locally with `IdentityProfile.document()`.
4. `Apply` writes `<name>.applied` in the app's files directory and calls
   `APPLY <path>`.
5. On success it writes per-package GPU confs for all packages in
   `identity.apps`.
6. `Revert` calls `REVERT`, reloads the restored table and restores default GPU
   confs.
7. CPU overrides, when a profile carries one, are installed by the daemon as a
   bind mount and are in force after reboot; the screen reports whether the
   CPU body was installed or still needs a reboot.

## What the app may not do

- It cannot write `identity.env`, `applied.env` or `control.uids`; the daemon
  refuses those paths regardless of spelling.
- It cannot write outside `/data/aopc` or `/storage/emulated/0/aopc`.
- It cannot apply a profile that omits the image's `absent.` entries: the
  daemon merges image hygiene back in and rejects forbidden names.
- It cannot change the platform codename list or the user's locale.
- It cannot write arbitrary paths with `APPLY`: the daemon only reads files
  under `/data/user/0/com.aopc.keymapper/files`.
