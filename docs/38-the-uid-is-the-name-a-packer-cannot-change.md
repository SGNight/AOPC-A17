# 38. The uid is the name a packer cannot change

**The port's key was the process's NAME, and Clash of Clans's packer renames
itself — so the game walked out of the port's own arming and saw the host.**
The fix is one word: the **uid**, which is assigned at install time and cannot
be changed by the process that owns it.

## The rename

Measured on the port, polling a fresh process's `/proc/<pid>/comm` and
`/proc/<pid>/cmdline` every 20 ms:

| ms | comm | cmdline |
|---|---|---|
| 0 | `ll.clashofclans` | `com.supercell.clashofclans` |
| 6 | `com.android.nfc` | `com.android.nfc` |
| 8 | gone | gone |

So the packer rewrites **argv[0] as well as comm**, about **0.12 s** into the
process's life — and the game's own load-time check runs at about **2 s**, so
the rename is in place long before anything the game measures. Across runs the
name was `com.android.nfc`, `m.android.phone` and `ndroid.settings`: the
packer takes the name of a system package.

**Brawl Stars does not rename itself** (measured: 8 s, the name unchanged),
so this is the **ijiami packer** and not the port. The payload is
`assets/khbieklakjmh.dat` (529 137 bytes) and the Java side is obfuscated
(`xgzdheklz.G` → `System.loadLibrary("supercell_clashofclans")`).

## What the rename cost

The port's path policy matched a process by its **name** (patch 0010). The
renamed game was therefore **not armed**, and it saw the host. The port's own
probe (`tools/aopc-path-probe.c`), the same binary a second apart:

| the probe's name | `/sys/bus/virtio` | `/data/aopc` | `MemTotal` |
|---|---|---|---|
| `com.supercell.clashofclans` | absent | absent | **12 582 912 kB** (the tablet) |
| `com.android.nfc` | **there** | **there** | **16 037 716 kB** (the host) |

and with the host's numbers came the host's name: `uname.release`
`7.3.11-android17-9-00042-GSM.gc2a9c6a6d4b9-abi64`, `machine=x86_64`, and
`/proc/sys/kernel/osrelease` the same. Under the package name the answers were
the phone's (`6.6.75-android17-11-00034-g8f3c1d9a2b-ab12345678`, `aarch64`).

## The fix

`patches/linux/0022` — **the rule carries the package's uid as well as its
name**, and the kernel matches a process by **uid OR name**:

- **The uid** is assigned at install time, it does not change for the life of
  the process, and the process cannot change it (that needs privileges). A
  packer that renames itself does not touch it.
- **Where the uid comes from**: the **publisher**, not the kernel. The rule
  names the package, its uid and the path (`<package> <uid> <path>`), and the
  port's own control daemon resolves the uid of every package on the app list
  from the package manager's own list and writes it into the rule. The kernel
  takes the uid it is given.
- **The fast path**: a compact list of uids (64 at most) beside the table,
  published with a release store. The check compares the current task's uid
  first and **does not read the command line at all** for a uid-armed process.
- **The list is rebuilt** on every write: the armed uids are the ones the
  publisher named, and a uid that left the table stops being armed.
- **The daemon** republishes the policy when the package manager's list moves
  (`android_17/device/aopc/aopc/aopc_control.c`), so a game that is
  **reinstalled** — and gets a new uid — is picked up without a reboot. It
  also **reads the knob back** afterwards and compares the kernel's armed uids
  with the ones it published.

## Where the uid comes from now (2026-12-12)

The first version of the uid took the uid from two places, and both of them
were wrong.

**The kernel read the package manager's own list.** `/data/system/packages.list`
(`<package> <uid> ...`) is the package manager's file, and its format is not
stable: `Settings.java` says *"DO NOT MODIFY THIS FORMAT UNLESS YOU CAN ALSO
MODIFY ITS USERS FROM NATIVE CODE"* and names exactly one reader —
`system/core/libpackagelistparser`. The kernel was a second, unlisted reader
of it, and it worked only because the port runs SELinux permissive: the file
is 0600 root, and the kernel opened it as every user.

**The kernel learned the uid from the first process that used the name.** A
rule whose package had no uid yet was given the uid of whatever process
answered to that name — and the port's own probe does exactly that, because
it answers to a game's name to measure what the game sees. The uid list only
ever grew, so a wrong binding stayed for the life of the boot.

