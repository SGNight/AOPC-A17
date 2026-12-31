# Kernel

## Source and configuration

- `linux/` is a mainline clone pinned to tag
  `5e357b17c0c27529e0b1b9f1cf9abac3050b4d6f` (v7.3.11), built with AOSP prebuilt
  clang. `USE_LLVM=1` is mandatory.
- `config/aopc.fragment` is merged over
  `kernel/configs/b/android-6.12/android-base.config` using
  `x86_64_defconfig`, `merge_config`, and `olddefconfig`.
- `./build.sh kernel-config` audits the result. The expected baseline is 9
  dropped symbols and 0 incorrectly enabled symbols: ACK-only and
  removed-upstream symbols. Anything else is a regression.

## Kernel patches

`patches/linux/` is applied by `./build.sh sync patches`. The current series
has 25 patches:

| Patch | Purpose |
|---|---|
| `0001-drm-virtio-accept-ABGR8888-and-XBGR8888-framebuffers` | Accept additional framebuffer formats on virtio-gpu |
| `0002-firmware_loader-default-the-fallback-timeout-to-5s-not-60s` | Reduce firmware fallback timeout to 5 s |
| `0003-drm-nouveau-guard-headless-3D-controllers-against-atomic` | Guard headless 3D controllers (no `DRIVER_ATOMIC` without `atomic_commit`, no fbdev when `num_crtc==0`) for hybrid RTX laptops; superseded originals are in `patches/linux-dropped-nouveau/` |
| `0004-selinux-report-permissive-mode-to-userspace-av-queries-too` | Make libselinux's decision agree with a permissive kernel so init property writes work |
| `0006-proc-keep-kallsyms-iomem-ioports-and-misc-out-of-an-apps-reach` | Hide proc information that forms a PC fingerprint |
| `0007-trace-an-opt-in-tracer-for-the-file-syscalls-an-app-makes` | Add `kernel/aopc_trace.c`, off unless requested on the command line |
| `0008-proc-the-maps-filter-keeps-the-host-s-libraries-and-hides-its-binaries` | Keep x86 modules out of one app's maps |
| `0009-mt76-give-the-usb-tracepoint-class-its-own-name` | Rename duplicate `dev_reg_evt` tracepoint class; fixes fatal `resolve_btfids` warning with `CONFIG_WERROR` |
| `0010-fs-the-path-policy-hides-a-path-from-a-named-process` | Hide a path from a named process |
| `0014-acpi-deref-of-a-value-that-is-not-a-reference-is-a-type-error` | Report an ACPI type error instead of a nonexistent class |
| `0015-thinkpad-acpi-use-the-kernels-own-ec-interface-not-the-vendors-method` | Use the kernel EC interface so fan and EC transactions work; see [29](29-the-firmware-ec-method-and-the-kernels-own.md) |
| `0016-fs-the-path-policy-s-table-holds-1024-rules` | Expand the path-policy table to 1024 rules |
| `0017-fs-an-armed-app-reads-the-tablets-memory-not-the-hosts` | Return the tablet memory size to an armed app |
| `0018-fs-proc-hide-the-ports-own-boot-from-the-apps` | Hide AOPC boot details from apps |
| `0021-kernel-the-apps-are-told-the-phones-own-release-string-and-machine` | Report the phone release string and machine to apps |
| `0022-fs-the-path-policy-takes-its-uid-from-the-publisher` | Carry the uid in the rule instead of learning it from the process name; see [38](38-the-uid-is-the-name-a-packer-cannot-change.md) |
| `0028-proc-the-status-file-does-not-tell-the-app-it-is-traced` | Hide `TracerPid` from apps |
| `0029-proc-the-maps-filter-serves-a-foreign-reader-the-phones-answer` | Make the maps filter return the phone's answer to a foreign reader |
| `0030-fs-an-armed-app-reads-the-phones-cpuinfo-not-the-hosts` | Return the phone's `cpuinfo` to an armed app |
| `0031-net-unix-an-armed-app-does-not-see-the-adbd-s-socket` | Hide adbd's Unix socket from an armed app |
| `0032-aopc-default-static-boot-flags-on-in-the-kernel` | Default static boot flags on in the kernel |
| `0033-drm-xe-build-display-support-into-the-built-in-driver` | Build `drm/xe` display support into the built-in driver (`DRM_XE_DISPLAY=y`) |
| `0034-drm-xe-map-firmware-for-Crescent-Island-and-Nova-Lake-P` | Map Crescent Island and Nova Lake-P firmware names (`xe/cri_guc_70.bin`, `nvlpg`/`nvlpm`/`nvl_gsc_1`) |
| `0035-platform-x86-ideapad-laptop-ignore-bogus-EC-rfkill-state-on-83DF-and-83LC` | Ignore bogus EC rfkill state on the IdeaPad 83DF and Yoga 9 83LC |
| `0036-hid-intel-ish-hid-let-ISHTP-client-drivers-register-` | Let built-in ISHTP client drivers register before asynchronous firmware enumeration |

