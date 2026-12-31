# 34: The mouse lock, and the tap that never arrived

Mouse taps in some games, including CODM, did not work. Two mechanisms are involved. Game Key Mapper routes mouse buttons to a game only while the look is active, and AOPC's input dispatcher separately converts a left click on a blindfolded app into a touchscreen tap. The measurements below were taken on AOPC between 2026-12-10 and 2026-12-24.

## Mouse buttons are the mapper's only while the look is active

The gate is in the mapper's mouse path:

```cpp
// frameworks/native/services/inputflinger/dispatcher/GameKeyMapper.cpp
case AMOTION_EVENT_ACTION_BUTTON_PRESS:
case AMOTION_EVENT_ACTION_BUTTON_RELEASE: {
    const int32_t code = buttonToCode(event.getActionButton());
    ...
    if (!mPovDown && !carriesLockLocked(*config, code)) {
        return false;
    }
```

`mPovDown` means the look is active. It comes from one of two things: a POV key held down, or free look latched (`updatePovLocked`: `want = !mPovKeyCodes.empty() || mLookLatched`). A mouse click reaches a game only while the look is on, normally brought on with the middle mouse button.

The gate is deliberate: outside the look the mouse belongs to the player, so clicks reach the desktop and the mapper's own bar remains clickable. The consequence is that a pointer with no middle button can never drive a game, and a laptop touchpad is such a pointer.

## Measurements with the mapper armed

Measured on 2026-12-10 over adb at 192.168.31.182:33445, with AOPC Build Tester (`aopc.osarch.probe`) in front and the mapper armed for it.

### Click with the look off

```
state: pkg=aopc.osarch.probe armed=true enabled=true injected=0 ... look=false
```

A left click produced nothing: `injected` stayed 0. When the pointer was not over the mapped window, the framework logged:

```
I system_server: GameKeyMapper: the pointer is over com.android.launcher3,
                    not the mapped game; the click is not the map's
```

### Click with the look latched

```
state: ... injected=1 ... look=true lookX=0.0 lookY=0.0
```

The dispatcher's `RecentQueue` in `dumpsys input` shows the injected events:

```
MotionEvent(deviceId=-3, source=TOUCHSCREEN, action=DOWN,
           pointers=[4: (1190.4, 744.0)])                       <- the look's finger
MotionEvent(deviceId=-3, source=TOUCHSCREEN, action=POINTER_DOWN(0),
           pointers=[3: (1678.1, 826.8), 4: (1120.4, 774.0)]) <- the fire's finger
MotionEvent(deviceId=-3, source=TOUCHSCREEN, action=POINTER_UP(0),
           pointers=[3: (1678.1, 826.8), 4: (1120.4, 774.0)])   <- and it lifts
```

The mouse's left click becomes a touchscreen tap at the fire control's point, with `source=TOUCHSCREEN` and tool type `FINGER`, the same event shape Panda injects. The injected device is `-3`; whether that id matters was not measured at this stage.

## Touchpad without a middle button

The app's migration puts free look on the middle mouse button regardless of the board (`MapDocument.effectiveLock()`):

```kotlin
val lock = Binding()
lock.key = "MOUSE_MIDDLE"
lock.code = KeyCatalog.codeOf("MOUSE_MIDDLE")
lock.type = "free look"
```

A laptop touchpad exposes two input interfaces. The framework sees both as one device, `FTCS0038:00 2808:0101 Mouse`, with sources `MOUSE | TOUCHPAD`, and the mouse interface reports two buttons:

```
B: KEY=30000 0 0 0 0        # 0x30000 = BTN_LEFT (0x110) | BTN_RIGHT (0x111)
```

There is no middle button. With the touchpad alone, the look could not be latched, the mouse buttons were never the mapper's, and a click in a game did nothing.

### Fix: lock switch in the mouse panel

