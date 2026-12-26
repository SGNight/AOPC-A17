# 13 — The module against BlueStacks: what moved since the analysis, and what the device actually answers

## 0. What this page is

[12-bst-aosp-native-bypass.md](12-bst-aosp-native-bypass.md) read BlueStacks' AOSP fork
out of its git and produced four picks. **Since that page was written the module's own
repository has moved 34 commits** (`feature/profiles-and-gpu` at `b131e7a`, against
`origin/main` at `faa4c33`), and three of the things the page measured on the device
have changed with it.

So this page is the comparison the earlier round asked for: **the module's recent work
against the analysis, both of them checked against the live port** (`192.168.31.182:33445`,
root, measured 2026-12-03).

Two things are deliberately *not* here. No source was changed — the module's branch and
the port's tree are as they were found. And no game was launched in this round: the
runtime evidence is the device's **own logs from today's runs** (the module's per-app
logs under `/data/local/tmp/aopc-spoof/`) and the port's own sweep output in
`out/gamesweep/`. BlueStacks' side is quoted from the git; only the property list was
re-read here (`0006-A13-Hiding-or-Faking-props-for-3rd-party-apps.patch`, 48 names),
because that is the one list that is a list and can be diffed.

## 1. Three states, so the comparison is not about the wrong thing

| state | what it is |
|---|---|
| **the analysis** | page 12, written on the port on 2026-12-03, before the module's profile and GPU work |
| **the source** | the module's branch `feature/profiles-and-gpu` at `b131e7a`: 158 global properties, 9 guest properties, 54 guest path rules, **eight profiles**, the GPU identity as its own unit, the translator-level hook |
| **the device** | `/data/adb/modules/aopc-spoof`: `zygisk/x86_64.so` (98 512 B, sha256 `d438074d95f298b0461fef6fdf7e19ae689956be2a2cb50c16a0c646c590ad6e`, built 10:57), `spoof.json` rewritten at 11:57 |

**The device and the source are one line apart, and it is the line this session added:**

| section | the device's table | the source's merged table | difference |
|---|---|---|---|
| `props` | 240 | 241 | **`ro.secure`** — and nothing else |
| `guest_props` | 7 | 7 | none |
| `identity` | 85 | 85 | none, value for value |
| `gl` | vendor/renderer/version/glsl/98 names | the same | none |
| `guest_paths` | 54 | 54 | none |

The device's identity is **byte for byte** the source's `profiles/tab-s9-ultra/identity.env`
(85 keys, no difference in any value), and the device's
`/data/local/tmp/aopc-guest/cpuinfo.arm64` has the sha256 of the source's
`profiles/tab-s9-ultra/cpu.arm64.txt`
(`98e00213188d9398f4ea0f27e425bc4f917b839e099765a97b7cdc704d7891a9`, eight processor
blocks).

**The code on the device is older than the source but carries the new mechanisms.** The
installed binary was built at 10:57, hours before the commits that introduced them, and
it still has them: its strings carry the translator hook (`[maps] open(%s) from
houdini+0x%lx`, `[maps] %ld line(s) rewritten in the read of %ld byte(s)`), the ptrace
refusal (`[trace] the guest's ptrace %s on pid %ld is refused with EPERM`) and the GL
hook's ordering fix (`[gl] eglMakeCurrent hooked @ %p (%s)`). **The runtime logs agree**,
which is the part that matters — a string in a binary is not a feature (``2` below).

## 2. The eight mechanisms, side by side, with the runtime evidence

| # | BlueStacks' answer | the module's answer today | measured on the port |
|---|---|---|---|
| 1 | **ART binds a cpuinfo file over `/proc/cpuinfo`** (`7151a453`, and the A16 re-make `art-houdini16-cpuinfo.patch`) — **re-adding what AOSP removed** in `840cef6d90` | **not taken, and the translator's own emulation is fed instead**: Intel's blob reads `/system/etc/houdini/cpuinfo.arm64.txt` (and `/system/lib64/arm64/cpuinfo`) to build its emulated `/proc/cpuinfo`, and the module answers *that* open with the profile's file | `[guest] /system/etc/houdini/cpuinfo.arm64.txt is answered with /data/local/tmp/aopc-guest/cpuinfo.arm64` |
| 2 | **per-app cpuinfo**: `/etc/xcpuinfo` bound over `/proc/cpuinfo` for a listed package | **per profile, not per app**: eight profiles, each with its own `cpu.arm64.txt`, merged into the config at install time | the device's served file **is** the profile's file (sha256 above) |
| 3 | **ART rewrites `android.os.Build`'s ABI fields** in the app process | the module rewrites **twelve** identity fields on the class, in the app's own JVM (`build-fields.c`) | `[build] 12 identity fields written: MODEL=SM-X910 DEVICE=SM-X910 BRAND=samsung …` |
| 4 | **a property shadow inside bionic**, ~48 curated names, with a `bst.<prop>` override namespace | the module answers **five** property-read entry points, with 158 global + 9 guest properties | the module's own trace: every property the guest reads is answered; see ``4.1` for the diff against bst's list |
| 5 | **`libnb` rewrites `/proc/<pid>/maps`**: `PROT_EXEC` becomes a private flag `0x10000` | **three layers**: the kernel drops the x86 mappings outright; the module's libc hook serves a compacted copy; the module's **translator hook** rewrites the paths **in place** | `[maps] /proc/self/maps: kept 1657 lines, dropped 1261 x86 lines` · `[maps] open(/proc/4248/maps) from houdini+0x2a5d37` · `[maps] 5 line(s) rewritten in the read of 3976 byte(s)` |
| 6 | **`libnb` forwards the v7/v8 callbacks** | done — `libnb` advertises version 8 | (unchanged; see page 12) |
| 7 | binfmt_misc + the arm64 lib dir over `/system/lib64/arm64` | the port's own Houdini integration | (not a bypass) |
| 8 | bionic exports `ioperm`/`iopl` | not taken | x86 compatibility, not an arm64 game's detection |

**Mechanism 1 is still the sharpest difference, and it is now sharper.** BlueStacks
bind-mounts over the **guest's** file; the port feeds the **translator's** input, so the
emulation Google asked for produces the phone's cpuinfo — with the per-cluster
`CPU part` values intact, which a bind mount behind the translator's own interception
would re-synthesise from block 0 and lose.

**Mechanism 5 is the one where the module is ahead in three places at once**, and it is
the only mechanism in this table where the module does something BlueStacks' tree cannot
do at all: the **translator-level** hook. BlueStacks' answer is a bit in the protection
field; the port's answer is a **path rewrite in place** (`x86_64` becomes `arm64`,
`/data/adb` becomes `/system/lib64/`), which is the only way to keep the *paths* from
naming the architecture, and the only way to do it for a guest that never touches libc.

