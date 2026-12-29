# A/B testing a game's OpenGL ES version

How to test whether a game is misbehaving because of the GLES version, without producing a confident wrong answer. The answer is measured, and the measurement has traps that each produce a clean but wrong result. Freeze behavior is included because "the app started" and "the app works" are separate claims.

Everything in section 5 was measured on AOPC on 2026-10-30 against Candy Crush Saga on a live system (`192.168.0.5:33445`).

Read [19-gl-spoofing.md](19-gl-spoofing.md) first for the identity spoof and per-app `drirc` knobs, and [libhoudini/02-translation-pools.md](libhoudini/02-translation-pools.md) for the translator-side freeze, which has different logs and a different cause.

## Which knob is being changed

There are three knobs, and they are not interchangeable.

| Knob | Scope | What it changes | Where |
|---|---|---|---|
| `ro.opengles.version` | The system | What the system advertises: `reqGlEsVersion` in `pm list features`, which Play Store uses to filter its catalogue | `device.mk` / `init.aopc.rc` |
| `debug.mesa.gles.version.override` | Every app, one process each | The ES version the context is told it has (Mesa's `MESA_GLES_VERSION_OVERRIDE`) | A `debug.*` property |
| `force_glsl_version` | One app | The default `#version` for shaders that omit one; not the version the app is told about | The app's `<application>` block in the `drirc` |

The override reaches Mesa through `os_get_android_option()` (`external/mesa3d/src/util/os_misc.c`): the name is lower-cased, `_` becomes `.`, and the `debug.`, `vendor.`, and bare prefixes are searched in that order. `debug.mesa.gles.version.override` is `MESA_GLES_VERSION_OVERRIDE`.

Two properties decide how the A/B must be run:

- It replaces, it does not add. Mesa models every ES context as `API_OPENGLES2` with a version number, and the override overwrites that number (`mesa/main/version.c`, `_mesa_override_gl_version()`). It grants no extra extensions, so it cannot make a title that needs ES 3.2 work.
- It is read once per process, per API. `get_gl_override()` keeps the parsed value in a `static` array. A process that already created a context keeps its old value regardless of later property changes. The app must be restarted.

The value uses Mesa's `major.minor` form: `3.0`, `3.1`, `3.2` (and `2.0` for ES 2.0). `3.2` does not mean "at least 3.2"; it is the number the app is told.

Because the knob is global, an A/B on it changes every app on the system. Restore it when finished.

## Traps

Each of these has produced a wrong result in this repository.

1. **The process kept the old value.** Forgetting to force-stop the app between runs means the second run measures the first run's value. A warm process is not a fresh measurement.
2. **The shader cache.** `/data/aopc/mesa/mesa_shader_cache` holds compiled shaders keyed by driver state. A cached entry from a previous version lets the app skip the compile that crashes. A run against a warm cache measures the cache, not the driver. Clear it before every run in a version A/B. The same issue caused the Shadow Fight 2 result in [19-gl-spoofing.md](19-gl-spoofing.md) section 3, where "300 fixes it" was a warm cache reading as a pass.
3. **The app's own state.** `pm clear <pkg>` resets the app to its first-run state. Leaving app data alone means run n starts where run n-1 stopped, which is not a comparison. After `pm clear`, the app lands on its first-run screen, not the screen the previous run reached. Compare like with like and state which screen the verdict covers.
4. **Judging too early.** A cold first launch after `pm clear` initializes assets and can sit on a "Loading..." splash for a minute. A 12–16 second window cannot distinguish "still loading" from "hung". Wait at least 60 seconds before deciding anything about a cold run.
5. **Trusting the hash instead of looking.** The md5 comparison in section 3 is a hint, not a verdict. It has a false positive on a static, healthy screen (Candy Crush's "Terms of Use" dialog: identical hashes while the game is fine) and a false negative on an animated, stuck screen (Candy Crush's "Loading..." splash: hashes differ while the game is frozen). Open the screenshot and inspect it.

## What a freeze looks like

"Resumed" is not "working". A stall shows up as the process alive and holding the foreground while nothing on screen changes.

Check whether it is alive and in the foreground:

```sh
adb -s "$S" shell "dumpsys activity activities" | grep -m1 topResumedActivity
adb -s "$S" shell "ps -A -o PID,NAME" | grep -i <package>
```

Check whether the screen is changing. Take two captures a few seconds apart and compare hashes, but treat both a difference and an identity as a hint, then inspect the screenshot:

```sh
adb -s "$S" exec-out screencap -p > /tmp/a.png
sleep 5
adb -s "$S" exec-out screencap -p > /tmp/b.png
md5sum /tmp/a.png /tmp/b.png
```

Identical hashes may mean frozen; different hashes may mean moving. Both readings are frequently wrong:

- a static but healthy screen (a dialog, menu, or paused panel) gives identical hashes;
- an animated but dead screen (a spinner or "Loading..." splash) gives different hashes.

Only the crash-loop counter in the log is unambiguous. A GL game has no view hierarchy, so `uiautomator dump` cannot tell what the game is showing; the screenshot is the only way to know which screen is being judged.

AOPC draws its own system UI, so a full-display screencap includes a clock that ticks once a minute. Crop to the app's window, take two captures within the same minute, or compare only the app's region.

CPU shape separates the two freezes:

| Shape | Meaning |
|---|---|
| One thread at ~100%, the rest at 0% | Healthy. The JIT runs the guest's single-threaded main loop on one native thread, exactly like a native game |
| Many threads in `R` state at ~12% each, several cores busy, mostly `sys` | The Houdini pool-B livelock: the translator's acquire spins on `sched_yield` ([libhoudini/02-translation-pools.md](libhoudini/02-translation-pools.md)) |

Log signals:

| Signal | Meaning |
|---|---|
| `houdini : [tid] arm backtrace: pc = ...` | A SIGSEGV in the translated guest library. One is noise; the same block repeating every ~250 ms is a crash loop and the game is frozen |
| `houdini : [tid] r00:... r01:...` | The register dump before the backtrace: ARM64 registers, where the faulting state is |
| `bindApplication`, `ANR in`, `Input dispatching timed out`, `Force finishing activity`, `died` | The framework gave up on the process; a different failure from a guest-side crash |
| `libEGL` / `Mesa` errors, `error: invalid value for MESA_GLES_VERSION_OVERRIDE` | The override was not understood by Mesa and was ignored |

The crash-loop count is the most useful number:

```sh
adb -s "$S" logcat -d | grep -c "arm backtrace"
```

## Recipe

One cold run for one version:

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

A cold run stops at the first-run dialog. After `pm clear`, Candy Crush lands on "Terms of Use" and waits for a tap, so the run never reaches gameplay code. If the question concerns the gameplay path, dismiss the dialog (`adb shell input tap 959 705` for Candy Crush, the ACCEPT button) and keep watching. A matrix that never dismisses the dialog measures only the splash path and must report that.

Matrix, one version per argument:

```sh
for v in "" 3.0 3.1 3.2; do
    # ... the block above, with V=$v ...
    echo "override='$v' crashes=$(adb -s "$S" logcat -d | grep -c 'arm backtrace')" \
         "screen=$([ "$(md5sum /tmp/a.png | cut -d' ' -f1)" = \
                     "$(md5sum /tmp/b.png | cut -d' ' -f1)" ] && echo FROZEN || echo moving)"
done
adb -s "$S" shell "setprop debug.mesa.gles.version.override ''"   # restore
```

`""` is the no-override case: the app gets whatever it asked for. It is not the same as `2.0`, and not the same as the property being absent from build properties. The property is set to an empty string, which Mesa reads as "no value" and ignores.

Always restore the property afterward. A system left with the override set gives every app a version it did not request.

## Measured run

Candy Crush Saga, live system, 2026-10-30. `crash frames` is the number of `arm backtrace` lines in logcat for the run; `0` means no guest-side crash loop.

Cold matrix, `pm clear` and shader-cache clear before each run, 60-second observation window:

| Override | Crash frames | Outcome |
|---|---|---|
| unset | 0 | clean |
| 3.0 | 0 | clean |
| 3.1 | 0 | clean |
| 3.2 | 0 | clean |
| unset (again) | 0 | clean |

Result: 5/5 clean. The ES version did not decide the outcome.

Warm matrix, same runs without the clears:

| Run | Crash frames | Outcome |
|---|---|---|
| warm-1 | 701 | Frozen (crash loop) |
| warm-2 | 0 | clean |
| warm-3 | 0 | clean |
| cache-only clear | 0 | clean |
| app-data-only clear | 0 | clean |
| cold (both cleared) | 0 | clean |

Result: 1 crash in 7 runs. The failure is a SIGSEGV loop in translated `libcandycrushsaga.so`: Houdini prints `arm backtrace: pc = ...` plus an ARM64 register dump about every 250 ms, roughly 700 frames in 25 seconds.

Conclusions:

- The crash is sporadic and state-dependent, not version-dependent. It appeared in one warm run and never in a cold run.
- It happens after the "Terms of Use" dialog is accepted. The cold matrix never got past the dialog, so it never exercised the crash path. "5/5 clean" describes the splash path, not the game.
- The shader cache is not the cause: clearing only the cache stayed crash-free, and clearing only app data also stayed crash-free. Clearing both did not crash.
- This does not prove the ES version is innocent. The crash path was never run under more than one version, so the version was never A/B'd on the path that crashes.

Honest verdict: under the shipping configuration (no global override), Candy Crush cold-launches to "Terms of Use" with 0 crash frames and reaches that screen within 90 seconds. The sporadic guest-side SIGSEGV reproduced once in seven warm runs is unrooted; it is not explained by the ES version, shader cache, or app data. Further work requires running the gameplay path (dismiss the dialog) repeatedly under each version.

## Reading the result

- A contradiction is a fact about the harness, not the driver. A table saying "3.0 fine, 3.1 crashes, 3.2 fine" is not a result; it is a cache, stale process, or race. Clear everything, rerun in a different order if possible, and record the matrix as it came out while noting that it contradicted itself.
- A flaky result is a real result about the driver and is worth more than a clean one. Run the same version three times and report how often it froze.
- `topResumedActivity` matching the package is a precondition for a pass, not a pass.
- Compare screens, do not eyeball them. A splash screenshot looks the same whether the game is about to continue or is dead.

## Implications for the system

Advertising a version and handing out a version are different operations, and both must agree for a 3.2 title to work.

- `ro.opengles.version = 196610` is what `PackageManagerService` turns into `feature:reqGlEsVersion=0x30002`, and what Play Store filters on. It is set by init, not by build properties: `ro.*` is write-once and `/system/build.prop` is loaded before any rc file is parsed, so setting it there would make init's `setprop` fail with "Read-only property was already set".
- Mesa hands the app the version it requests unless the global override says otherwise. A global override is the wrong tool for supporting 3.2 titles: it caps every title at the override value, so a 3.2 game would find 3.1 and refuse to run.
- The per-app `drirc` entry is the tool for a title that needs a specific version and is the only per-app knob. `force_glsl_version` is different (the shaders' default `#version`), and pinning it breaks titles that cannot cope with a pin ([19-gl-spoofing.md](19-gl-spoofing.md) section 3).
