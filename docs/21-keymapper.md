# Keymapper reference

The Game Manager (`com.aopc.keymapper`, built as `GamesManager`) turns
keyboard, mouse and gamepad input into touches on a running Android game.
The app owns the pages, layouts and overlay; the engine that parses input and
injects touches is native code inside the input stack.

```
GamesManager (Kotlin/Compose)
  library, game page, Device Manager, editor, overlay panes
        |
        | InputManagerGlobal / IInputManager  (FILTER_EVENTS)
        v
InputManagerService (Java shim)
        | JNI
        v
GameKeyMapper (C++, libinputflinger)
  frameworks/native/services/inputflinger/dispatcher/GameKeyMapper.cpp
```

Key and mouse events are consumed in the dispatcher before reaching the app
window, and the touches they become are injected by the dispatcher itself. No
input event goes through Java. The app pushes a layout, arms the engine for a
package, asks the engine to fire a binding by code, and subscribes to the state
the engine pushes.

The engine is delivered by the framework patches:

- `patches/android/frameworks/native/0001`–`0019`: mouse events, the native
  engine, focus gating, lock/zoom/mouse ownership, state blob and frame rate,
  timelines/Order, sticks, recoil/precision, gamepad axes, F12, rectangle,
  package update outside the dispatcher lock, and spec counting.
- `patches/android/frameworks/base/0004`, `0013`, `0018`: the native engine
  control surface, ordered state delivery, and identity at fork (the last
  belongs to `aopc-spoof`).

If the tree's engine and the app disagree on a spec version, the framework
refuses the layout and the mapping does not run. Push both halves together.

## Control surface

`IInputManager` exposes the mapper methods below. All are behind the
signature permission `android.permission.FILTER_EVENTS`, which the
platform-signed build holds.

| Method | Function |
|---|---|
| `setGameKeyMap(String pkg, String spec)` | Install the layout for a package. Returns false if the engine rejects the spec. |
| `setGameKeyMapperActivePackage(String pkg)` | Arm the mapper for a package; `""` disarms it. |
| `setGameKeyMapperBindingPressed(String pkg, int code, boolean pressed)` | Fire or release a binding by its wire code (used by the mouse panel lock and on-screen controls). |
| `setGameKeyMapperEnabled(boolean)` | Disable mapping without dropping the installed layout. |
| `registerGameKeyMapperObserver(IGameKeyMapperObserver)` | Subscribe to state pushes. |
| `unregisterGameKeyMapperObserver(IGameKeyMapperObserver)` | Unsubscribe. |
| `setGameKeyMapperTaskId(int taskId)` | Identify the game's task for per-task frame rate. |
| `getGameKeyMapperStats()` | Retired in use; the counters are in the pushed blob. The method remains in AIDL so transaction codes do not shift. |

AIDL transaction codes are positional. New methods are appended at the end;
never reorder the interface.

The engine treats the focused window's package as the gate: a layout is active
only while the focused window belongs to the armed package. When focus moves
away, the mapper releases any touches it is holding. HOME disarms the mapping.
The dispatcher updates the focused package when focus moves, outside its own
lock, and clears it when focus is lost.

## Layouts, profiles and the catalogue

Each game has two profile slots: `desktop` and `gamepad`. For a given slot,
the first existing layer wins:

1. `files/maps/<package>/<slot>.json` — the player's layout in app data.
2. `files/keymaps.json` — a fetched or imported catalogue copy.
3. `res/raw/keymaps.json` in the APK — the shipped catalogue.

The shipped catalogue is version 1 with 13 game packages plus `default`.
`default` provides both `desktop` and `gamepad` starting layouts for games with
no entry of their own. A game's entry may also carry a `palette`: its own
control tiles, merged with the built-in `res/raw/gamepalette.json`.

A catalog entry is valid only if every slot has a `bindings` array and every
object parses into a valid binding. A fetched or imported catalogue is
validated in full before it replaces the good copy (including a 1 MiB cap);
Reset removes only the fetched/imported layer, leaving user layouts and shipped
presets.

The library lists installed launchable apps; the Play Store is included, while
system, Google and AOPC apps are filtered otherwise. A game is "mapped" when a
user layout file exists for its slot, or it has an entry in the catalogue.
Profile resolution is in `Profiles.kt`; formatting, validation and migration
are in `MapDocument.kt`.

