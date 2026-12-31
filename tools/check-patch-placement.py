#!/usr/bin/env python3
"""check-patch-placement.py -- did each port patch land in the right place?

The port's gate (tools/check-patch-series.sh) proves that every patch series
*applies* onto the pristine r2 base and lands exactly on the tree that is
built.  That is not the same claim as "the patch still means what it said it
meant".  A 3-way merge can carry a hunk to a context that still matches while
the code it produces sits in a different scope than the one the patch was
written for -- and the build then stops with an error that names the symptom
rather than the cause.

The two failures the r2 build actually produced were both of that kind:

  * packages/apps/Settings -- the rebase put two new functions *inside* the
    functions they were meant to follow, so the file did not parse;
  * frameworks/base -- the port's private LockIconView() was a plain member
    where upstream's had been a ContentScope extension, so the body could no
    longer resolve currentAlpha().

So this tool measures the *place*.  For every file the port touches it builds
the port's contribution twice:

  * at the OLD base (the R1 base the port's patches were written against),
    by applying the pre-rebase patch series to it;
  * at the NEW base (r2), which is the tree that is built.

For each region the port added it records the *kind chain* of declarations
that enclose it -- class, function, block -- and the region's own text.  A
patch that still means the same thing has the same kind chain at both bases.
A patch whose kind chain changed landed in a different scope, and a human has
to read it.  The tool reports; it does not decide.

The bases come from the manifest for r2 and from the table below for R1.  The
R1 pins are the manifest's pins as they stood before the base move; they are
also in this repository's own history, in the manifest file as of commit
fd25e6f's parent, and the pre-rebase patch series is read from the tree's
history at OLD_PATCH_COMMIT.

Exit 0 = every added region sits in the same kind of scope at both bases.
Exit 1 = at least one region changed scope; the report says which.
"""

import argparse
import os
import re
import subprocess
import sys

# --- the R1 base, per project path -------------------------------------------
# The manifest's pins before the move to refs/tags/android-17.0.0_r2.
R1_BASES = {
    "art": "b753cf97923c3695338d21466fa14c57b480a59a",
    "bionic": "06356e41c5ed7b12220b24c05ba4fdb873b126a7",
    "build/make": "5ce6f787337d0223710bf7d4a16dbe6d2a35f777",
    "build/release": "c85f4aebe46714235599a9bd6430a0fe30c6e8d5",
    "build/soong": "6722dd8833db7482df1a2543ca3fcf67ddf0f7b1",
    "cts": "3d1bf2a7eb2b7aaa4636c854ef481f256c40c2dd",
    "external/minigbm": "ce79bbee67b3e2ea7abb110e1415e9ceceaa6471",
    "frameworks/base": "94b4c163b7dfe5ce3607f7bb8456f9573f7de57d",
    "frameworks/libs/binary_translation": "1290e88c60304844bd6e1c0778241ca249d64019",
    "frameworks/native": "ae266dcb706d083868578cfedce381ef44488a07",
    "hardware/interfaces": "0162af698935100a590b7359581ac8b1b80693e5",
    "packages/apps/Launcher3": "c612e6ece389f21c40f8cb9cd9a4b44239f00009",
    "packages/apps/Settings": "213829fb67f5e070029e0513a088f31bc8f5c1ed",
    "packages/modules/ConfigInfrastructure": "333bc8067efc529ef4d197fec2f4f2cae1ad2ece",
    "packages/modules/Connectivity": "347fbd34b368d19f0d87e908ea101eed3601a731",
    "system/core": "545d2487e38192a2ce25040897ced877cf6b4f53",
    "system/fs/fs_mgr": "157112fcbaa00b6e84c63146cfde249c56cd652c",
    "system/sepolicy": "e066568e98d86db31a9346d30977f3632fa7073c",
    "system/vold": "6d20a0078c2bcaa2499dc5d032f337bfe1182d9e",
}

