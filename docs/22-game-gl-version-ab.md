# A/B testing a game's OpenGL ES version

How to answer the question "is this game misbehaving because of the GLES
version?" on the device, without producing a confident wrong answer.

This page exists because the answer is measured, not argued, and because the
measurement has traps that each produce a clean, plausible, **wrong** answer.
It also states what a freeze looks like, because on this port "the app started"
and "the app works" are two different claims and only the second one is worth
anything.

Everything in §5 was measured on this port on 2026-10-30 against Candy Crush
Saga on a live device (`192.168.0.5:33445`).

**Read [19-gl-spoofing.md](19-gl-spoofing.md) first** for the identity spoof
and the per-app `drirc` knobs, and
[libhoudini/02-translation-pools.md](libhoudini/02-translation-pools.md) for
the translator-side freeze, which looks different on the logs and has a
different cause.

## 1. Which knob are you turning?

There are three, and they are not interchangeable.

| Knob | Scope | What it changes | Where |
|---|---|---|---|
| `ro.opengles.version` | the device | what the device **advertises**: `reqGlEsVersion` in `pm list features`, which is what Play Store filters its catalogue on | `device.mk` / `init.aopc.rc` |
| `debug.mesa.gles.version.override` | **every** app, one process each | the ES version the context is **told** it is — Mesa's `MESA_GLES_VERSION_OVERRIDE` | a `debug.*` property |
| `force_glsl_version` | **one** app | the default `#version` for shaders that do not carry one — *not* the version the app is told about | the app's `<application>` block in the `drirc` |

The override reaches Mesa through `os_get_android_option()`
(`external/mesa3d/src/util/os_misc.c`): the name is lower-cased, `_` becomes
`.`, and the `debug.`, `vendor.` and bare prefixes are searched in that order.
So `debug.mesa.gles.version.override` **is** `MESA_GLES_VERSION_OVERRIDE`.

Two facts about it that decide how the A/B has to be run:

- **It replaces, it does not add.** Mesa models every ES context as
  `API_OPENGLES2` with a version number, and the override *overwrites* that
  number (`mesa/main/version.c`, `_mesa_override_gl_version()`). It does not
  grant a single extra extension, so it cannot make a title that needs ES 3.2
  work.
- **It is read once per process, per API.** `get_gl_override()` keeps the
  parsed value in a `static` array. A process that already created a context
  keeps its old value no matter what the property says afterwards. **The app
  must be restarted for a change to take effect.**

The value is Mesa's `major.minor` form: `3.0`, `3.1`, `3.2` (and `2.0` for
ES 2.0). `3.2` is not "at least 3.2" — it is the number the app is told.

Because the knob is global, **an A/B on it changes every app on the device**,
not just the one under test. Restore it when the run is over.

## 2. The traps

Each of these has already produced a wrong result in this repo.

1. **The process kept the old value.** Forgetting to force-stop the app
   between two runs means the second run measures the first run's value. The
   process caches it, and a warm process is not a fresh measurement.
2. **The shader cache.** `/data/aopc/mesa/mesa_shader_cache` holds compiled
   shaders keyed by the driver state. A cache entry from a previous version
   lets the app skip the compile that crashes. *A run against a warm cache
   measures the cache, not the driver.* Clear it before every run in a
   version A/B — this is the same lesson as the Shadow Fight 2 pink screen
   ([19-gl-spoofing.md](19-gl-spoofing.md) §3), where "300 fixes it" turned
   out to be a warm cache reading as a pass.
3. **The app's own state.** `pm clear <pkg>` resets the app to its first-run
   state. Leaving the app's data alone means run *n* starts where run *n-1*
   stopped, which is not a comparison. Note the consequence: after a
   `pm clear` the app lands on its **first-run screen**, not the screen the
   previous run reached. Compare like with like, and say which screen the
   verdict is about.
4. **Judging too early.** A cold first launch — the one right after a
   `pm clear` — initialises its assets and can sit on a "Loading..." splash
   for **a minute**. A 12–16 s observation window measures nothing at all:
   it cannot tell "still loading" from "hung". **Wait at least 60 s** before
   deciding anything about a cold run.
5. **Trusting the hash instead of looking.** The md5 comparison in §3 is a
   *hint*, not a verdict. It has a **false positive** on a screen that is
   static and healthy (Candy Crush's "Terms of Use" dialog — identical
   hashes while the game is fine) and a **false negative** on a screen that
   animates while it is stuck (Candy Crush's "Loading..." splash — hashes
   differ every time while the game is frozen). **Open the screenshot and
   look at it.**

## 3. What a freeze looks like

