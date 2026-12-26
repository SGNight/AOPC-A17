#!/usr/bin/env python3
"""gl-loader-exports.py -- the names the platform's GLES loader exports.

The extension filter (tools/gl-extension-safety.py) needs the loader's exported
names: a name the loader does not export resolves to a NULL when a game looks
it up with eglGetProcAddress, and a call through that NULL is a jump to
address zero.  Measured: the guest jumped to pc 0x4, three runs out of three
(2026-11-21, Free Fire Max).

The names are usually taken from a BUILT loader:

    adb -s 192.168.31.182:33445 pull /system/lib64/libGLESv2.so /tmp/libGLESv2.so
    readelf -W --dyn-syms /tmp/libGLESv2.so | awk '$7!="UND" && $4=="FUNC" {print $8}' \
        | sed 's/@.*//' | sort -u

but a build is not always there, and a build is not always the tree's current
state.  The runtime loader is built from two files -- libs/GLES2/gl2_api.in
and libs/GLES2/gl2ext_api.in -- and every API_ENTRY(...) in them is one
exported function: 358 + 492 = 850 names, which is the number of FUNC
symbols the built library exports.  So the tree can answer the question
without a build, and a change to the loader's export set is visible in the
sources the moment it is made.

A name in those files is not an export on its own.  The loader is built
-fvisibility=hidden and the built library carries no version script, so a
name leaves the library only when something has declared it with the
DEFAULT visibility.  Every name the Khronos header (GLES2/gl2ext.h)
declares gets that for free; the four ARM and OVR names of patch 0034 are
not in the header, so they needed a declaration of their own in
GLES2/gl2.cpp -- until they had one the built library exported 846 names
where the sources named 850, and the four resolved to NULL.

    python3.11 tools/gl-loader-exports.py [--tree <path>]

One name per line, sorted.  The default tree is android_17/frameworks/native/opengl.

**Run it with python3.11.**  The shebang is `python3`, because that is what every
other validator in this repo uses, but the port's tooling needs 3.11 and the
host's default 3.14 is not it -- so the supported way to run this is the one in
the command line above, and the shebang is only there for a direct
./gl-loader-exports.py.

SPDX-License-Identifier: Apache-2.0
"""

import argparse
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DEFAULT_TREE = ROOT / "android_17" / "frameworks" / "native" / "opengl"

# The two files the runtime loader is built from.  Every API_ENTRY(...) in
# them is one exported function.
SOURCES = ("libs/GLES2/gl2_api.in", "libs/GLES2/gl2ext_api.in")

# API_ENTRY(glFoo) -- the name is the one between the parentheses.
API_ENTRY = re.compile(r"API_ENTRY\((\w+)\)")


def exported_name(name):
    """The name the library exports, for one API_ENTRY name.

    Six of the entries are the INTERNAL forwarders -- __glGetString,
    __glGetStringi, __glGetBooleanv, __glGetFloatv, __glGetIntegerv and
    __glGetInteger64v -- and the symbol the library exports is the same name
    without the __: gl2.cpp defines the public one, and the __ one is the
    internal path to the driver hook.  So the __ is dropped here, or the
    list would name six symbols the library does not have and miss the six it
    does.
    """
    if name.startswith("__"):
        return name[2:]
    return name


def exported_names(tree):
    """The names the tree's loader sources export, sorted and unique.

    The order is the byte order (what Python's sorted() gives), so a shell
    comparison has to be made in the C locale: LC_ALL=C sort, and comm under
    the same locale, or comm compares with the shell's collation and reports
    differences that are not there.
    """
    names = set()
    for rel in SOURCES:
        path = tree / rel
        if not path.is_file():
            raise IOError("%s is not there" % path)
        for line in path.read_text().splitlines():
            for match in API_ENTRY.finditer(line):
                names.add(exported_name(match.group(1)))
    return sorted(names)


def main(argv):
    parser = argparse.ArgumentParser(
        description="print the names the platform's GLES loader exports")
    parser.add_argument("--tree", default=str(DEFAULT_TREE),
                        help="the opengl directory (default: %s)" % DEFAULT_TREE)
    args = parser.parse_args(argv)
    tree = Path(args.tree)
    try:
        names = exported_names(tree)
    except IOError as exc:
        print("error: %s" % exc, file=sys.stderr)
        return 2
    for name in names:
        print(name)
    print("%d name(s) from %s" % (len(names), tree), file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