Measured on the port on 2026-12-12, the armed uid list was

    # uid 10143 10071 10124 10131 10142 10140 10129 10144 10089 10115

and **10089** (`com.android.launcher3`) and **10115**
(`com.android.cts.priv.ctsshim`) are on no rule and on no package of the app
list: they could only have come in through the learning.

So the uid is the publisher's now (`patches/linux/0026`):

- the **daemon** reads the package manager's list, in userspace, where a
  refusal can be said out loud, and publishes the uid with the rule;
- the **kernel** takes the uid it is given and **does not learn**: a process
  that answers to a package's name cannot take the rule with it;
- the **kernel's fast-path list is rebuilt** on every write
  (`patches/linux/0027`), so the armed set is the publisher's set and not
  the union of every set the port ever published;
- the **daemon reads the knob back** (`/proc/aopc/policy`) after every
  publish and compares the kernel's armed uids with the ones it published,
  and says so out loud when the two differ — a game that is not covered must
  not be uncovered silently.

A rule written without a uid — the old `<package> <path>` — is still
accepted, and is matched by its name alone. The host test
(`tools/test-control-daemon.sh`) stands a fake kernel in for the knob, so
both the agreement and the disagreement are tested there.

## Measured on the port (2026-12-13)

The port runs the new kernel (build **#97**) and the new daemon, and the
four claims above are measurements, not intentions.

**The daemon says the kernel agrees.** It publishes the table, reads the
knob back and compares:

    published the path policy: 405 rules, 8 armed uid(s), and the kernel agrees

**The armed set is the publisher's set.** `/proc/aopc/policy` answers

    # uid 10143 10071 10124 10131 10142 10140 10129 10144

and those are exactly the app list's own uids — nothing missing, and
nothing that belongs to no package. Three packages on the list are not in
the package manager's list at all (`com.critical.strike2`,
`com.edkongames.mobs`, `com.supercell.brawlstars`), so their rules are
matched by their name alone, and the daemon says that out loud instead of
matching them silently.

**The set is rebuilt, and not only grown.** Putting
`com.android.cts.priv.ctsshim` (uid 10115) on the app list brought 10115
into the armed set; taking it off took 10115 back out. A set that only
grows could not say that.

**The learning is gone.** The probe that answers to a game's name under a
foreign uid — the arrangement that put the launcher's 10089 and the test
shim's 10115 on the armed list on 2026-12-12 — now moves nothing: the
armed set does not move when it runs. That is the direct regression test;
the absence of 10089 and 10115 from the line above is not the proof,
because those processes were not running at the time.

`tools/check-kernel-fixes.sh --uid` runs all four on the port and says so.

## What it does not change

- The **property** half was already rename-proof: the zygote arms the fork
  once (`aopc_identity_arm`), before the app's first instruction.
