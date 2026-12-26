# 34 — The mouse lock, and the tap that never arrived

*2026-12-10. The question was: "mouse taps in a few games like CODM do not work".
This page is the answer, with the measurements, and it says what is still
not measured.*

---

## 1. The question, in one line

**The mouse's buttons are the map's only while the look is in force.** Everything
else follows from that one gate, and the gate is in the engine's mouse path:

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

`mPovDown` is the look in force, and it comes from two things only: a POV key
**held down**, or the **free look latched** (`updatePovLocked`: `want =
!mPovKeyCodes.empty() || mLookLatched`). So a mouse click reaches a game only
while the look is on — and the look is normally brought on with the **middle
mouse button**.

The gate is deliberate and it is right: outside the look the mouse belongs to
the player, so a click reaches the desktop and the mapper's own bar stays
clickable. What it means is that **a pointer with no middle button can never
drive a game** — and on this port the laptop's touchpad is such a pointer.

---

## 2. What was measured, on the port

All of it on 2026-12-10, on 192.168.31.182:33445, with the AOPC Build Tester
(`aopc.osarch.probe`) in front and the mapper armed for it.

### 2.1 The click, with the look off

```
state: pkg=aopc.osarch.probe armed=true enabled=true injected=0 ... look=false
```

A left click: **nothing**. `injected` stays 0. The framework says why, when
the pointer is not over the mapped window:

```
I system_server: GameKeyMapper: the pointer is over com.android.launcher3,
                    not the mapped game; the click is not the map's
```

### 2.2 The click, with the look latched

```
state: ... injected=1 ... look=true lookX=0.0 lookY=0.0
```

and then the framework's own record of what was dispatched (
`dumpsys input`, the RecentQueue) shows the **injected** events:

```
MotionEvent(deviceId=-3, source=TOUCHSCREEN, action=DOWN,
           pointers=[4: (1190.4, 744.0)])                       <- the look's finger
MotionEvent(deviceId=-3, source=TOUCHSCREEN, action=POINTER_DOWN(0),
           pointers=[3: (1678.1, 826.8), 4: (1120.4, 774.0)]) <- the fire's finger
MotionEvent(deviceId=-3, source=TOUCHSCREEN, action=POINTER_UP(0),
           pointers=[3: (1678.1, 826.8), 4: (1120.4, 774.0)])   <- and it lifts
```

So the chain works: **the mouse's left click is a touchscreen tap in the
game**, at the fire control's point, with the source the game reads as a
finger (`TOUCHSCREEN`, tool type `FINGER`) — the same shape Panda injects
(§4).

---

## 3. Why the lock could not be brought on

### 3.1 The free look is the middle mouse button

The app's own migration puts it there, whatever the board says
(`MapDocument.effectiveLock()`):

```kotlin
val lock = Binding()
lock.key = "MOUSE_MIDDLE"
lock.code = KeyCatalog.codeOf("MOUSE_MIDDLE")
lock.type = "free look"
```

### 3.2 The port's own pointer has no middle button

The port's pointer is the laptop's touchpad, and it has two interfaces. The
framework sees both as one device (`FTCS0038:00 2808:0101 Mouse`, sources
`MOUSE | TOUCHPAD`), and the mouse interface reports two buttons:

```
B: KEY=30000 0 0 0 0        # 0x30000 = BTN_LEFT (0x110) | BTN_RIGHT (0x111)
```

**There is no middle button.** So on the port, with the touchpad, the look
could not be latched, the mouse's buttons were never the map's, and a click
in a game did nothing at all.

### 3.3 The fix: a lock switch in the mouse panel

The mouse's panel (the bar's mouse button) now carries a **Lock the mouse**
switch beside the invert switch. It presses the **same binding** the middle
button presses, through the framework's own hook
(`InputManagerGlobal.setGameKeyMapperBindingPressed(pkg, code, pressed)` →
`GameKeyMapper.setBindingPressed`), so the engine does not care where the
press came from, and the latch is a latch either way: one press turns it on
and the next turns it off.

The switch shows the **engine's** answer, not the player's last request: the
latch is the engine's, and the middle button flips it too.

**Measured, with the touchpad and nothing else:**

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

**A mouse with no middle button now sends the tap into the game screen.**

---

## 4. What Panda does, measured from the decompiled sources

Panda's daemon reads the raw evdev device and re-injects through
`InputManager.injectInputEvent` by reflection. Its injected touch is:

| field | Panda | the port |
|---|---|---|
| `source` | `4098` = `SOURCE_TOUCHSCREEN` | `SOURCE_TOUCHSCREEN` |
| `toolType` | `1` = `TOOL_TYPE_FINGER` | `TOOL_TYPE_FINGER` |
| `deviceId` | **the physical touchscreen's id** | **-3**, the engine's own |
| `metaState` / `buttonState` | 0 / 0 | 0 / 0 |

So the two inject the same *kind* of event. The one difference is the device
**id**: Panda's touch comes from the touchscreen the app can see, ours comes
from a virtual device the app has never heard of. That is **not measured** as
a cause of anything (see §6).

Panda's mouse buttons are its own numbers — **311** left, **312** right,
**313** middle, **314** extra, **315** back, **316/317** the wheel — while the
port's are the engine's pseudo keys (**-3** left … **-8** forward, **-1/-2**
the wheel). `tools/keymapper/panda-keymap.py` maps between them (§5).

---

## 5. The key conversion: Panda's profiles, in the port's layout

Panda keeps a per-game keymap in its own app data (`keymap_cloud_config_json`),
and the port can read it: **on this port Panda's CODM profile is there**,
16 controls, the stick on A/W/S/D, the fire on the left mouse button, the
sight on the right one, and the game's own keys around them.

```
tools/keymapper/panda-keymap.py --input panda.json --pkg com.activision.callofduty.shooter
```

reads it and writes the port's layout: the same places, the same keys, the
control kinds the engine already implements. The mapping is a mapping and not
a copy, because the two models are not the same:

| Panda | the port |
|---|---|
| the compass arms (types 1..4) | one **joystick**, four directions, one pointer |
| the crosshair (5) and the sight (10) | **aim** (a mouse-driven aim point) |
| the mouse-look target (8) | **pov** |
| the fire (9) | **shoot** |
| the zoom keys (36/37) | **zoom** |
| the gyro (12), the macro (28), the cursor position (11) | **nothing here** — and the tool says so |

The tool reports what it could not convert instead of dropping it silently.

The **import** is the other half, and it is the one that writes the layout
where the app looks for it (`files/maps/<package>/<profile>.json`):

```
tools/keymapper/panda-import.sh --pkg com.activision.callofduty.shooter
```

It reads Panda's file off the port, converts it, and writes it -- and it
**keeps the layout that was already there** as `desktop.json.bak`, because a
layout that is already there is the player's own. Measured on the port: the
profile became **16 bindings**, the file came back with the app's own owner
(`u0_a35`), the app's own mode (`-rw-------`) and the app's own SELinux
context (`u:object_r:system_data_file:s0`, the same as every layout the app
wrote itself), and it reads back as the app's own uid with all sixteen
bindings in it.

The device parses the command line itself, so a nested quote is a trap there:
the layout is **pushed** to a staging file and moved into place by commands
that carry no quoting of their own. The first version of the script did not
even parse -- a `su 0 sh -c '…'` block left a quote open, and it died with
`unexpected EOF while looking for matching '"'`.

---

## 6. Where the tap lands, and what is **not** measured

**The tap lands where the layout says**: the fire control's point. Panda says
the same thing in its own words (CZ's description, quoted in
`plan/09-panda-pro-features.md`): *"Left-click to fire in shooting mode. Place
this key over the game's fire button."*

* The port's CODM layout puts the fire at **0.895, 0.775** → **(1718, 930)**
  on 1920x1200.
