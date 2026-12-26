# 32 -- The mouse sensitivity, the shoot key, and the Save button

**The ask.** The owner's, after the movement key was done (2026-12-10): *"check and see
if we can improve other key maps as well, specially shoot key and also see if the mouse
sensitivity can be fix or improved using panda mouse pro, and there is no save button in
the mouse sensitivity settings, also make sure the keymapper remembers the keys position
after it's set by the user so next time he don't have to set it manually."*

**The short answer.** Three of the four are done and measured on the port. The **mouse
sensitivity had a real defect and it is fixed**: the "System sensitivity" slider was on
Panda's *offset* grid while the port's number is a *multiplier*, so the neutral (1.0) was
not on the grid at all -- the panel said **×0.95** while the engine ran **×1.00** -- and
the **middle** of the slider was **×-2.50**, an *inverted* look at two and a half times the
speed. The grid is now a multiplier's grid and the neutral is exactly in the middle. The
**Save button** is in both mouse-sensitivity panels, and the **positions are remembered**
(measured: a stick dragged on the board comes back after the app is force-stopped). The
**shoot key** is the one that is *not* changed, and the reason is in Panda's own code:
the fire mode Panda's UI offers is **not read by Panda's own daemon**, so there is
nothing there to copy. The two things Panda has that the port does not -- its mouse
acceleration curve and its random/quick/long-press modes -- are **refused on purpose**,
and the reasons are below.

The Panda half of this is the same extraction as [30-the-movement-key-and-what-panda-mouse-does](30-the-movement-key-and-what-panda-mouse-does.md);
the general survey of Panda Mouse Pro is [24-panda-mouse-pro](24-panda-mouse-pro.md).
The key mapper itself is [21-keymapper](21-keymapper.md).

## 1. The mouse model, in Panda's own code

Panda's mouse is **three numbers**, and they are the port's three numbers:
`KeyMapSettingBean.sensitivity`, `sensitivityY` and `sensitivitySystem`. The app
hands them to the daemon in one call (`il1/ConvertHelper.java:349`):

```java
this.f866liIli.m117LI(keyMapSettingBean.sensitivity, keyMapSettingBean.sensitivityY,
                     keyMapSettingBean.sensitivitySystem);
```

and the daemon stores them (`com/chaozhuo/gameassistant/convert/core/ConvertCenter.java:384`).

### The third number is a multiplier, and Panda gets it from the pointer speed

