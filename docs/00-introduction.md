# 00 — Introduction

## What this is

`AOPC` -- the `SGNight/AOPC-A17` repository -- is a **~2 MB port layer** that
runs native **Android 17
(Trunk Staging)** on bare-metal x86_64 PCs — real hardware with Intel iGPU or
AMD graphics. It is not Cuttlefish, not the emulator, not Android-x86.

Neither upstream tree is committed. `./build.sh sync` fetches:

- **AOSP** into `android_17/` (~350 GB, 1084 projects pinned to exact SHAs in
  `manifests/aosp-android17-pinned.xml`).
- **Mainline Linux** into `linux/` (tag `5e357b17c0c27529e0b1b9f1cf9abac3050b4d6f` = **v7.3.11**, plus
  the 21 kernel patches from `patches/linux/`).

Everything the port adds lives in `android_17/device/aopc/`,
`android_17/vendor/{litegapps,termux,x86/*}`, `patches/`, `tools/`,
`config/`, `firmware/`, `docs/`, `manifests/`, and these pages. The third-party
**binaries** are not in this list: since 2026-10-13 `tools/fetch-apps.sh`
downloads them, pinned by version + sha256, as part of `build.sh android`.

## Lunch target

**`aopc-trunk_staging-userdebug`** — always. A wrong
`ANDROID_TARGET` still succeeds and writes into
`out/target/product/<other>`; check the `TARGET_PRODUCT` line and the
freshness of `out/target/product/aopc/`.

## Verified state (2026-10-08; versions updated 2026-12-18)

- Boots to Launcher on Intel hardware (Meteor Lake, Alder Lake, Kaby Lake R):
  `sys.boot_completed` in ~3.5 min, Mesa iris GLES 3.2, zero aborts.
- QEMU with virgl: host-accelerated rendering, `./build.sh test` green.
- KernelSU v3.3.2 built in, driver reports 32767; manager installs as a user app.
- Release artefacts: `android-pc.img` + `android-pc.img.zst` (+ `.sha256`).

## Rule zero

The scripts (`tools/*.sh`, `./build.sh`) are the executable truth. When any
doc — including this wiki — contradicts them, the scripts win and the doc gets
fixed ([log](log.md) the correction).
