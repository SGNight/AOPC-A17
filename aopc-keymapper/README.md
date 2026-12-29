# Games Manager (`aopc-keymapper`)

`aopc-keymapper` is the player-facing control app for AOPC's game key
mapper and identity profiles. It lists installed games, edits and stores
keyboard/mouse and gamepad layouts, arms the native input engine, runs the
on-screen overlay while a mapped game is running, and lets the player turn
the AOPC identity on per game or manage identity profiles.

The injection engine itself is not in this app. It is
`GameKeyMapper` in `frameworks/native/services/inputflinger/dispatcher`,
delivered by the framework patches under
`patches/android/frameworks/native/` and
`patches/android/frameworks/base/`. The app only pushes a layout, arms
the engine for a package, asks the engine to fire a binding by code, and
receives the engine's state pushes.

## Screens and components

| Path / file | Responsibility |
|---|---|
| `MainActivity.kt`, `ui/LibraryScreen.kt` | Game library grid, status strip (mapper, control daemon, catalog), catalog Fetch/Import/Reset, Device Manager entry. `GameList.kt` decides which packages are offered: user-installed apps, with the Play Store always included and system, Google and AOPC apps otherwise hidden. |
| `GameActivity.kt`, `ui/GameScreen.kt` | One game's page: `desktop`/`gamepad` profile choice, layout editor, Fullscreen switch (default on), destructive clean-data switch (off by default), AOPC identity switch, Add Keymapping for an unmapped game, and Launch. |
| `DeviceManagerActivity.kt`, `ui/DeviceManagerScreen.kt` | Shows the AOPC identity and the player's identity profiles, edits hardware property rows, creates/imports/exports profile sets, applies or reverts an identity through the control daemon. |
| `MapperService.kt` | Foreground service for a mapped game. Owns the floating bar, on-screen controls, HUD, crosshair, mouse panel and editor windows; pushes the document to the engine and applies engine state pushes. |
| `OverlayWindows.kt`, `OverlayBar.kt`, `OverlayHud.kt`, `OverlayHandle.kt`, `OverlayMousePanel.kt`, `OverlaySheet.kt` | Overlay window flags, layout and chrome. |
| `ControlView.kt`, `CrosshairView.kt` | Plain views drawn over the game. Play-mode control rings are `FLAG_NOT_TOUCHABLE` indicators, not touch targets; the engine injects the touches they represent. |
| `EditorPanel.kt`, `EditorBoard.kt`, `EditorCards.kt`, `EditorDialogs.kt`, `KeyPicker.kt` | Layout editor: drag/place/resize controls, change binding type, modifier and direction, key picker, mouse panel dialogs. |
| `MapDocument.kt` | The layout document and its conversion to the engine's flat spec. Owns binding types, validation, screen-relative geometry, sight placement and board labels. |
| `Profiles.kt`, `Catalog.kt`, `GamePalette.kt` | Per-game profile files, preset catalog load/validate/fetch/import/reset, and the built-in control palette. |
| `Identity.kt`, `IdentityProfile.kt`, `ProfileLibrary.kt`, `IdentitySet.kt`, `IdentityDric.kt`, `Cpuinfo.kt`, `DeviceCatalog.kt` | Per-game identity list, identity profile format and storage, JSON set import/export, GPU strings for per-package drirc, CPU info facts, built-in hardware catalog. |
| `ControlClient.kt` | Client for the AOPC control daemon: `CLOSE`, `CLEAR`, `APPLY`/`REVERT`, identity file reads/writes, daemon restart. |
| `StateBlob.kt`, `NativeModel.kt` | Wire/state blob parsing and the Kotlin face of the native model. |
| `app/src/main/cpp/aopc_model.c`, `jni_bridge.c` | `libaopc_keymapper.so`: layout wire format, sensitivity math and geometry in plain C; JNI is isolated to `jni_bridge.c`. |
| `res/raw/keymaps.json` | Shipped layout catalog: version 1, 13 game packages plus the `default` fallback. |
| `res/raw/gamepalette.json` | Built-in palette of control templates. |
| `assets/identities/` | Built-in identity profiles: OnePlus 15, Samsung Galaxy Z Fold3, Samsung Galaxy S22, Xiaomi 14 Pro. |
| `tools/` | Offline keymap and identity validators and the identity profile generator. |

Play-mode windows keep the game focused: the mapper's windows are
non-focusable so keyboard events still reach the game, and the play-mode
control windows are non-touchable so pointer events pass through to the
game. The editor takes touches while it is open; the key picker and
dialogs are separate focusable windows. The F12 hotkey does not start
the mapper: it only brings back an overlay the service already runs for
a mapped, focused game.

## Layouts and presets

Each game has two slots, `desktop` (keyboard, mouse, touchpad) and
`gamepad`. For a slot, the first matching layer wins:

1. `files/maps/<package>/<slot>.json` - the player's own layout.
2. `files/keymaps.json` - a fetched or imported catalog copy.
3. `res/raw/keymaps.json` in the APK - the shipped catalog.

A catalog entry is either the game's package or `"default"`; the default
supplies a starting layout for every game without its own entry.
`gamepalette.json` provides the built-in control templates, and a
package entry may carry its own `palette` of game-specific controls.

A layout is an entry with `desktop` and/or `gamepad`, each holding a
`bindings` array. A binding uses coordinates in screen fractions
(`x`, `y`, `r`) and a type. `MapDocument.TYPES` defines the engine's
type list: `tap`, `hold`, `shoot`, `toggle`, `rapid`, `joystick`,
`analog stick`, `aim`, `swipe`, `pov`, `free look`, `zoom`, `multiply`,
`order`, `recoil`, `precision`. `pov` and `free look` are sights: they
default to the middle of the screen and are drawn in the editor but not
over the running game. A joystick's four keys are one control with one
centre and one throw.

