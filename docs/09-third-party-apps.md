# 09 — Third-party apps and the original-signature policy

Project rule: third-party APKs keep their **upstream signatures** so they
self-update. Re-signing freezes them at our snapshot and breaks updates.
Two install forms follow from what each APK ships:

## User apps on the preload path (changed 2026-11-14)

**AuroraStore, Mpv, DuckDuckGo, F-Droid, LibreTube and Termux are user apps
now.** They used to be `android_app_import` modules in `product/app` (Termux in
`system/app`), which made them **system apps**: the user could not uninstall
any of them, and installing them as system apps meant Soong repacked and
re-signed the archive, which is what `presigned: true, preprocessed: true` was
for. The owner asked for the apps that are installed from outside the platform
to be ordinary user apps the user can remove.

They now ride the same path as KernelSU and MaterialFiles: one `prebuilt_etc`
file module per app (`XXX.preload` → `/vendor/etc/preload/XXX.apk`,
byte-identical) plus a `pm install` from `aopc_preload.sh`. Nothing repacks
the archive, so **each app keeps its own upstream certificate** — which is
better than the old system install, not merely different: the apps can update
themselves in place again.

Consequences worth knowing:

- **The default-permissions file no longer reaches them.**
  `DefaultPermissionGrantPolicy.parseExceptions` skips any package without the
  SYSTEM flag, so `permissions/aopc-default-permissions.xml` lost its Aurora,
  F-Droid and LibreTube rows; the grants moved to `aopc_preload.sh`, which is
  where MaterialFiles' always were.
- **The browser role moved from the image to the runtime.**
  `preferred-apps/pc.xml` used to name DuckDuckGo as the default browser, but
  AOSP's preferred-apps reader (`Settings.applyDefaultPreferredActivityLPw`)
  only accepts a **system** app as the preferred component — a third-party
  match is counted as `haveNonSys` and the preference is dropped silently,
  which puts a chooser in front of every http(s) link. The **browser role**
  (`cmd role add-role-holder android.app.role.BROWSER`) accepts any app with
  an exported VIEW+BROWSABLE activity, so `aopc_preload.sh` sets it after the
  install. `BrowserRoleBehavior.grantAsUser` grants the browser's location
  permissions to a **system** package only, so DuckDuckGo's location grant is
  explicit in the script too.
- **Termux lost the platform signature, and the shell still works.**
  It was platform-signed (`certificate: "platform"`), which is what gave it
  the `termux_app` SELinux domain and the signature-level permissions
  `WRITE_SECURE_SETTINGS`, `DUMP` and `READ_LOGS`. As a user app it keeps
  **its own** upstream signature, so the `seapp_contexts` entry now matches on
  the package name alone (`user=_app name=com.termux domain=termux_app`) —
  without that the app would fall into `untrusted_app`, which has **no** W^X
  exec exemption, and Termux would install and never start a shell
  (termux/termux-app#2445). The appops it used to hold by signature
  (`MANAGE_EXTERNAL_STORAGE`, `SYSTEM_ALERT_WINDOW`, `REQUEST_INSTALL_PACKAGES`,
  `GET_USAGE_STATS`) are set by the script. `WRITE_SECURE_SETTINGS`, `DUMP` and
  `READ_LOGS` cannot be granted to a non-platform-signed app at all; they only
  mattered for a Termux shell that is not root, and this image ships KernelSU.
- **Termux's native libraries need no hand-copying any more.** The APK
  declares `android:extractNativeLibs="true"`, so PackageManager extracts
  `lib/x86_64/*.so` at install time. A system app never got that, which is
  what the copy into `system/app/Termux/lib/x86_64/` was for.
- **The first boot needed the two scripts sequenced.** `aopc_seed.sh` seeds
  the Termux prefix and `aopc_preload.sh` installs the app, and both start on
  `sys.boot_completed=1`, so the seed waits for the app to appear. It waits for
  the app's **data directory**, not for its `files/` subdir: **installd creates
  the app data dir with `cache/` and `code_cache/` only** (every app's data dir
  on this port holds exactly those two), and `files/` appears when the app
  itself first runs — so on a fresh install the old wait for `files/` could
  never end early, ran its full 120 s, seeded nothing and delayed the
  mesa/drirc setup behind it by the same two minutes. The seed creates
  `files/` itself now (app uid, `0700`), reads the "the user uninstalled it"
  marker from `aopc_preload.sh`'s own directory (`/data/local/tmp/aopc-preload`
  — the seed used to look in its own `/data/local/tmp/aopc-seed`), and the whole
  block sits at the **end** of the script so the wait cannot delay the rest of
  the seeding. Measured on the port 2026-11-14: `created /data/data/com.termux/files for uid 10132`,
  then `seeded Termux prefix (uid 10132)` six seconds later, a 841 744-byte
  `bash`, a 20 640-byte ELF `libandroid-support.so` and the `SYMLINKS.txt`
  links.
