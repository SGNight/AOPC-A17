#!/usr/bin/env bash
# Build and run the mapper's own native library on the host.
#
# WHAT THIS IS. The app's model -- the wire format, the sensitivity model, the geometry --
# lives in aopc-keymapper/app/src/main/cpp/. That code is plain C++ with no Android and no
# JNI in it, so it can be compiled and run here, on the host, in a second.
#
# WHY IT MATTERS. The library is shipped inside the APK, and the shipping path for it is an
# Android build: tens of minutes, and a machine to reboot. This is the check that does not
# need any of that. A change to the model that moves a number fails here first.
#
# WHAT IT IS NOT. It does not check the JNI bridge (that needs the Android headers and the
# real library), and it does not check that the library is packaged into the APK. Those are
# the build's job.
#
# Usage: tools/test-keymapper-native.sh
set -euo pipefail
X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CXX="${CXX:-g++}"
CC="${CC:-gcc}"

SRC="$X86_ROOT/aopc-keymapper/app/src/main/cpp/aopc_model.c"
TEST="$X86_ROOT/aopc-keymapper/app/tests/native/aopc_model_test.cpp"

die() { printf 'test-keymapper-native: %s\n' "$*" >&2; exit 1; }
info() { printf '  \033[0;36m%s\033[0m\n' "$*"; }
ok() { printf '  \033[0;32m%s\033[0m\n' "$*"; }

command -v "$CXX" >/dev/null 2>&1 || die "no C++ compiler ($CXX)"
[[ -f "$SRC" ]] || die "missing $SRC"
[[ -f "$TEST" ]] || die "missing $TEST"

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

info "compiling the model"
# The core is C and the test is C++: the two are compiled by their own compilers and linked
# together, and the header's extern "C" guard is what makes that work.
"$CC" -std=c11 -Wall -Wextra -Werror -O1 -c -o "$WORK/aopc_model.o" "$SRC"
"$CXX" -std=c++17 -Wall -Wextra -Werror -O1 -o "$WORK/aopc_model_test" "$WORK/aopc_model.o" "$TEST"

info "running the model's own test"
"$WORK/aopc_model_test"
ok "the model computes what it should"