The mouse panel, opened by the bar's mouse button, now has a **Lock the mouse** switch beside the invert switch. It presses the same binding as the middle button through the framework hook `InputManagerGlobal.setGameKeyMapperBindingPressed(pkg, code, pressed)` → `GameKeyMapper.setBindingPressed`. The engine does not care where the press came from, and the latch behaves the same: one press toggles it on, the next toggles it off.

The switch shows the engine's state rather than the last requested state, because the latch is the engine's and the middle button flips it too.

Measured with the touchpad and nothing else:

```
# the switch
state: ... injected=1 ... look=true            <- the look is latched

# the touchpad moves
MotionEvent(deviceId=-3, source=TOUCHSCREEN, action=MOVE,
           pointers=[4: (1120.4, 774.0)])      <- the look follows the mouse

# the touchpad clicks (BTN_LEFT on /dev/input/event9)
MotionEvent(deviceId=-3, source=TOUCHSCREEN, action=POINTER_DOWN(0),
           pointers=[3: (1678.1, 826.8), 4: (1120.4, 774.0)])
MotionEvent(deviceId=-3, source=TOUCHSCREEN, action=POINTER_UP(0),
           pointers=[3: (1678.1, 826.8), 4: (1120.4, 774.0)])
```

A mouse with no middle button now sends taps to the game.

## Panda comparison from decompiled sources

Panda's daemon reads raw evdev and re-injects through `InputManager.injectInputEvent` by reflection. Its injected touch matches the mapper's event kind:

| field | Panda | AOPC mapper |
|---|---|---|
| `source` | `4098` = `SOURCE_TOUCHSCREEN` | `SOURCE_TOUCHSCREEN` |
| `toolType` | `1` = `TOOL_TYPE_FINGER` | `TOOL_TYPE_FINGER` |
| `deviceId` | the physical touchscreen's id | `-3`, the engine's own |
| `metaState` / `buttonState` | 0 / 0 | 0 / 0 |

Panda's mouse buttons use codes 311 left, 312 right, 313 middle, 314 extra, 315 back, 316/317 wheel. AOPC's mapper uses pseudo keys -3 left through -8 forward, with -1/-2 for the wheel. `tools/keymapper/panda-keymap.py` maps between them.

## Converting Panda profiles

Panda stores per-game layouts in its own app data (`keymap_cloud_config_json`). On AOPC, Panda's CODM profile was present: 16 controls, the stick on A/W/S/D, fire on the left mouse button, sight on the right, and game keys around them.

```
tools/keymapper/panda-keymap.py --input panda.json --pkg com.activision.callofduty.shooter
```

The tool reads the Panda file and writes AOPC's layout with the same positions and keys, using control kinds the engine implements. It maps control types rather than copying them:

| Panda | AOPC |
|---|---|
| compass arms (types 1..4) | one joystick, four directions, one pointer |
| crosshair (5) and sight (10) | aim (mouse-driven aim point) |
| mouse-look target (8) | pov |
| fire (9) | shoot |
| zoom keys (36/37) | zoom |
| gyro (12), macro (28), cursor position (11) | not supported; the tool reports them |

The tool reports controls it cannot convert instead of dropping them silently.

The import script writes the layout to `files/maps/<package>/<profile>.json`:

```
tools/keymapper/panda-import.sh --pkg com.activision.callofduty.shooter
```

It reads Panda's file from AOPC, converts it, and keeps any existing layout as `desktop.json.bak`. Measured on AOPC: the profile became 16 bindings, with owner `u0_a35`, mode `-rw-------`, SELinux context `u:object_r:system_data_file:s0`, and read back as the app's own uid with all sixteen bindings. Because Android's shell parses its own command line, nested quoting is fragile: the script pushes to a staging file and moves it into place with commands carrying no nested quotes. An earlier version using `su 0 sh -c '…'` failed with `unexpected EOF while looking for matching '"'`.

## Where the mapper's tap lands, and what was not measured

The tap lands where the layout says: the fire control's point. Panda describes the same behaviour (CZ's description, quoted in `plan/09-panda-pro-features.md`): "Left-click to fire in shooting mode. Place this key over the game's fire button."

