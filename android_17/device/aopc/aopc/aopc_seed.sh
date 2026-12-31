#!/system/bin/sh
#
# aopc-seed -- first-boot root seeding that shell-domain services cannot do.
#
# Runs as an init service with NO seclabel (init context): full DAC +
# relabel rights, so no new sepolicy. Everything is marker-guarded under
# /data/local/tmp/aopc-seed: each task runs once, a userdata wipe re-arms.
# Logs its own uid/context first so logcat proves the context assumption.
set -u

TAG="aopc_seed"
MARK_DIR=/data/local/tmp/aopc-seed
mkdir -p "$MARK_DIR" 2>/dev/null
log -t "$TAG" "uid=$(id -u) ctx=$(cat /proc/self/attr/current 2>/dev/null)"

# --- Device provisioning ---------------------------------------------------
# The Setup Wizard owns these two bits. It is the HOME activity while it is
# pending, so the framework launches it at systemReady and the lock screen
# stays down while the device is unprovisioned (the keyguard's visibility
# follows device_provisioned). The wizard writes both bits itself when it
# finishes; this script only repairs them when the wizard is already done and
# a bit went missing -- Settings' homepage refuses to open without
# device_provisioned=1 ("Device is not provisioned, exiting Settings", in
# onCreate, so the window flashes and disappears with no crash to find), and
# user_setup_complete=0 additionally keeps RecentTasks from recording a task.
#
# "Is the wizard done?" is asked the way the framework asks it: which activity
# is the HOME activity right now? The wizard's activity is enabled while it is
# pending and disabled when it is done, so HOME answers the wizard first and
# the launcher after.
#
# A probe that does not answer must fail CLOSED. Writing device_provisioned=1
# on a fresh install because a probe failed would provision the device before
# anything could ask for it, and the wizard would be unreachable for good --
# worse than a device that needs one settings put by hand.
#
# The --components flag matters: "pm resolve-activity --brief" prints a
# priority line and THEN the component, and a two-line answer would fall
# through the case below into the branch that writes the bits. With
# --components the answer is the component alone.
PROVISION_HOME=""
PROVISION_HOME=$(pm resolve-activity --brief --components \
    -a android.intent.action.MAIN -c android.intent.category.HOME 2>/dev/null)

