# How the identity works

The identity is per-process and compiled into AOPC. No module, daemon hook or
runtime agent is injected into a game. The pieces fit on three boundaries:

1. **bionic** answers property and libc reads inside the app process;
2. **frameworks/base** arms the process at zygote fork and sets `Build`;
3. **the kernel** answers file and syscall surfaces for armed packages.

The control daemon owns the root-only writes and keeps the runtime tables in
step with the package list.

## Arming a process

Everything starts with one question: is this process one of the packages that
carries the identity?

The list is `/data/aopc/identity/identity.apps`. The process can be matched
two ways:

- **by name** — the zygote passes the package name plus `:remote` for a
  secondary process;
- **by uid** — `/data/aopc/identity/identity.uids`, written by the control
  daemon from `/data/system/packages.list`.

The uid matters because game packers rename their process (`PR_SET_NAME` and
`argv[0]`) about 0.12 seconds after start. The name alone stops matching at
that point; the uid cannot be changed by the process. Root is never armed.

The flow is:

1. The zygote's parent calls `aopc_identity_refresh()` from bionic to load the
   app list, uid list and property table **before** fork.
2. In the child, the zygote calls `aopc_identity_arm(name, uid)`. If the name
   or uid matches, the process is armed and inherits the table, so the first
   property read does not perform I/O.
3. If armed, the child installs its own property area copy and rewrites its
   `android.os.Build` fields through `aopc_identity_apply_build()`.
4. If the fork path cannot make a private property area, the framework logs
   that the process is left with the image's values.

The zygote also appends a run record to
`/data/aopc/identity/runs.log`: pid, uid, arm source (name, uid or both),
table entry count and digest, plus whether the private area and `Build`
rewrite succeeded. The directory is root-only, so the game cannot read it.

A process that already exists cannot be armed after the fact. The identity is
delivered at fork, so a changed list takes effect at the next launch. When a
package enters `identity.apps` while running, the daemon force-stops it.

## Identity table

`/data/aopc/identity/identity.env` is root-owned `0600` inside a `0700`
directory. Its format is intentionally flat because bionic cannot carry a
JSON parser:

```
ro.product.model=SM-X910
absent.ro.arch
```

`name=value` answers a property. `absent.name` removes the property from the
identity entirely — it is not an empty value, so property reads return not
found and an area enumeration does not list it. The table also carries the
`absent.` forms of host-only properties that would reveal the x86 system.

The image's table lives at `/system/etc/aopc/identity.env`. The seed copies
it over the live table at each boot; the daemon preserves an applied player
profile through `applied.env`.

## bionic: properties and libc reads

The bionic patches (`0001`, `0002`, `0003`) cover more than
`__system_property_get`. There are three property doors and the table must
answer all of them:

| door | how it is answered |
|---|---|
| `__system_property_get(name)` | returned from the identity table |
| `__system_property_find(name)` / descriptors | descriptor content comes from the table; absent entries are not found |
| direct walk of the mapped property area | the armed process gets a private `MAP_PRIVATE` copy of every mapped area, with the table applied and absent values wiped |

The area copy is why a game cannot bypass the table by reading the mapping's
raw bytes. The shared identity is replaced in that process's mapping, not in
the image's shared memory.

Armed processes also get:

- CPU core count from the guest CPU file instead of the host's count;
- libc reads of `/proc/cpuinfo` redirected to the tablet CPU file
  (`/system/etc/aopccpu/cpuinfo.arm64.txt`, the path the translator uses);
- table metadata and arm-source counters for the run record.

Name hiding applies across all uids; absent entries are hidden by name, not
only for a hard-coded uid list.

## frameworks/base: zygote and Build

Patch `0018` is the fork-time contract:

- read identity state before fork;
- arm the child by name and uid;
- write `android.os.Build` fields from the table (`MODEL`, `BRAND`,
  `MANUFACTURER`, fingerprint, incremental, build id, build host, build time,
  preview SDK, radio/baseband, attestation values, ABI lists and number
  fields);
