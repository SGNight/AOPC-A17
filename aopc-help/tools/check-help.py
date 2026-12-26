#!/usr/bin/env python3
"""Check the AOPC Help guide: the table of contents against the articles.

The app has two halves that have to agree: the catalog (HelpCatalog.kt) names every
article, and the assets folder holds a file for each of those names. Nothing at
build time checks that they agree, and the failure is silent -- an article that is
missing opens as an empty page, and an article the catalog forgot is in the APK and
nobody can reach it.

It also checks that every article is written in the Markdown the reader understands.
The reader is small on purpose, and a construct it does not know is a construct that
renders as text the reader did not intend.

Usage:  python3 aopc-help/tools/check-help.py
Exit 0 = clean. Exit 1 = something is wrong. Lines "error: ..." and "warning: ..."
are what the gate reads.
"""

import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
CATALOG = os.path.join(ROOT, "aopc-help", "app", "src", "main", "java",
                        "com", "aopc", "help", "HelpCatalog.kt")
ASSETS = os.path.join(ROOT, "aopc-help", "app", "src", "main", "assets", "help")

# The fence of a code block, built rather than written: the reader knows it, and a
# backtick inside this file would be a backtick inside the string below.
FENCE = chr(96) * 3

# An inline code run, so that a path template inside one is not read as markup.
TICK = chr(96)
INLINE_CODE = re.compile(TICK + "[^" + TICK + "]*" + TICK)

# The constructs the reader knows at the start of a line. A construct that is not
# in here is not in the reader either, so a line that starts with one is an error:
# it would render as the markup the writer wrote.
KNOWN_LINE = re.compile("^(## |### |- |[0-9]+[.] |> )")

# The fields one catalog entry carries.
FIELDS = ("id", "title", "summary")


def field_value(line, field):
    """The value of one field in a line of the catalog, or None.

    The catalog is read by hand rather than by a pattern, because a pattern is a
    formatting rule: it fails on a file that is correct but written differently,
    and it passes on a file that is wrong but shaped the same. This reads the
    fields where they are.
    """
    at = line.find(field)
    if at < 0:
        return None
    # The field's name must be a word of its own, not the tail of another one.
    if at > 0 and (line[at - 1].isalpha() or line[at - 1].isdigit()):
        return None
    rest = line[at + len(field):].lstrip()
    if not rest.startswith("="):
        return None
    rest = rest[1:].lstrip()
    if not rest.startswith(chr(34)):
        return None
    end = rest.rfind(chr(34))
    if end <= 0:
        return None
    return rest[1:end]


def catalog_entries():
    """The articles the catalog names: (id, title, summary) each."""
    if not os.path.exists(CATALOG):
        return None
    with open(CATALOG, encoding="utf-8") as handle:
        lines = handle.read().splitlines()
    entries = []
    current = {}
    for line in lines:
        for field in FIELDS:
            value = field_value(line, field)
            if value is not None:
                current[field] = value
        if len(current) == len(FIELDS):
            entries.append((current["id"], current["title"], current["summary"]))
            current = {}
    return entries


def article_files():
    """The article files in the assets folder."""
    if not os.path.isdir(ASSETS):
        return []
    return sorted(f for f in os.listdir(ASSETS) if f.endswith(".md"))


def check():
    """What is wrong with the guide: the errors and the warnings."""
    errors = []
    warnings = []

    entries = catalog_entries()
    if entries is None:
        return ["error: the catalog is missing: %s" % CATALOG], []
    ids = [entry[0] for entry in entries]

    files = article_files()
    if not files:
        return ["error: no articles in %s" % ASSETS], []

    # The file an article lives in is named after its id, so the two cannot drift
    # apart: a file the catalog does not name is an article nobody can reach, and
    # a name the catalog has without a file opens as an empty page.
    for ident in ids:
        if ident + ".md" not in files:
            errors.append("error: the catalog names %s, and the file is not there" %
                          (ident + ".md"))
    for name in files:
        if name[:-3] not in ids:
            errors.append("error: %s is an article, and the catalog does not name it" % name)

    for entry in entries:
        ident, title, summary = entry
        if not title.strip():
            errors.append("error: the article %s has no title" % ident)
        if not summary.strip():
            errors.append("error: the article %s has no summary -- the list would show nothing" % ident)

    for name in set(ids):
        if ids.count(name) > 1:
            errors.append("error: the article id %s is used twice" % name)

    for name in files:
        path = os.path.join(ASSETS, name)
        with open(path, encoding="utf-8") as handle:
            lines = handle.read().splitlines()
        words = 0
        in_code = False
        headings = []
        for number, line in enumerate(lines, 1):
            stripped = line.strip()
            if stripped.startswith(FENCE):
                in_code = not in_code
                continue
            if in_code or stripped == "":
                continue
            # The headings are collected so a heading that is written twice can be
            # caught: the reader renders both, and the page shows the same title
            # twice with nothing between them.
            if stripped.startswith("## ") or stripped.startswith("### "):
                headings.append(stripped)
            if stripped.startswith("# "):
                errors.append("error: %s line %d: a level-1 heading -- the reader knows "
                              "## and ### only" % (name, number))
                continue
            if stripped.startswith("|"):
                errors.append("error: %s line %d: a table -- the reader has no tables" %
                              (name, number))
                continue
            if KNOWN_LINE.match(stripped):
                words += len(stripped.split())
                continue
            if stripped.startswith("!["):
                errors.append("error: %s line %d: an image -- the reader has no images" %
                              (name, number))
                continue
            # The inline code runs are rendered verbatim, so a path template inside
            # one is not markup. The checks look at what is left.
            plain = INLINE_CODE.sub("", stripped).strip()
            if plain.startswith("[") and plain.endswith(")") and "](" in plain:
                errors.append("error: %s line %d: a link -- write the address as plain text" %
                              (name, number))
                continue
            if re.search("<[a-zA-Z/][^>]*>", plain):
                errors.append("error: %s line %d: HTML -- the reader has no markup" %
                              (name, number))
                continue
            words += len(stripped.split())
        if words < 120:
            warnings.append("warning: %s is short (%d words) -- is it finished?" % (name, words))
        seen = set()
        for heading in headings:
            if heading in seen:
                errors.append("error: %s: the heading %s is written twice -- the page "
                              "shows it twice" % (name, heading))
            seen.add(heading)

    return errors, warnings


def main():
    """Run the check and say what it found."""
    errors, warnings = check()
    for line in errors:
        print(line)
    for line in warnings:
        print(line)
    if errors:
        print("check-help: %d error(s), %d warning(s)" % (len(errors), len(warnings)))
        return 1
    print("check-help: %d articles, the catalog and the assets agree" % len(article_files()))
    return 0


if __name__ == "__main__":
    sys.exit(main())
