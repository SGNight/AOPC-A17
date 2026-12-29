# Panda Mouse Pro: behavior and what AOPC takes from it

Panda Mouse Pro (PMP) is the commercial Android mouse-mapper app AOPC is measured against. It is a three-program system. The useful part is the input model, not the mechanism: PMP gets mouse input into a game by rooting the system, reading `/dev/input` from a daemon started by hand, and injecting `MotionEvent`s it constructs itself.

AOPC implements the same job inside `system_server`, where the input stack hands the mapper events before dispatch. What AOPC takes from PMP is behavior: which control does what, what shooting mode is, how key size is set, and how wheel and mouse movement become touches.

Measurements were taken on AOPC (`192.168.0.4:33445`, Android 17, SM-X910 identity) and from static artefacts. Observations and inferences are labeled. Unresolved items are listed in the limits section.

## Method and provenance

| Artefact | Identity | How it was read |
|---|---|---|
| `PandaMousePro.apk` | SHA-256 `c172dcf6a6069890a681eca89956dc339bf7384391df93e2fa5e302b947f7603`, `com.panda.mouse`, versionCode 1201 | REA inspect + jadx r2736 (`--deobf --deobf-res-name-source resources`) |
| `com.panda.mouseinject.dex` | SHA-256 `818c3f6d1519116c78f0610ecc22e9a52f4f601763e3c0438b848ecb969b8b10`, 479,004 B | Pulled from the system, decompiled separately |
| `com.panda.mouselibinject.so` | SHA-256 `0f7a12d9892f75aa79cfd3a24c56c97e09a48ceb107acb153199585a07a5a162`, 40,844 B, `EM_ARM` | `strings`, `file` |
| `x86_64com.panda.mouselibinject.so` | SHA-256 `ea206e2e767c78576fbeb0dbd5062dcd01c39834f1c73a6aa8de775c29c769dc`, 60,712 B, `EM_X86_64` | `strings`, `file` |

The REA inspection of the APK is the authenticated record:

- Evidence ID: `ev_f8f35d959bf78691d7435861129871113d012b3aa2962c1039175c80c0e112ec`
- Subject: `PandaMousePro.apk`, 27,257 classes, 1,780 resources

The plain jadx decompile was used for navigation (obfuscated names are stable across runs); findings are cited against the REA evidence.

The launch chain and ABI details are not repeated here. See [20-arm-compat.md section 3](20-arm-compat.md), measured 2026-10-16, which covers how the daemon starts and why it needs no bridge on AOPC.

## The three programs

```
PandaMousePro.apk  (com.panda.mouse, user app)
  ├─ UI: the control palette, the per-control settings, the layout editor
  ├─ the floating key window:  WindowManager.addView()  (czkeymap/SettingViewControllerImpl.java:593)
  └─ TCP client  ── ipc/{command,core,client,server}  ──┐
                                                        │  JSON over a loopback socket
                                                        │  (MotionEventBean, KeyEventBean, Command)
                                                        ▼
com.panda.mouseinject.dex  (root, app_process)          │
  ├─ com.chaozhuo.gameassistant.inject.InjectService    │
  ├─ convert/core/*        the conversion model         │
  └─ inject/input/*        a relocated copy of the framework's input classes
                                                        │
com.panda.mouselibinject.so  (the native half) ◀────────┘
  └─ opens /dev/input/event*, parses the evdev structs, calls back into the dex
```

Observation: the dex contains no overlay UI. Its only `WindowManager` references are two calls to `getSystemService("window")` used to read display metrics (`p000iL/Utils.java:265`, `p000iL/DisplayUtils.java:37`). There is no `View`, `ViewGroup`, or `LayoutParams` in it. The dex also carries three copies of hidden framework interfaces (`android.view.IDisplayFoldListener`, `android.view.IRotationWatcher`, `android.content.IOnPrimaryClipChangedListener`) that nothing in it references: leftover relocation weight.

The dex is the engine, not the floating keymapper. It reads the mouse and injects touches. The floating window is drawn by the APK as an ordinary `SYSTEM_ALERT_WINDOW`. AOPC has both halves: `GameKeyMapper` inside `libinputflinger` and `MapperService`'s overlay.

The native library is not the injector. Its strings are the evdev reader (`"/dev/input"`, `"open_device: device:%s, res:%d, error:%s"`, `"onOpenDeviceFromNative not found!"`, `"on open device device_name=%s"`, `"BTN_TOOL_MOUSE"`), and it registers five natives on `com/chaozhuo/gameassistant/inject/GetEventService`. Injection is Java, by reflection:

```java
// il1/ConvertHelper.java:319
ILLl = LI1Il.getClass().getMethod("injectInputEvent", InputEvent.class, Integer.TYPE);
```

Inference: PMP needs root, a hand-started daemon, and a private evdev reader because an ordinary app has no way to see raw mouse input or inject events into another app's window. AOPC's engine needs none of that: it is inside the dispatcher, receives events with deltas intact, and injects through the dispatcher.

