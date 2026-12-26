#!/usr/bin/env bash
# Run the app's JUnit tests on the host JVM.
#
# Why: the app's harness is an app on the device (com.aopc.keymapper.tests) and this branch's
# device is not reachable, so the app's tests could not be run at all. This runs the same
# thirteen test classes with the same JUnit4 runner, without the device.
#
# What it needs that the device had:
#   org.json            -- the tree's own sources, libcore/json/src/main/java/org/json
#   android.view.KeyEvent -- a stand-in generated from the tree's own KeyEvent.java, because
#                            the platform answers through a native call that the SDK stub jar
#                            cannot answer (android_view_KeyEvent.cpp -> KeyEvent::getLabel)
#   the app's own native library -- built for the host here, because the model under test
#                            calls into it (NativeModel). The core is plain C with no Android
#                            in it, and only jni_bridge.c knows what a JNIEnv is.
#   the platform's Context, Resources and PackageManager -- stand-ins, so that the app's own
#                            Profiles and Catalog can be driven with the app's own shipped
#                            catalogue. The one test that needs them runs on the host only:
#                            the device harness is a different package with no resources, so
#                            it cannot carry Catalog.kt at all.
#
# What it does NOT change: the classes under test, the test classes, the assertions, and the
# JUnit runner are the app's own. A failure here is a failure on the device too.
#
# The module is Kotlin (since 2026-11-15), so the app's classes and the tests are compiled
# by the tree's own kotlinc and the Java parts -- the KeyEvent stand-in and the runner -- by
# javac, against the Kotlin classes.
#
# usage: run-host-tests.sh [TEST_CLASS ...]   (default: all thirteen)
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
JSON_SRC="$AOSP/libcore/json/src/main/java/org/json"
APP="$ROOT/aopc-keymapper/app"

for f in "$JAVAC" "$JAVA" "$KOTLINC" "$KOTLIN_STDLIB" "$PUB_JAR" "$JUNIT" "$HAMCREST" "$JSON_SRC/JSONObject.java"; do
    [ -e "$f" ] || { echo "missing $f" >&2; exit 1; }
done

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
mkdir -p "$WORK/classes" "$WORK/ktclasses" "$WORK/harness" "$WORK/stubs" "$WORK/framework" \
         "$WORK/framework-classes" "$WORK/framework2" "$WORK/framework2-classes"

# The annotations the org.json sources carry. They are CLASS-retention markers, so the JVM
# never loads them; the compiler needs them on the classpath and nothing else does.
mkdir -p "$WORK/stubs/android/annotation" "$WORK/stubs/android/compat/annotation" \
         "$WORK/stubs/libcore/util"
cat > "$WORK/stubs/android/annotation/SystemApi.java" <<'EOF'
package android.annotation;
import java.lang.annotation.*;
@Retention(RetentionPolicy.CLASS)
@Target({ElementType.TYPE, ElementType.METHOD, ElementType.CONSTRUCTOR, ElementType.FIELD,
        ElementType.PACKAGE})
public @interface SystemApi {
    int client() default 0;
    interface Client {
        int MODULE_LIBRARIES = 1;
        int MODULE_SYSTEM_SERVICES = 2;
        int MODULE_PLATFORM = 3;
        int OTHER = 4;
    }
}
EOF
cat > "$WORK/stubs/android/compat/annotation/UnsupportedAppUsage.java" <<'EOF'
package android.compat.annotation;
import java.lang.annotation.*;
@Retention(RetentionPolicy.CLASS)
public @interface UnsupportedAppUsage { String message() default ""; }
EOF
cat > "$WORK/stubs/libcore/util/NonNull.java" <<'EOF'
package libcore.util;
import java.lang.annotation.*;
@Retention(RetentionPolicy.CLASS)
@Target({ElementType.METHOD, ElementType.PARAMETER, ElementType.FIELD, ElementType.LOCAL_VARIABLE,
        ElementType.TYPE_USE})
public @interface NonNull {}
EOF
cat > "$WORK/stubs/libcore/util/Nullable.java" <<'EOF'
package libcore.util;
import java.lang.annotation.*;
@Retention(RetentionPolicy.CLASS)
@Target({ElementType.METHOD, ElementType.PARAMETER, ElementType.FIELD, ElementType.LOCAL_VARIABLE,
        ElementType.TYPE_USE})
public @interface Nullable {}
EOF

