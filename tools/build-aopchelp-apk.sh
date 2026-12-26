#!/usr/bin/env bash
# Build the AOPC Help APK without Soong, for fast app-only iteration.
#
# The shipping path is ./build.sh android, and that is the path that matters. This script
# exists because that path rebuilds the tree even when only the app changed, and the app
# is where the iteration happens: the articles, the reader, the screens.
#
# It does the same steps a Soong android_app does, with the same tools:
#
#   1. aapt2 compile + link   -- the resources, the manifest, the assets and R.java
#   2. kotlinc                -- the screens and the reader, against the tree's Compose
#   3. javac                  -- the R classes
#   4. d8                     -- the classes to classes.dex
#   5. zipalign + apksigner   -- the signature
#
# The articles go in as ASSETS, and that is the one step aapt2 does for it: -A puts the
# assets directory into the APK, and the app reads them with AssetManager at run time.
#
# The Compose libraries are the tree's own prebuilts, and their closure is the tree's own
# module graph (tools/compose-closure.py), so this cannot link a different set from the one
# Soong links. They are code AND resources: their resources are linked as static libraries,
# which is what gives the libraries their own R classes inside the APK.
#
# The result installs with 'adb install -r' because it carries the platform certificate --
# the same certificate the image's copy carries, so the installed copy and the shipped one
# are the same app to the framework.
#
# What this does NOT do: it does not produce the image. The app still has to go through
# ./build.sh android to be in a flashable image.
#
# Usage:
#   ./tools/build-aopchelp-apk.sh [output.apk]
set -euo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$X86_ROOT"

AOSP="$X86_ROOT/android_17"
AAPT2="$AOSP/out/host/linux-x86/bin/aapt2"
JAVAC="$AOSP/prebuilts/jdk/jdk21/linux-x86/bin/javac"
KOTLINC="$AOSP/external/kotlinc/bin/kotlinc"
COMPOSE_PLUGIN="$AOSP/external/kotlinc/lib/compose-compiler-plugin.jar"
D8="$AOSP/prebuilts/cmdline-tools/tools/bin/d8"
ZIPALIGN="$AOSP/prebuilts/build-tools/linux-x86/bin/zipalign"
APKSIGNER_JAR="$AOSP/prebuilts/sdk/tools/linux/lib/apksigner.jar"
JAVA="$AOSP/prebuilts/jdk/jdk21/linux-x86/bin/java"
FW_JAR="$AOSP/out/soong/.intermediates/frameworks/base/framework-minus-apex/android_common/jarjar/turbine/framework.jar"
PUB_JAR="$AOSP/prebuilts/sdk/current/public/android.jar"
FW_RES="$AOSP/out/target/product/aopc/system/framework/framework-res.apk"
KEY="$AOSP/build/target/product/security/platform.pk8"
CERT="$AOSP/build/target/product/security/platform.x509.pem"

# The version the app carries in the image. An update must not be a downgrade, or the
# install is refused with INSTALL_FAILED_VERSION_DOWNGRADE.
VERSION_CODE="${VERSION_CODE:-1}"
VERSION_NAME="${VERSION_NAME:-1.0}"

APP="aopc-help/app/src/main"
APP_PKG_DIR="com/aopc/help"

# The coroutines' Android half is source in the tree, not a prebuilt jar: two files that
# carry Dispatchers.Main. The tree builds them into a module; here they are compiled with
# the app's own Kotlin, and their service registration -- the file that tells the
# coroutines which factory to load -- has to go into the APK beside them.
COROUTINES_ANDROID="$AOSP/external/kotlinx.coroutines/ui/kotlinx-coroutines-android"

# The tree's Compose modules, and everything they pull in.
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

OUT="${1:-$X86_ROOT/out/aopc-help/AopcHelp.apk}"

for f in "$AAPT2" "$JAVAC" "$KOTLINC" "$COMPOSE_PLUGIN" "$D8" "$ZIPALIGN" "$APKSIGNER_JAR" \
        "$JAVA" "$FW_JAR" "$PUB_JAR" "$FW_RES" "$KEY" "$CERT"; do
    [ -e "$f" ] || { printf 'build-aopchelp-apk: missing %s\n' "$f" >&2; exit 1; }
done

# The articles are the app's content: an APK without them opens empty.
ARTICLE_COUNT=$(find "$X86_ROOT/$APP/assets/help" -name '*.md' 2>/dev/null | wc -l)
[ "$ARTICLE_COUNT" -gt 0 ] || { printf 'build-aopchelp-apk: no articles in %s\n' \
    "$X86_ROOT/$APP/assets/help" >&2; exit 1; }

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
mkdir -p "$WORK/gen" "$WORK/kt" "$WORK/classes" "$WORK/dex" "$WORK/libr" "$(dirname "$OUT")"

cd "$X86_ROOT/$APP"

printf '==> resources\n'
"$AAPT2" compile --dir res -o "$WORK/res.zip"

# The libraries' own resources, linked as static libraries: that is what puts their R
# classes inside the APK. A library that is only on the classpath has no R class at run
# time, and the first thing that asks for one dies.
LIB_APKS=()
i=0
while read -r aar; do
    i=$((i + 1))
    d="$WORK/aar$i"
    mkdir -p "$d"
    unzip -qo "$aar" -d "$d"
    [ -d "$d/res" ] || continue
    "$AAPT2" compile --dir "$d/res" -o "$d/res.zip"
    "$AAPT2" link --static-lib --auto-add-overlay -o "$d/lib.apk" -I "$FW_RES" \
        --manifest "$d/AndroidManifest.xml" "$d/res.zip"
    LIB_APKS+=("$d/lib.apk")
