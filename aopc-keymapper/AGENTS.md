# AGENTS.md

The Games Manager: the app half of the AOPC key mapper. It picks a game, stages a layout for it
into the framework, and runs the overlay over the game while the game runs.

**This file is the guide to this one app.** The port's rules — the port's address, the pstore,
the disk, the SELinux situation, the image build — are in the repository's root `AGENTS.md`, and
they outrank anything here. What is here is the part that is true of *this* app alone: where its
code is, how to build and test it without a full Android build, and the handful of traps in it
that have already cost an hour each.

The rules below are the ones that were learned the hard way. Each one names the file it is about,
so it can be checked rather than believed.

---

## The shape of it

The app is three screens and a service, and the model's half is in C.

| file | what it is |
|---|---|
| `app/src/main/java/com/aopc/keymapper/MainActivity.kt` | the game's list: every app the mapper offers (`GameList.kt` says which), the status strip, the preset controls |
| `.../GameActivity.kt` | one game's page: its two input profiles, the Fullscreen switch, the **clean-data** switch, and **Launch** — which arms the mapping, starts the overlay service and launches the game. It **does not close a game that is already running**: the mapping goes into the running game and its task is brought to the front (`moveTaskToFront`), because a launch that closes the game throws away the run that was already there — its progress, its download, and the identity it was forked with. The **identity** is the one thing a running game cannot be given (it is delivered at the fork), so it is in force at the next launch, and the port's own writer closes a package that enters the identity list while it runs |
| `.../MapperService.kt` | the live overlay: the floating bar, the on-screen controls, the mouse's panel, the editor, the HUD, and the state that comes back from the engine |
| `.../OverlayWindows.kt` | the window flags the mapper's windows carry, and the add/remove/update of them. The flags are the interesting part: they are why a control is an indicator and the editor is a target |
| `.../OverlayBar.kt`, `.../OverlayHud.kt`, `.../OverlayHandle.kt` | the overlay's panes |
| `.../EditorPanel.kt`, `.../EditorDialogs.kt`, `.../EditorBoard.kt` | the editor's half: the panel, the pickers and the sheets, the board's canvas |
| `.../MapDocument.kt` | one game layout, in exactly the schema the engine parses |
| `.../GamePalette.kt` | the game's own controls: the templates the picker offers |
| `.../GameList.kt` | which apps the list offers |
| `.../KeyCatalog.kt` | every key the platform knows, by name and by code |
| `.../Profiles.kt` | which of a game's two slots is live, and where a document comes from |
| `.../Catalog.kt` | loads, validates, fetches, imports and resets `res/raw/keymaps.json` |
| `.../StateBlob.kt` | the binary blob the engine pushes: the overlay's state |
| `.../Sensitivity.kt` | the mouse's sensitivity model — the arithmetic is in C, this is the Kotlin face of it |
| `.../MousePrefs.kt` | the mouse's own settings: the density and the inversion. They are the mouse's and not the game's, so they live in the mapper's preferences and not in a layout |
| `.../ControlClient.kt` | the socket to the port's own control daemon (the status strip's restart button talks to it, and so do the two things an app cannot do for itself: **stopping another app's process** and **erasing a game's data** — `CLOSE` and `CLEAR` are the daemon's, because they are root's) |
| `.../Identity.kt` | the port's identity and the per-game switch: the **Identity** card on the game page writes the list of packages that carry the identity — `/data/aopc/identity/identity.apps`, one package name per line — through the daemon, and the **framework reads that list at every fork**, so the switch is in force at the **next launch** of the game. The property table it is paired with, `/data/aopc/identity/identity.env`, is read and never written from here. It holds no Context, so the host suite can check the round trip |
| `.../TypeScale.kt` | the type scale, shared by the Compose half and the canvas half, so the two cannot drift apart |
| `.../ControlView.kt` | one control over the game: a **plain View**, not a Compose one, and the overlay's own ink |
| `.../ui/` | the screens, in Compose: `EditorScreen.kt` (the editor), `GameScreen.kt` (the game's page), `LibraryScreen.kt` (the list), `OverlayChrome.kt` (the bar), `OverlaySheetContent.kt`, `OverlayMouseContent.kt`, `OverlayHudContent.kt`, `KeyPickerContent.kt` (the key picker's field and list), `DialogContent.kt` (the dialogs' rows: a list, a number, a message), `ComposeDialogs.kt` (the platform window that carries them), `CrosshairCanvas.kt` (the crosshair's own ink), `AopcSlider.kt` (the one slider both halves use), `Theme.kt` |
| `.../ui/` is **not** a package boundary | the screens keep the app's own package on purpose: the engine, the wire format and the palette are package-private, and making five classes public to satisfy a directory name would be the worse trade |
| `app/src/main/cpp/aopc_model.c` | **the model**: the wire format the engine reads, the sensitivity arithmetic, the geometry. Plain C, no Android in it |
| `app/src/main/cpp/jni_bridge.c` | the only file that knows what a `JNIEnv` is |
| `app/Android.bp` | the app module `GamesManager` and the harness module `GamesManagerTest` |
| `app/tests/` | the app's own tests, and `MapperTestActivity.kt` — the harness's runner |
| `tools/check-keymaps.py` | the offline validator for `res/raw/keymaps.json` |

The engine is **not** here. It is the framework's: `android_17/frameworks/native/services/
inputflinger/dispatcher/GameKeyMapper.{cpp,h}`, and a change to it is a **patch** in
`patches/android/frameworks/native/`, not an edit in the tree. The Java side of the bridge is the
framework's too (`InputManagerGlobal.setGameKeyMap()`, `setGameKeyMapperActivePackage()`,
`setGameKeyMapperEnabled()`, `setGameKeyMapperTaskId()`, and the observer registration) — those
live in `patches/android/frameworks/base/`.

---

## Working on it

### Build

```sh
cd /run/media/lenovo/Dev/android17/AOPC-A17