See [patches](10-patches.md) for the add and apply workflow.

The kernel pin moved from v7.2.15 to v7.3.4 on 2026-11-10, then to v7.3.5 on
2026-11-17, v7.3.7 (`c75c928bb4af01748aa107d9fb254e7ac79c49a9`) on 2026-11-30,
v7.3.9 (`d88db0afbbce4f1e9d73fcd16ec4ed872b6a5bc5`) on 2026-12-14, and v7.3.11
(`5e357b17c0c27529e0b1b9f1cf9abac3050b4d6f`) on 2026-12-23. Moving past 7.2
was tested on the pid-1 filesystem namespace path rather than assumed. The
v7.3.5 to v7.3.7 change is 3663 commits and 3054 files; among the files touched
by the then-current series, only `nouveau_drm.c` and `fs/proc/task_mmu.c`
changed, and neither conflicted with the hunks. The pid-1 path files
`fs/fs_struct.c`, `fs/namespace.c`, and `init/` are byte-identical between those
tags. v7.3.11 is a stable-tree tag, not in `torvalds/linux`;
`tools/sync-sources.sh` fetches it from the stable remote, which a fresh clone
must add.

The v7.3.7 move added `0009` for the mt76 tracepoint name collision. mt76
declares two tracepoint classes named `dev_reg_evt` (in `mt76/trace.h` and
`mt76/usb_trace.h`), producing two BTF functions and IDs with one name.
`resolve_btfids` matches by name and reports
`unresolved symbol __bpf_trace_dev_reg_evt`. In v7.3.7, the stable fix for
`resolve_btfids` exit status (`201a454df948`, in v7.3.7 as `2fea91a12497`) made
`--fatal_warnings` enabled through `CONFIG_WERROR` fail the build. Patch `0009`
renames the USB class in one header.

### Why kernel 7.3 needed a change in Android, not the kernel

On 2026-10-24, after init's `SetupMountNamespaces()` unshared the mount
namespace on 7.3, pid 1 lookups of `/sys/fs/selinux/access` returned ENOENT,
init property writes were refused, and boot stalled on
`servicemanager.ready`. The cause is the 7.3 series
`fs,kthread: start all kthreads in nullfs`: 7.3 gives pid 1 its own `fs_struct`,
publishes it as `userspace_init_fs`, and `validate_fs_switch()` resets that
global to nullfs when pid 1 unshares. `fs/fs_struct.c` is byte-identical from
v7.3 through v7.4-rc2.

