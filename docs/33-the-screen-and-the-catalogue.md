# Screen measurement, the editor's display size, and the key catalogue

This covers the key mapper's handling of display size compared with Panda Mouse Pro, and the layout of the key catalogue.

Panda has no screen test module to copy. Its screen handling is four mechanisms, and AOPC already has a stronger version of the one that matters: positions are stored as **fractions** of the display, resolution-independent by construction, whereas Panda stores pixels and rescales them. Comparing AOPC's code against Panda's turned up a real app-side defect, now fixed: the app measured the display once when its service started and never again, while the engine reads the display live. After a display size change, the editor drew keys against the old screen. The **Fire** key at 0.874 of the width was drawn **1679 px** from the left on a 1600 px screen, off-screen and 280 px from where the engine actually touched. The app now re-measures on configuration changes and re-places everything, measured on the system.

The key catalogue is wider, shorter and larger: the card is **960 dp** wide with **six** columns, shows **exactly three rows**, names are **1.35x** Material's `labelSmall`, the key under each name is **1.6x**, and gaps are **4 dp** across and **6 dp** down. The card is centred to the pixel (480..1439 on a 1920-wide screen, centre **959.5**).

Related pages: [21-keymapper](21-keymapper.md), [24-panda-mouse-pro](24-panda-mouse-pro.md), [30-the-movement-key-and-what-panda-mouse-does](30-the-movement-key-and-what-panda-mouse-does.md), and [32-the-mouse-sensitivity-and-the-shoot-key](32-the-mouse-sensitivity-and-the-shoot-key.md).

## Panda's screen handling

Panda Mouse Pro has no "test module". It has a screen measurement traveling from app to daemon, a conversion in the daemon, and a rescale in the keymap format:

### The app measures the display and sends it

`p303lLlii/il1.java:44` builds the measurement:

```java
DisplayMetrics metrics = new DisplayMetrics();
display.getRealMetrics(metrics);
...
```

`ScreenInfoBean` carries rotation, width, height, display id, a "touch translated" flag and density, and is sent to the daemon with `MESSAGE_SET_CONFIG`.

### The daemon stores it as the input configuration

`com/chaozhuo/gameassistant/inject/GetEventService.java:426` writes width and height into the daemon's `InputConfiguration`. The daemon also reads its own display the same way (`p000iL/Il1iLli.java:250`, `getRealMetrics`).

### The daemon converts screen coordinates to raw touch range

`com/chaozhuo/gameassistant/inject/input/TouchInputMapper.java:227` writes raw evdev events, so it converts a point in screen space to a point in the touch device's range, for each of the four rotations and with letterbox centring.

### The keymap stores its authoring screen

The keymap's first command is `CommandInfo.parseLine("size W H")` (`com/chaozhuo/gameassistant/czkeymap/view/liIli.java:643` and `SettingView.java:2124`). `CommandInfo.optimizeCommands()` (`com/chaozhuo/gameassistant/convert/bean/CommandInfo.java:164`) rescales the whole keymap when played on a different screen.

## AOPC's model

AOPC stores a position as a **fraction** of the display (`x`, `y` in `MapDocument`):

- There is no "size W H" line and nothing to rescale; a position is the same on any screen by construction.
- The engine multiplies the fraction by the display's logical size (`InputDispatcher.cpp:7566` -> `GameKeyMapper::setScreenSize()`, `GameKeyMapper.cpp:474`) and reads the size live from the display on every injection, not from a cache.
- Rotation and letterboxing are handled by the framework, not the mapper: AOPC injects through `injectInputEvent` -> `transformMotionEntryForInjectionLocked` (`InputDispatcher.cpp:5399`), so the window transform is applied on the way in. Panda needs its own conversion because its daemon writes raw evdev events and bypasses the framework.

Panda's screen measurement serves a purpose that is already covered in AOPC, measured in the engine on every event.

## The app measured the display once

Panda's app measures the display on every configuration change and sends the measurement. AOPC's app measured it once in `readDisplaySize()`, called only from `onCreate` (`MapperService.kt:386`). The engine reads the display live, so the two halves disagreed as soon as the display changed.

Measured with the editor open and the display resized to 1600x1000 with `wm size`:

| | The picture (app) | The touch (engine) |
|---|---|---|
| **Move** stick at `0.272, 0.582` | Drawn at 522, 698 (old screen's fraction of the new screen) | Injected at **435, 582** |
| **Fire** key at `0.874, 0.689` | Drawn at **1679**, 827 (79 px off a 1600 px screen) | Injected at **1398**, 689 |

The Fire key was off-screen. The player would have dragged a key the engine never touches there.

## The fix

`MapperService` now handles the configuration change and re-places everything (`MapperService.kt:566` and `:578`):

- **Re-measure** the display and density.
- **Log** the change: `the display's size changed: 1920x1200 -> 1600x1000`.
- **`saveAndPush()`**: a radius is a fraction of the screen's short side, so the document's radii change with the screen and the engine must be told.
- **Resize the editor's window**: it is the display's own size, not match-parent, because board pixels are screen pixels; a window keeping the old size would exceed the screen.
- **Re-place the control windows** at the new size (their positions are in their own window parameters, so a window left up keeps the old pixels).
- **Clamp the HUD** to the new screen (a HUD dragged to the right edge of a wide screen would hang off a narrow one) and re-place the crosshair.
- **`mBoard?.requestLayout()`**, since board keys are placed in display pixels.

The engine needed no change because it already reads the display live.

## Measurement on the system

Setup: 1920x1200, density 160, the probe (AOPC Build Tester) fullscreen, the mapper armed for `aopc.osarch.probe`. The stick binding is `x 0.272, y 0.582`. Touch input is injected with a raw evdev event on `/dev/input/event4`, because `adb shell input keyevent` goes straight into the dispatcher and never reaches the mapper.

| Display | App draws stick at | Engine injects touch at |
|---|---|---|
| 1920x1200 | **434.5**, 579 (side marks of the stick) | **522**, 698 = 0.272x1920, 0.582x1200 |
| 1600x1000 | **434.5**, 579 on the smaller screen | **435**, 582 = 0.272x1600, 0.582x1000 |

The picture and the touch agree at both sizes, and the log records the change both ways:

```
I/AopcMapper: the display's size changed: 1920x1200 -> 1600x1000
I/AopcMapper: the display's size changed: 1600x1000 -> 1920x1200
```

## The catalogue

The changes in `ui/EditorScreen.kt`:

| | Before | After |
|---|---|---|
| Card width | 620 dp | **960 dp** (`EditorScreen.kt:332`) |
| Columns | 5 | **6** (`:84`) |
| Rows shown at once | As many as fit | **3** (`:94`) |
| Row height | 118 dp, row as tall as its text | **118 dp, tile fixed to it** (`:105`, `:496`) |
| Gap between tiles | 8 dp across, 12 dp down | **4 dp** across, **6 dp** down (`:108`, `:111`) |
| Name text | Material's `labelSmall` | **1.35x** `labelSmall` |
| Key text | Material's `labelSmall` | **1.6x** `labelSmall` |
| Name box | 30 dp | **38 dp**, so two lines of the larger name fit |

**The card is centred to the pixel.** Measured on the 1920-wide screen: the black slab runs from **480** to **1439**, 960 px wide, centre **959.5**, against the screen's **960**. The card's width caps at 960 dp and it is centred in the editor's window, which is the display's own width.

**The fourth row used to peek over the card's edge.** The grid height is computed from the row height (`3 x 118 + 2 x 6` = 366 dp), but the row was as tall as its tallest tile, and a tile was 114 dp, six dp less than the computed height, so the fourth row showed over the card's bottom edge by six dp. The tile is now fixed to the row height (`EditorScreen.kt:496`, `heightIn(min = CATALOG_ROW_DP.dp)`), so the row matches the computed height and the fourth row starts below the card's edge. Measured: the card's bottom edge is at **y 573** and the third row's key line is the last thing on it; the previous build showed the fourth row's circles as half-moons over that edge.

## Not claimed

- **The image with this change was built but not run.** The change is in the app's Kotlin and travels inside the APK. The image of 2026-12-25 was built with `./build.sh android` + `./build.sh image` and includes the shell (the 48 MB `SystemUI.apk` carries it). What was running during measurement was the image of 2026-12-23 and the hand-installed APK, with matching digests: the build's sha256 and the installed `base.apk`'s sha256 are identical.
- **One anomaly was not reproduced.** In an earlier round, the layout file's stick `y` moved once from **0.582** to **0.505**, exactly one reach below the centre at the new screen size, and the engine then injected the touch at the arm's end instead of the centre. It did not happen again: the sequence was reproduced **four times** with an instrumented build logging every drag and save, and the document never moved. The only difference in the failing run was that the previous build (without the display-change handler) had the editor open with a stale 1920x1200 window on a 1600x1000 display before the app was reinstalled. No code path that writes a binding's position was found other than the board's drag and the editor's dialogs, and neither fired in the reproductions. This remains a documented unknown, not a fixed bug.
- **Panda's knobs are still not adopted.** The throw percent, diagonal angle, slide duration, drag speed and fire/press modes need new fields in the layout wire format (`AOPCKEYMAP6` -> v7), which cannot move before the engine that reads it; the engine lives in `system_server`, and an image build has been deferred.
