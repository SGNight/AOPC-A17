#!/usr/bin/env bash
#
# Build the kernel and AOSP for the bare-metal x86_64 Android port.
# See docs/ for what this is building and why.
#
# Usage:
#   ./build.sh sync              fetch AOSP + kernel at the pinned revisions
#   ./build.sh mesa              cross-build Mesa (GL driver) for the guest
#   ./build.sh deps              check host prerequisites
#   ./build.sh kernel            configure + build bzImage
#   ./build.sh kernel-config     configure only (no compile)
#   ./build.sh android           build the AOSP target
#   ./build.sh all               kernel then android
#   ./build.sh image             assemble a bootable GPT disk image (.img + .zst)
#   ./build.sh folder [ARGS]     assemble the folder-backed /AOPC tree (see --help)
#   ./build.sh run               boot that image in QEMU/KVM as a generic PC
#   ./build.sh test              boot it and report whether it came up cleanly
#   ./build.sh usb [/dev/sdX]    write to a USB stick, keeping userdata (--wipe-data for a full write)
#   ./build.sh logs [/dev/sdX]   pull kernel log + logcat back off that disk
#   ./build.sh clean             remove build artefacts
#
# The kernel, android and image targets run the lint and the XML checks
# first (tools/precheck.sh --all) and stop on a FAIL, so a build never
# spends 30 minutes to be told that an XML comment contains '--'. Use
# ./tools/precheck.sh on its own to see the same report without building.
#
# Environment overrides:
#   JOBS=<n>                     base parallelism; clamped per target below
#                                 (kernel <= 16, soong <= 16). This host has
#                                 24 cores, 31 GB RAM and 63 GB swap; do not
#                                 pass -j$(nproc): a bare `./build.sh android`
#                                 once drove SISO into a "memory stall 522ms/s"
#                                 lockup (logs/android-build.log, 2026-10-12),
#                                 and soong_build OOMs (killed at exit 137)
#                                 around 28 GB RSS. The owner chose -j16 for
#                                 both targets on 2026-12-31.
#   KERNEL_JOBS=<n>              override kernel `make -j` (default min(JOBS,16))
#   SOONG_JOBS=<n>               override android `m -j`     (default min(JOBS,16))
#   GOMEMLIMIT=<n>               the Go runtime's soft heap limit for the
#                                 build's Go processes (soong_build's graph
#                                 pass and siso). DEFAULT: off, since
#                                 2026-12-17 -- the owner measured the
#                                 uncapped builder on this host and chose it
#                                 over the cap: 71 GB of swap absorbs the heap
#                                 better here than the Go GC does. Any value
#                                 turns the limit back on for one build.
#                                 Why it was on before: the Android.bp graph
#                                 is big enough that the builder's heap
#                                 reached ~25 GB resident and pushed ~36 GB
#                                 through the swap (2026-12-12), and the
#                                 build crawled for 13 minutes while the
#                                 kernel swapped. The limit only reaches the
#                                 builder because patches/android/build/soong/
#                                 0002 passes it through the bootstrap's
#                                 emptied environment; without that patch the
#                                 value is dropped and nothing changes.
#                                 Measured on this host with one variable
#                                 changed: the bootstrap took 8m57s WITH the
#                                 limit and 13m20s without it, and the swap
#                                 traffic went from ~36 GB to 4.5 GB -- the
#                                 stall was the builder waiting for the
#                                 kernel to give pages back. The uncapped run
#                                 of 2026-12-17 reproduced that shape: ~25 GB
#                                 resident, swap churning 18->33 GB in four
#                                 minutes, then siso at ~20 GB in the compile
#                                 phase. With the cap off the exposure is the
#                                 kernel OOM killer (exit 137), which the
#                                 history in this file records around 28 GB
#                                 RSS.
#   ANDROID_TARGET=<lunch combo> default: aopc-trunk_staging-userdebug
#   USE_LLVM=0                   build the kernel with GCC instead of clang
#   KSU=0                        build the kernel WITHOUT KernelSU.
#                                 A/B switch: the shipped default is KSU=1
#                                 (a root-enabled build). With KSU=0 the
#                                 drivers/kernelsu tree is not fetched or
#                                 wired, CONFIG_KSU is dropped from the
#                                 fragment, and the kernel has no KSU
#                                 syscall hooks at all -- so the
#                                 sched_yield path is the stock x86_64 one.
#                                 Device-side checks report "driver
#                                 MISSING", which is expected, not a fault.
#   DEBUG=1                      build a debug-friendly kernel: KASLR off
#                                 (stable addresses across reboots), DWARF 5
#                                 debug info (gdb resolves kernel stacks
#                                 to source lines), all symbols in
#                                 /proc/kallsyms. SELinux stays
#                                 Permissive -- that is already the port's
#                                 own decision, not an override. Strict
#                                 RWX cannot be turned off: x86_64 makes it
#                                 non-optional, so it is not in the
#                                 profile.
#
set -euo pipefail

X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
KERNEL_SRC="$X86_ROOT/linux"
AOSP_ROOT="$X86_ROOT/android_17"
FRAGMENT="$X86_ROOT/config/aopc.fragment"
LOG_DIR="$X86_ROOT/logs"
# libnb: the native-bridge shim. Its source, patch table, checker and
# binfmt-runner patcher live in the device tree, so the build reads them from
# there and not from a copy under tools/.
LIBNB_DIR="$AOSP_ROOT/device/aopc/aopc/libnb"

# The Android 17 fragment (kernel/configs/d/android-6.18) is an EMPTY
# placeholder. b/android-6.12 is the newest populated one. See docs/03-kernel.md.
ANDROID_BASE_CONFIG="$AOSP_ROOT/kernel/configs/b/android-6.12/android-base.config"

# The bare-metal target. This defaulted to aosp_cf_x86_64_phone while
# device/aopc/aopc was still being written, and stayed wrong long after
# the device existed -- which is easy to miss, because a Cuttlefish build
# succeeds and writes to a different product directory, so nothing fails and
# nothing in out/target/product/aopc changes. Check the TARGET_PRODUCT
# line the build prints if a fix does not seem to take effect.
ANDROID_TARGET="${ANDROID_TARGET:-aopc-trunk_staging-userdebug}"

JOBS="${JOBS:-$(nproc)}"
# Per-target ceilings, overridable. soong_build is the one that dies: 31 GB of
# RAM, ~28 GB RSS, exit 137 at -j8 (see the help text above); the owner chose
# -j16 with swap on 2026-12-31.
KERNEL_JOBS="${KERNEL_JOBS:-$(( JOBS < 16 ? JOBS : 16 ))}"
SOONG_JOBS="${SOONG_JOBS:-$(( JOBS < 16 ? JOBS : 16 ))}"
# The Go runtime's soft heap limit, OFF by default since 2026-12-17: the
# owner measured the uncapped builder on this host (soong_build at ~25 GB
# resident in the blueprint pass, siso at ~20 GB in the compile phase) and
# chose it over the cap -- this host's 71 GB of swap absorbs the heap
# better than the Go GC does. A value that is already set is used as it is,
# so `GOMEMLIMIT=16GiB ./build.sh android` caps the Go processes for one
# build. The limit REACHES the builder and siso through the patch in
# patches/android/build/soong/0002 -- the bootstrap runs it under `env -i`,
# so without that patch the value is dropped on the floor and nothing here
# changes anything.
GOMEMLIMIT="${GOMEMLIMIT:-off}"
export GOMEMLIMIT
USE_LLVM="${USE_LLVM:-1}"
# KSU=0 builds a kernel with no KernelSU at all (no fetch, no tree, no
# CONFIG_KSU, no syscall hooks). The shipped default is 1. See the env
# overrides block at the top of this file.
KSU="${KSU:-1}"
# DEBUG=1 builds a debug-friendly kernel: KASLR off, writable kernel text,
# DWARF 5 debug info. See kernel_debug_profile() for the full list and the
# reasoning. The shipped default is 0.
DEBUG="${DEBUG:-0}"

