#!/usr/bin/env bash
# reset-lock-key.sh -- throw away the port's broken synthetic password so the
# framework builds a new one at the next boot.
#
# Why this exists
# ---------------
# The port's lockscreen has no credential, so the framework stores the user's
# keys behind a *synthetic password* (SP).  The SP is wrapped by a keystore key
# named `synthetic_password_<protector id>` and its state lives in
# /data/system_de/0/spblob/.  The user's own keys sit behind a keystore *super
# key* (`USER_SUPER_KEY`) and the UnlockedDeviceRequired super keys.
#
# When the keystore daemon was killed mid-write, one of those entries was left
# corrupt.  The symptom was:
#
#     *** FATAL EXCEPTION IN SYSTEM_PROCESS: android.display
#     java.lang.IllegalStateException: Failed to decrypt blob
#       at SyntheticPasswordCrypto.decryptBlob
#       at SyntheticPasswordManager.unwrapSyntheticPasswordBlob
#       at LockSettingsService.unlockUserKeyIfUnsecured
#     Caused by: java.security.InvalidKeyException: Keystore operation failed
#       ... Invalid key blob (internal Keystore code: -33)
#
# and, once the spblob state is gone, the user stays RUNNING_LOCKED forever:
# the launcher never starts and FallbackHome ("Tablet is starting...") holds
# the screen.  Nothing at runtime can undo that -- `locksettings clear` needs
# the old SP to unwrap, and there is no old SP left.
#
# The one path that *does* work is the framework's own boot-time migration
# (LockSettingsService.migrateUserToSpWithBoundKeysLocked): if the user has no
# current protector and the migration flag is not set, the framework creates a
# brand new SP, a brand new protector and brand new super keys.  This script
# sets up exactly that state:
#
#   * locksettings.db: "sp-handle" -> 0 (NULL_PROTECTOR_ID)
#                       "migrated_all_users_to_sp_and_bound_keys" -> 0
#   * keystore:        delete the user's super keys, the LSKF-bound super keys
#                      and the dead synthetic_password_* protector key
#   * spblob/:         move any leftover state out of the way
#
# The keystore rows are removed the way keystore2's own delete does it
# (database.rs:remove_key_rows): the keyentry, keymetadata, keyparameter and
# grant rows go, and the blobentry rows are marked Orphaned (state 2) so the
# daemon's garbage collector calls KeyMint's deleteKey for them.
#
# The app keys of the games are deliberately left alone: only keys with an
# auth requirement are protected by the super key, and the rest are untouched
# by a super-key change.
#
# Rules
# -----
#   * The port must be OFF.  The keystore daemon keeps the whole database in
#     memory and writes it back on exit, so an edit made while it runs is lost
#     -- and a database edited under a running daemon is how the keystore got
#     damaged in the first place.
#   * The userdata partition must not be mounted anywhere else.  Two
#     read-write mounts of the same partition is what broke the keystore.
#   * Backups are kept; nothing is deleted.
#
# Usage:
#   pkexec tools/reset-lock-key.sh                 # auto-detect the partition
#   pkexec tools/reset-lock-key.sh /dev/sdc5       # or name it
set -euo pipefail

PART=${1:-${PART:-}}
MOUNT=${MOUNT:-/mnt/aopc-lockfix}
BACKUP=${BACKUP:-/tmp/aopc-lockfix}
# The port is on wifi and its address comes from the AP's DHCP server,
# so it moves when the network changes; ADB_SERIAL overrides the list.
. "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/port-device.sh"
SERIAL=${ADB_SERIAL:-$(port_serial)}

# The candidate list, for the "is the port still up?" check below. The list
# only, on purpose: port_serial() falls back to a scan of the whole /24 when
# no candidate answers, and that scan cost four minutes on 2026-11-13 -- for a
# warning that is not a gate. Four one-second pings are enough.
CANDIDATES=${ADB_SERIAL:-$PORT_SERIAL_CANDIDATES}

info() { printf '== %s\n' "$*"; }
ok()   { printf '   %s\n' "$*"; }
warn() { printf '!! %s\n' "$*" >&2; }
die()  { printf '!! %s\n' "$*" >&2; exit 1; }

# --- privilege ---------------------------------------------------------------

if [ "$(id -u)" != "0" ]; then
    command -v pkexec >/dev/null 2>&1 || die "need root: run me with pkexec"
    exec pkexec -- "$0" ${PART:+"$PART"}
fi

# --- find the userdata partition ---------------------------------------------

find_part() {
    local p
    # Loop devices are excluded on purpose: the build's image checks leave
    # loop mounts around with a 'userdata' label, and one of those is not the
    # port's data.
    for p in $(lsblk -lnpo NAME,LABEL | awk '$2 == "userdata" && $1 !~ /loop[0-9]+$/ { print $1 }'); do
        printf '%s\n' "$p"
    done
}

if [ -z "$PART" ]; then
    mapfile -t found < <(find_part)
    case "${#found[@]}" in
        0) die "no partition labelled 'userdata'; pass the device explicitly" ;;
        1) PART=${found[0]} ;;
        *) die "several userdata partitions (${found[*]}); pass the device explicitly" ;;
    esac
