# GApps (LiteGapps)

## Payload

`android_17/vendor/litegapps/` contains LiteGapps
`LiteGapps-nano-x86_64-17.0-20261204-official` (`files/files.tar.xz`,
`x86_64/37/system/{product,system_ext}/`). Its payload is byte-identical to the
earlier `LiteGapps-core-x86_64-17.0-20261001-official.zip`. It uses native
x86_64 GMS libraries (`lib/x86_64/*.so`), so no translator is involved.
`tools/precheck.sh` fails if any APK in the payload contains an `arm64` library.

- Five APK modules are in `PRODUCT_PACKAGES`: `GmsCore` (Play Services),
  `Phonesky` (Play Store), `GoogleServicesFramework`, and the calendar and
  contacts sync adapters. The GSF jar also ships as
  `com.google.android.dialer.support.jar`.
- About 60 XML and jar files are installed through `PRODUCT_COPY_FILES` from
  `product/etc/{permissions,sysconfig,default-permissions,preferred-apps}/`
  (including the required `privapp-permissions-google*`) and
  `system_ext/etc/permissions/*.xml`.
- Product and system_ext fold into `/system`, so the payload maps directly.

## Signing rules

Both directions were verified by building:

- GMS uses `presigned: true` without a `certificate:`, deliberately.
  Setting `certificate: "platform"` makes Soong re-sign with the AOSP key
  (measured: one Google META-INF signature becomes zero), causing
  `signature is invalid`, Finsky `ERR_AUTHENTICATION_FAILED`, and no device
  identifier. Deleting the property fails the build because Soong requires
  exactly one of `certificate`, `presigned`, or `default_dev_cert`
  (`default_dev_cert` uses the AOSP test key and is equally wrong).
- Termux requires `certificate: "platform"`. There are no inter-APK signature
  checks to break, and the platform key lets its shell run as uid 0
  (`vendor/termux/`, `/system/app`, not priv-app; see its `Android.bp` for
  `libtermux-bootstrap.so`, and its sepolicy type `termux_app` lives in
  system_ext `sepolicy/private/` under Treble labeling).
- F-Droid is presigned because store updates require its upstream certificate,
  and it uses `preprocessed: true` because with targetSdk 30 or higher, v2
  signing covers the archive and a Soong repack would invalidate it.

## What AOPC runs

Measured on 2026-12-24. The image ships a baseline, not the versions that end up
running:

| Component | Image payload | AOPC runtime |
|---|---|---|
| Play Services | `GmsCore.apk` 26.26.34, versionCode 262634038, native x86_64 | 26.49.65, versionCode 264965035, arm64 (translated) |
| Play Store | `Phonesky.apk` 52.4.41-31, versionCode 85244130, native x86_64 | 55.1.15-34, versionCode 85511540, arm64 (translated) |

The running copies are user-app updates over the priv-apps
(`pm list packages -f` shows codePath under `/data/app/...`). Play Services
includes Dynamite splits such as `split_AdsDynamite_installtime.apk` and
arm64-v8a libraries.

They are ARM64 because the armed Play Store tells the catalogue the device is an
ARM64 tablet ([doc 39](39-the-play-store-and-the-armed-property-area.md)), so the
store and Play Services update to ARM64 variants. Play Services then runs under
the translator, and its native module crashes: 44 dropbox entries, all for
`com.google.android.gms`, with SIGSEGV in `libtflite_gmscore_jni.so`
(`lowpool[N]`, fault address 0). This happens about once per boot session and
predates the current work ([doc 52](52-the-font-crash-in-system-server.md)).

The Play Store was removed from the identity app list on 2027-01-01
([doc 39](39-the-play-store-and-the-armed-property-area.md)), so it is
unarmed and sees the system's x86_64 ABI list; the effect on the catalogue is
unmeasured until an image built from that change boots.

The native x86_64 Play Services from the image cannot be the active version.
With it active, apps reject it:

```
W GooglePlayServicesUtil: GooglePlayServices not available due to error 9
W GooglePlayServicesUtil: com.google.android.syncadapters.calendar requires the Google Play Store, but it is missing.
E DynamiteModule: Invalid GmsCore APK, remote loading disabled.
```

Error 9 is `SERVICE_VERSION_UPDATE_REQUIRED`: the client library checks the
installed versionCode, and 262634038 is below the floor required by current
apps while 264965035 is above it. The third line shows the same issue from the
other side: an ARM64 app cannot load the x86_64 GMS native Dynamite module.

A newer native x86_64 Play Services would have to come from Google's AOSP
`google_apis` x86_64 emulator image, whose GMS is native x86_64 and current.
LiteGapps does not provide that.

## The newer LiteGapps zip changes nothing

`LiteGapps-nano-x86_64-17.0-20261204-official.zip` (2026-12-04) has a payload
byte-identical to the one already shipped from
`LiteGapps-core-x86_64-17.0-20261001-official.zip`: the same five APKs (sha256
prefixes `5e95132d...`, `e20ddb09...`, `61e2a486...`, `767e4c9a...`,
`ac9a40ac...`), the same `com.google.android.dialer.support.jar`, and the same
42 XMLs. The nano and core flavours differ in the flashable zip's extra modules,
not in the Google apps.

## Uninstalling the update drops the account

`pm uninstall -k --user 0 com.google.android.gms` removes the user update and
leaves the factory version installed, but it also drops the Google account:
the framework's `accounts_ce.db` loses both the row and its token (`accounts`
and `authtokens` have 0 rows), and GMS's own `gservices.db` no longer holds the
account either, so it cannot be restored. `-k` keeps the app's data, not the
account.

The same uninstall leaves the package half-resolved. `pm install-existing`
completes it by re-enabling the update, not the factory version, and GMS then
crash-loops with
`SecurityException: Caller 10069 is not the approved domain verification agent`
and `Scheduling restart of crashed service
com.google.android.gms/.chimera.PersistentApiService`.

A clean reinstall of the update's own APKs fixes both problems:
`adb install-multiple -r -d base.apk <splits>`. After this, GMS runs, the Play
Services checks pass again, and no crash follows.
