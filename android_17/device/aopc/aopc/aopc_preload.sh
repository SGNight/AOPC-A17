#!/system/bin/sh
#
# aopc_preload -- install the sideload-only APKs as user apps, and grant the
# permissions each one needs to actually work.
#
# The port's own AOPC Build Tester rides here too, and for the opposite reason:
# it is an arm64 APK with an arm64 native library, and it has to run in the guest
# through the translator, so it cannot be a system app on an x86_64 product.
#
# KernelSU manager, MaterialFiles and the five third-party apps (Aurora Store,
# F-Droid, LibreTube, DuckDuckGo, mpv) plus Termux cannot ship as system apps
# with their original signatures (see device.mk and each vendor/x86/*/Android.bp),
# so they ride in /vendor/etc/preload/ (prebuilt_etc file modules,
# byte-identical) and are pm-installed here as regular user apps. A user app is
# what the user can uninstall, which is the point: the third-party apps used to
# be system apps in product/app, so they could not be removed at all.
#
# The byte-identical copy is also what keeps the signatures: nothing repacks
# the archive, so each app keeps its own upstream certificate and can still
# update itself in place. The old system install had to re-sign, which is what
# presigned+preprocessed was for.
#
# Runs on every boot, EARLY: the service starts at `on boot` (init.aopc.rc),
# which is before system_server has published the package manager and long
# before ART's first-boot dexopt -- and the install is the slowest thing in
# the boot. Measured on the port (2026-11-21): the eight apps took 119 s
# from sys.boot_completed to the last marker, of which only ~43 s was the
# installs; the rest was contention with ART compiling every system app for
# the first boot at the same moment. Started early, the batch runs while
# the machine is otherwise idle and the apps are in place before the user
# is at the desktop.
#
# Measured again after the move (2026-11-21, the live device): the batch
# started at 18:32:22.970 -- one second BEFORE the launcher's process
# (18:32:23.223) -- and the seven apps that went in took 57 s of install
# time. The eighth (Termux) took the rest, 184 s, and FAILED: it was the
# one install the Play Store's verifier had no cached verdict for, and the
# verifier's scan cannot finish on this device. The verifier is kept out
# of the way below, and every install is bounded, so one bad install can no
# longer take the other seven with it.
#
# The marker per package under
# /data/local/tmp/aopc-preload means "done", and its CONTENT is the md5 of the
# APK we installed:
#   marker present + package absent  -> the user uninstalled it; leave it gone.
#   marker present + package present -> the marker records what WE last
#       installed, not what is on the device: the user may have replaced it
#       since (an update from elsewhere). So we do not own the installed
#       version -- we only know whether the image's APK differs from what we
#       last installed, and hand the decision to pm. pm refuses a downgrade
#       (a newer user-installed build) and refuses a foreign signature, and in
#       both cases the marker stays stale and the attempt repeats every boot.
#       That is deliberate -- a transient failure (full /data) must recover --
#       and it is logged, so it is visible rather than silent. Without the
#       attempt at all the manager never leaves the version it was first
#       installed at, while the driver keeps reporting the new versionCode --
#       "both at v3.3.1" would hold in the tree and never on the device.
#       shortcut: md5 of the bytes, not versionCode -- nothing on the device can
#       read an APK manifest, so "is it newer" is only answerable as "do the
#       bytes differ". Upgrade when fetch-apps.sh's sha256 changes.
#   marker absent                     -> a user-sideloaded package: record the
#       image's md5 as its baseline and never overwrite it.
# A userdata wipe removes the markers, so everything reinstalls.
#
# Runs in the shell domain (like adb shell pm install); no special sepolicy.
set -u

MARK_DIR=/data/local/tmp/aopc-preload
TAG="aopc_preload"

# How long ONE install may take before it is called failed and the batch moves
# on.  A stuck install must not hold the other seven hostage: measured on the
# port (2026-11-21), one install sat inside the package manager for three
# minutes and the whole batch went from ~60 s to 239 s.
INSTALL_TIMEOUT="${INSTALL_TIMEOUT:-120}"

