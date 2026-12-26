#!/usr/bin/env python3
"""check-excerpts.py -- are the port's files still carrying the blocks quoted here?

The repository mirrors the spoof's own files byte for byte (tools/lib.sh).
A few of the port's files carry the spoof inside a much larger file -- the
init rc, the seed script, the build file -- and those are quoted as excerpts
instead.  An excerpt is a block copied out of one of them, and this check says
whether the block is still there.

    tools/check-excerpts.py <port-root>

Exit code 0 means every excerpt is still in the port's file.  Exit code 1
means one is not, and the fix is to copy the new block out of the port's file
-- or to change the port's file, if the excerpt is the one that is wrong.
"""

import os
import sys


def read(path):
    with open(path, "r", encoding="utf-8") as handle:
        return handle.read()


def main(argv):
    if len(argv) != 2:
        sys.stderr.write(__doc__)
        return 2
    port_root = argv[1]
    repo_root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    manifest = os.path.join(repo_root, "excerpts", "MANIFEST")

    if not os.path.exists(manifest):
        sys.stderr.write("check-excerpts.py: there is no excerpts/MANIFEST\n")
        return 1

    bad = 0
    for line in read(manifest).splitlines():
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        if "|" not in line:
            sys.stderr.write("check-excerpts.py: bad manifest line: %s\n" % line)
            return 2
        port_rel, excerpt_rel = (part.strip() for part in line.split("|", 1))
        port_file = os.path.join(port_root, port_rel)
        excerpt_file = os.path.join(repo_root, excerpt_rel)
        if not os.path.exists(port_file):
            print("  !! the port tree does not have %s" % port_rel)
            bad += 1
            continue
        if not os.path.exists(excerpt_file):
            print("  !! the repository does not have %s" % excerpt_rel)
            bad += 1
            continue
        excerpt = read(excerpt_file)
        if excerpt and excerpt not in read(port_file):
            print("  !! the excerpt %s is not in the port tree's %s any more"
                  % (excerpt_rel, port_rel))
            bad += 1
    if bad:
        print("  !! %d excerpt(s) drifted from the port tree" % bad)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