# The pre-rebase patch series, read from this repository's history.
OLD_PATCH_COMMIT = "ee89fed"

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
AOSP = os.path.join(ROOT, "android_17")

# The vendored trees are tarballs that did not move with the base, and the
# kernel and the shim have their own bases; they are not part of this check.
SKIP_PROJECTS = {"external/mesa3d", "external/libdrm"}


def info(msg):
    sys.stdout.write("  \033[0;36m%s\033[0;34m%s\033[0m\n" % (msg, ""))


def ok(msg):
    sys.stdout.write("  \033[0;32mok\033[0m   %s\n" % msg)


def warn(msg):
    sys.stdout.write("  \033[0;33mwarn\033[0m %s\n" % msg)


def git(tree, *args):
    """Run git in a tree; return stdout as text, or None when it fails.

    The bytes are decoded with 'replace' because a tree carries binary files
    (an image, a prebuilt blob) and one of them must not stop the check.
    """
    proc = subprocess.run(
        ["git", "-C", tree] + list(args), capture_output=True
    )
    if proc.returncode != 0:
        return None
    return proc.stdout.decode("utf-8", errors="replace")


def repo_git(*args):
    proc = subprocess.run(
        ["git", "-C", ROOT] + list(args), capture_output=True, text=True
    )
    if proc.returncode != 0:
        return None
    return proc.stdout


def manifest_pins(path):
    """The manifest's SHA for every project path."""
    pins = {}
    with open(path, encoding="utf-8") as handle:
        for line in handle:
            match = re.search(
                r'<project name="([^"]+)" path="([^"]+)" revision="([0-9a-f]{40})"', line
            )
            if match:
                pins[match.group(2)] = match.group(3)
    return pins


# --- the kind chain -----------------------------------------------------------

# A declaration is a line that opens a scope.  The patterns are deliberately
# conservative: a wrong guess costs a false report, a missed declaration
# costs a missed move.
DECL_PATTERNS = [
    # Kotlin
    (re.compile(r"^\s*(?:(?:public|private|protected|internal|override|open|abstract|final|inline|suspend|operator|companion|tailrec|external|infix)\s+)*fun\b"), "fun"),
    (re.compile(r"^\s*(?:(?:public|private|protected|internal|abstract|open|sealed|data|inner|enum|annotation|value|companion|fun)\s+)*(?:class|interface|object)\b"), "type"),
    # Java
    (re.compile(r"^\s*(?:(?:public|private|protected|static|final|abstract|synchronized|native|default|strictfp)\s+)*(?:class|interface|enum|record)\b"), "type"),
    (re.compile(r"^\s*(?:(?:public|private|protected|static|final|abstract|synchronized|native|default)\s+)+[\w.<>,\[\]?]+\s+\w+\s*\([^;]*\)\s*(?:throws [\w., ]+)?\s*\{"), "fun"),
    # C / C++
    (re.compile(r"^[A-Za-z_][\w \*&:<>,\[\]]*\s+\**[A-Za-z_]\w*\s*\([^;]*\)\s*\{"), "fun"),
]

# A line that opens a block but is not a declaration: an if, a loop, a plain
# brace.  These are the scope kinds that matter for a change that moved
# "inside the function it was meant to follow".
BLOCK_PATTERNS = [
    (re.compile(r"^\s*(?:if|else|for|while|switch|catch|try|finally|do|when|with|synchronized)\b"), "block"),
    (re.compile(r"^\s*\{"), "block"),
]


def kind_of(line):
    """The scope kind a line opens, or None."""
    for pattern, kind in DECL_PATTERNS:
        if pattern.match(line):
            return kind
    for pattern, kind in BLOCK_PATTERNS:
        if pattern.match(line):
            return kind
    return None


