#!/usr/bin/env bash
# Build the Games Manager's own test harness without Soong, and run it on the device.
#
# The harness is an app of its own (com.aopc.keymapper.tests) that carries its own copy of the
# classes under test and reports to logcat under the tag AopcMapperTest. Soong builds it with
# `m GamesManagerTest`, but that is a full Soong build for six classes of pure Kotlin, and the
# app-only path (tools/build-keymapper-apk.sh) exists for exactly the same reason: the
# iteration is in the app, and the image build takes tens of minutes for an app-only change.
#
# This does the same steps a Soong android_app does, with the same tools:
#
#   1. aapt2 link       -- the manifest; the harness carries no resources of its own
#   2. kotlinc          -- the classes under test, the tests and JUnit4, against platform_apis
#   3. clang            -- the app's own native library, which the model under test calls into
#   4. d8               -- the classes to classes.dex, JUnit4 and hamcrest included
#   5. zipalign + apksigner -- the signature
#
# The source list is the module's own: tools/host-tests/list-module-srcs.py reads it out of
# the harness module's Android.bp, so the three builds of the harness (Soong, the host runner
# and this one) cannot drift apart. It was a separate copy here until 2026-11-15, and it had
# already drifted: the module was Java until that day, and this script still named the .java
# files, so it could not build at all.
#
# The native library is not optional here. The model under test is the model's own C code
# (NativeModel calls into it), so a harness without the library fails every test that touches
# the model -- which is most of them.
#
# usage:
#   ./tools/build-keymapper-tests.sh              # build, install and run
#   ./tools/build-keymapper-tests.sh --build-only # build only
#   ./tools/build-keymapper-tests.sh --engine     # run the live engine test as root
#
# --engine runs the free-look toggle test as a program, under app_process, as root.
# The engine's calls are behind FILTER_EVENTS, a signature permission that this tree grants
# to a SYSTEM app; the harness is a data app, so inside the harness's own process the call
# is refused and the test is skipped. A root shell passes the framework's permission check
# for uid 0, so the same code runs for real there.
#
# The engine maps the window that has the FOCUS, so the harness's own activity has to be in
# front when this runs -- which it is, because the JUnit harness is started just above and
# stays on top. If the test says "the focused window is not the harness's", something else
# took the focus; that is the engine's rule and the test is reporting it, not failing.
#
# The result is read from logcat:
#
#   adb logcat -d -s AopcMapperTest
#
# and the report is on the device's screen as well, so a run can be read without a host.
set -euo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$X86_ROOT"

info() { printf '%s==>%s %s\n' "$B" "$N" "$*"; }
ok()   { printf '%s  ok%s %s\n' "$G" "$N" "$*"; }
warn() { printf '%swarn%s %s\n' "$Y" "$N" "$*" >&2; }
die()  { printf '%sfail%s %s\n' "$R" "$N" "$*" >&2; exit 1; }
B=$'\033[1m'; G=$'\033[32m'; Y=$'\033[33m'; R=$'\033[31m'; N=$'\033[0m'

AOSP="$X86_ROOT/android_17"
AAPT2="$AOSP/out/host/linux-x86/bin/aapt2"
JAVAC="$AOSP/prebuilts/jdk/jdk21/linux-x86/bin/javac"
JAVA="$AOSP/prebuilts/jdk/jdk21/linux-x86/bin/java"
KOTLINC="$AOSP/external/kotlinc/bin/kotlinc"
D8="$AOSP/prebuilts/cmdline-tools/tools/bin/d8"
ZIPALIGN="$AOSP/prebuilts/build-tools/linux-x86/bin/zipalign"
APKSIGNER_JAR="$AOSP/prebuilts/sdk/tools/linux/lib/apksigner.jar"
FW_JAR="$AOSP/out/soong/.intermediates/frameworks/base/framework-minus-apex/android_common/jarjar/turbine/framework.jar"
PUB_JAR="$AOSP/prebuilts/sdk/current/public/android.jar"
FW_RES="$AOSP/out/target/product/aopc/system/framework/framework-res.apk"
KEY="$AOSP/build/target/product/security/platform.pk8"
CERT="$AOSP/build/target/product/security/platform.x509.pem"
JUNIT="$AOSP/prebuilts/devtools/tools/lib/junit-4.12.jar"
HAMCREST="$AOSP/prebuilts/devtools/tools/lib/hamcrest-core-1.3.jar"
KOTLIN_STDLIB="$AOSP/external/kotlinc/lib/kotlin-stdlib.jar"
SYSROOT="$AOSP/out/soong/ndk/sysroot"