## The tmp folder

PMP drops its runtime into `/data/local/tmp/2/`, and the daemon's process name is `com.panda.mouse:i`. Measured on AOPC after `activate.sh`:

| File | Size | What it is |
|---|---|---|
| `activate.sh` | 1,282 B | Entry point: `settings put global block_untrusted_touches 0`, wipes old artifacts, copies three scripts' payloads in, `chmod 777`, then runs `inject2.sh` |
| `inject2.sh` | 1,405 B | Starts the daemon: `nohup app_process -Djava.class.path=$TMP_PATH/com.panda.mouseinject.dex $TMP_PATH/ com.chaozhuo.gameassistant.inject.InjectService` once per dex present (gamepad, mouse, touch), all with the same class name, all output discarded |
| `nohup_activate.sh` | 108 B | `nohup sh /sdcard/.../activate.sh` |
| `com.panda.mouseinject.dex` | 479,004 B | The engine |
| `com.panda.mouselibinject.so` | 40,844 B | The evdev reader, `EM_ARM` |
| `x86_64com.panda.mouselibinject.so` | 60,712 B | The evdev reader, `EM_X86_64` |

`activate.sh` copies from three source directories (`/sdcard/Android/data/com.panda.{gamepad,touch,mouse}/files/scripts/`) and guards against stale artifacts with `rm -f "$TMP_PATH"/*.so "$TMP_PATH"/*inject.dex "$TMP_PATH"/*.sh` before copying, so a read-only `.so` from an older version cannot sit next to a newly copied dex.

`settings put global block_untrusted_touches 0` is the setting that matters: injected touches come from a `SOURCE_TOUCHSCREEN` device and would otherwise be dropped as untrusted. AOPC does not need it; the engine's events are injected through the dispatcher as the touchscreen itself.

## The mouse model

### Buttons are evdev codes

PMP uses evdev codes, not Android's:

| Code | Button |
|---|---|
| 311 | Left |
| 312 | Right |
| 313 | Middle |
| 314 | Side |
| 315 | Extra |
| 316 / 317 | Wheel up / down |

Observation (`com/chaozhuo/gameassistant/czkeymap/SettingViewControllerImpl.java:212`, `com/chaozhuo/gameassistant/czkeymap/bean/ModeConfig.java:74`, `com/chaozhuo/gameassistant/czkeymap/view/SettingView.java:1383`, `com/chaozhuo/gameassistant/convert/core/ConvertCenter.java:163`, `Ilil11ILI/SGameEventConvert.java:55`): 312 is the sight's default key, 311 is pinned to the fire control, and the engine branches on those numbers.

AOPC's engine uses its own pseudo-codes (`KEY_MOUSE_LEFT=-3` … `KEY_MOUSE_FORWARD=-8`, wheel `-1`/`-2`) because it sits below the framework's `MotionEvent` button encoding. The numbers differ; the model does not.

### A mouse action carries the absolute cursor position

Observation (`convert/core/liIli.java`, `convert/bean/ConvertMouseKeyAction.java`):

```java
public class ConvertMouseKeyAction extends ConvertKeyAction {
    public float scroll;
    public float f9x;   // absolute x
    public float f10y;  // absolute y
}
```

Every mouse event (move, button, or scroll) becomes one of these carrying the absolute cursor position at event time plus the wheel delta. The position comes from PMP's mouse tracker (`ILL11ll/liIli.java`), which keeps absolute x/y and per-event deltas and tracks button state by XOR-ing `getButtonState()`.

Inference: PMP does not get absolute position from the kernel; a mouse reports only relative axes. It integrates deltas in its own daemon because it must know where the pointer is to place injected touches.

AOPC does not need this. `GameKeyMapper` works in screen fractions and the look anchor is a fixed point on the board, so it never needs the cursor position.

### The sight and shooting mode

PMP's `SightView` is type 10. Its strings describe the model (`res/values/strings.xml`):

- `sight_description`: "Right-click to toggle shooting mode. In shooting mode, move the mouse to control the camera. Place this key on the right side of the screen."
- `sight_guide_content`: "1. Add the Sight key to the right side of the game screen; 2. Press ~ to hide the cursor and control the camera; 3. Press it again to show the cursor; 4. Tap the Sight key to assign a different shortcut; 5. Additional options are available in its settings."
- `sight_area` / `sight_area_tips`: "Limit mouse movement area" / "When the pointer reaches the boundary, the touch point is released and pressed again"
- `keyview_setting_secondary_sight_key`: "Hold to show the cursor"

Observation (sight model, `iIiI1/Iii1lill1.java`): the first call initializes the anchor from the model's absolute x/y; later calls add accumulated deltas and push the result out of the allowed area. `args2 & 1` is the KEYUP_SWITCH flag: when set, the touch is released after `(args2 >> 5)` milliseconds (default 150). The default sight area is centre ±0.2 horizontally and 0.1…0.9 vertically (`com/chaozhuo/gameassistant/czkeymap/view/SettingView.java:229`).