mkdir -p "$LOG_DIR"

# Both the kernel and AOSP build systems shell out to grep and parse its
# output. Some environments install a shell function or alias over it (an
# editor/agent wrapper, `grep --color=auto`, a ugrep shim); AOSP's
# product_config.mk then fails with a misleading "Cannot locate config
# makefile for product ...". Force the real binaries.
unset -f grep egrep fgrep 2>/dev/null || true
unalias grep egrep fgrep 2>/dev/null || true

# ---------------------------------------------------------------- output ----
if [[ -t 1 ]]; then
    R=$'\e[31m'; G=$'\e[32m'; Y=$'\e[33m'; B=$'\e[1m'; N=$'\e[0m'
else
    R=''; G=''; Y=''; B=''; N=''
fi
info()  { printf '%s==>%s %s\n' "$B" "$N" "$*"; }
ok()    { printf '%s  ok%s %s\n' "$G" "$N" "$*"; }
warn()  { printf '%swarn%s %s\n' "$Y" "$N" "$*" >&2; }
die()   { printf '%s fail%s %s\n' "$R" "$N" "$*" >&2; exit 1; }

# ------------------------------------------------------------ toolchain ----
# Android requires CC_IS_CLANG / AS_IS_LLVM / LD_IS_LLD, so the kernel must be
# built with LLVM, not GCC. Use AOSP's prebuilt for ABI consistency.
setup_llvm() {
    [[ "$USE_LLVM" == "1" ]] || { warn "USE_LLVM=0 -- building with GCC, will not satisfy Android config requirements"; return; }
    local dir
    dir=$(ls -d "$AOSP_ROOT"/prebuilts/clang/host/linux-x86/clang-r* 2>/dev/null | sort -V | tail -1)
    [[ -n "$dir" && -x "$dir/bin/clang" ]] || die "no AOSP clang prebuilt under $AOSP_ROOT/prebuilts/clang"
    export PATH="$dir/bin:$PATH"
    LLVM_ARGS=(LLVM=1)
    ok "clang: $("$dir/bin/clang" --version | head -1 | sed 's/ (http.*//')"
}

# ----------------------------------------------------------------- deps ----
cmd_deps() {
    local missing=() b
    info "checking host prerequisites"

    for b in bison flex bc make python3 openssl rsync; do
        if command -v "$b" >/dev/null 2>&1; then
            ok "$b"
        else
            printf '%s  --%s %s\n' "$R" "$N" "$b"
            missing+=("$b")
        fi
    done

    # libelf headers: needed for objtool, no binary to probe for
    if echo '#include <libelf.h>' | gcc -E - >/dev/null 2>&1; then
        ok "libelf-dev"
    else
        printf '%s  --%s %s\n' "$R" "$N" "libelf-dev"
        missing+=("libelf-dev")
    fi

    [[ -d "$KERNEL_SRC" ]]  || die "kernel tree missing: $KERNEL_SRC"
    [[ -d "$AOSP_ROOT" ]]   || die "AOSP tree missing: $AOSP_ROOT"
    [[ -s "$ANDROID_BASE_CONFIG" ]] \
        || die "Android base config missing or empty: $ANDROID_BASE_CONFIG"
    ok "kernel tree     $(cd "$KERNEL_SRC" && make kernelversion 2>/dev/null || echo '?')"
    ok "aosp tree       $AOSP_ROOT"
    ok "base config     $(wc -l < "$ANDROID_BASE_CONFIG") lines"
    ok "jobs            $JOBS (kernel $KERNEL_JOBS, soong $SOONG_JOBS)"
    ok "go heap limit   ${GOMEMLIMIT:-none}"

    if (( ${#missing[@]} )); then
        # Map binary names to Debian package names
        local pkgs=() m
        for m in "${missing[@]}"; do
            case "$m" in
                bison)      pkgs+=(bison) ;;
                flex)       pkgs+=(flex) ;;
                libelf-dev) pkgs+=(libelf-dev) ;;
                *)          pkgs+=("$m") ;;
            esac
        done
        echo
        warn "missing packages -- install them with:"
        printf '\n    sudo apt-get install -y %s\n\n' "${pkgs[*]}"
        return 1
    fi
    echo; ok "all prerequisites present"
}

# ------------------------------------------------------------- preflight ---
# The lint and the XML checks run before every build.
#
# Why this is a gate and not advice: an XML comment containing '--', a layout
# that references a resource nobody declares, a manifest that names a class
# that does not exist -- each of those is an instant failure that aapt2
# reports only after a multi-minute compile. The '--' one cost a full build
# cycle on 2026-10-31, when a widget layout was rejected as "not well-formed
# (invalid token)" with the error pointing at a column in the middle of an
# otherwise fine file.
#
# --all, not the default "changed vs HEAD": a build compiles the tree as it
# stands, not the diff, so the gate has to cover the committed files too.
preflight() {
    info "preflight: lint and XML checks"
    "$X86_ROOT/tools/precheck.sh" --all \
        || die "preflight failed -- the FAIL lines above are in the sources this
    build is about to compile. Fix them first: a build of broken sources
    spends the same 3-4 hours and then ships nothing."
}

