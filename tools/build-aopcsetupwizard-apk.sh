#!/usr/bin/env bash
# Build the AOPC Setup Wizard APK without Soong, for fast app-only iteration.
#
# The shipping path is ./build.sh android, and that is the path that matters. This script
# exists because that path rebuilds the tree even when only the app changed, and the
# app is where the iteration happens: the five screens and the writes.
#
# It does the same steps a Soong android_app does, with the same tools:
#
#   1. aapt2 compile + link   -- the resources, the manifest, the assets and R.java
#   2. kotlinc                -- the screens and the model, against the tree's Compose
#   3. javac                  -- the R classes
#   4. d8                     -- the classes to classes.dex
#   5. zipalign + apksigner   -- the signature
#
# The Compose libraries are the tree's own prebuilts, and their closure is the tree's own
# module graph (tools/compose-closure.py), so this cannot link a different set from the one
# Soong links. They are code AND resources: their resources are linked as static libraries,
# which is what gives the libraries their own R classes inside the APK.
#
# The classpath is the FRAMEWORK jar, not the public SDK: the wizard reaches into hidden
# APIs (the keyboard layout override, the system locale, the window manager service), and
# the public android.jar does not carry them. The app is signed with the platform key, so
# the hidden API enforcement leaves it alone -- the same signature the image's copy carries.
#
# The wallpapers are the one thing that is not in the app's own tree: they are images, and
# no binary belongs in git. They are copied in from aopc-wallpapers/ here and by
# tools/stage-aopcsetupwizard.sh at stage time, so the source of truth is the same file in
# both paths.
#
# The result installs with 'adb install -r' because it carries the platform certificate:
# the installed copy and the shipped one are then the same app to the framework, hidden API
# access and signature permissions included.
#
# What this does NOT do: it does not produce the image. The app still has to go through
# ./build.sh android to be in a flashable image.
#
# Usage:
#   ./tools/build-aopcsetupwizard-apk.sh [output.apk]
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

# The wizard's own version. It is a new app, so this is its first.
VERSION_CODE="${VERSION_CODE:-1}"
VERSION_NAME="${VERSION_NAME:-1.0}"

APP="aopc-setupwizard/app/src/main"
APP_PKG_DIR="com/aopc/setupwizard"

# The wallpapers: the port's own, in the tree's own picture directory. The app's tree has
# no images in it -- the staging script copies these in, and so does this script.
WALLPAPERS="$X86_ROOT/aopc-wallpapers/app/src/main/res/drawable-nodpi"

# The coroutines' Android half is source in the tree, not a prebuilt jar: two files that
# carry Dispatchers.Main. The tree builds them into a module; here they are compiled with
# the app's own Kotlin, and their service registration -- the file that tells the
# coroutines which factory to load -- has to go into the APK beside them.
COROUTINES_ANDROID="$AOSP/external/kotlinx.coroutines/ui/kotlinx-coroutines-android"

# The tree's Compose modules, and everything they pull in. The list is the app module's own
# static_libs (aopc-setupwizard/app/Android.bp), so the two cannot disagree.
COMPOSE_MODULES=(
    androidx.activity_activity
    androidx.activity_activity-compose
    androidx.compose.foundation_foundation
    androidx.compose.material3_material3
    androidx.compose.material_material-icons-core
    androidx.compose.runtime_runtime
    androidx.compose.ui_ui
    androidx.core_core-ktx
    androidx.lifecycle_lifecycle-runtime-ktx
    androidx.savedstate_savedstate
)

OUT="${1:-$X86_ROOT/out/aopc-setupwizard/AopcSetupWizard.apk}"

