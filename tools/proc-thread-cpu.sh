#!/usr/bin/env bash
# proc-thread-cpu.sh -- per-thread CPU accounting for a process, with names.
#
# top -H reports a sampled percentage that is easy to misread; this reads
# /proc/<pid>/task/<tid>/stat twice and divides the delta by the wall time,
# so the number is a real average over the window and it is attributed to a
# thread NAME (UnityMain, UnityGfxDeviceW, Job.Worker N, ...).
#
# usage: proc-thread-cpu.sh <pkg> [seconds]
set -u
. "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/port-device.sh"
port_connect || exit 1
export ADB_SERIAL="$PORT_SERIAL"
# adb reads ANDROID_SERIAL, not ADB_SERIAL: the export above is this repo's own
# pin, and the one below is the variable adb itself looks at.  Without it every
# bare "adb" here answers "more than one device" the moment a phone is on the
# host's USB as well, and the run measures nothing.
export ANDROID_SERIAL="$PORT_SERIAL"

PKG=${1:-com.gamedevltd.modernstrike}
SECS=${2:-10}
PID=$(adb shell "pidof $PKG" 2>/dev/null | tr -d '\r' | awk '{print $1}')
[ -n "$PID" ] || { echo "no process for $PKG"; exit 1; }

# The comm field of /proc/<tid>/stat can contain spaces and parentheses, so the
# fields are taken from AFTER the last ')': state is then field 1, utime 12,
# stime 13.  The name goes LAST because Unity's worker threads are named things
# like "1) Job.Worker 1", which has a space in it.
snap() {
    adb shell "for t in /proc/$PID/task/*; do \
        tid=\${t##*/}; \
        comm=\$(cat \$t/comm 2>/dev/null | tr ' ' '_'); \
        stat=\$(cat \$t/stat 2>/dev/null) || continue; \
        rest=\${stat##*')'}; \
        set -- \$rest; \
        echo \"\$tid \${12} \${13} \$1 \$comm\"; \
    done" 2>/dev/null | tr -d '\r'
}

snap > /tmp/thread-cpu-t1.txt
sleep "$SECS"
snap > /tmp/thread-cpu-t2.txt

HZ=$(adb shell 'getconf CLK_TCK' 2>/dev/null | tr -d '\r')
HZ=${HZ:-100}

python3 - "$HZ" <<'PY'
import sys
hz = float(sys.argv[1] or 100)
def load(p):
    d = {}
    try:
        for line in open(p, errors='replace'):
            f = line.split(None, 4)
            if len(f) < 5:
                continue
            d[f[0]] = (int(f[1]), int(f[2]), f[3], f[4].strip())
    except OSError:
        pass
    return d
a, b = load('/tmp/thread-cpu-t1.txt'), load('/tmp/thread-cpu-t2.txt')
rows = []
for tid, (u1, s1, st1, comm) in a.items():
    if tid not in b:
        continue
    u2, s2, st2, comm2 = b[tid]
    tot = ((u2 - u1) + (s2 - s1)) / hz
    rows.append((tot, comm, tid, st1))
rows.sort(reverse=True)
total = sum(r[0] for r in rows)
print(f"  total process CPU time over window: {total:.2f}s")
print(f"  {'thread':22s} {'tid':>7s}  {'cpu_s':>7s}  {'%of1core':>9s}  state")
for tot, comm, tid, st in rows[:18]:
    if tot <= 0:
        break
    print(f"  {comm[:22]:22s} {tid:>7s}  {tot:7.2f}  {tot/hz*100:8.1f}%  {st}")
PY
