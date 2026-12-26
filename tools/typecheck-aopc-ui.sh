#!/usr/bin/env bash
# Typecheck the aopc-ui module with the same compiler, classpath and flags the
# build uses -- without running soong or ninja.
#
# ./tools/precheck.sh only *lints* Kotlin (balance, unused imports, resource
# references); it never compiles it. This does, in about ten seconds, so a type
# error in the shell does not have to wait for a full build to be found.
#
# It reads what the last build left behind:
#
#   out/soong/.intermediates/vendor/aopc/aopcui/app/AOPCUIShared/android_common/
#       kotlinc/classpath.rsp    the module's classpath, space separated
#       kotlinc-build.xml        the generated build file: the classpath as
#                                <classpath> entries, the module name and the
#                                source list
#       busybox/R.jar            the R class from the last build
#
# Two things need care:
#
#   * The classpath must come from -Xbuild-file, NOT -classpath. The .rsp holds
#     space-separated paths that Soong's GenKotlinBuildFileCmd turns into the
#     build file's <classpath> entries, and kotlinc never sees the .rsp.
#     Passing -classpath instead gives "unresolved reference 'android'".
#
#   * R.jar is a build artifact from the last build, so it does not know about
#     resources added since. A stub R is generated instead: every field the old
#     R.jar had, plus every resource the live resource files declare. A new
#     string therefore resolves -- and a misspelled one does not.
#
# The build file also lists the sources that were deleted since the last build,
# and those have to come out.
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT/android_17"

R=out/soong/.intermediates/vendor/aopc/aopcui/app/AOPCUIShared/android_common
RJAR="$R/busybox/R.jar"
STUB=/tmp/aopcui-rstub
OUT=/tmp/aopcui-kotlinc-out
COMPOSE=out/soong/.intermediates/external/kotlin-compose-compiler/kotlin-compose-compiler-hosted/linux_glibc_common/local-combined/kotlin-compose-compiler-hosted.jar

if [ ! -f "$R/kotlinc-build.xml" ] || [ ! -f "$RJAR" ]; then
    printf 'typecheck: no build output under %s -- run ./build.sh android once first\n' "$R" >&2
    exit 1
fi

# --- the R stub ------------------------------------------------------------
rm -rf "$STUB"; mkdir -p "$STUB/src/com/aopc/systemui" "$STUB/classes"

# The tree's JDK, not the host's: the host has no javap, and the tree's javac
# is the one that matches the classes the build made.
JAVAC=prebuilts/jdk/jdk21/linux-x86/bin/javac
[ -x "$JAVAC" ] || JAVAC=prebuilts/jdk/jdk8/linux-x86/bin/javac
if [ ! -x "$JAVAC" ]; then
    printf 'typecheck: no javac in the tree\n' >&2
    exit 1
fi
JAVAP="$(dirname "$JAVAC")/javap"
export JAVAP

python3 - "$RJAR" "$STUB/src/com/aopc/systemui/R.java" <<'PY'
import glob, os, re, subprocess, sys, zipfile

rjar, out = sys.argv[1], sys.argv[2]

# The types and fields the last build's R class had.
types = {}
with zipfile.ZipFile(rjar) as z:
    for entry in z.namelist():
        m = re.fullmatch(r'com/aopc/systemui/R\$([a-z_]+)\.class', entry)
        if m:
            types.setdefault(m.group(1), set())

for t in list(types):
    javap = os.environ.get('JAVAP', 'javap')
    out_text = subprocess.run([javap, '-cp', rjar, 'com.aopc.systemui.R$' + t],
                              capture_output=True, text=True).stdout
    for name in re.findall(r'^\s+public static (?:final )?int ([A-Za-z0-9_]+);', out_text, re.M):
        types[t].add(name)

# What the live resource files declare.
SRC = 'vendor/aopc/aopcui/app/src/main'
for f in (glob.glob(f'{SRC}/res/values/*.xml')
          + glob.glob(f'{SRC}/SystemUISharedRes/values/*.xml')):
    text = open(f, encoding='utf-8').read()
    for kind, name in re.findall(r'<(\w+)\s+name="([^"]+)"', text):
        types.setdefault(kind, set()).add(name)
    # <item name="X" type="id"/> declares an id, not a value of its own kind
    for name, kind in re.findall(r'<item\s+name="([^"]+)"\s+type="([^"]+)"', text):
        types.setdefault(kind, set()).add(name)