Android init uses the two-namespace path only when apexd cannot mount APEXes
before `/data`. AOPC sets `PRODUCT_COMPRESSED_APEX := false`, so apexd mounts
them before `/data`, `NeedsTwoMountNamespaces()` is false, and init stays in one
namespace. The switch to uncompressed APEXes landed on 2026-10-26. On v7.3.4
in QEMU on 2026-11-13, there was no "VFS: Pid 1 stopped sharing filesystem
state" line, 0 `SELinux permission check failed` messages, `Boot is finished
(3878 ms)`, and the launcher resumed with KernelSU active.

The rule is therefore to keep init on one mount namespace, not to stay on
7.2.x. Re-compressing APEXes or anything that makes `CanMountApexBeforeData()`
false brings back the 7.3 failure. If boot stalls on `servicemanager.ready`,
check for that kernel line first. See `docs/log.md`, 2026-11-13.

## Firmware

`tools/fetch-firmware.sh` pins 30 blobs and licenses from linux-firmware
`main`, decompressed: 21 live in `firmware/` (the Intel Meteor Lake i915 set,
the AMD Raphael set, `dcn_3_1_5_dmcub`, and `rtl_nic/rtl8168h-2.fw`), compiled
into `bzImage` with `CONFIG_EXTRA_FIRMWARE` and `CONFIG_EXTRA_FIRMWARE_DIR` in
`config/aopc.fragment`. Refreshing a blob requires a kernel rebuild and a new
image. The other nine are copied into `/vendor/firmware` by `device.mk`: eight
iwlwifi blobs plus Intel Bluetooth `ibt-0180-0041.sfi`.

The Realtek NIC blob is needed because `r8169` is built in and requests
firmware during probe, before init, ueventd, or `/vendor` are available. Without
it the NIC still comes up, but EEE, ASPM, and green ethernet are unavailable.

The firmware pin is linux-firmware
`9a2a3333228a853a6e1f0fbb4ce0176335c337df` (tip of `main` on 2026-12-29).
`tools/fetch-firmware.sh --check` verifies every blob against the digest at that
revision, and `tools/fetch-firmware.sh` refreshes changed files. The 27 blobs
carried at the 2026-12-24 pin hash identical, and three were added for Wi-Fi 7
FM cards: `iwlwifi-bz-b0-fm-c0-c107.ucode`, `iwlwifi-bz-b0-fm-c0.pnvm` and
`iwlwifi-gl-c0-fm-c0-c107.ucode` (BE201/BE200/BE202; AOSP's
`linux_firmware_iwlwifi-gl-c0-fm-c0-pnvm` module already carries the upstream
GL PNVM digest). The SOF runtime image (`firmware/sof/sof-tgl.ri`) and IPC4
topologies are maintained by hand.

The iwlwifi blobs are installed by `device.mk` from
`device/aopc/aopc/firmware/iwlwifi/*` flat into `/vendor/firmware/` with
`PRODUCT_COPY_FILES`, so refreshing them requires rebuilding the AOSP part.
Kernel blobs such as `rtl8168h-2.fw` are compiled into `bzImage` and only need
a kernel rebuild.

The full GPU firmware trees (`nvidia`, `amdgpu`, `i915`, `xe`, `radeon`) are
packed compressed into `gpufw.img` by `tools/mkdisk.sh` and passed as a second
initrd in every GRUB entry. Built-in GPU drivers can request
`/lib/firmware/<vendor>/...` at probe time from that archive, serving Intel Xe
(`xe/` for LNL/BMG/PTL/NVL/CRI and `i915/` for force-probed older parts), every
amdgpu generation, and pre-GCN radeon without linking hundreds of megabytes into
`bzImage`. `CONFIG_EXTRA_FIRMWARE` stays the small pinned set for tested
machines. Building the image needs a current linux-firmware package for those
directories.

## KernelSU configuration

See [KernelSU](04-kernelsu.md).

- `CONFIG_KSU=y` builds KernelSU in; it cannot be an LKM.
- `CONFIG_KSU_X86_PATCH_SYSCALL_DISPATCHER=y` enables upstream option 1 for the
  hardened x86_64 syscall path.
- `kernel_ksu()` in `build.sh` fetches the pinned v3.3.2 tarball into
  `drivers/kernelsu`. The build passes `KSU_GIT_VERSION_VALID=1
  KSU_GIT_VERSION=2767` so the driver reports 32767; Kbuild adds 30000, and
  without git history the value would fall back to 16, which the manager
  refuses.

## Build options: `KSU=0` and `DEBUG=1`

Both are opt-in for `./build.sh kernel`. The shipped defaults are `KSU=1` and
`DEBUG=0`.

| Option | Effect |
|---|---|
| `KSU=0` | No KernelSU. The tarball is not fetched, `drivers/kernelsu` is removed, the wiring lines are removed from `drivers/Kconfig` and `drivers/Makefile`, and `CONFIG_KSU` and `CONFIG_KSU_X86_PATCH_SYSCALL_DISPATCHER` are removed from the fragment. The `sched_yield` path is the stock x86_64 one. |
| `DEBUG=1` | KASLR off (`RANDOMIZE_BASE`, `RANDOMIZE_MEMORY`), DWARF 5 debug info, and `KALLSYMS_ALL` in `/proc/kallsyms`. |

The kernel tree persists between builds, so `KSU=0` also removes wiring from a
previous `KSU=1` run.

Strict RWX cannot be disabled on x86_64. `arch/Kconfig` defines
`ARCH_OPTIONAL_KERNEL_RWX` as `def_bool n`, and x86 only selects
`ARCH_HAS_STRICT_*`, so `STRICT_KERNEL_RWX` has no prompt. Kconfig ignores an
unprompted symbol, so writing "not set" in a fragment is a silent no-op and the
default `y` applies. Changing it requires a source patch.

`CONFIG_FW_CACHE` is a known deviation. `android-base.config` asks for it to be
off, but its Kconfig has `default y if PM_SLEEP`, and `olddefconfig` turns it
back on even after a hand-written `# CONFIG_FW_CACHE is not set`. Firmware
caching during suspend has no effect here, so `kernel_audit()` records it
instead of failing.

## Kernel firmware staging

`CONFIG_EXTRA_FIRMWARE_DIR` points at the repo-root `firmware/`, but the SOF
pair (`sof/sof-tgl.ri`, `sof-tplg/sof-hda-generic-2ch.tplg`) is tracked in the
device tree at `android_17/device/aopc/aopc/firmware/` because the Android build
installs it from there. `kernel_firmware_stage()` in `build.sh` copies both
blobs into `firmware/` before configure, so the kernel contains the same bytes
the image ships. The staged copies are gitignored.

## Android requirements and mainline kernel configuration

The rest of this page records the kernel configuration analysis first done
against v7.2-rc6 (`0d8395707651`, 2026-08-05). Symbol names, dependency gates,
and the audit method still apply; re-run commands for current output rather than
relying on old quoted versions.

### Android 17 requirements fragment

`kernel/configs/d/android-6.18/android-base.config` and the `c/android-6.18/`
directory are empty. The conditional XML is a bare
`<kernel minlts="6.18.0" />` with no requirement groups. The newest populated
fragment is `kernel/configs/b/android-6.12/android-base.config` (261 lines,
Android 16), which AOPC uses as the requirements baseline. Older fragments:
`v/android-6.6` has 260 lines and `u/android-6.1` has 264.

```bash
find $REPO/android_17/kernel/configs -name 'android-base.config' \
  -exec sh -c 'printf "%-42s %s\n" "$1" "$(wc -l < "$1")"' _ {} \;
```

### Gaps between mainline and Android requirements

Seven symbols absent from mainline are not boot-blocking:

| Symbol | Purpose | Boot-blocking | Defer? |
|---|---|---|---|
| `CONFIG_ASHMEM` | Legacy shared memory | No; removed upstream and Android 12+ uses memfd | Permanently |
| `CONFIG_NETFILTER_XT_MATCH_QUOTA2` | netd quota and Data Saver | No; networking still comes up | Until Data Saver matters |
| `CONFIG_UID_SYS_STATS` | `/proc/uid_cputime`, `/proc/uid_io` for BatteryStats | No | Yes |
| `CONFIG_CPU_FREQ_TIMES` | `/proc/uid_time_in_state` | No | Yes |
| `CONFIG_DM_DEFAULT_KEY` | Metadata encryption | Only if fstab requests `metadata_encryption` | Yes; keep it out of fstab |
| `CONFIG_INCREMENTAL_FS` | incfs, VTS and Play incremental install | No | Until CTS/VTS |
| `CONFIG_DM_USER` | Userspace virtual A/B snapshots | No; no A/B | Until OTA |

Their likely Android Common Kernel locations are:

| Symbol | ACK path |
|---|---|
| `NETFILTER_XT_MATCH_QUOTA2` | `net/netfilter/xt_quota2.c` |
| `UID_SYS_STATS` | `drivers/misc/uid_sys_stats.c` |
| `CPU_FREQ_TIMES` | `drivers/cpufreq/cpufreq_times.c` |
| `DM_DEFAULT_KEY` | `drivers/md/dm-default-key.c` |
| `INCREMENTAL_FS` | `fs/incfs/` |
| `DM_USER` | `drivers/md/dm-user.c` |

Three more symbols from `android-base.config` were removed upstream and account
for the rest of the expected drops: `CONFIG_SCHED_DEBUG` (folded into always-on
debug infrastructure), `CONFIG_NF_CT_PROTO_DCCP` (DCCP removed), and
`CONFIG_NF_CT_PROTO_UDPLITE`.

The core Android symbols are present in mainline: `ANDROID_BINDER_IPC`,
`ANDROID_BINDERFS`, `FS_VERITY`, `FS_ENCRYPTION_INLINE_CRYPT`,
`BLK_INLINE_ENCRYPTION`, `STATIC_USERMODEHELPER`, `PSI`, `QFMT_V2`,
`SYNC_FILE`, `TRACE_GPU_MEM`, `EROFS_FS`, and `EFI_PARTITION`.

### Toolchain

`android-base.config` requires `CONFIG_CC_IS_CLANG=y`, `CONFIG_AS_IS_LLVM=y`,
and `CONFIG_LD_IS_LLD=y`. These are auto-detected from the compiler, so the
kernel must be built with LLVM:

```bash
make LLVM=1 -j192
```

AOPC uses AOSP's prebuilt clang for ABI consistency:

```bash
export PATH=$REPO/android_17/prebuilts/clang/host/linux-x86/clang-r*/bin:$PATH
```

A GCC-built kernel fails Android's config requirements and can cause ABI
mismatches with AOSP userspace.

### Required configuration

Core Android:

```text
CONFIG_ANDROID_BINDER_IPC=y
CONFIG_ANDROID_BINDERFS=y
CONFIG_STAGING=y
CONFIG_PSI=y
CONFIG_PM_WAKELOCKS=y
CONFIG_SYNC_FILE=y
CONFIG_STATIC_USERMODEHELPER=y
CONFIG_TRACE_GPU_MEM=y
```

Android requires these to be off:

```text
# CONFIG_SYSVIPC is not set
# CONFIG_DEVMEM is not set
# CONFIG_FHANDLE is not set
# CONFIG_ANDROID_LOW_MEMORY_KILLER is not set
# CONFIG_ANDROID_PARANOID_NETWORK is not set
# CONFIG_PM_AUTOSLEEP is not set
# CONFIG_RT_GROUP_SCHED is not set
# CONFIG_USELIB is not set
```

Filesystems. Android 17 system images are erofs and `/data` is ext4 or f2fs:

```text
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

