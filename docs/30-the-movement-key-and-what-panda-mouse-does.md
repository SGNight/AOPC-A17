# WASD movement: Panda Mouse's compass behavior

Panda Mouse Pro's WASD movement handles two cases that AOPC's stick previously did not: the touch travels out to the arm it is pushed toward instead of appearing there, and the diagonal is as strong as a straight push. AOPC's old stick placed the touch on the tip of a cross, so a diagonal landed a third nearer the centre than a straight push did and the character moved more slowly diagonally. The touch also jumped from one arm to the next when rolling from `W` to `D`. Both behaviors are fixed in the engine using Panda's easing and timing, and both were measured on the live system.

## Panda Mouse's implementation

The decompiled extraction is at `/run/media/lenovo/Dev/panda_mouse/extraction`. `extraction/mappings/movement-rename.txt` holds the rename table and `../panda_mouse/tools/apply-movement-renames.py` applies it. Classes below come from the daemon decompile (`extraction/inject-dex/sources/`).

### The compass is four keys sharing one control

`com/chaozhuo/gameassistant/czkeymap/view/CompassView.java` builds four `KeyInfo` objects with one `specialClass` UUID. The daemon groups them so the four directions are one pointer (`CompassView.makeDirections()`, formerly `m8598lL`).

AOPC's own stick uses the same idea and improves on it in one respect: the four keys share a pointer *id* in the engine, and the stick has one centre and one throw regardless of whether the keys agree on their position.

### The touch slides to the arm

`Iii/CompassMover.java`'s `slideTo()` does the movement:

```java
public void slideTo(float f, float f2, float f3, float f4, float f5) throws Throwable {
    ...
    postStep(stepInfo(f6, f7, true), jUptimeMillis);        // the touch goes DOWN at the centre
    planSteps(f6, f7, f3 + ..., f4 + ..., f5, ...);          // and travels to the arm
}
```

`planSteps()` contains the three key lines:

```java
long jMax = Math.max(1, Math.round((this.f3iL * fHypot) / f8));   // the time, by the distance
int iMax = Math.max(1, (int) Math.ceil(f9 / 10.0f));               // a step every ten milliseconds
float f11 = f10 * f10 * f10 * ((((6.0f * f10) - 15.0f) * f10) + 10.0f);  // the easing
```

- **Time scales with distance.** `f3iL` is the move duration (60 ms by default, clamped to 10..120 by `setTiming()`, with the same bounds in `KeyMappingInfo`), and the duration is that value scaled by the distance the touch has to travel.
- **A step every ten milliseconds.** The touch is moved along the path, not placed at its destination.
- **The easing is a smootherstep**, `t^3 (6t^2 - 15t + 10)`, so the touch leaves the stick centre and arrives at the arm without a jolt at either end.

The touch goes down at the stick's centre, where the player's thumb and the game's own joystick are, and travels out to the arm from there.

### The diagonal is on the circle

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

`dCos` is the stick's radius in pixels. A single direction takes the full radius; two directions at once use the radius rotated by the angle, so a diagonal lands on the same circle as a straight push. The angle is configurable (45 degrees by default, the standard diagonal).

### What AOPC adopts and what it rejects

| Adopted | Rejected |
|---|---|
| The **slide**: the touch travels to the arm, eased, in ten-millisecond steps | Panda's **humanising**: random jitter of the time and sideways bump of the touch (`planSteps()`'s `fMin` and `f13`). A mapper that wiggles misrepresents where the player's finger is. |
| The **circle**: the diagonal is as strong as a straight push | Panda's **angle knob**: it needs a field in the layout, which is a wire-format version change |
| The **timing**: 60 ms scaled by distance in 10 ms steps | Panda's **throw knob** (`pushToArm()`'s `args2 / 100`): also needs a new layout field |
| **Centre first**: the touch goes down where the thumb is | Panda's **mechanism**: no injection, no second process, no root |