# A declaration whose signature runs over several lines opens its brace on a
# line of its own -- ") {", ") : LockscreenElementProvider {" -- so the
# declaration has to be found by walking back to where it starts.
DECL_START = re.compile(
    r"^\s*(?:(?:public|private|protected|internal|static|final|abstract|override|"
    r"open|synchronized|native|default|sealed|data|inner|enum|annotation|value|"
    r"companion|inline|suspend|operator|tailrec|external|infix)\s+)*"
    r"(?:fun|class|interface|object|enum|record|constructor|init)\b"
)


def declaration_kind(lines, cursor):
    """The kind of the declaration whose scope opens on line `cursor`.

    A one-line declaration answers for itself.  A declaration whose signature
    runs over several lines is found by walking back to its first line, so a
    multi-line Kotlin or Java signature is not mistaken for an anonymous
    block.
    """
    kind = kind_of(lines[cursor])
    if kind:
        return kind
    for back in range(cursor - 1, max(cursor - 25, -1), -1):
        text = lines[back]
        if not text.strip():
            continue
        if DECL_START.match(text):
            return kind_of(text)
        # The parameter list of the declaration is above the brace: a line
        # that opens a parameter's default value is not the end of the
        # signature, so the walk goes on.
        if text.strip().endswith(";") or text.strip().endswith("}"):
            break
    return None


def kind_chain(lines, index):
    """The kinds of the scopes enclosing line `index` of `lines`.

    Walks upward, tracking brace depth, and collects the kind of every scope
    the line is inside, outermost first.
    """
    if index >= len(lines):
        index = len(lines) - 1
    chain = []
    depth = 0
    for cursor in range(index, -1, -1):
        text = lines[cursor]
        if not text.strip():
            continue
        opens = text.count("{")
        closes = text.count("}")
        if depth == 0 and opens > closes:
            kind = declaration_kind(lines, cursor)
            if kind:
                chain.append(kind)
        depth += closes - opens
        if depth < 0:
            depth = 0
    chain.reverse()
    return chain


# --- the added regions of a diff ---------------------------------------------

HUNK_RE = re.compile(r"^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@(.*)$")


def added_regions(diff_text, patched_lines_for):
    """Every region a diff adds, with the kind chain that encloses it.

    Returns a list of (kind_chain, text) where text is the added lines with
    their whitespace stripped.
    """
    regions = []
    lines = diff_text.split("\n")
    index = 0
    current = None
    while index < len(lines):
        line = lines[index]
        if line.startswith("diff --git "):
            current = None
        elif line.startswith("+++ b/"):
            current = line[6:].strip()
        elif line.startswith("@@") and current:
            match = HUNK_RE.match(line)
            if not match:
                index += 1
                continue
            new_start = int(match.group(3))
            added = []
            # The line in the patched file where the first added line lands.
            # new_start is the hunk's first line in the new file; every context
            # and every added line moves it on by one.
            at = new_start - 1
            first_at = None
            index += 1
            while index < len(lines):
                nxt = lines[index]
                if nxt.startswith("@@") or nxt.startswith("diff --git "):
                    break
                if nxt.startswith("+") and not nxt.startswith("+++"):
                    added.append(nxt[1:])
                    if first_at is None:
                        first_at = at
                    at += 1
                elif nxt.startswith("-"):
                    pass
                elif nxt.startswith(" ") or nxt == "":
                    at += 1
                elif nxt.startswith(chr(92)):
                    pass
                else:
                    break
                index += 1
            if not added:
                continue
            body = patched_lines_for(current)
            if body is None:
                continue
            chain = kind_chain(body, first_at)
            text = "\n".join(line.strip() for line in added if line.strip())
            # The file is part of the region's identity: the same code can be
            # added in two files, and the accepted-findings table is keyed by
            # the file and the code.
            regions.append((tuple(chain), "%s:%s" % (current, text)))
            continue
        index += 1
    return regions


# --- the receiver of a declaration -------------------------------------------