./tools/stage-keymapper.sh      # copy aopc-keymapper/ into the tree -- ALWAYS
./tools/build-keymapper-apk.sh  # -> out-keymapper/GamesManager.apk, platform-signed
```

`build-keymapper-apk.sh` is the **app-only** path: it does with `aapt2`, `kotlinc`, `javac`, `d8`
and `apksigner` exactly what Soong does with the app module, in a couple of minutes instead of
forty. The shipping path is still `./build.sh android`, and it is the one that ends up in the
image.

**`stage-keymapper.sh` is not optional.** `aopc-keymapper/` is the source of truth and it is the
only copy in git; the tree builds `android_17/vendor/aopc/keymapper`, and the script copies one
into the other and writes a `.stage-manifest`. Forget it and the build is of the *old* app, and it
succeeds. `tools/precheck.sh` compares the two and says so.

`adb install -r out-keymapper/GamesManager.apk` puts it on the port. **Compare the digests**
afterwards — the APK's `sha256sum` and the device's must be the same. A module that loads is not
proof that the module you built is the one that loaded.

### Test

```sh
./tools/host-tests/run-host-tests.sh    # the host suite: pure Kotlin, no device, seconds
./tools/build-keymapper-tests.sh        # the device harness: build, install, run
./tools/test-keymapper-native.sh        # the C model's own test
python3 aopc-keymapper/tools/check-keymaps.py   # the presets' validator
./tools/precheck.sh                     # the gate: lint, XML, the patch series, the staged copy
```

The host suite is the fast one and it catches most things. The device harness is a **separate
app** (`com.aopc.keymapper.tests`) that carries its own copy of the classes under test, because
this tree's framework refuses to start a self-targeting instrumentation. Its result is in logcat
under the tag `AopcMapperTest`, and the whole report is written to
`/data/user/0/com.aopc.keymapper.tests/files/mapper-test-report.txt` — read that file, because the
log buffer is a ring.

**A test class is registered by name in two places**, and both have to be updated or the test runs
nowhere: `app/tests/MapperTestActivity.kt` (the device harness) and
`tools/host-tests/com/aopc/keymapper/HostTestRunner.java` (the host).

### Measure on the port

```sh
source tools/port-device.sh && S=$(port_serial)   # the address moves; never hard-code it
adb -s "$S" exec-out screencap -p > /tmp/shot.png
```

The overlay only comes up the way a player's does: open the **manager**, tap the game's card, and
tap **Launch**. That is what arms the mapping and starts the service. `am start` on
`GameActivity` without the package extra bounces straight back to the manager.

**Back up the player's layout before you touch it.** It is at
`/data/data/com.aopc.keymapper/files/maps/<package>/<profile>.json` (`desktop.json` for the
keyboard slot, `gamepad.json` for the other). Copy it somewhere, and put it back with the same
`md5` afterwards:

```sh
adb -s "$S" shell "md5sum <file>"                      # before
adb -s "$S" shell "cp /data/local/tmp/<file>.bak <file>"
adb -s "$S" shell "md5sum <file>"                      # after: the same digest
```

Measure pixels, not intentions. The bar's width was measured from a screenshot
(`555px → 493px`), not read off the layout, and the layout said the icons were not what made it
wide.

---

## The traps

### The editor's window cannot take the keyboard -- unless the player is searching

The editor's overlay window is deliberately **`FLAG_NOT_FOCUSABLE`**: the framework sends the
**key** events to the *focused* window, and the mapper's windows must not take the keyboard away
from the game. A window that cannot take focus cannot take the keyboard either, so **a text
field inside the editor's window cannot be typed into** while the window is unfocusable.

**The catalogue's search is a field in the card, and the card is in the editor's window.** So the
editor's window takes the focus **while the player is searching** and gives it back when the
search ends:

- the tap is watched at the **`PointerEventPass.Initial`** pass, before anything else sees it and
  without consuming it, so the field still gets the tap and still tries to focus itself;
- the window's flags are changed **first** (`OverlayWindows.setEditorFocusable()`), and the field
  is focused again once it can be -- a window that is still `FLAG_NOT_FOCUSABLE` throws the
  request away;
- the search ends when the **clear button** is tapped or when the **card is closed**, and either
  one puts `FLAG_NOT_FOCUSABLE` back.

**The cost is the game's keyboard, for the length of a search.** That is the trade, and it is the
right one: the game behind the editor is unplayable by touch anyway, and the editor is where the
mouse is the tool.

**The mouse is a different matter, and the flag has nothing to do with it.** The mouse's button
events go to the window **under the pointer** (`InputDispatcher::findTouchedWindowAt`), not to the
focused one, so taking the focus never takes the mouse away from anything. What lets the mouse
through the mapper's windows to the game is the other flag: the play-mode windows are
**`FLAG_NOT_TOUCHABLE`**, so the framework does not stop at them. An earlier version of this file
had it the other way round -- it said the mouse follows the focus -- and the framework's own code
says otherwise (`InputDispatcher::dispatchMotionLocked`: a pointer event, and a mouse is a
pointer, goes through `findTouchedWindowTargets`; only a **non**-pointer source, a trackball,
goes to the focused window).

The **key picker** (`KeyPicker.kt`) and the **density dialog** are still dialogs: they are
separate windows of their own and they are focusable, and a field in the editor's window is
not.

The editor's window is the one mapper window that is **not** `FLAG_NOT_TOUCH_MODAL` — it takes
every touch, because the board is where the keys are dragged. The on-screen controls over the game
are the opposite: `FLAG_NOT_TOUCHABLE`, because they sit exactly where the engine injects its
touches. **They are an indicator, not a touch target.** Do not design a feature on the assumption
that a tap reaches them.

**Do not "improve" the search into a dialog and do not "improve" it back into a button.** It is a
field in the card, and it narrows the card as the player types: the card is the search's result,
not a list behind it.

### The sights are the controls that are not drawn over the game

The POV's key is the **mouse's movement** and the free look's is the middle mouse button's
look, and neither of them is a key the player presses -- so there is nothing on the glass
that says "press here", and a round circle in the middle of a game's art looks like a button
that is not there. They are the **sight** instead: the place the view is centred on, the way
the middle of a screen is where a gun's own sight is.

So the two of them are **not drawn over the game** (they are drawn in the editor, where the
player can move them) and they **land in the middle of the screen** by default. The rules
are `OverlayModels.Controls.drawn()` and `MapDocument.newControlSpot()`, so the host suite
can check both. The **aim** is not one of them: it is a circle the player pushes the touch
around in, and it is a real control.

### The board says the button, not the name

A round on the board carries the **key** it is bound to -- "F", "MOUSE_LEFT", "MOUSE_MOVE"
-- and not the control's name ("Fire", "Shoot", "POV"). The board is where the keys are
placed and the keys are read there, and the player is the one pressing the key.

A control with **several** keys says its name instead, because it has no one button to
show: the stick is four keys (W, A, S, D) and it says "Move", and the analog stick is two
axes and it says "Analog stick". The rule is `MapDocument.Binding.boardLabel()`.

### The keys are the mapping's face, and a mapping that is off takes them down

The bar's switch is the engine's own flag, and the engine is what decides whether a key
becomes a touch. So a mapping that is off has nothing to inject, and the circles that
say where the keys are say something untrue: the player turned the mapping off and the
keys stayed on the glass.

**The rule that says whether the keys belong on the screen is in one place**
(`OverlayModels.Controls.visible()`), and it reads six facts: the game is gone, the
player hid the keys, the editor is open, the mapping is on, the player asked for the
keys to hide while aiming, and the look is in force. It was the service's own rule
before, and the service is Android -- so a rule nobody can check is a rule that drifts.

**Every path that puts the keys up goes through it.** Three of them used to decide on
their own (`if (mControlsShown) showControls()`): the service starting, the overlay
coming back from behind the handle, and the editor closing. Each of them was a way for
the keys to come back over a game that was not being mapped, and each of them now asks
the rule instead.

**The engine's answer is the truth, and the switch shows it.** The keys come down at
once when the player turns the switch off -- the engine's own push comes with its next
tick, and a circle left on the glass in the meantime is a circle that says the keys
still do something. They come back when the engine says the mapping is on.

### A new control goes to the bottom of the board, in a place of its own

Every control the player adds -- a tile from the catalogue, a Tap, a Multiply, an Order,
a stick, a second position for a key -- lands at the **bottom middle** of the screen,
and the next one is a step to the side of it. The step is the control's own width and a
margin, so two of them cannot land on one another, and a place that is taken is passed
over.

**The POV is the one exception** (2026-12-25): it is the **sight**, and the sight is in the
**middle** of the screen -- `MapDocument.newControlSpot(binding)` reads the control's type
and gives a POV the middle, whatever else is on the board.

**The rule is the document's** (`MapDocument.newControlSpot()`), and the editor only
calls it. It was three rules before: the catalogue's own place, the middle of the
screen, and a scatter that depended on how many controls the layout had.

**The catalogue's own place is gone.** The shipped palette's places were the
**catalogue's tile grid** -- a "Reload" landed in the top left corner and a "Fire"
somewhere else entirely, and the two were as far apart as the grid said -- and the
per-game palettes' places were the game's HUD. The place of a new control is the
document's rule now, and `gamepalette.json` and the per-game palettes carry no place
any more. The validator says so out loud: a palette entry with an `x` or a `y` is
ignored, and it is a warning.

### A control made out of another one carries every field the engine reads

**The palette's swipe went nowhere for a whole round because one field was not copied.**
`GamePalette.Control` carries the direction a swipe travels in (`dx`, `dy`), and the
palette's own file gives five of them one: "Swipe up", "Swipe down", "Swipe left",
"Swipe right" and "Drag". The tile's handler built a `MapDocument.Binding` out of the
control and copied the key, the code, the name, the type, the place and the size --
**and not the direction**, so it stayed at zero.

The engine computes a swipe's end point as **the start point plus the direction**
(`GameKeyMapper.cpp:2009-2010`), so a swipe with no direction puts the finger down and
takes it straight back up: it is a tap that never moved, on a tile the player chose
because it was a swipe.

**The conversion is `MapDocument.bindingFromPalette()` and it is the only place a
palette's control becomes a binding.** Add a field to one side and it goes there.
The same place holds the rule the type picker had alone: a swipe with no direction at
all gets one, so it cannot be a tap by accident.

### One field, three kinds: the throw, the travel and the rate

`dx` and `dy` are the engine's "what this control does" fields, and three kinds read them
as three different things: the stick's throw (`mJoyHeld[stick][code] = {dx, dy}`), the
swipe's travel (the end point is the start point plus the direction), and the recoil's
rate (`mRecoilHeld[pointerId] = dx`, a fraction of the screen a second).

**So a control that changes its kind must not carry the old kind's numbers into the new
one.** `MapDocument.Binding.type`'s setter does that for the recoil: a control that
becomes one gets the default rate, and a control that stops being one does not leave its
rate behind as a direction. Without the rule a swipe that became a recoil pulled the view
at the swipe's own travel, and a recoil that became a swipe got a 0.05-long travel that
the player never asked for.

**The rule lives in the document**, not in the editor: the editor had a copy of it of its
own — the third rule that could disagree with the other two — and the file's reader needs
it as well, because a file's recoil with no rate of its own has to get the default or it
pulls at nothing.

**The stick's throw is the third kind, and the rule covers it.** The stick's `dx`
and `dy` are a **direction** -- the engine sums the directions of the keys that are down and
normalises the sum -- and a swipe's are a **travel**. So a stick's key turned into a swipe
carried the throw into the travel, and the engine's end point is the start point plus the
direction: the key that was the stick's "up" became a swipe that travelled **a whole
screen**. The setter's rule now covers the stick as well: a control that stops being one
does not carry its throw into the kind it is now.

**The swipe's direction is one rule, and it is the binding's own.** It was written down
three times -- the palette's own tiles, the editor's type picker and the file's reader --
and the type's setter now gives a swipe its direction when a control changes its kind, so
the three places that still need it call one method (`ensureSwipeDirection()`).

### The precise aim has no numbers of its own

Panda's precise aim halves the look while its key is held, and that is the whole of it: the
number is Panda's half, and the player does not set it.

So the precise aim reads neither `dx` nor `dy` -- the fields the stick, the swipe and the
recoil read as three different things. The per-kind rule has to say so: a control that becomes
a precise aim drops the numbers it had (a swipe's travel is not a precise aim's anything),
and so does the file's reader -- a file that carries a `dx` for a precise aim carries a number
the control does not read.

**The engine's half is where the half lives.** `PRECISION_SCALE` is 0.5f in
`GameKeyMapper.cpp`, and it is applied to the mouse's delta in `onMouseMoveLocked`: so it
halves the look *and* the aim pointer, and it leaves the recoil alone -- the recoil's pull is
not a mouse movement. A number in two places is a number that can drift, and the engine's is
the one that runs.

### "Match the mouse" is the service's rule

There were two copies of it: the editor's own and the service's, and the editor's was the
wrong one — it wrote the raw physical number, which is not the number the slider next to
it shows, and it left the system's multiplier alone, so the engine ran a product the
player could not see. One rule, one place: the editor calls
`MapperService.matchMouse()`, which snaps to the grid and writes the multiplier of 1.0.

### A "changed" flag must not be read back out of the thing it changed

This one cost a round. The mouse's panel wrote a number into the layout and then asked the layout
"did this change?" — and the layout said no, because the write had already happened. The slider
moved its number on the screen, the file never moved, and the engine kept the old value: the
player's setting was a lie with a label on it.

**The flag has to live between the change and the commit.** The editor's sheet has always done it
that way (`EditorDialogs.kt`, `mSensDirty`); the new panel did not, and it shipped broken. When
you add a control that writes on every step and commits on the release, copy that shape.

### The system sensitivity is a multiplier, so its slider is a multiplier's grid

The system's number is **one multiplier over both axes**: 1 leaves the look as it is and
0.5 halves it. Its slider used to be **Panda's grid** -- the pointer speed, -10 to +5 in
steps of 0.15 -- and a multiplier's neutral, 1.0, was **not on that grid**: the nearest
points were 0.95 and 1.10. So the panel said **0.95** while the engine ran **1.00**, and
the middle of the slider was **-2.5**: an inverted look at two and a half times the
speed. It is a multiplier's grid now (-1 .. +3 in steps of 0.05, 1.0 the middle), and
**the value in the file is always the multiplier**, so an old layout keeps its meaning
and nothing has to be migrated.

Two rules follow from it, and both are the same rule:

* **the grid must hold every number the app can store** -- the defaults (1.0) and every
  value the slider can produce. The number on the screen and the number in the engine
  have to be the same number, and the only way to keep them the same is for the grid to
  contain them.
* **"Match the mouse" writes the system's multiplier too**, so it has to write **1.0
  exactly**. The physical match is a promise about distance -- the touch travels the same
  physical distance as the mouse -- and a 5 % trim breaks it silently.

### A legacy layout's system number is a pointer speed, not a multiplier

The grid above is the app's own. The **file** can be older than it: a layout written
before the grid change carries **Panda's pointer-speed offset** in that field -- the
system's pointer speed, -10 to +5 -- and Panda converts it with its own curve
(`2^(offset/4)`) before it sends it. Read as a multiplier, a negative offset is an
**inverted look**, and that is what the port's own layouts carried: Call of Duty said
`-8.8` and Modern Strike said `-0.15`.

So the app **migrates** it: a layout file without `"format": 2` is a legacy layout, and
its third number is converted with Panda's curve (`aopc_panda_system_multiplier` in the
app's own C library, checked on the host by `tools/test-keymapper-native.sh`). A file
**with** the marker carries a multiplier, and a multiplier the player made negative on
purpose stays negative. Do not drop the marker: without it the app cannot tell a legacy
offset from a deliberate inversion.

The **Invert movement** switch in the overlay's mouse panel is the other half: it is the
player's own switch, it is **off by default**, and it is applied where the layout is
written for the engine -- the engine is given the other way round and the file is not
touched. It needs no new field in the wire format, because the engine already honours a
negative sensitivity.

### A radius is a fraction of the screen, so the document has to be told what the screen is

The engine takes a radius as a **fraction** of the screen's short side, and the app has
to work that fraction out against the **display's** own size. The editor used to read
the layout into a document of its own and push it **without ever telling the document
what the screen is**, so every radius it pushed was the document's guess -- a hardcoded
1080-wide screen -- while the service used the display's short side. The two maps
disagreed by **11 %** on the stick's throw, and which one the engine held depended on
who pushed last.

The rule that keeps them from drifting again: **one reader for the display**
(`MapperService.screenOf()`) and **one place that applies it**
(`MapDocument.applyScreen()`). The service and the editor both go through them, and
the document's geometry stays with the document.

### The display's size is measured once, when the service starts -- so it has to be measured again

The engine reads the display's size **live**, on every injection
(`InputDispatcher.cpp` reads `displayInfo.logicalWidth/logicalHeight` and calls
`GameKeyMapper::setScreenSize()`), but the **app** measured it once, in
`readDisplaySize()`, called from `onCreate`. After a change of the display's size the
two halves disagreed: the engine touched where the fraction said and the editor drew its
keys against the **old** screen. The Fire key at 0.874 of the width was drawn **1679 px**
from the left on a 1600 px screen -- off the screen, 280 px from where the engine touched.

The rule: **a measurement that the engine takes live must be taken live here too.** The
service answers `onConfigurationChanged()` and calls `onDisplayChanged()`, which
re-measures, pushes the document (a radius is a fraction of the **short** side, so it
changed too), resizes the editor's window (it is the display's own size and not a
match-parent), puts the control windows up again, clamps the HUD and lays the board out
again. The log line is the measurement: `the display's size changed: 1920x1200 ->
1600x1000`.

**A fixed number is only fixed if the thing that uses it is fixed too.** The catalogue's
grid is three rows of 118 dp, but the *row* was as tall as its tallest tile -- 114 dp --
so the fourth row of the catalogue showed over the card's bottom edge. The tile is now
fixed to the row's height (`heightIn(min = CATALOG_ROW_DP.dp)`), and the number the
grid's height is computed from is the number the row is.

### Shrinking an icon does not shrink a bar

Material's `IconButton` holds its touch target at **48dp** whatever the icon is drawn at. The bar's
icons went from 32dp to 21dp and the bar did not move by a pixel: the width was five 48dp
targets. The button had to stop being an `IconButton` — a 40dp `Box` with the role and the action
on it — before the bar got narrower. The same holds for the bar's switch: Material's is
52 × 32dp, and a switch that size in a row of 21dp icons is a piano in a toolbar, so the app
draws its own at 34 × 18dp.

### Check the Compose closure before you use a Compose API

`tools/compose-closure.py` says which Compose modules the app links. `animateDpAsState` is in
`animation-core` and is there; **`animateColorAsState` is in the `animation` module, which is not**,
and using it does not compile. When a Compose API is missing, it is usually the closure and not
the import.

### The theme is the device's: Material You, and the device's day and night

The colours are **the device's**: the theme asks the platform for its **dynamic** palette
(`dynamicDarkColorScheme` / `dynamicLightColorScheme`, API 31 and up) and the light or dark
half follows the **device's night mode** (`isSystemInDarkTheme()`). The port has a wallpaper
palette: `cmd overlay list` shows `android:dynamic_0` enabled, and Android 17's Theme Service
writes the palette into the runtime overlay `/data/resource-cache/android-dynamic_0-*.frro`
-- under the **role** names (`system_primary_light` `#4B5E8B`, `system_primary_dark`
`#B8C6EE` for the blue seed), which are exactly the resources Compose reads on API 34 and up.
An earlier comment in `ui/Theme.kt` said the port had no wallpaper-derived palette to adopt.
That was wrong.