# --------------------------------------------------------------- kernel ----
# KernelSU driver: fetched pinned, wired in, built into vmlinux.
#
# Why fetch-at-build instead of a patch file: the KSU tree is ~1000 files and
# cannot live in patches/linux/; the pin (tag + tarball sha256 below) makes it
# reproducible, same as the manifest SHAs for AOSP. The kernel source itself
# is untouched: KSU attaches via LSM hooks, tracepoints and kprobes, plus the
# runtime x86 syscall-dispatcher patch (CONFIG_KSU_X86_PATCH_SYSCALL_DISPATCHER,
# KSU >= 3.3.0) for mainline's hardened syscall path.
#
# Built-in, NOT a module: KSU references tasklist_lock, init_mm and
# selinux_blob_sizes, which mainline never exports to modules, so CONFIG_KSU=m
# fails to link. See the full rationale in config/aopc.fragment:971-980.
# Nothing ships a .ko and nothing insmods it.
#
# The manager and driver are kept on the same version: crowning is decided by
# signature and install path (throne_tracker.c / is_manager()), not by a
# version match -- the driver only ever *reports* its version. The only gate is
# manager-side and it is a floor, not equality (Natives.kt
# MINIMAL_SUPPORTED_KERNEL = 32513), so a stale driver only degrades to "too
# low". Keeping the two pins equal anyway means the version the manager shows
# is the version that shipped: KSU_GIT_VERSION below (cmd_kernel) is the
# manager's versionCode, and vendor/x86/kernelsu tracks the same tag.
kernel_ksu() {
    if [[ "$KSU" == "0" ]]; then
        # A/B build: no KernelSU. The tree is not fetched and not wired, so
        # drivers/kernelsu does not exist and CONFIG_KSU stays unset --
        # vmlinux gets no KSU syscall hooks, no LSM hooks, no manager.
        # The device's aopc-ksu-check then reports "driver MISSING", which
        # is the expected outcome of this switch, not a fault.
        #
        # The kernel tree PERSISTS between builds, so the wiring a previous
        # KSU=1 run added is still there. Left in place it would source a
        # Kconfig that no longer exists and break the build, so take both
        # lines back out.
        sed -i '/^source "drivers\/kernelsu\/Kconfig"$/d' "$KERNEL_SRC/drivers/Kconfig"
        sed -i '/^obj-\$(CONFIG_KSU) += kernelsu\/$/d' "$KERNEL_SRC/drivers/Makefile"
        rm -rf "$KERNEL_SRC/drivers/kernelsu"
        ok "KernelSU disabled (KSU=0) -- no driver, no CONFIG_KSU"
        return 0
    fi
    local tag="v3.3.2"
    local sha="a4e14f76f04569cc18cb32b8b6b75c3c4613d2964b75ddf19eafa4edeb47e4b3"
    local url="https://github.com/tiann/KernelSU/archive/refs/tags/${tag}.tar.gz"
    local cache="$X86_ROOT/out/ksu"
    local tree="$cache/KernelSU-${tag#v}/kernel"
    mkdir -p "$cache"
    if [[ ! -d "$tree" ]]; then
        info "fetching KernelSU $tag"
        curl -sL -o "$cache/ksu.tar.gz" "$url" \
            || die "KernelSU download failed ($url)"
        echo "$sha  $cache/ksu.tar.gz" | sha256sum -c - >/dev/null \
            || die "KernelSU tarball sha256 mismatch (expected $sha)"
        tar xzf "$cache/ksu.tar.gz" -C "$cache" \
            || die "KernelSU extract failed"
    fi
    [[ -d "$tree" ]] || die "KernelSU tree missing after fetch: $tree"
    # In-tree copy (fresh each run, so stale files can never linger) plus the
    # two one-line Kconfig/Makefile wires, both guarded for re-runs. This
    # mirrors setup.sh without its git dependency.
    rm -rf "$KERNEL_SRC/drivers/kernelsu"
    cp -r "$tree" "$KERNEL_SRC/drivers/kernelsu"
    # Upstream ships kernel/include/uapi as a symlink to the repo-root uapi/
    # (shared with userspace); a copied tree leaves it dangling, and the build
    # then dies on 'uapi/app_profile.h file not found'. Resolve it to a real
    # copy. This is the only symlink in kernel/.
    rm -f "$KERNEL_SRC/drivers/kernelsu/include/uapi"
    cp -r "$cache/KernelSU-${tag#v}/uapi" "$KERNEL_SRC/drivers/kernelsu/include/uapi"
    grep -q 'drivers/kernelsu/Kconfig' "$KERNEL_SRC/drivers/Kconfig" \
        || echo 'source "drivers/kernelsu/Kconfig"' >>"$KERNEL_SRC/drivers/Kconfig"
    grep -q 'CONFIG_KSU' "$KERNEL_SRC/drivers/Makefile" \
        || echo 'obj-$(CONFIG_KSU) += kernelsu/' >>"$KERNEL_SRC/drivers/Makefile"
    ok "KernelSU $tag wired (drivers/kernelsu)"
}
# The debug profile: a kernel built for instrumenting this port, not for
# defending it.
#
# What each symbol buys, and why it is a reasonable trade on THIS port:
#
#   CONFIG_RANDOMIZE_BASE=n        KASLR off. Without it the kernel's load
#                                  address moves every boot, so every
#                                  address you capture is stale by the next
#                                  reboot and nothing can be correlated
#                                  across runs. This port already runs
#                                  SELinux permissive and adb as root, so
#                                  KASLR buys nothing here.
#   CONFIG_RANDOMIZE_MEMORY=n      same argument for the section layout.
#   CONFIG_STRICT_KERNEL_RWX=n     kernel text writable. This is the one
#                                  that matters for live debugging: with it
#                                  on, a patch to kernel text (a
#                                  breakpoint, a counter, a patched
#                                  syscall path) is rejected, and the
#                                  write-only-text rule is enforced on a
#                                  kernel we are actively instrumenting.
#   CONFIG_STRICT_MODULE_RWX=n     same for module text.
#   CONFIG_DEBUG_INFO_DWARF5=y     DWARF 5 debug info, so gdb can resolve
#                                  kernel stacks to source lines. Costs
#                                  image size and build time; worth it
#                                  when the whole point is a debugger.
#   CONFIG_DEBUG_KERNEL=y          already on in the base config.
#
# What is deliberately NOT touched:
#
#   SELinux stays Permissive on the kernel cmdline -- that is already the
#   port's decision, not a debug override.
#   perf_event_paranoid stays -1 (set by init-perfetto.rc), so simpleperf
#   can sample.
#   /proc/sys/kernel/kptr_restrict is NOT a build-time symbol: it is a
#   runtime sysctl, and the kernel parses sysctl.* straight off the
#   command line (fs/proc/proc_sysctl.c:process_sysctl_arg). It is set in
#   the cmdline in tools/mkdisk.sh instead, because that is where the
#   cmdline lives. With kptr_restrict=2 (the default here) /proc/kallsyms
#   shows every address as zero, which is why simpleperf profiles on this
#   port resolve kernel frames as "[kernel.kallsyms]".
kernel_debug_profile() {
    cat <<'EOF'
# --- DEBUG=1 profile (generated by build.sh) ---------------------------------
# KASLR off: stable kernel addresses across reboots.
# CONFIG_RANDOMIZE_BASE is not set
# CONFIG_RANDOMIZE_MEMORY is not set
# DWARF 5, so gdb resolves kernel stacks to source lines.
# CONFIG_DEBUG_INFO_NONE is not set
CONFIG_DEBUG_INFO_DWARF5=y
# All symbols (not just text) in /proc/kallsyms.
CONFIG_KALLSYMS_ALL=y
#
# NOT here, on purpose:
#   CONFIG_STRICT_KERNEL_RWX / CONFIG_STRICT_MODULE_RWX -- x86_64 makes
#   strict RWX non-optional (arch/Kconfig: ARCH_OPTIONAL_KERNEL_RWX is
#   def_bool n and x86 only selects ARCH_HAS_STRICT_*). A symbol whose
#   prompt does not exist is not user-visible, so scripts/kconfig ignores
#   any "not set" line for it and applies the default (y). Asking for it
#   in a fragment is silently a no-op; there is no config knob for it.
#   Live-patching kernel text therefore needs a source patch, not a
#   config line.
EOF
}

# The kernel links these blobs in through CONFIG_EXTRA_FIRMWARE, whose
# directory is the repo-root firmware/ (see config/aopc.fragment). The SOF
# blobs are tracked in the DEVICE tree (the Android build installs them into
# /vendor/firmware/intel/sof), because that is where the image needs them --
# but the kernel build needs the same bytes under firmware/, and nothing
# staged them there: the copy that made the 2026-10-24 build work was
# untracked and has since been pruned, so the build died with
#   "No rule to make target '.../firmware/sof/sof-tgl.ri'".
# Stage them here, from the tracked source, and fail loudly if the source
# is missing rather than letting the kernel build fail 20 minutes later.
#
# The PATH is the whole point, and the last version got it wrong.
#
#   The name in CONFIG_EXTRA_FIRMWARE is the path the kernel looks the blob
#   up under -- EXTRA_FIRMWARE_DIR plus the name -- and the SOF driver asks
#   for "intel/sof/sof-rpl.ri" (sound/soc/sof/intel/pci-tgl.c builds that
#   path out of rpl_desc). So the staged copy has to sit at exactly that
#   path. Staging it as sof/sof-rpl.ri linked a blob in that no lookup could
#   ever reach: the driver asked for intel/sof/sof-rpl.ri, found nothing,
#   and the port registered no sound card at all.
#
# The device tree keeps the same blobs one "intel/" shallower (sof/,
# sof-tplg/, sof-ipc4/<platform>/), so the source path is the requested name
# with that prefix removed.
#
# The list of blobs is read out of the fragment rather than written out
# again here. A second list is a second thing to forget, and forgetting it
# is precisely how the last build shipped a blob the driver could not find.
kernel_firmware_stage() {
    local src="$AOSP_ROOT/device/aopc/aopc/firmware"
    local dst="$X86_ROOT/firmware"
    local names name rel count

    names=$(sed -n 's/^CONFIG_EXTRA_FIRMWARE="\(.*\)"$/\1/p' "$FRAGMENT" \
        | tr ' ' '\n' | grep '^intel/sof' || true)
    [[ -n "$names" ]] || die "no SOF firmware listed in $FRAGMENT (CONFIG_EXTRA_FIRMWARE)"

    count=0
    for name in $names; do
        rel="${name#intel/}"
        [[ -f "$src/$rel" ]] || die "missing SOF firmware: $src/$rel (the kernel links it in as $name via CONFIG_EXTRA_FIRMWARE)"
        mkdir -p "$dst/$(dirname "$name")"
        cp -Lf "$src/$rel" "$dst/$name"
        count=$((count + 1))
    done
    ok "staged $count SOF firmware blobs into $dst"
}

