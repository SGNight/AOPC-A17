#!/usr/bin/env bash
#
# test-control-daemon.sh -- drive the control daemon on the host.
#
#   tools/test-control-daemon.sh
#
# The daemon's boundary is its WRITE verb: it runs as root and writes files, so the
# path it accepts is the thing that has to be right. Testing that on the device means
# a rooted device, a game and a build; testing it here means a compiler and a socket.
#
# The daemon's paths are compile-time constants, so the test compiles it with
# AOPC_CONTROL_ROOT pointing at a temporary directory and drives it over its own
# socket. What is checked:
#
#   * PING answers OK
#   * the path policy is published for every package on the app list, and
#     the rule carries the package's uid
#   * the kernel's armed uids are read back and compared with the ones
#     that were published, and a difference is said out loud
#   * WRITE inside the tree writes the file, byte for byte
#   * WRITE outside the tree is refused
#   * WRITE with a ".." in it is refused
#   * WRITE through a symlinked directory is refused
#   * WRITE of the daemon's own boundary (the uid map, the property table) is refused,
#     and it is refused however the path is spelled
#   * READ returns the file's bytes, and refuses a path outside the tree
#   * LIST names the .conf files in the person's own directory
#   * a file written there is projected into the directory Mesa reads
#   * a file edited on disk is projected too, without anyone asking
#   * a caller whose uid is not in the map is refused
set -euo pipefail

unset -f grep egrep fgrep 2>/dev/null || true

ROOT="${AOPC_PORT_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}"
cd "$ROOT"

info() { printf '  \033[0;36m==>\033[0m %s\n' "$*"; }
ok()   { printf '  \033[0;32m  ok\033[0m %s\n' "$*"; }
die()  { printf '  \033[0;31m  !!\033[0m %s\n' "$*" >&2; exit 1; }

WORK=$(mktemp -d)
DAEMON_PID=""
FAKE_PID=""
cleanup() {
    [ -n "$DAEMON_PID" ] && kill "$DAEMON_PID" 2>/dev/null || true
    [ -n "$FAKE_PID" ] && kill "$FAKE_PID" 2>/dev/null || true
    rm -rf "$WORK"
}
trap cleanup EXIT

# The property service is not there off the device, so the daemon's one call
# into it is answered by a stub: the test wants to see WHICH properties the
# daemon would set, and the answer goes into the daemon's own log.
mkdir -p "$WORK/stub/sys"
cat > "$WORK/stub/sys/system_properties.h" <<'STUB'
#ifndef AOPC_TEST_SYSTEM_PROPERTIES_H
#define AOPC_TEST_SYSTEM_PROPERTIES_H
#include <stdio.h>
static inline int __system_property_set(const char *name, const char *value) {
    fprintf(stderr, "property set: %s=%s\n", name, value);
    return 0;
}
#endif
STUB

info "compiling the daemon for the host"
cc -Wall -Wextra -Werror -pthread -I "$WORK/stub" \
    -DAOPC_CONTROL_ROOT="\"$WORK\"" \
    -DAOPC_USER_ROOT="\"$WORK/user\"" \
    -DAOPC_APP_FILES="\"$WORK/appfiles\"" \
    -DAOPC_IMAGE_IDENTITY_ENV="\"$WORK/image-identity.env\"" \
    -DAOPC_CPUINFO_TARGET="\"$WORK/cpuinfo.target\"" \
    -DAOPC_CPUINFO_PORT="\"$WORK/cpuinfo.port\"" \
    -DAOPC_AM_PATH="\"$WORK/am-stub\"" \
    -DAOPC_PM_PATH="\"$WORK/pm-stub\"" \
    -DAOPC_POLICY_KNOB="\"$WORK/policy.knob\"" \
    -DAOPC_POLICY_PATHS="\"$WORK/policy.paths\"" \
    -DAOPC_PACKAGE_LIST="\"$WORK/packages.list\"" \
    -o "$WORK/aopc_control" \
    android_17/device/aopc/aopc/aopc_control.c \
    || die "the daemon does not compile"

# The image's paths, and the knob the daemon publishes them into. The daemon
# publishes the policy for every package on the app list, so the test can
# watch what it writes.
printf '/sys/module/snd_intel_sdw_acpi\n/vendor/firmware/intel\n' > "$WORK/policy.paths"
mkdir -p "$WORK/identity"

# The image's own table: the port's half.  The daemon merges the hides THIS
# table declares into whatever the app hands it, so the app cannot take the
# port's hides away.
printf 'absent.ro.one.hide\nabsent.ro.two.hide\nro.product.model=SM-X910\nro.secure=1\n' > "$WORK/image-identity.env"

# The port's own guest cpuinfo: the seed's file, the one the seed mounts over the
# image's copy at every boot.  A profile with no cpuinfo of its own puts this one back.
printf 'processor\t: 0\nBogoMIPS\t: 38.40\nFeatures\t: fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp lrcpc dcpop asimddp\nHardware\t: Qualcomm Technologies, Inc SM8550\n' > "$WORK/cpuinfo.port"

# The app's own files directory: the only place an APPLY may name.
mkdir -p "$WORK/appfiles/identities"

# The package manager's own list.  The kernel takes each package's uid from
# it, so the daemon watches it: a package installed after the policy was
# published has no uid until the list says otherwise.
printf 'com.example.game 10123\ncom.example.slow 10125\ncom.android.settings 1000\n' > "$WORK/packages.list"

# The knob itself. On the port the kernel creates it (proc_create), and the
# daemon only writes it; here the test has to make it first, or the daemon's
# open() finds nothing there to write.
#
# It is a FIFO and not a file, because the daemon does TWO things with it: it
# writes the table into it, and it reads the kernel's answer back out of it
# (the armed uids, so that the daemon can check them).  A regular file cannot
# do both -- a file that holds what was written is not what the kernel
# answers -- so the fake kernel below stands in for it.
mkfifo "$WORK/policy.knob"

# The fake kernel.  It reads the table the daemon wrote and answers with the
# dump the kernel's own knob answers with: the rules it holds, and the line
# that names the armed uids.  The table and the dump are also written to
# files, because the test has to see both -- what the daemon published and
# what the kernel says it holds.
#
# The armed uids can be made wrong on purpose: the file named by the third
# argument holds the uids to report instead of the ones the table carries,
# and the test uses it to see what the daemon says when the kernel does not
# agree.
cat > "$WORK/fake-knob.py" <<'PY'
import os
import sys