**A colour of the app's own is a bug.** Every colour in the app is a role: `primary`,
`primaryContainer`, `surfaceVariant`, `onSurfaceVariant`. The green keyboard glyph on a tile
and the green play arrow on the launch button were the app's own (2026-12-15) and are the
accent now. Two colours are the app's own on purpose: the **launcher icon's** green (an icon is
an identity, not a role) and the **amber "Add Keymapping" button** (the owner asked for a
button that cannot be mistaken for the launch button). A status dot is green, amber or red: a
state is not an accent.

Below API 31 the theme falls back to the platform's own role colours, which
`res/values/colors.xml` (the day half) and `res/values-night/colors.xml` (the night half)
alias. Those aliases are the **day/night** pair now, so a window that is not Compose -- the
window chrome and the icons -- follows the device too.

The type scale and the shapes are **Material's own**, and the motion scheme is
**`MotionScheme.expressive()`**: this app *is* Material's, and the shell's theme
(`aopc-ui`, compiled into SystemUI) carries its own bundle. The four-argument `MaterialTheme`
cannot carry a motion scheme at all -- it forwards the one it inherits, which at the root is
the standard scheme -- so the theme that says this app's design out loud would have said it
with the standard motion. The five-argument overload takes one.

### A file that draws Material's tokens and hosts a composition at the same time goes pale

