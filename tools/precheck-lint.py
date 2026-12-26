#!/usr/bin/env python3
"""Source lint for ./tools/precheck.sh.

Fast, offline checks for the mistakes a Soong build only reports after a
multi-minute compile -- or, worse, not at all until the device is running.

  XML     well-formedness, '--' inside a comment (fatal to aapt2, legal-looking),
          duplicate resource names, @drawable/... references nothing defines
  Java    brace balance, package/directory mismatch, public class name vs file
          name, unused imports, calls to framework APIs that only exist in one
          of our own patches and are not guarded against NoSuchMethodError,
          integer density conversion
  Kotlin  brace balance, unused imports, unresolvable com.aopc.* imports, a
          composition root that draws MaterialTheme tokens without a theme
  patches XML added by a patch stays well-formed, and the file the patch
          targets is XML-parsed in the AOSP tree when the tree is present
  shell    a backtick in an unquoted heredoc is a command, not text: it runs
          while the image is assembled and the generated file loses the words

Usage:
  precheck-lint.py [--all | <file>...]

Prints one line per finding and exits 1 if any FAIL was reported.
"""

import os
import re
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

FAILS = []
WARNS = []

# Directories whose sources are ours and get compiled into the image.
APP_ROOTS = [
    "aopc-ui/app/src/main",
    "aopc-keymapper/app/src/main",
    "aopc-widgets/app/src/main",
    "android_17/device/aopc",
    "android_17/vendor/aopc",
]

SOURCE_EXTS = (".xml", ".kt", ".java")


def fail(path, msg):
    FAILS.append((path, msg))


def warn(path, msg):
    WARNS.append((path, msg))


def read(path):
    try:
        with open(path, encoding="utf-8", errors="replace") as fh:
            return fh.read()
    except OSError:
        return ""


def mask(src):
    """Blank out strings and comments, keeping every byte offset intact.

    Offsets stay valid so brace matching and keyword searches can share one
    masked copy of the file.
    """
    out = list(src)
    i, n = 0, len(src)
    while i < n:
        c = src[i]
        if c == "/" and i + 1 < n and src[i + 1] == "/":
            while i < n and src[i] != "\n":
                out[i] = " "
                i += 1
            continue
        if c == "/" and i + 1 < n and src[i + 1] == "*":
            end = src.find("*/", i + 2)
            end = n if end < 0 else end + 2
            for j in range(i, end):
                if out[j] != "\n":
                    out[j] = " "
            i = end
            continue
        if c == '"' or c == "'":
            quote = c
            triple = src[i : i + 3] == quote * 3
            j = i + (3 if triple else 1)
            while j < n:
                if src[j] == "\\":
                    j += 2
                    continue
                if triple and src[j : j + 3] == quote * 3:
                    j += 3
                    break
                if not triple and src[j] == quote:
                    j += 1
                    break
                if not triple and src[j] == "\n":
                    break
                j += 1
            for k in range(i, min(j, n)):
                if out[k] != "\n":
                    out[k] = " "
            i = j
            continue
        i += 1
    return "".join(out)


def balance(path, src):
    """Unbalanced braces/parens/brackets, ignoring strings and comments."""
    masked = mask(src)
    bad = []
    for op, cl, name in (("{", "}", "brace"), ("(", ")", "paren"), ("[", "]", "bracket")):
        diff = masked.count(op) - masked.count(cl)
        if diff:
            bad.append(f"{name} off by {diff:+d}")
    if bad:
        fail(path, "unbalanced " + ", ".join(bad))


# A heredoc operator with its delimiter at the end of the line, which is how
# one is written. A quoted delimiter ("<<'EOF'") suppresses every expansion.
HEREDOC = re.compile(r"<<-?\s*([A-Za-z_][A-Za-z0-9_]*)\s*$")


def check_shell(path):
    """A backtick in an unquoted heredoc is a command, not text.

    The grub.cfg template in tools/mkdisk.sh is written with an unquoted
    heredoc because it needs ${GRUB_TIMEOUT} and its siblings expanded. A
    backtick in a comment inside it is not a comment: bash runs it while the
    image is assembled -- "frida -f" was really invoked, once per image build
    -- and the generated file comes out with the words missing.

    The fix is to quote the backtick in the text, or to use a quoted heredoc
    where no expansion is wanted.
    """
    lines = read(path).splitlines()
    i = 0
    while i < len(lines):
        line = lines[i]
        if line.strip().startswith("#"):
            i += 1
            continue
        m = HEREDOC.search(line)
        if not m:
            i += 1
            continue
        delim = m.group(1)
        if re.search(r"<<-?\s*(['\"])%s\1" % re.escape(delim), line):
            i += 1
            continue
        j = i + 1
        while j < len(lines) and lines[j].strip() != delim:
            j += 1
        for k in range(i + 1, j):
            if "`" in lines[k]:
                fail(path, "line %d: a backtick in an unquoted heredoc runs as a "
                           "command: %s" % (k + 1, lines[k].strip()[:60]))
        i = j + 1


