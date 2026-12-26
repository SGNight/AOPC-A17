# The GoogleBook recovery images, and what the port takes from them

**What this page is.** The port takes two blobs from Google's own recovery
images: the **Intel translator** (`libhoudini.so` and its 412 arm64 guest
libraries) and the **Widevine CDM**. Both come out of the same Google-signed
disk image, and the port's copies are pinned by digest, so the question
"is the donor still the one Google ships?" has to be answered against a
**specific archive**. This page is the answer for the second archive, and the
route to the blobs inside it.

## The two archives

| | first | second |
|---|---|---|
| archive | `.../ruby-user/16833189/recovery.zip` | `.../ruby-user/17068098/recovery.zip` |
| sha256 | `dff4e338aa085ba0d0288dbf604dd40ac3c0f5eefd9ac8467a6c36df93fa8bd0` | `080aebdb4a0e823b9d3735c7334046cc49cc292fcb73609c34ab4cf377d250f3` |
| size | 7,887,715,849 B | 7,890,521,809 B |
| donor build | `CL3B.260622.286.R2` (16833189), built 2026-11-04 | `CL3B.260622.301.R2` (17068098), built 2026-11-30 |
| the archive member | `android-desktop_signed_recovery_image.bin` | the same, 19,069,493,760 bytes |

The archive is **one ZIP with one member**, and the member is a **GPT disk
image** of the donor — the blobs are not at the front of it. The route is:

```
recovery.zip
  └── android-desktop_signed_recovery_image.bin   (GPT disk image)
        ├── super        LBA 1458176, 12,884,901,888 B   <- the blobs
        ├── ota_recovery_a / ota_recovery_b
        └── boot_a/boot_b, vendor_boot_*, vbmeta_*, metadata, ...
```

`super` holds the logical partitions, and its metadata (`lpdump` in the
tree reads it) puts them in this order:

```
lpdump super.img
  Name: system_a   Extents: 0 .. 2216695   linear super 2048
  Name: vendor_a   Extents: 0 .. 938199    linear super 10827776
  Name: product_a  Extents: 0 .. 3858775   linear super 11767808
  Name: system_ext_a, system_dlkm_a, vendor_dlkm_a
```

Both `system_a` and `vendor_a` are **EROFS**, so they open without root
(`erofsfuse`), and the two the port wants are:

```
dd if=super.img of=system_a.img bs=4M iflag=skip_bytes,count_bytes \
   skip=1048576 count=1133900288
dd if=super.img of=vendor_a.img bs=4M iflag=skip_bytes,count_bytes \
   skip=5543821312 count=480357888
```

* `/system/lib64/libhoudini.so` (and `libtcb.so`, `bin/houdini64`,
  `lib64/arm64/*`) live in **system_a**.
* `/apex/com.google.android.widevine-*.apex` lives in **vendor_a**, and the
  APEX payload is **ext2** — `debugfs -R "rdump / wvpayload"` reads it
  without root, and `erofsfuse` will not.

## The translator did not move

Compared file by file against the first image, the newer one carries the
**same** Intel translator:

| | 16833189 | 17068098 |
|---|---|---|
| `libhoudini.so` | `a252c506ea7435d99839f8ae741908f8c19e2d67a445919146128eabe7fee9cb` | **the same** |
| version string | `version: 17.0.0_z.39885.g` | **the same** |
| Build ID | `2747b95bd407148e139ca403d595f9f954561741` | **the same** |
| `libtcb.so` | `be74e0bd…` | **the same** |
| `bin/houdini64` (vendor bytes) | `fdfc716d…` | **the same** |
| the 412 arm64 guest libraries | — | **all the same** (one exception: `libwebviewchromium_plat_support.so`, which the port patches on purpose — see `tools/fetch-houdini.sh`) |

So **the port's translator donor is still the one Google ships**, and
`tools/houdini-payload.sha256` — the pin that `build.sh` checks — is still
correct. Nothing had to be re-pinned, and `libnb`'s patch table
(`src/patches/houdini_17_39885/`, one file per patch) still matches the
blob it was derived from.

**Not claimed:** that a *newer* Intel translator would not need a new patch
table. It would: the table carries the byte values of the blob it was
derived from, and `libnb/tools/check-patches.py` fails the build if the
blob moves. This image simply does not move it.

## The Widevine CDM moved, and the port's tree was stale

The Widevine side is the other way round: the newer image carries a **newer
CDM**, and the port's copy of the Widevine tree had fallen behind its own
repository — which is how a **latent boot crash** was found.