The arrangement is the **pane and the content**: the pane is the **root** of the composition
and it provides the theme (`AopcTheme { ... }`), and the content in `ui/` draws the tokens.
A file that does both has to carry the theme itself, or Compose falls back to the light
baseline -- and `tools/precheck-lint.py` says so.

The **overlay's ink is not Material's**: the control rings and the crosshair are drawn over
a game's art, and they keep their own colours and their own alpha (`ControlView.kt` and
`ui/CrosshairCanvas.kt`). They are not MD3 roles, and the control rings are not Compose
at all -- they are a plain View's `onDraw`.

### ComposeView is final, and the canvas half extends AbstractComposeView

`androidx.compose.ui.platform.ComposeView` **cannot be extended** in this tree's Compose
(1.12.0-alpha01): the compiler says *"this type is final"*. The open one is
`AbstractComposeView`, and it is what the crosshair uses: `shouldCreateCompositionOnAttachedToWindow`
is true, and the drawing is in an override of `Content()`. The overlay's windows are added
to the window manager, so the composition is made when the window is attached and taken down
when it is detached.

**The control windows are not Compose at all (2026-12-15).** There are twenty-one of them
over a game, and each of them was an `AbstractComposeView`: its own composition, its own
recomposer, its own lifecycle owner, and a recomposition on every one of the engine's
pushes -- the engine pushes up to sixty times a second. `ControlView.kt` is now a plain
`View` that draws in `onDraw`, with the same ink and the same shapes, and the look's
offset is worked out **once** per push instead of once per control (it was two JNI calls
for each of the twenty-one). The crosshair stays Compose: there is one of it.

