# Compose and Material 3 in AOPC

AOPC's Compose and Material 3 usage was checked against the versions actually shipped in the tree. Compose arrives as prebuilt AARs, not source, so the shipped code was compared with the reference line by line. The main findings: the tree ships Material 3 Expressive (1.5.0-alpha16), both apps originally called the four-argument `MaterialTheme` overload and therefore could not set a motion scheme, and the shell now uses Material's own type, shape and motion scales with a Material You colour scheme. The Compose prebuilts cannot be updated on this branch, and nothing needed updating.

## Summary

1. **The tree ships Material 3 Expressive.** `material3` **1.5.0-alpha16** contains `MaterialExpressiveTheme`, `MotionScheme` (with `standard()` and `expressive()`), `expressiveLightColorScheme()`, `ExpressiveMotionTokens` and `ExperimentalMaterial3ExpressiveApi`. The shell originally hand-rolled a colour scheme, typography, shapes and a motion token table (`BdMotion`). The hand-rolled motion table is now gone: the shell uses Material's own type scale, shape scale and `MotionScheme.standard()`, and its colours are Material You.
2. **The theme call could not carry a motion scheme; fixed.** The four-argument `MaterialTheme(colorScheme, typography, shapes, content)` forwards `motionScheme = MaterialTheme.motionScheme`, the inherited value, so both apps ran on the standard scheme. Both now call the five-argument overload. The shell passes `MotionScheme.standard()`; the key mapper passes `MotionScheme.expressive()`. This is observable: Material's `TextField` reads the theme's scheme for its focused indicator, and both apps use Material text fields.
3. **The shell's colour scheme.** The tree's `expressiveLightColorScheme()` is light-only and marked `@ExperimentalMaterial3ExpressiveApi`, so it is not used. The shell's two schemes are Material's baseline palette, value for value (seed `#6750A4`), and are now Material You: derived from the user's wallpaper where the platform supports it.
4. **The libraries cannot be updated on this branch.** `platform/prebuilts/sdk` is pinned at the `android-17.0.0_r2` tag, and every API the fix uses is already in the shipped prebuilt.

The rest of AOPC's Compose usage matches the shipped reference, including `ViewTreeLifecycleOwner` wiring, composition disposal on detach, and the `collectAsState` signature.

## What the tree ships

Compose is not in the tree as source. It arrives as prebuilt AARs in the SDK's Maven repository, and Soong links them through generated `Android.bp` files in that repository. `tools/compose-closure.py` walks that module graph; its `M2` constant points at it.

    android_17/prebuilts/sdk/current/androidx/m2repository/androidx/compose/

| Library | Version |
|---|---|
| `material3` | **1.5.0-alpha16** |
| `ui` | 1.12.0-alpha01 |
| `foundation` | 1.12.0-alpha01 |

Versions come from directory names. The code was read from the `*-sources.jar` next to each AAR, which is the only way to see what the build compiles against, because `platform/frameworks/support` is not in the tree.

The upstream website documents the current release, not the pinned prebuilt. Where they differ, the AAR is authoritative. All findings below were checked against the AAR.

### Why the libraries cannot be updated on this branch

