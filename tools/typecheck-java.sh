#!/usr/bin/env bash
# Typecheck the apps against the platform jar.
#
# The Game Manager's screens are Compose, and the widgets are framework Java, so the two
# compile against different classpaths: the widgets need the platform jar alone, and the
# Games Manager needs the tree's own Compose prebuilts as well.
#
# This catches the class of mistake the lint cannot see: a method that does not exist, a
# resource aapt2 cannot resolve, a Kotlin call that does not typecheck. It takes seconds,
# against a full build's half an hour.
#
# Skipped (exit 0, with a note) when the AOSP tree or its build output is not
# there: the tree is fetched, and a cold checkout has nothing to compile
# against yet.
#
# Exit 0 = clean. Exit 1 = a compile error.
set -uo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$X86_ROOT"

AOSP="$X86_ROOT/android_17"
AAPT2="$AOSP/out/host/linux-x86/bin/aapt2"
JAVAC="$AOSP/prebuilts/jdk/jdk21/linux-x86/bin/javac"
KOTLINC="$AOSP/external/kotlinc/bin/kotlinc"
COMPOSE_PLUGIN="$AOSP/external/kotlinc/lib/compose-compiler-plugin.jar"
FW_JAR="$AOSP/out/soong/.intermediates/frameworks/base/framework-minus-apex/android_common/jarjar/turbine/framework.jar"
PUB_JAR="$AOSP/prebuilts/sdk/current/public/android.jar"
FW_RES="$AOSP/out/target/product/aopc/system/framework/framework-res.apk"

# The tree's Compose modules, and everything they pull in. The closure is the tree's own
# module graph (tools/compose-closure.py), so it cannot drift away from what Soong links.
COMPOSE_MODULES=(
    androidx.activity_activity
    androidx.activity_activity-compose
    androidx.compose.foundation_foundation
    androidx.compose.material_material-icons-core
    androidx.compose.material3_material3
    androidx.compose.runtime_runtime
    androidx.compose.ui_ui
    androidx.core_core-ktx
    androidx.lifecycle_lifecycle-runtime-ktx
    androidx.recyclerview_recyclerview
    androidx.savedstate_savedstate
)

missing=""
for f in "$AAPT2" "$JAVAC" "$FW_JAR" "$PUB_JAR" "$FW_RES"; do
    [ -e "$f" ] || missing="$missing $f"
done
if [ -n "$missing" ]; then
    printf '  \033[0;33mwarn\033[0;33m java typecheck skipped, missing:%s\n' "$missing"
    exit 0
fi

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

# ---------------------------------------------------------------- resources ---
# Every app's resources are linked the same way: aapt2 against the platform's own resource
# APK, which is also the check that every @drawable/@color/@style the app names exists.
link_resources() {
    local app="$1" name="$2" gen="$3"
    cd "$X86_ROOT/$app" || return 1
    if ! "$AAPT2" compile --dir res -o "$WORK/$name/res.zip" 2>"$WORK/$name/aapt2.log"; then
        printf '  \033[0;31mFAIL\033[0m %s: resources do not compile\n' "$name"
        sed 's/^/        /' "$WORK/$name/aapt2.log" | head -10
        return 1
    fi
    if ! "$AAPT2" link -o "$WORK/$name/app.apk" -I "$FW_RES" --manifest AndroidManifest.xml \
            --java "$gen" --min-sdk-version 31 --target-sdk-version 36 \
            "$WORK/$name/res.zip" >"$WORK/$name/link.log" 2>&1; then
        printf '  \033[0;31mFAIL\033[0m %s: resources do not link\n' "$name"
        sed 's/^/        /' "$WORK/$name/link.log" | head -10
        return 1
    fi
    return 0
}

# --------------------------------------------------------------- the mapper ---
# The Games Manager: Kotlin for the screens, Java for the engine, and the tree's Compose
# prebuilts on the classpath.
NAME="aopc-keymapper"
APP="aopc-keymapper/app/src/main"
GEN="$WORK/$NAME/gen"
KT_CLASSES="$WORK/$NAME/kt"
CLASSES="$WORK/$NAME/classes"
mkdir -p "$GEN" "$KT_CLASSES" "$CLASSES"

if ! link_resources "$APP" "$NAME" "$GEN"; then
    exit 1
fi

COMPOSE_CP=""
if [ -x "$KOTLINC" ]; then
    COMPOSE_CP="$(python3 "$X86_ROOT/tools/compose-closure.py" --extract "${COMPOSE_MODULES[@]}" \
        2>/dev/null | tr '\n' ':')"
fi

cd "$X86_ROOT/$APP" || exit 1
if [ -n "$COMPOSE_CP" ]; then
    # The Kotlin compiler reads the Java sources for their signatures and writes the
    # Kotlin classes; javac writes the Java ones against them.
    # The Compose compiler plugin, the way Soong passes it: without it the compiler cannot
    # read the libraries' composable functions and dies on the first @Composable call.
    if ! "$KOTLINC" -nowarn -jvm-target 17 \
            "-Xplugin=$COMPOSE_PLUGIN" \
            -classpath "$FW_JAR:$PUB_JAR:$GEN:$COMPOSE_CP" \
            -d "$KT_CLASSES" \
            $(find java -name '*.kt') $(find java -name '*.java') \
            "$GEN/com/aopc/keymapper/R.java" \
            2>"$WORK/$NAME/kotlinc.log"; then
        printf '  \033[0;31mFAIL\033[0m %s: the Kotlin does not compile\n' "$NAME"
        sed 's/^/        /' "$WORK/$NAME/kotlinc.log" | head -30
        exit 1
    fi
    KT_CP="$KT_CLASSES:$COMPOSE_CP"
