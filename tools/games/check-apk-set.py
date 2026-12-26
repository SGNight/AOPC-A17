#!/usr/bin/env python3
"""check-apk-set.py -- is a game's APK set complete?

The Supercell packer that ships with Clash of Clans asks the game's own
loader for four libraries by name, in the app's native library directory:

    libijm_linker.so   libmsaoaidsec.so   libcompatible.so   libunity.so

and the copy of the game that was on the port had NONE of them: the base
APK carried no lib/ entry at all, the ABI split carried fourteen
libraries and not these four, and the packer's own split (the ijiami one)
was not installed at all.  The packer reaches for its own runtime, does
not find it, and kills the process on purpose.

This tool says whether a set of APKs carries what the game will ask for:

    tools/games/check-apk-set.py --apks ~/Downloads/coc/
    tools/games/check-apk-set.py --apks coc.apks

and exits 1 when something the game needs is missing.  The list of what
the game asks for is measured, not guessed: the port's own tracer shows
the guest's dlopen of each name (docs/codm/README.md, 3.7).

THE ANSWER IS ABOUT THE SET, NOT ABOUT ONE FILE: the libraries can be in
the base APK or in any split, and what matters is that they are there.
"""

import argparse
import os
import sys
import zipfile

# The libraries the packer asks for, measured on the port (2026-12-12).
DEFAULT_EXPECTED = [
    "libijm_linker.so",
    "libmsaoaidsec.so",
    "libcompatible.so",
    "libunity.so",
]

# The names that say "this is the packer's own runtime".  A set that
# carries one of them carries the packer.
PACKER_MARKERS = ["libijm_linker.so", "libmsaoaidsec.so", "libgpdeku.so",
                  "libcompatible.so"]


def info(msg):
    print("   %s" % msg)


def ok(msg):
    print("   ok: %s" % msg)


def warn(msg):
    print("   warn: %s" % msg)


def collect(paths):
    """The APKs in the given files and directories."""
    apks = []
    for path in paths:
        if os.path.isdir(path):
            for name in sorted(os.listdir(path)):
                if name.endswith(".apk"):
                    apks.append(os.path.join(path, name))
            continue
        if not os.path.exists(path):
            warn("no such file or directory: %s" % path)
            continue
        if path.endswith(".apk"):
            apks.append(path)
            continue
        # a bundle: a zip of APKs (.apks, .xapk, .apkm)
        try:
            with zipfile.ZipFile(path) as z:
                for name in z.namelist():
                    if name.endswith(".apk"):
                        out = os.path.join(os.path.dirname(path),
                                          os.path.basename(name))
                        with open(out, "wb") as fh:
                            fh.write(z.read(name))
                        apks.append(out)
                        ok("unpacked %s out of %s" % (name,
                                                      os.path.basename(path)))
        except zipfile.BadZipFile:
            warn("not an apk and not a zip of apks: %s" % path)
    return apks


def split_name(path):
    """The split's name, from the file name."""
    base = os.path.basename(path)
    if base == "base.apk":
        return "base"
    if base.startswith("split_"):
        return base[len("split_"):-len(".apk")]
    return base[:-len(".apk")]


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--apks", action="append", default=[], required=True,
                    help="a directory, an .apk, or a bundle of apks")
    ap.add_argument("--expect", action="append", default=[],
                    help="a library the game asks for (repeatable)")
    args = ap.parse_args()

    expected = list(DEFAULT_EXPECTED)
    for item in args.expect:
        expected.extend(x for x in item.split(",") if x)

    apks = collect(args.apks)
    if not apks:
        warn("no apk found in what was given")
        return 2

    info("%d apk(s):" % len(apks))
    have = {}
    for path in apks:
        try:
            with zipfile.ZipFile(path) as z:
                libs = sorted({os.path.basename(n) for n in z.namelist()
                               if n.startswith("lib/") and
                               n.endswith(".so")})
                dex = sum(1 for n in z.namelist() if n.endswith(".dex"))
        except zipfile.BadZipFile:
            warn("not a zip: %s" % path)
            continue
        size = os.path.getsize(path)
        info("%-34s %8.1f MB  %d dex  %d lib(s)" %
             (split_name(path), size / 1048576.0, dex, len(libs)))
        for lib in libs:
            have.setdefault(lib, []).append(split_name(path))

    markers = [m for m in PACKER_MARKERS if m in have]
    if markers:
        ok("the packer's own runtime is in the set: %s" %
           ", ".join(markers))
    else:
        warn("the set carries NO packer runtime (%s)" %
             ", ".join(PACKER_MARKERS))

    missing = [lib for lib in expected if lib not in have]
    for lib in expected:
        if lib in have:
            ok("%s -- in %s" % (lib, ", ".join(have[lib])))
        else:
            warn("MISSING: %s" % lib)

    if missing:
        warn("the set is INCOMPLETE: %d of the %d libraries the game asks"
             " for are not there" % (len(missing), len(expected)))
        return 1
    ok("the set carries every library the game asks for")
    return 0


if __name__ == "__main__":
    sys.exit(main())