def unused_imports(path, src, kotlin=True):
    dead = []
    for i, line in enumerate(src.split("\n")):
        if not line.startswith("import "):
            continue
        # `import static a.b.C.member;` names a member, not a type: the simple
        # name is the last segment, and the call sites are bare identifiers.
        # Reading "static" as the name flagged every static import as unused.
        m = re.match(r"import\s+(?:static\s+)?([\w.]+)(?:\s+as\s+(\w+))?", line)
        if not m:
            continue
        name = m.group(2) or m.group(1).split(".")[-1]
        if name == "*":
            continue
        # Operator imports for `by` delegation are referenced implicitly.
        if name in {"getValue", "setValue", "provideDelegate", "getDelegate"}:
            continue
        body = "\n".join(l for l in src.split("\n") if not l.startswith("import "))
        if not re.search(r"\b" + re.escape(name) + r"\b", body):
            dead.append(f"L{i + 1}:{name}")
    if dead:
        warn(path, "possibly unused import(s) " + " ".join(dead))


# --------------------------------------------------------------- resources ---

VALUE_TAGS = (
    "color", "string", "dimen", "bool", "integer", "style", "array",
    "string-array", "integer-array", "plurals", "attr", "item", "declare-styleable",
)

FILE_KINDS = (
    "drawable", "layout", "mipmap", "xml", "anim", "animator", "menu", "raw",
    "font", "color", "transition",
)


def res_root_of(path):
    """The res/ directory a resource file belongs to, if any."""
    d = os.path.dirname(os.path.abspath(path))
    while d and d != "/":
        if os.path.basename(d) == "res":
            return d
        d = os.path.dirname(d)
    return None


def res_definitions(res_root):
    """(kind, name) pairs a res root defines: value entries and res files."""
    defs = set()
    if not res_root or not os.path.isdir(res_root):
        return defs
    for entry in sorted(os.listdir(res_root)):
        full = os.path.join(res_root, entry)
        if not os.path.isdir(full):
            continue
        kind = entry.split("-")[0]
        if kind in FILE_KINDS:
            for f in os.listdir(full):
                name = f.split(".")[0]
                defs.add((kind, name))
        elif kind == "values":
            for f in sorted(os.listdir(full)):
                if not f.endswith(".xml"):
                    continue
                text = read(os.path.join(full, f))
                for m in re.finditer(r"<(\w[\w-]*)\b[^>]*\bname=\"([\w.]+)\"", text):
                    tag = m.group(1)
                    if tag in VALUE_TAGS:
                        defs.add((tag, m.group(2)))
                        # aapt2 exposes Widget.A.B.C as R.style.Widget_A_B_C
                        defs.add((tag, m.group(2).replace(".", "_")))
                # <item name="x" type="id"/> and friends
                for m in re.finditer(r"<item\b[^>]*\bname=\"([\w.]+)\"", text):
                    defs.add(("item", m.group(1)))
    return defs


def check_xml_refs(path, src):
    res_root = res_root_of(path)
    if not res_root:
        return
    defs = res_definitions(res_root)
    missing = set()
    for m in re.finditer(r"@(\+?)(?:(\w+):)?(\w+)/([\w.]+)", src):
        plus, pkg, kind, name = m.groups()
        if plus or pkg:            # @+id/..., @android:... are not ours to resolve
            continue
        if kind in ("attr", "id", "styleable"):
            continue
        if (kind, name) not in defs:
            missing.add(f"@{kind}/{name}")
    if missing:
        fail(path, "reference(s) to undefined resource(s): " + ", ".join(sorted(missing)))


def check_duplicate_resources(path, src):
    if not path.endswith(".xml"):
        return
    # <attr> inside <declare-styleable> is local to that styleable, so the
    # same name in two styleables is normal, not a duplicate.
    local = set()
    for m in re.finditer(r"<declare-styleable\b.*?</declare-styleable>", src, re.S):
        local.update(re.findall(r"<attr\b[^>]*\bname=\"([\w.]+)\"", m.group(0)))
    names = {}
    dups = []
    for m in re.finditer(r"<(\w[\w-]*)\b[^>]*\bname=\"([\w.]+)\"", src):
        tag, name = m.group(1), m.group(2)
        if tag not in VALUE_TAGS:
            continue
        if tag == "attr" and name in local:
            continue
        if name in names:
            dups.append(f"{name} (line {src[: m.start()].count(chr(10)) + 1})")
        names[name] = tag
    if dups:
        fail(path, "duplicate resource name(s): " + ", ".join(dups))


def check_r_refs(path, src):
    """R.<kind>.<name> referenced from code must exist in the app's res."""
    res_root = res_root_of(path)
    if not res_root:
        # Code lives beside res/ in a module; find the module's res dir.
        d = os.path.dirname(os.path.abspath(path))
        while d and d != "/":
            if os.path.isdir(os.path.join(d, "res")):
                res_root = os.path.join(d, "res")
                break
            d = os.path.dirname(d)
    if not res_root:
        return
    defs = res_definitions(res_root)
    # Only the app's OWN R is resolved. A framework resource -- android.R.string.x or
    # com.android.internal.R.array.y -- lives in the platform, not in the app's res, and
    # this lint cannot resolve it, so reporting it as missing is a false positive. The
    # lookbehind excludes any qualified R: it must not be preceded by a word char or a dot.
    found = {(k, n) for k, n in re.findall(r"(?<![\w.])R\.(dimen|integer|string|bool|color|drawable|layout|style|mipmap|array)\.(\w+)", src)}
    missing = sorted(f"{k}/{n}" for k, n in found if (k, n) not in defs)
    if missing:
        fail(path, "R.* reference(s) to undefined resource(s): " + ", ".join(missing))