- AOPC's CODM layout puts fire at 0.895, 0.775, which is (1718, 930) on 1920x1200.
- Panda's CODM profile on AOPC puts fire at 0.063, 0.502.
- In the lobby frame from the game's own screenshot (2026-12-10), the nearest game button is a circle about 30 px at (1765, 930), 47 px from the layout's fire point. The tap lands beside that button, not on it.

Not measured: the in-match HUD. CODM quits on the anti-cheat verdict before a match starts (see [codm/README.md](codm/README.md)), so the fire button's in-match position was never displayed. The 47 px figure is a lobby measurement.

Measured later: the game does act on a tap on its own button (see "First click-to-tap measurement"). The mapper's tap carries `-3`; AOPC's click-to-tap rule carries the panel's id, initially 11.

## AOPC's click-to-tap rule

A second tap path exists in the input dispatcher, independent of Game Key Mapper. The mapper takes mouse buttons and turns them into taps at its layout points; that requires the mapper armed, a layout for the game, and the look active. The dispatcher rule is simpler:

> A click on the tablet's screen is a tap on the screen.

AOPC presents itself as a tablet to an app carrying its identity. The blindfold hides the mouse from the app's input device list, so a click arriving as a mouse click is one the app cannot answer. The rule injects the click as a touchscreen tap under AOPC's own touch screen, the tablet panel, so the app sees the touch from the device it believes it has and the device id and touch id agree. That addresses the device-id difference left open in the Panda comparison.

Only the click is converted. Mouse movement with the button up stays a mouse movement, because movement delivered as a touch would be a drag and a game reads a drag as a swipe, not a look. Movement while the primary button is held is the click's drag, so the injected touch follows the pointer and the tap is lifted where the drag ends.

### What the rule does

| Question | Answer |
|---|---|
| Which click? | the left button (`BTN_LEFT`, 272); the right button is aim and belongs to the mapper |
| Whose click? | a click over a window whose owner is blindfolded: `persist.aopc.input.<uid>.hide_input=1` |
| Where does the tap land? | at the pointer position, which the framework moves with the mouse |
| Under which device? | AOPC's own touch screen panel, looked up by name, never by id; its id moves between boots (11 in one measurement, 14 later) |
| What about movement? | with the button up, unchanged; with the primary button held, it moves the tap with the pointer |

The uid is the window's own owner uid; nothing is queried from the package manager.

### Event order

Measured order for a click:

```
DOWN -> BUTTON_PRESS -> BUTTON_RELEASE -> UP -> HOVER_MOVE
```

The button release arrives before the pointer up. A flag ending the click on release would never see the up, leaving a finger down permanently. The tap ends at pointer up; the click ends when both have been seen. A press, hold and drag injects `ACTION_MOVE` at each pointer position with the same `downTime`, and the `UP` lands at the last moved point.

### Mapper keeps priority

While the look is active, the click is the fire control and the mapper taps at its layout point. The dispatcher rule steps aside so one click produces one tap, never two.

### First click-to-tap measurement and game response

Measured on AOPC on 2026-12-11 via 192.168.31.182:33445.

Build: `./tools/build-native-module.sh --device libinputflinger` produced 1,524 edges. The loaded file was `out/target/product/aopc/system/lib64/libinputflinger.so`, sha256 `7110541dfa21d3703177fc8f697850823c8aaffeac831b70ec199217e5ae2f54`. `tools/swap-inputflinger.sh` checked the pushed file against the build digest, bind-mounted it over `/system/lib64/libinputflinger.so`, and restarted the framework (`system_server` 3608 → 6855); the new process mapped the pushed inode.

The first build failed under the tree's flags:

```
InputDispatcher.cpp:4929: error: declaration shadows a local variable [-Werror,-Wshadow]
```

The transform used to read the tap had been hoisted out of the input-filter block and shadowed the inner variable. The inner variable is now `filterTransform`, and both changed objects compile clean.

With CODM in front (uid 10124, fullscreen and immersive, blindfolded), the pointer moved to the game's **CONTINUE** button at (960, 930) and clicked. The dispatcher's record:

