#!/usr/bin/env bash
#
# Fetch the two upstream trees this port builds against, into the layout
# build.sh expects, and apply the one patch that lives outside them.
#
#   ./build.sh sync              everything, pinned to the recorded revisions
#   ./build.sh sync aosp         AOSP only
#   ./build.sh sync kernel       kernel only
#   ./build.sh sync patches      re-apply out-of-tree patches only
#   ./build.sh sync payloads     fetch the shim, the translator payload and
#                                the Widevine tree (the parts of the build
#                                that are not in this repository)
#   ./build.sh sync verify       check every project was actually checked out
#
# Neither tree is committed to this repository -- together they are ~350 GB of
# unmodified upstream code. They are reproduced from pinned revisions instead,
# which is what makes a ~2 MB repository sufficient. See docs/index.md.
#
# Expect this to take a long time and a lot of disk on first run. It is safe to
# interrupt and re-run: every step checks for its own completion first.
#
# Environment overrides:
#   JOBS=32             sync parallelism
#   REFERENCE=<path>    root of an existing checkout (one containing android_17/
#                       and linux/) to read objects from instead of the network.
#                       Turns hours or days of transfer into minutes. See below.
#   PINNED=0            track android17-release as it moves, instead of
#                       reproducing the exact tree this port was built from
#   KERNEL_REMOTE=<url> where to clone the kernel from
#
set -euo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
AOSP_ROOT="$X86_ROOT/android_17"
KERNEL_SRC="$X86_ROOT/linux"

AOSP_MANIFEST_URL="https://android.googlesource.com/platform/manifest"
AOSP_BRANCH="android17-release"
PINNED_MANIFEST="aosp-android17-pinned.xml"

