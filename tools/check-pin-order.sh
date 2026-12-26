#!/usr/bin/env bash
# Check the dock's reorder rule, offline.
#
# The reorder used to write the order *on screen* back as the whole order *on disk*.
# A package that had no launchable activity at that moment was not on screen, so it
# was dropped from the dock for good -- the pin was erased and never came back. That is
# permanent, silent data loss, and it needs a test that fails when it comes back.
#
# The only other fence for it is tools/test-aopc-ui.sh, which needs the device and a
# build. This one needs neither: the rule is pure data, so it is compiled and run here
# with the tree's own Kotlin compiler, against the same file the build compiles.
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT/android_17"

KOTLINC=external/kotlinc/bin/kotlinc
JAVA=prebuilts/jdk/jdk21/linux-x86/bin/java
STDLIB=external/kotlinc/lib/kotlin-stdlib.jar
SRC=vendor/aopc/aopcui/app/src/main/java/com/aopc/systemui/taskbar/PinOrder.kt
WORK=/tmp/aopc-pin-order-check

if [ ! -x "$KOTLINC" ] || [ ! -x "$JAVA" ] || [ ! -f "$STDLIB" ]; then
    printf 'check-pin-order: no Kotlin toolchain in the tree -- run ./build.sh sync once\n' >&2
    exit 1
fi

# The source of truth is the repo's own tree: tools/stage-aopcui.sh copies it into
# the AOSP tree, and tools/precheck.sh complains when the copy is out of date. Testing
# the staged copy instead would test whatever was staged last.
SRC="$ROOT/aopc-ui/app/src/main/java/com/aopc/systemui/taskbar/PinOrder.kt"
if [ ! -f "$SRC" ]; then
    printf 'check-pin-order: PinOrder.kt not found\n' >&2
    exit 1
fi

rm -rf "$WORK"; mkdir -p "$WORK/src" "$WORK/classes"

cat > "$WORK/src/PinOrderTest.kt" <<'KT'
import com.aopc.systemui.taskbar.PinOrder

private var failures = 0

private fun check(name: String, expected: Any?, actual: Any?) {
    if (expected == actual) {
        println("  ok   $name")
    } else {
        failures++
        println("  FAIL $name: expected $expected, got $actual")
    }
}

fun main() {
    // The data-loss case: "x" is in the order on disk but not on screen (it has no
    // launchable activity right now). Moving a -> b must not drop it.
    check(
        "a package that did not resolve stays in the order on disk",
        listOf("x", "b", "a"),
        PinOrder.movePersisted(listOf("x", "a", "b"), listOf("a", "b"), 0, 1),
    )
    check(
        "packages around the moved one stay where they were",
        listOf("x", "b", "a", "y"),
        PinOrder.movePersisted(listOf("a", "x", "b", "y"), listOf("a", "b"), 0, 1),
    )
    check(
        "moving the first to the end",
        listOf("b", "c", "a"),
        PinOrder.movePersisted(listOf("a", "b", "c"), listOf("a", "b", "c"), 0, 2),
    )
    check(
        "moving the last to the front",
        listOf("c", "a", "b"),
        PinOrder.movePersisted(listOf("a", "b", "c"), listOf("a", "b", "c"), 2, 0),
    )
    check(
        "moving onto itself does nothing",
        null,
        PinOrder.movePersisted(listOf("a", "b"), listOf("a", "b"), 1, 1),
    )
    check(
        "an index that is out of range does nothing",
        null,
        PinOrder.movePersisted(listOf("a", "b"), listOf("a", "b"), 0, 5),
    )
    check(
        "a package that is not in the order on disk does nothing",
        null,
        PinOrder.movePersisted(listOf("a", "b"), listOf("a", "z"), 0, 1),
    )

    // The order on screen moves the same way.
    check(
        "the order on screen moves with it",
        listOf("b", "c", "a"),
        PinOrder.reorder(listOf("a", "b", "c"), 0, 2),
    )
    check(
        "the order on screen is untouched for a bad move",
        listOf("a", "b"),
        PinOrder.reorder(listOf("a", "b"), 0, 9),
    )

    if (failures > 0) {
        println("check-pin-order: $failures check(s) FAILED")
        kotlin.system.exitProcess(1)
    }
    println("check-pin-order: ok")
}
KT

# The tree's JDK, not the host's: kotlinc compiles against it, and the host's JDK may
# not be the one the build uses.
export JAVA_HOME="$ROOT/android_17/prebuilts/jdk/jdk21/linux-x86"

"$KOTLINC" -nowarn -no-stdlib -jvm-target 21 \
    -classpath "$STDLIB" \
    -d "$WORK/classes" \
    "$SRC" "$WORK/src/PinOrderTest.kt" 2>&1 | grep -vE "^WARNING|^warning: |^info: "
STATUS=${PIPESTATUS[0]}
if [ "$STATUS" -ne 0 ]; then
    printf 'check-pin-order: the test did not compile\n' >&2
    exit 1
fi

"$JAVA" -cp "$WORK/classes:$STDLIB" PinOrderTestKt
