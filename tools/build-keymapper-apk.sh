#!/usr/bin/env bash
# Build the Games Manager APK without Soong, for fast app-only iteration.
#
# The shipping path is ./build.sh android, and that is the path that matters. This script
# exists because that path takes tens of minutes even when only the app changed, and the
# app is where the iteration happens: the editor, the picker, the overlay.
#
# It does the same five steps a Soong android_app does, with the same tools:
#
#   1. aapt2 compile + link   -- the resources, the manifest, and R.java
#   2. kotlinc                -- the screens, against the tree's own Compose prebuilts
#   3. javac                  -- the engine, the wire format and the overlay
#   4. d8                     -- the classes to classes.dex
#   5. zipalign + apksigner   -- the signature
#
# And one more, which Soong does for it: the app's own native library is built with the
# tree's own clang and packed into the APK.
#
# The Compose libraries are the tree's own prebuilts, and their closure is the tree's own
# module graph (tools/compose-closure.py), so this cannot link a different set from the one
# Soong links. They are code AND resources: their resources are linked as static libraries,
# which is what gives the libraries their own R classes inside the APK.
#
# The result installs with `adb install -r` because it carries the platform certificate:
# the app's hidden API access and its signature permissions (FILTER_EVENTS,
# REAL_GET_TASKS, SYSTEM_ALERT_WINDOW) all follow from that signature, not from being in
# /system/priv-app.
#
# SIGNING
# -------
# The system build signs with the **platform key**, because the mapper's framework calls sit
# behind a signature permission that only the platform certificate can hold. That key is
# public and shared: fine for a system image, and exactly what a store refuses -- Google
# rejects apps signed with the AOSP test keys, because anyone can sign one.
#
# A release build signs with a key of the developer's own:
#
#   ./tools/build-keymapper-apk.sh --release [output.apk]
#
# The keystore is created on first use, outside the repository -- it is a key, and keys do
# not get committed -- and its location and password can be overridden with
# AOPC_KEYMAPPER_KEYSTORE and AOPC_KEYMAPPER_KEYSTORE_PASSWORD.
#
# The trade-off a release build carries, and it is not a small one: **a release copy cannot
# be the mapper.** The framework's calls are behind the platform signature, so a copy signed
# with a developer's key is refused them and the app says so on screen. What a release copy
# still does is everything that needs no framework: the game list, the presets, the layout
# editor, the on-screen keys' look. The mapper itself is the system build.
#
# What this does NOT do: it does not produce the image. The app still has to go through
# ./build.sh android to be in a flashable image. Use it to test the app on a device that
# already has the app installed.
#
# Usage:
#   ./tools/build-keymapper-apk.sh [--release] [output.apk]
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
KEYTOOL="$AOSP/prebuilts/jdk/jdk21/linux-x86/bin/keytool"
FW_JAR="$AOSP/out/soong/.intermediates/frameworks/base/framework-minus-apex/android_common/jarjar/turbine/framework.jar"
PUB_JAR="$AOSP/prebuilts/sdk/current/public/android.jar"
FW_RES="$AOSP/out/target/product/aopc/system/framework/framework-res.apk"
KEY="$AOSP/build/target/product/security/platform.pk8"
CERT="$AOSP/build/target/product/security/platform.x509.pem"

# The version of the app already in the image. An update must not be a downgrade, or the
# install is refused with INSTALL_FAILED_VERSION_DOWNGRADE.
VERSION_CODE="${VERSION_CODE:-37}"
# The name the owner sees in the app's own information: the first release of the Games
# Manager. The code stays where it is: an update must not be a downgrade.
VERSION_NAME="${VERSION_NAME:-0.1 Beta}"

APP="aopc-keymapper/app/src/main"
APP_PKG_DIR="com/aopc/keymapper"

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
    androidx.compose.material3_material3
    # Material's own icon set, the CORE one: the Device Manager's page draws with it.
    # The app module's static_libs names it too, and the two lists have to agree --
    # the typecheck script's list is the same one.
    androidx.compose.material_material-icons-core
    androidx.compose.runtime_runtime
    androidx.compose.ui_ui
    androidx.core_core-ktx
    androidx.lifecycle_lifecycle-runtime-ktx
    androidx.recyclerview_recyclerview
    androidx.savedstate_savedstate
)