# ------------------------------------------------------------------ XML ------

def check_xml(path):
    src = read(path)
    try:
        ET.parse(path)
    except Exception as exc:            # noqa: BLE001 - report whatever the parser says
        fail(path, f"not well-formed: {exc}")
        return
    # An XML comment may not contain a double hyphen. This bit us once and the
    # aapt2 error points at a column in the middle of an otherwise fine file.
    for m in re.finditer(r"<!--(.*?)-->", src, re.S):
        if "--" in m.group(1):
            line = src[: m.start()].count("\n") + 1
            fail(path, f"XML comment on line {line} contains '--' (illegal inside <!-- -->)")
            break
    check_duplicate_resources(path, src)
    check_xml_refs(path, src)


# ----------------------------------------------------------------- Java ------

# A test source set may keep the package of the code it tests: the classes
# under test are package-private, so the harness compiles them into itself
# rather than reaching across a class loader. The directory then does not
# match the package, and that is deliberate, not a mistake.
TEST_DIR_NAMES = ("tests", "test", "androidTest")


def is_test_source(path):
    return any(p in TEST_DIR_NAMES for p in os.path.normpath(path).split(os.sep))


def check_java(path):
    src = read(path)
    balance(path, src)
    unused_imports(path, src, kotlin=False)

    # package must match the directory the file sits in
    m = re.search(r"^\s*package\s+([\w.]+)\s*;", src, re.M)
    if m and not is_test_source(path):
        want = m.group(1).split(".")
        d = os.path.dirname(os.path.abspath(path))
        parts = []
        while d and d != "/":
            parts.append(os.path.basename(d))
            d = os.path.dirname(d)
        parts.reverse()
        if parts[-len(want):] != want:
            fail(path, f"package {m.group(1)} does not match its directory")

    # a public top-level class must live in a file of the same name
    for m in re.finditer(r"^\s*public\s+(?:final\s+|abstract\s+|strictfp\s+)*(?:class|interface|enum|record)\s+(\w+)", src, re.M):
        base = os.path.splitext(os.path.basename(path))[0]
        if m.group(1) != base:
            fail(path, f"public {m.group(2) if False else m.group(1)} must be in a file named {m.group(1)}.java")

    # Math.round(density / 160) truncates a fractional density
    for m in re.finditer(r"Math\.round\(\s*[\w.]+\s*/\s*160f?\s*\)", src):
        line = src[: m.start()].count("\n") + 1
        fail(path, f"line {line}: integer density conversion; use DisplayMetrics.density")

    check_patched_api_guard(path, src, "java")


# --------------------------------------------------------------- Kotlin ------

DECL_RE = re.compile(
    r"^\s*(?:@\w+\s+)*(?:public\s+|internal\s+|private\s+|open\s+|abstract\s+|sealed\s+|data\s+|value\s+|enum\s+)*"
    r"(?:class|interface|object)\s+(\w+)", re.M)

# top-level functions, including extensions: `fun Context.openAppInfo(...)`
FUN_RE = re.compile(r"^\s*(?:@\w+\s+)*(?:public\s+|internal\s+|private\s+|suspend\s+|inline\s+)*"
                    r"fun\s+(?:[\w.<>?\[\]]+\.)?(\w+)\s*\(", re.M)


def source_index():
    """Simple name -> file, for every type and top-level fun we declare."""
    index = {}
    for root in ("aopc-ui/app/src/main/java",
                 "aopc-keymapper/app/src/main/java",
                 "aopc-widgets/app/src/main/java",
                 "aopc-setupwizard/app/src/main/java"):
        for dirpath, _dirs, files in os.walk(os.path.join(ROOT, root)):
            for f in files:
                if not f.endswith((".kt", ".java")):
                    continue
                p = os.path.join(dirpath, f)
                text = read(p)
                for m in DECL_RE.finditer(text):
                    index.setdefault(m.group(1), os.path.relpath(p, ROOT))
                for m in FUN_RE.finditer(text):
                    index.setdefault(m.group(1), os.path.relpath(p, ROOT))
    return index