# Pristine upstream at this revision -- there is no fork. Any kernel change in
# this project is either a config symbol in config/aopc.fragment or one
# of the three patches under patches/linux/.
#
# v7.2.11 (a2de78ee6ed8bf8cd99d177c74865a6e8c3cb6ea, 2026-10-15) is the
# current stable per kernel.org. The previous pin was 7b20d05fd38de8e0be168956f6fd241d750c7d69
# = v7.2.10 (2026-10-11), and before that 5fce161649b4 = v7.2.9 (2026-10-03).
#
# IMPORTANT: point releases are NOT in torvalds/linux. v7.2.11 lives in the
# stable tree, so `git fetch --tags origin` (which points at torvalds) will
# never retrieve it -- a stable remote is required:
#     git remote add stable https://git.kernel.org/pub/scm/linux/kernel/git/stable/linux.git
#     git fetch stable tag v7.2.11 --no-tags
# sync_kernel does the tag-existence check below and fetches if missing, so
# that remote must already exist on a fresh clone. See docs/03-kernel.md.
#
# Three nouveau patches were dropped when moving to 7.2.9; they no longer
# apply (upstream refactored drivers/gpu/drm/nouveau/ 34 times in that range)
# and this port targets Intel only. They are kept, unapplied, in
# patches/linux-dropped-nouveau/ with the reason. Do not reintroduce them
# without hardware to test on.
#
# UPDATE 2026-10-07: hardware exists (i7-14th-gen + RTX 4060 hybrid laptop).
# The 3-patch series was consolidated into ONE patch rebased onto 7.2.9 --
# patches/linux/0003-drm-nouveau-guard-headless-3D-controllers-against-at.patch
# (clear DRIVER_ATOMIC when no atomic_commit + skip fbdev setup when
# num_crtc==0, both in nouveau_drm_probe() where no goto can skip them).
# Old 0001 applied but sat in dead code on the headless path (goto
# disp_create_err jumps over it); old 0002/0003 no longer apply (probe moved
# to :905, display_create grew a headless block). Upstream headless +
# -EAGAIN->deferred handling likely covers the oops, but boot-test on the
# 4060 decides. The .disabled originals stay in linux-dropped-nouveau/ as
# history; do NOT re-apply them (stale context).
#
# UPDATE 2026-10-13: bumped 7.2.9 -> 7.2.10. All three patches/linux/*.patch
# applied with no rebase -- nouveau_drm_probe() did not move in the point
# release, so 0003's context still matches verbatim. Nothing new was dropped.
#
# UPDATE 2026-10-16: bumped 7.2.10 -> 7.2.11. Checked before rebasing, because a
# point release that moves any of the four files below costs a manual rebase:
# 285 files changed, and NONE of them is virtgpu_display.c, virtgpu_plane.c,
# fallback_table.c or nouveau_drm.c. All three patches applied with no rebase.
# nouveau_drm_probe() has now not moved across two point releases -- check it
# first on the next bump, it is the one hunk with real context.
#
# UPDATE 2026-10-23: series bump 7.2.11 -> 7.3 (c03c1a14507dfaf8b856c2608f9ac216021fc222,
# released 2026-10-18; v7.3.1 does not exist yet, this is 7.3.0). 12496 files
# changed in the range, but all three patches still `git apply --check` clean
# against a v7.3 worktree -- virtio's churn (blend-mode property add+revert,
# freeze/reset fixes) and nouveau's 97-line drift both landed outside the hunk
# context, nouveau_drm_probe() included. fallback_table.c: zero drift. Patches
# are also all still relevant: 0001 is what makes the QEMU virtio-gpu panel
# scan out, 0002 keeps a missing firmware from stalling boot for 60s
# (rtl_nic/rtl8168h-2 is still absent per AGENTS), 0003 is the only thing
# keeping the NVIDIA GRUB entry from oopsing. Verified by apply-grep, not by
# boot.
#
# UPDATE 2026-10-30: 7.2.12 -> 7.2.13 (3c172eede0d6b889ead876f45cc843070209208f),
# released 2026-10-26. Still inside 7.2.x, which is the rule: 7.3 does NOT boot
# this Android (measured on hardware and in QEMU). After
# SetupMountNamespaces() unshares and re-enters the namespace, pid 1's own
# lookups of /sys/fs/selinux/access return ENOENT while its children still work,
# so every init property write is refused and libbinder spins on
# servicemanager.ready forever. That is exactly the fs/namespace rework the 7.3
# merge window brought in (copy_fs()/set_fs_root(), "VFS: Pid N stopped sharing
# filesystem state"); none of those commits are in 7.2.x.
#
# 7.2.12 -> 7.2.13 is a stable release. All four patches still `git am` clean
# onto it, verified in a scratch worktree against the tag itself:
#     0001 drm/virtio   OK    0002 firmware_loader OK
#     0003 drm/nouveau  OK    0004 selinux         OK
# None of the four patched files drifted. Re-check that before ever moving past
# 7.2.x again.
#
# UPDATE 2026-11-02: 7.2.13 -> 7.2.15 (497791a0a96b866d90add64041c47acdff49cae6),
# released 2026-11-01. 7.2 is still maintained -- 7.2.15 and 7.3.1 shipped the
# same day -- so this is a staying-current bump, not a migration. 7.3 stays off
# the table for the reason above, and it is not a bug waiting on a fix: 7.3.1's
# whole fs/ delta is fs/coredump.c, and fs/fs_struct.c is byte-identical from
# v7.3 through v7.4-rc1/mainline, so validate_fs_switch() still resets
# userspace_init_fs to nullfs in every tree there is.
#
# 7.2.13 -> 7.2.15 is 72 files. None of the nine files the six patches touch is
# among them (virtgpu_display.c, virtgpu_plane.c, fallback_table.c,
# nouveau_drm.c, ss/services.c, kernel/sys.c, kallsyms.c, resource.c, misc.c),
# so all six still apply as written.
# UPDATE 2026-11-13: 7.2.15 -> 7.3.4 (8310b43a724c54668eeaa6860234078a7886915a),
# released 2026-11-10. This IS the move past 7.2.x, so the pid-1 filesystem-
# namespace path was re-tested, not assumed -- and it passes, because the
# 2026-10-24 "7.3 does not boot this Android" finding was a property of the
# PORT'S APEX CONFIGURATION, not of 7.3.
#
# The mechanism, for the next person who wonders why the rule changed:
#   - 7.3 gives pid 1 its OWN fs_struct (rest_init() now uses kernel_clone()
#     without CLONE_FS; 7.2 used user_mode_thread(kernel_init, NULL,
#     CLONE_FS)), publishes it as the global userspace_init_fs, and when pid 1
#     unshares its fs state, validate_fs_switch() reverts that global to
#     nullfs. That is the "VFS: Pid 1 stopped sharing filesystem state" line.
#     fs/fs_struct.c is byte-identical from v7.3 to v7.3.4 and still the same
#     in v7.4-rc2, so upstream is not going to fix it for us.
#   - Android init reaches that code ONLY when it takes the two-mount-
#     namespace path: SetupMountNamespaces() calls unshare(CLONE_NEWNS),
#     which implies CLONE_FS. That path is taken when apexd cannot mount the
#     APEXes before /data, i.e. when NeedsTwoMountNamespaces() is true.
#   - This port's APEXes are UNCOMPRESSED (PRODUCT_COMPRESSED_APEX := false
#     in device.mk), so apexd.config.compressed_apex=false, apexd mounts them
#     before /data, CanMountApexBeforeData() is true, and init stays in ONE
#     mount namespace. The unshare never happens and the failure is not
#     reached. The switch to uncompressed APEXes landed on 2026-10-26
#     (commit b01b496) -- two days AFTER the 2026-10-24 measurement.
#   - Measured on v7.3.4 (QEMU, 2026-11-13): no "VFS: Pid 1 stopped sharing
#     filesystem state" line, 0 "SELinux permission check failed" (49 on the
#     7.3 attempt), Boot is finished (3878 ms), launcher resumed, KernelSU
#     live (version 32680, dispatcher installed at slot 134).
#
# So the rule is no longer "do not go past 7.2.x" but "keep init on ONE mount
# namespace": re-compressing the APEXes, or anything else that makes
# CanMountApexBeforeData() false, brings the 7.3 failure back on 7.3+.
#
# All six patches still `git am` clean onto v7.3.4, and each one is still
# needed there (checked against the v7.3.4 sources, not inferred):
#   0001 virtio     upstream still rejects ABGR8888/XBGR8888 and still
#                   advertises only DRM_FORMAT_HOST_XRGB8888
#   0002 firmware   upstream still defaults loading_timeout to 60
#   0003 nouveau    upstream still calls drm_client_setup() unconditionally and
#                   still sets DRIVER_ATOMIC before any device exists
#   0004 selinux    upstream still has no global-permissive bypass in
#                   security_compute_av_user()
#   0005 uname      unchanged upstream; still opt-in via aopc_fake_uname
#   0006 proc       upstream still ships /proc/kallsyms 0444, /proc/misc 0 and
#                   /proc/iomem 0
#
# UPDATE 2026-11-21: 7.3.4 -> 7.3.5 (988117cc1bb17338c586a4e21ade88b5397eac33),
# released 2026-11-18. A point release, and a big one: 466 files changed. Almost
# all of it is ALSA -- the SOF driver got the same window of fixes as the new
# sof-bin release (sound/soc/sof/intel/hda-codec.c drops the hdac_hda_priv
# allocation, hda-sdw-bpt.c gains six lines), and the cs35l56 and tas2770
# codecs moved too.
#
# The pid-1 filesystem-namespace path is untouched, so the rule that replaced
# "do not go past 7.2.x" still holds exactly as measured on 7.3.4:
# fs/fs_struct.c, fs/namespace.c and init/ are all byte-identical between the
# two tags. The failure the 7.3 merge window brought in is still unreachable
# here, because the APEXes stay uncompressed and init stays in ONE mount
# namespace.
#
# UPDATE 2026-12-02: 7.3.5 -> 7.3.7 (c75c928bb4af01748aa107d9fb254e7ac79c49a9),
# released 2026-11-23 (v7.3.6) and 2026-11-30 (v7.3.7). The pin had fallen two
# point releases behind, so this is 3663 commits and 3054 files at once.
#
# The pid-1 filesystem-namespace path is still untouched: fs/fs_struct.c,
# fs/namespace.c and init/ are byte-identical between the two tags, so the
# rule that replaced "do not go past 7.2.x" -- uncompressed APEXes, init on ONE
# mount namespace -- holds exactly as measured on v7.3.4.
#
# All nine patches still `git am` clean onto v7.3.7, verified in a scratch
# worktree against the tag itself (the tree reads v7.3.7-00009-g<sha>).
# Eleven of the thirteen files they touch did not change in the two point
# releases at all (virtgpu_display.c, virtgpu_plane.c, fallback_table.c,
# security/selinux/ss/services.c, kernel/sys.c, kernel/kallsyms.c,
# kernel/resource.c, drivers/char/misc.c, kernel/Makefile, kernel/aopc_trace.c,
# mt76/usb_trace.h); the two that did changed far from their hunks:
#   drivers/gpu/drm/nouveau/nouveau_drm.c -- the copy-engine "priv" flag in
#     nouveau_accel_ce_init() (line 337), while patch 0003's hunk is the
#     drm_client_setup() call in nouveau_drm_probe() (line 902)
#   fs/proc/task_mmu.c -- the vma_rcu_iter rework in get_next_vma(),
#     m_start() and query_vma_find_by_addr() (lines 191, 341, 583), while
#     patch 0008's hunks are show_map_vma() (line 529) and show_smap()
#     (line 1462)
# So no patch needed a rebase and none became obsolete.
#
# Each patch was also re-checked against the v7.3.7 sources rather than
# inferred from the clean apply: upstream still rejects ABGR8888/XBGR8888 and
# still advertises only DRM_FORMAT_HOST_XRGB8888 (0001), still defaults the
# firmware loading timeout to 60 (0002), still calls drm_client_setup()
# unconditionally and still sets DRIVER_ATOMIC before any device exists
# (0003), still has no global-permissive bypass in security_compute_av_user()
# (0004), is unchanged in newuname (0005), still ships /proc/kallsyms 0444
# with /proc/misc and /proc/iomem reachable (0006), and still has no opt-in
# file-syscall tracer (0007).
#
# The ninth patch (0009) is the port's own fix for an upstream defect that the
# point release made fatal: mt76 declares two tracepoint event classes named
# "dev_reg_evt" (mt76/trace.h and mt76/usb_trace.h), and resolve_btfids
# matches BTF id entries to BTF types BY NAME, so the second entry could
# never be matched. The warning was printed and ignored until v7.3.7, where
# the stable fix for resolve_btfids' exit status (201a454df948, in v7.3.7 as
# 2fea91a12497) made --fatal_warnings -- which CONFIG_WERROR turns on --
# actually fail the build. See the patch's own message for the measurement.
#
# UPDATE 2026-12-15: 7.3.7 -> 7.3.9 (d88db0afbbce4f1e9d73fcd16ec4ed872b6a5bc5),
# released 2026-12-14 (v7.3.8 on 2026-12-07, v7.3.9 on 2026-12-14).  The pin
# had fallen two point releases behind: 1154 files changed, 18267 insertions
# and 6742 deletions.
#
# THE PID-1 FILESYSTEM-NAMESPACE PATH CHANGED -- AND UPSTREAM FIXED THE
# FAILURE THE PORT CARRIES A RULE ABOUT.  Since v7.3, validate_fs_switch()
# reset userspace_init_fs to nullfs when PID 1 stopped sharing it, and that
# was the 2026-10-24 finding: on this port init takes the two-mount-
# namespace path only when CanMountApexBeforeData() is false, so the ports
# rule became "keep init on ONE mount namespace" -- the APEXes stay
# uncompressed, apexd mounts them before /data, and the unshare never
# happens, so the failure is never reached.
#
# v7.3.9 carries the fix upstream: ea9ae7e05cea, "fs: don~t reset
# userspace_init_fs when PID 1 stops sharing it".  validate_fs_switch() only
# logs now (pr_info, not pr_warn) and the paths are repaired instead of
# being reverted to nullfs; the upstream comment names this ports case
# outright ("Android~s init unshares to create a second mount namespace
# and setns()s right back").  So the failure is unreachable on 7.3.9 for a
# second, upstream reason.  The ports own rule is kept -- it is the ports
# configuration and it costs nothing -- but it is no longer the only thing
# between the port and the failure.  Three more commits came with it:
# 8ae3c68a61f9 (pivot_root() may move userspace_init_fs when nobody shares
# it), 56a66b82aab3 (an empty mount namespace does not undo a chroot) and
# ca22bb62f99c (bind mounts of ephemeral procfs files again).
#
# ALL SEVENTEEN PATCHES STILL APPLY, AND NONE NEEDED A REBASE.  Of the 34
# files they touch, exactly one changed upstream: fs/namei.c, and the change
# is path_connected()s multi-root test (line 822), while the path policys
# hunks are at lines 45, 2851, 4805, 4956 and 4976.  The rebase was clean
# -- no conflict and no hunk moved -- and every patch applies onto v7.3.9
# WITHOUT a 3-way merge (git apply --cached, no --3way), which the old
# exports did not.
#
# Each patch was re-checked against the v7.3.9 sources rather than inferred
# from the clean apply: upstream still advertises only
# DRM_FORMAT_HOST_XRGB8888 (0001), still defaults the firmware loading
# timeout to 60 (0002), still calls drm_client_setup() unconditionally and
# still sets DRIVER_ATOMIC before any device exists (0003), still has no
# permissive report in security_compute_av_user() (0004), still ships
# /proc/kallsyms 0444 with /proc/misc reachable (0006), still has the two
# mt76 tracepoint classes named dev_reg_evt (0009), and still dereferences a
# non-reference in acpi_ex_opcode_1A_0T_1R with no type check (0014).  The
# ports own features -- the path policy, the tracer, the status filter, the
# meminfo body and the release string -- do not exist upstream and cannot
# have become obsolete.
#
# THE TAG WAS FETCHED FROM A MIRROR, because git.kernel.org was unreachable
# from this host on 2026-12-15 (the connection is refused, not slow).  The
# tag object was fetched from github.com/gregkh/linux and checked against a
# second, independent tree -- kernel.googlesource.coms stable mirror --
# which names the same tag object a4f8e73382b6758ab356bb445ba5c7a509889f1b;
# kernel.org itself lists 7.3.9 as the current stable.  KERNEL_STABLE_REMOTE
# is an override, so a host that cannot reach git.kernel.org can point it
# at the mirror.
#
# UPDATE 2026-12-24: 7.3.9 -> 7.3.11 (5e357b17c0c27529e0b1b9f1cf9abac3050b4d6f),
# released 2026-12-23 (v7.3.10 came first, 2026-12-16).  The pin had fallen
# two point releases behind: 1493 commits, 1264 files changed, 18842
# insertions and 7385 deletions.
#
# ALL TWENTY PATCHES STILL APPLY, AND NONE NEEDED A REBASE.  Of the 38 files
# they touch, exactly three changed upstream, and every one of them changed
# far from the port's hunks:
#
#   fs/namei.c                     two hunks: a comment in __set_nameidata()
#                                  and the total_link_count reset in
#                                  path_init().  The path policy's hunks are
#                                  in filename_lookup(), do_open(),
#                                  do_tmpfile() and do_o_path().
#   net/unix/af_unix.c             the scm_stat helpers moved up and
#                                  unix_dgram_disconnected() was rewritten to
#                                  splice its queue.  The port's hook is in
#                                  unix_seq_show(), at the other end of the
#                                  file.
#   security/selinux/ss/services.c security_get_bool_index() was added, and
#                                  permission_names[] was initialised.  The
#                                  port's permissive report is in
#                                  security_compute_av_user().
#
# The proof that the port's own code is untouched is not the clean apply but
# the comparison: the OLD applied tree and the NEW applied tree differ by
# exactly the upstream delta and not one line more (fs/namei.c 11/0,
# af_unix.c 35/24, services.c 26/3 -- the same numbers as the upstream delta
# on its own).
#
# The pid-1 filesystem-namespace path is still fixed.  fs/fs_struct.c in
# v7.3.11 still carries the upstream fix -- validate_fs_switch() no longer
# reverts userspace_init_fs to nullfs, it only logs -- so the port's own rule
# (keep the APEXes uncompressed, keep init on ONE mount namespace) stays
# belt and braces, exactly as it was on 7.3.9.
#
# THE TAG WAS FETCHED FROM git.kernel.org (the stable remote), which was
# reachable on 2026-12-24 -- the connection that was refused on 2026-12-15
# answers again.  The tag object was checked against two independent trees,
# kernel.googlesource.com's stable mirror and github.com/gregkh/linux, and
# all three name c18e086e7ddea00423b48799b84433ec666a6344.  kernel.org's own
# releases.json lists 7.3.11 as the current stable, released 2026-12-23.
#
KERNEL_REV="5e357b17c0c27529e0b1b9f1cf9abac3050b4d6f"