- **The upstream signature also fixed the old broken-installer story.** The
  seeder existed because the **platform-signed, repacked** Termux shipped a
  misaligned bootstrap zip: a ~150 KB garbage `libandroid-support.so` and
  `CANNOT LINK EXECUTABLE ".../usr/bin/bash"`. With the upstream apk the app's
  own installer lays down a **correct 20 480-byte ELF shim** (measured), so
  `termux_prefix_valid` passes on the app's own prefix and the seed is now a
  repair path rather than a workaround.
- **The `termux_app` domain is inert on this port today.** No app process makes
  an SELinux domain transition at all: every app runs in `u:r:zygote:s0`
  (SystemUI, Settings, launcher3, Termux and the port's own privileged
  keymapper alike) while `init`, `system_server` and `surfaceflinger` have
  their own domains, and the avc log holds 849 `scontext=u:r:zygote` denials
  and no `platform_app`/`untrusted_app`/`termux_app` at all. The two causes:
  `/system_ext/etc/selinux/system_ext_seapp_contexts` carries **only the
  port's two entries** (203 bytes) beside the platform's `plat_seapp_contexts`
  (4938 bytes, the tree's file with the `neverallow` lines stripped) and the
  runtime prefers the system_ext one, and there is **no `mac_permissions.xml`**
  on the device, so no app is given an `seinfo` and the platform's
  `seinfo=platform` entries cannot match either. The port lives with it
  because SELinux is permissive on the kernel command line (`permissive=1` in
  the avc lines). The `termux_app` entry and its W^X exemption are still the
  right thing to have; they are simply not in the path today.

**F-Droid** (2.0.2, `2000052`) is the free-software store and **LibreTube**
(32.1, v32.1) the Piped video client; both were reinstated 2026-11-05 after
being dropped 2026-10-13. LibreTube has **no `lib/` directory at all**, which
is why `tools/fetch-apps.sh` names it in `NO_JNI` — the `lib/x86_64` check
would otherwise refuse a correct artifact. Neither is priv-app: that would buy
`INSTALL_PACKAGES` (silent installs) at the cost of platform privilege for a
third-party certificate — see section 10.4, still the rule.

**DuckDuckGo** (5.295.3, F-Droid `52953000`, 181 MB universal) is the default
browser. F-Droid's build specifically: GitHub publishes an **arm64-only** Play
build, so F-Droid is the sole source carrying x86_64 code. Universal is
deliberate: stripping the three ARM ABIs would mean re-signing, which breaks
F-Droid's hash chain for no gain on this device.

Removed, and no longer on the image: CpuInfo (2026-10-08, with the preload
work), SmartDock (2026-10-11, with the launcher it served), WebLibre
(2026-10-13 — the `pc.xml` default browser until DuckDuckGo took the slot).
F-Droid and LibreTube were dropped the same day and **reinstated 2026-11-05** on
request, with the pins, grants and AppOps listed above.

## Sideload-only (deflated JNI — a system install is impossible)

KernelSU manager v3.3.2/32767, MaterialFiles 1.7.5/40.
Each keeps its `Android.bp` + `README` in `vendor/x86/{kernelsu,materialfiles}/`;
the APK next to it is **fetched by `tools/fetch-apps.sh`**, not committed.
Proven blockers (hardware, 2026-10-07):

1. Soong rejects `presigned` with deflated JNI
   (`check_prebuilt_presigned_apk.py` demands stored+page-aligned).
2. `presigned + preprocessed: false` is a hard build error for targetSdk≥30.
3. Hand-stripping v2 leaves a v1-only APK that PackageManager refuses:
   `Failed to scan ... No APK Signature Scheme v2 signature`.
4. KSU manager additionally can never be a system app: the throne tracker
   only scans `/data/app/.../base.apk` (see [04](04-kernelsu.md)).

## Vendor preload (present from first boot, original sigs)

The pair rides as **opaque data**, not packages: one `prebuilt_etc` file
module per app (`XXX.preload` → `/vendor/etc/preload/XXX.apk`, byte-identical;
APKs are banned from `PRODUCT_COPY_FILES` by the kati prebuilt-apk rule, which
does not apply to Soong file modules). `aopc_preload.sh` (`/system_ext/bin`,
`aopc-preload` service, shell domain, started on `sys.boot_completed=1`)
`pm install`s each missing package once; markers in
`/data/local/tmp/aopc-preload/` mean a deliberate user uninstall sticks
(while a userdata wipe reinstalls) and each holds the md5 of the APK we
installed, so a new APK in the image replaces an old one.

Since 2026-11-14 this is **eight** packages, not two: KernelSU manager,
MaterialFiles, Termux, AuroraStore, F-Droid, LibreTube, DuckDuckGo and mpv.
The five that used to be system apps joined the path so the user can uninstall
them, and Termux joined it so it keeps its own signature.

**Version-aware since 2026-10-13.** A marker whose md5 differs from the
on-disk APK triggers `pm install -r`, so bumping a pin in
`tools/fetch-apps.sh` actually reaches an already-flashed device — before,
the marker was a bare "done" flag and the manager stayed on the build it was
first installed at while the driver reported the new version. A failed
upgrade leaves the marker stale on purpose (retry next boot, so a transient
failure such as a full `/data` recovers) and now logs
`preload upgrade failed for <pkg>: installed copy not replaced, retrying next
boot`; pm's own reason is not parsed, so without that line a manager stuck at
the wrong version is invisible.

**Removed apps are uninstalled, not just dropped.** The same script
`pm uninstall`s `eu.weblibre.gecko` on every boot and clears its marker. A
device flashed before 2026-10-13 still has WebLibre in `/data/app`, and it
answers the http(s) VIEW query — with DuckDuckGo's `pc.xml` row naming two
components, a third handler makes the browser set a superset of what the file
declares, `PreferredComponent.isSuperset()` fails, ComputerEngine drops the
preferred filter and every link opens a chooser. A no-op where WebLibre was
never installed.

## Artifacts are fetched, not committed

Since 2026-10-13 no `.apk`/`.jar`/`.zip` is tracked in this repo
(`git ls-files | grep -cE '\.(apk|jar|zip)$'` → **0**); ~350 MB of blobs moved
to a pinned download. `tools/fetch-apps.sh` is the canonical pin table
(version + URL + sha256) and `build.sh android` runs it before
`stage-aopcui.sh`, so a **cold cache needs network**. Each `Android.bp` quotes
the sha it was built against. Full behaviour — hard-fail rules, why
`out/apps/` is staging rather than a cache, how to bump a pin — is in
[02-building](02-building.md).


---

<!-- Deep detail merged from doc/10-user-apps.md (2026-10-08 docs merge) -->

# 10. Bundled user apps (AuroraStore, SmartDock, TermOne Plus)

> Historical. AuroraStore is still integrated; SmartDock is gone (2026-10-11)
> and TermOne Plus never landed. The rows and recipes below are kept as the
> provenance record of what did ship, not as a to-do list — the SmartDock and
> F-Droid paths it names no longer exist under `android_17/vendor/x86/`, and
> the browser slot SmartDock-era WebLibre held is DuckDuckGo as of 2026-10-13.
> None of these blobs is in git any more; see "Artifacts are fetched" above.
> The `android_app_import` template below is no longer what AuroraStore, Mpv,
> DuckDuckGo, F-Droid and LibreTube use: they moved to the preload path as
> user apps on 2026-11-14 (see the section above), and Termux with them —
> Termux no longer asks for `certificate: "platform"` either.

Status: AuroraStore + SmartDock already integrated (verified 2026-10-07,
APKs byte-identical to `/run/media/lenovo/Dev/android17/apps/`). This spec
covers the one remaining item: **TermOne Plus**. No `device.mk` / Soong
changes for the other two.

## 10.1 Provenance (all three)

| App | Package | Version | sha256 of staged APK | Signing cert |
|---|---|---|---|---|
| AuroraStore nightly | `com.aurora.store.nightly` | 76 (4.8.4-66ec0f3e2) | `389e24cd…02dfe14` | upstream nightly key (see `vendor/x86/aurorastore/Android.bp`) |
| SmartDock | `cu.axel.smartdock` | 1150 (1.15.0) | `c7c32314…b02ea` | F-Droid repro key (see `vendor/x86/smartdock/Android.bp`) |
| TermOne Plus | `com.termoneplus` | 570 (5.7.0/X) | `fc0ab7c7…8cd9ff` | **F-Droid repro key** `DE:79:86:A7:…:44:8B`, `CN=FDroid, O=fdroid.org`, valid to 2046-10-30 |

All three ship `lib/x86_64/*.so` (`aapt2 dump badging` + `unzip -l`), so
none needs the NDK-translation bridge. All are `targetSdk >= 30`, hence
APK Signature Scheme v2 whole-archive coverage.

## 10.2 Template (proven by AuroraStore, Mpv, DuckDuckGo, F-Droid and LibreTube;
SmartDock used the same four properties before it left the image 2026-10-11)

