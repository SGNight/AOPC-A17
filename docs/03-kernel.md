# 03 — Kernel

## Source and config

- `linux/`: mainline clone, tag `5e357b17c0c27529e0b1b9f1cf9abac3050b4d6f` = **v7.3.11**, built with AOSP
  prebuilt clang (`USE_LLVM=1`, must stay 1).
- `config/aopc.fragment` merged over
  `kernel/configs/b/android-6.12/android-base.config` via
  `x86_64_defconfig + merge_config + olddefconfig`.
- `./build.sh kernel-config` audits the result: 9 DROPPED / 0 wrongly-enabled
  is the known-good baseline (ACK-only + removed-upstream symbols);
  anything else is a real regression. (The baseline is **nine**, not seven —
  §7 lists them all.)

## Patches (`patches/linux/`, applied by `./build.sh sync patches`)

1. `0001` virtio-gpu: accept ABGR8888/XBGR8888 framebuffers.
2. `0002` firmware_loader: fallback timeout 5 s, not 60 s.
3. `0003` nouveau: guard headless 3D controllers (no `DRIVER_ATOMIC` without
   `atomic_commit`, no fbdev when `num_crtc==0`) — for hybrid RTX laptops.
   Superseded originals live in `patches/linux-dropped-nouveau/` (`*.disabled`,
   history only — do not reapply).
4. `0004` selinux: report permissive mode to userspace av queries too, so
   libselinux's own decision agrees with a permissive kernel (init's property
   checks otherwise refuse every write).
5. `0005` uname: report `aarch64` to houdini guests, who can read the host's
   machine type and leave when it says x86_64.
6. `0006` proc: keep kallsyms, iomem, ioports and misc out of an app's reach —
   a fingerprint on a PC, where no SELinux policy hides them.
7. `0007` trace: an opt-in tracer for the file syscalls an app makes
   (`kernel/aopc_trace.c`), off unless the kernel command line asks for it.
8. `0008` proc: keep the x86 modules out of one app's maps — the kernel's own
   module regions are a map fingerprint on a PC.
9. `0009` mt76: give the usb tracepoint class its own name — an upstream
   defect (two classes named `dev_reg_evt`) that v7.3.7 made fatal; the
   patch's own message has the measurement.
10. `0010` fs: the path policy hides a path from a named process.
11. `0011` kernel: the tracer sees the calls the anti-cheat makes — the
    tracer's own table of probes, so it watches what the game asks for.
12. `0012` fs: the path policy hides an open and a listing.
13. `0013` proc: the maps filter keeps the host's libraries and hides its
    binaries.
14. `0014` acpi: a `DerefOf` of a value that is not a reference is a type
    error, not an unknown class — the interpreter reported a class the object
    never had.
