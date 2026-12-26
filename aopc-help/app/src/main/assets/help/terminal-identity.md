## What the identity is

The identity is the set of answers this port gives to an app that is allowed to have
them. It has three parts, and they live in three places:

- **The property table** — what the app reads when it asks a question. A tablet's
  model, its brand, its build, its chip, the graphics strings, and a long list of
  names that must **not** be there at all.
- **The app list** — the packages that carry the identity. Everyone else gets the
  port's own answers.
- **The path policy** — the files and directories that are hidden from the apps on
  that list.

A fourth piece is not a file: the **control daemon**, the privileged program that
owns all of it and does the two things an app cannot do for itself.

## Where the files are

```
/data/aopc/identity/identity.env   # the property table, root only
/data/aopc/identity/identity.apps   # the packages that carry the identity
/data/aopc/identity/identity.uids   # the same packages as uids, published
/data/aopc/identity/runs.log       # one line per armed process that started
/data/aopc/control.sock             # the daemon's socket
/data/aopc/control.uids             # who is allowed to talk to the daemon
```

The table and the list are root-owned and unreadable to an ordinary app, and that is
deliberate: the table is the port's own policy, and the game must not be able to read
it. **You need root** to look at them:

```
su 0 sh -c 'cat /data/aopc/identity/identity.apps'
su 0 sh -c 'grep -v "^#" /data/aopc/identity/identity.env'
```

The table is a flat list of `name=value` lines. A name written as `absent.name` is a
name that must **not exist** — not empty, not blanked: absent. An absent property is
not in the property area at all, so a walk of the area does not find it either.

The image carries its own copy of the table, in `/system/etc/aopc/identity.env`, and
the system copies that into place at every boot. **The table in `/data` is therefore
refreshed at every boot** — a hand edit there does not survive. The app list is
different: the system's own copy is only written when there is none, so the list is
yours and it stays.

## The control daemon

Everything that changes the identity goes through one program, `/vendor/bin/aopc_control`,
which runs as root and serves a socket. The socket's mode is wide open, and the
authorisation is **in the daemon**: it checks who is asking against
`/data/aopc/control.uids`, and it re-reads that map on every connection. Root is on
that map.

The wire format is one request and one reply per connection: a verb line, a length
line, and a body.

```
VERB [argument]
length
body
```

The reply is `OK` and the body, or `ERR` and the reason. The verbs are `PING`,
`READ`, `WRITE`, `LIST`, `APPLY`, `REVERT`, `CLOSE` and `CLEAR`.

Here is the whole conversation, from a root shell in Termux:

```
su 0 sh -c 'printf "PING\n0\n" | nc -U /data/aopc/control.sock'
```

and the reply:

```
OK
0
```

Reading the app list is the same shape with a path:

```
su 0 sh -c 'printf "READ /data/aopc/identity/identity.apps\n0\n" | nc -U /data/aopc/control.sock'
```

> `nc -U` talks to a unix socket. If your build of `nc` does not know `-U`, use
> `toybox nc -U` instead.

## Adding a package to the list

The list is written whole, so the recipe is: read it, add a line, write it back. The
length in the request is the length of the body **in bytes**, which is what `wc -c`
answers:

```
su 0 sh -c 'L=/data/aopc/identity/identity.apps; { cat $L; echo com.rovio.baba; } > /data/local/tmp/newlist; N=$(wc -c < /data/local/tmp/newlist); { printf "WRITE $L\n%s\n" "$N"; cat /data/local/tmp/newlist; } | nc -U /data/aopc/control.sock'
```

The reply is `OK` and the list the daemon just wrote, and the package carries the
identity **from its next start**.

Taking a package off the list is the same command without the added line.

> **The Game Manager does this for you.** Its **Identity** switch on a game's page
> writes the same list through the same daemon, and it is the easier way to arm a
> game. The terminal route is here for the case where you want to see the list, or
> to change it from a script.

## Installing a table of your own

`APPLY` installs a property table the daemon reads, and `REVERT` puts the port's own
table back. The file has to be a `.env` file, and it has to be somewhere the daemon
can read — the shared storage is the easy place:

```
cp my-identity.env /storage/emulated/0/aopc/my-identity.env
su 0 sh -c 'printf "APPLY /storage/emulated/0/aopc/my-identity.env\n0\n" | nc -U /data/aopc/control.sock'
```

The daemon merges the port's own hygiene into whatever it installs — the names that
must be absent stay absent — so a table of your own cannot lose the parts that make
the port safe.

To go back:

```
su 0 sh -c 'printf "REVERT\n0\n" | nc -U /data/aopc/control.sock'
```

The Game Manager's **Device Manager** page does the same two things, and it also
keeps a library of identities you can export and import. The next section covers
both.

## The rule that governs all of it

**The identity is delivered when the process is created.** The framework reads the
list and the table at every fork, and it writes the values into the app as it is
started. So:

- a game that is **running** cannot be given an identity — the values were written
  when it started;
- a change is in force at the **next launch** of the game, not at the next reboot of
  the device;
- a game that is running when you change the list may be closed by the system, so
  that it comes back with the new identity.

> The port's own table is the port's business. The Game Manager never writes it: it
> writes a file of its own and asks the daemon to install it, and the daemon merges
> and refuses. That boundary is the reason the app cannot break the identity.

## What the identity does not cover

It is worth saying plainly: the identity answers **properties**, the fields of
`android.os.Build`, and **files**. It does not answer a process's own memory. An
anti-cheat that reads the memory of its own process sees the port's own code, and
nothing in the table changes that.

And the identity is not a disguise of the whole machine. The port is an x86 PC
running Android, and the parts of it that a table can describe are described; the
parts it cannot are not pretended away.