knob, table_path, dump_path, wrong_path = sys.argv[1:5]

while True:
    with open(knob, "r") as reader:
        table = reader.read()

    armed = []
    for line in table.splitlines():
        fields = line.split()
        # the rule is "<package> <uid> <path>", and a rule without a uid
        # is "<package> <path>"
        if len(fields) == 3 and fields[1].isdigit():
            if fields[1] not in armed:
                armed.append(fields[1])

    try:
        with open(wrong_path, "r") as wrong_file:
            wrong = wrong_file.read().strip()
    except OSError:
        wrong = ""
    if wrong:
        armed = wrong.split()

    # the kernel's own dump: the rules it holds, and the armed uids
    dump = "# aopc path policy: <package> <path>\n"
    for line in table.splitlines():
        fields = line.split()
        if len(fields) == 3 and fields[1].isdigit():
            dump += fields[0] + " " + fields[2] + "\n"
        else:
            dump += line + "\n"
    dump += "# checked 0, hidden 0, entries 0\n"
    dump += "# uid" + "".join(" " + uid for uid in armed) + "\n"

    # the file first, then the answer: the daemon's publish is over when it
    # has read the answer, so the test must see the files by then.
    with open(table_path, "w") as out:
        out.write(table)
    with open(dump_path, "w") as out:
        out.write(dump)

    with open(knob, "w") as writer:
        writer.write(dump)
PY
python3 "$WORK/fake-knob.py" "$WORK/policy.knob" "$WORK/policy.table" \
        "$WORK/policy.dump" "$WORK/policy.wrong" &
FAKE_PID=$!

# The stub the host test points the daemon's close at. It records the
# arguments and succeeds: the daemon's job is to call it with the right ones.
cat > "$WORK/am-stub" <<'STUB'
#!/usr/bin/env bash
printf '%s\n' "$*" >> "$AOPC_TEST_AM_LOG"
STUB
chmod +x "$WORK/am-stub"

# The stub for the erase. It is a separate command and a separate log: the
# daemon runs "pm clear <package>" as root, and the test has to see THAT it
# asked for, not that something was closed.
cat > "$WORK/pm-stub" <<'STUB'
#!/usr/bin/env bash
printf '%s\n' "$*" >> "$AOPC_TEST_PM_LOG"
# The stub can be made slow, so a test can watch what the daemon does while
# the erase is still going on.  The sleep comes from a file, so a test can
# turn it on and off without restarting the daemon.
if [ -n "${AOPC_TEST_PM_SLEEP_FILE:-}" ] && [ -f "$AOPC_TEST_PM_SLEEP_FILE" ]; then
    sleep "$(cat "$AOPC_TEST_PM_SLEEP_FILE")"
fi
STUB
chmod +x "$WORK/pm-stub"

# The stubs' logs. They are exported BEFORE the daemon starts, because the
# daemon's child inherits the daemon's environment, not the test's.
export AOPC_TEST_AM_LOG="$WORK/am.log"
export AOPC_TEST_PM_LOG="$WORK/pm.log"
export AOPC_TEST_PM_SLEEP_FILE="$WORK/pm.sleep"

# The map names this shell's uid, so the daemon lets us in.
printf '%s test\n' "$(id -u)" > "$WORK/control.uids"

# The daemon runs with init's umask on the device, which is 077. The umask here
# makes the test honest about the file modes the daemon's writes get.
# The daemon is started by a function, because one test starts it a second time:
# the player's choice has to be back after a restart, and a restart is what a boot
# is, from the daemon's point of view.
start_daemon() {
    umask_save=$(umask)
    umask 077
    "$WORK/aopc_control" >>"$WORK/daemon.log" 2>&1 &
    DAEMON_PID=$!
    umask "$umask_save"

    for _ in $(seq 1 50); do
        [ -S "$WORK/control.sock" ] && break
        sleep 0.1
    done
    [ -S "$WORK/control.sock" ] || die "the daemon never created its socket: $(cat "$WORK/daemon.log")"
}
start_daemon

# The client. The daemon answers one request per connection and closes it, so the
# whole reply is whatever arrives before the end of the stream.
cat > "$WORK/client.py" <<'PY'
import os
import socket
import sys

def request(sock, line, body=b""):
    s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    # The deadline is short when the test wants a refused connection to fail
    # fast: a daemon that does not close it would make the test wait.
    s.settimeout(float(os.environ.get("AOPC_TEST_TIMEOUT", "5")))
    s.connect(sock)
    # The request line carries the verb AND its argument: "WRITE <path>".
    try:
        s.sendall(("%s\n%d\n" % (line, len(body))).encode() + body)
    except BrokenPipeError:
        # The daemon closes a refused connection without a reply, and it can
        # do that before the request is out: there is no answer to read.
        pass
    data = b""
    while True:
        try:
            chunk = s.recv(4096)
        except socket.timeout:
            break
        except ConnectionResetError:
            # The daemon closes a refused connection without a reply.
            break
        if not chunk:
            break
        data += chunk
    s.close()
    return data.decode("utf-8", "replace")

sock = sys.argv[1]
line = sys.argv[2]
body = sys.argv[3].encode() if len(sys.argv) > 3 else b""
sys.stdout.write(request(sock, line, body))
PY

ask() {
    python3 "$WORK/client.py" "$WORK/control.sock" "$@"
}

# The daemon's log grows, so a case that waits for a line has to wait for a
# NEW one and not for a line an earlier case left there.
log_mark=$(wc -l < "$WORK/daemon.log")
wait_for_log() {   # $1 = the pattern the new lines have to hold
    for _ in $(seq 1 100); do
        if tail -n "+$((log_mark + 1))" "$WORK/daemon.log" | grep -q "$1"; then
            return 0
        fi
        sleep 0.2
    done
    die "the daemon never logged: $1"
}

info "the path policy follows the app list"
body=$(printf 'com.example.game\ncom.example.other\n')
answer=$(ask "WRITE $WORK/identity/identity.apps" "$body")
case "$answer" in
    OK*) ok "the app list is written" ;;
    *)   die "the app list was refused: $answer" ;;
