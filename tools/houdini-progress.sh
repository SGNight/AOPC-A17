#!/usr/bin/env bash
# Watch a running app's translation progress: RSS and the contexts-ring read
# pointer, sampled over time.
#
#   tools/houdini-progress.sh <pid> [samples] [interval_seconds]
#
# The ring read pointer counts translated blocks, so a rising value means the
# translator is making progress; a flat value means it is stuck.
set -uo pipefail

unset -f grep egrep fgrep 2>/dev/null || true

PID=${1:?usage: houdini-progress.sh <pid> [samples] [interval]}
N=${2:-6}
INT=${3:-10}
# The port is on wifi and its address comes from the AP's DHCP server,
# so it moves when the network changes; ADB_SERIAL overrides the list.
. "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/port-device.sh"
SERIAL=${ADB_SERIAL:-$(port_serial)}
ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)

prev=""
for i in $(seq 1 "$N"); do
    pid=$(adb -s "$SERIAL" shell "pidof com.king.candycrushsaga com.rovio.baba" 2>/dev/null \
          | tr -d '\r' | awk '{print $1}')
    [ -z "$pid" ] && { echo "t=$((i * INT))s  process gone"; break; }
    rss=$(adb -s "$SERIAL" shell "grep VmRSS /proc/$pid/status" 2>/dev/null | awk '{print $2}')
    line=$(ADB_SERIAL="$SERIAL" python3 "$ROOT/tools/poolprobe.py" "$pid" 2>&1 | tr '\n' ' ')
    rd=$(printf '%s' "$line" | tr ' ' '\n' | sed -n 's/^ringRd=//p' | head -1)
    d="?"
    if [ -n "$prev" ] && [ -n "$rd" ]; then
        d=$(python3 -c "print(f'{($rd-$prev)/$INT:.0f}/s')")
    fi
    [ -n "$rd" ] && prev=$rd
    cpu=$(printf '%s' "$line" | tr ' ' '\n' | sed -n 's/^cpu_jiffies_per_sec=//p' | head -1)
    printf 't=%-4ss rss=%-8skB ringRd=%-10s d=%-10s cpu=%s\n' \
        "$((i * INT))" "${rss:-?}" "${rd:-?}" "$d" "${cpu:-?}"
    sleep "$INT"
done
