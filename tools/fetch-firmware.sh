#!/usr/bin/env bash
# Refresh the firmware blobs this port ships from upstream linux-firmware.
#
#   tools/fetch-firmware.sh            fetch the blobs that are missing or stale
#   tools/fetch-firmware.sh --check    report what is stale, download nothing
#
# Why this is a script and not a habit:
#
# The blobs in this port are committed to git, and nothing in the build knows
# where they came from or how old they are. A tree that holds a two-year-old
# iwlwifi ucode builds, boots, and connects -- it just carries the bugs that
# were fixed since. The GPU blobs are worse: a missing or wrong amdgpu
# display-microcontroller blob takes the whole GPU down (see config/aopc.fragment
# for the measured failure), and the IP revision is not guessable from the part
# name.
#
# Two trees, one upstream:
#
#   firmware/                            GPU and SOF blobs, linked into the
#                                         kernel with CONFIG_EXTRA_FIRMWARE. They
#                                         have to be PLAIN files: the distro
#                                         ships them zstd-compressed and the
#                                         kernel will not decompress them.
#   android_17/device/aopc/aopc/firmware/ WiFi, Bluetooth and SOF topologies,
#                                         copied into /vendor/firmware by
#                                         device.mk.
#
# The full GPU firmware trees (nvidia, amdgpu, i915, xe, radeon) are not in
# this manifest and are NOT pin-verified: tools/mkdisk.sh packs them from the
# build host's /lib/firmware into gpufw.img, the second initrd in every GRUB
# entry, which built-in drivers read at probe time. The inline GPU set below
# stays the small pinned set for the measured machines; mkdisk warns when the
# Xe force-probe firmware is missing from the host tree.
#
# Upstream is the linux-firmware tree, pinned at one commit below. Each blob's
# sha256 is recorded next to it, so the pin is the provenance: a blob that does
# not hash to the recorded digest is not written, whatever the server sends.
#
# THE MIRROR, AND WHY IT IS NOT git.kernel.org.  The canonical tree is
# git.kernel.org, and its cgit served every blob as a plain file until
# 2026-12-24, when it began answering HTTP 403 ("403 Limited") to every
# plain/ request from this host -- not the blobs, not the revision: the HEAD
# of the tree included.  The git protocol still works there (ls-remote
# answers), so the PIN is still taken from the canonical tree's tip and
# checked against it.  Only the blob DOWNLOAD moved, to the mirror
# kernel.googlesource.org keeps of the same repository, which serves the same
# commits with the same content.
#
# NOT FROM UPSTREAM: the SOF runtime image (firmware/sof/sof-tgl.ri) and the
# IPC4 topologies. Those are Intel release artefacts from intel/sof-firmware and
# the topology releases, they are not in linux-firmware at all, and a runtime
# that does not match the topology and the kernel's SOF driver breaks audio
# outright. They are updated by hand, on purpose.
set -euo pipefail

unset -f grep egrep fgrep 2>/dev/null || true

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)

# The upstream commit every blob below is taken from. 2026-12-29.
UPSTREAM_REV="9a2a3333228a853a6e1f0fbb4ce0176335c337df"
# The mirror of that repository that serves blobs to this host.  The PIN is
# the canonical tree's (git.kernel.org's) tip; this is only the way the bytes
# travel.  Both trees carry the same commits, and the digest of every blob is
# checked against the table below whichever tree served it.
UPSTREAM_BASE="https://kernel.googlesource.com/pub/scm/linux/kernel/git/firmware/linux-firmware"

info() { printf '\033[36m==>\033[0m %s\n' "$*"; }
ok()   { printf '\033[32m  ok\033[0m %s\n' "$*"; }
warn() { printf '\033[33m  ~~\033[0m %s\n' "$*"; }
die()  { printf '\033[31m  !!\033[0m %s\n' "$*" >&2; exit 1; }