Device mapper, block devices, and GPT:

```text
CONFIG_MD=y
CONFIG_BLK_DEV_DM=y
CONFIG_DM_VERITY=y
CONFIG_DM_CRYPT=y
CONFIG_DM_SNAPSHOT=y
CONFIG_BLK_DEV_LOOP=y
CONFIG_BLK_DEV_INITRD=y
CONFIG_RD_LZ4=y
CONFIG_EFI_PARTITION=y
```

`CONFIG_EFI_PARTITION` is required for `/dev/block/by-name/*` symlinks; without
it those nodes never appear.

Security:

```text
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

Cgroups and scheduling:

```text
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

Networking is the largest block in `android-base.config`, about 100 symbols.
`netd` builds a large iptables ruleset and eBPF accounting at boot, and missing
pieces cause boot-time netd failures that appear unrelated to networking:

```text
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

Take the full `NETFILTER_XT_*` and `NF_CONNTRACK_*` lists from the 6.12
fragment rather than selecting them by hand; `xt_quota2` is the only entry that
cannot be enabled on mainline. Kernel BPF remains enabled because `netd` and
`bpfloader` need it (`BPF_SYSCALL`, `BPF_JIT`, `CGROUP_BPF`, `BPF_EVENTS`,
`NET_CLS_BPF`, `NET_ACT_BPF`, `NETFILTER_XT_MATCH_BPF`, `DEBUG_INFO_BTF`). The
user-space eBPF syscall tracer was removed on 2026-12-29, not kernel BPF. With
`BPF_EVENTS` enabled, the built-in `xe` driver reuses `i915` display tracepoints
instead of compiling a second `intel_display_trace.o` (`patches/linux/0033`),
avoiding duplicate `__bpf_trace_*` BTF IDs.

Graphics for both Intel and AMD is built in; PCI ID matching chooses the
driver:

```text
CONFIG_DRM=y
CONFIG_DRM_KMS_HELPER=y
CONFIG_DRM_FBDEV_EMULATION=y
CONFIG_DRM_GEM_SHMEM_HELPER=y