The two knobs require a new layout wire-format version. The format is `AOPCKEYMAP6`, and a layout the engine cannot read is refused whole. Since the engine is in `system_server`, the knobs wait for an image rebuild; the behavior that needs no new field ships with it.

## The previous stick implementation

The engine's stick was a cross: four arms along the axes, a dead zone in the middle, and a corner where two arms met. `updateJoystickLocked()` placed the touch on the tip of the arm for one direction and on the corner for two:

```cpp
ox = (dx < 0.f ? -1.f : 1.f) * reach * STICK_ARM;   // STICK_ARM was 0.6
oy = (dy < 0.f ? -1.f : 1.f) * reach * STICK_ARM;
```

`reach` is `radius * STICK_TOUCH_SCALE`, four fifths of the stick's radius:

| Direction | Distance from centre |
|---|---|
| One direction | `0.8 * radius` |
| Two directions | `0.8 * 0.6 * sqrt(2) * radius` = `0.679 * radius` |

The diagonal was 15% weaker than a straight push. In games that read the touch's offset from their own joystick centre, which is most of them, the character walked diagonally slower than straight ahead.

The touch also appeared at the arm: one `DOWN` at the tip, and a move only when the direction changed. Games read that jump in two ways: a game watching touch movement sees the finger cross the whole stick in one frame, and a game reading touch position sees full speed the instant the key goes down. Rolling from `W` to `D` moved the touch from one tip of the cross to the other in one frame.

## The new stick implementation

Implemented in `updateJoystickLocked()` and `slideStickLocked()` in `android_17/frameworks/native/services/inputflinger/dispatcher/GameKeyMapper.cpp`.

**The touch lands on a circle.** The direction is normalised and the reach is identical in every direction:

```cpp
const float ox = (dx / len) * reach;
const float oy = (dy / len) * reach;
```

One direction lands on the axis; two land on the circle at 45 degrees at the same distance as one. The cross and its corner are removed. The dead zone is gone too: the touch rests on the circle and crosses the middle on the way, as a real stick does.

**The touch travels.** The slide uses Panda's easing, timing and ten-millisecond steps:

```cpp
float GameKeyMapper::smootherstep(float t) {
    return t * t * t * (t * (t * 6.f - 15.f) + 10.f);
}
```

```cpp
const float travelPx = std::hypot((toX - fromX) * mScreenW, (toY - fromY) * mScreenH);
int32_t durationMs = STICK_SLIDE_MS;                       // 60, Panda's value
if (radiusPx > 0.f) {
    durationMs = static_cast<int32_t>(std::lround(STICK_SLIDE_MS * travelPx / radiusPx));
}
durationMs = std::clamp(durationMs, 10, 120);              // Panda's bounds
const int32_t steps = std::max(1, (durationMs + STICK_SLIDE_STEP_MS - 1) / STICK_SLIDE_STEP_MS);
```

**The touch goes down at the stick's centre** and travels out to the arm.

**A newer direction takes over.** If the player changes direction while the touch is still travelling, the newer slide wins. Each slide belongs to a run, and a step from an older run does nothing when it executes (`mStickSlideRun`).

## Tests

Tests are in `android_17/frameworks/native/services/inputflinger/tests/GameKeyMapper_test.cpp` and run natively (`m inputflinger_tests`). The stick section was rewritten and three tests were added:

- `TheSticksTouchSlidesOutOfItsCentre`: the touch goes down at the centre and each slide step lies between the centre and the arm, moving outward.
- `TheSticksSlideIsEased`: the first step is a smaller fraction of the way out than a linear interpolation would produce.
- `TheDiagonalIsAsStrongAsAStraightPush`: the diagonal is off both axes and at the same distance as a straight push.
- `ANewerDirectionTakesTheTouchOver`: a direction pressed while the touch is travelling wins, and the touch does not continue to the abandoned arm.

## Measurement on the system

Measurements used the real display, window and input path. The instrument is AOPC's own probe (`aopc-build-tester`), which logs every touch it receives. The mapper's touches arrive there as ordinary touches with their coordinates.