# The tag name, because the SHA alone is not enough to fetch it. The v7.2.x
# tags live in the STABLE tree, not in torvalds': the mainline repository
# carries v7.2.12 and older but not v7.2.13, so `git fetch --tags origin`
# cannot reach it. The clone is made from torvalds (it has the history), and
# the stable remote is added for the tag.
KERNEL_TAG="v7.3.11"
KERNEL_STABLE_REMOTE="${KERNEL_STABLE_REMOTE:-https://git.kernel.org/pub/scm/linux/kernel/git/stable/linux.git}"


# The GitHub mirror over SSH. git.kernel.org is the canonical source and works
# equally well:
#     KERNEL_REMOTE=https://git.kernel.org/pub/scm/linux/kernel/git/torvalds/linux.git
#
# Do not assume either is the fast one. Measured on the machine this was
# developed on, both were throttled to well under 500 KB/s while the same link
# pulled 16 MB/s from elsewhere, and the GitHub clone dropped after 156 MB:
#     fetch-pack: unexpected disconnect while reading sideband packet
#     fatal: early EOF
# Measure before switching, and if both are slow, use REFERENCE.
KERNEL_REMOTE="${KERNEL_REMOTE:-git@github.com:torvalds/linux.git}"

# These jobs are network-bound, so this is not a core count. 32 is a reasonable
# ceiling; going as high as nproc on a many-core host oversubscribes the link
# and googlesource starts refusing connections.
JOBS="${JOBS:-32}"
PINNED="${PINNED:-1}"

