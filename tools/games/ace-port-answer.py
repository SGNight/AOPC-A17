#!/usr/bin/env python3
"""ace-port-answer.py -- the anti-cheat's emulator checks, and what the port answers.

WHAT THIS IS

The anti-cheat can name thirteen emulators.  Twelve of them are PATH tables
(a rule is a path; one path of the table being there fires the brand) and the
thirteenth, builtin_emu, is a table of SEVENTY-FIVE named records whose own
checks are ANDed.  This script reads all of that out of the port's own data
tables and asks one question per check:

    does the port answer this check the way a phone answers it?

A check FIRES the anti-cheat when it is true on the port: the path IS there,
the property IS there with that value, the package IS installed.  A record
fires when ALL of its checks fire (the checks of a record are ANDed, and the
first one that fails ends the record), and a path brand fires when ONE of its
paths is there (the rules of a brand are ORed).

The port's answers live in three tables of its own:

    identity.env       the properties an armed process reads, and the
                       names it declares absent
    policy.paths       the trees the kernel's path policy hides from the
                       packages on the app list
    hidden.packages    the packages the package manager says are not
                       installed

WHAT IT ANSWERS

Without --serial it reads the three tables and says what they cover.  With
--serial it also asks the DEVICE what is really there, because a table is an
intention and the device is the fact: a path the port does not have cannot
fire, and a path the port has and the policy does not hide fires.

    ace-port-answer.py                      # the tables alone, offline
    ace-port-answer.py --serial <addr>      # and the device
    ace-port-answer.py --check              # non-zero if a record would fire
    ace-port-answer.py --emit               # the lines the tables need

THE HONEST LIMITS

* The expression checks (type 5) are evaluated only where the form is known:
  module_exists, file_exists(...)==0, and the two-name && form.  The one that
  is not evaluated here is is_adb_over_usb_enabled() -- the anti-cheat's own
  function, and the port's own model of it is a guess, so the script says
  "not evaluated" rather than answering for it.
* The property checks are answered from the table (an absent.<name> entry, or
  a value) and, with --serial, from the device.  The armed process's answer
  is the TABLE's, so the table is what this script reads first.
* The path checks are answered from the policy (a path under a hidden tree is
  hidden) and, with --serial, from the device (is the path there at all).

SPDX-License-Identifier: Apache-2.0
"""
import argparse
import os
import re
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
DATA = os.path.join(ROOT, "docs", "codm", "data")
IDENTITY = os.path.join(ROOT, "android_17", "device", "aopc", "aopc", "identity")

# The check types the anti-cheat's own rule language uses.
T_PATH = "1"
T_PROP = "2"
T_PKG = "3"
T_EXPR = "5"

TYPE_NAME = {T_PATH: "path", T_PROP: "property", T_PKG: "package", T_EXPR: "expression"}


# ---------------------------------------------------------------- the tables

def load_records():
    """The seventy-five named records of builtin_emu: (id, name, [(type, data)])."""
    out = []
    path = os.path.join(DATA, "ace-emulator-records.tsv")
    with open(path, encoding="utf-8") as fh:
        for line in fh:
            if line.startswith("#") or not line.strip():
                continue
            f = line.rstrip("\n").split("\t")
            n = int(f[2])
            checks = [(f[3 + 2 * i], f[4 + 2 * i]) for i in range(n)]
            out.append((int(f[0]), f[1], checks))
    return out


# A package name, and not a path and not a named record's descriptor.
PACKAGE_NAME = re.compile(r"^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$")


def load_brand_rules():
    """The thirteen brands: marker -> [path, ...] and marker -> [package, ...].

    A brand's rules are ORed, and they are not all paths: two of the tables
    carry bare package names, and a rule that names a package fires when that
    package is installed.  Those rows used to be dropped here, so the
    instrument's "no brand fires" line did not cover them -- and the port's
    promise that a package named in the tables is not there for any app was
    not checked by anything.
    """
    paths = {}
    packages = {}
    path = os.path.join(DATA, "ace-emulator-rules.tsv")
    with open(path, encoding="utf-8") as fh:
        for line in fh:
            if line.startswith("#") or not line.strip():
                continue
            f = line.rstrip("\n").split("\t")
            marker = f[0]
            rule = f[-1].split("|")[0].strip()
            if rule.startswith("/"):
                paths.setdefault(marker, []).append(rule)
            elif PACKAGE_NAME.match(rule):
                packages.setdefault(marker, []).append(rule)
    return paths, packages


