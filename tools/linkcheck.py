#!/usr/bin/env python3
"""Every relative link in the port's own markdown must resolve.

Run it from anywhere:  python3 tools/linkcheck.py

WHY IT WALKS GIT, NOT THE FILESYSTEM
------------------------------------
The first version of this walked the tree and skipped a hardcoded list of
directory names. That was wrong in a way that only showed up later: the
gitignored trees (tools/aopc-spoof, android_17/, linux/, out/)
each carry their own markdown, and the upstream ones carry links that are
broken ON PURPOSE -- a fetched tree's READMEs point at "/READMEs/README_es-AR.md",
which is a web-absolute path in the project's own site, not a file here.

So the set of files to check is "the files this repository tracks (plus the
new, not-yet-ignored ones)", which is exactly what

    git ls-files --cached --others --exclude-standard -- '*.md'

prints. The exclusion is then structural: a tree that is gitignored cannot
contribute a broken link, and a tree that is tracked is checked. If a new
fetched tree is added to .gitignore, this script needs no edit.

WHAT IS EXEMPT
--------------
docs/log.md and CHANGELOG.md are append-only records of what was written at
the time. The repo's own cleanup commit (4524bf3) deliberately left their
links to pages that no longer exist: history is history.
"""
import os
import re
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
EXEMPT = {"docs/log.md", "CHANGELOG.md"}
LINK = re.compile(r"\[[^\]]*\]\(([^)]+)\)")


def markdown_files():
    """Every markdown file git knows about, ignored trees excluded."""
    out = subprocess.run(
        ["git", "-C", ROOT, "ls-files", "--cached", "--others",
         "--exclude-standard", "--", "*.md"],
        capture_output=True, text=True, check=True).stdout
    files = []
    for line in out.splitlines():
        line = line.strip()
        if line and line not in EXEMPT:
            files.append(os.path.join(ROOT, line))
    return sorted(files)


def main():
    broken = []
    checked = 0
    files = markdown_files()
    for path in files:
        rel = os.path.relpath(path, ROOT)
        with open(path, encoding="utf-8", errors="replace") as fh:
            text = fh.read()
        for m in LINK.finditer(text):
            target = m.group(1).strip()
            if target.startswith(("http", "#", "mailto:")):
                continue
            clean = target.split("#", 1)[0]
            if not clean:
                continue
            checked += 1
            resolved = os.path.normpath(os.path.join(os.path.dirname(path), clean))
            if not os.path.exists(resolved):
                broken.append((rel, target))

    print("checked %d relative links in %d markdown files (gitignored trees excluded)"
          % (checked, len(files)))
    if broken:
        print("BROKEN: %d" % len(broken))
        for rel, target in broken:
            print("  %-56s -> %s" % (rel, target))
        return 1
    print("every one of them resolves")
    return 0


if __name__ == "__main__":
    sys.exit(main())