# An existing checkout to borrow objects from. AOSP is ~200 GB and the kernel
# ~5.5 GB; on a slow or unreliable route those are days of transfer, and a
# dropped connection costs the whole clone. Pointing at a local copy reads from
# disk instead. Objects are copied, not linked, so the result stands alone and
# the reference can be deleted afterwards.
REFERENCE="${REFERENCE:-}"
if [[ -n "$REFERENCE" ]]; then
    REFERENCE="$(cd "$REFERENCE" 2>/dev/null && pwd)" \
        || { echo "REFERENCE path does not exist" >&2; exit 1; }
fi

if [[ -t 1 ]]; then R=$'\e[31m'; G=$'\e[32m'; Y=$'\e[33m'; B=$'\e[1m'; N=$'\e[0m'
else R=''; G=''; Y=''; B=''; N=''; fi
info() { printf '%s==>%s %s\n' "$B" "$N" "$*"; }
ok()   { printf '%s  ok%s %s\n' "$G" "$N" "$*"; }
warn() { printf '%swarn%s %s\n' "$Y" "$N" "$*" >&2; }
die()  { printf '%sfail%s %s\n' "$R" "$N" "$*" >&2; exit 1; }

# ------------------------------------------------------------ prereqs ----
check_prereqs() {
    command -v git  >/dev/null || die "git is not installed"
    command -v repo >/dev/null || die "repo is not installed.
     sudo apt install repo   (or see source.android.com/setup/build/downloading)"

    local avail_gb
    avail_gb=$(df -BG --output=avail "$X86_ROOT" 2>/dev/null | tail -1 | tr -dc '0-9')
    if [[ -n "$avail_gb" && "$avail_gb" -lt 400 ]]; then
        warn "only ${avail_gb} GB free on this filesystem."
        warn "AOSP source is ~200 GB and a build needs ~200 GB more on top."
    fi
}

