# AOPC Setup Wizard

The first-boot setup flow (`com.aopc.setupwizard`, module `AopcSetupWizard`).
It is a platform-signed, privileged app using Compose Material 3 from the
tree's prebuilts. While the system is unprovisioned it is the single HOME and
`SETUP_WIZARD` activity, so the framework launches it at `systemReady` before
the lock screen.

## Flow

Five screens in `MainActivity`:

1. **Welcome** - choose the system language from the framework's locale list.
2. **Theme** - light/dark theme, one of five accent seeds (purple, blue, green,
   amber, red) and one of two wallpapers. The theme previews locally; accent
   and wallpaper are applied at the end.
3. **Region** - choose the timezone.
4. **Device name** - optional; blank keeps the current name.
5. **Finish** - summary, then a Material 3 progress indicator while the write
   plan runs in the background, before exiting on success.

The choices are held in `WizardState` and saved across activity recreation
because changing theme, accent or language reconfigures the activity.

`WritePlan` fixes the order of writes:

1. Device name (if nonblank)
2. Timezone (if nonblank)
3. Physical keyboard layout (US or GB)
4. IME subtype matching the keyboard language
5. Night mode through `UiModeManager`
6. Accent seed through `Settings.Secure.theme_customization_overlay_packages`
7. Provisioning bits (`device_provisioned`, `user_setup_complete`)
8. System locale through `LocaleManager`
9. Wallpaper image via `WallpaperManager`
10. Disable the wizard activity (skipped if provisioning failed)
11. Raise the lock screen

Failures on individual actions do not stop the rest, but an unprovisioned
system keeps the wizard enabled so the desktop is not left without HOME.

## Source layout

| Path | Responsibility |
|---|---|
| `app/src/main/java/com/aopc/setupwizard/MainActivity.kt` | Activity entry point, screen switching, background apply with spinner. |
| `WizardState.kt` | Step enum and saved instance state. |
| `model/Choices.kt` | Choice values, accent seeds, wallpapers, keyboards. |
| `model/WritePlan.kt` | Ordered list of write actions. |
| `model/Locales.kt`, `Layouts.kt`, `Subtypes.kt`, `Zones.kt` | Locale/layout/subtype/timezone models. |
| `apply/Applier.kt`, `AccentApplier.kt`, `ThemeApplier.kt`, `LocaleApplier.kt`, `Keyboard.kt` | Platform writes and error handling. |
| `ui/*.kt` | Compose screens and theme. |
| `app/tests/` | Offline JVM tests for the model. |

The app uses hidden framework APIs (`platform_apis: true`), holds
`WRITE_SECURE_SETTINGS`, `SET_KEYBOARD_LAYOUT`, `CHANGE_CONFIGURATION`,
`SET_TIME_ZONE`, `MODIFY_DAY_NIGHT_MODE`, `WRITE_SETTINGS`, `SET_WALLPAPER` and
`DEVICE_POWER`. The privileged permissions are allowlisted in
`device/aopc/aopc/permissions/privapp-permissions-com.aopc.setupwizard.xml`.

## Build and test

```sh
./tools/host-tests/run-setupwizard-tests.sh
./tools/stage-aopcsetupwizard.sh      # also copies wallpapers into app assets
./tools/build-aopcsetupwizard-apk.sh  # app-only -> out/aopc-setupwizard/AopcSetupWizard.apk
./build.sh android                    # shipping image build
```

The staging script copies `aopc-wallpapers`' dark and light images into the
staged app's `assets/wallpapers/`, because no binary is tracked in git. The
app-only APK is platform-signed; only `./build.sh android` puts it in the
image. `./tools/precheck.sh` reports staging drift.

## License

[AOPC Non-Commercial Share-Alike 1.0](LICENSE) - source-available,
non-commercial, share-alike; not OSI open source.