# The framework's task list, for the host.
#
# RunningTasks -- the class under test -- asks the framework for the running tasks, and
# that call is a hidden API: android.app.ActivityTaskManager, its service interface, and
# the task info the app reads. A host JVM has no framework, so the four types are stood
# in for here. The shapes are the tree's own (frameworks/base/core/java/android/app/
# ActivityTaskManager.java, IActivityTaskManager.aidl, ActivityManager.RunningTaskInfo
# and TaskInfo), and the stand-ins answer nothing: the host tests check the rule that
# says which task belongs to which game, and that rule is pure.
#
# They are compiled into their own directory and not into $WORK/classes, so they never
# meet the SDK stub jar's own android.app.ActivityManager on one classpath.
mkdir -p "$WORK/framework/android/app" "$WORK/framework/android/content" \
         "$WORK/framework/android/os"
cat > "$WORK/framework/android/content/ComponentName.java" <<'EOF'
package android.content;

/** A host-side stand-in for the platform's android.content.ComponentName. */
public class ComponentName {

    private final String mPackage;

    public ComponentName(String pkg, String cls) {
        mPackage = pkg;
    }

    public String getPackageName() {
        return mPackage;
    }
}
EOF
cat > "$WORK/framework/android/os/RemoteException.java" <<'EOF'
package android.os;

/** A host-side stand-in for the platform's android.os.RemoteException. */
public class RemoteException extends Exception {

    public RemoteException() {
        super();
    }

    public RemoteException(String message) {
        super(message);
    }
}
EOF
cat > "$WORK/framework/android/app/ActivityManager.java" <<'EOF'
package android.app;

import android.content.ComponentName;

/** A host-side stand-in for the platform's android.app.ActivityManager. */
public class ActivityManager {

    /** The fields of the platform's RunningTaskInfo that the app reads. */
    public static class RunningTaskInfo {
        public ComponentName topActivity;
        public ComponentName baseActivity;
        public ComponentName origActivity;
        public boolean isFocused;
        public int taskId;
    }
}
EOF
cat > "$WORK/framework/android/app/ActivityTaskManager.java" <<'EOF'
package android.app;

import android.os.RemoteException;
import java.util.List;

/**
 * A host-side stand-in for the platform's android.app.ActivityTaskManager: the hidden API
 * the app asks for the running tasks.
 */
public final class ActivityTaskManager {

    private ActivityTaskManager() {}

    /** The service interface the platform's getService() hands out. */
    public interface IActivityTaskManager {
        List<ActivityManager.RunningTaskInfo> getTasks(int maxNum, boolean filterOnlyVisibleRecents,
                boolean keepIntentExtra, int displayId) throws RemoteException;
    }

    public static IActivityTaskManager getService() {
        throw new UnsupportedOperationException("the host has no framework");
    }
}
EOF

# The catalogue's stand-ins, for the host.
#
# The auto-add's guard is the one decision in this app that cannot be read and believed:
# it decides whether a game keeps the controls the catalogue gave it, and getting it wrong
# takes eight working controls away from the player. The plan called it a read-check --
# "not reachable from the host JVM" -- and that was wrong. It IS reachable: the app's own
# Profiles and Catalog, with the platform stubbed and the app's own shipped keymaps.json
# read as the catalogue. That is the shipping logic with the platform replaced, not a mock
# of it.
#
# So these stand-ins are the platform, and the test drives the real thing:
#
#   android.content.Context           the files directory, the resources, the packages
#   android.content.SharedPreferences the slot the player chose
#   android.content.res.Resources     the shipped catalogue, read as a raw resource
#   android.content.pm.PackageManager the installed packages
#   android.content.pm.ApplicationInfo one of them
#   android.util.Log                  the log
#   android.os.SystemProperties       the port's verbose switch
#   com.aopc.keymapper.R              the generated R, with raw.keymaps in it
#
# They are compiled into their own directory and not into $WORK/classes, so they never meet
# the SDK stub jar's own android.content.Context on one classpath.
#
# They are also why Catalog.kt and Profiles.kt are NOT in the harness module's source list
# (aopc-keymapper/app/Android.bp). The module is an app with a different package and no
# resource_dirs, so it has no raw.keymaps and no com.aopc.keymapper.R -- Catalog.kt could
# not be compiled there. They are added to the Kotlin sources below instead, and the test
# that uses them runs on the host only.
mkdir -p "$WORK/framework2/android/content/pm" "$WORK/framework2/android/content/res" \
         "$WORK/framework2/android/os" "$WORK/framework2/android/util" \
         "$WORK/framework2/com/aopc/keymapper"
cat > "$WORK/framework2/android/content/Context.java" <<'EOF'
package android.content;

import android.content.pm.PackageManager;
import android.content.res.Resources;
import java.io.File;

