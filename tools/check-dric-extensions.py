#!/usr/bin/env python3
"""check-dric-extensions.py -- the drirc's copies of the extension list must agree.

Mesa's drirc parser reads one flat XML file: <device>, <application>, <option>.
There is no <profile> and no include, so the names the port advertises cannot
be written once and shared -- every <application> entry carries its own copy of
the option's value.  That is a fact of the parser, not a choice, and it makes
the list a thing that can drift: one entry edited, five left behind, and the
games disagree about what the GPU is.  Nothing in the build notices.

So the copies are checked against each other, and against the list they are
made of (tools/check-data/adreno-extension-list.txt), in that order:
the order is the order the phone reports the names in, and it is part of what
the port advertises.

The checker also checks the COVERAGE: every game the module arms must have an
<application executable="..."> entry in the drirc.  A game the module spoofs
and the drirc does not name is a game that sees the port's real GPU -- which is
the whole reason the drirc exists, and the reason five of the eight armed
games were missing from it (Free Fire Max among them: the game that produced
the "pc 0x4" crash).  The armed set comes from the module's own config
(tools/aopc-spoof/spoof-apps.json, or spoof.json for a module that has not
split its config yet).  The module lives in its own repository and is fetched,
not tracked, so a tree without it is not a broken tree: that comparison is
skipped and the run says so -- while a config that IS there and does not parse
is a problem, because a checker that skips what it cannot read reports
nothing.

Only the extension list is compared BETWEEN the entries.  The other options are per-game settings:
the GLSL version is pinned for some games and not for others, on purpose (a
pinned version breaks Call of Duty's intro video -- the file says where and
why), so comparing them would report a deliberate difference as a fault.

What this does NOT check: that a name is safe to advertise -- that is, that
every entry point it defines is exported by the platform's GLES loader, so the
name resolves to a real pointer instead of a NULL (measured 2026-11-21: a game
jumped to pc 0x4).  That is measured by tools/gl-extension-safety.py against
the loader's own symbols, and the result is recorded in the list file's header.

    python3.11 tools/check-dric-extensions.py
    DRIC=/tmp/dric python3.11 tools/check-dric-extensions.py
"""
import json
import os
import sys
import xml.etree.ElementTree as ET

X86_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DRIC = os.environ.get("DRIC", os.path.join(X86_ROOT, "android_17", "device",
                                           "aopc", "aopc", "drirc", "drirc"))
LIST = os.environ.get("LIST", os.path.join(X86_ROOT, "tools", "check-data",
                                            "adreno-extension-list.txt"))
MODULE_DIR = os.path.join(X86_ROOT, "tools", "aopc-spoof")
PROFILE_DIR = os.path.join(MODULE_DIR, "profiles")

OPTION = "force_gl_extensions"


def read_list(path):
    """The names of the list, in order.

    The file carries a header of comments -- what the list is, and the names
    that were DROPPED and why -- and then one name per line.  A dropped name is
    a record, not a silent deletion, so it stays in the header; a name below
    the header is one the port advertises.
    """
    names = []
    with open(path) as fh:
        for line in fh:
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            names.append(line)
    return names


def entries(path):
    """Every <application> entry: its identifier, its options and its executable."""
    tree = ET.parse(path)
    out = []
    for app in tree.getroot().iter("application"):
        options = {}
        for option in app.findall("option"):
            options[option.get("name")] = option.get("value")
        label = 'name="%s" executable="%s"' % (app.get("name"), app.get("executable"))
        out.append((label, options, app.get("executable")))
    return out


def module_config_path():
    """The config file that holds the apps map.

    The module's config is two files with two owners: the port's half
    (spoof.json) and the player's half (spoof-apps.json).  The apps map lives
    in the player's half, so that is the file this reads; the port's half is
    still accepted, because a module that has not split its config yet carries
    the map in spoof.json.

    The file is chosen by NAME and not by whether it happens to hold a map: a
    config that is there and broken has to be reported as broken, not quietly
    skipped.
    """
    for name in ("spoof-apps.json", "spoof.json"):
        path = os.path.join(MODULE_DIR, name)
        if os.path.isfile(path):
            return path
    return None


