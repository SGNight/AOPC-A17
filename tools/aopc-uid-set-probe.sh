#!/system/bin/sh
# aopc-uid-set-probe.sh -- the device half of the armed-uid check (0026, 0027).
#
# The daemon owns the policy table and republishes it every two seconds when
# the app list moves, so the probe never writes to /proc/aopc/policy: it puts
# a package on the app list, reads the armed uids when the daemon has
# republished, and puts the list back the way it was.
#
# The PACKAGE LIST is not touched.  It used to be: the kernel read it in
# 4608 byte chunks, and the arrangement of the file was the measurement
# (the bug patch 0023 fixed; that patch is not in the series any more, and
# the reader it fixed is gone with 0026).  The kernel does not read that
# list at all now (2026-12-12) --
# the daemon resolves the uids and publishes them -- so the file is left
# alone and the app list carries the whole measurement.
#
# The three lines it prints:
#
#   UIDS_BEFORE   the armed uids, before the probe package is on the list
#   UIDS          the armed uids, with the probe package on the list
#   UIDS_AFTER    the armed uids, after the list is back the way it was
#
# The middle one must have gained the probe package's uid and nothing else,
# and the last one must be the first one again: the set is REBUILT, so a uid
# that leaves the table stops being armed.  A set that only grows cannot say
# that, and the reading that could not say it was the reading the check was
# written for.
#
#   aopc-uid-set-probe.sh <package>
PKG=/data/aopc/identity/identity.apps
BAK=/data/local/tmp/aopc-apps.bak
PROBE_PKG=${1:?usage: aopc-uid-set-probe.sh <package>}

cp -p "$PKG" "$BAK" || exit 10

restore() {
    cat "$BAK" > "$PKG" 2>/dev/null
    sync
    touch "$PKG"
}
trap 'restore' EXIT

echo "UIDS_BEFORE=$(grep '^# uid' /proc/aopc/policy)"
printf '%s\n' "$PROBE_PKG" >> "$PKG"
sync
sleep 5
echo "UIDS=$(grep '^# uid' /proc/aopc/policy)"

restore
sleep 5
echo "UIDS_AFTER=$(grep '^# uid' /proc/aopc/policy)"
