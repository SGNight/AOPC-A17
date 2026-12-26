---
title: "27 — The Compose surface: what the tree ships, what the port hand-rolls, and the gap that was closed"
date: 2026-12-05
scope: aopc-ui, aopc-keymapper
---

# 27 — The Compose surface: what the tree ships, what the port hand-rolls, and the gap that was closed

*2026-12-05. The ask was a documentation round: check the port's Compose and
Material 3 usage against the current upstream reference, and say where the two
disagree. The docs were read against the **tree's own sources** — the Compose
libraries are prebuilts in the tree, not sources, so the reference and the
shipped code were compared line by line. **Three disagreements**, and two of
them are real. A second round the same day **closed the one that was
actionable** and answered the question the first round left open: can the
libraries be updated? **No — and the fix did not need them to be.***

**The short answer.**

1. **The tree ships Material 3 Expressive, and the port did not use it.** The
   tree's own `material3` is **1.5.0-alpha16**, and that version contains
   `MaterialExpressiveTheme`, `MotionScheme` (with `standard()` and
   `expressive()`), `expressiveLightColorScheme()`, `ExpressiveMotionTokens`
   and `ExperimentalMaterial3ExpressiveApi`. The port's `BdExpressiveTheme.kt`
   hand-rolled a colour scheme, a typography, a shapes set and a **whole motion
   token table** (`BdMotion`) instead. This was a deliberate choice, not an
   oversight — see §2 — but the hand-rolled table is now **redundant** for
   anything that is not Boringdroid's own token values.
   **→ Reversed on 2026-12-10**: the hand-roll is **gone**. The shell wears
   Material's own type scale, shape scale and motion scheme, and the colours
   are **Material You**. See §2.1.
2. **The port's theme call could not carry a motion scheme. Closed.** The port
   called the **four-argument**
   `MaterialTheme(colorScheme, typography, shapes, content)`. In this version
   that overload **forwards** `motionScheme = MaterialTheme.motionScheme` — the
   inherited one — so both apps ran on the **standard** motion scheme. Both
   now call the **five-argument** overload, which takes one: the shell passes
   the port's **own** `BdMotionScheme`, built from the design bundle's
   durations and easings; the key mapper passes **Material's own**
   `MotionScheme.expressive()`. **This is not an inert change**: Material's
   `TextField` reads the theme's scheme for its focused indicator, and **both**
   apps have Material text fields — so the indicator's animation changes today
   (see §3.3). → §3
   **→ 2026-12-10**: the shell's own `BdMotionScheme` is gone too, and the shell
   passes **Material's own** `MotionScheme.standard()`. §2.1
3. **The port's colour scheme is Boringdroid's, not Material's — and it
   stays.** The tree's `expressiveLightColorScheme()` is a **light-only**
   palette built from `PaletteTokens`, and it is marked
   `@ExperimentalMaterial3ExpressiveApi`. The port's `BdExpressiveTheme`
   carries both a light and a dark scheme with Boringdroid's own token values.
   Replacing the port's scheme with the tree's would **lose the dark scheme**
   and change the seed. **Do not do that.** → §2
   **→ 2026-12-10**: the *reason* this page gave still holds — the tree's
   `expressiveLightColorScheme()` is still light-only and still experimental,
   so it is **still not** what the shell uses. But the shell's own two schemes
   were found to be **Material's baseline palette, value for value** (seed
   `#6750A4`), and they are now **Material You** on top of that: derived from
   the user's wallpaper where the platform can do it. §2.1
4. **The libraries cannot be updated on this branch.** `platform/prebuilts/sdk`
   is pinned at the **`android-17.0.0_r2` tag**, so the base is frozen on
   purpose, and every API the fix uses is already in the shipped prebuilt. →
   §1.1

Everything else the port does with Compose matches the current upstream
reference, including the parts that are easy to get wrong: the
`ViewTreeLifecycleOwner` wiring, the composition's disposal on detach, and the
`collectAsState` signature.

---

## 1. What the tree actually ships

