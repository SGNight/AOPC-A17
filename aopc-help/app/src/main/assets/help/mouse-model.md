## The look

The look is the control that turns mouse movement into camera movement. Its key is the mouse
itself, and it has a sensitivity of its own per axis.

The look is bounded. It pans inside the largest box around its anchor that still fits on the
screen, so an anchor in the middle of the screen can pan the whole screen. When the touch
reaches the edge of that area it goes back to the middle. Going back means the finger lifts
and comes down again, because the touch has to stay on the screen and the game reads a new
touch as a new gesture. Without the lift the view would jump.

The reference implementation this was modelled on does the same thing with the same shape: a
bounded area where the touch is released and pressed again at the boundary, so the pan never
stops and the game does not read the re-press as a jump.

## The look lock

The lock is the engine's own shooting mode. One press engages it and the next lets it go, so
the view keeps following the mouse with nothing held down. It is a look of its own, with its
own anchor and its own sensitivity, which means a layout with only a lock still looks around.

It is a latch. The release of the button is not the way out; the next press is. The middle
mouse button carries it on every layout.

## The fire

The fire is a binding like any other. You place it on the screen where the trigger should be
and bind it, normally to the left mouse button, and while it is held a finger stays down on
it.

The fire does not hold the look down. The lock is the only way into the look. The two are
separate on purpose, so a layout can fire without looking, and look without firing.

## The wheel

The wheel is a bindable key. It is not a special gesture with its own mode, and there is no
"hold a modifier and scroll" shortcut that does anything on its own. If you want the wheel to
zoom, bind the wheel to a zoom control and it zooms.

## The zoom

The zoom is the right mouse button. It taps a dedicated on-screen Zoom control that you place
where the scope or the zoom button belongs, and it only answers while the look is in force.

This is a deliberate difference from the reference app, whose zoom is a two-finger pinch
simulated by two keys. The port's owner chose a simpler control for the same job: the mouse
drives a control that would otherwise need two fingers, with one finger instead of two.

## The sensitivity model

A sensitivity is the number of screen pixels the touch moves for every mouse pixel the mouse
moves. 1.0 tracks one to one, 0.5 is half as fast.

There are two of them, one per axis, because a 16:9 desktop is not square: the same mouse
movement covers more of the screen vertically than horizontally, so one value cannot serve
both. The sliders run from 0.1 to 5.

A third number, the system sensitivity, multiplies both axes and runs from -10 to +5. Anegative value is an inverted look and not a mistake, so the sign is yours and it is kept.
What is capped is the size of the folded product, at5, so the engine can never receive a
number that would move the look twenty-five screen pixels per mouse pixel or run it backwards
at ten times the speed.

"Match the mouse" sets the two axis values from the display's own density per axis and the
mouse's density, which you tell it once. It is the sensitivity where the touch travels the
same physical distance the mouse did.

The sensitivity belongs to a control, and it is set on that control's own sheet. There is no
panel that sets every control's numbers at once.

## The global size slider

The options card carries a key size slider, 80 dp to 300 dp. It sets the size of every keythat has not been given one of its own. A key you resize by hand keeps its own size and
ignores the slider afterwards.

Two things to be honest about here:

- In this port the size is what the control is **drawn** at. The engine injects a point and
  does not use a radius for the size of a touch, so resizing a control changes what you see
  and nothing else. The stick's throw is untouched by all of it.
- In the reference app the size **is** the size of the touch, and its slider is a relative
  scale from 0.5 to 2.0 rather than a size in dp.

## Where the mouse's own settings live

The density and the inversion are **the mouse's**, not a game's, so they live in the
Game Manager's own preferences and not in a layout:

```
/data/data/com.aopc.keymapper/shared_prefs/games_manager.xml
```

The density is the one number the system cannot know: how many dots your mouse
counts in an inch. The overlay's **Mouse sensitivity** sheet sets it, and the
sheet's **Match the mouse** uses it to put the look where the mouse really is.

## The tap rule, and the games on the list

A game that expects a **touch** does not understand a mouse's click, and a game on
the port's identity list is exactly such a game. So the port delivers the click as
a tap **for the packages on that list, and only for them**: the same click, in the
same place, on the same game, is a tap while the switch is on and stays a click
while it is off.

The switch is turned from the Game Manager, on the game's own page, and it follows
the identity list: a package that is added to the list gets the rule, and a package
that is taken off it does not. The port's own measurement is the whole rule in one
line — the click on the game is a tap at the point where the click was made, and it
stays a click with the switch off.

## What is not settled

Stated plainly, because it is better to know than to discover:

- Whether holding the fire also holds the look could not be settled from the reference app's
  code. It does not matter here, because this engine holds the look down on its own while the
  fire is held.
- The recoil and the gyro sight were read but not implemented. The gyro cannot be
  implemented on this port at all: there is no gyroscope to read.
- The reference app's macro language was catalogued but not implemented.
- The reference app's runtime behaviour was never observed, so its feel, how far a mouse
  pixel moves the view, was never measured. The mechanism was measured; the feel was not.
