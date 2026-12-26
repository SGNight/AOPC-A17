# AGENTS.md

The rules for working in **this** repository. The port's own rules are in
the port's `AGENTS.md`, and they win: this repository is part of that port,
and the port's tree is the build's input.

## What this repository is

The port's identity: the source, the data, the patch series and the
instruments, in one place, with their own history.

The **port's tree is the build's input**. `build.sh sync patches` applies
the patch series from `patches/`, the device tree carries the identity
files, and Soong compiles the daemon. So the files are edited in the
port's tree, and this repository mirrors them.

## The one rule that matters

**A mirror that is allowed to drift is worse than no mirror.** It would carry
a version of the spoof that nobody builds. So:

```sh
tools/check-drift.sh        # do this repository and the port tree agree?
tools/sync-from-port.sh     # export the port tree into this repository
tools/sync-into-port.sh     # install this repository into the port tree
```

`check-drift.sh` exits 1 when they differ, and the fix is one of the two
syncs -- not a merge, and not a hand-edited copy of one side.

**The patch series is the exception, and it is not an exception in kind.**
The port tree holds the one copy of every patch, at `patches/` in its
root, and the series the spoof needs is **linked** into `patches/` here.
So there is nothing to sync and nothing to drift: a link that is no longer
a link, or that points somewhere else, is what `check-drift.sh` looks
for.

## The scripts are the truth

`tools/lib.sh` holds the list of files, and the three scripts above read
it. A file that is not in that list is not part of the spoof. Add it there,
not in one script.

A few of the port's files carry the spoof inside a much larger file -- the
init rc, the seed script, the build file -- and they are **not** mirrored
whole. They are quoted as blocks in `excerpts/`, and `excerpts/MANIFEST`
names the port's file each block came from. `check-drift.sh` says whether
the block is still in the port's file; when it is not, copy the new block
out of the port's file (or change the port's file, if the excerpt is the
one that is wrong).

The instruments are **adapted**, not copied: `tools/adapt.py` rewrites the
way a tool finds the port's tree, in both directions, and the rewrite is a
literal substitution so the two sides can be compared exactly. If you
change the way a tool resolves the tree in the port's tree, change
`tools/adapt.py` too -- or `check-drift.sh` will start reporting a drift
that is not one.

## Style

* **Shell**: `set -euo pipefail`, 4-space indent, `info`/`ok`/`warn`/`die`
  helpers, fail loudly rather than silently.
* **Never shadow `grep`/`egrep`/`fgrep`** -- the scripts here unset the
  wrappers, exactly like the port's own.
* **C**: the daemon is built with `-Wall -Werror`; the long comments carry
  the reasoning that the code cannot.
* **Patches**: the port's own numbering and the port's own filenames. The
  numbers are the series positions, and a file renamed out of its number
  changes the order the patches are applied in.
* **XML**: never a `--` inside a comment.

## Before you claim anything

* the host tests: `tools/test-control-daemon.sh` and
  `tools/test-identity-reader.sh` -- both run on the workstation, in a
  second;
* the drift check: `tools/check-drift.sh`;
* and for anything about the device: the **live port**, not a QEMU run. The
  port's own rule is that one run is not a measurement, and that the
  verdict is intermittent -- compare **rates**.

## Naming

Nothing new is called `fake`, `hack`, `spoof`, `emulator` or `masquerade`.
The layer is the **identity**: `aopc_identity` in bionic, the identity
table, the app list. The repository keeps the shipped name (`aopc-spoof`)
because renaming a shipped name is not this work.
