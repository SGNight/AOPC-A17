# aopc-spoof

**The port's identity: the code that makes a PC answer as a tablet, and the
patches that put it in the tree.**

This repository is **local**: it has no remote, and nothing is pushed from it.
The port's own remote was deleted on 2026-12-04 and its commits are local only
by the owner's decision, so this one is the same arrangement.

## What this is

The port runs Android 17 on a bare-metal x86_64 PC. The games it carries are
arm64 games that run on that PC through Intel Houdini, and their anti-cheat
(Tencent's ACE) reads the machine and finds an x86 host. It writes
`EmulatorType is UnknownX86` into the game's own log, and the game quits by
its own hand (`QuitApplication reason:kUnknown`).

The answer is not a name. It is **one flag**: ACE's three scans -- the maps,
the properties and the process's own memory -- set a flag, and the flag sends
it to the verdict machine. Clearing that flag is the whole job.

This repository holds the port's answer to the first two scans:

| scan | what it reads | the layer that answers it |
|---|---|---|
| the maps | `/proc/self/maps` | the **kernel** -- the guest's own syscalls never touch libc |
| the properties | `ro.*`, `Build.*`, the property area | **bionic**, delivered to the app **at the fork**, by the zygote |
| the self-memory probe | the process's own memory | **not covered** -- see [What this does not do](#what-this-does-not-do) |

## What used to do this, and why it is gone

The port carried a **Zygisk module** (`tools/aopc-spoof`, installed by KernelSU
into the zygote, and inherited by every app the zygote forks). It hooked
libc's `open`/`openat` and the property lookup inside the game's own process.

It was **retired on 2026-12-07**: the module was moved out of
`/data/adb/modules/` to `/data/adb/.aopc-installs/old-modules/aopc-spoof-merged`,
and its own configuration on the device (`/data/aopc/spoof.json`,
`spoof-apps.json`, `spoof-watch.list`, `identities*`, `backup/`) was deleted
with it. Its repository, `SGNight/aopc-spoof`, answers **404** -- it is gone as
well.

The reason the module could never have been the answer is measured, and it is
the reason the whole design is in the tree now: **the module hooks libc, and
the guest's file reads do not go through libc.** The arm64 guest issues its own
syscalls through the translator's trampoline, so a libc hook never sees them
-- the module's own log was empty for a whole game run while the property
layer, `uname` and the maps filter all answered phone-shaped. The one layer a
guest cannot bypass is the kernel's.

So this repository is not "the module, extracted". It is **the whole of the
spoof as it stands**: the source, the data, the patch series, the instruments,
and the record.

## The layers, and who answers what

| surface | who asks | the layer | the file |
|---|---|---|---|
| a property, read by name | an app, or the guest | bionic | `libc/system_properties/aopc_identity.cpp`, `libc/private/aopc_identity.h` |
| the property descriptors | an app | bionic | the same, through the area's own walk |
| the core count | an app | bionic | the same, from the port's own guest CPU file |
| `/proc/cpuinfo` | an app (through libc) | bionic | the same, in the open path |
| the property area's own bytes | an app | bionic + the zygote | a private copy of the area, with the table in it |
| `android.os.Build` | an app | frameworks/base | the zygote writes the fields at the fork |
| `Build.IS_DEBUGGABLE` | an app | bionic | the table's own `ro.debuggable=0`, in the app's own property area |
| `uname` | the guest | the kernel | `newuname()`, `uname()`, `olduname()` |
| `/proc/kallsyms`, `iomem`, `ioports`, `misc` | an app | the kernel | `fs/proc/` |
| `/proc/self/maps` | an app, the guest | the kernel | `fs/proc/task_mmu.c` |
| a path that must not be there | the guest, an app | the kernel | `fs/` -- the path policy |
| what a package may write or erase | an app | the control daemon | `aopc_control.c` |

The split is not a preference. **A property read is libc's**, and the
translator imports `__system_property_get` from the host's libc -- so bionic
answers it. **A file read is the kernel's**, because the guest's libc does
the syscall itself (`svc`) and the host's libc is nowhere on that path.

## How it is built

The port's tree builds it; nothing here is built by this repository. The
patches are applied by the port's own sync step, and the daemon is compiled
by Soong as `aopc_control`.

```sh
# in the port's tree
./build.sh sync        # fetch the trees and apply the patch series
./build.sh kernel      # the kernel half
./build.sh android     # the tree half, and the daemon
./build.sh image       # the disk image
```

The order is mandatory: `sync -> mesa -> kernel -> android -> image -> run`.
`mesa` before `android` (without `libgallium_dri.so` Soong stops), `sync`
before everything. The port's preflight gate runs by itself before a build:
`./tools/precheck.sh`.

What each piece needs:

| piece | built by | lands in |
|---|---|---|
| the patch series | `./build.sh sync patches` | the AOSP tree and the kernel tree |
| the control daemon | Soong, `cc_binary` `aopc_control` | `/vendor/bin/aopc_control` |
| the identity files | `PRODUCT_COPY_FILES` | `/system/etc/aopc/` |
| the app list and the table | `aopc_seed.sh`, at every boot | `/data/aopc/identity/` |
| the path policy | the daemon, at every boot | `/proc/aopc/policy` |
| the SELinux rules | the port's device tree, `sepolicy/private/` | the labels the daemon, the identity files and the app carry |

## The files in this repository

| path | what it is |
|---|---|
| `src/aopc_control.c` | the control daemon: the port's privileged half |
| `identity/identity.env` | the property table -- the phone's values, and what must not exist |
| `identity/identity.apps` | the packages that carry the identity |
| `identity/policy.paths` | the paths the kernel hides from the packages on that list |
| `identity/meminfo.arm64.txt` | the tablet's memory: the body an armed app reads instead of the host's `/proc/meminfo` |
| `identity/hidden.packages` | the packages the package manager hides from the apps -- **empty** on the owner's decision (2026-12-18), so the manager app is visible in the app drawer |
| `identity/cpuinfo.arm64.txt` | the tablet's CPU: the body the translator serves as the guest's `/proc/cpuinfo` |
| `patches/android/bionic/` | the property layer -- **links** into the port tree's own `patches/` |
| `patches/android/frameworks/base/` | the zygote, the `Build` class and the package filter -- links, the same |
| `patches/linux/` | the file surface, the maps, the path policy and the memory -- links, the same |
| `sepolicy/` | the SELinux half: the identity file's own type, the daemon's socket, the app's domain |
| `excerpts/` | the port's files that carry the spoof inside a much larger file, quoted as blocks |
| `tools/` | the instruments, and the scripts that keep the port tree and this repository in agreement |
| `docs/how-it-works.md` | each layer, in detail, with what it answers and what it does not |
| `docs/keymapper-integration.md` | how the Games Manager (the key mapper) talks to all of this |

## The patch series

**The patches are links, not copies.** There is one copy of every patch in
the port tree, at `patches/` in its root -- that is what `./build.sh sync
patches` applies, and it is what ends up in the image. The series the
spoof needs is linked into this directory, so the whole of the spoof can be
read in one place without a second copy of the bytes that could drift from
the first. `tools/check-drift.sh` checks the links (a link that is no
longer a link, or that points somewhere else, is a drift).

### bionic -- the property layer

| patch | what it does |
|---|---|
| `0001` | the identity: the table answers the property reads of an armed process -- the ordinary read **and** the descriptor path -- the core count comes from the identity and not from the host's sixteen cores, the walk of the area enumerates the identity's own table and not the port's names, and the armed process reads the port's own CPU file, so the app's own code and the guest agree |
| `0002` | an armed process gets its own copy of the property area, with the table in it and the absent properties taken out of it -- every property area, not only the mapped ones -- and the reader takes a **pattern**, so a name is hidden for every uid: the table carries the shape of the blindfold's name instead of the uids it knows |

### frameworks/base -- the zygote, the `Build` class and the package filter

| patch | what it does |
|---|---|
| `0018` | the zygote arms the fork of a listed package, the `Build` class carries the identity, and the armed app gets its own copy of the property area -- one patch, because it is one contract. The identity's last two `Build` fields: the **codename list** and the **debuggable flag** are written from the table at the fork, so the app reads a retail platform and not a development one -- the patch the series was missing, and the one the series' order hung on |
| `0023` | the package manager hides a package from the apps: the anti-cheat carries the manager app's package name in its own string table, and every app's question about it is answered with "there is no such package". The filter is **one rule** in the framework's own package-visibility filter, because that is where every app-facing answer about a package is already made, and the list is the port's own file, which the path policy already hides from the apps on the port's list. **The list is empty** (2026-12-18, the owner's decision): the manager app is visible in the app drawer, and the package channel is open on purpose |

