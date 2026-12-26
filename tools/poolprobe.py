#!/usr/bin/env python3
"""Read houdini's pool globals and print the deadlock signature.

docs/libhoudini/06-pool-b-deadlock.md says the freeze signature is
poolBmap (vaddr 0x87AF50) == 0, NOT cnt == 0, and that the spin is
sub_321B50 -> raw sched_yield inside a while(1).

Output is machine readable KEY=VALUE so tools/game-restart-matrix.sh can
parse it without guessing.  Exit status:

    0  every field was read
    2  the probe failed (no mapping, short read, dead process)

    python3 tools/poolprobe.py <pid> [elf]
"""
import os
import subprocess
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from houdini_addr import HoudiniImage

SERIAL = os.environ.get('ADB_SERIAL', '192.168.0.3:33445')
ELF = sys.argv[2] if len(sys.argv) > 2 else '/run/media/lenovo/Dev/libhoudini/lib64/libhoudini.so'

FIELDS = [
    ('inited', 0x87AED4),
    ('poolAcnt', 0x87AED8),
    ('poolBcnt', 0x87AEDC),
    ('ring', 0x87AF18),
    ('ringRd', 0x87AF20),
    ('ringWr', 0x87AF24),
    ('ringCap', 0x87AF2C),
    ('pend', 0x87AF30),
    ('poolBtab', 0x87AF48),
    ('poolBmap', 0x87AF50),
    ('poolBmsk', 0x87AF54),
    ('poolAtab', 0x87AF60),
    ('poolAmap', 0x87AF68),
    ('poolAmsk', 0x87AF6C),
    ('poolAcnt2', 0x87AF70),
]
# global translation-mode counter: zygote 1, app >= 2 once the ring runs
MODECNT = 0x67466C
BLOCK = 0x87AED4
SPAN = 0xA0


def sh(cmd):
    return subprocess.run(['adb', '-s', SERIAL, 'shell', cmd],
                          capture_output=True).stdout.decode(errors='replace')


def die(msg):
    print(f'PROBE_ERROR={msg}', file=sys.stderr)
    sys.exit(2)


def main():
    if len(sys.argv) < 2:
        die('usage: poolprobe.py <pid> [elf]')
    pid = sys.argv[1]

    try:
        img = HoudiniImage.from_device(int(pid), ELF)
        base = img.addr(BLOCK)
    except Exception as e:
        die(f'address resolution failed: {e}')

    # binary-safe read: `adb shell` + od mangles the bytes (and truncates on
    # NUL), so go through `adb exec-out` and unpack here.
    raw = img.read(BLOCK, SPAN)
    if len(raw) < SPAN:
        die(f'short read of the pool block ({len(raw)}/{SPAN} bytes)')

    words = [int.from_bytes(raw[i:i + 4], 'little')
             for i in range(0, len(raw) - 3, 4)]

    def word(vaddr):
        i = (vaddr - BLOCK) // 4
        if i >= len(words):
            return None
        return words[i]

    # instantaneous CPU of the whole process over 1s
    a = sh(f'cat /proc/{pid}/stat').split()
    if len(a) < 15:
        die('cannot read /proc/<pid>/stat')
    a = int(a[13]) + int(a[14])
    subprocess.run(['sleep', '1'])
    b = sh(f'cat /proc/{pid}/stat').split()
    if len(b) < 15:
        die('process vanished while measuring CPU')
    b = int(b[13]) + int(b[14])
    cpu = b - a

    print(f'pid={pid}')
    print(f'runtime_base=0x{base:x}')
    for name, va in FIELDS:
        print(f'{name}=0x{word(va):x}')
    try:
        print(f'modecnt=0x{img.u32(MODECNT):x}')
    except Exception as e:
        die(f'cannot read the mode counter: {e}')
    print(f'cpu_jiffies_per_sec={cpu}')
    print(f'deadlock_signature={"1" if word(0x87AF50) == 0 else "0"}')
    return 0


if __name__ == '__main__':
    sys.exit(main())
