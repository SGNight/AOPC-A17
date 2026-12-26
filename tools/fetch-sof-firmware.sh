#!/usr/bin/env bash
# Refresh the SOF audio firmware and topologies this port ships.
#
#   tools/fetch-sof-firmware.sh            write the blobs that are stale
#   tools/fetch-sof-firmware.sh --check    report what is stale, download nothing
#
# WHY THIS IS SEPARATE FROM tools/fetch-firmware.sh
#
# The GPU, WiFi and NIC blobs come from linux-firmware and are pinned to a
# commit there. The SOF blobs do not: the DSP firmware and the compiled
# topologies are sof-bin release artefacts, they are not in linux-firmware
# at all, and a runtime that does not match the topology and the kernel's SOF
# driver breaks audio outright. So they are pinned to a sof-bin release
# tarball instead.
#
# THE PIN IS THE TARBALL'S DIGEST
#
# The release ships its own sha256sum.txt, but it is INCOMPLETE: 17 of the
# 295 sof-tplg files are not in it, including the one this port ships
# (sof-hda-generic-2ch.tplg). So it cannot be the authority. The authority
# is the tarball's own sha256, and the per-file digests of everything the
# script writes are recorded in tools/sof-firmware.sha256 -- generated from
# the verified tarball, so the tree can be checked without it.
#
# Where the release DOES record a digest, that digest is checked as well:
# two independent records of the same file have to agree before the file is
# written.
#
# WHAT IS SHIPPED, AND WHY THESE PATHS
#
#   .../firmware/sof/sof-<gen>.ri            EVERY IPC3 generation: adl-n,
#                                             adl, adl-s, apl, cfl, cml, cnl,
#                                             ehl, glk, icl, jsl, rpl, rpl-s,
#                                             tgl-h, tgl
#   .../firmware/sof-ipc4/<plat>/sof-<plat>.ri   EVERY IPC4 platform: adl,
#                                             adl-n, adl-s, arl, arl-s, ehl,
#                                             lnl, mtl, nvl, nvl-s, ptl, rpl,
#                                             rpl-s, tgl, tgl-h, wcl
#   .../firmware/sof-tplg/*                 the WHOLE IPC3 topology set
#   .../firmware/sof-ipc4-tplg/*             the WHOLE IPC4 topology set
#
# A per-chip list does not survive contact with real machines. The DSP
# firmware is selected by the silicon -- the driver builds the request out
# of the platform descriptor (sound/soc/sof/intel/pci-tgl.c):
#
#     .default_fw_path  [SOF_IPC_TYPE_3] = "intel/sof"
#     .default_fw_path  [SOF_IPC_TYPE_4] = "intel/sof-ipc4/rpl"
#     .default_tplg_path[SOF_IPC_TYPE_3] = "intel/sof-tplg"
#
# -- so a machine whose generation is missing asks for a file that is not
# there, and the firmware loader's userspace fallback does not fail fast:
# it waits out its 60-second timeout, on every boot, for every file. The
# port has already paid that bill twice: once for Tiger Lake-LP (the ThinkPad
# E14 Gen 2, audio 8086:a0c8) and once for the Raptor Lake machine it runs
# on now, which asked for intel/sof/sof-rpl.ri and got "SOF firmware and/or
# topology file not found" and no sound card at all.
#
# The topology sets are shipped WHOLE for the same reason: the topology file
# name comes from the MACHINE driver, and that driver is picked at runtime
# from ACPI/NHLT -- this machine's codec turned out to be on the HDA link, so
# the generic HDA machine driver was selected and it asks for
# sof-hda-generic-*.tplg, a name with no "mtl" in it anywhere.
#
# The .ri files come from the intel-signed/ copy, which is the signed build
# a retail DSP accepts; the community/ copy is the same firmware unsigned.
#
# The IPC4 loadable modules (sof-ipc4-lib/) are NOT shipped. They are
# community-only for MTL (google_rtc_audio_processing.llext, tester.llext),
# they are loaded on demand by topologies that want them, and the topologies
# this port uses do not.
set -euo pipefail

unset -f grep egrep fgrep 2>/dev/null || true

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)

# The sof-bin release every blob below is taken from. 2026-11-21.
SOF_BIN_VER="2026.09.2"
SOF_BIN_TAG="v${SOF_BIN_VER}"
SOF_BIN_SHA="5f7bc30b2b5c1e6b0da55a33fc44e2b7f56ae9b06952edcde614f51ef6b943e1"
SOF_BIN_URL="https://github.com/thesofproject/sof-bin/releases/download/${SOF_BIN_TAG}/sof-bin-${SOF_BIN_VER}.tar.gz"