Compose is **not** in the tree as source. It arrives as **prebuilts** — AARs
in the SDK's Maven repository — and Soong links them through the generated
`Android.bp` files in that repository. The port already has a tool that walks
that module graph: `tools/compose-closure.py`, whose `M2` constant points
straight at it.

    android_17/prebuilts/sdk/current/androidx/m2repository/androidx/compose/

| library | version |
|---|---|
| `material3` | **1.5.0-alpha16** |
| `ui` | 1.12.0-alpha01 |
| `foundation` | 1.12.0-alpha01 |

The versions were read out of the directory names, and the **code** was read
out of the `*-sources.jar` next to each AAR — which is the only way to see
what the port actually compiles against, since `platform/frameworks/support`
is not in the tree at all.

**So the upstream reference is not the source of truth here.**
`developer.android.com` documents the current release; the port compiles
against a 1.5.0-alpha16 prebuilt. Where the two differ, the AAR wins.
Everything below was checked against the AAR.

### 1.1 The libraries cannot be updated on this branch

The ask in the second round was to update or upstream the libraries where
possible. **On this tree they cannot be — and did not need to be.**

- **The pin is the release tag.** `manifests/aosp-android17-pinned.xml:977`
  pins `platform/prebuilts/sdk` at
  `a4fe57362cba2d33571a7ade0d96d84ba6d5f6b7` -- the **peeled**
  `android-17.0.0_r2` tag -- and `git ls-remote` against
  `android.googlesource.com/platform/prebuilts/sdk` answers with **that same
  SHA** for `refs/tags/android-17.0.0_r2^{}`. The branch head
  (`refs/heads/android17-release`) is a **different** commit
  (`0f07e8d60ab0`), so the pin is no longer "the newest upstream" -- it is a
  **tag**, deliberately, and that is what makes the tree reproducible.
- **One version per artifact.** The m2repository carries exactly one version of
  each Compose library, and each version's `Android.bp` is a **generated**
  file ("This is a generated file. Do not modify directly.") that the prebuilts
  repo produces. A second version cannot be dropped in beside it; the module
  graph has to come from the prebuilts repo.
- **Upstream is further ahead, but not by a bump.** The newest Compose
  published is `androidx.compose.material3` **1.6.0-alpha02** (Google's Maven
  metadata: `latest` and `release`); the tree ships **1.5.0-alpha16**.
  Closing that distance means importing a different androidx set from another
  branch and rebuilding — a **different tree**, not an update.
- **Every API the fix uses is already in the shipped prebuilt.** The
  five-argument `MaterialTheme`, the `MotionScheme` interface and its
  `expressive()` companion all ship in 1.5.0-alpha16, and both apps compile
  against them today (§3.4).

The route to a newer Compose is therefore a **manifest bump of
`platform/prebuilts/sdk`** to a commit that carries it, plus a full rebuild
and a re-run of every check on this page. That is a build-sized piece of work,
and it is **not** what this fix needed.

---

## 2. The Expressive gap, and why the hand-roll is not a mistake

> **Section 2.1 supersedes this section.** It was written on 2026-12-05 and
> argued for keeping the hand-rolled token table. The owner reversed that on
> **2026-12-10**: the shell wears **Material's own** tokens, and the colours are
> **Material You**. The reasoning below is kept as the record of what the round
> found; §2.1 says what changed and why.

The tree's `material3` 1.5.0-alpha16 contains, in
`commonMain/androidx/compose/material3/`:

| what | where |
|---|---|
| `MaterialExpressiveTheme(colorScheme, motionScheme, shapes, typography, content)` | `MaterialTheme.kt:261` |
| `MotionScheme`, `MotionScheme.standard()`, `MotionScheme.expressive()` | `MotionScheme.kt:44, 122, 130` |
| `expressiveLightColorScheme()` | `ColorScheme.kt:1154` |
| `ExperimentalMaterial3ExpressiveApi` | `ExperimentalMaterial3ExpressiveApi.kt` |
| `ExpressiveMotionTokens` | `tokens/ExpressiveMotionTokens.kt` |

