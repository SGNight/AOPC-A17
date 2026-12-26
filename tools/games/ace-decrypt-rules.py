#!/usr/bin/env python3
"""ace-decrypt-rules.py -- ACE's own rule sets, read out of libanogs.so.

WHAT THIS IS
------------
The anti-cheat (ACE, libanogs.so) carries its emulator rule sets inside its
own binary, encrypted.  This script decrypts them, regenerates the four
tables under docs/codm/data/ from the binary alone -- no table is an input
to the other -- and audits them.

  --check     regenerate every table and compare it with the committed file.
              Exits non-zero and prints the first difference if one is there.
              This is the audit: the tables are claims about the binary, and
              this is what says whether they are still true.
  --write     write the tables out.
  --print     print the thirteen brands, their names, their markers and
              their rule counts (the default).

THE CIPHER
----------
A rule is stored as a two-byte header and a body:

    [ length:1 ][ flags:1 ][ body: length bytes ][ 0x00 ]

The body is XORed with the 36-byte key

    0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ

applied cyclically, and **the key index restarts at zero for every rule** --
the phase does not carry from one rule to the next.  The key is the decoded
string at id 30548 of ACE's own encrypted string blob; the decryptor is
sub_22DFB4 in libanogs.so.

The length byte is the length of the body.  The flags byte is not a checksum
of the body: xor, sum, first byte, last byte and crc32 were all tried and
none of them reproduces it.
"""

import argparse
import os
import sys

KEY = b"0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ"

# The thirteen brands, in the order the tables sit in the binary.  Every
# field here is pinned by sub_4D2FB0: the name constant and its string id,
# the marker (the key the configuration's flag is held under) and its string
# id, the table, the rule count and the kind.
BRANDS = [
    # name            name id  marker              marker id  table     rules kind
    ("builtin_emu",    16041, "builtin_emu",          16041, 0xEAD3C,   75, "named"),
    ("LeiDianX86",     15754, "builtin_leidian",      15736, 0xEDE54,  130, "paths"),
    ("NoxX86",         15781, "builtin_nox",          15767, 0xEF528,   41, "paths"),
    ("NeteaseX86",     15809, "builtin_neatease",     15790, 0xEFC74,  112, "paths"),
    ("XiaoYaoX86",     15840, "builtin_xiaoyao",      15822, 0xF0F34,   52, "paths"),
    ("TianTianX86",    15872, "builtin_tiantian",     15853, 0xF157C,   74, "paths"),
    ("LuDaShiX86",     15904, "builtin_ludashi",      15886, 0xF2054,   54, "paths"),
    ("TencentX86",     15935, "builtin_tencent",      15917, 0xF2870,   94, "paths"),
    ("BlueStacksX86",  15969, "builtin_bluestacks",   15948, 0xF364C,  113, "paths"),
    ("TencentAoYYB",   16085, "builtin_tencentyyb",   16055, 0xF4648,  117, "paths"),
    ("Win11X86",       16001, "builtin_win11",        15985, 0xF6044,   42, "paths"),
    ("GoogleX86",      16029, "builtin_google",       16012, 0xF68D8,    5, "paths"),
    ("OurPlayX86",     58609, "builtin_ourplay",      58591, 0xF69A8,   64, "paths"),
]

# The second family: six rule sets that no brand names -- the hook
# frameworks, the autoclickers and root managers, the speed-hack packages,
# the GGuardian variants, the scancode rules and the cheat tools.  Same
# cipher, same header, same walk.
CHEAT_SETS = [
    ("GGuardian variants",             0xD2024,  11),
    ("speed-hack tools",               0xD26A0,  16),
    ("scancode rules",                 0xD3192,   4),
    ("cheat tools",                    0xD3661,  32),
    ("hook frameworks",                0xE2DEC, 148),
    ("autoclickers and root managers", 0xE7860,  13),
]

TYPE_MEANING = {
    "1": "a path",
    "2": "a property",
    "3": "a package",
    "5": "an expression",
}

RULES_HEADER = """# ACE's emulator rule sets, decrypted from libanogs.so.
#
# The cipher: the rule body is XORed with the 36-byte key '0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ', applied
# cyclically.  The key is the decoded string at id 30548 of ACE's own
# encrypted string blob (the blob starts at 0xF74A8).  The decryptor is
# sub_22DFB4 in libanogs.so.  The rule sets are registered in sub_4D2FB0.
#
# The marker below is the brand's FLAG KEY -- the string the anti-cheat's
# own configuration carries the brand's flag under (sub_222DEC).  The
# brand's NAME, the string the game is told, is a different string, and the
# two are listed together in ace-emulator-names.tsv.
#
# The brands are in the order the tables sit in the binary, and the rules of
# a brand are in the order the table holds them.
#
# Regenerate and audit:  tools/games/ace-decrypt-rules.py --check
#                         tools/games/ace-decrypt-rules.py --write
#
# A rule is either a bare path (the check is "is this path there?") or a
# marker descriptor (name=..., type_N=..., data_N=...).  The types are
# 1 = a path, 2 = a property (name: value), 3 = a package name,
# 5 = a rule expression (file_exists(...)==0, module_exists(...)).
#
# marker\tid\ttable\toffset\tlength\trule"""