15. `0015` thinkpad-acpi: use the kernel's own EC interface, not the vendor's
    method — the firmware's `ECRD` wants a reference and the driver gave it an
    integer, so every EC transaction aborted and the fan went with it.
    See [29 — the firmware's EC method](29-the-firmware-ec-method-and-the-kernels-own.md).
16. `0016` fs: the path policy's table holds 512 rules.
17. `0017` fs: an armed app reads the tablet's memory, not the host's.
18. `0018` fs/proc: hide the port's own boot from the apps.
19. `0019` fs: the port never claims more memory than the machine has.
20. `0020` kernel: the tracer's guard is one place, and the listing is
    collapsed.
21. `0021` kernel: the apps are told the phone's own release string and
    machine.
22. `0026` fs: the path policy takes its uid from the publisher — the rule
    carries the uid, the kernel does not read the package manager's own list
    and does not learn a uid from the first process that uses a package's
    name. See [38 — the uid is the name a packer cannot change](38-the-uid-is-the-name-a-packer-cannot-change.md).
23. `0027` fs: the armed uids are rebuilt on every write — the armed set is
    the publisher's set, and a uid that left the table stops being armed.

The current series also carries `0032` (static boot flags defaulted in the kernel), `0033` (`drm/xe` display support built into the built-in driver, so `DRM_XE_DISPLAY=y` links beside built-in i915 without module loading; see `patches/linux/0033-drm-xe-build-display-support-into-the-built-in-drive.patch`) and `0034` (`drm/xe` maps Crescent Island to `xe/cri_guc_70.bin` and Nova Lake-P's graphics/media GTs and GSC to `nvlpg`/`nvlpm`/`nvl_gsc_1`, the names linux-firmware ships; see `patches/linux/0034-drm-xe-map-firmware-for-Crescent-Island-and-Nova-Lake-P.patch`).

See [10-patches](10-patches.md) for the add/apply workflow.

The pin moved v7.2.15 → **v7.3.4** (2026-11-10) → v7.3.5 (2026-11-17) →
**v7.3.7** (`c75c928bb4af01748aa107d9fb254e7ac79c49a9`, 2026-11-30) → v7.3.9
(`d88db0afbbce4f1e9d73fcd16ec4ed872b6a5bc5`, 2026-12-14) → **v7.3.11**
(`5e357b17c0c27529e0b1b9f1cf9abac3050b4d6f`, 2026-12-23) — the move
past 7.2.x was done after re-testing the pid-1 filesystem-namespace path rather
than assuming it, and every point release since has been a bump of the same
shape. All twenty-three patches apply with no rebase and each was re-checked
against the v7.3.11 sources (still needed, all twenty-three). It is a **stable-tree** tag,
absent from `torvalds/linux`; `tools/sync-sources.sh` fetches it from the
`stable` remote, which a fresh clone must add first.

The 7.3.5 → 7.3.7 move is 3663 commits and 3054 files, and it needed no
rebase: of the thirteen files the nine patches touch, eleven did not change at
all, and the two that did (`nouveau_drm.c`, `fs/proc/task_mmu.c`) changed far
from their hunks. The pid-1 path is untouched too — `fs/fs_struct.c`,
`fs/namespace.c` and `init/` are byte-identical across the two tags.

The patches that came after that move (`0010`–`0021`) were written
against v7.3.7 itself, so the rebase question does not arise for them; the
whole series is checked anyway: `git am` of all twenty-one patch files onto
`c75c928bb4af` (v7.3.7) in a scratch worktree gives the **same tree object**
as the tree the build compiles. The series touches **30 files**, and of those
**26 are byte-identical** between v7.3.5 and v7.3.7; the four that moved are
`nouveau_drm.c`, `fs/namei.c`, `fs/proc/task_mmu.c` and
`include/linux/sched.h`, and none of their hunks collided —
`fs/proc/task_mmu.c` is the one to watch, since upstream reworked the VMA
iteration there (`lock_next_vma(&priv->rvmi, …)`) while patch `0013` touches
the maps **filter** further down the same file.

**One patch was added by this move, and it is not cosmetic.** mt76 declares two
tracepoint event classes named `dev_reg_evt` (in `mt76/trace.h` and
`mt76/usb_trace.h`), so the kernel has two BTF functions and two BTF id
entries under one name; `resolve_btfids` matches id entries to BTF types
**by name**, so the second entry can never be matched and the tool reports
`unresolved symbol __bpf_trace_dev_reg_evt`. That warning was printed and
ignored until v7.3.7, where the stable fix for `resolve_btfids`' exit status
(`201a454df948`, in v7.3.7 as `2fea91a12497`) made `--fatal_warnings` —
which `CONFIG_WERROR` turns on — actually fail the build. Patch `0009`
renames the usb class, which is three lines in one header.

**Why 7.3 was "impossible" before, and what changed.** The 2026-10-24
measurement was real — on 7.3, after init's `SetupMountNamespaces()` unshared
the mount namespace, pid 1's own lookups of `/sys/fs/selinux/access` returned
ENOENT, every init property write was refused, and the boot stalled on
`servicemanager.ready`. The cause is 7.3's `fs,kthread: start all kthreads in
nullfs` series: 7.3 gives pid 1 its own `fs_struct` (7.2 shared
`init_task`'s), publishes it as the global `userspace_init_fs`, and when pid 1
unshares, `validate_fs_switch()` reverts that global to nullfs.
`fs/fs_struct.c` is byte-identical from v7.3 through v7.4-rc2, so upstream was
never going to change that.

**What changed is the port, not the kernel.** Android init only reaches that
code when it takes the **two**-mount-namespace path, which it does when apexd
cannot mount the APEXes before `/data`. This port's APEXes are uncompressed
(`PRODUCT_COMPRESSED_APEX := false`), so apexd mounts them before `/data`,
`NeedsTwoMountNamespaces()` is false, init stays in **one** namespace and never
unshares. The switch to uncompressed APEXes landed on 2026-10-26, two days
after the measurement that produced the old rule. Measured on v7.3.4 (QEMU,
2026-11-13): no "VFS: Pid 1 stopped sharing filesystem state" line, 0
`SELinux permission check failed`, `Boot is finished (3878 ms)`, launcher
resumed, KernelSU live.

**So the rule is "keep init on one mount namespace", not "stay on 7.2.x".**
Re-compressing the APEXes, or anything else that makes
`CanMountApexBeforeData()` false, brings the 7.3 failure back on a 7.3+ kernel.
If a boot stalls on `servicemanager.ready`, look for that kernel line in
logcat first. See `docs/log.md`, 2026-11-13.

## Firmware (`firmware/`, vendored in git)

27 blobs + licences from linux-firmware `main` (decompressed — distros ship
`.zst`, the kernel needs plain): Intel MTL i915 set + AMD Raphael set +
`dcn_3_1_5_dmcub` + `rtl_nic/rtl8168h-2.fw`. Compiled **into** bzImage via
`CONFIG_EXTRA_FIRMWARE` + `CONFIG_EXTRA_FIRMWARE_DIR`
(`config/aopc.fragment`). Refreshing a blob means overwrite + kernel rebuild
+ image.

The Realtek blob is there for the same reason the GPU blobs are. `r8169` is a
**built-in** driver, so it asks for its firmware during its probe — before
init runs, before ueventd is up and before `/vendor` is mounted — and the
userspace helper cannot answer in time. The blob has to be in the kernel
image. Without it the NIC still comes up (the failed request is ignored) but
with none of what the blob carries: no EEE, no ASPM, no green ethernet.

**In an image:** the blob is pinned, in the kernel config, and compiled into
`bzImage` by the kernel build — the 7.3.11 kernel carries it.

The pin is linux-firmware `b81d2b4f15d39e6f16cce2ff953b29e7dd41ff2c` (tip of
`main`, 2026-12-24). `tools/fetch-firmware.sh --check` proves every blob still
hashes to the recorded digest at that revision, and `tools/fetch-firmware.sh`
refreshes the ones that moved. At this revision **five of the 27 blobs moved**:
Intel rebuilt its WiFi firmware, so the three `iwlwifi-ma-b0-*-89` ucodes and
the two `.pnvm` files are new, while the twenty GPU blobs, the NIC blob and
Intel's Bluetooth `ibt-0180-0041.sfi` hash exactly as they did. The SOF runtime image
(`firmware/sof/sof-tgl.ri`) and the IPC4 topologies are **not** upstream and
are maintained by hand.

**Where the iwlwifi blobs go:** they are not in `bzImage`. `device.mk` copies
`device/aopc/aopc/firmware/iwlwifi/*` into `/vendor/firmware/iwlwifi/` with
`PRODUCT_COPY_FILES`, so they reach the device in the **vendor** partition —
which means a refreshed blob only ships once the AOSP half is rebuilt. The
kernel blob (`rtl8168h-2.fw`, and the measured GPU set) is a different path: it
is compiled into `bzImage` via `CONFIG_EXTRA_FIRMWARE`, so it needs the kernel
rebuild and nothing else.

The **full GPU firmware trees** (`nvidia`, `amdgpu`, `i915`, `xe`, `radeon`)
are packed compressed into `gpufw.img` by `tools/mkdisk.sh` and passed as a
second initrd in every GRUB entry. Built-in GPU drivers can request
`/lib/firmware/<vendor>/...` at probe time from that archive (the initramfs is
unpacked before device initcalls), so Intel Xe (`xe/` for LNL/BMG/PTL/NVL/CRI
and `i915/` for the force-probed older parts), every amdgpu generation and
pre-GCN radeon are served without linking hundreds of megabytes into `bzImage`;
`CONFIG_EXTRA_FIRMWARE` stays the small pinned set above for the measured
machines. The image build host needs a current linux-firmware package for those
directories.

## KernelSU kconfig (see [04-kernelsu](04-kernelsu.md) for the full story)

- `CONFIG_KSU=y` (built-in — LKM cannot link unexported core symbols).
- `CONFIG_KSU_X86_PATCH_SYSCALL_DISPATCHER=y` (upstream option 1 for the
  hardened x86_64 syscall path; no source patches, never both).
- `kernel_ksu()` in `build.sh` fetches the pinned v3.3.2 tarball into
  `drivers/kernelsu`; the make line passes `KSU_GIT_VERSION_VALID=1
  KSU_GIT_VERSION=2767` so the driver reports **32767** (a tarball has no git
  history, otherwise it falls back to 16 and the manager refuses it; Kbuild
  adds 30000 to the value).

## Build knobs: `KSU=0` and `DEBUG=1`

Two opt-in env knobs on `./build.sh kernel`. The **shipped defaults are
`KSU=1` and `DEBUG=0`** — these are A/B and diagnostic builds, not the port's
default.

| knob | what it changes |
|---|---|
| `KSU=0` | no KernelSU at all: the tarball is not fetched, `drivers/kernelsu` is removed from the tree, the two wiring lines come out of `drivers/Kconfig` and `drivers/Makefile`, and `CONFIG_KSU` / `CONFIG_KSU_X86_PATCH_SYSCALL_DISPATCHER` are stripped from the fragment. The kernel has no KSU syscall hooks — the `sched_yield` path is the stock x86_64 one. |
| `DEBUG=1` | KASLR off (`RANDOMIZE_BASE`, `RANDOMIZE_MEMORY`), DWARF 5 debug info, `KALLSYMS_ALL` (all symbols, not just text, in `/proc/kallsyms`). |

The kernel tree **persists** between builds, so `KSU=0` also has to take back
the wiring a previous `KSU=1` run added — otherwise the build dies on a
`Kconfig` that no longer exists.

**Strict RWX cannot be turned off, on x86_64.** `arch/Kconfig` has
`ARCH_OPTIONAL_KERNEL_RWX` as `def_bool n` and x86 only selects
`ARCH_HAS_STRICT_*`, so `STRICT_KERNEL_RWX` has *no prompt*: a symbol that is
not user-visible is ignored by kconfig, and any "not set" line for it in a
fragment is a silent no-op (the default `y` applies). It is therefore not in
the DEBUG profile — a source patch would be needed, and the profile says so
rather than pretending.

**`CONFIG_FW_CACHE` is a known deviation.** `android-base.config` asks for it
to be off; `olddefconfig` puts it back on, because its Kconfig is
`default y if PM_SLEEP` and a conditional default survives the
`merge_config -m` + `olddefconfig` flow. Measured: a hand-written
`# CONFIG_FW_CACHE is not set` in `.config` is rewritten to `=y` by
`olddefconfig`. Firmware caching during suspend has no effect here, so
`kernel_audit()` records the deviation instead of failing on it.

## Firmware staging (kernel build)

`CONFIG_EXTRA_FIRMWARE_DIR` points at the repo-root `firmware/`, but the SOF
pair (`sof/sof-tgl.ri`, `sof-tplg/sof-hda-generic-2ch.tplg`) is tracked in
the **device** tree (`android_17/device/aopc/aopc/firmware/`), because that
is where the Android build installs it. `kernel_firmware_stage()` in
`build.sh` copies the two blobs from there into `firmware/` before the
configure, so the kernel build links in the same bytes the image ships
instead of dying with *"No rule to make target …/firmware/sof/sof-tgl.ri"*.
The staged copies are gitignored.


---

<!-- Deep detail merged from doc/03-kernel.md (2026-10-08 docs merge) -->

> **Historical.** Everything below was written against **v7.2-rc6**
> (`0d8395707651`, 2026-08-05), two months and several point releases before
> the current v7.3.11 pin. The symbol names, gate analysis and audit
> methodology still hold and the verified commands still work — re-run them
> rather than trusting the quoted output. The `bzImage` version strings and
> "zero patches" claims below predate the twenty-three patches now in
> `patches/linux/` and the KernelSU built-in; read them as the bring-up
> record, not the current state. The section that is **current** is the short
> "Source and config" / "Patches" / "KernelSU kconfig" block above.

# 03 — Kernel Changes Required

Everything the kernel needs for AOSP 17 on bare-metal x86_64 with Intel iGPU
and AMD GPU.

Reference tree: `$REPO/linux` at **v7.2-rc6** (`0d8395707651`, 2026-08-05).
Every symbol below was checked against that tree. Verification commands are
included so this can be re-run when you rebase.

---

## 1. Headline

**No out-of-tree kernel code is required to boot.** The port is a
configuration exercise plus GPU driver enablement.

This is now demonstrated, not asserted. A 21 MB `bzImage`
(`7.2.0-rc6-00059-g0d8395707651`) builds clean from this document with
`i915`, `xe`, `amdgpu` and AMD Display Core all built in — **five config fixes,
zero patches**. See §8.

Seven Android-specific Kconfig symbols do not exist in mainline 7.2. **None of
them block boot** for a bring-up configuration. They buy you data-usage
accounting, per-UID statistics, metadata encryption, VTS compliance and A/B
OTA — all of which can be deferred, and some of which you may never need.

The work that *is* required is finding the parent options that gate Android's
requirements. `olddefconfig` drops a symbol whose dependencies are unmet
without saying so, so a missing gate is silent — see §5.11 and §7.

---

## 2. Correction: the Android 17 requirements fragment is empty

`kernel/configs/d/android-6.18/android-base.config` is **0 bytes**. So is
`c/android-6.18/`. Merging it is a no-op.

```
./b/android-6.12/android-base.config     261 lines   <-- newest populated
./c/android-6.18/android-base.config       0 lines
./d/android-6.18/android-base.config       0 lines   <-- Android 17, EMPTY
./v/android-6.6/android-base.config      260 lines
./u/android-6.1/android-base.config      264 lines
```

The conditional XML for `d/` is a bare `<kernel minlts="6.18.0" />` with no
requirement groups, where older releases carry full architecture groups.

**Use `kernel/configs/b/android-6.12/android-base.config` (261 lines) as your
requirements baseline.** It is the newest populated fragment and corresponds
to Android 16. Its contents are still substantially correct for Android 17;
treat it as the contract until Google populates the 6.18 one.

```bash
# verify
find $REPO/android_17/kernel/configs -name 'android-base.config' \
  -exec sh -c 'printf "%-42s %s\n" "$1" "$(wc -l < "$1")"' _ {} \;
```

---

## 3. Verified gap analysis: mainline 7.2 vs. Android requirements

### 3.1 Absent from mainline — out-of-tree patches

| Symbol | Provides | Boot-blocking? | Defer? |
|---|---|---|---|
| `CONFIG_ASHMEM` | Legacy shared memory | **No** — removed upstream; Android 12+ uses memfd | **Permanently** |
| `CONFIG_NETFILTER_XT_MATCH_QUOTA2` | netd data-usage quota, Data Saver | No — networking still comes up | Yes, until Data Saver matters |
| `CONFIG_UID_SYS_STATS` | `/proc/uid_cputime`, `/proc/uid_io` for BatteryStats | No | Yes |
| `CONFIG_CPU_FREQ_TIMES` | `/proc/uid_time_in_state` per-UID cpufreq | No | Yes |
| `CONFIG_DM_DEFAULT_KEY` | Metadata encryption | No — **unless** fstab requests `metadata_encryption` | Yes; keep it out of fstab |
| `CONFIG_INCREMENTAL_FS` | incfs — VTS, Play incremental install | No | Yes, until CTS/VTS |
| `CONFIG_DM_USER` | Userspace virtual A/B snapshots | No — you are not doing A/B | Yes, until OTA |

```bash
# verify — all seven should report ABSENT
cd $REPO/linux
for s in ASHMEM DM_DEFAULT_KEY CPU_FREQ_TIMES UID_SYS_STATS \
         NETFILTER_XT_MATCH_QUOTA2 INCREMENTAL_FS DM_USER; do
  h=$(grep -rl "^config $s\$" --include=Kconfig* . 2>/dev/null | head -1)
  printf "%-32s %s\n" "$s" "${h:-ABSENT}"
done
```

Expected upstream locations in the Android Common Kernel — **verify against
the ACK tree, these are not confirmed:**

| Symbol | Likely ACK path |
|---|---|
| `NETFILTER_XT_MATCH_QUOTA2` | `net/netfilter/xt_quota2.c` |
| `UID_SYS_STATS` | `drivers/misc/uid_sys_stats.c` |
| `CPU_FREQ_TIMES` | `drivers/cpufreq/cpufreq_times.c` |
| `DM_DEFAULT_KEY` | `drivers/md/dm-default-key.c` |
| `INCREMENTAL_FS` | `fs/incfs/` |
| `DM_USER` | `drivers/md/dm-user.c` |

```bash
git clone --depth=1 -b android16-6.18 \
  https://android.googlesource.com/kernel/common $REPO/ack
```

Backporting incfs to 7.2 is the largest of these by far — it touches VFS
internals that have moved considerably since 6.18. Budget real time. The
others are small, self-contained drivers.

### 3.2 Removed upstream since 6.12 — nothing to do

Three symbols `android-base.config` requires no longer exist in 7.2. They are
not ACK-only; they were deleted upstream. Nothing can be done and nothing
needs to be:

| Symbol | Note |
|---|---|
| `CONFIG_SCHED_DEBUG` | Folded into always-on debug infrastructure |
| `CONFIG_NF_CT_PROTO_DCCP` | DCCP removed from the kernel |
| `CONFIG_NF_CT_PROTO_UDPLITE` | UDP-Lite conntrack folded away |

```bash
# verify — all three should report ABSENT
cd $REPO/linux
for s in SCHED_DEBUG NF_CT_PROTO_DCCP NF_CT_PROTO_UDPLITE; do
  h=$(grep -rl "^config $s\$" --include=Kconfig* . 2>/dev/null | head -1)
  printf "%-24s %s\n" "$s" "${h:-ABSENT}"
done
```

Together with the six ACK-only symbols that appear in the fragment, these
account for **all nine** expected drops in §7.

### 3.3 Present in mainline — no work needed

Everything Android needs at the core is upstream. Confirmed present in 7.2:

| Symbol | Location |
|---|---|
| `ANDROID_BINDER_IPC` | `drivers/android/Kconfig` |
| `ANDROID_BINDERFS` | `drivers/android/Kconfig` |
| `FS_VERITY` | `fs/verity/Kconfig` |
| `FS_ENCRYPTION_INLINE_CRYPT` | `fs/crypto/Kconfig` |
| `BLK_INLINE_ENCRYPTION` | `block/Kconfig` |
| `STATIC_USERMODEHELPER` | `security/Kconfig` |
| `PSI` | `init/Kconfig` |
| `QFMT_V2` | `fs/quota/Kconfig` |
| `SYNC_FILE` | `drivers/dma-buf/Kconfig` |
| `TRACE_GPU_MEM` | `drivers/gpu/trace/Kconfig` |
| `EROFS_FS` | `fs/erofs/Kconfig` |
| `EFI_PARTITION` | `block/partitions/Kconfig` |

Binder is upstream. ashmem is gone and unmissed. This is why mainline is a
viable base at all.

---

## 4. Toolchain: clang and LLD are mandatory

`android-base.config` requires:

```
CONFIG_CC_IS_CLANG=y
CONFIG_AS_IS_LLVM=y
CONFIG_LD_IS_LLD=y
```

These are auto-detected from the compiler, so they are not settable — they are
an instruction to **build with LLVM, not GCC**:

```bash
make LLVM=1 -j192
```

Use AOSP's prebuilt toolchain for ABI consistency:

```bash
export PATH=$REPO/android_17/prebuilts/clang/host/linux-x86/clang-r*/bin:$PATH
```

A GCC-built kernel will fail Android's config requirements and may hit
subtle ABI mismatches with AOSP userspace.

---

## 5. Required configuration

Symbol names below are verified against 7.2. Watch for the two that changed
name from what older documentation states.

### 5.1 Android core

```
CONFIG_ANDROID_BINDER_IPC=y
CONFIG_ANDROID_BINDERFS=y
CONFIG_STAGING=y
CONFIG_PSI=y                        # lmkd depends on this
CONFIG_PM_WAKELOCKS=y
CONFIG_SYNC_FILE=y
CONFIG_STATIC_USERMODEHELPER=y
CONFIG_TRACE_GPU_MEM=y
```

Android explicitly requires these to be **off**:

```
# CONFIG_SYSVIPC is not set
# CONFIG_DEVMEM is not set
# CONFIG_FHANDLE is not set
# CONFIG_ANDROID_LOW_MEMORY_KILLER is not set
# CONFIG_ANDROID_PARANOID_NETWORK is not set
# CONFIG_PM_AUTOSLEEP is not set
# CONFIG_RT_GROUP_SCHED is not set
# CONFIG_USELIB is not set
```

### 5.2 Filesystems

Android 17 system images are **erofs**. `/data` is ext4 or f2fs.

```
CONFIG_EROFS_FS=y
CONFIG_EROFS_FS_ZIP=y
CONFIG_EXT4_FS=y
CONFIG_EXT4_FS_SECURITY=y
CONFIG_F2FS_FS=y
CONFIG_FUSE_FS=y
CONFIG_OVERLAY_FS=y
CONFIG_QUOTA=y
CONFIG_QUOTACTL=y
CONFIG_QFMT_V2=y
CONFIG_FS_ENCRYPTION=y
CONFIG_FS_ENCRYPTION_INLINE_CRYPT=y
CONFIG_FS_VERITY=y
CONFIG_BLK_INLINE_ENCRYPTION=y
CONFIG_TMPFS_XATTR=y
CONFIG_TMPFS_POSIX_ACL=y
```

`CONFIG_QUOTA` is not optional — Android's `installd` requires working quotas
on `/data`.

### 5.3 Device mapper and block

```
CONFIG_MD=y
CONFIG_BLK_DEV_DM=y
CONFIG_DM_VERITY=y
CONFIG_DM_CRYPT=y
CONFIG_DM_SNAPSHOT=y
CONFIG_BLK_DEV_LOOP=y
CONFIG_BLK_DEV_INITRD=y
CONFIG_RD_LZ4=y
CONFIG_EFI_PARTITION=y              # required for GPT by-name symlinks
```

`CONFIG_EFI_PARTITION` is easy to miss and produces a confusing failure —
`/dev/block/by-name/*` simply never appears. See
[11-image-installer.md](11-image-installer.md) §7.

### 5.4 Security

```
CONFIG_SECURITY=y
CONFIG_SECURITY_SELINUX=y
CONFIG_DEFAULT_SECURITY_SELINUX=y
CONFIG_SECURITY_NETWORK=y
CONFIG_SECCOMP=y
CONFIG_SECCOMP_FILTER=y
CONFIG_HARDENED_USERCOPY=y
CONFIG_STACKPROTECTOR_STRONG=y
CONFIG_STRICT_KERNEL_RWX=y
CONFIG_STRICT_MODULE_RWX=y
CONFIG_BUG_ON_DATA_CORRUPTION=y
CONFIG_AUDIT=y
```

### 5.5 cgroups and scheduling

```
CONFIG_CGROUPS=y
CONFIG_CGROUP_SCHED=y
CONFIG_CGROUP_FREEZER=y
CONFIG_CGROUP_CPUACCT=y
CONFIG_CGROUP_BPF=y
CONFIG_MEMCG=y
CONFIG_NAMESPACES=y
CONFIG_NET_NS=y
CONFIG_UTS_NS=y
CONFIG_PREEMPT=y
CONFIG_HIGH_RES_TIMERS=y
CONFIG_NO_HZ=y
CONFIG_TASKSTATS=y
CONFIG_TASK_IO_ACCOUNTING=y
CONFIG_TASK_XACCT=y
```

### 5.6 Networking

This is the **largest block in `android-base.config`** — roughly 100 symbols.
Android's `netd` builds a substantial iptables ruleset at boot and eBPF-based
traffic accounting; missing pieces cause boot-time netd failures that look
unrelated to networking.

```
CONFIG_NET=y
CONFIG_INET=y
CONFIG_IPV6=y
CONFIG_PACKET=y
CONFIG_UNIX=y
CONFIG_NETFILTER=y
CONFIG_NF_CONNTRACK=y
CONFIG_IP_NF_IPTABLES=y
CONFIG_IP6_NF_IPTABLES=y
CONFIG_IP_ADVANCED_ROUTER=y
CONFIG_IP_MULTIPLE_TABLES=y
CONFIG_IPV6_MULTIPLE_TABLES=y
CONFIG_NET_SCHED=y
CONFIG_NET_CLS_BPF=y
CONFIG_NET_ACT_BPF=y
CONFIG_BPF_SYSCALL=y
CONFIG_BPF_JIT=y
CONFIG_BPF_JIT_ALWAYS_ON=y
CONFIG_XFRM_USER=y
CONFIG_XFRM_INTERFACE=y
CONFIG_TUN=y
CONFIG_VETH=y
CONFIG_DUMMY=y
CONFIG_IFB=y
```

**Take the full `NETFILTER_XT_*` and `NF_CONNTRACK_*` list verbatim from
`kernel/configs/b/android-6.12/android-base.config`.** Do not hand-pick — the
list is long, the failure mode is obscure, and `xt_quota2` is the only entry
you cannot satisfy on mainline.

Kernel BPF stays enabled because Android's `netd` and `bpfloader` use it
(`BPF_SYSCALL`, `BPF_JIT`, `CGROUP_BPF`, `BPF_EVENTS`, `NET_CLS_BPF`,
`NET_ACT_BPF`, `NETFILTER_XT_MATCH_BPF`, `DEBUG_INFO_BTF`); the port's own
user-space eBPF syscall tracer was removed from the tree on 2026-12-29, not
the kernel's BPF support. With `BPF_EVENTS` on, the built-in `xe` driver
reuses the `i915` display tracepoints instead of compiling a second copy of
`intel_display_trace.o` (`patches/linux/0033`), avoiding duplicate
`__bpf_trace_*` BTF IDs.

### 5.7 Graphics — Intel and AMD in one kernel

All confirmed present in 7.2. Build **both vendors in**; runtime PCI-ID
matching selects the driver. See [05-mesa-graphics.md](05-mesa-graphics.md) §2.

```
CONFIG_DRM=y
CONFIG_DRM_KMS_HELPER=y
CONFIG_DRM_FBDEV_EMULATION=y
CONFIG_DRM_GEM_SHMEM_HELPER=y

# Intel — Gen8..Gen12 (Broadwell .. Alder Lake)
CONFIG_DRM_I915=y

# Intel — Xe / Arc / Lunar Lake and newer
CONFIG_DRM_XE=y

# AMD
CONFIG_DRM_AMDGPU=y
CONFIG_DRM_AMDGPU_SI=y
CONFIG_DRM_AMDGPU_CIK=y
CONFIG_DRM_AMD_DC=y
CONFIG_DRM_AMD_DC_FP=y

# virtio-gpu, for the QEMU development loop
CONFIG_DRM_VIRTIO_GPU=y

# dma-buf heaps — minigbm's HAS_DMABUF_SYSTEM_HEAP path
CONFIG_DMABUF_HEAPS=y
CONFIG_DMABUF_HEAPS_SYSTEM=y

# Required to build AMD Display Core with clang — see below
CONFIG_FRAME_WARN=4096
```

> `CONFIG_DRM_AMD_DC=y` is **required** for display on any modern AMD part.
> Without Display Core you get compute but no modesetting.

#### AMD Display Core will not build with clang at the default frame limit

Enabling `DRM_AMD_DC` with `LLVM=1` fails outright:

```
display_mode_vba_30.c:3451:6: error: stack frame size (2320) exceeds limit (2048)
  in 'dml30_ModeSupportAndSystemConfigurationFull' [-Werror,-Wframe-larger-than]
```

AMD's DML (display mode library) has very large stack frames and clang
generates larger ones than GCC. dcn30, dcn31 and dcn314 need 2320, 2128 and
2152 bytes against the 2048 default, and `CONFIG_WERROR=y` turns the warning
into a hard error.

**Android requires clang** (§4), so this cannot be avoided by switching
compiler. Raise the limit:

```
CONFIG_FRAME_WARN=4096
```

Note this is the **global** limit. `dc/dml/Makefile` adds a stricter per-file
flag only when `FRAME_WARN` is *less than* its own 2048 threshold:

```makefile
ifeq ($(call test-lt, $(CONFIG_FRAME_WARN), $(frame_warn_limit)),y)
    frame_warn_flag := -Wframe-larger-than=$(frame_warn_limit)
endif
```

so raising the global value is sufficient and is not overridden. Prefer this
to `CONFIG_WERROR=n` (loses `-Werror` kernel-wide) or `CONFIG_FRAME_WARN=0`
(disables frame-size checking entirely).

Build these **in (`=y`), not as modules**, during bring-up. Module loading
from the Android ramdisk drags in `vendor_dlkm` complexity you do not want yet.

#### The discrete GPU must not be allowed into D3

`amdgpu.runpm=0` is on the kernel command line of every GRUB entry
(`tools/mkdisk.sh`, `AMDGPU_ARG`). It is not a tuning knob: **a D3 suspend of
the discrete GPU is a hazard on this hardware**, because a mobile GPU has no
FLR, so nothing can put the card back into a known state if the suspend loses
it.

The chain, measured on the HP Laptop 15q (Intel kabylake iGPU 00:02.0 driving
the panel, AMD Hawaii dGPU 01:00.0 with no outputs), bare metal:

- the port's `/vendor/bin/aopc_gpu_pm.sh` wrote `auto` to the discrete card's
  `power/control`, and the card suspended:
  `aopc-gpu-pm: card0: power/control=auto status=suspended`;
- the driver resumed it twice — the amdgpu GART is reprogrammed on every
  resume, so `PCIE GART of 256M enabled` appears once per resume (18.6 s and
  39.6 s into the boot).

**This is not what killed the boot that day.** The panic text, recovered from
the EFI pstore, is an ext4 journal abort on the USB stick — the disk was
removed while `/data` was mounted read-write, and ext4 panics when its journal
is unusable (`Kernel panic - not syncing: EXT4-fs (device sda5): panic forced
after error`). The D3 cycle stays off anyway: it is a one-way trip on a card
with no FLR, and it costs nothing to prevent.

With `runpm=0` the driver sets `rpm_mode = AMDGPU_RUNPM_NONE` and calls
`pm_runtime_forbid()` (`amdgpu_device.c:684`, `amdgpu_pmops_runtime_checks()`
in `amdgpu_drv.c:2834`), so nothing can put the card into D3 at all. The
parameter is inert on Intel and NVIDIA, where amdgpu binds no device, so one
image still serves all three. Measured on the live device afterwards:
`power/control=auto` with `runtime_status=active` — the card never sleeps.

The script itself is now **opt-in** — `androidboot.aopc_gpu_pm=1` on the
command line — and it skips a card whose PCI device reports no `reset_method`:
a mobile GPU usually has no FLR, so nothing can put it back into a known state
if the suspend loses it.

### 5.8 Firmware

`amdgpu` and newer `i915`/`xe` need firmware at probe time. During bring-up,
build blobs into the image so the boot path has no filesystem dependency:

```
CONFIG_EXTRA_FIRMWARE="amdgpu/<asic>.bin i915/<platform>_dmc.bin"
CONFIG_EXTRA_FIRMWARE_DIR="firmware"
```

```bash
git clone --depth=1 https://gitlab.com/kernel-firmware/linux-firmware.git
```

⚠️ **AMD firmware load failures are quiet.** The driver probes, partially
initialises, and you get no display with nothing obvious in the log. Always
check explicitly:

```bash
dmesg | grep -iE 'amdgpu|i915|xe|firmware|drm'
```

Move to `/vendor/firmware` once the userspace side is stable.

### 5.9 Input — real PC hardware

Note the **corrected symbol name**: there is no `CONFIG_I2C_HID` in 7.2.

```
CONFIG_INPUT=y
CONFIG_INPUT_EVDEV=y
CONFIG_HID_GENERIC=y
CONFIG_USB_HID=y
CONFIG_I2C_HID_CORE=y
CONFIG_I2C_HID_ACPI=y               # laptop touchpads — NOT CONFIG_I2C_HID
CONFIG_MOUSE_PS2=y
CONFIG_KEYBOARD_ATKBD=y
CONFIG_UHID=y
CONFIG_HIDRAW=y
CONFIG_INPUT_JOYSTICK=y
CONFIG_JOYSTICK_XPAD=y
```

`I2C_HID_ACPI` is the one that matters on x86 laptops — without it modern
touchpads do not enumerate.

### 5.10 Audio, storage, USB, power

```
# Audio — covers essentially all Intel and AMD PC audio
CONFIG_SOUND=y
CONFIG_SND=y
CONFIG_SND_HDA_INTEL=y              # sound/hda/controllers/Kconfig in 7.2
CONFIG_SND_SOC=y

# Storage
CONFIG_BLK_DEV_NVME=y
CONFIG_ATA=y
CONFIG_SATA_AHCI=y
CONFIG_USB_STORAGE=y

# USB — adb needs the gadget stack if you use USB adb
CONFIG_USB=y
CONFIG_USB_SUPPORT=y
CONFIG_USB_GADGET=y
CONFIG_USB_CONFIGFS=y
CONFIG_USB_CONFIGFS_F_FS=y

# Power
CONFIG_SUSPEND=y
CONFIG_ACPI=y
CONFIG_ACPI_BUTTON=y
CONFIG_ACPI_BATTERY=y
CONFIG_ACPI_AC=y
CONFIG_CPU_FREQ=y
CONFIG_CPU_FREQ_STAT=y
CONFIG_RTC_CLASS=y
```

Most desktops have no USB device-mode controller, so USB adb will not work
there — use `adb connect` over Ethernet instead. Laptops vary.

### 5.11 Dependency gates — the ones that bite

These enable nothing directly. They are parent options that `x86_64_defconfig`
leaves off, and without them `olddefconfig` **silently discards** the Android
requirements that depend on them. Running the audit in §7 without these
reported 68 dropped symbols; with them, 9.

```
# NETFILTER_ADVANCED gates 104 symbols across net/netfilter,
# net/ipv4/netfilter and net/ipv6/netfilter -- most of the
# NETFILTER_XT_* matches and NF_CONNTRACK_* helpers netd needs.
# Off in x86_64_defconfig. Alone, this accounted for 33 dropped symbols.
CONFIG_NETFILTER_ADVANCED=y

# After 6.12 the legacy iptables/arptables tables moved behind new *_LEGACY
# gates. android-base.config (6.12) predates the split, so every
# IP_NF_*/IP6_NF_* table it requires -- filter, mangle, nat, raw, security
# and all the targets -- is dropped without these. netd still uses the
# legacy interface.
CONFIG_NETFILTER_XTABLES_LEGACY=y
CONFIG_IP_NF_IPTABLES_LEGACY=y
CONFIG_IP6_NF_IPTABLES_LEGACY=y

# Gates INET_DIAG_DESTROY and INET_UDP_DIAG, used to tear down sockets on
# network changes and VPN teardown.
CONFIG_INET_DIAG=y

# IFB depends on NET_ACT_MIRRED || NFT_FWD_NETDEV.
CONFIG_NET_ACT_MIRRED=y

# HID_PLAYSTATION depends on LEDS_CLASS_MULTICOLOR.
CONFIG_LEDS_CLASS_MULTICOLOR=y
```

**How to find a gate yourself.** When the audit reports a dropped symbol that
is not in §3.1 or §3.2, look up what it depends on:

```bash
cd $REPO/linux
S=IP_NF_FILTER
F=$(grep -rl "^config $S\$" --include=Kconfig* . | head -1)
sed -n "/^config $S\$/,/^\$/p" "$F" | grep -E 'depends on|select'
# -> depends on IP_NF_IPTABLES_LEGACY
```

Then check whether that parent is set in `.config`, and add it to the fragment
if not. The failure is always one of two things: a symbol renamed or removed
upstream (§3.2), or a parent gate left unset.

---

## 6. Building the config

Use `../build.sh kernel-config`, which performs the steps below.

> **Note:** an earlier draft of this document suggested extracting a base
> config from the shipping Cuttlefish prebuilt with `scripts/extract-ikconfig`.
> **That does not work** — none of the AOSP kernel prebuilts carry an embedded
> config:
>
> ```bash
> $ ./scripts/extract-ikconfig .../kernel/prebuilts/mainline/x86_64/kernel-mainline-allsyms
> extract-ikconfig: Cannot find kernel config.
> ```
>
> The same is true of `6.18/x86_64/kernel-6.18` and `6.12/x86_64/kernel-6.12`.
> Start from the in-tree defconfig instead — it is self-contained and has no
> external dependency.

```bash
cd $REPO/linux

# 1. Base: the in-tree x86_64 defconfig
make LLVM=1 x86_64_defconfig

# 2+3. Merge Android's requirements (the POPULATED b/android-6.12 fragment,
#      not the empty d/android-6.18 one) and the PC fragment
./scripts/kconfig/merge_config.sh -m -O . .config \
  $REPO/android_17/kernel/configs/b/android-6.12/android-base.config \
  $REPO/config/aopc.fragment

# 4. Resolve
make LLVM=1 olddefconfig
```

Keep your additions in `config/aopc.fragment`, never as hand-edits to
`.config`. `.config` is a build artefact.

### Host packages

The kernel build needs three packages beyond a normal build environment:

```bash
sudo apt-get install -y bison flex libelf-dev
```

`bison` and `flex` build the kconfig parser; `libelf-dev` is needed by
`objtool`. `./build.sh deps` checks for these and prints the install command.

> All three were already present on this host — an earlier note here claiming
> otherwise came from a false negative in the dependency check, where both
> `command -v bison` and `dpkg -l bison` reported missing for a binary that
> was installed. Verify with `bison --version` before installing anything.

---

## 7. Verify nothing was silently dropped

`make olddefconfig` discards unknown symbols **without warning**. This is the
single most important check in this document — it is how a 6.12 fragment on a
7.2 tree quietly loses requirements.

```bash
cd $REPO/linux
FRAG=$REPO/android_17/kernel/configs/b/android-6.12/android-base.config

while read -r line; do
  case "$line" in
    CONFIG_*=*)
      sym=${line%%=*}
      grep -q "^$sym=" .config || echo "DROPPED: $line" ;;
    "# CONFIG_"*" is not set")
      sym=$(echo "$line" | awk '{print $2}')
      grep -q "^$sym=" .config && echo "SHOULD BE OFF: $sym" ;;
  esac
