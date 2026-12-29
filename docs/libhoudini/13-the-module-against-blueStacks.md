# The module against BlueStacks: changes since the analysis and measured answers

## What this page covers

[12-bst-aosp-native-bypass.md](12-bst-aosp-native-bypass.md) read BlueStacks'
AOSP fork from git and produced four picks. Since then the module's repository
moved 34 commits (`feature/profiles-and-gpu` at `b131e7a` against `origin/main`
at `faa4c33`), and three things page 12 measured on the system changed with it.

This page compares the module's recent work against that analysis, with both
checked against the live system (`192.168.31.182:33445`, root, measured
2026-12-03).

Two things are deliberately not here: no source was changed (the module
branch and AOPC's tree are as found), and no game was launched in this round.
Runtime evidence is the system's own logs from today's runs (the module's
per-app logs under `/data/local/tmp/aopc-spoof/`) and the sweep output in
`out/gamesweep/`. BlueStacks' side is quoted from git; only the property list
was re-read here (`0006-A13-Hiding-or-Faking-props-for-3rd-party-apps.patch`,
48 names), because it is the one list that can be diffed.

## Three states

| State | Content |
|---|---|
| the analysis | page 12, written on AOPC on 2026-12-03, before the module's profile and GPU work |
| the source | the module branch `feature/profiles-and-gpu` at `b131e7a`: 158 global properties, 9 app properties, 54 app path rules, eight profiles, the GPU identity as its own unit, the translator-level hook |
| the system | `/data/adb/modules/aopc-spoof`: `zygisk/x86_64.so` (98 512 B, sha256 `d438074d95f298b0461fef6fdf7e19ae689956be2a2cb50c16a0c646c590ad6e`, built 10:57), `spoof.json` rewritten at 11:57 |

The installed system and the source are one line apart, and it is the line this
session added:

| Section | System table | Source merged table | Difference |
|---|---|---|---|
| `props` | 240 | 241 | `ro.secure` and nothing else |
| `guest_props` | 7 | 7 | none |
| `identity` | 85 | 85 | none, value for value |
| `gl` | vendor/renderer/version/glsl/98 names | the same | none |
| `guest_paths` | 54 | 54 | none |

The system's identity is byte for byte the source's
`profiles/tab-s9-ultra/identity.env` (85 keys, no value differs), and
`/data/local/tmp/aopc-guest/cpuinfo.arm64` has the sha256 of the source's
`profiles/tab-s9-ultra/cpu.arm64.txt`
(`98e00213188d9398f4ea0f27e425bc4f917b839e099765a97b7cdc704d7891a9`, eight
processor blocks).

The code on the system is older than the source but carries the new mechanisms.
The installed binary was built at 10:57, hours before the commits introducing
them, and still has them: its strings include the translator hook
(`[maps] open(%s) from houdini+0x%lx`,
`[maps] %ld line(s) rewritten in the read of %ld byte(s)`), the ptrace refusal
(`[trace] the guest's ptrace %s on pid %ld is refused with EPERM`), and the GL
hook's ordering fix (`[gl] eglMakeCurrent hooked @ %p (%s)`). Runtime logs
agree, which matters because a string in a binary is not a feature (section
2).

## Eight mechanisms side by side, with runtime evidence

| # | BlueStacks answer | Module answer today | Measured on AOPC |
|---|---|---|---|
| 1 | ART binds a cpuinfo file over `/proc/cpuinfo` (`7151a453`, A16 re-make `art-houdini16-cpuinfo.patch`), re-adding what AOSP removed in `840cef6d90` | not taken; the translator's emulation is fed instead: Intel's blob reads `/system/etc/houdini/cpuinfo.arm64.txt` (and `/system/lib64/arm64/cpuinfo`) to build its emulated `/proc/cpuinfo`, and the module answers that open with the profile's file | `[guest] /system/etc/houdini/cpuinfo.arm64.txt is answered with /data/local/tmp/aopc-guest/cpuinfo.arm64` |
| 2 | per-app cpuinfo: `/etc/xcpuinfo` bound over `/proc/cpuinfo` for a listed package | per profile, not per app: eight profiles, each with its own `cpu.arm64.txt`, merged into config at install time | the served file is the profile's file (sha256 above) |
| 3 | ART rewrites `android.os.Build` ABI fields in the app process | the module rewrites twelve identity fields on the class in the app's own JVM (`build-fields.c`) | `[build] 12 identity fields written: MODEL=SM-X910 DEVICE=SM-X910 BRAND=samsung …` |
| 4 | property shadow inside bionic, ~48 curated names, with `bst.<prop>` override namespace | the module answers five property-read entry points with 158 global + 9 app properties | the module's trace answers every property the ARM process reads; see section 4.1 for the diff against BlueStacks' list |
| 5 | `libnb` rewrites `/proc/<pid>/maps`: `PROT_EXEC` becomes private flag `0x10000` | three layers: the kernel drops x86 mappings outright; the module's libc hook serves a compacted copy; the module's translator hook rewrites paths in place | `[maps] /proc/self/maps: kept 1657 lines, dropped 1261 x86 lines` · `[maps] open(/proc/4248/maps) from houdini+0x2a5d37` · `[maps] 5 line(s) rewritten in the read of 3976 byte(s)` |
| 6 | `libnb` forwards v7/v8 callbacks | done: `libnb` advertises version 8 | unchanged; see page 12 |
| 7 | binfmt_misc + arm64 lib dir over `/system/lib64/arm64` | AOPC's own Houdini integration | not a bypass |
| 8 | bionic exports `ioperm`/`iopl` | not taken | x86 compatibility, not arm64 detection |

Mechanism 1 remains the sharpest difference, and is sharper now. BlueStacks
bind-mounts over the ARM process's file; AOPC feeds the translator's input, so the
emulation Google asked for produces the phone's cpuinfo with per-cluster
`CPU part` values intact, which a bind mount behind the translator's
interception would re-synthesize from block 0 and lose.

Mechanism 5 is where the module is ahead in three places and does something
BlueStacks' tree cannot: the translator-level hook. BlueStacks' answer is a
protection-field bit; AOPC's answer is a path rewrite in place (`x86_64`
becomes `arm64`, `/data/adb` becomes `/system/lib64/`), the only way to keep
paths from naming the architecture and to do it for an ARM app that never touches
libc.