fi
[ -b "$PART" ] || die "$PART is not a block device"
info "userdata partition: $PART"

# The port must be off, and the partition must not be mounted already.
if findmnt -S "$PART" >/dev/null 2>&1; then
    die "$PART is already mounted ($(findmnt -n -o TARGET -S "$PART")); unmount it first"
fi
if ping -c 1 -W 1 "$SERIAL" >/dev/null 2>&1; then
    warn "the port answers on $SERIAL -- power it off before running this"
fi

# --- mount -------------------------------------------------------------------

mkdir -p "$MOUNT" "$BACKUP"
mount -o rw "$PART" "$MOUNT" || die "could not mount $PART on $MOUNT"
cleanup() { umount "$MOUNT" 2>/dev/null || true; }
trap cleanup EXIT

TS=$(date +%s)
LOCKDB="$MOUNT/system/locksettings.db"
KEYDB="$MOUNT/misc/keystore/persistent.sqlite"
SPBLOB="$MOUNT/system_de/0/spblob"

[ -f "$LOCKDB" ] || die "$LOCKDB is not there"
[ -f "$KEYDB" ] || die "$KEYDB is not there"

# --- backups -----------------------------------------------------------------

info "backing up to $BACKUP"
cp -a "$LOCKDB" "$BACKUP/locksettings.db.$TS"
cp -a "$KEYDB" "$BACKUP/persistent.sqlite.$TS"
if [ -d "$SPBLOB" ]; then
    mkdir -p "$BACKUP/spblob.$TS"
    cp -a "$SPBLOB/." "$BACKUP/spblob.$TS/" 2>/dev/null || true
fi
ok "locksettings.db.$TS, persistent.sqlite.$TS"

# --- 1. the lockscreen state -------------------------------------------------
#
# "sp-handle" is CURRENT_LSKF_BASED_PROTECTOR_ID_KEY; 0 is NULL_PROTECTOR_ID.
# The migration flag is MIGRATED_SP_FULL; it is what keeps the framework from
# re-running the "user has no synthetic password" migration.

info "clearing the protector id and the migration flag"
sqlite3 "$LOCKDB" <<'SQL'
UPDATE locksettings SET value='0' WHERE name='sp-handle' AND user=0;
UPDATE locksettings SET value='0' WHERE name='migrated_all_users_to_sp_and_bound_keys' AND user=0;
SQL
sqlite3 "$LOCKDB" "select name||'='||value from locksettings where user=0 order by _id;"

# --- 2. the keystore ---------------------------------------------------------
#
# Deleted: the CredentialEncrypted super key, the two UnlockedDeviceRequired
# super keys, the FRP (recoverable keystore) keys -- they are auth-bound and
# would be undecryptable behind a new super key -- and the dead
# synthetic_password_* protector key.

info "removing the super keys, the LSKF-bound keys and the dead SP protector key"
sqlite3 "$KEYDB" <<'SQL'
BEGIN;
CREATE TEMP TABLE victims AS
    SELECT id FROM keyentry
     WHERE (domain=0 AND namespace=0
            AND alias IN ('USER_SUPER_KEY',
                          'USER_SCREEN_LOCK_BOUND_KEY',
                          'USER_SCREEN_LOCK_BOUND_P521_KEY'))
        OR (domain=2 AND alias LIKE 'synthetic_password_%')
        OR alias LIKE 'com.android.server.locksettings.recoverablekeystore/%';
DELETE FROM keyparameter WHERE keyentryid IN (SELECT id FROM victims);
DELETE FROM keymetadata WHERE keyentryid IN (SELECT id FROM victims);
DELETE FROM grant WHERE keyentryid IN (SELECT id FROM victims);
UPDATE blobentry SET state=2 WHERE keyentryid IN (SELECT id FROM victims);
DELETE FROM keyentry WHERE id IN (SELECT id FROM victims);
COMMIT;
SQL
sqlite3 "$KEYDB" "select alias from keyentry order by domain, namespace;"

# --- 3. the spblob state -----------------------------------------------------

if [ -d "$SPBLOB" ]; then
    n=$(find "$SPBLOB" -mindepth 1 | wc -l)
    if [ "$n" -gt 0 ]; then
        # The entries are moved ONE BY ONE.  "mv $dir/. $other/" does not work
        # -- mv refuses to move a directory onto itself and the error is
        # swallowed, so the files stayed where they were and this step
        # silently did nothing.  (It has done that twice.)
        info "moving $n leftover spblob entries aside"
        mkdir -p "$BACKUP/spblob.moved.$TS"
        moved=0
        for f in "$SPBLOB"/*; do
            [ -e "$f" ] || continue
            if mv "$f" "$BACKUP/spblob.moved.$TS/"; then
                moved=$((moved + 1))
            else
                warn "could not move $f"
            fi
        done
        ok "moved $moved of $n entries aside"
        left=$(find "$SPBLOB" -mindepth 1 | wc -l)
        [ "$left" -eq 0 ] || warn "$left spblob entries are still in place"
    fi
    chmod 700 "$SPBLOB" 2>/dev/null || true
    chown 1000:1000 "$SPBLOB" 2>/dev/null || true
fi

sync
info "done -- unmounting"