# upstream path | destination (relative to the repo root) | sha256
#
# Every blob below was fetched from upstream and hashed at the pinned
# revision on 2026-12-29 (linux-firmware 9a2a3333228a, the tip of main that
# day): the twenty-seven blobs carried at the 2026-12-24 pin hash identical,
# and three were added -- Intel's Wi-Fi 7 FM core-107 ucodes for the BZ and GL
# families (BE201/BE200) and the BZ PNVM (AOSP's gl PNVM module already
# carries the same digest).  All are listed so that a future run proves they
# are still current instead of leaving them unchecked.
read -r -d '' BLOBS <<'EOF' || true
i915/mtl_dmc.bin|firmware/i915/mtl_dmc.bin|1b3b826195d50fae6611d29e0eb348e641a3ada3e0436ee0b987124f47a0e0db
i915/mtl_gsc_1.bin|firmware/i915/mtl_gsc_1.bin|01e8e2bb0eae90e3b4471703bb04d1bd13adb43373480fb10be6f101b877e0f3
i915/mtl_guc_70.bin|firmware/i915/mtl_guc_70.bin|87bbc6be7d19699635607e09161e9dddcfb1b33748be56d96e9764f3f28e1ba0
i915/mtl_huc_gsc.bin|firmware/i915/mtl_huc_gsc.bin|3ea23f39e946122d1446565d1a07c0866bf3e3c8819b43134925371d877ca4cd
i915/tgl_dmc_ver2_12.bin|firmware/i915/tgl_dmc_ver2_12.bin|3c013ef0ad96ba73aee8e5bd04a8e27cc9b1c6e9183b1a83ce124485f325afca
i915/tgl_guc_70.1.1.bin|firmware/i915/tgl_guc_70.1.1.bin|5ab0e417fba5ec7588384e21556b30355300d450a35e06ebb94821c012611d77
i915/tgl_huc_7.9.3.bin|firmware/i915/tgl_huc_7.9.3.bin|dbb1316bac13a76427ffa7827e52b5b9affe8a4cadd23dc22e2a54e35c53bdad
amdgpu/dcn_3_1_5_dmcub.bin|firmware/amdgpu/dcn_3_1_5_dmcub.bin|035015964e5a33514201b50f43cc0643550cbee811be20da9f5e31ef6f405d76
amdgpu/dcn_3_1_6_dmcub.bin|firmware/amdgpu/dcn_3_1_6_dmcub.bin|4bb41cc282d4817b33a62d4bc5ed6787a097a171fd5558498c6f0bc39db7552a
amdgpu/gc_10_3_6_ce.bin|firmware/amdgpu/gc_10_3_6_ce.bin|ed5fe8488d16ecc0923ff34afe8aa67177d5e1f3242e1de48ef1643b263ba33b
amdgpu/gc_10_3_6_me.bin|firmware/amdgpu/gc_10_3_6_me.bin|776d2299bc4f3abffd4a7999f5a21a4e38aced8b6b4c199a83610dbabf08176d
amdgpu/gc_10_3_6_mec.bin|firmware/amdgpu/gc_10_3_6_mec.bin|7003c4a77537e9edaf67064104cd9371fac38a84f71f948349140b28d3c210e8
amdgpu/gc_10_3_6_mec2.bin|firmware/amdgpu/gc_10_3_6_mec2.bin|7003c4a77537e9edaf67064104cd9371fac38a84f71f948349140b28d3c210e8
amdgpu/gc_10_3_6_pfp.bin|firmware/amdgpu/gc_10_3_6_pfp.bin|042f5d2d223aac6a62b500a47d0d0bf33984200110da0ffca4fe5df9a96571c0
amdgpu/gc_10_3_6_rlc.bin|firmware/amdgpu/gc_10_3_6_rlc.bin|acfbac75c0dcfbfe40e222640ef17eb3dc8d206d30bc3863f275f2dd1cb132a5
amdgpu/psp_13_0_5_asd.bin|firmware/amdgpu/psp_13_0_5_asd.bin|48d24285d5aea8d7599882422282728149512e8ad078ea359837eda3c6a4d15b
amdgpu/psp_13_0_5_ta.bin|firmware/amdgpu/psp_13_0_5_ta.bin|0b7fc5a0bea6e3559df9791a57ae5a648ec6246679f8f8a6bc27defb2aa7a75e
amdgpu/psp_13_0_5_toc.bin|firmware/amdgpu/psp_13_0_5_toc.bin|2dfcc2b4d6b7f072a471da3852164560ae709bb563626997c41ef1ef17588bbe
amdgpu/sdma_5_2_6.bin|firmware/amdgpu/sdma_5_2_6.bin|3a163db00eb7e4752be8adbd61cf7dd8f08d924e59a6f798ced7dfcd89f340ed
amdgpu/vcn_3_1_2.bin|firmware/amdgpu/vcn_3_1_2.bin|31176d1a359aad08d462895eb02184b5d36c8d7570afc380ec889a9c7ffe8cb4
intel/iwlwifi/iwlwifi-ma-b0-gf-a0-89.ucode|android_17/device/aopc/aopc/firmware/iwlwifi/iwlwifi-ma-b0-gf-a0-89.ucode|1a9534cd510417d8902c05083b9c3c4d65b1f8472e276fc4e0ed125fd3e293f1
intel/iwlwifi/iwlwifi-ma-b0-gf4-a0-89.ucode|android_17/device/aopc/aopc/firmware/iwlwifi/iwlwifi-ma-b0-gf4-a0-89.ucode|752e1efd6cd5d2a28e3a355a5552079f374b32b895793b339bd221f6d1a56d00
intel/iwlwifi/iwlwifi-ma-b0-hr-b0-89.ucode|android_17/device/aopc/aopc/firmware/iwlwifi/iwlwifi-ma-b0-hr-b0-89.ucode|9b7e3cd303b98fb7d9a9b0cc28db4ab43facc7255ec6d57a83f1b161082f8cfa
intel/iwlwifi/iwlwifi-ma-b0-gf-a0.pnvm|android_17/device/aopc/aopc/firmware/iwlwifi/iwlwifi-ma-b0-gf-a0.pnvm|dde106c5d6f7bf2757de753d84d18be82ad09863f27483deab0e424c2b80ac99
intel/iwlwifi/iwlwifi-ma-b0-gf4-a0.pnvm|android_17/device/aopc/aopc/firmware/iwlwifi/iwlwifi-ma-b0-gf4-a0.pnvm|18abfe57aaeb573dde49f521a8afcff0c313ad22a53a3ba57154a658ee77b3f4
intel/iwlwifi/iwlwifi-bz-b0-fm-c0-c107.ucode|android_17/device/aopc/aopc/firmware/iwlwifi/iwlwifi-bz-b0-fm-c0-c107.ucode|75117e1bc7139e1aae3aff8af24a1118ad3f286e9473b547bedfde29868044d1
intel/iwlwifi/iwlwifi-bz-b0-fm-c0.pnvm|android_17/device/aopc/aopc/firmware/iwlwifi/iwlwifi-bz-b0-fm-c0.pnvm|2da92f02418fbde8d8210eb582d9697faa222f8ee2da229e29b8a108ea5c4c5c
intel/iwlwifi/iwlwifi-gl-c0-fm-c0-c107.ucode|android_17/device/aopc/aopc/firmware/iwlwifi/iwlwifi-gl-c0-fm-c0-c107.ucode|cb33a383c65f3bc3bb19db319f50eedcae07c2ea2e53bfb4c88173d0b51144ed
intel/ibt-0180-0041.sfi|android_17/device/aopc/aopc/firmware/intel/ibt-0180-0041.sfi|d57add81bf2f748da38f3f05ad3ecc2260e5001b34de5dbe07cfe732dfd1c4b7
rtl_nic/rtl8168h-2.fw|firmware/rtl_nic/rtl8168h-2.fw|0b4beab008e308f28296c13188ee23edfeff7d865e398a7ade170495c8cec7e6
EOF