# --------------------------------------------------------------- aosp ----
sync_aosp() {
    info "AOSP -> $AOSP_ROOT"
    mkdir -p "$AOSP_ROOT"
    cd "$AOSP_ROOT"

    # android_17/device/aopc/ is already present here: it is this project's
    # own code, committed to this repository, that happens to live at a path
    # inside the AOSP tree. repo leaves it alone because it is not one of the
    # manifest's projects, so initialising into a non-empty directory is fine.
    local ref_args=()
    if [[ -n "$REFERENCE" && -d "$REFERENCE/android_17/.repo" ]]; then
        info "borrowing objects from $REFERENCE/android_17"
        ref_args=(--reference "$REFERENCE/android_17" --dissociate)
    elif [[ -n "$REFERENCE" ]]; then
        warn "no .repo under $REFERENCE/android_17 -- fetching AOSP from the network"
    fi

    if [[ ! -e .repo/manifest.xml ]]; then
        info "repo init ($AOSP_BRANCH) -- fetches the manifest repo, ~59 MB"
        # Test manifest.xml, not the manifests/ directory: an interrupted init
        # leaves manifests.git behind without ever producing manifest.xml, and
        # a later sync then fails with "error parsing manifest ... No such file
        # or directory" that reads like a corrupt tree rather than a partial one.
        repo init -u "$AOSP_MANIFEST_URL" -b "$AOSP_BRANCH" "${ref_args[@]}"
    else
        ok "already initialised"
    fi

    if [[ "$PINNED" == "1" ]]; then
        [[ -f "$X86_ROOT/manifests/$PINNED_MANIFEST" ]] \
            || die "missing manifests/$PINNED_MANIFEST"
        # -m selects a manifest *within* the manifest repo, so ours has to be
        # copied in before it can be named. This leaves .repo/manifests with an
        # untracked file; that is expected and harmless.
        cp "$X86_ROOT/manifests/$PINNED_MANIFEST" .repo/manifests/
        info "pinning to $PINNED_MANIFEST"
        repo init -m "$PINNED_MANIFEST"
        ok "$(repo manifest 2>/dev/null | grep -c 'revision="[0-9a-f]\{40\}"') projects pinned to exact revisions"
    else
        warn "PINNED=0: following $AOSP_BRANCH as it moves."
        warn "This will NOT reproduce the tree this port was built against."
    fi

    info "repo sync -c -j$JOBS (hours on a first run)"
    repo sync -c -j"$JOBS"
    verify_checkouts
    ok "AOSP synced"
}