/**
 * A host-side stand-in for the platform's android.content.Context.
 *
 * <p>It says what the test tells it to say: the files directory, the resources and the
 * packages. The default constructor is the empty one, for the cases that do not care.
 */
public class Context {

    public static final int MODE_PRIVATE = 0;

    private final File mFiles;
    private final Resources mResources;
    private final PackageManager mPackageManager;

    public Context() {
        this(new File("."), new Resources(), new PackageManager());
    }

    public Context(File files, Resources resources, PackageManager packageManager) {
        mFiles = files;
        mResources = resources;
        mPackageManager = packageManager;
    }

    public File getFilesDir() { return mFiles; }
    public Resources getResources() { return mResources; }
    public PackageManager getPackageManager() { return mPackageManager; }
    public SharedPreferences getSharedPreferences(String name, int mode) {
        return new SharedPreferences();
    }
}
EOF
cat > "$WORK/framework2/android/content/SharedPreferences.java" <<'EOF'
package android.content;

import java.util.HashMap;
import java.util.Map;

/** A host-side stand-in for the platform's android.content.SharedPreferences. */
public class SharedPreferences {

    private final Map<String, Object> m = new HashMap<String, Object>();

    public String getString(String key, String def) {
        Object v = m.get(key);
        return v instanceof String ? (String) v : def;
    }

    public boolean getBoolean(String key, boolean def) {
        Object v = m.get(key);
        return v instanceof Boolean ? (Boolean) v : def;
    }

    public Editor edit() { return new Editor(); }

    public class Editor {
        public Editor putString(String key, String value) { m.put(key, value); return this; }
        public Editor putBoolean(String key, boolean value) { m.put(key, value); return this; }
        public void apply() { }
    }
}
EOF
cat > "$WORK/framework2/android/content/res/Resources.java" <<'EOF'
package android.content.res;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * A host-side stand-in for the platform's android.content.res.Resources.
 *
 * <p>It serves one raw resource: the file the test hands it, which is the app's own
 * shipped catalogue.
 */
public class Resources {

    private final File mRaw;

    public Resources() {
        this(null);
    }

    public Resources(File raw) {
        mRaw = raw;
    }

    public InputStream openRawResource(int id) {
        if (mRaw == null) {
            throw new IllegalStateException("the test must say what this resource holds");
        }
        try {
            return new FileInputStream(mRaw);
        } catch (IOException e) {
            throw new IllegalStateException("the raw resource cannot be read: " + e);
        }
    }
}
EOF
cat > "$WORK/framework2/android/content/pm/PackageManager.java" <<'EOF'
package android.content.pm;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A host-side stand-in for the platform's android.content.pm.PackageManager.
 *
 * <p>It reports the packages the test says are installed.
 */
public class PackageManager {

    private final List<String> mPackages;

    public PackageManager() {
        this(Collections.<String>emptyList());
    }

    public PackageManager(List<String> packages) {
        mPackages = packages;
    }

    public List<ApplicationInfo> getInstalledApplications(int flags) {
        List<ApplicationInfo> out = new ArrayList<ApplicationInfo>();
        for (String pkg : mPackages) {
            ApplicationInfo info = new ApplicationInfo();
            info.packageName = pkg;
            out.add(info);
        }
        return out;
    }
}
EOF
cat > "$WORK/framework2/android/content/pm/ApplicationInfo.java" <<'EOF'
package android.content.pm;

/** A host-side stand-in for the platform's android.content.pm.ApplicationInfo. */
public class ApplicationInfo {

    public String packageName;
    public int flags;

    // The platform's own numbers (frameworks/base/core/java/android/content/pm/
    // ApplicationInfo.java: FLAG_SYSTEM is 1<<0 and FLAG_UPDATED_SYSTEM_APP is 1<<7).
    // They are copied and not invented: the rule that reads them has to read the same
    // bits the framework sets, or the host suite would check a rule the device does not
    // have.
    public static final int FLAG_SYSTEM = 1 << 0;
    public static final int FLAG_UPDATED_SYSTEM_APP = 1 << 7;
}
EOF
cat > "$WORK/framework2/android/util/Log.java" <<'EOF'
package android.util;

/** A host-side stand-in for the platform's android.util.Log. */
public class Log {

    public static int v(String tag, String msg) { return 0; }
    public static int d(String tag, String msg) { return 0; }
    public static int i(String tag, String msg) { return 0; }
    public static int w(String tag, String msg) { return 0; }
    public static int e(String tag, String msg) { return 0; }
}
EOF
cat > "$WORK/framework2/android/os/SystemProperties.java" <<'EOF'
package android.os;

