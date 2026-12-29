# Third-party apps and original signatures

Third-party APKs keep their upstream signatures so they can update
themselves. Re-signing freezes them at AOPC's snapshot and breaks updates.

## User apps on the preload path

Changed on 2026-11-14: AuroraStore, mpv, DuckDuckGo, F-Droid, LibreTube, and
Termux are user apps. Previously they were `android_app_import` modules in
`product/app` (Termux in `system/app`), which made them system apps that the
user could not uninstall, and Soong repacked and re-signed the archives, which
required `presigned: true, preprocessed: true`. The request was for apps
installed from outside the platform to be ordinary removable user apps.

They now use the same path as KernelSU and MaterialFiles: one `prebuilt_etc`
file module per app (`XXX.preload` to `/vendor/etc/preload/XXX.apk`,
byte-identical) plus a `pm install` from `aopc_preload.sh`. Nothing repacks the
archive, so every app keeps its upstream certificate and can update in place.

Consequences:

- Default-permission files no longer reach them.
  `DefaultPermissionGrantPolicy.parseExceptions` skips any package without the
  SYSTEM flag, so `permissions/aopc-default-permissions.xml` lost its Aurora,
  F-Droid, and LibreTube rows. Those grants moved to `aopc_preload.sh`, where
  MaterialFiles' grants already were.
- The browser role moved from the image to runtime. `preferred-apps/pc.xml`
  used to name DuckDuckGo as the default browser, but AOSP's preferred-apps
  reader (`Settings.applyDefaultPreferredActivityLPw`) accepts only a system app
  as preferred. A third-party match counts as `haveNonSys` and the preference is
  dropped silently, causing a chooser for every http(s) link. The browser role
  (`cmd role add-role-holder android.app.role.BROWSER`) accepts any app with an
  exported VIEW+BROWSABLE activity, so `aopc_preload.sh` sets it after install.
  `BrowserRoleBehavior.grantAsUser` grants location permissions only to a
  system package, so DuckDuckGo's location grant is also explicit in the script.
