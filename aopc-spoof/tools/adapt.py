#!/usr/bin/env python3
"""adapt.py -- make a port tool runnable from this repository.

The port's tools resolve the port's tree from their own path: a tool in
tools/ finds the tree at "..".  A copy that lives in this repository is one
level deeper (aopc-spoof/tools/x.sh), and the port's tree may not be next to
it at all -- so the copy resolves the tree from AOPC_PORT_ROOT and falls back
to the tree it sits in.

    tools/adapt.py forward  <in> <out>    # port tool  -> repository copy
    tools/adapt.py reverse  <in> <out>    # repository copy -> port tool

The transformation is a literal substitution in both directions, so the two
are exact inverses and a round trip is byte-identical.  That is what lets
tools/check-drift.sh compare the two sides without guessing: it adapts the
port's tool forward and compares the result with the copy here.

Nothing is invented: a file that carries none of the known root expressions
is copied unchanged.

A file that carries a root expression this script does NOT know is the one
case that matters: the copy would resolve the wrong tree, and the tool would
read or write the wrong thing.  So that case says so, loudly, and the callers
let the warning through.
"""

import sys

# (port expression, repository expression) -- forward.
FORWARD = (
    (
        'X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"',
        'X86_ROOT="${AOPC_PORT_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}"',
    ),
    (
        'ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)',
        'ROOT="${AOPC_PORT_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}"',
    ),
    (
        "REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))",
        'REPO = os.environ.get("AOPC_PORT_ROOT") or os.path.dirname('
        'os.path.dirname(os.path.dirname(os.path.abspath(__file__))))',
    ),
)

# What a file that resolves the tree looks like, when this script does not
# know how.  A file with none of them is a file that does not need adapting.
ROOT_MARKERS = ("BASH_SOURCE", "__file__")


def apply(text, direction):
    """Apply the substitutions in one direction."""
    pairs = FORWARD if direction == "forward" else tuple(
        (repo, port) for port, repo in FORWARD
    )
    hits = 0
    for old, new in pairs:
        if old in text:
            hits += text.count(old)
            text = text.replace(old, new)
    return text, hits


def main(argv):
    if len(argv) != 4 or argv[1] not in ("forward", "reverse"):
        sys.stderr.write(__doc__)
        return 2
    direction, src, dst = argv[1], argv[2], argv[3]
    with open(src, "r", encoding="utf-8") as handle:
        text = handle.read()
    out, hits = apply(text, direction)
    with open(dst, "w", encoding="utf-8") as handle:
        handle.write(out)
    if hits == 0 and any(marker in text for marker in ROOT_MARKERS):
        sys.stderr.write(
            "adapt.py: %s resolves the tree in a way this script does not know: "
            "the copy would look in the wrong place\n" % src
        )
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