### A `Dialog` over a game takes no touches, and the panel is a window of its own

The mouse's panel used to be a platform `Dialog` raised from the Service, and on this
port it was **dead**: the invert switch, "Match the mouse" and the close button did
nothing, while the bar's buttons -- in a plain overlay window of the mapper's own --
worked in the same session and in the same place. A `Dialog`'s own window is modal and
focusable, and the game in front holds the input, so it shows and it does not answer.

The panel is a **plain overlay window** now (`OverlayWindows.PANEL_FLAGS`): not
focusable, so the game keeps the keyboard; not touch-modal, so a tap outside the panel
is a tap in the game; and the card around it is the app's own `Surface`, because the
`Dialog`'s window used to be the card's background. Do not put a `Dialog` back over a
game -- and check a panel's buttons on the device, because a panel that cannot be
touched looks exactly like a panel that works.

### The mouse's buttons reach the game only while the look is in force

The engine reads a mouse button in `onMotion` and gives it to the map only when the
look is in force:

```cpp
if (!mPovDown && !carriesLockLocked(*config, code)) {
    return false;
}
```

`mPovDown` comes from a POV key held down or from the **free look latched**, and the
free look is the **middle mouse button** (`MapDocument.effectiveLock()` puts it there
whatever the board says). So the mouse's buttons reach a game only while the look is
on -- and the port's own pointer, the laptop touchpad's mouse interface, has **no middle
button** (`B: KEY=30000` = BTN_LEFT | BTN_RIGHT). On the touchpad the look could never
be latched, so a click in a game did nothing at all.