APP="$X86_ROOT/aopc-keymapper/app"
OUT="$X86_ROOT/out/aopc-keymapper/GamesManagerTest.apk"

RUN=1
ENGINE=0
case "${1:-}" in
    --build-only) RUN=0; shift ;;
    --engine) ENGINE=1; shift ;;
    -h|--help) sed -n '2,60p' "$0"; exit 0 ;;
esac

for f in "$AAPT2" "$JAVA" "$KOTLINC" "$D8" "$ZIPALIGN" "$APKSIGNER_JAR" "$KOTLIN_STDLIB" \
        "$FW_JAR" "$PUB_JAR" "$FW_RES" "$KEY" "$CERT" "$JUNIT" "$HAMCREST"; do
    [ -e "$f" ] || die "missing $f"
done

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
mkdir -p "$WORK/classes" "$WORK/dex" "$WORK/lib/x86_64" "$(dirname "$OUT")"

info "manifest"
"$AAPT2" link -o "$WORK/unsigned.apk" -I "$FW_RES" --manifest "$APP/tests/AndroidManifest.xml" \
    --min-sdk-version 31 --target-sdk-version 36 --version-code 1 --version-name 1

# The classes under test and the tests: the module's own list.
info "sources"
SRCS=()
while IFS= read -r src; do
    SRCS+=("$APP/$src")
done < <(python3 "$X86_ROOT/tools/host-tests/list-module-srcs.py")
[ "${#SRCS[@]}" -gt 0 ] || die "the module's source list is empty"
"$KOTLINC" -nowarn -jvm-target 17 -classpath "$FW_JAR:$PUB_JAR:$JUNIT:$HAMCREST" \
    -d "$WORK/classes" "${SRCS[@]}"

info "native library"
# The app's own native library: the model, the wire format and the arithmetic. It is C, so
# the C compiler of the tree's clang builds it, and it goes into lib/x86_64/, which is where
# System.loadLibrary looks for it.
CLANG_DIR=""
for candidate in "$AOSP"/prebuilts/clang/host/linux-x86/clang-*; do
    [[ -x "$candidate/bin/clang" ]] && CLANG_DIR="$candidate"
done
[ -n "$CLANG_DIR" ] || die "no clang in $AOSP/prebuilts/clang/host/linux-x86"
[ -d "$SYSROOT/usr/include" ] || die "no NDK sysroot at $SYSROOT (build it once with the tree)"
# The libm is for one function in the model: the curve that turns Panda's
# pointer-speed offset into the multiplier it means (exp2).  Without it the link fails
# with "undefined symbol: exp2" -- and the app's own build has carried the -lm since
# the curve was added, so the two scripts must agree.
"$CLANG_DIR/bin/clang" --target=x86_64-linux-android31 --sysroot="$SYSROOT" \
    -shared -fPIC -O2 -std=c11 -Wall -Wextra -Wl,--no-undefined -lm \
    -o "$WORK/lib/x86_64/libaopc_keymapper.so" \
    "$APP/src/main/cpp/aopc_model.c" "$APP/src/main/cpp/jni_bridge.c"

info "dex"
# The Kotlin standard library goes in with the classes. Soong adds it to any module with
# Kotlin sources; this script builds the APK itself, so it has to add it itself -- and
# without it the harness dies on the first Kotlin call with
#
#   ClassNotFoundException: Didn't find class "kotlin.jvm.internal.Intrinsics"
#
# which is 109 of 117 tests failing for a reason that has nothing to do with the code.
"$D8" --min-api 31 --output "$WORK/dex" --lib "$FW_JAR" \
    "$JUNIT" "$HAMCREST" "$KOTLIN_STDLIB" \
    $(find "$WORK/classes" -name '*.class')

info "package"
cp "$WORK/unsigned.apk" "$WORK/with-dex.apk"
# Every dex, not just the first: d8 writes more than one once the classes grow, and an APK
# that carries only the first is missing the rest of them -- a missing class at run time,
# with nothing in the build to say so.
( cd "$WORK/dex" && zip -q -X "$WORK/with-dex.apk" classes*.dex )
( cd "$WORK" && zip -q -X "$WORK/with-dex.apk" lib/x86_64/libaopc_keymapper.so )
"$ZIPALIGN" -f -p 4 "$WORK/with-dex.apk" "$WORK/aligned.apk"

