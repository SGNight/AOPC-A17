#!/usr/bin/env python3
"""ace-crashes.py -- read the port's tombstones and say what killed each game.

WHAT THIS IS

A game that dies on this port leaves a tombstone in /data/tombstones/, and the
tombstone says WHO decided to die: the backtrace's first frame is the library
that did it.  That is the question this script answers, per game:

  * which signal, and which fault address;
  * the first frames of the backtrace, so the deciding library is named;
  * whether the crash is the GAME's own decision, the TRANSLATOR's
    (libhoudini.so), or the PORT's own module (the zygisk .so) -- three very
    different owners, and the difference is the whole diagnosis.

THE FOUR OWNERS, AND WHAT EACH ONE MEANS

  the GAME             the game decided to die, or died of its own bug.  A
                       fault address like 0xdead1007 is a MARKER: the game
                       wrote to a magic address on purpose (page 69).  The
                       frames show libhoudini.so, because that is where the
                       GUEST's code lives -- the translator's JIT region --
                       so the frame does NOT make it the translator's crash.

  the TRANSLATOR      a fault inside the translator's own code, with no
  (libhoudini.so)     marker address: its own arithmetic (the Fortnite
                       SIGFPE, a divide by zero), not the game's decision.

  the PORT's module   the port's own instrument crashed inside the game.
  (aopc-spoof)        That is a bug in the spoof module and it is the port's
                       own fault, whatever the game was doing.

  the PLATFORM        libc, libart and the rest: the process died in the
                       framework, usually because something above it threw.

ONE GAME HAS MORE THAN ONE WALL

The signatures are counted, not merged: a game with three distinct
signatures has three walls, and the count of each says which one it hits
most often.  A single "the crash" line for such a game is a lie.

USAGE

    ace-crashes.py --serial 192.168.31.182:33445
    ace-crashes.py --serial <addr> --pkg com.epicgames.fortnite
    ace-crashes.py --serial <addr> --all       # every package, not just games
    ace-crashes.py --serial <addr> --tsv out.tsv

The tombstones are read over adb and parsed here, so no file is left on the
device and nothing has to be mounted: the port's /data is NEVER mounted on
the build host while the port runs (see AGENTS.md).

The port's address is not a constant -- it moves with the network -- so
--serial is required rather than guessed.

SPDX-License-Identifier: Apache-2.0
"""
import argparse
import collections
import os
import re
import subprocess
import sys

CMDLINE_RE = re.compile(r"^Cmdline:\s*(\S+)", re.M)
SIGNAL_RE = re.compile(
    r"^signal (\d+) \((\w+)\), code ([^,]+), fault addr (\S+)", re.M)
FRAME_RE = re.compile(r"^\s*#(\d\d) pc ([0-9a-f]+)\s+(\S+)")
CAUSE_RE = re.compile(r"^Cause:\s*(.+)$", re.M)
TS_RE = re.compile(r"^Timestamp: (\S+ \S+)", re.M)

# The packages the port runs games for.  The order is the order the games
# were armed in, so the table reads in the order a reader expects.
GAMES = [
    "com.activision.callofduty.shooter",
    "com.dts.freefiremax",
    "com.supercell.brawlstars",
    "com.rovio.baba",
    "com.epicgames.fortnite",
]


def adb(serial, *args):
    return subprocess.run(["adb", "-s", serial] + list(args),
                          capture_output=True, text=True)


def list_tombstones(serial):
    """The tombstone names on the device."""
    out = adb(serial, "shell", "ls -1 /data/tombstones/ 2>/dev/null")
    names = []
    for line in out.stdout.splitlines():
        line = line.strip()
        # The .pb files are the protobuf twin of the text ones; the text one
        # is the readable one, and it is parsed here.
        if line.startswith("tombstone_") and not line.endswith(".pb"):
            names.append(line)
    return names


def read_tombstone(serial, name):
    out = adb(serial, "shell", "cat /data/tombstones/%s 2>/dev/null" % name)
    return out.stdout