The mouse panel's **Lock the mouse** switch is the way in that does not need the middle
button: it presses the same binding through the framework's own hook
(`setGameKeyMapperBindingPressed(pkg, code, pressed)`), and the engine does not care
where the press came from. The latch is a latch: one press turns the view on and the
next turns it off -- so the switch asks for a **change** (compared with the engine's
answer) and not for a toggle.

The switch shows the **engine's** state (`state.look`), not the player's last request:
the middle button flips the same latch, and a switch that showed the request would lie.

### The wire folds the system sensitivity into the two axes, and the log shows it

The record's **eleventh** number is the system sensitivity, and the app's own C
library **folds** it into the two axes (`sens_x * sens_system`) and keeps the sign
(`aopc_sensitivity_signed_clamp`). So the direction of a look is in the wire and not in
a field of its own -- and the mapper logs the wire it pushes, at the detail level:

```sh
adb shell setprop debug.aopc.mapper 1
adb logcat -d -s AopcMapper | grep 'push:'
```

That log is how the inversion was measured: the POV's number goes from `0.2` to
`-0.2` and the joystick's does not move.

### The app's own C library needs libm, and says nothing about it

`aopc_panda_system_multiplier` is Panda's curve, `2^(offset/4)`, and Android's math
functions live in **libm** and not in libc -- bionic's `libc.map.txt` carries no `floor`
and `libm.map.txt` does. The module says **nothing** about it, and that is right: Soong's
bionic toolchain links every device module against **libc, libm and libdl** by default
(`build/soong/cc/config/bionic.go`: `bionicDefaultSharedLibraries`), so libm is already in
the library's `DT_NEEDED`.