# The second way a patch can land in the wrong place is not nesting but
# context: upstream's function is an extension on a scope --
#
#     fun ContentScope.LockIcon(...)
#
# and the port's copy is a plain member --
#
#     private fun LockIconView(...)
#
# The body still compiles as far as the parser is concerned, but a name the
# body reads out of the scope -- currentAlpha() -- no longer resolves, and
# the compiler stops with "unresolved reference".  The nesting chain is the
# same in both cases, so the chain alone cannot see it; the *receiver* can.

KOTLIN_FUN = re.compile(
    r"^\s*(?:(?:public|private|protected|internal|override|open|abstract|final|inline|"
    r"suspend|operator|tailrec|external|infix|companion|actual|expect)\s+)*"
    r"fun\s+(?:<[^>]*>\s*)?(?:([\w.]+)\.)?([A-Za-z_]\w*)\s*\("
)


def declared_receivers(lines):
    """Every function declaration in the file, with the receiver it has.

    Kotlin: the extension receiver, or None for a plain member.  Java: the
    declaration's first parameter type, which is where the scope the method
    is called on lives.
    """
    found = {}
    for index, text in enumerate(lines):
        match = KOTLIN_FUN.match(text)
        if match:
            receiver = match.group(1)
            name = match.group(2)
            found.setdefault(name, set()).add(receiver or "")
            continue
        java = re.match(
            r"^\s*(?:(?:public|private|protected|static|final|abstract|synchronized|"
            r"native|default)\s+)+[\w.<>,\[\]?]+\s+([A-Za-z_]\w*)\s*\(([^)]*)\)",
            text,
        )
        if java:
            name = java.group(1)
            params = java.group(2).strip()
            first = params.split(",")[0].strip() if params else ""
            first = re.sub(r"@(?:Nullable|NonNull|GuardedBy|VisibleForTesting)\s*", "", first)
            found.setdefault(name, set()).add(first.split()[-1] if first else "")
    return found


def touched_functions(diff_text):
    """The names of the functions the port's own diff adds or changes.

    A receiver change matters for a function the port wrote or edited.  An
    upstream rename in a file the port merely touches is upstream's business
    and says nothing about the port, so the check is scoped to the port's
    own lines.
    """
    names = set()
    for line in diff_text.split("\n"):
        if not line.startswith(("+", "-")):
            continue
        if line.startswith(("+++", "---")):
            continue
        body = line[1:]
        match = KOTLIN_FUN.match(body)
        if match:
            names.add(match.group(2))
            continue
        java = re.search(
            r"(?:class|interface|enum|record|@interface)\s+([A-Za-z_]\w*)|"
            r"\s([A-Za-z_]\w*)\s*\([^;]*\)\s*(?:throws [\w., ]+)?\s*\{",
            body,
        )
        if java:
            names.add(java.group(1) or java.group(2))
    return names


def receiver_changes(tree, r1, r2, old_tree, new_tree):
    """The port's own functions whose receiver changed between the bases.

    A receiver change matters when the port's own function lost the scope it
    was written against -- the padlock's `ContentScope.LockIcon` is the case:
    the body reads `currentAlpha()` out of the scope, so a plain member stops
    compiling even though the file parses.
    """
    changed = []
    old_paths = diff_paths(git(tree, "diff", "--name-only", r1, old_tree))
    new_paths = diff_paths(git(tree, "diff", "--name-only", r2, new_tree))
    for path in set(old_paths) & set(new_paths):
        if not path.endswith((".kt", ".java")):
            continue
        old_text = git(tree, "show", "%s:%s" % (old_tree, path))
        new_text = git(tree, "show", "%s:%s" % (new_tree, path))
        if old_text is None or new_text is None:
            continue
        old_recv = declared_receivers(old_text.split("\n"))
        new_recv = declared_receivers(new_text.split("\n"))
        # The functions the port's own lines name, at either base.
        port_lines = git(tree, "diff", r1, old_tree, "--", path) or ""
        port_lines += git(tree, "diff", r2, new_tree, "--", path) or ""
        names = touched_functions(port_lines)
        for name in sorted(names):
            if name not in old_recv or name not in new_recv:
                continue
            if old_recv[name] != new_recv[name]:
                changed.append((path, name, sorted(old_recv[name]), sorted(new_recv[name])))
    return changed