esac
[ -s "$WORK/policy.table" ] || die "the daemon did not publish the path policy: $(cat "$WORK/daemon.log")"
rules=$(grep -c '^[^#]' "$WORK/policy.dump")
[ "$rules" = "4" ] || die "the policy holds $rules rules, expected 4:
$(cat "$WORK/policy.dump")"
grep -q '^com.example.game 10123 /sys/module/snd_intel_sdw_acpi$' "$WORK/policy.table" \
    || die "the policy does not name the package, its uid and the path:
$(cat "$WORK/policy.table")"
grep -q '^com.example.other /vendor/firmware/intel$' "$WORK/policy.table" \
    || die "the policy does not name the second package, which has no uid:
$(cat "$WORK/policy.table")"
grep -q '^com.example.game /sys/module/snd_intel_sdw_acpi$' "$WORK/policy.dump" \
    || die "the kernel does not hold the rule:
$(cat "$WORK/policy.dump")"
ok "the policy is published for every package on the list"

# The uid is what a packer cannot change, so the rule carries it and the
# kernel reads it out of the rule.  The daemon then reads the knob back and
# checks that the kernel's armed uids are the ones it published -- a game
# that is not covered must not be uncovered silently.
info "the daemon checks the kernel's armed uids"
grep -q '^# uid 10123$' "$WORK/policy.dump" \
    || die "the kernel does not report the uid it is armed with:
$(cat "$WORK/policy.dump")"
grep -q 'and the kernel agrees' "$WORK/daemon.log" \
    || die "the daemon did not check the armed uids: $(cat "$WORK/daemon.log")"
ok "the kernel's armed uids are the ones that were published"

# A package whose every path is excepted has no rule at all, and the kernel
# cannot arm a uid that no rule names.  The set the daemon compares against
# is built from the RULES, so this must not be reported as a uid the kernel
# did not arm.
info "a package with no rule of its own is not reported as unarmed"
printf '!com.example.game /sys/module/snd_intel_sdw_acpi\n!com.example.game /vendor/firmware/intel\n' > "$WORK/policy.paths"
answer=$(ask "WRITE $WORK/identity/identity.apps" "$(printf 'com.example.game\n')")
case "$answer" in
    OK*) ok "the app list is written" ;;
    *)   die "the app list was refused: $answer" ;;
esac
if grep -q 'the kernel did not arm' "$WORK/daemon.log"; then
    die "the daemon reported a uid the kernel could not arm: $(cat "$WORK/daemon.log")"
fi
ok "the uid of a package with no rule is not reported"
printf '/sys/module/snd_intel_sdw_acpi\n/vendor/firmware/intel\n' > "$WORK/policy.paths"

# A kernel that armed a uid the daemon never published is a process armed
# for nothing, and a uid the daemon published that the kernel did not arm
# is a game that is not covered.  Both are said out loud.
info "a kernel that does not agree is said out loud"
printf '99999\n' > "$WORK/policy.wrong"
answer=$(ask "WRITE $WORK/identity/identity.apps" "$(printf 'com.example.game\ncom.example.other\n')")
case "$answer" in
    OK*) ok "the app list is written" ;;
    *)   die "the app list was refused: $answer" ;;
esac
grep -q 'the kernel armed the uid 99999' "$WORK/daemon.log" \
    || die "the daemon did not say that the kernel armed a uid of its own: $(cat "$WORK/daemon.log")"
grep -q 'the kernel did not arm the uid 10123' "$WORK/daemon.log" \
    || die "the daemon did not say that the kernel did not arm a uid it published: $(cat "$WORK/daemon.log")"
ok "the difference between the two sets is said out loud"
rm -f "$WORK/policy.wrong"

# The kernel takes each package's uid from the package manager's list, so a
# package that is installed AFTER the policy was published has no uid yet --
# and the uid is exactly what a game that renames itself needs.  So the
# policy is republished when the package list moves.
info "the policy is republished when the package list moves"
published_before=$(grep -c 'published the path policy' "$WORK/daemon.log" || true)
printf 'com.example.game 10123\ncom.example.other 10124\ncom.example.slow 10125\ncom.android.settings 1000\n' > "$WORK/packages.list"
published_after=$published_before
for _ in $(seq 1 20); do
    published_after=$(grep -c 'published the path policy' "$WORK/daemon.log" || true)
    [ "$published_after" -gt "$published_before" ] && break
    sleep 0.5
done
[ "$published_after" -gt "$published_before" ] \
    || die "the policy was not republished when the package list moved: $(cat "$WORK/daemon.log")"
ok "the package list moving republishes the policy"

# The daemon keeps 64 paths and 64 packages.  A path list that does not fit
# is DROPPED, and a dropped path is a path the game can see: the table would
# look published and would cover less than the file says.  So the list is
# refused whole, and the last good table stays.
info "a path list the daemon cannot hold is refused"
# The daemon keeps ninety-six paths (kPolicyMaxPaths, raised from sixty-four
# on 2026-12-18), so a hundred and twenty is a list it cannot hold.
many_paths=$(for i in $(seq 1 120); do printf '/path%03d\n' "$i"; done)
printf '%s' "$many_paths" > "$WORK/policy.paths"
answer=$(ask "WRITE $WORK/identity/identity.apps" "$(printf 'com.example.game\n')")
case "$answer" in
    OK*) ok "the app list is written" ;;
    *)   die "the app list was refused: $answer" ;;
esac
rules=$(grep -c '^[^#]' "$WORK/policy.dump")
[ "$rules" = "4" ] || die "the knob holds $rules rules, expected the last good table (4)"
grep -q 'more paths or packages than the daemon keeps' "$WORK/daemon.log" \
    || die "the daemon did not say why it refused: $(cat "$WORK/daemon.log")"
ok "the path list that does not fit is refused, and the last good table stays"

# Back to the two paths the rest of the test counts on.
printf '/sys/module/snd_intel_sdw_acpi\n/vendor/firmware/intel\n' > "$WORK/policy.paths"