done < "$FRAG"
```

`./build.sh kernel-config` runs this automatically and additionally asserts
that twelve port-critical options are `=y`.

Expected output on mainline 7.2 is **exactly nine symbols** — the six ACK-only
ones from §3.1 that appear in this fragment, plus the three removed upstream
in §3.2:

```
DROPPED: CONFIG_ASHMEM=y
DROPPED: CONFIG_CPU_FREQ_TIMES=y
DROPPED: CONFIG_DM_DEFAULT_KEY=y
DROPPED: CONFIG_NETFILTER_XT_MATCH_QUOTA2=y
DROPPED: CONFIG_NETFILTER_XT_MATCH_QUOTA2_LOG=y
DROPPED: CONFIG_UID_SYS_STATS=y
DROPPED: CONFIG_SCHED_DEBUG=y
DROPPED: CONFIG_NF_CT_PROTO_DCCP=y
DROPPED: CONFIG_NF_CT_PROTO_UDPLITE=y
```

(`INCREMENTAL_FS` and `DM_USER` from §3.1 do not appear — they are not in
`android-base.config`.)

**Anything else in that output is a real regression**, and it is one of two
kinds:

1. **A symbol renamed or removed upstream** between 6.12 and 7.2. Confirm with
   the `grep -rl "^config $S\$"` check in §3.2 and, if it is genuinely gone,
   record it rather than chasing it.
2. **A parent gate left unset**, so `olddefconfig` dropped the symbol on unmet
   dependencies. This is the more common and more dangerous case, because the
   symbol still exists and nothing looks wrong. Diagnose with the `depends on`
   lookup in §5.11.

This is not hypothetical. The first run of this audit reported **68** dropped
symbols; all but nine were case 2, and the largest single cause —
`NETFILTER_ADVANCED` — would have silently removed roughly a third of netd's
ruleset from a kernel that otherwise built and booted fine.

---

## 8. Build

```bash
./build.sh kernel          # config + audit + build
```

or by hand:

```bash
cd $REPO/linux
make LLVM=1 -j192 bzImage
# → arch/x86/boot/bzImage
```

Roughly 2 minutes on this host when uncontended. That turnaround is what makes
the QEMU loop in [02-building.md](02-building.md) worth setting up
properly.

### Verified result

```
Kernel: arch/x86/boot/bzImage is ready  (#1)
bzImage: 21 MB
Linux kernel x86 boot executable, bzImage,
version 7.2.0-rc6-00059-g0d8395707651, #1 SMP
```

Built with AOSP clang 22.0.2 (`clang-r596125`) and `LLVM=1`, with `i915`, `xe`,
`amdgpu` and AMD Display Core all built in.

**Five config fixes, zero out-of-tree patches** — the six `NETFILTER_*` /
`INET_DIAG` / `NET_ACT_MIRRED` / `LEDS_CLASS_MULTICOLOR` gates in §5.11, and
`FRAME_WARN` in §5.7. That is the §1 headline demonstrated end to end.

---

## 9. Fallback: the Android Common Kernel

If mainline drift becomes a time sink, ACK `android16-6.18` carries all seven
missing symbols and matches AOSP 17's expectations exactly:

```bash
git clone -b android16-6.18 \
  https://android.googlesource.com/kernel/common $REPO/ack
```

Trade-off: older base, less new-hardware support, Google's patch stack. You
can rebase mainline work onto it later, or cherry-pick the seven drivers out
of it into mainline — which is the recommended direction if you only need two
or three of them.
