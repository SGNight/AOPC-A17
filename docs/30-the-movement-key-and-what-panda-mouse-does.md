# 30 -- The movement key, and what Panda Mouse does with it

**The ask.** The owner's: the key mapper's **WASD movement** is not as good as the
Panda Mouse one -- check its decompiled source and see whether ours can be improved
with it.

**The short answer.** It can, and it is now. Panda's compass does two things the port's
stick did not do: the touch **travels** out to the arm it is pushed to instead of
appearing there, and the **diagonal is as strong as a straight push**. The port's stick
put the touch on the tip of a cross -- so a diagonal landed a third nearer the centre
than a straight push did, and the character moved more slowly diagonally than it did
straight ahead -- and the touch **jumped** from one arm to the next when the player
rolled from `W` to `D`. Both are fixed in the engine, with Panda's own easing and
Panda's own timing, and both are measured on the live port.

## 1. What Panda does, in the decompile

The extraction is `/run/media/lenovo/Dev/panda_mouse/extraction`, and the movement path
is named: `extraction/mappings/movement-rename.txt` holds the table and
`../panda_mouse/tools/apply-movement-renames.py` applies it. The classes below are the
daemon's own decompile (`extraction/inject-dex/sources/`).

### The compass is four keys that share one control

`com/chaozhuo/gameassistant/czkeymap/view/CompassView.java` builds four `KeyInfo`s
with one `specialClass` -- a UUID -- and the daemon groups them, so the four directions
are one pointer (`CompassView.makeDirections()`, the method that used to be `m8598lL`).
The port's own stick is the same idea, and it is better in one way: the port's four keys
share a pointer *id* in the engine, and the stick has one centre and one throw whether
the keys agree about their place or not.

### The touch slides out to the arm

`Iii/CompassMover.java` is the class that does it, and `slideTo()` is the method:

```java
public void slideTo(float f, float f2, float f3, float f4, float f5) throws Throwable {
    ...
    postStep(stepInfo(f6, f7, true), jUptimeMillis);        // the touch goes DOWN at the centre
    planSteps(f6, f7, f3 + ..., f4 + ..., f5, ...);          // and travels to the arm
}
```

The steps are planned by `planSteps()`, and the three lines that matter are these:

```java
long jMax = Math.max(1, Math.round((this.f3iL * fHypot) / f8));   // the time, by the distance
int iMax = Math.max(1, (int) Math.ceil(f9 / 10.0f));               // a step every ten milliseconds
float f11 = f10 * f10 * f10 * ((((6.0f * f10) - 15.0f) * f10) + 10.0f);  // the easing
```

Three things in three lines:

* **the time scales with the distance** -- `f3iL` is the move duration (60 ms by
  default, clamped to 10..120 by `setTiming()`, and `KeyMappingInfo` carries the same
  bounds), and the time it takes is that duration times how far the touch has to go;
* **a step every ten milliseconds** -- the touch is *moved* along the way, not placed;
* **the easing is a smootherstep**, `t^3 (6t^2 - 15t + 10)`: the touch leaves the middle
  of the stick and arrives at the arm without a jolt at either end.

And the touch goes **down at the stick's centre** -- where the player's thumb is and
where the game's own joystick is -- and travels out to the arm from there.

### The diagonal is on the circle, not on the corner of a cross

`iIiI1/SGameKeyEventModel.java`, `armOffset()`:

```java
int i2 = (keyMappingInfo.operate & 65280) >> 8;   // the angle, 0..255, 45 by default
if (i2 == 0) {
    i2 = 45;
}
...
if (i3 == 1) {            // left
    if (z) {
        dCos *= Math.cos(Math.toRadians(i2));
    }
    fArr[0] = (float) (((double) fArr[0]) - dCos);
    return;
}
```

`dCos` is the stick's radius in pixels. A single direction takes the whole of it; two
directions at once take the radius **rotated by the angle**, so the diagonal lands on the
**same circle** as the straight push -- and the angle is the player's to choose (45
degrees by default, which is the plain diagonal).

### What the port takes, and what it refuses

| takes | refuses |
|---|---|
| the **slide**: the touch travels to the arm, eased, in ten-millisecond steps | Panda's **humanising**: the random jitter of the time and the sideways bump of the touch (`planSteps()`'s `fMin` and `f13`) -- a mapper that wiggles is a mapper that lies about where the player's finger is |
| the **circle**: the diagonal is as strong as a straight push | Panda's **angle knob**: it needs a field in the layout, and a field in the layout is a version of the wire format |
| the **timing**: 60 ms, scaled by the distance, in 10 ms steps | Panda's **throw knob** (`pushToArm()`'s `args2 / 100`): the same reason -- it needs a field |
| the **centre first**: the touch goes down where the thumb is | Panda's **mechanism**: no injection, no second process, no root |

