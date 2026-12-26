# 07 — GApps (LiteGapps)

## Payload

`android_17/vendor/litegapps/`: LiteGapps
(`LiteGapps-nano-x86_64-17.0-20261204-official` → `files/files.tar.xz` →
`x86_64/37/system/{product,system_ext}/`, byte-identical to the earlier
`LiteGapps-core-x86_64-17.0-20261001-official.zip` payload). **Native x86_64**
GMS (`lib/x86_64/*.so`) — no translator involved. `tools/precheck.sh` fails
if any APK in the payload carries an `arm64` library.

- 5 APK modules in `PRODUCT_PACKAGES`: `GmsCore` (Play Services), `Phonesky`
  (Play Store), `GoogleServicesFramework` + calendar/contacts sync adapters
  (GSF jar also ships as `com.google.android.dialer.support.jar`).
- ~60 XMLs/jar via `PRODUCT_COPY_FILES`: `product/etc/{permissions,sysconfig,
  default-permissions,preferred-apps}/` (incl. `privapp-permissions-google*`
  — required) + `system_ext/etc/permissions/*.xml`.
- product + system_ext fold into `/system`, so the payload maps 1:1.

## The signing rules (both directions verified by building)

- **GMS: `presigned: true`, NO `certificate:` — deliberate.** `certificate:
  "platform"` makes Soong re-sign with the AOSP key (measured: 1 Google
  META-INF sig → 0) → `signature is invalid`, Finsky
  `ERR_AUTHENTICATION_FAILED`, no device identifier. Deleting the property
  fails the build — Soong enforces exactly one of `certificate | presigned |
  default_dev_cert` (`default_dev_cert` = AOSP test key, equally wrong).
- **Termux is the opposite:** `certificate: "platform"` REQUIRED. No
  inter-APK signature checks to break, and the platform key is what makes its
  shell run as uid 0 (`vendor/termux/`, `/system/app` — NOT priv-app, see its
  Android.bp for the `libtermux-bootstrap.so` rationale; sepolicy type
  `termux_app` lives in system_ext `sepolicy/private/` per Treble labeling).
- **F-Droid is presigned** (must keep its upstream cert or store updates stop
  installing) + `preprocessed: true` (targetSdk ≥ 30: v2 covers the archive,
  Soong repack would wreck it).


## What the port actually runs (2026-12-24)

The image ships the **floor**, not the ceiling. Measured on the port:

| what | the image (this zip's payload) | what the port runs |
|---|---|---|
| Play Services | `GmsCore.apk` **26.26.34**, versionCode **262634038**, native x86_64 | **26.49.65**, versionCode **264965035**, **arm64** (translated) |
| Play Store | `Phonesky.apk` **52.4.41-31**, versionCode **85244130**, native x86_64 | **55.1.15-34**, versionCode **85511540**, **arm64** (translated) |

The port's copies are **user-app updates over the priv-apps** — `pm list packages -f`
puts the codePath under `/data/app/…` — and the Play Services arrives with the
Dynamite splits (`split_AdsDynamite_installtime.apk`, …) and **arm64-v8a** libraries.

**Why they are ARM64.** The **armed** Play Store tells the catalogue the device is an
ARM64 tablet (docs/39), so the store's own update, and the Play Services update it
pulls, are the ARM64 variants. That Play Services runs under the translator, and its
native module crashes: **44 dropbox entries, every one of them
`com.google.android.gms`, SIGSEGV in `libtflite_gmscore_jni.so`** (`lowpool[N]`,
fault addr 0) — about one per boot session, and pre-existing (docs/52).

**The image's build cannot be the active one.** With the native x86_64 Play Services
in charge, the port's own apps reject it:

```
W GooglePlayServicesUtil: GooglePlayServices not available due to error 9
W GooglePlayServicesUtil: com.google.android.syncadapters.calendar requires the Google Play Store, but it is missing.
E DynamiteModule: Invalid GmsCore APK, remote loading disabled.
```

**Error 9** is `SERVICE_VERSION_UPDATE_REQUIRED`: the client library checks the
installed Play Services' **versionCode**, and `262634038` is below the floor the
current apps carry, while `264965035` is above it. The third line is the same fact
from the other side — an **ARM64** app cannot load the x86_64 GMS's native Dynamite
module.

A newer **native** x86_64 Play Services would have to come from Google's own AOSP
`google_apis` x86_64 emulator image (the emulator's GMS is native x86_64 and
current). A LiteGapps release is not that.

## The newer LiteGapps zip changes nothing

`LiteGapps-nano-x86_64-17.0-20261204-official.zip` (2026-12-04) carries a payload
that is **byte-identical** to the one the image already ships (from
`LiteGapps-core-x86_64-17.0-20261001-official.zip`): the same five APKs (sha256
`5e95132d…`, `e20ddb09…`, `61e2a486…`, `767e4c9a…`, `ac9a40ac…`), the same
`com.google.android.dialer.support.jar`, and the same **42** XMLs. The "nano" and
the "core" flavour differ in the flashable zip's extra modules, not in the Google
apps.

## The trap: uninstalling the update drops the account

`pm uninstall -k --user 0 com.google.android.gms` removes the **update** for the
user and leaves the factory version behind — but it also **drops the Google account**:
the framework's `accounts_ce.db` loses the row *and* its token (`accounts` 0 rows,
`authtokens` 0 rows), and the GMS's own store (`gservices.db`) no longer holds the
account either, so **there is nothing to restore**. `-k` keeps the app's data; it
does not keep the account.

The same uninstall leaves the package half-resolved: `pm install-existing` completes
it, but by re-enabling the **update**, not the factory version — and the GMS then
crash-looped (`SecurityException: Caller 10069 is not the approved domain
verification agent` → `Scheduling restart of crashed service
com.google.android.gms/.chimera.PersistentApiService`).

What fixes both is a **clean reinstall** of the update's own APKs:
`adb install-multiple -r -d base.apk <splits>`. Measured on the port: the GMS runs,
the apps' Play Services checks pass again, and no crash follows.
