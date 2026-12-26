#!/usr/bin/env python3
"""ace-config.py -- read the anti-cheat's OWN config tables out of the live
game process, and say what the server's answer says.

WHAT THIS IS
------------
The anti-cheat (ACE, libanogs.so) keeps its server-delivered configuration in
a process-global singleton.  This tool reads that singleton out of the running
game process and prints it, so the answer the server gave THIS device can be
read without decrypting the network traffic.

The singleton is at libanogs.so + 0x550B58 (sub_222B68) and is 176 bytes.
It holds three tables:

  +8   a tree keyed by the CRC-32 of the key NAME (sub_222E7C; the CRC is
       sub_47C400, the standard zlib CRC-32).  The value is ONE byte at
       node+28 -- so it carries a flag, not a number.
  +48  a tree keyed by name.  The value is a 32-bit WORD at node+40
       (sub_22301C).
  +64  a tree keyed by name.  The value is a STRING at node+40 (sub_2232C4).

Every node is: left child +8, right child +16, key +24, value +40.

THE SWITCH READER
-----------------
sub_222DEC(a1, key, default, 1) is how the anti-cheat reads a switch.  It
consults, in order:

  1. the +8 CRC tree, under the CRC-32 of the key name;
  2. the +48 map, under the key "opt_<name>" (the prefix string id 33080);
  3. otherwise the DEFAULT it was handed.

So a switch the server never sent is at its default, and a switch the server
sent in the +48 map only counts if the key carries the "opt_" prefix.

THE FOUR SWITCHES
------------------
  emu_white      13118   sub_28C3C8   default 1
  en_soe         52743   sub_28CA78   default 1
  am_cnt         13194   sub_28BB10   default 1
  x86_module_cnt 13177   sub_28D8B0   default 20   (read from the +64 map)

WHY IT RUNS ON THE DEVICE
-------------------------
The device's shell is 32-bit (toybox ash truncates hex and large decimal
literals), so the address arithmetic is done HERE and only the byte offsets
are handed over.  The reader is a small shell script pushed to the device; it
reads /proc/<pid>/mem with dd, unpacks it with od, and walks the trees.

  ace-config.py --serial 192.168.31.182:33445
  ace-config.py --serial <addr> --switches
  ace-config.py --serial <addr> --watch 60

--watch samples the tables for N seconds and prints every change, which is
how the tables are seen to fill up as the server's answer arrives.
"""
import argparse
import re
import subprocess
import sys
import time
import zlib

PKG = "com.activision.callofduty.shooter"

# The singleton's offset inside libanogs.so, and the three tables' offsets.
GLOBAL_OFF = 0x550B58
TREE_CRC = 8      # keyed by the CRC-32 of the name
TREE_WORD = 48    # keyed by name, the value a word
TREE_STR = 64     # keyed by name, the value a string

# The switch reader's order: the CRC tree, then "opt_<name>" in the +48 map,
# then the default.
SWITCHES = [
    ("emu_white", 13118, 1),
    ("en_soe", 52743, 1),
    ("am_cnt", 13194, 1),
    ("x86_module_cnt", 13177, 20),
]

# The device-side reader.  It is pushed, not run from here: the device's
# shell is 32-bit, and this one only needs offsets.
READER = r"""#!/system/bin/sh
# ace-read.sh -- dump the anti-cheat's config tables out of a live process.
#
#   ace-read.sh <pid> <address of the global, in decimal>
#
# The singleton is 176 bytes.  Every tree node has the left child at +8, the
# right child at +16 and the key at +24; the value is at +40.
PID=$1
GLOBAL=$2
MEM=/proc/$PID/mem

words() {
    dd if=$MEM bs=1 skip=$1 count=$2 2>/dev/null | od -An -v -td8 \
        | awk '{ for (i = 1; i <= NF; i++) printf "%.0f\n", $i }'
}

str() {
    dd if=$MEM bs=1 skip=$1 count=200 2>/dev/null | tr '\000' '\n' | head -1
}

obj=$(words $GLOBAL 8 | head -1)
set -- $(words $obj 176)
echo "OBJ $obj W1=$1 W2=$2 W3=$3 W4=$4 W5=$5 W6=$6 W7=$7 W8=$8 W9=$9"

walk() {
    # walk <label> <root> <mode>
    label=$1
    node=$2
    mode=$3
    [ -n "$node" ] || return 0
    [ "$node" != "0" ] || return 0
    set -- $(words $node 48)
    echo "$label node=$node w4=$4 w6=$6 left=$2 right=$3"
    if [ "$mode" = "str" ]; then
        echo "$label key=[$(str $4)] value=[$(str $6)] node=$node"
    fi
    walk "$label" "$2" "$mode"
    walk "$label" "$3" "$mode"
}

walk HASH "$2" hash
walk TREE "$3" hash
walk MAP48 "$7" str
walk MAP64 "$9" str
echo "MAP_DONE"
"""


def adb(serial, *args):
    return subprocess.run(["adb", "-s", serial] + list(args),
                          capture_output=True, text=True)