## 3. What the module gained since page 12

Three things, each with its own cost, each measured.

### 3.1 The translator-level hook — the guest's own syscalls

The guest is arm64 code under Houdini and it does its file work through the translator's
syscall dispatcher, so **the libc hook cannot see it**. The module now intercepts that
dispatcher: `libhoudini.so` issues every syscall through one body per **argument
count**, and the four-argument body (46 call sites in the A17 blob) is replaced with an
absolute jump to `src/houdini.S`.

Three surfaces are answered there:

* **the maps** — the paths are rewritten in place and never longer than the original, so
  the translator's own parser still walks the buffer field by field (a maps whose lines
  do not parse is a translator that never comes back);
* **the ptrace** — the guest's attach is refused with `EPERM`, as on a phone
  (`neverallow app_zygote *:process ptrace`), where the port's permissive SELinux says
  yes;
* **the aux vector** — `AT_HWCAP` is masked to the profile's `Features` line and
  `AT_PLATFORM` becomes `aarch64`.

Measured, in the game's own log:

    [auxv] the AT_HWCAP entry is added: 0x1ff, from "fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics"
    [auxv] AT_PLATFORM is now "aarch64" (entry at 0x7ffc70d2c748, was 0x7ffc70d2c799)
    [maps] /proc/self/maps: kept 1657 lines, dropped 1261 x86 lines

**The cost, measured:** the path search has to be **bounded** by the length of the field.
The unbounded one found its match past the end of the field, on the lines whose path is
`/memfd:jit-zygote-cache`, and the write that followed moved the line starts out of
their places on **39 of the 54 lines** of a Critical Strike 2 maps. Both failures are
silent, which is why the rewriter has its own host test.

### 3.2 The GPU identity as one unit, and the order it is installed in

The GL hook answers **five** enums — vendor, renderer, version, GLSL version, extension
list — **from one place**, so a device that reports an Adreno renderer and a Mali
extension list cannot be built by accident. And the hook is installed **before the first
`eglMakeCurrent`**, because the platform loader builds each context's extension list
**once**, at that call, from the driver's `glGetString(GL_EXTENSIONS)`, and its own
`glGetStringi` answers from that cache without ever reaching the driver.

Measured:

    [gl] eglMakeCurrent hooked @ 0x764e7c489e40 (/system/lib64/libEGL.so): the driver's glGetString hook goes in before the first context
    [gl] the first eglMakeCurrent: the driver's glGetString hook goes in now
    [gl] glGetString hooked @ 0x764baf3133a0 (/vendor/lib64/egl/libGLESv2_mesa.so): vendor="Qualcomm" renderer="Adreno (TM) 740" version="OpenGL ES 3.2 V@0610.0 (GIT@5e2a3c1)" glsl="OpenGL ES GLSL ES 3.20" extensions=98