def check_kotlin(path):
    src = read(path)
    balance(path, src)
    unused_imports(path, src)

    # A com.aopc.* import must name something we actually declare.
    index = source_index()
    for i, line in enumerate(src.split("\n")):
        m = re.match(r"import\s+(com\.aopc\.[\w.]+)", line)
        if not m:
            continue
        fq = m.group(1)
        simple = fq.split(".")[-1]
        if simple in ("R", "BuildConfig"):
            continue
        if simple not in index:
            fail(path, f"line {i + 1}: import {fq} resolves to nothing in the source tree")

    # A composition root that draws MaterialTheme tokens needs the theme, or
    # Compose falls back to the light baseline scheme and the panel goes pale.
    if re.search(r"MaterialTheme\.(colorScheme|typography|shapes)", src):
        if "AopcMaterialTheme" not in src:
            if re.search(r"PluginComposeView|AbstractComposeView|setContent\s*\{", src):
                fail(path, "composition root uses MaterialTheme tokens without AopcMaterialTheme")

    check_patched_api_guard(path, src, "kotlin")


# ------------------------------------------- framework APIs from our patches ---

METHOD_DECL_RE = re.compile(
    r"^\+\s*(?:(?:public|private|protected|static|final|synchronized|native|abstract|default)\s+)*"
    r"[\w<>\[\],.$?]+\s+(\w+)\s*\(")


def patched_methods():
    """Method names that exist only because one of our patches adds them."""
    names = set()
    pdir = os.path.join(ROOT, "patches", "android")
    for dirpath, _dirs, files in os.walk(pdir):
        for f in sorted(files):
            if not f.endswith(".patch"):
                continue
            for line in read(os.path.join(dirpath, f)).split("\n"):
                m = METHOD_DECL_RE.match(line)
                if m:
                    names.add(m.group(1))
    # Framework-side names are the interesting ones; drop the obvious Java ones.
    return {n for n in names if n.startswith(("setGameKey", "getGameKey", "hasGameKey"))}


PATCHED_API = patched_methods()


def enclosing_catch_types(masked, pos):
    """Catch clause types of the innermost try block that contains pos."""
    best = None
    for m in re.finditer(r"\btry\b", masked):
        brace = masked.find("{", m.end())
        if brace < 0 or brace > pos:
            continue
        depth, i = 0, brace
        while i < len(masked):
            if masked[i] == "{":
                depth += 1
            elif masked[i] == "}":
                depth -= 1
                if depth == 0:
                    break
            i += 1
        # the call has to sit inside the block, not merely after it
        if brace <= pos <= i and (best is None or m.start() > best[0]):
            best = (m.start(), i)
    if best is None:
        return None
    tail = masked[best[1]:]
    types = []
    for m in re.finditer(r"\bcatch\s*\(([^)]*)\)", tail):
        # The catches that belong to this try are the ones before the next try. A fixed
        # window was wrong for Kotlin, which has no multi-catch: `catch (RuntimeException)`
        # and `catch (NoSuchMethodError)` are two clauses, and the second one fell outside
        # the window of a long first clause.
        if re.search(r"\btry\b", tail[: m.start()]):
            break
        types.extend(t.strip() for t in m.group(1).split("|"))
    return types


def check_patched_api_guard(path, src, lang):
    if not PATCHED_API:
        return
    masked = mask(src)
    for name in sorted(PATCHED_API):
        for m in re.finditer(r"[.\s]" + re.escape(name) + r"\s*\(", masked):
            types = enclosing_catch_types(masked, m.start())
            if types is None:
                fail(path, f"call to {name}() is not inside a try block")
                continue
            joined = " ".join(types)
            if "NoSuchMethodError" not in joined and "Throwable" not in joined and "Error" not in joined:
                line = src[: m.start()].count("\n") + 1
                fail(path, f"line {line}: call to {name}() is not guarded against NoSuchMethodError")


# ---------------------------------------------------------------- patches ----

def patch_targets(patch_path):
    """(project tree, {file path: added lines}) for the files a patch edits."""
    project = os.path.dirname(patch_path)
    rel = os.path.relpath(project, os.path.join(ROOT, "patches", "android"))
    tree = os.path.join(ROOT, "android_17", rel)
    text = read(patch_path)
    current = None
    added = {}
    for line in text.split("\n"):
        if line.startswith("+++ b/"):
            current = line[6:].strip()
            added.setdefault(current, [])
        elif line.startswith("+") and not line.startswith("+++") and current:
            added[current].append(line[1:])
    return tree, added


def check_manifests():
    """Every component the manifest names must exist in the source tree."""
    manifests = [
        "aopc-ui/app/src/main/AndroidManifest.xml",
        "aopc-keymapper/app/src/main/AndroidManifest.xml",
        "aopc-widgets/app/src/main/AndroidManifest.xml",
    ]
    for rel in manifests:
        path = os.path.join(ROOT, rel)
        if not os.path.isfile(path):
            continue
        src = read(path)
        names = []
        for tag in ("service", "receiver", "activity", "provider", "application"):
            for m in re.finditer(r"<" + tag + r"\b[^>]*>", src, re.S):
                n = re.search(r'android:name="(com\.aopc\.[\w.]+)"', m.group(0))
                if n:
                    names.append(n.group(1))
        index = source_index()
        missing = []
        for n in names:
            simple = n.split(".")[-1]
            if simple not in index:
                missing.append(n)
        if missing:
            fail(rel, "component(s) with no declaring class: " + ", ".join(sorted(set(missing))))


