# GoogleBook recovery images: translator and Widevine donors

AOPC takes two blobs from Google's own recovery images for the GoogleBook: the
Intel translator (`libhoudini.so` and its 412 arm64 guest libraries) and the
Widevine CDM. Both come from the same Google-signed disk image, and AOPC's
copies are pinned by digest, so determining whether the donor still matches
Google's current build requires checking a specific archive. This page covers
the second archive and how to extract the blobs from it.

## The two archives

| | First | Second |
|---|---|---|
| Archive | `.../ruby-user/16833189/recovery.zip` | `.../ruby-user/17068098/recovery.zip` |
| SHA-256 | `dff4e338aa085ba0d0288dbf604dd40ac3c0f5eefd9ac8467a6c36df93fa8bd0` | `080aebdb4a0e823b9d3735c7334046cc49cc292fcb73609c34ab4cf377d250f3` |
| Size | 7,887,715,849 B | 7,890,521,809 B |
| Donor build | `CL3B.260622.286.R2` (16833189), built 2026-11-04 | `CL3B.260622.301.R2` (17068098), built 2026-11-30 |
| Archive member | `android-desktop_signed_recovery_image.bin` | Same, 19,069,493,760 bytes |

The archive is a ZIP with one member, a GPT disk image of the donor; the blobs
are not at the start of it. Layout:

```
recovery.zip
  └── android-desktop_signed_recovery_image.bin   (GPT disk image)
        ├── super        LBA 1458176, 12,884,901,888 B   <- the blobs
        ├── ota_recovery_a / ota_recovery_b
        └── boot_a/boot_b, vendor_boot_*, vbmeta_*, metadata, ...
```

`super` holds the logical partitions. `lpdump` from the tree reads its
metadata:

```
lpdump super.img
  Name: system_a   Extents: 0 .. 2216695   linear super 2048
  Name: vendor_a   Extents: 0 .. 938199    linear super 10827776
  Name: product_a  Extents: 0 .. 3858775   linear super 11767808
  Name: system_ext_a, system_dlkm_a, vendor_dlkm_a
```

Both `system_a` and `vendor_a` are EROFS, so they open without root
(`erofsfuse`). Extract them with:

```
dd if=super.img of=system_a.img bs=4M iflag=skip_bytes,count_bytes \
   skip=1048576 count=1133900288
dd if=super.img of=vendor_a.img bs=4M iflag=skip_bytes,count_bytes \
   skip=5543821312 count=480357888
```

- `/system/lib64/libhoudini.so` (and `libtcb.so`, `bin/houdini64`,
  `lib64/arm64/*`) are in `system_a`.
- `/apex/com.google.android.widevine-*.apex` is in `vendor_a`. The APEX payload
  is ext2; `debugfs -R "rdump / wvpayload"` reads it without root, while
  `erofsfuse` does not.

## Translator unchanged

Compared file by file with the first image, the newer image carries the same
Intel translator:

| | 16833189 | 17068098 |
|---|---|---|
| `libhoudini.so` | `a252c506ea7435d99839f8ae741908f8c19e2d67a445919146128eabe7fee9cb` | Same |
| Version string | `version: 17.0.0_z.39885.g` | Same |
| Build ID | `2747b95bd407148e139ca403d595f9f954561741` | Same |
| `libtcb.so` | `be74e0bd…` | Same |
| `bin/houdini64` (vendor bytes) | `fdfc716d…` | Same |
| 412 arm64 guest libraries | - | All same, except `libwebviewchromium_plat_support.so`, which AOPC patches on purpose (see `tools/fetch-houdini.sh`) |

AOPC's translator donor is still what Google ships, and
`tools/houdini-payload.sha256`, which `build.sh` checks, remains correct.
Nothing needed re-pinning, and `libnb`'s patch table
(`src/patches/houdini_17_39885/`, one file per patch) still matches the blob it
was derived from.

A newer Intel translator would likely need a new patch table: the table carries
byte values from the blob it was derived from, and `libnb/tools/check-patches.py`
fails the build if the blob changes. This image does not change it.

## Widevine CDM updated; tree was stale

The newer image carries a newer CDM. AOPC's copy of the Widevine tree had
fallen behind its upstream repository while still shipping an older CDM, which
hid a latent boot crash.