kernel_configure() {
    kernel_ksu
    kernel_firmware_stage
    cd "$KERNEL_SRC"
    setup_llvm

    [[ -f "$FRAGMENT" ]] || die "config fragment missing: $FRAGMENT"

    # No AOSP kernel prebuilt carries an embedded config (extract-ikconfig
    # finds nothing in any of them), so start from the in-tree defconfig.
    info "base config: x86_64_defconfig"
    make "${LLVM_ARGS[@]:-}" x86_64_defconfig >/dev/null

    # CONFIG_EXTRA_FIRMWARE_DIR has to be an absolute path -- the kernel build
    # resolves it itself and there is no variable expansion in Kconfig -- but
    # hardcoding one in a checked-in fragment breaks for everyone whose clone
    # does not live where the author's did. Expand @X86_ROOT@ into a scratch
    # copy instead, and feed merge_config that.
    local fragment="$FRAGMENT"
    if grep -q '@X86_ROOT@' "$FRAGMENT"; then
        fragment="$LOG_DIR/aopc.fragment.expanded"
        sed "s|@X86_ROOT@|$X86_ROOT|g" "$FRAGMENT" >"$fragment"
    fi

    # KSU=0: the fragment asks for CONFIG_KSU, but the Kconfig that defines it
    # is not wired into the tree any more, so olddefconfig would silently drop
    # it and merge_config would warn about a symbol that cannot exist. Strip
    # the request instead, so the config says what it means.
    if [[ "$KSU" == "0" ]]; then
        local stripped="$LOG_DIR/aopc.fragment.noksu"
        grep -v -E '^(CONFIG_KSU|CONFIG_KSU_X86_PATCH_SYSCALL_DISPATCHER)=' "$fragment" \
            >"$stripped" || die "could not strip CONFIG_KSU from the fragment"
        fragment="$stripped"
    fi

    # DEBUG=1: a debug-friendly kernel. See kernel_debug_profile() for what
    # each symbol buys and why it is safe to turn off on this port.
    local extra=""
    if [[ "$DEBUG" == "1" ]]; then
        extra="$LOG_DIR/aopc.debug.fragment"
        kernel_debug_profile >"$extra"
    fi

    info "merging android-base.config (b/android-6.12) + aopc.fragment"
    if [[ -n "$extra" ]]; then
        info "merging the debug profile (DEBUG=1)"
        ./scripts/kconfig/merge_config.sh -m -O . \
            .config "$ANDROID_BASE_CONFIG" "$fragment" "$extra" >"$LOG_DIR/merge_config.log" 2>&1 \
            || { cat "$LOG_DIR/merge_config.log"; die "merge_config failed"; }
    else
        ./scripts/kconfig/merge_config.sh -m -O . \
            .config "$ANDROID_BASE_CONFIG" "$fragment" >"$LOG_DIR/merge_config.log" 2>&1 \
            || { cat "$LOG_DIR/merge_config.log"; die "merge_config failed"; }
    fi

    make "${LLVM_ARGS[@]:-}" olddefconfig >/dev/null
    ok "config resolved"

    kernel_audit
}

# Verify nothing was silently dropped. olddefconfig discards unknown symbols
# without warning -- this is how a 6.12 fragment on a 7.2 tree quietly loses
# requirements. See docs/03-kernel.md section 7.
kernel_audit() {
    cd "$KERNEL_SRC"
    local dropped=0 wrong=0 sym

    # Known deviation: android-base.config asks for CONFIG_FW_CACHE to be
    # off and olddefconfig puts it back on. FW_CACHE's Kconfig is
    # "default y if PM_SLEEP", and a symbol whose default is conditional
    # keeps the default through the merge_config -m + olddefconfig flow
    # (measured: a hand-written "# CONFIG_FW_CACHE is not set" in .config
    # is rewritten to =y by olddefconfig). Firmware caching during
    # suspend has no effect on this port -- there is no suspend path in
    # the image -- so the deviation is recorded, not fought over.
    local known_deviation="CONFIG_FW_CACHE"

    info "auditing config against requirements"
    while IFS= read -r line; do
        case "$line" in
            CONFIG_*=*)
                sym=${line%%=*}
                if ! grep -q "^$sym=" .config; then
                    echo "  DROPPED: $line"; dropped=$((dropped+1))
                fi ;;
            "# CONFIG_"*)
                sym=$(awk '{print $2}' <<<"$line")
                if [[ "$sym" == "$known_deviation" ]]; then
                    echo "  KNOWN DEVIATION: $sym (olddefconfig restores the conditional default)"
                elif grep -q "^$sym=" .config; then
                    echo "  SHOULD BE OFF: $sym"; wrong=$((wrong+1))
                fi ;;
        esac
    done < "$ANDROID_BASE_CONFIG"

    # Expected on mainline: the ACK-only symbols. See docs/03-kernel.md 3.1.
    cat <<'EOF'

  Expected DROPPED on mainline 7.2 (9 symbols):
    ACK-only, none block boot:
      ASHMEM, CPU_FREQ_TIMES, DM_DEFAULT_KEY, UID_SYS_STATS,
      NETFILTER_XT_MATCH_QUOTA2, NETFILTER_XT_MATCH_QUOTA2_LOG
    Removed upstream since 6.12:
      SCHED_DEBUG, NF_CT_PROTO_DCCP, NF_CT_PROTO_UDPLITE
  Anything else above is a real regression -- either a symbol renamed
  between 6.12 and 7.2, or a parent gate left unset so olddefconfig
  dropped it on unmet dependencies (see NETFILTER_ADVANCED in the
  fragment for a worked example).
EOF
    echo
    ok "audit complete: $dropped dropped, $wrong wrongly enabled"

    # Sanity-check the options this port actually depends on
    local critical=(
        CONFIG_ANDROID_BINDER_IPC CONFIG_ANDROID_BINDERFS CONFIG_EROFS_FS
        CONFIG_EFI_PARTITION CONFIG_DRM_I915 CONFIG_DRM_XE CONFIG_DRM_AMDGPU
        CONFIG_DRM_AMD_DC CONFIG_I2C_HID_ACPI CONFIG_SND_HDA_INTEL
        CONFIG_DMABUF_HEAPS_SYSTEM CONFIG_PSI
    )
    # CONFIG_KSU is tristate and `make modules` output is tail-ed away:
    # a flip to =m would only fail at modpost, hours later. With KSU=0
    # the driver is deliberately absent, so it is not a requirement.
    if [[ "$KSU" != "0" ]]; then
        critical+=(CONFIG_KSU)
    fi
    info "verifying port-critical options"
    local bad=0
    for sym in "${critical[@]}"; do
        if grep -q "^$sym=y" .config; then
            ok "$sym"
        else
            printf '%s  --%s %s  (not =y)\n' "$R" "$N" "$sym"; bad=$((bad+1))
        fi
    done
    (( bad == 0 )) || warn "$bad port-critical options are not enabled"

    # Report what the build knobs actually produced, so a stray KSU=0 or
    # DEBUG=1 is visible in the log instead of having to be inferred from
    # a config diff later.
    info "build profile"
    if [[ "$KSU" == "0" ]]; then
        ok "KernelSU: absent (KSU=0)"
        if grep -q "^CONFIG_KSU=" .config; then
            warn "KSU=0 but CONFIG_KSU is still set -- the tree was wired anyway"
        fi
    else
        ok "KernelSU: built in"
    fi
    if [[ "$DEBUG" == "1" ]]; then
        local d
        # Expect OFF
        for d in RANDOMIZE_BASE RANDOMIZE_MEMORY DEBUG_INFO_NONE; do
            if grep -q "^CONFIG_$d=y" .config; then
                warn "DEBUG=1 but CONFIG_$d is still enabled"
            else
                ok "CONFIG_$d off"
            fi
        done
        # Expect ON
        for d in DEBUG_INFO_DWARF5 KALLSYMS_ALL; do
            if grep -q "^CONFIG_$d=y" .config; then
                ok "CONFIG_$d on"
            else
                warn "DEBUG=1 but CONFIG_$d is not enabled"
            fi
        done
        # Not configurable on x86_64, so not part of the profile -- but say
        # so, so nobody goes looking for a knob that does not exist.
        for d in STRICT_KERNEL_RWX STRICT_MODULE_RWX; do
            if grep -q "^CONFIG_$d=y" .config; then
                ok "CONFIG_$d on (not configurable on x86_64 -- expected)"
            else
                warn "CONFIG_$d is off -- unexpected, x86_64 makes strict RWX mandatory"
            fi
        done
    else
        ok "debug profile: off (DEBUG=0)"
    fi
}