# The kernel's own build step wires KernelSU into the kernel tree: one line in
# drivers/Kconfig, one in drivers/Makefile, and the driver itself.  Those are
# the port's own doing and not a hand edit, so they are not a failure -- but
# anything else in the kernel tree is, because the next `sync patches` deletes
# it.
KERNEL_KSU_LINES = (
    'source "drivers/kernelsu/Kconfig"',
    "obj-$(CONFIG_KSU) += kernelsu/",
)


def kernel_changes_are_only_ksu(tree, dirty):
    """Whether the kernel tree's changes are only the port's KernelSU wiring."""
    for line in dirty:
        status = line[:2]
        path = line[3:].strip()
        if status == "??" and path.startswith("drivers/kernelsu"):
            continue
        if path not in ("drivers/Kconfig", "drivers/Makefile"):
            return False
        diff = subprocess.run(["git", "-C", tree, "diff", "-U0", "--", path],
                              capture_output=True, text=True)
        for changed in diff.stdout.split("\n"):
            if changed.startswith(("+++", "---")):
                continue
            if not changed.startswith(("+", "-")):
                continue
            if changed[1:].strip() not in KERNEL_KSU_LINES:
                return False
    return True


def check_patch_trees():
    """A patched project must not carry changes no patch accounts for.

    The AOSP tree is fetched and then patched. Anything left dirty in it after
    `git am` is a change that lives only on this machine: a fresh sync would
    lose it, and nothing in the repo records it. The patch series check looks
    at whether the patches apply; this looks at whether the tree holds
    anything the patches do not.

    The kernel is in here too: `patches/linux` carries the kernel's series and
    `linux/` is the tree it is applied to, so a hand edit in the kernel is the
    same trap as a hand edit in an AOSP project -- and it is the trap the port
    falls into most, because the kernel is the tree an experiment is tried in.
    """
    root = os.path.join(ROOT, "patches")
    for dirpath, _dirs, files in os.walk(root):
        if not any(f.endswith(".patch") for f in files):
            continue
        rel = os.path.relpath(dirpath, root)
        if rel.startswith("android" + os.sep):
            tree = os.path.join(ROOT, "android_17", rel[len("android") + 1:])
        elif rel == "linux":
            tree = os.path.join(ROOT, "linux")
        elif rel == "libnb":
            # The shim is the port's own repository, fetched rather than
            # tracked, and it is not a manifest project: it does not live
            # under android_17/<project path>.
            tree = os.path.join(ROOT, "android_17", "device", "aopc", "aopc", "libnb")
        else:
            continue
        if not os.path.isdir(tree):
            continue
        probe = subprocess.run(["git", "-C", tree, "rev-parse", "--git-dir"],
                               capture_output=True, text=True)
        if probe.returncode != 0:
            continue
        res = subprocess.run(["git", "-C", tree, "status", "--porcelain"],
                             capture_output=True, text=True)
        if res.returncode != 0:
            continue
        dirty = [l for l in res.stdout.split("\n") if l.strip()]
        if rel == "linux" and kernel_changes_are_only_ksu(tree, dirty):
            dirty = []
        if dirty:
            shown = "; ".join(l[3:].strip() for l in dirty[:5])
            fail(os.path.relpath(dirpath, ROOT),
                 f"the tree has changes no patch accounts for: {shown}"
                 + (" ..." if len(dirty) > 5 else ""))


def check_patch_series():
    """Every patch series must apply in sorted order onto its project.

    The tree is patched with `git am` in filename order, so a patch that
    depends on a later-sorting one can never be applied: `./build.sh sync
    patches` dies and the port stops being reproducible from the manifest.
    Reverse-applying the series from the tree's HEAD mirrors the forward
    application exactly, and needs only a temporary index -- no checkout.
    """
    projects = {}
    for dirpath, _dirs, files in os.walk(os.path.join(ROOT, "patches")):
        patches = sorted(f for f in files if f.endswith(".patch"))
        if not patches:
            continue
        rel = os.path.relpath(dirpath, os.path.join(ROOT, "patches"))
        if rel.startswith("android" + os.sep):
            rel = rel[len("android") + 1:]
        tree = os.path.join(ROOT, "android_17", rel)
        if rel == "linux":
            tree = os.path.join(ROOT, "linux")
        elif rel == "libnb":
            # The shim is the port's own repository, fetched rather than
            # tracked, and it is not a manifest project: it does not live
            # under android_17/<project path>.
            tree = os.path.join(ROOT, "android_17", "device", "aopc", "aopc", "libnb")
        projects[dirpath] = (tree, [os.path.join(dirpath, p) for p in patches])

    for dirpath, (tree, patches) in sorted(projects.items()):
        rel = os.path.relpath(dirpath, ROOT)
        if not os.path.isdir(tree):
            warn(rel, f"no tree at {os.path.relpath(tree, ROOT)}; patch order not checked")
            continue
        probe = subprocess.run(["git", "-C", tree, "rev-parse", "--git-dir"],
                               capture_output=True, text=True)
        if probe.returncode != 0:
            warn(rel, f"not a git tree at {os.path.relpath(tree, ROOT)}; patch order not checked")
            continue
        with tempfile.TemporaryDirectory() as tmp:
            env = dict(os.environ, GIT_INDEX_FILE=os.path.join(tmp, "index"))
            if subprocess.run(["git", "-C", tree, "read-tree", "HEAD"],
                              env=env, capture_output=True).returncode != 0:
                warn(rel, "could not read the tree index; patch order not checked")
                continue
            for patch in reversed(patches):
                res = subprocess.run(
                    ["git", "-C", tree, "apply", "--cached", "-R", "--whitespace=nowarn", patch],
                    env=env, capture_output=True, text=True)
                if res.returncode != 0:
                    detail = (res.stderr or res.stdout).strip().split("\n")[0]
                    fail(rel, f"{os.path.basename(patch)} does not fit the series "
                              f"(patch order or tree mismatch): {detail}")
                    break


