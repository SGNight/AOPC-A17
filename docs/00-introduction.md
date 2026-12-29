# AOPC introduction

AOPC (`SGNight/AOPC-A17`) is a small port layer that runs native Android 17
(Trunk Staging) on bare-metal x86_64 PCs with Intel integrated or AMD graphics.
It does not use Cuttlefish, the Android emulator, or Android-x86.

## Upstream source

The two upstream source trees are not committed. `./build.sh sync` fetches:

- AOSP into `android_17/` (about 350 GB, 1084 projects pinned to exact
  revisions in `manifests/aosp-android17-pinned.xml`).
- Mainline Linux into `linux/` (tag `5e357b17c0c27529e0b1b9f1cf9abac3050b4d6f`,
  version 7.3.11, plus the kernel patches in `patches/linux/`).

AOPC's own files live in `android_17/device/aopc/`,
`android_17/vendor/{litegapps,termux,x86/*}`, `patches/`, `tools/`,
`config/`, `firmware/`, `docs/`, `manifests/`, and these documentation pages.
Third-party binaries are not stored in the repository: since 2026-10-13,
`tools/fetch-apps.sh` downloads them by version and sha256 during
`./build.sh android`.

## Lunch target

Always use `aopc-trunk_staging-userdebug`. A wrong `ANDROID_TARGET` still
succeeds and writes its output to `out/target/product/<other>`, so check the
printed `TARGET_PRODUCT` line and the freshness of `out/target/product/aopc/`.

## Verified state

Verified on 2026-10-08; versions updated 2026-12-18:

- Boots to the launcher on Intel hardware (Meteor Lake, Alder Lake, Kaby Lake R)
  in about 3.5 minutes with Mesa iris GLES 3.2 and no aborts.
- QEMU with virgl provides accelerated rendering, and `./build.sh test` passes.
- KernelSU v3.3.2 is built in; the driver reports 32767 and the manager installs
  as a user app.
- Release files are `android-pc.img`, `android-pc.img.zst`, and their `.sha256`
  checksums.

## Source of truth

The scripts (`tools/*.sh` and `./build.sh`) define how the project actually
behaves. If a document, including this wiki, disagrees with a script, follow the
script and fix the document, recording the correction in [the log](log.md).