CONFIG_DRM_I915=y
CONFIG_DRM_XE=y
CONFIG_DRM_AMDGPU=y
CONFIG_DRM_AMDGPU_SI=y
CONFIG_DRM_AMDGPU_CIK=y
CONFIG_DRM_AMD_DC=y
CONFIG_DRM_AMD_DC_FP=y
CONFIG_DRM_VIRTIO_GPU=y

CONFIG_DMABUF_HEAPS=y
CONFIG_DMABUF_HEAPS_SYSTEM=y
CONFIG_FRAME_WARN=4096
```

`CONFIG_DRM_AMD_DC=y` is required for modesetting on modern AMD GPUs. AMD
Display Core fails with clang at the default frame limit:

```
display_mode_vba_30.c:3451:6: error: stack frame size (2320) exceeds limit (2048)
  in 'dml30_ModeSupportAndSystemConfigurationFull' [-Werror,-Wframe-larger-than]
```

dcn30, dcn31, and dcn314 need 2320, 2128, and 2152 bytes respectively.
`CONFIG_WERROR=y` turns the warning into an error, and Android requires clang.
Raising `CONFIG_FRAME_WARN` to 4096 is sufficient because `dc/dml/Makefile`
applies its own 2048 limit only when `CONFIG_FRAME_WARN` is less than that:

```makefile
ifeq ($(call test-lt, $(CONFIG_FRAME_WARN), $(frame_warn_limit)),y)
    frame_warn_flag := -Wframe-larger-than=$(frame_warn_limit)
