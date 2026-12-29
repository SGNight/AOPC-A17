# aopc-spoof

The identity layer of AOPC: a custom Android x86_64 system based on AOSP that
answers Android apps as an arm64 tablet.

Arm64 games run on AOPC through Intel Houdini, and their anti-cheat reads the
machine and detects an x86_64 system. The identity is not one string or one
flag: it is a set of per-app answers spread across bionic, the Java framework
and the kernel, tied together by a root control daemon and a small set of flat
data files. This directory is the complete copy of that system: source, data,
patch links, SELinux rules, inherited file excerpts and test instruments.

The identity is compiled into the system. There is no Zygisk module, no
runtime injection and no hook written into another process.

## Layer responsibilities

| surface | who asks | layer | implementation |
|---|---|---|---|
| a property read or property descriptor | an app or the Houdini guest | bionic | `libc/system_properties/aopc_identity.cpp`, `libc/private/aopc_identity.h` |
| the mapped property area | an app walking the area directly | bionic + zygote | a private per-process area with the identity table |
| `android.os.Build` fields | an app | frameworks/base | zygote writes the fields at fork |
| `/proc/cpuinfo`, core count | an app or guest | bionic and kernel | bionic redirects libc reads to the translator's CPU file; kernel patch serves it to armed processes |
| `uname`, kernel release string | an app or guest | kernel | `aopc_fake_uname`, `aopc_release=` |
| `/proc/self/maps` | an app or guest | kernel | optional maps filter, `aopc_maps_filter=` |
| paths that reveal the x86_64 system | an app or guest | kernel | path policy at `/proc/aopc/policy` |
| `/proc/meminfo` | an armed app | kernel | tablet memory body |
| `/proc/kallsyms`, `iomem`, `ioports`, `misc`, boot files | an app | kernel | proc restrictions |
| package visibility | an app | frameworks/base | hidden-package filter in `AppsFilterBase` |
| writes, force-stop and data erase | Games Manager | root daemon | `/vendor/bin/aopc_control` |

A property read goes through bionic because Houdini imports
`__system_property_get` from the system libc. A file read goes through the
kernel because the arm64 guest issues its own syscalls through the
translator; the system libc is not on that path.

## Repository layout

| path | contents |
|---|---|
| `src/aopc_control.c` | root control daemon, built as `aopc_control` |
| `identity/identity.env` | property table and absent-property list |
| `identity/identity.apps` | packages armed with the identity |
| `identity/policy.paths` | x86_64 paths hidden from armed packages |
| `identity/hidden.packages` | packages the package manager hides from apps |
| `identity/meminfo.arm64.txt` | tablet memory body served to armed processes |
| `identity/cpuinfo.arm64.txt` | tablet CPU body served to the Houdini guest |
| `identity/drirc` | Mesa GL/Vulkan identity, one application entry per game |
| `patches/android/bionic/` | bionic property-layer patches (links into the AOPC tree) |
| `patches/android/frameworks/base/` | zygote identity and package-visibility patches (links) |
| `patches/linux/` | kernel surface patches (links) |
| `sepolicy/` | SELinux types and rules for the daemon, identity files and Games Manager |
| `excerpts/` | quoted blocks from larger AOPC files (init rc, build file, seed script) |
| `tools/` | offline tests, drift checks, sync scripts and system instruments |
| `docs/how-it-works.md` | layer-by-layer implementation details |
| `docs/keymapper-integration.md` | how the Games Manager drives the identity and daemon |

The patch series has one physical copy, in the AOPC tree's `patches/`
directories. The files here are relative symlinks to that copy, so the
mirror cannot drift from the patches actually applied.

## Patch series

### bionic -- property layer

| patch | purpose |
|---|---|
| `0001` | Property reads, descriptors and area enumeration return the identity table. Absent properties are not found, the core count comes from the CPU file, and armed libc reads of `/proc/cpuinfo` are redirected to the guest CPU body. |
| `0002` | An armed process gets a private copy of every mapped property area, populated from the identity table with absent entries removed; name-pattern hiding applies to all uids. |
| `0003` | Arms by uid as well as process name using `/data/aopc/identity/identity.uids`, so a packer renaming its process does not escape the identity; root is never armed. Moves the guest CPU file to `/system/etc/aopccpu/cpuinfo.arm64.txt` and exposes table/arm-source metadata for run records. |

