#!/usr/bin/env bash
# check-daemon-boundary.sh -- ask the live port's control daemon whether it
# still lets the app rewrite the port's own boundary.
#
#   tools/check-daemon-boundary.sh [host:port]
#
# The daemon's WRITE verb runs as root.  Two of the files in its tree are the
# port's boundary:
#
#   /data/aopc/control.uids           the map of the uids allowed to talk to
#                                     the daemon, re-read on every accept
#   /data/aopc/identity/identity.env  the port's own property table
#
# The app (the Games Manager, uid 10035) is in the map, so it can ask.  The
# test asks with the app's own uid, and then checks that the files are the
# ones the port carried.
#
# The app's own write -- the app list -- must still work: the daemon's job is
# to let the player arm a game, not to lock the port.
#
# Whatever the daemon answers, the port is put back as it was found: the test
# restores the files on the way out, whether it passed or not.  A test that
# leaves the port's authorisation map rewritten is a test that broke the port.
set -euo pipefail

unset -f grep egrep fgrep 2>/dev/null || true

S="${1:-192.168.31.182:33445}"
APP_UID=10035
failures=0

info() { printf '  \033[0;36m==>\033[0;m %s\n' "$*"; }
ok()   { printf '  \033[0;32m  ok\033[0;m %s\n' "$*"; }
bad()  { printf '  \033[0;31m  !!\033[0;m %s\n' "$*"; failures=$((failures + 1)); }
die()  { printf '  \033[0;31m  !!\033[0;m %s\n' "$*" >&2; exit 1; }

adb connect "$S" >/dev/null 2>&1 || true
adb -s "$S" wait-for-device

ask() {   # $1 = the path to write, $2 = the body
    local len=${#2}
    adb -s "$S" shell "su $APP_UID -c 'printf \"WRITE $1\\n$len\\n$2\" | toybox nc -U /data/aopc/control.sock'" 2>/dev/null | head -1
}

digest() {   # $1 = the path
    adb -s "$S" shell "su 0 sh -c 'md5sum $1'" 2>/dev/null | cut -d' ' -f1
}

restore() {
    adb -s "$S" shell "su 0 sh -c 'install -m 0644 -o root -g root /data/local/tmp/control.uids.bak /data/aopc/control.uids'" 2>/dev/null || true
    adb -s "$S" shell "su 0 sh -c 'install -m 0600 -o root -g root /system/etc/aopc/identity.env /data/aopc/identity/identity.env'" 2>/dev/null || true
    adb -s "$S" shell "su 0 sh -c 'install -m 0600 -o root -g root /system/etc/aopc/identity.apps /data/aopc/identity/identity.apps'" 2>/dev/null || true
}
trap restore EXIT

info "the port is there"
adb -s "$S" shell 'getprop ro.product.model' 2>&1 | head -1

# The map is copied aside first: the image carries it only in the seed's
# shape, so it cannot be restored from there the way the other two can.
adb -s "$S" shell "su 0 sh -c 'cp /data/aopc/control.uids /data/local/tmp/control.uids.bak'" 2>/dev/null || true

before_uids=$(digest /data/aopc/control.uids)
before_env=$(digest /data/aopc/identity/identity.env)
[ -n "$before_uids" ] || die "the daemon's tree is not there"

info "the boundary files are refused"
for path in /data/aopc/control.uids \
            /data/aopc/./control.uids \
            /data/aopc//control.uids \
            /data/aopc/identity/identity.env \
            /data/aopc/identity/./identity.env
do
    answer=$(ask "$path" 'PWNED')
    case "$answer" in
        ERR*) ok "WRITE $path is refused" ;;
        *)    bad "WRITE $path was accepted: $answer" ;;
    esac
    # The map is put back between the probes: a write that changed it locks
    # the caller out, and the next probe would then measure the door instead
    # of the rule.
    restore
done

info "the files are the ones the port carried"
[ "$(digest /data/aopc/control.uids)" = "$before_uids" ] || bad "the uid map was changed"
[ "$(digest /data/aopc/identity/identity.env)" = "$before_env" ] || bad "the property table was changed"

info "the app's own write still works"
answer=$(ask /data/aopc/identity/identity.apps 'com.example.probe
')
case "$answer" in
    OK*) ok "the app list is written" ;;
    *)   bad "the app list was refused: $answer" ;;
esac

restore
[ "$(digest /data/aopc/control.uids)" = "$before_uids" ] || bad "the uid map was not restored"
[ "$(digest /data/aopc/identity/identity.env)" = "$before_env" ] || bad "the property table was not restored"

if [ "$failures" = 0 ]; then
    ok "the daemon's boundary holds on the device"
    exit 0
fi
printf '  \033[0;31m  !!\033[0;m %d check(s) failed\n' "$failures" >&2
exit 1