# The per-file digests of everything this script writes, generated from the
# verified tarball. tools/fetch-sof-firmware.sh --check reads it.
MANIFEST="$ROOT/tools/sof-firmware.sha256"

info() { printf '\033[36m==>\033[0m %s\n' "$*"; }
ok()   { printf '\033[32m  ok\033[0m %s\n' "$*"; }
warn() { printf '\033[33m  ~~\033[0m %s\n' "$*"; }
die()  { printf '\033[31m  !!\033[0m %s\n' "$*" >&2; exit 1; }

# release path inside the archive | destination (relative to the repo root)
# The destinations are the TRACKED sources in the device tree, not the staged
# copies under the repo-root firmware/ (those are gitignored: build.sh
# kernel_firmware_stage() copies the same bytes there for the kernel's
# CONFIG_EXTRA_FIRMWARE). Writing the staged copy would leave the record
# that matters -- the source -- untouched.
read -r -d '' BLOBS <<'EOF' || true
sof/intel-signed/sof-adl-n.ri|android_17/device/aopc/aopc/firmware/sof/sof-adl-n.ri
sof/intel-signed/sof-adl.ri|android_17/device/aopc/aopc/firmware/sof/sof-adl.ri
sof/intel-signed/sof-adl-s.ri|android_17/device/aopc/aopc/firmware/sof/sof-adl-s.ri
sof/intel-signed/sof-apl.ri|android_17/device/aopc/aopc/firmware/sof/sof-apl.ri
sof/intel-signed/sof-cfl.ri|android_17/device/aopc/aopc/firmware/sof/sof-cfl.ri
sof/intel-signed/sof-cml.ri|android_17/device/aopc/aopc/firmware/sof/sof-cml.ri
sof/intel-signed/sof-cnl.ri|android_17/device/aopc/aopc/firmware/sof/sof-cnl.ri
sof/intel-signed/sof-ehl.ri|android_17/device/aopc/aopc/firmware/sof/sof-ehl.ri
sof/intel-signed/sof-glk.ri|android_17/device/aopc/aopc/firmware/sof/sof-glk.ri
sof/intel-signed/sof-icl.ri|android_17/device/aopc/aopc/firmware/sof/sof-icl.ri
sof/intel-signed/sof-jsl.ri|android_17/device/aopc/aopc/firmware/sof/sof-jsl.ri
sof/intel-signed/sof-rpl.ri|android_17/device/aopc/aopc/firmware/sof/sof-rpl.ri
sof/intel-signed/sof-rpl-s.ri|android_17/device/aopc/aopc/firmware/sof/sof-rpl-s.ri
sof/intel-signed/sof-tgl-h.ri|android_17/device/aopc/aopc/firmware/sof/sof-tgl-h.ri
sof/intel-signed/sof-tgl.ri|android_17/device/aopc/aopc/firmware/sof/sof-tgl.ri
sof-ipc4/adl/intel-signed/sof-adl.ri|android_17/device/aopc/aopc/firmware/sof-ipc4/adl/sof-adl.ri
sof-ipc4/adl-n/intel-signed/sof-adl-n.ri|android_17/device/aopc/aopc/firmware/sof-ipc4/adl-n/sof-adl-n.ri
sof-ipc4/adl-s/intel-signed/sof-adl-s.ri|android_17/device/aopc/aopc/firmware/sof-ipc4/adl-s/sof-adl-s.ri
sof-ipc4/arl/intel-signed/sof-arl.ri|android_17/device/aopc/aopc/firmware/sof-ipc4/arl/sof-arl.ri
sof-ipc4/arl-s/intel-signed/sof-arl-s.ri|android_17/device/aopc/aopc/firmware/sof-ipc4/arl-s/sof-arl-s.ri
sof-ipc4/lnl/intel-signed/sof-lnl.ri|android_17/device/aopc/aopc/firmware/sof-ipc4/lnl/sof-lnl.ri
sof-ipc4/mtl/intel-signed/sof-mtl.ri|android_17/device/aopc/aopc/firmware/sof-ipc4/mtl/sof-mtl.ri
sof-ipc4/nvl/intel-signed/sof-nvl.ri|android_17/device/aopc/aopc/firmware/sof-ipc4/nvl/sof-nvl.ri
sof-ipc4/nvl-s/intel-signed/sof-nvl-s.ri|android_17/device/aopc/aopc/firmware/sof-ipc4/nvl-s/sof-nvl-s.ri
sof-ipc4/ptl/intel-signed/sof-ptl.ri|android_17/device/aopc/aopc/firmware/sof-ipc4/ptl/sof-ptl.ri
sof-ipc4/rpl/intel-signed/sof-rpl.ri|android_17/device/aopc/aopc/firmware/sof-ipc4/rpl/sof-rpl.ri
sof-ipc4/rpl-s/intel-signed/sof-rpl-s.ri|android_17/device/aopc/aopc/firmware/sof-ipc4/rpl-s/sof-rpl-s.ri
sof-ipc4/tgl/intel-signed/sof-tgl.ri|android_17/device/aopc/aopc/firmware/sof-ipc4/tgl/sof-tgl.ri
sof-ipc4/tgl-h/intel-signed/sof-tgl-h.ri|android_17/device/aopc/aopc/firmware/sof-ipc4/tgl-h/sof-tgl-h.ri
sof-ipc4/wcl/intel-signed/sof-wcl.ri|android_17/device/aopc/aopc/firmware/sof-ipc4/wcl/sof-wcl.ri
EOF

