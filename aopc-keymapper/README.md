# Games Manager (`aopc-keymapper`)

The app side of the AOPC game key mapper: it picks a game, manages its input
profiles and per-game identity toggle, stages the selected layout into the
framework (`inputflinger` does the actual injection), and runs the live overlay
while the game is in front.

Sources are Kotlin (`GamesManager` in `app/Android.bp`). The screens use
**Jetpack Compose with Material 3** from the tree's prebuilts; the live play-mode
controls use plain framework views inside `WindowManager` windows. The wire
format, sensitivity math, and geometry live in the app's **native C library**
(`app/src/main/cpp/aopc_model.c`).

It is installed from `device.mk` as a platform-signed priv-app.

## Architecture

| File / path | What it does |
|---|---|
| `MainActivity.kt` | Game list, status strip, and preset controls (`GameList.kt` decides which apps appear) |
| `GameActivity.kt` | Per-game page: `desktop` / `gamepad` profiles, Fullscreen toggle, clean-data switch, **Identity** switch, and **Launch** (arms mapping, starts overlay, brings an already-running game to front without killing it) |
| `MapperService.kt` | Live overlay: floating bar, on-screen controls, mouse panel, editor, HUD, and engine state updates |
| `MapDocument.kt` | Game layout schema matching the native engine (`isSight()`, `boardLabel()`, `newControlSpot()`) |
| `Identity.kt` | Per-game identity toggle writing `/data/aopc/identity/identity.apps` through the control daemon (read by the framework at fork time; takes effect on next launch) |
| `ControlClient.kt` | Socket client for the port control daemon (`CLOSE`, `CLEAR`, daemon restart) |
| `Profiles.kt` | Slot selection (`desktop` / `gamepad`) and document resolution order |
| `Catalog.kt` | Loads, validates, fetches, imports, and resets `res/raw/keymaps.json` |
| `Sensitivity.kt`, `MousePrefs.kt` | Mouse sensitivity model and per-mouse settings |
| `StateBlob.kt` | Binary state blob pushed back from the native engine |
| `ControlView.kt` | Plain `View` for play-mode controls |
| `app/src/main/cpp/aopc_model.c` | Model: wire format, sensitivity arithmetic, geometry (plain C, no Android deps) |
| `app/src/main/cpp/jni_bridge.c` | JNI bridge to `aopc_model.c` |
| `res/raw/keymaps.json` | Shipped presets (13 game packages + `"default"` fallback) |
| `tools/check-keymaps.py` | Offline validator for `keymaps.json` |

The native injection engine lives outside this directory in the AOSP patch
series: `patches/android/frameworks/native/` (`GameKeyMapper.{cpp,h}`) and
`patches/android/frameworks/base/` (Java bridge & observers).

## Key Features & Recent Changes

- **Sight controls (`pov` and `free look`):** Treated as sights via `MapDocument.isSight()`. New sights land at the center of the screen when free (falling back to the bottom if occupied), are shown in the editor for placement, and are **not drawn over the game** during play.
- **Board labels:** Single-key controls display their bound key (`F`, `MOUSE_LEFT`, `MOUSE_MOVE`); multi-key controls (such as the `Move` stick) display their control name.
- **Leaner overlay bar & permissions:** The non-functional `←` Back button was removed from the floating bar along with its `INJECT_EVENTS` permission and privapp allowlist entry. The signature permissions in `AndroidManifest.xml` are `FILTER_EVENTS`, `REAL_GET_TASKS`, and `SYSTEM_ALERT_WINDOW`.
- **F12 hotkey:** Brings the overlay back for a mapped game without starting the mapper on unmapped games launched manually.
- **Physical-match mouse sensitivity:** Look controls default to the physical display-to-mouse match (e.g. `~0.20` on 161.48 dpi / 800 dpi mouse instead of `1.00`). Explicit player-chosen values are persisted in JSON even when they match the default.
- **Engine fixes (framework patch series):** 21-field pan-bounds parsing (`>= 19`), separate analog stick pointer/anchor, modifier-aware mouse click swallowing, focus-flag updates under lock, eat-release-once across focus changes, and axis-edge preservation on refused cancels.
- **Expanded preset catalog:** 14 entries total (13 game packages including `com.dts.freefireth` imported from Panda Mouse Pro 16.2, plus the `"default"` fallback).

## Build, Stage & Test

`aopc-keymapper/` is the source of truth tracked in git. Always stage it into
`android_17/vendor/aopc/keymapper` before building:

```sh
./tools/stage-keymapper.sh                      # stage into android_17/vendor/aopc/keymapper
./tools/build-keymapper-apk.sh                  # -> out/aopc-keymapper/GamesManager.apk (platform-signed)
./tools/build-keymapper-apk.sh --release        # -> out/aopc-keymapper/GamesManager-release.apk
```

### Verification

```sh
./tools/host-tests/run-host-tests.sh            # pure Kotlin host suite (fast, no device)
./tools/test-keymapper-native.sh                # C model unit tests
python3 aopc-keymapper/tools/check-keymaps.py   # validate res/raw/keymaps.json
./tools/build-keymapper-tests.sh                # build, install, and run device test harness
./tools/precheck.sh                             # repo preflight gate
```

## Signing

Two builds, two keys:

| Build | Key | Notes |
|---|---|---|
| Default (system build) | **Platform key** | Required for signature permissions (`FILTER_EVENTS`, `REAL_GET_TASKS`, `SYSTEM_ALERT_WINDOW`). Matches the image build. |
| `--release` | **Your own keystore** | Launcher and presets signed for store distribution. Cannot perform privileged mapping calls; the app reports this on screen. |

The release keystore is created on first use outside the repository (override
with `AOPC_KEYMAPPER_KEYSTORE` and `AOPC_KEYMAPPER_KEYSTORE_PASSWORD`). Never
commit keystores or signing keys.

## Preset Catalog

`keymaps.json` holds one entry per package with `desktop` and `gamepad` slots:

```json
{
  "version": 1,
  "layouts": {
    "com.example.game": {
      "desktop": {
        "bindings": [
          {"key": "KEYCODE_W", "type": "joystick", "stick": 0, "x": 0.14, "y": 0.72, "r": 0.11, "dx": 0, "dy": -1}
        ]
      },
      "gamepad": {
        "bindings": [
          {"key": "AXIS_X+", "type": "joystick", "stick": 0, "x": 0.14, "y": 0.72, "r": 0.11, "dx": 1, "dy": 0}
        ]
      }
    },
    "default": {
      "desktop": {"bindings": []},
      "gamepad": {"bindings": []}
    }
  }
}
```

- **Keys:** `KEYCODE_*`, `MOUSE_LEFT|RIGHT|MIDDLE|MOVE`, `WHEEL_UP|DOWN`, or gamepad axes `AXIS_<NAME>[+-]` (`AXIS_X+`, `AXIS_RTRIGGER-`). `KEYCODE_HOME` and `KEYCODE_BACK` are intentionally ignored by the engine.
- **Types:** `tap` (default), `hold`, `toggle`, `rapid`, `joystick`, `aim`, `swipe`, `pov`, `shoot`, `free look`, `zoom`, `multiply`, `order`, `recoil`, `precision`.
- **Coordinates & modifiers:** `x`, `y`, `r` are panel fractions; `dx`, `dy` direct sticks/swipes (on `recoil`, `dx` is pull-down rate `0..0.5`, default `0.05`). Duplicate keys are allowed — the engine fires every binding a key owns. Modifier keys (`KEYCODE_SHIFT_LEFT`, etc.) can gate bindings.

### Resolution Order

For each launch slot, the first match wins (checking `<package>` first, then `"default"` within each catalog):

1. `files/maps/<package>/<slot>.json` — user-edited layout
2. `files/keymaps.json` — fetched (**Fetch**) or imported (**Import**)
3. `res/raw/keymaps.json` — shipped copy in the APK

**Reset presets** deletes only layer 2. Fetch/import validates the full file
before replacing it (capped at 1 MiB, valid JSON, every slot has a `bindings`
array). The remote catalog URL lives in `res/values/config.xml:catalog_url`.

Validate before committing catalog edits:

```sh
./aopc-keymapper/tools/check-keymaps.py             # shipped catalog
./aopc-keymapper/tools/check-keymaps.py other.json  # custom catalog
```

## Related Documentation

- [`aopc-keymapper/AGENTS.md`](AGENTS.md) — module-specific guide and traps
- [`docs/21-keymapper.md`](../docs/21-keymapper.md) — architecture and engine notes
- [`docs/32-the-mouse-sensitivity-and-the-shoot-key.md`](../docs/32-the-mouse-sensitivity-and-the-shoot-key.md) — sensitivity model and defaults
- [`docs/53-panda-mouse-16-2-and-our-keymapper.md`](../docs/53-panda-mouse-16-2-and-our-keymapper.md) — Panda Mouse Pro 16.2 comparison

## License

Licensed under the **AOPC Non-Commercial Share-Alike License, Version 1.0** — see [`LICENSE`](LICENSE).