for d, kind in (('drawable', 'drawable'), ('layout', 'layout'), ('mipmap', 'mipmap'),
                ('xml', 'xml'), ('font', 'font')):
    p = f'{SRC}/res/{d}'
    if os.path.isdir(p):
        for f in glob.glob(f'{p}/*'):
            types.setdefault(kind, set()).add(os.path.splitext(os.path.basename(f))[0])

for f in glob.glob(f'{SRC}/res/layout/*.xml'):
    for name in re.findall(r'android:id="@\+id/([^"]+)"', open(f, encoding='utf-8').read()):
        types.setdefault('id', set()).add(name)

with open(out, 'w') as fh:
    fh.write('package com.aopc.systemui;\npublic final class R {\n')
    for t in sorted(types):
        fh.write(f'    public static final class {t} {{\n')
        for name in sorted(types[t]):
            fh.write(f'        public static final int {name} = 0;\n')
        fh.write('    }\n')
    fh.write('}\n')

print(f'typecheck: R stub has {len(types)} types and '
      f'{sum(len(v) for v in types.values())} fields')
PY

"$JAVAC" -nowarn -d "$STUB/classes" "$STUB/src/com/aopc/systemui/R.java" || exit 1

# --- the build file --------------------------------------------------------
# Take out the sources that were deleted since the last build, and point the
# output somewhere that is not the build's.
sed -e 's|outputDir="out/soong/.*/kotlinc/classes"|outputDir="/tmp/aopcui-kotlinc-out"|' \
    "$R/kotlinc-build.xml" > /tmp/aopcui-build.xml
while read -r src; do
    [ -n "$src" ] || continue
    if [ ! -f "$src" ]; then
        sed -i "\|<sources path=\"$src\"/>|d" /tmp/aopcui-build.xml
    fi
done < <(grep -o '<sources path="[^"]*"/>' "$R/kotlinc-build.xml" | sed 's|<sources path="||; s|"/>||')

# A file ADDED since the last build is not in that list, and -Xbuild-file is what
# hands kotlinc the sources: in that mode the files on the command line are ignored.
# So a new file was invisible here, and every reference to it failed to resolve.
# Add the ones that exist on disk but are not listed yet.
python3 - /tmp/aopcui-build.xml <<'PY'
import os, re, sys

path = sys.argv[1]
text = open(path, encoding='utf-8').read()
listed = set(re.findall(r'<sources path="([^"]*)"/>', text))

have = []
for dirpath, _, files in os.walk('vendor/aopc/aopcui/app/src/main/java'):
    for name in files:
        if name.endswith('.kt'):
            have.append(os.path.abspath(os.path.join(dirpath, name)))

missing = sorted(p for p in have if p not in listed)
if missing:
    add = ''.join('    <sources path="%s"/>\n' % p for p in missing)
    cut = text.rfind('</module>')
    text = text[:cut] + add + text[cut:]
    open(path, 'w', encoding='utf-8').write(text)
    print('typecheck: added %d source(s) that the last build did not know about' % len(missing))
PY

# --- the compile -----------------------------------------------------------
rm -rf "$OUT"; mkdir -p "$OUT"
CP="$STUB/classes:$(cat "$R/kotlinc/classpath.rsp")"
SRCS=$(find vendor/aopc/aopcui/app/src/main/java -name '*.kt' | sort)

# A dependency added since the last build is not on that classpath either: the
# classpath in the build file is a build behind. Add the header jar of every
# framework dependency the module declares, when the build has one -- a java
# library leaves a turbine jar behind, a kotlin one a kotlin_headers jar.
python3 - "$R/kotlinc/classpath.rsp" vendor/aopc/aopcui/app/Android.bp <<'PY' > /tmp/aopcui-extra-cp
import os, re, shutil, subprocess, sys, zipfile

rsp, bp = sys.argv[1], sys.argv[2]
on_cp = open(rsp, encoding='utf-8').read()
text = open(bp, encoding='utf-8').read()