`Profiles.ensureLayout(pkg, slot)` writes the catalogue document the game would
have had (or an empty document where the catalogue has nothing) without
overwriting an existing user file. **Add Keymapping** does only that. Launch
also calls it before mapping.

### Layout document

A layout file stores an array of bindings plus per-game options. Bindings use
screen fractions for geometry (`x`, `y`, radius as a fraction of the screen's
short side), and a type from `MapDocument.TYPES`:

`tap`, `hold`, `toggle`, `rapid`, `joystick`, `aim`, `swipe`, `pov`, `shoot`,
`free look`, `zoom`, `multiply`, `order`, `recoil`, `precision`, `analog stick`.

The numeric type is the index in that list, matching `BindingType` in
`GameKeyMapper.cpp`. Change one table, change both; `check-keymaps.py` checks
shared values.

Type notes:

- `hold` and `shoot` are the same behavior (fire holds the touch while pressed).
- `pov` and `free look` are sights: they default to the screen centre and are
  drawn in the editor but not over a running game. `aim` is a real control drawn in play mode.
- A joystick is four keys sharing one control id, one centre, one throw and
  one size.
- `analog stick` reads two gamepad axes (both axis codes) with a radial dead
  zone around the centre.
- `recoil` pulls the look down while held; its rate is `dx` in screen heights
  per second (0–0.5, default 0.05). `precision` halves mouse look while held.
- `multiply` taps while held; `order` plays a point sequence from one press.
  Both are expanded by the app into timed steps.

Layout files carry format 2. Legacy format 1 files hold Panda's signed
pointer-speed offset instead of the current system multiplier and are migrated
on read with `aopc_panda_system_multiplier()`; the format marker prevents a
deliberate negative multiplier from being migrated again.

The app's model and arithmetic live in `app/src/main/cpp/aopc_model.c` (plain
C, no JNI), exposed through `NativeModel.kt`; JNI is isolated in
`jni_bridge.c`. The model owns the wire expansion, sensitivity folding,
geometry and slider conversions so the app and engine share one set of limits.

## Wire format

The engine parses a flat, whitespace-separated text spec. The native model
expands the app's records into it; `toSpec()` in `MapDocument.kt` builds the
model input and the C library writes the final spec.

```
AOPCKEYMAP6 <bindings> <timelines>
<code> <type> <x> <y> <r> <dx> <dy> <sensX> <ms> <stick> <sensY> <modifier>
       <scriptId> <paramId> <controlId> <panLeft> <panTop> <panRight> <panBottom>
<timelineId> <downSteps> <upSteps>
       <offsetMs> <action> <x> <y> <param>
```

`AOPCKEYMAP7` adds two fields at the end of each binding record:

```
... <panBottom> <axisYCode> <deadzone>
```

The app writes `AOPCKEYMAP7` only when the layout contains an analog stick,
otherwise `AOPCKEYMAP6`, so a newer app on an older engine keeps working until
an analog stick is used. The engine accepts versions 7, 6, 5, 4 and 3. The
binding count must match the records; a mismatch rejects the whole spec.

Field meanings:

- `<code>` — keycode, or a negative pseudo code (below).
- `<type>` — numeric binding type (0–15, order above).
- `<x> <y>` — anchor, screen fraction.
- `<r>` — radius, screen fraction; for a joystick it is the throw.
- `<dx> <dy>` — joystick direction, swipe travel, or recoil pull-down rate.
- `<sensX> <sensY>` — per-axis sensitivity after folding in the system
  multiplier and optional inversion.
- `<ms>` — tap length, rapid interval, swipe duration or multiply interval.
- `<stick>` — stick index for joystick bindings.
- `<modifier>` — keycode of a held modifier (shift, ctrl, alt or meta
  variants only), or 0.
- `<scriptId>` / `<paramId>` — macro slots. `scriptId` is reserved at zero in
  the app model line; `paramId` carries the Multiply count or Order point
  count. The native writer replaces `scriptId` with the timeline id.
- `<controlId>` — stable id grouping bindings into one control across the
  bridge. A key code is not a control identity; one code may own several
  bindings.