/** A host-side stand-in for the platform's android.os.SystemProperties. */
public class SystemProperties {

    public static boolean getBoolean(String key, boolean def) { return def; }
    public static String get(String key, String def) { return def; }
}
EOF
cat > "$WORK/framework2/com/aopc/keymapper/R.java" <<'EOF'
package com.aopc.keymapper;

/**
 * A host-side stand-in for the generated R class.
 *
 * <p>Only raw.keymaps is here: it is the one the catalogue reads, and the harness has no
 * resources of its own.
 */
public final class R {

    public static final class raw {
        public static final int keymaps = 1;
    }
}
EOF

# The shim has to be built before the app's classes: they see android.view.KeyEvent.
bash "$HERE/gen-keyevent-shim.sh" >/dev/null

# The module's own source list, read once.
python3 "$HERE/list-module-srcs.py" > "$WORK/srcs.list"

# The device-only tests are not compiled on the host: they need the framework's own
# engine, and there is no engine on a host JVM. The harness's activity names them
# though, so the activity cannot be compiled without them either -- so a compile-time
# stand-in is generated for each, the way the annotations above are.
#
# The convention is the file's name: tests/<Name>DeviceTest.kt holds the class
# <Name>DeviceTest. A file that does not follow it fails to compile here, which is the
# point: a test that only ever runs on the device must still be checked on every build.
while IFS= read -r src; do
    case "$src" in
        tests/*DeviceTest.kt)
            cls="$(basename "$src" .kt)"
            mkdir -p "$WORK/stubs/com/aopc/keymapper"
            cat > "$WORK/stubs/com/aopc/keymapper/$cls.java" <<EOF
package com.aopc.keymapper;

/** A compile-time stand-in: the real class needs the engine, and a host has none. */
public final class $cls {}
EOF
            ;;
    esac
done < "$WORK/srcs.list"

echo "==> compiling org.json and the annotations"
find "$WORK/stubs" "$JSON_SRC" -name '*.java' > "$WORK/json.list"
"$JAVAC" -nowarn -d "$WORK/classes" @"$WORK/json.list"

echo "==> compiling the task list's framework stand-ins"
find "$WORK/framework" -name '*.java' > "$WORK/framework.list"
"$JAVAC" -nowarn -d "$WORK/framework-classes" @"$WORK/framework.list"

echo "==> compiling the catalogue's framework stand-ins"
find "$WORK/framework2" -name '*.java' > "$WORK/framework2.list"
"$JAVAC" -nowarn -d "$WORK/framework2-classes" @"$WORK/framework2.list"