The keys are sent as AT keyboard events on `/dev/input/event4` with `sendevent`. `input keyevent` does not reach the mapper because it goes straight into the dispatcher and never becomes a key the mapper can claim.

The two engine builds were swapped with `tools/swap-inputflinger.sh`, which verifies the digest and inode afterwards. The same layout was used with the probe both times: four WASD keys on one joystick at `x=0.108, y=0.796`, size 192. The stick centre is at **(207, 955)** on the 1920x1200 screen. Its radius is the app's own value, **0.089 of the short side** = 107 px, so the arm is at 0.8 of that, **85 px** from the centre.

### Old engine

```
W      DOWN (207,870)                       UP (207,870)          no move between
D      DOWN (293,955)                       UP (293,955)
W+D    DOWN (207,870)  MOVE (259,904)       UP
```

The touch appears at the arm with no move between down and up. The diagonal lands at **(259, 904)**, **72.8 px** from the centre, where the straight push reaches **85.2 px**: 15% weaker, matching the arithmetic (`0.679 / 0.8`) to within a pixel.

### New engine

```
W      DOWN (207,955)  MOVE (207,949) (207,895) (207,871) (207,867)
D      DOWN (207,955)  MOVE (256,955) (290,955) (295,955)
W+D    DOWN (207,955)  MOVE (231,932) (266,896) (270,893)
```

The touch goes down at the centre and travels out to the arm in eased steps. The diagonal lands at **(270, 893)**, **88.4 px** from the centre, where the straight push reaches **88 px**. The difference is one pixel; both are on the same circle.

| | Old engine | New engine |
|---|---|---|
| Touch starts | At the arm | At the centre |
| Travel | None (teleport) | Eased, in 10 ms steps |
| Straight push | 85.2 px from centre | 88 px |
| Diagonal | 72.8 px (15% weaker) | 88.4 px (as strong) |

**The three pixels.** The new engine's measurements sit slightly past the 85 px arm. This comes from the framework: the dispatcher resamples a motion stream to the time it dispatches it, so the last position of a stream of moves is slightly beyond the last position the engine sent. The old engine never sent a move, so it never showed this. The engine's targets are the same in both builds (`0.8 * 0.089 * 1200` = 85 px; the diagonal on the same circle).

The A/B used one layout, one app build, one system and one instrument, with the two libraries swapped in place and the same three cases run on each. The pre-fix build is the tree's parent commit (`dbda17bea8^`), built from the same tree and pushed the same way.

## Not claimed

- **The image was not rebuilt.** The change is in `libinputflinger`, inside `system_server`, so it requires an image build. The measurement used the hot-swapped library (`tools/swap-inputflinger.sh`), which is the iteration loop and not the shipping path; the mount ends at the next reboot.
- Measurement used AOPC's own probe, not a game. The probe logs touches it receives, which is what a game sees, but no game was launched and no game's verdict was read.
- The three-pixel difference between the arm and the measured touch is attributed to the dispatcher's resampling. This is a reading of the framework, not a measurement of it.
- The two knobs (diagonal angle and throw) were not added; they require a new layout wire-format version, which cannot move before the engine.
- Panda's humanising is intentionally not copied.

## Extraction cleanup and renaming

The extraction is 24 MB, down from 444 MB. `extraction/CLEANUP.md` records what was removed and why: the Firebase and TikTok SDKs, Android support libraries, the Kotlin runtime, the app's own dex files, a second decompile without the renames, and the daemon's duplicate (jadx decompiles the dex in the APK's assets as well, so the daemon appeared twice). The rule was to keep only what the key mapper's own code uses.

The movement path is named because decompiled methods such as `m3iL` and `llL` are not readable. `extraction/mappings/movement-rename.txt` is the table and `../panda_mouse/tools/apply-movement-renames.py` applies it carefully: a class name is renamed only where it is imported, declared or qualified by its package, and a method name only where the receiver's type is known. R8 often gives a class and a method the same short name, so a rename that does not distinguish them turns a call into a class reference. This happened once, and the daemon decompile was regenerated.