# Keep the Play Store's verifier out of these installs.
#
# The image ships the Play Store, and on this device it is the REQUIRED
# verifier ("Verifier: com.android.vending" in the package manager's dump).
# For an app it has no cached verdict for, a fresh install is sent to it, and
# its scan cannot finish: it fails with
# "ApkAnalysisException: ALLOW_LIST_DOWNLOAD_FILE_NOT_FOUND_EXCEPTION" (it
# wants to download an allow-list it cannot reach) and answers verdict 3 --
# "allow, with warnings".  A verdict with warnings waits for somebody to
# acknowledge them, and a shell install has no UI to acknowledge them in, so
# the session sat there for three minutes and then failed
# (PackageInstallerSession.commit -> markAsSealed).
#
# This is AOSP's own knob for it (VerifyingSession.isAdbVerificationEnabled):
# Settings.Global "verifier_verify_adb_installs" = 0 means "do not verify
# installs that come from adb/root".  Measured on the port: with it, the same
# Termux install took 0.98 s instead of hanging for three minutes.
#
# The name is NOT "package_verifier_include_adb" -- that is the name a reader
# would guess, and setting it does nothing (it is a different key entirely;
# Settings.Global.PACKAGE_VERIFIER_INCLUDE_ADB is "verifier_verify_adb_installs").
#
# It is written AFTER wait_for_package_manager, not here: the settings service
# is part of system_server, so before the package manager exists `settings put`
# exits with "cmd: Can't find service settings" and the value never lands.
# Measured on the port 2026-12-31 (boot 08:38): the write failed that way, the
# setting was absent from settings_global.xml, and every preload install went
# to Finsky's verifier and timed out after 10-12 s (nine apps, 114 s).

# Wait for the package manager, and for user 0 to be unlocked.
#
# The service starts at `on boot`, which is EARLY: init starts the zygote at
# zygote-start and the zygote starts system_server, and system_server is what
# publishes the package manager. Until that has happened pm cannot install
# anything, and until user 0 is unlocked the install is refused outright
# ("User is not unlocked" -- the user's credential-encrypted storage does not
# exist yet). Installing before that is not "installing early", it is
# installing nothing.
#
# Two cheap checks, polled: `service check package` says whether the service
# is registered (a binder round trip, no output to parse), and `dumpsys user`
# says whether user 0 is unlocked (10 ms on this device). The wait is bounded:
# a boot that never gets there must not leave this script polling forever, and
# the next boot tries again.
wait_for_package_manager() {
    i=0
    while [ "$i" -lt 90 ]; do
        if service check package 2>/dev/null | grep -q found \
                && dumpsys user 2>/dev/null | grep -q "0=RUNNING_UNLOCKED"; then
            return 0
        fi
        sleep 2
        i=$((i + 1))
    done
    log -t "$TAG" "the package manager did not come up within 180s, the preload is skipped"
    return 1
}

apk_md5() {
    [ -f "$1" ] && md5sum "$1" 2>/dev/null | cut -d' ' -f1
}

install_one() {
    pkg="$1"
    apk="$2"
    mark="$MARK_DIR/$pkg"
    want="$(apk_md5 "$apk")"
    have=""
    [ -f "$mark" ] && have="$(cat "$mark" 2>/dev/null)"
    if pm list packages 2>/dev/null | grep -q "package:${pkg}$"; then
        if [ ! -f "$mark" ]; then
            have="$want"
        elif [ -n "$want" ] && [ "$want" != "$have" ]; then
            out="$(timeout "$INSTALL_TIMEOUT" pm install -r "$apk" 2>&1)"
            if [ $? -eq 0 ]; then
                have="$want"
                log -t "$TAG" "updated $pkg from preload"
            else
                # Marker left stale on purpose, so this retries next boot. Say
                # so: pm's reason (newer build installed, foreign signature,
                # full /data) is not parsed, and without this line a manager
                # stuck at the wrong version is invisible.
                log -t "$TAG" "preload upgrade failed for $pkg: installed copy not replaced, retrying next boot"
                log -t "$TAG" "  pm said: $out"
            fi
        fi
        # No md5 (no md5sum on the device) -> leave the marker absent instead
        # of writing an empty one, which would read as a pending upgrade.
        if [ -n "$have" ]; then
            mkdir -p "$MARK_DIR" 2>/dev/null
            printf '%s' "$have" > "$mark" 2>/dev/null
        fi
        return 0
    fi
    # Absent, with a surviving marker: the user uninstalled it on purpose.
    [ -f "$mark" ] && return 0
    if [ ! -f "$apk" ]; then
        log -t "$TAG" "preload install failed for $pkg: the apk is missing ($apk)"
        return 0
    fi
    # The timeout is the point: an install that never returns must not take
    # the other seven with it.  pm's own output is kept, because "the install
    # failed" without a reason is the one thing that cannot be acted on.
    out="$(timeout "$INSTALL_TIMEOUT" pm install -r "$apk" 2>&1)"
    rc=$?
    if [ "$rc" -eq 0 ]; then
        [ -n "$want" ] && { mkdir -p "$MARK_DIR" 2>/dev/null
            printf '%s' "$want" > "$mark" 2>/dev/null; }
        log -t "$TAG" "installed $pkg from preload"
    elif [ "$rc" -eq 124 ]; then
        log -t "$TAG" "preload install timed out for $pkg after ${INSTALL_TIMEOUT}s: $out"
    else
        log -t "$TAG" "preload install failed for $pkg (rc=$rc): $out"
    fi
}

