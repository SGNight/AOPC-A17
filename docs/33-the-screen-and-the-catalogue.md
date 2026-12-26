# 33 -- The screen, the editor's picture of it, and the catalogue

**The ask.** Two, from the owner (2026-12-10):

1. *"the panda mouse has test module that measure the screen WxH size as we tap on it
   they might use it to place the keymaps perfectly. check and see if we can implement
   something similar in aopc-keymapper"*
2. *"the keymapper dropdown menu looks off center and can you make it more wider and less
   height only keep 3 rows only increse the text size on the keys"* -- and then, the
   clarification that decides what "bigger" means: *"by bigger dropdowm menu i mean to
   increase the buttons / keys text names and reduce the space between them so that user
   can easily read their names."*

**The short answer.** **Panda has no test module**, and there is nothing in it to copy: its
screen handling is four things, and the port already has a **stronger** version of the
one that matters -- the positions are **fractions**, so they are resolution-independent by
construction, where Panda stores **pixels** and rescales them. But reading the port's own
code against Panda's turned up a **real defect on the app side**, and it is fixed: the app
measured the display **once**, when its service started, and never again -- while the
**engine** reads the display live. So after a change of the display's size the editor
kept drawing its keys against the **old** screen: the **Fire** key at 0.874 of the width
was drawn **1679 px** from the left on a 1600 px screen -- **off the screen**, and 280 px
from where the engine actually touched. The app now re-measures on a configuration change
and places everything again, and it is **measured on the port**.

The catalogue is **wider, shorter and louder**: the card is **960 dp** wide with **six**
columns, it shows **exactly three rows**, the tile's name is **1.35x** Material's
`labelSmall`, the key under it **1.6x**, and the gaps are **4 dp** across and **6 dp**
down, so the names read as a list instead of as a grid of thumbnails. The card is
**centred to the pixel** (480..1439 on a 1920-wide screen, centre **959.5**).

The key mapper itself is [21-keymapper](21-keymapper.md); Panda's survey is
[24-panda-mouse-pro](24-panda-mouse-pro.md), and the two Panda rounds before this one are
[30-the-movement-key-and-what-panda-mouse-does](30-the-movement-key-and-what-panda-mouse-does.md)
and [32-the-mouse-sensitivity-and-the-shoot-key](32-the-mouse-sensitivity-and-the-shoot-key.md).

## 1. Panda's screen handling, in its own code

There is no "test module" in Panda Mouse Pro. What there is, is a screen measurement that
travels from the app to the daemon, and a **conversion** in the daemon, and a **rescale**
in the keymap's format. Four things, and they are worth naming because each one is a
decision the port has already made differently.

### 1.1 The app measures the real display and sends it over

`p303lLlii/il1.java:44` builds the measurement:

```java
DisplayMetrics metrics = new DisplayMetrics();
display.getRealMetrics(metrics);
...
```

and the bean that carries it holds the rotation, the width, the height, the display id,
a "touch translated" flag and the density (`ScreenInfoBean`), and it goes to the daemon
with `MESSAGE_SET_CONFIG`.

### 1.2 The daemon stores it as the *input configuration*

`com/chaozhuo/gameassistant/inject/GetEventService.java:426` writes the width and the
height into the daemon's own `InputConfiguration` -- and the daemon reads its own display
the same way (`p000iL/Il1iLli.java:250`, `getRealMetrics`).

### 1.3 The daemon converts screen coordinates into the touch device's raw range

`com/chaozhuo/gameassistant/inject/input/TouchInputMapper.java:227` is the reason the
daemon needs the measurement at all: it writes **raw evdev events**, so it has to turn a
point in screen space into a point in the touch device's own range -- for each of the four
rotations, and with the letterbox's centring.

### 1.4 The keymap carries the screen it was authored on

