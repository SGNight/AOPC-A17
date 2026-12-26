#!/usr/bin/env bash
#
# test-identity-reader.sh -- the identity reader, on the host.
#
# The reader parses two flat files and answers a property lookup. It is the one
# piece of new logic in bionic that can be tested without a device, so it is the
# one piece that is.
#
set -euo pipefail

unset -f grep egrep fgrep 2>/dev/null || true

ROOT="${AOPC_PORT_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}"
cd "$ROOT"

info() { printf '  \033[0;36m==>\033[0m %s\n' "$*"; }
ok()   { printf '  \033[0;32m  ok\033[0m %s\n' "$*"; }
die()  { printf '  \033[0;31m  !!\033[0m %s\n' "$*" >&2; exit 1; }

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

cat > "$WORK/identity.env" <<'EOF'
ro.product.cpu.abi=arm64-v8a
absent.ro.arch
ro.dalvik.vm.native.bridge=0
EOF

cat > "$WORK/identity.apps" <<'EOF'
# the packages that carry the identity
com.activision.callofduty.shooter
EOF

cat > "$WORK/test.cpp" <<'EOF'
#include <cstdio>
#include <cstring>
#include <string>
#include "private/aopc_identity.h"

int failures = 0;

void check(bool condition, const char* what) {
    if (condition) {
        std::printf("ok   %s\n", what);
    } else {
        std::printf("FAIL %s\n", what);
        failures++;
    }
}

int main() {
    /*
     * The parent loads the list and the table, before the fork.  The child
     * arms itself with its own name.
     */
    aopc_identity_refresh();

    /* A package that is not listed loads nothing. */
    aopc_identity_arm("com.example.not");
    check(!aopc_identity_armed(), "a package that is not listed is not armed");
    check(aopc_identity_lookup("ro.product.cpu.abi") == nullptr,
          "an unarmed process has no table");

    /* The listed package is armed and the table answers. */
    aopc_identity_arm("com.activision.callofduty.shooter");
    check(aopc_identity_armed(), "a listed package is armed");
    check(aopc_identity_lookup("ro.product.cpu.abi") != nullptr &&
          std::strcmp(aopc_identity_lookup("ro.product.cpu.abi"), "arm64-v8a") == 0,
          "the table's value answers");
    check(aopc_identity_lookup("ro.dalvik.vm.native.bridge") != nullptr &&
          std::strcmp(aopc_identity_lookup("ro.dalvik.vm.native.bridge"), "0") == 0,
          "the second value answers");
    check(aopc_identity_absent("ro.arch"), "an absent entry is absent");
    check(aopc_identity_lookup("ro.arch") == nullptr, "an absent entry has no value");
    check(aopc_identity_lookup("ro.not.in.the.table") == nullptr,
          "a name the table does not have has no value");
    check(!aopc_identity_absent("ro.not.in.the.table"),
          "a name the table does not have is not absent");

    /* A secondary process of a listed package is the same package. */
    aopc_identity_arm("com.activision.callofduty.shooter:remote");
    check(aopc_identity_armed(), "a secondary process of a listed package is armed");

    /* And a package that is not listed is not, even after one that was. */
    aopc_identity_arm("com.example.not");
    check(!aopc_identity_armed(),
          "a package that is not listed is not armed after a listed one");

    /* A process without a name carries no identity. */
    aopc_identity_arm(nullptr);
    check(!aopc_identity_armed(), "a process without a name is not armed");

    /*
     * The child does no I/O: the list and the table are the ones the parent
     * loaded, so the arming still works when the files are gone.  This is the
     * invariant that keeps the child out of the allocator and the loader lock.
     */
    std::remove((std::string(AOPC_IDENTITY_DIR) + "/identity.apps").c_str());
    std::remove((std::string(AOPC_IDENTITY_DIR) + "/identity.env").c_str());
    aopc_identity_arm("com.activision.callofduty.shooter");
    check(aopc_identity_armed(), "the child arms without reading the files");
    check(aopc_identity_lookup("ro.product.cpu.abi") != nullptr,
          "the table answers without reading the files");

    return failures == 0 ? 0 : 1;
}
EOF

# The reader is bionic's own file, and bionic's headers are not the host's:
# the reader includes <sys/system_properties.h> and <async_safe/log.h>, which
# live in the tree, and <android/log.h> and <stdatomic.h>, which do not
# compile on the host as they are.
#
# So the test builds a small stand-in tree:
#
#   stub/android/log.h    the log priorities, and nothing else
#   stub/stdatomic.h      the C11 atomic names over the host's <atomic>
#   stub/sys/cdefs.h      the host's cdefs, plus the three spellings bionic
#                         has and the host does not
#   inc/sys/system_properties.h
#                         bionic's own header, COPIED as it is
#
# The property header is copied and not retyped: the reader's descriptor is
# sized by its constants (PROP_VALUE_MAX, PROP_NAME_MAX), and a stand-in that
# said something else would be a test of the stand-in.
mkdir -p "$WORK/stub/android" "$WORK/stub/sys" "$WORK/stub/bits" "$WORK/inc/sys"