| | 16833189 | 17068098 |
|---|---|---|
| the APEX | `com.google.android.widevine-15540286.apex` | `com.google.android.widevine-16927999.apex` |
| the CDM service | `5b38711a…`, 20,793,344 B | `ed7d3145…`, 20,744,192 B |
| the donor's `liboemcrypto.so` | `4d1d2e45…`, 134,576 B | `119970e2…`, 134,584 B |
| the other twelve APEX libraries | — | **the same** |
| the VINTF fragment | — | **the same** |

The new CDM has the same `NEEDED` set and the same VINTF fragment, so it is
a drop-in replacement. It is now what the port ships
(`tools/fetch-widevine.sh` is re-pinned to the Widevine repository's
`84b2a596`), and the **AOPC Build Tester** measured it on the port:

```
drm: Widevine: vendor=Google version=20.0.0@CV2A.260601.002.B1 level=L3 (Widevine CDM)
ClearKey: vendor=Google version=14 level=(the plugin refuses the question) (ClearKey CDM)
session Widevine: refused ({"cdmError":7}: ERROR_DRM_NOT_PROVISIONED)
session ClearKey: opened
```

The old build answered `20.0.0@CV2A.260601.002`; the new one answers the
same version with the `.B1` suffix. Still **L3**: the CDM has no device
keybox, and a PC has no secure element for one.

### The crash the three donor libraries bring

The Widevine tree carries three libraries the donor's `/vendor/lib64` has
and the APEX does not: `libdrm.so`, `libhdcp_level_handler.so` and
`libva.so`. The CDM's OEMCrypto `dlopen()`s them, so with them the
**donor's** OEMCrypto loads — and the Intel HDCP path then opens
`/dev/dri/card0`, and Google's own FATAL kills the service when it cannot:

```
F android.hardware.drm-service.widevine-rikers: Failed to open /dev/dri/card0: Permission denied
F libc: Fatal signal 6 (SIGABRT)
```

That is a **configuration** fault, not a fault of the CDM:
`/dev/dri/card0` is `0660 graphics:graphics` and the service runs as user
`media`, so the service needs the `graphics` group and the policy needs
the two `graphics_device` rules. **The Widevine repository already carries
both** — `prebuilts/etc/init/vendor.drm-widevine.rc` and
`sepolicy/hal_drm_widevine.te`.

**The image on the port did not.** The tree carried a *stale* copy of the
Widevine repository: its init rc was from before the `graphics` group was
added, and its image never had the three libraries — so the OEMCrypto could
not load, the CDM used its own built-in L3, and the crash never happened.
**The port was working by accident**, with the donor's OEMCrypto sitting
unused in the tree. Re-staging the tree (the Widevine repository's own
`tools/install-a17.sh` copies it in) brings the rc, the policy and the
libraries together, and the measured result is the panel above: the factory
registers, the service stays up, and the CDM reaches the L1 attempt and falls
back to L3 on its own.

## What is in the tree now

| what | where | pin |
|---|---|---|
| the translator payload (138 MB, 424 files) | `android_17/device/aopc/aopc/houdini/` | `tools/houdini-payload.sha256` (unchanged — the blob did not move) |
| the Widevine tree (~25 MB) | `android_17/vendor/google/proprietary/widevine-prebuilt/` (fetched, not tracked) | `tools/fetch-widevine.sh` → `84b2a596e8d087d94c07bdf33efffe57d0ef95a9` |
| the donor's OEMCrypto and its three libraries | in the Widevine tree, `prebuilts/lib64/rikers/` | the Widevine repository's own `PROVENANCE.md` |

Both trees are **fetched, not tracked**: the Widevine repository is Google's
proprietary payload and is not cleared for redistribution, and the translator
is Intel's.

**Not claimed:** that the rest of the donor's `vendor_a` could be pulled in.
It cannot: the donor's `/vendor/lib64` carries 461 libraries built for the
donor board (its camera provider, its Intel NPU service, its Wi-Fi and radio
stack), and all 67 libraries the port and the donor have in common differ
byte for byte, because they are two different builds of the same sources for
two different devices. The Widevine CDM is the one Google product in there
that is board-independent, and that is the one that was taken.

## The working copy

The archive, the new APEX and the old one are kept together in
`~/Downloads/GoogleBook_Recovery/`:

```
recovery-17068098.zip                       7,890,521,809 B
recovery-17068098.zip.sha256                the digest above
com.google.android.widevine-16927999.apex   25,124,864 B  (the new one)
com.google.android.widevine-15540286.apex   25,169,920 B  (the old one)
system_a_houdini.tar                        the translator payload
```
