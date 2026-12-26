#!/usr/bin/env bash
# Build the drirc probe: Mesa's own drirc parser, compiled for the host.
#
# Why: the app writes a drirc and the question that matters is not "is the XML well
# formed" but "is this what Mesa will read". The only honest way to answer that is to let
# Mesa read it, so this compiles src/util/xmlconfig.c from the tree and links it with the
# few files it needs.
#
# The build is a plain host build of Mesa's util sources, not the cross build: the cross
# build links against bionic (__errno, __android_log_write, __system_property_get) and
# cannot be linked on glibc.
#
# usage: build-dric-probe.sh [output-dir]
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
MESA="$ROOT/android_17/external/mesa3d"
OUT="${1:-${TMPDIR:-/tmp}/aopc-dric-probe}"

if [ ! -d "$MESA/src/util" ]; then
    echo "no Mesa tree at $MESA -- run ./build.sh sync first" >&2
    exit 1
fi

mkdir -p "$OUT"

# expat's configuration header, written here rather than taken from the cross build, so
# that this build needs nothing but Mesa's sources.
cat > "$OUT/expat_config.h" <<'EOF'
#ifndef EXPAT_CONFIG_H
#define EXPAT_CONFIG_H 1
#define BYTEORDER 1234
#define HAVE_ARC4RANDOM
#define HAVE_ARC4RANDOM_BUF
#define HAVE_DLFCN_H
#define HAVE_FCNTL_H
#define HAVE_GETPAGESIZE
#define HAVE_GETRANDOM
#define HAVE_INTTYPES_H
#define HAVE_MEMORY_H
#define HAVE_MMAP
#define HAVE_STDINT_H
#define HAVE_STDLIB_H
#define HAVE_STRINGS_H
#define HAVE_STRING_H
#define HAVE_SYSCALL_GETRANDOM
#define HAVE_SYS_STAT_H
#define HAVE_SYS_TYPES_H
#define HAVE_UNISTD_H
#define PACKAGE "expat"
#define PACKAGE_NAME "expat"
#define PACKAGE_STRING "expat"
#define PACKAGE_TARNAME "expat"
#define PACKAGE_VERSION "2.5.0"
#define PACKAGE_VERSION_STRING "2.5.0"
#define PACKAGE_BUGREPORT "expat-bugs@libexpat.org"
#define XML_CONTEXT_BYTES 1024
#define XML_DTD 1
#define XML_GE 1
#define XML_NS 1
#endif
EOF

CFLAGS=(
    -std=c11 -O1 -g -D_GNU_SOURCE
    -DHAVE_ENDIAN_H -DHAVE_PTHREAD -DHAVE_SYSCONF=1 -DHAVE_FNMATCH=1
    -DHAVE_STRUCT_TIMESPEC -DHAVE_LINUX_FUTEX_H -DHAVE_DIRENT_D_TYPE
    # os_misc.c picks its memory-size branch on HAVE_SYSCONF && HAVE_SC_PHYS_PAGES,
    # and without the second one the Linux branch is compiled out and the file
    # fails with "#error unexpected platform in os_misc.c" (measured 2026-11-29:
    # the probe did not build, and the twelve drirc tests were SKIPPED -- the
    # suite still said OK, and the drift they were written to catch went unseen).
    -DHAVE_SC_PHYS_PAGES=1
    -DHAVE_POLL_H -DHAVE_SYS_INOTIFY_H -DHAVE_GETRANDOM -DHAVE_POSIX_FALLOCATE
    -DHAVE_MEMFD_CREATE -DHAVE_FLOCK -DHAVE_STRTOK_R -DHAVE_DLFCN_H
    -DWITH_XMLCONFIG=1
    -DDETECT_OS_ANDROID=0
    -DDATADIR='"/usr/share"'
    -DSYSCONFDIR='"/nonexistent-aopc-sysconf"'
    -I"$OUT"
    -I"$MESA/src" -I"$MESA/src/util" -I"$MESA/include"
    -I"$MESA/subprojects/expat-2.5.0/lib"
)

# Mesa's util sources the parser pulls in. The list is the parser's own dependency
# closure and nothing else: the point is to test the parser, not to build a driver.
SOURCES=(
    "$MESA/src/util/xmlconfig.c"
    # log.c holds mesa_log(), which xmlconfig.c calls for every option it
    # reads; without it the link fails with "undefined reference to mesa_log"
    # (measured 2026-11-29, the same broken build as above).
    "$MESA/src/util/log.c"
    "$MESA/src/util/os_misc.c"
    "$MESA/src/util/os_file.c"
    "$MESA/src/util/u_process.c"
    "$MESA/src/util/u_debug.c"
    "$MESA/src/util/u_math.c"
    "$MESA/src/util/u_string.c"
    "$MESA/src/util/u_thread.c"
    "$MESA/src/util/simple_mtx.c"
    "$MESA/src/util/u_call_once.c"
    "$MESA/src/util/u_cpu_detect.c"
    "$MESA/src/util/u_idalloc.c"
    "$MESA/src/util/half_float.c"
    "$MESA/src/util/softfloat.c"
    "$MESA/src/util/ralloc.c"
    "$MESA/src/util/hash_table.c"
    "$MESA/src/util/sparse_array.c"
    "$MESA/src/util/u_printf.c"
    "$MESA/src/util/blob.c"
    "$MESA/src/util/futex.c"
    "$HERE/dric_blake3_stub.c"
    "$MESA/subprojects/expat-2.5.0/lib/xmlparse.c"
    "$MESA/subprojects/expat-2.5.0/lib/xmltok.c"
    "$MESA/subprojects/expat-2.5.0/lib/xmltok_impl.c"
    "$MESA/subprojects/expat-2.5.0/lib/xmlrole.c"
    "$HERE/dric_probe.c"
)

OBJS=()
for src in "${SOURCES[@]}"; do
    obj="$OUT/$(basename "${src%.c}").o"
    OBJS+=("$obj")
    if [ -f "$obj" ] && [ "$obj" -nt "$src" ]; then
        continue
    fi
    # The SSE4.1 blake3 needs the instruction set it is written for; the rest of Mesa
    # picks it at run time.
    extra=()
    case "$(basename "$src")" in
        blake3_sse41.c) extra=(-msse4.1) ;;
    esac
    gcc "${CFLAGS[@]}" "${extra[@]}" -c "$src" -o "$obj"
done

gcc -o "$OUT/dric_probe" "${OBJS[@]}" -lpthread -ldl -lm
echo "$OUT/dric_probe"
