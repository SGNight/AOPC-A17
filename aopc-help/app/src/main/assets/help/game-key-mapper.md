## What it is

The Game Manager is the app on the top level of the tree at `aopc-keymapper`, module
`GamesManager`, package `com.aopc.keymapper`. It turns a keyboard key or a mouse button into
a touch on the running game.

The app is three screens and a service. The screens are the library, one game's page, and
the layout editor. The service owns the live overlay over the game. The arithmetic lives in
the app's own small C library, so a change to the numbers does not cost an Android build.

The engine that does the actual work is not in the app. It is C++ inside the input stack of
the framework, and Java only pushes a layout, arms the mapper, switches it off and receives
the state the engine pushes back.

## Picking a game

The library is a grid of fixed-width tiles showing each app's icon, name, package and a
state chip. There is no search box; on a desktop with a handful of games in view, a search
field is a phone's answer to a question this screen does not have.

The list is split in two: games that are key-mapped, and games that are not. A catalogue may
carry hundreds of games, but the app only shows the games this device actually has. An entry
for a game that is not installed is dormant, and comes alive the moment the game is
installed.

## The two input profiles

Every game has two slots:

1. **desktop** — for a keyboard, a mouse and a touchpad.
2. **gamepad** — for a gamepad.

Which one is live is remembered per game, and a game with nothing chosen yet starts on
desktop. The two slots come from the preset catalogue, and the catalogue's `default` entry
stands in for any game with no entry of its own. That default carries eight working
controls: the WASD stick, F for attack, the mouse's fire, the look and the zoom.

A slot that no layer has resolves to an empty document, which the engine accepts, so Launch
refuses to arm it and says so rather than reporting a mapping that does nothing.

## The Fullscreen switch

The game page carries a Fullscreen and Window control, and the answer is remembered for that
game alone. A game with no stored value starts fullscreen.

The windowing mode alone is not enough. The launch is also pinned to the default display,
which is what takes the task out of the desktop's freeform desk. Without that, a launch that
asks for fullscreen still comes up in a freeform window.

## Launching from the app

Launch does three things: it arms the mapping, starts the overlay service, and launches the
game.

If the game is already running, it is brought to the front rather than started again. A
second instance would throw away the run that was already there, with its progress and its
download. The mapping is armed into the running game either way.

Launching also maps the game. The mapping is a file: `files/maps/<package>/<profile>.json`.
There is no membership list to keep in step, which is why the state chip and the file can
never disagree. A game with no mapping of its own shows a yellow "Add Keymapping" button in
place of the launch button, which writes the catalogue's document without starting anything.

Two things can go wrong here, and both say so on the screen under the button:

- If the framework refuses the layout, the game still starts. The line reads that the game
  started but the mapping is not on. A refused layout is a fact about the mapper, not about
  the game.
- The refusal is usually a stale engine. The framework says it does not know the layout
  version the app writes, and refuses every layout until the engine is rebuilt and pushed.

## The overlay over the game

While a game is in front, a small Material3 card is pinned to the top middle of the screen.
It carries the app's icon, a status dot, the status, an on and off switch, and five icon
buttons: Zone, a back arrow, Edit, hide, and stop.

- **Zone** draws the area every binding covers, with the key that owns it, over the game. It
  never eats a tap meant for the game.
- **The back arrow** sends a Back key to the game and closes nothing.
- **Hide** takes the keys and the bar away, for a game with its own HUD. A small handle stays
  in the bottom-left corner and brings them back. An overlay that cannot be brought back is
  a dead end.

A second window of its own carries a small card with two numbers: the game's frame rate and
the device's network rate. Each has its own switch, the card is draggable, and it goes down
when the last readout is off.

The **editor** opens as a full-screen overlay over the game: a board with one round key per
binding, the game's own controls as a catalogue of tiles, and the options card on the left.
The action comes first and the physical key second: a tile says what the control does, and
the key that fires it is chosen on that control's own sheet.

## The traps

- **A game must be fullscreen and immersive.** See the fullscreen rule above; a freeform
  window makes two runs incomparable.
- **HOME disarms the mapping.** It is the way out of the game, and a map does not outlive it.
- **"Remove Key Mapping" is not durable** for a game you launch. The file goes, and the next
  launch writes it again.
- **A release copy is not the mapper.** The framework calls sit behind a platform
  signature, so a copy signed with a developer's key is refused them, and the app says so
  instead of pretending. The mapper is the system build.
- **The mouse is yours until the look is in force.** A map that binds a mouse button no
  longer takes the mouse away from the desktop.
- **A click on a game on the identity list is a tap.** The port delivers it that way on
  purpose, because such a game expects a touch. The switch is on the game's own page.

## The files behind all this

A layout is a file, the identities are files, and the presets are a file. The
Game Manager section lists them one by one, with the commands to copy a layout out,
to put it back, and to check that the copy happened.
