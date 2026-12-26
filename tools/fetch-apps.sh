#!/usr/bin/env bash
# Fetch the pinned third-party app artifacts into the vendor tree.
#
#   ./tools/fetch-apps.sh            # all of them
#   ./tools/fetch-apps.sh mpv termux # just these
#
# The blobs used to be committed to this repo (~350 MB of APKs, most of them
# upstream rebuilds away from any change we made). They are fetched instead,
# each pinned to a sha256 verified on 2026-10-13.
#
# The offline guarantee comes from the installed file matching its pin: a
# second run hashes $dest and returns without touching the network. out/apps/
# is only download staging, never a cache -- the success path moves the blob
# into the tree, and a blob left behind by a failed run is re-downloaded
# rather than reused. So `build.sh android` is safe to run offline once the
# tree is populated.
#
# Everything is a hard-fail: an unreachable host, a hash mismatch, an APK with
# no x86_64 libraries, or a destination that cannot be written exits non-zero
# rather than installing something unverified. A silently-wrong-ABI app ships
# a device that looks fine until the app is opened.
set -uo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
AOSP_ROOT="$X86_ROOT/android_17"
CACHE="$X86_ROOT/out/apps"

if [[ -t 1 ]]; then
    R=$'\e[31m'; G=$'\e[32m'; Y=$'\e[33m'; B=$'\e[1m'; N=$'\e[0m'
else
    R=''; G=''; Y=''; B=''; N=''
fi
info() { printf '%s==>%s %s\n' "$B" "$N" "$*"; }
ok()   { printf '%s  ok%s %s\n' "$G" "$N" "$*"; }
warn() { printf '%swarn%s %s\n' "$Y" "$N" "$*" >&2; }
die()  { printf '%s fail%s %s\n' "$R" "$N" "$*" >&2; exit 1; }

# ---------------------------------------------------------- the artifacts ---
# Every URL and sha256 below was fetched and hashed on 2026-10-13. Do not
# substitute a "latest" endpoint: the pin is what makes the vendor tree
# reproducible, exactly as the manifest SHAs do for AOSP itself.
#
# kernelsu_driver is deliberately absent -- that is a source tarball wired into
# the kernel build by kernel_ksu() in build.sh, not an app artifact.
declare -A VERSION URL SHA DEST

VERSION[termux]=v0.118.3
URL[termux]=https://github.com/termux/termux-app/releases/download/v0.118.3/termux-app_v0.118.3+github-debug_x86_64.apk
SHA[termux]=3550e61f4d9eb49b712fd1bd9519dc37085a4d8eb597c57a340f0a64859b7144
DEST[termux]=vendor/termux/termux.apk

VERSION[termux_bootstrap]=bootstrap-2026.10.11-r1+apt.android-7
URL[termux_bootstrap]=https://github.com/termux/termux-packages/releases/download/bootstrap-2026.10.11-r1+apt.android-7/bootstrap-x86_64.zip
SHA[termux_bootstrap]=fd3a23238566dfa6464c7d01744a1dc662088884141296ca08e45c97482953e9
DEST[termux_bootstrap]=vendor/termux/bootstrap-x86_64.zip

VERSION[materialfiles]=v1.7.5
URL[materialfiles]=https://github.com/zhanghai/MaterialFiles/releases/download/v1.7.5/app-release-universal.apk
SHA[materialfiles]=f2e7f028fbddf51d7ee90ace27a1ae4b247511e12514d1def6c9e52435feac40
DEST[materialfiles]=vendor/x86/materialfiles/MaterialFiles.apk

VERSION[kernelsu_manager]=v3.3.2
URL[kernelsu_manager]=https://github.com/tiann/KernelSU/releases/download/v3.3.2/KernelSU_v3.3.2_32767-release.apk
SHA[kernelsu_manager]=6ec8cf9be90b88328e9298702b43be42c1d12f8843c34dddf8de6bee38115790
DEST[kernelsu_manager]=vendor/x86/kernelsu/KernelSU.apk

VERSION[aurorastore]='4.8.5 nightly 2026-12-13'
URL[aurorastore]=https://auroraoss.com/downloads/AuroraStore/Nightly/AuroraStore-4.8.5-nightly-signed-2026-12-13.apk
SHA[aurorastore]=4a284a52df955dea092c3639696ac7eb270f197180fbf899fee6e64796047c7f
DEST[aurorastore]=vendor/x86/aurorastore/AuroraStore.apk

VERSION[mpv]=2026-09-17
URL[mpv]=https://github.com/mpv-android/mpv-android/releases/download/2026-09-17/app-default-x86_64-release.apk
SHA[mpv]=347cef5d0c2fe76ec95e19685597ad5d208e5309cc0642d51ae656b125ce1d07
DEST[mpv]=vendor/x86/mpv/Mpv.apk

VERSION[duckduckgo]='F-Droid 52953000 (5.295.3)'
URL[duckduckgo]=https://f-droid.org/repo/com.duckduckgo.mobile.android_52953000.apk
SHA[duckduckgo]=f8ad6fe5e2785f6965c2806ddeb66309d59df053ab75ce3cf7e96c10cae90727
DEST[duckduckgo]=vendor/x86/duckduckgo/DuckDuckGo.apk

VERSION[fdroid]='2.0.2 (2000052)'
URL[fdroid]=https://f-droid.org/repo/org.fdroid.fdroid_2000052.apk
SHA[fdroid]=19d51fad482239f6df6a99120e34513667e9a86d136dafdc4a211a68c3327b52
DEST[fdroid]=vendor/x86/fdroid/F-Droid.apk