echo "==> compiling the app's Kotlin classes and the tests"
# The source list is the module's own: tools/host-tests/list-module-srcs.py reads it out
# of the harness module's Android.bp. A second copy of that list is a second thing to
# forget -- and it was: the module was missing the two files the drirc tests name, and
# nothing said so, because the harness is only built when someone asks for it by name.
KTSRCS=(
    # The KeyEvent stand-in is a Java source, and it is passed to kotlinc so the
    # compiler can read the signatures the Kotlin calls. It is compiled to a class
    # by javac further down.
    "$HERE/shim/android/view/KeyEvent.java"
)
while IFS= read -r src; do
    case "$src" in
        tests/MapperTestActivity.kt) continue ;;   # the device harness; it needs an Activity
        tests/*DeviceTest.kt) continue ;;           # the live engine tests; there is no engine on a host
    esac
    KTSRCS+=("$APP/$src")
done < "$WORK/srcs.list"
# The catalogue's own files. They cannot be in the harness module's list -- the module has
# no resources and a package of its own, so Catalog.kt's R.raw.keymaps would not resolve
# there -- so they are named here, with the test that drives them.
KTSRCS+=(
    "$APP/src/main/java/com/aopc/keymapper/AopcLog.kt"
    "$APP/src/main/java/com/aopc/keymapper/Catalog.kt"
    "$APP/src/main/java/com/aopc/keymapper/Profiles.kt"
    "$HERE/com/aopc/keymapper/ProfilesGuardTest.kt"
)
"$KOTLINC" -nowarn -jvm-target 17 \
    -classpath "$WORK/classes:$WORK/framework-classes:$WORK/framework2-classes:$JUNIT:$HAMCREST" \
    -d "$WORK/ktclasses" "${KTSRCS[@]}"

echo "==> compiling the KeyEvent stand-in and the runner against them"
"$JAVAC" -nowarn -d "$WORK/classes" -cp "$WORK/classes:$WORK/ktclasses:$JUNIT:$HAMCREST" \
    "$HERE/shim/android/view/KeyEvent.java" "$HERE/com/aopc/keymapper/HostTestRunner.java"

echo "==> compiling the device harness (it needs an Activity, so it does not run here)"
# The harness that runs on the device is compiled here so that a change to it is caught
# without a device: it is the one file of the harness that the run below cannot cover.
# The SDK's android.jar is enough for it: it is the Activity, the Log and the TextView.
# The classes it names but does not run -- the device-only tests -- are on the classpath
# as the stand-ins generated above.
"$KOTLINC" -nowarn -jvm-target 17 \
    -classpath "$WORK/framework-classes:$PUB_JAR:$JUNIT:$HAMCREST:$WORK/ktclasses:$WORK/classes" \
    -d "$WORK/harness" "$APP/tests/MapperTestActivity.kt"

echo "==> building the app's own native library for the host"
# The core is plain C with no Android in it, and only jni_bridge.c knows what a
# JNIEnv is -- so the same two sources the APK ships build here, against the JDK's
# own jni.h.
JDK_HOME="$AOSP/prebuilts/jdk/jdk21/linux-x86"
CLANG="$(command -v clang || true)"
if [ -z "$CLANG" ]; then
    echo "no clang on PATH: the native library cannot be built, and the tests that call" >&2
    echo "into it will fail" >&2
    exit 1
fi
"$CLANG" -shared -fPIC -O2 -std=c11 -Wall \
    -I"$JDK_HOME/include" -I"$JDK_HOME/include/linux" \
    -o "$WORK/libaopc_keymapper.so" \
    "$APP/src/main/cpp/aopc_model.c" "$APP/src/main/cpp/jni_bridge.c" -lm

# The Mesa probe: Mesa's own drirc parser, built for the host.
#
# The drirc tests in DricMesaTest put the app's file through Mesa's parser, so that
# the app's model of Mesa's rules is checked against Mesa. The probe needs Mesa's
# sources, which are in the fetched tree; without the tree the tests are skipped
# rather than passed, and the runner says so.
PROBE_DIR="${TMPDIR:-/tmp}/aopc-dric-probe"
if [ -n "${AOPC_MESA_PROBE:-}" ]; then
    echo "==> using the Mesa drirc probe at $AOPC_MESA_PROBE"
elif [ -d "$ROOT/android_17/external/mesa3d/src/util" ]; then
    echo "==> building the Mesa drirc probe"
    # The probe MUST build here.  Without the tree the tests are skipped and the
    # runner says so; with the tree and a broken build they were skipped too, and
    # the suite said OK while the drirc checks never ran (measured 2026-11-29:
    # the probe did not build, twelve tests were skipped, and the app's drirc
    # writer had drifted from Mesa's own option without a word).  A skipped check
    # says nothing, so a build that cannot be done is a failure here.
    if ! AOPC_MESA_PROBE="$(bash "$HERE/build-dric-probe.sh" "$PROBE_DIR")"; then
        echo "the Mesa drirc probe could not be built -- the drirc tests would be" >&2
        echo "skipped, and a skipped check says nothing about the file" >&2
        exit 1
    fi
    export AOPC_MESA_PROBE
else
    echo "==> no Mesa tree, so the drirc tests that need Mesa's parser are skipped"
fi

echo "==> building the identity table test"
# The reader of the port's identity table is bionic's own file, and it is
# compiled for the host here and driven against a fixture.  The table's edge
# cases -- an entry that does not fit, a file that is cut -- are the ones that
# decide whether the port is detected, and a device cannot produce them on
# demand.  A build that cannot be done is a failure here: a skipped check
# says nothing.
if ! bash "$HERE/build-identity-test.sh"; then
    echo "the identity table test could not be built, or it failed" >&2
    exit 1
fi

echo "==> running"
# The catalogue the app ships, handed to the test that drives the real Profiles and the
# real Catalog. The path is absolute so the test does not have to guess the working
# directory.
"$JAVA" -Djava.library.path="$WORK" \
    -Daopc.catalogue="$APP/src/main/res/raw/keymaps.json" \
    -Daopc.port.drirc="$ROOT/android_17/device/aopc/aopc/drirc/drirc" \
    -Daopc.identity.table="$ROOT/android_17/device/aopc/aopc/identity/identity.env" \
    -Daopc.identities="$APP/src/main/assets/identities" \
    -cp "$WORK/classes:$WORK/framework-classes:$WORK/framework2-classes:$WORK/ktclasses:$JUNIT:$HAMCREST:$KOTLIN_STDLIB" \
    com.aopc.keymapper.HostTestRunner "$@"