`android_app_import`, all four properties mandatory:

- `presigned: true` — keep upstream cert, or self-updates break (updater
  requires same-cert; re-signing installs a build that can never update).
- `preprocessed: true` — targetSdk >= 30 means v2 signature; any repack
  (zipalign included) invalidates it. Soong installs byte for byte.
- `dex_preopt: { enabled: false }` — signed prebuilt, nothing to gain.
- `product_specific: true` — bundled software goes to `product/app`,
  not system (platform) or vendor (hardware + SELinux rules an app
  should not be subject to).
- `optional_uses_libs` exactly matching
  `aapt2 dump badging | grep uses-library-not-required`, else Soong's
  `manifest_check` fails the build. TermOne Plus declares the same two
  as the others: `androidx.window.extensions`, `androidx.window.sidecar`.

## 10.3 TermOne Plus — the remaining work

1. New dir `android_17/vendor/x86/termoneplus/` (mirrors the aurorastore/
   smartdock layout):
   - `TermOnePlus.apk` — copy of
     `/run/media/lenovo/Dev/android17/apps/com.termoneplus_570.apk`
     renamed to the stable name (same convention: `AuroraStore.apk`,
     `SmartDock.apk`, `F-Droid.apk`). Must keep sha256 `fc0ab7c7…8cd9ff`.
   - `Android.bp` — module `TermOnePlus` per §10.2 template + provenance
     comment (version, sha256, F-Droid cert above, `aapt2` findings).