**"libs" is not the property that says this.** It is the **Java** library tag: a native
library has no entry in it, and Soong answers *"unrecognized property"* for it -- which is
what it did, and it stopped the whole build at the bootstrap. `ldflags: ["-lm"]` is not the
way around it either: Soong rejects a `-l` flag in `ldflags` (*"use shared_libs
instead"*, `build/soong/cc/check.go`).

**Neither of our own gates can catch a bad `Android.bp` property.** The app-only build
(`tools/build-keymapper-apk.sh`) and the host runner (`tools/host-tests/run-host-tests.sh`)
compile the same C with their own `-lm`, and `tools/precheck.sh`'s keymapper gate is
Kotlin -- so only **Soong** ever reads the blueprint. A property that Soong refuses is a
build that stops in eight seconds, before a single file is compiled, with the error pointing
at the staged copy under `android_17/vendor/aopc/keymapper/` and not at the source under
`aopc-keymapper/app/`.


### The harness does not glob, and the host runner reads the same list

`app/Android.bp`'s `GamesManagerTest` module lists its sources **one by one**. A new model file
that is not on that list is invisible to the device harness *and* to the host suite (which reads
the same list out of `Android.bp` with `tools/host-tests/list-module-srcs.py`). The symptom is
`unresolved reference` in a test that names a class the app has.

The host runner also compiles the app's classes against its own **stand-ins** for the Android
classes they use (`tools/host-tests/run-host-tests.sh`). A stand-in needs the platform's **real**
constant values — `ApplicationInfo.FLAG_SYSTEM` is `1<<0` and `FLAG_UPDATED_SYSTEM_APP` is `1<<7`
— because the rule under test reads the same bits the framework sets.

**A test class is registered by name in TWO places**, and both have to be updated or the
test runs nowhere: `app/tests/MapperTestActivity.kt` (the device harness) and
`tools/host-tests/com/aopc/keymapper/HostTestRunner.java` (the host). Two classes were
in the host's list and not in the device's, so the device run reported "OK" without them,
and one (`EnginePanRectDeviceTest`) was in neither -- the one test that walks the engine
end to end. The live engine tests report as **skipped** in the harness, which is the
truth: it is a data app and the engine's calls are behind a signature permission
(`tools/build-keymapper-tests.sh --engine` runs them for real).

### An analog stick names two axes, and both of them have to be axes

An **axis** is not a key: the engine packs it into a number of its own, below
`KEY_AXIS_BASE`. The first axis is the binding's own key and the second is its own field,
and the engine drops the binding when the first one is not an axis.

The second one was only checked for **being there**. A gamepad's **button** is a key and not
an axis, and the engine packs it into an axis number all the same -- an axis no pad
reports -- so the stick's vertical axis was dead while the board drew the stick as one
disc, which says nothing about why. The picker offered the pad's buttons as well as its
axes, because the picker's filter was the whole "gamepad" category.

So: both axes have to be axes (`MapDocument.isUsable()`, and the catalogue's validator),
and the axis picker offers the **twenty-four axes** and nothing else -- a fixed list of
twenty-four is not a list anybody has to search.

### The app's numbers come out of the library, and the validator holds them there

The ranges the app and the library share are **read out of the library** (`NativeModel`),
so there is one copy of each. `tools/check-keymaps.py` checks that they stay read out of
it: a name that goes back to a literal is a drift that nothing else would catch, and it is
caught only when the two disagree.

The pan slider's **length** was the one that had drifted back: `SheetModel.PAN_STEPS = 18`
was a hand-written copy of the C's `AOPC_PAN_STEPS`. The library owns it now
(`aopc_pan_steps()`), and the validator holds it there.

**And the C's own two range guards.** `aopc_sensitivity_position()` and
`aopc_pan_w_position()` cast a double to an int without the check their twin
(`aopc_system_position()`) had: a double outside the int range cast to an int is
undefined behaviour, and what it produced on this compiler was the smallest int there is
-- so a value of 1e300 came back as the **bottom** of the slider instead of the top.

### The drirc option the app writes is the one the port's Mesa reads

> **The card that wrote it is gone (2026-12-10), and so is the model that read it
> (2026-12-15).** The game page carries one switch now — the one that turns the port's
> identity on for a game — and the per-game GPU settings are not edited from the app.
> `Dric.kt`, `DricXml.kt` and their two tests are **gone**: nothing in the app read
> them, and the agreement between the port's drirc and the port's Mesa is owned at the
> port level (`tools/check-dric-extensions.py` and the host probe in
> `tools/host-tests/`), which is where it belongs. The file stays the person's own, and
> the daemon still projects it. What is gone is the card and the model, and with them the
> two traps below as things that can bite again.

The extension list is **two** options in Mesa, and they are not the same thing.

| option | what it does |
|---|---|
| `mesa_extension_override` | **appends** the names the driver does not know, so the list the game reads is *Mesa's own list first* and the vendor names after it |
| `force_gl_extensions` | **replaces** the list: the game is told about exactly the names the drirc names, in the drirc's order, and the indexed list (`glGetStringi`) walks the same names |

`force_gl_extensions` is the port's own (Mesa patch 0020) and **the image's drirc
has carried it since 2026-11-28**. The app was still writing `mesa_extension_override`,
and the two had drifted apart silently, because **the host suite's drirc tests were
being skipped**: the Mesa probe did not build (`os_misc.c` needs `HAVE_SC_PHYS_PAGES`
and `xmlconfig.c` needs `log.c`), the runner skipped the twelve tests, and the suite
still said `OK`. When the probe was fixed, two of those tests failed and named the
drift.

The symptoms on the device: the Graphics card showed an **empty** extension field
for every game the image pins (it read the option the file does not carry), and a
save wrote the appending option — the "Mesa's names first" tell the patch was
written to kill.

**The length limit is Mesa's, and it moved.** Mesa copies a string option's value
with `strndup(value, STRING_CONF_MAXLEN)`, and the port's Mesa raised that from
**1024 to 4096** (the same patch: the Adreno's 98 names are **2688 bytes**, and the
old limit would have cut the list in half). The app's own cap was still 1024, so its
validator **refused the port's own file** — the card could not be saved at all.

**The probe must build, or the host runner does not start.** A skipped check says
nothing, and a green run that never made the check says something false. The runner
now fails instead of skipping (the device harness still skips: the probe is a host
build and cannot run on the device), and the probe declares the port's own options,
because a parser that does not know an option **drops it** — a probe that did not
know `force_gl_extensions` could not see what the port's Mesa reads.

### The framework's calls are behind the platform signature

`setGameKeyMap()` and the rest sit behind `FILTER_EVENTS`, which is a signature permission. The
app is signed with the **platform key** and it is installed as a priv-app. A copy signed with a
developer's own key is refused those calls, and it says so on screen rather than pretending to
work: **a release build is the launcher and the presets; the mapper is the system build.**

### The app cannot erase a game's data, and asking for it is a lie

`CLEAR_APP_USER_DATA` is `signature|installer`. The app is signed with the **platform key**, so
the signature half is satisfied — but the **installer** half belongs to the store that installed
the app, and an app that came from a store is not its own installer. The device says so:
`dumpsys package com.aopc.keymapper` lists the permission under *requested* and **not** under
*held* (the other signature permissions are held: FILTER_EVENTS, REAL_GET_TASKS).

So the erase is the **daemon's**: the app asks the port's own control daemon — root — to run
`pm clear`, and the app asks for no permission it does not hold. The daemon's verb is `CLEAR`,
and it answers only when the erase is done, because a game that starts while the erase is still
running starts on half-erased files. The client's deadline is **ten minutes**: erasing a game's
data is deleting what it downloaded.

The switch is **off by default** and remembered per game (`<pkg>/cleanData`): erasing a game's
data throws away its downloads, and that is the player's call, not the app's.

**Measured on the port**, against the port's own probe app (`aopc.osarch.probe`, whose data is
measurement output and worth nothing): the daemon logged `cleared the data of aopc.osarch.probe`,
the probe came up on a fresh directory (16 KB where there had been 700 KB), and the mapper armed
for it. The game itself was **not** erased — about 12 GB of downloads is the owner's decision, not
the app's.

### The two sides of the bridge do not agree on the bindings

`MapDocument.toSpec()` drops the bindings the engine cannot use and **adds** the lock, and the
engine drops more of its own — so the two lists differ in length and in order. Anything that has
to be matched across the bridge needs an **explicit id in the record**. A key code is not a
control's identity: a stick is four codes, one code may own several bindings.

### A stick is one control, and it has one centre and one throw

The engine now takes the stick's centre and its radius from its **first** binding (patch
`0031-aopc-the-stick-is-one-stick-and-its-touch-lands-inside-it.patch`), lands the touch at
**four fifths** of the throw — inside the disc the player can see, not on its rim — and keeps it
**8px inside the screen**. The app's `alignSticks()` therefore aligns the four keys' **size** as
well as their place, so the engine's one-radius rule has matching data. The touch's distance is
computed in **fractions** and the pointer carries fractions: a measured pixel comes back a few
units in the last place off, and the tests say so with `EXPECT_NEAR(…, 1/1024 px)`.

