# Panda Mouse Pro 16.2 compared with the AOPC key mapper

This page compares Panda Mouse Pro 16.2's keymaps with AOPC's key mapper
catalogue: what was adopted, what was rejected, and why. The Panda extraction
is at `/run/media/lenovo/Dev/panda_mouse/extraction-16.2`.

Panda publishes four keymaps; AOPC publishes thirteen games (fourteen layouts
including the default). The two catalogues use different models, so the
comparison covers inventories (which actions a game offers and on which key)
and positions, not two identical file formats. One layout was adopted (Free
Fire TH), one was rejected (CODM, which AOPC has no layout for), and Panda's
pointer speed was not copied because a phone's tuning does not fit a desktop.

## The two catalogues

| | Panda Mouse Pro 16.2 | AOPC catalogue |
|---|---|---|
| File | `keymaps/predefined-keymaps.json`, keymap version 17 | `aopc-keymapper/app/src/main/res/raw/keymaps.json` |
| Packages | 4: COD, Free Fire MAX, Free Fire TH, CODM | 13 layouts before (12 games and the default); 14 after (13 games and the default) |
| Modes | 3 for COD (BR, MJ, mini juego), 1 for each other package | One desktop slot and one gamepad slot per package |
| Model | A "type" (decompiled name: direction) with a key code, position and radius | A type with a key, position and size in dp |

Panda's mode list is the mode switched in its app; AOPC's catalogue has one
layout per package plus a gamepad slot.

## Comparison tool

`tools/keymapper/panda-compare.py` reads both catalogues and prints, per
package and mode:

- controls AOPC has and Panda's keymap lacks;
- controls Panda has and AOPC lacks;
- controls both have, with positions side by side as fractions of the screen;
- fields in Panda's model with no counterpart in AOPC's model, i.e. what AOPC
  cannot yet express.

```sh
P=/run/media/lenovo/Dev/panda_mouse/extraction-16.2/keymaps/predefined-keymaps.json
python3 tools/keymapper/panda-compare.py --panda $P
python3 tools/keymapper/panda-compare.py --panda $P --pkg com.activision.callofduty.shooter
python3 tools/keymapper/panda-compare.py --panda $P --json
```

The tool reads the published list, the app's cached copy
(`keymap_local_config_json.raw`) or a single keymap. It reads AOPC's catalogue
from the tree by default and reads the key-code and type tables from the
converter it compares against, so the two tools cannot drift. They previously
did: the comparison named Panda's sight an aim and compared it under a
secondary key, making AOPC's POV appear as "we have and Panda does not" in
every package. That is fixed; the counts below are from the fixed tool.

## Comparison results

| Package | AOPC desktop slot | Panda controls | In both |
|---|---|---|---|
| `com.activision.callofduty.shooter` | 16 bindings | 37 (BR) / 36 (MJ) / 31 (mini juego) | 14 / 13 / 14 |
| `com.dts.freefiremax` | 16 bindings | 29 | 13 |
| `com.dts.freefireth` | 21 bindings (new; package was not in the catalogue) | 24 | 21 |
| `com.garena.game.codm` | None; AOPC has no layout for the game | 21 | 0 |

The numbers come from `panda-compare.py --json`. The Free Fire TH row compares
Panda's layout with itself because that layout was copied from Panda; its 21
shared bindings show the copy is faithful, not that the two agree about the
game. The CODM row shows AOPC has no layout for the game, so none of Panda's 21
controls is present.

Panda's keymaps are denser: they bind every weapon slot and game action, while
AOPC binds the five controls a player actively uses (move, attack, shoot, look,
zoom) plus the game's extra actions.