for f in "$AAPT2" "$JAVAC" "$KOTLINC" "$COMPOSE_PLUGIN" "$D8" "$ZIPALIGN" "$APKSIGNER_JAR" \
        "$JAVA" "$FW_JAR" "$PUB_JAR" "$FW_RES" "$KEY" "$CERT"; do
    [ -e "$f" ] || { printf 'build-aopcsetupwizard-apk: missing %s
' "$f" >&2; exit 1; }
done

# The wallpapers are the wizard's content: an APK without them offers no wallpaper, and
# the screen that offers one is empty without saying so.
[ -f "$WALLPAPERS/bg2.jpg" ] || { printf 'build-aopcsetupwizard-apk: no %s
' \
    "$WALLPAPERS/bg2.jpg" >&2; exit 1; }
[ -f "$WALLPAPERS/bg_light.jpg" ] || { printf 'build-aopcsetupwizard-apk: no %s
' \
    "$WALLPAPERS/bg_light.jpg" >&2; exit 1; }

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
mkdir -p "$WORK/gen" "$WORK/kt" "$WORK/classes" "$WORK/dex" "$WORK/libr" "$WORK/assets/wallpapers" \
    "$(dirname "$OUT")"

cd "$X86_ROOT/$APP"

printf '==> resources
'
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

# The wallpapers go in as ASSETS: aapt2's -A takes the directory, and the wizard reads
# them with AssetManager at run time.
cp "$WALLPAPERS/bg2.jpg" "$WORK/assets/wallpapers/dark.jpg"
cp "$WALLPAPERS/bg_light.jpg" "$WORK/assets/wallpapers/light.jpg"

"$AAPT2" link -o "$WORK/unsigned.apk" -I "$FW_RES" --manifest AndroidManifest.xml \
    --java "$WORK/gen" --min-sdk-version 31 --target-sdk-version 36 \
    --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
    -A "$WORK/assets" \
    "$WORK/res.zip" "${LIB_APKS[@]}"

printf '==> sources
'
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

printf '==> dex
'
"$D8" --min-api 31 --output "$WORK/dex" --lib "$FW_JAR" \
    $(find "$WORK/classes" -name '*.class') \
    $(find "$WORK/kt" -name '*.class') \
    $(find "$WORK/libr" -name '*.class') \
    $(python3 "$X86_ROOT/tools/compose-closure.py" --extract "${COMPOSE_MODULES[@]}")

printf '==> package
'
cp "$WORK/unsigned.apk" "$WORK/with-dex.apk"
# Every dex, not just the first: the Compose closure is big enough that d8 writes more than
# one, and an APK that carries only the first is missing the app's own classes.
( cd "$WORK/dex" && zip -q -X "$WORK/with-dex.apk" classes*.dex )
# The coroutines' service registrations: the files that name the factories the coroutines
# load at run time. Without them Dispatchers.Main has no factory, and the app dies on the
# first coroutine it starts -- and Compose starts one as soon as it draws.
( cd "$COROUTINES_ANDROID/resources" && zip -q -X "$WORK/with-dex.apk" \
    'META-INF/services/kotlinx.coroutines.internal.MainDispatcherFactory' \
    'META-INF/services/kotlinx.coroutines.CoroutineExceptionHandler' )
"$ZIPALIGN" -f -p 4 "$WORK/with-dex.apk" "$WORK/aligned.apk"

printf '==> sign
'
# The platform key, the same one the image's copy carries: the installed copy and the
# shipped one are then the same app to the framework, hidden API access included.
"$JAVA" -jar "$APKSIGNER_JAR" sign --key "$KEY" --cert "$CERT" --out "$OUT" "$WORK/aligned.apk"
"$JAVA" -jar "$APKSIGNER_JAR" verify --print-certs "$OUT" | head -4

# The post-conditions. An APK that built and carries neither the app's own classes nor
# its wallpapers is an app that opens to an empty screen, and it looks exactly like an app
# that works.
APK_DEX=$(unzip -l "$OUT" | grep -c 'classes.*\.dex' || true)
APK_WALLPAPERS=$(unzip -l "$OUT" | grep -c 'assets/wallpapers/.*\.jpg' || true)
printf 'dex files in the APK: %s, wallpapers in the APK: %s
' "$APK_DEX" "$APK_WALLPAPERS"
[ "$APK_DEX" -ge 1 ] || {
    printf 'build-aopcsetupwizard-apk: the APK carries no dex
' >&2
    exit 1
}
[ "$APK_WALLPAPERS" -eq 2 ] || {
    printf 'build-aopcsetupwizard-apk: the APK carries %s wallpapers and there are 2
' \
        "$APK_WALLPAPERS" >&2
    exit 1
}

printf 'built %s
' "$OUT"
sha256sum "$OUT"
