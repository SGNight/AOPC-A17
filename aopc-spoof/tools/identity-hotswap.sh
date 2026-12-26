#!/usr/bin/env bash
# identity-hotswap.sh -- put the port's own identity on the LIVE port, without an image.
#
# The image is the port's own way to change the system.  This is the other
# way: the files that carry the identity are pushed into the running system
# and the port is rebooted.  It exists because the image takes hours and a
# measurement takes minutes -- and because an A/B needs the two
# configurations to differ by ONE thing, which is easier when only the files
# that matter are touched.
#
# WHAT GOES IN
#
#   the runtime APEX      libc.so lives in /apex/com.android.runtime, and the
#                          new reader is in libc.  The APEX is a FILE in
#                          /system/apex, so the file is what is replaced.
#   libandroid_runtime.so the zygote: the fork path that arms the child.
#   aopc_control          the daemon: the CLOSE verb, and the app list's
#                          write.
#   the identity files    the table and the list, into /data/aopc/identity,
#                          root-only: the boundary that keeps the game out is
#                          DAC, because every app on this port runs in the
#                          zygote's own domain.
#   aopc_seed.sh          so the next boot puts the table there itself.
#   the guest's cpuinfo   the translator's /proc/cpuinfo: the port's own copy of
#                          a real SM8550 dump, and the seed's mount over it.
#
# WHAT IT DOES NOT DO
#
# It does not write the port's disk from the HOST: the port is running, and
# the disk is its own, so the host never mounts it and never writes to it.
# The instrument that does that -- tools/port-disk-hotswap.sh -- is for a port
# that is NOT running, and the two are never used together.
#
# The identity files DO go into the running system's own place,
# /data/aopc/identity, and /data IS the userdata partition.  The write is the
# PORT's own write, through the port's own adbd, so there is one writer on the
# disk and not two -- and two writers are what tear the keystore's key blobs
# and wedge the port in the boot animation.  What is written is the port's own
# identity: three files, root-only, and the keystore's blobs are not among
# them.
#
# It does not touch the kernel or the ESP.
#
# The digests are printed before and after, for every file: a file that was
# pushed and is not the file that is there is the failure mode this whole
# port keeps running into.
#
# usage:
#   tools/identity-hotswap.sh                 # push, verify, and stop
#   tools/identity-hotswap.sh --reboot        # ... and reboot the port
set -euo pipefail

unset -f grep egrep fgrep 2>/dev/null || true

X86_ROOT="${AOPC_PORT_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}"
cd "$X86_ROOT"

. ./tools/port-device.sh

info() { printf '== %s\n' "$*"; }
ok()   { printf '   ok: %s\n' "$*"; }
warn() { printf '   warn: %s\n' "$*" >&2; }
die()  { printf '   die: %s\n' "$*" >&2; exit 1; }

OUT="$X86_ROOT/android_17/out/target/product/aopc"
APEX="$OUT/system/apex/com.android.runtime.apex"
RUNTIME="$OUT/system/lib64/libandroid_runtime.so"
CONTROL="$OUT/vendor/bin/aopc_control"
SEED="$X86_ROOT/android_17/device/aopc/aopc/aopc_seed.sh"
IDENTITY_DIR="$X86_ROOT/android_17/device/aopc/aopc/identity"
CPUINFO="$X86_ROOT/android_17/device/aopc/aopc/houdini/etc/houdini/cpuinfo.arm64.txt"

REBOOT=0

while [ $# -gt 0 ]; do
    case "$1" in
        --reboot) REBOOT=1; shift ;;
        -h|--help) sed -n '2,38p' "$0"; exit 0 ;;
        *) die "unknown option: $1" ;;
    esac
done

for f in "$APEX" "$RUNTIME" "$CONTROL" "$SEED" "$CPUINFO" "$IDENTITY_DIR/identity.env" "$IDENTITY_DIR/identity.apps" "$IDENTITY_DIR/policy.paths"; do
    [ -f "$f" ] || die "missing: $f (the build has not produced it yet)"
done

port_connect || die "the port is not reachable"
P="$PORT_SERIAL"
adb -s "$P" root >/dev/null 2>&1 || true
adb -s "$P" wait-for-device >/dev/null 2>&1

WORK=$(mktemp -d)
# The trap restores the read-only mounts as well: the system partitions are
# remounted read-write for the push, and a die in the middle of it -- a push
# that failed, a digest that did not match -- would leave them writable.  The
# port runs untrusted games, and the files this script writes are exactly the
# ones a game must not be able to edit.
trap 'rm -rf "$WORK"; adb -s "$P" shell "mount -o remount,ro /; mount -o remount,ro /vendor" >/dev/null 2>&1' EXIT