RELEASE=0
while [ $# -gt 0 ]; do
    case "$1" in
        --release) RELEASE=1; shift ;;
        -h|--help) sed -n '2,60p' "$0"; exit 0 ;;
        *) break ;;
    esac
done
OUT="${1:-$X86_ROOT/out/aopc-keymapper/GamesManager.apk}"
if [ "$RELEASE" -eq 1 ]; then
    OUT="$X86_ROOT/out/aopc-keymapper/GamesManager-release.apk"
fi

for f in "$AAPT2" "$JAVAC" "$KOTLINC" "$COMPOSE_PLUGIN" "$D8" "$ZIPALIGN" "$APKSIGNER_JAR" \
        "$JAVA" "$FW_JAR" "$PUB_JAR" "$FW_RES" "$KEY" "$CERT"; do
    [ -e "$f" ] || { printf 'build-keymapper-apk: missing %s\n' "$f" >&2; exit 1; }
done

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
mkdir -p "$WORK/gen" "$WORK/kt" "$WORK/classes" "$WORK/dex" "$(dirname "$OUT")"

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

# The app's assets -- the built-in identity profiles -- go in as assets, and
# aapt2's -A takes a directory.  The directory is only there when the app has
# one, and aapt2's own wording for a missing directory is not worth reading.
ASSETS_ARG=()
if [ -d assets ]; then
    ASSETS_ARG=(-A assets)
fi

"$AAPT2" link -o "$WORK/unsigned.apk" -I "$FW_RES" --manifest AndroidManifest.xml \
    --java "$WORK/gen" --min-sdk-version 31 --target-sdk-version 36 \
    --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
    "${ASSETS_ARG[@]}" "$WORK/res.zip" "${LIB_APKS[@]}"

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
mkdir -p "$WORK/libr"
LIB_RJAVA=()
while read -r rjava; do
    LIB_RJAVA+=("$rjava")
done < <(find "$WORK/gen" -name 'R.java' ! -path "$WORK/gen/$APP_PKG_DIR/*")
if [ "${#LIB_RJAVA[@]}" -gt 0 ]; then
    "$JAVAC" -nowarn -d "$WORK/libr" -cp "$FW_JAR:$PUB_JAR:$WORK/gen:$WORK/kt:$COMPOSE_CP" \
        "${LIB_RJAVA[@]}"
fi

printf '==> native library\n'
# The app's own native library: the model, the wire format and the arithmetic.
#
# The shipping path builds it with Soong, as the module libaopc_keymapper. Here it is built
# with the tree's own clang against the NDK sysroot that Soong generated, so the app-only
# iteration does not need a full build -- and the library that goes into the APK is the same
# source the shipping path compiles.
#
# The sysroot is Soong's output: out/soong/ndk/sysroot. Without it there is nothing to link
# an app's native code against, and the message says so rather than failing on a missing
# header.
CLANG_DIR=""
for candidate in "$AOSP"/prebuilts/clang/host/linux-x86/clang-*; do
    [[ -x "$candidate/bin/clang" ]] && CLANG_DIR="$candidate"
done
[ -n "$CLANG_DIR" ] || { printf 'build-keymapper-apk: no clang in %s\n' \
    "$AOSP/prebuilts/clang/host/linux-x86" >&2; exit 1; }
SYSROOT="$AOSP/out/soong/ndk/sysroot"
[ -d "$SYSROOT/usr/include" ] || { printf 'build-keymapper-apk: no NDK sysroot at %s\n' \
    "$SYSROOT" >&2; printf 'build-keymapper-apk: build it once with the tree (m libaopc_keymapper)\n' >&2; exit 1; }