The port's `aopc-ui/app/src/main/java/com/aopc/systemui/theme/BdExpressiveTheme.kt`
hand-rolls all of it: `BdExpressiveTheme.LightColors`/`DarkColors`,
`Typography`, `Shapes`, and a `BdMotion` object with **16 durations** and
**8 cubic-bezier easings**.

**Why the hand-roll is right for the colours.** *(Superseded — see §2.1.)* The file's own header says the
token values are "exact copies of the design bundle's `tokens.css` (seed
#6750A4, purple)" — the port is reproducing **BoringdroidSystemUI's** design
bundle, not Material's. The tree's `expressiveLightColorScheme()` is a
different thing: it is **light-only**, it is built from `PaletteTokens`
rather than the design bundle, and it carries
`@ExperimentalMaterial3ExpressiveApi`. Swapping the port's scheme for it
would change the seed **and drop the dark scheme**. Keep the hand-rolled
colours.

**Why the hand-rolled motion table stays too.** *(Superseded — see §2.1.)* `BdMotion`'s durations and
easings are Boringdroid's token values, and the port uses them by hand —
`tween(BdMotion.durationMedium2, easing =
BdMotion.easingEmphasizedDecelerate)` in `AllAppsLayout.kt:336`. That is
how the port gets its motion to match its colours. The tree's
`MotionScheme.expressive()` is Material's own spring-based scheme and would
**not** match Boringdroid's cubic-beziers.

**What `MaterialExpressiveTheme` would actually do: nothing.**
`MaterialExpressiveTheme` (`MaterialTheme.kt:261`) sets one internal flag,
`LocalUsingExpressiveTheme` (`MaterialTheme.kt:290`), and then calls
`MaterialTheme` with the values it was given. In **1.5.0-alpha16** that flag
is read by **nothing else in the library**: `grep -rn LocalUsingExpressiveTheme
commonMain/` returns **three** hits, all of them inside `MaterialTheme.kt` (the
declaration and the two uses inside the expressive composable itself). So with
the port's own colour scheme, typography, shapes and motion scheme passed in,
`MaterialExpressiveTheme` and the five-argument `MaterialTheme` are **the
same call** — and the expressive one costs an
`@OptIn(ExperimentalMaterial3ExpressiveApi::class)` for it. **Neither app
adopts it.** The five-argument `MaterialTheme` is the route.

### 2.1 What changed on 2026-12-10 -- the shell wears Material's own tokens

*The ask was the owner's: "improve the aopc-ui and completely turn its theme into
material3 style components. material 3 colors and accents ... check the material 3
docs and see what we can import from there for android desktop application and
UI. also make sure app is now using jetpack compose."* Three decisions came out
of it, and one of them **reverses** what section 2 argued for.

**The tokens are Material's own now.** The hand-rolled table is gone:
`BdExpressiveTheme.kt` is deleted and `theme/AopcTheme.kt` replaces it. The
shell's type scale is the library's `Typography()` -- which in 1.5.0-alpha16
carries the **2025 scale**, the fifteen base styles plus their *emphasized*
twins. The shape scale is the library's `Shapes()`, which in this version is
the **2025 scale** too: the five base steps (4, 8, 12, 16, 28dp) plus the
*increased* variants and the 36dp `extraExtraLarge`, so
`MaterialTheme.shapes.medium` is the old `BdShape.md` and the pill is the
only shape the library does not carry a slot for (it lives in `AopcShape`).
The motion scheme is **Material's own** `MotionScheme.standard()`, and the
port's `BdMotionScheme` -- sixteen durations and eight cubic-beziers -- is
deleted with it. The five-argument `MaterialTheme` call stays; that part of
section 3 was right.

**The colours were already Material's.** Section 2 said the hand-rolled schemes were
Boringdroid's and must stay. They are still there -- the light and dark
schemes are still written out in the theme file -- but they are **Material's
baseline palette, value for value** (seed `#6750A4`, and every role of it
matches the published baseline). So the "Boringdroid's tokens" in section 2's
reasoning was never true of the *colours*. On top of them the shell now wears
**Material You**: `resolveColorScheme()` derives the scheme from the user's
wallpaper on API 31+ and falls back to the baseline below that, which is what
it already did -- but the baseline it falls back to is now named for what it is.