* Panda's own CODM profile on this port puts its fire at **0.063, 0.502**.
* In the **lobby** frame (the game's own screenshot, 2026-12-10) the nearest
  game button is a circle of about 30 px at **(1765, 930)** — **47 px** from
  the layout's fire point. The tap lands **beside** that button, not on it.

**Not measured:**

* **The in-match HUD.** CODM quits on the anti-cheat's verdict before a match
  starts (see [codm/README.md](codm/README.md)), so the fire button's place
  in a match was never on the display. The lobby is not the match, and the
  47 px is a lobby measurement.

**Measured since:** whether the game acts on the tap -- the game's own button
answered the click (§7.4). The map's own tap still carries `-3`, and the
port's own rule carries the panel's id (11); that difference is measured now.

---

## 7. The port's own rule: the click is a tap

*2026-12-11.*

There is a second tap now, and it is not the map's.

Everything above is the **map**: the map takes the mouse's buttons and turns
them into taps at the places its own layout says. That needs the map armed, a
layout for the game, and the look in force (§1).

The port has a rule of its own, and it is simpler than the map:

> **A click on the tablet's screen is a tap on the screen.**

The port is a tablet, and an app that carries the port's identity is told that
it is on a tablet. The **blindfold** keeps the mouse out of the app's list of
devices, so the mouse is a device the app cannot even name -- and a click that
arrives as a click is a click the app cannot answer. The player clicks the
game's own button and the game does not answer.

So the click becomes a tap, and the tap is injected under the port's own touch
screen -- the tablet's panel -- so the app sees the touch from the device it
believes it has. That is the step the touch screen's own patch pointed at: the
panel carries no touches of its own yet, and feeding the touches through it
makes the device's id and the touches the same id -- which is the difference
§4 could only call "a possible difference".

**Only the click is a tap.** The mouse's movement is how the player looks
around, and a movement that arrives as a touch is a drag on the screen, which a
game reads as a swipe and not as a look. The movement is left alone.

### 7.1 What the rule is made of

| Question | Answer |
|---|---|
| Which click? | the **left** button (`BTN_LEFT`, 272) -- the right button is the aim, and the map's business |
| Whose click? | a click over a window whose **owner is blindfolded**: `persist.aopc.input.<uid>.hide_input=1` |
| Where does the tap land? | where the **pointer** is -- the mouse's own pointer, which the framework moves with the mouse |
| Under which device? | the port's own **touch screen** -- the panel the framework makes for the port. Its **id moves between boots** (it was 11 in 7.4, it is 14 now), so the rule looks it up **by name** and never by the id |
| What about the movement? | **nothing** -- a movement that arrives as a touch is a drag |

The uid is the **window's own**: the window under the pointer belongs to the
app, and its owner is the uid the blindfold's property is named after. Nothing
is asked of the package manager.

### 7.2 The four events of a click are one thing

Measured on the port, the reader's order is:

```
DOWN -> BUTTON_PRESS -> BUTTON_RELEASE -> UP -> HOVER_MOVE
```

The **release comes before the up**, and that is the trap: a flag that ends the
click on the release never sees the up, so the touch is never lifted and the
game is left with a finger down on the screen for good. The tap ends at the
pointer up; the click ends when both have been seen.

### 7.3 The map's own game keeps its own taps

While the look is in force the click is the fire, and the map taps where its
layout says it does (§2). So the new rule steps aside there: **one click, one
tap**, and never two.

### 7.4 What is measured

*Measured on the port, 2026-12-11* (`192.168.31.182:33445`).

**The build.** `./tools/build-native-module.sh --device libinputflinger` --
**1,524 edges**, and the one file the port loads:
`out/target/product/aopc/system/lib64/libinputflinger.so`, sha256
`7110541dfa21d3703177fc8f697850823c8aaffeac831b70ec199217e5ae2f54`.
`tools/swap-inputflinger.sh` pushed it, checked the pushed file against the
build's own digest, bind-mounted it over `/system/lib64/libinputflinger.so`
and restarted the framework -- `system_server 3608 -> 6855`, and the new
process maps the pushed inode.

**One defect, and the compiler found it.** The first build stopped on the
tree's own flags:
`InputDispatcher.cpp:4929: error: declaration shadows a local variable
[-Werror,-Wshadow]`. The transform the tap is read with was hoisted out of
the input-filter block, and it shadowed the one inside it; the inner name is
`filterTransform` now, and both changed objects compile clean.

**The click is a tap.** The game was in front (CODM, uid 10124, fullscreen
and immersive, blindfolded), the pointer was moved to the game's own
**CONTINUE** button at (960, 930) and clicked. The dispatcher's own record:

```
MotionEvent(deviceId=8,  source=MOUSE,      action=HOVER_MOVE, xCursorPosition=960.0, yCursorPosition=929.7)
MotionEvent(deviceId=11, source=TOUCHSCREEN, action=DOWN, pointers=[0: (960.0, 929.7)])
MotionEvent(deviceId=11, source=TOUCHSCREEN, action=UP,   pointers=[0: (960.0, 929.7)])
```

**Device 11** is the port's own touch screen (the panel, `i2c-SM-X910`), and
the mouse's own device is 8. The click itself is **not** in the record: it
was swallowed, and what is there instead is a touch under the panel. The
movement is still a movement, and **no touch carries it**.

**The port's own log line.** `InputDispatcher: the click on
com.activision.callofduty.shooter is a tap at (960, 929.718)`.

**The game answered it.** The screen before the click held the bootcamp
dialog with the yellow **CONTINUE** button; the screen after the click holds
the next tutorial (*"BASIC CONTROLS TUTORIAL -- Slide on the left screen to
move"*). The game read the click as a finger and advanced -- the answer §6
could not give.

**One trap, found by the check itself.** The pointer is in the dispatcher's
record only **after it has moved**: a framework that was restarted has no
pointer yet, and `tools/mouse-tap-test.sh` died on the empty record. The
script nudges the mouse first now and reads the place after the nudge.

**Not measured:** the in-match HUD (see §6) -- the game is at its bootcamp
tutorial, and the anti-cheat's verdict is what ends a match before it starts.

### 7.5 The same build, measured again, and the touch screen the games may not see

*Measured on the port, 2026-12-11, late.*

**The measurement stands, and it was taken again the same evening.** The
build of 7.4 was put on the port a second way: the file was **replaced in
place** (`/system/lib64/libinputflinger.so`, written to a temporary name and
renamed over the old inode, so the running `system_server` was not disturbed)
and the port was **rebooted**, instead of the bind mount and the framework
restart of 7.4. The digest on the port is the build's own:
`7110541dfa21d3703177fc8f697850823c8aaffeac831b70ec199217e5ae2f54`. A
bind mount does not survive a reboot and the framework restart does not either,
so the file in place is the honest shape of the thing.

**And the mouse was a real mouse this time.** 7.4 used the laptop's
touchpad; the touchpad is a **TOUCHPAD** device and the rule steps aside for
it on purpose ("the touchpad's own taps are the desktop's"). So the click
was made with the port's own **uinput mouse** (`tools/uinput-mouse.c`,
`AOPC Test Mouse`, `/dev/input/event12`), which is a CURSOR device with
relative axes -- exactly what a USB mouse is to the framework. The
dispatcher's own line:

```
I InputDispatcher: InputDispatcher: the click on com.activision.callofduty.shooter is a tap at (1262.28, 678.441)
```

**The movement and the click, one after the other, one run.** A movement on
its own (`REL_X +150`, `REL_Y +60`, a SYN) produced **no** tap: the log held
no "is a tap at" line at all. The click that followed produced one. So the
rule is exactly what 7 says it is: **only the click is a tap**, and the
movement -- which is how the player looks around -- is left alone.

**The game's own quit was its own.** The run ended three seconds later with
the game's usual `EmulatorType is UnknownX86` and `QuitApplication
reason:kUnknown` at `GameEngine.SystemManager.InitializeServices()`. The tap
did not cause it.

**And the touch screen the games may not see.** The rule's own device --
**device 11, "Samsung SM-X910 Touchscreen"**, `Phys=i2c-SM-X910`,
`Sysfs=/devices/virtual/input/input12` -- is a **virtual** device, and the
whole input device list was open to the games (measured, from the games' own
view):

```
/dev/input games=/dev/input/event0 ... /dev/input/event12
/proc/bus/input/devices games=there [I: Bus=0019 ... N: Name="Lid Switch" ...]
/sys/class/input games=/sys/class/input/event0 ... /sys/class/input/input13
```

That list is the **port's own hardware**: the laptop's "Lid Switch", its
"Power Button", its "Sleep Button", its "Video Bus" (`LNXVIDEO`), its
"AT Translated Set 2 keyboard", its "Ideapad extra buttons", its "ThinkPad
Extra Buttons", its "Intel HID events", its "Intel HID 5 button array", its
"FTCS0038:00 2808:0101 Mouse" and "Touchpad", and the port's own
**"AOPC Test Mouse"** from the device test. A phone has none of them, and a
phone's app cannot read the list at all: the stock SELinux policy lets
only the input service open an event node, and this port runs **permissive**.

So the three paths are hidden from the games now -- `/dev/input`,
`/proc/bus/input/devices` and `/sys/class/input` -- by the port's own path
policy (`android_17/device/aopc/aopc/identity/policy.paths`, the table the
daemon publishes), and the A/B is the measurement: with the three rules the
games' view is **0 leak(s)**, without them it is **3**, with the list above
in it. The framework is not armed, so it keeps the input stack it needs to
deliver the tap.

**One trap, worth naming.** The kernel's rule matches the name a process
**answers to**, so the games' view has to be asked of a process that answers
to the game's name. A child process -- `ls`, `cat` -- answers to its own
name and is **not** armed, so a check that runs `ls /dev/input` measures the
wrong thing and reports the file as visible. The check asks the **shell**
(the builtin test, the builtin glob, the builtin redirection), because the
shell is the armed process.

## 8. The patch is not broken: the blindfold is the switch

*2026-12-23. The question was: "my mouse tap patch for libinput is not working,
check why". The answer is measured: **the patch works**, and the switch it reads
is the **blindfold** -- the click becomes a tap only under an app that cannot
see the mouse.*

### 8.1 The rule is in the library that ships

The file the port loads is the file the build produced:

```
# on the port
-rw-r--r-- 1 root root 4618368 2026-12-21 19:56 /system/lib64/libinputflinger.so
d141119004d943235d01eb3b01e889362d28a38659be442c2ffb47cc9f9ca6ba

# the build's own output
android_17/out/target/product/aopc/system/lib64/libinputflinger.so   (2026-12-23 22:08)
d141119004d943235d01eb3b01e889362d28a38659be442c2ffb47cc9f9ca6ba
```

The same digest, and the rule's own names are in it: `aopcMouseTap`,
`aopcInjectTap`, and the string `" is a tap at ("`. So the rule that §7 describes
is the rule that runs.

### 8.2 What the rule asks before it taps

The rule does not ask "is the mouse over a game". It asks **who owns the window
under the pointer** (`mWindowInfos.findTouchedWindowAt`, `InputDispatcher.cpp:5207`),
and it taps only when:

| the rule's question | what answers it |
|---|---|
| is there a window under the pointer at all? | `findTouchedWindowAt` -- no window, no tap |
| is that window's **owner uid** blind to the mouse? | `persist.aopc.input.<uid>.hide_input=1` |
| is the click the **primary** button? | `AMOTION_EVENT_BUTTON_PRIMARY` in the DOWN's `buttonState` |
| is it a mouse, and not the touchpad? | the source is `POINTER`, and not `TOUCHSCREEN` and not `TOUCHPAD` |
| is the map's own game under the pointer? | then the map taps where **its** layout says, and the rule steps aside |

So the switch is **per app**, and it is the blindfold -- the very switch §7.1
names. On the port on 2026-12-23 it was set for four uids:

```
[persist.aopc.input.10124.hide_input]: [1]   -> com.termux
[persist.aopc.input.10130.hide_input]: [1]   -> aopc.osarch.probe (the build tester)
[persist.aopc.input.10131.hide_input]: [1]   -> com.activision.callofduty.shooter
[persist.aopc.input.10199.hide_input]: [1]   -> no package any more (a stale uid)
```

(There are **seven** of them now -- §8.10 has the list as the daemon
publishes it.)

**Every other app -- the launcher, the store, every ordinary app -- is not
blindfolded, and its clicks stay clicks.** That is the rule working, not the
rule failing.

### 8.3 Three clicks, three answers (measured 2026-12-23, 22:39-22:41)

The same script, the same mouse -- the laptop's own **mouse interface**
(`/dev/input/event5`, `FTCS0038:00 2808:0101 Mouse`, the framework's device
**10**, a relative-axis device with `BTN_MOUSE`), the same primary-button
click -- and three different answers, because three different windows were
under the pointer:

| the window under the pointer | its uid | blindfolded? | what the click did |
|---|---|---|---|
| the launcher (`com.android.launcher3`) | 10090 | no | **stayed a click** -- `deviceId=10, source=MOUSE, DOWN/BUTTON_PRESS/BUTTON_RELEASE/UP` |
| the store (`com.aurora.store.nightly`) | 10125 | no | **stayed a click** -- the same four events |
| the port's own **taskbar strip** | 10088 (the overlay) | no | **stayed a click** -- and the dispatcher's log says why: `Dropping event because no targets were found` for the hover, and no tap line at all |
| the build tester (`aopc.osarch.probe`) | 10130 | **yes** | **became a tap** -- `deviceId=14, source=TOUCHSCREEN, DOWN/UP` |

The third row is the one that looks like a defect and is not: the port's own
taskbar is a **trusted overlay** at the bottom of the screen
(`[0,1116][1920,1200]`), it belongs to the system, and a click on the taskbar
is a click on the taskbar. The rule did not fire because the window under the
pointer was **not** the app's.

### 8.4 The click that became a tap

The run that passed, at the pointer's place (1800, 1090) -- inside the build
tester's own window (`[214,132][1826,1139]`) and outside the store's
(`[154,72][1766,1079]`), which is what the freeform desktop makes it:

```
MotionEvent(deviceId=10, source=MOUSE,      action=HOVER_MOVE, xCursorPosition=1799.7, yCursorPosition=1089.2)
MotionEvent(deviceId=14, source=TOUCHSCREEN, action=DOWN, pointers=[0: (1799.7, 1089.2)])
MotionEvent(deviceId=14, source=TOUCHSCREEN, action=UP,   pointers=[0: (1799.7, 1089.2)])
```

**The click itself is not in the record** -- it was swallowed -- and the touch
that replaced it carries the **panel's** id, `deviceId=14`
(`Device 14: Samsung SM-X910 Touchscreen`), with `source=TOUCHSCREEN`. The
click's own device was **10** (`Device 10: FTCS0038:00 2808:0101 Mouse`). The movement stayed a movement: the last `HOVER_MOVE` is
`source=MOUSE`, and no touch carries it.

The dispatcher's own line:

```
I InputDispatcher: InputDispatcher: the click on aopc.osarch.probe is a tap at (1799.71, 1089.21)
```

And with the **game** in front, in the same session, the same rule and the same
line with the game's own name in it:

```
I InputDispatcher: InputDispatcher: the click on com.activision.callofduty.shooter is a tap at (1620.55, 307.483)
```

(the game's uid 10131 is blindfolded too, so the game gets the tap as well.)

### 8.5 The device id moves, and the rule does not care

§7.4 measured the panel as **device 11**, and it is **device 14** now; the
physical panel's own id in the event hub is **19** (`Device 14: Samsung
SM-X910 Touchscreen`, `EventHub Devices: [ 19 ]`, `SysfsRootPath:
/sys/devices/virtual`). The ids move when the input stack is rebuilt, so a
page that names an id goes stale.

The rule does not read an id: `aopcTouchScreenDeviceIdLocked()` looks the panel
up **by name** and falls back to any `TOUCHSCREEN`-source device, which is why
the rule still lands on the panel after the ids moved.

### 8.6 The answer, in one line

**The patch is not broken.** A click becomes a tap when the window under the
pointer belongs to an app that is blind to the mouse; for any other app the
click stays a click, by design. To have the tap under another app:

```sh
tools/aopc-input-mask.sh <package> on    # before the app starts
```

and the check that says so:

```sh
./tools/mouse-tap-test.sh --package <package> --at <x>,<y>
```

**Not measured:** the tap in a match -- the anti-cheat's verdict ends the game
before a match starts (see [codm/README.md](codm/README.md)), and on 2026-12-23
the game quit on its own verdict while the port was in the foreground.

### 8.7 Where the conversion lives, and where it came from

The conversion is **not** in the app and not in the input reader: it is in the
**dispatcher**, in the port's own tree, and it is the port's own rule.

| the half | where it lives | the commit in the tree | the port's patch |
|---|---|---|---|
| **the rule**: a click becomes a tap under the panel | `android_17/frameworks/native/services/inputflinger/dispatcher/InputDispatcher.cpp` -- `aopcMouseTap()` :5473 (called from `notifyMotion` :5227), `aopcInjectTap()` :5607, `aopcTouchScreenDeviceIdLocked()` :5653, `aopcUidIsBlindToMouse()` :5588 | `c3fa945d247` "aopc: the click on the tablet's screen is a tap on the screen" (2026-12-11) | `patches/android/frameworks/native/0039-aopc-the-click-on-the-tablet-s-screen-is-a-tap-on-th.patch` (port commit `5c7c623`) |
| the switch's **name** (renamed, so the app cannot read the word the anti-cheat looks for) | the same file | `d4fe7517f7a` "aopc: the blindfold's property does not say emulator" (2026-12-18) | `0049-aopc-the-blindfold-s-property-does-not-say-emulator.patch` (port commit `000affb`) |
| the comment that says the name it reads | the same file | `52c4e9e2716` (2026-12-18) | `0050-aopc-the-dispatcher-s-comment-says-the-name-it-reads.patch` |
| **the other half**: the mouse is not in the app's own device list | `android_17/frameworks/base/core/java/android/hardware/input/InputManagerGlobal.java` (`HIDE_INPUT_PROPERTY_PREFIX` :256, `isInputHiddenForUid` :284) and `services/core/java/com/android/server/input/InputManagerService.java` | `5124086f7c699` "aopc: an app can be blind to the mouse and the keys" | `0024-aopc-an-app-can-be-blind-to-the-mouse-and-the-keys.patch` |
| the rename on that side | the same | `bf1f1244fd102` | `0042-aopc-the-blindfold-s-property-does-not-say-emulator.patch` |
| the half that works is the server's | the same | | `0044-aopc-the-blindfold-s-half-that-works-is-the-server-s.patch` |
| the **shell's own switch** (an app may not write a property, so the write goes through the framework) | `core/java/android/hardware/input/IInputManager.aidl`, `InputManagerGlobal.java`, `services/core/java/com/android/server/input/InputManagerService.java`; the port's own shell calls it in `aopc-ui/app/src/main/java/com/aopc/systemui/AppActions.kt:86` (`setMouseHidden`) | | `0045-aopc-the-desktop-shell-s-own-switch-for-the-blindfold.patch` |
| the panel the tap lands under | the touch screen as a device of its own | | `0036-aopc-the-touch-screen-is-on-the-i2c-bus.patch` |

**The two halves read the same name.** That is the whole point of the rename:
`persist.aopc.input.<uid>.hide_input`, read by the dispatcher (the tap) and by
the framework (the device list). A name one half reads and the other does not
is a tap for one of them and not for the other.

### 8.8 The game that was playing: Fairlight 84

*2026-12-23, 22:49-23:01.* The owner was playing **Fairlight 84**
(`com.miraclegames.farlight84`, uid **10136**) and the taps were not
registering. The rule was in the library and the game was in the foreground,
and the tap still did not happen.

**The switch was not set for this game.** The blindfold was set for four uids:
10124 (termux), 10130 (the build tester), 10131 (CODM) and 10199 -- a stale
uid with no package any more. Nothing for 10136.

**And the tool that sets it wrote it under the wrong name.**
`tools/aopc-input-mask.sh com.miraclegames.farlight84 on` set

```
persist.aopc.input.com.miraclegames.farlight84.hide_input = 1
```

-- the **package name** where the **uid** belongs. The tool took any target
that carries a digit for a uid (`*[0-9]*`), and this game's name ends in "84".
The dispatcher reads `persist.aopc.input.<uid>.hide_input`, so the switch was
written under a name nobody reads, and the script printed that it had done
something.

**Three defects in the tool, all fixed:**

1. a target is a uid only when it is **nothing but digits**; anything else is a
   package name and its uid is asked of the package manager;
2. the write is **read back** now, so a switch written under the wrong name
   can never look like a switch that was written;
3. the table's check was wrong twice over: it grepped for the literal line
   `absent.persist.aopc.input.10136.hide_input`, but the table carries the
   **shape** -- `absent.persist.aopc.input.*.hide_input`, which the bionic
   patch 0010's reader matches by prefix and suffix -- and the shell could not
   read the table at all (`Permission denied`), so the check always said "the
   table does not hide it". It matches the way the reader matches now, and it
   reads the table as root.

**And a fourth defect, in the check that answers the question.**
`tools/mouse-tap-test.sh` read the **first** `Pointer(id=0, MOUSE)` in the
dump -- and with two mice on the port (the laptop's own touchpad interface
and a USB mouse) that is the *other* mouse's pointer: the script moved one
mouse and clicked where the other one was. It reads the pointer of the device
it drives now, by the device's name -> the framework's id.

**The measurement, after the fix.** The switch set for uid 10136, the game
started again, the same script:

```
  mouse /dev/input/event5 (FTCS0038:00 2808:0101 Mouse, device 10)
  the pointer is at 959,619 (asked for 960,620)
  the rule's own line: InputDispatcher: the click on com.miraclegames.farlight84 is a tap at (1408.11, 446.519)
  the click became a tap
  the movement stayed a movement
  PASS
```

**The two halves do not start at the same moment.** The dispatcher's half is
read **per event** (`aopcUidIsBlindToMouse` asks the property service on every
click), so the tap works the moment the switch is set. The framework's half
-- the mouse out of the app's device list -- is read **once per process**
(`InputManagerGlobal.isInputHiddenForThisProcess` caches it per uid), so the
app has to be started again for that one. The tool says so, and it says it
about the half that needs it.

### 8.9 The tap follows the spoof list (2026-12-23)

**What the owner asked for**: "if a user enables the spoof for a game from
the aopc-keymapper, mouse taps are automatically enabled for that game".

**The list is the switch.** The keymapper's own list --
`/data/aopc/identity/identity.apps`, the packages that carry the identity
-- now carries the **blindfold** as well. The daemon publishes
`persist.aopc.input.<uid>.hide_input=1` for every package on that list and
takes it away for a package that leaves it. So turning the spoof on for a
game in the keymapper turns the tap on for that game, and turning it off
turns the tap off.

**Why the daemon writes it and not the app.** The keymapper is privileged
but **not** the system uid, and `IInputManager.setInputHiddenForUid` -- the
shell's own switch -- is a system/root call, so the app cannot set the
switch itself. The daemon runs as `u:r:init:s0` (`init.aopc.rc`) and
init may set a property of a named type, so **no sepolicy rule is needed**.

**The uid is this installation's uid**, taken from the package manager's own
list (`/data/system/packages.list`), and the daemon republishes whenever
that list or the app list moves -- the watcher sleeps **2 seconds** between
the two checks (`kWatchSeconds`, `aopc_control.c:379`) -- so the tap is in
force at the game's next launch. The switch the player turns does not wait
for the watcher: the WRITE verb republishes the policy at once, and the
measurement in 8.10 shows the blindfold there within a second of the tap.

**The two halves still start at different moments** (see 8.8): the
dispatcher's half is in force at once, the framework's half at the game's
next start. A game that is already running when the spoof is turned on
keeps the mouse in its device list until it is started again.

**The switch is taken away when the package leaves the list**, even if the
daemon was restarted in between: the uids of the last publish are read from
the daemon's own file (`/data/aopc/identity/identity.uids`), and that file
is what survives a reboot. A blindfold that
`tools/aopc-input-mask.sh` set by hand is not touched -- the file holds
only the uids of the app list.

### 8.10 Measured on the port (2026-12-24)

**The whole chain, on the device.** The switch in the keymapper is turned by
tapping it, the daemon publishes the blindfold, and the click becomes a tap
-- and with the switch off, the same click stays a click:

```sh
./tools/verify-tap-spoof.sh --serial 192.168.31.182:33445 --package com.rovio.baba --at 960,620
```

| the step | what the port said |
|---|---|
| the switch OFF | `persist.aopc.input.10135.hide_input = 0` -- the blindfold was taken away |
| the switch ON | `persist.aopc.input.10135.hide_input = 1` -- the blindfold landed |
| the daemon's own line | `published the blindfolds: 5 package(s) are blind to the mouse` |
| the click with the switch **OFF** | **no tap line at all** -- the click stayed a click |
| the click with the switch **ON** | `InputDispatcher: the click on com.rovio.baba is a tap at (960, 620.416)` |

**The negative half is what makes the positive half mean anything.** The same
mouse (`/dev/input/event5`, `FTCS0038:00 2808:0101 Mouse`, the framework's
device **10**), the same primary-button click, the same place on the screen
(960, 620), the same game in front -- and the tap is there with the switch on
and not there with it off. The game was **started again** for each half: the
app reads the switch once per process, so a game that was already running
keeps the mouse in its device list until it is started again.

**The switch is really the keymapper's own.** The page is not exported
(`exported="false"`), so the test starts it as root and **taps the switch**
where the accessibility dump says it is -- in the row of "Enable/Disable
AOPC-Spoof", which is the row the switch belongs to, not a fixed coordinate.

**Two things the test has to get right, and both were found by running it.**
The port **locks itself**, and the lock screen is drawn in the **stock
shade's own window** (the port's patch 0014 puts the keyguard there), so a
locked port answers every accessibility dump with the shade and the switch is
not in it. The test dismisses the keyguard and waits for the page to be the
window in front before it dumps. And the dispatcher's line is **waited for**,
not read once: the line is printed when the tap is injected, which is a
moment after the click, and a single read a fixed time later missed a tap
that was in the log. The read polls for fifteen seconds, and the mouse's
button is released before the click -- a press that was never released leaves
the mouse looking pressed, and the next "click" is the second half of a press
that started before.

**What the daemon publishes on its own.** The daemon's blindfolds cover
every package on the app list that is **installed**, and only those:

| the package | the uid | the blindfold |
|---|---|---|
| `aopc.osarch.probe` | 10130 | 1 |
| `com.android.vending` | 10072 | 1 |
| `com.activision.callofduty.shooter` | 10131 | 1 |
| `com.miraclegames.farlight84` | 10136 | 1 |
| `com.rovio.baba` | 10135 | 1 |

That is the **5** the daemon's own line counts. The list holds twelve
packages, and the seven that are not installed -- `com.critical.strike2`,
`com.dts.freefiremax`, `com.edkongames.mobs`, `com.epicgames.fortnite`,
`com.gamedevltd.modernstrike`, `com.supercell.brawlstars`,
`com.supercell.clashofclans` -- have no uid, so nothing is blindfolded for
them.

**The two blindfolds the daemon did not put there.** The port also carries
`persist.aopc.input.10124.hide_input=1` (`com.termux`) and
`persist.aopc.input.10199.hide_input=1` (a uid that is no longer any
package's). Neither package is on the app list, so the daemon leaves them
alone -- which is the rule: a blindfold set by hand with
`tools/aopc-input-mask.sh` is not taken away by the list.

## 9. The traps

* **A click outside the mapped window is not the map's.** The engine says so
  in the log, and the cursor has to be over the game for the click to count.
* **The touchpad's mouse interface is a mouse.** Its buttons fire the fire
  control; its gesture pad does not. They are two devices in the framework
  and one physical thing in the hand.
* **A `Dialog` over a game takes no touches** (2026-12-10) — the mouse panel
  is a plain overlay window for that reason, and the new switch is inside it.
* **Two free looks on the middle button cancel each other out.** The engine
  fires every binding a code owns, and the app refuses to write two.
* **The lock is a latch.** The middle button flips it, and so does the switch;
  the switch shows the engine's answer.
* **The device parses the command line itself.** A `su 0 sh -c '…'` block in
  an `adb shell` line is a quote trap: push the file and move it with plain
  commands instead.