- `<panLeft> <panTop> <panRight> <panBottom>` — pan box edges for a look,
  derived from `panW`/`panH` and the anchor; default is 0.4 × 0.8 around the
  anchor, clamped to the screen.
- `<axisYCode> <deadzone>` — analog stick second axis and radial dead zone
  (default 0.18, range 0–0.9).

Pseudo keys and axes:

| Name | Code |
|---|---|
| `WHEEL_UP` | -1 |
| `WHEEL_DOWN` | -2 |
| `MOUSE_LEFT` | -3 |
| `MOUSE_RIGHT` | -4 |
| `MOUSE_MIDDLE` | -5 |
| `MOUSE_MOVE` | -6 |
| `MOUSE_BACK` | -7 |
| `MOUSE_FORWARD` | -8 |
| gamepad axes | `-1000 - 2*axis` (positive), `-1001 - 2*axis` (negative) |

Axis numbers are the platform's own: X=0, Y=1, Z=11, RZ=14, HAT_X=15,
HAT_Y=16, LTRIGGER=17, RTRIGGER=18, RX=12, RY=13. The picker offers X/Y,
RX/RY, Z/RZ, both triggers and both hat axes. Pseudo codes live in both
`GameKeyMapper.cpp` and `KeyCatalog.kt` and must match.

`KEYCODE_HOME` and `KEYCODE_BACK` are refused by the engine as mapping keys.
Duplicate keys are allowed: the engine fires every binding a code owns, so one
press can inject two places.

### Timelines

Every Multiply and Order becomes a timeline. The app's C library expands the
model values into steps; the engine only plays them, so timing changes need no
engine build.

```
<timelineId> <downSteps> <upSteps>
<offsetMs> <action> <x> <y> <param>
```

Actions are `0` down and `1` up. The writer emits all steps in the down phase
and leaves the up phase count at 0:

- **Multiply** — 2–50 taps (default 3), interval 40–500 ms, each tap held
  40 ms. Taps start while the key is held; release stops the chain.
- **Order** — 1–10 points (default 2), 40–1000 ms delay per point (default
  200). The first point waits its own delay from the press; each later point
  waits its own delay after the previous lift. Release does not stop an Order.

The app assigns timeline ids in record order. A binding whose timeline is
empty is dropped by the engine. A press starts a new run; queued steps from an
earlier run do nothing.

## Mouse, sensitivity and ownership

Sensitivity is screen pixels of touch travel per mouse pixel. Each look
control stores per-axis `sensX`/`sensY` (0.1–5.0, step 0.05) and a signed
system multiplier (-1.0–3.0, step 0.05). The library folds system sensitivity
into the wire values and clamps the product's magnitude to 5 while keeping the
sign. The engine applies the wire values raw:

```
dx = rawMousePixels * sensX / screenWidthPixels
dy = rawMousePixels * sensY / screenHeightPixels
```

The aim offset is clamped to its radius; the POV pans inside its pan box and
re-centres (lifting and re-pressing the touch) at the edge.

The app's **Invert movement** setting is per mouse preference and negates look
controls on the wire (POV, aim, free look) without rewriting the stored layout.
**Match the mouse** uses `sensX = xdpi / mouseDpi` and `sensY = ydpi /
mouseDpi`, snapping to the slider grid and setting system sensitivity to 1.0.

Mouse ownership is strict:

- Outside the look, every mouse button belongs to the player (clicks reach the
  game) except the button that carries the free-look lock (middle mouse).
- While the look is in force (POV held, free look latched, or the mouse
  panel's **Lock the mouse** firing the same binding through the framework
  hook), mouse movement drives the look and look-mode buttons (`zoom`) apply.
- Only one pointer follows the mouse at a time: the active look takes it while
  in force, otherwise an aim takes it.

The lock is a toggle: the app pushes the middle-mouse free-look binding even
when the document does not contain one (drawn only if the document has one).
A touchpad without a middle button can therefore still latch the look through
the overlay's **Lock the mouse** switch.

Raw mouse deltas are captured in `CursorInputMapper::sync()` before pointer
acceleration and carried in `NotifyMotionArgs::rawRelativeX/Y`; the processed
axis is only a fallback.

The engine locks follow the order
`mInjectMutex → mMutex → dispatcher lock`; `mFocusMutex` is a leaf.