def armed_packages(document):
    """The packages the module arms: its apps map, minus the ones switched off.

    The enabled flag is the player's per-game switch, and a switched-off game
    is not armed, whatever the map says.
    """
    apps = document.get("apps")
    if not isinstance(apps, dict):
        return None
    armed = set()
    for package, entry in apps.items():
        if isinstance(entry, dict) and entry.get("enabled") is False:
            continue
        armed.add(package)
    return armed


def default_profile_gpu():
    """The default profile's name and its GPU half, or (None, None).

    The drirc is the IMAGE's fallback GPU identity, and the default profile
    is the port's own identity -- so the two have to name the same GPU.  A
    drirc that says Adreno and a default profile that says Mali is a device
    whose game sees the drirc's renderer next to the profile's properties.

    The module is fetched, not tracked: a tree without it is not a broken
    tree, and this comparison is skipped and says so -- the armed set above
    does the same.
    """
    if not os.path.isdir(PROFILE_DIR):
        return None, None
    for name in sorted(os.listdir(PROFILE_DIR)):
        path = os.path.join(PROFILE_DIR, name)
        if not os.path.isdir(path):
            continue
        try:
            with open(os.path.join(path, "meta.json")) as fh:
                meta = json.load(fh)
        except (OSError, ValueError):
            continue
        if not (isinstance(meta, dict) and meta.get("default") is True):
            continue
        try:
            with open(os.path.join(path, "gpu.json")) as fh:
                return name, json.load(fh)
        except (OSError, ValueError):
            return name, None
    return None, None


def glsl_number(value):
    """A GLSL version as the number the drirc's option carries.

    The two sides of this comparison write the version differently.  The
    profile carries the string a phone reports ("OpenGL ES GLSL ES 3.20"),
    because that is what the module answers and what the framework's own
    renderer parses; the drirc carries the number Mesa's option wants
    ("310"), because that is what u_driconf.c reads.  So the prefix is
    stripped and "major.minor" is folded into one number: 3.20 is 320, and
    310 is 310.

    None when the value is not a version at all.
    """
    if value is None:
        return None
    text = str(value).strip()
    for prefix in ("OpenGL ES GLSL ES ", "OpenGL ES GLSL ", "GLSL ES "):
        if text.startswith(prefix):
            text = text[len(prefix):]
            break
    if "." in text:
        major, _, minor = text.partition(".")
        if major.isdigit() and minor.isdigit():
            return int(major) * 100 + int(minor)
        return None
    if text.isdigit():
        return int(text)
    return None


def dric_against_profile(gpu, apps):
    """Every way the drirc's identity can disagree with the profile's.

    The GLSL version may be pinned DOWN and never up: 300 is what some
    games need (a pinned 310 breaks Call of Duty's intro video, measured
    2026-10-28), and a lower version is one the profile's GPU supports
    anyway -- but a game told a version its GPU does not have is a crash.
    """
    problems = []
    vendor = gpu.get("vendor")
    renderer = gpu.get("renderer")
    version = gpu.get("version")
    glsl = gpu.get("glsl")
    extensions = gpu.get("extensions") or []

    for label, options, _ in apps:
        got_vendor = options.get("force_gl_vendor")
        if vendor and got_vendor != vendor:
            problems.append("%s says force_gl_vendor=%r, and the default profile says %r"
                            % (label, got_vendor, vendor))
        got_renderer = options.get("force_gl_renderer")
        if renderer and got_renderer != renderer:
            problems.append("%s says force_gl_renderer=%r, and the default profile says %r"
                            % (label, got_renderer, renderer))
        got_glsl = options.get("force_glsl_version")
        if got_glsl and glsl:
            # The two sides write the version differently -- the profile
            # carries the string a phone reports, the drirc the number Mesa's
            # option wants -- so both are read as a number before they are
            # compared.
            want = glsl_number(glsl)
            got = glsl_number(got_glsl)
            if want is None or got is None:
                problems.append("%s pins force_glsl_version=%r, and the default profile says %r -- one of them is not a version"
                                % (label, got_glsl, glsl))
            elif got > want:
                problems.append("%s pins force_glsl_version=%s, and the default profile's GPU reports %s -- a game cannot be told a GLSL version its GPU does not have"
                                % (label, got_glsl, glsl))
        suffix = options.get("force_gl_version_suffix")
        if suffix and version and not str(version).endswith(suffix):
            problems.append("%s says force_gl_version_suffix=%r, and the default profile's version is %r -- they are not the same version"
                            % (label, suffix, version))
        got_extensions = options.get(OPTION, "").split()
        if extensions and got_extensions != extensions:
            missing = [n for n in extensions if n not in got_extensions]
            extra = [n for n in got_extensions if n not in extensions]
            problems.append("%s carries a different extension list than the default profile%s"
                            % (label, _list_difference(missing, extra)))
    return problems