# WebLibre was dropped from the image on 2026-10-13 (Task 5 repoints the default
# browser at DuckDuckGo), but a device that flashed with userdata preserved
# still has it in /data/app. It answers the http(s) VIEW query, so the default
# browser set has three components where preferred-apps/pc.xml names two:
# PreferredComponent.isSuperset() fails, ComputerEngine drops the preferred
# filter and every http(s) link opens a chooser. No-op where it was never
# installed; the marker goes too, so nothing can resurrect it.
if wait_for_package_manager; then
    # The settings service is up now; keep the Play Store's verifier out of
    # the adb/root installs below. Read the value back so a failure is visible.
    if settings put global verifier_verify_adb_installs 0 2>/dev/null \
            && [ "$(settings get global verifier_verify_adb_installs 2>/dev/null)" = "0" ]; then
        log -t "$TAG" "install verification disabled for adb/root installs"
    else
        log -t "$TAG" "could not disable the install verifier: settings put failed"
    fi
    log -t "$TAG" "preload: package manager is up, installing"
else
    exit 0
fi
PRELOAD_START=$(date +%s 2>/dev/null || echo 0)

pm uninstall --user 0 eu.weblibre.gecko >/dev/null 2>&1 && \
    log -t "$TAG" "removed dropped preload app eu.weblibre.gecko"
rm -f "$MARK_DIR/eu.weblibre.gecko" 2>/dev/null

install_one me.weishu.kernelsu /vendor/etc/preload/KernelSU.apk
install_one me.zhanghai.android.files /vendor/etc/preload/MaterialFiles.apk
# Termux goes third on purpose: aopc_seed.sh extracts the Termux prefix into
# the app's data directory, and that script starts at the same
# sys.boot_completed as this one, so it waits for the app to appear. The
# earlier Termux lands, the shorter that wait is -- the rest of this list
# includes a 181 MB browser and can take minutes.
install_one com.termux /vendor/etc/preload/Termux.apk
install_one com.aurora.store.nightly /vendor/etc/preload/AuroraStore.apk
install_one org.fdroid.fdroid /vendor/etc/preload/F-Droid.apk
install_one com.github.libretube /vendor/etc/preload/LibreTube.apk
install_one com.duckduckgo.mobile.android /vendor/etc/preload/DuckDuckGo.apk
install_one is.xyz.mpv /vendor/etc/preload/Mpv.apk
# The port's own instrument: the AOPC Build Tester. It goes last because it is
# the smallest of the nine (60 KB) and it is the one app that has to be there
# before anyone measures anything -- but it is also the one that carries an
# arm64 native library, so its install is the one that has to extract.
install_one aopc.osarch.probe /vendor/etc/preload/AopcBuildTester.apk