def index_stamp(tree):
    """A fingerprint of the tree's own git index.

    The index is a file; the stamp is its size and mtime, which change when
    anything writes it.  The tree's index is the port's build state, and this
    script must not move it.
    """
    probe = subprocess.run(
        ["git", "-C", tree, "rev-parse", "--git-dir"], capture_output=True, text=True
    )
    if probe.returncode != 0:
        return None
    git_dir = probe.stdout.strip()
    if not os.path.isabs(git_dir):
        git_dir = os.path.join(tree, git_dir)
    path = os.path.join(git_dir, "index")
    try:
        info = os.stat(path)
    except OSError:
        return None
    return (info.st_size, info.st_mtime_ns)


# The findings that have been read and accepted.
#
# A finding here is not a defect: it is upstream r2's own restructuring or
# rename, and the port's code around it is right.  Each entry names the
# region and says WHY it is accepted, so the next reader does not have to
# re-derive it -- and so a NEW finding is not quietly added to the list.
#
# The key is the region's own first line of code: it is what the patch adds,
# so it identifies the region across the two bases.  The review that read
# them is docs/reviews/2026-12-17-ponytail-review-the-patches-land-in-the-right-place.md.
ACCEPTED = {
    # The port's copy of the lock icon regains upstream's ContentScope
    # receiver, which is what makes currentAlpha() resolve again.  This is
    # the fix for the padlock build failure, not a defect.
    "packages/SystemUI/compose/features/src/com/android/systemui/keyguard/ui/"
    "composable/elements/LockIconElementProvider.kt:LockIconView":
        "the port's copy regains upstream's ContentScope receiver -- the fix",
    # Upstream r2 rewrote calculateMaximizeBounds and isTaskMaximized with an
    # if/else; the port's replacement fills the branch upstream added.
    "libs/WindowManager/Shell/src/com/android/wm/shell/desktopmode/DesktopModeUtils.kt:"
    "// AOPC_x86: the display's own insets, not the shell's stable insets. "
    "The stable insets":
        "upstream r2 added the if/else the port's replacement fills",
    "libs/WindowManager/Shell/src/com/android/wm/shell/desktopmode/DesktopModeUtils.kt:"
    "// AOPC_x86: the same rectangle the maximise asks for, so that the two agree. "
    "The":
        "upstream r2 added the if/else the port's replacement fills",
    # isTwoColumn is a property upstream r2 introduced; the port's edit
    # removes the one branch inside it.
    "packages/SystemUI/src/com/android/systemui/keyguard/ui/viewmodel/"
    "LockscreenUpperRegionViewModel.kt:"
    "// aopc_x86: a posted notification no longer moves the clock.":
        "upstream r2 introduced the property the port's edit sits in",
}