### The port's app data dir holds almost nothing

`installd` creates `cache/` and `code_cache/` and nothing else — no `files/`, no `lib/`, no
`no_backup/`. Those appear when the app first runs. Anything that seeds a path inside an app's
data dir has to **create it itself**; waiting for the app to create it is a wait that never ends.

### Nothing makes a domain transition

Every app on this port runs in `u:r:zygote:s0` — SystemUI, Settings, launcher3 and this app
alike — and the avc log is full of permissive denials against it. **Do not read a working app as
proof that its domain was applied**, and do not design around a domain the port does not have.

### The port's game crashes on its own

Modern Strike **crashes about 35 seconds into its startup** on this port:
`SIGSEGV / SEGV_ACCERR` in `AppLovinSdk:sha`, right after the SDK's own thread was refused a
netlink route socket by SELinux. It is the game's advertising SDK under Houdini and it is **not**
the mapper's. It also took the game with it while the mouse's panel was open, which made the
panel look broken the first time — the mapper closes with the game, so the panel went with it.
When a thing "disappears" over the game, check the game's own log before blaming the app.

### The port's address moves, and the port is the user's own PC

`tools/port-device.sh` holds the candidate list and resolves the address that answers;
`ADB_SERIAL` overrides it. Never hard-code it.

**Leave the port awake, unlocked and on the desktop.** It is the user's own machine, and a
session that ends on a black rectangle is a session that ends with the user coming back to one.
Do not use `input keyevent KEYCODE_SLEEP`: the port consumes it as
`KEY_GESTURE_TYPE_TOGGLE_POWER` rather than sleeping.

### The F12 hotkey answers over a game the mapper is serving, and only a real key reaches it

Two things about the hotkey, both measured on the port on the 2026-12-24:

**It is not a "start the mapper".** The engine catches F12 in
`GameKeyMapper::onKey`, and only over the game it is armed for and that has the focus
(`activeConfigLocked()` is null otherwise). The app that answers the request is the
mapper's own service, and the service exists only for a game the player launched through
the manager. So a mapped game the player started by hand gets nothing: no overlay, no log,
nothing at all. F12 is the mapper's "bring me back" for an overlay that was put away, and
not a way to start one.

**`adb shell input keyevent` cannot test it.** The engine's key path is
`InputDispatcher::notifyKey`, which only a **device** event goes through; an injected
event enters the dispatcher and never gets there. Write the key into the keyboard's own
node instead:

```sh
adb shell "su 0 sh -c 'sendevent /dev/input/event8 1 88 1; sendevent /dev/input/event8 0 0 0; \
    sendevent /dev/input/event8 1 88 0; sendevent /dev/input/event8 0 0 0'"
```

88 is the kernel's `KEY_F12`; the engine's own code is `AKEYCODE_F12` (131). The node is
whichever keyboard `getevent -pl` names -- on this port `/dev/input/event8` is the RealTek
MCHOSE M7 Ultra and `/dev/input/event4` is the laptop's own keyboard. A key that the
layout binds is the control: sending `KEY_F` (33) over a layout with an `F` binding moves
the engine's `injected` counter, and that is how to tell a key that arrived from one that
did not.

### XML comments never carry a `--`

A double hyphen is illegal inside an XML comment and `tools/precheck.sh` fails the build on it with
"not well-formed" — the whole file is rejected, not the comment. Write "power and restart", or a
colon, or a single hyphen.

---

## What the app must never do

- **Never silently add a control.** A layout with no look says so and *offers* the POV that makes
  one; it does not add one behind the player's back.
- **Never change the player's layout without a backup.** The layouts are the player's work.
- **Never let the mapper outlive the game.** The service closes with the game it is serving.
- **Never take the focus.** The mapper's windows are `FLAG_NOT_FOCUSABLE` so the game keeps the
  **keyboard**: the key events go to the focused window. The mouse is not at stake -- its button
  events go to the window under the pointer, and the play-mode windows are `FLAG_NOT_TOUCHABLE`,
  which is what lets the mouse through them to the game. The one exception is the **editor's
  window while the player is searching**: a field needs the keyboard, and the editor's window
  gives the focus back the moment the search ends.