## What the module gained since page 12

Three changes, each with a measured cost.

### 3.1 Translator-level hook: the ARM process's syscalls

The ARM process is arm64 code under Houdini doing file work through the translator's
syscall dispatcher, so the libc hook cannot see it. The module intercepts that
dispatcher: `libhoudini.so` issues every syscall through one body per argument
count, and the four-argument body (46 call sites in the A17 blob) is replaced
with an absolute jump to `src/houdini.S`.

Three surfaces are answered there:

- **maps**: paths are rewritten in place and never made longer than the
  original, so the translator's parser still walks the buffer field by field (a
  maps whose lines do not parse means a translator that never comes back);
- **ptrace**: the ARM process's attach is refused with `EPERM`, as on a phone
  (`neverallow app_zygote *:process ptrace`), where AOPC's permissive SELinux
  says yes;
- **aux vector**: `AT_HWCAP` is masked to the profile's `Features` line and
  `AT_PLATFORM` becomes `aarch64`.

Measured in a game's log:

```
[auxv] the AT_HWCAP entry is added: 0x1ff, from "fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics"
[auxv] AT_PLATFORM is now "aarch64" (entry at 0x7ffc70d2c748, was 0x7ffc70d2c799)
[maps] /proc/self/maps: kept 1657 lines, dropped 1261 x86 lines
```

Measured cost: the path search must be bounded by the field length. The
unbounded version found matches past the end of the field on lines whose path
is `/memfd:jit-zygote-cache`, and the following write moved line starts out of
place on 39 of 54 lines of a Critical Strike 2 maps. Both failures are silent,
which is why the rewriter has its own PC-side test.

### 3.2 GPU identity as one unit and install order

The GL hook answers five enums (vendor, renderer, version, GLSL version,
extension list) from one place, so a system reporting an Adreno renderer and a
Mali extension list cannot be built by accident. The hook is installed before
the first `eglMakeCurrent`, because the platform loader builds each context's
extension list once at that call from the driver's `glGetString(GL_EXTENSIONS)`,
and its own `glGetStringi` answers from that cache without reaching the driver.

Measured:

```
[gl] eglMakeCurrent hooked @ 0x764e7c489e40 (/system/lib64/libEGL.so): the driver's glGetString hook goes in before the first context
[gl] the first eglMakeCurrent: the driver's glGetString hook goes in now
[gl] glGetString hooked @ 0x764baf3133a0 (/vendor/lib64/egl/libGLESv2_mesa.so): vendor="Qualcomm" renderer="Adreno (TM) 740" version="OpenGL ES 3.2 V@0610.0 (GIT@5e2a3c1)" glsl="OpenGL ES GLSL ES 3.20" extensions=98
```