```
MotionEvent(deviceId=8,  source=MOUSE,      action=HOVER_MOVE, xCursorPosition=960.0, yCursorPosition=929.7)
MotionEvent(deviceId=11, source=TOUCHSCREEN, action=DOWN, pointers=[0: (960.0, 929.7)])
MotionEvent(deviceId=11, source=TOUCHSCREEN, action=UP,   pointers=[0: (960.0, 929.7)])
```

Device 11 is AOPC's touch screen panel (`i2c-SM-X910`); the mouse was device 8. The click itself is absent from the record: it was swallowed and replaced by a touch under the panel. Movement remained a mouse movement, and no touch carried it.

Dispatcher log line:

```
InputDispatcher: the click on com.activision.callofduty.shooter is a tap at (960, 929.718)
```

The game responded. Before the click the screen showed the bootcamp dialog with the yellow CONTINUE button; after the click it showed the next tutorial ("BASIC CONTROLS TUTORIAL -- Slide on the left screen to move"). The game read the click as a finger and advanced.

A check-script trap: the dispatcher's pointer record exists only after the pointer has moved, so a freshly restarted framework has no pointer yet and `tools/mouse-tap-test.sh` failed on an empty record. The script now nudges the mouse first and reads the position after the nudge.

Not measured: the in-match HUD. The game was at its bootcamp tutorial, and the anti-cheat verdict ends a match before it starts.

### Repeat measurement after reboot, with a relative-axis mouse

Measured on AOPC on 2026-12-11 later in the evening. The same build (digest `7110541dfa21d3703177fc8f697850823c8aaffeac831b70ec199217e5ae2f54`) was installed by writing a temporary file and renaming it over `/system/lib64/libinputflinger.so`, then rebooting. This survives reboot; a bind mount and framework restart do not.

This run used a relative-axis mouse rather than the touchpad, because the touchpad is a `TOUCHPAD` device and the rule deliberately skips touchpads so their taps stay with the desktop. The test used AOPC's uinput mouse (`tools/uinput-mouse.c`, `AOPC Test Mouse`, `/dev/input/event12`), a `CURSOR` device with relative axes.

```
I InputDispatcher: InputDispatcher: the click on com.activision.callofduty.shooter is a tap at (1262.28, 678.441)
```

A movement alone (`REL_X +150`, `REL_Y +60`, `SYN`) produced no tap; the following click produced one. Only the click is converted. The game then quit three seconds later with its usual `EmulatorType is UnknownX86` and `QuitApplication reason:kUnknown` at `GameEngine.SystemManager.InitializeServices()`; the tap did not cause that.

### Hiding the PC's input devices from games

The rule's touch device, device 11 "Samsung SM-X910 Touchscreen" (`Phys=i2c-SM-X910`, `Sysfs=/devices/virtual/input/input12`), is virtual, and the full input device list was visible to games. From a game's view:

```
/dev/input games=/dev/input/event0 ... /dev/input/event12
/proc/bus/input/devices games=there [I: Bus=0019 ... N: Name="Lid Switch" ...]
/sys/class/input games=/sys/class/input/event0 ... /sys/class/input/input13
```

The list exposed PC hardware: the laptop's "Lid Switch", "Power Button", "Sleep Button", "Video Bus" (`LNXVIDEO`), "AT Translated Set 2 keyboard", "Ideapad extra buttons", "ThinkPad Extra Buttons", "Intel HID events", "Intel HID 5 button array", "FTCS0038:00 2808:0101 Mouse", "Touchpad", and the test's "AOPC Test Mouse". A phone has none of these, and a phone's app cannot read the list: stock SELinux allows only the input service to open event nodes, while AOPC runs SELinux permissive.

The three paths, `/dev/input`, `/proc/bus/input/devices`, and `/sys/class/input`, are now hidden from games by AOPC's path policy (`android_17/device/aopc/aopc/identity/policy.paths`, published by the control daemon). A/B measurement: without the rules a game sees 3 leaks; with them it sees 0. The framework is not armed and keeps the input stack needed to deliver the tap.

