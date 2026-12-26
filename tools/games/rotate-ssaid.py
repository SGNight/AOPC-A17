#!/usr/bin/env python3
"""Give the device a new ANDROID_ID for every app, the way a factory reset does.

Why: the id a game reports to its server is md5(its ANDROID_ID).  Measured on
the port: the game reported DeviceId b2a6a1b1ca2e664ff78f249e06a86097, and
md5("3464b00cb83c3188") -- the SSAID the framework had stored for the game --
is exactly that string.  The SSAID survives `pm clear`: a wiped install is the
SAME device to the server, and the server has already seen this one.

WHAT THE PER-APP ID ACTUALLY IS
-------------------------------
An earlier version of this file said the per-app id is derived from the
device's master id (settings_secure's android_id), the package name and the
signing key.  That is wrong, and the source says so
(frameworks/base/packages/SettingsProvider/src/com/android/providers/settings/
SettingsProvider.java, `SettingsRegistry.generateSsaidLocked`):

    ssaid = HMAC-SHA256(userKey, the app's signing certificate)[0:8 bytes]

The userKey is a random 32-byte key, generated once per user and stored in the
SSAOID table under the name "userkey" -- and the package name is not in it at
all.  So:

  * changing the master id does NOT change any app's ANDROID_ID (measured: the
    master was rotated and the probe kept reading the same id);
  * changing the `userkey` changes EVERY app's id at once, because every id is
    that key's HMAC;
  * the per-app entries are stored in the table and are only recomputed when
    they are MISSING, so a new userkey alone is not enough -- the table has to
    go, and the framework builds a new key and a new entry for each app.

WHERE THE MAP LIVES, AND WHY A BOOT IS NEEDED
---------------------------------------------
The table is read ONCE, at the start of the boot: the settings provider is
hosted by system_server on this tree, not by a provider app of its own
(measured: `dumpsys activity providers` says

    ContentProviderRecord{... com.android.providers.settings/.SettingsProvider}
      package=com.android.providers.settings process=system
      proc=ProcessRecord{... 1326:system/1000}

), so the per-app ids live in system_server's memory for the life of the boot.
Killing a process does not drop them, and editing the file on disk does not
change what an app reads (measured: the table was moved aside and the probe
kept reading the same id -- the id only changed at the next boot).

So the rotation is: move the table aside (and the fallback copy with it, so a
corrupted table cannot resurrect the old key), and reboot the port.  At the
boot the framework finds no table, builds a new userkey, and every app gets a
new ANDROID_ID the next time it asks.

usage:
  rotate-ssaid.py --serial <adb> [--package <pkg>] [--user N] [--reboot]
"""

import argparse
import os
import re
import subprocess
import sys
import time

# The userkey is a 64-character hex string (32 bytes) in the string pool, and
# the pool marks a value with a leading '@'.
USERKEY = re.compile(rb"@([0-9A-Fa-f]{64})")

# A per-app id is 16 hex characters (8 bytes of the HMAC).
HEX16 = re.compile(rb"(?<![0-9a-fA-F])[0-9a-f]{16}(?![0-9a-fA-F])")


def adb(serial, *args, **kw):
    """Run adb and take its output as BYTES.

    The ssaid store is a binary XML (ABX), so a text decode of it fails on
    the first byte that is not UTF-8.
    """
    return subprocess.run(["adb", "-s", serial] + list(args),
                          capture_output=True, **kw)


def text(data):
    return data.decode("utf-8", "replace")


def sh(serial, cmd):
    """Run a command as root on the device."""
    return adb(serial, "shell", "su 0 sh -c " + subprocess.list2cmdline([cmd]))


def table_path(user):
    """Where the framework keeps the user's SSAID table."""
    return "/data/system/users/%d/settings_ssaid.xml" % user


def read_table(serial, user):
    """The user's SSAID table, as bytes (empty when it is not there)."""
    got = sh(serial, "cat " + table_path(user))
    return got.stdout or b""


def user_key(data):
    """The userkey the table holds, or None.

    It is in the string pool twice -- the entry's value and its defaultValue --
    and the two are the same string.
    """
    keys = {m.group(1) for m in USERKEY.finditer(data)}
    if len(keys) != 1:
        return None
    return keys.pop().decode()


def ssaid_value(data, package):
    """The SSAID the file holds for one package, or None.

    The entry's own value sits right before the package name in the file and
    its defaultValue right after it, and the two are the same string.
    """
    pkg = package.encode()
    at = data.find(pkg)
    if at < 0:
        return None
    before = None
    for m in HEX16.finditer(data, 0, at):
        before = m
    after = HEX16.search(data, at + len(pkg))
    if before is None or after is None:
        return None
    if before.group(0) != after.group(0):
        return None
    return before.group(0)


def rotate(serial, package, user):
    """Take the user's SSAID table away, so the next boot builds a new one.

    The table is MOVED, not deleted: the old one is the evidence of what the
    ids were, and it is the port's own file.
    """
    path = table_path(user)
    before = read_table(serial, user)
    old_key = user_key(before)
    old_id = ssaid_value(before, package) if package else None

    stamp = time.strftime("%Y%m%d-%H%M%S")
    moved = []
    for src in (path, path + ".fallback"):
        backup = "%s.bak-%s" % (src, stamp)
        if sh(serial, "mv %s %s" % (src, backup)).returncode == 0:
            moved.append(backup)

    # The master id as well: that is the id a caller with no package of its own
    # sees, and a factory reset rotates it too.  It is NOT what the game
    # reports -- the per-app id is the HMAC of the userkey -- so this is the
    # small half of the rotation.
    master = os.urandom(8).hex()
    sh(serial, "settings put secure android_id " + master)

    return {
        "moved": moved,
        "old_key": old_key,
        "old_id": old_id.decode() if old_id else None,
        "master": master,
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--serial", required=True)
    ap.add_argument("--package", default=None)
    ap.add_argument("--user", type=int, default=None)
    ap.add_argument("--reboot", action="store_true",
                    help="reboot the port, so the new ids are in force")
    args = ap.parse_args()

    users = [args.user] if args.user is not None else []
    if not users:
        out = text(adb(args.serial, "shell", "pm list users").stdout)
        users = [int(m.group(1)) for m in re.finditer(r"UserInfo\{(\d+):", out)]
        if not users:
            users = [0]

    for u in users:
        got = rotate(args.serial, args.package, u)
        if not got["moved"]:
            print("user %d: the table could not be moved aside; nothing changed"
                  % u, file=sys.stderr)
            continue
        for backup in got["moved"]:
            print("user %d: the old table is now %s" % (u, backup))
        print("user %d: the userkey was %s" % (u, got["old_key"] or "(none)"))
        if got["old_id"]:
            print("user %d: %s had the id %s, and it gets a new one after the "
                  "boot" % (u, args.package, got["old_id"]))
        print("user %d: the master id is now %s" % (u, got["master"]))
        print("user %d: the ids are in system_server's memory, so the new ones "
              "are in force at the NEXT BOOT" % u)

    if args.reboot:
        print("rebooting the port")
        adb(args.serial, "reboot")


if __name__ == "__main__":
    main()