Measured cost, a crash: the GLSL answer must be the whole string a phone
reports. `"310"` matches neither `sscanf("%d.%d")` nor
`sscanf("OpenGL ES GLSL ES %d.%d")`, so Skia's `get_glsl_version()` returns
`GR_GLSL_INVALID_VER`, `MakeGL()` returns NULL, and the framework's RenderThread
dies on `Assertion failed: !grContext.get()`, a SIGABRT in the game's own
process. The A/B on AOPC bisected it: with the whole GL half off it survives,
the version alone survives, vendor and renderer alone survive, and the GLSL
string alone crashes.

### 3.3 Profile system: eight devices

A profile is a directory: `meta.json`, `identity.env`, `gpu.json`,
`cpu.arm64.txt`. Four are Adreno profiles and four are Mali, and the identity
and GPU halves must agree: the property names the GPU the renderer names. The
merged build takes identity and GPU from the same default profile, because
mixing profile identities would give the game two machines in one profile.

The system runs the `tab-s9-ultra` profile, merged into config at install time:
85 identity keys, the GL half, and the profile's cpuinfo.

## Picks after the module moved

### 4.1 Pick 1 (`ro.secure`): applied, system one line behind

It is in the module's table (`b131e7a`), the audit passes, and the installed
table does not carry it yet. Live config is the instrument because the module
re-reads it in every app process: one line, no rebuild, no reboot.

Diff against BlueStacks' whole list with AOPC's oracle applied. BlueStacks'
patch names 48 properties. Each property's status is what an app gets: the
module table if present, the profile identity if present, otherwise the system
property area:

| Status | Count | Meaning |
|---|---:|---|
| app answer is the phone's | 14 | closed |
| absent on both sides | 23 | phone has no such property either; nothing to publish |
| different | 11 | ten are identity (`ro.product.model`, `ro.build.fingerprint`, `ro.hardware`, …) and one is `init.svc.adbd`, which the audit allows deliberately |

The property half of the list is closed. The remaining difference is the
identity, which is the point of the identity.

### 4.2 Pick 2 (Samsung-specific values): still held

`ro.board.platform2` is a Galaxy Note 20's (`ngg-client`). The module now
claims a Tab S9 Ultra, so a wrong Samsung string would be worse than an empty
one. `ro.boot.veritymode`, `wifi.interface`, and `wifi.direct.interface` stay
absent because the reference phone lacks them too.

### 4.3 Pick 3 (core count): still open, surface changed

The module can now intercept ARM app reads, so a `guest_paths` rule for
`/sys/devices/system/cpu/online` is mechanically possible for the first time.
It remains the wrong answer because a partial fake is worse than none: the
ARM process's allocator and thread masks must agree with the number. The value must
be true everywhere: `possible`, `online`, `present`, `/proc/stat` per-CPU
lines, `sched_getaffinity` mask.

Current state: the profile cpuinfo says eight processors, the machine has
sixteen online CPUs, and the module's 54 path rules deny `/sys/devices/cpu`, a
different path, while saying nothing about `/sys/devices/system/cpu/online`.
The sweep measured the gap in a game log: Free Fire MAX reads
`SystemInfo CPU = ARM64 FP ASIMD AES, Cores = 16` against an eight-core Tab S9
Ultra. The same line shows the `Features` string is the phone's, so `AT_HWCAP`
is right and the count is what remains.

The decision from page 12 is unchanged: make the count true everywhere (a
kernel project), let the identity's core count follow `nproc` on the x86_64
machine, or leave it and know it is the one identity number not matching the
phone.

### 4.4 Pick 4 (string-encryption rule): still the rule, GPU adds scope

Every spoofed string lives in the module's `.so` or in a file served from
`/data/local/tmp/aopc-guest`, both denied to apps by the path policy. The GPU
half makes that roughly a hundred strings (vendor, renderer, GLSL string, 98
extension names), also present in the module's config file. The rule is
unchanged: if one moves into `libart.so`, `libc.so`, or the framework, its
literal must not be greppable in that binary.

## Three findings this round adds

### 5.1 Profile system has outgrown the oracle

AOPC's oracle is one phone: `docs/codm/data/phone-getprop-2026-11-15.txt`. The
module claims eight different devices. The audit
(`tools/audit-spoof-props.py`) runs against the base table and passes:

```
the table has 167 properties, the phone has 783
every property the table publishes exists on the phone, with the phone's value
```

Against the merged table actually running on the system, the same audit reports
248 properties and 134 findings, of which 8 are the second rule (a property the
phone lacks, published with a value): `ro.odm.build.tags`, `ro.odm.build.type`,
`ro.odm.build.version.release_or_codename`, and `ro.display.series`, each
twice (in `props` and in `identity`).

Those eight are not errors: a Samsung tablet has `ro.odm.*` and
`ro.display.series`, while the oracle phone (a real phone running LineageOS)
does not. They show the shape of the problem: one oracle for eight claimed
devices means the identity half is validated only by the profile author's care.

What this requires, not done here and a tooling change:

- split the audit: base table against the phone, identity half against its own
  reference, so a profile identity is checked against a dump of that device
  class rather than an unrelated phone;
- until a profile has its own dump, have the audit say that the identity is
  claimed, not verified, rather than passing silently.

### 5.2 The layer the ARM process cannot bypass is switched off

The kernel patch (`patches/linux/0008-…maps.patch`) drops x86 mappings from one
app's `/proc/<pid>/maps` outright, the layer the ARM process cannot bypass because
its file syscalls are issued by `libhoudini.so`'s raw-syscall trampolines. It is
off unless the kernel command line carries it:

```
# the live cmdline on the system, 2026-12-03
… androidboot.selinux=permissive video=Virtual-1:1920x1080@60 … androidboot.aopc_logs=1 …
```

No `aopc_maps_filter=`. Today maps coverage is the module's two layers (libc
filter: 1657 kept, 1261 dropped; translator-level rewrite), and the strongest
layer is dormant. Enabling it for the game's uid is a measurement, not an
import: one kernel command line option away.

### 5.3 Ptrace refusal is right and costs Brawl Stars its own crash

AOPC's SELinux is permissive, so the system says yes where a phone says no. The
module refuses the ARM process's attach with `EPERM`, as a phone does.

Measured both ways from the sweep output:

- **rule on**: Brawl Stars' packer watchdog child has its attach refused, and
  the parent is SIGKILLed 8 ms later;
- **rule off**: the game's own documented crash reproduces exactly:
  `dead: 0x241f`, SIGSEGV at `0xdead241f`, in the game's own library.

Both cases fail to start. The rule does not make Brawl Stars work and is not
proposed to: a real phone refuses that attach too, and the packer's watchdog
kills the parent when the hold fails. The rule makes AOPC's answer the phone's
answer, which is the point of the module; the cost is that the failure now
looks like the module's doing when it is the game's own wall.

## Still unanswered

- **The ARM process's own `getauxval(AT_HWCAP)`.** The module makes `/proc/self/auxv`
  report the profile's mask (`0x1ff`, from the `Features` line) and
  `AT_PLATFORM` report `aarch64`, but the x86_64 process's
  `getauxval(AT_HWCAP)` still answers `0xbfebfbff` (x86_64 bits) because
  Android's linker drops the `AT_HWCAP` entry from the vector passed down, as
  the module log notes. The ARM process's `getauxval` is `libhoudini`'s own answer
  (it special-cases `AT_HWCAP` and `AT_HWCAP2`), and that was not measured here.
- **Core count**: open by decision (4.3), not for lack of mechanism.
- **Per-app granularity**: BlueStacks can give each app its own cpuinfo
  (`/etc/xcpuinfo`); the module's unit is the profile, so two games cannot have
  two cpuinfos. The module's per-app table covers properties; cpuinfo remains
  per-profile.
- **Kernel maps filter**: off (5.2).
- **Seven of eight profiles** were never installed on the system: only
  `tab-s9-ultra` was exercised, so the other seven identities and GPU lists are
  unverified on hardware.

## Not claimed

- No source was changed. The module branch, AOPC's tree, and the installed
  module are as found; only this page, the log entry, and the changelog entry
  were written.
- No build was run and no image flashed. The installed module is the 10:57
  build and the installed table is the 11:57 rewrite; `ro.secure` reaches it by
  editing installed config, not by rebuilding.
- No game was launched in this round. Runtime evidence is the system's own logs
  from today's runs and collected sweep output in `out/gamesweep/`.
- BlueStacks' runtime was not observed; their tree was read, not built. The
  comparison is between their source and AOPC's measured behaviour.
- The other seven profiles are unverified; only the module's own test examined
  them.