# repo sync fetches and then checks out, and an interruption between the two
# leaves projects with a populated .git and an empty working tree. Nothing
# reports this:
#
#   - `repo sync` prints "repo sync has finished successfully"
#   - `repo sync -l` also succeeds and changes nothing, because HEAD already
#     matches the manifest, so repo considers the project done
#   - the project directory exists, so any [ -d ] check passes
#
# The only symptom is `git status` listing every tracked file as deleted. It
# surfaces much later as a wall of Soong errors naming modules that live in
# whichever project was hit, e.g. with bionic missing:
#
#   error: ... "libz_defaults" depends on undefined module "bug_24465209_workaround"
#   error: ... "py3-interp-defaults" depends on undefined module "no_bti"
#
# which says nothing about a bad checkout. Detect and repair it here instead.
verify_checkouts() {
    cd "$AOSP_ROOT" || die "no AOSP tree at $AOSP_ROOT"
    info "verifying working trees"
    local total=0 repaired=0 blank=0 failed=0 p

    while read -r p; do
        [[ -e "$AOSP_ROOT/$p/.git" ]] || continue
        total=$((total + 1))
        # Anything other than .git means the checkout happened.
        [[ -n "$(ls -A "$AOSP_ROOT/$p" 2>/dev/null | grep -v '^\.git$' | head -1)" ]] && continue

        # Empty on disk. A project with no tracked files is legitimately empty
        # upstream -- AOSP carries a number of placeholder repos -- and must not
        # be reported as damaged.
        if [[ -z "$(git -C "$AOSP_ROOT/$p" ls-files 2>/dev/null | head -1)" ]]; then
            blank=$((blank + 1)); continue
        fi

        if git -C "$AOSP_ROOT/$p" reset --hard HEAD >/dev/null 2>&1; then
            repaired=$((repaired + 1))
        else
            warn "could not restore $p"; failed=$((failed + 1))
        fi
    done < <(repo list -p 2>/dev/null)

    if (( repaired )); then
        ok "restored $repaired project(s) that were fetched but never checked out"
    fi
    (( blank )) && info "$blank project(s) are empty upstream (no tracked files)"
    (( failed )) && die "$failed project(s) could not be restored; try 'repo sync -j$JOBS' again"
    ok "$total project(s) checked out"
}

# ------------------------------------------------------------- kernel ----
sync_kernel() {
    info "kernel -> $KERNEL_SRC"
    if [[ ! -d "$KERNEL_SRC/.git" ]]; then
        local ref_args=()
        if [[ -n "$REFERENCE" && -d "$REFERENCE/linux/.git" ]]; then
            info "borrowing objects from $REFERENCE/linux"
            ref_args=(--reference "$REFERENCE/linux" --dissociate)
        fi
        info "cloning $KERNEL_REMOTE"
        # A failed clone deletes its own partial output, so an interrupted
        # transfer costs everything downloaded so far -- which is why a slow or
        # flaky route makes REFERENCE worth using rather than retrying.
        git clone "${ref_args[@]}" "$KERNEL_REMOTE" "$KERNEL_SRC"
    else
        ok "already cloned"
    fi

    cd "$KERNEL_SRC"
    if [[ "$(git rev-parse HEAD)" == "$KERNEL_REV"* ]]; then
        ok "already at $KERNEL_REV"
    else
        if ! git cat-file -e "$KERNEL_REV^{commit}" 2>/dev/null; then
            # The v7.2.x tags are not in torvalds' tree. A clone made from
            # KERNEL_REMOTE does not have the stable remote, so add it rather
            # than fetching every tag from every remote and hoping.
            git remote get-url stable >/dev/null 2>&1 \
                || git remote add stable "$KERNEL_STABLE_REMOTE"
            info "fetching $KERNEL_TAG from the stable tree"
            git fetch stable "refs/tags/$KERNEL_TAG:refs/tags/$KERNEL_TAG" \
                || die "could not fetch $KERNEL_TAG from $KERNEL_STABLE_REMOTE"
        fi
        info "checking out $KERNEL_REV"
        git checkout --detach "$KERNEL_REV"
    fi
    ok "kernel at $(git describe --tags 2>/dev/null || git rev-parse --short HEAD)"
}