**The cost, measured, and it was a crash:** the GLSL answer must be the **whole string**
a phone reports. `"310"` matches neither `sscanf("%d.%d")` nor
`sscanf("OpenGL ES GLSL ES %d.%d")`, so Skia's `get_glsl_version()` answers
`GR_GLSL_INVALID_VER`, `MakeGL()` answers NULL, and the framework's RenderThread dies
on `Assertion failed: !grContext.get()` — a SIGABRT in the **game's own process**. The
A/B on the port bisected it: the whole GL half off survives, the version alone survives,
the vendor and renderer alone survive, **the GLSL string alone crashes**.

### 3.3 The profile system — eight devices instead of one

A profile is a directory: `meta.json`, `identity.env`, `gpu.json`, `cpu.arm64.txt`.
Four are Adreno profiles and four are Mali ones, and the **identity half and the GPU
half have to agree** — the property names the GPU the renderer names. The merged build
takes its identity from the **default profile** and its GPU half from the **same** one,
because a build that put one profile's identity in the table and another profile's GPU
in it would give the game a profile of two machines.

The device runs the `tab-s9-ultra` profile, merged into the config at install time: 85
identity keys, the GL half, and the profile's cpuinfo.

## 4. The picks, one by one, after the module moved

### 4.1 Pick 1 (`ro.secure`) — **applied**, and the device is one line away

It is in the module's table (`b131e7a`), the audit passes, and the device's table does
not carry it yet. The port's live config is the instrument (the module re-reads it in
every app process): one line, no rebuild, no reboot.

**The diff against BlueStacks' whole list, with the port's own oracle applied.** bst's
patch names **48** properties. Here is where every one of them stands — the answer is
what an **app** gets, which is the module's table if it carries the name, the profile's
identity if that does, and the port's own property area otherwise:

| | count | what it means |
|---|---|---|
| the app's answer **is** the phone's | **14** | closed |
| **absent on both sides** | **23** | the phone has no such property either — nothing to publish |
| **different** | **11** | ten of them are the **identity** (`ro.product.model`, `ro.build.fingerprint`, `ro.hardware`, …) and one is `init.svc.adbd`, which the audit allows on purpose |

**So the property half of the list is closed.** The only difference left is the identity
— which is the whole point of the identity.

### 4.2 Pick 2 (the Samsung-specific values) — **still held**, and the reason got stronger

`ro.board.platform2` is a Galaxy Note 20's (`ngg-client`). The module now claims a
**Tab S9 Ultra**, so a wrong Samsung string would be worse than an empty one. The
`ro.boot.veritymode`, `wifi.interface` and `wifi.direct.interface` candidates stay
absent for the reason page 12 gave: the phone this port measures against does not have
them either.

### 4.3 Pick 3 (the core count) — **still open**, and the surface has changed

The module can now intercept the guest's reads, so a `guest_paths` rule for
`/sys/devices/system/cpu/online` is *mechanically* possible for the first time. **It is
still the wrong answer**, for the reason the DynamoRIO page measured: a partial fake is
worse than none, because the guest's allocator and its thread masks have to agree with
the number. The value has to be true everywhere — `possible`, `online`, `present`,
`/proc/stat`'s per-CPU lines, `sched_getaffinity`'s mask.

**Where it stands on the port:** the profile's cpuinfo says **eight** processors, the host
has **sixteen** online CPUs, and the module's 54 path rules deny `/sys/devices/cpu` — a
**different path** — and say nothing about `/sys/devices/system/cpu/online`. The port's
own sweep measured the gap in a game's own log: Free Fire MAX reads
`SystemInfo CPU = ARM64 FP ASIMD AES, Cores = 16` against an eight-core Tab S9 Ultra.
The same line shows the `Features` string is the phone's, so the `AT_HWCAP` half is
right and **the count is what is left**.

The decision page 12 named is unchanged: make the count true everywhere (a kernel
project), or let the identity's core count follow the host's `nproc`, or leave it and
know that it is the one number in the identity that is not the phone's.

### 4.4 Pick 4 (the string-encryption rule) — **still the rule**, and the GPU half adds to it

Every spoofed string the port owns lives in the **module's own `.so`** or in a **file**
the module serves from `/data/local/tmp/aopc-guest` — both denied to the app by the path
policy. The GPU half makes that a hundred strings instead of a dozen (the vendor, the
renderer, the GLSL string, **98 extension names**), and they live in the module's
**config file** as well. The rule is unchanged: the moment one of them moves into
`libart.so`, `libc.so` or the framework, its literal must not be greppable in that
binary.

## 5. Three findings this round adds

### 5.1 The profile system has outgrown the oracle

The port's oracle is **one phone**: `docs/codm/data/phone-getprop-2026-11-15.txt`.
The module now claims **eight different devices**. The audit
(`tools/audit-spoof-props.py`) is run against the **base table**, where it passes:

    the table has 167 properties, the phone has 783
    every property the table publishes exists on the phone, with the phone's value

