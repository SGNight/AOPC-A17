#!/usr/bin/env python3
"""Check the Mesa Soong conversion's file list against the Mesa tree.

Upstream Mesa ships no .bp files at all, so every Android.bp in the tree
comes from the port's own conversion (patches/android/external/mesa3d/
0013). That conversion is a *patch*, so a rebase that renames or removes
an upstream file leaves it naming a path that no longer exists -- and the
patch still applies cleanly. The failure lands one step later, in the
build, with a message that names a file rather than a patch:

    error: external/mesa3d/src/vulkan/runtime/bvh/Android.bp:195:1:
    module "morton.spv.h": module source path
    "external/mesa3d/src/vulkan/runtime/bvh/morton.comp" does not exist

That is a multi-minute compile to learn what a second of reading can.
This walks the conversion's own file lists -- the `srcs` of every module
and filegroup, the include directories, and the files the genrule
commands point at -- and checks each one against the tree.

Files a genrule *produces* (its `out:` list) are not expected to exist:
they are what the rule writes. Everything else has to be there.
"""
import os
import re
import sys

X86_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TREE = os.environ.get("MESA_TREE", os.path.join(X86_ROOT, "android_17",
                                                  "external", "mesa3d"))

PATHLIKE = re.compile(r"^[A-Za-z0-9_./+-]+$")
SUFFIXES = (".c", ".h", ".cpp", ".cc", ".hpp", ".comp", ".spv", ".inc",
            ".S", ".s", ".rs", ".py", ".build", ".json", ".txt", ".md",
            ".yaml", ".yml", ".toml")


def quoted_strings(block):
    return re.findall(r'"([^"]*)"', block)


def blocks(text, key):
    """The contents of every `key: [ ... ]` list in the file."""
    out = []
    for m in re.finditer(r"^\s*%s:\s*\[" % key, text, re.M):
        i = m.end()
        depth = 1
        while i < len(text) and depth:
            if text[i] == "[":
                depth += 1
            elif text[i] == "]":
                depth -= 1
            i += 1
        out.append(text[m.end():i - 1])
    return out


def bp_files(tree):
    found = []
    for root, dirs, files in os.walk(tree):
        dirs[:] = [d for d in dirs if d not in (".git", "out", "subprojects")]
        for f in files:
            if f == "Android.bp":
                found.append(os.path.join(root, f))
    found.sort()
    return found


def read(path):
    with open(path, encoding="utf-8", errors="replace") as fh:
        return fh.read()


def defined_modules(paths):
    """Every module name the tree's own bp files define."""
    names = set()
    for bp in paths:
        names.update(re.findall(r'^\s*name:\s*"([^"]+)"', read(bp), re.M))
    return names


def generated_outputs(paths):
    """Every path a genrule produces: those do not exist until it runs."""
    outs = set()
    for bp in paths:
        for blk in blocks(read(bp), "out"):
            for s in quoted_strings(blk):
                outs.add(s)
                outs.add(os.path.basename(s))
    return outs


def location_refs(text):
    """The file names inside $(location ...) in the genrule commands."""
    return re.findall(r"\$\(location\s+([A-Za-z0-9_./+-]+)\s*\)", text)


def main():
    if not os.path.isdir(TREE):
        print("SKIP: the Mesa tree is not here (%s)" % TREE)
        return 0

    paths = bp_files(TREE)
    modules = defined_modules(paths)
    generated = generated_outputs(paths)

    problems = []
    for bp in paths:
        rel = os.path.relpath(bp, TREE)
        bpdir = os.path.dirname(bp)
        text = read(bp)

        for key in ("srcs", "export_include_dirs", "include_dirs"):
            for blk in blocks(text, key):
                for s in quoted_strings(blk):
                    if not s or s.startswith(":"):
                        continue
                    if not PATHLIKE.match(s):
                        continue
                    if key == "srcs" and not ("/" in s or s.endswith(SUFFIXES)):
                        continue
                    if key != "srcs" and "/" not in s:
                        continue
                    if s in generated or os.path.basename(s) in generated:
                        continue
                    if not (os.path.exists(os.path.join(bpdir, s))
                            or os.path.exists(os.path.join(TREE, s))):
                        problems.append((rel, key, s))

        for s in location_refs(text):
            if s in modules:
                continue                      # a tool or a generated module
            if s in generated or os.path.basename(s) in generated:
                continue                      # the rule's own output
            if "/" in s:
                if not (os.path.exists(os.path.join(bpdir, s))
                        or os.path.exists(os.path.join(TREE, s))):
                    problems.append((rel, "$(location)", s))
            elif s.endswith(SUFFIXES):
                if not (os.path.exists(os.path.join(bpdir, s))
                        or os.path.exists(os.path.join(TREE, s))):
                    problems.append((rel, "$(location)", s))

    if not problems:
        print("OK: every source path the Mesa conversion names exists")
        return 0
    for rel, key, s in problems:
        print("%-58s %-14s %s" % (rel, key, s))
    print("%d stale path(s)" % len(problems))
    return 1


if __name__ == "__main__":
    sys.exit(main())