## State push and HUD

The engine pushes whole state as a versioned little-endian binary blob
(version 1) to registered observers; the app does not poll. Fields:

- flags: armed, enabled, look, hotkey-pending
- injected/dropped counters (32-bit), last injection age (ms)
- look offsets (`lookX`, `lookY`), frame rate (`fps`)
- armed package name (1-byte UTF-8 length, capped at 255)
- control states: count (u16), then `(controlId u32, state u8)` pairs

Delivery is `oneway` and carries a sequence number; the app ignores
deliveries that are not newer than the last applied one. Parsing is
all-or-nothing, and the engine and app tests pin the same byte layout with a
golden vector. A state refresh is throttled by the engine and only pushed when
state is stale.

The app's foreground service also runs a one-second tick. It handles wall
clock concerns: the HUD's network readout (`TrafficStats` inbound delta across
the whole device) and pushing the game task id for the frame rate when it
changes.

HUD behavior:

- Two readouts: frame rate (from SurfaceFlinger, via the task id) and device
  network rate ("NET (device)"). Switches in the editor's misc card enable
  them per readout; the panel disappears when both are off. Its position is
  stored as screen fractions.
- The HUD is a separate non-focusable, non-touchable overlay window, movable
  by dragging its card.

## Launch, focus and game data

`GameActivity.launchGame()`:

1. Ensures a user layout exists (catalogue/empty document via `ensureLayout`).
2. If **Clean data** is on, asks the control daemon's `CLEAR` verb to erase
   the game's data first, then launches. The app does not hold
   `CLEAR_APP_USER_DATA` (`signature|installer`).
3. Pushes the layout as the engine expects, arms the package, and starts
   `MapperService` before starting the game. If the push is refused,
   the game still starts; the mapper stays disarmed and the status under the
   Launch button says why.
4. If the game already has a running task, brings that task to the front with
   `moveTaskToFront` instead of killing or relaunching it. A running task keeps
   its process; the mapping is applied to it immediately.
5. Fullscreen defaults on per game. It asks for
   `WINDOWING_MODE_FULLSCREEN` and pins the launch to the default display,
   because a freeform desk's display area otherwise overrides the requested
   windowing mode. The choice is stored per game.
6. The package list for the AOPC identity is the one exception to "running game
   is reused": the identity is read at fork time, so changing the game's
   identity switch affects its next launch; the daemon force-stops a
   package that enters the identity list while running.

An **unmapped** game shows the yellow **Add Keymapping** button in place of
Launch. It calls `ensureLayout` and does not start the game or arm the engine.
Once a user layout file exists, the button becomes Launch.

The app's `Clean data` switch defaults off and is stored per game.
**Remove Key Mapping** deletes the user layout file. For a catalogue/default
game, a later launch recreates it from the catalogue.

The identity switch on the game page reads `/data/aopc/identity/identity.apps`
through the daemon and toggles that package's membership only. The app never
writes `identity.env`. Details are in `docs/21` sibling `aopc-spoof/README.md`
and `aopc-spoof/docs/keymapper-integration.md`.

### Fullscreen allowlist

Packages launched outside the manager can be forced fullscreen by adding them
to `config_desktopLaunchInFullscreenPackages` in the device overlay
(`android_17/device/aopc/aopc/overlay/frameworks/base/core/res/res/values/config.xml`).
The list is build-time; the game page reports whether a package is already in
it. `tools/fullscreen-package.sh list|add|remove` edits it.

## On-screen overlay (`MapperService`)

`MapperService` is a foreground service (`mediaPlayback` type) started for a
mapped game. It owns every overlay window through `OverlayWindows`:

- Bar: app icon, status dot/text, enable switch, and buttons for **Mouse
  sensitivity**, **Edit layout**, **Hide controls**, and **Stop mapper**.
  Tapping the status text toggles on-screen control visibility. The status text
  and dot come from the engine blob.
- On-screen controls: one `FLAG_NOT_TOUCHABLE` indicator window per control.
  They are indicators, not touch targets; the engine injects all touches.
  Visibility is decided in `OverlayModels.Controls.visible()` from engine state
  (armed/enabled/look/held), hidden-by-player, editor-open, hide-while-aiming,
  and game-gone facts.