### linux -- the file surface, the maps, the path policy and the memory

| patch | what it does |
|---|---|
| `0006` | `/proc/kallsyms`, `iomem`, `ioports` and `misc` are out of an app's reach, as they are on a phone |
| `0008` | the maps filter: the host's **libraries** stay in the maps, its **binaries** go -- and the numa maps answer the same |
| `0010` | the path policy: a path is not there for a named process -- and it cannot be opened and it is not in a listing either |
| `0016` | the path policy's table holds **1024** rules, so the port's own table fits in one write |
| `0017` | an armed app reads the **tablet's** memory: the port's own meminfo body, served to the processes the policy arms and to nobody else -- and never more than the machine really has |
| `0018` | the port's own boot is out of the apps' reach, as it is on a phone |
| `0021` | the apps are told the phone's own release string and machine |
| `0022` | the path policy names a process by its **uid** as well as by its name, because a packer renames itself -- and the uid comes from the **publisher**, and the armed uids are **rebuilt** on every write |
| `0030` | an armed app reads the **phone's** cpuinfo: the port's own cpuinfo body -- the very file the translator serves to the guest -- served to the processes the policy arms and to nobody else |

The two that are **armed at run time** rather than by the command line are
the ones the daemon drives: the path policy is written to `/proc/aopc/policy`
for every package on the app list, at every boot. The daemon resolves each
package's uid from the package manager's own list and writes it **into the
rule**, and it reads the knob back afterwards and compares the kernel's armed
uids with the ones it published -- the kernel does not read that list itself,
and it does not learn a uid from the first process that uses a package's name. The other two are
**opt-in on the kernel command line** and are **not** on the port's shipped
command line: `aopc_fake_uname` and `aopc_maps_filter=<uid>`.

