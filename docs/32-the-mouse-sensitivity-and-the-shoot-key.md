# Mouse sensitivity, the shoot key, and the Save button

This covers the key mapper's mouse model compared with Panda Mouse Pro: the system sensitivity grid, the fire/shoot key, the Save button, remembered key positions, and the default look speed.

The mouse sensitivity had a defect and is fixed: the "System sensitivity" slider used Panda's offset grid while AOPC's number is a multiplier, so neutral (1.0) was not on the grid. The panel showed **x0.95** while the engine ran **x1.00**, and the middle of the slider was **x-2.50**, an inverted look at 2.5x speed. The grid is now a multiplier grid with neutral exactly in the middle. The Save button is in both mouse-sensitivity panels, and key positions are remembered (measured: a stick dragged on the board comes back after the app is force-stopped). The shoot key is unchanged: Panda's fire-mode knob is not read by Panda's own daemon, so there is nothing to copy. Panda's mouse acceleration curve and random/quick/long-press modes are intentionally not adopted.

The Panda extraction is shared with [30-the-movement-key-and-what-panda-mouse-does](30-the-movement-key-and-what-panda-mouse-does.md); the general survey of Panda Mouse Pro is [24-panda-mouse-pro](24-panda-mouse-pro.md); the key mapper is [21-keymapper](21-keymapper.md).

## Panda Mouse's mouse model

Panda's mouse model uses three numbers, matching AOPC's three: `KeyMapSettingBean.sensitivity`, `sensitivityY` and `sensitivitySystem`. The app hands them to the daemon in one call (`il1/ConvertHelper.java:349`):

```java
this.f866liIli.m117LI(keyMapSettingBean.sensitivity, keyMapSettingBean.sensitivityY,
                      keyMapSettingBean.sensitivitySystem);
```

The daemon stores them (`com/chaozhuo/gameassistant/convert/core/ConvertCenter.java:384`).

### The third number is a multiplier derived from pointer speed

Panda's *system* number is the system's pointer speed, an offset from **-10 to +5** (Android's pointer-speed scale), converted to a multiplier before sending (`p242iLI/Ill1iI1.java:616`):

```java
public static float liIli(float f) {
    float fPow = (float) Math.pow(2.0d, f * 0.25f);
    ...
}
```

Offset **0** is multiplier **1.0**, offset **-10** is **0.177**, offset **+5** is **2.378**. The slider carrying the offset is in `czkeymap/view/AttributeSettingView.java:224,559`:

```java
this.f26913liILl1li.setProgress(Math.round(((curModeConfig.sensitivitySystem + 10.0f) * 100.0f) / 15.0f));
...
curModeConfig.sensitivitySystem = ((progress * 15.0f) / 100.0f) - 10.0f;
```

That is an offset grid shaped like pointer speed, not a multiplier grid. Copying it was the defect in section 3.

### Panda's mouse accelerates

Panda multiplies mouse movement by a speed-dependent factor (`Ilil11ILI/VirtualMouseEventConvert.java:243`):

```java
public final float ii1() {
    return (float) (((double) 1.0f) + (((double) 2.0f) * (1.0d - Math.exp(
        (-0.0015f) * ((float) Math.hypot(this.f4IL / 0.008f, this.ii1 / 0.008f))))));
}
```

and applies it on an 8 ms tick (`VirtualMouseEventConvert.java:266,275`):

```java
float fM20il = this.f245Ilil11ILI.m20il() * ii1();   // the system multiplier x the curve
float f = this.f4IL * fM20il;                         // the accumulated mouse delta
```

The factor is **1** at rest and saturates at **3**: about **2.3x** at 667 px/s and **2.9x** at 2000 px/s. A flick in Panda moves the view three times as fast as a slow move of the same size.

## The fire key in Panda's code

Panda's control catalogue has a **fire** (type 9) and a **sight** (type 10); the sight's toggle is what its UI calls the *shooting mode*. AOPC already has the same three controls, described in [24-panda-mouse-pro §8](24-panda-mouse-pro.md): the **Fire** control on `MOUSE_LEFT`, the **POV** (look) on mouse movement, and **free look** (`MOUSE_MIDDLE`) as the latch for shooting mode.

Panda's fire-mode knob does nothing in its own engine, settled from the daemon decompile:

- `KeyMappingInfo.ARGS2_FIRE_MODE = 8` (bit 3 of `args2`) is defined in the bean (`com/chaozhuo/gameassistant/convert/bean/KeyMappingInfo.java:14`) and read by nothing: no reader of `args2` bit 3 exists in the daemon's 215 decompiled files.
- `p000iL/Directions.java:138`'s `isFire(int)`, the helper that would have read it, is dead code: defined, never called.

The fire mode is a knob in Panda's data model that its own engine ignores. There is nothing to copy, and AOPC's fire needs nothing: it holds the finger down (`BindingType::Shoot` is the hold type, and free look is the only way into the look, `GameKeyMapper.cpp:1618-1626`).

### Panda's press modes

Panda's `args2` carries press behaviours read as raw bits:

| Bit | Behavior | Read at |
|---|---|---|
| 0 | Random offset | `iIiI1/FireEventModel.java:182`, `liIli/ConvertManager.java:828` |
| 1 | Quick press | `iIiI1/MultiplyEventModel.java:157`, `Ilil11ILI/il1.java:57` |
| 2 | Long press | `iIiI1/MultiplyEventModel.java:161`, `iIiI1/MacroEventModel.java:602`, `Ilil11ILI/Ilil11ILI.java:124` |

These are Panda UI's "press randomly / press quickly / press long" options. They are not adopted: they are humanising (a press landing elsewhere or at another time is not the player's press), and they require a new field in the wire format, which cannot move before the engine that reads it.