# A table with more rules than the kernel keeps would be cut off without a
# word, and the games at the end of the list would keep seeing the port's
# marks.  The daemon refuses it instead, and the last good table stays.
info "a table the kernel would cut off is refused"
# Seventeen paths and sixty-four packages are one thousand and eighty-eight
# rules, and the kernel's table holds 1024 (patches/linux/0016 raised it from
# 256, and then again from 512), so this table is the one the daemon has to
# refuse.  Sixty-four packages is the daemon's own limit, so the refusal is
# the RULE COUNT and not the list's size.
printf '/a\n/b\n/c\n/d\n/e\n/f\n/g\n/h\n/i\n/j\n/k\n/l\n/m\n/n\n/o\n/p\n/q\n' > "$WORK/policy.paths"
long_list=$(for i in $(seq 1 64); do printf 'com.example.p%02d\n' "$i"; done)
answer=$(ask "WRITE $WORK/identity/identity.apps" "$long_list")
case "$answer" in
    OK*) ok "the long app list is written" ;;
    *)   die "the long app list was refused: $answer" ;;
esac
rules=$(grep -c '^[^#]' "$WORK/policy.dump")
[ "$rules" = "4" ] || die "the knob holds $rules rules, expected the last good table (4)"
grep -q 'the kernel keeps 1024' "$WORK/daemon.log" \
    || die "the daemon did not say why it refused"
ok "the table the kernel would cut off is refused, and the last good one stays"

# The app list is read by the zygote's reader, and the reader keeps it in a
# 16 KB buffer.  A list that does not fit is CUT there: the packages after
# the cut would carry no identity, and nothing would say so.  The daemon
# refuses such a list at its door instead.
info "an app list the reader would cut is refused"
huge_list=$(for i in $(seq 1 1200); do printf 'com.example.p%04d\n' "$i"; done)
answer=$(ask "WRITE $WORK/identity/identity.apps" "$huge_list")
case "$answer" in
    ERR*) ok "the app list that does not fit is refused" ;;
    *)    die "the app list that does not fit was accepted: $answer" ;;
esac
grep -q 'refused an app list of' "$WORK/daemon.log" \
    || die "the daemon did not say why it refused"
ok "the refusal is said out loud"

# The same list, written to the file behind the daemon's back: the daemon
# reads it, the reader would cut it, and the port must be told instead of
# publishing a table for half the list.
info "an app list on disk that does not fit is refused"
printf 'com.example.game\n' > "$WORK/identity/identity.apps"
printf '%s' "$huge_list" > "$WORK/identity/identity.apps"
sleep 3
rules=$(grep -c '^[^#]' "$WORK/policy.dump")
[ "$rules" = "4" ] || die "the knob holds $rules rules, expected the last good table (4)"
grep -q 'cannot read' "$WORK/daemon.log" \
    || die "the daemon did not say that it could not read the list"
ok "the list that does not fit is refused, and the last good table stays"

# A list the framework cannot read is refused at the door, and the list on
# disk is left alone.  A list with a name that is not a package name stops the
# WHOLE path policy from being published -- the publisher refuses it and keeps
# the table it had -- and the client is told "OK".
info "an app list with a name that is not a package name is refused"
before=$(cat "$WORK/identity/identity.apps")
answer=$(ask "WRITE $WORK/identity/identity.apps" "$(printf 'com.example.game\nnot a package name\n')")
case "$answer" in
    ERR*) ok "the app list with a bad name is refused" ;;
    *)    die "the app list with a bad name was accepted: $answer" ;;
esac
after=$(cat "$WORK/identity/identity.apps")
[ "$before" = "$after" ] || die "the refused list was written anyway"
ok "the list on disk is the one that was there"

info "an app list with more packages than the kernel keeps is refused"
many=$(for i in $(seq 1 65); do printf 'com.example.p%04d\n' "$i"; done)
answer=$(ask "WRITE $WORK/identity/identity.apps" "$many")
case "$answer" in
    ERR*) ok "the app list with too many packages is refused" ;;
    *)    die "the app list with too many packages was accepted: $answer" ;;
esac

info "PING"
answer=$(ask PING)
case "$answer" in
    "OK"*) ok "PING answers OK" ;;
    *)     die "PING did not answer OK: $answer" ;;
esac

info "WRITE inside the tree"
printf 'hello drirc\n' > "$WORK/body"
answer=$(python3 "$WORK/client.py" "$WORK/control.sock" "WRITE $WORK/dric.conf" "$(cat "$WORK/body")")
case "$answer" in
    OK*) ok "WRITE is accepted" ;;
    *)   die "WRITE inside the tree was refused: $answer -- $(cat "$WORK/daemon.log")" ;;
esac
[ -f "$WORK/dric.conf" ] || die "WRITE did not create the file"
[ "$(cat "$WORK/dric.conf")" = "$(cat "$WORK/body")" ] || die "the file does not hold the body"
ok "the file holds the body"

info "WRITE outside the tree"
answer=$(ask "WRITE /etc/passwd")
case "$answer" in
    ERR*) ok "WRITE outside the tree is refused" ;;
    *)    die "WRITE outside the tree was accepted: $answer" ;;
esac

info "WRITE with a .. in it"
answer=$(ask "WRITE $WORK/../etc/passwd")
case "$answer" in
    ERR*) ok "WRITE with a .. in it is refused" ;;
    *)    die "WRITE with a .. in it was accepted: $answer" ;;
esac

info "WRITE through a symlinked directory"
# The symlink points OUT of the tree. One that points back inside it is not an escape,
# and the daemon is right to allow that.
OUTSIDE=$(mktemp -d)
ln -s "$OUTSIDE" "$WORK/link"
answer=$(ask "WRITE $WORK/link/pwned.conf")
case "$answer" in
    ERR*) ok "WRITE through a symlinked directory is refused" ;;
    *)    die "WRITE through a symlinked directory was accepted: $answer" ;;
esac
if [ -e "$OUTSIDE/pwned.conf" ]; then
    die "the write escaped the tree"
fi
rm -rf "$OUTSIDE"

info "WRITE of the daemon's own boundary"
# Two of the files in the tree are the port's boundary and not the player's:
# control.uids is the map of the uids allowed to talk to the daemon, and
# identity.env is the port's own property table.  An app that could write
# either of them would own the daemon's authorisation, or the port's
# identity, so the daemon refuses the write.
answer=$(ask "WRITE $WORK/control.uids")
case "$answer" in
    ERR*) ok "WRITE of the uid map is refused" ;;
    *)    die "WRITE of the uid map was accepted: $answer" ;;