VERSION[libretube]=v32.1
URL[libretube]=https://github.com/libre-tube/LibreTube/releases/download/v32.1/app-release.apk
SHA[libretube]=437dbb55540ac573f864938fc3595f69fc13df5d568b237aded9935559fe1353
DEST[libretube]=vendor/x86/libretube/LibreTube.apk

# The date in AuroraStore's filename is a MIRROR date, not a build date:
# nightlies dated 2026-10-09 through 2026-10-13 all return the same sha256,
# and so do the 4.8.5 nightlies dated 2026-11-29 through 2026-12-13.
# So a date change alone is not news -- the sha changing is the real signal
# that upstream rebuilt. The pin below moved 4.8.4-a2911e6f1 (versionCode 76)
# -> 4.8.5-5bfabd019 (versionCode 77): the bytes differ and the versionName
# moved with them.
#
# tools/fetch-aurorastore.py refreshes this pin. It reads the mirror's own
# file list, hashes the newest nightly and the one before it (so it can say
# whether the BUILD changed or only the mirror date did), and reads the
# versionName, the versionCode and the signing certificate out of the APK.
#
# LibreTube's release asset is generically named (app-release.apk, the same
# name in every release), so the version lives in the URL's tag path and
# nowhere in the filename. F-Droid does publish the same versionCode, but its
# build is a reproducible rebuild under F-Droid's OWN key (sha256 792b1e37…),
# and LibreTube's updater follows its GitHub releases -- an F-Droid-signed copy
# could never take that update. So the pin is upstream's signed artifact.

# Artifacts with no native code at all. They run on any ABI, so there is
# nothing for the lib/x86_64 check to find and it is skipped rather than
# failing on a correct artifact.
declare -A NO_JNI
NO_JNI[libretube]=1

# --------------------------------------------------------------- fetching ---
fetch_one() {
    local key="$1"
    local dest="$AOSP_ROOT/${DEST[$key]}"
    local blob="$CACHE/$key.bin"

    if [[ -f "$dest" ]] && echo "${SHA[$key]}  $dest" | sha256sum -c - >/dev/null 2>&1; then
        info "$key ${VERSION[$key]} already present"
        # termux ships its JNI libraries inside the APK, but device.mk copies
        # them out as separate files because system apps do not get their
        # native libs extracted (termux/termux-app#2445). A cached APK whose
        # libs were never extracted breaks kati with a confusing missing-file
        # error, so re-run the extract whenever the APK itself is skipped.
        [[ "$key" == termux ]] && extract_termux "$dest" "$(dirname "$dest")"
        ok "$key"
        return 0
    fi

    [[ -f "$dest" ]] && warn "$key: $dest does not match the pin, refetching"
    info "$key ${VERSION[$key]}"
    curl -fsSL --retry 3 -o "$blob" "${URL[$key]}" \
        || die "$key download failed: ${URL[$key]}"

    echo "${SHA[$key]}  $blob" | sha256sum -c - >/dev/null \
        || die "$key sha256 mismatch, expected ${SHA[$key]} -- upstream rebuilt or the download was tampered with; do not re-pin without checking"

    # Every APK must actually carry x86_64 code. MaterialFiles and DuckDuckGo
    # are universal builds whose filenames say nothing about ABI, so a
    # name-based check would happily install an artifact that is mostly ARM
    # and only fails at runtime, on the user's device, as an UnsatisfiedLinkError.
    # The bootstrap zip is not an APK and has no lib/ entries; skip it there.
    case "$dest" in
        *.apk)
            # Capture, do not pipe into `grep -q`: grep exits at the first match
            # and unzip dies of SIGPIPE, which pipefail would report as failure.
            # A NO_JNI artifact has no lib/ entries by design; skipping the
            # check is the only way to accept it.
            if [[ -z "${NO_JNI[$key]:-}" ]]; then
                local listing
                listing=$(unzip -l "$blob") || die "$key is not a readable zip/apk"
                grep -q 'lib/x86_64/' <<<"$listing" \
                    || die "$key has no lib/x86_64/ -- wrong ABI artifact, refusing to install"
            fi
            ;;
    esac
    # Only now is anything verified; reporting ok earlier made a rejected
    # artifact's log read "ok" then "fail".
    ok "$key sha256 ${SHA[$key]:0:12}"

    # Guard the two side-effecting commands: an unguarded mv reports "Permission
    # denied" and carries on to print ok and exit 0, which pushes the failure
    # into Soong minutes later -- the exact cost this hook exists to avoid.
    mkdir -p "$(dirname "$dest")" \
        || die "$key: cannot create $(dirname "$dest")"
    mv "$blob" "$dest" \
        || die "$key: could not install into $dest"
    ok "$key"
}

# ------------------------------------------------------------------- main ---
mkdir -p "$CACHE" || die "cannot create the download staging dir: $CACHE"

if (($#)); then
    KEYS=("$@")
    for k in "${KEYS[@]}"; do
        [[ -n "${SHA[$k]:-}" ]] \
            || die "unknown artifact '$k' (known: ${!SHA[*]})"
    done
else
    # Declaration order, so the log reads in a fixed order run to run.
    KEYS=(termux termux_bootstrap materialfiles kernelsu_manager aurorastore mpv duckduckgo fdroid libretube)
fi

for key in "${KEYS[@]}"; do
    fetch_one "$key"
done

ok "${#KEYS[@]} artifact(s) verified"