- HUD, crosshair (optional, 1–100% of screen short side, default 3), floating
  handle while hidden. All overlay windows are non-focusable in play mode.
  Control indicators and the crosshair use `TOUCH_THROUGH_FLAGS` so touches
  reach the game. The HUD takes touches only inside its draggable card; the
  bar and mouse panel are not touch-modal, so taps outside them reach the game.
- Mouse panel: plain overlay window on the right edge (not a platform
  `Dialog`, which took no touches over a game). Shows axis sliders, system
  multiplier, mouse DPI, **Match the mouse**, invert switch, **Lock the
  mouse**, and Save. Target selection uses `MapDocument.sensitivityTargets()`:
  POV first, else free look, else aim. If the layout has no look, the panel
  offers "Add a POV". Lock state reflects the engine's `look` flag.
- Editor: full-screen overlay window that captures every touch (the only
  mapper window without `FLAG_NOT_TOUCH_MODAL`). It is non-focusable except
  while the catalogue search field is focused; it then becomes focusable so
  typing works and returns to non-focusable afterwards.

The service tears everything down when the game's task is gone; it does not
follow back/minimise rules during the game. Hidden-by-player state is per
session. A refused window (for example missing `SYSTEM_ALERT_WINDOW`) leaves
the field cleared so later retries can create it.

F12 is caught by the engine only while a mapped game has focus. It sets the
engine's hotkey flag; the already-running service answers by restoring the
layout/overlay. It does not start a service or arm an unmapped game.

Settings persisted by the service in `aopc_hud` preferences: HUD X/Y fractions,
per-readout switches, resting control opacity (default 30%), crosshair on/off
and size. Mouse DPI and invert live in `MousePrefs`.

## Layout editor

The editor is the game page's editor button in the service, over the running
game. The board is a plain view (`EditorBoard`) at display resolution; chrome
is Compose (`EditorPanel`, `ui/EditorScreen.kt`).

- Top bar shows game title, engine counters, editor status and **Done**.
- Toggle row opens two cards (both can be open): **catalog** (chevron) and
  **misc/gear**. Catalog opens by default.
- Catalog: search field (focusable while searching), fixed 5-column lazy grid
  with app pseudo-tiles **Move**, **Macro** (not implemented; tile says a
  macro engine is coming), **Multiply**, **Order**, **Tap**, followed by the
  game's palette and the built-in palette. Each tile shows icon, name and bound
  key. A palette carries no coordinates; new controls are placed by
  `MapDocument` (bottom middle, avoiding occupied spots; POV/free look start at
  screen centre).
- Misc card: key size slider (80–300 dp layout default; per-key size can be
  changed by the corner handle, right-click or sheet; 0.5×–2×), **Hide while
  aiming**, **Button opacity** 0–100, **Crosshair** with size 1–100, HUD
  readout switches (frame rate, network).
