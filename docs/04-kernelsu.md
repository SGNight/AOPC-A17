# 04 — KernelSU

Pinned: **v3.3.1** (was v3.3.0; bumped 2026-10-13). Tarball sha in
`build.sh:kernel_ksu`, `drivers/kernelsu` source of truth:
`linux/drivers/kernelsu/`.

## Driver: built-in, option 1

- `CONFIG_KSU=y` — built-in, **never an LKM**. A loadable KernelSU cannot
  link: it references `tasklist_lock`, `init_mm` and `selinux_blob_sizes`,
  none of which mainline exports to modules. Verified dead end — do not retry,
  and do not "fix" it by exporting symbols.
- `CONFIG_KSU_X86_PATCH_SYSCALL_DISPATCHER=y` — upstream **option 1** for the
  hardened x86_64 syscall path (see kernelsu.org x86_64-support). It runtime-
  patches the dispatcher; dmesg proves it: `patching x64_sys_call` →
  `dispatcher installed at slot 134`. Option 2 (source patches) never applied
  — never both at once.
- **Version override:** `KSU_VERSION = 30000 + git rev-list --count`, but a
  tarball has no git history → fallback **16**, which the manager (needs
  ≥32513) shows as "too low". The kernel make line passes
  `KSU_GIT_VERSION_VALID=1 KSU_GIT_VERSION=2680` → driver reports **32680**,
  matching the manager's versionCode. Note the arithmetic (`Kbuild:122`): the
  make variable is *not* the reported version, Kbuild computes
  `30000 + KSU_GIT_VERSION`. If the KSU pin ever moves, set it to the new
  manager versionCode minus 30000 — 2680 for v3.3.1's `32680`.

## Manager trust (read this before touching the manager)

The driver answers its version query **only** to the crowned manager
(`supercall/dispatch.c:is_manager()`):

1. The APK's v2 signature must match `KSU_EXPECTED_HASH` (kernel build
   default = official release key). Any re-sign → "Not installed".
2. The throne tracker (`manager/throne_tracker.c`) scans **only**
   `/data/app/.../base.apk` — a system-app manager can **never** be crowned,
   regardless of signature. This is upstream design, not our bug.

Consequences: the manager ships **sideload-only** (see
[09-third-party-apps](09-third-party-apps.md)), installed as a user app; on
launch the driver logs `Found new base.apk ... is_manager: 1` + `Crowning
manager`. Root grants live in the binary allowlist `/data/adb/ksu/.allowlist`
(writable only by the crowned manager — no CLI seeding; `ksud profile` only
manages sepolicy/templates). After flashing: install the manager, grant root
once per app (persists; wipe needs a re-tap).

**Crowning is by signature and install path, never by version.** The driver
answers `is_manager()` on the APK's v2 signature against
`KSU_EXPECTED_HASH` and on the path being under `/data/app`. A version match
buys nothing: that is why the manager cannot be a system app at all, and why
a manager versionCode that disagrees with the driver's *does not* stop
crowning — it only makes the UI misreport.

## Preload installs and upgrades the manager (2026-10-13)

`aopc_preload.sh` `pm install`s the manager (and MaterialFiles) as user
apps from `/vendor/etc/preload/` on `sys.boot_completed=1`. It is
**version-aware**: each marker under `/data/local/tmp/aopc-preload/`
stores the **md5** of the APK the script installed, and the script re-installs
when the on-disk APK's md5 differs. Before this the marker was a bare
"done" flag, so bumping the manager in `fetch-apps.sh` left every already-
flashed device on the old build forever — "both at v3.3.1" in the tree and
never on the device.

Two behaviours deliberately preserved: a **user uninstall sticks** (marker
present + package absent → leave it gone), and a **failed upgrade retries
next boot** (the marker is left stale on purpose, and the attempt is now
logged as `preload upgrade failed for <pkg>: installed copy not replaced,
retrying next boot`). pm's actual reason — newer user build, foreign
signature, full `/data` — is not parsed; without the log line a manager stuck
at the wrong version is invisible.

Shortcut worth knowing: the comparison is md5 of the **bytes**, not
versionCode, because nothing on the device can read an APK manifest. "Is it
newer" is only answerable as "do the bytes differ", so the upgrade fires when
`fetch-apps.sh`'s sha256 changes.

## Verification

- `grep kernelsu_init /proc/kallsyms` (names visible despite kptr_restrict).
- `pc_ksu_check.sh` (init oneshot, `/vendor/bin`, vendor_shell) logs
  `pc_ksu: driver present` to logcat + sets `vendor.pc.ksu=1`; the QEMU test
  greps `pc_ksu *: driver present` (logcat pads the tag — exact-match fails).
- su works out of the box for shell via sucompat (`uid=0 … u:r:su:s0`).