case "$PROVISION_HOME" in
    com.aopc.setupwizard/*)
        log -t "$TAG" "the setup wizard is pending; leaving the device unprovisioned"
        ;;
    ""|"No activity found"*)
        log -t "$TAG" "the home activity probe did not answer; leaving the bits alone"
        ;;
    *)
        if [ "$(settings get global device_provisioned 2>/dev/null)" != "1" ]; then
            settings put global device_provisioned 1
        fi
        if [ "$(settings get secure user_setup_complete 2>/dev/null)" != "1" ]; then
            settings put secure user_setup_complete 1
        fi
        log -t "$TAG" "the setup wizard is done; repaired the provisioning bits"
        ;;
esac
log -t "$TAG" "provisioned=$(settings get global device_provisioned 2>/dev/null) setup=$(settings get secure user_setup_complete 2>/dev/null)"

# --- Device name -------------------------------------------------------------
# Settings seeds the default device name from Build.MODEL, so the device used
# to call itself "SM-X710" -- a board code, not a name. The two are different
# things: the board code is the model (ro.product.model), and the marketing
# name is the device's name.
#
# The test is on the value and not on a marker, so a name the user chose in
# Settings survives: only the defaults this port has shipped are replaced --
# "SM-X710" (the old board code), "SM-X910" (the current board code) and
# "Samsung Tab S9 Ultra" (the marketing name before it was corrected).
case "$(settings get global device_name 2>/dev/null)" in
    null|SM-X710|SM-X910|"Samsung Tab S9 Ultra")
        settings put global device_name "Samsung Galaxy Tab S9 Ultra"
        log -t "$TAG" "device name set to Samsung Galaxy Tab S9 Ultra"
        ;;
esac

# --- Auto-rotation ----------------------------------------------------------
# AOSP ships def_accelerometer_rotation=false (phones default portrait), so a
# fresh database was seeded with rotation off before the sensors HAL had a
# real accelerometer to drive it. The SettingsProvider overlay sets the new
# default; this migrates a device provisioned with the old default once. The
# marker makes later user choices survive.
if [ ! -f "$MARK_DIR/accelerometer_rotation" ]; then
    if [ "$(settings get system accelerometer_rotation 2>/dev/null)" != "1" ]; then
        settings put system accelerometer_rotation 1 &&
            log -t "$TAG" "auto-rotation enabled for the tablet default"
    fi
    : > "$MARK_DIR/accelerometer_rotation"
fi

# --- Keyguard --------------------------------------------------------------
# The old device.mk shipped ro.lockscreen.disable.default=true, which
# LockSettingsStorage bakes into locksettings.db at first boot. That flag is
# what actually removed the keyguard -- the property is read nowhere else --
# so a device provisioned with an old image keeps the drawer's lock button
# blanking the display instead of raising the lock screen. Clear it.
if [ "$(locksettings get-disabled 2>/dev/null)" = "true" ]; then
    locksettings set-disabled false
    log -t "$TAG" "re-enabled the keyguard"
fi

# --- Display timeout --------------------------------------------------------
# aopc_stay_awake.sh used to run on every boot and write the "never" sentinel
# (2147483647) into screen_off_timeout, together with stay_on_while_plugged_in=7.
# The result was a display that never blanked, locked or unlocked: there was no
# screen timer at all. That script is gone, and this repairs a device whose
# settings database was provisioned while it was still there.
#
# The test is on the value and not on a marker, so a timeout the user chose in
# Settings survives: only "never", the stock 60 s default and "not set" are
# replaced -- with 15 minutes, the port's default.
#
# Anything UNDER a minute is replaced too, and that is the case that bit. The
# lock-screen test in tools/test-aopc-ui.sh writes 15000 to force the display
# off, and when the device could not be reached afterwards to put the value
# back, 15000 stayed in the settings database and survived every boot: a
# 15-second display timeout that blanked the panel while the user was still
# reading. Measured 2026-10-30 on the ThinkPad (i915), and the settings
# database still carried it long after the run that leaked it.
#
# A timeout that short is a test artefact, not a choice anyone makes on a
# desktop, so it is repaired here like the others.
#
# 600000 (the port's own default until this was raised to a quarter of an hour)
# is repaired too: it is a default this script wrote, not a choice anyone made,
# and the value the user asked for is the new one.
timeout="$(settings get system screen_off_timeout 2>/dev/null)"
case "$timeout" in
    2147483647|600000|60000|null|"")
        settings put system screen_off_timeout 900000
        log -t "$TAG" "screen timeout set to 900000 ms"
        ;;
    *)
        # Only a plain number can be compared; anything else is left alone.
        case "$timeout" in
            ''|*[!0-9]*) ;;
            *)
                if [ "$timeout" -lt 60000 ]; then
                    settings put system screen_off_timeout 900000
                    log -t "$TAG" "screen timeout ${timeout} ms was too short, set to 900000 ms"
                fi
                ;;
        esac
        ;;
esac
# Any non-zero value keeps the display on whatever the timeout says: the
# bitmask is tested against the plug type, and a desktop is always on AC.
# AOSP seeds BATTERY_PLUGGED_ANY (15), not the 7 this test used to look for,
# and an unset value falls back to BATTERY_PLUGGED_AC (1) inside
# PowerManagerService, so "null" has to be cleared as well. There is no
# user-facing setting for this on a desktop, so 0 is always the right value.
case "$(settings get global stay_on_while_plugged_in 2>/dev/null)" in
    0) ;;
    *)
        settings put global stay_on_while_plugged_in 0
        log -t "$TAG" "cleared stay_on_while_plugged_in"
        ;;
esac

# Sleep: the stock default is -1, which never suspends. The port's default is
# 15 minutes, like the display timeout, so a machine left alone does not sit
# awake forever. -1 is still honoured once the user has picked it in Settings:
# only the default is rewritten, and only once (after this the value is 900000
# and the case below no longer matches).
#
# This is a DISPLAY timer, not a suspend timer: config_useAutoSuspend is false
# in the framework overlay, so going to sleep turns the panel off and leaves
# the CPU running. See the overlay for why the port must never suspend.
case "$(settings get system sleep_timeout 2>/dev/null)" in
    -1|null|"")
        settings put system sleep_timeout 900000
        log -t "$TAG" "sleep timeout set to 900000 ms"
        ;;
esac

# --- Notification listener for AOPCUI --------------------------------------
# The Action Center is the notification surface on this port: it lists
# notifications from its own NotificationListenerService. Android only binds a
# listener that has been explicitly granted, so without this the panel stays
# permanently empty and the tray's bell never shows the "unread" glyph.
#
# The component belongs to SystemUI, not to a separate app: AOPCUIShared is a
# static library inside SystemUI, so the merged manifest publishes the service
# as com.android.systemui/com.aopc.systemui.actioncenter.NotificationMirrorService.
# The grant lives in the notification policy file, so it survives reboots and
# only has to be re-issued after a userdata wipe -- but issuing it every boot
# is harmless and repairs a wiped policy file.
NLS=com.android.systemui/com.aopc.systemui.actioncenter.NotificationMirrorService
# Retried: the grant lands in the notification policy file, and if the single call is made
# before the policy service can take it, the Action Center stays empty -- and stays empty
# until the next boot, because nothing else re-issues the grant. A failure here is silent
# apart from this log line, so it is worth a handful of attempts.
nls_try=0
while [ "$nls_try" -lt 5 ]; do
    if cmd notification allow_listener "$NLS" 2>/dev/null; then
        log -t "$TAG" "granted notification listener to $NLS (attempt $((nls_try + 1)))"
        break
    fi
    nls_try=$((nls_try + 1))
    [ "$nls_try" -lt 5 ] && sleep 3
done
if [ "$nls_try" -ge 5 ]; then
    log -t "$TAG" "could NOT grant notification listener to $NLS after 5 attempts"
fi

# --- Termux prefix ---------------------------------------------------------
# MOVED TO THE END OF THIS SCRIPT. The block waits for the app to be
# installed, and it is the only part of the seed that waits: keeping it in the
# middle delayed the mesa/drirc/cpuinfo setup below it by the whole wait
# (measured 2026-11-14: the mesa cache setup ran 120 s late because of it).

# --- Mesa per-app GL spoofing config -------------------------------------
# Three files, and one order.
#
#   /system/etc/drirc          the port's defaults, in the image
#   /storage/emulated/0/aopc   the person's own copy, edited by hand or by the app
#   /data/aopc/dric            the copy Mesa parses: the daemon's projection of the
#                               person's own directory
#
# The image's file is read first and the runtime directory second, and a later value
# wins for the option it names: the person's file overrides the image's for the games
# it names and leaves every other game exactly as the image has it.
#
# Why the projection exists at all: the emulated storage is a FUSE mount, and it is
# closed to an app without READ_EXTERNAL_STORAGE. A game is such an app, so the game
# process cannot read /storage/emulated/0/aopc. /data/aopc is readable by an app, so
# the daemon (device/aopc/aopc/aopc_control.c) copies the person's file there and
# Mesa parses that. The copy is mechanical and it is refreshed when the source
# changes, so a file edited with a text editor is picked up too.
#
# The old DRIRC_CONFIGDIR property is still the trap it was, and it is still gone:
# Mesa's xmlconfig.c is an if/else, not a merge, so a property pointing at a
# directory makes Mesa read ONLY that directory and skip the image's file -- and a
# stale copy then silently unspoofed EVERY game (verified 2026-10-16: a 0700 parent
# directory made the copy unreadable and every game fell back to the Intel
# renderer). The port's Mesa patch ignores the property on Android altogether.
#
# The directories are created here so that they are there early. The daemon creates
# them too, and it has to: the emulated storage is mounted late, and the person may
# delete their own directory.
DRIC_USER_DIR=/storage/emulated/0/aopc
DRIC_RUNTIME_DIR=/data/aopc/dric
mkdir -p "$DRIC_RUNTIME_DIR" 2>/dev/null && chmod 755 "$DRIC_RUNTIME_DIR" 2>/dev/null
# 0755 and not 0771: Mesa's parseConfigDir() calls scandir(), and scandir() returns
# SILENTLY when it cannot read the directory -- a directory the games cannot list is
# a directory that is silently not there.
mkdir -p "$DRIC_USER_DIR" 2>/dev/null

# The port does not pick a driver, so the person's copy must not pick one either.
#
# The drirc carries the IDENTITY -- the vendor, the renderer, the extension list,
# the Vulkan fields -- and the driver is the card's own, which Mesa's loader
# picks per device (iris on Intel, radeonsi on AMD, zink on the NVIDIA cards
# where upstream requires it).  The image's copy stopped naming a driver on
# 2026-12-25; a copy of the person's that still names one would OVERRIDE that
# for the games it names, because Mesa parses the runtime directory second and a
# later value wins for the option it names (src/util/xmlconfig.c: the image's
# copy first, the runtime directory second).
#
# The option was the port's own until then -- the drirc of 2026-12-20 named
# zink for every application entry -- so it is dropped here, and only it: the
# person's own vendor, renderer, version and extension edits stay.  A file that
# names no driver is what the port's rule is.
for dric in "$DRIC_USER_DIR"/*.conf; do
    [ -f "$dric" ] || continue
    if grep -q 'name="dri_driver"' "$dric" 2>/dev/null; then
        sed -i '/name="dri_driver"/d' "$dric" 2>/dev/null &&
            echo "aopc-seed: the driver's own choice dropped from $dric" >&2
    fi
done

# --- Mesa on-disk shader cache -------------------------------------------
# Off by default on Android by design: disk_cache_os.c compiles
# `disable_by_default = true` under DETECT_OS_ANDROID, and its comment points
# at EGL_ANDROID_blob_cache as the Android answer. The opt-out is an ordinary
# property -- os_get_option_secure() still falls through to
# os_get_android_option() when the env var is unset, and that maps
#   MESA_SHADER_CACHE_DISABLE  -> debug.mesa.shader.cache.disable
#   MESA_SHADER_CACHE_DIR      -> debug.mesa.shader.cache.dir
#   MESA_SHADER_CACHE_MAX_SIZE -> debug.mesa.shader.cache.max.size
# (lowercase, every '_' becomes '.'; "debug." is searched before "vendor."
# and the bare name). So this needs no Mesa patch and no rebuild.
# World-writable on the LEAF, not 0755: every app uid must write the SAME
# cache, and Mesa's find_or_mkdir_if_needed() creates it with the first app's
# uid if we have not already, which would lock every other app out of its own
# cache. Sticky (1777) so one app cannot unlink another's entries.
MESA_CACHE_DIR=/data/aopc/mesa
MESA_CACHE_LEAF=$MESA_CACHE_DIR/mesa_shader_cache
if mkdir -p "$MESA_CACHE_LEAF" &&
   chmod 755 "$(dirname "$MESA_CACHE_DIR")" &&
   chmod 1777 "$MESA_CACHE_LEAF"; then
    # Mesa shards entries into "%s/%c%c" of the cache key -- 256 buckets --
    # and mkdir()s each one on demand. An app's umask is 077, so the first app
    # to touch a bucket creates it 0700 and every OTHER app then silently
    # fails to cache into that bucket. Pre-creating all 256 world-writable
    # (sticky, so one app cannot unlink another's entry) is the only way a
    # single shared dir works for a device with more than one game.
    for _b in $(seq 0 255); do
        _d=$(printf '%s/%02x' "$MESA_CACHE_LEAF" "$_b")
        [ -d "$_d" ] || mkdir "$_d" 2>/dev/null
        chmod 1777 "$_d" 2>/dev/null
    done
    unset _b _d
    setprop debug.mesa.shader.cache.dir "$MESA_CACHE_DIR"
    setprop debug.mesa.shader.cache.disable false
    # 256M, not Mesa's 1G default: this is one shared dir on a 14 GB /data.
    setprop debug.mesa.shader.cache.max.size 256M
    log -t "$TAG" "mesa shader cache -> $MESA_CACHE_LEAF"
else
    log -t "$TAG" "mesa cache dir FAILED: cannot create $MESA_CACHE_LEAF"
fi

# --- Guest /proc/cpuinfo for the ARM translator ----------------------------
# libhoudini copies this text verbatim and serves it as the guest's
# /proc/cpuinfo; AT_HWCAP comes only from the `Features:` tokens it knows -- the
# 40 arm64 names (fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics ...
# frint). 32-bit names (neon, vfp, thumb, ...) are ignored by the translator,
# and the identity lines are ignored too but ARE what a guest parses.
#
# The file is COPIED, not generated.  The image carries it -- device.mk installs
# device/aopc/aopc/houdini/etc/houdini/cpuinfo.arm64.txt at
# /system/etc/aopccpu/cpuinfo.arm64.txt -- and that file is the port's own copy
# of a real SM8550 dump (the Galaxy S23 Ultra's: the same SoC and the same
# vendor, and every core's part, variant and revision in it is the one that
# silicon reports).  A generator here was a SECOND copy of the same table, and
# the two drifted: the seed wrote Qualcomm's private core ids (implementer
# 0x51, part 0x001/0x002/0x004) while the file in the image carried ARM's
# (0x41, 0xd46/0xd47/0xd4d/0xd4e), so the guest's CPU depended on which of the
# two the machine had.  The file is the truth; the seed puts it in front of the
# translator.
#
# Shape: no `model name` line, no `Processor` line, BogoMIPS 38.40 -- the shape
# a phone's own dump has.  The identity lines are ARM's, as a real SM8550
# kernel reports them: implementer 0x41 (ARM Ltd), the clusters as 0xd4e (one
# Cortex-X3), 0xd4d (two Cortex-A715), 0xd47 (two Cortex-A710) and 0xd46
# (three Cortex-A510), and the variant and the revision as the silicon's own
# (r1p0, r1p0, r2p0, r1p1).  `CPU implementer/variant/part` are cosmetic for
# the translator (it ignores them; apps read `Hardware`) -- but they are NOT
# cosmetic for a guest that parses the file, and they used to be the ANDROID
# EMULATOR's cpuinfo under the line `Processor : AArch64 Processor rev 1
# (aarch64)`: no phone reports that, so it was the one part of the guest's
# identity that gave the emulator away.
#
# Deliberate deviation from the real dump, and a MEASURED one: the Features
# line carries the tokens the TRANSLATOR can execute, and the donor's own two
# limits decide which those are.
#
# The first limit is the line's LENGTH.  The donor copies the Features line
# into a 128-byte buffer (the feature parser, sub_2B6480), so the line may be
# at most 127 characters -- 116 for the value after the "Features\t: "
# prefix.  One character more and the donor writes to its own marker address:
# every arm64 app dies the moment the translator starts with "dead: 0x1001"
# (SIGSEGV, fault addr 0xdead1001).  That is what killed the long list a
# real phone carries (read over USB on 2026-12-25 from a MediaTek D9000
# device, whose list is the ARMv8.2 set): its LENGTH, not its words.
#
# The second limit is the WORDS.  The donor maps them onto the guest's
# AT_HWCAP out of its own table of the 32 arm64 HWCAP names, and it refuses
# one of them -- "cpuid" -- by killing the guest with SIGILL at start-up.  The
# port's own probe (tools/feat-probe.c) measures the rest: it runs one
# instruction per test on the port, and the half-precision arithmetic and
# load/store, LDAPR and SDOT all execute and answer right, so fphp, asimdhp,
# lrcpc and asimddp are in the line.  "asimdrdm" is executed wrongly (FRINTX
# answers 2 for 2.5, where ARM says 3), so it is not.
#
# "atomics" stays: it is the guest's AT_HWCAP_ATOMICS, and the port's games
# ask for it.
# Houdini DROPS the file outright above 16 KB (cmp against 0x3FFE), so the file
# stays well under that anyway.
#
# The port's OWN cpuinfo is the image's copy: the file the translator has to
# read is the file that is already there, so there is NOTHING TO MOUNT.  A bind
# mount puts the translator's path in the host's mount table, and every app can
# read that table -- measured 2026-12-21, that one line was the only
# /proc/mounts leak the games could see ("houdini", the translator's own
# mount).  The copy is still written: it is the port's own cpuinfo, and it is
# what the daemon serves when a profile carries a cpuinfo of its own (that one
# does need the mount, and the mount comes back with it).
#
# /system is ro (fstab.aopc), so a profile's cpuinfo of its own is bind-mounted
# over the image's copy.  Re-run EVERY boot -- a mount does not survive a
# reboot.
CI_DIR=/data/aopc
CI=$CI_DIR/cpuinfo.arm64.txt
CI_TARGET=/system/etc/aopccpu/cpuinfo.arm64.txt
CI_IMAGE=$CI_TARGET
if mkdir -p "$CI_DIR" && chmod 755 "$(dirname "$CI_DIR")" "$CI_DIR"; then
    if [ ! -s "$CI_IMAGE" ]; then
        log -t "$TAG" "guest cpuinfo: the image has no $CI_IMAGE"
    else
        # umount first: a mount left over from an earlier run (a profile's
        # cpuinfo of its own) must not stay in the mount table, and the copy
        # below has to be the IMAGE's file and not the mounted one.
        umount "$CI_TARGET" 2>/dev/null
        if cp "$CI_IMAGE" "$CI.tmp" && mv "$CI.tmp" "$CI"; then
            chmod 644 "$CI"
            log -t "$TAG" "guest cpuinfo: the image's own SM8550 file (no mount)"
        else
            log -t "$TAG" "guest cpuinfo: write FAILED ($CI)"
        fi
    fi
else
    log -t "$TAG" "guest cpuinfo: cannot create $CI_DIR"
fi

# --- The desktop settings the flags hold back --------------------------------
# AOSP keeps a set of desktop-only Settings behind aconfig flags, and they
# are off by default because the desktop build turns them on. This port IS the
# desktop build, but the flags are read from device_config, which is empty on a
# fresh device, so they sit at their "off" default.
#
# They are written every boot, not once: device_config lives in /data, and a
# wipe of it puts the flags back to off.
#
#   ethernet_settings          the Ethernet page. The machine has a wired port
#                              ("To switch networks, disconnect ethernet" is what
#                              the Network page says), and the page is where the
#                              wired link is configured.
#   show_user_details_settings_for_self
#                              the owner's own user details. On a desktop the
#                              user is managed locally.
#   show_add_users_from_signin_toggle
#                              the "add users from the sign-in screen" toggle.
#
# The flags live in the desktop_* namespaces; the key is the flag's package
# qualified name.
dc_put() {
    cmd device_config put "$1" "$2" "$3" 2>/dev/null \
        || log -t "$TAG" "device_config put $1 $2 failed"
}
dc_put desktop_connectivity \
    com.android.settings.connectivity.ethernet_settings true
dc_put desktop_users_and_accounts \
    com.android.settings.flags.show_user_details_settings_for_self true
dc_put desktop_users_and_accounts \
    com.android.settings.flags.show_add_users_from_signin_toggle true

# --- The control daemon's uid map ---------------------------------------------
# The daemon accepts a connection only from a uid this map names, and it re-reads the
# map on every accept. The map therefore has to hold the CURRENT uid of every package
# that is allowed to talk to it -- and a reinstall changes the uid, which is why the map
# is refreshed at every boot and by tools/refresh-control-uids.sh on demand.
#
# Only the packages the port authorises are listed. Listing every installed package
# would let every app on the device drive the daemon.
UIDMAP=/data/aopc/control.uids
: > "$UIDMAP.tmp"
for pkg in com.aopc.keymapper; do
    pm list packages -U "$pkg" 2>/dev/null \
        | sed -n 's/^package:\(.*\) uid:\([0-9][0-9]*\)$/\2 \1/p' >> "$UIDMAP.tmp"
done
# The Games Manager's own uid, or a warning: the map is the daemon's
# authorisation, and that app is the one that talks to it.  A map that holds
# only root is not empty any more, so this has to be said out loud.
if ! grep -q 'com.aopc.keymapper' "$UIDMAP.tmp"; then
    log -t "$TAG" "control uid map: the Games Manager's uid is NOT in it -- the package manager did not answer, so the app cannot talk to the daemon (tools/refresh-control-uids.sh fixes it)"
fi
# Root is in the map as well, so the port's identity can be driven from a
# terminal: tools/aopc-identity.sh talks to this daemon as root, and the
# Games Manager app is not the only way to arm a game any more.  The map is
# the daemon's authorisation and it is re-read on every accept.
printf '0 root\n' >> "$UIDMAP.tmp"
mv "$UIDMAP.tmp" "$UIDMAP"
chmod 0644 "$UIDMAP"
log -t "$TAG" "control uid map: $(cat "$UIDMAP" | tr '\n' ' ')"

# --- Termux prefix ---------------------------------------------------------
# The prefix is the app's own $PREFIX (files/usr). Termux's bootstrap
# installer normally lays it down itself, and with the UPSTREAM apk it does
# it correctly (measured 2026-11-14: the app's own installer produced a
# correct 20480-byte ELF libandroid-support.so and a login shell).
#
# The port used to ship a platform-signed, repacked Termux, and THAT apk's
# embedded bootstrap zip was misaligned (it even warns "extra bytes at
# beginning"), so the libandroid-support.so it laid down was garbage (~150 KB
# instead of the real ~20 KB shim) and the second-stage shell died with
#     CANNOT LINK EXECUTABLE ".../usr/bin/bash":
#         library "libandroid-support.so" not found
# Since 2026-11-14 Termux is a user app carrying its own upstream signature,
# so the apk is byte-identical to the upstream release and that defect is gone.
#
# The seed still installs the official, verified bootstrap zip itself, because
# the decision is based on the *validity* of the live prefix every boot, NOT on
# a once-only marker -- two defects made the old marker+exec-guard approach
# let the broken install survive:
#   * `pm clear com.termux` wipes /data/data/com.termux/files but leaves
#     /data/local/tmp (where the marker lives) untouched, so the marker
#     survived the clear and permanently disarmed seeding.
#   * `[ ! -x .../usr/bin/bash ]` is fooled by corruption: the app's broken
#     installer still creates an *executable* bash, so the guard read the
#     half-broken prefix as "already installed" and never repaired the lib.
# This block therefore re-validates each boot and repairs whatever is broken.
#
# NOTE: TU is the app's *base* data dir, not the files dir. Every path below is
# written as "$TU/files/...". An earlier version set TU=.../files and then still
# appended /files/, so every reference resolved to /data/data/com.termux/files/
# files/... -- a phantom dir. The line-58 guard therefore never matched and the
# seeding block was skipped silently every boot, while Termux's own broken
# installer kept laying down the garbage libandroid-support.so. TU must be the
# parent so "$TU/files" is the real /data/data/com.termux/files.
TU=/data/data/com.termux

# Termux is a USER app since 2026-11-14: it is pm-installed by
# aopc_preload.sh, and that script starts at the same sys.boot_completed as
# this one. The two are not sequenced, so on the first boot after a flash the
# app may not be installed yet, and the seeding below would silently do
# nothing: the app would install and then fail to start a shell until the next
# boot. So wait for the install instead of skipping the work.
#
# The wait is for the app's DATA DIR, not for its files/ subdir. installd
# creates the app data dir with cache/ and code_cache/ only; files/ appears
# when the app itself first runs -- and on a fresh install that happens only
# after the user opens the app. The old wait therefore ran its full 120 s on
# every boot, seeded nothing, and delayed the mesa/drirc setup above it by
# the same 120 s (measured 2026-11-14: the seed started at 07:37:50 and the
# mesa cache setup ran at 07:39:50, exactly the length of the wait).
#
# The wait is bounded and it is skipped when there is nothing to wait for:
#   * the app is already there -> the first test ends it;
#   * the user uninstalled it -> the preload's marker says so, and waiting
#     would add minutes to every boot for an app that is not coming back.
# That marker is written by aopc_preload.sh, which keeps its markers in
# /data/local/tmp/aopc-preload. This script's own MARK_DIR is
# /data/local/tmp/aopc-seed, so the old check looked in the wrong directory
# and the wait always ran its full length.
#
# This block is LAST in this script on purpose: it is the only part that waits,
# and nothing above it may sit behind the wait.
PRELOAD_MARK_DIR=/data/local/tmp/aopc-preload
waited=0
while [ ! -d "$TU" ] && [ "$waited" -lt 24 ]; do
    [ -f "$PRELOAD_MARK_DIR/com.termux" ] && break
    sleep 5
    waited=$(( waited + 1 ))
done
[ -d "$TU" ] || log -t "$TAG" "Termux seed: app dir still absent after $(( waited * 5 ))s, retrying next boot"

# Valid only if bash is executable AND the one library the second-stage shell
# actually needs is a real, correctly-sized ELF. libandroid-support is a ~20 KB
# shim; the app's broken installer writes a ~150 KB non-ELF blob there, so both
# the size ceiling and (when `od` is available) the ELF magic catch it.
termux_prefix_valid() {
    _bash="$TU/files/usr/bin/bash"
    _lib="$TU/files/usr/lib/libandroid-support.so"
    [ -x "$_bash" ] || return 1
    [ -s "$_lib" ] || return 1
    _sz=$(stat -c %s "$_lib" 2>/dev/null)
    [ -n "$_sz" ] && [ "$_sz" -le 65536 ] || return 1
    _magic=$(od -An -tx1 -N4 "$_lib" 2>/dev/null | tr -d ' \n')
    # Only enforce the magic when od produced output, so a missing od cannot
    # cause a needless re-seed every boot.
    if [ -n "$_magic" ]; then
        [ "$_magic" = "7f454c46" ] || return 1
    fi
    return 0
}

# The prefix lives in the app's files/ dir, and installd does not create that
# dir: it appears when the app first runs. Create it here, owned by the app, so
# the prefix can be seeded before the app has ever been opened -- otherwise the
# first launch is the app's own installer, which is the broken one on the old
# repacked apk.
TUID=""
if [ -d "$TU" ]; then
    TUID="$(stat -c %u "$TU" 2>/dev/null)"
    if [ -z "$TUID" ]; then
        log -t "$TAG" "Termux seed: no uid for the app dir, retry next boot"
    elif [ ! -d "$TU/files" ]; then
        if mkdir -p "$TU/files" 2>/dev/null; then
            chown "$TUID:$TUID" "$TU/files" 2>/dev/null
            chmod 700 "$TU/files" 2>/dev/null
            log -t "$TAG" "created $TU/files for uid $TUID"
        fi
    fi
fi

if [ -n "$TUID" ] && [ -d "$TU/files" ] \
        && [ -f /vendor/etc/preload/termux-bootstrap.zip ] \
        && ! termux_prefix_valid; then
    rm -rf "$TU/files/usr" "$TU/files/usr-staging"
    mkdir -p "$TU/files/usr"
    if unzip -q -o /vendor/etc/preload/termux-bootstrap.zip \
            -d "$TU/files/usr" 2>/dev/null; then
        (cd "$TU/files/usr" 2>/dev/null && \
            find . -type d -exec chmod 700 {} + && \
            chmod 700 bin/* libexec/* lib/apt/apt-helper/* \
                lib/apt/methods/* \
                etc/termux/termux-bootstrap/second-stage/termux-bootstrap-second-stage.sh \
                2>/dev/null; \
            while IFS= read -r line; do
                old="${line%%←*}"; new="${line##*←}"
                [ -n "$old" ] && [ -n "$new" ] && ln -s "$old" "$new"
            done < SYMLINKS.txt)
        chown -R "$TUID:$TUID" "$TU/files/usr"
        CTX="$(stat -c %C "$TU/files" 2>/dev/null)"
        [ -n "$CTX" ] && chcon -R "$CTX" "$TU/files/usr" 2>/dev/null
        : > "$MARK_DIR/termux"
        log -t "$TAG" "seeded Termux prefix (uid $TUID)"
    else
        log -t "$TAG" "Termux seed: unzip failed"
    fi
fi

# The port's identity: the property table and the list of packages that carry
# it.  The image carries both (device.mk copies them into /system/etc/aopc/),
# and they live under /data/aopc/identity/, root-only.
#
# The DIRECTORY is 0700 and the files are 0600, and that is the boundary that
# keeps the game out: on this port every app runs in u:r:zygote:s0 -- the
# zygote that reads them and the game alike -- so the SELinux rules cannot
# tell them apart, and the DAC modes are what do.  A file created inside a
# 0700 directory stays unreachable whatever its own mode says.
#
# identity.env is the image's table, so it is refreshed at every boot: an
# image update has to carry the new table.  identity.apps is the player's list
# -- the daemon writes it -- so an existing file is NOT overwritten.
IDENTITY_DIR=/data/aopc/identity
if mkdir -p "$IDENTITY_DIR" && chmod 700 "$IDENTITY_DIR"; then
    if [ -f /system/etc/aopc/identity.env ]; then
        install -m 0600 -o root -g root /system/etc/aopc/identity.env "$IDENTITY_DIR/identity.env"
    fi
    if [ ! -f "$IDENTITY_DIR/identity.apps" ] && [ -f /system/etc/aopc/identity.apps ]; then
        install -m 0600 -o root -g root /system/etc/aopc/identity.apps "$IDENTITY_DIR/identity.apps"
    fi
    # The run record: one line per armed process start, written by the
    # zygote.  It is a boot's worth, so it is emptied here: a record that
    # grows for ever is a partition that fills.
    : > "$IDENTITY_DIR/runs.log" 2>/dev/null && chmod 0600 "$IDENTITY_DIR/runs.log"
    log -t "$TAG" "identity: the table and the app list are in $IDENTITY_DIR"
fi

# The tablet's memory: the body the apps the port arms read instead of the
# host's /proc/meminfo.  The image carries the capture (the Tab S9 Ultra's
# own /proc/meminfo, 12288 MB), and the copy here is the PERSON's own: it
# is written once and not overwritten, so a body edited by hand survives
# every boot -- the same rule as the app list.
#
# The kernel reads this file on the app's behalf, as the port's own read,
# so the file is 0600: the app cannot read it, and the port's answer is not
# something the app can find by itself.
MI=/data/aopc/meminfo.arm64.txt
if [ ! -f "$MI" ] && [ -f /system/etc/aopc/meminfo.arm64.txt ]; then
    if install -m 0600 -o root -g root /system/etc/aopc/meminfo.arm64.txt "$MI" 2>/dev/null; then
        log -t "$TAG" "the meminfo body is in $MI"
    else
        log -t "$TAG" "the meminfo body could not be seeded"
    fi
fi

# Signal that the tree is written, so init can relabel it. Both files here are
# created at runtime and inherit /data's label (system_data_root_file), which
# no app may read. init relabels the tree when it sees this property; it
# cannot be done from here, shell may not set file contexts.
setprop debug.aopc.seed.done 1

exit 0