NAMES_HEADER = """# ACE's thirteen emulator brands, and the checks each one makes.
#
# The brand NAME is the string the game is told.  The MARKER is the string
# the anti-cheat's own configuration carries the brand's flag under -- a
# second string, and the one that names the rule set in
# ace-emulator-rules.tsv.  The two are different strings for twelve of the
# thirteen brands, and the same string for builtin_emu.
#
# Every brand is gated by that flag (sub_222DEC): the lookup returns the
# brand's table only when the flag is set, and the flag DEFAULTS TO ON, so a
# brand fires unless the configuration carries its key with the flag off.
# The binary proves the gate; it does not show where the configuration that
# fills it comes from.
#
# kind:  paths = a rule is a path, and the check is "is this path there?"
#        named = a rule is a record that names an emulator and carries its
#                own checks (the seventy-five are in ace-emulator-records.tsv)
#
# Regenerate and audit:  tools/games/ace-decrypt-rules.py --check
#
# brand_name\tname_id\tmarker\tmarker_id\ttable\trules\tkind"""

RECORDS_HEADER = """# The seventy-five named records inside builtin_emu: the individual
# emulators the anti-cheat can name, and the checks each one makes.
#
# A record is "name=<emulator>|type_0=..|data_0=..|type_1=..|data_1=..|...".
# The checks of a record are ANDed (sub_28CF98): the first one that fails
# ends the record.  The types are
# 1 = a path, 2 = a property (name: value), 3 = a package name,
# 5 = a rule expression (file_exists(...)==0, module_exists(...)).
#
# Regenerate and audit:  tools/games/ace-decrypt-rules.py --check
#
# id\tname\tchecks\ttype_1\tdata_1\ttype_2\tdata_2\ttype_3\tdata_3\ttype_4\tdata_4\ttype_5\tdata_5"""

CHEAT_HEADER = """# ACE's second rule family: the six sets that no brand names -- the hook
# frameworks, the autoclickers and root managers, the speed-hack packages,
# the GGuardian variants, the scancode rules and the cheat tools.
#
# The cipher: XOR with the 36-byte key '0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ', applied cyclically.
# The key is the decoded string at id 30548 of the blob at 0xF74A8.
#
# Regenerate and audit:  tools/games/ace-decrypt-rules.py --check
#
# set\tfamily\tid\ttable\toffset\tlength\trule"""

def decrypt(body):
    """XOR a rule body with the key.  The key index restarts per rule."""
    return bytes(body[i] ^ KEY[i % len(KEY)] for i in range(len(body)))


def walk(blob, table, count):
    """Read count rules out of the table at table.

    Every rule is [length][flags][body][0x00], so the next rule starts at
    offset + 2 + length + 1.  Returns (offset, length, plaintext) per rule.
    """
    rules = []
    off = 0
    for _ in range(count):
        length = blob[table + off]
        body = blob[table + off + 2:table + off + 2 + length]
        if len(body) != length:
            raise ValueError("the table at 0x%X runs out at offset 0x%X" % (table, off))
        rules.append((off, length, decrypt(body).decode("utf-8", "replace")))
        off += 2 + length + 1
    return rules


def parse_record(text):
    """A named record -> (name, [(type, data), ...])."""
    fields = text.split("|")
    name = fields[0].split("=", 1)[1]
    types, data = [], []
    for field in fields[1:]:
        key, value = field.split("=", 1)
        if key.startswith("type_"):
            types.append(value)
        elif key.startswith("data_"):
            data.append(value)
    if len(types) != len(data):
        raise ValueError("a record has %d type(s) and %d data field(s): %s"
                         % (len(types), len(data), text))
    return name, list(zip(types, data))


def rules_table(blob):
    lines = [RULES_HEADER]
    for _name, _nid, marker, _mid, table, count, _kind in BRANDS:
        for index, (off, length, text) in enumerate(walk(blob, table, count)):
            lines.append("%s\t%d\t0x%X\t0x%X\t%d\t%s"
                         % (marker, index, table, off, length, text))
    return "\n".join(lines) + "\n"