**The tracer is not in this mirror's series.** It is the port's own
*instrument* -- the thing that watches what the guest reads -- and not a
layer that answers a surface, so it is not part of what this repository
carries. Its three patches live in the port's tree (`patches/linux/0007`,
`0011` and `0020`), and `tools/aopc-trace.sh` here arms it. It is off in the
shipped command line: `aopc_trace=<uid>`.

### The maps filter, and what it is worth

It is kept for what it is worth and not more, and the port's own record says
why: the anti-cheat's scan reads the app's **libraries**, and the
translator needs its own mappings. The guest's read of `/proc/self/maps`
and the anti-cheat's read are the same read -- one file, one uid -- so a
filter that serves one serves the other. With the filter armed, the game ran
70 seconds and quit by its own hand, and the verdict was still `UnknownX86`.

## The data

Four flat files, and two owners.

| file | format | owner |
|---|---|---|
| `identity.env` | `name=value` per line, and `absent.name` for the properties that must not exist | the port (the image) |
| `identity.apps` | one package name per line | the player (the Games Manager) |
| `policy.paths` | one path per line | the port (the image) |
| `hidden.packages` | one package name per line, and `#` for a comment | the port (the image) |

The formats are flat because **bionic has no JSON parser** -- libc cannot
parse one, so the table is a flat file and the reader is 200 lines of C.

