#!/usr/bin/env python3
"""Check the XML the patch series changes for the two comment traps.

1. "--" inside an XML comment: the XML parser rejects it, and aapt2 only
   reports it after a multi-minute build.
2. A resource reference inside an XML comment: harmless to the parser, but the
   port's precheck treats it as a missing declaration, and a comment that
   names a resource is usually there because that resource was renamed.

Only the comments the series touches are checked. Stock AOSP comments are not
ours to fix, and they do contain resource references.

Run from the repo root. The file list comes from the patch series itself, so it
cannot drift away from what the patches actually change.
"""
import os
import re
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TREE = os.path.join(ROOT, "android_17", "frameworks", "base")
PATCH_DIR = os.path.join(ROOT, "patches", "android", "frameworks", "base")
BASE = os.environ.get("BASE", "94b4c163b7df")

RESOURCE_REF = re.compile(r"@(string|drawable|color|dimen|style|layout|bool|integer|array|attr)/")
COMMENT = re.compile(r"<!--(.*?)-->", re.S)
HUNK = re.compile(r"^@@ -\S+ \+(\d+)(?:,(\d+))? @@")


def series_xml_files():
    """Every .xml the patch series adds or changes, as a path under the tree."""
    found = set()
    for name in sorted(os.listdir(PATCH_DIR)):
        if not name.endswith(".patch"):
            continue
        with open(os.path.join(PATCH_DIR, name), encoding="utf-8", errors="replace") as fh:
            for line in fh:
                if line.startswith("+++ b/"):
                    path = line[6:].strip()
                    if path.endswith(".xml"):
                        found.add(path)
    return sorted(found)


def changed_lines(rel):
    """The line numbers in the tree version of rel that the series touches."""
    out = subprocess.run(
        ["git", "-C", TREE, "diff", "--unified=0", BASE, "HEAD", "--", rel],
        capture_output=True, text=True)
    lines = set()
    for line in out.stdout.split("\n"):
        m = HUNK.match(line)
        if not m:
            continue
        start = int(m.group(1))
        count = int(m.group(2)) if m.group(2) else 1
        if count == 0:
            continue
        lines.update(range(start, start + count))
    return lines


def main():
    files = series_xml_files()
    if not files:
        print("no xml in the patch series")
        return 0
    fails = 0
    checked_comments = 0
    for rel in files:
        full = os.path.join(TREE, rel)
        if not os.path.exists(full):
            print(f"  FAIL {rel}: not in the tree")
            fails += 1
            continue
        touched = changed_lines(rel)
        text = open(full, encoding="utf-8", errors="replace").read()
        for m in COMMENT.finditer(text):
            body = m.group(1)
            first_line = text[:m.start()].count("\n") + 1
            last_line = first_line + body.count("\n")
            if not any(first_line <= n <= last_line for n in touched):
                continue
            checked_comments += 1
            if "--" in body:
                print(f"  FAIL {rel}:{first_line}: '--' inside an XML comment")
                fails += 1
            if RESOURCE_REF.search(body):
                print(f"  FAIL {rel}:{first_line}: a resource reference inside an XML comment")
                fails += 1
    print(f"checked {len(files)} xml file(s) from the patch series, "
          f"{checked_comments} comment(s) the series touches: "
          f"{'clean' if fails == 0 else str(fails) + ' problem(s)'}")
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main())