- `/proc/sys/kernel/version` stays **root only**, and the fake release and the
  fake machine stay **armed apps only** (faking them for every app would
  break the port's own tools).
- **The crash is not fixed by this.** The game still dies at about 2 s with
  `SIGSEGV` at `0xdead241f` inside its own `JNI_OnLoad`, and the second
  candidate cause is the **missing ijiami runtime libraries** — the game asks
  for `libijm_linker.so`, `libmsaoaidsec.so`, `libcompatible.so` and
  `libunity.so`, and none of them is in the install (`docs/codm/README.md`
  §3.7, and `tools/games/check-apk-set.py`).

## The bug the first build of the patch carried

Kernel **#91** armed **every root process**, and it is recorded here because it
is the kind of bug a green build does not show. The rule's `uid` field was
**never initialized in the parser**: every rule carried the stack's garbage
(0), the resolver only fills the rules that are `UNKNOWN` so it filled none,
and **uid 0 went on the fast-path list**. Measured on the port:

```
$ su 0 sh -c 'ls -d /data/aopc'
ls: /data/aopc: Invalid argument          # the hidden path's stub
$ su 0 sh -c 'grep MemTotal /proc/meminfo'
MemTotal:       12582912 kB              # the tablet's, not the host's
```

**This port's `su` takes a uid and a command, not a flag.** `su -c id` answers
`su: invalid uid/gid '-c'` (measured on the port), and `su 0 sh -c '…'` is the
form that works.

So the port's **own daemon** was armed on the port. The fix is one line in
the parser (the rule's uid starts `UNKNOWN`), and the A/B after it is the
table below.

## The measured A/B

## The measured A/B

Kernel **#93**, the port at 192.168.31.182, the port's own probe
(`tools/aopc-path-probe.c`) run as root with `--uid`:

| the probe's name | its uid | `/sys/bus/virtio` | `/data/aopc` | `MemTotal` |
|---|---|---|---|---|
| `com.supercell.clashofclans` | 10144 | absent | absent | **12 582 912 kB** (the tablet) |
| `com.android.nfc` (the renamed game) | 10144 | absent | absent | **12 582 912 kB** (the tablet) |
| the probe's own path | 0 | there | there | 16 037 692 kB (the host) |

On kernel **#91** (the same probe, the same second) the middle row was
**there** with the **host's** memory, and the third row was **armed** — the
port's own daemon included. The middle row is the fix; the third row is the
bug the first build of the patch carried.

The kernel's own name, measured the same way (the uid decides, not the
name):

| the uid | `uname -r` | `uname -m` |
|---|---|---|
| **10144** (the game) | `6.6.75-android17-11-00034-g8f3c1d9a2b-ab12345678` | `aarch64` |
| 10145 (an unarmed uid) | `7.3.11-android17-9-00042-GSM.gc2a9c6a6d4b9-abi64` | `x86_64` |
| 0 (root) | the same | `x86_64` |

## The game, on the port, twice

| run | the port's counters | what happened to the game |
|---|---|---|
| 1 | checked +2 264, **hidden +38**, entries +148 | no crash; `failed to attach` → `Killing … start timeout` at 10 s |
| 2 | checked +13 581, **hidden +38**, entries +148 | the same, byte for byte |

**Before the fix the game died with `SIGSEGV` at `0xdead241f`** inside its
own `JNI_OnLoad`, two seconds into the process, the same fault address every
run, and the kernel log carried the segfault. Now it does not crash at all:
it survives ten seconds, the packer retries `/proc/self/maps` with an
exponential backoff (the trace shows the counter doubling — 1, 2, 4, 8, 16,
32, 64, 128 — and the delay doubling with it), the process never attaches to
the framework, and the **system** kills it for the start timeout.

**Why the crash went away**: the packer reads the kernel's own name, and the
port's name carries the **emulator's** marker — the `abi64` suffix (page 37).
The renamed game was not armed, so it read that name. Armed by uid, it reads
the phone's, and the check passes.

## What is left, and it is not the port

The game still does not run, and the reason is in the **install**:

    /data/app/~~pXFkBS15niWbO7CPDE1a-w==/com.supercell.clashofclans-…/
      base.apk  split_config.arm64_v8a.apk  split_config.en.apk
      split_config.xxhdpi.apk  split_install_time_asset_pack.apk
      lib/arm64/  →  14 libraries

and **not one** of the fourteen is a library the packer asks for:
`libijm_linker.so`, `libmsaoaidsec.so`, `libcompatible.so`, `libunity.so`.
There is **no packer split** in the install. The packer reaches for its own
runtime, does not find it, and waits — the retry loop with the exponential
backoff is that wait. `tools/games/check-apk-set.py` says so about a set
before it is installed, and the fix is the **full split set**.


## The tools

- `tools/aopc-path-probe.c` — the port's own probe. It gained **`--uid N`**:
  it re-execs itself and sets the uid after the re-exec, so the A/B can be
  done with one binary and one second between the two runs.
- `tools/games/check-apk-set.py` — checks a game's **install set** before it
  is put on the port: it lists the splits and the libraries they carry, and
  it fails when a library the game asks for is **not there** (the ijiami
  runtime).

## The traps

- **`adb root` does not work on this port**: adbd answers "adbd cannot run as
  root in production builds". The root shell is **KernelSU's** `su`, and it is
  the only way in. **It takes a uid and a command, not a `-c` flag**:
  `su -c id` answers `su: invalid uid/gid '-c'`, and `su 0 sh -c id` answers
  `uid=0(root) gid=0(root) ... context=u:r:su:s0` (both measured on the port,
  2026-12-24).
- **The port's adb port moves.** It answers on **33445** normally (the port's
  own `service.adb.tcp.port`), and once after a reboot it answered on **5555**
  and rejected the host's key for a while ("failed to authenticate", then
  `unauthorized`) before taking it again. `tools/port-device.sh` tries the
  addresses and scans the subnet; a **pinned** `ADB_SERIAL` has to be the
  port that answers.
- The port takes **15–25 minutes** to answer after a reboot, and the answer
  comes as `device` on a port that was closed a minute earlier.