# The digest of a file, on this host or on the port.
digest_local() { sha256sum "$1" | cut -d' ' -f1; }
digest_device() { adb -s "$P" shell "sha256sum '$1' 2>/dev/null" | cut -d' ' -f1; }

# Push one file into the running system and prove it landed.
#
# The file goes to a temporary name in the same directory and is then moved
# into place: a push that is cut in half must not leave a half file where the
# system's own file was.
push_into() {
    local src="$1" dst="$2" mode="$3"
    local tmp="/data/local/tmp/.aopc-swap.$(basename "$dst")"
    local before after
    before=$(digest_device "$dst" || true)
    info "push $(basename "$src") -> $dst"
    adb -s "$P" push "$src" "$tmp" >/dev/null || die "cannot push $src"
    adb -s "$P" shell "chmod $mode '$tmp' && mv -f '$tmp' '$dst'" || die "cannot install $dst"
    after=$(digest_device "$dst")
    local want
    want=$(digest_local "$src")
    [ "$after" = "$want" ] || die "the digest of $dst is $after and the file's is $want"
    ok "$dst: $(basename "$dst") (was ${before:0:12}, now ${after:0:12})"
}

info "remounting the system partitions read-write"
adb -s "$P" shell "mount -o remount,rw /" >/dev/null || die "cannot remount /"
adb -s "$P" shell "mount -o remount,rw /vendor" >/dev/null || die "cannot remount /vendor"

info "the runtime APEX (libc.so is in it)"
push_into "$APEX" /system/apex/com.android.runtime.apex 644

info "the zygote"
#
# The zygote's own library is libandroid_runtime.so, NOT libandroid_servers.so:
# core/jni (where the fork path lives) is libandroid_runtime, and
# libandroid_servers is the system server's. The built one carries
# "U aopc_identity_arm@LIBC" and "U aopc_identity_load@LIBC" -- the zygote
# calls the reader, and libc exports it.
push_into "$RUNTIME" /system/lib64/libandroid_runtime.so 644

info "the control daemon"
push_into "$CONTROL" /vendor/bin/aopc_control 755

info "the seed"
push_into "$SEED" /system_ext/bin/aopc_seed.sh 755

info "the guest's cpuinfo"
# The seed bind-mounts /data/aopc/cpuinfo.arm64.txt over the image's copy at
# every boot, and the mount point IS the file this pushes -- so the mount is
# dropped first (a move onto a mounted file is refused), and the next boot
# puts the new file back in front of the translator.
adb -s "$P" shell "umount /system/etc/aopccpu/cpuinfo.arm64.txt 2>/dev/null || true"
push_into "$CPUINFO" /system/etc/aopccpu/cpuinfo.arm64.txt 644

info "the identity files in the image"
adb -s "$P" shell "mkdir -p /system/etc/aopc" || die "cannot make /system/etc/aopc"
push_into "$IDENTITY_DIR/identity.env" /system/etc/aopc/identity.env 644
push_into "$IDENTITY_DIR/identity.apps" /system/etc/aopc/identity.apps 644
# The PATH policy is part of the identity too: it is the list of the port's
# own files that the games must not see, and it lives in the image.
push_into "$IDENTITY_DIR/policy.paths" /system/etc/aopc/policy.paths 644

info "the identity files in the running system's own place"
adb -s "$P" shell "mkdir -p /data/aopc/identity && chmod 700 /data/aopc/identity" \
    || die "cannot make /data/aopc/identity"
push_into "$IDENTITY_DIR/identity.env" /data/aopc/identity/identity.env 600
# The APP LIST is NOT pushed here.  It is the player's own -- the daemon writes
# it, and the seed installs the image's copy only when the live one is missing
# (aopc_seed.sh: "identity.apps is the player's list ... an existing file is
# NOT overwritten").  Pushing it would silently reset which games carry the
# identity, and that choice is the player's.
adb -s "$P" shell "ls -l /data/aopc/identity/" | sed 's/^/   /'

info "remounting the system partitions read-only"
adb -s "$P" shell "mount -o remount,ro /" >/dev/null || true
adb -s "$P" shell "mount -o remount,ro /vendor" >/dev/null || true

ok "the port carries the tree's identity"

if [ "$REBOOT" = "1" ]; then
    info "rebooting the port"
    adb -s "$P" reboot >/dev/null 2>&1 || adb reboot >/dev/null 2>&1 || true
    ok "the port is rebooting"
fi