def die(msg):
    print("die: %s" % msg, file=sys.stderr)
    sys.exit(1)


def push_reader(serial):
    """Push the device-side reader and return its path."""
    path = "/data/local/tmp/ace-read.sh"
    r = subprocess.run(["adb", "-s", serial, "shell",
                        "cat > %s" % path],
                       input=READER, capture_output=True, text=True)
    if r.returncode != 0:
        die("cannot write the reader on the device: %s" % r.stderr)
    adb(serial, "shell", "chmod 755 %s" % path)
    return path


def game_pid(serial, pkg):
    """The pid of the process that has libanogs.so mapped."""
    out = adb(serial, "shell", "pidof %s" % pkg).stdout.strip()
    for pid in out.split():
        maps = adb(serial, "shell",
                   "grep -m1 libanogs.so /proc/%s/maps" % pid).stdout.strip()
        if maps:
            return pid
    return None


def read_tables(serial, pid, reader):
    """Dump the tables out of the process.  Returns (text, the global)."""
    maps = adb(serial, "shell",
               "grep -m1 libanogs.so /proc/%s/maps" % pid).stdout.strip()
    if not maps:
        return None, None
    base = int(maps.split("-")[0], 16)
    glob = base + GLOBAL_OFF
    # The process is stopped for the read: it is the same process the
    # anti-cheat is writing into.
    r = adb(serial, "shell",
            "kill -STOP %s; %s %s %d; kill -CONT %s"
            % (pid, reader, pid, glob, pid))
    return r.stdout, glob


def parse_tables(text):
    """The dump -> the three tables."""
    crc = {}       # crc -> value byte
    word = {}      # name -> value word
    string = {}    # name -> value string
    for line in text.splitlines():
        m = re.match(r"^HASH node=\d+ w4=(\d+)", line)
        if m:
            w = int(m.group(1))
            # The key DWORD is at node+24 and the value byte at node+28, so
            # they are the two halves of the 64-bit word at node+24.
            crc[w & 0xFFFFFFFF] = (w >> 32) & 0xFF
            continue
        m = re.match(r"^MAP48 key=\[(.*)\] value=\[(.*)\]", line)
        if m:
            word[m.group(1)] = m.group(2)
            continue
        m = re.match(r"^MAP64 key=\[(.*)\] value=\[(.*)\]", line)
        if m:
            string[m.group(1)] = m.group(2)
            continue
    return crc, word, string


def switch_values(crc, word):
    """What the switch reader would return for each of the four switches."""
    out = []
    for name, _id, default in SWITCHES:
        c = zlib.crc32(name.encode()) & 0xFFFFFFFF
        if c in crc:
            out.append((name, c, crc[c], "the +8 CRC tree"))
        elif ("opt_" + name) in word:
            out.append((name, c, word["opt_" + name],
                        'the +48 map ("opt_%s")' % name))
        else:
            out.append((name, c, default, "the default"))
    return out


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--serial", required=True, help="the port's adb address")
    ap.add_argument("--pkg", default=PKG, help="the game's package")
    ap.add_argument("--switches", action="store_true",
                    help="print only what the four switches read as")
    ap.add_argument("--watch", type=int, default=0, metavar="SECONDS",
                    help="sample the tables for N seconds and print every change")
    args = ap.parse_args()

    reader = push_reader(args.serial)
    pid = game_pid(args.serial, args.pkg)
    if not pid:
        die("the game (%s) is not running with libanogs.so mapped" % args.pkg)

    if args.watch:
        last = None
        end = time.time() + args.watch
        while time.time() < end:
            text, _ = read_tables(args.serial, pid, reader)
            if text:
                crc, word, string = parse_tables(text)
                sig = (len(crc), len(word), len(string))
                if sig != last:
                    print("n48=%d n64=%d ncrc=%d  keys=%s"
                          % (len(word), len(string), len(crc),
                             " ".join(sorted(word)[:12])))
                    sys.stdout.flush()
                    last = sig
            time.sleep(2)
        return 0

    text, glob = read_tables(args.serial, pid, reader)
    if not text:
        die("cannot read the process")
    crc, word, string = parse_tables(text)

    if args.switches:
        for name, c, value, where in switch_values(crc, word):
            print("%-16s crc=0x%08x  %-6s  (%s)" % (name, c, value, where))
        return 0

    print("== the anti-cheat's config tables, from pid %s (the global at %d)"
          % (pid, glob))
    print("the +8 CRC tree: %d entries" % len(crc))
    for c, v in sorted(crc.items()):
        print("   crc 0x%08x -> %d" % (c, v))
    print("the +48 map: %d keys" % len(word))
    for k in sorted(word):
        print("   %s = %s" % (k, word[k]))
    print("the +64 map: %d keys" % len(string))
    for k in sorted(string):
        print("   %s = %s" % (k, string[k]))
    print()
    print("== the four switches, as the switch reader would return them")
    for name, c, value, where in switch_values(crc, word):
        print("%-16s crc=0x%08x  %-6s  (%s)" % (name, c, value, where))
    return 0


if __name__ == "__main__":
    sys.exit(main())