Observation (`com/chaozhuo/gameassistant/convert/core/ConvertCenter.java:163`): the special mode is entered when the sight is bound to 312 (right button) and no 315 mapping exists.

PMP's shooting mode:

1. A toggle: one press hides the cursor and captures the mouse; the next gives it back.
2. Mouse movement drives a touch at the sight anchor and pans the view.
3. The touch has a bounded area; at the boundary it lifts and presses again so panning never stops and the game does not see a jump.

AOPC's `GameKeyMapper` already had this model for POV and lock. AOPC takes the interaction shape: one control for the look, a separate toggle, a fire that works while the look is on, and a bounded pan that re-presses at the edge.

### The fire

`FireView` is type 9. `fire_description` says "Left-click to fire in shooting mode. Place this key over the game's fire button." and `keyview_setting_fire_using_lmb` says "Fire using left mouse button".

Fire is a key placed over the game's fire button; tapping it puts a finger there. The left mouse button can drive it instead (`com/chaozhuo/gameassistant/czkeymap/SettingViewControllerImpl.java:253` rewrites a fire bound to another code onto 311).

Unresolved: `KeyMappingInfo.ARGS2_FIRE_MODE = 8` (bit 3 of `args2`) is defined in the dex but has no consumer in the decompiled app classes, while `args2 & 4` is demonstrably the random-jitter flag. Whether holding fire also holds the sight could not be settled statically. AOPC does not need the answer: its engine holds the look down on its own (`mShootCount > 0` keeps the POV down).

### The wheel

Observation (`liIli/ConvertManager.java:870-896`): a scroll becomes a synthetic `KeyEvent` with keyCode 316 or 317, debounced 420 ms in the same direction, with key-up posted 50 ms later. PMP also offers zoom via `tv_scroll_zoom_title`: "Hold the key and scroll the mouse wheel to zoom in or out".

AOPC's engine already turns the wheel into a key (`KEY_WHEEL_UP=-1`, `KEY_WHEEL_DOWN=-2`). The app had a "ctrl + wheel zooms" option that nothing implemented because the engine had no zoom code. That gap is closed with a real control.

### The zoom

`ZoomKeyView` is type 36 (and 37 for its second half). `zoom_description`: "Use two keys to simulate a two-finger pinch gesture for zooming in and out."

PMP's zoom is a pinch: two keys, one per finger. AOPC chose a simpler control for the same job: the right mouse button taps one dedicated on-screen Zoom key. The same idea, the mouse drives a control that would otherwise need two fingers, but with one finger instead of two.

### Touch synthesis

Observation (`convert/core/Ilil11ILI.java`, `MotionEventControl`): up to 12 simultaneous pointers, each bound to a key code, packed into one `MotionEvent`:

```java
MotionEvent.obtain(downTime, uptime, action, pointerCount, props, coords,
                    0, deviceId, 0, 4098, 0)
//                                        ^^^^ SOURCE_TOUCHSCREEN, and the touchscreen's device id
```

`downTime` is shared by all pointers, pointer ids are sorted, and the action is `ACTION_DOWN`/`ACTION_UP` for a single pointer and `ACTION_POINTER_DOWN`/`ACTION_POINTER_UP | (index << 8)` for multiple.

Inference: AOPC's engine does the same one pointer at a time with the same result, because the game sees ordinary touches either way; AOPC never has to fake the device id.

## Control catalogue

From `KeyInfo.type` assignments in the view constructors:

| Type | Control | Type | Control |
|---|---|---|---|
| 0 | KeyView (plain) | 30 | VisualAngleView |
| 1 | BaseStretchView / CompassView | 31 | SmartBackpackView |
| 5 | CrossView | 32 | MultiplyKeyView |
| 6 / 7 | JoystickView (left / right) | 33 | SwipeKeyView |
| 8 | MouseView | 34 | OrderKeyView |
| 9 | FireView | 36 / 37 | ZoomKeyView |
| 10 | SightView | 38 | SightPosView (gyro) |
| 11 | CursorPosView | 40 | OffCarView |
| 12 | SmartView | 49 | DropView |
| 20 | SmartCancelView | 28 | MacroKeyView |

The mouse palette for `com.panda.mouse` offers types `[0, 1, 31, 10, 9, 12, 8, 32, 33, 34, 40, 30, 28, 36, 49]` in three groups: key / compass / multiply / swipe / order / macro / zoom; backpack / sight / fire / off-car / visual-angle / drop; smart / mouse.

### What the daemon does with the types (second pass, 2026-11-03)

The catalogue is the app's vocabulary; the daemon's code is the mechanism. The two are further apart than type numbers suggest.

The daemon has an executor for eleven of the twenty types:

| Type | Daemon executor |
|---|---|
| 6 / 7 joysticks | `iIiI1/Iii1lill1.java` |
| 10 sight | `iIiI1/Iii1lill1.java` |
| 11 cursor position | `convert/core/ConvertCenter.java` |
| 30 visual angle | `iIiI1/LL1ili1lI.java` and `iIiI1/iIiI1.java` |
| 31 backpack, 40 off-car | `Ilil11ILI/Ilil11ILI.java`; they drive the fire machine |
| 32 multiply | `iIiI1/l1LLlI.java` |
| 33 swipe | `iIiI1/Ill1iI1.java` |
| 34 order | `iIiI1/ilI1.java` |
| 36 / 37 zoom | `iIiI1/l1lIi.java` |
| 49 drop | `Ilil11ILI/il1.java` |

Other types (cross 5, mouse 8, smart 12, smart cancel 20) have no executor. The daemon turns the key into a touch at the control's own place, and the type selects only the icon and settings sheet.

Measured executor behavior:

| Type | Behavior and evidence |
|---|---|
| 1 BaseStretch | The stretch handle: dragging `btn_stretch` sets the control's own scale, clamped to `[0.5, 2.0]` (`com/chaozhuo/gameassistant/czkeymap/view/BaseStretchView.java:85`) |
| 1 Compass | Four sub-controls (`type` 1–4) sharing one `specialClass` UUID (`view/CompassView.java`) |
| 11 CursorPos | The stored cursor position; created automatically at screen centre whenever a sight exists, carrying the sight's radius (`com/chaozhuo/gameassistant/czkeymap/bean/ModeConfig.java:71-84`); read by the daemon at `com/chaozhuo/gameassistant/convert/core/ConvertCenter.java:166-174` |
| 30 VisualAngle | A second look: its own pointer id, its own touch at its own place, and while held the normal sight's touch is released (`iIiI1/VisualAngleEventModel.java:235-279`) |
| 32 Multiply | Repeat taps: count is `operate & 0xFF` (1 and 255 both mean "until key release"), duration is `totalTime`, step is `totalTime / count`, touch held for `min(args, max(step-1,1))` ms (50 by default). `args2 & 2` takes position from the command's first point; `args2 & 4` jitters by ±8 px (`iIiI1/MultiplyEventModel.java:41-211`) |
| 34 Order | A group of N sub-controls sharing a `specialClass` UUID, sorted by `operate`; `args == 1` runs the whole sequence with delays, otherwise each press steps to the next point (`iIiI1/ilI1.java:60-135`) |
| 40 OffCar | Shares the fire machine; on release posts a 300 ms delayed cancel (`Ilil11ILI/Ilil11ILI.java:267-301`) |
| 49 Drop | Drag from the mouse cursor to the control's own place, animated over `totalTime / 8` steps, with an 80 px snap when horizontal distance is small (`Ilil11ILI/il1.java:94-150`) |

Inference: PMP's twenty control types are one mechanism with twenty names: a key, a place, an `operate` saying tap or hold, plus a script, group, second pointer, or cursor for four of them. The type number selects the icon and settings sheet, not the machinery. This is why AOPC can provide the same behaviors with fewer types; see [21-keymapper.md](21-keymapper.md).

## Global size slider and key size

Observation (`com/chaozhuo/gameassistant/czkeymap/view/KeyMapView.java:88`):

```java
KeyMapView.this.f27043Lli1.liIli().scale = (customSeekBarView.getProgress() * 0.015f) + 0.5f;
```

The seek bar runs 0…100, so scale runs 0.5…2.0. It is applied to board controls (`KeyMapView.java:98-107`):

```java
float f = (i * 0.015f) + 0.5f;
for (Object o : controls) {
    BaseView baseView = (BaseView) o;
    if (!(baseView instanceof BaseStretchView)) {
        baseView.setScale(f);   // excluded: the stretch controls keep their own size
    }
}
```

Observation: `radiusRatio` has no min/max clamp; the invariant is `radius_px = radiusRatio * max(screenW, screenH)`, a fraction of the long side. Stretch views have their own handle (`btn_stretch`) whose scale is separately clamped to `[0.5, 2.0]`.

AOPC's version:

- It is a size in dp, not a scale factor, so it means the same on a different screen, with hard limits (80 dp to 300 dp) where PMP's slider is relative and unbounded at the ends.
- There is a layout-wide value and a per-key value, because movement keys were too large and had no per-key size.
- The radius is a fraction of the screen's short side in AOPC's engine, so size is converted back to a fraction at write time.

Per-key size is drawn only, by design. PMP's size is the touch size: its `radiusRatio` becomes `keyMappingInfo.distance` in pixels and is handed to the injector. AOPC's engine injects a point and never used a radius for touch size, so AOPC's per-key size changes what the player sees and nothing else.

The movement control is one control, like PMP's Compass: four direction keys share a stick index, the engine gives them one pointer, and they are drawn as one disc with a tick per direction. The stick has one size and one throw, and the four keys cannot drift apart.

