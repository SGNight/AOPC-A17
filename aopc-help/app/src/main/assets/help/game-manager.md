## What it is

The Game Manager is the app that maps the keyboard and the mouse onto a game, arms
the identity, and starts the game the way it should be played. It is in the app
drawer under its own name, and it is a **system app**: it is signed with the
platform's own key, and the framework only talks to the system build.

The app is the player's half of an arrangement with two halves. The player half is
the app: it chooses the game, draws the layout, and asks the framework to arm it.
The privileged half is the port's control daemon, which runs as root and does the
two things an app cannot do for itself — erasing another app's data, and closing
another app's process.

The work itself is not in the app. It is in the framework's own input stack, and the
app only pushes a layout into it and receives the state back.

## The screens

- **The library** — the list of the games on this device, split into the ones that
  are mapped and the ones that are not. Each tile carries the game's icon, its name
  and a state chip.
- **The game's page** — the two input profiles, the Fullscreen switch, the
  **Enable/Disable AOPC-Spoof** switch, the **Erase the game's data before the
  launch** switch, and the **Launch** button.
- **The editor** — the full-screen board where the keys are placed, opened over the
  running game.
- **The Device Manager** — the page that shows the port's identity and changes it.
  It is under **More** in the library's menu.

A small status strip sits at the **top left** of the library, on one line with the
**Device Manager** button at the top right. The strip carries three chips: whether
the mapper is armed and how many events it has sent, whether the control daemon is
running, and which catalogue of presets is in force. When the daemon is down there
is a **Restart daemon** button under the strip.

## Launching a game

**Launch** does three things, in this order: it arms the layout, it starts the
overlay service, and it starts the game.

If the game is **already running**, it is brought to the front rather than started
again. A second instance would throw away the run that was already there, with its
progress and its download. The layout is armed into the running game either way.

The launch is also pinned to the default display and to fullscreen, which is what
takes the task out of the desktop's freeform window. A game in a window measures a
different machine than the same game full screen.

Two failures say themselves on the screen under the button:

- **The framework refused the layout.** The game still starts; the line says the
  game started and the mapping is not on. A refused layout is a fact about the
  mapper, not about the game.
- **This copy is not signed with the platform key.** The framework will not map for
  it, and the app says so instead of pretending. The mapper is the system build.

## The identity switch

The **Enable/Disable AOPC-Spoof** switch on a game's page turns the identity on and
off for that game. It writes the package into the port's list of the packages that
carry the identity, through the control daemon.

The identity is delivered **when the process is created**, so the switch is in force
at the **next launch** of the game, not at the next reboot of the device. A game that
is running when you turn it on is closed by the system, so that it comes back with
the identity on.

The switch is off by default for a game that is not on the list, and a game that is
not on the list is not spoofed at all.

## The overlay

While a game is in front, a small bar is pinned to the top of the screen. It
carries the game's icon, a status dot, an on and off switch, and five buttons:
**Zone**, a back arrow, **Edit**, **Hide**, and **Stop**.

- **Zone** draws the area every binding covers, with the key that owns it, over the
  game. It never eats a tap meant for the game.
- **The back arrow** sends a Back key to the game and closes nothing.
- **Hide** takes the keys and the bar away, for a game with its own HUD. A small
  handle stays in the corner and brings them back.

A second, small card carries the game's frame rate and the device's network rate,
each with its own switch.

> **HOME disarms the mapping.** It is the way out of the game, and a layout does not
> outlive it.

## The traps

- **A release copy is not the mapper.** The framework's calls are behind a platform
  signature, so a copy signed with another key is refused them.
- **The mouse is yours until the look is in force.** A layout that binds a mouse
  button no longer takes the mouse away from the desktop.
- **The editor's window cannot take the keyboard** while it is open, unless you are
  searching in it. The editor's window is deliberately not focusable, so the game
  keeps the keyboard; the search takes the focus for as long as it lasts.
- **The overlay's own crash leaves a trace** in the app's own file,
  `files/mapper-crash.log`, as well as in the log.

## Where its files are

Everything the app owns is under its own directory, and the next article lists it
file by file, with the commands to back a layout up and to put it back.