cat > "$WORK/stub/android/log.h" <<'EOF'
/*
 * A host stand-in for Android's <android/log.h>.
 *
 * The reader logs through async_safe and not through this header, so only the
 * priorities are needed here.
 */
#ifndef AOPC_IDENTITY_TEST_ANDROID_LOG_H_
#define AOPC_IDENTITY_TEST_ANDROID_LOG_H_

#define ANDROID_LOG_DEBUG 3
#define ANDROID_LOG_INFO 4
#define ANDROID_LOG_WARN 5
#define ANDROID_LOG_ERROR 6

#endif
EOF

cat > "$WORK/stub/stdatomic.h" <<'EOF'
/*
 * A host stand-in for bionic's <stdatomic.h>.
 *
 * Bionic's own tests for clang's __has_feature, so it cannot be used here.
 *
 * The reader's descriptor carries its serial in an atomic and writes it with
 * "serial = static_cast<atomic_uint_least32_t>(value)", which libc++ takes
 * (the port's build) and libstdc++ does not -- libstdc++ deletes the copy
 * assignment and picks it over the integral one.  The stand-in is the C11
 * type as it is on this target: an integer, which is what an atomic integer
 * is here.
 */
#ifndef AOPC_IDENTITY_TEST_STDATOMIC_H_
#define AOPC_IDENTITY_TEST_STDATOMIC_H_

#include <stdint.h>

typedef uint_least32_t atomic_uint_least32_t;

#endif
EOF

cat > "$WORK/stub/sys/cdefs.h" <<'EOF'
/*
 * A host stand-in for bionic's <sys/cdefs.h>.
 *
 * The host's own cdefs comes first, and then the three spellings that
 * bionic's headers use and the host does not have: the nullability
 * annotations (clang only), the availability guard, and the printf format
 * attribute.
 */
#ifndef AOPC_IDENTITY_TEST_SYS_CDEFS_H_
#define AOPC_IDENTITY_TEST_SYS_CDEFS_H_

#include_next <sys/cdefs.h>

/* bionic's property header uses __unused as a PARAMETER NAME, because
 * bionic defines it as an attribute and the host does not define it at all:
 * the host reads two names where bionic reads one. */
#undef __unused
#define __unused

#ifndef _Nonnull
#define _Nonnull
#endif
#ifndef _Nullable
#define _Nullable
#endif
#ifndef __BIONIC_AVAILABILITY_GUARD
#define __BIONIC_AVAILABILITY_GUARD(api_level) 0
#endif
#ifndef __printflike
#define __printflike(fmt, args) __attribute__((__format__(__printf__, fmt, args)))
#endif

#endif
EOF

cp android_17/bionic/libc/include/sys/system_properties.h "$WORK/inc/sys/"

# The property header includes <bits/timespec.h>, which is bionic's own and
# which the host has no counterpart for -- the host's struct timespec lives in
# <time.h>.  So the stand-in is the host's own: the reader only declares a
# function that takes a `struct timespec*`, and the host's is the same struct.
cat > "$WORK/stub/bits/timespec.h" <<'EOF'
/*
 * A host stand-in for bionic's <bits/timespec.h>.
 *
 * Bionic keeps the struct in a header of its own so that a program can have
 * the timespec without the whole of <time.h>.  The host has no such header,
 * and its struct timespec is the same one -- so this is the host's <time.h>
 * and nothing else.
 */
#ifndef AOPC_IDENTITY_TEST_BITS_TIMESPEC_H_
#define AOPC_IDENTITY_TEST_BITS_TIMESPEC_H_

#include <time.h>

#endif
EOF

# async_safe is bionic's own and has no host counterpart.  The reader logs
# through it, so the test needs one that links.
cat > "$WORK/async_safe_stub.cpp" <<'EOF'
#include <cstdarg>
#include <cstdio>

extern "C" int async_safe_format_log(int priority, const char* tag, const char* fmt, ...) {
    va_list ap;
    va_start(ap, fmt);
    std::fprintf(stderr, "[%d/%s] ", priority, tag);
    std::vfprintf(stderr, fmt, ap);
    std::fprintf(stderr, "\n");
    va_end(ap);
    return 0;
}
EOF

info "compiling the reader for the host"
# The frame limit is bionic's own: libc is compiled with a 2 KB stack frame
# limit, and a reader that puts a file-sized buffer on the stack is a build
# error there that only the multi-minute build would find.  It is caught here
# in a second instead.
c++ -Wall -Wextra -Werror -Wframe-larger-than=2048 -std=c++17 \
    -DAOPC_IDENTITY_DIR="\"$WORK\"" \
    -I "$WORK/stub" \
    -I "$WORK/inc" \
    -I android_17/bionic/libc \
    -I android_17/bionic/libc/async_safe/include \
    -o "$WORK/test" \
    android_17/bionic/libc/system_properties/aopc_identity.cpp \
    "$WORK/async_safe_stub.cpp" \
    "$WORK/test.cpp" \
    || die "the reader does not compile"

info "running the reader's test"
"$WORK/test" || die "the reader's test failed"
ok "the reader reads the table and answers"