2. `device/aopc/aopc/device.mk` — extend the existing
   "SmartDock + Aurora Store" `PRODUCT_PACKAGES` block with `TermOnePlus`.
   No other `device.mk` change.

## 10.4 Explicit non-goals

- **No priv-app / no allowlist.** TermOne's only privileged perm is `DUMP`
  (`signature|privileged|development`); as a regular app it is simply not
  granted — same as sideloaded, terminal works, `dumpsys` from its shell
  fails. Elevating a terminal to priv-app for one debug perm widens
  platform privilege for no feature gain. (`MANAGE_USERS`/`GET_TASKS`-class
  pure-signature perms on the other apps are ungrantable to third-party
  certs regardless — also correctly left out.)
- **No re-signing, no `certificate: "platform"`** (that was Termux-only, and
  only until 2026-11-14 — Termux now keeps its own upstream signature too).
- **No `PRODUCT_COPY_FILES` for APKs** — build rejects ELF/APK there;
  `android_app_import` only (same rule as the Mesa `.so` files).

## 10.5 Verify

1. `./build.sh android` succeeds (manifest_check + prebuilt signature checks).
2. `out/target/product/aopc/product/app/TermOnePlus/TermOnePlus.apk`
   exists; `adb shell pm path com.termoneplus` resolves post-boot.
3. Launch once; `dumpsys` denial for DUMP is expected, everything else works.