endif
```

Prefer this to disabling `CONFIG_WERROR` or setting `CONFIG_FRAME_WARN=0`. Build
drivers in (`=y`), not as modules, to avoid `vendor_dlkm` complexity.

The discrete GPU must not enter D3. `amdgpu.runpm=0` is on every GRUB entry
through `AMDGPU_ARG` in `tools/mkdisk.sh`. A mobile GPU has no FLR, so a D3
suspend cannot be guaranteed to restore it. On the HP Laptop 15q (Intel
Kaby Lake iGPU at `00:02.0`, AMD Hawaii dGPU at `01:00.0` with no outputs),
`aopc_gpu_pm.sh` wrote `auto` to the discrete card's `power/control`, the card
suspended, and amdgpu resumed it twice (`PCIE GART of 256M enabled` at 18.6 s
and 39.6 s into boot). The boot failure that day was separate: an ext4 journal
abort on the USB stick after removing the disk with `/data` mounted read-write
(`Kernel panic - not syncing: EXT4-fs (device sda5): panic forced after error`),
recovered from EFI pstore. With `runpm=0`, amdgpu sets
`rpm_mode = AMDGPU_RUNPM_NONE` and calls `pm_runtime_forbid()`
(`amdgpu_device.c:684`, `amdgpu_pmops_runtime_checks()` in `amdgpu_drv.c:2834`).
The parameter is inert on Intel and NVIDIA. Measured on AOPC afterward:
`power/control=auto` with `runtime_status=active`. The GPU power script is
opt-in through `androidboot.aopc_gpu_pm=1` and skips cards whose PCI device has
no `reset_method`.

Firmware can be built into the kernel during bring-up:

```text
CONFIG_EXTRA_FIRMWARE="amdgpu/<asic>.bin i915/<platform>_dmc.bin"
CONFIG_EXTRA_FIRMWARE_DIR="firmware"
```

AMD firmware failures are quiet: the driver partially initializes and there is
no display without an obvious error. Check explicitly:

```bash
dmesg | grep -iE 'amdgpu|i915|xe|firmware|drm'
```

Input for PC hardware. The symbol is `CONFIG_I2C_HID_ACPI`, not `CONFIG_I2C_HID`:

```text
CONFIG_INPUT=y
CONFIG_INPUT_EVDEV=y
CONFIG_HID_GENERIC=y
CONFIG_USB_HID=y
CONFIG_I2C_HID_CORE=y
CONFIG_I2C_HID_ACPI=y
CONFIG_MOUSE_PS2=y
CONFIG_KEYBOARD_ATKBD=y
CONFIG_UHID=y
CONFIG_HIDRAW=y
CONFIG_INPUT_JOYSTICK=y
CONFIG_JOYSTICK_XPAD=y
```

Audio, storage, USB, and power:

```text
CONFIG_SOUND=y
CONFIG_SND=y
CONFIG_SND_HDA_INTEL=y
CONFIG_SND_SOC=y

CONFIG_BLK_DEV_NVME=y
CONFIG_ATA=y
CONFIG_SATA_AHCI=y
CONFIG_USB_STORAGE=y

CONFIG_USB=y
CONFIG_USB_SUPPORT=y
CONFIG_USB_GADGET=y
CONFIG_USB_CONFIGFS=y
CONFIG_USB_CONFIGFS_F_FS=y