# ----------------------------------------------------------- graphics ----
# Two AOSP projects are vendored instead of pinned in the manifest:
# external/mesa3d and external/libdrm.
#
# Why: AOSP's external/libdrm is 2.4.124 and its newest snapshot (AOSP main,
# android16-release) is still 2.4.124 -- there is nothing to repin to. Mesa
# 26.2.7 sets a hard floor of 2.4.133 (meson.build's _drm_amdgpu_ver, driven
# by radeonsi), so the Mesa cross-build configure fails outright against
# 2.4.124:
#
#     ERROR: Dependency lookup for libdrm with method 'pkg-config' failed:
#            Invalid version, need 'libdrm' ['>=2.4.133'] found '2.4.124'.
#
# The floor is not arbitrary and not a version-string check: Mesa 26.2.7 uses
# the amdgpu user-queue structs (drm_amdgpu_userq_signal / userq_wait), which
# do not exist in 2.4.124's headers. Upstream libdrm has 2.4.134, so the
# trees move to upstream and the Android build glue comes back as a patch
# (patches/android/external/libdrm/0001-...).
#
# The pin is the tarball's sha256, exactly like the kernel's KernelSU
# tarball in build.sh and the APKs in tools/fetch-apps.sh. The manifest
# records AOSP's SHAs for the other 1082 projects; these two are recorded
# here because they are not AOSP projects any more.
#
# Both trees are git repositories because apply_patches() applies the port's
# patches to them with git am. The baseline commit is the pristine upstream
# tarball; the port's patches sit on top of it as ordinary commits.
#
# The Mesa archive URL names the TAG, and the tag name has a "mesa-" prefix:
# the mirror's tag is "mesa-26.3.3" and its archive is that tag's tree:
#     https://codeload.github.com/chaotic-cx/mesa-mirror/tar.gz/refs/tags/mesa-26.3.3
#
# THE MIRROR, AND WHY.  The canonical tree is gitlab.freedesktop.org/mesa/mesa,
# and its archive endpoint answers HTTP 429 to an unauthenticated client for
# minutes at a time ("throttle_unauthenticated_api, retry after 17m28s"), so
# the archive could not be fetched from the canonical tree at all on
# 2026-12-24.  The mirror chaotic-cx/mesa-mirror carries the same tags with
# the same tag objects -- mesa-26.3.3 is 42aaf06fe20d4e7aff36a2a90faad3e03916074d
# on both -- and its archive is byte-for-byte the same tree as the official
# release tarball (mesa-26.3.3.tar.xz, sha256
# 36d5dd6f96244ceb3ab27e93cd20da63c8c57800151d032955d4d7adc81df025, which
# upstream publishes in the release notes).  The pin is the digest of the
# mirror's archive; the content it carries was checked against the official
# release tarball and the two trees are identical, file for file.
#
# The archive's top directory is "mesa-mirror-mesa-26.3.3", and
# --strip-components=1 takes it off, exactly as it took the "mesa-mesa-26.3.1"
# off the old one.
#
# The tag names, from the mirror and from the canonical tree:
#     git ls-remote --tags https://github.com/chaotic-cx/mesa-mirror.git 'refs/tags/mesa-26.3.*'
#     git ls-remote --tags https://gitlab.freedesktop.org/mesa/mesa.git 'refs/tags/mesa-26.3.*'
sync_graphics() {
    local project name url sha archive topdir

    # project : path under android_17/ | name : cache dir + marker name
    # url     : tarball URL           | sha  : sha256 of the tarball
    # archive : tarball filename      | topdir: directory inside the tarball
    while IFS='|' read -r project name url sha archive topdir; do
        [[ -n "$project" ]] || continue
        local dest="$AOSP_ROOT/$project"
        local cache="$X86_ROOT/out/$name"
        local tarball="$cache/$archive"
        local marker="$dest/.aopc-vendored"

        if [[ -f "$marker" ]] && grep -qx "$sha" "$marker"; then
            ok "$project already vendored ($name)"
            continue
        fi

        info "vendoring $project -> $name"
        mkdir -p "$cache"
        if [[ ! -f "$tarball" ]]; then
            curl -fsSL -o "$tarball" "$url" \
                || die "$name download failed ($url)"
        fi
        echo "$sha  $tarball" | sha256sum -c - >/dev/null \
            || die "$name tarball sha256 mismatch (expected $sha)"

        # A stale checkout of the AOSP project may still be sitting here: repo
        # only manages what the manifest lists, and the manifest no longer
        # lists these two. It has to go -- a half-old tree with a new .git
        # on top is worse than no tree at all.
        rm -rf "$dest"
        mkdir -p "$dest"
        tar xf "$tarball" -C "$dest" --strip-components=1 \
            || die "$name extract failed"

        git -C "$dest" init -q .
        # The marker is local bookkeeping, not source, so it must not show up
        # as a change in the tree. tools/precheck-lint.py fails any patched
        # project that carries a change no patch accounts for, and an
        # untracked marker file is exactly that -- the tree would be reported
        # dirty even though every patch in the series applied cleanly.
        # .git/info/exclude is local git metadata: it is never committed and
        # never travels with the tree.
        printf '/.aopc-vendored\n' >> "$dest/.git/info/exclude"
        git -C "$dest" add -A
        git -C "$dest" -c user.email=port@localhost -c user.name=aopc \
            commit -qm "$name upstream baseline"
        printf '%s\n' "$sha" > "$marker"
        ok "$project vendored ($name)"
    done <<'VENDOR'
external/mesa3d|mesa3d|https://codeload.github.com/chaotic-cx/mesa-mirror/tar.gz/refs/tags/mesa-26.3.3|4bc4d2e62dcc55101469e918231286edade16c242a2ade1cb8e8c88f0fe9bdac|mesa-mirror-26.3.3.tar.gz|mesa-mirror-mesa-26.3.3
external/libdrm|libdrm|https://dri.freedesktop.org/libdrm/libdrm-2.4.134.tar.xz|ac5e74d157830eb8bee44c6a6bf3ad49774ef0dd2a72bdad74a8f20308b52a95|libdrm-2.4.134.tar.xz|libdrm-2.4.134
VENDOR
}