cmd_kernel_config() { kernel_configure; }

cmd_kernel() {
    preflight
    kernel_configure
    cd "$KERNEL_SRC"
    # The release string the kernel reports. The tree is always dirty -- the
    # KernelSU wiring is patched into it at build time, and it is never
    # committed -- so the default would be "7.3.11-00020-g<sha>-dirty".
    # That is a development string on a device that presents itself as a
    # Samsung Tab S9 (ro.product.* / the SM-X910 fingerprint), and it is the
    # kind of string an app checks before it will run.
    #
    # KERNELRELEASE on the make command line replaces the whole release string
    # and nothing else (Makefile:1393-1397 picks `echo $(KERNELRELEASE)` when
    # the variable's origin is the command line instead of the file). The
    # code-level version is untouched: LINUX_VERSION_CODE stays 459531
    # (7.3.11), so no version-gated driver branch changes behaviour, and the
    # modules get the same vermagic because the same variable goes to both
    # makes. init derives ro.kernel.version from the major.minor pair of this
    # string, so it reads "7.3" -- which is not one of the versions AOSP's
    # init.rc gates on (4.19 and 5.4), so no legacy init block fires.
    #
    # The base version stays 7.3.11 on purpose: the string is a Samsung shape,
    # not a Samsung kernel, and the truth about what is running is worth
    # keeping in the one place a developer will look. The release slot says
    # android17 because THIS port is Android 17 (ro.build.version.sdk=37,
    # ro.build.version.release=17 -- the platform's release config), not the
    # Android 16 a retail SM-X910 would still be on.
    #
    # The string starts with the version number, the way every vendor kernel
    # does (a GKI tablet reports "5.10.107-android12-9-00001-g...-ab..."), and
    # that is not decoration. init parses the release string with
    # sscanf(uts.release, "%d.%d"), which anchors at the start of the string:
    # a name that does not start with a digit leaves ro.kernel.version unset
    # (system/core/init/init.cpp:741) and, worse, kills the port outright --
    # system/core/init/first_stage_init.cpp:226 answers a failed parse with
    # LOG(FATAL), init dies and the kernel panics with "Attempted to kill
    # init!". The "kernel-" prefix this string used to carry did exactly that
    # (2026-11-14), so the name below starts with the version and the build
    # refuses a name that does not.
    local rel="${KERNELRELEASE:-7.3.11-android17-9-00042-GSM.gc2a9c6a6d4b9-abi64}"
    [[ "$rel" =~ ^[0-9] ]] || die "KERNELRELEASE must start with the kernel version: '$rel' (init parses uname -r with sscanf(\"%d.%d\"); a name that does not start with a digit kills init)"
    info "building bzImage with $KERNEL_JOBS jobs (release $rel)"
    # Kbuild computes KSU_VERSION = 30000 + KSU_GIT_VERSION, and that is what
    # the manager reads back. Our kernel_ksu() uses a tarball, so without the
    # override the driver reports 16 and the manager (MINIMAL_SUPPORTED_KERNEL
    # 32513) shows "too low". 2767 is the v3.3.2 manager's versionCode (32767)
    # minus the 30000 base -> the driver reports 32767, matching the manager.
    # The check is a minimum, not equality, but the two numbers should agree.
    make "${LLVM_ARGS[@]:-}" -j"$KERNEL_JOBS" KERNELRELEASE="$rel" KSU_GIT_VERSION_VALID=1 KSU_GIT_VERSION=2767 bzImage 2>&1 | tee "$LOG_DIR/kernel-build.log"
    local img="$KERNEL_SRC/arch/x86/boot/bzImage"
    [[ -f "$img" ]] || die "bzImage not produced"
    ok "bzImage: $img ($(du -h "$img" | cut -f1))"
    # Modules: few and fast. No kernelsu.ko exists or is needed -- CONFIG_KSU=y
    # links the driver into vmlinux; see config/aopc.fragment:971-980.
    info "building modules with $KERNEL_JOBS jobs"
    make "${LLVM_ARGS[@]:-}" -j"$KERNEL_JOBS" KERNELRELEASE="$rel" modules 2>&1 | tail -3 >>"$LOG_DIR/kernel-build.log"
    ok "modules built"
}

