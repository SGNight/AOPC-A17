#!/usr/bin/env bash
# check-aopc-rules.sh -- check the desktop shell's pure rules, offline.
#
# The shell had no test at all.  Its checks were a compile
# (typecheck-aopc-ui.sh) and a device script (test-aopc-ui.sh), and the second
# one needs the port to be up.  The rules most likely to be wrong are exactly
# the ones with no test: the drawer's grid key, the calendar's month
# arithmetic, the shortcut catalogue's spec list.
#
# The rules that are PURE are checked here, the way tools/check-pin-order.sh
# checks the pin reorder: compiled with the tree's own Kotlin compiler and run
# against the same files the build compiles.  No device, no build, no minutes.
#
# The rules that need the platform (the launcher rule, the QS tile mapping) are
# not here: they are measured on the device by tools/test-aopc-ui.sh, which is
# where the platform facts live.
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT/android_17"

KOTLINC=external/kotlinc/bin/kotlinc
JAVA=prebuilts/jdk/jdk21/linux-x86/bin/java
STDLIB=external/kotlinc/lib/kotlin-stdlib.jar
WORK=/tmp/aopc-rules-check

AOPC="$ROOT/aopc-ui/app/src/main/java/com/aopc/systemui"
GRID_KEY="$AOPC/AppGridKey.kt"
CALENDAR="$AOPC/calendar/CalendarGridHelpers.kt"
CATALOGUE="$AOPC/actioncenter/ShortcutCatalogue.kt"

fail=0