## Macro language

`convert/bean/CommandInfo.java` names PMP's macro commands:

```
click, multiclick, slide, delay, longpress, multipress, release,
enterShootingMode, exitShootingMode, loop, endloop,
key, keydown, keyup, keyrestore
```

`enterShootingMode` / `exitShootingMode` are AOPC's lock named from the game's perspective. The rest (`loop`/`endloop`, `slide`, the `keydown`/`keyup`/`keyrestore` triple) is a scripting layer AOPC does not have yet.

## What AOPC takes and refuses

Takes:

| PMP | AOPC |
|---|---|
| Sight (type 10) | **Look** control: one control, mouse movement drives the view |
| Sight toggle | **Middle mouse button** (`MOUSE_MIDDLE`), fixed, as a latch: one press hides the cursor, the next gives it back (engine patch 0024) |
| Fire (type 9) | Existing **Fire** control on `MOUSE_LEFT` |
| Wheel as a key (316/317) | Already present (`KEY_WHEEL_UP`/`KEY_WHEEL_DOWN`) |
| Zoom (type 36) | **Zoom** control, tapped by the **right mouse button** |
| Global scale slider (0.5…2.0, stretch excluded) | **Key size** slider, 80 dp to 300 dp, plus per-key size |
| Bounded pan that re-presses at the edge | Already present (`movePovLocked`) |

Refuses:

| PMP | Why |
|---|---|
| Root daemon and `/dev/input` reader | AOPC's engine sits in the input stack, receives events with deltas, and injects through the dispatcher |
| TCP IPC between app and engine | AOPC's app talks to the engine through `InputManagerGlobal.setGameKeyMap` |
| `app_process` bootstrap | That daemon is a root process with a private native reader |
| `settings put global block_untrusted_touches 0` | AOPC's touches are injected as the touchscreen |

## Limits of this analysis

- Frida on AOPC needs three setup steps, all covered in the 2026-11-15 session: `frida-ps -U` enumerates, but an attach must load the Java bridge through `tools/frida/frida-run.py` because Frida 17 removed the bridge from the injected agent; Panda's classes are reachable only after rebinding the class loader because the app splits its dexes and the bridge's default loader sees none of them. An earlier note from 2026-11-02, written before the app was installed and before loader rebinding was found, said Frida failed; it is superseded for Panda's app, though its reason still describes AOPC's Houdini processes.
- PMP's floating overlay could not be brought up on AOPC. The app's process is frozen by Android's app freezer (`do_freezer_trap`) as soon as a game takes the foreground, and its foreground service (`SupermeGuardService`) never starts. `am set-inactive com.panda.mouse false` does not prevent the freeze, and `am start-foreground-service` answers "Error: Not found; no service started." The ARM64 `libnms.so` also fails to load on x86_64 ("is for EM_AARCH64 (183) instead of EM_X86_64 (62)"). The licence overlay was bypassed without patching: `LicenseCheckerActivity` always takes the Play branch, and `KeymapsActivity`, `DrawOverlayActivity`, `CursorsActivity`, and `AddAppActivity` extend `BaseActivity`, so cold-starting one of those shows the real UI.
- Fire to sight coupling is unresolved.
- Recoil and gyro sight were read but not implemented. PMP's recoil repeats every 10 ms with `speed = recoilSpeed * 0.0585 + 3.075`; gyro sight (`SightPosView`, type 38) moves the sight by `width / 5` per event. Gyro is impossible on AOPC: `dumpsys sensorservice` answers "No Sensors on the device".
- The macro language is catalogued but not implemented.
- PMP's runtime behavior was never observed. The mechanism is measured from the daemon's code and the live app, but its feel (how far a mouse pixel moves the view, how fast multiply repeats) was not, because the overlay never came up over a game.

## Reproducing the static analysis

```sh
# The REA record (export the pinned JADX MCP jar in the shell)
export REA_JADX_MCP_JAR=$HOME/.local/share/rea/android/jadx-headless-mcp-0.7.1-all.jar
rea doctor | grep -A6 "name: jadx"
rea inspect-android-package PandaMousePro.apk --format md

# The two decompiles
jadx --deobf --deobf-res-name-source resources -d /tmp/pmp-deobf    PandaMousePro.apk
jadx --deobf -d /tmp/pmp-engine-deobf                              com.panda.mouseinject.dex

# The daemon's files
adb shell ls -l /data/local/tmp/2/
```

The daemon's artefacts are pulled from the running system, not from the APK: `activate.sh` copies them out of `/sdcard/Android/data/com.panda.mouse/files/scripts/` at run time.

## Stretch handle, Compass, and hide behavior

Measured 2026-11-03 against the same APK as above (SHA-256 `c172dcf6…`). The method was live: the app was installed on AOPC (`com.panda.mouse`, versionCode 1201, `primaryCpuAbi=x86_64`, running natively), `frida-server` 17.24.3 was started (`./tools/frida/frida.sh up`), and the Java bridge attached to the running process. The decompile was re-run with a rename mapping so obfuscated names read as the names Panda retained.