"Resumed" is not "working". The port-layer stall shows up as *the process is
alive and holds the foreground but nothing on the screen ever changes*.

**Is it alive and in the foreground?**

```sh
adb -s "$S" shell "dumpsys activity activities" | grep -m1 topResumedActivity
adb -s "$S" shell "ps -A -o PID,NAME" | grep -i <package>
```

**Is the screen actually changing?** Take two captures a few seconds apart and
compare the hashes — but treat a difference as a *hint* and an identity as a
*hint in the other direction*, then **open the screenshot and look at it**:

```sh
adb -s "$S" exec-out screencap -p > /tmp/a.png
sleep 5
adb -s "$S" exec-out screencap -p > /tmp/b.png
md5sum /tmp/a.png /tmp/b.png
```

Identical hashes mean *possibly* frozen; different hashes mean *possibly*
moving. Both readings are wrong at least as often as they are right:

- a static but healthy screen (a dialog, a menu, a paused panel) gives
  identical hashes;
- an animated but dead screen (a spinner, a "Loading..." splash) gives
  different hashes.

Only the crash-loop counter in the log is unambiguous. **And note that a GL
game has no view hierarchy**, so `uiautomator dump` cannot tell you what the
game is showing — the screenshot is the only way to know which screen you are
looking at, and therefore which screen the verdict is about.

Note the port draws its own chrome, so a screencap of the whole display
includes a clock that ticks once a minute — crop to the app's window, or take
two captures inside the same minute, or compare only the app's region.

**The CPU shape separates the two freezes:**

| Shape | Meaning |
|---|---|
| one thread at ~100 %, the rest at 0 % | **healthy.** The JIT runs the guest's single-threaded main loop on one host thread, exactly like a native game |
| many threads in `R` state at ~12 % each, several cores busy, mostly `sys` | the **Houdini pool-B livelock** — the translator's acquire is spinning on `sched_yield` ([libhoudini/02-translation-pools.md](libhoudini/02-translation-pools.md)) |

**What to look for in the logs:**

| Signal | Means |
|---|---|
| `houdini : [tid] arm backtrace: pc = ...` | a **SIGSEGV in the translated guest library**. One is noise; the same block repeating every ~250 ms is a **crash loop**, and the game is frozen |
| `houdini : [tid] r00:... r01:...` | the register dump that precedes the backtrace — the arm64 registers, which is where the faulting state is |
| `bindApplication`, `ANR in`, `Input dispatching timed out`, `Force finishing activity`, `died` | the framework gave up on the process — a different failure from a guest-side crash |
| `libEGL` / `Mesa` errors, `error: invalid value for MESA_GLES_VERSION_OVERRIDE` | the override was not understood by Mesa and was ignored |

The crash-loop count is the single most useful number:

```sh
adb -s "$S" logcat -d | grep -c "arm backtrace"
```

## 4. The recipe

One run, cold, for one version:

```sh
S=192.168.0.5:33445
PKG=com.king.candycrushsaga
V=3.1

adb -s "$S" shell "setprop debug.mesa.gles.version.override '$V'"
adb -s "$S" shell "am force-stop $PKG"
adb -s "$S" shell "pm clear $PKG"
adb -s "$S" shell "rm -rf /data/aopc/mesa/mesa_shader_cache"
adb -s "$S" logcat -c
adb -s "$S" shell "monkey -p $PKG -c android.intent.category.LAUNCHER 1"

sleep 60                     # a cold first launch needs at least a minute
adb -s "$S" exec-out screencap -p > /tmp/a.png
sleep 5
adb -s "$S" exec-out screencap -p > /tmp/b.png

md5sum /tmp/a.png /tmp/b.png          # a hint only -- open the PNG and look
adb -s "$S" logcat -d | grep -c "arm backtrace"   # > 0 => crash loop
adb -s "$S" shell "dumpsys activity activities" | grep -m1 topResumedActivity
```

**A cold run stops at the first-run dialog.** After `pm clear` the game lands
on its "Terms of Use" screen and waits for a tap, so the run never reaches the
gameplay code. If the question is about the *gameplay* path, dismiss the
dialog (`adb shell input tap 959 705` for Candy Crush — the ACCEPT button) and
keep watching. A matrix that never dismisses the dialog measures the splash
path only, and must be reported as such.

The matrix, one version per argument:

```sh
for v in "" 3.0 3.1 3.2; do
    # ... the block above, with V=$v ...
    echo "override='$v' crashes=$(adb -s "$S" logcat -d | grep -c 'arm backtrace')" \
         "screen=$([ "$(md5sum /tmp/a.png | cut -d' ' -f1)" = \
                     "$(md5sum /tmp/b.png | cut -d' ' -f1)" ] && echo FROZEN || echo moving)"
done
adb -s "$S" shell "setprop debug.mesa.gles.version.override ''"   # restore
```