**The tree also ships Material 3 Adaptive, and the shell did not use it.**
`androidx.compose.material3:material3-adaptive-layout` **1.3.0-alpha09** is
in the tree, and it is Material's own answer for large screens: a pane scaffold
that splits a surface into a list pane and a detail pane and reflows it when
the space runs out. The shell's panels are floating windows, so the size class
cannot come from an Activity's `WindowMetricsCalculator` -- it comes from the
width the panel was given, which is also the right answer, because the pane
split is about the panel and not about the display behind it.

**There is a trap in that library, and it is the kind this port keeps
meeting.** `calculatePaneScaffoldDirective()` reads
`WindowAdaptiveInfo.windowSizeClass.minWidth`, and the `androidx.window:
window-core` the tree ships (**1.6.0-alpha02**) has **no such property** -- the
adaptive library was compiled against a newer window-core, where that property
exists. Calling it would throw `NoSuchMethodError` the first time a panel
opened. The port therefore **builds the `PaneScaffoldDirective` itself** from
the panel's width; the directive's constructor is self-contained, and nothing
in the library calls `calculatePaneScaffoldDirective()` internally (checked:
the only other hits are in KDoc). The workaround is written down in
`theme/AdaptivePane.kt` so the next person does not "fix" it back.

---

## 3. The gap, closed

### 3.1 What the gap was

The tree's `material3` has **two** `MaterialTheme` overloads:

    // MaterialTheme.kt:56 — the four-argument one
    fun MaterialTheme(colorScheme, shapes, typography, content) =
        MaterialTheme(
            colorScheme = colorScheme,
            motionScheme = MaterialTheme.motionScheme,   // <- forwards the inherited one
            shapes = shapes,
            typography = typography,
            content = content,
        )

    // MaterialTheme.kt:92 — the five-argument one
    fun MaterialTheme(colorScheme, motionScheme, shapes, typography, content)

Both apps called the **four-argument** one: the shell at
`BdExpressiveTheme.kt` and the key mapper at
`aopc-keymapper/app/src/main/java/com/aopc/keymapper/ui/Theme.kt:43`. The
four-argument overload forwards `MaterialTheme.motionScheme` — the value
inherited from the enclosing theme, which at the root is `standard()`, because
`MaterialTheme.Values`'s default is `standard()` (`MaterialTheme.kt:202`).

So both apps **always** ran on the standard motion scheme, even though the tree
carries an expressive one and the shell has its own expressive motion tokens.

### 3.2 What the fix is

**The shell** (`aopc-ui/.../theme/BdExpressiveTheme.kt`) now calls the
five-argument overload with the port's own scheme:

```kotlin
    MaterialTheme(
        colorScheme = resolveColorScheme(context, darkTheme, dynamicColor),
        motionScheme = BdMotionScheme,
        typography = BdExpressiveTheme.Typography,
        shapes = BdExpressiveTheme.Shapes,
        content = content,
    )
```

`BdMotionScheme` is new, in the same file, and it implements Material's
`MotionScheme` over the design bundle's own tokens:

```kotlin
object BdMotionScheme : MotionScheme {

    private val defaultSpatial =
        tween<Any>(BdMotion.durationMedium2, easing = BdMotion.easingEmphasizedDecelerate)

    @Suppress("UNCHECKED_CAST")
    override fun <T> defaultSpatialSpec(): FiniteAnimationSpec<T> =
        defaultSpatial as FiniteAnimationSpec<T>

    // ... five more, the same shape
}
```

The specs are **held, not built per call** — the way Material's own schemes hold
theirs — because a component that reads a slot straight out of a composable
body (`SheetDefaults.kt:162`) would otherwise allocate a fresh spec on every
recomposition. The cast is the one Material's own schemes make: the spec's
type parameter is erased and the animation brings its own converter to the
call site, so `TweenSpec` vectorizes with the caller's converter and the
erasure is safe (checked in the shipped `animation-core` AAR).