esac
answer=$(ask "WRITE $WORK/identity/identity.env")
case "$answer" in
    ERR*) ok "WRITE of the property table is refused" ;;
    *)    die "WRITE of the property table was accepted: $answer" ;;
esac
if grep -q 'com.example.game' "$WORK/control.uids" 2>/dev/null; then
    die "the uid map was rewritten"
fi
ok "the boundary files are still the port's own"

info "WRITE of the boundary, spelled another way"
# The path a caller sends is not the only way to name a file: "./control.uids"
# and "//control.uids" are the same file as "control.uids", and a symlink
# inside the tree can name a file in another directory of it.  A rule written
# for the plain spelling must hold for the others, or the file it protects
# is written all the same.
answer=$(ask "WRITE $WORK/./control.uids")
case "$answer" in
    ERR*) ok "WRITE of the uid map through './' is refused" ;;
    *)    die "WRITE of the uid map through './' was accepted: $answer" ;;
esac
answer=$(ask "WRITE $WORK//control.uids")
case "$answer" in
    ERR*) ok "WRITE of the uid map through '//' is refused" ;;
    *)    die "WRITE of the uid map through '//' was accepted: $answer" ;;
esac
ln -s "$WORK/identity" "$WORK/identity-link"
answer=$(ask "WRITE $WORK/identity-link/identity.env")
case "$answer" in
    ERR*) ok "WRITE of the property table through a symlinked directory is refused" ;;
    *)    die "WRITE of the property table through a symlinked directory was accepted: $answer" ;;
esac
ok "the boundary holds however the path is spelled"

info "APPLY installs the table"
# The app hands the daemon a file in its OWN directory, and the daemon
# installs it -- with the IMAGE's hides merged into it, because the port's
# hides are not the app's to take away.
printf 'ro.product.model=Fixture-01\nabsent.ro.one.hide\n' > "$WORK/appfiles/identities/fixture.env"
answer=$(ask "APPLY $WORK/appfiles/identities/fixture.env")
case "$answer" in
    OK*) ok "APPLY is accepted" ;;
    *)   die "APPLY was refused: $answer -- $(cat "$WORK/daemon.log")" ;;
esac
case "$answer" in
    *applied*) ok "the reply says what happened" ;;
    *)         die "the reply does not say what happened: $answer" ;;
esac
[ -f "$WORK/identity/identity.env" ] || die "APPLY did not install the table"
grep -q '^ro.product.model=Fixture-01$' "$WORK/identity/identity.env" \
    || die "the installed table does not carry the app's model:
$(cat "$WORK/identity/identity.env")"
grep -q '^absent.ro.one.hide$' "$WORK/identity/identity.env" \
    || die "the installed table dropped a hide:
$(cat "$WORK/identity/identity.env")"
grep -q '^absent.ro.two.hide$' "$WORK/identity/identity.env" \
    || die "the installed table dropped the hide the app never mentioned:
$(cat "$WORK/identity/identity.env")"
grep -q '^ro.secure=1$' "$WORK/identity/identity.env" \
    || die "the installed table dropped a value of the port's own:
$(cat "$WORK/identity/identity.env")"
# The port's identity files are 0600: the directory's 0700 is the boundary
# that keeps the game out, so this is the shape and not the hole.
mode=$(stat -c '%a' "$WORK/identity/identity.env")
[ "$mode" = "600" ] || die "the installed table is mode $mode, expected 600"
[ -f "$WORK/identity/applied.env" ] || die "the daemon did not save the applied table"
cmp -s "$WORK/identity/identity.env" "$WORK/identity/applied.env" \
    || die "the saved table is not the installed one"
ok "the table is installed with the image's hides merged in, and saved"

# The refusals.  The daemon runs as root, so every one of these is a table it
# must NOT install: a path that is not the app's own, a file that is not a
# plain file, and a table that does not hold.
info "APPLY refuses what it must not install"
before=$(sha256sum "$WORK/identity/identity.env" | cut -d' ' -f1)
refuse() {
    answer=$(ask "APPLY $1")
    case "$answer" in
        ERR*) ok "refused: $2" ;;
        *)    die "APPLY accepted $2: $answer" ;;
    esac
    after=$(sha256sum "$WORK/identity/identity.env" | cut -d' ' -f1)
    [ "$before" = "$after" ] || die "the live table changed when $2 was refused"
}

# A file that is not in the app's own directory.
printf 'ro.product.model=Outside-01\n' > "$WORK/outside.env"
refuse "$WORK/outside.env" "a file outside the app's own directory"

# A path that walks out of it.
refuse "$WORK/appfiles/../outside.env" "a path with a .. in it"

# A symlink inside the app's own directory that names a file outside it: the
# daemon opens what it is given, and it must not follow a link.
ln -sf "$WORK/outside.env" "$WORK/appfiles/identities/link.env"
refuse "$WORK/appfiles/identities/link.env" "a symlink to a file outside it"

# A name that is there twice: the reader takes the last one, so a duplicate is
# a silent lie.
printf 'ro.product.model=Twice-01\nro.product.model=Twice-02\n' > "$WORK/appfiles/identities/twice.env"
refuse "$WORK/appfiles/identities/twice.env" "a name that is there twice"

# A value the property layer would cut: PROP_VALUE_MAX is 92, and the reader
# copies the answer with strlcpy(value, answer, PROP_VALUE_MAX).  A cut value is
# a value that lies.
printf 'ro.product.model=%092d\n' 0 > "$WORK/appfiles/identities/long.env"
refuse "$WORK/appfiles/identities/long.env" "a value of 92 bytes"

# The platform's codename list is the platform's: an image that claims to be
# a release platform does not boot with its own APEXes.
printf 'ro.build.version.all_codenames=REL\n' > "$WORK/appfiles/identities/codenames.env"
refuse "$WORK/appfiles/identities/codenames.env" "the platform's codename list"

# The device's language is the owner's to choose.
printf 'ro.product.locale=en-US\n' > "$WORK/appfiles/identities/locale.env"
refuse "$WORK/appfiles/identities/locale.env" "the port's own locale"