- **The pin is the release tag.** `manifests/aosp-android17-pinned.xml:977` pins `platform/prebuilts/sdk` at `a4fe57362cba2d33571a7ade0d96d84ba6d5f6b7`, the peeled `android-17.0.0_r2` tag. `git ls-remote` against `android.googlesource.com/platform/prebuilts/sdk` returns that same SHA for `refs/tags/android-17.0.0_r2^{}`. The branch head (`refs/heads/android17-release`) is a different commit (`0f07e8d60ab0`), so the pin is deliberately a tag for reproducibility.
- **One version per artifact.** The m2repository carries exactly one version of each Compose library, and each version's `Android.bp` is a generated file ("This is a generated file. Do not modify directly."). A second version cannot be dropped beside it; the module graph must come from the prebuilts repository.
- **Upstream is further ahead, but not by a small bump.** The newest published `androidx.compose.material3` is 1.6.0-alpha02 (Google's Maven metadata: `latest` and `release`); the tree ships 1.5.0-alpha16. Closing that gap means importing a different androidx set from another branch and rebuilding, which is a different tree, not an update.
- **Every API the fix uses is already in the shipped prebuilt.** The five-argument `MaterialTheme`, the `MotionScheme` interface and its `expressive()` companion all ship in 1.5.0-alpha16, and both apps compile against them.

A newer Compose would require a manifest bump of `platform/prebuilts/sdk` to a commit that carries it, plus a full rebuild and re-running every check on this page. That is a build-sized change and was not needed for this fix.

## Material 3 Expressive and the shell theme

`material3` 1.5.0-alpha16 contains, in `commonMain/androidx/compose/material3/`:

| Item | Location |
|---|---|
| `MaterialExpressiveTheme(colorScheme, motionScheme, shapes, typography, content)` | `MaterialTheme.kt:261` |
| `MotionScheme`, `MotionScheme.standard()`, `MotionScheme.expressive()` | `MotionScheme.kt:44, 122, 130` |
| `expressiveLightColorScheme()` | `ColorScheme.kt:1154` |
| `ExperimentalMaterial3ExpressiveApi` | `ExperimentalMaterial3ExpressiveApi.kt` |
| `ExpressiveMotionTokens` | `tokens/ExpressiveMotionTokens.kt` |

Originally, `aopc-ui/app/src/main/java/com/aopc/systemui/theme/BdExpressiveTheme.kt` hand-rolled this: `BdExpressiveTheme.LightColors`/`DarkColors`, `Typography`, `Shapes`, and a `BdMotion` object with 16 durations and 8 cubic-bezier easings.

### What `MaterialExpressiveTheme` does

`MaterialExpressiveTheme` (`MaterialTheme.kt:261`) sets one internal flag, `LocalUsingExpressiveTheme` (`MaterialTheme.kt:290`), then calls `MaterialTheme` with its arguments. In 1.5.0-alpha16 that flag is read by nothing else in the library: `grep -rn LocalUsingExpressiveTheme commonMain/` returns three hits, all inside `MaterialTheme.kt` (the declaration and two uses in the expressive composable itself). With custom colour scheme, typography, shapes and motion scheme, `MaterialExpressiveTheme` and the five-argument `MaterialTheme` are the same call, and the expressive version adds an `@OptIn(ExperimentalMaterial3ExpressiveApi::class)`. Neither app uses it.

### The shell's Material tokens

`BdExpressiveTheme.kt` has been deleted and replaced by `theme/AopcTheme.kt`:

- **Typography** is the library's `Typography()`, which in 1.5.0-alpha16 carries the 2025 scale: fifteen base styles plus their emphasized twins.
- **Shapes** is the library's `Shapes()`, also the 2025 scale: five base steps (4, 8, 12, 16, 28 dp) plus the increased variants and the 36 dp `extraExtraLarge`. `MaterialTheme.shapes.medium` is the old `BdShape.md`. The pill has no library slot and lives in `AopcShape`.
- **Motion** is `MotionScheme.standard()`. The previous `BdMotionScheme` (sixteen durations and eight cubic-bezier tweens) is deleted. The five-argument `MaterialTheme` call remains.
- **Colours** were already Material's baseline palette, value for value (seed `#6750A4`; every role matches the published baseline). The shell now uses Material You: `resolveColorScheme()` derives the scheme from the user's wallpaper on API 31+ and falls back to the baseline below that.

### Material 3 Adaptive and a window-core mismatch

The tree also ships `androidx.compose.material3:material3-adaptive-layout` 1.3.0-alpha09. Its pane scaffold splits a surface into a list pane and a detail pane and reflows it when space runs out. The shell's panels are floating windows, so the size class cannot come from an Activity's `WindowMetricsCalculator`; it comes from the panel's width, which is correct because the pane split depends on the panel, not the display behind it.

There is a mismatch in that library: `calculatePaneScaffoldDirective()` reads `WindowAdaptiveInfo.windowSizeClass.minWidth`, but the tree's `androidx.window:window-core` (1.6.0-alpha02) has no such property. The adaptive library was compiled against a newer window-core. Calling it would throw `NoSuchMethodError` when a panel opens. AOPC therefore builds `PaneScaffoldDirective` directly from the panel's width. The directive constructor is self-contained, and nothing in the library calls `calculatePaneScaffoldDirective()` internally (the only other hits are in KDoc). The workaround is documented in `theme/AdaptivePane.kt`.

## The motion scheme gap

### The two `MaterialTheme` overloads

The tree's `material3` has two overloads:

    // MaterialTheme.kt:56 - the four-argument one
    fun MaterialTheme(colorScheme, shapes, typography, content) =
        MaterialTheme(
            colorScheme = colorScheme,
            motionScheme = MaterialTheme.motionScheme,   // forwards the inherited one
            shapes = shapes,
            typography = typography,
            content = content,
        )

    // MaterialTheme.kt:92 - the five-argument one
    fun MaterialTheme(colorScheme, motionScheme, shapes, typography, content)

Both apps called the four-argument overload: the shell at `BdExpressiveTheme.kt` and the key mapper at `aopc-keymapper/app/src/main/java/com/aopc/keymapper/ui/Theme.kt:43`. That overload forwards `MaterialTheme.motionScheme`, inherited from the enclosing theme. At the root it is `standard()`, because `MaterialTheme.Values` defaults to `standard()` (`MaterialTheme.kt:202`). Both apps therefore always ran on the standard motion scheme.

### The fix

**Shell** (`aopc-ui/.../theme/AopcTheme.kt`) calls the five-argument overload with Material's `standard()` scheme:

```kotlin
    MaterialTheme(
        colorScheme = resolveColorScheme(context, darkTheme, dynamicColor),
        motionScheme = MotionScheme.standard(),
        typography = Typography(),
        shapes = Shapes(),
        content = content,
    )
```

The previous `BdMotionScheme` implemented `MotionScheme` over `BdMotion`'s tokens. Its six slots were:

| Slot | Duration | Easing |
|---|---|---|
| `defaultSpatialSpec` | `durationMedium2` (300 ms) | `easingEmphasizedDecelerate` |
| `fastSpatialSpec` | `durationShort4` (200 ms) | `easingEmphasizedAccelerate` |
| `slowSpatialSpec` | `durationLong2` (500 ms) | `easingEmphasizedDecelerate` |
| `defaultEffectsSpec` | `durationMedium1` (250 ms) | `easingStandard` |
| `fastEffectsSpec` | `durationShort3` (150 ms) | `easingStandardAccelerate` |
| `slowEffectsSpec` | `durationMedium4` (400 ms) | `easingStandardDecelerate` |

The six slots are Material's: spatial for animations that change shape or bounds, effects for the rest (colour, alpha), each in fast, default and slow. Material's `expressive()` scheme is spring-based, while the design bundle used duration and cubic-bezier tokens; mixing the two would produce two motion languages in one shell. With the move to Material's own tokens, the shell uses `MotionScheme.standard()`.

**Key mapper** (`aopc-keymapper/.../ui/Theme.kt`) calls the five-argument overload with Material's expressive scheme:

```kotlin
    MaterialTheme(
        colorScheme = scheme,
        motionScheme = MotionScheme.expressive(),
        typography = typography,
        shapes = Shapes(),
        content = content,
    )
```

Material's scheme is right here because the app's theme is Material's own: colours are the platform's `md3_*` roles, the type scale is Material's, and the shapes are Material's. The app has no design bundle and its only theme-driven animation is one `animateDpAsState` in `OverlayChrome.kt:179`. The two apps differ on purpose: the shell has a design bundle and the key mapper does not.

`MotionScheme` is not experimental in this version: `@ExperimentalMaterial3ExpressiveApi` is on `MaterialExpressiveTheme` and `expressiveLightColorScheme()`, not on the interface or the five-argument `MaterialTheme`. Neither app needs an opt-in.

### What reads the scheme

Readers of `motionScheme` in this library version:

| Component | Reads the theme's `motionScheme`? |
|---|---|
| `TextField` / `OutlinedTextField` | Yes: focused indicator colour and width (`TextField.kt:1643,1657`) |
| `FloatingActionButton`, `BottomSheetScaffold`, `SheetDefaults`, `FloatingToolbar` | Yes |
| `Surface`, `TextButton`, `Card` | No |
| `Button`, `IconButton` | No: they use `MotionSchemeKeyTokens.DefaultEffects` directly, with an upstream `TODO` |

`TextField` reads the scheme through `fromToken`:

    // TextField.kt:1643
    currentValueOf(LocalMaterialTheme)
        .motionScheme
        .fromToken<Color>(MotionSchemeKeyTokens.FastEffects)

    // MotionScheme.kt:272 - the receiver is used
    internal fun <T> MotionScheme.fromToken(value: MotionSchemeKeyTokens): FiniteAnimationSpec<T> =
        when (value) {
            MotionSchemeKeyTokens.DefaultSpatial -> defaultSpatialSpec()
            MotionSchemeKeyTokens.FastSpatial -> fastSpatialSpec()
            ...
        }

`fromToken` is an extension on the scheme, so it dispatches to the scheme in the theme, not a global token table. A one-line search for `.motionScheme.` misses the call because it spans three lines.

Both apps have Material text fields, so the focused indicator animation changes:

| App | Location | Before | After |
|---|---|---|---|
| Shell | Drawer search field (`AllAppsLayout.kt:497`, inside the shell theme) | Standard scheme's springs (inherited default) | Explicit `MotionScheme.standard()`; the earlier custom `BdMotionScheme` gave bezier tweens of 150 ms for colour and 200 ms for width, but was replaced by `standard()` |
| Key mapper | Four fields on the game's page (`GameScreen.kt:129,136,185,674`) | Standard scheme's springs | Material's expressive springs |

Nothing else changes today: AOPC uses no `FloatingActionButton`, `BottomSheetScaffold`, `ModalBottomSheet`, `FloatingToolbar` or `SheetDefaults` (checked across `aopc-ui/app/src` and `aopc-keymapper/app/src`; `Card` is the key mapper's own, in `GameScreen.kt` and `LibraryScreen.kt`). The plumbing is in place if one of those components is added later.

### Verification

- `./tools/stage-aopcui.sh` -> `staged aopc-ui -> .../vendor/aopc/aopcui (119 files, manifest recorded)`; `./tools/stage-keymapper.sh` -> the same for the key mapper (174 files). The tree copy is what the build compiles.
- `./tools/typecheck-aopc-ui.sh` -> `typecheck: ok (231 class files)`. The script compiles the module with the tree's kotlinc against the classpath from the last build, so the five-argument overload and `MotionScheme` it resolves are the shipped ones. It runs no Soong or ninja.
- `javap` on that output: `public final class com.aopc.systemui.theme.BdMotionScheme implements androidx.compose.material3.MotionScheme`, with the six methods.
- `./tools/build-keymapper-apk.sh` compiles the key mapper's app-only path (aapt2, kotlinc, javac, d8, apksigner) against the same prebuilts and signs `out-keymapper/GamesManager.apk`.
- `./tools/precheck.sh` -> `precheck clean (0 warn)`.

On the system (key mapper only; it is an app and can be swapped without an image):

- `adb install -r out-keymapper/GamesManager.apk` -> `Success`. The installed `base.apk`'s `sha256sum` matches the build's byte for byte (`b2c6770f...f80ce`). The app's data (player layouts) was untouched.
- The app launched and rendered (game manager list and a game page).
- `tools/build-keymapper-tests.sh` -> `OK (285 tests, 0 failed, 13 skipped)`.
- **The scheme runs at runtime**: focusing a Material text field on the game page animated the focused indicator (label lifted, outline took the primary colour) with no exception in logcat. Frames differ during animation and settle identical afterwards.

**Not run:** `./build.sh android`, `./build.sh image`. The shell's half is compile-verified only: `aopc-ui` is compiled into SystemUI, so the drawer's search field cannot be exercised without an image build.

**Pending check:** the shell's scheme is visible in one place today, the drawer search field (`AllAppsLayout.kt:497`). On the next image build, open the drawer's search field and check the focused indicator animation.

## Verified Compose usage

These checks passed and are recorded because a rewrite could break them.

**`ViewTreeLifecycleOwner` wiring.** Upstream requires `ComposeView` to be added into view hierarchies propagating `LifecycleOwner` and `SavedStateRegistryOwner` via `androidx.lifecycle.setViewTreeLifecycleOwner` and `androidx.savedstate.setViewTreeSavedStateRegistryOwner`.

AOPC has no Activity behind its windows (they are WindowManager windows in a SystemUI overlay and in a Service), so it sets both owners by hand on the view tree:

| File | Lines |
|---|---|
| `aopc-ui/.../systemui/TaskbarWindow.kt` | 149-150 |
| `aopc-ui/.../systemui/PanelWindow.kt` | 111-112 |
| `aopc-keymapper/.../keymapper/OverlayBar.kt` | 106-107 |
| `aopc-keymapper/.../keymapper/OverlaySheet.kt` | 214-215 |
| `aopc-keymapper/.../keymapper/OverlayHud.kt` | 79-80 |
| `aopc-keymapper/.../keymapper/OverlayHandle.kt` | 60-61 |

In `aopc-ui`, the owner is set on the view tree (`frame.setViewTreeLifecycleOwner(owner)` on the `FrameLayout` root), as upstream specifies. The key mapper sets it on the `ComposeView` itself, one level down in the same tree.

**Order.** The owner is set before `setContent`. Upstream's `ComposeView.setContent` (`ComposeView.android.kt:634`):

    fun setContent(content: @Composable () -> Unit) {
        shouldCreateCompositionOnAttachedToWindow = true
        this.content.value = content
        if (isAttachedToWindow || composeViewContext != null) {
            createComposition()
        }
    }

`createComposition()` resolves the `LifecycleOwner` at that moment, so an owner set after `setContent` would not be found. AOPC sets it first in all six places.

**Disposal.** Upstream's default strategy is `ViewCompositionStrategy.Default`, which is `DisposeOnDetachedFromWindowOrReleasedFromPool`: the composition is disposed when the view is detached from a window. AOPC relies on that: the key mapper's `OverlayWindows.remove()` calls `removeViewImmediate()` (`OverlayWindows.kt:114`), and the panes' `destroy()` moves the owner's lifecycle to `DESTROYED` (`ComposeOwner.kt:40`, `PluginLifecycle.kt:37`). Upstream says `disposeComposition()` is needed only if the view is never attached; AOPC's views are attached, so detach-driven disposal covers them. No `disposeComposition()` call is missing.

**`collectAsState` signature.** AOPC uses `androidx.compose.runtime.collectAsState` on a `StateFlow` in 41 call sites across eight files (`AppActions`, `Taskbar`, `TaskbarWindow`, `TaskbarSettingsWindow`, `ActionCenterLayout`, `BatteryLayout`, `CalendarClockLayout`, `LockScreenNotificationLayout`). Upstream's `StateFlow<T>.collectAsState` takes `context: CoroutineContext = EmptyCoroutineContext` and `mutationPolicy: SnapshotMutationPolicy<T> = structuralEqualityPolicy()`, and uses `StateFlow.value` as the initial value, which the calls rely on for the first frame.

**Window flags.** The key mapper's overlay windows use `TYPE_APPLICATION_OVERLAY` (2038, needs `SYSTEM_ALERT_WINDOW`), `FLAG_NOT_FOCUSABLE` (0x8), `FLAG_NOT_TOUCH_MODAL`, `FLAG_LAYOUT_IN_SCREEN` (0x100) and `FLAG_LAYOUT_NO_LIMITS` (0x200). These match the tree's `WindowManager.java` (`FLAG_LAYOUT_IN_SCREEN = 0x00000100`, `FLAG_LAYOUT_NO_LIMITS = 0x00000200`) and upstream. Upstream notes that `FLAG_NOT_FOCUSABLE` implies `FLAG_NOT_TOUCH_MODAL`; setting both explicitly is harmless.

**Bluetooth enable.** Upstream warns that `BluetoothAdapter.enable()` always fails and returns false for apps targeting API 33+. AOPC's page [17-aopc-ui](17-aopc-ui.md) records that the Bluetooth quick-settings tile was moved off that path onto the stock `QSTile`. Upstream also notes the deprecation exemptions (Device Owner, Profile Owner, system apps); AOPC's SystemUI qualifies, but the stock-tile route is better.

## Traps and caveats

- **The upstream website is not the tree.** `developer.android.com` describes the current release; AOPC compiles against `material3` 1.5.0-alpha16 prebuilts. When they differ, the AAR wins. Read the `*-sources.jar` next to the AAR.
- **Compose is not in the tree as source.** `platform/frameworks/support` is not in the manifest. The libraries are AARs under `prebuilts/sdk/current/androidx/m2repository/`, and `tools/compose-closure.py` walks the module graph.
- **The libraries cannot be updated on this branch.** The `platform/prebuilts/sdk` pin is the `android-17.0.0_r2` tag, and each version's `Android.bp` is generated. A newer Compose means a manifest bump and a rebuild.
- **`MaterialTheme` has two overloads; the short one drops the motion scheme.** The four-argument form forwards the inherited `motionScheme`; the five-argument form takes it. Calling the short one cannot set it.
- **`MaterialExpressiveTheme` is a no-op in 1.5.0-alpha16.** Its flag is read by nothing else in the library, so it costs an experimental opt-in and changes nothing.
- **A theme's motion scheme is not the app's motion.** The shell has a design bundle; the key mapper is Material's own and takes Material's scheme. Do not give the shell Material's springs, and do not give the key mapper Boringdroid's tokens.
- **`expressiveLightColorScheme()` is light-only and experimental.** It is not a drop-in for a dark-capable theme and carries `@ExperimentalMaterial3ExpressiveApi`.
- **`MotionScheme` is not experimental; `MaterialExpressiveTheme` is.** The opt-in is on the theme composable and the palette helper, not the interface.
- **An owner set after `setContent()` is too late.** `createComposition()` resolves the `LifecycleOwner` when `setContent` runs.
- **The two apps' themes are not one design system.** The shell uses Material's own tokens now, and the key mapper uses Material's own; their motion schemes still differ on purpose. `aopc-keymapper/AGENTS.md` records the same caveat.
- **The default composition strategy already disposes on detach.** A missing `disposeComposition()` is only a bug for a view that is never attached, which is not AOPC's case.
- **`fromToken` uses the receiver, not a global table.** It is an extension on `MotionScheme` and dispatches to the scheme in the theme. Searching for `.motionScheme.` on one line misses the call because it spans three lines.
- **`FloatingActionButtonMenu`'s stagger does not come from the theme.** It reads `MotionSchemeKeyTokens.SlowEffects.value()`, a global token, and adjusts it only `if (staggerAnimSpec is SpringSpec<Int>)`, a safe type check, not a cast. A scheme built from tweens cannot make it fail; it simply is not the scheme's spec.

Sources: the tree's `material3-android-1.5.0-alpha16-sources.jar` and `ui-android-1.12.0-alpha01-sources.jar`; `android_17/frameworks/base/core/java/android/view/WindowManager.java`; `aopc-ui/app/src` and `aopc-keymapper/app/src`; the Android Developers reference for `ComposeView`, `AbstractComposeView`, `ViewCompositionStrategy`, `MaterialTheme`, `MotionScheme`, `WindowManager.LayoutParams` and `BluetoothAdapter`; Google's Maven metadata for `androidx.compose.material3`; and `git ls-remote` against `android.googlesource.com/platform/prebuilts/sdk`. No image build was run and the shell's half was not measured on the system; the key mapper's half was run on the system.