`""` (the empty value) is the *no override* case: the app gets whatever it
asked for. It is not the same as `2.0`, and it is not the same as the
property being unset in the build properties — it is the property being set
to an empty string, which Mesa reads as "no value" and ignores.

Always restore the property at the end. A device left with the override set
hands every app a version it did not ask for.

## 5. What one measured run looked like

Candy Crush Saga, live device, 2026-10-30. `crash frames` = the number of
`arm backtrace` lines in logcat for the run; `0` = no guest-side crash loop.

**Cold matrix** — `pm clear` + shader-cache clear before every run, 60 s
observation window:

| override | crash frames | outcome |
|---|---|---|
| unset | 0 | clean |
| 3.0 | 0 | clean |
| 3.1 | 0 | clean |
| 3.2 | 0 | clean |
| unset (again) | 0 | clean |

**5/5 clean.** The ES version did not decide anything.

**Warm matrix** — same runs without the clears:

| run | crash frames | outcome |
|---|---|---|
| warm-1 | **701** | **frozen** (crash loop) |
| warm-2 | 0 | clean |
| warm-3 | 0 | clean |
| cache-only clear | 0 | clean |
| app-data-only clear | 0 | clean |
| cold (both cleared) | 0 | clean |

**1 crash in 7 runs.** The failure is a **SIGSEGV loop in the translated
`libcandycrushsaga.so`**: Houdini prints `arm backtrace: pc = ...` plus an
arm64 register dump roughly every 250 ms — about 700 frames in 25 s.

Three things this table says, and one it does not:

- The crash is **sporadic and state-dependent**, not version-dependent. It
  appeared in one warm run and never in a cold one.
- It happens **after** the "Terms of Use" dialog is accepted. The cold matrix
  never got past the dialog, so the cold matrix never exercised the crash
  path at all — "5/5 clean" is a statement about the splash path, not the
  game.
- The **shader cache is not the cause**: clearing only the cache still
  crashed-free, and clearing only the app data also did. Both together did
  not.
- It does **not** tell us the ES version is innocent. The crash path was
  never run under more than one version, so the version was never A/B'd on
  the path that crashes.

**The honest verdict from this session:** under the shipping configuration
(no global override) Candy Crush cold-launches to the "Terms of Use" screen
on the first run with **0 crash frames**, and reaches that screen within
90 s. The sporadic guest-side SIGSEGV that was reproduced once in seven warm
runs is **unrooted** — it is not explained by the ES version, by the shader
cache, or by the app data. Chasing it further needs the gameplay path
(dismiss the dialog) run repeatedly under each version, which is where this
line of work was paused.

## 6. Reading the result

- **A contradiction is a fact about the harness, not about the driver.** A
  table that says "3.0 fine, 3.1 crashes, 3.2 fine" is not a result — it is a
  cache, a stale process, or a race. Clear everything and run it again, in a
  different order if you can. Record the matrix as it came out *and* say that
  it contradicted itself.
- **A flaky result is a real result about the driver**, and it is worth more
  than a clean one: run the same version three times and report how often it
  froze.
- **`topResumedActivity` matching the package is not a pass.** It is the
  precondition for one.
- **The screen must be compared, not eyeballed.** A screenshot of a splash
  screen looks the same whether the game is about to continue or is dead.

## 7. What this means for the device

Advertising a version and handing out a version are two different things and
they have to agree for a 3.2 title to work:

- `ro.opengles.version = 196610` is what `PackageManagerService` turns into
  `feature:reqGlEsVersion=0x30002`, and it is what Play Store filters on. It
  is set by **init**, not by the build properties: `ro.*` is write-once and
  `/system/build.prop` is loaded before any rc file is parsed, so a value
  there would make init's own `setprop` fail with *"Read-only property was
  already set"*.
- Mesa hands the app the version it asks for, unless the global override says
  otherwise. **A global override is therefore the wrong tool** when the goal
  is to support 3.2 titles: it caps every title at the override value, so a
  3.2 game that the device advertised would find 3.1 and refuse to run.
- The per-app `drirc` entry is the tool for a title that needs a *specific*
  version — and it is the only per-app knob there is. `force_glsl_version`
  is a different thing (the shaders' default `#version`), and pinning it
  breaks titles that cannot cope with a pin at all
  ([19-gl-spoofing.md](19-gl-spoofing.md) §3).