## The system sensitivity grid defect

AOPC's system sensitivity is a multiplier over both axes: 1 leaves the look unchanged, 0.5 halves it. It was carried on Panda's offset grid:

| | Before | After |
|---|---|---|
| Grid | -10 .. +5 in steps of 0.15 (Panda's pointer speed) | -1 .. +3 in steps of 0.05 |
| Positions | 100 | 80 |
| Neutral (1.0) | Not on the grid (0.95 and 1.10 were nearest) | Exactly the middle |
| Middle of slider | -2.50, an inverted look at 2.5x | 1.00 |

Measured before the change:

- The panel's **System sensitivity** read **x0.95** while the engine ran **x1.00**.
- The slider's middle read **x-2.80**, and the engine's record for the look (`AOPCKEYMAP6`, read from `system_server`'s memory) held `-6 7 0.62 0.62 0.053 0 0 -2.8 60 0 -2.8 ...`: the look was inverted at 2.8x.
- **"Match the mouse"** wrote **0.95** into the system multiplier, so the physical match came out as **0.19** instead of **0.20**, about 5% off.

The fix is in the app's model (`aopc-keymapper/app/src/main/cpp/aopc_model.h` and `aopc_model.c`). The system grid is now a multiplier grid: **-1 .. +3 in steps of 0.05**, 80 positions, with **1.0 as the fortieth** (the middle). The value in the file was always the multiplier, so a layout written under the old grid keeps its meaning; nothing is migrated or discarded.

Measured after the change:

- The panel's **System sensitivity** reads **x1.00** with the thumb exactly in the middle.
- **"Match the mouse"** gives **x0.20** (160 dpi screen over an 800 dpi mouse), exactly, and the engine's record holds `0 0 0.2 60 0 0.2`.
- A value outside the new range (the `-2.8` left in the file) is clamped into it by the model's rule when the layout is read, so the panel's number and the engine's number match.

## The Save button

Mouse sensitivity is set in two places: the editor's sheet over one control and the service's panel over the game. Both now have a **Save** button at the end of the rows, under "Match the mouse".

The sliders already wrote themselves when the finger lifted, and density is written when its dialog closes. The button is the player's "I am done": it saves the layout, tells the engine, shows **Saved**, and closes the panel or sheet. It matches the editor board's "Done" button and answers how to persist changes and return to the game.

## Remembered positions and the display-size mismatch

The layout is stored in `/data/data/com.aopc.keymapper/files/maps/<package>/<profile>.json`, and the editor writes it when a control is dragged.

Measured: the Move stick was dragged from `(207,955)` to `(520,700)`; the file's `x` changed from **0.108 to 0.272** and `y` from **0.796 to 0.582**. After force-stopping and restarting the app, the engine's record and the probe's touch both landed at the new place (`DOWN (522,698)`). Positions persist.

A related defect was also fixed: the editor read the layout into its own document and pushed it without telling the document the screen size, so every radius it pushed used the document's guess (a hardcoded 1080-wide screen), while the service used the display's own short side. The two maps disagreed by **11%** on the stick's throw, and which the engine held depended on who pushed last. Measured: the editor's spec carried `r = 0.089` and the service's `r = 0.08`. Display metrics are now read through one reader (`MapperService.screenOf()`), and the rule lives in the document's geometry (`MapDocument.applyScreen()`); both now carry `r = 0.08`.

## Behaviors not adopted

| Panda behavior | Reason |
|---|---|
| Mouse acceleration curve (1x -> 3x) | AOPC's engine uses the mouse's **raw** delta on purpose: "the one in the event has been through the acceleration curve, which both slows the aim down and makes the same movement travel a different distance at a different speed" (`GameKeyMapper.cpp`), and multiplies it by the physical match so the touch travels the same physical distance as the mouse, like a finger on a phone. Panda multiplies the accelerated delta by its own curve, making aim speed-dependent and breaking the physical match, with no setting to control it. |
| Random / quick / long press | A press landing elsewhere or at another time is not the player's press, and these modes require a new wire-format field that cannot move before the engine. |
| Fire mode | Panda's own daemon does not read it (section 2). |
| Compass knobs (throw percent, diagonal angle, slide duration) and drag speed | They require new fields in the wire format. The format is `AOPCKEYMAP6`, a fixed record; a new version is a v7 record, and the engine reading it lives in `system_server`, so the format cannot move before the engine, which only changes with an image build. |

## Gates

- The model's test (`tools/test-keymapper-native.sh`) passes, with a new test `testTheSystemSliderHoldsTheNeutralExactly`: neutral is the middle of the slider, and every slider position round-trips to a value it can give back.
- The app's JVM suite (`tools/host-tests/run-host-tests.sh`) passes.
- The app was built with the app-only path (`tools/build-keymapper-apk.sh`), installed, and digests compared: `feff944e3bbf4be1...` on both sides.

## The inverted look and the Invert movement switch

### What the layouts carried

Two of the seven layouts carried a third number, and both were negative:

| Game | File value | Meaning |
|---|---|---|
| Call of Duty | `"sensSystem":-8.8` | Panda's pointer-speed offset |
| Modern Strike Online | `"sensSystem":-0.15` | Panda's pointer-speed offset |

That number is Panda's third number (pointer speed offset from -10 to +5, converted by Panda's curve: offset 0 = 1.0, -10 = 0.177, +5 = 2.378).

AOPC read a pointer speed as a multiplier. The system grid became a multiplier grid on 2026-12-10, and these layouts predated it: -8.8 was outside the multiplier range (-1 .. +3) and clamped to -1.0, while -0.15 stayed. A negative sensitivity is an inverted look to the engine (`aopc_sensitivity_signed_clamp` keeps the sign on purpose), so the POV ran against the mouse.

**The sign chain was correct.** The evdev `REL_X`/`REL_Y` reach the engine through `CursorInputMapper`, which keeps the raw delta; the patch hands `rawRelativeX`/`rawRelativeY` to `GameKeyMapper::onMotion`; and `movePovLocked` moves the touch by `dx = dxPx * sensX / screenW`. The engine test `ThePovFollowsTheMouse` moves the mouse 192 px right on a 1920-wide screen and the injected touch goes right. The transport was right; the stored value was wrong.

### The migration

A layout written before the multiplier grid carries a pointer-speed offset in that field and must be read with its original meaning. The offset is converted with Panda's curve, `2^(offset/4)`, in the app's native library (`aopc_panda_system_multiplier`, tested natively by `tools/test-keymapper-native.sh`): **-8.8 becomes 0.218** and **-0.15 becomes 0.974**. A positive legacy number is left alone because the old slider wrote the number it displayed as a multiplier.

The conversion is one-shot and recorded in the file: the file carries `"format": 2`; a file without it is legacy and its third number is an offset. A file with the marker carries a multiplier, including one the player deliberately made negative.

Measured: Call of Duty's POV sheet reads **System sensitivity x0.20** where it read **x-1.00**, and the file reads `"sensSystem":0.218,"format":2`.

### The Invert movement switch

The overlay's mouse panel has a small **Invert movement** switch, off by default. It is the player's switch, not a layout number: the same mouse is used in every game, and each layout keeps the sensitivity the player tuned. It is applied when the layout is written for the engine, so the engine is given the negated value and the file is untouched. The engine already honours a negative sensitivity, so no new wire-format field was needed and the engine did not change.

Measured: the switch is in the panel between the system number and the density, it is off, and the system number reads **x1.00** with the thumb in the middle.

### The panel was a Dialog

A `Dialog` over a game takes no touches. Measured on 2026-12-10 with the panel open over the probe: the invert switch, "Match the mouse" and the close button all did nothing; the panel was a picture of a panel. The bar's buttons, in a plain overlay window, worked in the same session. The `Dialog`'s window is modal and focusable, and the game in front holds input. The panel is now a plain overlay window (`OverlayWindows.PANEL_FLAGS`): not focusable, so the game keeps the keyboard; not touch-modal, so a tap outside is a tap in the game; and the card is drawn by the app because the `Dialog`'s window was the card's background.

### What reaches the engine

The wire is a flat list of numbers written by the app's C library. The record's **eleventh** number is the system sensitivity, and the library folds it into both axes (`sens_x * sens_system`) while keeping the sign (`aopc_sensitivity_signed_clamp`). The mapper logs the pushed wire at detail level (`debug.aopc.mapper 1`):

```
push: invert=false ... -6 7 0.62 0.62 0.053 0 0  0.2 60 0  0.2 ...
push: invert=true  ... -6 7 0.62 0.62 0.053 0 0 -0.2 60 0 -0.2 ...
```

The **POV** and **free look** invert; the joystick, aim and zoom do not, because their sensitivity is not read by the engine here.

## Default look speed

The default was **1.00** (one screen pixel per mouse pixel), while the physical match is **0.20**, about five times too fast; every player had to lower the slider.

The default is now the physical match, computed by the same rule as "Match the mouse": screen density against mouse density (`Sensitivity.physical(screenDpi, mouseDpi)`), applied per axis because the two axes have their own density on a non-square screen.

The default belongs to the machine, not the layout, and is applied at runtime to every look whose number nobody gave:

- The service applies it when it measures the screen (`applyScreenToDocument()` -> `applyDefaultSensitivityToDocument()`).
- The game's page applies the same default when it pushes the layout (`GameActivity`), so the editor and game agree.

A binding carries two flags, `sensXGiven` and `sensYGiven`. The number in the file is the player's from the moment the file is read, and a typed number is the player's from the moment it is typed. A look with no number starts at the default; a look with a number keeps it. The flags ride along with `copyOf()` and with free look, surviving every copy.

The file never freezes the machine's number. `toJson()` writes the sensitivity when it is the player's own and when it is not the current default, so a layout used with another mouse or screen follows the machine, while a player-chosen number is kept even if it equals the default. (A 160 dpi display with an 800 dpi mouse makes the default exactly 0.20, also a slider step; without the second half of the rule the player's 0.20 was dropped from the file and the look followed the machine on the next mouse.)

Measured on 2026-12-24 (Angry Birds 2, display 1920x1200, 800 dpi mouse):

| | Before | Now |
|---|---|---|
| Mouse panel, X sensitivity | x1.00 | **x0.20** |
| Mouse panel, Y sensitivity | x1.00 | **x0.20** |
| System sensitivity | x1.00 | x1.00 |
| Wire POV record | `... 0 0  1 60 0  1 ...` | `... 0 0  0.202 60 0  0.202 ...` |

The wire's **0.202** is the physical match on this machine: the display reports `xDpi=161.48344` and `yDpi=161.26984`, and 161.48 over 800 is 0.2019, which the panel rounds to x0.20. The engine receives the number the panel shows.

Three tests cover this: a look with no number starts at the default, a look whose number was given keeps it, and the default is not written into the file.

## Not claimed

- **The image was not rebuilt.** The app was installed by hand, and the shipping path remains `./build.sh android`; the app's C model travels inside the APK, so an image build carries the new grid.
- Measurements used AOPC's own probe app (`aopc.osarch.probe`), not a game.
- The probe layout was left in the "matched the mouse" state (x0.20) after this round.
- The knobs (throw percent, diagonal angle, slide duration, drag speed) are not included: they need a wire-format change that cannot move before the engine.
- The direction was measured in the wire, not with the mouse: the real mouse cannot be moved remotely, and an injected mouse event has no raw delta, so the engine's POV cannot be driven from the shell. The sign chain relies on the engine test `ThePovFollowsTheMouse`, and the switch's effect is shown in the log above.
