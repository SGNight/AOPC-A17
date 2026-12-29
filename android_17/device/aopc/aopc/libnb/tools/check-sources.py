#!/usr/bin/env python3
"""Check that both build definitions name every source in src/.

    tools/check-sources.py [shim-dir]

Why this is a build step and not a habit:

The shim has TWO build definitions -- Android.bp, which is what the image
ships, and CMakeLists.txt, which is what the fast local build and the host
tests use.  A source file that is in the tree but in NEITHER list is a file
that is never compiled, and if main.cpp calls it then the SHIPPING build
fails to link -- four hours into a build, because the link is one of the
last things Soong does.

That is not hypothetical.  src/nb_loader.cpp came in with the loader probe
and only CMakeLists.txt learned about it: the cmake build linked, the host
tests passed, and the measurement on the device passed -- and the image's
own build would have failed on an undefined reference to
libnb::LogHostLoaderState().

So this asks the only question that matters: does every source under src/
appear in Android.bp's srcs, and in CMakeLists.txt's sources?  It also
reports a listed file that is not in the tree, because that one is a typo
that Soong turns into an error message nobody reads.

Defaults to the directory this script lives in.
"""
import glob
import os
import re
import sys

SOURCE_SUFFIXES = ('.c', '.cc', '.cpp', '.cxx', '.S', '.s')


def sources_in_tree(shim_dir):
    """Every source file under src/, relative to the shim's root."""
    found = []
    src = os.path.join(shim_dir, 'src')
    for root, _dirs, files in os.walk(src):
        for name in files:
            if name.endswith(SOURCE_SUFFIXES):
                full = os.path.join(root, name)
                found.append(os.path.relpath(full, shim_dir))
    return sorted(found)


def quoted_paths(text):
    return set(re.findall(r'"([^"]+)"', text))


def bare_source_paths(text):
    """The source paths cmake names WITHOUT quotes.

    cmake's add_library() takes bare paths, so the strings have to be read
    as tokens.  Comments come out first: a comment that mentions a file
    names no file.
    """
    without_comments = '\n'.join(line.split('#', 1)[0] for line in text.split('\n'))
    return set(re.findall(r'[\w./-]+\.(?:c|cc|cpp|cxx|S|s)\b', without_comments))


def block(text, start_pattern, open_ch='[', close_ch=']'):
    """The text between the opening bracket and its matching close.

    The opening bracket is searched from the START of the match, because
    for cmake the pattern already spans the opening parenthesis.
    """
    m = re.search(start_pattern, text)
    if not m:
        return ''
    i = text.find(open_ch, m.start())
    if i < 0:
        return ''
    depth = 0
    for j in range(i, len(text)):
        if text[j] == open_ch:
            depth += 1
        elif text[j] == close_ch:
            depth -= 1
            if depth == 0:
                return text[i:j + 1]
    return ''


def android_bp_sources(shim_dir):
    path = os.path.join(shim_dir, 'Android.bp')
    if not os.path.exists(path):
        return None, 'Android.bp is missing'
    text = open(path).read()
    srcs = block(text, r'name:\s*"libnb"')
    if not srcs:
        return None, 'Android.bp has no srcs list for the module "libnb"'
    return quoted_paths(srcs), None


def cmake_sources(shim_dir):
    path = os.path.join(shim_dir, 'CMakeLists.txt')
    if not os.path.exists(path):
        return None, 'CMakeLists.txt is missing'
    text = open(path).read()
    srcs = block(text, r'add_library\(\s*nb\s+SHARED', '(', ')')
    if not srcs:
        return None, 'CMakeLists.txt has no add_library(nb SHARED ...) block'
    listed = bare_source_paths(srcs)
    # The patches are a glob over one directory: expand it the way cmake
    # does, so the check sees the same file list cmake would.
    for m in re.finditer(r'file\(GLOB\s+\w+\s+\$\{CMAKE_SOURCE_DIR\}/([^\s)]+)/\*\.cpp\)', text):
        pattern = os.path.join(shim_dir, m.group(1).replace('${NB_VERSION}', '*'))
        for directory in sorted(glob.glob(pattern)):
            rel = os.path.relpath(directory, shim_dir)
            for name in sorted(os.listdir(directory)):
                if name.endswith('.cpp'):
                    listed.add(os.path.join(rel, name))
    return listed, None


def report(name, listed, tree, err):
    if err:
        print(f'!! {name}: {err}', file=sys.stderr)
        return 1
    missing = sorted(f for f in tree if f not in listed)
    extra = sorted(f for f in listed
                   if f.endswith(SOURCE_SUFFIXES) and f not in tree)
    bad = 0
    for f in missing:
        print(f'!! {name}: {f} is in src/ but is not in the build definition -- '
              f'it would never be compiled', file=sys.stderr)
        bad += 1
    for f in extra:
        print(f'!! {name}: {f} is in the build definition but is not in src/',
              file=sys.stderr)
        bad += 1
    if bad:
        return bad
    print(f'  ok      {name}: all {len(tree)} source(s) named')
    return 0


def main():
    shim_dir = os.path.abspath(sys.argv[1] if len(sys.argv) > 1
                               else os.path.dirname(os.path.dirname(
                                   os.path.abspath(__file__))))
    tree = sources_in_tree(shim_dir)
    if not tree:
        print(f'!! no sources found under {shim_dir}/src', file=sys.stderr)
        return 1
    bad = 0
    listed, err = android_bp_sources(shim_dir)
    bad += report('Android.bp', listed, tree, err)
    listed, err = cmake_sources(shim_dir)
    bad += report('CMakeLists.txt', listed, tree, err)
    if bad:
        print(f'\n!! {bad} build definition(s) do not name every source in src/.',
              file=sys.stderr)
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main())