### frameworks/base -- zygote and package visibility

| patch | purpose |
|---|---|
| `0018` | Zygote reads the list and table before fork, arms listed packages in the child, writes `android.os.Build` fields from the table, and gives the child its own property area. Covers incremental, build id, ABI list, attestation fields, preview SDK and number fields. |
| `0023` | `AppsFilterBase` hides packages named in `/system/etc/aopc/hidden.packages` from ordinary apps. System, shell, root and the package itself still see them. The list is read once at framework startup. |

### linux -- kernel file surface

| patch | purpose |
|---|---|
| `0006` | Restricts `/proc/kallsyms`, `/proc/iomem`, `/proc/ioports` and `/proc/misc` for apps. |
| `0008` | Optional `/proc/self/maps` filter: hides x86 binaries while keeping system libraries needed by Houdini. Off unless `aopc_maps_filter=<uid|1>` is on the command line. |
| `0010` | Implements the path policy: named processes cannot open, stat, follow, or list configured paths. Exposed through `/proc/aopc/policy`. |
| `0016` | Raises the path-policy table capacity to 1024 rules. |
| `0017` | Arms apps in the path policy with `/proc/meminfo` from the tablet memory body, capped at real machine memory. |
| `0018` | Makes `/proc/cmdline` and `/proc/version` root-only, hiding AOPC's boot and build details. |
| `0021` | Serves the configured release string, kernel banner and machine name to armed apps via `aopc_release=` and `aopc_fake_uname`, and makes `/proc/sys/kernel/version` root-only. |
| `0022` | Adds publisher-supplied uids to path-policy rules (`<package> <uid> <path>`), so a process that renames itself still matches. Also supports exclusions such as `!package path`. |
| `0030` | Serves the tablet `/proc/cpuinfo` body to processes armed by the path policy. |

The optional tracer is not part of this series. It lives in the AOPC tree as
`patches/linux/0007`, and is off unless the command line sets
`aopc_trace=<uid>`.

## Runtime data and boot

The image installs `/system/etc/aopc/` with the identity tables,
`policy.paths` and `hidden.packages`. At every boot `aopc_seed.sh` copies the
identity files into `/data/aopc/identity/` with a root-owned `0700` directory
and `0600` files. It refreshes `identity.env` from the image but preserves an
existing `identity.apps`, because that list is owned by the player.

Current checked-in data:

- `identity.env`: 345 entries, 151 `name=value` properties and 194
  `absent.name` hides.
- `identity.apps`: 11 packages - the test app `aopc.osarch.probe`, the Play
  Store, and 9 games.
- `policy.paths`: 76 paths, including 3 per-package exclusions for
  `aopc.osarch.probe` so the test app can run its own translators.
- `hidden.packages`: 72 package names. `me.weishu.kernelsu` is deliberately
  not on the list, so the manager app remains visible in the app drawer; the
  path policy still hides its data paths.
- `identity.uids` is generated at runtime by the daemon as
  `<uid> <package>` lines; it is not checked into this mirror.

`applied.env` is the daemon's saved copy of the currently applied identity
table. A player-applied profile survives the next boot because the daemon
re-merges and reinstalls it at startup.

## Control daemon

`/vendor/bin/aopc_control` runs as root in init's domain from
`init.aopc.rc` and serves `/data/aopc/control.sock`. The socket mode is
`0666`, but each connection is authorized by `SO_PEERCRED` against
`/data/aopc/control.uids`; today only `com.aopc.keymapper` is listed. The
daemon re-reads the uid map on every accept, and
`tools/refresh-control-uids.sh` refreshes it after a reinstall.

Wire format: one request and one reply per connection. Request is
`<VERB> [ARG]\n`, then `<LENGTH>\n`, then the body. Reply is `OK\n`, or
`OK\n<LENGTH>\n<body>`, or `ERR <message>\n`; the length line is always
present.