def finding_key(text):
    """The key a finding is accepted under.

    A receiver finding names the file and the declaration; a scope finding
    is identified by the first line of the code the patch adds, which is the
    same at both bases.
    """
    if "\n" not in text:
        return text
    first = text.split("\n")[0].strip()
    return first


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--manifest",
        default=os.path.join(ROOT, "manifests", "aosp-android17-pinned.xml"),
        help="the manifest that carries the r2 pins",
    )
    args = parser.parse_args()

    pins = manifest_pins(args.manifest)

    # The patch series, now and before the rebase.
    now = {}
    old = {}
    patch_root = os.path.join(ROOT, "patches", "android")
    for dirpath, _dirnames, filenames in os.walk(patch_root):
        project = os.path.relpath(dirpath, patch_root)
        if project in SKIP_PROJECTS:
            continue
        for name in sorted(filenames):
            if not name.endswith(".patch"):
                continue
            now.setdefault(project, []).append(os.path.join(dirpath, name))

    listing = repo_git("ls-tree", "-r", "--name-only", OLD_PATCH_COMMIT, "patches/android/")
    if listing is None:
        sys.stderr.write("FAIL: cannot read the pre-rebase patch series\n")
        return 2
    for line in listing.split("\n"):
        if not line.strip():
            continue
        project = os.path.relpath(os.path.dirname(line), "patches/android")
        if project in SKIP_PROJECTS:
            continue
        old.setdefault(project, []).append(line)

    moved = []
    accepted = []
    added_only = []
    checked = 0
    skipped = []

    for project in sorted(now):
        tree = os.path.join(AOSP, project)
        if not os.path.isdir(tree):
            skipped.append((project, "no tree at android_17/%s" % project))
            continue
        if project not in R1_BASES:
            skipped.append((project, "no R1 base pinned"))
            continue
        if project not in pins:
            skipped.append((project, "no r2 pin in the manifest"))
            continue

        r1 = R1_BASES[project]
        r2 = pins[project]

        # The old contribution: the pre-rebase series applied to the R1 base.
        idx = os.path.join(ROOT, "out", "hotfix", "placement-index-%s" % project.replace("/", "_"))
        os.makedirs(os.path.dirname(idx), exist_ok=True)
        for stale in (idx,):
            if os.path.exists(stale):
                os.remove(stale)

        # EVERY git command that touches the index must carry the throwaway
        # index.  The tree's own index is the port's build state: a stray
        # `read-tree` against it replaces the tree's index with another
        # commit's, and every file that commit does not have is then a
        # deletion the next `git status` reports.  The tree's own index is
        # never written by this script.
        env = dict(os.environ)
        env["GIT_INDEX_FILE"] = idx
        read = subprocess.run(
            ["git", "-C", tree, "read-tree", r1], env=env, capture_output=True, text=True
        )
        if read.returncode != 0:
            skipped.append((project, "cannot read the R1 base into an index"))
            continue

        # The tree's own index, before and after: it must not move.
        index_before = index_stamp(tree)

        applied_old = 0
        old_ok = True
        for path in old.get(project, []):
            text = repo_git("show", "%s:%s" % (OLD_PATCH_COMMIT, path))
            if text is None:
                continue
            tmp = os.path.join(ROOT, "out", "hotfix", "old-%d.patch" % applied_old)
            with open(tmp, "w", encoding="utf-8") as handle:
                handle.write(text)
            run = subprocess.run(
                ["git", "-C", tree, "apply", "--cached", tmp],
                env=env,
                capture_output=True,
                text=True,
            )
            if run.returncode != 0:
                old_ok = False
                break
            applied_old += 1

        if not old_ok:
            skipped.append((project, "the pre-rebase series does not apply onto the R1 base"))
            if os.path.exists(idx):
                os.remove(idx)
            continue

        # The tree of the old contribution, written from the throwaway index
        # the pre-rebase series was applied into.  It has to be the SAME index:
        # the tree's own index still holds the pristine checkout, and writing
        # that would compare the base against itself.
        write = subprocess.run(
            ["git", "-C", tree, "write-tree"], env=env, capture_output=True, text=True
        )
        old_tree = write.stdout.strip()
        if write.returncode != 0 or not old_tree:
            skipped.append((project, "cannot write the tree of the old contribution"))
            if os.path.exists(idx):
                os.remove(idx)
            continue
        if os.path.exists(idx):
            os.remove(idx)

        # The tree's own index must be exactly where it was: this script
        # writes only the throwaway one.
        index_after = index_stamp(tree)
        if index_before != index_after:
            skipped.append((project, "the tree's own index moved -- restore it with "
                                   "`git -C android_17/%s read-tree HEAD`" % project))

        # The new contribution: the tree that is built.
        head_tree = git(tree, "rev-parse", "HEAD^{tree}").strip()

        cache = {}

        def body_for(base, patched):
            """The patched file's lines, for a path, in a patched tree."""
            key = (base, patched)
            if key in cache:
                return cache[key]
            out = {}
            for path in set(diff_paths(git(tree, "diff", "--name-only", base, patched))):
                text = git(tree, "show", "%s:%s" % (patched, path))
                if text is not None:
                    out[path] = text.split("\n")
            cache[key] = out
            return out

        old_bodies = body_for(r1, old_tree)
        new_bodies = body_for(r2, head_tree)

        def old_body(path):
            return old_bodies.get(path)

        def new_body(path):
            return new_bodies.get(path)

        for path, name, old_recv, new_recv in receiver_changes(tree, r1, r2, old_tree, head_tree):
            moved.append(
                (
                    project,
                    "%s:%s" % (path, name),
                    "/".join(old_recv) or "(none)",
                    "/".join(new_recv) or "(none)",
                )
            )

        old_diff = git(tree, "diff", r1, old_tree)
        new_diff = git(tree, "diff", r2, head_tree)

        old_regions = added_regions(old_diff, old_body)
        new_regions = added_regions(new_diff, new_body)

        # Match the regions by their text: the same addition at both bases.
        old_by_text = {}
        for chain, text in old_regions:
            old_by_text.setdefault(text, []).append(chain)
        new_by_text = {}
        for chain, text in new_regions:
            new_by_text.setdefault(text, []).append(chain)

        for text, chains in new_by_text.items():
            checked += 1
            if text not in old_by_text:
                added_only.append((project, text))
                continue
            if tuple(chains[0]) != tuple(old_by_text[text][0]):
                moved.append((project, text, old_by_text[text][0], chains[0]))

    info("%d added region(s) compared across %d series" % (checked, len(now)))

    for project, why in skipped:
        warn("%s: %s" % (project, why))

    # A series that could not be compared is a hole in the check, not a pass:
    # the tool must not say "every region is in the same scope" about the
    # series it never looked at.
    if skipped:
        sys.stderr.write(
            "  \033[0;31mFAIL\033[0m %d series could not be compared; the check is incomplete\n"
            % len(skipped)
        )
        return 1

    if moved:
        fresh = []
        for project, text, old_chain, new_chain in moved:
            key = finding_key(text)
            if key in ACCEPTED:
                accepted.append((project, key, ACCEPTED[key]))
            else:
                fresh.append((project, text, old_chain, new_chain))

        for project, key, why in accepted:
            info("accepted: %s -- %s" % (key, why))

        if not fresh:
            ok("every region that changed scope is an accepted upstream change")
            return 0

        sys.stderr.write(
            "  \033[0;31mFAIL\033[0m %d region(s) changed the scope they sit in:\n"
            % len(fresh)
        )
        for project, text, old_chain, new_chain in fresh:
            sys.stderr.write("    %s\n" % project)
            if ":" in text and "\n" not in text:
                sys.stderr.write("      %s\n" % text)
                sys.stderr.write("      old receiver: %s\n" % old_chain)
                sys.stderr.write("      new receiver: %s\n" % new_chain)
                continue
            sys.stderr.write("      old scope: %s\n" % ("/".join(old_chain) or "file scope"))
            sys.stderr.write("      new scope: %s\n" % ("/".join(new_chain) or "file scope"))
            first = text.split("\n")[0][:90]
            sys.stderr.write("      code: %s\n" % first)
        return 1

    ok("every added region sits in the same kind of scope at both bases")
    if added_only:
        info("%d region(s) are new at r2 (no counterpart at the R1 base)" % len(added_only))
    return 0


def diff_paths(text):
    if not text:
        return []
    return [line for line in text.split("\n") if line.strip()]


if __name__ == "__main__":
    sys.exit(main())