def load_names():
    """The thirteen brands: marker -> the name the game is told."""
    out = {}
    path = os.path.join(DATA, "ace-emulator-names.tsv")
    with open(path, encoding="utf-8") as fh:
        for line in fh:
            if line.startswith("#") or not line.strip():
                continue
            f = line.rstrip("\n").split("\t")
            out[f[2]] = f[0]
    return out


def load_identity():
    """The identity table: the names the port answers, and the ones it hides."""
    answered, absent = {}, set()
    path = os.path.join(IDENTITY, "identity.env")
    with open(path, encoding="utf-8") as fh:
        for line in fh:
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            if line.startswith("absent."):
                absent.add(line[len("absent."):])
            elif "=" in line:
                name, value = line.split("=", 1)
                answered[name] = value
    return answered, absent


def load_policy():
    """The hidden trees of the path policy."""
    trees = []
    path = os.path.join(IDENTITY, "policy.paths")
    with open(path, encoding="utf-8") as fh:
        for line in fh:
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            fields = line.split()
            if len(fields) >= 1:
                trees.append(fields[0].rstrip("/"))
    return trees


def load_hidden_packages():
    path = os.path.join(IDENTITY, "hidden.packages")
    out = set()
    with open(path, encoding="utf-8") as fh:
        for line in fh:
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            out.add(line)
    return out


def hidden_by(policy, path):
    """The tree of the policy that covers this path, or None."""
    for tree in policy:
        if path == tree or path.startswith(tree + "/"):
            return tree
    return None


# ---------------------------------------------------------------- the device

def adb(serial, *args, **kw):
    cmd = ["adb", "-s", serial] + list(args)
    return subprocess.run(cmd, capture_output=True, text=True, timeout=kw.get("timeout", 120))


def device_paths(serial, paths):
    """Which of these paths are there, on the device, right now."""
    if not paths:
        return set()
    listing = "\n".join(sorted(paths)) + "\n"
    remote = "/data/local/tmp/ace-port-answer.paths"
    pushed = subprocess.run(
        ["adb", "-s", serial, "shell", "cat > %s" % remote],
        input=listing, capture_output=True, text=True, timeout=120)
    if pushed.returncode != 0:
        return set()
    out = adb(serial, "shell",
              "while IFS= read -r p; do [ -e \"$p\" ] && echo \"$p\"; done < %s" % remote)
    adb(serial, "shell", "rm -f %s" % remote)
    return {line.strip() for line in out.stdout.splitlines() if line.strip()}


def device_properties(serial, names):
    """What the device answers for these property names (the system's own view)."""
    out = {}
    for name in names:
        r = adb(serial, "shell", "getprop %s" % name)
        out[name] = r.stdout.strip().strip("\r")
    return out


def device_packages(serial, names):
    """Which of these packages are installed."""
    out = {}
    for name in names:
        r = adb(serial, "shell", "pm path %s" % name)
        out[name] = bool(r.stdout.strip())
    return out


# ---------------------------------------------------------------- the checks

def prop_name_and_value(data):
    """'init.svc.ldinit: ' -> ('init.svc.ldinit', '')."""
    name, _, value = data.partition(":")
    return name.strip(), value.strip()


def _prop_matches(got, want):
    """Does the port's answer make the property check fire?

    An EMPTY expected value asks for the property to BE THERE, whatever it
    carries ('init.svc.ldinit: ' asks for the service's state, not for a
    value).  A check with a value asks for that value.
    """
    if want == "":
        return got != ""
    return got == want


