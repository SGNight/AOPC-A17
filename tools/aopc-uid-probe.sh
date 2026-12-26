#!/system/bin/sh
# aopc-uid-probe.sh -- the device half of the uid probe (patch 0023).
#
# RETIRED (2026-12-12).  This probe measured the kernel's own reader of the
# package manager's list, and patch 0022 took that reader away: the daemon
# resolves the uids now and publishes them with the rule, so the kernel
# never opens that file.  There is nothing left here to measure, and
# tools/check-kernel-fixes.sh does not call this any more.
#
# The instrument that replaced it is tools/aopc-uid-set-probe.sh, and it
# touches the APP LIST only -- the package list is not touched at all.
#
# The daemon owns the policy table and republishes it every two seconds when
# the app list moves, so the probe never writes to /proc/aopc/policy: it puts
# the probe file in the place of the package list, names the probe package on
# the app list, and reads the uid table when the daemon has republished.
#
# The digests are checked before anything is touched, and everything is
# restored at the end.
#
#   aopc-uid-probe.sh <the list's digest> <the probe file's digest> <package>
PKG=/data/system/packages.list
APPS=/data/aopc/identity/identity.apps
BAK=/data/local/tmp/aopc-pkg.bak
ABAK=/data/local/tmp/aopc-apps.bak
PROBE=/data/local/tmp/aopc-probe.list
WANT_ORIG=${1:?usage: aopc-uid-probe.sh <orig digest> <probe digest> <package>}
WANT_PROBE=${2:?usage: aopc-uid-probe.sh <orig digest> <probe digest> <package>}
PROBE_PKG=${3:?usage: aopc-uid-probe.sh <orig digest> <probe digest> <package>}

cp -p "$PKG" "$BAK" || exit 10
cp -p "$APPS" "$ABAK" || exit 11

restore() {
    cat "$BAK" > "$PKG" 2>/dev/null
    cat "$ABAK" > "$APPS" 2>/dev/null
    sync
    touch "$APPS"
}
trap 'restore' EXIT

GOT=$(sha256sum "$PKG" | cut -d' ' -f1)
[ "$GOT" = "$WANT_ORIG" ] || {
    echo "the package list is $GOT and the probe was planned on $WANT_ORIG"
    echo "the probe does not run: the list moved under it"
    exit 12
}
[ "$(sha256sum "$PROBE" | cut -d' ' -f1)" = "$WANT_PROBE" ] || {
    echo "the probe file is not the one that was planned"
    exit 13
}

echo "UIDS_BEFORE=$(cat /proc/aopc/policy | grep '^# uid')"
cat "$PROBE" > "$PKG"
sync
printf '%s\n' "$PROBE_PKG" >> "$APPS"
sync
sleep 5
echo "UIDS=$(cat /proc/aopc/policy | grep '^# uid')"

restore
sleep 5
echo "UIDS_AFTER=$(cat /proc/aopc/policy | grep '^# uid')"
echo "LIST=$(sha256sum "$PKG" | cut -d' ' -f1)"
echo "LIST_WAS=$WANT_ORIG"
