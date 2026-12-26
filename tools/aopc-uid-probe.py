#!/usr/bin/env python3
"""aopc-uid-probe.py -- plan the probe of the kernel's uid resolution.

RETIRED (2026-12-12).  This planned an arrangement of the package manager's
list that the KERNEL's own reader would misread, and patch 0022 took that
reader away: the daemon resolves the uids now and publishes them with the
rule, so the kernel never opens that file.  There is nothing left here to
plan, and tools/check-kernel-fixes.sh does not call this any more.

It is kept because it is the record of the bug: the reader it planned an
arrangement for was taken away by patch 0022, and the patch that fixed the
reader (0023) is not in the series any more -- it fixed code that 0026
deleted.

The kernel reads the package manager's list in 4608 byte chunks
(fs/aopc_path_policy.c) and moves the tail of a line to the front of its
buffer.  The line that is left is NOT terminated, so the parser reads the
uid out of the tail of the read before: the table learns a uid that belongs
to no package, and a uid that belongs to no package arms every process that
carries it.

The bug shows only when the tail's first byte is a digit (the uid parse is
greedy and stops at the first byte that is not one), so the arrangement of
the file matters.  This script works the arrangement out with a simulation
of the kernel's own reader and writes the file to use.

The package to probe with is one that is INSTALLED, that the table does not
name yet and whose uid the table has not learned: the uid table only grows,
so a uid that is already in it cannot show anything.

    aopc-uid-probe.py <packages.list> <app.list> <uids.txt> <probe.list>

It prints

    <the package> <its real uid> <the list's digest> <the probe file's digest>

and the caller hands the file to the port, which checks the digests.

SPDX-License-Identifier: Apache-2.0
"""

import hashlib
import sys

BUF = 4608                 # AOPC_POLICY_PKG_BUF


def resolve(data, fixed, init=0xAA):
    """The kernel's reader, as the patch series changed it.

    fixed=True is patch 0023: the line that is moved to the front of the
    buffer is terminated there.
    """
    buf = bytearray([init]) * BUF
    carry = 0
    pos = 0
    learned = []
    while True:
        got = min(BUF - 1 - carry, len(data) - pos)
        if got <= 0:
            break
        buf[carry:carry + got] = data[pos:pos + got]
        pos += got
        length = carry + got
        buf[length] = 0
        p = 0
        while True:
            q = buf.find(b'\n', p)
            if q == -1 or q > length:
                break
            buf[q] = 0
            learned.append(bytes(buf[p:q]))
            p = q + 1
        carry = length - p
        if carry >= BUF - 1:
            carry = 0
            continue
        buf[0:carry] = buf[p:p + carry]
        if fixed:
            buf[carry] = 0
    if carry:
        end = buf.find(0)
        learned.append(bytes(buf[:end if end != -1 else len(buf)]))
    return learned


def uid_of(line):
    """The parser's answer for one line: the digits after the name."""
    i = 0
    while i < len(line) and line[i] not in (0, 32, 9):
        i += 1
    while i < len(line) and line[i] in (32, 9):
        i += 1
    if i >= len(line) or not (48 <= line[i] <= 57):
        return None
    uid = 0
    while i < len(line) and 48 <= line[i] <= 57:
        uid = uid * 10 + line[i] - 48
        i += 1
    return uid


def main():
    if len(sys.argv) != 5:
        sys.exit('usage: aopc-uid-probe.py <packages.list> <app.list> <uids.txt> <probe.list>')
    data = open(sys.argv[1], 'rb').read()
    app_list = open(sys.argv[2], 'rb').read()
    uids = open(sys.argv[3], 'rb').read()

    lines = [l for l in data.split(b'\n') if l]
    named = set(l.split()[0] for l in app_list.split(b'\n')
                 if l and not l.startswith(b'#'))
    learned = set(uids.split())

    # the candidates: installed, an app (uid >= 10000), not named by the
    # table yet, and with a uid the table has not learned
    candidates = []
    for line in lines:
        parts = line.split()
        if len(parts) < 2:
            continue
        name = parts[0]
        try:
            uid = int(parts[1])
        except ValueError:
            continue
        if uid < 10000 or name in named:
            continue
        if str(uid).encode() in learned:
            continue
        candidates.append((name, uid, line))
    if not candidates:
        sys.exit('no installed package with an unlearned uid: the uid table '
                 'has learned every app the port has')

    for name, real, probe in candidates:
        idx = lines.index(probe)
        rest = lines[:idx] + lines[idx + 1:]
        # the last line, cut short right after its uid: that is what a
        # package manager that was killed mid-write leaves behind
        truncated = name + b' ' + str(real).encode()
        for rot in range(len(rest)):
            body = rest[rot:] + rest[:rot]
            out = b'\n'.join(body + [truncated])
            unfixed = uid_of(resolve(out, False)[-1])
            fixed = uid_of(resolve(out, True)[-1])
            if unfixed != fixed and fixed == real:
                open(sys.argv[4], 'wb').write(out)
                print('%s %d %s %s' % (name.decode(), real,
                                     hashlib.sha256(data).hexdigest(),
                                     hashlib.sha256(out).hexdigest()))
                return 0
    sys.exit('no arrangement of this file makes the two kernels differ')


if __name__ == '__main__':
    main()