# -------------------------------------------------------------- android ----
cmd_android() {
    [[ -f "$AOSP_ROOT/build/envsetup.sh" ]] || die "AOSP envsetup.sh not found"
    preflight
    info "building $ANDROID_TARGET with $SOONG_JOBS jobs"
    info "this takes 3-4 h full, 1-2 h incremental on this host; logging to $LOG_DIR/android-build.log"

    # ccache: cold on first use (populates during this build, pays off on
    # rebuilds). Cache lives outside the repo on the Dev disk.
    export USE_CCACHE=1 CCACHE_EXEC="${CCACHE_EXEC:-/usr/bin/ccache}"
    export CCACHE_DIR="${CCACHE_DIR:-/run/media/lenovo/Dev/.ccache}"
    # The cap is re-applied on EVERY run, not only on the run that
    # creates the directory. The directory has existed since 2026-12-16 with
    # the ccache default of 3G still in its config, so the cache sat at 99.9%
    # full and evicted on every miss: a 13.7% hit rate and a build that
    # crawled at ~145 steps/min. `ccache -M` is idempotent and costs nothing.
    #
    # The cap has to fit the disk the cache lives on. The Dev disk holds the
    # AOSP tree (418G of 458G), so 13G free is all this host has; the old 50G
    # cap was a landmine that would have filled the disk on a long build.
    # 8G leaves room for the tree to move and is overridable.
    #
    # ccache compresses its own cache with zstd, and its default level (0)
    # already resolves to zstd level 1 -- the fast end of the useful dial, and
    # the one compression the ext4 cache directory actually gets. There is no
    # knob worth turning here.
    CCACHE_MAXSIZE="${CCACHE_MAXSIZE:-8G}"
    mkdir -p "$CCACHE_DIR"
    if command -v "$CCACHE_EXEC" >/dev/null 2>&1; then
        "$CCACHE_EXEC" -M "$CCACHE_MAXSIZE" >/dev/null || true
        ok "ccache cap      $("$CCACHE_EXEC" -p 2>/dev/null | grep -i max_size | head -1)"
    fi

    # The build identity the device reports. Both land in every partition's
    # build.prop and both end up in the fingerprint init derives:
    #
    #   ro.build.user              -- soong fills it in with the host account
    #                                name when it is not set at all
    #                                (build/soong/ui/build/config.go:623), so
    #                                the device said "lenovo"
    #   ro.build.version.incremental -- AOSP's placeholder for a build with no
    #                                version control number is
    #                                "eng.<first six of the user name>"
    #                                (config.go:655), so the device said
    #                                "eng.lenovo" and the fingerprint carried it
    #
    # A retail build has neither: no build user, and an incremental that is a
    # build id rather than a name. The game's census reads both.
    #
    # BUILD_USERNAME is exported EMPTY on purpose: soong only fills it in when
    # it is unset, and an empty value is what a device without the property
    # reports. BUILD_NUMBER has to be a single word and a valid file name; it
    # is the port's own build id and it matches the incremental the KernelSU
    # module recipe uses (docs/games-debugging/README.md).
    export BUILD_USERNAME=""
    export BUILD_NUMBER="b3f1a92c07"

    # Two things a clone of this repository does NOT have, and the build
    # cannot do without:
    #
    #   * the Intel translator payload, ~138 MB of Intel binaries the image
    #     ships, and the binfmt runner that libnb's own tool bridges;
    #   * the pinned third-party app artifacts.
    #
    # They are fetched rather than tracked, so a fresh clone has none of them
    # until these run.
    #
    # Both are offline-safe after the first run: the fetch hashes the files
    # already in the tree and returns without touching the network.
    "$X86_ROOT/tools/fetch-houdini.sh"

    # Widevine is OPTIONAL: device.mk inherits the CDM only when the tree is
    # there, so the port builds with it and without it.  A failure here is
    # therefore a warning and not an error -- and it is not silent either:
    # the log says the image is being built without Widevine DRM.
    if [[ ! -f "$AOSP_ROOT/vendor/google/proprietary/widevine-prebuilt/widevine.mk" ]]; then
        "$X86_ROOT/tools/fetch-widevine.sh" \
            || warn "the Widevine tree could not be fetched -- this image has no Widevine DRM"
    fi

    # Fetch the pinned app artifacts before anything reads the tree. A missing
    # APK is a Soong error several minutes in; this fails in seconds instead.
    # It must precede stage-aopcui.sh and the Soong run -- both consume the
    # vendor tree, and Soong resolves the prebuilt modules at parse time, long
    # before the first compile.
    "$X86_ROOT/tools/fetch-apps.sh"

    # The libhoudini.so that ships is a prebuilt, and it is the UNMODIFIED
    # Intel donor: the fixes that keep the games from freezing in the pool-B
    # wait are applied to it IN MEMORY by libnb, the native bridge ART loads
    # (android_17/device/aopc/aopc/libnb). Nothing else in the build knows
    # about that, so a tree that holds the wrong blob builds an image that
    # boots and then hangs every game. Check it here, where the failure is a
    # clear message instead of a mystery on the device.
    "$X86_ROOT/tools/check-houdini-blob.sh"

    # The other half of the same question: does libnb's patch table still
    # match the blob that ships?  Every site in the table has to hold the
    # byte the unpatched build has there, or the shim would find a blob it
    # cannot patch and the pool-B deadlock would be back -- silently.
    #
    # The checker lives in the libnb repo itself, so the table and the tool
    # that reads it cannot drift apart.
    #
    # The table is the per-build patch DIRECTORY now: one file per patch,
    # under src/patches/<build>/.  The checker takes the directory and reads
    # every file in it, so the table and the checker cannot drift apart.
    python3 "$LIBNB_DIR/tools/check-patches.py" \
        "$AOSP_ROOT/device/aopc/aopc/houdini/lib64/libhoudini.so" \
        "$LIBNB_DIR/src/patches/houdini_17_39885"

    # And the shim's two build definitions have to name every source in
    # src/.  A source that is in the tree but in neither list is a file that
    # is never compiled -- and if main.cpp calls it, the SHIPPING build fails
    # to LINK, which is the last thing Soong does and the whole build's
    # length in.  That is not hypothetical: src/nb_loader.cpp was in the
    # tree and in CMakeLists.txt, and not in Android.bp.
    python3 "$LIBNB_DIR/tools/check-sources.py" "$LIBNB_DIR"

    # The EXEC path has to go through libnb as well.  /system/bin/houdini64 is
    # the binfmt_misc interpreter for arm64 binaries and it LINKS the
    # translator, so it never calls a libnb callback: without this its
    # DT_NEEDED would be the translator itself and the exec path would run the
    # unpatched blob.
    python3 "$LIBNB_DIR/tools/patch-houdini64-bridge.py" --check \
        "$AOSP_ROOT/device/aopc/aopc/houdini/bin/houdini64"

    # envsetup.sh is not set -u clean, so relax while it is sourced
    cd "$AOSP_ROOT"
    # Stage AOPC UI sources BEFORE lunch: lunch dumps the product config,
    # which inherits vendor/aopc/aopcui/aopc-ui.mk via device.mk.
    #
    # This rewrites android_17/vendor/aopc/aopcui from aopc-ui/, refusing to run if that
    # generated tree has been hand-edited. ./build.sh android --force-staging overrides.
    "$X86_ROOT/tools/stage-aopcui.sh" ${FORCE_STAGING:+--force}

    # Staging ran, but did the tree that the build is about to compile actually match aopc-ui/?
    # The AopcUiStartable assertion below cannot catch a stale stage: that class is in the old
    # tree too, so a green build with yesterday's sources looks identical to a green build with
    # today's. A whole round of aopc-ui fixes was lost that way -- the drawer fix, the battery
    # panel, the icon-scale defaults all reached the device unrebuilt. Compare the trees instead
    # of trusting the stage to have happened.
    if ! diff -rq -x '.stage-manifest' "$X86_ROOT/aopc-ui" \
            "$AOSP_ROOT/vendor/aopc/aopcui" >/tmp/aopc-stage-drift.$$ 2>&1; then
        cat /tmp/aopc-stage-drift.$$
        rm -f /tmp/aopc-stage-drift.$$
        die "vendor/aopc/aopcui does not match aopc-ui/ after staging (listed above).
    The build would silently ship the previous round's desktop UI while still
    reporting success. Re-run ./build.sh android --force-staging, or fix the
    difference by hand if the generated tree was edited directly."
    fi
    rm -f /tmp/aopc-stage-drift.$$
    ok "staged aopc-ui matches source"

    # Same reason, different tree: aopc-keymapper/ is at the repo root, outside android_17/,
    # so Soong cannot see it until it is copied to vendor/aopc/keymapper. Without this the
    # GamesManager module is absent from the graph, the build is green, and the image has
    # no app (measured 2026-10-23).
    "$X86_ROOT/tools/stage-keymapper.sh" ${FORCE_STAGING:+--force}
    ok "staged aopc-keymapper matches source"

    # Same for the widgets. aopc-widgets/ lives at the repo root, outside the
    # AOSP tree, so Soong cannot see it until it is copied into
    # vendor/aopc/aopcwidgets. Without this the AopcWidgets module is absent
    # from the graph, the build is green, and the wallpaper has no widgets.
    "$X86_ROOT/tools/stage-aopcwidgets.sh" ${FORCE_STAGING:+--force}
    ok "staged aopc-widgets matches source"

    # Same for the wallpapers. aopc-wallpapers/ lives at the repo root, outside the
    # AOSP tree, so Soong cannot see it until it is copied into
    # vendor/aopc/aopcwallpapers. Without this the AopcWallpapers module is absent
    # from the graph, the build is green, and the wallpaper picker offers
    # nothing but the built-in one.
    "$X86_ROOT/tools/stage-aopcwallpapers.sh" ${FORCE_STAGING:+--force}
    ok "staged aopc-wallpapers matches source"

    # Same for the help app. aopc-help/ lives at the repo root, outside the AOSP tree,
    # so Soong cannot see it until it is copied into vendor/aopc/aopchelp. Without this
    # the AopcHelp module is absent from the graph, the build is green, and the image
    # ships no guide at all.
    "$X86_ROOT/tools/stage-aopchelp.sh" ${FORCE_STAGING:+--force}
    ok "staged aopc-help matches source"

    # Same for the setup wizard. aopc-setupwizard/ lives at the repo root, outside
    # the AOSP tree, so Soong cannot see it until it is copied into
    # vendor/aopc/aopcsetupwizard. It was the ONE port app this build did not stage
    # (measured 2026-12-16): the module was in the graph, the build was green, and
    # the staged tree was a month old -- so the image would ship a wizard without
    # the accent, the locale and the region step, and the product's priv-app
    # directory held no APK at all.
    "$X86_ROOT/tools/stage-aopcsetupwizard.sh" ${FORCE_STAGING:+--force}
    ok "staged aopc-setupwizard matches source"

    # And the port's own instrument. The Build Tester is an app with a build of its
    # own -- an arm64 APK with an arm64 native library, so that it runs in the guest
    # through the translator -- so it cannot be a Soong module: it rides in the
    # preload directory and aopc_preload.sh installs it as a user app on first boot.
    # Without this the image ships no tester at all, and the port's own measurements
    # have to be pushed by hand after every build.
    "$X86_ROOT/tools/stage-aopcbuildtester.sh" ${FORCE_STAGING:+--force}
    ok "staged aopc-build-tester matches source"
    set +u
    # shellcheck disable=SC1091
    source build/envsetup.sh
    lunch "$ANDROID_TARGET"
    set -u

    m -j"$SOONG_JOBS" 2>&1 | tee "$LOG_DIR/android-build.log"

    # "Built successfully" is not proof the desktop UI shipped. If AOPCUIShared is missing from
    # the graph the build is green and the image has no dock at all -- the 2026-10-09 failure.
    # So assert the class is actually in the shipped SystemUI dex.
    local sysui_apk
    # Pick the FRESHEST match, not `head -1`: out/target/product keeps a tmp* install
    # directory from an earlier build alongside the real one, and find's directory order is
    # arbitrary -- so head -1 could assert against a stale APK from a previous run. Sorting
    # by mtime makes the newest win.
    #
    # Do NOT use `-newer $LOG_DIR/android-build.log` to filter: this log IS the file the
    # build is currently writing, so its mtime is always at or after the APK's and the test
    # can never match.
    sysui_apk=$(find "$AOSP_ROOT/out/target/product" -path '*/priv-app/SystemUI/SystemUI.apk' \
                    -printf '%T@ %p\n' 2>/dev/null | sort -rn | head -1 | cut -d' ' -f2-)
    if [[ -z "$sysui_apk" ]]; then
        die "no SystemUI.apk found -- did the build actually produce one?"
    fi
    # `| grep -q` cannot be used here: it exits on first match, killing unzip and strings
    # with SIGPIPE (141), and under `set -o pipefail` that turns a successful match into a
    # failed pipeline -- so this assertion reported "AOPCUIShared did not reach the image"
    # on a build that had actually shipped it. Capture first, then test the captured text.
    local dex_text
    dex_text=$(unzip -p "$sysui_apk" 'classes*.dex' 2>/dev/null | strings || true)
    if grep -q 'AopcUiStartable' <<<"$dex_text"; then
        ok "AOPCUIShared is in the image (AopcUiStartable found in $(basename "$(dirname "$sysui_apk")")/SystemUI.apk)"
    else
        die "SystemUI.apk has no AopcUiStartable: AOPCUIShared did not reach the image.
    The build was green, so this is the silent-failure mode -- check that
    vendor/aopc/aopcui/app/Android.bp is on Soong's path and that
    packages/SystemUI depends on AOPCUIShared."
    fi

    # Same silent-failure class, and it already happened once: GamesManager was listed in
    # device.mk while the sources sat outside the AOSP tree, so the module was not in the
    # graph, nothing failed, and there was no APK in the product. Assert the APK exists.
    local game_apk
    game_apk=$(find "$AOSP_ROOT/out/target/product" \
                   -path '*/priv-app/GamesManager/GamesManager.apk' \
                   -printf '%T@ %p\n' 2>/dev/null | sort -rn | head -1 | cut -d' ' -f2-)
    if [[ -z "$game_apk" ]]; then
        die "no GamesManager.apk under out/target/product -- the key mapper app did not
    reach the image, and the build was green. Check that
    vendor/aopc/keymapper/app/Android.bp is on Soong's path (tools/stage-keymapper.sh runs
    before lunch), that device.mk lists GamesManager, and that TARGET_PRODUCT is the one
    this build wrote to."
    fi
    ok "GamesManager is in the image ($(basename "$(dirname "$game_apk")")/GamesManager.apk)"

    # Same silent-failure class for the widgets: AopcWidgets is a plain
    # android_app, so it lands in app/, not priv-app/. If the module never
    # reached the graph the build is still green and the wallpaper is empty.
    local widget_apk
    widget_apk=$(find "$AOSP_ROOT/out/target/product" \
                   -path '*/app/AopcWidgets/AopcWidgets.apk' \
                   -printf '%T@ %p\n' 2>/dev/null | sort -rn | head -1 | cut -d' ' -f2-)
    if [[ -z "$widget_apk" ]]; then
        die "no AopcWidgets.apk under out/target/product -- the wallpaper widgets
    did not reach the image, and the build was green. Check that
    vendor/aopc/aopcwidgets/app/Android.bp is on Soong's path
    (tools/stage-aopcwidgets.sh runs before lunch), that device.mk lists
    AopcWidgets, and that TARGET_PRODUCT is the one this build wrote to."
    fi
    ok "AopcWidgets is in the image ($(basename "$(dirname "$widget_apk")")/AopcWidgets.apk)"

    # And the port's own wallpapers: a plain android_app, so it lands in app/ with
    # the widgets. The picker reads the wallpapers out of this app's resources, so
    # an app that did not reach the image is a picker with nothing to offer.
    local wallpaper_apk
    wallpaper_apk=$(find "$AOSP_ROOT/out/target/product" \
                       -path '*/app/AopcWallpapers/AopcWallpapers.apk' \
                       -printf '%T@ %p\n' 2>/dev/null | sort -rn | head -1 | cut -d' ' -f2-)
    if [[ -z "$wallpaper_apk" ]]; then
        die "no AopcWallpapers.apk under out/target/product -- the port's own wallpapers
    did not reach the image, and the build was green. Check that
    vendor/aopc/aopcwallpapers/app/Android.bp is on Soong's path
    (tools/stage-aopcwallpapers.sh runs before lunch), that device.mk lists
    AopcWallpapers, and that TARGET_PRODUCT is the one this build wrote to."
    fi
    ok "AopcWallpapers is in the image ($(basename "$(dirname "$wallpaper_apk")")/AopcWallpapers.apk)"

    # Same silent-failure class for the setup wizard: it is a privileged app, so it
    # lands in priv-app/. The module was in the graph and the product's priv-app
    # directory held no APK (measured 2026-12-16) -- the build was green and the
    # image shipped no wizard.
    local wizard_apk
    wizard_apk=$(find "$AOSP_ROOT/out/target/product" \
                   -path '*/priv-app/AopcSetupWizard/AopcSetupWizard.apk' \
                   -printf '%T@ %p\n' 2>/dev/null | sort -rn | head -1 | cut -d' ' -f2-)
    if [[ -z "$wizard_apk" ]]; then
        die "no AopcSetupWizard.apk under out/target/product -- the first-boot wizard
    did not reach the image, and the build was green. Check that
    vendor/aopc/aopcsetupwizard/app/Android.bp is on Soong's path
    (tools/stage-aopcsetupwizard.sh runs before lunch), that device.mk lists
    AopcSetupWizard, and that TARGET_PRODUCT is the one this build wrote to."
    fi
    ok "AopcSetupWizard is in the image ($(basename "$(dirname "$wizard_apk")")/AopcSetupWizard.apk)"

    # And the stock stub must NOT be in the image: two setup wizards in one
    # image leave the framework's setup-wizard package null and put an error in
    # the log at every boot, and the stock one wins the HOME resolve (it sorts
    # before com.aopc.setupwizard), so it would provision the device with no
    # UI and leave the port's own wizard behind the lock screen.
    #
    # The system's file list is the authority, not the product directory: the
    # image is built from that directory FILTERED by the list, so the APK of a
    # module that left the product stays in out/target/product and does not
    # reach the image. Reading the directory would say the opposite.
    local system_file_list
    system_file_list=$(find "$AOSP_ROOT/out/target/product" \
                   -path '*/obj/PACKAGING/system_intermediates/file_list.txt' \
                   -printf '%T@ %p\n' 2>/dev/null | sort -rn | head -1 | cut -d' ' -f2-)
    if [[ -z "$system_file_list" ]]; then
        warn "no system file list under out/target/product -- the image was not
    built, so the setup wizard check did not run"
    elif grep -q 'Provision/Provision.apk' "$system_file_list"; then
        die "the stock Provision is in the system's file list -- two setup wizards
    in one image. Check that aopc.mk inherits
    device/aopc/aopc/handheld_system_ext.mk and not upstream's
    handheld_system_ext.mk: PRODUCT_PACKAGES -= Provision cannot remove it,
    because AOSP merges the inherited package list into the parent's list after
    the parent's own assignments."
    else
        ok "the stock Provision is not in the image (one setup wizard: the port's own)"
    fi

    # And the port's own guide: an ordinary system app, so it lands in app/ and not
    # in priv-app/.
    local help_apk
    help_apk=$(find "$AOSP_ROOT/out/target/product" \
                   -path '*/app/AopcHelp/AopcHelp.apk' \
                   -printf '%T@ %p\n' 2>/dev/null | sort -rn | head -1 | cut -d' ' -f2-)
    if [[ -z "$help_apk" ]]; then
        die "no AopcHelp.apk under out/target/product -- the port's own guide did not
    reach the image, and the build was green. Check that
    vendor/aopc/aopchelp/app/Android.bp is on Soong's path
    (tools/stage-aopchelp.sh runs before lunch), that device.mk lists AopcHelp,
    and that TARGET_PRODUCT is the one this build wrote to."
    fi
    ok "AopcHelp is in the image ($(basename "$(dirname "$help_apk")")/AopcHelp.apk)"

    # The Build Tester is preload data and not a package: it rides in the vendor
    # partition and aopc_preload.sh installs it as a user app on first boot. Assert
    # the FILE, because that is what the image carries.
    local probe_apk
    probe_apk=$(find "$AOSP_ROOT/out/target/product" \
                   -path '*/etc/preload/AopcBuildTester.apk' \
                   -printf '%T@ %p\n' 2>/dev/null | sort -rn | head -1 | cut -d' ' -f2-)
    if [[ -z "$probe_apk" ]]; then
        die "no AopcBuildTester.apk under out/target/product -- the port's own
    instrument did not reach the image, and the build was green. Check that
    tools/stage-aopcbuildtester.sh ran (it builds the APK), that
    vendor/aopc/aopcbuildtester/Android.bp declares AopcBuildTester.preload, and
    that device.mk inherits vendor/aopc/aopcbuildtester/aopc-build-tester.mk."
    fi
    ok "AopcBuildTester is in the image (vendor/etc/preload/AopcBuildTester.apk, $(sha256sum "$probe_apk" | cut -c1-16))"

    # The same silent-failure class, and the subtlest one yet: Mesa ships as a
    # PREBUILT, so the driver in the vendor partition is a COPY of the one in
    # the device tree, and the copy is not always made.  Measured 2026-11-28:
    # the tree carried Mesa with patch 0021, the image carried Mesa without it,
    # and the build was green -- Soong's prebuilt step saw an up-to-date output
    # (its copy in the intermediates was newer than the prebuilt) and left the
    # old driver in the image.  A Mesa patch that is in the source and not in
    # the product is the one failure a driver measurement cannot see.
    "$X86_ROOT/tools/check-mesa-prebuilt.sh"

    ok "android build complete: $AOSP_ROOT/out/target/product/"
}

