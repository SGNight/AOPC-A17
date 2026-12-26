# Panda Mouse Pro: what it does, and what the port takes from it

Panda Mouse Pro (PMP) is the commercial Android "mouse mapper" the port is measured
against. It is a three-program system, and the point of this page is that **the part
of it worth copying is the model, not the mechanism**: PMP gets its mouse into a game
by rooting the device, reading `/dev/input` from a daemon started by hand, and
injecting `MotionEvent`s it builds itself. The port already has a better place to do
the same job — inside `system_server`, where the input stack hands the mapper the
events it is about to dispatch — so what the port takes from PMP is the *behaviour*:
which control does what, what the "shooting mode" is, how the size of the keys is
set, and how the wheel and the mouse movement are turned into touches.

Everything here was measured on the port's own device (`192.168.0.4:33445`,
Android 17, SM-X910) and on the static artefacts. Observations are marked as
observations; the inferences are marked as inferences; the things that stayed
unresolved are in §8 and are not dressed up.

## 1. Method and provenance

| artefact | identity | how it was read |
|---|---|---|
| `PandaMousePro.apk` | sha256 `c172dcf6a6069890a681eca89956dc339bf7384391df93e2fa5e302b947f7603`, `com.panda.mouse`, versionCode 1201 | REA inspect + jadx r2736 (`--deobf --deobf-res-name-source resources`) |
| `com.panda.mouseinject.dex` | sha256 `818c3f6d1519116c78f0610ecc22e9a52f4f601763e3c0438b848ecb969b8b10`, 479 004 B | pulled off the device, decompiled separately |
| `com.panda.mouselibinject.so` | sha256 `0f7a12d9892f75aa79cfd3a24c56c97e09a48ceb107acb153199585a07a5a162`, 40 844 B, `EM_ARM` | `strings`, `file` |
| `x86_64com.panda.mouselibinject.so` | sha256 `ea206e2e767c78576fbeb0dbd5062dcd01c39834f1c73a6aa8de775c29c769dc`, 60 712 B, `EM_X86_64` | same |

The REA inspection of the APK is the authenticated record:

- **Evidence ID** `ev_f8f35d959bf78691d7435861129871113d012b3aa2962c1039175c80c0e112ec`
- subject `PandaMousePro.apk`, 27 257 classes, 1 780 resources.

The plain jadx decompile was used for navigation (the obfuscated names are stable
across runs) and the REA evidence is what the findings are cited against.

The launch chain and the ABI story are **not** repeated here: they are in
[20-arm-compat.md §3](20-arm-compat.md), which was measured on 2026-10-16 and is the
authority on how the daemon is started and why it needs no bridge on this port.

## 2. The three programs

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

**Observation.** The dex contains no overlay UI. The only `WindowManager` references
in the whole decompiled dex are two calls to `getSystemService("window")` used to read
the display metrics (`p000iL/Utils.java:265`, `p000iL/DisplayUtils.java:37`); there is
no `View`, no `ViewGroup` and no `LayoutParams` in it. The dex also carries three
copies of @hide framework interfaces (`android.view.IDisplayFoldListener`,
`android.view.IRotationWatcher`, `android.content.IOnPrimaryClipChangedListener`)
that nothing in it references — dead weight carried along by the relocation.

**So the answer to "is the dex the floating keymapper?" is no.** The dex is the
*engine* — it reads the mouse and injects the touches. The floating window is drawn
by the APK, as an ordinary `SYSTEM_ALERT_WINDOW`. The port has both halves already:
the engine is `GameKeyMapper` inside `libinputflinger`, and the floating window is
`MapperService`'s overlay.

The dex's native library is the third piece, and it is worth being precise about it:
it is **not** the injector. Its strings are the evdev reader — `"/dev/input"`,
`"open_device: device:%s, res:%d, error:%s"`, `"onOpenDeviceFromNative not found!"`,
`"on open device device_name=%s"`, `"BTN_TOOL_MOUSE"` — and it registers five natives
on `com/chaozhuo/gameassistant/inject/GetEventService`. The injection itself is
Java, by reflection:

```java
// il1/ConvertHelper.java:319
ILLl = LI1Il.getClass().getMethod("injectInputEvent", InputEvent.class, Integer.TYPE);
```

**Inference.** PMP needs root, a hand-started daemon and a private evdev reader
because it is an ordinary app and the framework gives an ordinary app no way to see
raw mouse input or to inject events into another app's window. The port's engine
needs none of that: it is inside the dispatcher, it is handed the event with its
deltas still intact, and it injects through the dispatcher itself.

## 3. The tmp folder on the device

PMP drops its runtime into **`/data/local/tmp/2/`**, and the daemon's process name is
`com.panda.mouse:i`. Measured on the port's device after `activate.sh`:

| file | size | what it is |
|---|---|---|
| `activate.sh` | 1 282 B | the entry point: `settings put global block_untrusted_touches 0`, wipes the old artefacts, copies the three scripts' payloads in, `chmod 777`, then runs `inject2.sh` |
| `inject2.sh` | 1 405 B | starts the daemon: `nohup app_process -Djava.class.path=$TMP_PATH/com.panda.mouseinject.dex $TMP_PATH/ com.chaozhuo.gameassistant.inject.InjectService` — once per dex present (gamepad / mouse / touch), all with the same class name, all output discarded |
| `nohup_activate.sh` | 108 B | `nohup sh /sdcard/.../activate.sh` |
| `com.panda.mouseinject.dex` | 479 004 B | the engine (see §2) |
| `com.panda.mouselibinject.so` | 40 844 B | the evdev reader, `EM_ARM` |
| `x86_64com.panda.mouselibinject.so` | 60 712 B | the evdev reader, `EM_X86_64` |

