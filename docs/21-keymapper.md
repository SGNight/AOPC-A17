# The Game Manager: a key mapper for games on a PC

The Game Manager turns a keyboard key or a mouse button into a touch on the running
game. It is the app in `aopc-keymapper/`; the engine that does the work is not in the
app at all — it is C++ inside the input stack of the framework itself.

This page describes how the pieces fit together, how to build and test them, and the
traps that this feature has already walked into.

## The shape of it

```
  Game Manager (app)                 system_server
  ------------------                   -------------------------------
  profile editor                      InputManagerService   <- Java shim, 5 methods
  key picker                          InputManager (AIDL)   <- the control surface
  floating bar + switch                          |
  on-screen key buttons                          | JNI
  ----------------------------------------------v
                                    GameKeyMapper (C++)    <- the engine
                                    in libinputflinger
```

The engine lives in `frameworks/native/services/inputflinger/dispatcher/`. A key press
is consumed there, before it is queued, and the touch it becomes is injected by the
dispatcher itself. **No key or mouse event passes through Java.** Java only pushes a
layout, arms the mapper, switches it off, and receives the state the engine pushes.

That is the whole design in one sentence, and it is the reason the engine is native:
the old engine sat in `system_server` behind the system input filter, and every press
walked `InputDispatcher → JNI → a Java handler thread → JNI → InputDispatcher`. The
mouse was worse: relative motion has to be consumed while the event still carries its
deltas, and a Java round trip loses the ordering between the motion and the buttons
that go with it.

## How the app is built

The app is **Kotlin throughout**, and the module carries **its own native library**:

| what | where | why |
|---|---|---|
| the screens (the library, the game page, the editor's chrome) | Kotlin, Compose + Material 3 | the screens are components: a top bar, cards, chips, sliders |
| the model, the wire format, the arithmetic | the app's own `libaopc_keymapper.so`, called through JNI | a change to the numbers must not cost an Android build and a reboot |
| the strip over the game | framework views, drawn by the `Service` | it is drawn on every frame the game runs, and it must not depend on anything |

The Compose libraries are **the tree's own prebuilts** -- the same `androidx.compose.*` modules
the port's desktop shell is built from -- so nothing is fetched and nothing is pinned. The
colour scheme is built over the platform's own MD3 role colours (`res/values/colors.xml`), so a
card on a screen and a card in the strip are the same colour.

**The strip over the running game stays plain framework views.** It is drawn by a `Service` on
every frame the game runs, and no `androidx` class is touched while the game is in front.

The module was **Java until 2026-11-15**, and it is Kotlin now: the app, the overlay's views
and the test harness alike. The `android.bp` module's Java glob is gone, so a `.java` file
cannot slip in beside the Kotlin and the two cannot drift apart on a name. What the
conversion bought was not speed — it was that the **model's `internal` members are visible
to the whole module**: Kotlin mangles an `internal` member's name, so a single Java caller
left in the tree could not see them, and the model would have had to be made `public` to
live with it.

### The app's own native library

`aopc-keymapper/app/src/main/cpp/` holds the model: the wire format the engine reads, the
sensitivity model, the radius a control is drawn at and the pan area the look is clamped to.
It is **C**, not C++, on purpose: an app's library cannot use the C++ runtime on this tree
(the NDK sysroot Soong generates carries a stub of it, and an app's linker namespace cannot
see the platform's own `libc++.so`), so a library that needs nothing but `libc` is the one
that loads.

The core has no Android and no JNI in it, so it is checked **on the host**:

```sh
./tools/test-keymapper-native.sh    # compiles the model and runs its own test
```

The model crosses the JNI boundary as **text** -- one record per line, the fields in the
order the model has -- so a record can be read in a logcat line and cannot be a layout of
bytes that two languages disagree about. `NativeModel` is the Kotlin face of it.


## The look: Material 3 on both halves

**The colours are the device's.** The pass of 2026-12-10 put the app on **Material You**:
the theme asks the platform for its dynamic palette (`dynamicDarkColorScheme` /
`dynamicLightColorScheme`, API 31 and up) and the light or dark half follows the **device's
night mode**. The port has a wallpaper palette -- `cmd overlay list` shows
`android:dynamic_0` enabled, and Android 17's Theme Service writes it into the runtime
overlay `/data/resource-cache/android-dynamic_0-*.frro` under the **role** names
(`system_primary_light` `#4B5E8B`, `system_primary_dark` `#B8C6EE` for the blue seed),
which are the resources Compose reads -- and an earlier comment in `ui/Theme.kt` claimed the
port had none. Measured on the port: the library is the dark scheme in night mode, the light
scheme in day mode, and the accent changes with the palette in both. Measured again on
2026-12-15: the preset was switched Blue -> Purple -> Blue through the platform's own setting
with the app in the foreground, and the app repainted itself with no restart -- the palette
follows the accent live, not only at the next launch.

**Every colour in the app is a role.** The green keyboard glyph on a game tile and the green
play arrow on the launch button were the app's own colour; both are the accent now
(2026-12-15). Two colours are the app's own on purpose: the **launcher icon's** green, because
an icon is an identity and not a role, and the **amber "Add Keymapping" button**, because the
owner asked for a button that cannot be mistaken for the launch button. The status dots stay
green, amber and red: a state is not an accent.

**The app is Compose now, all of it.** The pass of 2026-11-16 put the screens on Material 3
and left the framework half as plain views; the pass of 2026-12-10 finished the job: the
**key picker**, the **dialogs** (the direction, the modifier and the type pickers, the
mouse's density, the about box) and the overlay's **control rings and crosshair** are
Compose now. What is left as a view is the **editor's board** -- and it stays for a
reason of its own (below).

**The mouse's panel is a window of its own, and not a `Dialog`.** A `Dialog` raised
from the Service over a game took **no touches at all** on this port -- measured on
2026-12-10: the invert switch, "Match the mouse" and the close button were all dead --
while the bar's buttons, in a plain overlay window of the mapper's own, worked in the same
session and in the same place. The panel is a plain window now
(`OverlayWindows.PANEL_FLAGS`), and the card around it is the app's own `Surface`: the
`Dialog`'s window used to be the card's background.

The two halves were built differently -- Compose for the screens, plain views for the strip
over the game -- so it is worth writing down what the passes mean for each.

**One type scale, read by both.** `TypeScale.kt` holds the four sizes the framework half uses
-- `TITLE_LARGE_SP` 22, `BODY_MEDIUM_SP` 14, `BODY_SMALL_SP` 12 and `LABEL_LARGE_SP` 14 — and
the board's key label is `TypeScale.TITLE_LARGE_SP`, the HUD's readouts are `BODY_MEDIUM_SP`,
and `ui/Theme.kt` **pins the four matching roles** (`titleLarge`, `bodyMedium`, `bodySmall`,
`labelLarge`) to the same file. The Compose half's own seven roles keep Material's defaults,
because no view in the overlay reads them. The pinning is what makes the two halves agree by
construction: Material's defaults for those four roles *are* these numbers, so nothing on the
screen moved when they were pinned.

**48 dp is the minimum target, and the glyph is allowed to be smaller.** The overlay
bar's five icon buttons, the editor's two round toggles and the board's gear and
resize handle all reach 48 dp. The gear is drawn at 30 dp and the handle at 26 dp,
because a big handle would cover the key's own name: the *target* is what a fingertip
aims at, and the glyph is what the eye reads.

**The lists are lazy.** The library is a `LazyVerticalGrid` of six columns, the game
page's controls are a `LazyColumn`, and the editor's catalogue is a `LazyVerticalGrid`
of **five** columns with the "view more keys" button as its **last item**. The cards are
**capped**: the catalogue card is **800 dp** and the misc card 360 dp,
and each is as wide as the window allows and no wider.

> **The order of the modifiers is the cap.** `Modifier.fillMaxWidth().widthIn(max = ...)`
> does not cap anything: `fillMaxWidth` pushes the card's minimum out to the window's
> width, and `widthIn` coerces its own maximum into the range it is handed, so the cap
> comes back as the window's width. **Cap first, fill second**:
> `Modifier.widthIn(max = 800.dp).fillMaxWidth()`. The catalogue measured 1888 px on a
> 1920 px screen until the order was fixed; it is 800 px now.

**The sliders show the value they hold.** A slider keeps the value the finger last
reached and takes the engine's number only when the finger is off it, so a drag commits
what the thumb shows, and a value that arrives from outside — "Match the mouse" --
reaches the thumb instead of being fought by the drag in progress.

**The state that survives.** The library's overflow menu is `rememberSaveable`. The
dric's fields are gone with the card that owned them, so the page has nothing of its
own to carry across a rotation any more.

> **`isChangingConfigurations` is the wrong test in `onCreate`.** The framework sets the
> flag on the activity that is *going away*; the activity that comes up is a different
> object with the flag down. Asking it in the new activity answers false for every
> rotation — the drirc's text was lost on every rotation until the restore asked the
> bundle whether the fields were in it.

**What is deliberately not described.** The game's artwork and the control icons in the
list carry **no content description**: the visible name already says what they are, and a
description that repeats it is noise for a screen reader. The *kind* icon — the
keyboard/gamepad mark — keeps its, because it says something the name does not.

## The control surface

Eight methods on `IInputManager`, all behind the `FILTER_EVENTS` signature permission.
The app is platform-signed, so it needs neither `INJECT_EVENTS` nor root.

| Method | What it does |
|---|---|
| `setGameKeyMap(String pkg, String spec)` | installs the layout for a package; returns false if the layout was rejected |
| `setGameKeyMapperActivePackage(String pkg)` | arms the mapper for a package, or disarms it with `""` |
| `setGameKeyMapperBindingPressed(String pkg, int code, boolean pressed)` | fires an on-screen button by its numeric code |
| `setGameKeyMapperEnabled(boolean)` | turns the mapping off without uninstalling the layout |
| `getGameKeyMapperStats()` | **retired in use** — the counters now arrive in the pushed blob; the method stays in the interface so the transaction codes do not move |
| `registerGameKeyMapperObserver(IGameKeyMapperObserver)` | subscribes to the pushed state |
| `unregisterGameKeyMapperObserver(IGameKeyMapperObserver)` | unsubscribes |
| `setGameKeyMapperTaskId(int taskId)` | tells the engine which task is the game, so it can ask SurfaceFlinger for that task's frame rate |

**AIDL transaction codes are positional.** New methods go at the **end** of the
interface. `setGameKeyMapperEnabled` was appended last for exactly this reason:
moving it would renumber the methods and break every caller built against the old
interface. The three newer methods — the observer's registration and removal, and the
game's task id — were **appended at the end** for the same reason, so the codes of the
older ones did not move and a caller built against the old interface still works.

## The catalogue: the presets and the games they are for

The presets are one JSON document, `res/raw/keymaps.json`, and the same file is the **hosted
catalogue**: `res/values/config.xml` points a fetch URL at this repository's copy of it, so a
port can pick up new games without a new image. The app ships a copy and fetches a second one;
a layout the player made, under `files/maps/<package>/`, wins over both.

**The hosted copy is only hosted once the file is on the branch the URL names.** The URL that
ships points at `main`, and `main` carries no `aopc-keymapper/` tree, so a fetch answers
**404**: the app says `Preset update failed: HTTP 404` and keeps the copy it had, which is the
right behaviour for a bad download. Putting this tree on the branch the URL names makes the
fetch work; until then a catalogue reaches a port by **Import** (the overflow menu), which is
the path that is verified on the device.

```
{ "version": 1,
  "layouts": {
    "<package>": {
      "desktop": { "bindings": [ … ] },   # the layout: the controls, where they sit, which key fires them
      "gamepad": { "bindings": [ … ] },
      "palette":  [ … ]                   # the game's own controls: the catalogue's tiles
    },
    "default": { "desktop": { "bindings": [ … ] } }
  } }
```

A **palette** is the game's own list of controls, with the keys they use and where they sit;
the editor's catalogue shows them, so a tile the player adds lands on the game's button and
not on a generic one. A **layout** is what is on the board. The `default` entry stands in for
every game that has no entry of its own.

**Every control carries the size it is drawn at**, in dp: the movement disc 96, the fire 72,
the look 64, the zoom 56 and the skills 40. A key with no `size` follows the layout's slider.
The four keys of a stick carry the **same** size — they are one control — and the validator
refuses a stick whose keys disagree, about the size or about the throw. A layout may not
carry a **lock**: the lock is the Look's own property and the app injects it, so a lock in
the file would be drawn on the board as a stray key.

**The catalogue may carry hundreds of games; the app only shows the games this device has.**
The library lists the installed, launchable apps and the app looks each of them up in the
catalogue, so an entry for a game that is not installed is **dormant**: `Catalog` reads the
device's package list when it loads, and a game's own entry is only served when the package
is there. The entry comes alive the moment the game is installed.

**The library is a grid of tiles, and it has no search box.** The games used to be a column of
full-width rows, which on a 1920-pixel screen puts the game's name at the left and its state
chip 1800 pixels away — not a list anybody reads. It is a `FlowRow` of fixed-width 220 dp
tiles now (icon, name, package, and the state chip under the name), and the tiles are the same
size whatever the window is, so the grid does not turn into three enormous tiles on a wide
screen and one narrow one on a small one. The **search field is gone outright** — not hidden —
together with the `query`/`onQuery` plumbing in `MainActivity` and the `games_search` string:
on a desktop with a handful of games in view at once, a search box is a phone's answer to a
question this screen does not have. The status strip (mapper, daemon, catalogue) no longer
spans the window either.

**A fetched or imported copy is validated whole before it replaces the one that is there.**
`Catalog.validate` walks every layout slot and every palette in the copy and refuses the first
broken entry, naming it: `layouts.<package>.palette: <name>: <key> is not a key the engine
knows`. The good copy is kept when the download or the import fails, and **Reset** (the
overflow menu) drops the fetched copy so the shipped presets take over again.

### The games in it

The nine games below are the ones **Panda Mouse Pro** names — the list is hard-coded in its
dex, in `iLI.lL.<clinit>`, and it is a list of packages rather than of key maps. **None of
them is installed on this port**, so their layouts are **authored from each game's standard
HUD and not measured on a device**: they are a starting point, and the editor is where they
are adjusted. (CZ Game Master ships one real per-game key map — Honor of Kings, with A/W/D/S
on the stick and J/K/L on the three skills — and fetches the rest from its cloud, so there was
nothing to copy beyond the shape.)

| game | package | the controls |
|---|---|---|
| PUBG Mobile | `com.tencent.tmgp.pubgm` | Move, Fire, Look, Zoom, Reload, Crouch, Prone, Jump, Sprint, Weapon |
| PUBG Mobile HD | `com.tencent.tmgp.pubgmhd` | the same, on the HD build's wider spacing |
| CrossFire Mobile | `com.tencent.tmgp.cf` | Move, Fire, Look, Zoom, Reload, Jump, Crouch, Sprint, Melee, Use, Weapon |
| Game for Peace | `com.tencent.tmgp.sgame` | Move, Fire, Look, Zoom, Reload, Skill 1-4, Jump, Crouch, Sprint, Melee |
| Free Fire | `com.dts.freefire` | Move, Fire, Look, Zoom, Reload, Crouch, Jump, Sprint, Use, Heal |
| Rainbow Six Mobile | `com.ubisoft.rainbowsixmobile.r6.fps.pvp.shooter` | Move, Fire, Look, Zoom, Reload, Crouch, Prone, Jump, Sprint, Gadget |
| Honor of Kings | `com.tencent.ig` | Move, Fire, Look, Zoom, Skill 1-4, Use, Recall |
| Survivor.io | `com.matr1x.fire` | Move, Skill 1-4 |
| Bid Wars 4 | `com.byaliens.bidwars4` | Fire, Look, Use |

**The keys are the port's own convention, not Panda Mouse's.** The stick is WASD, the left
mouse is the main action, the mouse's movement is the free look and the **middle mouse
button locks and unlocks it**; the right mouse button taps a dedicated **Zoom** control
(the scope in a shooter) and belongs to the player again outside the look. `R` reloads,
`Ctrl` crouches, `Shift` sprints, `Space` jumps, `F` melees, `E` uses and `1`–`4` are the
skills.
That is deliberately **not** Tencent's own layout (CZ Game Master binds J/K/L to Honor of
Kings' three skills), because a key the port does not use is a key the player has to learn
twice. Any control's physical key is re-assigned on that control's own sheet, in the editor,
in one tap — so a player who prefers J/K/L has it.

## The wire format

The layout is a flat, positional list of numbers, not JSON. The native engine has no
JSON parser and does not need one: a layout is pushed once, when the user saves it,
and read once. Everything after that is numbers in a hot loop.

```
AOPCKEYMAP6 <bindings> <timelines>
<code> <type> <x> <y> <r> <dx> <dy> <sensX> <ms> <stick> <sensY> <modifier>
       <scriptId> <paramId> <controlId> <panLeft> <panTop> <panRight> <panBottom>
<timelineId> <downSteps> <upSteps>
       <offsetMs> <action> <x> <y> <param>
```

`AOPCKEYMAP7` is the same record with **two fields more, at the end of the line**:

```
AOPCKEYMAP7 <bindings> <timelines>
<code> <type> … <panLeft> <panTop> <panRight> <panBottom> <axisYCode> <deadzone>
```

- `<code>` — the keycode, or a negative pseudo code for the mouse.
- `<type>` — `0` tap, `1` hold, `2` toggle, `3` rapid, `4` joystick, `5` aim, `6` swipe,
  `7` pov, `8` shoot, `9` free look, `10` zoom, `11` multiply, `12` order, `13` recoil,
  `14` precision, `15` analog stick. The order is fixed by `BindingType` in
  `GameKeyMapper.cpp` and mirrored by `MapDocument.TYPES` in the app. **Change one, change
  the other.**
- `<x> <y>` — the anchor, as a fraction of the display.
- `<r>` — the radius, as a fraction of the display; a joystick uses it as its throw.
- `<dx> <dy>` — the joystick direction, or the end point of a swipe.
- `<sensX> <sensY>` — the mouse sensitivity, per axis. See below.
- `<ms> <stick>` — the tap length in ms, the stick index.
- `<modifier>` — the keycode of the modifier that has to be held, or `0` for none.
- `<scriptId> <paramId>` — the script id and the parameter block a macro would use.
  There is no macro engine yet, so both are `0` — except for a **Multiply**, which
  borrows the pair: the script's slot carries the id of the timeline the binding plays,
  and the parameter block's carries the number of taps that timeline holds. They are
  parsed either way, because a malformed field has to be refused.
- `<controlId>` — the id of the control the binding belongs to. **Every control in a
  layout has a stable id**: the id is written into the layout file and sent to the
  engine, and the engine groups the bindings that share an id into one control. It is
  what lets the overlay and the engine agree on what a control *is* — a key code is
  not an identity, because one code may own several bindings.
- `<panLeft> <panTop> <panRight> <panBottom>` — the pan area, as four edges in fractions
  of the display. See "The look, the zoom and the lock".
- `<axisYCode> <deadzone>` — the **analog stick**'s own two fields, and the last two of an
  `AOPCKEYMAP7` record: the second axis, packed the way the first one is (`KEY_AXIS_BASE -
  2*axis`, the sign in the low bit), and the dead zone around the centre as a fraction of
  the axes' full travel.

The `<bindings>` count has to be the number of records that follow it. The native parser
reads exactly that many records and rejects the whole layout if the number does not match.

**The engine keeps reading the older versions, and the device's engine may be an older
one.** The tree's engine accepts `AOPCKEYMAP7`, `AOPCKEYMAP6`, `AOPCKEYMAP5`,
`AOPCKEYMAP4` and `AOPCKEYMAP3`, and the app writes `AOPCKEYMAP6` — or `AOPCKEYMAP7` for
the layout that holds an analog stick. A layout written for an older engine is still read by a
newer one — the older record simply has no pan rectangle, and the engine clamps the look to
the whole screen, which is what it used anyway.

**The version is the one the layout needs, not the one the app is.** A layout that holds an
analog stick is written as `AOPCKEYMAP7`, whose record carries the stick's own two fields,
and every other layout stays `AOPCKEYMAP6`. The app is built and installed on its own, so a
newer app on an older engine has to keep working, and a layout the engine refuses is a
mapping that has stopped working. The version is therefore chosen per layout, and the file
says which one it is.

**What the port's engine actually speaks was measured on the device (2026-11-17).** The
port's engine libraries are from **2026-11-13 20:07** — the image's own `build.prop` says
**2026-11-14** — and that engine carries `AOPCKEYMAP3` and `AOPCKEYMAP4` — **not**
`AOPCKEYMAP5` and **not** `AOPCKEYMAP6`:

```sh
adb shell "su 0 sh -c 'grep -ao \"AOPCKEYMAP[0-9]\" /system/lib/libinputflinger.so'"
```

(the 64-bit library pools the shared prefix, so it shows `AOPCKEYM` and the digits
beside it). The app writes `AOPCKEYMAP6`, so **every layout is refused**, the mapper is
never armed, and the HUD's frame rate has no source and reads `--`. The framework side is
current: `framework.jar`, `services.jar` and `libandroid_servers.so` on the device are
**byte for byte the ones the tree built**, and only `libinputflinger.so` differs.

The tree's own last build output is one version further on — it knows `AOPCKEYMAP5` (built
**2026-11-16 15:02**) — and still not `AOPCKEYMAP6`, so it was built before the timeline
landed. **The tree's engine source does know `AOPCKEYMAP6`** (`GameKeyMapper.h` documents
it and the engine's own tests carry it), and the source is dated **2026-11-17 01:20** — so
this is a stale build output, not a missing feature. **Closing this gap means building the
engine from the tree and pushing it** (`tools/hot-swap-keymapper.sh`, which pushes the
framework, the services jar and the engine together and reboots), or building a new image.
It is not an app-side fix: the app cannot write a version the engine does not have, and the
timelines are what `AOPCKEYMAP6` carries.

**And the gap was closed on the port on 2026-11-17.** The engine was rebuilt from the
tree (`tools/build-native-module.sh libinputflinger 4` — the full target's build graph does
not fit in this host's memory, and the OOM killer takes `soong_build` first) and pushed
with `tools/swap-inputflinger.sh`, which bind-mounts it over
`/system/lib64/libinputflinger.so`, restarts the framework and **proves the mapping by
inode**. Measured on the port: the engine's state line reads
`pkg=com.rovio.baba armed=true enabled=true`, the log holds **no** `unknown spec
version`, and the HUD's frame rate reads **60** where it read `--`. **The bind mount is
temporary: it ends at the next reboot**, so the port's engine is the new one only until
the next restart, and the shipping path is still the image build.

**`AOPCKEYMAP6` is `AOPCKEYMAP5` with a table behind it.** Version 1 had a single
`<sens>`; version 2 has `<sensX>` and `<sensY>`; version 3 adds the `<modifier>`;
version 4 adds the two reserved fields and the `<controlId>`; version 5 adds the four
pan edges, so a record has **nineteen** fields; version 6 adds the **timelines** — the
count of them, and the table itself, behind the bindings. The engine
rejects a version it does not know, so an app that speaks version 6 and an engine that
speaks version 5 refuse each other — which is what "the framework refused the map" means
when one half of the port is older than the other. The engine still **reads**
`AOPCKEYMAP5`, `AOPCKEYMAP4` and `AOPCKEYMAP3` as well, because the app is hot-swapped
on its own and an app that has not been updated has to keep working: a v3 record has no
control id, so it has no controls, and it is mapped as it always was.

**The same code may appear more than once.** The engine keeps every binding a code owns and
fires all of them, so one press can put a finger on two places. That is how the editor's
"more positions" works.

### The timeline

A **timeline** is a list of timed steps, and it is what a Multiply plays. The engine knows
nothing about taps, counts or intervals: it reads steps and plays them.

- `<timelineId>` — the id of the timeline. A binding names it in its `<scriptId>` slot.
- `<downSteps> <upSteps>` — how many steps the down phase and the up phase have. The down
  phase is the chain the **press** starts; the up phase is the chain the **release**
  starts.
- `<offsetMs> <action> <x> <y> <param>` — one step: the milliseconds from the press, the
  action (`0` down, `1` up, `2` move), the point as fractions of the display, and a
  parameter nothing reads yet.

**The app expands; the engine plays.** The count and the interval never reach the wire.
The app's own C library (`aopc_model.c`) takes the binding's count and interval and
writes out the steps they mean — two steps per tap, one down and one up, each at its own
offset — and the engine plays the list it was handed. That split is the whole point: a
change to how a repeat is worked out costs an app build and nothing else, and the engine
stays a player and not a language.

**The run number is what stops an old chain.** Every press starts a new run, and every
step carries the run it belongs to. A step whose run is not the current one does nothing.
That is how a press that comes before the release's own steps are done **supersedes**
them, and how a chain that outlived its key dies at its next step instead of tapping for
ever.

**The release stops the chain.** Letting go of the key erases the run, so the steps that
are still queued find no run and do nothing — and the finger goes up, so a chain of taps
that outlives its key cannot leave a finger down in the game.

**The interval's floor is the tap's length.** A tap that is 40 ms long cannot be repeated
every 16 ms: the second tap would arrive before the first had lifted. The library raises
anything below **40 ms**, so the sheet's slider starts there.

### The Multiply

The **Multiply** is the first control that plays a timeline: while its key is **held**, it
taps its point over and over. The count is the **bound**, not a schedule — it is how many
taps the chain may contain, and the chain stops early if the key is let go of.

- The taps are **2 to 50**, default **3**.
- The interval is **40 to 500 ms**, default **60 ms**.
- A tap lasts **40 ms**, so the interval cannot be shorter than that.

It is a **held** repeat, the way Panda's is: the taps happen while the key is held and
letting go stops them. It is not a counted burst that runs to completion on one press.

The Multiply is a **pseudo-tile**: it is not one of the catalogue's stock game buttons, so
`GamePalette.BUILT_IN_NAMES` still carries forty-nine names. The tile is the catalogue's
own entry for the type, and the icon is resolved by **type** rather than by a name.

### The Order

The **Order** taps its points **in sequence, one press**. It is the counterpart of the
Multiply: the Multiply repeats while its key is held and stops when the key is let go, and
the Order is a sequence the **press** starts and that finishes on its own.

- The points are **1 to 10**, default **2**.
- The delay is **40 to 1000 ms**, default **200 ms**, and **every point has its own**.
- The first point waits its delay from the press; each later point waits its delay after the
  **previous point's lift**.

The delay's floor is the tap's length: a tap is 40 ms long, so the next point cannot arrive
before the finger has lifted.

The Order is a **pseudo-tile**, like the Multiply: it is not one of the catalogue's stock game
buttons, so the forty-nine names stay. Its key is **`KEYCODE_GRAVE`** — the Multiply has
`KEYCODE_0`, and the palette's own names use neither.

**The release does not stop the Order.** The engine starts the timeline on the press and does
**not** stop it on the release: the sequence belongs to the press, and a release that stopped
the chain would cut it after its first point — the player would get one tap where they asked
for three. That is the whole difference between the two timeline controls, and it is one
`case` in the engine.

**The points travel on the record's own model line**: the eighteen numbers every record has,
then the point count and the `x, y, delay` of each point. The engine never sees a point: the
app's own C library expands the Order into the same timed steps the Multiply uses, and the
engine plays the list it was handed.

Measured on the port (2026-11-17): one press of `KEYCODE_GRAVE`, released 50 ms later — before
the first point, whose delay is 200 ms — and the engine injected **4** events (two taps, down
and up each) with **0** dropped. The whole sequence played from the one press.

### The mouse sensitivity

A sensitivity is the number of **screen pixels the touch moves for every mouse pixel the
mouse moves**. 1.0 tracks the mouse one to one; 0.5 is half as fast.

It is **two numbers, one per axis**, because a 16:9 desktop is not square: the same mouse
movement covers more of the screen vertically than horizontally, so one value cannot serve
both. They are two plain multipliers on the raw mouse delta, and the sliders run from 0.1
to 5.

**The system slider is a signed axis, and the product is capped.** A third number, the
*system* sensitivity, multiplies both axes and runs from **−10 to +5**: a negative value is
an **inverted** look and not a mistake, so the sign is the player's and is kept. What is
capped is the **magnitude** of the product the wire carries — at the app's own maximum of
**5**. The cap is in the native library (`aopc_sensitivity_signed_clamp`), not in the app,
because the **engine reads the sensitivity raw**: it clamps `x`, `y`, `r`, `ms` and `stick`
when it parses a binding and **not** `sensX`/`sensY`, so a product of 25 would move the
look twenty-five screen pixels for every mouse pixel, and a product of −10 would run the
look backwards at ten times the speed. The stored values stay as the user set them; only
the folded product that goes on the wire is capped, and it is capped in **both** passes of
the writer.

The engine applies them like this, in `onMouseMoveLocked()`:

```
dx = rawMousePixels * sensX / screenWidthPixels
dy = rawMousePixels * sensY / screenHeightPixels
```

so the *fraction* of the screen the touch covers differs per axis, and the touch never
leaves the aim circle: the offset is clamped to the anchor's radius `r`.

**The physically right value is stock where it can be.** The display's density **per axis**
is `DisplayMetrics.xdpi` and `ydpi` — the same numbers the accessibility service uses to
turn a swipe into centimetres (`TouchExplorer`). The mouse's own density is the one number
the framework does not know, so the user says it once, on the control's own sheet. "Match the
mouse" then sets `sensX = xdpi / mouseDpi` and `sensY = ydpi / mouseDpi`, which is the
sensitivity where the touch travels the same physical distance the mouse did.

**The sensitivity belongs to a control, and it is set on that control's sheet.** The sheet is
opened from the dropdown of game controls, and it carries the two sliders, the mouse's
density and "Match the mouse" for the control it is about. There is no panel that sets every
control's numbers at once, and there was one until 2026-11-17: a mouse button in the floating
bar and a tuning card in the editor's row, both of them the same second way to say the same
thing. One way to say it is one way to keep it right.

### The pseudo codes

The mouse is not a keycode, so the engine gives the mouse and the wheel codes of
their own. They are negative, so they cannot collide with a real keycode.

| Name | Code |
|---|---|
| `WHEEL_UP` | -1 |
| `WHEEL_DOWN` | -2 |
| `MOUSE_LEFT` | -3 |
| `MOUSE_RIGHT` | -4 |
| `MOUSE_MIDDLE` | -5 |
| `MOUSE_MOVE` | -6 |
| gamepad axes | ≤ -1000, packed as `KEY_AXIS_BASE - 2*axis`, sign in the low bit |

The numbers live in `GameKeyMapper.cpp` and in `KeyCatalog.PSEUDO_CODES` in the app.
They are the same numbers, written down twice: once in C++ and once in Java, and the
app is the only place that turns a name into one.

## The state the engine pushes

The engine owns the state and **pushes** it; the app **does not poll**. When any part of
the state changes, the engine packs the flags, the counters, the look's offset, the frame
rate, the armed package's name and one entry per control into a small **versioned binary
blob** and pushes it to whoever is watching. The app registers as an
`IGameKeyMapperObserver`, keeps the last blob and draws from it. The app's one-second tick
is its own: it is for the two things that are about the wall clock, not about the engine.

The blob is **little-endian and whole-state**, not a diff: the app applies it as it
stands and needs no merge, and a missed push is harmless, because the next one carries
the whole state again.

The delivery is **`oneway`** — the engine's timer thread must not block on the app — and
it carries a **sequence number**. A `oneway` transaction may be dispatched on any of the
app's binder threads and may overtake an earlier one, so the app **drops a delivery that
is not newer** than the one it has already applied. Without that, an older blob applied
after a newer one would put the overlay back where it was, and nothing would correct it
until the engine's state changed again.

The blob's layout is pinned by a **golden vector**: the same 59 bytes appear in the
engine's own test and in the app's test, so a change to the layout on either side breaks
the other side's test.

**The HUD is a window of its own over the game.** It is a Material 3 **card** with a label and
a value in each row: the game's frame rate — which comes from SurfaceFlinger, through the task
id the app hands the engine — and the device's network rate. The clock, the battery and the
layout that is live were taken off on 2026-11-17: they are the *device's* state and not the
game's, and they are noise where the frame rate is the number a player wants. The card is
**draggable**, and its position is stored as a fraction of the screen, so it lands in the same
place on a different screen. It is as wide as its widest row and not a pixel more, and the
value is the same size as the label beside it.

## Which game is in front

The engine asks for the **focused window's** package, not the resumed activity. On a
desktop they are not the same thing: several windows share one display, and the one
the player is looking at is the one that has focus. The old Java engine used the
resumed activity, and disarmed itself whenever the launcher was the resumed activity —
which is why "the keys do nothing in the game" looked like a broken key mapper when
the mapper was fine and the foreground check was wrong.

**The package is a gate, not a note.** The engine recorded the focused package and
never read it, so the mapper stayed armed in every window and a key press in the
desktop was mapped as if the game were in front. A layout is now only active while the
focused window belongs to the app it was pushed for, and the mapper lets go of the
fingers it is holding when the focus moves elsewhere — a game must not be left with a
touch it never saw the end of. The dispatcher updates the package when the focus
*moves*, not on every focus cycle, and clears it when the focus is lost.

HOME always disarms the mapping, in the engine: it is the way out of the game, and a
map must not outlive it.

## Launching a game full screen

A launch that asks for `WINDOWING_MODE_FULLSCREEN` still came up in a freeform desktop
window. The reason is the **display area**, not the windowing mode:

`LaunchParamsUtil.getPreferredLaunchTaskDisplayArea()` puts the new task in the
*source's* display area when the options carry no launch display. On this desktop the
source — the Game Manager's own window — sits in a freeform "Desk", and the
windowing mode of the display area a task lands in wins over the mode the launch
asked for. The modifier's own log agrees and says so: `desktop-first-but-has-launch-
windowing-mode-options` means it *did* return the requested fullscreen.

The fix is one line in the app, and no framework patch:

```java
options.setLaunchWindowingMode(WindowConfiguration.WINDOWING_MODE_FULLSCREEN);
options.setLaunchDisplayId(Display.DEFAULT_DISPLAY);   // out of the freeform desk
```

The same launch from the shell (`am start --windowingMode 1`) was already fullscreen,
because the shell has no source and therefore no desk to land in — which is why this
was invisible from the command line.

### The choice is per game

The launch screen carries a **Fullscreen** / **Window** control, and the answer is
remembered for that game alone (`<pkg>/fullscreen` in the per-game preferences), because
one game needing a window and another needing the whole screen is a normal thing. A game
with no stored value starts fullscreen: the port's own rule is that a game must be
fullscreen for two runs to be comparable. The windowing mode alone is not enough — the
launch is pinned to the default display area as well, which is what takes the task out
of the freeform desk.

### The Graphics card: the game's GPU identity

> **The card is gone (2026-12-10).** The game page carries one switch now -- the one
> that turns the port's identity on for a game -- and the per-game GPU settings are
> not edited from the app any more. The file the card wrote is still the person's own
> and the daemon still projects it, so the rules below still describe that file; what
> has gone is the card that wrote it.

The card that used to sit under the launch card was the per-game half of the
port's Mesa `drirc` config. It set, for that one game:

* the **vendor** string the game is told (`force_gl_vendor`);
* the **renderer** string the game is told (`force_gl_renderer`);
* the **version suffix** (`force_gl_version_suffix`), the tail of `GL_VERSION` after
  the number — Mesa writes the number itself, so the field takes only the tail;
* the **OpenGL ES version** the game is told — 2.0, 3.0, 3.1 or 3.2, with 3.2 (the
  version this device really has) selected by default, and "Not forced" for a game that
  must be told the version it asked for (`force_gles_version`, this port's own option);
* the **GLSL version** (`force_glsl_version`), which is *not* forced by default — a pinned
  GLSL version is a measured failure on this port (Shadow Fight 2's intro video draws
  magenta under any pin, `docs/19-gl-spoofing.md` §3);
* the **extension list** (`mesa_extension_override`), where a name Mesa knows switches
  that capability on and a name it does not know is only advertised; a `-` in front
  turns an extension off.

It writes one file: `/storage/emulated/0/aopc/aopc.conf`, the person's own copy of the
config. The other games in that file are carried over, so a save for one game never takes
another's settings away, and the image's `/system/etc/drirc` is not touched — it is the
port's default layer, and the person's file overrides it for the games it names. Before
writing, the app checks that the new text reads back to the same entries and writes back
to the same bytes; a file it cannot faithfully rewrite is refused rather than slowly
changed by every save.

**A save keeps the options the app does not know.** The card writes the four fields it
owns; the rest of an entry — an option the app has no field for — is **merged**, not
replaced, so a hand-written option in the person's own file survives the next save. The
version suffix is the same case: it is stored under its own key (`dric.versionSuffix`) and
put back on the same line it was read from, so a **rotation** — the display turning from
landscape to portrait — does not lose it. Measured on the port: a suffix written at
1920x1080 was still there after the rotation to 1080x1920 and back.

**The app cannot write that file itself.** The emulated storage is a FUSE mount, and it is
closed to an app without `READ_EXTERNAL_STORAGE`; the Game Manager has no storage
permission. The port's control daemon (`device/aopc/aopc/aopc_control.c`) does it: the
app asks it over the socket, and the daemon also **projects** the file into
`/data/aopc/dric`, which is the copy Mesa parses (a game process cannot read the emulated
storage either). The daemon refreshes the projection when the file changes, so a file
edited by hand with a text editor is picked up too.

**The socket is never on the UI thread.** The daemon is single-threaded and its socket has
a ten-second receive timeout, so a request can take that long to fail — and the app used to
make that request on the thread that draws the screen, which is how a saturated daemon
froze the app's own windows. The whole request — the connect and the exchange — is now on
a worker, and the caller waits for it with a **two-second** budget. When the daemon cannot
be reached the app says **"Daemon down"** and carries on; it does not wait for a daemon
that is not answering. The daemon can also be **restarted from the app**: the status strip
carries a button that appears only when the daemon is down, and it asks init to restart
the service.

**And the wait for it is off the UI thread too (2026-11-21).** The request runs on a
worker, but the thread that *asked* for it was still the thread that draws the screen:
the person's own files are a list and a read per file, so the page could sit for
seconds waiting on a daemon that was slow to answer. The **load, the save and the
clear** go on a worker now, and the page's own status line is set back on the UI
thread.

**One worker, and the order it keeps (2026-11-21).** The worker was a new thread per
call, and that let two things go wrong. An older load could land after a newer one,
so the page showed values the file did not hold — and the player's next save wrote
them back. And the status line was written from two places: straight from the UI
thread when the check failed, and posted from a worker when the daemon answered, so
a posted line could overtake a direct one and the page could explain an older thing
than the last thing that happened. There is **one** thread now, and every message
about the drirc is written from it — the check that failed included, which needs no
daemon and can go on the same queue. The read back after a save or a clear is the
same task, so the page cannot say "saved" and then show the old value. And the thread
is shut down when the page goes: the work already queued is allowed to finish, and a
message that arrives after the page is gone is dropped instead of posted to a dead
activity.

**The restart, and the SELinux that guards it.** The app asks init to restart the
daemon with `ctl.restart`, and init checks the caller's SELinux domain before it acts
(`system/core/init/property_service.cpp:468`, `CheckControlPropertyPerms`). The check
is on the property's label, so the label is what names the one service the app may
restart: `ctl.restart$aopc-control` is `ctl_aopc_control_prop`, a type of its own in the
port's device recipe, and the app is allowed to set that type and nothing else. Every
other service's `ctl.restart` stays out of reach.

That rule does not reach the app yet, and that is measured, not guessed: the key
mapper's process runs in **`u:r:zygote:s0`**, as every app on this port does (see
`AGENTS.md`, 2026-11-14), and init checks the caller's domain. The restart works
because the port boots SELinux permissive; in enforcing mode the app would be refused
it as well, because the port's own `aopc_keymapper` domain is inert for the same
reason. The rule is one step of the real fix — the domain — and not the step that makes
the restart work.

The card shows the **effective** value for the game — the image's entry and the person's
entry merged the way Mesa merges them — and says where the file is, so a person can edit
the same file the app writes.

**The card is grey until the file has been read.** The entry arrives over the socket,
so for a moment the page is drawn before the values are there — and an empty value is
written **on purpose**: it is how a game's own entry cancels the image's. A save in
that window would write `force_gl_vendor=""` over the player's real entry, and the
page would not say why. One flag now says whether the file has been read, and the
three drop downs, the five GLES choices, the extensions field, the Qualcomm preset,
**Save** and **Clear** are all grey until it is true. The flag goes into the saved
state with the values, so a rotation inside that window reads the file again instead
of keeping the empties. Measured on the port, with the daemon frozen so that the load
sat on its two-second budget: inside that window every one of them is grey, and a Save
tapped there leaves the person's own file byte for byte as it was (`md5` unchanged).

### The check before the file is written

The app does not write a config it has not checked against **Mesa's own rules**. Mesa
reads the `drirc` with expat, which stops at the first thing it cannot read, and an
option whose value is not a number is not refused: it is read as the number in front of
it. So a file with `3.2` in it is a file that says the version is 3 — and a file with an
`<application>` that has no `executable` is a file that hands its options to **every**
program on the device.

The rules the app enforces are Mesa's, taken from `src/util/xmlconfig.c` and measured with
Mesa's own parser:

| Rule | What Mesa does without it |
|---|---|
| the file is XML that expat reads to the end | the entries after the mistake are not in force |
| every `<application>` names its program | an application with no `executable` is given to every program |
| the name has no colon in it | Mesa cuts the *process* name at its colon, so a colon here matches nothing |
| every `<option>` is inside an `<application>` | an option outside one is given to every program |
| a version is a plain decimal number | Mesa reads it with `strToI` and a base of zero: `032` is 26, `0x20` is 32, `3.2` is 3 |
| a string is at most 1024 characters | Mesa cuts it there, without a word |
| an extension name starts with `GL_` | Mesa reports it to the game as an unknown extension |
| the file has no character XML forbids | expat stops at the character, and **the whole entry is lost** |
| no attribute value holds a `<` | expat stops there, and **the whole entry is lost** |

The last two are the rules the **app's own reader** now refuses by name. They are not
hypothetical: a control character in an option's value and a `<` in an attribute's value
are both things a text editor will write without a word, and expat — which stops at the
first thing it cannot read — takes **the whole application entry** with it, not just the
one option. The app refuses to write such a file and says which character it was.

The file that is already there is checked as well, and so is the file that would be
written: the app writes over the first one, and writing over a file it cannot read would
take the person's own settings away without saying so. A file with a problem in it is
reported with the problem named, and it is not written over — the file is in the person's
own storage, and a text editor is the way to fix it.

The rules are not a guess. The app's own file was put through **Mesa's parser** — Mesa's
`src/util/xmlconfig.c`, built for the host by `tools/host-tests/build-dric-probe.sh` — and
what Mesa made of it was compared with what the file said. That is the shape of Mesa's own
test for the same thing (`src/util/tests/xmlconfig.cpp`). The octal `032` and the "no
executable means every program" rule were both found that way.

**The app's own copy of that check is gone (2026-12-15).** `Dric.kt`, `DricXml.kt`
and their two tests were **deleted**: nothing in the app read them any more, and the
agreement between the port's drirc and the port's Mesa is owned at the port level
(`tools/check-dric-extensions.py`, and the host probe in `tools/host-tests/`), which is
the place that can see both sides.

### Outside the keymapper: the port's allowlist

A package in the port's allowlist launches fullscreen from **anywhere**, including from
the desktop with the keymapper never involved. That is the case the app's own per-game
setting cannot cover, and it needs no framework patch: it needs an entry in the device
overlay's `config_desktopLaunchInFullscreenPackages`
(`device/aopc/aopc/overlay/frameworks/base/core/res/res/values/config.xml`).

The entry is **build time**. The overlay is compiled into a runtime resource overlay
(`/vendor/overlay/framework-res__aopc__auto_generated_rro_vendor.apk`), so a change
lands in the next image and not before — which is why the array reads **empty** in
`/system/framework/framework-res.apk` and the values are only in the vendor overlay.

`tools/fullscreen-package.sh` adds a package to the list, removes one, or lists what is
in it:

```sh
tools/fullscreen-package.sh list
tools/fullscreen-package.sh add com.example.game
tools/fullscreen-package.sh remove com.example.game
```

The edit is line-based, because the array carries a comment that explains one of its
entries and an XML parser that rewrote the file would drop it. The launch screen shows
what the list already contains, so the user can see that a game is already fullscreen
everywhere.

**The residual gap, stated plainly:** a game launched from the desktop, with the keymapper
never involved and the package not in the list, still comes up in a freeform window
until the package is added — and adding it needs a rebuild.

## Launching a game: the auto-add, and the game that is already running

**Launching a game from the Games Manager's launch section now maps it.** The game joins the
**key-mapped** section of the library, without the player opening the editor first.

**"Mapped" is a file, not a list.** A game is mapped when `files/maps/<package>/<profile>.json`
exists — the library's split reads exactly that (`MainActivity.kt:158`), and there is no
membership list to add anything to. So the auto-add writes the file. The launch used to
**refuse** a game with no layout at all, and that refusal is why there was no add button:
`push()` would not push a document with no bindings, so Launch said *"no preset"* and did
nothing, and the only way to get a layout was the editor.

**The file holds the document the game already had.** The catalogue's `default` entry carries
**eight** working controls — the WASD stick, F for attack, the mouse's fire, POV and zoom —
and it stands in for every game with no entry of its own. The player's file wins over the
catalogue's the moment it exists, so writing an **empty** file over the default would have
taken those eight controls away from every game in the library and left the tile claiming the
game was key-mapped. The auto-add therefore writes what the game would have had: the
catalogue's document for that slot, or an **empty** layout where the catalogue has nothing for
it. The default carries **both** slots now — a desktop one and a **gamepad** one — so the
gamepad slot is a working layout and not a blank board: the left stick as an **analog
stick**, the right trigger as the shoot, the left trigger as the sprint, and the face buttons
as the aim, the jump, the crouch and the reload.

**A game that is already running is brought forward, not started again.** Tapping Launch on a
game that is already up asks the framework for the running tasks, finds the game's own, and
brings that window to the front with `moveTaskToFront` — so the game does not start a second
instance and the player does not watch it begin from the beginning. The mapping is armed and
the overlay comes up either way. **The launch path asks the task list in one place**
(`RunningTasks.kt`), and so does the mapper's service, which needs the same task id for the
frame rate; the rule that says which task belongs to which game — the top activity, the one
underneath it, or the one it was launched with — lives there too, so the two cannot disagree.

**The status never claims a mapping that maps nothing.** `push()` refuses only a document that
does **not** exist; a document that exists and maps nothing is pushed, and the page says
*"nothing is mapped yet, so open the editor to map a key"*. That is true in both paths: the
game that starts and the game that was already running.

**"Remove Key Mapping" is no longer durable for a game the player launches.** The file goes
and the tile leaves the mapped section — and the next launch writes the file again. That is a
consequence of the feature, not a defect to paper over.

**What it does not do:** it does not watch for launches the app did not make. A game started
from the desktop does not join the mapped section.

### The launch button when the mapping is refused

**A refused layout no longer stops the game from starting.** The launch pushes the layout, arms
the engine and starts the game. A push the framework refuses used to end the launch there: the
page said *"The framework refused this layout"* and no game came up, so the button looked dead.
The button is the way to the game, and a refused layout is a fact about the mapper and not about
the game — so the game starts, the mapper is **not** armed (the framework kept the map it had,
and arming over that would run the wrong bindings), and the line under the button says both
things at once: *"The game started, but the mapping is not on: The framework refused this
layout."*

**The refusal is usually a stale engine.** The port's `libinputflinger.so` is the image's own
until the engine is rebuilt and pushed, and an image's engine is a week older than the app that
writes `AOPCKEYMAP6`. The framework then says `bad key map for <package>: unknown spec version
AOPCKEYMAP6, keeping the previous one` and refuses every layout — which is what made the button
look dead on the port on 2026-11-17. `tools/swap-inputflinger.sh` is the fix: it pushes the
rebuilt library, bind-mounts it over the one in `/system`, restarts the framework and proves the
mapping by inode.

**The line is under the button, not at the bottom of the page.** The status used to sit below
the Graphics card, at the foot of a column the player has to scroll to: a launch that refused
the mapping said so where nobody looks, and a button that answers in a place nobody looks is a
button that looks dead. It is now under the Launch button, in the launch card.

Measured on the port (2026-11-17): with the image's own engine in place, the tap started the game
and the line under the button read *"The game started, but the mapping is not on: The framework
refused this layout"*, with `GameKeyMapper: bad key map ... unknown spec version AOPCKEYMAP6` in
logcat; with the rebuilt engine pushed, the same tap said *"Mapping on: Keyboard"*, the bar came
up armed over the game and the HUD's frame rate read a number where it read `--`.

### The button that maps without launching

**A game with no key mapping of its own shows a yellow "Add Keymapping" button where the launch
button is.** The owner asked for it: a game that is launched unmapped is a game the mapper has
nothing to say about, and the button that starts it should not be the same button that gives it
something to say.

The yellow button **is** the auto-add, minus the launch. It calls the same
`Profiles.ensureLayout(pkg, profile)` the launch calls, so the same guard applies — a layout the
player made, or one the catalogue's own entry put there, is never written over — and the file
holds the same document the catalogue's `default` entry carries. It does not start the game and
it does not arm the engine: the player asked for the mapping, and the button they pressed says
so.

**"Mapped" is a file, so the button is the file's own state.** `ownLayout` is
`Profiles.hasLayout(pkg, profile)` read again after the write, so the yellow button becomes the
launch button the moment the file is there — no list to keep in step, and no way for the tile and
the button to disagree. The status line says *"Key mapping added — the game is in the mapped
section now."*, and the library's own split moves the game into the **key-mapped** section on
its next read.

Measured on the port (2026-11-17): an unmapped game's launch card showed the yellow button with
a keyboard icon; the tap wrote `files/maps/com.gamedevltd.modernstrike/desktop.json` (814 bytes,
the catalogue's WASD stick, F attack, mouse fire, POV and zoom); the button became the launch
button; the status line said so; and the game was in the **Mapped** section of the library with
the keyboard chip.

**What it does not do:** it does not open the editor. The player gets the default controls and
can change them afterwards; the button is the mapping, not the mapping's editing.

## The raw mouse delta

The aim control uses the **raw** mouse delta — the movement before the desktop's
acceleration curve. A pointer that the engine drives wants the physical movement, not
the curve the shell applies to the cursor.

`CursorInputMapper::sync()` captures the delta before `mPointerVelocityControl.move()`
runs it through the curve, and carries it in `NotifyMotionArgs::rawRelativeX/rawRelativeY`
to the dispatcher, which hands it to the engine. The processed axis is only a fallback.

## Lock order

```
mInjectMutex  →  mMutex  →  the dispatcher's own mLock
```

`mFocusMutex` is a leaf: the dispatcher updates the focused package while holding its
own lock, and the mapper may be holding `mMutex` while it injects, which takes the
dispatcher's lock. Two locks taken in opposite orders would deadlock.

## Building and testing

```sh
# the engine
export PATH="/tmp/py311/bin:$PATH"; cd android_17
source build/envsetup.sh; lunch aopc-trunk_staging-userdebug
m libinputflinger                    # the engine
m framework-minus-apex services.core # the shim and the AIDL interface
m GamesManager                       # the app

# the app alone, without Soong (seconds)
./tools/build-keymapper-apk.sh        # -> out-keymapper/GamesManager.apk

# the app's own native library, on the host (seconds)
./tools/test-keymapper-native.sh      # the model and its own test

# the app's own tests, on the host JVM
bash tools/host-tests/run-host-tests.sh
#   the JUnit tests, and the drirc tests, which put a file through Mesa's own
#   parser (tools/host-tests/build-dric-probe.sh builds it from the tree)

# the engine's own tests
m inputflinger_tests
out/soong/.../inputflinger_tests --gtest_filter='GameKeyMapper*'
```

The app is Kotlin and Compose: no Gradle, and the Compose libraries are the tree's own
prebuilts. `./tools/typecheck-java.sh` compiles it against the platform jar in seconds and
catches a method that does not exist before a full build does.

### The tests, and what they say

**139 tests, and they run in a second.** `tools/host-tests/run-host-tests.sh` runs them on
the host: the tree's own `org.json`, a stand-in for `android.view.KeyEvent` generated from
the tree's own `KeyEvent.java`, and the app's own native library built for the host. The
last one is the newest part of it — the model under test calls into the app's own library,
so the runner builds it (the core is plain C with no Android in it, and only the JNI
bridge knows what a `JNIEnv` is).

The runner prints one line at the end, and the line is the result:

```
OK (139 tests, 0 failed, 0 skipped)
```

**The native model has its own test as well**, and it is the one that catches the things a
host JVM cannot see: `tools/test-keymapper-native.sh` compiles `aopc_model.c` with the host
compiler and runs `aopc_model_test.cpp`. It checks the wire format, the sensitivity model,
the interval's round trip and the geometry — and it is where the **uninitialised read** was
caught (§ Traps).

**The skipped count is there because a test that did not run is a test that says nothing.**
The drirc tests that put a file through **Mesa's own parser** need a probe that is not on
a device, so on a device they are skipped, and the count says so rather than letting a
green run look like one that made them.

**On the device the same suite runs in the harness app** — `com.aopc.keymapper.tests`,
started with `am start -n com.aopc.keymapper.tests/com.aopc.keymapper.MapperTestActivity`
— and it logs under `AopcMapperTest`:

```
adb logcat -d -s AopcMapperTest
```

It says three things and nothing else: one line when the run starts, one line per failure
with the stack, and the summary line. The whole report is also written to
`files/mapper-test-report.txt`, because the log buffer is a ring and a report that
scrolled off it is a report that is gone. The harness runs **all eight** classes, the same
eight the host runner runs: a test that only runs on the host is a test that does not run
on the device. The host runner compiles the harness too — it needs an Activity, so it
cannot run it, but it can be compiled, and a change to it is caught without a device.

### The panel over the game

The HUD is the app's own panel over the game: **the frame rate and the network rate**. Each
of the two has its own switch in the options card, the way Panda's status line has one per
item — the sixth of Panda's items is the recoil level, and that arrives with the recoil. The
clock, the battery and the layout that is live were **taken off on 2026-11-17**: they are the
device's state and not the game's.

**The switch is the panel's own truth, and it takes effect at once.** A readout that is
switched off leaves the panel, and one that is switched on comes into it; the panel itself
goes down when the last readout is off. The switches used to be written down and not acted
on — the flag they held was compared with itself and returned early, so the row never left
the panel and the panel never came up. Measured on the port (2026-11-17): switching the frame
rate off left the network row alone in the panel, and switching the network off as well took
the panel away.

The network rate rides the tick rather than the engine's state: the engine pushes a blob only
when its state changes, and a number that is frozen between two pushes is a number that is
wrong. The rate is the device's own inbound rate — `TrafficStats` differenced over the tick —
and the label says "NET (device)" because that is what the number is. It reads **0 KB/s**
when the device is idle, and a rate below half a kilobyte a second rounds to zero: the
sampler's own line in the log (`adb logcat -d -s AopcMapper`) says what the platform's counter
said and what came of it.

**What the zone overlay draws is what the engine reaches.** The zone is the one diagnostic
that answers "where does this mapping actually reach", so it draws the engine's own
controls at the engine's own reach — and that is not one shape for every kind of control: a
stick's throw is a circle (the radius is over the screen's **short** side), a look and an
aim are an ellipse (the look pans inside the largest box around its anchor that still
fits, and the aim's offset is clamped per axis), and a plain key is a point, because the
engine injects the touch at the anchor and nowhere else.

### The mouse's panel, and the lock

The bar's mouse button opens the mouse's panel: the sensitivity (three numbers), the
inversion switch, the density, "Match the mouse", **Lock the mouse** and Save. It is a
**plain overlay window** and not a platform `Dialog`: a `Dialog` raised from the Service
over a game takes **no touches at all** on this port, so the panel was a picture of a
panel (2026-12-10).

**Lock the mouse** is the switch that brings the look in without the middle mouse button.
The engine reads a mouse button and gives it to the map only while the look is in force
(`if (!mPovDown && !carriesLockLocked(*config, code)) return false;`), and the look comes
from a POV key held down or from the **free look latched** -- and the free look is the
middle mouse button, whatever the board says (`MapDocument.effectiveLock()`). The
port's own pointer, the laptop touchpad's mouse interface, has **no middle button**
(`B: KEY=30000` = BTN_LEFT | BTN_RIGHT), so on it the look could never be latched and a
click in a game did nothing at all.

The switch presses the **same binding** the middle button presses, through the
framework's own hook (`InputManagerGlobal.setGameKeyMapperBindingPressed(pkg, code,
pressed)`), and the engine does not care where the press came from. The latch is a
latch: one press turns the view on and the next turns it off, so the switch asks for a
**change** (compared with the engine's answer) and not for a toggle. The switch shows
the **engine's** state (`state.look`) and not the player's last request -- the middle
button flips the same latch, and a switch that showed the request would lie.

Measured on the port (2026-12-10) with the touchpad and nothing else: the switch latched
the look (`look=true`), the touchpad's movement drove the look
(`action=MOVE, pointers=[4: (1120.4, 774.0)]`), and the touchpad's **left click** sent the
tap into the game (`action=POINTER_DOWN(0), pointers=[3: (1678.1, 826.8), 4: (1120.4,
774.0)]`, and `POINTER_UP` on the release). The page with the whole chain is
[34-the-mouse-lock-and-the-tap](34-the-mouse-lock-and-the-tap.md).

### Panda's keymaps, in the port's layout

Panda keeps a per-game keymap in its own app data as JSON, and the port can read it:

```sh
tools/keymapper/panda-keymap.py --input panda.json --pkg com.activision.callofduty.shooter
```

reads Panda's `keymap_cloud_config_json` and writes the layout the port reads: the same
places, the same keys, the control kinds the engine already implements. The two models
are not the same, so it is a mapping and not a copy -- Panda's compass arms are one
joystick here, its sight is the port's **aim**, its mouse-look target is the port's
**pov**, its fire is the port's **shoot**, and its gyro, macro and cursor position have no
counterpart here and are **reported** rather than dropped silently. Panda's mouse
buttons are its own numbers (311 left, 312 right, 313 middle, 314 extra, 315 back,
316/317 the wheel) and the port's are the engine's pseudo keys (-3 left … -8 forward,
-1/-2 the wheel); the tool maps between them.

The **import** is the command that puts the converted layout where the app looks
for it (`files/maps/<package>/<profile>.json`), and it keeps the layout that
was already there as `<profile>.json.bak` -- a layout that is already there is
the player's own:

```sh
tools/keymapper/panda-import.sh --pkg com.activision.callofduty.shooter
```

Measured on the port: Panda's CODM profile → **16 bindings**, written with the
app's own owner, mode and SELinux context, and readable by the app's own uid.

### The log on a device

**One tag for the whole module**: `AopcMapper`. The app, the catalogue and the game's page
all log under it, so a session is one grep:

```sh
adb logcat -d -s AopcMapper
```

**The detail is off by default.** The mapper's tick runs once a second for as long as a
game is in front, and the counters it prints move on every injection — at the default
level that is a line a second, forever, and it buries the lines that matter. So the
per-tick detail is logged at **debug**, where a default logcat does not show it, and a
switch raises it to **info** when somebody is actually watching:

```sh
adb shell setprop debug.aopc.mapper 1
adb logcat -d -s AopcMapper
```

The property is read **once**, when the service starts: a log that changes its mind
halfway through a session is worse than one that never changes. It is the port's own
`debug.*` convention, the same one `debug.mesa.*` uses.

**A session opens with a header**, one line that says what the run is and on what — the
package, the profile, the screen, the density and the short side. A log on a device is
read by somebody who did not start the mapper and does not know the machine, and the four
numbers that explain every size on the screen afterwards are in that one line.

**The wire it pushes is in the log too.** The engine reads a flat list of numbers and the
app's own C library writes it; the mapper logs that list when it pushes it, because the
record is the one thing that cannot be read off the screen. The record's eleventh number
is the system sensitivity and the library folds it into the two axes, so the log says
which way round the engine was told to look:

```sh
adb shell setprop debug.aopc.mapper 1
adb logcat -d -s AopcMapper | grep 'push:'
```

## Pushing it to a live device

The engine is inside `libinputflinger`, and `system_server` holds it, so the pieces
have to go in together and the device has to reboot:

```sh
./tools/hot-swap-keymapper.sh --serial 192.168.1.51:33445
```

It pushes `framework.jar`, `services.jar`, `libinputflinger.so` and
`libandroid_servers.so`, installs the APK, and reboots. The originals are copied to
`/data/local/tmp/aopc-keymapper-backup/` on the device first, so a bad push is undone
by putting them back and rebooting again.

Pushing them one at a time gives a broken device: an interface without its
implementation fails the transaction, and an implementation without its interface
never sees the call.

### Pressing a key on the port

The mapper only sees the keys that come from a **real device**, so a test that wants to
press one needs one. `adb shell input keyevent` does not do it: that goes through
`InputManager.injectInputEvent`, which is the *dispatch* path, and the mapper is called
from `InputDispatcher::dispatchKey()` — the *hardware* path. Measured on the port
(2026-11-17): `input keyevent 41` left the mapper's injected counter at **0**, and so did
a plain tap on `KEYCODE_F`, with the mapper armed and the layout holding the binding. The
key never arrived.

`tools/uinput-keyboard.c` is the answer, and it is the same idea as the mouse helper
beside it: uinput is the kernel's own way of making an input device, and the framework
sees it exactly as it sees a USB keyboard — a device with key capabilities and no axes is
`InputDeviceClass::KEYBOARD`, which is the kind that may drive a binding.

```sh
gcc -O1 -static -o /var/tmp/uinput-keyboard tools/uinput-keyboard.c
adb -s $SERIAL push /var/tmp/uinput-keyboard /data/local/tmp/
adb -s $SERIAL shell chmod 755 /data/local/tmp/uinput-keyboard
# with --hold the device stays up and the keys go in with sendevent:
adb -s $SERIAL shell /data/local/tmp/uinput-keyboard --hold &
adb -s $SERIAL shell 'sendevent /dev/input/event11 1 41 1; sendevent /dev/input/event11 0 0 0'
```

`41` is `KEY_GRAVE`, which is the Order's key. The mapper's own counters then say what
the engine did with it.

## The on-screen mapper

The floating widget is an MD3 card pinned to the top middle of the screen: the app's icon,
a status dot, the status, the on/off switch, and five **icon buttons** — a target
(**Zone**), an arrow (**←**), a pencil (**Edit**), an eye
(**hide**) and a cross (**stop**). MD3's icon button is a round target with an icon in it;
the bar used to carry words in rectangles, and the words now live in the content
descriptions.

**And the two nodes that had no name have one (2026-11-21).** The bar's on/off switch
and the controls list's type chip were both unnamed to a screen reader, and the fix was
not the obvious one: a content description on the modifier the framework's `Switch` and
`AssistChip` are given lands on a **second node beside** the widget's own, and that is
not the node a screen reader focuses — measured on the port, the switch's own node was
checkable, checked, clickable and focusable with an **empty** description, and the
name sat on a sibling that was not focusable at all. The name goes on a node **around**
the widget now, and that node carries the widget's own role, state and action, so it is
one node: "Enable the key mapper", checkable, checked, clickable and focusable. The
chip is the simpler one — its click does nothing, so it is not a button, and the node
around it says what it is ("Control type: joystick") with the chip's own semantics
cleared.

**The card is Compose, and it is one `ComposeView`.** The bar, the control sheet's content,
the HUD card, the floating handle and the editor's chrome are Material 3 widgets in Compose
now; the framework's own views are gone from the overlay
except where a canvas belongs — the control indicators over the game, the crosshair, the zone
and the editor's board. The reason the overlay could not be Compose before was wrong: the
overlay lives in a `WindowManager` window, and **a `ComposeView` works in one**. The sheet
keeps its framework `Dialog` (a Compose `Dialog` shows itself the moment it is composed, with
no window to re-type for the overlay), and the platform's own pickers stay platform
`AlertDialog`s.

**The service owns the windows, the panes own the state.** The service pushes the engine's
answers into a pane and the pane calls back through a listener; a `ComposeView` cannot move
its own overlay window, so the drag is reported in pixels and the service moves the window.
The state lives in the pane and not in the composition, so it survives the bar being taken
down and put back — which is what happens every time the overlay is hidden and shown again.

**A pane takes its composition down with it.** A `ComposeView` holds a composition, and a
composition that is not disposed is a composition that is still there. Every pane — the
bar, the HUD, the handle and the editor's chrome — therefore has a `destroy()` that
disposes it, and the service calls it when the window goes down: when the overlay is
hidden, when the editor is closed, and when the handle is removed. The pane is held in a
field for exactly this: a pane that is not held cannot be destroyed.

**The service does not touch the window manager.** Every overlay window — the bar, one
window per control, the crosshair, the zone, the handle, the HUD and the editor — is a
field of `OverlayWindows`, and `OverlayWindows` is the only thing that adds a window or
takes one away. The service decides *which* windows are up; the class owns the mechanics.
The same goes for the editor's canvas: `EditorBoard`, `BindingView` and `ZoneView` are
their own file, and they ask the service for the screen they are drawn on and the document
they draw.

**The editor's own half is a class of its own.** `EditorDialogs` holds the editor's
window, its chrome, the palette, the pickers — the key, the direction, the modifier, the
type — and every dialog the editor raises, the control's sheet among them. It is also the
editor's two listeners: the panel and the sheet both take their listener as a constructor
argument, so the editor is what they ask. The service is only `OverlayBar.Listener` now,
and the panel's own options — the misc card, the HUD's readouts, the key size — come back
to it as ordinary functions it answers. What the editor asks the service for is small and
named: the document being edited, the screen it is drawn on, the windows it lives in, the
mouse's density, the profile's palette, and the save that pushes the layout.

**The status is the engine's, and it is pushed.** The dot, the on/off switch and the
counters are the engine's own live state, handed to the app in the blob the engine
pushes — the overlay does not ask the engine for them. The HUD, with the frame rate and
the network rate, is a **window of its own**, not a part of this card; see
[The state the engine pushes](#the-state-the-engine-pushes).

**The hide button takes the keys and the bar away**, for a game with its own HUD. A small
**floating handle** stays in the bottom-left corner and brings them back: an overlay that
cannot be brought back is a dead end, and the mapper is a foreground service the player
would otherwise have to kill and restart. The handle is a window of its own, which is what
lets it survive the removal of the one it hides. It is Material's own `IconButton` with the
app's icon in it — 48 dp, the platform's minimum touch target, because it is the one control
the player has to hit to get the overlay back. It is **touchable** — a handle that could
not be tapped would be no handle at all — so it eats a tap in the corner it sits in, and
that is the trade. The hidden state is per session: a new game gets a fresh overlay.

**It belongs to the game.** It goes down when the game closes: a bar left floating over the
desktop after the game is gone is a thing to dismiss by hand. It does *not* follow Android's
back, minimise and maximise rules while the game is running — it is a floating bar over the
game, not a window that belongs to the game's task, and it is the only way back to the key
layout.

**The mouse button is back in the bar.** It was gone from 2026-11-17 to 2026-11-22, and it
opens the mouse's sensitivity: the two axes, the system multiplier over both, the mouse's
own density and "Match the mouse". The sensitivity is a **control's** number, so it is set
on that control's own sheet too, which the editor's dropdown opens.

- **←** is gone (2026-12-25). It sent a Back key to the game with
  `InputManagerGlobal.injectInputEvent` and did not close anything, and the owner
  reported that it did nothing at all where it sat, next to the mouse's own button. The
  button is out of the bar and the injection is out of the app with it: the game gets its
  Back key the way it always did, from the keyboard.
- **Zone** draws the area every binding covers, with the key that owns it, over the game.
  It is a debugging aid, not a control: the window is `FLAG_NOT_TOUCHABLE`, so it never
  eats a tap meant for the game.
- The editor's buttons have a row of their own in the middle of the header. They used to
  follow the status line, and the status line had the width of the screen, so "Add" ended
  up under the far edge of the display.

A crash in the overlay leaves a trace: the service installs an uncaught-exception
handler that writes the stack to logcat and to `files/mapper-crash.log` before letting
the crash happen as it would have anyway.

### The layout editor

The editor is a full-screen overlay over the game: a board with one round key per binding, and
the chrome around it. The board is the whole window at the origin, so a circle drawn at 0.5 is
the same point the engine injects at — the picture and the touch cannot drift apart.

**The editor is XtMapper's editor.** The row of round buttons at the top centre (the
settings and the game controls), the black catalog card of real game controls and the
options card at the left edge. Several cards can
be open at once, and the catalog is open when the editor opens.

**The cards sit under the row that opens them.** They used to be centred in the screen with
the row at the top of it, and the wide empty band between the two was a gap the player had to
look across: the chevron opens the catalogue and the gear opens the options, and a drawer
half a screen away from the button that opens it is a drawer the player has to find. The cards
are **anchored under the row** now, and they wait for it: where they go is known only after
the row has been laid out, so they are not shown until it has been.

**There is no tuning card.** There were three cards until 2026-11-17, and the third was the
mouse settings: one pair of sliders that set every control's sensitivity at once. It is the
same numbers the control's own sheet carries, for one control instead of all of them, and
two ways to say one thing is one way too many. The settings are on the sheet, and the sheet
is opened from the dropdown.

**There is no shortcuts card.** There was a fourth card, with five global shortcuts — hide
layout, switch mode, cursor click, scroll zoom, record — and each row had a key button. Nothing
could set one: a shortcut is a physical key bound to an action, and only the engine sees a key
while the game is in front, and the engine has no shortcut table yet. So the card is gone
rather than five rows that say "None" and cannot be set. The actions it named are elsewhere and
work: **the wheel is a bindable key**, so binding it to a zoom control is how the wheel zooms;
the **free look** is a binding of its own; and the layout hides from the **bar's Hide button**,
which leaves a floating handle as the way back.

**The catalog is the only way to add a control, and it has no letters in it.** The editor's own
**Add** and **Stick** buttons are gone: a control is added by tapping its tile in the catalog,
the way XtMapper does it. The stick (the joystick) is a **Move** tile in the catalog, because a
stick is four keys that push one finger around and it has to be made in one go. The catalog is
a list of **actions** — the **macros first**, then the game's own controls — and the physical
key that fires one is assigned on that control's own sheet, the way XtMapper and Panda Mouse
do it: the action first, the button second. XtMapper's **Add key** tile is gone with it, and
so is the wall of keyboard letters that was the only way into a layout before the palette
existed; the letter picker is the control's own **Physical key** row, and it is the only place
a letter of the keyboard is chosen now.

**A tile says the key it binds.** A tile is the control's **name**, as plain text, with the
key under it: a tile that says "Fire" and nothing else is a tile the player has to add before
they can find out that it is the left mouse button. The key is on the tile, under the name, so
the mapping is visible before the control exists.

**The tile says the key on the right of the name.** A tile is the control's **picture** -- one
of Panda Mouse Pro's own **forty-seven** stock keymapper vectors, in a circle -- with the name
under it and the key on the right of the name in a **smaller** size: "Zoom (MOUSE RIGHT)". The
key says what to press and the name says what the control is; the key is the line the
catalogue is read for, but the **name** is what the eye lands on, so the key is the smaller of
the two.

**A control with no picture is shown by its name.** A game's own palette can add a control
without a picture, and the tile is then the name in a tonal shape, in the same box the circle
and the name took, so the grid stays even. It used to be **refused** instead ("a new control
with no icon is refused rather than shown as a word in a rectangle"), and the owner had it the
other way round: the name is the fallback, not a reason to hide a control.

**The tile's picture came back (2026-12-15).** A cleanup round had taken it out -- the model's
`icon` field, the JSON's icon keys, the validator's checks and **61 drawables** -- on the
ground that a 56 dp circle cannot hold a name like "Secondary weapon". The owner did not want
that: *"i don't like the new keymaps replaced by names instead of icons"*. The pictures are
carried again, and the name that did not fit in the circle is on the line under it.

**The catalogue is in the alphabet of the keys.** The tile that binds "A" is the first one, so
a player looking for a key finds it without reading every tile. The **letters** come first and
in order, the **digits** next, and a key with a name of its own ("MOUSE LEFT", "RIGHT
BRACKET") after them: a name is a name, and it is not a letter the player is hunting for. The
sort is on the **key** and not on the name, because the key is what the tile shows under the
name — and the key under the name is **a fifth bigger** than the name's own size, because that
is the line the catalogue is read for.

**The catalogue is Panda's set, and a caption is not a control.** Panda Mouse Pro's identity
table (`Il1LliiI/lILlii1L.java` in the extraction) is forty-eight entries of an id, an icon
and a name, and the id is matched to a drawable and to nothing else: those names are the
captions a player writes on a key. The behaviour is the **type**, and the type is chosen on
the control's own sheet. Two tiles broke that rule and were **gone** until 2026-11-16, when
the owner's own check of Panda's table showed that it carries **both** an `aim` and a
`shoot`, each with its own drawable and its own caption, offered side by side in Panda's own
button-label picker. They are **back**, each with a type that makes its name true: the
**Aim** is the engine's `aim`, a small circle the mouse pushes the touch around in while the
aim's own key is held, and the **Shoot** is the engine's `shoot`, the finger on the fire held
down — the engine's shoot type *is* the hold type, one case under two names, so the caption
and the type agree.

The catalogue is **forty-nine** tiles: Panda's **forty-seven** literal identities — the Fire
and the Zoom among them, which are the port's mouse controls as well — plus the port's
**POV** and **Free look**, which are Panda's *controls* rather than its captions. Panda's one
caption the port does not carry is **accelerate**, the racing pedal; it is the **Sprint**,
one name for one gesture, the way the Dash became the Sprint.

**A key is a round with the control's name on it.** XtMapper's floating key is a 70dp round
image with the name centred on it in 20sp and a small delete button on the lower right
corner; this is the same, except that the corner carries the **resize handle** and the
delete is a row on the key's own sheet. The name is the whole point: a key is read at a
glance while the game is running, and "Fire" says what the control does where a keycode
says what the key is. The type is in the catalog's tile and in the binding's own sheet.

**The key size slider is the layout's default, and every key can have its own.** The options
card carries a **key size** slider, **80 dp to 300 dp**, and it sets the size of every key that
has not been given one of its own. A key that has been resized keeps its own size and
**ignores the slider** — the whole point of sizing one key by hand is that the slider does
not move it afterwards. There are two ways into a key's own size, and both write the same
number: a **handle on the key's lower-right corner** that drags it, and a **right-click**
(or a long press) that opens the key's own sheet with a slider over the same size. The
handle's range is Panda Mouse's — 0.5× to 2× of the key's own size.

The range is **80 dp to 300 dp**, and it was raised from the old 24 dp…96 dp: 96 dp was too
small a ceiling for a key on a 1920×1080 desktop, and a floor that low let the shipped
catalogues carry keys that were really 40 dp. The floor is also a floor for the **files**: a
layout that says less than 80 dp is clamped to 80 when it is drawn, so the shipped catalogues
(`keymaps.json`, `gamepalette.json`) say the size they are drawn at.

**The key over the game is a dark disc.** The play-mode key is filled with the **surface
container** role, not the on-surface one: the on-surface role is a light colour, and a key
filled with it was a pale disc with a white ring on whatever the game was showing. The label
on it stays light, so it reads on the dark disc.

The number is the size the controls are **drawn** at, on the board and over the game; the
touch the engine injects stays a point, because the engine uses a binding's radius for the
stick's throw and the old aim's clamp, not for the size of the touch. The stick's throw is
untouched by all of this: resizing the disc changes what the player sees and nothing else.
It is the same rule as Panda Mouse's global slider (0.5–2.0 of the default size), in dp and
with hard limits.

**Two more of the options card came out of Panda's panel: the button opacity and the
crosshair.** The **opacity** is 0 to 100 and 30 by default, and it is the *resting*
outline's alpha over the game's art: a control that is pressed or held is drawn at full
strength, so the resting state is the only thing that is quiet. It is the player's number
now, the way Panda's global panel has it.

The **crosshair** is a switch and a size slider, 1 to 100 percent of the screen's short
side and 3 by default: a small cross in the middle of the screen, white with a dark line
under it so it reads on bright art and on dark art alike. It lives in a window of its own
and that window is `FLAG_NOT_TOUCHABLE`, like every other window of the overlay — it sits
exactly where the engine injects its touches, and a touchable one would eat them. It is an
**indicator, not a touch target**, and the middle is a hole rather than a blob: the point
the player aims with is not a dot.

**The crosshair comes back after a refused window.** A window can be **refused** — the app
does not hold `SYSTEM_ALERT_WINDOW`, or the window manager says no — and the field that
holds the crosshair then holds a view that was never attached to anything. The crosshair
was therefore never built again: the switch was off and on and nothing came up. The check
now looks at the view's **parent** and not only at the field, so a view that is not attached
is replaced.

Panda's crosshair is a different animal, and the difference is deliberate: five shapes,
six colours, a size that is a fraction of a base dimension, and a setting **per game**.
The port's is one cross, one colour, one global setting and a size in percent of the
screen's short side.

**The catalog has no search box.** The controls of a game are twenty-odd tiles in three
columns, and the card **scrolls** instead: a field the player has to type into to find a
control is a field between the player and the control.

**The editor's chrome is Compose, and the board is not.** The board is a plain View: it is the
picture of the game and it owns the drag. Every piece of chrome is its own ComposeView, so a
touch that misses a card reaches the board — a full-screen composition would take the
touches the board needs. The window is a Service's, so it is handed the lifecycle and the saved
state owners it needs explicitly, the way the port's desktop shell does for its own windows.

What a binding can be:

| what | how |
|---|---|
| the physical key | a category, then a key: the platform's own keycodes, in eleven groups, plus the mouse and the gamepad's eight axes — chosen on the control's own sheet, and the only place a letter is chosen |
| the type | tap, hold, toggle, rapid, joystick, aim, swipe, pov, shoot, free look, zoom, multiply, order, recoil, precision, analog stick |
| the direction | a swipe's: up, down, left, right |
| the sensitivity | per axis, for an aim and a POV |
| the modifier | the key that has to be held for this binding to fire — eight of them, the ones the engine can read as a meta-state bit |
| the size | in dp, by the handle or by the sheet's slider: the control's own circle, drawn only |
| the interval | in ms, for a **rapid repeat** and a **swipe**: the gap between the repeats, and the length of the gesture |
| more positions | a second circle with the same key: one press covers both |
| the place | drag the circle |

**There is one sheet per control**, and it shows only that control's own parameters. The
gear, a plain tap, a right-click and a long press all open the same sheet: how it was
opened does not change what it says. The **free look**'s sheet does not offer a key row at
all — the free look is the middle mouse button, and a free look on another key is one the
middle button cannot reach, so the sheet says so in a note instead.

**What the sheet changes is saved.** Every row of a control's own sheet — the physical key,
the type, the direction, the modifier, the second position, the stick's keys — writes the
layout and pushes it to the engine before the sheet closes. The rows used to write nothing
at all: the sheet's own copy of the binding was changed, the sheet was dismissed, and the
edit was gone — the key that was chosen on the sheet was not the key the control fired, and
the type that was chosen was not the type it played. A drag on the board is saved the same
way, and so is the **resize handle** at the key's lower right corner.

**The interval is on the sheet, and only where it does something.** It is Panda's own
number — the same "Interval" slider Panda's key sheet has — and the engine already parses
it: it is the eighth number of the record, and it is the gap between a **rapid** repeat, the
length of a **swipe**, or the length of a **tap**. So the row is on those three types'
sheets and on no others: a **hold** is as long as the key is down, and a row that writes a
number the engine ignores is worse than no row. The range is **16 ms to 500 ms**: the top is
Panda's own, and the bottom is the engine's tick — it raises anything below it, so offering
less would be a number that never arrives. **The default is 60 ms** for a rapid and a swipe
and **40 ms** for a tap — the engine's own tap length, which a finger that is down for forty
milliseconds turns into a click and not a press — and a control that changes its kind gets
the default of the kind it now is. The file does not carry the number until it is not that
default, so a layout that says sixty on every rapid says nothing. On a tap's sheet the row
is called **Length**, because that is what it is. The mapping
between the slider's positions and the milliseconds lives in the app's own native library,
with the rest of the model's arithmetic, and the host test checks that every millisecond
in the range survives the round trip. The number next to the slider follows the thumb, and
the number a file brings is kept inside the same range: a duration of a hundred thousand
milliseconds is a swipe the engine would try to play in six thousand steps.

**A stick is made in one go**, not key by key: the engine gives a stick one pointer and the
four direction keys move it, so the four have to share a stick number and an anchor. The
catalog's **Move** tile finds the stick that is half finished and fills it in, or takes an
empty one — the first stick is WASD, the second is IJKL, because the engine has two sticks and
no more. A control that is **turned into** a movement control becomes the whole stick: a
stick with one direction is a control that can only ever push up. A movement control that
stops being one takes its other three keys with it, because they are one control and the
board draws them as one circle.

**The movement control's sheet has one row per direction**, each with the key that pushes
it, and the disc's ticks are drawn where the stick actually pushes. The stick has **one
size** and one throw, and resizing it writes all four keys, so they cannot drift apart.

### Starting and stopping

Launching a game from the app **force-closes any mapper that is still running** and starts
a new one. The mapper is a foreground service that owns overlay windows, and two of them
would fight over the same windows — so a mapper left behind by an earlier game, by a
failed launch or by a crash is cleared out first.

The layout is saved and pushed to the engine when the user lets go of a slider, not on
every pixel of the drag: a drag across the track is a hundred pixels, and a hundred file
writes and a hundred calls into system_server is a hundred writes for one change.

## How a key becomes a touch

The on-screen keys are not a second injection path. They call the engine's
`setGameKeyMapperBindingPressed`, and the engine turns one press/release into whatever
the binding is:

| Binding | What the press does |
|---|---|
| tap | a touch that comes up on its own |
| hold | a finger that stays down until the release |
| toggle | a finger that flips up and down |
| rapid | a finger that repeats |
| joystick | the stick moves by the binding's direction |
| aim | a finger that the raw mouse delta drags around |
| swipe | a flick in the binding's direction |

So a hold holds and a stick moves, from the keyboard and from the on-screen key alike.
A *dragged* stick is the one thing the overlay has to work out for itself: it holds the
direction keys that point where the finger went, and the engine's add-on-press,
take-away-on-release arithmetic brings the stick back to the middle when the finger
lifts.

## The look, the zoom and the lock

Three controls came from the reference apps, and they are the reason the mouse sensitivity
is per axis.

**The shoot button** is the fire. It is a binding like any other — you place it on the
screen where the trigger should be and bind it to a key, normally the **left mouse
button** — and while it is held a finger stays down on it. It does **not** hold the
**look** down: the lock is the only way into the look. The two are separate, so a layout
can fire without looking, and look without firing.

**The look** (`pov`, type 7) is the touch that looks around, and its key is the **mouse
movement** itself: the mouse moves it, with its own sensitivity per axis. When it reaches
the edge of its area it goes back to the middle, so the pan never stops. Going back means
the finger lifts and comes down again: the touch has to stay on the screen, and the game
reads a new touch as a new gesture, so the view does not jump when it does.

The pan area is the largest box around the anchor that still fits on the screen, so an
anchor in the middle of the screen can pan the whole screen.

**The look is the sight, and the sight is in the middle.** A new POV lands in the **middle**
of the screen and not at the bottom where every other new control goes, and the shipped
presets put it there too: it is the place the view is centred on, the way the middle of a
screen is where a gun's own sight is. The player drags it where they want it, and the pan
area is worked out from the anchor it has.

**The look is not drawn over the game.** It is the mouse's **movement** and not a key the
player presses, so there is nothing on the glass that says "press here" — and a round circle
in the middle of a game's art looks like a button that is not there. It is drawn in the
editor, where the player can move it, and nowhere else. Every other control is a key, and
a key is drawn. The rule is `OverlayModels.Controls.drawn()`, so it is a thing the host
suite can check.

**The free look is the look's twin, and it is the same in both ways** (2026-12-25). It is
the middle mouse button's look and not a key the player presses either, so it is not drawn
over the game, and a new one lands in the middle of the screen like the POV. The **aim** is
not one of them: it is a circle the player pushes the touch around in, and it is a real
control with a real place of its own.

**The board says the button.** A round on the editor's board carries the **key** it is
bound to — "F", "MOUSE_LEFT", "MOUSE_MOVE" — and not the control's name ("Fire", "Shoot",
"POV"): the board is where the keys are placed and the keys are read there, and the player
is the one pressing the key. A control with **several** keys says its name instead, because
it has no one button to show: the stick is four keys (W, A, S, D) and it says "Move". The
rule is `MapDocument.Binding.boardLabel()`.

**The look lock** (`free look`, type 9) is the engine's own *shooting mode*: one press engages
it and the next lets it go, so the view keeps following the mouse with nothing held down —
what a player wants when the game is played with one hand on the mouse. It is a look of
its own, with its own anchor and its own sensitivity, so a layout that has only a lock
still looks around. The engine keeps **one latch** for it: the press turns the look on and the
next press turns it off, and the release of the button is not the way out. (The port made it
a hold for a while — patch `0022` — and that was a reversal of Panda's own shape; it is a
toggle again since patch `0024`, and the latch is flipped **once per press**, so a layout
that gave one key two free looks still toggles once.) **The app gives the lock one key: the
middle mouse button**, and it is the middle button on every layout, moved there if the
layout had it anywhere else. The lock is the look's own property, not a control the player
has to add: a layout that made them add one first was how the look went missing.

**The zoom** (`zoom`, type 10) is the **right mouse button**: it taps a control the player
has placed on the screen, and it only answers **while the look is in force**.

### The mouse is the player's until the look is in force

**This is the rule, and it is the whole of it: outside the look, every mouse button is
the player's.** A click reaches the game as a tap, and the mapper's own bar stays
clickable. Before the rule, the left button was consumed by the map even with the look
off — the fire's binding made the button the map's — so with a layout armed the cursor
could not tap the screen at all.

**One button is the map's even while the look is off: the one that carries the lock.**
The lock is the middle button, and it is how the look is engaged. If the middle button
were released to the desktop too, the look could never be switched on, and the mouse
could never be captured — a deadlock. So the lock's button is the map's always, and every
other button is the player's until the look is in force.

The trade-off, stated plainly: outside the look the left button is a **tap**, not the
fire. That is the owner's rule and the only way a click can reach the game at all. The
fire is therefore available while the look is in force, which is where a shooter is
played. A player who wants to fire without looking binds the Fire to a keyboard key, or
to the palette's on-screen Fire, instead of to `MOUSE_LEFT`.

Only one pointer follows the mouse at a time: the look takes it while the look is down,
and the **aim** takes it otherwise. Outside the look, with no aim held, the mouse is the
player's: the cursor moves and the clicks land where they are aimed. Otherwise the touch
would move twice for every movement of the mouse.

The types are `7`, `8`, `9` and `10` in the type number, after the six the engine already
had: the POV, the shoot button, the look lock and the zoom. `MapDocument.TYPES` in the app
is the same list in the same order, and it is the one place that turns a name into a number.

The **`shoot` type (`8`) is exactly the `hold` type (`1`)** now. The number stays in the
wire format, so an old layout still parses, but it no longer holds the look down.

## Signing

The system build signs with the **platform key**, because the framework's calls are
behind a signature permission and only the platform certificate holds it. That key is
public and shared, which is fine for a system image and is exactly what a store refuses:
Google rejects uploads signed with the AOSP test keys, because anyone can sign one.

`./tools/build-keymapper-apk.sh --release` signs with a key of the developer's own, with
the APK Signature Scheme v1, v2 and v3 (a store's requirement; `verify` without
`--min-sdk-version 21` reports only v3, because the app's own minSdk of 31 does not need
the others). The keystore is created on first use **outside** the repository — it is a
key, and keys do not get committed — and `AOPC_KEYMAPPER_KEYSTORE` moves it.

The trade-off is not small and it is worth stating plainly: **a release copy is not the
mapper.** The framework calls are behind the platform signature, so a copy signed with a
developer's key is refused them, and the app says so on screen instead of pretending.
What a release copy still does is everything that needs no framework: the game list, the
presets, the layout editor.

## Traps

- **A C string that is not terminated is not a string.** The app's own native library writes
  the layout the engine reads, and it hands the text to the JVM with `NewStringUTF`, which
  reads until the NUL. The writer did not put one there: the buffer was `malloc`'d and the
  text written into it, and the byte after the last record was whatever the heap had. The
  engine counts the records and ignores what comes after, so the layout still worked — but
  the string that went to the framework carried uninitialised memory, and the app's own
  tests caught it. The writer now terminates the text, and the size it returns **includes**
  the NUL, so the caller cannot forget it. The host test writes into a buffer that is
  deliberately full of `x`: a zeroed buffer hides this, and that is why it hid for a while.
- **A test harness that is not in the build is not a test.** The `GamesManagerTest` module
  compiles its own copies of the classes under test, and `DricTest` and `DricMesaTest` have
  been in `tests/` since the drirc work — but `Dric` and `DricXml` were **not** in the
  module's `srcs`, so the harness could not have compiled. (Both are **gone** now, with the
  model itself: the drirc/Mesa agreement is the port level's own.) Nothing said so: the harness is
  not in `PRODUCT_PACKAGES`, so it is only built when somebody asks for it by name, and
  "the tests pass" was a thing nobody had checked. The host runner was the way it was
  checked, and the host runner carried its own list — which had them. Two lists, one of
  them right, and the wrong one is the one the build uses.
- **A short record is filled with the stack, not with the defaults.** The model's parser read a
  line's numbers into a `double f[16]` that was never initialised, and the fields past the
  numbers the line carried were assigned from it — so a record with three numbers got the
  previous line's leftovers. The engine refuses a layout whose **type** it does not know
  (`GameKeyMapper.cpp:789-792`), so one short line could take every control of the layout
  with it, and the garbage was different on every run. The array is zeroed now. The host
  test's first line is a full record **on purpose**: the short line is read into the same
  place in the same frame, so the test fails without the fix — reverting it fails four
  assertions.
- **A double cast to a long long is undefined behaviour.** `(long long)` of a value outside
  the range is not "a big number": on this compiler a sensitivity of 1e60 came back as
  **-9223372036854775808**, which is a number the engine reads and accepts. A value that is
  not a number is written as zero now, and one that does not fit an integer is written in the
  form that is defined for every finite double. The formatter also may not return a length
  longer than its buffer: `snprintf` returns what it *wanted* to write, and a caller that
  copies that many bytes reads past the end.
- **A number that the engine cannot use must not reach it.** The layout file can be a
  fetched catalog, and a catalog can carry anything: a sensitivity of 1e60 is an infinity,
  and a duration of a hundred thousand milliseconds is a swipe the engine would try to play
  in six thousand steps (`GameKeyMapper.cpp:1620`). The numbers a file brings are kept only
  if they are numbers, and only inside the range the app's own controls produce.
- **The type is never rewritten on the way in.** `migrate()` used to turn every "aim" into a
  "pov" as the layout was read, so a control the player had deliberately set up changed what
  it did after the next launch, and nothing on screen said so. Only the old *labels* are
  renamed now; a type is what the player chose, and the engine has a live "aim" of its own.
- **A diagnostic that draws what the engine does not use is worse than none.** The zone
  overlay drew every binding in the file — including the ones the engine refused and the
  four keys of a stick — at a radius the engine never sees, and the sensitivity readout
  measured the look against a number that never reached the engine. Both now use the
  engine's own numbers: `engineControls()` and `radiusFor(b)` for the zone, the pan room
  (`min(x, 1-x)`, the engine's own box) or the radius for the readout.
- **A refused lift is a frozen screen.** The dispatcher refuses an event when its own view of
  the stream does not match the event. A refused lift leaves the finger down in the game: the
  touch it is holding never ends, every touch after it is swallowed, and the screen stops
  answering. The mapper used to forget the lift — it dropped the pointer from its own view
  while the dispatcher kept the finger — and from then on the two views disagreed, so every
  later event was refused too and the mapper was dead for the rest of the game. A refused
  lift is now kept and tried again (20 ms, fifty times), a refused cancel is tried the same
  way, and a refused *press* is rolled back instead: nothing went down there, so nothing may
  stay down here.
- **A dialog raised from a Service needs an overlay window type.** `AlertDialog.show()` from
  a service has no window token and the dialog never appears. Every dialog in the overlay
  goes through `asOverlay()`, which sets `TYPE_APPLICATION_OVERLAY` first. The four that did
  not — the binding's key, its direction, its modifier — were the editor's control model
  quietly doing nothing.
- **An overlay over a game must not eat the game's touches.** A control window that sits
  where the engine injects takes the touch the engine just injected, and the game never sees
  it. Every window over a game is `FLAG_NOT_TOUCHABLE`; only the bar takes touches.
- **A notification that arrives while nobody is waiting is lost.** The mapper lets go of its
  fingers when the game loses the focus, and the thread that does it is woken by a notification.
  If the thread was busy at that moment, the notification went nowhere and the thread slept
  through the change — so the finger stayed down in a game that was no longer in front, the same
  frozen screen as a forgotten lift. A flag that goes up *before* the notification and is read
  *before* the thread sleeps closes that window.
- **A predicate wait swallows the notifications it does not want.** The timer's wait was given a
  predicate so the focus change could not be missed; a predicate wait returns only when the
  predicate is true, so the notification that scheduled a tap's lift was consumed and the lift
  never ran. The predicate has to cover every reason to wake up, or the wait has to stay plain.
- **A refused press must not be remembered.** The mapper records that a key is held and which
  bindings it fired. A press the dispatcher refused did none of that, so recording it makes the
  next press of that key a "repeat" of a press that never happened. The release still has to be
  consumed: the press was consumed, and the game must never see one half of a key.
- **The screen, not the window.** The service runs in the app's process, and the app's
  context is the freeform Game Manager window, so `getCurrentWindowMetrics()` reports
  that window (1382x777 on this device) while the engine injects at a fraction of the
  *display* (1920x1080). Every control would be placed in the wrong place, and the
  bottom of the screen would be unreachable. The app reads `Display.getRealMetrics()`.
  `Display.getMetrics()` is no good either: it reports the metrics adjusted for the
  calling app's configuration, which in desktop mode is the freeform window.
- **A warm cache hides a failure.** Clear the app's data before believing any
  rendering result, and treat a "fixed" result that was not re-measured cold as
  unproven.
- **A patch that adds a method is not evidence the method is reached.** Verify at
  runtime; `injected=0 dropped=0` means the injection path was never entered.
- **Never reconfigure the Mesa build dir by hand.** Not this feature, but the same
  trap: use the script.
- **The app's own log line is the diagnostic.** `AopcMapper: stats: armed=… enabled=…
  injected=… dropped=… lastMs=…` in logcat. It is logged only when a number changes,
  so an idle overlay is quiet and a key press is one line.
- **The image on the device can be older than the tree.** The HP laptop's image predated
  the drirc fix, so it still pinned Shadow Fight 2 to a GLSL version and its intro video
  was magenta — the tree was right and the device was not. When a file in `/system`
  disagrees with the repo, diff them before blaming the code.
- **Two halves of the port can be different ages.** "The framework rejected the map" on
  the HP laptop was the device still running the **Java** mapper from patch `0010`, which
  parses a JSON document, while the app was already speaking the flat spec of the
  **native** mapper. The error said `JSONException: Value AOPCKEYMAP1 … cannot be
  converted to JSONObject`, and the real cause was a version mismatch, not a busy
  engine. The hot swap pushes the framework, the services jar and the engine together
  for exactly this reason: half a port is worse than none.
- **A service does not get the app's theme.** The manifest's `android:theme` is the
  theme of the app's *activities*, and `Service.createServiceBaseContext` hands the
  service the **application** context, whose theme is the platform's default. So a
  dialog raised from the service never sees the app's `alertDialogTheme`: the key
  picker came up in the platform's light palette in the middle of the mapper's dark
  UI. The theme is **named** at the builder instead —
  `AlertDialog.Builder(this, R.style.Theme_GamesManager_Dialog)` — and every dialog in
  the service goes through one `dialogBuilder()`. Measured on the port: the picker is
  the app's own surface-container-high panel with on-surface text.

## What is still missing

- **An axis is not a key, so it has none of its own.** The engine packs an axis into a
  number of its own (`KEY_AXIS_BASE - 2*axis`, the sign in the low bit), and the picker lists
  the axes with the rest of the pad. What an axis cannot be is a **control of its own**: an
  axis is half of a stick, and the stick is the control.
- **A binding has one anchor.** A key that should tap in two places is two bindings with the
  same key, and the editor's "more positions" makes the second one — but the two are separate
  bindings, so they are edited and dragged separately.

Both of the two things this page used to call missing are in: a binding names the modifier
that has to be held for it, and the engine keeps every binding a keycode owns and fires all
of them, so one press can cover two places. The third is in too, and it is the one the
owner asked for: **the mouse is the player's until the look is in force** — a map that
binds a mouse button no longer takes the mouse away from the desktop.

**A tap's length is the player's now.** It was the one thing on this page that was missing and
that nobody could fix on the app's own: the engine held every tap for a fixed 40 ms, so a
"Length" row would have written a number the engine ignored. The engine reads the record's own
interval for a tap — the same number the rapid's gap and the swipe's length use — so the tap's
sheet carries a **Length** row with the engine's old 40 ms as its default, and the file carries
the number only when it is not that default. The engine's own suite has the test: a tap of a
thousand milliseconds is still down after three hundred, and comes up on its own.

**What is still missing** is the rest of the macro engine and Panda's **visual angle** —
the second look, where the pad turns the view as well as the stick. The **Multiply**, the
**Order**, the **recoil** and the **precise aim** are in the engine and in the picker: the
Multiply and the Order play a **timeline** (above), the recoil pulls the aim down while the
fire is held, and the precise aim halves the look while its key is down.

**The gamepad's axes drive a stick now.** A binding can be an **analog stick**: it names the
two axes it reads and the dead zone around the centre, and the vector the two make is the
stick's direction with its own strength — so a light push is a light push, and a stick pushed
diagonally has to travel further to leave the dead zone than one pushed straight. The dead
zone is **Panda's own number** — 0.18 inside and 1.0 outside, out of the v16 extraction — and
it is the player's to change, because the engine reads it from the record. The touch
**follows** the stick and does not slide to it: the slide smooths a jump from one arm of a
digital stick to the next, and every axis report would restart it, so the touch would spend
its life a slide behind the stick.

**The picker offers the axes a pad really has.** It offered six (`AXIS_X`, `AXIS_Y`,
`AXIS_RX`, `AXIS_RY` and the two triggers); a pad reports more than that, and the two it did
not offer are the **right stick** (`AXIS_Z`, `AXIS_RZ`) and the **hat** (`AXIS_HAT_X`,
`AXIS_HAT_Y`) — the little cross that is the dpad on a pad with no dpad buttons. All eight
are there now. The hat is the one difference in kind: Panda's own daemon turns the hat into
the four dpad keycodes, and the port reads it as the pair of axes it is, so a hat bound as a
stick gives the eight directions a hat has rather than four.