- give the child its own property area;
- handle absent properties with the framework's default rather than leaving
  the image value behind.

`Build.IS_DEBUGGABLE` comes from the property layer's `ro.debuggable=0`, not
from changing the framework constant. The system remains `userdebug`, so
`adb root` and framework debug gates keep working while the armed app reads
`false`.

Patch `0023` adds the hidden-package filter in `AppsFilterBase`. It reads
`/system/etc/aopc/hidden.packages` once at framework startup. For ordinary
apps, a listed package is invisible to name/uid lookups, installed lists and
intent queries. System, shell, root and the package itself still see it.

The checked-in `hidden.packages` contains 72 emulator, cheat-tool, root and
brand-table package names. `me.weishu.kernelsu` is not on it (the manager
app is visible in the drawer); its data paths remain hidden by the kernel
path policy.

## Kernel: files, memory and CPU

The guest's libc performs syscalls directly through Houdini, so the host
bionic is not on the file-read path. File surfaces are therefore enforced in
the kernel.

### Path policy (patches `0010`, `0016`, `0022`)

A path rule makes a configured path absent for a named process or uid:

- no `open`, `stat`, `access` or readlink result;
- no directory-list entry;
- matching works even when the process renames itself because the rule
  carries the package's uid;
- `!package path` excludes a path from one package.

The table lives in kernel memory and is exposed at `/proc/aopc/policy`:

- writing replaces the table (kernel accepts up to 1024 rules and 64 KB);
- reading returns the active table and armed uids;
- rule syntax is `<package> <uid> <path>` or `<package> <path>`; a leading
  `!` negates the rule for that package.

The daemon constructs the table from `/system/etc/aopc/policy.paths` and the
current `identity.apps`, resolving uids from `/data/system/packages.list`. It
writes the rules, then reads `/proc/aopc/policy` back and compares the kernel's
armed uids with those published. It publishes at boot, after every app-list
write and when the package list changes.

The checked-in `policy.paths` has 76 paths, including 3 `!aopc.osarch.probe`
exceptions that let the test app use its own Houdini binaries while the other
rules still hide host details from it.

### `/proc` and memory (patches `0006`, `0017`, `0018`, `0030`)

- Patch `0006` limits `/proc/kallsyms`, `/proc/iomem`, `/proc/ioports` and
  `/proc/misc` for apps.
- Patch `0017` serves `/proc/meminfo` from `identity/meminfo.arm64.txt` to
  processes armed by the path policy. Reported memory is capped by actual
  machine memory.
- Patch `0018` makes `/proc/cmdline` and `/proc/version` root-only.
- Patch `0030` serves the tablet `/proc/cpuinfo` body to processes armed by
  the path policy. The same body is what the translator serves inside the
  guest.

### uname and kernel release (patch `0021`)

The kernel can answer a configured release string and `aarch64` machine name
for armed apps, via the opt-in command-line parameters `aopc_release=` and
`aopc_fake_uname`. The banner is derived from the configured release rather
than the host kernel, and `/proc/sys/kernel/version` is root-only. Unarmed
processes keep the host's real answers so system tools keep working.

### Maps filter (patch `0008`)

Optional and off unless the command line carries `aopc_maps_filter=<uid>` or
`aopc_maps_filter=1`. It hides x86 binaries from `/proc/self/maps` while
keeping host libraries Houdini needs. It is not required for the other
layers and does not by itself decide anti-cheat verdicts.

## CPU file and DRM/GL identity

Two identities are separate but must agree:

- **`identity/cpuinfo.arm64.txt`** is the tablet CPU body served to the
  Houdini guest and to armed apps. The default describes a Qualcomm SM8550
  tablet (ARMv8 cores, eight processors, expected `Features`, `Hardware`).