# No sof-ipc4/ehl: the release carries no IPC4 firmware for Elkhart Lake
# (its directory has only a community build, and the signed one is what a
# retail DSP accepts), so there is nothing to pin a digest to.

# The topology sets, as (release dir | destination dir). The IPC4 set was
# there first; the IPC3 set is the one the Tiger Lake, Alder Lake and
# Raptor Lake machines ask for, and it is the same argument: the topology
# file name comes from the machine driver, and that driver is picked at
# runtime.
read -r -d '' TPLG_SETS <<'EOF' || true
sof-ipc4-tplg|android_17/device/aopc/aopc/firmware/sof-ipc4-tplg
sof-tplg|android_17/device/aopc/aopc/firmware/sof-tplg
EOF

CHECK_ONLY=0
[[ "${1:-}" == "--check" ]] && CHECK_ONLY=1

CACHE="$ROOT/out/sofbin"
TARBALL="$CACHE/sof-bin-${SOF_BIN_VER}.tar.gz"
EXTRACT="$CACHE/sof-bin-${SOF_BIN_VER}"

info "sof-bin $SOF_BIN_TAG"

# --- the release archive -------------------------------------------------
#
# The cache is checked by digest, not by name: a tarball left by an earlier
# run with a different pin must not be reused, and a tarball that is in the
# cache but does not hash to the pin must never be unpacked.
have=""
[[ -f "$TARBALL" ]] && have=$(sha256sum "$TARBALL" | awk '{print $1}')

if [[ "$have" != "$SOF_BIN_SHA" ]]; then
    if [[ $CHECK_ONLY -eq 1 && -f "$MANIFEST" ]]; then
        # No archive and no download: the recorded table is all there is.
        info "no tarball in the cache; checking against the recorded digests"
    else
        info "downloading sof-bin $SOF_BIN_VER"
        mkdir -p "$CACHE"
        curl -fsSL --max-time 600 -o "$TARBALL" "$SOF_BIN_URL" \
            || die "sof-bin download failed ($SOF_BIN_URL)"
        have=$(sha256sum "$TARBALL" | awk '{print $1}')
        [[ "$have" == "$SOF_BIN_SHA" ]] \
            || die "sof-bin tarball sha256 mismatch
  expected $SOF_BIN_SHA
  got      $have"
    fi
fi
[[ -n "$have" && "$have" == "$SOF_BIN_SHA" ]] && ok "tarball matches the pin"

if [[ -f "$TARBALL" && "$have" == "$SOF_BIN_SHA" && ! -f "$EXTRACT/sha256sum.txt" ]]; then
    rm -rf "$EXTRACT"
    mkdir -p "$EXTRACT"
    tar xzf "$TARBALL" -C "$EXTRACT" --strip-components=1 \
        || die "sof-bin extract failed"
fi