Trap: the kernel matches the name a process answers to. A child process (`ls`, `cat`) answers to its own name and is not armed, so a check running `ls /dev/input` measures the wrong thing and reports the file as visible. The check must use the shell's builtins (test, glob, redirection), because the shell is the armed process.

## The patch works; the blindfold is the switch (2026-12-23)

A report that the mouse-tap patch was not working was checked on 2026-12-23. The measurement shows the patch works and the switch it reads is the blindfold: a click becomes a tap only under an app that cannot see the mouse.

### Shipped library

```
# on AOPC
-rw-r--r-- 1 root root 4618368 2026-12-21 19:56 /system/lib64/libinputflinger.so
d141119004d943235d01eb3b01e889362d28a38659be442c2ffb47cc9f9ca6ba

# the build's own output
android_17/out/target/product/aopc/system/lib64/libinputflinger.so   (2026-12-23 22:08)
d141119004d943235d01eb3b01e889362d28a38659be442c2ffb47cc9f9ca6ba
```

The same digest, and the rule's names are present in the binary: `aopcMouseTap`, `aopcInjectTap`, and the string `" is a tap at ("`.

### Conditions before a tap

The rule asks who owns the window under the pointer (`mWindowInfos.findTouchedWindowAt`, `InputDispatcher.cpp:5207`). It taps only when:

| rule condition | what supplies it |
|---|---|
| a window exists under the pointer | `findTouchedWindowAt`; no window, no tap |
| that window's owner uid is blind to the mouse | `persist.aopc.input.<uid>.hide_input=1` |
| the click is the primary button | `AMOTION_EVENT_BUTTON_PRIMARY` in the DOWN's `buttonState` |
| it is a mouse, not the touchpad | source is `POINTER`, not `TOUCHSCREEN` and not `TOUCHPAD` |
| the window is not the mapper's mapped game | otherwise the mapper taps at its layout and the rule steps aside |

The switch is per app. On 2026-12-23 it was set for four uids:

```
[persist.aopc.input.10124.hide_input]: [1]   -> com.termux
[persist.aopc.input.10130.hide_input]: [1]   -> aopc.osarch.probe (the build tester)
[persist.aopc.input.10131.hide_input]: [1]   -> com.activision.callofduty.shooter
[persist.aopc.input.10199.hide_input]: [1]   -> no package any more (a stale uid)
```

Later there were seven; see "Measured chain (2026-12-24)". Other apps, including the launcher and the store, are not blindfolded and keep normal clicks.

### Three clicks, three answers (2026-12-23, 22:39-22:41)

