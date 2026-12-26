#!/usr/bin/env bash
# Run the Setup Wizard's model tests on the host JVM.
#
# The model's half has no Android in it: the choices the five screens collect,
# and the ordered plan of writes they produce. That is the half where the order
# matters -- the theme before the provisioning bits, the bits before the system
# locale, the wizard disabled before the lock screen is raised -- so it is the
# half worth pinning on the host, where a run costs a second and needs no
# device and no build.
#
# The tree's own kotlinc compiles the model and the tests; the tree's own JUnit4
# runs them. The classes under test and the assertions are the app's own: a
# failure here is a failure in the app.
#
# usage: run-setupwizard-tests.sh [TEST_CLASS ...]   (default: every test class)
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
AOSP="$ROOT/android_17"

JAVAC="$AOSP/prebuilts/jdk/jdk21/linux-x86/bin/javac"
JAVA="$AOSP/prebuilts/jdk/jdk21/linux-x86/bin/java"
KOTLINC="$AOSP/external/kotlinc/bin/kotlinc"
KOTLIN_STDLIB="$AOSP/external/kotlinc/lib/kotlin-stdlib.jar"
PUB_JAR="$AOSP/prebuilts/sdk/current/public/android.jar"
JUNIT="$AOSP/prebuilts/devtools/tools/lib/junit-4.12.jar"
HAMCREST="$AOSP/prebuilts/devtools/tools/lib/hamcrest-core-1.3.jar"

MODEL="$ROOT/aopc-setupwizard/app/src/main/java/com/aopc/setupwizard/model"
TESTS="$ROOT/aopc-setupwizard/app/tests"

for f in "$JAVAC" "$JAVA" "$KOTLINC" "$KOTLIN_STDLIB" "$PUB_JAR" "$JUNIT" "$HAMCREST"; do
    [ -e "$f" ] || { echo "missing $f" >&2; exit 1; }
done

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
mkdir -p "$WORK/ktclasses" "$WORK/classes"

# The model and the tests. The model may be absent on the first run: the test
# that wants it then fails to compile, which is the point.
SOURCES=()
while IFS= read -r f; do
    SOURCES+=("$f")
done < <(find "$MODEL" "$TESTS" -name '*.kt' 2>/dev/null || true)

if [ "${#SOURCES[@]}" -eq 0 ]; then
    echo "FAIL no sources: neither the model nor the tests are there" >&2
    exit 1
fi

if ! "$KOTLINC" -nowarn -jvm-target 17 \
        -classpath "$PUB_JAR:$KOTLIN_STDLIB:$JUNIT:$HAMCREST" \
        -d "$WORK/ktclasses" \
        "${SOURCES[@]}" \
        2>"$WORK/kotlinc.log"; then
    echo "FAIL the model does not compile"
    sed 's/^/        /' "$WORK/kotlinc.log" | head -40
    exit 1
fi

cat > "$WORK/Runner.java" <<'EOF'
import org.junit.runner.JUnitCore;
import org.junit.runner.Result;
import org.junit.runner.notification.Failure;

public class Runner {
    public static void main(String[] args) throws Exception {
        int total = 0;
        int failures = 0;
        for (String name : args) {
            Result r = JUnitCore.runClasses(Class.forName(name));
            total += r.getRunCount();
            failures += r.getFailureCount();
            for (Failure f : r.getFailures()) {
                System.out.println("FAIL " + f.getTestHeader() + ": " + f.getMessage());
            }
        }
        System.out.println((failures == 0 ? "OK (" : "FAILED (")
                + total + " tests, " + failures + " failed)");
        System.exit(failures == 0 ? 0 : 1);
    }
}
EOF

"$JAVAC" -nowarn -d "$WORK/classes" -cp "$JUNIT:$HAMCREST" "$WORK/Runner.java"

# Which classes to run: the ones the caller named, or every test class there is.
if [ "$#" -gt 0 ]; then
    CLASSES=("$@")
else
    CLASSES=()
    while IFS= read -r f; do
        rel="${f#"$TESTS/"}"
        CLASSES+=("com.aopc.setupwizard.${rel%.kt}")
    done < <(find "$TESTS" -name '*Test.kt' | sort)
fi

exec "$JAVA" -cp "$WORK/classes:$WORK/ktclasses:$PUB_JAR:$KOTLIN_STDLIB:$JUNIT:$HAMCREST" \
    Runner "${CLASSES[@]}"
