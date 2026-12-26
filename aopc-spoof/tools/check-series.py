#!/usr/bin/env python3
"""check-series.py -- do the README, the links and the list agree?

The patch series is carried by LINKS: the one copy of every patch lives in
the port tree's own patches/, and this repository points at it.  Three
places name the series -- the README's tables, the links on disk and the
list in tools/lib.sh -- and a mirror that names it three ways can say
three different things.

    tools/check-series.py <repo-root>

This check walks the links on disk and compares them with the other two.
It changes nothing.

Exit code 0 means the three agree.  Exit code 1 means they do not: a
patch the README does not mention, a README row with no link behind it, a
row listed twice, a link that is a copy and not a link, or a link that
tools/lib.sh does not know about.
"""

import os
import re
import sys


# The directory of links, relative to this repository's root.
PATCHES_DIR = "patches"

# A link's series position: the four digits its filename starts with.
NUMBER = re.compile(r"^(\d{4})-")

# A README row that names a patch: "| `0001` | what it does |".
ROW = re.compile(r"^\|\s*`(\d{4})`\s*\|")

# The list in tools/lib.sh: the entries between "SPOOF_LINKS=(" and ")".
LIST = re.compile(r"SPOOF_LINKS=\(([^)]*)\)", re.S)
ENTRY = re.compile(r'"([^"]+)"')


def read(path):
    with open(path, "r", encoding="utf-8") as handle:
        return handle.read()


def heading_of(rel_dir):
    """The README heading that names a directory of links.

    "android/bionic" is the "bionic" section and "android/frameworks/base"
    is the "frameworks/base" one; a directory outside android/ names
    itself.
    """
    if rel_dir.startswith("android/"):
        return rel_dir[len("android/"):]
    return rel_dir


def readme_tables(readme):
    """The patch numbers each README section names, and the duplicates."""
    tables = {}
    duplicates = []
    section = None
    for line in readme.splitlines():
        if line.startswith("#"):
            section = line.lstrip("#").strip()
            continue
        if not section:
            continue
        found = ROW.match(line)
        if not found:
            continue
        number = found.group(1)
        tables.setdefault(section, [])
        if number in tables[section]:
            duplicates.append((section, number))
        tables[section].append(number)
    return tables, duplicates


def lib_list(lib_sh):
    """The entries of SPOOF_LINKS, as the paths they name."""
    found = LIST.search(read(lib_sh))
    if not found:
        return None
    return ENTRY.findall(found.group(1))


def main(argv):
    if len(argv) != 2:
        sys.stderr.write(__doc__)
        return 2
    repo_root = argv[1]

    patches_root = os.path.join(repo_root, PATCHES_DIR)
    if not os.path.isdir(patches_root):
        sys.stderr.write("check-series.py: there is no %s/\n" % PATCHES_DIR)
        return 1

    bad = 0

    # The links on disk: every tree that holds one.
    links = {}
    for dirpath, dirnames, filenames in os.walk(patches_root):
        dirnames.sort()
        for name in sorted(filenames):
            full = os.path.join(dirpath, name)
            rel = os.path.relpath(full, repo_root)
            if not os.path.islink(full):
                print("  !! %s is a copy, not a link: the series has one copy, in the port tree" % rel)
                bad += 1
                continue
            rel_dir = os.path.relpath(os.path.dirname(full), patches_root)
            links.setdefault(rel_dir, {})[name] = os.path.relpath(full, patches_root)

    # The README's tables.
    tables, duplicates = readme_tables(read(os.path.join(repo_root, "README.md")))
    for section, number in duplicates:
        print("  !! the README names %s twice in the %s section" % (number, section))
        bad += 1

    for rel_dir, entries in sorted(links.items()):
        wanted = heading_of(rel_dir)
        named = None
        for section, numbers in tables.items():
            if section == wanted or section.startswith(wanted + " "):
                named = numbers
                break
        if named is None:
            print("  !! the README has no section for %s" % rel_dir)
            bad += 1
            continue
        on_disk = set()
        for name in entries:
            found = NUMBER.match(name)
            if not found:
                print("  !! %s/%s does not start with a series number" % (rel_dir, name))
                bad += 1
                continue
            on_disk.add(found.group(1))
        for number in sorted(on_disk - set(named)):
            print("  !! the README does not mention %s %s, and the link is there" % (rel_dir, number))
            bad += 1
        for number in sorted(set(named) - on_disk):
            print("  !! the README names %s %s, and there is no link for it" % (rel_dir, number))
            bad += 1

    # The list in tools/lib.sh: it must name the links that are there.
    listed = lib_list(os.path.join(repo_root, "tools", "lib.sh"))
    if listed is None:
        print("  !! tools/lib.sh has no SPOOF_LINKS list")
        return 1
    on_disk = set()
    for entries in links.values():
        on_disk.update(entries.values())
    for rel in sorted(on_disk - set(listed)):
        print("  !! %s is a link and tools/lib.sh does not name it" % rel)
        bad += 1
    for rel in sorted(set(listed) - on_disk):
        print("  !! tools/lib.sh names %s and there is no link for it" % rel)
        bad += 1

    if bad:
        print("  !! the series is named %d way(s) and they do not agree" % bad)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
