# AGENTS.md

The Games Manager: the app half of the AOPC game key mapper. It picks a
game, stages a layout into the framework, runs the overlay over the game,
and exposes the player-facing half of the AOPC identity switch.

The repository root `AGENTS.md` outranks this file. This is the part
specific to `aopc-keymapper`: where its code is, how to build and test it
without a full Android build, and the traps that have already cost time.

## The shape of it

| file | what it is |
|---|---|
| `MainActivity.kt`, `ui/LibraryScreen.kt` | the game library grid, status strip, catalog actions, Device Manager entry; `GameList.kt` decides which packages are offered |
| `GameActivity.kt`, `ui/GameScreen.kt` | one game's page: desktop/gamepad profiles, editor entry, Fullscreen, clean-data, identity switch, Add Keymapping, Launch |
| `DeviceManagerActivity.kt`, `ui/DeviceManagerScreen.kt` | identity profile manager: built-ins, live default, player profiles, Apply/Revert, import/export, new profile |
| `MapperService.kt` | the live overlay service: bar, controls, HUD, crosshair, mouse panel, editor, engine state subscription |
| `OverlayWindows.kt` | every mapper window's flags and add/remove/update; the only place that touches WindowManager for the overlay |
| `OverlayBar.kt`, `OverlayHud.kt`, `OverlayHandle.kt`, `OverlayMousePanel.kt`, `OverlaySheet.kt`, `ui/Overlay*.kt` | overlay panes and content |
| `EditorPanel.kt`, `EditorBoard.kt`, `EditorCards.kt`, `EditorDialogs.kt`, `KeyPicker.kt`, `ui/EditorScreen.kt` | layout editor and key picker |
| `MapDocument.kt` | one game layout in the schema the engine consumes; validation, geometry, sight rules, `toSpec()` |
| `GamePalette.kt`, `Profiles.kt`, `Catalog.kt` | built-in control templates, per-game profile slots and file resolution, catalog load/fetch/import/reset |
| `Identity.kt`, `IdentityProfile.kt`, `ProfileLibrary.kt`, `IdentitySet.kt`, `IdentityDric.kt`, `Cpuinfo.kt`, `DeviceCatalog.kt` | identity list for the per-game switch, identity profile files and sets, per-package GPU strings, CPU facts, built-in device catalog |
| `ControlClient.kt`, `ControlWire.kt` | local socket and wire protocol to the AOPC control daemon |
| `ControlView.kt`, `CrosshairView.kt` | plain views drawn over the game; control indicators use `onDraw`, crosshair uses `AbstractComposeView` |
| `StateBlob.kt` | the engine's versioned binary state push |
| `NativeModel.kt`, `app/src/main/cpp/aopc_model.c`, `jni_bridge.c` | Kotlin face of the native model; C holds the wire expansion, sensitivity arithmetic and geometry, JNI is isolated |
| `app/Android.bp` | `libaopc_keymapper`, `GamesManager`, and the device harness `GamesManagerTest` |
| `app/tests/` | JUnit tests and `MapperTestActivity.kt` (device harness runner) |
| `res/raw/keymaps.json`, `res/raw/gamepalette.json` | shipped presets and built-in palette |
| `assets/identities/` | built-in identity profiles (`.env` + `.cpuinfo.txt`) |
| `profiles/` | source device JSON/cpuinfo inputs for generating built-in profiles |
| `tools/check-keymaps.py`, `tools/check-identities.py`, `tools/make-identity-profile.py` | offline validators and profile generator |

The engine is not in this app. It is `GameKeyMapper` in
`android_17/frameworks/native/services/inputflinger/dispatcher/`, delivered
by `patches/android/frameworks/native/`; the Java shim and AIDL surface are
in `patches/android/frameworks/base/`. A change to either is a patch in the
tree, not an edit in `aopc-keymapper/`.

## Working on it

### Build

