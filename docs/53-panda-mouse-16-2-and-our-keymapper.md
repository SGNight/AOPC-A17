# Panda Mouse Pro 16.2, and our key mapper

**What this page is.** The owner's ask: *check this updated panda mouse extraction and
compare the keymaps of our keymapper with it and optimize it to make our better*. This is
the comparison, what was taken from it, what was not, and why. The extraction is
`/run/media/lenovo/Dev/panda_mouse/extraction-16.2`.

The short answer: **Panda publishes four keymaps and we publish thirteen games** (fourteen
layouts, the default one beside them), and the two models are not the same model -- so the
comparison is of *inventories* (which actions a game offers, and on which key) and of
*places*, not of two files. One layout was taken (Free Fire TH), one was **not** taken
(CODM -- the port has no layout for that game at all), and the pointer speed Panda
publishes was **not** copied, because a phone's tuning is not a desktop's tuning.

## The two catalogues

| | Panda Mouse Pro 16.2 | the port's own catalogue |
|---|---|---|
| file | `keymaps/predefined-keymaps.json`, keymap version 17 | `aopc-keymapper/app/src/main/res/raw/keymaps.json` |
| packages | 4 -- COD, Free Fire MAX, Free Fire TH, CODM | 13 layouts before this round (12 games and the default), **14** after (13 games and the default) |
| modes | 3 for COD (BR, MJ, mini juego), 1 for each of the others | one desktop slot and one gamepad slot per package |
| model | a "type" (the decompiled name is *direction*) with a key code, a place and a radius | a type with a key, a place and a size in dp |

Panda's mode list is the mode the player switches between in the app; our catalogue has
one layout per package and the gamepad slot beside it.

## The comparison is a tool, not a page of prose

`tools/keymapper/panda-compare.py` reads both catalogues and prints, per package and per
mode:

* the controls **we have and Panda's keymap does not**,
* the controls **Panda has and we do not**,
* the controls **both have**, with the two places side by side (both as fractions of the
  screen),
* and the **fields of Panda's model that the port's model has no counterpart for** -- the
  list of what the port cannot express yet.

```sh
P=/run/media/lenovo/Dev/panda_mouse/extraction-16.2/keymaps/predefined-keymaps.json
python3 tools/keymapper/panda-compare.py --panda $P
python3 tools/keymapper/panda-compare.py --panda $P --pkg com.activision.callofduty.shooter
python3 tools/keymapper/panda-compare.py --panda $P --json
```

The tool reads the published list, the app's own device-cached copy
(`keymap_local_config_json.raw`), or a single keymap. It reads the port's catalogue from
the tree by default, and it reads the key-code table **and the type table** out of the
converter it compares against, so the two tools cannot drift apart. (They had: the
comparison called Panda's sight an *aim* and compared it under its own secondary key, so
the port's POV came out as "we have and Panda does not" in every single package. That is
fixed, and the counts above are the counts the fixed tool prints.)

## What the comparison says

| package | our desktop slot | Panda's controls | in both |
|---|---|---|---|
| `com.activision.callofduty.shooter` | 16 bindings | 37 (BR) / 36 (MJ) / 31 (mini juego) | 14 / 13 / 14 |
| `com.dts.freefiremax` | 16 bindings | 29 | 13 |
| `com.dts.freefireth` | **21 bindings** (new -- the package was not in the catalogue) | 24 | 21 |
| `com.garena.game.codm` | **none -- the port has no layout for that game** | 21 | 0 |

The numbers are the tool's own (`panda-compare.py --json`), and they are the numbers
this page quotes. The **Free Fire TH** row is a comparison of Panda's layout with
*itself*: that layout was taken from Panda in this round, so its 21 in both are the 21
bindings that came from there -- it is not evidence that the two agree about a game, only
that the copy is faithful. The **CODM** row is the other end: the port has no layout for
that game, so nothing of Panda's 21 controls is in ours.

Panda's keymaps are **denser**: they bind every weapon slot and every action of the
game, where ours bind the five controls a player actually moves (move, attack, shoot,
look, zoom) and the game's own extra actions.