def check_patches():
    pdir = os.path.join(ROOT, "patches")
    for dirpath, _dirs, files in os.walk(pdir):
        for f in sorted(files):
            if not f.endswith(".patch"):
                continue
            patch_path = os.path.join(dirpath, f)
            rel = os.path.relpath(patch_path, ROOT)
            tree, added = patch_targets(patch_path)
            for target, lines in added.items():
                if not target.endswith(".xml"):
                    continue
                blob = "\n".join(lines)
                for m in re.finditer(r"<!--(.*?)-->", blob, re.S):
                    if "--" in m.group(1):
                        fail(rel, f"added XML comment for {target} contains '--' (illegal inside <!-- -->)")
                        break
                # And the file the patch targets must parse in the AOSP tree.
                tree_file = os.path.join(tree, target)
                if os.path.isfile(tree_file):
                    try:
                        ET.parse(tree_file)
                    except Exception as exc:    # noqa: BLE001
                        fail(rel, f"{tree_file} is not well-formed: {exc}")


# ------------------------------------------------------------------ main -----

def collect(mode, files):
    out = []
    if mode == "all":
        for root in APP_ROOTS:
            base = os.path.join(ROOT, root)
            for dirpath, dirs, names in os.walk(base):
                dirs[:] = [d for d in dirs if d not in (".git", "build", "out")]
                for n in names:
                    if n.endswith(SOURCE_EXTS):
                        out.append(os.path.join(dirpath, n))
    elif mode == "changed":
        cmds = (
            ["git", "diff", "--name-only", "HEAD"],
            ["git", "diff", "--cached", "--name-only", "HEAD"],
            ["git", "ls-files", "--others", "--exclude-standard"],
        )
        for cmd in cmds:
            res = subprocess.run(cmd, cwd=ROOT, capture_output=True, text=True)
            out.extend(res.stdout.split())
    else:
        out.extend(files)
    seen, keep = set(), []
    for p in out:
        if not p.endswith(SOURCE_EXTS):
            continue
        full = p if os.path.isabs(p) else os.path.join(ROOT, p)
        real = os.path.realpath(full)
        if real in seen:
            continue
        seen.add(real)
        keep.append(os.path.relpath(full, ROOT) if full.startswith(ROOT) else full)
    return sorted(keep)


def shell_scripts(mode, files):
    """The shell scripts this repo owns.

    "git ls-files" is the whole answer for the full sweep: the fetched trees
    are not tracked, so they are not in the list.
    """
    out = []
    if mode == "all":
        res = subprocess.run(["git", "ls-files", "*.sh"], cwd=ROOT,
                             capture_output=True, text=True)
        out = res.stdout.split()
    elif mode == "changed":
        cmds = (
            ["git", "diff", "--name-only", "HEAD"],
            ["git", "diff", "--cached", "--name-only", "HEAD"],
            ["git", "ls-files", "--others", "--exclude-standard"],
        )
        for cmd in cmds:
            res = subprocess.run(cmd, cwd=ROOT, capture_output=True, text=True)
            out.extend(p for p in res.stdout.split() if p.endswith(".sh"))
    else:
        out = [p for p in files if p.endswith(".sh")]
    return sorted(set(out))



# The port's own build files, and the two rules this tree enforces on them.
#
# 1. No Android.mk. This tree is Soong-only: build/soong/ui/build/androidmk_denylist.go
#    fails the build outright on an Android.mk under system/, packages/, external/,
#    hardware/, kernel/, libcore/ and the rest of the blocked list, and AOSP's own
#    build/Deprecation.md (android-17.0.0_r1) is turning the legacy BUILD_* module
#    types off one by one. A module in this port is an Android.bp, always.
# 2. No legacy BUILD_* module type in a product file. The vocabulary is the tree's
#    own (build/make/core/deprecation.mk), read from the tree when the tree is
#    there, so the rule follows the tree instead of a snapshot of it.
#
# The product configuration itself is STILL make: build/make/core/product.mk in
# android-17.0.0_r1 defines PRODUCT_PACKAGES and the rest of the product
# variables, and the Android.bp reference says so in as many words -- "Until
# Android fully converts from Make to Soong, the Make product configuration must
# specify a PRODUCT_SOONG_NAMESPACES value". So a .mk file that only lists
# modules is not a leftover of the old build system: it is where a product says
# what it ships.
PORT_BUILD_DIRS = (
    "aopc-ui",
    "aopc-keymapper",
    "aopc-widgets",
    "aopc-wallpapers",
    "aopc-help",
    "aopc-setupwizard",
    "aopc-build-tester",
    "android_17/device/aopc",
)

