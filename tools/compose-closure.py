#!/usr/bin/env python3
"""The classpath of a set of tree modules.

The Games Manager's screens are Compose, and Compose is in the tree as prebuilts: an AAR is
a zip whose classes.jar is the code. This walks the tree's own module graph -- the
`static_libs` lists in the m2repository's generated Android.bp files -- and prints the jars
that make up the closure of the requested root modules.

The module graph is the tree's, not a list written by hand, so the closure cannot drift away
from what Soong links. The few modules that are not in the m2repository (the Kotlin standard
library, the coroutines, jspecify) are mapped to their prebuilts by hand and say so.

Usage:
  tools/compose-closure.py --extract out-keymapper/compose-libs <module> [...]
  tools/compose-closure.py --list <module> [...]
"""
import os
import re
import shutil
import sys
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
AOSP = os.path.join(ROOT, "android_17")
M2 = os.path.join(AOSP, "prebuilts/sdk/current/androidx/m2repository")

# The modules the m2repository does not carry. Each is a prebuilt jar in the tree.
EXTERNAL = {
    "kotlin-stdlib": ["external/kotlinc/lib/kotlin-stdlib.jar"],
    "kotlin-stdlib-jdk7": ["external/kotlinc/lib/kotlin-stdlib-jdk7.jar"],
    "kotlin-stdlib-jdk8": ["external/kotlinc/lib/kotlin-stdlib-jdk8.jar"],
    "kotlinx_coroutines": ["external/kotlinc/lib/kotlinx-coroutines-core-jvm.jar"],
    "guava-listenablefuture-prebuilt-jar": [
        "prebuilts/tools/common/m2/repository/com/google/guava/guava/listenablefuture/1.0/"
        "listenablefuture-1.0.jar",
    ],
    # jspecify and kotlinx_serialization_core are annotations: CLASS retention, so nothing
    # needs them at runtime and javac is happy without them.
    "jspecify": [],
    "kotlinx_serialization_core": [],
    # The coroutines' Android half is two files and no prebuilt jar: it is compiled with the
    # app's own Kotlin.
    "kotlinx_coroutines_android": [],
}

NAME_RE = re.compile(r'^\s*name:\s*"([^"]+)"', re.M)
AAR_RE = re.compile(r'^\s*aars:\s*\[([^\]]*)\]', re.M | re.S)
JAR_RE = re.compile(r'^\s*jars:\s*\[([^\]]*)\]', re.M | re.S)
STATIC_RE = re.compile(r'^\s*static_libs:\s*\[([^\]]*)\]', re.M | re.S)
STR_RE = re.compile(r'"([^"]+)"')


def scan_modules():
    """Every module the m2repository defines: name -> (dir, static_libs, artifacts)."""
    modules = {}
    for base, _dirs, files in os.walk(M2):
        if "Android.bp" not in files:
            continue
        text = open(os.path.join(base, "Android.bp"), encoding="utf-8").read()
        name = NAME_RE.search(text)
        if not name:
            continue
        statics = []
        match = STATIC_RE.search(text)
        if match:
            statics = [s for s in STR_RE.findall(match.group(1)) if "/" not in s]
        artifacts = []
        match = AAR_RE.search(text)
        if match:
            artifacts += [os.path.join(base, a) for a in STR_RE.findall(match.group(1))]
        match = JAR_RE.search(text)
        if match:
            artifacts += [os.path.join(base, a) for a in STR_RE.findall(match.group(1))]
        modules[name.group(1)] = (base, statics, artifacts)
    return modules


def closure(modules, roots):
    """The roots and everything they pull in, in a stable order."""
    seen = []
    stack = list(roots)
    while stack:
        name = stack.pop(0)
        if name in seen:
            continue
        seen.append(name)
        if name in EXTERNAL:
            continue
        entry = modules.get(name)
        if entry is None:
            sys.stderr.write("compose-closure: unknown module %s\n" % name)
            continue
        stack = entry[1] + stack
    return seen


def extract(aar, out_dir):
    """The classes.jar of an AAR, unpacked once and kept."""
    target = os.path.join(out_dir, os.path.basename(aar) + ".jar")
    aar_mtime = os.path.getmtime(aar)
    if os.path.exists(target) and os.path.getmtime(target) >= aar_mtime:
        return target
    with zipfile.ZipFile(aar) as zf:
        with zf.open("classes.jar") as src, open(target, "wb") as dst:
            shutil.copyfileobj(src, dst)
    return target


def main(argv):
    out_dir = None
    roots = []
    for arg in argv:
        if arg == "--extract":
            out_dir = os.path.join(ROOT, "out-keymapper", "compose-libs")
            continue
        if arg.startswith("--"):
            continue
        roots.append(arg)
    if not roots:
        sys.stderr.write(__doc__)
        return 2

    modules = scan_modules()
    names = closure(modules, roots)
    if out_dir:
        os.makedirs(out_dir, exist_ok=True)

    for name in names:
        if name in EXTERNAL:
            for jar in EXTERNAL[name]:
                print(os.path.join(AOSP, jar))
            continue
        for art in modules[name][2]:
            if art.endswith(".aar"):
                print(extract(art, out_dir) if out_dir else art)
            else:
                print(art)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
