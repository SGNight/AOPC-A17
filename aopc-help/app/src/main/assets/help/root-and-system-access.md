## What root is here

The port uses **KernelSU**, and its driver is built into the kernel — not loaded as a module. A loadable version cannot work here, so the port does not try.

The **manager** is the app you use. It is already installed: it is one of the eight apps the system installs for you at first boot. The driver recognises exactly one manager, and it is the one that was installed from outside the system.

Root is granted **per app**. You tap once in the manager, the grant is remembered, and it survives a reboot. The grants are kept in a binary allowlist that only the crowned manager can write.

The shell already has root, without any grant: `su` works out of the box for it.

**Termux needs the grant like any other app.** Open the manager, find **Termux** in
its list, and turn its root switch on. That is one tap, and the grant is remembered
across reboots — it is lost with a wipe of the data partition, like every other
grant.

With that grant, the terminal can read the port's own files, and most of the
commands in this guide that touch them start with `su 0 sh -c`. The terminal articles
have the commands.

## Why the manager is a user app and not a system app

The driver answers its version query only to the manager it has crowned, and crowning is by **signature and install path**, never by version. Two conditions have to hold:

- The manager's signature must match the key the kernel was built against. A re-signed copy is not crowned at all.
- The manager must live under `/data/app`. The kernel's tracker scans only that path, so a manager installed as a system app can **never** be crowned, whatever its signature.

That second condition is why the manager is installed as an ordinary app. It is also why its signature is the upstream one: a copy signed by the port would not be recognised either.

## The port runs no modules

KernelSU is there for **root access**, and on this port that is all it is used for. Nothing is installed under `/data/adb/modules/`, and there is **no provider**: the port's identity lives in the port's own source — the C library, the framework, the kernel and the control daemon — so there is nothing for a provider to inject. The port's own identity module was retired in December 2026, and its own repository is gone.

If you install a module of your own, install it with **its own installer**, never by hand:

```sh
ksud module install <zip>
```

The installer runs the module's own install script, checks every file against the checksum sidecars that ship inside the zip, and lays out the right architecture. A directory built by hand fails the integrity check with `verify1 failed` and "Module files corrupted", and the daemon then writes its own `disable` file and refuses to start again. The shape of the directory is not the test; the installer's output is.

Two more traps worth knowing if you do:

- **Two root modules cannot share a module id, and a disabled one still counts.** Two providers that use the same id make the manager list them under one key, and it crashes outright with `IllegalArgumentException: Key "zygisksu" was already used`. To remove one, **move it out of the modules directory** — dropping a `disable` file inside it does not take it out of the list.
- **A loader that copies a module's registration struct sees only the callbacks the module filled in before it registered.** A module that registers first and fills its callbacks afterwards loads, its constructor runs, and none of its callbacks ever fire.

## Recovering a port that will not boot

A port that will not answer on the network is measured **from its disk**, not from the port. The port's own collectors write three plain-text files there:

- `/data/local/tmp/bootlog.txt` — the system log.
- `/data/local/tmp/kmsg.txt` — the kernel log.
- `/data/vendor/pc/pstore.txt` — the panics, if the kernel took any.

Mount the data partition from a USB host (`tools/port-disk-hotswap.sh attach`) and read them there. **Do not go looking for the keystore first**: a boot that never gets past the "Tablet is starting…" screen is usually something else, and the log says which.

## The identity, from the terminal

The port's own identity lives in three files, and they are root-owned:

```
/data/aopc/identity/identity.env   the property table
/data/aopc/identity/identity.apps   the packages that carry the identity
/data/aopc/identity/identity.uids   the same packages as uids
```

Reading them needs root, and the terminal is where you read them:

```
su 0 sh -c 'cat /data/aopc/identity/identity.apps'
su 0 sh -c 'grep -v "^#" /data/aopc/identity/identity.env'
```

Changing them goes through the port's control daemon, which is the only thing
allowed to write them. The daemon's socket can be spoken to directly, and the
Game Manager's **Device Manager** page is the easier way to do the same things.
Both routes are described in the terminal and identity articles.

## One thing root does not reach

A property changed from inside a running process cannot change what an app sees in `android.os.Build`. Those fields are filled in when the system starts, before any app process exists.

On this port the identity does not come from a module that runs at a particular moment. It is **compiled into the port's own source**: the reader in the C library of the runtime APEX, and the arming in the zygote's own library, which writes the table's values into an app as it is forked. A change to what an app reads is therefore a change to those two files, and the port has a tool for exactly that — `tools/identity-hotswap.sh` pushes the new libraries and the table onto the running port and reboots it.