Where the two agree, the *places* agree closely for the movement control and the fire
(ours `0.110 0.800` and `0.895 0.775`, Panda's `0.148 0.813` and `0.865 0.439` for COD),
and they differ widely for the plain taps: Panda puts them wherever the phone's HUD put
them (a radius of 0.0211 of the screen's long edge for every one of them), ours puts them
where the desktop's own layout puts them.

**The places are plain fractions of the display.** That is not a guess: the decompile says
so. `BaseView.ILl()` normalises x by the display's **width** and y by its **height**, and
`SGameKeyEventModel.ii1()` adds the mouse's offset as a fraction of the window's half-size.
**No rotation and no aspect correction** -- so an imported place is faithful, even where
Panda's own published place looks odd on a 1920x1200 desktop.

## What the port's model cannot express yet

Panda's keymaps carry these, and the port has no counterpart for any of them. The
comparison lists them per keymap, so the list is a *to-do* and not a claim:

* the **recoil pattern** -- a list of stages, each with a duration, a vertical and a
  horizontal amount (`RecoilPattern` in the decompile). The port's engine has a
  **constant-rate** recoil.
* the **gyro** and the **macro language** (the timeline, the run and the order).
* the **crosshair**, the **visual angle**, the **cursor** and its click key.
* the **compass's** dead zone, its move interval, its run key, "tap randomly", "random
  centre", "cancel opposite" and its tilt angle.
* the **fire's** hold time, its drag mode and its continuous mode.
* the **sight's** secondary key, its mouse polling rate, its cursor mode and its idle time.

Two of these are close to the port and were considered: the fire's **hold time** is Panda's
`totalTime`, and the decompile settles it -- `GameEventConvert.iLLLiIl1()` posts the lift
with `postDelayed(..., totalTime)` (default 50), so it is **milliseconds** -- but it is
read **only** in Panda's timed-press mode (`operate & 2`), and every published keymap is in
hold mode, where Panda ignores it. The freefiremax keymap's 2 ms values are inert in Panda
too.

## What was taken: the Free Fire TH layout

`com.dts.freefireth` was **not** in our catalogue. It is now, with **21 bindings** built
from Panda's own published keymap and named with the port's vocabulary:

* the **movement** -- one joystick with four directions at `0.141 0.777`, drawn at 192 dp;
* the **fire** on `MOUSE_LEFT` at `0.724 0.933`, drawn at 144 dp;
* the **look** on `MOUSE_MOVE` at `0.620 0.620`, drawn at 128 dp;
* the **zoom** on `MOUSE_RIGHT` at `0.962 0.577`, drawn at 112 dp;
* and the game's own actions: **Reload** (R), **Crouch** (CTRL), **Jump** (SPACE),
  **Sprint** (SHIFT), **Interact** (E), **Weapon** (the three slots 1/2/3), and the six
  keys Panda binds with no name of its own (X, C, T, Q, the side mouse button and 4).

The layout is coherent for the game's HUD: the stick bottom-left, the fire bottom-right,
the zoom on the right edge and the weapon slots along the top-right.

## What was not taken: CODM

`com.garena.game.codm` is **not** in our catalogue: the port ships no layout for that
game, and a game it has no layout for falls back to the port's default one. Panda's
published layout for it was **not** taken either: it puts the fire at the far-left edge
(`0.074 0.460`) while its weapon slots sit along the bottom, which does not match the
game's HUD. A layout with the fire in the wrong place is worse than the generic one the
game falls back to.

**Our existing layouts were left alone.** They follow the port's conventions and the
owner's arrangement, and merging a phone layout's places into a desktop layout would
produce a layout belonging to neither.

## The importer is a mapping, not a copy

`tools/keymapper/panda-keymap.py` converts a Panda keymap into a port layout:

* Panda's mouse buttons are its own numbers (311..317); ours are the engine's pseudo keys
  (-8..-1), so 311 becomes `MOUSE_LEFT` and so on.
* Panda's compass arms (types 1..4) are four keys around one point, and they are a
  **joystick** here: one control, four directions, one pointer.
* Panda's sight (type 10) is the mouse's own look, and it is the port's **POV**; its own
  key on the sight is its *secondary* key, and the port has no counterpart for it.
* Panda's fire (type 9) is the port's shoot; its zoom keys (36/37) are the port's zoom.
* the port's own sizes are used for the kinds the port knows (movement 192 dp, fire 144,
  look 128, zoom 112, a plain key 100): Panda's radius is a fraction of the screen's long
  edge and **every** plain control in a keymap shares it, so it carries nothing the
  port's own sizes do not say better.
* the **middle mouse button** is the port's look lock and the app injects it, so a keymap
  that binds it is left alone.
* the **desktop's own keys are never bound**: the mapper eats a key it has a binding for,
  and ESC, TAB and CAPS_LOCK belong to the desktop.
* every dropped field is **reported on stderr**, never dropped silently.

## The pointer speed is not the sensitivity

Panda's per-mode sensitivity is an offset on the **system's pointer speed** (-10..+5), and
Panda converts it with its own curve, `2^(offset/4)`. The importer carries that faithfully
-- `panda_multiplier()` -- and then says so on stderr.

The **shipped catalogue does not copy it**. Panda's numbers are a phone's tuning: a look
that is right for a 6.1" 1080p panel with a phone's touch is sluggish on a 1920x1200
desktop, and the port has a number that is right *here* -- the **physical match**, the
display's own density against the mouse's own, which the port has had as a button
("Match the mouse") all along. So the catalogue leaves the look to the machine's default,
and the default is the physical match: **×0.20** on this port (161.48 dpi over an 800 dpi
mouse), measured on the device. That is
[32 -- the mouse sensitivity §9](32-the-mouse-sensitivity-and-the-shoot-key.md).

## The published keymaps did not change between v16 and 16.2

Control for control, for all four packages, the published keymaps are **identical**. The
**device-cached** copy is what moved, and it moved the other way: in **v16** the app's own
copy was the newer one -- keymap version **19**, the radius recomputed for that device's
own screen (`0.0205` against the published `0.0211`), and the fire's **recoil pattern**
-- the fifteen stages the app itself writes -- in it and not in the published keymap. The
**16.2** copy is the published keymap again: version **17**, the published radius, and no
recoil pattern. So the recoil pattern the port cannot express is real, and its evidence is
in the **older** extraction.

## What is not claimed

* The new entry is **Panda's published layout**: community data, and **not measured on a
  device**. It is the closest thing to a measured layout the port has for that game, and
  it is still somebody else's phone layout.
* Nothing here was **measured in a game**: the port's Angry Birds 2 has no Panda keymap,
  and the port's own layout was used for the measurement instead.
* The comparison is of **inventories and places**. Two catalogues in different models
  cannot be diffed field by field, and the tool says which fields have no counterpart
  instead of pretending they match.
* The port's model **cannot express** the recoil pattern, the gyro, the macro language,
  the crosshair, the visual angle, the cursor or the compass's own settings. Those are the
  gaps, not the wins.
* The **imported layout is not in the image**: the catalogue travels in the APK, so it
  needs `./build.sh android` -- the app-only build (`tools/build-keymapper-apk.sh`) does
  carry it, and the app-only path is what was used for the check.