```sh
./tools/stage-keymapper.sh        # copy aopc-keymapper/ into the AOSP tree
./tools/build-keymapper-apk.sh    # -> out/aopc-keymapper/GamesManager.apk (platform-signed)
./tools/build-keymapper-apk.sh --release  # developer-signed copy
```

`stage-keymapper.sh` is mandatory: the AOSP tree builds the generated copy
under `android_17/vendor/aopc/keymapper`, not the tracked source. A stale
staged copy builds successfully and ships the old app; `tools/precheck.sh`
compares them. The script refuses to overwrite edits in the generated tree
without `--force`.

`build-keymapper-apk.sh` reproduces Soong's app build (aapt2, kotlinc,
javac, d8, zipalign, apksigner, native library) for quick iteration. The
shipping path is still `./build.sh android`. Install with
`adb install -r out/aopc-keymapper/GamesManager.apk` and compare the host
and device sha256 digests before trusting a measurement.

### Test

```sh
./tools/host-tests/run-host-tests.sh                  # fast JVM suite, no device
./tools/test-keymapper-native.sh                      # native C model tests
python3 aopc-keymapper/tools/check-keymaps.py         # catalog and palette
python3 aopc-keymapper/tools/check-identities.py      # built-in identity profiles
./tools/build-keymapper-tests.sh                      # device harness
./tools/build-keymapper-tests.sh --engine             # live engine test via root
./tools/precheck.sh                                   # repository preflight
```

The device harness is a separate app, `com.aopc.keymapper.tests`, because
the framework will not start a self-targeting instrumentation. It writes
its report to
`/data/user/0/com.aopc.keymapper.tests/files/mapper-test-report.txt` and
logs under `AopcMapperTest`; read the file, since logcat is a ring. Live
engine tests skip inside the harness and run for real with `--engine`.

**A test class must be registered in two places**: `app/tests/MapperTestActivity.kt`
and `tools/host-tests/com/aopc/keymapper/HostTestRunner.java`. The harness
module lists its sources explicitly in `app/Android.bp`; a new source file
is invisible to both the device and host suites until it is listed. The
host runner also compiles against stand-ins for Android classes, and those
must carry the platform's real constant values.

### Measure on the device

Use `tools/port-device.sh` to resolve the current adb target; `ADB_SERIAL`
overrides it. Never hard-code an address.

The overlay only comes up through the player path: open the manager, tap
the game's card, then Launch. `am start` on `GameActivity` without its
package extra bounces back to the manager.

Back up a player's layout before touching it:
`/data/data/com.aopc.keymapper/files/maps/<package>/<profile>.json`
(`desktop.json` or `gamepad.json`). Restore it and verify the digest
afterwards. Measure actual pixels and rendered behavior rather than
trusting layout intentions.

Leave the device awake, unlocked and on the desktop. Do not send
`KEYCODE_SLEEP`; this device maps it to a power toggle.

## The traps

### Window flags: focus and touch are separate

The mapper must not take the keyboard from the game. Key events go to the
focused window, so mapper windows are `FLAG_NOT_FOCUSABLE`; play-mode
control windows are also `FLAG_NOT_TOUCHABLE` so pointer events pass
through to the game. Those controls are indicators, not touch targets —
do not design a feature assuming a tap reaches them.

The editor is the one mapper window without `FLAG_NOT_TOUCH_MODAL`: it
takes every touch while open. The **catalogue search field** is in the
editor's window, so the editor becomes focusable only while the player is
searching and returns to non-focusable when the search is cleared or the
card closes. The tap is observed in Compose's `Initial` pass without
consuming it, and the flag change happens before the field requests focus.
The key picker and dialogs are separate focusable windows. Do not turn the
search into a dialog or back into a button.

The mouse panel must be a **plain overlay window**, not a platform
`Dialog`: a `Dialog` raised over a game was untouchable on this device.
Its card is the app's own `Surface`. The same rule applies to other panels
shown over a game — verify their buttons on the device.