mkdir -p "$WORK/lib/x86_64"
# The library is C, so the C compiler of the tree's clang is the one that builds it: an app's
# library cannot use the C++ runtime on this tree, and a C library needs nothing but libc
# and libm. The libm is for one function: the curve that turns Panda's pointer-speed
# offset into the multiplier it means.
"$CLANG_DIR/bin/clang" --target=x86_64-linux-android31 --sysroot="$SYSROOT" \
    -shared -fPIC -O2 -std=c11 -Wall -Wextra -Wl,--no-undefined -lm \
    -o "$WORK/lib/x86_64/libaopc_keymapper.so" \
    "$X86_ROOT/$APP/cpp/aopc_model.c" "$X86_ROOT/$APP/cpp/jni_bridge.c"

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
# The app's own native library: the model, the wire format and the arithmetic. It goes in
# lib/<abi>/, which is where the app's System.loadLibrary looks for it.
( cd "$WORK" && zip -q -X "$WORK/with-dex.apk" lib/x86_64/libaopc_keymapper.so )
# The coroutines' service registrations: the files that name the factories the coroutines
# load at run time. Without them Dispatchers.Main has no factory, and the app dies on the
# first coroutine it starts.
( cd "$COROUTINES_ANDROID/resources" && zip -q -X "$WORK/with-dex.apk" \
    'META-INF/services/kotlinx.coroutines.internal.MainDispatcherFactory' \
    'META-INF/services/kotlinx.coroutines.CoroutineExceptionHandler' )
"$ZIPALIGN" -f -p 4 "$WORK/with-dex.apk" "$WORK/aligned.apk"

printf '==> sign\n'
if [ "$RELEASE" -eq 1 ]; then
    # A key of the developer's own. It is created outside the repository on first use: it is
    # a key, and a key does not get committed.
    KEYSTORE="${AOPC_KEYMAPPER_KEYSTORE:-$HOME/.config/aopc/keymapper-release.jks}"
    STORE_PASS="${AOPC_KEYMAPPER_KEYSTORE_PASSWORD:-aopc-keymapper}"
    KEY_ALIAS="${AOPC_KEYMAPPER_KEY_ALIAS:-keymapper}"
    if [ ! -f "$KEYSTORE" ]; then
        mkdir -p "$(dirname "$KEYSTORE")"
        "$KEYTOOL" -genkeypair -v -keystore "$KEYSTORE" -storetype PKCS12 \
            -alias "$KEY_ALIAS" -keyalg RSA -keysize 4096 -validity 10950 \
            -storepass "$STORE_PASS" -keypass "$STORE_PASS" \
            -dname "CN=Games Manager, OU=AOPC, O=AOSP-PC, L=Unknown, ST=Unknown, C=US" \
            >/dev/null
        printf 'created the release keystore at %s\n' "$KEYSTORE"
        printf 'keep it out of the repository, and keep a copy: a store upload key that is lost\n'
        printf 'is an app that can never be updated again.\n'
    fi
    "$JAVA" -jar "$APKSIGNER_JAR" sign \
        --ks "$KEYSTORE" --ks-pass "pass:$STORE_PASS" --key-pass "pass:$STORE_PASS" \
        --ks-key-alias "$KEY_ALIAS" \
        --min-sdk-version 21 \
        --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
        --out "$OUT" "$WORK/aligned.apk"
    # The app's own minSdk is 31, and for that a v3 signature is enough -- so `verify` with
    # no arguments reports only v3 and it looks like v1 and v2 are missing. They are in the
    # file: `verify --min-sdk-version 21` shows all three, which is what a store wants.
    "$JAVA" -jar "$APKSIGNER_JAR" verify --min-sdk-version 21 --print-certs "$OUT" | head -6
else
    "$JAVA" -jar "$APKSIGNER_JAR" sign --key "$KEY" --cert "$CERT" --out "$OUT" "$WORK/aligned.apk"
fi
"$JAVA" -jar "$APKSIGNER_JAR" verify --print-certs "$OUT" | head -4
if [ "$RELEASE" -eq 1 ]; then
    printf 'note: this copy is signed with a developer key, so the framework calls behind the\n'
    printf 'platform signature permission are refused to it. It is the launcher and the\n'
    printf 'presets; the mapper is the system build.\n'
fi

printf '==> %s\n' "$OUT"
