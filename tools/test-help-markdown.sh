#!/usr/bin/env bash
# Run the AOPC Help app's reader tests on the host JVM.
#
# Why: the reader (Markdown.kt) is the app's only real logic and it is a parser. A
# construct it does not know renders as the markup the writer wrote, and it had that
# bug once already -- the whole article came out as one paragraph, because the split
# carried an escape that never became one. Nothing in the tree would have said so.
#
# It has no Android in it at all: no imports, no framework, no Compose. So it runs on
# the host JVM, the way the Games Manager's model tests run, and it needs nothing but
# the tree's own kotlinc and JUnit.
#
# Usage:  tools/test-help-markdown.sh
set -euo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
AOSP="$X86_ROOT/android_17"

KOTLINC="$AOSP/external/kotlinc/bin/kotlinc"
JAVA="$AOSP/prebuilts/jdk/jdk21/linux-x86/bin/java"
KOTLIN_STDLIB="$AOSP/external/kotlinc/lib/kotlin-stdlib.jar"
JUNIT="$AOSP/prebuilts/devtools/tools/lib/junit-4.12.jar"
HAMCREST="$AOSP/prebuilts/devtools/tools/lib/hamcrest-core-1.3.jar"

APP="$X86_ROOT/aopc-help/app"
READER="$APP/src/main/java/com/aopc/help/Markdown.kt"
TESTS="$APP/tests"

die() { printf 'test-help-markdown: %s\n' "$*" >&2; exit 1; }
ok() { printf '  \033[0;32mok\033[0m   %s\n' "$*"; }

for f in "$KOTLINC" "$JAVA" "$KOTLIN_STDLIB" "$JUNIT" "$HAMCREST" "$READER"; do
    [ -e "$f" ] || die "missing $f"
done

[ -d "$TESTS" ] || die "no tests in $TESTS"

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

printf '==> the reader\n'
"$KOTLINC" -nowarn -jvm-target 17 -classpath "$JUNIT" -d "$WORK/classes" \
    "$READER" "$TESTS/MarkdownTest.kt" \
    || die "the reader and its tests do not compile"

printf '==> the tests\n'
"$JAVA" -cp "$WORK/classes:$KOTLIN_STDLIB:$JUNIT:$HAMCREST" \
    org.junit.runner.JUnitCore com.aopc.help.MarkdownTest \
    || die "the reader's tests failed"

ok "the guide's reader: the tests passed"