Citations are file and line in that decompile; results confirmed on the running system are labeled.

### Four answers

| # | Question | Evidence | AOPC behavior |
|---|---|---|---|
| Q1 | Where does the stretch handle sit, and is it drawn over a running game? | `com/chaozhuo/gameassistant/czkeymap/view/BaseStretchView.java:40` binds the handle with `findViewById(C2338R.id.btn_stretch)`, and `:42` gives it the view's own `OnTouchListener`. `:51-54` (`Iii()`) hides it with `setVisibility(8)`; `:64-67` (`mo8596iL()`) shows it with `setVisibility(0)`. These are the playing-state and editing-state pair inherited from `BaseView` (`com/chaozhuo/gameassistant/czkeymap/view/BaseView.java:118-125` hides delete and settings buttons while playing; `:385-392` shows them while editing). | The handle is editor-only, is not drawn over a running game, and AOPC's handle follows the same rule. |
| Q2 | Does scale change the touch radius or only the drawn size? | Both, and the size is a real number. `BaseStretchView.java:85`: `setScale(Math.max(Math.min((base + (rawX - startRawX)) / getWidth(), 2.0f), 0.5f))`, clamped to 0.5…2.0. `BaseView.java:96-99` (`ILLl()`) converts drawn size to radius: `setRadiusRatio((getHeight() * getScaleY() * 0.5f) / Math.max(widthPixels, heightPixels))`. That ratio becomes the injected touch radius: `Il1LliiI/Iii1lill1.java:353`: `keyMappingInfo.distance = (int)(keyInfo.radiusRatio * Math.max(widthPixels, heightPixels))`, in pixels, handed to `ConvertCenter.java:598`. | Panda's size is the touch size. AOPC's engine injects a point and never used a radius for touch size, so AOPC's per-key size is drawn only. |
| Q3 | What is the Compass's own size, and is it one number for four sub-keys? | One number for four. `CompassView.java:251-259` builds four `KeyInfo`s (types 1–4) sharing one `specialClass` UUID (`:252`, `:256`). `CompassView.java:173-181` (`getRadiusRatio()`) returns the first sub-key's `radiusRatio`. `CompassView.java:93-104` (`LI1Il()`) writes the view centre into all four `keyPosList`s (`:99`), so the four directions cannot drift apart. | AOPC's movement control is one control with four directions and one size. The four directions share position and size. |
| Q4 | What does Panda's hide-layout leave behind? | The floating handle survives; the layout does not. `com/chaozhuo/gameassistant/czkeymap/ViewManager.java:281-405` (`ILL(String)`) is the command dispatcher: `switchKeymappingScreen:false` / `switchKeymappingButton:false` (`:288`), a `switchKeymapping…` prefix (`:308`), and `switchVisibility` (`:332`). `switchVisibility` flips the per-app visibility map (`:338`) and posts the runnable that removes key windows (`ViewManager.java:193-220`, `Ilil11ILI` runnable: `removeView(FloatView)` at `:201`, `f26808Iii1lill1.removeAllViews()` at `:207`). `FloatView` (`czkeymap/view/FloatView.java`) is a `RelativeLayout` in its own `WindowManager` window (the floating panda head), added separately from the key layout at `ViewManager.java:150`. | AOPC's hide removes the keys and overlay and leaves a small floating handle of its own in its own window, not part of the key layout. AOPC's resize handle and floating handle are different controls: resize belongs to one key; the floating handle is global and survives hide. |

### AOPC interpretation

1. The resize handle is per key and editor-only. It sits on the key it resizes, appears only while editing, and disappears when the game starts. AOPC takes the per-key part and drops the shared part: the handle is bound to one binding, not a class of controls.
2. AOPC's size is the size of the key, not the touch. Panda's `radiusRatio` becomes the injected touch radius in pixels, so resizing a key resizes the touch the game receives. AOPC's engine injects a point, so resizing a key resizes the key. The movement disc keeps its throw (`r`) when size changes, and the joystick's `r` stays the throw.
3. The movement control is one control: four directions, one size, one position.
4. Hide leaves a floating handle: not a key and not part of the layout, but a small always-present handle in its own window.

### Confirmed on the running system