# --- What each app needs to actually work ---------------------------------
#
# Two different mechanisms, and for every app installed here neither can come
# from /system/etc/default-permissions/aopc-default-permissions.xml:
# DefaultPermissionGrantPolicy.parseExceptions drops any <exception> whose
# package is not on the system image unless it carries a matching cert=, and
# none of these packages is a system package (`dumpsys package` shows no SYSTEM
# flag). Measured on the device: with an exception naming it in that file,
# POST_NOTIFICATIONS still came up granted=false. The grants moved here with
# the apps.
#
# Doing it here rather than in aopc_seed.sh is the ordering, not the taste:
# both services start from sys.boot_completed and nothing sequences them, so
# the seed script can run before the package exists. Here it is guaranteed
# present, because the install is a few lines up.
#
#   pm grant        PROTECTION_DANGEROUS runtime permissions.
#   cmd appops set  the "special access" toggles, which are AppOps and have no
#                   runtime-permission equivalent at all:
#                     MANAGE_EXTERNAL_STORAGE  all-files access. Without it a
#                                              file manager sees only its own
#                                              app-specific directories.
#                     REQUEST_INSTALL_PACKAGES Aurora Store IS the package
#                                              manager here; without it every
#                                              install stalls on the "allow
#                                              from this source" dialog.
#
# Re-run every boot: a user can revoke either kind, and a grant that silently
# disappeared is worse than one that never appeared.
#
# The list is what the apps held when they were still system apps, read off
# the live device with `dumpsys package` (2026-11-14). Two entries deserve a
# note:
#
#   DuckDuckGo's location: AOSP grants ACCESS_FINE/COARSE_LOCATION to the
#   default browser (DefaultPermissionGrantPolicy, the "Browser" case), but
#   only to a SYSTEM package -- both there and in
#   BrowserRoleBehavior.grantAsUser, which checks
#   PackageUtils.isSystemPackageAsUser. As a user app it gets nothing, so the
#   grant is explicit here.
#
#   Termux's MANAGE_EXTERNAL_STORAGE, SYSTEM_ALERT_WINDOW,
#   REQUEST_INSTALL_PACKAGES and GET_USAGE_STATS are appops it held because it
#   was platform-signed. Those appops are what the system checks, and they can
#   be set for any app, so they are set here. What it cannot get back is
#   WRITE_SECURE_SETTINGS, DUMP and READ_LOGS: those are signature|privileged
#   and only a platform-signed app holds them. Inside Termux they only ever
#   mattered for a shell that is NOT root, and this image ships KernelSU, so
#   the way to run dumpsys or logcat in Termux is to grant Termux root in the
#   manager.
grant_perm() {
    pm grant "$1" "$2" 2>/dev/null &&
        log -t "$TAG" "granted $2 to $1" ||
        log -t "$TAG" "grant FAILED: $1 $2"
}

grant_perm me.zhanghai.android.files android.permission.POST_NOTIFICATIONS
grant_perm com.aurora.store.nightly android.permission.POST_NOTIFICATIONS
grant_perm com.aurora.store.nightly android.permission.READ_EXTERNAL_STORAGE
grant_perm com.aurora.store.nightly android.permission.WRITE_EXTERNAL_STORAGE
grant_perm org.fdroid.fdroid android.permission.POST_NOTIFICATIONS
grant_perm org.fdroid.fdroid android.permission.READ_EXTERNAL_STORAGE
grant_perm org.fdroid.fdroid android.permission.WRITE_EXTERNAL_STORAGE
grant_perm org.fdroid.fdroid android.permission.CAMERA
grant_perm org.fdroid.fdroid android.permission.BLUETOOTH_CONNECT
grant_perm org.fdroid.fdroid android.permission.BLUETOOTH_SCAN
grant_perm org.fdroid.fdroid android.permission.BLUETOOTH_ADVERTISE
grant_perm org.fdroid.fdroid android.permission.ACCESS_LOCAL_NETWORK
grant_perm com.github.libretube android.permission.POST_NOTIFICATIONS
grant_perm com.duckduckgo.mobile.android android.permission.ACCESS_COARSE_LOCATION
grant_perm com.duckduckgo.mobile.android android.permission.ACCESS_FINE_LOCATION
grant_perm com.termux android.permission.POST_NOTIFICATIONS