def evaluate_expression(data, present_paths, absent=None, device_props=None):
    """(verdict, note) for an expression check.  None when the form is unknown.

    The one form that is not a file test is is_adb_over_usb_enabled().  The
    anti-cheat's own function is not read out of the binary here, so this is
    the PORT'S MODEL of it: the port's own answer to "is adb over usb on" is
    the property persist.sys.usb.config, and the identity table declares that
    name absent, so an armed process does not see it and the answer is no.
    The note says so, and the verdict follows the table.
    """
    expr = data.strip()
    m = re.fullmatch(r'module_exists\("([^"]+)"\)', expr)
    if m:
        p = m.group(1)
        return (p in present_paths), "the module %s" % ("is there" if p in present_paths else "is not there")
    m = re.fullmatch(r'file_exists\("([^"]+)"\)==0', expr)
    if m:
        p = m.group(1)
        return (p not in present_paths), "the file %s is %s" % (p, "there" if p in present_paths else "not there")
    m = re.fullmatch(r'module_exists\("([^"]+)"\)&&module_exists\("([^"]+)"\)', expr)
    if m:
        both = all(p in present_paths for p in m.groups())
        return both, "the two modules are %s" % ("both there" if both else "not both there")
    if expr == "is_adb_over_usb_enabled()":
        name = "persist.sys.usb.config"
        if absent and name in absent:
            return False, "the table declares %s absent, so the port's model says no" % name
        if device_props is not None:
            got = device_props.get(name, "")
            return ("adb" not in got), ("the device answers %s=%r" % (name, got))
        return None, "the port's model: the table does not declare %s absent" % name
    return None, "not evaluated"


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[1])
    ap.add_argument("--serial", help="the port's adb address")
    ap.add_argument("--check", action="store_true",
                    help="exit non-zero if a record would fire or a brand path is exposed")
    ap.add_argument("--emit", action="store_true",
                    help="print the lines the port's own tables need")
    ap.add_argument("--quiet", action="store_true", help="only the summary")
    args = ap.parse_args()

    records = load_records()
    brands, brand_packages = load_brand_rules()
    names = load_names()
    answered, absent = load_identity()
    policy = load_policy()
    hidden_pkgs = load_hidden_packages()

    # ---- collect every path, property and package the anti-cheat can ask about
    rec_paths, rec_props, rec_pkgs, rec_exprs = set(), set(), set(), set()
    for _, _, checks in records:
        for t, d in checks:
            if t == T_PATH:
                rec_paths.add(d)
            elif t == T_PROP:
                rec_props.add(prop_name_and_value(d)[0])
            elif t == T_PKG:
                rec_pkgs.add(d)
            elif t == T_EXPR:
                rec_exprs.add(d)
    brand_paths = {p for paths in brands.values() for p in paths}
    brand_pkg_names = {p for pkgs in brand_packages.values() for p in pkgs}
    all_paths = rec_paths | brand_paths
    all_expr_paths = set()
    for e in rec_exprs:
        for m in re.findall(r'"([^"]+)"', e):
            all_expr_paths.add(m)

    present_paths = set()
    present_props = {}
    installed_pkgs = {}
    if args.serial:
        present_paths = device_paths(args.serial, all_paths | all_expr_paths)
        present_props = device_properties(args.serial, rec_props)
        installed_pkgs = device_packages(args.serial, rec_pkgs | brand_pkg_names)

    # ---- the answer for one check: True means it FIRES the anti-cheat
    def check_fires(t, d):
        """(fires, why) for one check of one record."""
        if t == T_PATH:
            if args.serial and d not in present_paths:
                return False, "the path is not on the port"
            tree = hidden_by(policy, d)
            if tree:
                return False, "the policy hides it under %s" % tree
            if not args.serial:
                # A rule for a path that is not there cannot fire, and without
                # the device the path's existence is not known.  "Not proven"
                # is the honest answer, and it is not "it fires".
                return None, "the device was not asked, so the path's existence is unknown"
            return True, "the path is there and nothing hides it"
        if t == T_PROP:
            name, want = prop_name_and_value(d)
            if name in absent:
                return False, "the table declares %s absent" % name
            if name in answered:
                got = answered[name]
                return _prop_matches(got, want), ("the table answers %s=%r" % (name, got))
            if args.serial:
                got = present_props.get(name, "")
                if got == "":
                    return False, "the device answers nothing for %s" % name
                return _prop_matches(got, want), ("the device answers %s=%r" % (name, got))
            return None, "the table carries no answer for %s and the device was not asked" % name
        if t == T_PKG:
            if d in hidden_pkgs:
                return False, "the package manager hides %s" % d
            if args.serial and not installed_pkgs.get(d, False):
                return False, "%s is not installed" % d
            return True, "%s is installed and visible" % d
        if t == T_EXPR:
            fires, why = evaluate_expression(d, present_paths, absent, present_props or None)
            if fires is None:
                return None, "not evaluated"
            return fires, why
        return None, "an unknown check type"

    # ---- the records
    firing_records = []
    unknown = []
    for rid, name, checks in records:
        fired = []
        noteval = []
        for t, d in checks:
            fires, why = check_fires(t, d)
            if fires is True:
                fired.append((t, d, why))
            elif fires is None:
                noteval.append((t, d, why))
        # The checks of a record are ANDed: the record fires only when EVERY
        # one of them fires.  A record with an unevaluated check is neither.
        if len(fired) == len(checks):
            firing_records.append((rid, name, fired))
        elif noteval:
            unknown.append((rid, name, noteval))
        if not args.quiet:
            if len(fired) == len(checks):
                state = "FIRES"
            elif noteval:
                state = "unverified"
            else:
                state = "no"
            print("record %-3d %-22s %s" % (rid, name, state))
            for t, d, why in fired:
                print("      %-11s %s  -- %s" % (TYPE_NAME.get(t, t), d, why))

    # ---- the brands (the rules are ORed: one path or one package is enough)
    exposed_brands = []
    for marker in sorted(set(brands) | set(brand_packages)):
        paths = brands.get(marker, [])
        packages = brand_packages.get(marker, [])
        exposed = []
        exposed_pkgs = []
        unproven = 0
        for p in paths:
            if args.serial and p not in present_paths:
                continue
            if not hidden_by(policy, p):
                if args.serial:
                    exposed.append(p)
                else:
                    # Without the device the path's existence is unknown, so
                    # the brand is unproven rather than exposed.
                    unproven += 1
        for pkg in packages:
            if pkg in hidden_pkgs:
                # The port hides the package from every app: the answer is
                # "there is no such package", so the rule cannot fire.
                continue
            if args.serial:
                if installed_pkgs.get(pkg):
                    exposed_pkgs.append(pkg)
            else:
                # Whether the package is installed is a fact about the device.
                unproven += 1
        if exposed or exposed_pkgs:
            exposed_brands.append((marker, names.get(marker, marker), exposed))
        if not args.quiet:
            note = "%d exposed" % len(exposed)
            if unproven:
                note += ", %d unproven (the device was not asked)" % unproven
            print("brand  %-20s %-16s %d rule(s), %s" % (
                marker, names.get(marker, marker), len(paths) + len(packages), note))
            for p in exposed:
                print("      %-11s %s" % ("path", p))
            for pkg in exposed_pkgs:
                print("      %-11s %s" % ("package", pkg))

    # ---- what the tables need
    need_absent, need_packages, need_paths = [], [], []
    for rid, name, checks in records:
        for t, d in checks:
            if t == T_PROP:
                pname, want = prop_name_and_value(d)
                if pname not in absent and pname not in answered:
                    need_absent.append(pname)
            elif t == T_PKG:
                if d not in hidden_pkgs:
                    need_packages.append(d)
            elif t == T_PATH:
                if args.serial and d in present_paths and not hidden_by(policy, d):
                    need_paths.append(d)
    for pkg in brand_pkg_names:
        if pkg not in hidden_pkgs:
            need_packages.append(pkg)
    need_absent = sorted(set(need_absent))
    need_packages = sorted(set(need_packages))
    need_paths = sorted(set(need_paths))

    print()
    print("== the summary")
    print("   records: %d, of which %d would fire" % (len(records), len(firing_records)))
    print("   brands:  %d, of which %d have an exposed rule" % (
        len(set(brands) | set(brand_packages)), len(exposed_brands)))
    if unknown:
        print("   records with a check this script cannot settle on its own: %d" % len(unknown))
        print("      (a path's existence is a fact about the device: --serial settles it)")
        if args.quiet:
            for rid, name, items in unknown[:5]:
                for t, d, _ in items:
                    print("      record %d (%s): %s" % (rid, name, d))
            if len(unknown) > 5:
                print("      ... and %d more" % (len(unknown) - 5))
    if args.emit:
        print()
        print("== the lines the port's own tables need")
        if need_absent:
            print("-- identity.env (the names the game must not see):")
            for n in need_absent:
                print("   absent.%s" % n)
        if need_packages:
            print("-- hidden.packages (the packages the manager must not admit):")
            for n in need_packages:
                print("   %s" % n)
        if need_paths:
            print("-- policy.paths (the paths the policy must hide):")
            for n in need_paths:
                print("   %s" % n)
        if not (need_absent or need_packages or need_paths):
            print("   nothing: the three tables already answer every check")

    if args.check and (firing_records or exposed_brands):
        print()
        print("FAILED: a record would fire, or a brand rule is exposed")
        return 1
    if args.check:
        print()
        print("ok: no record fires and no brand rule is exposed")
    return 0


if __name__ == "__main__":
    sys.exit(main())