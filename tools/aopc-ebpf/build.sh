#!/usr/bin/env bash
# build.sh -- build the eBPF tracer and its user side on the host.
#
# Two artifacts, and neither of them is committed (the repository carries
# the source, not the binaries):
#
#   aopc-ebpf.o    the BPF program (clang, BPF target, with BTF so that
#                  bpftool can relocate the field offsets against the
#                  running kernel)
#   aopc-ebpf     the user side, statically linked: the port has no gcc
#                  and no package manager, and a static Linux x86_64
#                  binary runs on it
#
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail

unset -f grep egrep fgrep 2>/dev/null || true

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$HERE"

info() { printf '== %s\n' "$*"; }
ok()   { printf '   ok: %s\n' "$*"; }
die()  { printf '   die: %s\n' "$*" >&2; exit 1; }

command -v clang >/dev/null 2>&1 || die "clang is needed (BPF target)"
command -v gcc   >/dev/null 2>&1 || die "gcc is needed"

# The syscall numbers in the BPF program are a table like any other, and a
# table that drifts is a silent blind spot -- the failure the port's own
# tracer already had once.  So the numbers are checked against the host's
# own header here, and a mismatch is a build error.
UNISTD=/usr/include/asm/unistd_64.h
[ -r "$UNISTD" ] || die "no $UNISTD (the syscall table cannot be checked)"

check_nr() {
    local name="$1" want="$2"
    local got

    got="$(sed -n "s/^#define __NR_${name} *\([0-9]*\).*/\1/p" "$UNISTD" | head -1)"
    [ -n "$got" ] || die "no __NR_${name} in $UNISTD"
    [ "$got" = "$want" ] || die "__NR_${name} is $got, the tracer says $want"
}

while read -r name nr; do
    check_nr "$name" "$nr"
done <<'EOF'
open 2
stat 4
lstat 6
access 21
execve 59
truncate 76
rename 82
mkdir 83
rmdir 84
link 86
unlink 87
symlink 88
readlink 89
chmod 90
chown 92
mknod 133
utimes 235
openat 257
mkdirat 258
mknodat 259
fchownat 260
newfstatat 262
unlinkat 263
renameat 264
linkat 265
symlinkat 266
readlinkat 267
fchmodat 268
faccessat 269
utimensat 280
name_to_handle_at 303
execveat 322
statx 332
openat2 437
faccessat2 439
EOF
ok "the syscall table matches $UNISTD"

info "the offsets of the user's pt_regs"
python3 ptregs-offsets.py

info "the BPF program"
clang -target bpf -O2 -g -Wall -Wno-unused-function \
      -I. -c aopc-ebpf.bpf.c -o aopc-ebpf.o
ok "aopc-ebpf.o ($(stat -c%s aopc-ebpf.o) bytes)"

info "the user side"
# The bpf syscall's own structures are taken from the KERNEL TREE the port
# builds, not from the host's headers: the host's are older, and the
# union bpf_attr has grown since (the tracing link, for one, is not in
# them at all).
gcc -O2 -static -Wall -Wextra -Wno-unused-parameter -Wno-cpp \
    -I ../../linux/include/uapi -I ../../linux/arch/x86/include/uapi \
    -o aopc-ebpf aopc-ebpf.c
ok "aopc-ebpf ($(stat -c%s aopc-ebpf) bytes)"

info "done"
echo "   push aopc-ebpf.o and aopc-ebpf to the port, then run aopc-ebpf.sh there"