| What | How | Result |
|---|---|---|
| App runs natively | `dumpsys package com.panda.mouse` | `primaryCpuAbi=x86_64`; installed APK SHA-256 `c172dcf6…`, identical to the analyzed copy |
| Frida attaches and Java bridge works | `./tools/frida/frida.sh run com.panda.mouse` | `Java.available: true`; `Java.version` reported; live class enumeration ran inside the app |
| Mapping data is present | `adb shell cat /data/local/tmp/desktop.json` | Live layout: four `joystick` bindings with `dx`/`dy` (one per direction, all `r` 0.11), `MOUSE_LEFT`/`hold`/"Fire", `MOUSE_MOVE`/`pov`/"Look", `MOUSE_MIDDLE`/`lock`, `MOUSE_RIGHT`/`zoom`/"Zoom", and `"keySize": 64.0` |
| Daemon files are APK assets | `activate.sh` pulled from the system | Copies `/sdcard/Android/data/com.panda.mouse/files/scripts/*` into `/data/local/tmp/2/` then runs `inject2.sh`; `assets/dic` is XOR-obfuscated with key `dic` and decodes to a 32-bit x86 ELF |
| Daemon starts | `sh /data/local/tmp/2/inject2.sh` | `com.panda.mouse:i` appears; `x86_64com.panda.mouselibinject.so` is mapped into it; `com.panda.mouseinject.dex` is mapped as its class path |

Injection into the game did not happen on AOPC, the same Houdini-shaped wall as AOPC's Frida work. The daemon process started and loaded its library, but the game's `/proc/<pid>/maps` shows no injected library and `TracerPid: 0`. The games (`com.gamedevltd.modernstrike`, `com.king.candycrushsaga`) are arm64-v8a under Houdini, while PMP's daemon injects into a native x86_64 target. This is not an AOPC defect; it is why AOPC does mapping inside `system_server` instead of by injection.

### What AOPC does not take

- Panda's injection mechanism. AOPC injects from the input stack, not from a daemon poking another process. Nothing of `mouselibinject` is copied.
- Panda's radius-as-touch-size. AOPC's size is drawn; the engine's radius is the joystick's throw. Copying the number would change what the engine sends.
- Panda's one-size-for-a-class-of-controls. AOPC's size is per key, so Fire and Zoom on the same layout can differ.

### Rename mapping

Obfuscated names in Panda's dex are stable, and R8 retained the original names of important classes as a `static final String`:

| Obfuscated | Name Panda kept |
|---|---|
| `czkeymap.Iii` | `ViewManager` |
| `czkeymap.Iii1lill1` | `IpcClientManager` |
| `czkeymap.Ilil11ILI` | `SettingViewControllerImpl` |
| `czkeymap.liIli` | `CrosshairController` |
| `czkeymap.view.BaseView` | `BaseView` |
| `czkeymap.view.KeyMapView` | `KeyMapView` |
| `czkeymap.view.SettingView` | `SettingView` |
| `inject.InjectService` | `InjectService` |
| `inject.input.L1i11iI` | `TouchInputMapper` |
| `inject.input.iI1` | `KeyboardInputMapper` |
| `inject.input.liIli` | `CursorInputMapper` |

A ProGuard-format mapping fed to jadx renames the rest:

```
com.chaozhuo.gameassistant.czkeymap.Iii      -> com.chaozhuo.gameassistant.czkeymap.ViewManager:
    void ILL(java.lang.String) -> toggleKeymap
com.chaozhuo.gameassistant.czkeymap.Iii1lill1 -> com.chaozhuo.gameassistant.czkeymap.IpcClientManager:
```

```sh
jadx --mappings-path mappings.txt -d /tmp/pmp-renamed PandaMousePro.apk
```

Note: `--rename-mappings.format=PROGUARD_FILE` is a `--rename-flags` sub-option, not a top-level flag; passing it standalone makes jadx exit with `Unknown option`. If omitted, jadx auto-detects a ProGuard mapping.

IDA was not needed for the four answers; they come from the jadx decompile of the app's dex. The IDA pass over `assets/dic` (the XOR-obfuscated 32-bit helper) is a separate artefact.

## Live app session, 2026-11-15

Measured on AOPC (`192.168.0.2:33445`) with the same APK (`com.panda.mouse`, `primaryCpuAbi=x86_64`) and `frida-server` 17.24.3 as root. This runtime comparison corrects two earlier assumptions: that Frida could not work on AOPC, and that Panda's settings live in a DataStore.

### What works and the three prerequisites

| Step | What it takes | Without it |
|---|---|---|
| 1. Bridge | `tools/frida/frida-run.py` loads Frida 17's Java bridge by hand | `Java` is undefined and the script dies with a `TypeError` that looks like the app's fault |
| 2. Loader | `Java.classFactory.loader = <the loader that holds the class>` | `ClassNotFoundException` on every Panda class: the app splits its dexes and the bridge's default loader sees none of them |
| 3. Query | `Java.enumerateMethods('*!<method>')` | `Invalid query; format is: class!method`; the wildcard form `'*<method>*'` is not accepted |

Measured: `Java.enumerateClassLoaders` returned 9 loaders on a fresh launch (12 on a second launch after more of the app had run). Loader #3 holds `com.chaozhuo.gameassistant.czkeymap.bean.KeyMapConfig`, `com.chaozhuo.gameassistant.czkeymap.liIli` (`CrosshairController`), and `Il1LliiI.iIiI1` (the settings class). Other loaders hold the app's own code and framework classes.