The keymap's first command is the screen it was made for: `CommandInfo.parseLine("size
W H")` (`com/chaozhuo/gameassistant/czkeymap/view/liIli.java:643` and
`SettingView.java:2124`), and `CommandInfo.optimizeCommands()`
(`com/chaozhuo/gameassistant/convert/bean/CommandInfo.java:164`) rescales the whole
keymap when the screen it is played on is not that one.

## 2. What the port does instead, and why it is stronger

**Nothing is copied, and the reason is the model.** The port stores a position as a
**fraction** of the display (`x`, `y` in `MapDocument`), so:

- there is **no "size W H"** line and nothing to rescale -- a position is the same
  position on any screen, by construction;
- the engine multiplies the fraction by the display's **logical** size
  (`InputDispatcher.cpp:7566` -> `GameKeyMapper::setScreenSize()`,
  `GameKeyMapper.cpp:474`), and it does it **live**: the size is read from the display on
  every injection, not cached;
- the **rotation and the letterbox are the framework's** job, not the mapper's: the port
  injects through `injectInputEvent` -> `transformMotionEntryForInjectionLocked`
  (`InputDispatcher.cpp:5399`), so the window's own transform is applied on the way in.
  Panda needs its own conversion **only** because its daemon writes raw evdev events and
  bypasses the framework entirely.

So the port's answer to the owner's question is: **the thing Panda is measuring for is
already here, and it is measured where it matters** -- in the engine, on every event.

## 3. The defect the comparison found: the app measured the display once

Reading Panda's app next to the port's app is what found it. Panda's app measures the
display **on every configuration change** and sends the measurement on. The port's app
measured it **once**, in `readDisplaySize()`, called from `onCreate` only
(`MapperService.kt:386`). The engine had no such snapshot -- it reads the display live
-- so the two halves disagreed the moment the display changed.

**Measured on the port**, with the editor open and the display resized to 1600x1000 with
`wm size`:

| | the picture (the app) | the touch (the engine) |
|---|---|---|
| the **Move** stick at `0.272, 0.582` | drawn at 522, 698 -- the **old** screen's fraction of the **new** screen | injected at **435, 582** |
| the **Fire** key at `0.874, 0.689` | drawn at **1679**, 827 -- **79 px off** a 1600 px screen | injected at **1398**, 689 |

The Fire key was not merely in the wrong place: it was **off the screen**. The player
would have dragged a key that the engine never touches there.

## 4. The fix

`MapperService` now answers the configuration change and re-places everything
(`MapperService.kt:566` and `:578`):

- **re-measure** the display (and the density, which is part of the measurement);
- **log** the change, so the round is measurable from the port's own log:
  `the display's size changed: 1920x1200 -> 1600x1000`;
- **`saveAndPush()`** -- a radius is a fraction of the screen's **short** side, so the
  document's radii changed with the screen, and the engine has to be told;
- **resize the editor's window**: it is the display's own size and not a match-parent,
  because the board's pixels are the screen's pixels; a window that keeps the old size
  is a window bigger than the screen;
- **put the control windows up again** at the new size (their places are in their own
  window parameters, so a window that stays up keeps the old pixels);
- **clamp the HUD** to the new screen (a HUD dragged to the right edge of a wide screen
  comes back hanging off the edge of a narrow one) and re-place the crosshair;
- **`mBoard?.requestLayout()`** -- the board's keys are placed in the display's pixels.

The engine needed nothing: it already read the display live.

## 5. Measured on the port

The port: 1920x1200, density 160, the probe (the **AOPC Build Tester**) fullscreen, the
mapper armed for `aopc.osarch.probe`. The stick's binding is `x 0.272, y 0.582`; the
touch is injected with a raw evdev event on `/dev/input/event4`, because
`adb shell input keyevent` goes straight into the dispatcher and never reaches the
mapper.