# A line that is not a property at all.
printf 'this is not a property\n' > "$WORK/appfiles/identities/garbage.env"
refuse "$WORK/appfiles/identities/garbage.env" "a line that is not a property"

ok "every refused table left the live one alone"

info "APPLY brings the guest's cpuinfo with it"
# A profile whose SoC is not the port's own carries a cpuinfo of its own,
# beside it: the guest's /proc/cpuinfo is the port's own file, and a table
# that says another SoC while the guest still names this one is the exact gap
# the profile exists to close.
printf 'processor\t: 0\nBogoMIPS\t: 38.40\nFeatures\t: fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp lrcpc dcpop asimddp\nHardware\t: Qualcomm Technologies, Inc SM8450\n' > "$WORK/appfiles/identities/fixture.cpuinfo.txt"
answer=$(ask "APPLY $WORK/appfiles/identities/fixture.env")
case "$answer" in
    OK*) ok "APPLY is accepted" ;;
    *)   die "APPLY was refused: $answer -- $(cat "$WORK/daemon.log")" ;;
esac
case "$answer" in
    *cpuinfo*) ok "the reply says what happened to the cpuinfo" ;;
    *)         die "the reply does not mention the cpuinfo: $answer" ;;
esac
# The host has no CAP_SYS_ADMIN, so the bind mount cannot succeed there, and
# the daemon must say so rather than claim that it did.
case "$answer" in
    *"cpuinfo copy only"*) ok "the reply says the mount did not happen" ;;
    *)                    die "the reply claims a mount the host cannot do: $answer" ;;
esac
[ -f "$WORK/identity/cpuinfo.arm64.txt" ] || die "the cpuinfo was not copied"
cmp -s "$WORK/appfiles/identities/fixture.cpuinfo.txt" "$WORK/identity/cpuinfo.arm64.txt" \
    || die "the copy does not hold the file's bytes"
ok "the cpuinfo is copied, and the reply says the mount did not happen"

info "a cpuinfo that does not hold is refused"
# A cpuinfo with no Hardware line is not a cpuinfo, and a table that names
# another SoC with no cpuinfo to match it is the gap this closes -- so the
# whole apply is refused, and the live table is left alone.
before=$(sha256sum "$WORK/identity/identity.env" | cut -d' ' -f1)
printf 'processor\t: 0\nBogoMIPS\t: 38.40\n' > "$WORK/appfiles/identities/fixture.cpuinfo.txt"
answer=$(ask "APPLY $WORK/appfiles/identities/fixture.env")
case "$answer" in
    ERR*) ok "the APPLY is refused" ;;
    *)    die "the APPLY was accepted with a cpuinfo that does not hold: $answer" ;;
esac
after=$(sha256sum "$WORK/identity/identity.env" | cut -d' ' -f1)
[ "$before" = "$after" ] || die "the live table changed when the cpuinfo was refused"
ok "a cpuinfo that does not hold refuses the whole apply"

info "a profile with no cpuinfo puts the port's own back"
# The Samsung profile carries a cpuinfo of its own; the OnePlus profile does not,
# because its SoC is the port's own.  Applying the second after the first must put
# the port's own SoC back, or the guest would still name the FIRST profile's -- and
# the table and the guest would disagree, which is the one thing a profile must not do.
rm -f "$WORK/appfiles/identities/fixture.cpuinfo.txt"
answer=$(ask "APPLY $WORK/appfiles/identities/fixture.env")
case "$answer" in
    OK*) ok "APPLY is accepted" ;;
    *)   die "APPLY was refused: $answer -- $(cat "$WORK/daemon.log")" ;;
esac
# The port's own cpuinfo is the seed's file, mounted the way the seed mounts it.
# The daemon's own copy goes with it: the copy holds a PROFILE's cpuinfo, and a
# profile with no cpuinfo of its own must not leave one behind for the next boot
# to mount.
# The reply says which of the two it was: the port's own cpuinfo put back, or
# the profile's cpuinfo copied.  The host cannot mount anything, so the restore
# cannot have happened here -- and the daemon must say so rather than claim it did.
case "$answer" in
    *"cpuinfo not restored"*) ok "the reply says the restore did not happen" ;;
    *)                       die "the reply claims a restore the host cannot do: $answer" ;;
esac
[ -f "$WORK/identity/cpuinfo.arm64.txt" ] && die "the daemon kept a profile's cpuinfo"
ok "the port's own cpuinfo is back, and the profile's copy is gone"

info "REVERT puts the port's table back"
# The player who has changed the device's identity must be able to put it back
# without a PC and a cable: the image's own table goes back, and the copy the
# daemon kept for the boot is gone.
answer=$(ask REVERT)
case "$answer" in
    OK*) ok "REVERT is accepted" ;;
    *)   die "REVERT was refused: $answer -- $(cat "$WORK/daemon.log")" ;;
esac
case "$answer" in
    *reverted*) ok "the reply says what happened" ;;
    *)         die "the reply does not say what happened: $answer" ;;
esac
cmp -s "$WORK/image-identity.env" "$WORK/identity/identity.env" \
    || die "the live table is not the image's own table:
$(cat "$WORK/identity/identity.env")"
[ -f "$WORK/identity/applied.env" ] && die "the daemon kept the applied table"
ok "the port's table is back, and the applied copy is gone"

info "REVERT with an argument is refused"
answer=$(ask "REVERT $WORK")
case "$answer" in
    ERR*) ok "REVERT with an argument is refused" ;;
    *)    die "REVERT with an argument was accepted: $answer" ;;
esac

info "the choice survives the daemon's restart"
# The seed writes the image's table over the live one at every boot, so the
# player's choice has to be put back after it -- and the daemon is what puts it
# back, because it starts after the seed.
printf 'ro.product.model=Fixture-02\n' > "$WORK/appfiles/identities/fixture.env"
answer=$(ask "APPLY $WORK/appfiles/identities/fixture.env")
case "$answer" in
    OK*) ok "the APPLY is accepted" ;;
    *)   die "the APPLY was refused: $answer -- $(cat "$WORK/daemon.log")" ;;
