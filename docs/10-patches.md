# Patches

Do not edit upstream trees (`frameworks/`, `system/`, `packages/`, `kernel/`,
`external/`, `vendor/...`, and so on) without an explicit request in the current
session. Out-of-tree changes are kept as patch files:

```text
patches/linux/*.patch                          -> linux/ (kernel clone)
patches/android/<manifest project path>/*.patch -> android_17/<same path>
```

## Workflow

- Apply patches with `./build.sh sync patches`. It can be rerun, skips patches
  whose subject is already in the git log, and stops with an error if a patch
  neither applies nor is already applied.
- Add a patch by committing inside the project and exporting it with
  `git format-patch` into the correct directory. Keep the `NNNN-` prefixes
  sequential per directory.
- Disable a patch without deleting it by renaming it to `*.patch.disabled`;
  `sync patches` only reads `*.patch`. The dropped nouveau kernel series uses
  this under `patches/linux-dropped-nouveau/`.

## Current sets

The rationale for each patch is in `patches/README.md`.

- Kernel (25): virtio-gpu ABGR/XBGR acceptance, firmware_loader timeout of 5 s,
  nouveau headless-3D guard, SELinux permissive reporting, proc hardening, the
  file-syscall tracer, hidden x86 modules in app maps, the mt76 tracepoint class
  rename, path policy, the armed-app memory answer, the phone's release string,
  built-in ISHTP client registration before firmware enumeration, and related
  fixes. Dropped originals are in `patches/linux-dropped-nouveau/`.
- Graphics: mesa3d (13, on upstream 26.3.3), libdrm (1, AOSP Android build glue
  on upstream 2.4.134), and minigbm (6).
- Framework: `frameworks/base` (36), `frameworks/native` (21), and bionic (4).
- Other Android projects: `frameworks/libs/binary_translation` (11, Digitalis),
  Launcher3 (7), Settings (4), hardware/interfaces (1, audio), system/core (3),
  system/fs/fs_mgr (1), art (3), system/sepolicy (1), system/vold (1),
  build/release (1), build/soong (3), build/make (1), cts (1),
  packages/modules/Connectivity (1), and packages/modules/ConfigInfrastructure
  (1).

The exact list for each project is in `patches/README.md`.