### Resolution rules

`Profiles.kt` resolves a slot from the user file, then the fetched or
imported catalog, then the shipped catalog. A game is offered as mapped
when it has a user layout file or a catalog entry of its own. Launching
an unmapped game (or pressing **Add Keymapping**) writes the layout it
would have had from the catalog into `files/maps/<package>/<slot>.json`,
without overwriting an existing user layout. If the framework refuses a
layout, the game still starts; the mapper stays off and the page shows
the refusal.

`Catalog.kt` validates a fetched/imported catalog in full before
replacing the stored copy (valid JSON, every slot has a `bindings`
array, size cap 1 MiB). **Reset** deletes only the fetched/imported
layer; user layouts and shipped presets remain. The fetch URL is
`res/values/config.xml:catalog_url`.

## Launching and profiles

`GameActivity` sets the chosen slot as active, pushes the document to
`InputManagerGlobal.setGameKeyMap()`, arms the package with
`setGameKeyMapperActivePackage()`, optionally clears the game's data
through the daemon's `CLEAR` verb, starts `MapperService`, and launches
the game fullscreen when the per-game switch is on. If the game's task
is already running, the app does not kill it: it brings the task to
the front and maps the running instance. Identity changes are the
exception: the framework reads the identity list at fork time, so an
identity switch takes effect at the game's next launch.

`Profiles.fullscreen` defaults to true per game. `cleanData` defaults
to false and is remembered per game. Remove Key Mapping deletes the
user's layout file; an existing catalog entry can still provide a
preset.

## AOPC identity and Device Manager

The AOPC identity is owned by the `aopc-spoof` layer: the framework
reads `/data/aopc/identity/identity.apps` (and the property table
`/data/aopc/identity/identity.env`) at process fork through the session
leader. The Games Manager only controls the player-facing side:

- The **Enable/Disable AOPC-Spoof** switch on a game page adds or
  removes the package in `/data/aopc/identity/identity.apps` through the
  control daemon. The daemon force-stops a newly listed running package
  so the new identity is picked up at its next start. The property table
  itself is read from the daemon and never written by this app.
- The **Device Manager** page reads the current identity table and CPU
  info facts through the daemon. Profiles are either built-in assets
  (`assets/identities/`), the live default identity, or the player's own
  files under `files/identities/`. It can edit the ten hardware property
  rows, derive the fingerprint, build a new profile, import a profile
  set, export all profiles to `/storage/emulated/0/aopc`, and
  call the daemon's `APPLY` or `REVERT`. `APPLY` validates the profile
  and merges the AOPC hygiene entries before installing the live identity
  and optional CPU file.

See [`../aopc-spoof/README.md`](../aopc-spoof/README.md) and
[`../aopc-spoof/docs/keymapper-integration.md`](../aopc-spoof/docs/keymapper-integration.md)
for the identity layer, daemon verbs, file permissions and framework
hooks.

## Build and checks

`aopc-keymapper/` is the tracked source of truth. The Android tree builds
the staged copy at `android_17/vendor/aopc/keymapper`, so always stage
before a build:

```sh
./tools/stage-keymapper.sh            # copy sources into the AOSP tree
./tools/build-keymapper-apk.sh        # app-only APK -> out/aopc-keymapper/GamesManager.apk
./tools/build-keymapper-apk.sh --release  # developer-signed copy -> .../GamesManager-release.apk
```

The shipping path is `./build.sh android`; the app-only script performs
the same aapt2/kotlinc/javac/d8/zipalign/apksigner steps for quick
iteration. It uses the platform certificate by default because the
framework's mapper API is behind the signature `FILTER_EVENTS`
permission. `--release` signs with a developer keystore (created on
first use outside the repository; override with
`AOPC_KEYMAPPER_KEYSTORE` and `AOPC_KEYMAPPER_KEYSTORE_PASSWORD`). A
release build can browse games, edit layouts and presets, but cannot
call the mapping engine and the app reports that on screen.

Checks:

```sh
./tools/host-tests/run-host-tests.sh          # pure Kotlin/JVM tests, no system access
./tools/test-keymapper-native.sh              # offline C model test
python3 aopc-keymapper/tools/check-keymaps.py # shipped catalog and palette
python3 aopc-keymapper/tools/check-identities.py  # built-in identity profiles
./tools/build-keymapper-tests.sh              # build and install the live test harness
./tools/build-keymapper-tests.sh --engine     # run live engine test as root
./tools/precheck.sh                           # repository preflight (runs the validators too)
```

The offline suite reads source lists from `app/Android.bp`; a new test class
must be registered in both `app/tests/MapperTestActivity.kt` (live harness) and
`tools/host-tests/com/aopc/keymapper/HostTestRunner.java` (offline suite). The
live harness is a separate app, `com.aopc.keymapper.tests`, and writes its
report to
`/data/user/0/com.aopc.keymapper.tests/files/mapper-test-report.txt`.
Live engine tests need the `--engine` root path because the framework
calls are signature-protected.

On-system measurement uses the current ADB target from
`tools/port-device.sh`; do not hard-code its address. A running overlay
is only armed through the manager's Launch flow, and edits to the
player's layout should be backed up before testing.

## License

AOPC Non-Commercial Share-Alike License, Version 1.0 - see
[`LICENSE`](LICENSE).