info() { printf '== %s
' "$*"; }
ok()   { printf '   %s
' "$*"; }
warn() { printf '!! %s
' "$*" >&2; }
die()  { printf '!! %s
' "$*" >&2; exit 1; }

if [ ! -x "$KOTLINC" ] || [ ! -x "$JAVA" ] || [ ! -f "$STDLIB" ]; then
    printf 'check-aopc-rules: no Kotlin toolchain in the tree -- run ./build.sh sync once
' >&2
    exit 1
fi

for f in "$GRID_KEY" "$CALENDAR" "$CATALOGUE"; do
    [ -f "$f" ] || die "missing $f"
done

rm -rf "$WORK"; mkdir -p "$WORK/src" "$WORK/classes"

cat > "$WORK/src/RulesTest.kt" <<'KT'
import com.aopc.systemui.AppGridKey
import com.aopc.systemui.calendar.CalendarGridHelpers
import java.util.Calendar
import java.util.TimeZone

private var failures = 0

private fun check(name: String, expected: Any?, actual: Any?) {
    if (expected == actual) {
        println("  ok   $name")
    } else {
        failures++
        println("  FAIL $name: expected $expected, got $actual")
    }
}

/** Local time in the current default zone. */
private fun at(year: Int, month: Int, day: Int, hour: Int = 12): Long {
    val cal = Calendar.getInstance(TimeZone.getDefault())
    cal.clear()
    cal.set(year, month - 1, day, hour, 0, 0)
    return cal.timeInMillis
}

private fun daysBetween(a: Long, b: Long): Long = (b - a) / 86_400_000L

fun main() {
    // ---- the drawer's grid key ----
    //
    // A duplicate key throws inside SystemUI, and the process goes with it: the
    // taskbar, the drawer and the peek panel, and every later drawer open.
    check(
        "a component name is the key when there is one",
        "com.example/.MainActivity",
        AppGridKey.of("com.example/.MainActivity", "com.example", "Example"),
    )
    check(
        "two apps with the same label do not collide",
        true,
        AppGridKey.of(null, "com.a", "Notes") != AppGridKey.of(null, "com.b", "Notes"),
    )
    check(
        "the same app gets the same key twice",
        AppGridKey.of(null, "com.a", "Notes"),
        AppGridKey.of(null, "com.a", "Notes"),
    )
    check(
        "an empty component name falls back to the package",
        "com.a#Notes",
        AppGridKey.of("", "com.a", "Notes"),
    )
    check(
        "two apps with no label at all do not collide",
        true,
        AppGridKey.of(null, "com.a", "") != AppGridKey.of(null, "com.b", ""),
    )

    // ---- the calendar's month arithmetic ----
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

    val march = at(2026, 3, 15)
    val gridStart = CalendarGridHelpers.monthGridStart(march)
    check("the grid starts on the first of the month", at(2026, 3, 1, 0), gridStart)
    val weekday = Calendar.getInstance(TimeZone.getDefault())
    weekday.timeInMillis = gridStart
    check("the grid starts on a Sunday", Calendar.SUNDAY, weekday.get(Calendar.DAY_OF_WEEK))
    check(
        "a month that starts mid-week starts on the Sunday before",
        at(2026, 5, 31, 0),
        CalendarGridHelpers.monthGridStart(at(2026, 6, 15)),
    )
    check(
        "the grid ends on the last millisecond of its 42nd day",
        CalendarGridHelpers.startOfDays(gridStart, 43)[42] - 1,
        CalendarGridHelpers.monthGridEnd(gridStart),
    )
    check(
        "one month back crosses the year",
        at(2025, 12, 1),
        CalendarGridHelpers.shiftMonth(at(2026, 1, 15), -1),
    )
    check(
        "one month on crosses the year",
        at(2027, 1, 1),
        CalendarGridHelpers.shiftMonth(at(2026, 12, 15), +1),
    )
    val january = CalendarGridHelpers.startOfDays(at(2026, 1, 1), 32)
    check("January has 31 days", 31L, daysBetween(january[0], january[31]))
    val february = CalendarGridHelpers.startOfDays(at(2026, 2, 1), 30)
    check("February 2026 has 28 days", 28L, daysBetween(february[0], february[28]))

    // ---- the daylight-saving rule ----
    //
    // Adding 24 hours is not adding a day.  On the 23-hour day the fixed step
    // lands at 01:00 of the next day, and on the 25-hour day it lands at 23:00
    // of the SAME day, so the grid repeated one date and skipped the next.
    TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"))
    val spring = CalendarGridHelpers.startOfDays(at(2026, 3, 29), 3)
    check("the spring-forward day is 23 hours long", 23L * 3600L * 1000L, spring[1] - spring[0])
    check("the day after it is 24 hours long", 24L * 3600L * 1000L, spring[2] - spring[1])
    check(
        "every day of the grid starts at midnight",
        true,
        spring.all { it == CalendarGridHelpers.startOfDay(it) },
    )
    val autumn = CalendarGridHelpers.startOfDays(at(2026, 10, 25), 3)
    check("the fall-back day is 25 hours long", 25L * 3600L * 1000L, autumn[1] - autumn[0])
    check("the day after it is 24 hours long", 24L * 3600L * 1000L, autumn[2] - autumn[1])

    if (failures > 0) {
        println("check-aopc-rules: $failures check(s) FAILED")
        kotlin.system.exitProcess(1)
    }
    println("check-aopc-rules: ok")
}
KT

# The tree's JDK, not the host's: kotlinc compiles against it, and the host's
# JDK may not be the one the build uses.
export JAVA_HOME="$ROOT/android_17/prebuilts/jdk/jdk21/linux-x86"

info "the grid key and the calendar's month arithmetic"
"$KOTLINC" -nowarn -no-stdlib -jvm-target 21 \
    -classpath "$STDLIB" \
    -d "$WORK/classes" \
    "$GRID_KEY" "$CALENDAR" "$WORK/src/RulesTest.kt" 2>&1 | grep -vE "^WARNING|^warning: |^info: "
STATUS=${PIPESTATUS[0]}
if [ "$STATUS" -ne 0 ]; then
    printf 'check-aopc-rules: the test did not compile
' >&2
    exit 1
fi

if ! "$JAVA" -cp "$WORK/classes:$STDLIB" RulesTestKt; then
    fail=1
fi

# ---- the catalogue must only offer shortcuts the device can actually run ----
#
# A spec the device has no tile for is published as "unavailable", drawn dimmed
# and disabled: the user sees a shortcut and cannot use it.  The live list was
# measured on the port -- "night" and "hotspot" publish no state at all and are
# not offered -- and a spec added to the catalogue without a tile behind it
# fails here.
#
# "alarm" is a stock tile the bridge publishes -- the desk clock is installed, so the
# alarm provider answers -- and "mute" is the shell's own radio, which this process
# drives directly the way it drives the interruption filter.
info "the shortcut catalogue"
LIVE_SPECS="wifi bt dnd screenrecord airplane rotation battery dark alarm mute cast reduce_brightness"

if ! python3 - "$CATALOGUE" "$LIVE_SPECS" <<'PY'
import re
import sys

path, live = sys.argv[1], set(sys.argv[2].split())
src = open(path).read()
specs = re.findall(r'Shortcut\(\s*"([^"]+)"', src)

rc = 0
bad = [s for s in specs if s not in live]
if bad:
    print("  FAIL the catalogue offers shortcuts with no tile behind them: " + ", ".join(bad))
    rc = 1
else:
    print("  ok   every shortcut in the catalogue has a tile behind it")

dupes = sorted({s for s in specs if specs.count(s) > 1})
if dupes:
    print("  FAIL the catalogue lists a spec twice: " + ", ".join(dupes))
    rc = 1
else:
    print("  ok   no shortcut is listed twice")

if len(specs) == 0:
    print("  FAIL the catalogue is empty -- the regex found no specs at all")
    rc = 1

sys.exit(rc)
PY
then
    fail=1
fi

# ---- the drawer's package receiver must be live from SystemUI startup ----
#
# The app list is loaded once when AllAppsWindow is constructed.  If the package
# receiver is registered only in show(), every app installed between SystemUI
# startup and the first press of Start (the boot preloads included) is missed
# because hasLoaded is already true when the drawer finally opens.
info "the drawer's package receiver"
if ! python3 - "$AOPC/AllAppsWindow.kt" <<'PY'
import re
import sys

src = open(sys.argv[1]).read()
blocks = re.findall(r'\binit\s*\{(.*?)\n    \}', src, re.S)
if not any('registerPackageReceiver()' in b for b in blocks):
    print('  FAIL init does not register the package receiver -- boot installs will be missed')
    sys.exit(1)
print('  ok   the package receiver is registered at startup')
PY
then
    fail=1
fi

if [ "$fail" -ne 0 ]; then
    printf 'check-aopc-rules: FAILED
' >&2
    exit 1
fi
printf 'check-aopc-rules: ok
'