def _list_difference(missing, extra):
    """What differs between two extension lists, in words."""
    parts = []
    if missing:
        parts.append("it is missing " + ", ".join(missing))
    if extra:
        parts.append("it carries " + ", ".join(extra) + ", which the profile does not")
    if not parts:
        return " (the same names, in a different order)"
    return " (" + "; ".join(parts) + ")"


def differences(expected, got):
    """(missing, extra, reordered) between the list and one copy of it."""
    missing = [n for n in expected if n not in got]
    extra = [n for n in got if n not in expected]
    reordered = not missing and not extra and got != expected
    return missing, extra, reordered


def main():
    try:
        expected = read_list(LIST)
        apps = entries(DRIC)
    except (OSError, ET.ParseError) as err:
        print("the drirc or the list cannot be read: %s" % err)
        print("1 problem(s)")
        return 2

    problems = []
    if not expected:
        problems.append("%s carries no name" % LIST)
    if not apps:
        problems.append("%s carries no <application> entry" % DRIC)

    for label, options, _ in apps:
        if OPTION not in options:
            problems.append("%s carries no %s option" % (label, OPTION))
            continue
        got = options[OPTION].split()
        missing, extra, reordered = differences(expected, got)
        if missing:
            problems.append("%s is missing %s" % (label, ", ".join(missing)))
        if extra:
            problems.append("%s carries %s, which the list does not"
                            % (label, ", ".join(extra)))
        if reordered:
            problems.append("%s carries the same names in a different order" % label)
        twice = [n for n in set(got) if got.count(n) > 1]
        if twice:
            problems.append("%s carries %s twice" % (label, ", ".join(sorted(twice))))

    # The armed set: every game the module spoofs must be named by the
    # drirc, or the game sees the port's real GPU.  The module is fetched, not
    # tracked, so a tree without it is not a broken tree -- the check is skipped
    # and the run says so.  A config that IS there and does not parse is a
    # problem.
    config = module_config_path()
    covered = set(executable for _, _, executable in apps)
    if config is None:
        print("warning: %s is not there -- the armed set is not compared "
              "(run tools/fetch-aopc-spoof.sh)"
              % os.path.join(MODULE_DIR, "spoof-apps.json"))
    else:
        try:
            with open(config) as fh:
                document = json.load(fh)
        except (OSError, ValueError) as exc:
            problems.append("%s: cannot be read (%s)" % (config, exc))
        else:
            armed = armed_packages(document)
            if armed is None:
                problems.append("%s: carries no apps map" % config)
            else:
                for package in sorted(armed - covered):
                    problems.append("the module arms %s, but the drirc has no "
                                    "application entry for it" % package)
                print("the armed set: %d game(s), %d covered by the drirc"
                      % (len(armed), len(armed & covered)))

    # The drirc against the default profile: the image's fallback GPU
    # identity and the port's own identity have to be the same GPU.
    name, gpu = default_profile_gpu()
    if name is None:
        print("warning: no profile says \"default\": true -- the drirc is not "
              "compared with the port's own identity (run tools/fetch-aopc-spoof.sh)")
    elif gpu is None:
        problems.append("the default profile %s carries no gpu.json that can be read" % name)
    else:
        before = len(problems)
        problems.extend(dric_against_profile(gpu, apps))
        if len(problems) == before:
            print("the drirc and the default profile %s name the same GPU (%s / %s)"
                  % (name, gpu.get("vendor"), gpu.get("renderer")))

    if not problems:
        print("OK: every application entry carries the same %d names, in the list's order"
              % len(expected))
        return 0
    for problem in problems:
        print(problem)
    print("%d problem(s)" % len(problems))
    return 1


if __name__ == "__main__":
    sys.exit(main())