`activate.sh` copies from three source directories — `/sdcard/Android/data/com.panda.{gamepad,touch,mouse}/files/scripts/` — and its stale-artifact guard is `rm -f "$TMP_PATH"/*.so "$TMP_PATH"/*inject.dex "$TMP_PATH"/*.sh`
before the copy, so a read-only `.so` from an older version cannot sit next to a
newly copied dex.

`settings put global block_untrusted_touches 0` is the one setting that matters: the
injected touches come from a `SOURCE_TOUCHSCREEN` device and would otherwise be
dropped as untrusted. The port does not need it — the engine's events are injected
through the dispatcher as the touchscreen itself.

## 4. The mouse model — the part the port copies

### 4.1 Buttons are evdev codes

PMP numbers the mouse buttons with the **evdev** codes, not Android's:

| code | button |
|---|---|
| 311 | left |
| 312 | right |
| 313 | middle |
| 314 | side |
| 315 | extra |
| 316 / 317 | wheel up / wheel down |

**Observation** (`com/chaozhuo/gameassistant/czkeymap/SettingViewControllerImpl.java:212`, `com/chaozhuo/gameassistant/czkeymap/bean/ModeConfig.java:74`,
`com/chaozhuo/gameassistant/czkeymap/view/SettingView.java:1383`, `com/chaozhuo/gameassistant/convert/core/ConvertCenter.java:163`,
`Ilil11ILI/SGameEventConvert.java:55`): 312 is the sight's default key, 311 is pinned to the fire
control, and the engine branches on exactly those numbers.

The port's engine uses its own pseudo-codes (`KEY_MOUSE_LEFT=-3 … KEY_MOUSE_FORWARD=-8`,
wheel `-1/-2`) because it sits below the framework's own `MotionEvent` button
encoding. The numbers differ; the model does not.

### 4.2 A mouse action carries the **absolute** cursor position

**Observation** (`convert/core/liIli.java`, `convert/bean/ConvertMouseKeyAction.java`):

```java
public class ConvertMouseKeyAction extends ConvertKeyAction {
    public float scroll;
    public float f9x;   // absolute x
    public float f10y;  // absolute y
}
```

Every mouse event — a move, a button, a scroll — becomes one of these, carrying the
**absolute** cursor position at the time of the event, plus the wheel delta. The
position comes from PMP's own mouse tracker (`ILL11ll/liIli.java`), which keeps the
absolute x/y *and* the per-event deltas, and tracks the button state by XOR-ing
`getButtonState()`.

**Inference.** PMP does not get the absolute position from the kernel: a mouse
reports only relative axes. It integrates the deltas itself, in its own daemon,
because it has to know where the pointer is to put the injected touches.

The port does not have to: `GameKeyMapper` works in fractions of the screen and the
look's anchor is a fixed point on the board, so it never needs to know where the
cursor is.

### 4.3 The sight — the "look"

This is the control the port is copying. PMP's `SightView` is type **10**.

PMP's own strings describe the model exactly (`res/values/strings.xml`):

- `sight_description` — *"Right-click to toggle shooting mode. In shooting mode, move
  the mouse to control the camera. Place this key on the right side of the screen."*
- `sight_guide_content` — *"1. Add the Sight key to the right side of the game screen;
  2. Press ~ to hide the cursor and control the camera; 3. Press it again to show the
  cursor; 4. Tap the Sight key to assign a different shortcut; 5. Additional options
  are available in its settings."*
- `sight_area` / `sight_area_tips` — *"Limit mouse movement area"* / *"When the
  pointer reaches the boundary, the touch point is released and pressed again"*
- `keyview_setting_secondary_sight_key` — *"Hold to show the cursor"*

**Observation** (the sight model, `iIiI1/Iii1lill1.java` in the dex): the first call
initialises the anchor from the model's absolute x/y; later calls add the accumulated
deltas and push the result out of the allowed area. `args2 & 1` is the KEYUP_SWITCH
flag — when it is set the touch is released after `(args2 >> 5)` milliseconds
(default 150). The default sight area is the centre ±0.2 horizontally and 0.1…0.9
vertically (`com/chaozhuo/gameassistant/czkeymap/view/SettingView.java:229`).

**Observation** (`com/chaozhuo/gameassistant/convert/core/ConvertCenter.java:163`): the special mode is entered
when the sight is bound to 312 (right button) and no 315 mapping exists.

So PMP's "shooting mode" is:

1. a **toggle** — one press hides the cursor and captures the mouse, the next gives
   it back;
2. the mouse movement then **drives a touch** that sits at the sight's anchor and
   pans the view;
3. the touch has a **bounded area**, and at the boundary it lifts and is pressed
   again, so the pan never stops and the game does not read the re-press as a jump.

That is the same model the port's `GameKeyMapper` already had for the POV and the
lock. What the port takes from PMP is the *shape of the interaction*: one control for
the look, a separate toggle, a fire that works while the look is on, and a bounded
pan that re-presses at the edge.