done < <(python3 "$X86_ROOT/tools/compose-closure.py" "${COMPOSE_MODULES[@]}" | grep '\.aar$')

# -A is the assets: the articles travel inside the APK, and the app reads them with
# AssetManager. Without it the APK is an app with nothing to show.
"$AAPT2" link -o "$WORK/unsigned.apk" -I "$FW_RES" --manifest AndroidManifest.xml \
    --java "$WORK/gen" --min-sdk-version 31 --target-sdk-version 36 \
    --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
    -A "$X86_ROOT/$APP/assets" \
    "$WORK/res.zip" "${LIB_APKS[@]}"

printf '==> sources\n'
COMPOSE_CP="$(python3 "$X86_ROOT/tools/compose-closure.py" --extract "${COMPOSE_MODULES[@]}" \
    | tr '\n' ':')"
# The Compose compiler plugin, the way Soong passes it: without it the compiler cannot read
# the libraries' composable functions.
# The opt-ins are the ones the tree's own kotlinx_coroutines_android module declares: the
# coroutines' Android half is written against their internal API, and the compiler says so
# when it is not told.
"$KOTLINC" -nowarn -jvm-target 17 "-Xplugin=$COMPOSE_PLUGIN" \
    -opt-in=kotlinx.coroutines.InternalCoroutinesApi \
    -opt-in=kotlinx.coroutines.ExperimentalCoroutinesApi \
    -classpath "$FW_JAR:$PUB_JAR:$WORK/gen:$COMPOSE_CP" \
    -d "$WORK/kt" \
    $(find java -name '*.kt') $(find java -name '*.java') "$WORK/gen/$APP_PKG_DIR/R.java" \
    $(find "$COROUTINES_ANDROID/src" -name '*.kt')

"$JAVAC" -nowarn -d "$WORK/classes" -cp "$FW_JAR:$PUB_JAR:$WORK/gen:$WORK/kt:$COMPOSE_CP" \
    $(find java -name '*.java') "$WORK/gen/$APP_PKG_DIR/R.java"

# The libraries' own R classes.
#
# The app link is what gives a static library's R class its final ids -- the library's own
# link writes them as zeroes -- so the classes come from the app's link, and they have to
# be in the dex. A library whose R class is missing is a library that dies the moment
# something asks for it: Compose UI asking for androidx.customview.poolingcontainer.R$id
# is what caught this, and the app died on its first screen.
LIB_RJAVA=()
while read -r rjava; do
    LIB_RJAVA+=("$rjava")
done < <(find "$WORK/gen" -name 'R.java' ! -path "$WORK/gen/$APP_PKG_DIR/*")
if [ "${#LIB_RJAVA[@]}" -gt 0 ]; then
    "$JAVAC" -nowarn -d "$WORK/libr" -cp "$FW_JAR:$PUB_JAR:$WORK/gen:$WORK/kt:$COMPOSE_CP" \
        "${LIB_RJAVA[@]}"
fi

printf '==> dex\n'
"$D8" --min-api 31 --output "$WORK/dex" --lib "$FW_JAR" \
    $(find "$WORK/classes" -name '*.class') \
    $(find "$WORK/kt" -name '*.class') \
    $(find "$WORK/libr" -name '*.class') \
    $(python3 "$X86_ROOT/tools/compose-closure.py" --extract "${COMPOSE_MODULES[@]}")

printf '==> package\n'
cp "$WORK/unsigned.apk" "$WORK/with-dex.apk"
# Every dex, not just the first: the Compose closure is big enough that d8 writes more than
# one, and an APK that carries only the first is missing the app's own classes.
( cd "$WORK/dex" && zip -q -X "$WORK/with-dex.apk" classes*.dex )
# The coroutines' service registrations: the files that name the factories the coroutines
# load at run time. Without them Dispatchers.Main has no factory, and the app dies on the
# first coroutine it starts.
( cd "$COROUTINES_ANDROID/resources" && zip -q -X "$WORK/with-dex.apk" \
    'META-INF/services/kotlinx.coroutines.internal.MainDispatcherFactory' \
    'META-INF/services/kotlinx.coroutines.CoroutineExceptionHandler' )
"$ZIPALIGN" -f -p 4 "$WORK/with-dex.apk" "$WORK/aligned.apk"

printf '==> sign\n'
# The platform key, the same one the image's copy carries: the installed copy and the
# shipped one are then the same app to the framework.
"$JAVA" -jar "$APKSIGNER_JAR" sign --key "$KEY" --cert "$CERT" --out "$OUT" "$WORK/aligned.apk"
"$JAVA" -jar "$APKSIGNER_JAR" verify --print-certs "$OUT" | head -4

# The articles really are in there. An APK that built and carries no article is an app
# that opens empty, and it looks exactly like an app that works.
APK_ARTICLES=$(unzip -l "$OUT" | grep -c 'assets/help/.*\.md' || true)
printf 'articles in the APK: %s\n' "$APK_ARTICLES"
[ "$APK_ARTICLES" -eq "$ARTICLE_COUNT" ] || {
    printf 'build-aopchelp-apk: the APK carries %s articles and the source has %s\n' \
        "$APK_ARTICLES" "$ARTICLE_COUNT" >&2
    exit 1
}

printf 'built %s\n' "$OUT"
sha256sum "$OUT"
