# KernelSU

KernelSU is pinned to v3.3.1 (previously v3.3.0, bumped on 2026-10-13). The
tarball checksum is in `build.sh:kernel_ksu`. The driver source is
`linux/drivers/kernelsu/`.

## Built-in driver

- `CONFIG_KSU=y` builds KernelSU into the kernel; never use it as a loadable
  module. A module build fails to link because it references `tasklist_lock`,
  `init_mm`, and `selinux_blob_sizes`, none of which mainline exports to
  modules. Do not retry this or try to fix it by exporting symbols.
- `CONFIG_KSU_X86_PATCH_SYSCALL_DISPATCHER=y` enables upstream option 1 for the
  hardened x86_64 syscall path (see kernelsu.org x86_64-support). It patches the
  dispatcher at runtime. The dmesg lines `patching x64_sys_call` and
  `dispatcher installed at slot 134` confirm it. Option 2 (source patches) was
  never applied, and the two options must not be used together.
- Version override: the driver normally reports
  `KSU_VERSION = 30000 + git rev-list --count`. A tarball has no git history, so
  it falls back to 16, which the manager (requires at least 32513) reports as
  "too low". The kernel make command passes
  `KSU_GIT_VERSION_VALID=1 KSU_GIT_VERSION=2680`, so the driver reports 32680
  and matches the manager's versionCode. Kbuild (`Kbuild:122`) computes
  `30000 + KSU_GIT_VERSION`, so the make variable is not the final version. If
  the KernelSU pin changes, set it to the new manager versionCode minus 30000.

## Manager trust

The driver answers its version query only to the crowned manager
(`supercall/dispatch.c:is_manager()`):

1. The APK's v2 signature must match `KSU_EXPECTED_HASH`, whose kernel default
   is the official release key. Re-signing the manager produces "Not installed".
2. The throne tracker (`manager/throne_tracker.c`) scans only
   `/data/app/.../base.apk`, so a system-app manager can never be crowned. This
   is upstream behavior, not an AOPC bug.

The manager is therefore sideloaded only (see
[third-party apps](09-third-party-apps.md)) and installed as a user app. On
launch, the driver logs `Found new base.apk ... is_manager: 1` and
`Crowning manager`. Root grants are kept in the binary allowlist
`/data/adb/ksu/.allowlist`, which only the crowned manager can write. There is
no command-line seeding; `ksud profile` only manages sepolicy templates. After
flashing, install the manager and grant root once per app; the grant persists,
but a wipe requires granting it again.

Crowning depends on the signature and install path, not the version. The driver
checks the APK's v2 signature against `KSU_EXPECTED_HASH` and requires the path
to be under `/data/app`. A matching version does not matter for crowning, which
is why the manager cannot be a system app. A version mismatch with the driver
does not prevent crowning; it only makes the manager UI display the wrong
version.

## Preload installs and upgrades the manager

On 2026-10-13, `aopc_preload.sh` was updated to install the manager (and
MaterialFiles) as user apps from `/vendor/etc/preload/` once
`sys.boot_completed=1`. The install is version-aware: each marker under
`/data/local/tmp/aopc-preload/` stores the md5 of the APK that was installed,
and the script reinstalls when the on-disk APK's md5 changes. Previously the
marker was only a "done" flag, so upgrading the manager in `fetch-apps.sh`
left already-flashed devices on the old build forever even though the tree
contained the new version.

Two behaviors are intentional:

- A user uninstall persists: if the marker exists and the package is absent,
  the script leaves it absent.
- A failed upgrade retries on the next boot by leaving the marker stale. The
  failure is logged as `preload upgrade failed for <pkg>: installed copy not
  replaced, retrying next boot`. The script does not parse pm's reason (newer
  user build, different signature, or full `/data`); without that log line, a
  manager stuck at the wrong version would be invisible.

The comparison uses the APK's md5 bytes rather than versionCode because nothing
on AOPC can read an APK manifest. The only available question is whether
the bytes differ, so the upgrade runs whenever `fetch-apps.sh`'s sha256 changes.

## Verification

- `grep kernelsu_init /proc/kallsyms` finds the symbols even with
  `kptr_restrict` enabled.
- `pc_ksu_check.sh` (an init oneshot in `/vendor/bin`, running in vendor_shell)
  logs `pc_ksu: driver present` to logcat and sets `vendor.pc.ksu=1`. The QEMU
  test greps for `pc_ksu *: driver present` because logcat pads the tag, so an
  exact `pc_ksu:` match fails.
- `su` works for shell through sucompat (`uid=0 ... u:r:su:s0`).