### 4.4 The fire

`FireView` is type **9**. `fire_description` — *"Left-click to fire in shooting mode.
Place this key over the game's fire button."* — and
`keyview_setting_fire_using_lmb` — *"Fire using left mouse button"*.

The fire is a key placed over the game's own fire button; tapping it puts a finger
there. The left mouse button can be made to drive it instead
(`com/chaozhuo/gameassistant/czkeymap/SettingViewControllerImpl.java:253` rewrites a fire bound to another code onto 311).

**Unresolved.** `KeyMappingInfo.ARGS2_FIRE_MODE = 8` (bit 3 of `args2`) is *defined*
in the dex but has no consumer in the decompiled app classes, while `args2 & 4` is
demonstrably the random-jitter flag. So whether holding the fire also holds the
sight could not be settled statically. The port does not need the answer: its engine
holds the look down on its own (`mShootCount > 0` keeps the POV down), which is the
behaviour the user asked for.

### 4.5 The wheel

**Observation** (`liIli/ConvertManager.java:870-896`): a scroll becomes a synthetic
**KeyEvent** with keyCode 316 or 317, debounced 420 ms in the same direction, with
the key-up posted 50 ms later. PMP also offers it as a zoom:
`tv_scroll_zoom_title` — *"Hold the key and scroll the mouse wheel to zoom in or
out"*.

The port's engine already turns the wheel into a key (`KEY_WHEEL_UP=-1`,
`KEY_WHEEL_DOWN=-2`) and the app already had a "ctrl + wheel zooms" option that
**nothing implemented** — the engine had no zoom code at all. That gap is now closed
with a real control (§4.7).

### 4.6 The zoom

`ZoomKeyView` is type **36** (and 37 for its second half).
`zoom_description` — *"Use two keys to simulate a two-finger pinch gesture for
zooming in and out."*

PMP's zoom is a **pinch**: two keys, one for each finger of a two-finger gesture.
The port's owner chose a different, simpler control for the same job: the **right
mouse button taps one dedicated on-screen Zoom key**. It is the same idea — the
mouse drives a control that would otherwise need two fingers — with one finger
instead of two.

### 4.7 The touch synthesis

**Observation** (`convert/core/Ilil11ILI.java`, the `MotionEventControl`): up to **12
simultaneous pointers**, each bound to a key code, all packed into **one**
`MotionEvent`:

```java
MotionEvent.obtain(downTime, uptime, action, pointerCount, props, coords,
                    0, deviceId, 0, 4098, 0)
//                                        ^^^^ SOURCE_TOUCHSCREEN, and the touchscreen's device id
```

`downTime` is shared by all the pointers, the pointer ids are sorted, and the action
is `ACTION_DOWN`/`ACTION_UP` for a single pointer and
`ACTION_POINTER_DOWN`/`ACTION_POINTER_UP | (index << 8)` for several.

**Inference.** The port's engine does the same thing one pointer at a time and gets
the same result, because the game sees ordinary touches either way; the difference is
that the port never has to fake the device id.

## 5. The control catalogue

From the `KeyInfo.type` assignments in the view constructors:

| type | control | type | control |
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

The mouse palette for `com.panda.mouse` offers types
`[0, 1, 31, 10, 9, 12, 8, 32, 33, 34, 40, 30, 28, 36, 49]` in three groups: key /
compass / multiply / swipe / order / macro / zoom; backpack / sight / fire / off-car /
visual-angle / drop; smart / mouse.

### 5.1 What the daemon actually does with them — the second pass (2026-11-03)

The catalogue above is the app's *vocabulary*. The daemon's code is the *mechanism*, and
the two are much further apart than the type numbers suggest.

**The daemon does not dispatch on the control type.** It has an executor for eleven of
the twenty:

| type | the daemon's executor |
|---|---|
| 6 / 7 joysticks | `iIiI1/Iii1lill1.java` |
| 10 sight | `iIiI1/Iii1lill1.java` |
| 11 cursor position | `convert/core/ConvertCenter.java` |
| 30 visual angle | `iIiI1/LL1ili1lI.java` and `iIiI1/iIiI1.java` |
| 31 backpack, 40 off-car | `Ilil11ILI/Ilil11ILI.java` — they drive the **fire** machine |
| 32 multiply | `iIiI1/l1LLlI.java` |
| 33 swipe | `iIiI1/Ill1iI1.java` |
| 34 order | `iIiI1/ilI1.java` |
| 36 / 37 zoom | `iIiI1/l1lIi.java` |
| 49 drop | `Ilil11ILI/il1.java` |

**Every other type — the cross (5), the mouse (8), the smart (12), the smart cancel (20)
— has no executor at all.** The daemon turns the key into a touch at the control's own
place, and the *type* decides only which icon and which settings sheet the app shows.

What the executors do, measured:

| type | the behaviour, with the evidence |
|---|---|
| 1 BaseStretch | the **stretch handle**: dragging `btn_stretch` sets the control's own scale, clamped to **[0.5, 2.0]** (`com/chaozhuo/gameassistant/czkeymap/view/BaseStretchView.java:85`) |
| 1 Compass | a group of **four** sub-controls (`type` 1–4) sharing one `specialClass` UUID (`view/CompassView.java`) |
| 11 CursorPos | the **stored** cursor position; created automatically at the screen centre whenever a sight exists, carrying the sight's radius (`com/chaozhuo/gameassistant/czkeymap/bean/ModeConfig.java:71-84`); read by the daemon at `com/chaozhuo/gameassistant/convert/core/ConvertCenter.java:166-174` |
| 30 VisualAngle | a **second look**: its own pointer id, its own touch at its own place, and while it is held the normal sight's touch is **released** (`iIiI1/VisualAngleEventModel.java:235-279`) |
| 32 Multiply | **repeat taps**: the count is `operate & 0xFF` — 1 and 255 both mean "until the key is released" — the duration is `totalTime`, the step is `totalTime / count`, and the touch is held for `min(args, max(step-1,1))` ms (50 by default). `args2 & 2` takes the position from the command's first point, `args2 & 4` jitters it by ±8 px (`iIiI1/MultiplyEventModel.java:41-211`) |
| 34 Order | a group of N sub-controls sharing a `specialClass` UUID, **sorted by `operate`**; `args == 1` runs the whole sequence with delays, otherwise each press steps to the next point (`iIiI1/ilI1.java:60-135`) |
| 40 OffCar | shares the fire machine, and on release posts a **300 ms** delayed cancel (`Ilil11ILI/Ilil11ILI.java:267-301`) |
| 49 Drop | a **drag from the mouse cursor** to the control's own place, animated over `totalTime / 8` steps, with an 80 px "snap" when the horizontal distance is small (`Ilil11ILI/il1.java:94-150`) |