esac
# The seed's own half of a boot: the image's table over the live one.
cp "$WORK/image-identity.env" "$WORK/identity/identity.env"
kill "$DAEMON_PID" 2>/dev/null || true
wait "$DAEMON_PID" 2>/dev/null || true
rm -f "$WORK/control.sock"
start_daemon
grep -q '^ro.product.model=Fixture-02$' "$WORK/identity/identity.env" \
    || die "the choice did not survive the daemon's restart:
$(cat "$WORK/identity/identity.env")"
ok "the choice is back after the daemon starts again"

# The blindfold is a persist. property: it outlives the daemon that set it.
# So a package that leaves the list has to lose the blindfold even when the
# daemon that set it is gone -- and the daemon that starts now knows nothing
# about it.  What it does know is its own file: the uids of the last publish
# are in there, and that is the memory that survives the restart.
info "a blindfold from before the restart is taken away"
log_mark=$(wc -l < "$WORK/daemon.log")
answer=$(ask "WRITE $WORK/identity/identity.apps" "com.example.game")
case "$answer" in
    OK*) ok "the app list was written" ;;
    *)   die "the app list was refused: $answer" ;;
esac
wait_for_log 'property set: persist.aopc.input.10123.hide_input=1'
ok "the package on the list is blind to the mouse"

kill "$DAEMON_PID" 2>/dev/null || true
wait "$DAEMON_PID" 2>/dev/null || true
rm -f "$WORK/control.sock"
start_daemon
log_mark=$(wc -l < "$WORK/daemon.log")
answer=$(ask "WRITE $WORK/identity/identity.apps" "com.example.slow")
case "$answer" in
    OK*) ok "the app list was written" ;;
    *)   die "the app list was refused: $answer" ;;
esac
wait_for_log 'property set: persist.aopc.input.10123.hide_input=0'
ok "the blindfold of a package that left the list is taken away"

info "READ inside the tree"
answer=$(ask "READ $WORK/dric.conf")
case "$answer" in
    OK*) ok "READ is accepted" ;;
    *)   die "READ inside the tree was refused: $answer -- $(cat "$WORK/daemon.log")" ;;
esac
case "$answer" in
    *"hello drirc"*) ok "READ returns the file's bytes" ;;
    *)              die "READ did not return the file: $answer" ;;
esac

info "READ outside the tree"
answer=$(ask "READ /etc/passwd")
case "$answer" in
    ERR*) ok "READ outside the tree is refused" ;;
    *)    die "READ outside the tree was accepted: $answer" ;;
esac

info "LIST the person's own directory"
mkdir -p "$WORK/user"
printf 'not a drirc\n' > "$WORK/user/notes.txt"
printf '<driconf/>\n' > "$WORK/user/aopc.conf"
answer=$(ask "LIST $WORK/user")
case "$answer" in
    OK*) ok "LIST is accepted" ;;
    *)   die "LIST was refused: $answer -- $(cat "$WORK/daemon.log")" ;;
esac
case "$answer" in
    *aopc.conf*) ok "LIST names the .conf file" ;;
    *)           die "LIST did not name the .conf file: $answer" ;;
esac
case "$answer" in
    *notes.txt*) die "LIST named a file Mesa would not parse: $answer" ;;
    *)           ok "LIST leaves the other files out" ;;
esac

info "the projection of a written file"
answer=$(python3 "$WORK/client.py" "$WORK/control.sock" "WRITE $WORK/user/aopc.conf" '<driconf><device/></driconf>')
case "$answer" in
    OK*) ok "WRITE into the person's own directory is accepted" ;;
    *)   die "WRITE into the person's own directory was refused: $answer" ;;
esac
[ -f "$WORK/dric/aopc.conf" ] || die "the file was not projected: $(cat "$WORK/daemon.log")"
[ "$(cat "$WORK/dric/aopc.conf")" = "<driconf><device/></driconf>" ] || die "the projection does not hold the file"
ok "the projection holds the file"

info "the mode of the projection"
# The projection is read by every game that starts, and a game process runs as the
# game's own uid: a 0600 root:root projection is a projection that does nothing.
mode=$(stat -c '%a' "$WORK/dric/aopc.conf")
case "$mode" in
    644|664|666) ok "the projection is mode $mode (readable by an app)" ;;
    *)           die "the projection is mode $mode: a game process could not read it" ;;
esac

info "the projection of a file edited on disk"
printf '<driconf><device edited="1"/></driconf>\n' > "$WORK/user/aopc.conf"
projected=""
for _ in $(seq 1 50); do
    if [ -f "$WORK/dric/aopc.conf" ] && grep -q 'edited="1"' "$WORK/dric/aopc.conf"; then
        projected=yes
        break
    fi
    sleep 0.2
done
[ -n "$projected" ] || die "the edit was never projected: $(cat "$WORK/daemon.log")"
ok "the edit was projected without anyone asking"

info "CLOSE with a package name"
answer=$(ask "CLOSE com.example.game")
case "$answer" in
    OK*) ok "CLOSE is accepted" ;;
    *)   die "CLOSE was refused: $answer" ;;
esac
grep -q 'force-stop com.example.game' "$WORK/am.log" || die "CLOSE did not force-stop the package"

info "CLOSE with something that is not a package name"
answer=$(ask "CLOSE ../../etc/passwd")
case "$answer" in
    ERR*) ok "CLOSE with a path is refused" ;;
    *)    die "CLOSE with a path was accepted: $answer" ;;
esac

info "CLOSE with an empty argument"
answer=$(ask "CLOSE")
case "$answer" in
    ERR*) ok "CLOSE with no package is refused" ;;
    *)    die "CLOSE with no package was accepted: $answer" ;;
esac

info "CLEAR with a package name"
# The clean-data switch in the Games Manager asks for this.  The app cannot
# erase a game's data itself -- CLEAR_APP_USER_DATA is the installer's
# permission, and a platform-signed app does not hold it -- so the daemon
# runs pm clear as root and waits for it to finish.
answer=$(ask "CLEAR com.example.game")
case "$answer" in
    OK*) ok "CLEAR is accepted" ;;
    *)   die "CLEAR was refused: $answer -- $(cat "$WORK/daemon.log")" ;;
esac
grep -q 'clear com.example.game' "$WORK/pm.log" || die "CLEAR did not ask pm to clear the package"