Panda's *system* number is not a number the player types: it is the **system's pointer
speed**, an offset from **-10 to +5** (Android's own pointer-speed scale), and Panda
converts it into a multiplier before it sends it (`p242iLI/Ill1iI1.java:616`):

```java
public static float liIli(float f) {
    float fPow = (float) Math.pow(2.0d, f * 0.25f);
    ...
}
```

So in Panda the offset **0** is the multiplier **1.0**, the offset **-10** is **0.177**
and the offset **+5** is **2.378**. The slider that carries the offset is the one in
`czkeymap/view/AttributeSettingView.java:224,559`:

```java
this.f26913liILl1li.setProgress(Math.round(((curModeConfig.sensitivitySystem + 10.0f) * 100.0f) / 15.0f));
...
curModeConfig.sensitivitySystem = ((progress * 15.0f) / 100.0f) - 10.0f;
```

**That grid is an offset grid.** It is the shape of the pointer speed, and it is *not* the
shape of a multiplier -- which is exactly the mistake the port had made of it (§3).

### Panda's mouse accelerates

Panda multiplies the mouse's movement by a **speed-dependent factor**
(`Ilil11ILI/VirtualMouseEventConvert.java:243`):

```java
public final float ii1() {
    return (float) (((double) 1.0f) + (((double) 2.0f) * (1.0d - Math.exp(
        (-0.0015f) * ((float) Math.hypot(this.f4IL / 0.008f, this.ii1 / 0.008f))))));
}
```

and applies it on an **8 ms tick** (`VirtualMouseEventConvert.java:266,275`):

```java
float fM20il = this.f245Ilil11ILI.m20il() * ii1();   // the system multiplier x the curve
float f = this.f4IL * fM20il;                         // the accumulated mouse delta
```

The factor is **1 at rest** and saturates at **3**: about **2.3×** at 667 px/s and
**2.9×** at 2000 px/s. So a flick in Panda moves the view three times as fast as a slow
move of the same size.

## 2. The fire, in Panda's own code

Panda's control catalogue has a **fire** (type 9) and a **sight** (type 10), and the
sight's toggle is what its own UI calls the *shooting mode*. The port already has the
same three things, and they are described in [24-panda-mouse-pro §8](24-panda-mouse-pro.md):
the **Fire** control on `MOUSE_LEFT`, the **POV** (the look) on the mouse's movement, and
the **free look** (`MOUSE_MIDDLE`) as the latch that turns the shooting mode on.

What is new here is what Panda's **fire mode** knob actually does, because
[24-panda-mouse-pro §4.4](24-panda-mouse-pro.md) could not settle it statically and said
so. It can be settled now, from the daemon's decompile:

* `KeyMappingInfo.ARGS2_FIRE_MODE = 8` (bit 3 of `args2`) is **defined** in the bean
  (`com/chaozhuo/gameassistant/convert/bean/KeyMappingInfo.java:14`) and **read by
  nothing**: no reader of `args2`'s bit 3 exists anywhere in the daemon's 215 decompiled
  files;
* `p000iL/Directions.java:138`'s `isFire(int)` -- the helper that would have read it --
  is **dead code**: defined, never called.

So **the fire mode is a knob in Panda's data model that Panda's own engine ignores.**
There is nothing to copy, and the port's fire needs nothing: it holds the finger down
(`BindingType::Shoot` is the hold type, and the free look is the only way into the look
-- `GameKeyMapper.cpp:1618-1626`).

### The press modes are read, and they are taste

Panda's `args2` **does** carry press behaviours, read as raw bits:

| bit | what it does | where it is read |
|---|---|---|
| 0 | a random offset | `iIiI1/FireEventModel.java:182`, `liIli/ConvertManager.java:828` |
| 1 | a quick press | `iIiI1/MultiplyEventModel.java:157`, `Ilil11ILI/il1.java:57` |
| 2 | a long press | `iIiI1/MultiplyEventModel.java:161`, `iIiI1/MacroEventModel.java:602`, `Ilil11ILI/Ilil11ILI.java:124` |

They are the "press randomly / press quickly / press long" options of Panda's UI. They are
**refused** here, for two reasons: they are *humanising* -- a press that lands somewhere
else, or at another time, is a press the player did not make -- and they need a **new
field in the wire format**, which cannot move before the engine that reads it (§6).

## 3. The defect: the system's grid was not a multiplier's grid

The port's system sensitivity is a **multiplier over both axes**: 1 leaves the look as it
is, 0.5 halves it. It was carried on Panda's **offset** grid, copied wholesale:

| | before | after |
|---|---|---|
| the grid | -10 .. +5 in steps of 0.15 (Panda's pointer speed) | -1 .. +3 in steps of 0.05 |
| the positions | 100 | 80 |
| the neutral (1.0) | **not on the grid** (0.95 and 1.10 were the nearest) | **exactly the middle** |
| the middle of the slider | -2.50 -- an **inverted** look at 2.5x | **1.00** |

Measured on the port, before the change:

* the panel's **System sensitivity** read **×0.95** while the engine was running **×1.00**
  -- the number on the screen was not the number in force;
* the middle of the slider read **×-2.80**, and the engine's own record for the look
  (`AOPCKEYMAP6`, read out of `system_server`'s memory) held
  `-6 7 0.62 0.62 0.053 0 0 -2.8 60 0 -2.8 ...` -- **the look was inverted at 2.8 times**;
* **"Match the mouse"** wrote **0.95** into the system's multiplier, so the physical
  match came out as **0.19** instead of **0.20** -- the button that is supposed to make
  the touch travel the same physical distance as the mouse was 5 % off.

The fix is in the app's own model (`aopc-keymapper/app/src/main/cpp/aopc_model.h` and
`aopc_model.c`): the system's grid is a multiplier's grid now -- **-1 .. +3 in steps of
0.05**, 80 positions, and **1.0 is the fortieth**, the middle of the slider. The value in
the file was always the multiplier, so **a layout written under the old grid keeps its
meaning**: nothing is migrated and nothing is thrown away.

Measured on the port, after the change:

* the panel's **System sensitivity** reads **×1.00** with the thumb **exactly in the
  middle**;
* **"Match the mouse"** gives **×0.20** -- the physical match (a 160 dpi screen over an
  800 dpi mouse) -- exactly, and the engine's record holds `0 0 0.2 60 0 0.2`;
* a value from outside the new range (the `-2.8` this round left in the file) is clamped
  into it by the model's own rule when the layout is read, so the panel's number and the
  engine's number are the same number again.

## 4. The Save button

The mouse's sensitivity is set in **two** places: the editor's sheet (over one control)
and the service's panel (over the game). Both now have a **Save** button at the end of
the rows, under "Match the mouse".

It is not doing the writing: the sliders have always written themselves when the finger
comes off them, and the density is written when its own dialog closes. The button is the
player's **"I am done"**: it saves the layout, tells the engine, says **Saved**, and
closes the panel or the sheet. It is the same shape as the "Done" the editor's board has,
and it answers a question the panel could not answer before -- *"I have changed the
numbers; how do I make them stick and get back to the game?"*

## 5. The positions are remembered

The layout is the player's own file,
`/data/data/com.aopc.keymapper/files/maps/<package>/<profile>.json`, and the editor
writes it when a control is dragged.

Measured on the port: the Move stick was dragged on the board from `(207,955)` to
`(520,700)`; the file's `x` went **0.108 -> 0.272** and its `y` **0.796 -> 0.582**;
the app was force-stopped and started again; the engine's record and the probe's touch
both landed at the **new** place (`DOWN (522,698)`). The positions come back.

There was a second thing in that round, and it was a **defect**: the editor read the
layout into a document of its own and pushed it **without telling the document what the
screen is**, so every radius it pushed was the document's guess -- a hardcoded 1080-wide
screen -- while the service used the display's own short side. The two maps disagreed by
**11 %** on the stick's throw, and which one the engine held depended on who pushed last.
Measured on the port: the editor's spec carried `r = 0.089` and the service's `r = 0.08`.
The display's metrics are now read through **one** reader
(`MapperService.screenOf()`) and the rule lives with the document's geometry
(`MapDocument.applyScreen()`), and after the fix both carry `r = 0.08`.

## 6. What is refused, and why

| Panda | why not |
|---|---|
| the mouse acceleration curve (1x -> 3x) | The port's engine uses the mouse's **raw** delta on purpose -- "the one in the event has been through the acceleration curve, which both slows the aim down and makes the same movement travel a different distance at a different speed" (`GameKeyMapper.cpp`) -- and multiplies it by the **physical match**, so the touch travels the same *physical* distance as the mouse, like a finger on a phone. Panda multiplies the *accelerated* delta by its own curve: the aim would become speed-dependent, the physical match would break for every game on the port, and no setting would say so. |
| the random / quick / long press | A press that lands somewhere else, or at another time, is a press the player did not make. And they need a new field in the wire format, which cannot move before the engine that reads it. |
| the fire mode | Panda's own daemon does not read it (§2). There is nothing to copy. |
| the compass's knobs (the throw percent, the diagonal's angle, the slide's duration) and the drag's speed | They are real and they are good, and they all need new fields in the **wire format**. The format is `AOPCKEYMAP6`, a fixed record; a new version is a **v7** record, and the engine that reads it lives in `system_server`, so the format cannot move before the engine -- and the engine can only move in the owner's image build. |

## 7. The gates

* the model's own test (`tools/test-keymapper-native.sh`) is **OK**, with a new one:
  `testTheSystemSliderHoldsTheNeutralExactly` -- the neutral is the middle of the
  slider, and **every** position the slider has is a value it can give back (the round
  trip);
* the app's host suite (`tools/host-tests/run-host-tests.sh`) is **OK**;
* the app was built with the app-only path (`tools/build-keymapper-apk.sh`), installed on
  the port, and the **digests were compared**: `feff944e3bbf4be1...` on the host and on
  the device.

## 8. The inversion: what the layouts actually carried, and the switch

**The ask.** The owner's, after the grid change: *"fix the mouse pov button movement
settings they're inverted, correct it and add an option in the keymapper overlay mouse
settings section to invert movement or not, add a small switch there and keep it off by
default."*

**What the layouts carried.** Two of the seven layouts on the port carried a third number,
and both of them were **negative**:

| game | the file said | what that number is |
|---|---|---|
| Call of Duty | `"sensSystem":-8.8` | Panda's **pointer-speed offset** |
| Modern Strike Online | `"sensSystem":-0.15` | Panda's **pointer-speed offset** |

That number is Panda's **third** number, and Panda's third number is **not a multiplier**:
it is the **system's pointer speed**, an offset from -10 to +5, and Panda converts it with
its own curve before it sends it (§1). The offset 0 is the multiplier 1.0, the offset -10
is 0.177 and the offset +5 is 2.378.

**So the port read a pointer speed as a multiplier.** The system's grid became a
multiplier's grid on 2026-12-10 (§3) and those layouts were written before it: -8.8 was
**outside** the multiplier's own range (-1 .. +3) and was clamped to -1.0, and -0.15 was
inside it and stayed. A negative sensitivity is, to the engine, **an inverted look** --
`aopc_sensitivity_signed_clamp` keeps the sign on purpose. The result was a POV that ran
against the mouse.

**The sign chain was never the problem.** That was measured and not guessed: the evdev
`REL_X`/`REL_Y` reach the engine through `CursorInputMapper`, which keeps the **raw** delta;
the port's own patch hands `rawRelativeX`/`rawRelativeY` to `GameKeyMapper::onMotion`; and
`movePovLocked` moves the touch by `dx = dxPx * sensX / screenW`. The engine's own test
says it: `ThePovFollowsTheMouse` moves the mouse 192 px to the right on a 1920-wide
screen and the injected touch goes **right**. The transport was right; the **stored
value** was wrong.

**The fix is in the app's model, and it is a migration.** A layout written before the
multiplier grid carries a **pointer-speed offset** in that field, and it has to be read
with the meaning it was written with. The offset is converted with **Panda's own curve**,
`2^(offset/4)`, in the app's own native library (`aopc_panda_system_multiplier`, checked on
the host by `tools/test-keymapper-native.sh`): **-8.8 becomes 0.218** and **-0.15 becomes
0.974**. A positive legacy number is left alone: the old slider wrote the number it
displayed and it displayed that number as a multiplier, so a positive one is the
multiplier the player already tuned.

The conversion is **one-shot**, and the layout file says which it is: the file carries
`"format": 2`, and a file without it is a **legacy** layout whose third number is an
offset. A layout that carries the marker carries a multiplier -- and a multiplier the
player made **negative on purpose** stays negative.

Measured on the port: Call of Duty's POV sheet reads **System sensitivity x0.20** where it
used to read **x-1.00**, and the file on the disk reads `"sensSystem":0.218,"format":2`.

**The switch.** The overlay's mouse panel carries a small **Invert movement** switch,
**off by default**. It is the player's own switch and not a number of the layout: the same
mouse is in every game, and the layout keeps the sensitivity the player tuned. It is
applied **where the layout is written for the engine** -- the engine is given the other way
round and the file is not touched -- and the engine already honours a negative
sensitivity, so **no new field in the wire format** was needed and the engine did not have
to move.

Measured on the port: the switch is in the panel between the system's number and the
density, it is off, and the panel's own system number reads **x1.00** with the thumb in
the middle.

**The panel was a `Dialog`, and a `Dialog` over a game takes no touches.** That was
measured on 2026-12-10, with the panel open over the probe: the invert switch did
nothing, "Match the mouse" did nothing and the close button did nothing -- the panel was
a **picture** of a panel. The bar's buttons, in a plain overlay window of the mapper's
own, worked in the same session and in the same place. The `Dialog`'s own window is the
reason: it is modal and focusable, and the game in front holds the input. **The panel is
a plain overlay window now** (`OverlayWindows.PANEL_FLAGS`): not focusable, so the game
keeps the keyboard; not touch-modal, so a tap outside the panel is a tap in the game; and
the card is drawn by the app, because the `Dialog`'s window was the card's background.

**What the engine was actually given.** The wire is a flat list of numbers and the app's
own C library writes it: the record's **eleventh** number is the system sensitivity, and
the library **folds** it into the two axes (`sens_x * sens_system`) and keeps the sign
(`aopc_sensitivity_signed_clamp`). The mapper logs the wire it pushes -- at the detail
level, `debug.aopc.mapper 1` -- and the log says which way round the engine was told to
look:

```
push: invert=false ... -6 7 0.62 0.62 0.053 0 0  0.2 60 0  0.2 ...
push: invert=true  ... -6 7 0.62 0.62 0.053 0 0 -0.2 60 0 -0.2 ...
```

The **POV** and the **free look** turn round and the joystick, the aim and the zoom do
not, because their sensitivity is not read by the engine. That is the whole switch, in
the bytes the engine reads.

## 9. The default speed of a look

**The ask.** *"mouse sensitivity fix the default values usually are too fast for POV we
always need to reduce or sync it to reduce it's speed."* The default was **1.00** -- the
touch moves one screen pixel for every mouse pixel -- and on this port the physical match
is **0.20**, so the old default was about **five times too fast** and every player had to
pull the slider down before the game was playable.

**The default is now the physical match.** The same number the port's own "Match the
mouse" button computes: the display's own density against the mouse's own
(`Sensitivity.physical(screenDpi, mouseDpi)`), applied per axis -- the two axes have their
own density on a screen that is not square.

**The default belongs to the machine, not to the layout.** It is applied at runtime, to
every look whose number nobody gave:

* the **service** applies it when it measures the screen
  (`applyScreenToDocument()` -> `applyDefaultSensitivityToDocument()`), and
* the **game's page** applies the same default when it pushes the layout
  (`GameActivity`), so the editor and the game agree on the number.

**How "nobody gave it" is known.** A binding carries two flags, `sensXGiven` and
`sensYGiven`: the number in the file is the player's own from the moment the file is
read, and the number the player types is the player's own from the moment it is typed. A
look with no number of its own starts at the default; a look with a number keeps it. The
flags ride along with `copyOf()` and with the free look, so they survive every copy the
app makes.

**The file never freezes the machine's number.** `toJson()` writes the sensitivity when
it is **the player's own**, and when it is not the current default -- so the same layout
played with another mouse, or on another screen, follows the machine instead of carrying a
number that was true on the day it was saved, while a number the player chose is kept even
when it happens to be the default. (A 160 dpi display with an 800 dpi mouse makes the
default exactly 0.20, which is also a step of the slider: without the second half of that
rule the player's own 0.20 was dropped from the file, and the look went back to following
the machine on the next mouse.)

**Measured on the port** (2026-12-24, Angry Birds 2, display 1920x1200, an 800 dpi mouse):

| | before | now |
|---|---|---|
| the mouse panel, X sensitivity | x1.00 | **x0.20** |
| the mouse panel, Y sensitivity | x1.00 | **x0.20** |
| the system sensitivity | x1.00 | x1.00 |
| the wire's POV record | `... 0 0  1 60 0  1 ...` | `... 0 0  0.202 60 0  0.202 ...` |

The wire's **0.202** is the physical match on this machine: the display reports
`xDpi=161.48344` and `yDpi=161.26984`, and 161.48 over 800 is 0.2019 -- the panel shows it
rounded, as x0.20. The **engine was given the number the panel shows**, and the panel's
number is the number in force.

Three tests come with it: a look with no number of its own starts at the default, a look
whose number was given keeps it, and the default is not written into the file.

## 10. What is not claimed

* the **image is not rebuilt**: the app was installed by hand on the port, and the
  shipping path is still `./build.sh android`; the app's own C model travels inside the
  APK, so the owner's build carries the new grid;
* the measurements are the port's **own probe app** (`aopc.osarch.probe`) and not a
  game;
* the port's probe layout is the port's own test layout, and it was **left in the
  "matched the mouse" state** (×0.20) after the round;
* the **knobs** (the throw percent, the diagonal's angle, the slide's duration, the drag's
  speed) are **not** in this round: they are a wire-format change, and the format cannot
  move before the engine;
* the **direction itself was measured in the wire, and not with the mouse**: the port's
  real mouse cannot be moved from here, and an **injected** mouse event carries no
  **raw** delta, so the engine's POV cannot be driven from the shell either. The sign
  chain the engine uses is the port's own test (`ThePovFollowsTheMouse`), and what the
  switch does to it is what the log above shows.