info "sign"
"$JAVA" -jar "$APKSIGNER_JAR" sign --key "$KEY" --cert "$CERT" --out "$OUT" "$WORK/aligned.apk"
ok "$OUT"

if [ "$RUN" -eq 0 ]; then
    exit 0
fi

# The port is on wifi and its address comes from the AP's DHCP server, so it moves; the
# helper holds the candidate list and resolves the address that answers.
. "$X86_ROOT/tools/port-device.sh"
export ADB_SERIAL="${ADB_SERIAL:-$(port_serial)}"
# Every adb call names the device.
#
# The port is not the only thing that can be attached: a phone on USB answers adb too
# (measured 2026-11-22), and then a bare `adb install` stops with "more than one
# device/emulator" -- or, if it is lucky enough to pick one, it installs the harness on
# the phone instead of on the port. The serial is the port's, and every call carries it.
ADB=(adb -s "$ADB_SERIAL")
adb connect "$ADB_SERIAL" >/dev/null 2>&1 || true
"${ADB[@]}" wait-for-device

info "install"
"${ADB[@]}" install -r "$OUT"

info "run"
"${ADB[@]}" logcat -c -s AopcMapperTest 2>/dev/null || true
"${ADB[@]}" shell am start -n com.aopc.keymapper.tests/com.aopc.keymapper.MapperTestActivity >/dev/null
sleep 5
"${ADB[@]}" logcat -d -s AopcMapperTest | tail -60

if [ "$ENGINE" -eq 1 ]; then
    info "the live engine test, as root"
    # Root, because the framework's permission check passes for uid 0. The harness's own
    # process is a data app, and this tree grants FILTER_EVENTS to a system app, so the
    # same check is skipped in there.
    "${ADB[@]}" root >/dev/null 2>&1 || true
    sleep 2
    "${ADB[@]}" wait-for-device
    # The APK is what was built, and the runtime reads the classes out of it. The dex
    # files go too, for a runtime that will not read an APK.
    "${ADB[@]}" push "$OUT" /data/local/tmp/GamesManagerTest.apk >/dev/null
    DEXPATH=""
    for dex in "$WORK/dex"/classes*.dex; do
        name="$(basename "$dex")"
        "${ADB[@]}" push "$dex" "/data/local/tmp/$name" >/dev/null
        DEXPATH="$DEXPATH:/data/local/tmp/$name"
    done
    DEXPATH="${DEXPATH#:}"

    # The app's own native library goes next to the dex files, and the run is given the
    # directory as its library path.
    #
    # An app finds its own library because the app's nativeLibraryDir is in the linker's
    # search path. A program under app_process has no app directory: the class loader finds
    # the classes in the APK, but the linker does not look inside the APK for the library,
    # so `System.loadLibrary` fails with "dlopen failed: library not found". The library is
    # pushed out of the APK and LD_LIBRARY_PATH points at it.
    "${ADB[@]}" push "$WORK/lib/x86_64/libaopc_keymapper.so" \
        /data/local/tmp/libaopc_keymapper.so >/dev/null

    status=0
    # Every live engine test, one program each. The list is here and not found by reflection
    # so that a test that is added is a test that runs.
    for test in com.aopc.keymapper.EngineToggleDeviceTest \
                com.aopc.keymapper.EnginePanRectDeviceTest; do
        info "$test"
        out="$("${ADB[@]}" shell "LD_LIBRARY_PATH=/data/local/tmp \
            CLASSPATH=/data/local/tmp/GamesManagerTest.apk app_process /system/bin \
            $test" 2>&1)" || status=$?
        printf '%s\n' "$out"
        # The dex files are the fallback, but only when the runtime would not read the APK.
        # A test that FAILED is a failed test, and running it again through the other path
        # would hide that behind a second copy of the same failure.
        if [ "$status" -ne 0 ] && printf '%s' "$out" | grep -qE 'ClassNotFoundException|Could not find'; then
            warn "the runtime would not read the APK; the dex files are tried instead"
            status=0
            out="$("${ADB[@]}" shell "LD_LIBRARY_PATH=/data/local/tmp \
                CLASSPATH=$DEXPATH app_process /system/bin \
                $test" 2>&1)" || status=$?
            printf '%s\n' "$out"
        fi
        if [ "$status" -ne 0 ]; then
            die "$test failed on the device"
        fi
    done
fi