Run against the **merged** table — the one the device actually runs — the same audit
reports **248 properties** and **134 findings**, of which **8 are the second rule**
(a property the phone does not have, published with a value):
`ro.odm.build.tags`, `ro.odm.build.type`, `ro.odm.build.version.release_or_codename` and
`ro.display.series`, each twice (once in `props`, once in `identity`).

**Those eight are not errors.** A Samsung tablet has `ro.odm.*` and
`ro.display.series`; the oracle phone (a real phone running LineageOS) does not. They are the
**shape of the problem**: the oracle is one device and the module now claims eight, so
the identity half is validated by nothing but the care of whoever wrote the profile.

**What that asks for** (not done here, and it is a change to the port's tooling):

* the audit has to be **split** — the base table against the phone, and the identity half
  against **its own** reference, so that a profile's identity is checked against a dump
  of *that* device class rather than against a phone that is not it;
* until a profile has its own dump, the honest thing is for the audit to **say so** —
  that the identity is *claimed*, not *verified* — rather than to pass in silence.

### 5.2 The one layer the guest cannot bypass is switched off

The port's kernel patch (`patches/linux/0008-…maps.patch`) drops the x86 mappings from
one app's `/proc/<pid>/maps` outright — the layer that cannot be bypassed, because the
guest's file syscalls are issued by `libhoudini.so`'s own raw-syscall trampolines. It is
**off unless the kernel command line carries it**:

    # the live cmdline on the port, 2026-12-03
    … androidboot.selinux=permissive video=Virtual-1:1920x1080@60 … androidboot.aopc_logs=1 …

No `aopc_maps_filter=`. So **today the maps coverage is the module's two layers only**
— the libc-level filter (1657 kept, 1261 dropped) and the translator-level rewrite —
and the strongest one is dormant. Turning it on for the game's uid is a measurement, not
an import: it is a kernel command line away.

### 5.3 The ptrace refusal is right, and it costs Brawl Stars its own crash

The port's SELinux is permissive, so the port says yes where a phone says no. The
module now refuses the guest's attach with `EPERM`, as a phone does.

**Measured, both ways** (the port's own sweep, today's output):

* **rule on** — Brawl Stars' packer watchdog child has its attach refused, and the
  parent is **SIGKILLed 8 ms later**;
* **rule off** — the game's **own** documented crash reproduces exactly:
  `dead: 0x241f`, SIGSEGV at `0xdead241f`, in the game's own library.

Both are "does not start". **The rule does not make Brawl Stars work and is not
proposed to**: a real phone refuses that attach too, and the packer's watchdog is what
kills the parent when the hold fails. What the rule buys is that the port's answer is
the phone's answer — which is the whole point of the module — and the cost is that the
failure now *looks* like the module's doing when it is the game's own wall.

## 6. What is still not answered

* **The guest's own `getauxval(AT_HWCAP)`.** The module makes `/proc/self/auxv` say the
  profile's mask (`0x1ff`, from the `Features` line) and `AT_PLATFORM` say `aarch64`,
  but the **host process's** `getauxval(AT_HWCAP)` still answers `0xbfebfbff` — the
  x86 host's bits — because Android's linker drops the `AT_HWCAP` entry from the vector
  it passes down (the module's own log says so). The **guest's** `getauxval` is
  `libhoudini`'s own answer (`it special-cases `AT_HWCAP` and `AT_HWCAP2`), and that
  was **not measured here**.
* **The core count** — open by decision (`4.3`), not by lack of a mechanism.
* **Per-app granularity** — BlueStacks can give each app its own cpuinfo (`/etc/xcpuinfo`);
  the module's unit is the **profile**, so two games on one device cannot have two
  cpuinfos. (The module's own per-app table covers *properties*; the cpuinfo is still
  the profile's.)
* **The kernel's maps filter** — off (`5.2`).
* **Seven of the eight profiles** were never installed on the device: only
  `tab-s9-ultra` was exercised, so the other seven identities and GPU lists are
  unverified on hardware.

## 7. Not claimed

* **No source was changed.** The module's branch, the port's tree and the device's
  installed module are as they were found; the only writes were this page, the log entry
  and the changelog entry.
* **No build was run**, and no image was flashed. The device's module is the 10:57 build
  and the device's table is the 11:57 rewrite; `ro.secure` reaches it by editing the
  installed config, not by a build.
* **No game was launched in this round.** The runtime evidence is the device's own logs
  from today's runs and the sweep's collected output in `out/gamesweep/`.
* **BlueStacks' runtime was not observed** — their tree was read, not built. The
  comparison is between their *source* and the port's *measured* behaviour.
* **The seven other profiles are unverified**, and the module's own test is the only
  thing that has looked at them.