# The legacy module types, for a tree that is not there. The tree's own list is
# the source of truth; this is the same list as of android-17.0.0_r1.
LEGACY_MODULE_TYPES = (
    "BUILD_COPY_HEADERS",
    "BUILD_EXECUTABLE",
    "BUILD_FUZZ_TEST",
    "BUILD_HEADER_LIBRARY",
    "BUILD_HOST_EXECUTABLE",
    "BUILD_HOST_JAVA_LIBRARY",
    "BUILD_HOST_PREBUILT",
    "BUILD_HOST_SHARED_LIBRARY",
    "BUILD_HOST_STATIC_LIBRARY",
    "BUILD_JAVA_LIBRARY",
    "BUILD_MULTI_PREBUILT",
    "BUILD_NATIVE_TEST",
    "BUILD_NOTICE_FILE",
    "BUILD_PACKAGE",
    "BUILD_PHONY_PACKAGE",
    "BUILD_PREBUILT",
    "BUILD_RRO_PACKAGE",
    "BUILD_SHARED_LIBRARY",
    "BUILD_STATIC_JAVA_LIBRARY",
    "BUILD_STATIC_LIBRARY",
)


def strip_make_comments(src):
    """Blank out a make file's comments, keeping every byte offset intact."""
    out = []
    for line in src.splitlines(keepends=True):
        cut = len(line)
        quote = None
        for i, ch in enumerate(line):
            if quote is not None:
                if ch == quote:
                    quote = None
                continue
            if ch in "\"'":
                quote = ch
                continue
            if ch == "#":
                cut = i
                break
        out.append(line[:cut].ljust(len(line)))
    return "".join(out)


def tracked_files(paths):
    """The port's own files under these paths: the tracked ones and the new ones.

    A file that is not in the index yet is still the port's own work, and the
    rule has to see it: the first version of this check read the index only and
    failed the brand-new Build Tester for having no Android.bp, which it had --
    it simply was not committed yet.
    """
    res = subprocess.run(["git", "ls-files", "--cached", "--others",
                          "--exclude-standard", *paths], cwd=ROOT,
                         capture_output=True, text=True)
    return [p for p in res.stdout.split() if p]


def legacy_module_types():
    """The tree's own list of legacy make module types."""
    dep = os.path.join(ROOT, "android_17/build/make/core/deprecation.mk")
    if not os.path.isfile(dep):
        return LEGACY_MODULE_TYPES
    names = set()
    for line in read(dep).splitlines():
        m = re.match(r"^\s*(?:AVAILABLE|DEFAULT_WARNING|DEFAULT_ERROR|OBSOLETE)"
                     r"_BUILD_MODULE_TYPES\s*:=\$?=\s*(.*)$", line)
        if m:
            names.update(re.findall(r"\bBUILD_[A-Z0-9_]+\b", m.group(1)))
    return tuple(sorted(names)) if names else LEGACY_MODULE_TYPES


def check_soong_only():
    """No legacy make in the port's own trees: this tree builds with Soong."""
    files = tracked_files(PORT_BUILD_DIRS)
    for p in files:
        if os.path.basename(p) == "Android.mk":
            fail(p, "an Android.mk in the port's own tree -- this tree is Soong-only "
                    "(build/soong/ui/build/androidmk_denylist.go blocks it) and the "
                    "module belongs in an Android.bp")
    types = legacy_module_types()
    for p in files:
        if not p.endswith(".mk"):
            continue
        src = strip_make_comments(read(os.path.join(ROOT, p)))
        for m in re.finditer(r"\bBUILD_[A-Z0-9_]+\b", src):
            if m.group(0) in types:
                fail(p, f"{m.group(0)} is a legacy make module type -- the tree's own "
                        "build/make/core/deprecation.mk lists it, and this port builds "
                        "with Soong")
                break


# The apps this repository owns, and the three things the build has to do for each
# of them: give it a Soong module, stage it into the tree, and assert that it
# reached the image.
#
# Measured 2026-12-16: the setup wizard was the ONE port app the build did not
# stage. Its module was in the graph, the build was green, and the product's
# priv-app directory held no APK at all -- the image shipped no first-boot flow
# and said nothing about it. The rule is mechanical now, because an app the build
# does not stage is an app the image does not carry.
PORT_APPS = (
    # the app's directory, the staging script, the name it carries in the image
    ("aopc-ui", "stage-aopcui.sh", "AOPCUIShared"),
    ("aopc-keymapper", "stage-keymapper.sh", "GamesManager"),
    ("aopc-widgets", "stage-aopcwidgets.sh", "AopcWidgets"),
    ("aopc-wallpapers", "stage-aopcwallpapers.sh", "AopcWallpapers"),
    ("aopc-help", "stage-aopchelp.sh", "AopcHelp"),
    ("aopc-setupwizard", "stage-aopcsetupwizard.sh", "AopcSetupWizard"),
    ("aopc-build-tester", "stage-aopcbuildtester.sh", "AopcBuildTester"),
)