- **`identity/drirc`** is Mesa's per-application GL/Vulkan identity. It
  supplies vendor, renderer, version and extension lists matching the tablet
  GPU. The daemon projects the user's editable copy from
  `/storage/emulated/0/aopc` into `/data/aopc/dric`, which Mesa reads under
  the configured drirc directory.

The daemon can apply a profile's own CPU file beside its table
(`<profile>.cpuinfo.txt`). It validates processor blocks, `Features`,
`Hardware` and size before installing it, then bind-mounts it over
`/system/etc/aopccpu/cpuinfo.arm64.txt`. If the applied profile matches the
default CPU body, or carries none, the daemon unmounts the override and
restores the default, so a previous profile's SoC cannot leak into the next
one.

## Control daemon

`/vendor/bin/aopc_control` runs as root in init's domain from
`init.aopc.rc`, serving `/data/aopc/control.sock`. It exists because the
Games Manager cannot:

- write `/data/aopc` (appdomain has read only) or `/storage/emulated/0/aopc`;
- call `pm clear` on a store-installed app (`CLEAR_APP_USER_DATA` is restricted
  to the installer);
- call `am force-stop` across apps;
- write properties or `/proc/aopc/policy`.

The socket is `0666`, but every connection is checked with `SO_PEERCRED`
against `/data/aopc/control.uids` (currently only `com.aopc.keymapper`). The
daemon re-reads the map on each accept, so a reinstall is picked up after
`tools/refresh-control-uids.sh` refreshes it.

The wire protocol is one request and one reply per connection:

```
<VERB> [ARG]\n
<LENGTH>\n
<BODY bytes>
```

Replies are `OK\n`, `OK\n<LENGTH>\n<body>`, or `ERR <message>\n`.

### Verbs and boundaries

- `PING` — liveness.
- `READ <path>` — reads inside `/data/aopc` or `/storage/emulated/0/aopc`;
  refuses `..` and symlinked paths out of the roots.
- `LIST <dir>` — lists `.conf` files only in `/storage/emulated/0/aopc`.
- `WRITE <path> <body>` — writes allowed files under those roots. It always
  refuses `control.uids`, `identity.env` and `applied.env` as root-written
  boundaries. Writing `identity.apps` validates package names, force-stops
  packages that just entered the list, rewrites `identity.uids` and
  republishes the path policy and input blindfolds.
- `APPLY <path>` — reads a table only from
  `/data/user/0/com.aopc.keymapper/files`, validates it, merges mandatory
  image hygiene (image `absent.` entries cannot be removed and image defaults
  fill missing names), installs `identity.env` and `applied.env` as `0600`,
  and installs or restores the CPU override. At boot the daemon re-applies
  `applied.env` after the seed rewrites the image table.
- `REVERT` — restores the image table, removes `applied.env` and restores the
  default CPU body.
- `CLOSE <package>` — force-stops an installed package.
- `CLEAR <package>` — runs `pm clear` as root; handled on a worker thread so
  other requests continue, replying when erasure finishes.

The daemon also publishes input blindfolds: for each armed package uid it
sets `persist.aopc.input.<uid>.hide_input`, so the dispatcher turns clicks
into touches and the armed app does not see a mouse in its device list. When
a package leaves the list, its blindfold is cleared.

### Policy publication limits

The path policy writer refuses packages or paths that do not fit the kernel's
rule size, enforces the 1024-rule/64 KB limits, and validates package names
before writing. A failed publication is logged and leaves the previous table
intact. The app list is also validated before write, so an invalid list
cannot silently drop coverage.

## What is not covered

- **The self-memory probe.** ACE's scan of the process's own memory is not a
  file or property read. Attaching Frida kills Houdini guest processes, so
  this repository does not answer that scan.
- **Anti-cheat verdicts are intermittent.** Compare rates across clean runs
  (see `tools/identity-ab.sh`), not a single run. The GPU/GL identity is not
  the verdict lever by itself.
- **Host system processes.** Layers here are per armed package; unarmed
  Android services and shell tools still see the real x86 host.