| | 16833189 | 17068098 |
|---|---|---|
| APEX | `com.google.android.widevine-15540286.apex` | `com.google.android.widevine-16927999.apex` |
| CDM service | `5b38711a…`, 20,793,344 B | `ed7d3145…`, 20,744,192 B |
| Donor's `liboemcrypto.so` | `4d1d2e45…`, 134,576 B | `119970e2…`, 134,584 B |
| Other twelve APEX libraries | - | Same |
| VINTF fragment | - | Same |

The new CDM has the same `NEEDED` set and VINTF fragment, so it is a drop-in
replacement. AOPC ships it now; `tools/fetch-widevine.sh` is re-pinned to the
Widevine repository's `84b2a596`. The AOPC Build Tester measured it:

```
drm: Widevine: vendor=Google version=20.0.0@CV2A.260601.002.B1 level=L3 (Widevine CDM)
ClearKey: vendor=Google version=14 level=(the plugin refuses the question) (ClearKey CDM)
session Widevine: refused ({"cdmError":7}: ERROR_DRM_NOT_PROVISIONED)
session ClearKey: opened
```

The old build reported `20.0.0@CV2A.260601.002`; the new one reports the same
version with the `.B1` suffix. It remains L3: the CDM has no hardware keybox, and
a PC has no secure element for one.

### Crash caused by three donor libraries

The Widevine tree carries three libraries present in the donor's
`/vendor/lib64` but not in the APEX: `libdrm.so`, `libhdcp_level_handler.so`
and `libva.so`. The CDM's OEMCrypto `dlopen()`s them. With them present, the
donor's OEMCrypto loads, then the Intel HDCP path opens `/dev/dri/card0`, and
Google's FATAL aborts the service when it cannot:

```
F android.hardware.drm-service.widevine-rikers: Failed to open /dev/dri/card0: Permission denied
F libc: Fatal signal 6 (SIGABRT)
```

That is a configuration fault, not a CDM fault: `/dev/dri/card0` is
`0660 graphics:graphics` and the service runs as user `media`, so the service
needs the `graphics` group and the policy needs the two `graphics_device` rules.
The Widevine repository includes both:
`prebuilts/etc/init/vendor.drm-widevine.rc` and
`sepolicy/hal_drm_widevine.te`.

AOPC's image did not. Its tree carried a stale copy of the Widevine repository:
the init rc predated the `graphics` group, and the image never included the
three libraries. OEMCrypto could not load, the CDM used its built-in L3, and
the crash never occurred. AOPC worked by accident while the donor's OEMCrypto
sat unused. Re-staging the tree with the Widevine repository's own
`tools/install-a17.sh` brings the rc, policy and libraries together. The
measured result is the panel above: the factory registers, the service stays
up, and the CDM attempts L1 and falls back to L3 on its own.

## Current tree state

| What | Location | Pin |
|---|---|---|
| Translator payload (138 MB, 424 files) | `android_17/device/aopc/aopc/houdini/` | `tools/houdini-payload.sha256` (unchanged; blob did not move) |
| Widevine tree (~25 MB) | `android_17/vendor/google/proprietary/widevine-prebuilt/` (fetched, not tracked) | `tools/fetch-widevine.sh` → `84b2a596e8d087d94c07bdf33efffe57d0ef95a9` |
| Donor OEMCrypto and its three libraries | Widevine tree, `prebuilts/lib64/rikers/` | Widevine repository's `PROVENANCE.md` |

Both trees are fetched, not tracked: the Widevine repository is Google's
proprietary payload and not cleared for redistribution, and the translator is
Intel's.

Not claimed: that the rest of the donor's `vendor_a` could be used. It cannot.
The donor's `/vendor/lib64` carries 461 libraries built for the donor board
(camera provider, Intel NPU service, WiFi and radio stack), and all 67
libraries AOPC and the donor share differ byte for byte because they are
different builds of the same sources for different hardware. The Widevine CDM
is the one Google component there that is board-independent, and that is the
one taken.

## Local working copy

The archive, new APEX and old APEX are kept together in
`~/Downloads/GoogleBook_Recovery/`:

```
recovery-17068098.zip                       7,890,521,809 B
recovery-17068098.zip.sha256                the digest above
com.google.android.widevine-16927999.apex   25,124,864 B  (the new one)
com.google.android.widevine-15540286.apex   25,169,920 B  (the old one)
system_a_houdini.tar                        the translator payload
```