# The erase takes as long as the data is big -- minutes, for a game with
# twelve gigabytes of downloads -- and the daemon answers one connection at a
# time.  An erase that held the accept loop would make every other request
# time out: the page's own status check would fail and the player would be
# told the daemon is gone while it is busy erasing.  And a request that
# times out is not lost -- it is still in the queue, and the daemon serves it
# after the erase, so the app would say the write failed and the file would
# change a minute later.
info "an erase does not hold the daemon"
# The erase is slower than the client's own deadline, so a daemon that is
# blocked in it cannot answer at all: the request times out and the answer
# never comes.
printf '7' > "$WORK/pm.sleep"
python3 "$WORK/client.py" "$WORK/control.sock" "CLEAR com.example.slow" > "$WORK/clear.out" 2>&1 &
clear_pid=$!
sleep 1
answer=$(ask PING)
case "$answer" in
    OK*) ok "the daemon answers while the erase is running" ;;
    *)   die "the daemon did not answer while the erase was running: $answer -- $(cat "$WORK/daemon.log")" ;;
esac
rm -f "$WORK/pm.sleep"
# The erase finishes on its own.  The daemon must be free again before the
# next test asks it something, so the wait is for the erase, not for the
# client that gave up on it.
for _ in $(seq 1 60); do
    grep -q 'cleared the data of com.example.slow' "$WORK/daemon.log" && break
    sleep 0.5
done
wait "$clear_pid" 2>/dev/null || true
grep -q 'cleared the data of com.example.slow' "$WORK/daemon.log" || die "the erase did not happen"
ok "the erase finished on its own thread, and the daemon kept answering"

info "CLEAR with something that is not a package name"
answer=$(ask "CLEAR ../../etc/passwd")
case "$answer" in
    ERR*) ok "CLEAR with a path is refused" ;;
    *)    die "CLEAR with a path was accepted: $answer" ;;
esac

# The daemon is root, and these two verbs run as root.  A package that is not
# installed, or one of the device's OWN system packages, is refused: the
# system's own data is the data that is worth protecting, and erasing
# com.android.providers.settings is a device that does not come back.
info "CLEAR of a package that is not installed is refused"
answer=$(ask "CLEAR com.example.absent")
case "$answer" in
    ERR*) ok "the clear of a package that is not installed is refused" ;;
    *)    die "the clear of a package that is not installed was accepted: $answer" ;;
esac
grep -q 'clear com.example.absent' "$WORK/pm.log" \
    && die "pm was asked to clear a package that is not installed"
ok "pm was not asked"

info "CLEAR of one of the device's own packages is refused"
answer=$(ask "CLEAR com.android.settings")
case "$answer" in
    ERR*) ok "the clear of a system package is refused" ;;
    *)    die "the clear of a system package was accepted: $answer" ;;
esac
grep -q 'clear com.android.settings' "$WORK/pm.log" \
    && die "pm was asked to clear one of the device's own packages"
ok "pm was not asked"

info "CLOSE of one of the device's own packages is refused"
answer=$(ask "CLOSE com.android.settings")
case "$answer" in
    ERR*) ok "the close of a system package is refused" ;;
    *)    die "the close of a system package was accepted: $answer" ;;
esac
grep -q 'force-stop com.android.settings' "$WORK/am.log" \
    && die "am was asked to stop one of the device's own packages"
ok "am was not asked"

# The blindfold: the packages that carry the identity are blind to the mouse
# as well, and the switch is a property per uid.  The daemon publishes it for
# every package on the app list, and takes it away again when a package
# leaves the list.
info "the blindfold follows the app list"
log_mark=$(wc -l < "$WORK/daemon.log")
answer=$(ask "WRITE $WORK/identity/identity.apps" "com.example.game")
case "$answer" in
    OK*) ok "the app list was written" ;;
    *)   die "the app list was refused: $answer" ;;
esac
wait_for_log 'property set: persist.aopc.input.10123.hide_input=1'
ok "the package on the list is blind to the mouse"
if tail -n "+$((log_mark + 1))" "$WORK/daemon.log" | grep -q 'persist.aopc.input.10125.hide_input=1'; then
    die "a package that is not on the list was blindfolded"
fi
ok "a package that is not on the list is not blindfolded"

answer=$(ask "WRITE $WORK/identity/identity.apps" "com.example.slow")
case "$answer" in
    OK*) ok "the app list was written" ;;
    *)   die "the app list was refused: $answer" ;;
esac
wait_for_log 'property set: persist.aopc.input.10125.hide_input=1'
wait_for_log 'property set: persist.aopc.input.10123.hide_input=0'
ok "a package that leaves the list loses the blindfold"

# A package on the list that is not installed has no uid, and the switch is
# keyed on the uid: there is nothing to blindfold, and nothing is said.
info "a package on the list that is not installed is not blindfolded"
log_mark=$(wc -l < "$WORK/daemon.log")
answer=$(ask "WRITE $WORK/identity/identity.apps" "com.example.absent")
case "$answer" in
    OK*) ok "the app list was written" ;;
    *)   die "the app list was refused: $answer" ;;
esac
wait_for_log 'published the blindfolds: 0 package(s)'
ok "a package with no uid is not blindfolded"

info "a caller that is not in the map"
printf '999999 nobody\n' > "$WORK/control.uids"
answer=$(ask PING)
[ -z "$answer" ] || die "an unmapped caller was answered: $answer"
ok "an unmapped caller is refused"

# The socket is 0666, so every app on the device can connect to it.  A refused
# connection that is not closed keeps its descriptor in the daemon: one per
# attempt, and enough of them and the daemon cannot accept anybody at all.
info "a refused connection does not leak a descriptor"
before=$(ls "/proc/$DAEMON_PID/fd" | wc -l)
for _ in $(seq 1 20); do
    AOPC_TEST_TIMEOUT=1 python3 "$WORK/client.py" "$WORK/control.sock" PING >/dev/null 2>&1 || true
done
after=$(ls "/proc/$DAEMON_PID/fd" | wc -l)
[ "$after" -le "$((before + 2))" ] \
    || die "the daemon leaked $((after - before)) descriptors for 20 refused connections"
ok "20 refused connections leak no descriptors"

ok "the control daemon behaves"