- Termux lost the platform signature and the shell still works. It was
  platform-signed with `certificate: "platform"`, which gave it the `termux_app`
  SELinux domain and the signature-level permissions `WRITE_SECURE_SETTINGS`,
  `DUMP`, and `READ_LOGS`. As a user app it keeps its own upstream signature,
  and the `seapp_contexts` entry now matches the package name alone
  (`user=_app name=com.termux domain=termux_app`). Without that, it would use
  `untrusted_app`, which has no W^X exec exemption, and Termux would install but
  fail to start a shell (termux/termux-app#2445). The AppOps it previously held
  by signature (`MANAGE_EXTERNAL_STORAGE`, `SYSTEM_ALERT_WINDOW`,
  `REQUEST_INSTALL_PACKAGES`, `GET_USAGE_STATS`) are set by the script.
  `WRITE_SECURE_SETTINGS`, `DUMP`, and `READ_LOGS` cannot be granted to a
  non-platform-signed app; they only mattered for a non-root Termux shell, and
  the image ships KernelSU.
- Termux native libraries need no hand-copying. The APK declares
  `android:extractNativeLibs="true"`, so PackageManager extracts
  `lib/x86_64/*.so` during install. A system app never received that extraction,
  which was the reason for copying into `system/app/Termux/lib/x86_64/`.
- The seed and preload scripts are ordered. `aopc_seed.sh` seeds the Termux
  prefix and `aopc_preload.sh` installs the app, both on
  `sys.boot_completed=1`, so the seed waits for the app. It waits for the app's
  data directory, not its `files/` subdirectory: installd creates an app data
  directory with only `cache/` and `code_cache/`, and `files/` appears when the
  app first runs. On a fresh install, waiting for `files/` always ran the full
  120 seconds, seeded nothing, and delayed Mesa/drirc setup by the same two
  minutes. The seed now creates `files/` itself with the app uid and mode
  `0700`, reads the "user uninstalled it" marker from
  `/data/local/tmp/aopc-preload`, and runs that block at the end of the script.
  Measured on 2026-11-14: `created /data/data/com.termux/files for uid 10132`,
  then `seeded Termux prefix (uid 10132)` six seconds later, with an 841744-byte
  `bash`, a 20640-byte ELF `libandroid-support.so`, and the `SYMLINKS.txt` links.
- The upstream signature also fixed the broken installer. The seeder existed
  because the platform-signed, repacked Termux shipped a misaligned bootstrap zip
  with a roughly 150 KB garbage `libandroid-support.so` and
  `CANNOT LINK EXECUTABLE ".../usr/bin/bash"`. With the upstream APK, the app's
  own installer lays down a correct 20480-byte ELF shim, so
  `termux_prefix_valid` passes on the app's own prefix and the seed is now a
  repair path.
- The `termux_app` domain is currently inert. No app process makes an SELinux
  domain transition: every app runs in `u:r:zygote:s0`, including SystemUI,
  Settings, Launcher3, Termux, and AOPC's privileged keymapper, while `init`,
  `system_server`, and `surfaceflinger` have their own domains. The AVC log has
  849 `scontext=u:r:zygote` denials and no `platform_app`, `untrusted_app`, or
  `termux_app` denials. The causes: system_ext's `system_ext_seapp_contexts`
  carries only AOPC's two entries (203 bytes) beside the platform's
  `plat_seapp_contexts` (4938 bytes), and the runtime prefers the system_ext
  file; and there is no `mac_permissions.xml` on AOPC, so no app gets an
  `seinfo` and platform `seinfo=platform` entries cannot match. SELinux is
  permissive on the kernel command line (`permissive=1` in AVC lines). The
  `termux_app` entry and W^X exemption remain useful if those conditions change.

The specific apps:

- F-Droid 2.0.2 (`2000052`) is the free-software store; LibreTube 32.1 (`v32.1`)
  is the Piped video client. Both were dropped on 2026-10-13 and reinstated on
  2026-11-05. LibreTube has no `lib/` directory, which is why
  `tools/fetch-apps.sh` lists it in `NO_JNI`; otherwise the `lib/x86_64` check
  would reject a valid artifact. Neither is a priv-app, because that would grant
  `INSTALL_PACKAGES` and platform privilege to a third-party certificate.
- DuckDuckGo 5.295.3 (F-Droid `52953000`, 181 MB universal) is the default
  browser. GitHub's Play build is arm64-only, so F-Droid is the only source with
  x86_64 code. The universal build is intentional: stripping the three ARM ABIs
  would require re-signing and break F-Droid's hash chain.
- Removed and no longer on the image: CpuInfo (2026-10-08, with the preload
  work), SmartDock (2026-10-11, with the launcher it served), and WebLibre
  (2026-10-13, the former `pc.xml` default browser).

## Sideload-only apps

KernelSU manager v3.3.2/32767 and MaterialFiles 1.7.5/40 are sideload-only
because their JNI libraries are deflated, making a normal system install
impossible. Each keeps its `Android.bp` and README in
`vendor/x86/{kernelsu,materialfiles}/`; the APK is fetched by
`tools/fetch-apps.sh` and not committed. Verified blockers on hardware on
2026-10-07:

1. Soong rejects `presigned` with deflated JNI; `check_prebuilt_presigned_apk.py`
   requires stored, page-aligned libraries.
2. `presigned + preprocessed: false` is a build error for targetSdk 30 or
   higher.
3. Hand-stripping v2 leaves a v1-only APK that PackageManager rejects with
   `Failed to scan ... No APK Signature Scheme v2 signature`.
4. The KernelSU manager can never be a system app because the throne tracker
   only scans `/data/app/.../base.apk` ([KernelSU](04-kernelsu.md)).

## Vendor preload

The eight preloaded apps are KernelSU manager, MaterialFiles, Termux,
AuroraStore, F-Droid, LibreTube, DuckDuckGo, and mpv.

They ship as opaque data, not packages: one `prebuilt_etc` file module per app
(`XXX.preload` to `/vendor/etc/preload/XXX.apk`, byte-identical). APKs are
banned from `PRODUCT_COPY_FILES` by the kati prebuilt-APK rule, which does not
apply to Soong file modules. `aopc_preload.sh` (`/system_ext/bin`,
`aopc-preload` service, shell domain, started on `sys.boot_completed=1`) runs
`pm install` for missing packages. Markers in `/data/local/tmp/aopc-preload/`
make a user uninstall persist while a userdata wipe reinstalls, and each marker
holds the md5 of the installed APK so a new APK in the image replaces an old
one.

Version-awareness was added on 2026-10-13. A marker whose md5 differs from the
on-disk APK triggers `pm install -r`, so bumping a pin in
`tools/fetch-apps.sh` reaches an already-flashed device. A failed upgrade leaves
the marker stale on purpose so the next boot retries, and logs
`preload upgrade failed for <pkg>: installed copy not replaced, retrying next
boot`. The script does not parse pm's reason; without the log line a manager
stuck at the wrong version would be invisible.

Removed apps are uninstalled, not just dropped. The same script runs
`pm uninstall eu.weblibre.gecko` on every boot and clears its marker. An AOPC
installation flashed before 2026-10-13 still has WebLibre in `/data/app`, where it answers
http(s) VIEW queries. With DuckDuckGo in `pc.xml` and a third handler present,
the browser set becomes a superset of the file, `PreferredComponent.isSuperset()`
fails, ComputerEngine drops the preferred filter, and links open a chooser. This
is a no-op on AOPC systems where WebLibre was never installed.

## Artifacts are fetched

Since 2026-10-13 no `.apk`, `.jar`, or `.zip` is tracked in the repository
(`git ls-files | grep -cE '\.(apk|jar|zip)$'` returns 0). About 350 MB of
binaries are downloaded by `tools/fetch-apps.sh`, which holds the canonical pin
table (version, URL, sha256). `build.sh android` runs it before
`stage-aopcui.sh`, so a cold cache needs network. Each `Android.bp` quotes the
sha256 it was built against. Full behavior is in [building](02-building.md).

## Historical app integration record

The old `android_app_import` template required all of these properties:

- `presigned: true`: keep the upstream certificate or self-updates break.
- `preprocessed: true`: targetSdk 30 or higher uses v2 signing, and any repack
  (including zipalign) invalidates it. Soong installs byte for byte.
- `dex_preopt: { enabled: false }`: signed prebuilts need no pre-opt.
- `product_specific: true`: bundled software goes to `product/app`, not system
  or vendor.
- `optional_uses_libs` matching `aapt2 dump badging |
  grep uses-library-not-required`, or Soong's `manifest_check` fails.

Early provenance for apps from 2026-10-08:

| App | Package | Version | sha256 prefix | Signing |
|---|---|---|---|---|
| AuroraStore nightly | `com.aurora.store.nightly` | 76 (4.8.4-66ec0f3e2) | `389e24cd...02dfe14` | upstream nightly key |
| SmartDock | `cu.axel.smartdock` | 1150 (1.15.0) | `c7c32314...b02ea` | F-Droid repro key |
| TermOne Plus | `com.termoneplus` | 570 (5.7.0/X) | `fc0ab7c7...8cd9ff` | F-Droid repro key `DE:79:86:A7:...:44:8B`, `CN=FDroid, O=fdroid.org`, valid to 2046-10-30 |

All three shipped `lib/x86_64/*.so` and targetSdk 30 or higher. SmartDock was
removed on 2026-10-11 and TermOne Plus never shipped. AuroraStore, mpv,
DuckDuckGo, F-Droid, LibreTube, and Termux moved to the user-app preload path on
2026-11-14.

Explicit non-goals:

- No priv-app and no allowlist for third-party apps. Elevating a terminal to
  priv-app for one debug permission widens platform privilege for no feature.
- No re-signing. Termux's `certificate: "platform"` was temporary until
  2026-11-14 and is no longer used.
- No `PRODUCT_COPY_FILES` for APKs; the build rejects them there.