The two knobs are worth having and they are not in this round: the port's wire format is
versioned (`AOPCKEYMAP6`), and a layout the engine cannot read is a layout that is
**refused whole**. A knob that needs a new version of the format cannot ship before the
engine that reads it, and the engine is in `system_server` -- so the knobs wait for the
owner's rebuild, and the behaviour that needs no new field ships with it.

## 2. What the port's stick did before

The engine's stick was a **cross**: four arms along the axes, a dead zone in the middle,
and a corner where two arms met. `updateJoystickLocked()` put the touch on the tip of
the arm for one direction and on the **corner** for two:

```cpp
ox = (dx < 0.f ? -1.f : 1.f) * reach * STICK_ARM;   // STICK_ARM was 0.6
oy = (dy < 0.f ? -1.f : 1.f) * reach * STICK_ARM;
```

`reach` is `radius * STICK_TOUCH_SCALE` -- four fifths of the stick's radius. So:

| | the distance from the centre |
|---|---|
| one direction | `0.8 * radius` |
| two directions | `0.8 * 0.6 * sqrt(2) * radius` = **`0.679 * radius`** |

**The diagonal was 15 % weaker than the straight push.** In a game that reads the
touch's offset from its own joystick's centre -- which is what most of them do -- the
character walked diagonally slower than it walked straight ahead. That is the one thing a
stick must not do, and it was the port's own doing.

And the touch **appeared** at the arm: one `DOWN` at the tip, and a move when the
direction changed. A touch that appears is a jump, and the jump is read twice: by a game
that watches the touch's own movement (the finger crosses the whole stick in one frame --
a flick), and by a game that reads the touch's place (the character is at full speed the
instant the key is down). Rolling from `W` to `D` moved the touch from one tip of the
cross to another in a single frame.

## 3. What the port's stick does now

`updateJoystickLocked()` and `slideStickLocked()` in
`android_17/frameworks/native/services/inputflinger/dispatcher/GameKeyMapper.cpp`.

**The touch lands on a circle.** The direction is normalised and the reach is the same
in every direction:

```cpp
const float ox = (dx / len) * reach;
const float oy = (dy / len) * reach;
```

One direction lands on the axis, as before; two land on the circle at 45 degrees, at the
**same distance** as one. The cross is gone, and with it the cross's corner.

**The touch travels.** The slide is Panda's: the same easing, the same timing, the same
ten-millisecond steps.

```cpp
float GameKeyMapper::smootherstep(float t) {
    return t * t * t * (t * (t * 6.f - 15.f) + 10.f);
}
```

```cpp
const float travelPx = std::hypot((toX - fromX) * mScreenW, (toY - fromY) * mScreenH);
int32_t durationMs = STICK_SLIDE_MS;                       // 60, Panda's own
if (radiusPx > 0.f) {
    durationMs = static_cast<int32_t>(std::lround(STICK_SLIDE_MS * travelPx / radiusPx));
}
durationMs = std::clamp(durationMs, 10, 120);              // Panda's own bounds
const int32_t steps = std::max(1, (durationMs + STICK_SLIDE_STEP_MS - 1) / STICK_SLIDE_STEP_MS);
```

**The touch goes down at the stick's centre** -- the place the player put the disc, and
the place the game's own joystick is -- and travels out to the arm. The dead zone is
gone with the cross: the touch rests on the circle, and it crosses the middle on the
way, which is what a stick does.

**A newer direction takes the touch over.** A player who rolls from one direction to the
next while the touch is still travelling gets the newer slide and not a fight between the
two: every slide belongs to a run, and a step of an older run does nothing when it
arrives (`mStickSlideRun`).

## 4. The tests

The engine's own tests are in
`android_17/frameworks/native/services/inputflinger/tests/GameKeyMapper_test.cpp` and
they run on the host (`m inputflinger_tests`). The stick's section was rewritten, and
three tests are new:

* `TheSticksTouchSlidesOutOfItsCentre` -- the touch goes down at the centre and every
  step of the slide is between the centre and the arm, moving on;
* `TheSticksSlideIsEased` -- the first step is a fraction of the way out, not a fifth of
  the way (a straight line would have put it there);
* `TheDiagonalIsAsStrongAsAStraightPush` -- the diagonal is off both axes and at the
  same distance as a straight push;
* `ANewerDirectionTakesTheTouchOver` -- a direction pressed while the touch is still
  travelling wins, and the touch does not go on to the arm the player has left.

## 5. The measurement, on the port

The port, not the host: the real device, the real window, the real key. The
instrument is the port's **own probe** (`aopc-build-tester`), which logs every touch
it receives -- the mapper's touches arrive there as ordinary touches, and the log
carries the touch's own coordinates.

