#!/usr/bin/env python3
"""codm-log.py -- read Call of Duty Mobile's OWN log, and ACE's, and say what they say.

WHAT THIS IS

The anti-cheat's verdict is not on the logcat path.  It is in the game's own
log file, in the app's external cache directory, and the file is **XORed with
0x73** -- one byte, applied to every byte, so a text file that reads as noise
on the device.  This script decodes it and prints the lines that matter.

There are THREE logs, and they answer different questions:

  the game's own log   /storage/emulated/0/Android/data/<pkg>/cache/Cache/Log/
                       codm_<date>.log -- XOR 0x73.  "EmulatorType is
                       UnknownX86" is in here, and so is the
                       "QuitApplication reason:kUnknown" that follows it.
                       This is the VERDICT.

  ACE's own log        .../files/log.log -- **plaintext**, no XOR.  Written
                       only when .../files/enable.log exists, and the base
                       directory is one of three (page 53).  It is the
                       anti-cheat's own trace: the ioctls, the scans, the
                       devices it looked at.

  ACE's network trace  .../files/anti_log.log -- **plaintext**.  The
                       "send_cs:<n>:<hash>:<ts>|<channel>|<hex>" lines: what
                       the anti-cheat told the server.

The two ACE logs are switched on by the GAME, not by ACE: the flag file's
first byte is read into the module table, so the game decides whether its
own log is written at all.

USAGE

    codm-log.py --serial 192.168.31.182:33445            # the verdict
    codm-log.py --serial <addr> --pkg com.dts.freefiremax # another game
    codm-log.py --serial <addr> --ace                      # ACE's own logs
    codm-log.py --file /tmp/codm.log                        # a file already pulled
    codm-log.py --serial <addr> --grep 'EmulatorType'       # only the matching lines

The verdict is printed on its own last line, in a form a script can read:

    VERDICT=UnknownX86
    VERDICT=clean
    VERDICT=nolog

"Nothing" is NOT the same as "clean": a log that is not there at all means
the game never wrote one, which is a different fact from a log with no
verdict in it, and the two are reported differently.

The device's address is not a constant -- it moves with the network -- so
--serial is required rather than guessed.  tools/port-device.sh resolves it
when the port is the target.

SPDX-License-Identifier: Apache-2.0
"""
import argparse
import os
import re
import subprocess
import sys

PKG_DEFAULT = "com.activision.callofduty.shooter"
GAMELOG_DIR = "/storage/emulated/0/Android/data/%s/cache/Cache/Log"
ACE_DIR = "/storage/emulated/0/Android/data/%s/files"

# The XOR key of the game's own log.  One byte, applied to every byte.
LOG_XOR = 0x73

# The line that carries the verdict.
VERDICT_RE = re.compile(r"EmulatorType is (\S+)")


def pull(serial, remote_glob):
    """The bytes of the files matching a glob on the device, or b""."""
    # cat with a glob: the shell on the device expands it, and a glob that
    # matches nothing is passed through as itself -- which is why the answer
    # is checked for being the literal pattern as well.
    out = subprocess.run(
        ["adb", "-s", serial, "shell", "cat %s 2>/dev/null" % remote_glob],
        capture_output=True)
    data = out.stdout
    if not data or remote_glob.encode() in data:
        return b""
    return data


def decode(data, xor=LOG_XOR):
    """The log's own bytes, decoded."""
    if not data:
        return ""
    return bytes(b ^ xor for b in data).decode("utf8", "replace")


def gamelog_files(serial, pkg):
    """The game's own log files on the device, NEWEST first.

    The file name carries the run's own timestamp (codm_2026_12_14_06_47_09.log),
    and a warm run writes a NEW file -- so the newest file is the CURRENT
    run's log.  Reading the wrong one is not a cosmetic mistake: the verdict
    is read out of this file, and the FIRST file on the device carries the
    FIRST run's verdict.  Measured on the port, 2026-12-14: the tool answered
    "VERDICT=UnknownX86" for a run whose own log had no verdict line at all,
    because the run before it (05:23) had one.
    """
    d = GAMELOG_DIR % pkg
    out = subprocess.run(
        ["adb", "-s", serial, "shell",
         "stat -c '%%Y %%n' %s/codm_*.log 2>/dev/null" % d],
        capture_output=True)
    entries = []
    for line in out.stdout.decode("utf8", "replace").splitlines():
        line = line.strip()
        mtime, _, name = line.partition(" ")
        if not name:
            continue
        try:
            entries.append((int(mtime), name.strip()))
        except ValueError:
            continue
    if not entries:
        # No stat(1) on the device: fall back to ls -t, which lists newest first.
        out = subprocess.run(
            ["adb", "-s", serial, "shell", "ls -t %s/codm_*.log 2>/dev/null" % d],
            capture_output=True)
        for line in out.stdout.decode("utf8", "replace").splitlines():
            line = line.strip()
            if line.endswith(".log"):
                entries.append((0, line))
    entries.sort(key=lambda e: e[0], reverse=True)
    return [name for _, name in entries]