- Per-control sheet (tap a key's gear, right-click or long press): physical
  key picker, type, direction (swipe), sensitivity sliders + DPI + Match the
  mouse (look/aim), modifier picker (only shift/ctrl/alt/meta gateable keys),
  size, interval/length where applicable (16–500 ms, default 40 tap / 60
  otherwise), more positions (another binding sharing the same key), delete.
  Free look has no key row: it is the middle mouse button.
- Stick editing: one control with four directional keys (WASD then IJKL, two
  sticks maximum), one size/throw; analog stick picks two axis codes and a
  dead zone slider.
- Board key labels show the bound key for single-key controls and the control
  name for multi-key controls; type is chosen on the sheet. Sights are shown
  on the editor board for placement but hidden in play mode except aim.
- Dragging a key writes and pushes the layout; slider commits happen on
  release, not per pixel. Save failures and framework push refusals surface
  as messages.

Editor dialogs that need input are separate focusable windows (or platform
dialogs in the service with the overlay window type/theme); the mouse panel
and editor cards remain overlay windows.

## Build and test

Repository source is `aopc-keymapper/`; the AOSP tree builds a staged copy at
`android_17/vendor/aopc/keymapper`. Always stage before a full build:

```sh
./tools/stage-keymapper.sh              # copy tracked sources into AOSP tree
./tools/build-keymapper-apk.sh          # platform-signed -> out/aopc-keymapper/GamesManager.apk
./tools/build-keymapper-apk.sh --release  # developer-signed -> .../GamesManager-release.apk
```

The shipping path is `./build.sh android` (`m GamesManager`). For a full tree
build, the native engine and outer framework are:

```sh
m libinputflinger
m framework-minus-apex services.core
m GamesManager
```

The app-only script runs aapt2/kotlinc/javac/d8/zipalign/apksigner and builds
the native library. `./tools/typecheck-java.sh` checks Kotlin against the
platform jar without a full build.

Checks without a device:

```sh
./tools/test-keymapper-native.sh              # C model tests
./tools/host-tests/run-host-tests.sh          # JVM/JUnit suite
python3 aopc-keymapper/tools/check-keymaps.py # shipped catalog/palette
python3 aopc-keymapper/tools/check-identities.py
./tools/precheck.sh                           # repository preflight
```

The host suite compiles the model and uses stand-ins for the platform classes
it needs; it reads source lists from `app/Android.bp`. A new test class must be
registered in both `app/tests/MapperTestActivity.kt` and
`tools/host-tests/com/aopc/keymapper/HostTestRunner.java`. The device harness
is a separate app, `com.aopc.keymapper.tests`; build/install/run it with:

```sh
./tools/build-keymapper-tests.sh
./tools/build-keymapper-tests.sh --engine
```

Its report is written to
`/data/user/0/com.aopc.keymapper.tests/files/mapper-test-report.txt` and logs
under `AopcMapperTest`. `--engine` runs live engine tests as root; those skip
inside the normal harness because framework calls need the platform signature.

Device measurement:

- Resolve the current device with `tools/port-device.sh`; never hard-code the
  address. `./tools/keymapper-launch.sh`, `keymapper-device-test.sh`,
  `keymapper-mouse-device-test.sh` and `keymapper-precision-device-test.sh`
  drive the live overlay/mouse paths.
- The mapper only sees hardware input. `adb shell input keyevent` goes through
  dispatch injection and does not exercise the engine's key path. Use
  `tools/uinput-keyboard.c` / `tools/uinput-mouse.c` or a kernel input node with
  `sendevent`, and search the log with `adb logcat -d -s AopcMapper`.
- `adb logcat -d -s AopcMapper` is the app/service tag. The per-tick detail is
  logged at debug by default; `setprop debug.aopc.mapper 1` raises it to info
  for the session (read once on service start).
- The engine's module logs on `GameKeyMapper`; a refused spec says why (unknown
  version, malformed record, bad count).
- The overlay only arrives through the player path: tap a game and Launch.

### Signing

The platform build signs with the platform key because `FILTER_EVENTS` is a
signature permission. `--release` signs with a developer keystore created
outside the repository on first use (`AOPC_KEYMAPPER_KEYSTORE`,
`AOPC_KEYMAPPER_KEYSTORE_PASSWORD` override it). A release build can browse
games, edit layouts and profiles, but cannot call the mapping engine and says
so on screen.

## Limits and traps

- The macro engine and Panda's "visual angle" second look are not implemented.
  A binding's `scriptId` slot is idle except for timelines; the Macro tile is a
  placeholder.
- A layout carries one anchor per binding; extra positions are extra bindings
  sharing a key and control id, edited as separate circles.
- Headless controller mappings (no hardware events in tests) cannot validate
  real input paths; verify with uinput on the device.
- Do not modify `android_17/frameworks/native` directly; changes belong in
  `patches/android/frameworks/native/` with a sequential `NNNN-` patch.
- `./tools/stage-keymapper.sh` is mandatory before Soong builds; a stale staged
  copy builds silently. `tools/precheck.sh` flags drift.
- `libaopc_keymapper` is plain C and must not add `libs`/`-lm` in its `cc_`
  blueprint; keep Android types out of `aopc_model.c`.
- `SYSTEM_ALERT_WINDOW` is signature-granted to the platform build. Without
  it, overlay windows are refused.
- The app's data directory starts almost empty; writers must create parent
  directories.
- This AOPC tree runs apps in `u:r:zygote:s0` with SELinux permissive;
  per-app domains are not active. Do not rely on domain transitions.
- A one-line assertion in a script is not evidence of runtime behavior; measure
  injected/dropped counters and rendered pixels on the device.
