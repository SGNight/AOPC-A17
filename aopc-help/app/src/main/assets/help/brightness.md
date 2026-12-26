## Where the slider is

Brightness is a slider at the **bottom of the Action Center** — the panel that opens from the system tray, under the quick-settings tiles. The volume panel opens from the sound button in the taskbar, and carries volume only.

## Why the slider used to stop at about a third

Every brightness control on the port used to refuse to go below roughly 30 % of the panel, and the screen stayed visibly bright at that point. Dragging to the far left moved the slider and darkened nothing.

The cause was neither the slider nor the panel. It was a number the framework keeps in a policy file: the **declared minimum brightness**, `0.035433073`. That number is Android's own stock setting of 10, read through the framework's scale for a value that runs from 1 to 255, so 9 divided by 254. It is a policy floor — the smallest brightness the framework is willing to hand out — and not a fact about your screen.

The display's backlight is your laptop's own panel, whose maximum is 400. The layer that writes the backlight turns the framework's number into a panel value through a curve, and at the declared minimum that curve handed the panel 130 out of 400. So the slider's left end was **32.6 % of the panel**.

Two things followed from that, and both matter:

- **The panel has no floor of its own.** The driver stored 0, 1, 50, 129, 130 and 200 without complaint, so the backlight can reach zero.
- **The framework does not clamp the virtual brightness.** `cmd display set-brightness 0.0` is accepted and the backlight goes to zero. The slider was the only thing holding the display up.

## What the port did about it

The floor is a framework policy number, so it is fixed where the framework reads it. The port's overlay lowers the declared minimum to `0.000833`, which is the value that puts the panel at **5 %**. The slider's position is then the backlight fraction, and the two agree:

- slider at 0 % → panel at 5 %
- slider at 50 % → panel at 25 %
- slider at 100 % → panel at 100 %

The shell had a bug of its own, in the same area. It remembered the slider's position as a number, then clamped that remembered number into the display's linear range of 0 to 1. A remembered position of 40000 came back as 1, so the slider started at the far left while the display was at its brightest. The remembered value is a gamma, and it is now clamped in the gamma space it lives in.

## What the slider cannot reach

The persisted brightness setting runs from 1 to 255 and maps onto 0 to 1, so the smallest value it can hold is 1, which is brightness 0. But the framework constrains the value it restores to the floor, so a machine parked at the floor comes back at the floor — 5 % of the panel — and not black. The darkest the slider can go is that 5 %.

## Two traps to keep in mind

- **The display's minimum is not the panel's.** It is a number in a policy file, and the curve in the backlight layer decides what it means on the wire.
- **The floor belongs to every brightness control**, including the platform's own row, because they all read the same framework number. Fixing it in the shell alone would have left the others where they were.

## Not yet

- The **image has not been rebuilt** with the new floor. The change is in the port's source, but a machine running the current image still carries the old declared minimum and its slider still stops at about a third. The number above is what the source now produces; measuring it on the device needs a rebuilt image.
- The platform's own brightness row was never seen on the device, so only the Action Center slider was measured.