# The stores' AppOps, on top of the two the header describes. Aurora and
# F-Droid are the two installers here; their REQUEST_INSTALL_PACKAGES AppOp is
# what turns the "allow from this source" prompt into a working install.
#   REQUEST_DELETE_PACKAGES  both uninstall from their own app list; without
#                            the AppOp that is a trip to Settings.
#   WRITE_SETTINGS           F-Droid's "wifi only" toggle writes a system
#                            setting.
#   SYSTEM_ALERT_WINDOW      Termux draws over other apps (the floating
#                            terminal); it is a special access the user can
#                            also toggle in Settings.
#   GET_USAGE_STATS          Termux's usage-stats toggle.
for entry in \
    "me.zhanghai.android.files MANAGE_EXTERNAL_STORAGE" \
    "com.aurora.store.nightly MANAGE_EXTERNAL_STORAGE" \
    "com.aurora.store.nightly REQUEST_INSTALL_PACKAGES" \
    "com.aurora.store.nightly REQUEST_DELETE_PACKAGES" \
    "org.fdroid.fdroid MANAGE_EXTERNAL_STORAGE" \
    "org.fdroid.fdroid REQUEST_INSTALL_PACKAGES" \
    "org.fdroid.fdroid REQUEST_DELETE_PACKAGES" \
    "org.fdroid.fdroid WRITE_SETTINGS" \
    "com.termux MANAGE_EXTERNAL_STORAGE" \
    "com.termux REQUEST_INSTALL_PACKAGES" \
    "com.termux SYSTEM_ALERT_WINDOW" \
    "com.termux GET_USAGE_STATS"
do
    set -- $entry
    pm list packages 2>/dev/null | grep -qx "package:$1" || continue
    cmd appops set "$1" "$2" allow 2>/dev/null &&
        log -t "$TAG" "appops: $1 $2 allow" ||
        log -t "$TAG" "appops: FAILED $1 $2"
done

# --- Default browser --------------------------------------------------------
#
# DuckDuckGo is the port's default browser, and the image used to say so in
# preferred-apps/pc.xml. That mechanism cannot name a user app: AOSP's
# preferred-apps reader (services/core/.../pm/Settings.java,
# applyDefaultPreferredActivityLPw) sets the preferred component only when it
# carries the SYSTEM flag -- a third-party match is counted as
# haveNonSys and the preference is silently dropped, which is what puts a
# chooser in front of every http(s) link.
#
# The role manager is the mechanism that works for any app: the browser role
# only asks that the holder has an exported activity for VIEW+BROWSABLE over
# http (BrowserRoleBehavior), and DuckDuckGo has one. Setting it here, after
# the install, is what puts DDG back as the default browser.
#
# The WebView shell stays a fallback: when DDG is uninstalled, the role goes
# with it and RoleManagerService hands the role to the one remaining
# qualifying package.
if pm list packages 2>/dev/null | grep -qx "package:com.duckduckgo.mobile.android"; then
    if cmd role add-role-holder --user 0 android.app.role.BROWSER \
            com.duckduckgo.mobile.android >/dev/null 2>&1; then
        log -t "$TAG" "browser role: com.duckduckgo.mobile.android"
    else
        log -t "$TAG" "browser role FAILED for com.duckduckgo.mobile.android"
    fi
fi

# Touchpad: tap-to-click is on by default, but tap-dragging ("grab": tap,
# hold, move -- the only drag possible with dead pad buttons) defaults OFF.
# Seed both when unset so a deliberate user change sticks.
# How long the batch took, so the log carries the measurement instead of the
# marker timestamps having to be read off the filesystem.
PRELOAD_END=$(date +%s 2>/dev/null || echo 0)
if [ "$PRELOAD_START" != "0" ] && [ "$PRELOAD_END" != "0" ]; then
    log -t "$TAG" "preload: nine apps installed in $((PRELOAD_END - PRELOAD_START))s"
fi

for _s in "touchpad_tap_to_click 1" "touchpad_tap_dragging 1"; do
    set -- $_s
    CUR="$(settings get system "$1" 2>/dev/null)"
    if [ -z "$CUR" ] || [ "$CUR" = "null" ]; then
        settings put system "$1" "$2" 2>/dev/null
    fi
done
exit 0