else
    KT_CP=""
    printf '  \033[0;33mwarn\033[0;33m %s: no kotlinc in the tree, the Kotlin is not checked\n' "$NAME"
fi

if ! "$JAVAC" -nowarn -d "$CLASSES" -cp "$FW_JAR:$PUB_JAR:$GEN:$KT_CP" \
        $(find java -name '*.java') "$GEN/com/aopc/keymapper/R.java" \
        2>"$WORK/$NAME/javac.log"; then
    printf '  \033[0;31mFAIL\033[0m %s: does not compile\n' "$NAME"
    sed 's/^/        /' "$WORK/$NAME/javac.log" | head -20
    exit 1
fi

printf '  \033[0;32mok\033[0m   %s: compiles against the platform jar and the tree Compose\n' "$NAME"

# --------------------------------------------------------------- the widgets ---
NAME="aopc-widgets"
APP="aopc-widgets/app/src/main"
GEN="$WORK/$NAME/gen"
CLASSES="$WORK/$NAME/classes"
mkdir -p "$GEN" "$CLASSES"

if ! link_resources "$APP" "$NAME" "$GEN"; then
    exit 1
fi

cd "$X86_ROOT/$APP" || exit 1
if ! "$JAVAC" -nowarn -d "$CLASSES" -cp "$FW_JAR:$PUB_JAR:$GEN" \
        $(find java -name '*.java') "$GEN/com/aopc/widgets/R.java" \
        2>"$WORK/$NAME/javac.log"; then
    printf '  \033[0;31mFAIL\033[0m %s: does not compile\n' "$NAME"
    sed 's/^/        /' "$WORK/$NAME/javac.log" | head -20
    exit 1
fi

printf '  \033[0;32mok\033[0m   %s: compiles against the platform jar\n' "$NAME"

# --------------------------------------------------------------- the help app --
# AOPC Help: Kotlin and Compose, the same classpath as the Games Manager. The articles
# travel inside the APK as assets, so there is nothing to compile for them -- but the
# reader that parses them is Kotlin, and that is what this checks.
NAME="aopc-help"
APP="aopc-help/app/src/main"
GEN="$WORK/$NAME/gen"
KT_CLASSES="$WORK/$NAME/kt"
mkdir -p "$GEN" "$KT_CLASSES"

if ! link_resources "$APP" "$NAME" "$GEN"; then
    exit 1
fi

cd "$X86_ROOT/$APP" || exit 1
if [ -n "$COMPOSE_CP" ]; then
    if ! "$KOTLINC" -nowarn -jvm-target 17 \
            "-Xplugin=$COMPOSE_PLUGIN" \
            -classpath "$FW_JAR:$PUB_JAR:$GEN:$COMPOSE_CP" \
            -d "$KT_CLASSES" \
            $(find java -name '*.kt') \
            "$GEN/com/aopc/help/R.java" \
            2>"$WORK/$NAME/kotlinc.log"; then
        printf '  \033[0;31mFAIL\033[0m %s: the Kotlin does not compile\n' "$NAME"
        sed 's/^/        /' "$WORK/$NAME/kotlinc.log" | head -40
        exit 1
    fi
    printf '  \033[0;32mok\033[0m   %s: compiles against the platform jar and the tree Compose\n' "$NAME"
else
    printf '  \033[0;33mwarn\033[0;33m %s: no kotlinc in the tree, the Kotlin is not checked\n' "$NAME"
fi

# ------------------------------------------------------------ the setup wizard --
# The Setup Wizard: Kotlin and Compose, the same classpath as the Games Manager. The
# model is pure Kotlin and the screens are Compose, and both are checked here against
# the platform jar: the wizard reaches into hidden APIs (the keyboard layout
# override, the system locale) that a public SDK does not carry, so the framework
# jar is the only classpath that can answer for them.
NAME="aopc-setupwizard"
APP="aopc-setupwizard/app/src/main"
GEN="$WORK/$NAME/gen"
KT_CLASSES="$WORK/$NAME/kt"
mkdir -p "$GEN" "$KT_CLASSES"

if ! link_resources "$APP" "$NAME" "$GEN"; then
    exit 1
fi

cd "$X86_ROOT/$APP" || exit 1
if [ -n "$COMPOSE_CP" ]; then
    if ! "$KOTLINC" -nowarn -jvm-target 17 \
            "-Xplugin=$COMPOSE_PLUGIN" \
            -classpath "$FW_JAR:$PUB_JAR:$GEN:$COMPOSE_CP" \
            -d "$KT_CLASSES" \
            $(find java -name '*.kt') \
            "$GEN/com/aopc/setupwizard/R.java" \
            2>"$WORK/$NAME/kotlinc.log"; then
        printf '  \033[0;31mFAIL\033[0m %s: the Kotlin does not compile\n' "$NAME"
        sed 's/^/        /' "$WORK/$NAME/kotlinc.log" | head -40
        exit 1
    fi
    printf '  \033[0;32mok\033[0m   %s: compiles against the platform jar and the tree Compose\n' "$NAME"
else
    printf '  \033[0;33mwarn\033[0;33m %s: no kotlinc in the tree, the Kotlin is not checked\n' "$NAME"
fi

exit 0