def parse(text):
    """What a tombstone says.  A dict, or None if it is not one."""
    if not text.strip():
        return None
    cmd = CMDLINE_RE.search(text)
    sig = SIGNAL_RE.search(text)
    ts = TS_RE.search(text)
    cause = CAUSE_RE.search(text)

    # ONLY THE CRASHING THREAD'S BACKTRACE.
    #
    # A tombstone holds one backtrace per thread, and they all look alike:
    # every one of them starts with "#00 pc".  Taking every frame in the
    # file therefore mixes the thread that died with a dozen threads that
    # were merely alive, and the first frame -- the one that says who
    # decided to die -- is then the wrong one.  The crashing thread's
    # backtrace is the FIRST one, and it ends where the frame list ends.
    frames = []
    lines = text.splitlines()
    for i, line in enumerate(lines):
        if line.strip() != "backtrace:":
            continue
        for follow in lines[i + 1:]:
            stripped = follow.strip()
            # The NOTE block (the unreadable-libraries warning) sits between
            # the header and the frames, and it is not the end of the list.
            if stripped.startswith("NOTE"):
                continue
            m = FRAME_RE.match(follow)
            if not m:
                break
            frames.append((m.group(1), m.group(2), m.group(3)))
        break

    return {
        "cmdline": cmd.group(1) if cmd else "?",
        "signal": sig.group(2) if sig else "?",
        "code": sig.group(3) if sig else "?",
        "fault": sig.group(4) if sig else "?",
        "cause": cause.group(1) if cause else "",
        "timestamp": ts.group(1) if ts else "?",
        "frames": frames,
    }


def marker(fault):
    """A magic fault address is a MARKER, not a wild pointer.

    0xdead1007 and 0xdead241f are 32-bit markers: the top 16 bits are DEAD
    and the low 16 carry the reason.  The ADDRESS is the translator's own
    encoding, not a store by the game: the translator logs 'dead: 0x<low16>'
    for the guest and raises the guest's SIGSEGV at 0xdead0000|<low16>.  So
    the low half is the code the guest's own protector died with (page 69),
    and the same code comes out of two different games and two different
    builds -- it is a protector code, not a per-library address.
    """
    try:
        value = int(fault, 16)
    except (TypeError, ValueError):
        return None
    # 0xdead1007 and 0xdead241f are 32-bit markers: the top 16 bits are
    # DEAD and the low 16 carry the reason.
    if (value & 0xFFFFFFFF) >> 16 == 0xDEAD:
        return "0x%x is a MARKER -- the game wrote it on purpose" % value
    return None


def owner(frames, fault):
    """Who decided to die.

    The marker wins over the frames: a 0xdead... address is the TRANSLATOR's
    encoding of the guest's own death, even though the guest's code lives
    in the translator's JIT region, and the frames alone would say
    "libhoudini".
    """
    note = marker(fault)
    if note:
        return ("the GAME's own protector (the translator's marker: the guest"
                " died with the code in the low half)")
    if not frames:
        return "unknown (no frames in the backtrace)"
    for _, _, lib in frames:
        if not lib:
            continue
        if lib == "[stack]":
            return ("the crash is in a STACK page (see the Cause) -- the "
                    "port's own hook is the usual reason")
        if "aopc-spoof" in lib or "zygisk" in lib:
            return "the PORT's module (aopc-spoof) -- the port's own bug"
        if "libhoudini" in lib:
            return "the TRANSLATOR (libhoudini.so) -- not the game"
        if lib.startswith("/data/app") or lib.startswith("/storage"):
            return "the GAME's own library"
        if "libc.so" in lib or "libart" in lib:
            continue
        if lib.startswith("/system"):
            return "the platform (%s)" % os.path.basename(lib)
    return "unknown"