# ------------------------------------------------------------ patches ----
# The only change this port needs inside an AOSP project. Kept as a patch
# rather than a fork so that 1083 untouched projects stay untouched -- a fork
# would mean rebasing three files on every uprev. See patches/ for the why.
apply_patches() {
    info "out-of-tree patches"
    local applied=0 skipped=0 foreign=0

    # The vendored graphics trees have to exist before their patches can be
    # applied to them, and they are not repo projects any more.
    sync_graphics

    while IFS= read -r -d '' patch; do
        local rel="${patch#"$X86_ROOT"/patches/}"
        local project
        # The directory a patch sits in IS its destination, so nothing here has
        # to guess or maintain a lookup table:
        #
        #   patches/linux/*.patch                  -> the kernel clone
        #   patches/android/<project>/*.patch      -> android_17/<project>
        #   patches/libnb/*.patch                  -> android_17/device/aopc/aopc/libnb
        #
        # <project> is the repo manifest project path verbatim, e.g.
        # patches/android/external/minigbm/ applies to external/minigbm. The
        # kernel is separate because it is a plain clone rather than a manifest
        # project, so it does not live under android_17/.
        #
        # The shim is separate for a third reason: it is the port's OWN
        # repository, and it is FETCHED rather than tracked (the .gitignore
        # keeps it out of this repo so it cannot be recorded as an embedded
        # repository).  So it has to be there before it can be patched, and
        # the series under patches/libnb/ is what turns upstream's shim into
        # the port's -- the same model as every other tree here: upstream's
        # code plus the port's patches.  Without the series the tree builds a
        # bridge nobody patches, which is the silent failure this repo keeps
        # paying for.
        if [[ "$rel" == linux/* ]]; then
            project="$KERNEL_SRC"
        elif [[ "$rel" == libnb/* ]]; then
            project="$AOSP_ROOT/device/aopc/aopc/libnb"
            if [ ! -d "$project/.git" ]; then
                info "fetching the shim, which the port's patches go onto"
                "$X86_ROOT/tools/fetch-libnb.sh" --if-missing
            fi
        elif [[ "$rel" == android/*/* ]]; then
            local sub="${rel#android/}"
            project="$AOSP_ROOT/${sub%/*}"
        elif [[ "$rel" == grub/* ]]; then
            # The GRUB patch is not for a tree in this repository: it goes onto
            # the unpacked GRUB tarball, and tools/build-grub.sh applies it
            # there.  It used to DIE here, and because the series are applied
            # in sorted order that stopped everything after it -- the kernel's
            # own series and the shim's -- from being applied at all.  The
            # sort is what made it silent: the AOSP series landed, the run
            # died on the grub patch, and the tree looked patched.
            foreign=$((foreign + 1))
            continue
        else
            die "patch in an unexpected place: patches/$rel
     Expected patches/linux/<patch>, patches/libnb/<patch>,
     patches/grub/<patch> or patches/android/<project path>/<patch>, where
     <project path> is the repo manifest path (e.g. external/minigbm)."
        fi
        [[ -d "$project/.git" ]] || die "no such project for $rel: $project
     Run './build.sh sync aosp' first."

        # Is it already in the tree?
        #
        # Reverse-applying cleanly is the cheap test, but it is only reliable
        # for the LAST patch to touch a given hunk. Patches stack: 0004 rewrites
        # the same drv_backend_list lines 0003 added, so once both are in, 0003
        # no longer reverse-applies -- and it does not forward-apply either,
        # being already present. That combination used to fall through to the
        # die below and abort the whole run with "may be at a different
        # revision", which is both wrong and silent about every patch after it
        # that never got its turn. That is how 0003, 0004 and the audio mic-
        # address fix all went missing from a tree whose patches/ listed them.
        #
        # git am records a patch's Subject as the commit subject, so the git log
        # is the authoritative record of what has been applied. git mailinfo
        # parses that header exactly the way git am does -- unwrapping long
        # subjects and decoding any encoding -- rather than guessing at it.
        local subject
        subject=$(git mailinfo /dev/null /dev/null < "$patch" 2>/dev/null \
                  | sed -n 's/^Subject: //p')

        if git -C "$project" apply --check -R "$patch" 2>/dev/null; then
            skipped=$((skipped + 1)); continue
        fi
        # Read the log into a variable rather than piping it into grep -q.
        # grep -q exits at the first match, git log is then killed by SIGPIPE
        # (exit 141), and `set -o pipefail` makes the pipeline non-zero even
        # though the subject WAS found -- so the check would report "not
        # applied" for a patch that is. It needs a log bigger than the 64 KB
        # pipe buffer to bite, which this one is: 1909 commits, 126 KB of
        # subjects.
        local subjects
        subjects=$(git -C "$project" log --format=%s)
        if [[ -n "$subject" ]] && grep -Fxq -- "$subject" <<<"$subjects"; then
            skipped=$((skipped + 1)); continue
        fi
        git -C "$project" apply --check "$patch" 2>/dev/null \
            || die "$rel does not apply to $project, and its subject is not in
     that project's git log -- so it is neither already applied nor appliable.
     Either the project is at a different revision than this patch expects, or
     an earlier patch that it builds on is missing."

        info "applying $rel"
        git -C "$project" am "$patch" >/dev/null \
            || die "git am failed for $rel"
        applied=$((applied + 1))
    done < <(find "$X86_ROOT/patches" -name '*.patch' -print0 2>/dev/null | sort -z)

    ok "$applied applied, $skipped already present, $foreign for another tree"
}

# ------------------------------------------------------------ payloads ----
# The things the build needs that are NOT in this repository: the
# native-bridge shim, the Intel translator payload and (optionally) the
# Widevine tree.  They are fetched rather than tracked, so a clone has none
# of them until this runs -- and a clone that skips it cannot build.
#
# The shim comes first: the payload's fetch bridges the binfmt runner with
# libnb's own tool, so it cannot run without it.
sync_payloads() {
    info "the fetched parts of the build"
    "$X86_ROOT/tools/fetch-libnb.sh" --if-missing
    "$X86_ROOT/tools/fetch-houdini.sh"
    # Widevine is optional: device.mk inherits the CDM only when the tree is
    # there, so the port builds with it and without it.  The warning is not
    # silent -- the image is built without Widevine DRM and the log says so.
    "$X86_ROOT/tools/fetch-widevine.sh" \
        || warn "the Widevine tree could not be fetched -- the image will have no Widevine DRM"
}

# --------------------------------------------------------------- main ----
check_prereqs
case "${1:-all}" in
    all)        sync_aosp; sync_kernel; apply_patches; sync_payloads ;;
    aosp)       sync_aosp ;;
    kernel)     sync_kernel ;;
    patches)    apply_patches ;;
    payloads)   sync_payloads ;;
    verify)     verify_checkouts ;;
    *)          die "unknown target: $1  (all | aosp | kernel | patches | payloads | verify)" ;;
esac

echo
ok "sources ready"
echo "    next:  ./build.sh all     (kernel + android)"