On the device: the image carries the table and the paths in
`/system/etc/aopc/`, and `aopc_seed.sh` copies them into `/data/aopc/identity/`
at every boot -- the **directory 0700, the files 0600, root-owned**. That
boundary is the point: the table is the port's own policy, and the game must
not be able to read it.

## The SELinux half

The rules that say what the daemon, the identity files and the Games Manager
may do. They live in the port's device tree, in `sepolicy/private/`, and they
are carried here whole.

| file | what it is |
|---|---|
| `sepolicy/aopc_runtime.te` | the identity files' own type, the daemon's socket, the path-policy knob, the daemon's `ctl.restart` property |
| `sepolicy/aopc_keymapper.te` | the Games Manager's own domain -- the app cannot stay in the stock privileged-app domain, because AOSP neverallows every privileged app from connecting to init's socket |
| `sepolicy/property_contexts` | the labels: the daemon's `ctl.restart` property, and Mesa's GPU properties |
| `sepolicy/file_contexts` | which type each path carries -- including the identity files' own |
| `sepolicy/seapp_contexts` | which domain the Games Manager runs in |

One of them is worth a note, because it was wrong until 2026-12-10: the
identity files had a type of their own (`aopc_identity_file`) and rules for
it, but **nothing ever applied that type**. The label came from the blanket
`/data/aopc(/.*)?` rule, so the files were `aopc_runtime_file`, the
appdomain's blanket read of that type covered them, and every
`aopc_identity_file` rule was dead code. The rule is now there:

    /data/aopc/identity(/.*)?    u:object_r:aopc_identity_file:s0

It has to be **more specific than the rule above it and after it**:
libselinux takes the last matching specification
(`external/selinux/libselinux/src/label_file.c`, `lookup_all` walks the
specs backwards), and the build does not sort this file -- `fc_sort` runs on
the vendor and odm file_contexts only.

The boundary that keeps the game out is still the **mode**, not the label:
the files are 0600 in a 0700 directory, because on this port every app runs
in the zygote's domain and the policy cannot tell the game from the zygote.
`identity.apps` is the player's half: the seed does **not** overwrite an
existing one, because the Games Manager writes it and the player decides
which game carries the identity.

## The control daemon

`/vendor/bin/aopc_control`, the port's privileged half. It runs in
**init's domain**, and that is forced rather than chosen: the app is a core
domain and may not connect to a vendor-domain socket, and only init may write
`/dev/__properties__`. It is started by `init.aopc.rc` (`service
aopc-control`, class core, user root, group root) and it is not a oneshot:
it serves connections for the life of the boot.

The socket is 0666 and the authorisation is **in the daemon, not in the
socket's mode**: every connection is checked with `SO_PEERCRED` against a
uid map (`/data/aopc/control.uids`), which the seed refreshes at every boot
from `pm list packages -U`. Only the packages the port authorises are
listed -- `com.aopc.keymapper` today -- because listing every installed
package would let every app on the device drive the daemon. The map is
re-read on **every** accept, so a reinstall (which changes the uid) is
picked up as soon as the map is refreshed.

The wire format is one request and one reply per connection:

```
<VERB> [ARG]\n     the verb, and its argument
<LENGTH>\n          the body's length in bytes
<BODY bytes>        the body
```

and the reply is `OK\n`, or a length and a body, or `ERR <message>\n`. The
length line is always there, even for an empty body, so the reader never has
to guess.

| verb | what it does |
|---|---|
| `PING` | is the daemon there |
| `READ` | reads a file inside the tree |
| `LIST` | names the `.conf` files in the person's own directory |
| `WRITE` | writes a file inside the tree -- the runtime Mesa drirc, the app list |
| `CLOSE` | closes a package (`am force-stop`) |
| `CLEAR` | erases a package's data (`pm clear`), as root, and waits for it |

## The Games Manager