def check_port_apps():
    """Every app the port owns is a Soong module, staged by the build, asserted in it."""
    build_sh = strip_make_comments(read(os.path.join(ROOT, "build.sh")))
    for app, stage, module in PORT_APPS:
        if not os.path.isdir(os.path.join(ROOT, app)):
            fail(app, "the app's directory is gone -- the app table and the tree disagree")
            continue
        if not [p for p in tracked_files([app]) if os.path.basename(p) == "Android.bp"]:
            fail(app, "no Android.bp -- the app has no Soong module, so the tree cannot "
                      "build it and the image cannot carry it")
        if not os.path.isfile(os.path.join(ROOT, "tools", stage)):
            fail(app, f"no tools/{stage} -- nothing stages this app into the tree")
        elif stage not in build_sh:
            fail(app, f"tools/{stage} is not called by build.sh -- the build would ship "
                      "the tree's previous copy of this app")
        if module not in build_sh:
            fail(app, f"build.sh does not mention {module} -- nothing checks that this "
                      "app reached the image")


def check_port_syntax():
    """Every Kotlin and Java file the port touches must parse.

    The compiler catches this too, but a build cycle costs 24 minutes to
    hours and stops at the first file that fails.  The tree's own kotlinc
    and javac parse the files without a classpath, so the only errors that
    can appear are the ones that are not about missing symbols, and that is
    the class of damage a rebase does: a member declaration that landed
    inside a function, and the closing braces that went with it.
    """
    script = os.path.join(ROOT, "tools", "check-port-syntax.sh")
    if not os.path.isfile(script):
        fail("tools/check-port-syntax.sh", "the syntax check is gone")
        return
    if not os.path.isdir(os.path.join(ROOT, "android_17")):
        warn("tools/check-port-syntax.sh",
             "no tree yet -- the port's Kotlin and Java were not parse-checked")
        return
    proc = subprocess.run([script], capture_output=True, text=True)
    if proc.returncode != 0:
        fail("tools/check-port-syntax.sh",
             "a Kotlin or Java file the port touches does not parse:\n"
             + proc.stdout.strip() + "\n" + proc.stderr.strip())


def check_patch_placement():
    """Every patch must land in the scope it was written for.

    The gate proves a patch series *applies*; it cannot prove that the code
    the patch produces sits where the patch meant it to sit.  A 3-way merge
    can carry a hunk to a context that still matches while the code lands in
    a different scope -- and the build then stops with an error that names
    the symptom rather than the cause.  Both of the r2 build's failures
    were that: a member declaration that landed inside the function it
    followed, and an extension that lost its receiver.

    The check compares the port's contribution at the R1 base the patches
    were written against with the contribution at r2, and reports the
    regions whose scope or receiver changed.  It reports; it does not
    decide -- a change of scope is sometimes upstream's own restructuring,
    and a human reads the report.
    """
    script = os.path.join(ROOT, "tools", "check-patch-placement.py")
    if not os.path.isfile(script):
        fail("tools/check-patch-placement.py", "the placement check is gone")
        return
    if not os.path.isdir(os.path.join(ROOT, "android_17")):
        warn("tools/check-patch-placement.py",
             "no tree yet -- the patches were not checked for their landing place")
        return
    proc = subprocess.run([sys.executable, script], capture_output=True, text=True)
    if proc.returncode != 0:
        fail("tools/check-patch-placement.py",
             "a patch landed in a different scope, or a series could not be "
             "compared (the check is incomplete):\n"
             + proc.stdout.strip() + "\n" + proc.stderr.strip())


def main(argv):
    mode = "changed"
    files = []
    args = argv[1:]
    if args and args[0] == "--all":
        mode = "all"
        args = args[1:]
    elif args:
        mode = "explicit"
        files = args

    targets = collect(mode, files)
    for p in targets:
        full = os.path.join(ROOT, p)
        if not os.path.isfile(full):
            continue
        if p.endswith(".xml"):
            check_xml(full)
        elif p.endswith(".kt"):
            check_kotlin(full)
        elif p.endswith(".java"):
            check_java(full)
        if p.endswith((".kt", ".java")):
            check_r_refs(full, read(full))

    for p in shell_scripts(mode, files):
        full = p if os.path.isabs(p) else os.path.join(ROOT, p)
        if os.path.isfile(full):
            check_shell(full)

    check_patches()
    check_patch_series()
    check_patch_trees()
    check_manifests()
    check_soong_only()
    check_port_apps()
    check_port_syntax()
    check_patch_placement()

    for path, msg in FAILS:
        print(f"FAIL {path}: {msg}")
    for path, msg in WARNS:
        print(f"WARN {path}: {msg}")
    print(f"__SUMMARY__ {len(FAILS)} {len(WARNS)} {len(targets)}")
    return 1 if FAILS else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
