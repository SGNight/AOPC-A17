# 10 — Patches

No edits inside upstream trees (`frameworks/ system/ packages/ kernel/
external/ vendor/…` — note: AOSP `vendor/`) without an explicit in-session
request. Out-of-tree changes live as patch files:

```text
patches/linux/*.patch ......................... -> linux/ (the kernel clone)
patches/android/<manifest project path>/*.patch -> android_17/<same path>
```

## Workflow

- Apply: `./build.sh sync patches` — re-runnable, dedups by git-log subject,
  **hard error** (not warning) if a patch neither applies nor is already
  applied.
- Add: commit inside the project, `git format-patch` into the right
  directory, keep `NNNN-` prefixes sequential per directory.
- Disable without deleting: rename to `*.patch.disabled` (`sync patches`
  only matches `*.patch`). Used for the dropped nouveau kernel series
  (`patches/linux-dropped-nouveau/`).

## Current set (rationale: `patches/README.md`)

- Kernel (20): virtio-gpu ABGR/XBGR accept, firmware_loader timeout 5 s,
  nouveau headless-3D guard, selinux permissive reporting, proc
  hardening, an opt-in tracer for the file syscalls an app makes, the x86
  modules kept out of one app's maps, the mt76 tracepoint-class rename, the
  path policy, the armed-app memory answer and the phone's own release
  string. Dropped originals: `patches/linux-dropped-nouveau/`.
- Graphics: mesa3d (12, on upstream **26.3.3**), libdrm (1: AOSP's Android
  build glue on upstream 2.4.134), minigbm (5).
- Framework: frameworks/base (35), frameworks/native (19), bionic (3).
- Elsewhere: Launcher3 (7), Settings (4), hardware/interfaces (1: audio),
  system/core (1), art (1), system/sepolicy (1), system/vold (1),
  build/release (1), build/soong (2), build/make (1), cts (1),
  packages/modules/Connectivity (1).
- The series each carries is listed in the project section below;
  `patches/README.md` is authoritative for the rationale.