# ---------------------------------------------------------------- clean ----
cmd_clean() {
    info "cleaning kernel"
    [[ -d "$KERNEL_SRC" ]] && make -C "$KERNEL_SRC" mrproper >/dev/null 2>&1 || true
    warn "AOSP out/ not removed (153 GB tree, ~1h to rebuild)"
    warn "remove manually if you mean it:  rm -rf $AOSP_ROOT/out"
    ok "clean"
}

cmd_all() { cmd_kernel; cmd_android; }

# ------------------------------------------------------------ disk / run ----
# The image is assembled from the product directory, so the product's Mesa has
# to be the tree's Mesa before it is packed: a stale vendor partition would be
# baked into the disk image and would survive every later hot-swap (measured
# 2026-11-28 -- see tools/check-mesa-prebuilt.sh).
cmd_image() {
    preflight
    "$X86_ROOT/tools/check-mesa-prebuilt.sh"
    # The ESP's loader is the port's own GRUB.  The host's stock
    # grub2-mkstandalone still puts a black frame on the screen every time a
    # menu is drawn -- tools/build-grub.sh has the whole story -- so the
    # loader is built here rather than taken from the host.
    [[ -x "$X86_ROOT/out/grub/bin/grub-mkstandalone" ]] \
        || "$X86_ROOT/tools/build-grub.sh"
    exec "$X86_ROOT/tools/mkdisk.sh"
}
cmd_test()  { exec "$X86_ROOT/tools/test-vm.sh" "${@:2}" ; }
cmd_folder() {
    [[ -x "$X86_ROOT/out/grub/bin/grub-mkstandalone" ]]         || "$X86_ROOT/tools/build-grub.sh"
    exec "$X86_ROOT/tools/mk-aopc-src.sh" "$@"
}
cmd_usb()   { exec "$X86_ROOT/tools/write-usb.sh" "${@:2}" ; }
cmd_logs()  { exec "$X86_ROOT/tools/collect-logs.sh" "${@:2}" ; }
cmd_run()   { exec "$X86_ROOT/tools/run-qemu.sh" "${@:2}" ; }
cmd_sync()  { exec "$X86_ROOT/tools/sync-sources.sh" "${@:2}" ; }
cmd_mesa()  { exec "$X86_ROOT/tools/build-mesa.sh" "${@:2}" ; }
cmd_grub()  { exec "$X86_ROOT/tools/build-grub.sh" "${@:2}" ; }

# ----------------------------------------------------------------- main ----
case "${1:-}" in
    sync)          cmd_sync "$@" ;;
    mesa)          cmd_mesa "$@" ;;
    grub)          cmd_grub "$@" ;;
    deps)          cmd_deps ;;
    kernel)        cmd_kernel ;;
    kernel-config) cmd_kernel_config ;;
    android)       cmd_android ;;
    all)           cmd_all ;;
    image)         cmd_image ;;
    folder)        cmd_folder "${@:2}" ;;
    test)          cmd_test "$@" ;;
    usb)           cmd_usb "$@" ;;
    logs)          cmd_logs "$@" ;;
    run)           cmd_run "$@" ;;
    clean)         cmd_clean ;;
    *)
        # Print the header comment as the usage text, stopping at the first
        # line that is not a comment. This used to be a hardcoded line range,
        # which silently truncated the help every time a subcommand was added.
        awk 'NR>2 { if (!/^#/) exit; sub(/^# ?/, ""); print }' "${BASH_SOURCE[0]}"
        exit 1 ;;
esac
