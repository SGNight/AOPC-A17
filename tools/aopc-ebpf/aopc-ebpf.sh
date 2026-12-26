#!/usr/bin/env bash
# aopc-ebpf.sh -- the port's eBPF syscall tracer: load it, arm it, read it,
# take it away again.  This script runs ON THE PORT.
#
#   load            load the BPF program and pin it
#   attach          attach it to do_syscall_64 -- and leave nothing running
#   arm <uid>       trace only that uid (0 = every uid)
#   dump            print the records
#   reset           forget the records
#   status          what is armed
#   unload          unpin everything: the tracer leaves the kernel
#
# The objects live in /sys/fs/bpf/aopc.
#
# WHY IT IS WORTH THE TROUBLE: the port's other tracer (kernel/aopc_trace.c)
# is armed by the KERNEL COMMAND LINE, so every measurement wants a reboot,
# and it watches a fixed list of syscalls -- a list that was wrong once, and
# a wrong list reads as "the game never touches that path".  This one is
# armed at runtime and watches every syscall.
#
# AND WHY IT HIDES: it is kernel-side.  The app's /proc/self/status carries
# no TracerPid, its task state never becomes "t (tracing stop)", and the
# attachment outlives the process that made it -- so there is no process of
# ours for the app to find while it runs.
#
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail

DIR=/sys/fs/bpf/aopc
BIN=/data/local/tmp/aopc-ebpf
OBJ=/data/local/tmp/aopc-ebpf.o
TP=sys_enter

info() { printf '== %s\n' "$*"; }
ok()   { printf '   ok: %s\n' "$*"; }
die()  { printf '   die: %s\n' "$*" >&2; exit 1; }



case "${1:-}" in
load)
    mkdir -p "$DIR"
    bpftool prog load "$OBJ" "$DIR/ebpf" || die "the program did not load"
    "$BIN" pinmaps || die "the maps did not pin"
    ok "loaded and pinned"
    ;;
attach)
    "$BIN" attach "$TP" || die "the attach failed"
    ok "attached to the raw tracepoint $TP"
    ;;
arm)
    uid="${2:-0}"
    "$BIN" set "$uid" || die "arming failed"
    ;;
dump)
    "$BIN" dump
    ;;
reset)
    "$BIN" reset
    ;;
status)
    "$BIN" status
    ls -l "$DIR" 2>/dev/null || true
    ;;
unload)
    "$BIN" unload
    ok "unloaded"
    ;;
*)
    sed -n '2,18p' "$0"
    exit 2
    ;;
esac