**Inference.** PMP's twenty control types are **one mechanism wearing twenty names**:
a key, a place, an `operate` that says tap or hold, and — for four of them — a script, a
group, a second pointer or a cursor. The type number selects the icon and the settings
sheet; it does not select the machinery. That is why a native port can offer the same
twenty behaviours with three types: see
[the keymapper's own guide](21-keymapper.md).

## 6. The global size slider — the port's key size

This is the closest thing in PMP to what the port needed, and it is worth being
precise about because the port's version is not the same.

**Observation** (`com/chaozhuo/gameassistant/czkeymap/view/KeyMapView.java:88`):

```java
KeyMapView.this.f27043Lli1.liIli().scale = (customSeekBarView.getProgress() * 0.015f) + 0.5f;
```

The seek bar runs 0…100, so the scale runs **0.5 … 2.0**. It is applied to the
controls on the board (`com/chaozhuo/gameassistant/czkeymap/view/KeyMapView.java:98-107`):

```java
float f = (i * 0.015f) + 0.5f;
for (Object o : controls) {
    BaseView baseView = (BaseView) o;
    if (!(baseView instanceof BaseStretchView)) {
        baseView.setScale(f);   // excluded: the stretch controls keep their own size
    }
}
```

**Observation.** `radiusRatio` itself has **no min/max clamp**; the invariant is
`radius_px = radiusRatio * max(screenW, screenH)` — the radius is a fraction of the
**long** side. The stretch views have their own handle (`btn_stretch`) whose scale is
clamped to `[0.5, 2.0]` separately.

**What the port takes.** A number in dp for the whole layout, and — since the owner's
complaint was that the movement keys were too big and their size was never adjusted — a
number **per key** as well. The port's rule is PMP's rule with two differences, both
deliberate:

- it is a **size in dp**, not a scale factor, so it means the same thing on a
  different screen, and it has **hard limits (80 dp … 300 dp)** where PMP's slider is
  relative and unbounded at the ends;
- the radius is a fraction of the screen's **short** side in the port's engine, so
  the size is turned back into a fraction at write time.

**And the per-key size is drawn only, on purpose.** PMP's size *is* the size of the touch
(§11.2, Q2): its `radiusRatio` becomes `keyMappingInfo.distance` in pixels and is handed
to the injector. The port's engine injects a **point** and never used a radius for the size
of a touch, so the port's per-key size changes what the player **sees** and nothing else.
The port says so plainly rather than borrowing a number that means something else.

**The movement control is one control**, as PMP's Compass is: the four direction keys
share a stick index, the engine gives them one pointer, and they are drawn as one disc
with a tick per direction. The stick has one size and one throw, and the four keys cannot
drift apart.

## 7. The macro language

`convert/bean/CommandInfo.java` names the commands PMP's macros are built from:

```
click, multiclick, slide, delay, longpress, multipress, release,
enterShootingMode, exitShootingMode, loop, endloop,
key, keydown, keyup, keyrestore
```

`enterShootingMode` / `exitShootingMode` are the port's lock, named from the game's
point of view. The rest — `loop`/`endloop`, `slide`, the `keydown`/`keyup`/`keyrestore`
triple — is a scripting layer the port does not have yet.

## 8. What the port takes, and what it refuses

**Takes**

| PMP | port |
|---|---|
| the sight (type 10) | the **Look** control: one control, mouse movement drives the view |
| the sight toggle | the **middle mouse button** (`MOUSE_MIDDLE`) — fixed, not a choice — and it is a **latch**, not a hold: one press hides the cursor, the next gives it back (§4.3, and the engine's patch 0024) |
| the fire (type 9) | the existing **Fire** control on `MOUSE_LEFT` |
| the wheel as a key (316/317) | already there (`KEY_WHEEL_UP`/`KEY_WHEEL_DOWN`) |
| the zoom (type 36) | the **Zoom** control, tapped by the **right mouse button** |
| the global scale slider (0.5…2.0, stretch excluded) | the **key size** slider, 80 dp … 300 dp |
| the bounded pan that re-presses at the edge | already there (`movePovLocked`) |

**Refuses**

| PMP | why |
|---|---|
| the root daemon and the `/dev/input` reader | the port's engine sits in the input stack; it is handed the events, with their deltas, and it injects through the dispatcher |
| the TCP IPC between app and engine | the port's app talks to the engine through `InputManagerGlobal.setGameKeyMap` |
| the `app_process` bootstrap | the daemon is a root process with a private native reader |
| `settings put global block_untrusted_touches 0` | the port's touches are injected as the touchscreen |

## 9. The limits of this analysis

Stated plainly, because a page that only records what worked is worth half of what
it should be.

- **Frida needs three things on this port, and §11's session is the one that has all
  three.** `frida-ps -U` enumerates the device, but an attach that does not rewire the
  Java bridge fails: frida 17 removed the bridge from the injected agent, so
  `tools/frida/frida-run.py` loads it by hand. On top of that, **Panda's classes are only
  reachable after the class loader is rebound** — the app splits its dexes and the
  bridge's default loader sees none of them (§12.1). The bullet below was written on
  2026-11-02, before the app was installed on this device and before the loader
  rebinding was found; it is kept because the *reason* it failed still describes the
  port's houdini processes, but it no longer describes Panda's app.
- **PMP's floating overlay could not be brought up on the port.** The app's process
  is frozen by Android's app freezer (`do_freezer_trap`) as soon as the game takes
  the foreground, and its foreground service (`SupermeGuardService`) never starts.
  `am set-inactive com.panda.mouse false` does not prevent the freeze, and
  `am start-foreground-service` for it answers *"Error: Not found; no service
  started."* The arm64 `libnms.so` also fails to load on x86_64 (*"is for
  EM_AARCH64 (183) instead of EM_X86_64 (62)"*).
  The licence overlay itself was bypassed **without patching** — `LicenseCheckerActivity`
  always takes the Play branch, and `KeymapsActivity`, `DrawOverlayActivity`,
  `CursorsActivity` and `AddAppActivity` extend `BaseActivity` instead, so
  cold-starting one of those shows the real UI.
- **The fire ↔ sight coupling is unresolved** (§4.4).
- **The recoil and the gyro sight were read but not implemented.** PMP's recoil
  repeats every 10 ms with `speed = recoilSpeed * 0.0585 + 3.075`; the gyro sight
  (`SightPosView`, type 38) moves the sight by `width / 5` per event. The gyro is also
  **impossible on this port**: `dumpsys sensorservice` answers *"No Sensors on the
  device"*, so there is no gyroscope to read.
- **The macro language is catalogued but not implemented** (§7).
- **PMP's runtime *behaviour* was never observed.** The mechanism is measured against
  the daemon's code (§5.1) and against the live app (§11.3, §12), but its *feel* — how
  far a mouse pixel moves the view, how fast a multiply repeats — is not, because the
  overlay never came up over a game on this port (§9's next bullet).

## 10. Reproducing this

```sh
# the REA record (export the pinned JADX MCP jar in every shell)
export REA_JADX_MCP_JAR=$HOME/.local/share/rea/android/jadx-headless-mcp-0.7.1-all.jar
rea doctor | grep -A6 "name: jadx"
rea inspect-android-package PandaMousePro.apk --format md

# the two decompiles
jadx --deobf --deobf-res-name-source resources -d /tmp/pmp-deobf    PandaMousePro.apk
jadx --deobf -d /tmp/pmp-engine-deobf                              com.panda.mouseinject.dex

# the daemon's files on the device
adb shell ls -l /data/local/tmp/2/
```

The daemon's own artefacts are pulled from the device, not from the APK: `activate.sh`
copies them out of `/sdcard/Android/data/com.panda.mouse/files/scripts/` at run time.

## 11. The stretch handle, the Compass, and the hide

Measured on **2026-11-03**, against the same APK as §1 (sha256 `c172dcf6…`). The method
this time was **live**: the app was installed on the port's own device (`com.panda.mouse`,
versionCode 1201, `primaryCpuAbi=x86_64` — so it runs natively here, not through houdini),
`frida-server` was started on it (`./tools/frida/frida.sh up`, 17.24.3), and the Java bridge was
attached to the running process. The decompile was then re-run with a **rename mapping**
so the obfuscated names read as the names Panda itself retained (see §11.5).

Every citation below is a file and a line in that decompile. Where a line was confirmed
by the running app, it says so.

### 11.1 The four answers

| # | the question | the evidence | what the port takes |
|---|---|---|---|
| **Q1** | **Where does the stretch handle sit, and is it drawn over a running game?** | `com/chaozhuo/gameassistant/czkeymap/view/BaseStretchView.java:40` binds the handle: `findViewById(C2338R.id.btn_stretch)`, and `:42` gives it the view's own `OnTouchListener`. `:51-54` (`Iii()`) hides it — `setVisibility(8)` — and `:64-67` (`mo8596iL()`) shows it — `setVisibility(0)`. Those are the **playing-state / editing-state** pair inherited from `BaseView` (`com/chaozhuo/gameassistant/czkeymap/view/BaseView.java:118-125` hides the delete and settings buttons while playing; `:385-392` shows them while editing). | The handle is **editor-only**. It must not be drawn over a running game, and the port's handle follows the same rule. |
| **Q2** | **Does the scale change the touch radius, or only the drawn size?** | **Both, and the size is a real number.** `com/chaozhuo/gameassistant/czkeymap/view/BaseStretchView.java:85` — `setScale(Math.max(Math.min((base + (rawX - startRawX)) / getWidth(), 2.0f), 0.5f))` — so the scale is **clamped to 0.5…2.0**. `com/chaozhuo/gameassistant/czkeymap/view/BaseView.java:96-99` (`ILLl()`) turns the drawn size into a radius: `setRadiusRatio((getHeight() * getScaleY() * 0.5f) / Math.max(widthPixels, heightPixels))`. That ratio then **becomes the injected touch radius**: `Il1LliiI/Iii1lill1.java:353` — `keyMappingInfo.distance = (int)(keyInfo.radiusRatio * Math.max(widthPixels, heightPixels))` — i.e. **pixels**, handed to `ConvertCenter.java:598`. | **Panda's size is the size of the touch.** The port's size is **app-side only**, and this is the reason: the port's engine injects a **point** and never used a radius for a touch's size. So the port's per-key size is a **drawn** size — it changes what the player sees, not what the engine sends. The port says so plainly rather than borrowing a number that means something else. |
| **Q3** | **What is the Compass's own size, and is it one number for four sub-keys?** | **One number for four.** `com/chaozhuo/gameassistant/czkeymap/view/CompassView.java:251-259` builds **four** `KeyInfo`s (types 1…4) that all carry the **same** `specialClass` — one `UUID.randomUUID()` string shared by all four (`:252`, `:256`). `com/chaozhuo/gameassistant/czkeymap/view/CompassView.java:173-181` (`getRadiusRatio()`) returns the **first** sub-key's `radiusRatio`. `com/chaozhuo/gameassistant/czkeymap/view/CompassView.java:93-104` (`LI1Il()`) writes the view's centre into **all four** `keyPosList`s (`:99`), so the four directions cannot drift apart. | The port's movement control is **one control with four directions** (Task 6), with **one** size. The four directions share the control's position and its size — exactly as Panda does it. |
| **Q4** | **What does Panda's "hide layout" leave behind?** | **The floating handle survives; the layout does not.** `com/chaozhuo/gameassistant/czkeymap/ViewManager.java:281-405` (`ILL(String)`, the command dispatcher) is where it happens. The commands are **`switchKeymappingScreen:false` / `switchKeymappingButton:false`** (`:288`), a **`switchKeymapping…`** prefix (`:308`), and **`switchVisibility`** (`:332`). `switchVisibility` flips the per-app visibility map (`:338`) and posts the runnable that **removes the key windows** (`czkeymap/ViewManager.java:193-220`, the `Ilil11ILI` runnable: `removeView(FloatView)` at `:201`, then `f26808Iii1lill1.removeAllViews()` at `:207`). The **`FloatView`** (`czkeymap/view/FloatView.java`) is **a `RelativeLayout` in its own `WindowManager` window** — it is the floating panda head, and `czkeymap/ViewManager.java:150` adds it separately from the key layout. | The port's hide (Task 7) removes **the keys and the overlay**, and leaves **a way back**: a small floating handle of its own, in its own window, that is not part of the key layout. **The port's resize handle and the floating handle are different things** and must never be confused — the resize handle belongs to one key and lives on that key; the floating handle is global and survives the hide. |

### 11.2 The four questions, answered in the port's terms

1. **The resize handle is per key and editor-only.** It sits on the key it resizes, it
   appears only while the layout is being edited, and it goes away when the game starts.
   The port takes the *per-key* part from Panda and drops the *shared* part: the port's
   handle is bound to one binding, not to a whole class of controls.

2. **The port's size is the size of the key, not the size of the touch.** Panda's
   `radiusRatio` becomes the injected touch's radius in pixels, so resizing a key in
   Panda resizes the touch the game receives. The port's engine injects a point, so
   resizing a key in the port resizes **the key**. The two are not the same thing and
   the port does not pretend otherwise: the movement disc keeps its **throw** (`r`) when
   its **size** changes, and the joystick's `r` stays the throw for exactly this reason.

3. **The movement control is one control.** Four directions, one size, one position. The
   port's Task 6 does this: one binding, four directions, and a single size that applies
   to all of them.

4. **The hide leaves a floating handle.** Not a key, not part of the layout — a small
   always-there handle in its own window. The port's Task 7 does this.

### 11.3 What was confirmed on the running device

| what | how | result |
|---|---|---|
| the app runs natively here | `dumpsys package com.panda.mouse` | `primaryCpuAbi=x86_64`; the installed APK's sha256 is `c172dcf6…`, **identical** to §1's copy |
| frida attaches and the Java bridge works | `./tools/frida/frida.sh run com.panda.mouse` | `Java.available: true`; `Java.version` reported; the live class enumeration ran inside the app |
| the mapping data is on the device | `adb shell cat /data/local/tmp/desktop.json` | the live layout: four `joystick` bindings with `dx`/`dy` (one per direction, all `r` 0.11), `MOUSE_LEFT`/`hold`/"Fire", `MOUSE_MOVE`/`pov`/"Look", `MOUSE_MIDDLE`/`lock`, `MOUSE_RIGHT`/`zoom`/"Zoom", and `"keySize": 64.0` |
| the daemon's files are the APK's own assets | `activate.sh` (pulled from the device) | it copies `/sdcard/Android/data/com.panda.mouse/files/scripts/*` into `/data/local/tmp/2/` and then runs `inject2.sh`; `assets/dic` is XOR-obfuscated with the key `dic` and decodes to a 32-bit x86 ELF |
| the daemon starts | `sh /data/local/tmp/2/inject2.sh` | `com.panda.mouse:i` appears; `x86_64com.panda.mouselibinject.so` is mapped into it; `com.panda.mouseinject.dex` is mapped as its class path |

**The injection into the game did not happen on this port**, and it is the same
houdini-shaped wall the port's own frida work hit: the daemon process started and loaded
its library, but the game's own `/proc/<pid>/maps` shows **no** injected library and
`TracerPid: 0`. The games are `arm64-v8a` (`com.gamedevltd.modernstrike`,
`com.king.candycrushsaga`) and run under houdini; PMP's daemon injects into a **native
x86_64** target. **This is not a defect in the port** — it is the reason the port does
the mapping **inside `system_server`** instead of by injection at all.

### 11.4 What the port does not take

- **Panda's injection mechanism.** The port injects from the input stack, not from a
  daemon that pokes another process. Nothing of `mouselibinject` is copied.
- **Panda's radius-as-touch-size.** The port's size is drawn; the engine's radius is the
  joystick's throw. Copying the number would change what the engine sends.
- **Panda's one-size-for-a-class-of-controls.** The port's size is per key, so a
  Fire and a Zoom on the same layout can differ.

### 11.5 The rename mapping

The obfuscated names in Panda's dex are stable, and R8 kept the original name of the
important classes as a `static final String` — which is what makes the decompile
readable at all:

| obfuscated | the name Panda kept |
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

A **ProGuard-format mapping** fed to jadx renames the rest. The mapping that produced
the reading above is:

```
com.chaozhuo.gameassistant.czkeymap.Iii      -> com.chaozhuo.gameassistant.czkeymap.ViewManager:
    void ILL(java.lang.String) -> toggleKeymap
com.chaozhuo.gameassistant.czkeymap.Iii1lill1 -> com.chaozhuo.gameassistant.czkeymap.IpcClientManager:
```

and jadx takes it with:

```sh
jadx --mappings-path mappings.txt -d /tmp/pmp-renamed PandaMousePro.apk
```

**Note on the flag.** `--rename-mappings.format=PROGUARD_FILE` is a `--rename-flags`
sub-option, **not** a top-level flag, and passing it standalone makes jadx exit with
`Unknown option`. Left off, jadx auto-detects the format from the file — a ProGuard
mapping is recognised without it.

**IDA was not needed and was not used for these four answers.** They are all in the
jadx decompile of the app's own dex. The IDA pass over `assets/dic` (the XOR-obfuscated
32-bit helper) is a separate artefact and is not evidence for anything in this section.

## 12. The live app, 2026-11-15: what the frida session actually shows

Measured on **2026-11-15** against the port's own device (`192.168.0.2:33445`), with the
same APK as §1 (`com.panda.mouse`, `primaryCpuAbi=x86_64`) and `frida-server` 17.24.3
running as root. This section is the **runtime** half of the comparison, and it corrects
two things that were written before the app was ever running here: §9's "Frida does not
work on this port", and the idea that Panda's settings live in a DataStore.

### 12.1 What works, and the three things that have to be done first

| step | what it takes | what happens without it |
|---|---|---|
| 1. the bridge | `tools/frida/frida-run.py` (it loads frida 17's Java bridge by hand) | `Java` is undefined, and the script dies with a `TypeError` that looks like the app's fault |
| 2. the loader | `Java.classFactory.loader = <the loader that holds the class>` | `ClassNotFoundException` on every Panda class — the app splits its dexes and the bridge's default loader sees none of them |
| 3. the query | `Java.enumerateMethods('*!<method>')` | `Invalid query; format is: class!method` — the wildcard form `'*<method>*'` is not accepted |

**Measured.** `Java.enumerateClassLoaders` returned **9** loaders on a fresh launch (12 on
a second one, after more of the app had run). Loader **#3** is the one that matters: it
holds `com.chaozhuo.gameassistant.czkeymap.bean.KeyMapConfig`,
`com.chaozhuo.gameassistant.czkeymap.liIli` (the `CrosshairController`) and
`Il1LliiI.iIiI1` (the settings class). The other loaders hold the app's own code and the
framework's.

**The setter moved in frida 17.** `Java.ClassFactory.setClassLoader(loader)` throws
`TypeError: not a function`; `Java.classFactory.loader = loader` is the form that works.
A probe that dies on the first of these is not evidence that the class is missing.

**The app process does not survive between sessions.** After one attach and detach, the
next `frida-run.py` answered `unable to find process with pid 18165` while `pidof` still
reported the pid — the process was gone between the two commands. It comes back with:

```sh
adb shell am start -n com.panda.mouse/com.chaozhuo.gameassistant.homepage.KeymapsActivity
```

(`KeymapsActivity` extends `BaseActivity`, so it comes up past the licence gate — §9's
second bullet.) One attach per launch is the practical limit.

### 12.2 The crosshair is a bitfield, and it belongs to the package

**Observation** (`com.chaozhuo.gameassistant.czkeymap.bean.KeyMapConfig`, read live):
the crosshair is one `int`, `crosshairInfo`, and it is packed:

| bits | mask | meaning |
|---|---|---|
| 0–3 | `MASK_CROSSHAIR_VISIBILE = 15` | non-zero: the crosshair is shown |
| 4–7 | `MASK_CROSSHAIR_TYPE = 240` | the shape: `crosshair_type_1` … `crosshair_type_5` — **five** of them |
| 8–11 | `MASK_CROSSHAIR_COLOR = 3840` | the colour: white, red, yellow, blue, purple, green — **six** of them |
| 12–19 | `MASK_CROSSHAIR_SIZE = 1044480` | the size, 0–100, and **0 means 50** |

The size is **not** a percentage of anything: the drawn size is the `crosshair_size`
dimension multiplied by `0.3 + size × 0.02`, so the slider covers **0.3 … 2.3** of the base
dimension (`CrosshairController.Iii1lill1`, and the same arithmetic in
`view/SettingView.iliII()`).

**Observation** (the same method): the crosshair is an `AppCompatImageView` with a
**colour filter**, in **its own** `WindowManager` window — `TRANSLUCENT`, `alpha = 0.8`,
gravity `CENTRE`, and flags that keep it away from touches. It is not part of the key
windows: it is added and removed on its own.

**Observation** (`ilI1.LlLI().lIILLiLl1(pkg, false)`): the config is looked up **by
package name**. The crosshair is therefore a **per-game** setting, not a global one.

### 12.3 Where Panda's settings live — and where they do not

**The settings are SharedPreferences.** The file name is the constant `keymap_prefs`
(`Il1LliiI/iIiI1.java:106`), read with `getSharedPreferences(f12630liIli, 0)`; the
cloud-sync preferences are `cloud_sync`. The same class holds `KEY_FLOATVIEW_SCALE`
(default 0.8), `KEY_GAMEPAD_STYLE`, `KEY_STATUS_INFOBAR_Y` and `key_touch_translated`.

**The DataStore on the device is Firebase's, not Panda's.** On a device where Panda has
never been configured, `files/datastore/` holds exactly two things: the Firebase
heartbeat (`FirebaseHeartBeat….preferences_pb`) and `firebaseSessions/`. Panda's own
settings are **not** in a DataStore.

**And `keymap_prefs.xml` does not exist yet** on a fresh install: the app writes it only
when something is saved. What *is* there is
`com.chaozhuo.gameassistant_SP_APP_MANAGER.xml`, whose single key is `KEY_APP_ADD_LIST`
— a comma-separated list of the packages the player added.

### 12.4 The class index's "runtime name" is not always a runtime name

**Correction.** `extraction/mappings/class-index.tsv` says its `runtime_fqn` column is
the name the device loads, and for the classes jadx moved into a `p<digits><letters>`
package it takes the package declaration **inside the file** as authoritative. That is
wrong for this case: **no dex in the APK contains a `p<digits>` package at all.** The
real runtime names are the short R8 ones (`LI1/…`, `Li1iiI/…`), and jadx invented the
`p279l1I`-style package names itself, to break a collision between classes that share a
simple name.

The consequence is concrete: the config manager the decompile calls `p279l1I.ilI1` has
**no reachable name**. The dex holds **80 distinct `<package>.ilI1` classes**, and the
right one has to be found by the method it carries — `Java.enumerateMethods('*!lIILLiLl1')`
— which only sees **loaded** classes. On a fresh launch only **two** of Panda's classes
are loaded at all (the `KeyMapConfig` bean and the `CrosshairController`); the manager
arrives when the overlay is armed.

So: a hook that names a class from the decompile can work (the two classes above were
reached by name), but one that names a class jadx moved cannot, and the class index's
promise that it can is what makes that failure look like a missing class.

### 12.5 What the port takes from this round

- **The crosshair exists in the port now.** It is a drawn white cross with a dark
  underlay, in **its own `FLAG_NOT_TOUCHABLE` window** over the game — the same
  placement Panda uses, and for the same reason: it sits where the engine injects.
- **The differences are stated rather than hidden.** Panda's is a tinted bitmap with
  five shapes and six colours and a size that is a *scale of a base dimension*, and it
  is **per package**. The port's is one drawn cross, one colour, one size, and it is
  **global** (a single preference), and its size is a percent of the screen's short
  side. The port's is a smaller thing on purpose: a shape picker and a colour picker
  are two more settings on a screen the player uses mid-game.
- **The shooting mode matches.** Panda's is a toggle (§4.3: *"Press ~ to hide the
  cursor and control the camera; press it again to show the cursor"*), and the port's
  engine now does the same — patch 0024 replaces the hold with a **latch** that is
  flipped once per press, so a second free look on the same key cannot cancel it.
- **What is not taken:** the per-package crosshair, the five shapes, the six colours,
  and the macro language (§7).