def names_table(blob):
    lines = [NAMES_HEADER]
    for name, nid, marker, mid, table, count, kind in BRANDS:
        got = len(walk(blob, table, count))
        if got != count:
            raise ValueError("the table at 0x%X holds %d rule(s), not %d"
                             % (table, got, count))
        lines.append("%s\t%d\t%s\t%d\t0x%X\t%d\t%s"
                     % (name, nid, marker, mid, table, count, kind))
    return "\n".join(lines) + "\n"


def records_table(blob):
    named = [brand for brand in BRANDS if brand[6] == "named"]
    lines = [RECORDS_HEADER]
    for index, (_off, _length, text) in enumerate(walk(blob, named[0][4], named[0][5])):
        name, checks = parse_record(text)
        row = [str(index), name, str(len(checks))]
        for kind, value in checks:
            row.append(kind)
            row.append(value)
        row = row + [""] * (13 - len(row))
        lines.append("\t".join(row[:13]))
    return "\n".join(lines) + "\n"


def cheat_table(blob):
    lines = [CHEAT_HEADER]
    for name, table, count in CHEAT_SETS:
        for index, (off, length, text) in enumerate(walk(blob, table, count)):
            lines.append("%s\tcheat\t%d\t0x%X\t0x%X\t%d\t%s"
                         % (name, index, table, off, length, text))
    return "\n".join(lines) + "\n"

def repo_root():
    here = os.path.dirname(os.path.abspath(__file__))
    return os.path.abspath(os.path.join(here, "..", ".."))


def find_blob(explicit):
    if explicit:
        return explicit
    root = repo_root()
    for candidate in ("out/ace/libanogs.so", "out/codm/lib/libanogs.so"):
        path = os.path.join(root, candidate)
        if os.path.exists(path):
            return path
    return None


def diff_lines(want, got):
    """The first line that differs, and how many lines differ."""
    want_lines = want.splitlines()
    got_lines = got.splitlines()
    first = None
    count = 0
    for index in range(max(len(want_lines), len(got_lines))):
        a = want_lines[index] if index < len(want_lines) else "<no such line>"
        b = got_lines[index] if index < len(got_lines) else "<no such line>"
        if a != b:
            count += 1
            if first is None:
                first = (index + 1, a, b)
    return first, count


def main():
    parser = argparse.ArgumentParser(
        description="ACE's rule sets, read out of libanogs.so.")
    parser.add_argument("--blob", help="the libanogs.so to read (default: out/ace/libanogs.so)")
    parser.add_argument("--data", help="the data directory (default: docs/codm/data)")
    parser.add_argument("--check", action="store_true",
                        help="regenerate every table and compare it with the committed file")
    parser.add_argument("--write", action="store_true", help="write the tables out")
    args = parser.parse_args()

    blob_path = find_blob(args.blob)
    if blob_path is None:
        sys.stderr.write("no libanogs.so: pass --blob, or put one at out/ace/libanogs.so\n")
        return 2
    with open(blob_path, "rb") as handle:
        blob = handle.read()

    data_dir = args.data or os.path.join(repo_root(), "docs", "codm", "data")
    tables = [
        ("ace-emulator-rules.tsv", rules_table(blob)),
        ("ace-emulator-names.tsv", names_table(blob)),
        ("ace-emulator-records.tsv", records_table(blob)),
        ("ace-cheat-rules.tsv", cheat_table(blob)),
    ]

    if args.write:
        for name, content in tables:
            path = os.path.join(data_dir, name)
            with open(path, "w") as handle:
                handle.write(content)
            print("wrote %s (%d bytes)" % (path, len(content)))
        return 0

    if args.check:
        drift = 0
        for name, content in tables:
            path = os.path.join(data_dir, name)
            if not os.path.exists(path):
                print("MISSING %s" % path)
                drift += 1
                continue
            with open(path) as handle:
                have = handle.read()
            if have == content:
                print("ok      %s" % name)
                continue
            first, count = diff_lines(content, have)
            print("DIFFER  %s: %d line(s) differ, the first is line %d"
                  % (name, count, first[0]))
            print("        want: %s" % first[1][:160])
            print("        have: %s" % first[2][:160])
            drift += 1
        if drift:
            print("%d table(s) do not match the binary" % drift)
            return 1
        print("every table matches the binary")
        return 0

    print("%s (%d bytes)" % (blob_path, len(blob)))
    print("")
    print("%-14s %-22s %-9s %6s  %s"
          % ("brand name", "flag key", "table", "rules", "kind"))
    for name, _nid, marker, _mid, table, count, kind in BRANDS:
        print("%-14s %-22s 0x%06X %6d  %s" % (name, marker, table, count, kind))
    return 0


if __name__ == "__main__":
    sys.exit(main())
