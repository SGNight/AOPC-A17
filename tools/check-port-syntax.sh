#!/usr/bin/env bash
# check-port-syntax.sh -- every Kotlin and Java file the port touches must parse.
#
# The r2 build found a Kotlin file that did not parse: the rebase had put two
# of the port's new functions *inside* the functions they followed, and the
# closing braces that ended those functions went with them.  The compiler
# catches that, but a build cycle costs 24 minutes to hours, and it stops at
# the first file that fails.
#
# This is the cheap version of the same check: the tree's own kotlinc and
# javac parse the files without a classpath, so the only errors that can
# appear are the ones that are not about missing symbols -- the syntax errors.
# A file that parses is not proved to compile, but a file that does not parse
# cannot compile at all, and that is the class of damage a rebase does.
#
# Exit 0 = every file parses.  Exit 1 = a file does not parse.
set -uo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$X86_ROOT"

AOSP="$X86_ROOT/android_17"
KOTLINC="$AOSP/external/kotlinc/bin/kotlinc"
JAVAC="$AOSP/prebuilts/jdk/jdk21/linux-x86/bin/javac"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

info() { printf '  \033[0;36m%s\033[0;34m%s\033[0m\n' "$*"; }
ok()   { printf '  \033[0;32mok\033[0m   %s\n' "$*"; }
warn() { printf '  \033[0;33mwarn\033[0m %s\n' "$*"; }
die()  { printf '  \033[0;31mFAIL\033[0m %s\n' "$*" >&2; exit 1; }

# ---------------------------------------------------------------- the files ---
# The files the port's own series touches, in the tree they live in.
KT_FILES=()
JAVA_FILES=()

collect() {
    local tree="$1" file
    for file in "${@:2}"; do
        [[ -f "$tree/$file" ]] || continue
        case "$file" in
            *.kt)  KT_FILES+=("$tree/$file") ;;
            *.java) JAVA_FILES+=("$tree/$file") ;;
        esac
    done
}

# Every patch series: patches/android/<project path>/<file>.patch names files
# inside android_17/<project path>/, and the project path can be two or three
# directories deep.
while IFS= read -r patch; do
    rel="${patch#"$X86_ROOT"/patches/android/}"
    project="${rel%/*}"
    tree="$AOSP/$project"
    [[ -d "$tree" ]] || continue
    mapfile -t patched < <(
        grep -h '^diff --git ' "$patch" 2>/dev/null | sed 's|^diff --git a/[^ ]* b/||' | sort -u
    )
    [[ ${#patched[@]} -gt 0 ]] && collect "$tree" "${patched[@]}"
done < <(find "$X86_ROOT/patches/android" -name '*.patch' | sort)

# The port's own apps, which are staged into the tree but are not a series.
for app in aopc-ui aopc-keymapper aopc-help aopc-widgets aopc-build-tester; do
    [[ -d "$X86_ROOT/$app" ]] || continue
    while IFS= read -r file; do
        case "$file" in
            *.kt)   KT_FILES+=("$file") ;;
            *.java) JAVA_FILES+=("$file") ;;
        esac
    done < <(find "$X86_ROOT/$app" \( -name '*.kt' -o -name '*.java' \) | sort)
done

info "kotlin: ${#KT_FILES[@]} file(s), java: ${#JAVA_FILES[@]} file(s)"

# ------------------------------------------------------------------ kotlin ---
# The syntax errors, by the message the Kotlin compiler writes for them.
KT_SYNTAX='syntax error|unexpected tokens|expecting .}|missing .}|expecting member declaration|expecting an element|unexpected token|expected .}.|not applicable to .local (function|variable)|local function'

if [[ ${#KT_FILES[@]} -gt 0 ]]; then
    "$KOTLINC" -J-Xmx4g -nowarn -d "$WORK/kt" "${KT_FILES[@]}" > "$WORK/kt.log" 2>&1
    grep -E -i "error: .*($KT_SYNTAX)" "$WORK/kt.log" | grep -vE 'unresolved reference|cannot infer type|not enough information|argument type mismatch|overrides nothing|cannot access' \
        | sort -u > "$WORK/kt-syntax.txt" || true
    if [[ -s "$WORK/kt-syntax.txt" ]]; then
        printf '  \033[0;31mFAIL\033[0m kotlin: these files do not parse:\n' >&2
        sed 's/^/    /' "$WORK/kt-syntax.txt" >&2
        exit 1
    fi
    ok "kotlin: every file the port touches parses"
fi

# -------------------------------------------------------------------- java ---
# The syntax errors javac writes before it looks for a symbol.
if [[ ${#JAVA_FILES[@]} -gt 0 ]]; then
    # javac writes its argument file into the current directory when the
    # command line is too long, so it runs in the work directory.
    ( cd "$WORK" && "$JAVAC" -proc:none -nowarn -d "$WORK/java" "${JAVA_FILES[@]}" ) > "$WORK/java.log" 2>&1
    grep -E "error: (';' expected|class, interface, or enum expected|illegal start of|reached end of file while parsing|not a statement|<identifier> expected|')' expected|'\{' expected)" "$WORK/java.log" \
        | sort -u > "$WORK/java-syntax.txt" || true
    if [[ -s "$WORK/java-syntax.txt" ]]; then
        printf '  \033[0;31mFAIL\033[0m java: these files do not parse:\n' >&2
        sed 's/^/    /' "$WORK/java-syntax.txt" >&2
        exit 1
    fi
    ok "java: every file the port touches parses"
fi