The key mapper (`aopc-keymapper/` in the port's tree) is the player's half of
this: it owns the app list, it turns the identity on and off per game, and it
asks the daemon for the two things only root can do. The full wiring is in
[`docs/keymapper-integration.md`](docs/keymapper-integration.md).

The short version:

* `Identity.kt` owns `/data/aopc/identity/identity.apps` and **reads**
  `/data/aopc/identity/identity.env` -- the app never holds the port's table
  in its hands, so it cannot lose it;
* `ControlClient.kt` is the client for the control socket, and `ControlWire.kt`
  is the wire format;
* the identity is delivered **at the fork**, so it is in force at the **next
  launch** of a game and not at the next reboot of the device;
* the clean-data switch is the daemon's `CLEAR`, with a ten-minute deadline,
  and the game is launched when the erase is done;
* a package that enters the app list while it runs is **closed** by the port's
  own writer, because a running process cannot be given an identity.

## The instruments

| tool | what it does |
|---|---|
| `tools/test-control-daemon.sh` | the daemon, on the host: every verb, every refusal |
| `tools/test-identity-reader.sh` | the reader, on the host: the table, the arming, the answers |
| `tools/identity-ab.sh` | the identity as a **rate**: two configurations that differ by one line, three clean runs each |
| `tools/identity-hotswap.sh` | put the identity on the live port without an image |
| `tools/aopc-path-policy.sh` | the kernel's path policy, published on the port |
| `tools/aopc-path-probe.c` | does a path exist for a process armed as a package |
| `tools/aopc-trace.sh` | arms the tracer on the kernel command line |
| `tools/refresh-control-uids.sh` | rewrite the daemon's uid map on a running device |
| `tools/product-build-prop.py` | regenerate the product partition's `build.prop` the way the build would |
| `tools/retired/` | the instruments that read the retired module's config, kept as the record |

One run is not a measurement: the verdict is **intermittent**, and the port's
rule is to compare rates.

## Keeping this repository and the port's tree in agreement

The port's tree is the **build's input**, so it is where the files are edited
and built from. This repository carries them whole, with their own history.
Three scripts keep the two in step, and they read one list (`tools/lib.sh`):

```sh
tools/sync-from-port.sh     # export the port tree's files into this repository
tools/sync-into-port.sh     # install this repository's files into the port tree
tools/check-drift.sh        # do the two agree?  (exit 1 when they do not)
```

**Neither sync overwrites work it cannot see.** The port's tree is edited
there, so a port file that differs from the version this repository has
committed carries a change the repository has not seen: `sync-into-port.sh`
says so and keeps the port's file (`--force` overwrites it). The other way
round, a file this repository has changed and not committed is somebody's
work in progress, and `sync-from-port.sh` keeps it as well.

A few of the port's files carry the spoof inside a much larger file -- the
init rc, the seed script, the build file -- and those are **not** mirrored
whole: they are quoted as blocks in `excerpts/`, and the drift check says
whether the block is still in the port's file (`excerpts/MANIFEST` names
which file each block came from).

The instruments are **adapted**, not copied: a tool in the port's `tools/`
finds the tree at `..`, and a copy here is one level deeper, so it resolves
the tree from `AOPC_PORT_ROOT` and falls back to the tree it sits in. The
adaptation is a literal substitution in both directions
(`tools/adapt.py`), so the two sides can be compared exactly.

## What this does not do

* **The self-memory probe.** ACE's third scan reads the process's own
  memory. Nothing in this repository answers it: it is not a read of a file
  and not a read of a property, and frida cannot reach it -- the agent's
  presence kills the guest, byte for byte, with a zero-hook control.
* **The GPU identity.** The drirc lever (Mesa's per-app GL identity) is a
  separate lever, it is already in the port's tree, and it is **ruled out**
  as the answer for the verdict: the anti-cheat reads the memory map,
  `/proc/cpuinfo` and the brand strings -- not `GL_RENDERER`.
* **Making the games playable.** Each game has its own wall, and they are
  not this one.
* **Anything at run time.** Nothing is injected, no module is installed, and
  no hook is written into another process's memory. The interception is
  compiled into the tree.

## Licence

Apache-2.0, the port's licence: this repository carries the port's own patches
and the port's own source.

The retired module was MIT, and it is gone: its repository answers 404.
