#!/usr/bin/env python3
"""Print the harness's source list, taken from the module that owns it.

The harness (com.aopc.keymapper.tests) is built three ways: by Soong, by the host
runner and by tools/build-keymapper-tests.sh. Each of those needs the same list of
sources -- the classes under test and the test classes -- and the list lives in the
module's own Android.bp, because that is the one the shipping build reads.

A second copy of that list is a second thing to forget. The module was Java until
2026-11-15 and every copy of the list was updated then; before that, the Soong module
had been missing two files the tests named (DricTest and DricMesaTest), and nothing said
so, because the harness is not in PRODUCT_PACKAGES and is only built when someone asks
for it by name. So: the list is read out of the Android.bp, not written down twice.

usage: list-module-srcs.py [module-name] [path-to-Android.bp]

Prints one source path per line, relative to the directory the Android.bp is in,
globs expanded.
"""

import os
import re
import sys


def block_after(text, anchor, start):
    """Return the text of the brace-delimited block that starts at `start`."""
    depth = 0
    i = start
    while i < len(text):
        c = text[i]
        if c == "{":
            depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0:
                return text[start:i + 1]
        i += 1
    raise SystemExit("list-module-srcs: the block at %d never closes" % start)


def find_module(text, name):
    """Return the text of the module block whose name is `name`."""
    at = 0
    while True:
        at = text.find("android_app {", at)
        if at < 0:
            raise SystemExit("list-module-srcs: no android_app block for %s" % name)
        block = block_after(text, "android_app {", at)
        if ('name: "%s"' % name) in block:
            return block
        at += 1


def srcs_of(block):
    """Return the srcs list of a module block."""
    at = block.find("srcs:")
    if at < 0:
        raise SystemExit("list-module-srcs: the module has no srcs")
    open_bracket = block.index("[", at)
    depth = 0
    i = open_bracket
    while i < len(block):
        if block[i] == "[":
            depth += 1
        elif block[i] == "]":
            depth -= 1
            if depth == 0:
                break
        i += 1
    body = block[open_bracket + 1:i]
    # The list carries comments: they say why a file is in it, and they are worth
    # having. A comment has to go before the list is split on commas, because a
    # comment's own commas would otherwise look like the end of an entry.
    body = re.sub(r"//[^\n]*", "", body)
    out = []
    for piece in body.split(","):
        piece = piece.strip()
        if not piece:
            continue
        if piece.startswith('"') and piece.endswith('"'):
            out.append(piece[1:-1])
        else:
            raise SystemExit("list-module-srcs: cannot read the src %r" % piece)
    return out


def glob_to_regex(pattern):
    """Soong's glob, as a regex.

    Soong's `**` matches zero or more directories, so `tests/**/*.kt` also matches
    `tests/MapDocumentTest.kt`. Python's fnmatch does not do that -- its `*` matches
    a slash, so `tests/**/*.kt` would demand a second directory and miss every
    file that sits directly in tests/.
    """
    out = ["^"]
    i = 0
    while i < len(pattern):
        c = pattern[i]
        if pattern.startswith("**/", i):
            out.append("(?:.*/)?")
            i += 3
        elif c == "*":
            out.append("[^/]*")
            i += 1
        elif c == "?":
            out.append("[^/]")
            i += 1
        else:
            out.append(re.escape(c))
            i += 1
    out.append("$")
    return re.compile("".join(out))


def expand(root, pattern):
    """Expand one src pattern relative to the module's directory."""
    if any(c in pattern for c in "*?["):
        matcher = glob_to_regex(pattern)
        out = []
        for dirpath, dirnames, filenames in os.walk(root):
            dirnames[:] = [d for d in dirnames if d != "out"]
            for name in filenames:
                full = os.path.relpath(os.path.join(dirpath, name), root)
                if matcher.match(full):
                    out.append(full)
        return sorted(out)
    return [pattern]


def main():
    name = sys.argv[1] if len(sys.argv) > 1 else "GamesManagerTest"
    bp = sys.argv[2] if len(sys.argv) > 2 else os.path.join(
        os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))),
        "aopc-keymapper", "app", "Android.bp")
    root = os.path.dirname(os.path.abspath(bp))
    with open(bp, "r", encoding="utf-8") as handle:
        text = handle.read()

    patterns = srcs_of(find_module(text, name))
    files = []
    for pattern in patterns:
        for path in expand(root, pattern):
            if path not in files:
                files.append(path)

    missing = [p for p in patterns
               if not any(c in p for c in "*?[")
               and not os.path.exists(os.path.join(root, p))]
    if missing:
        raise SystemExit("list-module-srcs: %s names a file that is not there: %s"
                         % (name, ", ".join(missing)))

    for path in files:
        print(path)


if __name__ == "__main__":
    main()