| verb | behavior |
|---|---|
| `PING` | checks that the daemon is alive |
| `READ <path>` | reads a file under `/data/aopc` or `/storage/emulated/0/aopc` |
| `LIST <dir>` | lists `.conf` files in the user's drirc directory |
| `WRITE <path> <body>` | writes an allowed file; refuses daemon-owned boundary files (`control.uids`, `identity.env`, `applied.env`), `..`, symlinked directories and paths outside the two roots. Writing `identity.apps` closes newly listed running packages and republishes the path policy. Writing the user drirc directory immediately projects the configs into `/data/aopc/dric`. |
| `APPLY <path>` | validates a player identity file from `/data/user/0/com.aopc.keymapper/files`, merges the image's mandatory absent entries, installs `identity.env` and `applied.env`, and optionally bind-mounts the adjacent `<profile>.cpuinfo.txt` over `/system/etc/aopccpu/cpuinfo.arm64.txt`. With no cpuinfo beside the file, restores the default CPU body. |
| `REVERT` | restores `/system/etc/aopc/identity.env`, removes `applied.env`, and restores the default CPU body |
| `CLOSE <package>` | force-stops an installed package |
| `CLEAR <package>` | runs `pm clear` as root in a worker thread and replies after the erase finishes |

`READ`, `WRITE`, `CLOSE` and `CLEAR` validate paths, package names and
installed-package state. The daemon also publishes the path policy at boot
and whenever `identity.apps` changes, recovering package uids from
`/data/system/packages.list`, writing `<package> <uid> <path>` rules to
`/proc/aopc/policy`, then reading the knob back and comparing the kernel's
armed uids with those published. The kernel limit is 1024 rules and 64 KB;
an invalid or oversized table is refused and the previous table remains.

## SELinux and permissions

The rules in `sepolicy/` define the `aopc_runtime_file` and
`aopc_identity_file` types, give the Games Manager its own `aopc_keymapper`
domain so it can connect to init's daemon socket, label the one
`ctl.restart$aopc-control` property it may set, and label
`/data/aopc/identity` more specifically than `/data/aopc`. The real boundary
keeping games out of identity files remains DAC (`0600` in a `0700`
root-owned directory), because apps on AOPC share the zygote domain.

## Build and checks

From the AOPC tree root:

```sh
./tools/precheck.sh
./build.sh sync patches
./build.sh kernel
./build.sh android
```

`./build.sh sync patches` applies the linked patches to the pinned AOSP and
kernel trees. `aopc_control` is built by Soong as `cc_binary`. Mesa must be
built before Android (`./build.sh mesa` precedes `./build.sh android`).

Offline checks in this directory do not need a running system:

```sh
aopc-spoof/tools/test-control-daemon.sh
aopc-spoof/tools/test-identity-reader.sh
aopc-spoof/tools/check-drift.sh
```

`check-drift.sh` compares mirrored files, adapted instruments, excerpts and
the patch-link set (including README tables) against the AOPC tree. The sync
scripts use the same list in `tools/lib.sh`:

```sh
aopc-spoof/tools/sync-from-port.sh   # export the AOPC tree into this mirror
aopc-spoof/tools/sync-into-port.sh   # install mirror files into the AOPC tree
```

Neither sync overwrites unseen local changes without `--force`. Tools are
adapted with `tools/adapt.py` because their root resolution differs one
directory deeper.

## Limits

- The self-memory probe is not answered here: it is not a file or property
  read, and attaching a Frida agent kills Houdini guest processes.
- The GPU/drirc layer supplies GL/Vulkan names but is not the anti-cheat
  verdict lever by itself; ACE also reads maps, CPU identity and memory.
- Anti-cheat verdicts are intermittent. Compare rates across clean runs,
  not single runs (`tools/identity-ab.sh` does A/B rate measurement).
- This layer does not make every game playable; per-game obstacles remain.

## License

Apache-2.0, matching the AOPC patches and source.