# release_digest <release path> -- the digest the RELEASE records, if it does.
release_digest() {
    [[ -f "$EXTRACT/sha256sum.txt" ]] || return 0
    awk -v p="$1" '{
        path = $2
        gsub(/\/\.\//, "/", path)      # "sof-tplg/./name" -> "sof-tplg/name"
        sub(/^\.\//, "", path)
        if (path == p) { print $1; exit }
    }' "$EXTRACT/sha256sum.txt"
}

# The digest the recorded table holds for a release path, if any.
recorded_digest() {
    [[ -f "$MANIFEST" ]] || return 0
    awk -v p="$1" '{
        path = $3
        gsub(/\/\.\//, "/", path)
        sub(/^\.\//, "", path)
        if (path == p) { print $1; exit }
    }' "$MANIFEST"
}

# --- the write path ------------------------------------------------------
#
# Everything the script writes is listed here as (release path, destination).
# The topology set is expanded from the release's own directory listing.
all_pairs() {
    while IFS='|' read -r up dest; do
        [[ -z "$up" ]] && continue
        printf '%s|%s\n' "$up" "$dest"
    done <<<"$BLOBS"
    while IFS='|' read -r src dst; do
        [[ -z "$src" ]] && continue
        [[ -d "$EXTRACT/$src" ]] || continue
        for f in $(cd "$EXTRACT/$src" && ls); do
            printf '%s/%s|%s/%s\n' "$src" "$f" "$dst" "$f"
        done
    done <<<"$TPLG_SETS"
}

if [[ $CHECK_ONLY -eq 1 ]]; then
    # --- the check path --------------------------------------------------
    [[ -f "$MANIFEST" ]] || die "no $MANIFEST and no verified tarball: nothing to check against"

    stale=0
    missing=0
    extra=0

    while read -r want up dest; do
        [[ -z "$want" ]] && continue
        local_file="$ROOT/$dest"
        if [[ ! -f "$local_file" ]]; then
            warn "$dest is missing"
            missing=$((missing + 1))
            continue
        fi
        got=$(sha256sum "$local_file" | awk '{print $1}')
        if [[ "$got" != "$want" ]]; then
            warn "$dest is stale"
            stale=$((stale + 1))
        fi
    done < "$MANIFEST"

    # A file in the tree that the pinned release does not have is stale in
    # the worse sense: the driver can still pick it, because it is still
    # installed into the image.
    while IFS='|' read -r src dst; do
        [[ -z "$src" ]] && continue
        [[ -d "$ROOT/$dst" ]] || continue
        for f in $(cd "$ROOT/$dst" && ls); do
            [[ "$f" == *.stale ]] && continue
            [[ -f "$EXTRACT/$src/$f" ]] && continue
            warn "$dst/$f is not in the pinned release (stale file)"
            extra=$((extra + 1))
        done
    done <<<"$TPLG_SETS"

    echo
    if [[ $stale -gt 0 || $missing -gt 0 || $extra -gt 0 ]]; then
        die "$stale stale, $missing missing and $extra extra SOF file(s).
  Run: tools/fetch-sof-firmware.sh"
    fi
    ok "every SOF blob matches the pinned sof-bin release"
    exit 0
fi

# --- write ----------------------------------------------------------------
while IFS='|' read -r src dst; do
    [[ -z "$src" ]] && continue
    [[ -d "$EXTRACT/$src" ]] || die "the release was not extracted ($EXTRACT/$src missing)"
done <<<"$TPLG_SETS"

updated=0
current=0
manifest_tmp=$(mktemp)
trap 'rm -f "$manifest_tmp"' EXIT

while IFS='|' read -r up dest; do
    [[ -z "$up" ]] && continue
    src="$EXTRACT/$up"
    [[ -f "$src" ]] || die "the release has no $up"

    want=$(sha256sum "$src" | awk '{print $1}')
    # Where the release records a digest too, the two records have to agree.
    rel=$(release_digest "$up")
    if [[ -n "$rel" && "$rel" != "$want" ]]; then
        die "$up does not match the digest the release records.
  release  $rel
  archive  $want
  The archive and its own checksum file disagree -- refusing to write it."
    fi
    printf '%s  %s  %s\n' "$want" "$up" "$dest" >> "$manifest_tmp"

    local_file="$ROOT/$dest"
    if [[ -f "$local_file" ]]; then
        got=$(sha256sum "$local_file" | awk '{print $1}')
        if [[ "$got" == "$want" ]]; then
            current=$((current + 1))
            continue
        fi
    fi

    mkdir -p "$(dirname "$local_file")"
    cp "$src" "$local_file"
    got=$(sha256sum "$local_file" | awk '{print $1}')
    [[ "$got" == "$want" ]] || die "$up did not verify after the copy"
    ok "$dest updated"
    updated=$((updated + 1))
done < <(all_pairs)

# A file in the tree that the pinned release does not have is moved aside
# rather than deleted: the driver can still pick a stale topology, and the
# set is a set.
while IFS='|' read -r src dst; do
    [[ -z "$src" ]] && continue
    [[ -d "$ROOT/$dst" ]] || continue
    for f in $(cd "$ROOT/$dst" && ls); do
        [[ "$f" == *.stale ]] && continue
        [[ -f "$EXTRACT/$src/$f" ]] && continue
        mv "$ROOT/$dst/$f" "$ROOT/$dst/$f.stale"
        ok "$dst/$f moved aside (not in the pinned release)"
    done
done <<<"$TPLG_SETS"

sort -k3 "$manifest_tmp" > "$MANIFEST"
ok "$updated file(s) updated, $current already current"
info "the per-file digests are recorded in $MANIFEST"
info "commit the changed blobs: the tree, not the build, is the record"