### Visibility, sights and labels

- Whether play-mode control rings belong on screen is decided in one
  place, `OverlayModels.Controls.visible()`. Every path that shows or
  hides controls must go through it; the engine's pushed state is the
  truth for mapping enabled/armed, look state and held controls.
- `pov` and `free look` are **sights**, not pressable controls. They are
  drawn in the editor for placement, not drawn over the running game, and
  new sights land at the middle of the screen. `aim` is a real control.
- A single-key control's board label is its bound key (`F`, `MOUSE_LEFT`);
  a multi-key control shows its name (`Move`, `Analog stick`). The rule is
  `MapDocument.Binding.boardLabel()`.
- A new control lands at the bottom middle of the board, offset to an
  unoccupied adjacent place; POV is the one exception (screen centre).
  Palettes carry no `x`/`y`, and the validator warns if one does.
- `MapDocument.bindingFromPalette()` is the only conversion from a
  palette tile to a binding. It must copy every field the engine reads,
  especially `dx`/`dy` for swipes.

### Shared geometry and sensitivity

- `dx`/`dy` mean three different things by type: a stick's throw
  direction, a swipe's travel, and a recoil's pull-down rate. The
  `Binding.type` setter resets type-specific fields when the type
  changes; otherwise a stick's throw leaks into a swipe or a swipe's
  travel into a recoil. `precision` reads neither field — its 0.5 factor
  belongs to the engine.
- A swipe must get an explicit direction so it cannot become a
  zero-length tap.
- "Match the mouse" is implemented once in `MapperService.matchMouse()`:
  it snaps to the slider grid and writes the system multiplier as 1.0
  exactly. Do not duplicate the rule in the editor.
- The system sensitivity is a multiplier with a grid that contains 1.0
  and every value the app stores. Legacy layout files without
  `"format": 2` carry Panda's pointer-speed offset (-10..+5) and are
  migrated with `aopc_panda_system_multiplier()` (2^(offset/4)); keep the
  marker so a deliberate negative multiplier is not re-migrated.
- "Invert movement" is the player's per-mouse switch, off by default, and
  negates look controls on the wire (POV, aim, free look) without changing
  the stored layout.
- A slider that writes on every step must track a separate dirty flag to
  decide when to commit; do not ask the object you just mutated whether it
  changed.
- Radii are fractions of the screen's short side. The document must be
  told the screen size; use `MapperService.screenOf()` and
  `MapDocument.applyScreen()` rather than hard-coded dimensions. The
  engine measures display size live, so the service must remeasure in
  `onConfigurationChanged()`/`onDisplayChanged()` and update the editor,
  controls, HUD and board.
- Values shared between the Kotlin model and the C library are read from
  the library through `NativeModel`; `check-keymaps.py` enforces that they
  do not drift back to literals. C helpers converting a double to a slider
  position must guard the int range before casting.

### Compose and theme boundaries

- `MaterialTheme` needs the five-argument overload to carry the app's
  `MotionScheme.expressive()`; four arguments inherit the standard scheme.
- Colors are Material roles from the device's dynamic palette and night
  mode. Only the launcher icon's green and the amber Add Keymapping button
  are intentionally app-owned; control rings and crosshair use their own
  overlay ink because they draw over game art.
- A composable that provides Material tokens and hosts a composition must
  carry `AopcTheme`; otherwise it falls back to the light baseline and
  `tools/precheck-lint.py` flags it.
- The app's Compose closure is limited by `tools/compose-closure.py`.
  `animateDpAsState` exists (`animation-core`); `animateColorAsState` does
  not (`animation` is absent).
- `ComposeView` is final in this tree; extend `AbstractComposeView` when
  a canvas needs composition. Play-mode control rings are plain `View`s
  drawn in `onDraw` to avoid one recomposer per control at engine push
  rate; the crosshair is the only canvas composition.