def signature_of(entry):
    """The (signal, fault, first frame) tuple that makes a wall a wall."""
    first = entry["frames"][0][2] if entry["frames"] else "?"
    return (entry["signal"], entry["fault"], first)


def main():
    ap = argparse.ArgumentParser(
        description="read the port's tombstones and say what killed each game")
    ap.add_argument("--serial", required=True, help="the port's adb address")
    ap.add_argument("--pkg", action="append",
                    help="only this package (may be given more than once)")
    ap.add_argument("--all", action="store_true",
                    help="every package in the tombstones, not just the games")
    ap.add_argument("--tsv", help="write the table here as well")
    args = ap.parse_args()

    wanted = args.pkg or ([] if args.all else GAMES)

    names = list_tombstones(args.serial)
    if not names:
        print("no tombstones on %s" % args.serial)
        return 1

    def stamp_of(name):
        out = adb(args.serial, "shell",
                  "stat -c %%Y /data/tombstones/%s 2>/dev/null" % name)
        return out.stdout.strip()

    entries = []
    for name in names:
        info = parse(read_tombstone(args.serial, name))
        if info:
            info["name"] = name
            info["mtime"] = stamp_of(name)
            entries.append(info)

    # Newest first: the tombstone that says what happened last.
    entries.sort(key=lambda e: e["mtime"], reverse=True)

    rows = []
    for pkg in wanted:
        mine = [e for e in entries if e["cmdline"] == pkg]
        if not mine:
            print("%-38s no tombstone" % pkg)
            rows.append((pkg, "0", "-", "-", "-", "-", "-"))
            print()
            continue

        # The signature: the same signal, the same fault address and the same
        # deciding frame across the runs is ONE wall.  A different signature
        # is another wall, and the count of each says which one it hits most.
        sigs = collections.Counter(signature_of(e) for e in mine)
        (sig, fault, first), count = sigs.most_common(1)[0]
        dom = next(e for e in mine if signature_of(e) == (sig, fault, first))

        print("%-38s %d tombstone(s), %d distinct signature(s)"
              % (pkg, len(mine), len(sigs)))
        print("    the wall it hits most: %s, fault %s  (%d of %d)"
              % (sig, fault, count, len(mine)))
        print("    decided by: %s" % owner(dom["frames"], fault))
        note = marker(fault)
        if note:
            print("    %s" % note)
        if dom["cause"]:
            print("    cause: %s" % dom["cause"])
        print("    the frames of that one:")
        for f in dom["frames"][:5]:
            print("        #%s pc %s  %s" % f)
        if len(sigs) > 1:
            print("    -- and the other walls:")
            for key, c in sigs.most_common()[1:]:
                other = next(e for e in mine if signature_of(e) == key)
                print("       %2d x  signal %-8s fault %-22s %s"
                      % (c, key[0], key[1], key[2]))
                print("              decided by: %s" % owner(other["frames"], key[1]))
        if mine[0]["cause"]:
            print("    the newest one's cause: %s" % mine[0]["cause"])
        print("    newest tombstone: %s (%s)" % (mine[0]["name"], mine[0]["timestamp"]))
        print("    newest's owner:   %s" % owner(mine[0]["frames"], mine[0]["fault"]))
        rows.append((pkg, str(len(mine)), sig, fault, first,
                     owner(dom["frames"], fault), str(count)))
        print()

    if args.tsv:
        with open(args.tsv, "w") as fh:
            fh.write("package\ttombstones\tsignal\tfault_addr\tdeciding_frame\tdecided_by\tn\n")
            for row in rows:
                fh.write("\t".join(row) + "\n")
        print("wrote %s" % args.tsv)

    print()
    print("== the summary")
    print("%-38s %-7s %-9s %-22s %s" % ("package", "tombs", "signal", "fault", "decided by"))
    for row in rows:
        print("%-38s %-7s %-9s %-22s %s" % (row[0], row[1], row[2], row[3], row[5]))
    return 0


if __name__ == "__main__":
    sys.exit(main())