CHECK_ONLY=0
[[ "${1:-}" == "--check" ]] && CHECK_ONLY=1

info "upstream linux-firmware $UPSTREAM_REV"

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

stale=0
updated=0

while IFS='|' read -r up dest want; do
    [[ -z "$up" ]] && continue
    local_file="$ROOT/$dest"

    if [[ -f "$local_file" ]]; then
        got=$(sha256sum "$local_file" | awk '{print $1}')
        if [[ "$got" == "$want" ]]; then
            ok "$dest is current"
            continue
        fi
    else
        got=""
    fi

    stale=$((stale + 1))
    if [[ $CHECK_ONLY -eq 1 ]]; then
        warn "$dest is stale or missing"
        continue
    fi

    info "fetching $up"
    # The mirror serves a blob base64-encoded with ?format=TEXT, so the
    # download is decoded before it is hashed. The digest in the table is the
    # authority: a blob that does not decode to it is not written.
    url="$UPSTREAM_BASE/+/$UPSTREAM_REV/$up?format=TEXT"
    # The mirror is served by a busy machine and answers 5xx under load.
    # Retry: a transient failure must not be mistaken for a missing blob.
    fetched=0
    for attempt in 1 2 3 4 5; do
        if curl -fsSL --max-time 120 "$url" 2>/dev/null | base64 -d > "$tmp/blob"; then
            fetched=1
            break
        fi
        sleep 5
    done
    [[ $fetched -eq 1 ]] || die "could not fetch $up from $UPSTREAM_BASE
  The path may have moved in upstream; check the file list of the pinned
  commit and update the table in this script."

    have=$(sha256sum "$tmp/blob" | awk '{print $1}')
    if [[ "$have" != "$want" ]]; then
        die "$up does not match the recorded digest.
  expected $want
  got      $have
  The upstream commit in this script and the table disagree. Re-pin both
  together -- do not write a blob whose digest is not recorded here."
    fi

    mkdir -p "$(dirname "$local_file")"
    cp "$tmp/blob" "$local_file"
    ok "$dest updated to $want"
    updated=$((updated + 1))
done <<<"$BLOBS"

echo
if [[ $CHECK_ONLY -eq 1 ]]; then
    if [[ $stale -gt 0 ]]; then
        die "$stale blob(s) are stale or missing. Run: tools/fetch-firmware.sh"
    fi
    ok "every firmware blob matches the pinned upstream"
    exit 0
fi

ok "$updated blob(s) updated, $(( $(wc -l <<<"$BLOBS") - stale )) already current"
info "commit the changed blobs: the tree, not the build, is the record"