Where the two agree, positions agree closely for movement and fire: AOPC's
`0.110 0.800` and `0.895 0.775`, Panda's `0.148 0.813` and `0.865 0.439` for
COD. Plain taps differ widely: Panda places them where the phone HUD puts them
(a radius of 0.0211 of the screen's long edge for every one), while AOPC
places them according to its desktop layout.

Positions are plain fractions of the display. The decompile confirms it:
`BaseView.ILl()` normalizes x by the display width and y by its height, and
`SGameKeyEventModel.ii1()` adds the mouse offset as a fraction of the window's
half-size. There is no rotation or aspect correction, so an imported position
is faithful even where Panda's published position looks odd on a 1920×1200
desktop.

## Fields AOPC's model cannot express

Panda's keymaps carry these; AOPC's model has no counterpart for any of them.
The comparison lists them per keymap:

- Recoil pattern: a list of stages, each with a duration and vertical and
  horizontal amount (`RecoilPattern` in the decompile). AOPC's engine has
  constant-rate recoil only.
- Gyroscope and macro language (timeline, run and order).
- Crosshair, visual angle, cursor and its click key.
- Compass dead zone, move interval, run key, "tap randomly", "random centre",
  "cancel opposite" and tilt angle.
- Fire hold time, drag mode and continuous mode.
- Sight secondary key, mouse polling rate, cursor mode and idle time.

Two are close to AOPC's model and were considered. Panda's fire hold time is
`totalTime`; the decompile shows `GameEventConvert.iLLLiIl1()` posts the lift
with `postDelayed(..., totalTime)` (default 50), so it is in milliseconds. It
is read only in Panda's timed-press mode (`operate & 2`), and every published
keymap is in hold mode where Panda ignores it. The `freefiremax` keymap's 2 ms
values are inert in Panda too.

## Adopted: Free Fire TH layout

`com.dts.freefireth` was not in AOPC's catalogue. It is now present with 21
bindings built from Panda's published keymap and named using AOPC's vocabulary:

- Movement: one joystick with four directions at `0.141 0.777`, drawn at 192 dp.
- Fire: `MOUSE_LEFT` at `0.724 0.933`, drawn at 144 dp.
- Look: `MOUSE_MOVE` at `0.620 0.620`, drawn at 128 dp.
- Zoom: `MOUSE_RIGHT` at `0.962 0.577`, drawn at 112 dp.
- Game actions: Reload (R), Crouch (CTRL), Jump (SPACE), Sprint (SHIFT),
  Interact (E), Weapon (slots 1/2/3), and six keys Panda binds without names
  (X, C, T, Q, the side mouse button and 4).

The layout matches the game HUD: stick bottom-left, fire bottom-right, zoom on
the right edge, weapon slots along the top-right.

## Rejected: CODM

`com.garena.game.codm` is not in AOPC's catalogue, and AOPC ships no layout for
it; the game falls back to the default layout. Panda's published CODM layout
was not taken: it places fire at the far-left edge (`0.074 0.460`) while weapon
slots sit along the bottom, which does not match the game HUD. A layout with
fire in the wrong place is worse than the generic fallback.

Existing AOPC layouts were left unchanged. They follow AOPC's conventions and
arrangement, and merging a phone layout's positions into a desktop layout would
produce a layout belonging to neither.

## Importer mapping

`tools/keymapper/panda-keymap.py` converts a Panda keymap into an AOPC layout:

- Panda mouse buttons use its own numbers (311..317); AOPC uses engine pseudo
  keys (-8..-1), so 311 becomes `MOUSE_LEFT`, and so on.
- Panda compass arms (types 1..4) are four keys around one point; AOPC converts
  them to a joystick: one control, four directions, one pointer.
- Panda sight (type 10) is mouse look, mapped to AOPC's POV. The sight's own
  key in Panda is its secondary key, which AOPC has no counterpart for.
- Panda fire (type 9) becomes shoot; zoom keys (36/37) become zoom.
- AOPC's sizes are used for known kinds (movement 192 dp, fire 144, look 128,
  zoom 112, plain key 100). Panda's radius is a fraction of the screen's long
  edge and every plain control in a keymap shares it, so it adds nothing over
  AOPC's sizes.
- The middle mouse button is AOPC's look lock and is injected by the app, so a
  keymap binding it is left alone.
- Desktop keys are never bound: the mapper consumes keys it has bindings for,
  and ESC, TAB and CAPS_LOCK belong to the desktop.
- Every dropped field is reported on stderr, never silently dropped.

## Pointer speed is not sensitivity

Panda's per-mode sensitivity is an offset on the system pointer speed (-10..+5),
converted with `2^(offset/4)`. The importer reproduces that faithfully
(`panda_multiplier()`) and prints a note on stderr.

The shipped catalogue does not copy it. Panda's values are tuned for a 6.1"
1080p phone panel and touch input; the same look is sluggish on a 1920×1200
desktop. AOPC has a locally correct value: physical match, matching display
density to the mouse's own, available as a button ("Match the mouse"). The
catalogue leaves look at the machine default, which is physical match: ×0.20
on AOPC (161.48 dpi over an 800 dpi mouse), measured on the system. See
[mouse sensitivity §9](32-the-mouse-sensitivity-and-the-shoot-key.md).

## Published keymaps unchanged between v16 and 16.2

For all four packages, the published keymaps are identical between v16 and
16.2. The app's cached copy changed, in the opposite direction: in v16 the
app's copy was newer, keymap version 19 with the radius recomputed for that
screen (`0.0205` against published `0.0211`), and with the fire recoil pattern
(the fifteen stages the app writes) present in the cached copy but not the
published keymap. The 16.2 cached copy matches the published keymap again:
version 17, published radius, no recoil pattern. The recoil pattern AOPC cannot
express is real, and the evidence is in the older extraction.

## Limitations

- The new entry is Panda's published layout: community data, not measured on
  hardware. It is the closest available layout for that game, but still another
  phone layout.
- Nothing was measured in a game: the key mapper's Angry Birds 2 test has no
  Panda keymap, so AOPC's own layout was used for measurement.
- The comparison covers inventories and positions. Two catalogues in different
  models cannot be diffed field by field; the tool reports fields without a
  counterpart.
- AOPC's model cannot express the recoil pattern, gyroscope, macro language,
  crosshair, visual angle, cursor or compass settings.
- The imported layout is not in the image: the catalogue ships in the APK, so
  the image needs `./build.sh android`. The app-only build
  (`tools/build-keymapper-apk.sh`) does carry it and was used for the check.