Same script, same mouse (the laptop's mouse interface `/dev/input/event5`, `FTCS0038:00 2808:0101 Mouse`, framework device 10, a relative-axis device with `BTN_MOUSE`), same primary-button click, three answers:

| window under the pointer | uid | blindfolded | what the click did |
|---|---|---|---|
| launcher (`com.android.launcher3`) | 10090 | no | stayed a click: `deviceId=10, source=MOUSE, DOWN/BUTTON_PRESS/BUTTON_RELEASE/UP` |
| store (`com.aurora.store.nightly`) | 10125 | no | stayed a click: the same four events |
| AOPC's taskbar strip overlay | 10088 | no | stayed a click; dispatcher log showed `Dropping event because no targets were found` for the hover, with no tap line |
| build tester (`aopc.osarch.probe`) | 10130 | yes | became a tap: `deviceId=14, source=TOUCHSCREEN, DOWN/UP` |

The taskbar result is not a defect: the taskbar is a trusted overlay at `[0,1116][1920,1200]` owned by the system, so the window under the pointer was not the app's.

### The click that became a tap

Pointer at (1800, 1090), inside the build tester's window `[214,132][1826,1139]` and outside the store's `[154,72][1766,1079]`:

```
MotionEvent(deviceId=10, source=MOUSE,      action=HOVER_MOVE, xCursorPosition=1799.7, yCursorPosition=1089.2)
MotionEvent(deviceId=14, source=TOUCHSCREEN, action=DOWN, pointers=[0: (1799.7, 1089.2)])
MotionEvent(deviceId=14, source=TOUCHSCREEN, action=UP,   pointers=[0: (1799.7, 1089.2)])
```

The click was swallowed; the replacement touch carries panel device id 14 (`Device 14: Samsung SM-X910 Touchscreen`, `source=TOUCHSCREEN`). The click's own device was 10 (`Device 10: FTCS0038:00 2808:0101 Mouse`). Movement remained `HOVER_MOVE` with `source=MOUSE`.

Dispatcher line:

```
I InputDispatcher: InputDispatcher: the click on aopc.osarch.probe is a tap at (1799.71, 1089.21)
```

With the game in front in the same session:

```
I InputDispatcher: InputDispatcher: the click on com.activision.callofduty.shooter is a tap at (1620.55, 307.483)
```

Game uid 10131 was blindfolded too.

### Device ids move

The panel was device 11 earlier and device 14 now; its EventHub id was 19 (`Device 14: Samsung SM-X910 Touchscreen`, `EventHub Devices: [ 19 ]`, `SysfsRootPath: /sys/devices/virtual`). Ids change when the input stack is rebuilt. The rule does not read an id: `aopcTouchScreenDeviceIdLocked()` looks the panel up by name and falls back to any `TOUCHSCREEN`-source device.

### Enabling and checking the tap

To enable the tap for an app:

```sh
tools/aopc-input-mask.sh <package> on    # before the app starts
```

To check it:

```sh
./tools/mouse-tap-test.sh --package <package> --at <x>,<y>
```

Not measured: a tap in a match; the anti-cheat verdict ends the game before a match starts (see [codm/README.md](codm/README.md)). On 2026-12-23 the game quit on its own verdict while AOPC was in the foreground.

### Where the conversion lives

The conversion is in the dispatcher in AOPC's tree, not in an app or the input reader.

| part | where it lives | commit in the tree | AOPC patch |
|---|---|---|---|
| rule: click becomes a tap under the panel | `android_17/frameworks/native/services/inputflinger/dispatcher/InputDispatcher.cpp`: `aopcMouseTap()` :5475 (called from `notifyMotion` :5227), `aopcInjectTap()` :5637, `aopcUidIsBlindToMouse()` :5618, `aopcTouchScreenDeviceIdLocked()` :5683 | `c3fa945d247` "aopc: the click on the tablet's screen is a tap on the screen" (2026-12-11) | `patches/android/frameworks/native/0012-aopc-the-mouse-the-tap-the-rapid-tick-the-aim-the-reset-and-the-cursor-switch.patch` |
| drag: movement while the button is held moves the tap | same file | `a7cda6c289e` "aopc: a mouse drag moves the tap, and the tap ends where the drag stopped" (2026-12-31) | `patches/android/frameworks/native/0021-aopc-a-mouse-drag-moves-the-tap-and-the-tap-ends-whe.patch` |
| switch name renamed so an app cannot read the emulator word | same file | `d4fe7517f7a` "aopc: the blindfold's property does not say emulator" (2026-12-18) | `patches/android/frameworks/native/0014-aopc-the-blindfold-s-property-does-not-say-emulator.patch` |
| comment naming the property read | same file | `52c4e9e2716` (2026-12-18) | same patch as the rename |
| other half: mouse omitted from the app's device list | `android_17/frameworks/base/core/java/android/hardware/input/InputManagerGlobal.java` (`HIDE_INPUT_PROPERTY_PREFIX` :256, `isInputHiddenForUid` :284) and `services/core/java/com/android/server/input/InputManagerService.java` | `5124086f7c699` "aopc: an app can be blind to the mouse and the keys" | `patches/android/frameworks/base/0017-aopc-the-blindfold-the-app-that-cannot-see-the-mouse.patch` |
| rename on that side | same | `bf1f1244fd102` | same patch |
| server-side half | same | | same patch |
| shell switch (an app may not write a property, so the write goes through the framework) | `core/java/android/hardware/input/IInputManager.aidl`, `InputManagerGlobal.java`, `services/core/java/com/android/server/input/InputManagerService.java`; the shell calls it in `aopc-ui/app/src/main/java/com/aopc/systemui/AppActions.kt:86` (`setMouseHidden`) | | same patch |
| panel under which the tap lands | the touch screen as its own device | | `patches/android/frameworks/native/0010-aopc-the-touch-screen-is-on-the-i2c-bus-and-the-uinput-namespace-the-rebase-invented-is-not-there.patch` and `patches/android/frameworks/base/0016-aopc-the-tablet-has-a-touch-screen-of-its-own.patch` |

Both halves read the same property, `persist.aopc.input.<uid>.hide_input`: the dispatcher for the tap, the framework for the device list. A name only one half reads would produce a tap for one and not for the other.

### Fairlight 84 and four tool defects

On 2026-12-23, 22:49-23:01, Fairlight 84 (`com.miraclegames.farlight84`, uid 10136) did not register taps. The rule was in the shipped library and the game was foregrounded, but the blindfold was set only for uids 10124 (termux), 10130 (build tester), 10131 (CODM) and 10199 (stale), not 10136.

`tools/aopc-input-mask.sh com.miraclegames.farlight84 on` wrote:

```
persist.aopc.input.com.miraclegames.farlight84.hide_input = 1
```

It put the package name where the uid belongs. The tool treated any target containing a digit (`*[0-9]*`) as a uid, and the package name ending in "84" matched. The dispatcher reads `persist.aopc.input.<uid>.hide_input`, so the switch was written under a name nobody reads while the script reported success.

Fixes:

1. A target is a uid only if it consists solely of digits; anything else is a package name resolved to its uid through the package manager.
2. The write is read back, so a misnamed property cannot look successful.
3. The policy-table check was fixed twice over: it grepped for the literal line `absent.persist.aopc.input.10136.hide_input`, while the table carries the pattern `absent.persist.aopc.input.*.hide_input`, matched by prefix and suffix in the bionic patch 0010 reader. It also could not read the table as shell (`Permission denied`) and always reported the table as not hiding it. It now matches the reader's pattern and reads the table as root.
4. `tools/mouse-tap-test.sh` read the first `Pointer(id=0, MOUSE)` in the dump. With two mice (the laptop's touchpad interface and a USB mouse), that can be the other mouse's pointer. It now resolves the pointer of the device it drives, by device name to framework id.

After the fix, with the switch set for uid 10136 and the game restarted:

```
  mouse /dev/input/event5 (FTCS0038:00 2808:0101 Mouse, device 10)
  the pointer is at 959,619 (asked for 960,620)
  the rule's own line: InputDispatcher: the click on com.miraclegames.farlight84 is a tap at (1408.11, 446.519)
  the click became a tap
  the movement stayed a movement
  PASS
```

The two halves take effect at different times. The dispatcher reads the property per event (`aopcUidIsBlindToMouse` asks the property service on every click), so the tap works as soon as the switch is set. The framework caches the hidden state per process (`InputManagerGlobal.isInputHiddenForThisProcess` per uid), so the device list changes only when the app starts again. The tool reports this.

### Tap follows the spoof list (2026-12-23)

The keymapper's app list, `/data/aopc/identity/identity.apps`, contains the packages carrying the identity. It now also drives the blindfold: the control daemon publishes `persist.aopc.input.<uid>.hide_input=1` for every package on the list and removes it for packages that leave. Turning spoof on for a game in AOPC's Game Manager enables the tap for that game; turning it off disables the tap.

The daemon writes it rather than the app because the keymapper is privileged but not the system uid, and `IInputManager.setInputHiddenForUid`, the shell's switch, is a system/root call. The daemon runs as `u:r:init:s0` (`init.aopc.rc`), and init may set properties of named types, so no sepolicy rule is needed.

The uid is the installation's uid from the package manager's list (`/data/system/packages.list`). The daemon republishes when that list or the app list changes; its watcher sleeps 2 seconds between checks (`kWatchSeconds`, `aopc_control.c:379`), so the tap is active at the game's next launch. The keymapper's WRITE verb republishes the policy immediately, and the measurement below shows the blindfold within a second.

The dispatcher half is immediate; the framework half applies at the app's next start. A running game keeps the mouse in its device list until restarted. The switch is removed when a package leaves the list even across a daemon restart: the last published uids are read from `/data/aopc/identity/identity.uids`, which survives reboot. Blindfolds set by hand with `tools/aopc-input-mask.sh` are not touched because that file contains only app-list uids.

### Measured chain (2026-12-24)

```sh
./tools/verify-tap-spoof.sh --serial 192.168.31.182:33445 --package com.rovio.baba --at 960,620
```

| step | AOPC output |
|---|---|
| switch OFF | `persist.aopc.input.10135.hide_input = 0`; blindfold removed |
| switch ON | `persist.aopc.input.10135.hide_input = 1`; blindfold set |
| daemon log | `published the blindfolds: 5 package(s) are blind to the mouse` |
| click with switch OFF | no tap line; click stayed a click |
| click with switch ON | `InputDispatcher: the click on com.rovio.baba is a tap at (960, 620.416)` |

The negative half used the same mouse (`/dev/input/event5`, `FTCS0038:00 2808:0101 Mouse`, framework device 10), primary button, screen position (960, 620), and game in front. The game was started again for each half because the app reads the hidden-device state once per process.

The test toggles the keymapper's real switch. The page is not exported (`exported="false"`), so the test starts it as root and taps the switch at the position from the accessibility dump in the "Enable/Disable AOPC-Spoof" row, not a fixed coordinate. AOPC locks itself, and the lock screen is drawn in the stock shade's window (patch 0014 places the keyguard there), so a locked system returns the shade in an accessibility dump. The test dismisses the keyguard and waits for the page to be frontmost. It polls up to fifteen seconds for the dispatcher line, because the line is printed after the click, and a fixed wait missed a tap that was in the log. It releases the mouse button before clicking, because an unreleased press leaves the mouse looking pressed and makes the next click the second half of that press.

The daemon publishes blindfolds for every installed package on the app list:

| package | uid | blindfold |
|---|---|---|
| `aopc.osarch.probe` | 10130 | 1 |
| `com.android.vending` | 10072 | 1 |
| `com.activision.callofduty.shooter` | 10131 | 1 |
| `com.miraclegames.farlight84` | 10136 | 1 |
| `com.rovio.baba` | 10135 | 1 |

That is the five counted in the daemon's line. The list holds twelve packages; seven are not installed and have no uid, so nothing is published for them: `com.critical.strike2`, `com.dts.freefiremax`, `com.edkongames.mobs`, `com.epicgames.fortnite`, `com.gamedevltd.modernstrike`, `com.supercell.brawlstars`, `com.supercell.clashofclans`.

Two other blindfolds were set by hand: `persist.aopc.input.10124.hide_input=1` (`com.termux`) and `persist.aopc.input.10199.hide_input=1` (a uid no longer belonging to a package). Neither package is on the app list, so the daemon leaves them alone.

## Traps

- A click outside the mapped window is not the mapper's. The engine logs this, and the cursor must be over the game for the click to count.
- The touchpad's mouse interface is a mouse and its buttons work with the mapper; its gesture pad does not. They are two framework devices under one physical device.
- A `Dialog` over a game receives no touches (2026-12-10). The mouse panel is a plain overlay window for that reason, and the lock switch is inside it.
- Two free-look bindings on the middle button cancel each other out: the engine fires every binding a code owns, and the app refuses to write two.
- The look is a latch. The middle button and the panel switch both flip it, and the switch displays the engine's state.
- Android's shell parses its own command line. A `su 0 sh -c '…'` block inside an `adb shell` line is a quoting trap; push the file and move it with plain commands.