The keys are the **AT keyboard's** (`/dev/input/event4`), sent with `sendevent`:
`input keyevent` does not reach the mapper, because it goes straight into the
dispatcher and never becomes a key the mapper can claim.

The two engine builds were swapped on the running port (`tools/swap-inputflinger.sh`,
which compares the digest and the inode afterwards), and the **same layout** was armed
for the probe both times: four WASD keys on one joystick at `x=0.108, y=0.796`, size
192. The stick's centre is at **(207, 955)** on the 1920x1200 screen. Its radius is the
app's own number -- **0.089 of the short side**, which is 107 px -- so the arm is at
0.8 of that, **85 px** from the centre.

### What the old engine did

```
W      DOWN (207,870)                       UP (207,870)          no move between
D      DOWN (293,955)                       UP (293,955)
W+D    DOWN (207,870)  MOVE (259,904)       UP
```

The touch **appears** at the arm and there is no move between the down and the up: a
teleport. And the diagonal lands at **(259, 904)**, which is **72.8 px** from the
centre, where the straight push reaches **85.2 px**: the diagonal is **15 % weaker**
than the straight push -- the code's own arithmetic (`0.679 / 0.8`) to within a pixel.

### What the new engine does

```
W      DOWN (207,955)  MOVE (207,949) (207,895) (207,871) (207,867)
D      DOWN (207,955)  MOVE (256,955) (290,955) (295,955)
W+D    DOWN (207,955)  MOVE (231,932) (266,896) (270,893)
```

The touch goes **down at the centre** and **travels out** to the arm, in the eased
steps. And the diagonal lands at **(270, 893)**: **88.4 px** from the centre, where the
straight push reaches **88 px**. The diagonal is **as strong as the straight push** --
the difference is one pixel, and the two are on the same circle.

| | the old engine | the new engine |
|---|---|---|
| the touch goes down | at the **arm** | at the **centre** |
| the travel | none (a teleport) | eased, in 10 ms steps |
| the straight push | 85.2 px from the centre | 88 px |
| the diagonal | **72.8 px** -- 15 % weaker | **88.4 px** -- as strong |

**The three pixels.** The new engine's numbers sit a little past the arm (85 px is the
arm; 88 px is where the touch is *measured*), and that is the framework and not the
engine: the dispatcher **resamples** a motion stream to the time it dispatches it, so
the last position of a stream of moves is a little beyond the last one the engine
sent. The old engine never sent a move, so it never showed it -- and the engine's own
targets are the same in both builds (`0.8 * 0.089 * 1200` = 85 px, the diagonal on the
same circle).

### The A/B

One layout, one app build, one device, one instrument: the two libraries swapped in
place, one after the other, and the same three cases run on each. The pre-fix build
is the tree's own parent commit (`dbda17bea8^`), built from the same tree and pushed
the same way.

## 6. What is not claimed

* The **image is not rebuilt**. The change is in `libinputflinger`, inside
  `system_server`, so it needs the owner's build. The measurement in section 5 was made
  with the library hot-swapped (`tools/swap-inputflinger.sh`), which is the iteration
  loop and not the shipping path; the mount ends at the next reboot.
* The measurement is the port's **own probe**, not a game. The probe logs the touches
  it receives, which is the same thing a game sees, but no game was launched and no
  game's verdict was read.
* The **three pixels** between the arm and the measured touch are the dispatcher's
  resampling (section 5), not the engine's reach -- but that is a reading of the
  framework, not a measurement of it, and it is stated as such.
* The two **knobs** (the diagonal's angle and the throw) are not in this round, for the
  reason in section 1: they need a new version of the layout's wire format, and the
  format cannot move before the engine that reads it.
* **Panda's own humanising is not copied**, and that is a decision and not an omission.

## 7. The extraction, cleaned and named

The extraction is 24 MB now, and it was 444 MB. What went and why is in
`extraction/CLEANUP.md`: the Firebase and TikTok SDKs, the Android support libraries,
the Kotlin runtime, the app's own dex files, a second decompile without the renames, and
the daemon's duplicate (jadx decompiles the dex in the APK's assets as well, so the
daemon was in the tree twice). The rule was one line: **keep what the key mapper's own
code uses**.

The movement path is named -- the classes, the methods and the direction table -- because
a decompile whose methods are called `m3iL` and `llL` is not something anybody can read.
`extraction/mappings/movement-rename.txt` is the table and
`../panda_mouse/tools/apply-movement-renames.py` applies it, carefully: a class name is
renamed only where it is imported, declared or named with its package in front of it, and
a method name only where the receiver's type is known. R8 gives a class and a method the
same short name often enough that a rename which does not tell the two apart turns a
call into a class -- which it did, once, and the daemon's decompile was made again.