def read_gamelog(serial, pkg, newest=True):
    """The game's own log, decoded.  (text, present, which files)

    By default only the NEWEST file is read -- the current run's own log.
    With newest=False every file is read and concatenated, which is the
    history and not a verdict: the answer then belongs to the OLDEST run.
    """
    names = gamelog_files(serial, pkg)
    if not names:
        return "", False, []
    if newest:
        names = names[:1]
    raw = b""
    for name in names:
        # The name from gamelog_files() is the FULL path on the device.
        raw += pull(serial, name)
    if not raw:
        return "", False, names
    return decode(raw), True, names


def read_ace_logs(serial, pkg):
    """ACE's own two logs, as plaintext.  (dict of name -> text)"""
    out = {}
    for name in ("log.log", "anti_log.log"):
        raw = pull(serial, "%s/%s" % (ACE_DIR % pkg, name))
        out[name] = raw.decode("utf8", "replace") if raw else ""
    return out


def the_verdict(text):
    """The emulator name the game decided on, or None."""
    for line in text.splitlines():
        m = VERDICT_RE.search(line)
        if m:
            return m.group(1)
    return None


def main():
    ap = argparse.ArgumentParser(
        description="read CODM's own log and ACE's, and print the verdict")
    ap.add_argument("--serial", help="the port's adb address")
    ap.add_argument("--pkg", default=PKG_DEFAULT, help="the game's package")
    ap.add_argument("--file", help="a log file already on this host")
    ap.add_argument("--ace", action="store_true",
                    help="also print ACE's own logs (log.log, anti_log.log)")
    ap.add_argument("--grep", help="print only the lines that match this")
    ap.add_argument("--max", type=int, default=40,
                    help="how many matching lines to print (default 40)")
    ap.add_argument("--all-logs", action="store_true",
                    help="read EVERY log file on the device, not just the newest "
                         "(the answer then belongs to the OLDEST run)")
    args = ap.parse_args()

    text = ""
    present = False
    which = []
    if args.file:
        with open(args.file, "rb") as fh:
            raw = fh.read()
        # A file pulled off the device is still XORed; a file the user decoded
        # already is not.  The verdict line itself decides which it is.
        text = decode(raw)
        if VERDICT_RE.search(text) is None:
            text = raw.decode("utf8", "replace")
        present = True
        which = [args.file]
    elif args.serial:
        text, present, which = read_gamelog(args.serial, args.pkg,
                                            newest=not args.all_logs)
    else:
        ap.error("one of --serial or --file is required")

    if not present:
        print("NO LOG: %s wrote no log of its own." % args.pkg)
        print("         (the game never got that far -- or its external cache")
        print("          directory was cleared, which is what pm clear does)")
        print()
        print("VERDICT=nolog")
        return 1

    verdict = the_verdict(text)

    if args.grep:
        pat = re.compile(args.grep, re.I)
        hits = [l for l in text.splitlines() if pat.search(l)]
        for line in hits[:args.max]:
            print(line.rstrip())
        print()
        print("(%d line(s) matched%s)" % (len(hits), ", shown %d" % args.max
                                          if len(hits) > args.max else ""))
        print()
        print("VERDICT=%s" % (the_verdict(text) or "clean"))
        return 0

    print("== the game's own log (%s)" % args.pkg)
    print("   %d lines, decoded (XOR 0x%02x)" % (len(text.splitlines()), LOG_XOR))
    if which:
        # Say WHICH file: the verdict belongs to one run, and on a device
        # that has run the game before there is more than one.
        print("   read: %s" % ", ".join(os.path.basename(w) for w in which))
        if not args.all_logs and args.serial and len(gamelog_files(args.serial, args.pkg)) > 1:
            print("   (the newest of %d log files on the device -- the others are "
                  "older runs)"
                  % len(gamelog_files(args.serial, args.pkg)))
    print()

    if verdict:
        print("   THE VERDICT: EmulatorType is %s" % verdict)
        print()

    # The lines around the verdict, and the exit that follows it.  These are
    # what an agent reads first: the verdict, the reason, and the service
    # that was shut down because of it.
    lines = text.splitlines()
    for i, line in enumerate(lines):
        low = line.lower()
        if ("emulatortype" in low or "quitapplication" in low
                or "shutdown for service emulatormanager" in low):
            print("   %s" % line.rstrip()[:200])
        if "device info" in low:
            for extra in lines[i + 1:i + 8]:
                print("      %s" % extra.strip()[:120])

    if args.ace and args.serial:
        logs = read_ace_logs(args.serial, args.pkg)
        print()
        print("== ACE's own logs")
        for name, body in logs.items():
            if not body:
                print("   %-14s (not written -- the game did not switch it on)" % name)
                continue
            n = len(body.splitlines())
            print("   %-14s %d lines, plaintext" % (name, n))
            for line in body.splitlines()[-args.max:]:
                print("      %s" % line.rstrip()[:200])

    print()
    if verdict:
        print("VERDICT=%s" % verdict)
    else:
        print("VERDICT=clean")
        print("(no 'EmulatorType is' line: the game reached the log and did not")
        print(" write a verdict.  That is NOT the same as 'it decided it is a")
        print(" real device' -- the verdict is intermittent, page 43.)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
