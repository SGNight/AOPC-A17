## How the hardware is read

AOPC runs Android 17 on a bare-metal x86_64 PC, so a USB keyboard and a USB mouse are ordinaryLinux input devices. Android's `EventHub` reads evdev directly. With `CONFIG_INPUT_EVDEV`,
`CONFIG_HID_GENERIC`, `CONFIG_USB_HID` and `CONFIG_I2C_HID` set, USB and built-in keyboards,
mice and touchpads work with no extra hardware layer at all. The kernel carries`CONFIG_HID_GENERIC`, `CONFIG_USB_HID` and `CONFIG_MOUSE_PS2`, and a generic key layout is
installed at `/system/usr/keylayout/Generic.kl`.

A touchpad counts as a mouse at the framework level, so it needs no separate handling.

## What the port adds on top

The Game Manager turns a keyboard key or a mouse button into a touch on the running game. The
work is done by a small C++ engine that sits inside the input stack of the framework itself, in
`libinputflinger`. A key press is consumed there, before it is queued, and the touch it becomes
is injected by the dispatcher directly. No key or mouse event passes through Java.

That is why the port's mouse model exists at all: a game wants touches, and a PC gives you
keys and a mouse.

## The mouse model

Four controls sit on the game screen, and each is bound to a physical input:

1. **Look** — the mouse movement itself. Moving the mouse pans the view.
2. **Fire** — normally the left mouse button. While it is held, a finger stays down on the
   control.
3. **Look lock** — the middle mouse button, on every layout. One press turns the look on, the
   next turns it off. It is a latch, not a hold.
4. **Zoom** — the right mouse button. It taps a dedicated on-screen Zoom control you place
   where the scope should be, and it answers only while the look is in force.

There is one rule worth remembering: outside the look, every mouse button is yours. A click
reaches the game as a tap and the mapper's own bar stays clickable. The one exception is the
middle button, because it carries the lock and the look could never be switched on otherwise.

## The movement key

The stick is WASD, and it is one control, not four. The four direction keys share one pointer,
one size and one throw, so they cannot drift apart.

The touch goes down at the centre of the stick, where your thumb is and where the game's own
joystick is, and travels out to the arm you pushed. The travel is eased and it happens in
10 ms steps, over 60 ms scaled by the distance, clamped between 10 and 120 ms. The diagonal
lands on the same circle as a straight push, so a diagonal is exactly as strong as a straight
one. Rolling from one direction to the next hands the touch over cleanly instead of fighting.

## How a game receives the input

A layout is only active while the focused window belongs to the game it was pushed for. When
focus moves elsewhere the mapper lets go of the fingers it is holding, so a game is never left
with a touch it never saw end of. HOME always disarms the mapping, in the engine: it is the
way out.

## The practical controls

- **Games run fullscreen and immersive.** The AOPC desktop presents apps in a freeform
  window, and a game that measures its own screen sees a different device in a 1612x907
  freeform window than in a 1920x1080 fullscreen one. Two runs are only comparable when both
  are fullscreen. The Game Manager's Fullscreen switch is per game and defaults to fullscreen.
- **Pointer acceleration and scrolling** live in the stock Settings app, under Mouse:
  Cursor acceleration, Cursor speed, Reverse scrolling, Controlled scrolling and Scrolling
  speed. They change the desktop cursor, not the game. The Game Manager's aim control reads
  the raw mouse delta, captured before the desktop's acceleration curve is applied, so a
  game's look follows the physical movement of the mouse and ignores that curve.
- **Keyboard shortcuts** follow PC convention: Alt+F4 closes the focused window, Escape
  leaves fullscreen and then acts as Back, Alt+Fn opens the console, and the Win key opens
  the app drawer.

> A game in a freeform window is not a broken game. It is a game measuring a different screen.