# A Soong source module: "//path:name". The jar Soong compiles for it is what
# belongs on the classpath.
for path, name in re.findall(r'"//([^"]+):([A-Za-z0-9_.\-]+)"', text):
    base = os.path.join('out/soong/.intermediates', path, name, 'android_common')
    for kind in ('turbine', 'kotlin_headers'):
        jar = os.path.join(base, kind, name + '.jar')
        if os.path.exists(jar) and jar not in on_cp:
            print(jar)
            break

# A prebuilt module: a bare name in static_libs, an import of an AAR from the
# SDK's maven repository. The jar Soong would put on the classpath is only
# created when the module is BUILT, so before that build there is nothing to
# find -- and the code that needs it cannot be typechecked at all. The AAR's
# own classes.jar is the same bytecode, so it is extracted instead.
#
# The generated Android.bp beside the AAR declares the module's name, its aars
# and its own static_libs, so the prebuilt's prebuilt dependencies are found
# the same way and the whole closure is resolved.
PREBUILT_ROOT = 'prebuilts/sdk/current'
EXTRACT = '/tmp/aopcui-prebuilt-cp'

def bare_names(bp_text):
    out = set()
    for name in re.findall(r'"([A-Za-z0-9_.\-]+)"', bp_text):
        if '/' in name or name in ('SystemUISharedLib', 'kotlin-stdlib'):
            continue
        out.add(name)
    return out

def find_prebuilt(names):
    """One grep pass for every candidate, then the module name -> Android.bp map."""
    if not names:
        return {}
    pat = '|'.join(re.escape(n) for n in sorted(names))
    found = subprocess.run(
        ['grep', '-rlE', 'name: *"(' + pat + ')"', '--include=Android.bp', PREBUILT_ROOT],
        capture_output=True, text=True).stdout.split()
    by_name = {}
    for path in found:
        try:
            t = open(path, encoding='utf-8').read()
        except OSError:
            continue
        m = re.search(r'name:\s*"([^"]+)"', t)
        if m:
            by_name.setdefault(m.group(1), (path, t))
    return by_name

# A prebuilt's own static_libs can name further prebuilts, so the closure
# is walked: every prebuilt found contributes the prebuilts it needs.
resolved = {}
todo = sorted(n for n in bare_names(text) if n not in on_cp)
while todo:
    by_name = find_prebuilt(todo)
    todo = []
    for name, hit in sorted(by_name.items()):
        if name in resolved:
            continue
        path, t = hit
        resolved[name] = (path, t)
        todo.extend(n for n in bare_names(t) if n not in resolved and n not in on_cp)

os.makedirs(EXTRACT, exist_ok=True)
for name, hit in sorted(resolved.items()):
    if not hit:
        continue
    path, t = hit
    for aar in re.findall(r'"([^"]+\.aar)"', t):
        ap = os.path.join(os.path.dirname(path), aar)
        if not os.path.exists(ap):
            continue
        dest = os.path.join(EXTRACT, name + '.jar')
        if not os.path.exists(dest):
            with zipfile.ZipFile(ap) as z, open(dest, 'wb') as dst:
                with z.open('classes.jar') as src:
                    shutil.copyfileobj(src, dst)
        print(dest)
PY
EXTRA=$(tr '\n' ':' < /tmp/aopcui-extra-cp)
if [ -n "$EXTRA" ]; then
    CP="$CP:$EXTRA"
    printf 'typecheck: added %s dependency jar(s) the last build did not know about\n' \
        "$(tr ':' '\n' < /tmp/aopcui-extra-cp | grep -c .)"
fi

nice external/kotlinc/bin/kotlinc \
    -J-Xmx4G -J--add-opens=java.base/java.util=ALL-UNNAMED \
    -no-stdlib -no-jdk -jvm-target 21 \
    -Xsuppress-version-warnings -Xconsistent-data-class-copy-visibility -Xsam-conversions=class \
    -Xplugin="$COMPOSE" \
    -Xbuild-file=/tmp/aopcui-build.xml \
    -classpath "$CP" \
    -d "$OUT" \
    $SRCS 2>&1 | grep -vE "^WARNING|jansi|Unsafe|^warning: |^info: "
STATUS=${PIPESTATUS[0]}

if [ "$STATUS" -eq 0 ]; then
    printf 'typecheck: ok (%s class files)\n' "$(find "$OUT" -name '*.class' | wc -l | tr -d ' ')"
else
    printf 'typecheck: FAILED\n' >&2
fi
exit "$STATUS"
