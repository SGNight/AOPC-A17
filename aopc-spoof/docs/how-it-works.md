# How it works

Each layer, what it answers, what it does not, and the evidence it rests on.

## The arming

Everything starts with **one question**: is this process one of the packages
that carries the identity?

The answer is given by the **zygote**, at every fork:

1. the zygote's parent loads the two flat files -- the app list and the
   table -- **before** the fork (`aopc_identity_refresh()` in bionic);
2. the fork child arms itself with its own name (`aopc_identity_arm(name)`),
   and the name is the package the zygote gave it, plus `:remote` for a
   secondary process;
3. the table is **inherited**, so the child's first property read costs no
   I/O at all -- and the arming works even when the files are gone.

That last point is the invariant that keeps the child out of the allocator
and the loader lock, and the host test asserts it: after the files are
removed, the arming still works and the table still answers.

**Why the zygote and not a module.** A Zygisk module was loaded into the
zygote and inherited by every app, which sounds like the same reach. It is
not: the module hooked libc, and the guest's file reads never enter libc.
The zygote's fork path, on the other hand, is the one place where the
process is *created* -- and the identity is a property of the process, so it
has to be given there.

## The table

`/data/aopc/identity/identity.env`, root-owned, 0600, in a 0700 directory.

```
ro.product.model=SM-X910
absent.ro.arch
```

A line is `name=value`, or `absent.name` for a property that must **not**
exist. `absent` is not the same as an empty value: the property is not in the
area at all, so a walk of the area does not find it and a read of it says
"not found".

The table is flat because **bionic has no JSON parser**. There is no parser
in libc, so a document the reader can read is a line-based one.

What is in the table is what the game reads -- thirteen properties, measured
-- and nothing that was only copied off a reference device. The port's own
properties are in the `absent.` half: a property that only exists on the port
is a fingerprint in the same way a wrong value is.

## The property layer (bionic)

The property surface has **three** doors, and a table that answers only one
of them is a table that leaks:

| door | what it is | how it is answered |
|---|---|---|
| the ordinary read | `__system_property_get(name)` | the table |
| the descriptor | `__system_property_find(name)` -- the getter reads the value out of the descriptor | the table |
| the area | a walk of the mapped property area -- no syscall in it at all | the table, through the enumeration |

The third one is why patch `0005` exists: a read of the **area's own bytes**
is not a read by name, and no table can answer it. So an armed process gets
its **own copy** of every area it has mapped -- the same file, mapped
`MAP_PRIVATE`, with the table's values written into it and the properties
the table declares absent taken out of it (their values wiped, so they are
not in the process's memory either, not even as a string). The shared
mapping goes with it, so the port's own values are not there at all -- and
the area is still an area, with the identity's values in it.

Two more reads are part of the same surface:

* **the core count.** The port runs on a PC with sixteen cores and claims to
  be a tablet with eight. Every route that counted the CPUs agreed on the
  host's number, so the count is the identity's -- read from the port's own
  guest CPU file, in the zygote before the fork.
* **`/proc/cpuinfo`.** The guest is served the tablet's file by the
  translator, but the app's **own** code read the host's file through
  libc. An armed process is sent to the port's file, so the two routes
  agree.

## The zygote (frameworks/base)

The zygote does two things:

* it **arms** the fork of a listed package, and
* it writes the app's own `android.os.Build` fields out of the table
  -- `Build.MODEL`, `Build.BRAND`, `Build.MANUFACTURER` and the
  rest, at the fork, where the app's own statics are filled in.
  Both are one patch (`0025`): the arming is the zygote's, and it happens at
  every fork.

`Build.IS_DEBUGGABLE` is the property layer's answer and not the
framework's: the table carries `ro.debuggable=0`, and an armed app reads
it in its own copy of the property area, so the field is false in the app
and true in the framework -- which keeps `adb root` working and keeps the
framework's own debug gates (`am dumpheap`, `am profile`,
`am attach-agent`) open. The image is still `userdebug`. A patch that made
the constant false in the framework was taken out: it changed the
framework's own behaviour and not the app's, and the app did not need it.

## The file surface (the kernel)

The guest's libc does the `open` itself (`svc`), and the translator
intercepts `svc` at translation time and runs its own dispatcher. The host's
bionic is nowhere on that path -- three independent proofs are in the
port's record.

So the file surface is the kernel's, and it is four things:

| patch | the surface |
|---|---|
| `0005` | `uname` -- the machine field reads `aarch64` for a guest (`aopc_fake_uname`) |
| `0006` | `/proc/kallsyms`, `iomem`, `ioports`, `misc` -- out of an app's reach |
| `0008` | `/proc/self/maps` -- the x86 binaries out, the x86 libraries in |
| `0010` | the path policy -- a path is not there for a named process |

### The path policy

An emulator's brand is a list of files: a record fires when every check in
it is there at once. On this port the paths that named it were the port's
own -- the PCMCIA trees under `/sys/module`, the Intel firmware under
`/vendor/firmware/intel`, the x86 oat of one framework jar.

The policy is a table in the kernel's memory, and `/proc/aopc/policy` is the
door: written, it replaces the table; read, it is the table. The rules are
`package path` per line, and they are matched against the **process's own
command line** -- the name the zygote gave the app -- so a program started
from a shell is not armed (that is what `tools/aopc-path-probe.c` is for:
it re-executes itself with the bare name).

The hooks are in `filename_lookup()` (the stat, the access, the readlink),
in the open's own lookup path (`lookup_one_qstr_excl()`) and in
`iterate_dir()` (a listing), so a path that is not there is not there in a
listing either.

**The daemon publishes it**, for every package on the app list, at every
boot -- so the lever is in force after every boot and is not something to arm
by hand. The daemon refuses a table the kernel would cut off (1024 rules,
64 KB) and refuses it out loud, so the last good table stays.

### The tracer

`0007`, `0011` and `0020` are the **instrument**, not the spoof: a kprobe on the file
syscalls an app makes, printing the user-space caller address, so a call
from `/system/lib64/libhoudini.so` is the guest and anything else is the
host. It is off unless the kernel command line carries `aopc_trace=<uid>`.

It is the instrument that found the two things the libc hook could not see:
the guest's own reads, and the fact that the anti-cheat's existence check
is `access()`, its stat is `stat()`, its open is `open()` and its listing is
`getdents64()` -- none of which the first version of the tracer watched.

## The control daemon

The port's privileged half, and the reason the player can act at all.

The app cannot erase a game's data: `CLEAR_APP_USER_DATA` is
`signature|installer`, and the installer of an app that came from a store is
the store -- so a platform-signed app does **not** hold it. The daemon is
root, and root may clear any package. It waits for the erase to finish and
answers when it is done, because a game that starts while the erase is still
running starts on half-erased files -- and the client's deadline is ten
minutes, because erasing twelve gigabytes is minutes.

Its boundary is its **write** verb: it runs as root and writes files, so the
path it accepts is the thing that has to be right. Everything it writes is
inside one tree, and it refuses a path outside it, a path with `..` in it,
and a path that goes through a symlinked directory.

## What the port measures, and what it does not

* The **verdict** is intermittent: one run is not a measurement. The port
  compares **rates** (`tools/identity-ab.sh`).
* The identity is in force at the **next launch** of a package, because it is
  delivered at the fork.
* The port's own services are untouched: every layer here is per-app, and an
  unarmed process keeps the host's answers.