| slot | duration | easing |
|---|---|---|
| `defaultSpatialSpec` | `durationMedium2` (300 ms) | `easingEmphasizedDecelerate` |
| `fastSpatialSpec` | `durationShort4` (200 ms) | `easingEmphasizedAccelerate` |
| `slowSpatialSpec` | `durationLong2` (500 ms) | `easingEmphasizedDecelerate` |
| `defaultEffectsSpec` | `durationMedium1` (250 ms) | `easingStandard` |
| `fastEffectsSpec` | `durationShort3` (150 ms) | `easingStandardAccelerate` |
| `slowEffectsSpec` | `durationMedium4` (400 ms) | `easingStandardDecelerate` |

The six slots are Material's: spatial for the animations that change a shape or
a bound, effects for the ones that do not (colour, alpha), and fast, default
and slow for each. The values are the design bundle's own, picked by role.

**Why not `MotionScheme.expressive()` in the shell.** Material's expressive
scheme is **spring-based**; the design bundle's motion is a duration and a
cubic-bezier per token, and `BdMotion` already carries those. A button that
sprang while everything else eased would be **two motion languages in one
shell**, so the scheme is built from the port's own tokens instead.

**The key mapper** (`aopc-keymapper/.../ui/Theme.kt`) now calls the same
five-argument overload, with **Material's own** scheme:

```kotlin
    MaterialTheme(
        colorScheme = scheme,
        motionScheme = MotionScheme.expressive(),
        typography = typography,
        shapes = Shapes(),
        content = content,
    )
```

**Here Material's scheme is the right one**, because this app's theme *is*
Material's: the colours are Material's own MD3 roles (the platform's
`md3_*` colours), the type scale is Material's, and the shapes are Material's.
The app has no design bundle of its own to carry a motion scheme from, and its
only theme-driven animation is one `animateDpAsState` in
`OverlayChrome.kt:179`. The two apps therefore differ on purpose: **the
shell has a design bundle and the key mapper does not**, and each carries its
own scheme.

`MotionScheme` is **not** an experimental API in this version: the
`@ExperimentalMaterial3ExpressiveApi` marker sits on `MaterialExpressiveTheme`
and on `expressiveLightColorScheme()`, not on the interface and not on the
five-argument `MaterialTheme`. Neither app needs an opt-in.

### 3.3 Who reads the scheme — and what therefore changed

The point of §3 matters wherever something **reads** `motionScheme`. The
readers in this version of the library are:

| component | reads the theme's `motionScheme`? |
|---|---|
| `TextField` / `OutlinedTextField` | **yes** — the focused indicator's colour and width (`TextField.kt:1643,1657`) |
| `FloatingActionButton`, `BottomSheetScaffold`, `SheetDefaults`, `FloatingToolbar` | **yes** |
| `Surface`, `TextButton`, `Card` | no |
| `Button`, `IconButton` | no — they use `MotionSchemeKeyTokens.DefaultEffects` directly, with an upstream `TODO` saying so |

**`TextField` is the one that was missed the first time**, and it is the
reason the change is not inert. It reads the scheme through `fromToken`:

    // TextField.kt:1643
    currentValueOf(LocalMaterialTheme)
        .motionScheme
        .fromToken<Color>(MotionSchemeKeyTokens.FastEffects)

    // MotionScheme.kt:272 — the receiver is used
    internal fun <T> MotionScheme.fromToken(value: MotionSchemeKeyTokens): FiniteAnimationSpec<T> =
        when (value) {
            MotionSchemeKeyTokens.DefaultSpatial -> defaultSpatialSpec()
            MotionSchemeKeyTokens.FastSpatial -> fastSpatialSpec()
            ...
        }

`fromToken` is an extension on the **scheme**, so it dispatches to the
**scheme in the theme**, not to a global token table. The first round of this
page listed only the four expressive components and concluded that nothing read
the scheme; that was wrong, and the grep that missed it was looking for
`.motionScheme.` on one line while the call splits across three.

**Both apps have Material text fields**, so the focused indicator's animation
changes with this fix:

| app | where | before | after |
|---|---|---|---|
| shell | the drawer's search field (`AllAppsLayout.kt:497`, inside `BdExpressiveMaterialTheme`) | the standard scheme's springs | the port's bezier tweens — 150 ms for the colour, 200 ms for the width |
| key mapper | four fields on the game's page (`GameScreen.kt:129,136,185,674`) | the standard scheme's springs | Material's **expressive** springs |

Nothing else changes today: the port uses **no** `FloatingActionButton`,
`BottomSheetScaffold`, `ModalBottomSheet`, `FloatingToolbar` or
`SheetDefaults` (checked across `aopc-ui/app/src` and
`aopc-keymapper/app/src`; `Card` is the key mapper's own, in
`GameScreen.kt` and `LibraryScreen.kt`). Those remain the trigger: the
plumbing is now in place for the day one of them is added.

### 3.4 How the fix was verified

- `./tools/stage-aopcui.sh` → `staged aopc-ui -> .../vendor/aopc/aopcui (119 files, manifest recorded)`;
  `./tools/stage-keymapper.sh` → the same for the key mapper (**174 files**).
  The tree copy is the one the build compiles, so staging is not optional.
- `./tools/typecheck-aopc-ui.sh` → **`typecheck: ok (231 class files)`**. The
  script compiles the module with the tree's own kotlinc against the classpath
  the last build left behind, so the five-argument overload and the
  `MotionScheme` interface it resolves are the **shipped** ones, not the
  website's. It runs no Soong and no ninja.
- `javap` on that output:
  `public final class com.aopc.systemui.theme.BdMotionScheme implements
  androidx.compose.material3.MotionScheme`, with the six methods.
- `./tools/build-keymapper-apk.sh` → the key mapper's **app-only** path
  (aapt2, kotlinc, javac, d8, apksigner) compiles the app against the same
  prebuilts, and signs `out-keymapper/GamesManager.apk`.
- `./tools/precheck.sh` → `precheck clean (0 warn)`.

**On the port** (the key mapper only — it is an app, so it can be swapped
without the image):

- `adb install -r out-keymapper/GamesManager.apk` → `Success`, and the
  device's `sha256sum` of the installed `base.apk` is **byte for byte** the
  build's (`b2c6770f…f80ce`). The app's data — the player's layouts — was not
  touched.
- The app launched and rendered (the game manager's list, and a game's page).
- The app's own device harness (`tools/build-keymapper-tests.sh`) →
  **`OK (285 tests, 0 failed, 13 skipped)`**.
- **The scheme runs at runtime**: focusing a Material text field on the game's
  page animated the focused indicator (the label lifted, the outline took the
  primary colour) with **no exception in logcat** — the frames differ while it
  animates and settle identical afterwards.

**Not** run: `./build.sh android`, `./build.sh image`. The **shell's** half
is compile-verified only: `aopc-ui` is compiled *into* SystemUI, so the
drawer's search field cannot be exercised without the image build.

**Pending, and it is one look.** The shell's new scheme is visible in exactly
one place today — the **drawer's search field** (`AllAppsLayout.kt:497`),
whose focused indicator now animates with the port's bezier tweens (150 ms for
the colour, 200 ms for the width) instead of Material's standard spring.
Nobody has seen that animation. **When the image is next built, open the
drawer's search field on the port and look at it** — that is the whole
remaining check for this change.

---

## 4. What the port gets right, and the upstream text that says so

These are the checks that came back clean. They are recorded because they are
the parts a rewrite would break.

**The `ViewTreeLifecycleOwner` wiring.** Upstream: *"ComposeView only
supports being added into view hierarchies propagating `LifecycleOwner` and
`SavedStateRegistryOwner` via `androidx.lifecycle.setViewTreeLifecycleOwner`
and `androidx.savedstate.setViewTreeSavedStateRegistryOwner`."*

The port has **no Activity** behind any of its windows — they are
WindowManager windows in a SystemUI overlay and in a Service — so it hands
Compose both owners by hand, on the view tree, at the right moment:

| file | line |
|---|---|
| `aopc-ui/.../systemui/TaskbarWindow.kt` | 149-150 |
| `aopc-ui/.../systemui/PanelWindow.kt` | 111-112 |
| `aopc-keymapper/.../keymapper/OverlayBar.kt` | 106-107 |
| `aopc-keymapper/.../keymapper/OverlaySheet.kt` | 214-215 |
| `aopc-keymapper/.../keymapper/OverlayHud.kt` | 79-80 |
| `aopc-keymapper/.../keymapper/OverlayHandle.kt` | 60-61 |

**The owner is set on the view tree, not on the ComposeView alone** in the
aopc-ui case (`frame.setViewTreeLifecycleOwner(owner)` on the `FrameLayout`
that is the window's root), which is what upstream asks for. The key mapper
sets it on the `ComposeView` itself, which is the same tree, one level down.

**The order is right.** The owner is set **before** `setContent`. Upstream's
`ComposeView.setContent` (`ComposeView.android.kt:634`) does:

    fun setContent(content: @Composable () -> Unit) {
        shouldCreateCompositionOnAttachedToWindow = true
        this.content.value = content
        if (isAttachedToWindow || composeViewContext != null) {
            createComposition()
        }
    }

`createComposition()` resolves the `LifecycleOwner` **at that moment**. An
owner set after `setContent` would find nothing. The port sets it first, in
every one of the six places.

**The disposal.** Upstream's default strategy is
`ViewCompositionStrategy.Default`, which is
`DisposeOnDetachedFromWindowOrReleasedFromPool` — the composition is disposed
when the view is detached from a window. The port leans on exactly that: the
key mapper's `OverlayWindows.remove()` calls `removeViewImmediate()`
(`OverlayWindows.kt:114`), and the panes' `destroy()` moves the owner's
lifecycle to `DESTROYED` (`ComposeOwner.kt:40`, `PluginLifecycle.kt:37`).
The upstream text on `disposeComposition()` says it is needed only *"if the
view is never attached to the hierarchy"* — the port's views **are** attached,
so the detach-driven disposal covers them. **No `disposeComposition()` call is
missing.**

**The `collectAsState` signature.** The port uses
`androidx.compose.runtime.collectAsState` on a `StateFlow` in **41 call sites
across eight files** (`AppActions`, `Taskbar`, `TaskbarWindow`,
`TaskbarSettingsWindow`, `ActionCenterLayout`, `BatteryLayout`,
`CalendarClockLayout`, `LockScreenNotificationLayout`). Upstream's
`StateFlow<T>.collectAsState` takes
`context: CoroutineContext = EmptyCoroutineContext` and
`mutationPolicy: SnapshotMutationPolicy<T> = structuralEqualityPolicy()`, and
uses `StateFlow.value` as the initial value — which is what the port's
`collectAsState()` calls rely on for the first frame.

**The window flags.** The key mapper's overlay windows use
`TYPE_APPLICATION_OVERLAY` (2038, needs `SYSTEM_ALERT_WINDOW`),
`FLAG_NOT_FOCUSABLE` (0x8), `FLAG_NOT_TOUCH_MODAL`,
`FLAG_LAYOUT_IN_SCREEN` (0x100) and `FLAG_LAYOUT_NO_LIMITS` (0x200). All
five values match the tree's own `WindowManager.java`
(`FLAG_LAYOUT_IN_SCREEN = 0x00000100`, `FLAG_LAYOUT_NO_LIMITS =
0x00000200`) and the upstream reference. Upstream notes that
`FLAG_NOT_FOCUSABLE` *implies* `FLAG_NOT_TOUCH_MODAL` — the port sets both
explicitly, which is harmless and clearer.

**One thing upstream says that the port had already handled.** Upstream warns
that `BluetoothAdapter.enable()` *"will always fail and return false"* for
apps targeting API 33+. The port's own page
([17-aopc-ui](17-aopc-ui.md)) records that it moved the Bluetooth quick-settings
tile off that path and onto the **stock `QSTile`** — which is the correct
answer, and the reason the tile works at all. Upstream also notes the
deprecation exemptions (Device Owner, Profile Owner, system apps); the port's
SystemUI qualifies, but the stock-tile route is better anyway.

---

## 5. The traps this round found, for the next person

- **The upstream reference is not the tree.** `developer.android.com` describes
  the current release; the port compiles against **material3 1.5.0-alpha16`
  prebuilts. When the two disagree, **the AAR wins**. Read the
  `*-sources.jar` next to the AAR, not the website.
- **Compose is not in the tree as source.** `platform/frameworks/support` is
  **not** in the manifest — there is no androidx source tree to grep. The
  libraries are AARs under
  `prebuilts/sdk/current/androidx/m2repository/`, and the module graph is
  walked by `tools/compose-closure.py`.
- **The libraries cannot be updated on this branch.** The
  `platform/prebuilts/sdk` pin **is** the `android-17.0.0_r2` tag, and
  each version's `Android.bp` is a generated file. A newer Compose means a
  manifest bump and a rebuild, not a drop-in.
- **`MaterialTheme` has two overloads, and the short one silently drops the
  motion scheme.** The four-argument form forwards the inherited
  `motionScheme`; the five-argument form takes it. Calling the short one
  cannot set it.
- **`MaterialExpressiveTheme` is a no-op in 1.5.0-alpha16.** The flag it sets
  is read by nothing else in the library, so it costs an experimental opt-in
  and changes nothing.
- **A theme's motion scheme is not the app's motion.** The shell has a design
  bundle and its own tokens; the key mapper is Material's own and takes
  Material's scheme. Do not give the shell Material's springs, and do not give
  the key mapper Boringdroid's tokens.
- **`expressiveLightColorScheme()` is light-only and experimental.** It is
  not a drop-in for a dark-capable theme, and it carries
  `@ExperimentalMaterial3ExpressiveApi`.
- **`MotionScheme` is not experimental; `MaterialExpressiveTheme` is.** The
  opt-in requirement is on the theme composable and on the palette helper, not
  on the interface.
- **An owner set after `setContent()` is too late.** `createComposition()`
  resolves the `LifecycleOwner` when `setContent` runs.
- **The two apps' themes are not one design system.** The shell's is
  Boringdroid's bundle — its own colours, type scale and motion; the key
  mapper's is Material's own. Do not unify them: the shell would get a second
  motion language and the key mapper one it has never had.
  `aopc-keymapper/AGENTS.md` carries the same trap.
- **The default composition strategy already disposes on detach.** A missing
  `disposeComposition()` is only a bug for a view that is **never attached**,
  which is not the port's case.
- **`fromToken` uses the receiver, not a global table.** It is an extension on
  `MotionScheme` and dispatches to the scheme in the theme — so a theme's
  scheme decides what a `TextField`'s focused indicator does. Grepping for
  `.motionScheme.` on one line misses the call, which is written across three.
- **`FloatingActionButtonMenu`'s stagger does not come from the theme.** It
  reads `MotionSchemeKeyTokens.SlowEffects.value()` — a global token — and
  only adjusts it `if (staggerAnimSpec is SpringSpec<Int>)`, which is a safe
  type check, not a cast. A scheme built from tweens therefore cannot make it
  fail; it simply is not the scheme's spec.

---

*Sources: the tree's own `material3-android-1.5.0-alpha16-sources.jar` and
`ui-android-1.12.0-alpha01-sources.jar`; `android_17/frameworks/base/core/java/android/view/WindowManager.java`;
the port's `aopc-ui/app/src` and `aopc-keymapper/app/src`; the upstream
Android Developers reference for `ComposeView`, `AbstractComposeView`,
`ViewCompositionStrategy`, `MaterialTheme`, `MotionScheme`,
`WindowManager.LayoutParams` and `BluetoothAdapter`; Google's Maven
metadata for `androidx.compose.material3`; and `git ls-remote` against
`android.googlesource.com/platform/prebuilts/sdk`. Not claimed: **no build
was run, no image was assembled, and no measurement was taken on the device** —
the change is compile-verified against the tree's own prebuilts, and the key
mapper's half was run on the port; the shell's half was not, because it needs
the image build.*