Frida 17's setter changed: `Java.ClassFactory.setClassLoader(loader)` throws `TypeError: not a function`; `Java.classFactory.loader = loader` works. A probe that fails on the first is not evidence that the class is missing.

The app process does not survive between sessions. After one attach and detach, the next `frida-run.py` answered `unable to find process with pid 18165` while `pidof` still reported the pid. Restart it with:

```sh
adb shell am start -n com.panda.mouse/com.chaozhuo.gameassistant.homepage.KeymapsActivity
```

`KeymapsActivity` extends `BaseActivity`, so it bypasses the licence gate. One attach per launch is the practical limit.

### Crosshair bitfield and package scope

Observation (`com.chaozhuo.gameassistant.czkeymap.bean.KeyMapConfig`, read live): the crosshair is one `int`, `crosshairInfo`:

| Bits | Mask | Meaning |
|---|---|---|
| 0–3 | `MASK_CROSSHAIR_VISIBILE = 15` | Non-zero: crosshair shown |
| 4–7 | `MASK_CROSSHAIR_TYPE = 240` | Shape: `crosshair_type_1` … `crosshair_type_5` (five) |
| 8–11 | `MASK_CROSSHAIR_COLOR = 3840` | Color: white, red, yellow, blue, purple, green (six) |
| 12–19 | `MASK_CROSSHAIR_SIZE = 1044480` | Size 0–100; 0 means 50 |

Size is not a percentage. Drawn size is the `crosshair_size` dimension multiplied by `0.3 + size × 0.02`, so the slider covers 0.3…2.3 of the base dimension (`CrosshairController.Iii1lill1` and `view/SettingView.iliII()`).

Observation: the crosshair is an `AppCompatImageView` with a color filter, in its own `WindowManager` window (`TRANSLUCENT`, `alpha = 0.8`, gravity `CENTRE`), with flags that keep it away from touches. It is not part of the key windows; it is added and removed separately.

Observation (`ilI1.LlLI().lIILLiLl1(pkg, false)`): the config is looked up by package name, so the crosshair is per game, not global.

### Where settings live

Settings are SharedPreferences. The file name is `keymap_prefs` (`Il1LliiI/iIiI1.java:106`), read with `getSharedPreferences(f12630liIli, 0)`; cloud-sync preferences are `cloud_sync`. The same class holds `KEY_FLOATVIEW_SCALE` (default 0.8), `KEY_GAMEPAD_STYLE`, `KEY_STATUS_INFOBAR_Y`, and `key_touch_translated`.

The DataStore on the system is Firebase's, not Panda's. On a system where Panda was never configured, `files/datastore/` holds only the Firebase heartbeat (`FirebaseHeartBeat….preferences_pb`) and `firebaseSessions/`. Panda's settings are not in a DataStore.

`keymap_prefs.xml` does not exist on a fresh install; the app writes it only when something is saved. What exists is `com.chaozhuo.gameassistant_SP_APP_MANAGER.xml`, whose single key is `KEY_APP_ADD_LIST`, a comma-separated list of packages the player added.

### Runtime names and the decompile

Correction: `extraction/mappings/class-index.tsv` claims its `runtime_fqn` column is the name the system loads, and for classes jadx moved into a `p<digits><letters>` package it treats the package declaration inside the file as authoritative. That is wrong here: no dex in the APK contains a `p<digits>` package. Real runtime names are the short R8 names (`LI1/…`, `Li1iiI/…`); jadx invented `p279l1I`-style names to break collisions between classes sharing a simple name.

Concretely, the config manager the decompile calls `p279l1I.ilI1` has no reachable name. The dex holds 80 distinct `<package>.ilI1` classes; the right one must be found by the method it carries, `Java.enumerateMethods('*!lIILLiLl1')`, which only sees loaded classes. On a fresh launch only two Panda classes are loaded: the `KeyMapConfig` bean and `CrosshairController`. The manager arrives when the overlay is armed.

A hook naming a class from the decompile can work (the two classes above were reached by name), but one naming a class jadx moved cannot. The class index's claim that it can makes the failure look like a missing class.

### What AOPC takes from the live session

- The crosshair exists in AOPC: a drawn white cross with a dark underlay in its own `FLAG_NOT_TOUCHABLE` window over the game, the same placement Panda uses and for the same reason: it sits where the engine injects.
- Differences are explicit. Panda's crosshair is a tinted bitmap with five shapes, six colors, a size that scales a base dimension, and per-package scope. AOPC's is one drawn cross, one color, one size, global (a single preference), with size as a percentage of the screen short side. A shape picker and color picker would add settings to a screen used mid-game.
- Shooting mode matches. Panda's is a toggle; AOPC's engine does the same via patch 0024, which replaces hold with a latch flipped once per press so a second free look on the same key cannot cancel it.
- AOPC does not take the per-package crosshair, the five shapes, the six colors, or the macro language.