CONFIG_SUSPEND=y
CONFIG_ACPI=y
CONFIG_ACPI_BUTTON=y
CONFIG_ACPI_BATTERY=y
CONFIG_ACPI_AC=y
CONFIG_CPU_FREQ=y
CONFIG_CPU_FREQ_STAT=y
CONFIG_RTC_CLASS=y
```

Most desktops have no USB device-mode controller, so USB adb does not work
there; use `adb connect` over Ethernet.

### Dependency gates

These parent options are off in `x86_64_defconfig`. Without them,
`olddefconfig` silently discards the requirements that depend on them. The
audit reported 68 dropped symbols before adding them and 9 after:

```text
# Gates 104 symbols across net/netfilter, net/ipv4/netfilter, and
# net/ipv6/netfilter; alone caused 33 dropped symbols.
CONFIG_NETFILTER_ADVANCED=y

# Legacy iptables/arptables tables moved behind these gates after 6.12.
CONFIG_NETFILTER_XTABLES_LEGACY=y
CONFIG_IP_NF_IPTABLES_LEGACY=y
CONFIG_IP6_NF_IPTABLES_LEGACY=y

# Gates INET_DIAG_DESTROY and INET_UDP_DIAG.
CONFIG_INET_DIAG=y

# IFB depends on NET_ACT_MIRRED || NFT_FWD_NETDEV.
CONFIG_NET_ACT_MIRRED=y

# HID_PLAYSTATION depends on LEDS_CLASS_MULTICOLOR.
CONFIG_LEDS_CLASS_MULTICOLOR=y
```

To find another gate, inspect the symbol's dependencies:

```bash
cd $REPO/linux
S=IP_NF_FILTER
F=$(grep -rl "^config $S\$" --include=Kconfig* . | head -1)
sed -n "/^config $S\$/,/^\$/p" "$F" | grep -E 'depends on|select'
# depends on IP_NF_IPTABLES_LEGACY
```

A dropped symbol is either removed upstream or has an unset parent gate.

## Building the configuration

Use `./build.sh kernel-config`, which runs:

```bash
cd $REPO/linux
make LLVM=1 x86_64_defconfig
./scripts/kconfig/merge_config.sh -m -O . .config \
  $REPO/android_17/kernel/configs/b/android-6.12/android-base.config \
  $REPO/config/aopc.fragment
make LLVM=1 olddefconfig
```

Keep additions in `config/aopc.fragment`, never in `.config`.

An AOSP kernel prebuilt cannot be used as a config source:
`scripts/extract-ikconfig` reports `Cannot find kernel config` for the mainline,
6.18, and 6.12 prebuilts. Start from the in-tree `x86_64_defconfig`.

Kernel builds need `bison`, `flex`, and `libelf-dev` (`bison` and `flex` for
kconfig, `libelf-dev` for objtool). `./build.sh deps` checks for them and prints
the install command.

## Audit dropped symbols

`olddefconfig` discards unknown symbols without warning. Audit with:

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

`./build.sh kernel-config` runs this and also checks that twelve
port-critical options are `=y`. The expected nine dropped symbols are:

```text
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

`INCREMENTAL_FS` and `DM_USER` are not in `android-base.config`, so they do not
appear. Any other symbol is a regression, either removed upstream or gated by
an unset parent. The first audit run reported 68 drops; all but 9 were missing
gates, with `NETFILTER_ADVANCED` alone accounting for about a third of netd's
ruleset.

## Build

```bash
./build.sh kernel          # config, audit, and build
```

Or by hand:

```bash
cd $REPO/linux
make LLVM=1 -j192 bzImage
# output: arch/x86/boot/bzImage
```

An uncontended build takes about two minutes. The bring-up build used AOSP clang
22.0.2 (`clang-r596125`) and `LLVM=1`, with `i915`, `xe`, `amdgpu`, and AMD
Display Core built in.

## Fallback: Android Common Kernel

If mainline drift becomes too costly, ACK `android16-6.18` contains all seven
missing symbols and matches AOSP 17 expectations:

```bash
git clone -b android16-6.18 \
  https://android.googlesource.com/kernel/common $REPO/ack
```

The trade-off is an older base, less new-hardware support, and Google's patch
stack. Another option is to cherry-pick the needed drivers into mainline.