- Material `IconButton` enforces a 48 dp target regardless of glyph size.
  Where the bar or overlay needs a smaller box, use an explicit `Box` with
  the role/click action instead.
- `Dialog` in the overlay is not the same thing as an overlay window (see
  above). Prefer the existing `OverlayWindows` helpers.

### Native, blueprint and test traps

- `libaopc_keymapper` is plain C, built with Soong's default libc/libm/libdl
  linkage. Do not add `libs:` (a Java property) to the `cc_` module and do
  not pass `-lm` in `ldflags`; Soong rejects both.
- Neither the app-only build nor the host runner reads `app/Android.bp`,
  so only Soong catches an invalid blueprint property. Run a real Soong
  build when changing the blueprint, not just the quick scripts.
- A key code is not a control's identity: `toSpec()` drops unusable
  bindings and adds the free-look lock; the engine may drop more. Match
  across the bridge using explicit `controlId` in records.
- An analog stick needs two axes, both axis codes, not gamepad buttons.
  The axis picker offers only the axis list. A stick is one control with
  one centre and one throw; `alignSticks()` keeps all four keys' geometry
  aligned, and the engine lands the touch inside the disc and keeps a
  small screen-edge margin.
- `getGameKeyMap()` and related calls sit behind the signature
  `FILTER_EVENTS` permission. The platform-signed system build is the
  mapper; a release-signed build can list games and edit layouts but
  cannot map, and says so on screen.
- `CLEAR_APP_USER_DATA` is `signature|installer`; an app cannot rely on
  holding it. Erasing game data goes through the control daemon's `CLEAR`
  verb, and the page's clean-data switch defaults off.
- App data directories start with only `cache/` and `code_cache/`. Any
  seeder or profile writer must create nested directories itself.
- Every app runs in `u:r:zygote:s0` on this device; SELinux is permissive.
  Do not infer a domain transition from a working feature.
- XML comments may not contain `--`; `tools/precheck.sh` rejects the file.

### Identity and daemon integration

- The per-game identity switch writes only
  `/data/aopc/identity/identity.apps` through the daemon; the framework
  reads that list at fork, so it applies at the game's next launch. The
  daemon force-stops a newly listed running package. Never write
  `identity.env` from the app; the Device Manager reads it through the
  daemon and applies profiles via `APPLY`/`REVERT`.
- `aopc-spoof` owns the daemon, identity layer, CPU bind mount and policy.
  Its docs are authoritative for file locations, permissions and verbs.
- The daemon is single-threaded with a socket timeout; keep socket work
  off the UI thread and use the existing `ControlClient`/`ControlWire`
  behaviour rather than ad-hoc sockets.
- The old per-game GPU/drirc card is gone from the app. Identity profiles
  still carry GPU vendor/renderer/suffix strings, and `IdentityDric`
  merges only those options into a per-package drirc; do not reintroduce
  a general drirc editor in the game page.

### F12 and real input events

F12 does not start the mapper. The engine catches it only while a mapped
game has focus, and the running `MapperService` answers by restoring the
overlay. A mapped game started outside the manager has no service and
gets no overlay.

`adb shell input keyevent` does not exercise the engine's key path: the
mapper sees hardware events in `InputDispatcher::notifyKey`, while
injected events enter through dispatch. Use a real input node (or
`sendevent` to the keyboard node found with `getevent -pl`) when testing.
The same applies to mouse buttons and raw movement.

### What the app must never do

- Never silently add a control to a player's layout; offer the look/POV
  instead.
- Never overwrite a player's layout without backing it up.
- Never let the mapper service outlive the game it serves.
- Never take keyboard focus from the game except for the editor search
  field while searching.
- Never put a plain `Dialog` over a running game.
- Never hard-code the device's display size or build a second copy of a
  rule already owned by `MapDocument`, `OverlayModels` or `NativeModel`.