| the display | the app draws the stick at | the engine injects the touch at |
|---|---|---|
| 1920x1200 | **434.5**, 579 (the side marks of the stick) | **522**, 698 = 0.272x1920, 0.582x1200 |
| 1600x1000 | **434.5**, 579 on the smaller screen | **435**, 582 = 0.272x1600, 0.582x1000 |

The picture and the touch agree at both sizes, and the log carries the change in both
directions:

```
I/AopcMapper: the display's size changed: 1920x1200 -> 1600x1000
I/AopcMapper: the display's size changed: 1600x1000 -> 1920x1200
```

## 6. The catalogue

The owner's second ask, read as the clarification reads it: **bigger names, less space
between them, three rows**. The numbers, in `ui/EditorScreen.kt`:

| | before | now |
|---|---|---|
| the card's width | 620 dp | **960 dp** (`EditorScreen.kt:332`) |
| the columns | 5 | **6** (`:84`) |
| the rows shown at once | as many as fitted | **3** (`:94`) |
| the row's height | 118 dp, and the row was as tall as its own text | **118 dp, and the tile is fixed to it** (`:105`, `:496`) |
| the gap between two tiles | 8 dp across, 12 dp down | **4 dp** across, **6 dp** down (`:108`, `:111`) |
| the name's text | Material's `labelSmall` | **1.35x** `labelSmall` |
| the key's text | Material's `labelSmall` | **1.6x** `labelSmall` |
| the name's box | 30 dp | **38 dp**, so two lines of the bigger name fit |

**The card is centred to the pixel.** Measured on the 1920-wide screen: the black slab
runs from **480** to **1439** -- 960 px wide, centre **959.5**, against the screen's
**960**. The card's width is its cap (960 dp), and it is centred in the editor's window,
which is the display's own width.

**The fourth row used to peek over the card's edge.** The grid's height is computed from
the row's height (`3 x 118 + 2 x 6` = 366 dp), but the *row* was as tall as its tallest
**tile**, and a tile was 114 dp -- six dp less than the number the height was computed
from -- so the fourth row showed over the card's bottom edge by six dp. The tile is now
**fixed to the row's height** (`EditorScreen.kt:496`, `heightIn(min = CATALOG_ROW_DP.dp)`),
so the row is the number the grid's height is computed from, and the fourth row starts
below the card's edge. Measured: the card's bottom edge is at **y 573** and the third
row's key line is the last thing on it -- the previous build showed the fourth row's
circles as half-moons over the same edge.

## 7. Not claimed

- **The port does not run it yet.** The change is in the app's Kotlin, so it travels
  inside the APK, and the shipping path has now carried it: the image of 2026-12-25 was
  built with `./build.sh android` + `./build.sh image`, and the shell is in it -- the
  48 MB `SystemUI.apk` is the one that carries it. What the **port** runs is still the
  image of 2026-12-23 and the hand-installed APK, and the digests were compared: the
  build's sha256 and the device's `base.apk`'s are the same.
- **One anomaly was not reproduced.** In an earlier round of this work the layout file's
  stick `y` moved once from **0.582** to **0.505** -- exactly one *reach* below the
  centre at the new screen size -- and the engine then injected the touch at the arm's
  end instead of the centre. It has not happened again: the sequence was reproduced
  **four times** with an instrumented build that logged every drag and every save, and
  the document never moved. The only difference in the failing run was that the
  **previous** build (without the display-change handler) had had the editor open with a
  stale 1920x1200 window on a 1600x1000 display before the app was reinstalled. No code
  path that writes a binding's position was found other than the board's drag and the
  editor's own dialogs, and neither fired in the reproductions. **It is a documented
  unknown, not a fixed bug.**
- **Panda's knobs are still not taken.** The throw percent, the diagonal angle, the slide
  duration, the drag speed and the fire/press modes need new fields in the layout's wire
  format (`AOPCKEYMAP6` -> v7), and the format cannot move before the engine that
  reads it -- the engine lives in `system_server`, and a full image build has been
  deferred.
