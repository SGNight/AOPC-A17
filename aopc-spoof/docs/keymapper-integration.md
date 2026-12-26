# The Games Manager and the identity

The key mapper (`aopc-keymapper/` in the port's tree) is the player's half
of the spoof. It does three things and no more:

1. it owns **which** games carry the identity (the app list);
2. it asks the port's daemon for the two things only root can do -- erase a
   game's data, and close a game;
3. it shows the player what the identity says.

It does **not** hold the port's property table, and it cannot write one.

## The split, and why it is safe

| file | owner | the app |
|---|---|---|
| `/data/aopc/identity/identity.apps` | the player | **writes** it |
| `/data/aopc/identity/identity.env` | the port | **reads** it, never writes it |

The split is what makes the app safe to write: it never carries the port's
property table in its hands, so it cannot lose it, and a writer that rewrites
the port's half cannot take the player's list away.

The app reaches both files through the **control daemon** -- it has no write
access to `/data/aopc` (the port's policy gives appdomain read there and
nothing more), so every write goes through `WRITE` and is checked by the
daemon against its own tree.

## The classes

### `Identity.kt` -- the document

The identity as a document and the rules about it, with no `Context` and no
framework reach -- so the host runner can check them without a device.

| what | the rule |
|---|---|
| the list | one package name per line; `#` is a comment; a blank line is nothing |
| a package name | letters, digits, dots and underscores, and nothing else |
| the table | `name=value`, and `absent.name` for a property that must not exist |
| the biggest document | 1 MiB |
| the header | every list starts with `# the packages that carry the identity` |

The name goes into an exec argument on the daemon's side, so the rule is
the port's own rule and Android's: a package name is nothing else.

### `ControlClient.kt` -- the socket

The client for `/data/aopc/control.sock`, the port's control socket.

| call | verb | deadline |
|---|---|---|
| `daemonUp()` | `PING` | 2 s |
| `read(path)` | `READ` | 2 s |
| `write(path, body)` | `WRITE` | 2 s |
| `list(dir)` | `LIST` | 2 s |
| `close(pkg)` | `CLOSE` | 2 s |
| `clear(pkg)` | `CLEAR` | **10 minutes** |
| `restartDaemon()` | `ctl.restart aopc-control` | 2 s |

The clear deadline is ten minutes because the daemon waits for the erase to
finish: erasing a game's data is deleting what it downloaded, and that is
minutes, not milliseconds. A game that starts while the erase is still
running starts on half-erased files.

`restartDaemon()` is init's own interface -- init owns the services, and a
property is how it is told. The write is an IPC to init and it can block, so
it is made on a worker thread with the same deadline the socket requests
have: the caller's thread is the UI thread at every call site, and a UI
thread that waits forever is an app that cannot be used.

### `ControlWire.kt` -- the format

The wire format is the daemon's (`aopc_control.c`): a request is a verb line,
a length line and a body; a reply is a status line, a length line and a body.
The length is always there, even for an empty body, so the reader never has to
guess -- it reads a status, a length and a body, in that order, every time.

## The flow on a game's page

`GameActivity.kt` is the page: the game's two input profiles, the Fullscreen
switch, the **identity** switch, the **clean-data** switch, and **Launch**.

### The identity switch

1. the page reads the list through the daemon (`READ identity.apps`) and the
   table (`READ identity.env`) -- the table only for the identity line the
   page shows;
2. the switch is on if the game's package is in the list;
3. turning it on rewrites the list **through the daemon** (`WRITE`), with the
   game's package added or removed.

**The identity is in force at the next launch, not at the next reboot.** It is
delivered where the process is created, and a process that already exists
cannot be given one after the fact. So a game that is running keeps the
identity it was forked with, and the port's own writer **closes** a package
that enters the list while it runs -- the game is closed, and it is closed by
the port, not by the app.

### The clean-data switch

The erase is the **daemon's**: the app asks the port's control daemon --
root -- to run `pm clear`, and it answers only when the erase is done,
because a game that starts while the erase is still running starts on
half-erased files. The client's deadline is ten minutes.

### Launch

The launch does **not** close a game that is already running: the mapping
goes into the running game and its task is brought to the front
(`moveTaskToFront`), because a launch that closed the game would throw away
the run that was already there -- its progress, its download, and the
identity it was forked with. The identity is the one thing a running game
cannot be given.

## What the app may and may not do

The uid map (`/data/aopc/control.uids`) names **`com.aopc.keymapper`** and
nothing else today. A package that is not in the map is refused at the
daemon's door, with `SO_PEERCRED` -- so the socket being 0666 is not an
open door.

The map is refreshed at every boot and by `tools/refresh-control-uids.sh` on
demand, and the daemon re-reads it on **every** accept -- so a reinstall,
which changes the uid, is picked up as soon as the map is refreshed, with no
restart of the daemon.

## The uid map, and a reinstall

```sh
# in the port's tree
./tools/refresh-control-uids.sh com.aopc.keymapper
```

Without the map naming the app's **current** uid, the daemon refuses every
connection -- and the refusal is silent from the app's side: the socket
answers nothing, which reads like a daemon that is not running.
