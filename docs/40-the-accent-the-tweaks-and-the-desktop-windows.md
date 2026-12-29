# 40: The accent, the tweaks, and the desktop windows

These changes in `aopc-ui` add Material You accents to the shell, a settings panel with three sections, desktop window controls, and access to system settings usually buried by the stock Settings app.

## The accent comes from the platform

The shell does not compute its own palette. Android 17's Theme Service (`com.android.server.theming`) owns the Material You palette: it takes a seed colour and a palette style, runs Google's Monet engine, and applies the result as a runtime resource overlay on the framework. The palette lands on `android.R.color.system_*`, where Compose's `dynamicLightColorScheme()` and `dynamicDarkColorScheme()` read it.

The shell uses Material You by asking the platform for the palette. There is no second HCT implementation and no second palette, so the shell's colours and the system's colours cannot disagree.

### Contract with the Theme Service

The service stores the user's theme settings as a JSON blob in `Settings.Secure.THEME_CUSTOMIZATION_OVERLAY_PACKAGES` and watches that setting: a write triggers palette regeneration and overlay re-application. The shell writes the setting (SystemUI holds `WRITE_SECURE_SETTINGS`) and observes it.

The JSON keys are the platform's own, written by `ThemeSettingsManager.toJson()`:

| key | meaning |
|---|---|
| `_applied_timestamp` | when the settings were written |
| `android.theme.customization.theme_style` | palette style (`TONAL_SPOT`, `VIBRANT`, …) |
| `android.theme.customization.color_source` | `home_wallpaper` or `preset` |
| `android.theme.customization.seed_color_list` | seed colours as `RRGGBBAA` strings |
| `android.theme.customization.system_palette` | primary colour (platform legacy key) |
| `android.theme.customization.accent_color` | accent colour (platform legacy key) |

The two legacy keys are required. `ThemeSettingsManager.fromJson` gives `system_palette` precedence over the first `seed_color_list` entry and `accent_color` over the second. Updating only the list would leave the old legacy values in force. The shell writes all five keys the way the platform does.

An unknown style name breaks the whole blob. The style is parsed with `ThemeStyle.valueOf()`, and the valid set is narrower than the style constants: `SPRITZ`, `CONTENT`, `CLOCK` and `CMF` are not accepted for the style field. The shell offers only `TONAL_SPOT`, `VIBRANT`, `EXPRESSIVE`, `RAINBOW`, `FRUIT_SALAD` and `MONOCHROMATIC`.

When the colour source is `home_wallpaper`, `ThemeManagerImpl.getEffectiveSeedColors()` uses the platform's own wallpaper extraction and keeps stored seeds only as fallback when the wallpaper cannot be read. The "Wallpaper" picker entry is therefore real Material You; the seed stored with it is a placeholder.

### Seed colours

A seed is not a colour but the root of a palette. The shell offers Material's baseline purple (`#6750A4`), the platform's fallback blue (`ColorScheme.GOOGLE_BLUE`, `#1B6EF3`) and six more chosen far apart in hue.

### Measurement on AOPC

Measured on AOPC at 192.168.31.182:33445 before any shell code was written, by writing the setting by hand and observing pixels:

    adb shell settings put secure theme_customization_overlay_packages       '{"_applied_timestamp":...,"android.theme.customization.theme_style":"TONAL_SPOT",
        "android.theme.customization.color_source":"preset",
        "android.theme.customization.seed_color_list":["FF0061A4"],
        "android.theme.customization.system_palette":"FF0061A4",
        "android.theme.customization.accent_color":"FF0061A4"}'

`dumpsys theme` reported the new seed within a second, and the taskbar's surface pixels changed from `(23, 21, 28)` under the purple seed to `(20, 23, 28)` under the blue seed and `(13, 19, 54)` under the `VIBRANT` style. The platform's accent reaches the shell.

This measurement ran with the shell's source unchanged because the shell already read `dynamicDarkColorScheme()`. What was missing was the user's choice and the shell noticing when the choice changed.

## Settings panel

The shell's settings were previously a single flat list of six dock rows. They are now a drill-down: a root page naming three sections, with a page for each.

| page | contents |
|---|---|
| **Appearance** | accent (wallpaper colours or one of the seeds), palette style, light/dark choice |
| **Taskbar** | the dock rows: auto size, size and icon sliders, auto-hide, stock shade, restore default pins |
| **AOPC-Tweaks** | desktop settings buried by the stock Settings app |

The panel measures itself (`WRAP_CONTENT`) and scrolls when taller than the screen, so a short page is not a tall box and the tweaks page is not cut off.

The light/dark choice is system-wide: it writes `Settings.Secure.UI_NIGHT_MODE`, so the whole system changes rather than just the shell.

## AOPC-Tweaks

Every row maps to a real framework setting, and each was checked in the framework before being offered. A row writing a key nothing reads does nothing, and a row writing a key to the wrong table is rejected.

| row | key | table | purpose on a desktop |
|---|---|---|---|
| Let every app be resized | `force_resizable_activities` | Global | makes a fixed-layout app resizable so it can be snapped |
| Show fixed-layout apps in windows | `enable_non_resizable_multi_window` | Global | places a portrait-locked app in a letterboxed window instead of refusing |
| A desktop on the second display | `force_desktop_mode_on_external_displays` | Global | desktop on an attached monitor (needs restart) |
| Mouse pointer speed | `pointer_speed` | **System** | pointer control buried under *Languages* in the stock app |
| Show the pointer position | `pointer_location` | **System** | debug aid that is useful on a desktop |
| Show touches | `show_touches` | **System** | same |
| Long press duration | `long_press_timeout` | Secure | a desktop wants a shorter hold than the accessibility-tuned default |
| Animation speed | `window_animation_scale`, `transition_animation_scale`, `animator_duration_scale` | Global | one control for the three keys the framework reads separately |
| Freeze background apps | `cached_apps_freezer` | Global | freezing costs a cold start and buys little on a PC with spare memory |
| Keep the screen on while plugged in | `stay_on_while_plugged_in` | Global | a PC on mains should not blank its screen |
| Do not warn when leaving fullscreen | `immersive_mode_confirmations` | Secure | removes the "swipe down to exit" toast; not exposed by any Settings app |
| Show notification badges | `notification_badging` | Secure | optional removal of badge clutter |
| Developer options | `development_settings_enabled` | Global | gate to the Developer options entry |

### Table restrictions and omitted settings

- The table is part of each row. `pointer_speed`, `show_touches` and `pointer_location` are in `Settings.System.PRIVATE_SETTINGS`; the provider throws "You cannot change private secure settings" if they are written to Secure, while they are valid in System.
- Animation scales are written as keys, not through the API. `IWindowManager.setAnimationScale()` requires `SET_ANIMATION_SCALE`, which SystemUI does not hold. WMS observes the Global keys live.
- `low_power` is not written. The battery-saver state machine owns that key and would conflict with a writer; use `PowerManager.setPowerSaveModeEnabled()`.
- The desktop-windowing developer options are not offered. `override_desktop_mode_features` and `override_desktop_experience_features` do not work because the aconfig flag `show_desktop_windowing_dev_option` is off, so the framework never reads the keys, and SystemUI cannot write DeviceConfig (`WRITE_DEVICE_CONFIG` is `signature|verifier|configurator`). AOPC gets its desktop behaviour from build-time config and sysprops.
- `disable_secure_windows` is not offered. It works on a `userdebug` build and would put a password field into every screenshot.
- `adb_enabled` is not offered, and there is no "USB debugging" row. The key is the framework's USB transport switch, and turning it off calls `stopAdbd()` (`AdbService.java:407`), stopping adbd when the WiFi transport is also off. On AOPC it is off: AOPC's adb is the TCP transport on 33445 served by adbd (measured: `adb_enabled` is 1, `adb_wifi_enabled` is 0, and adbd owns the socket on 33445). The switch would stop AOPC's only access path. AOPC has no USB gadget, so there is no USB debugging to enable.
- `hide_error_dialogs` is not a toggle. It is the desktop "do not interrupt me" control, but it is also the only signal that an app died, so it should be a deliberate action.
- `policy_control` is a dead key in this tree: its observer is registered but its URI is never handled.

## Desktop windows

### Snapping

The context menu of a running app shows snap layouts: six small pictures of the display with the window's new area filled in, covering the two halves and four quarters.

- A snapped window is a window: the mode changes to `FREEFORM` in the same transaction as the bounds, because a fullscreen task ignores a bounds request. A maximised task comes back as a half-screen window.
- The snap rectangle is the stable area, the display without the stock status bar, so a snapped window never starts under the status bar.
- Halves split the width and quarters split both dimensions, so a quarter is exactly half of a half and adjacent window edges align.

### Window preview

Resting the pointer on a running app's icon opens a card listing that app's windows: each window's name, its size, and actions to bring it forward or close it.

The card is a window switcher, not a thumbnail. The framework does not give a process running inside SystemUI a thumbnail of a running task: there is no `android.app.ThumbnailManager` in this tree, and AMS does not fill the thumbnail field of `getRunningTasks()`. The card shows the information the shell does have. Hovering over the card keeps it open so the pointer can move from the icon to the card.

## Source files

| file | contents |
|---|---|
| `aopc-ui/.../theme/SystemAccent.kt` | accent engine: seeds, styles, JSON contract, write and observation |
| `aopc-ui/.../theme/AopcTheme.kt` | theme keyed on the accent so a new palette is read, not cached |
| `aopc-ui/.../settings/SettingsWindow.kt` | settings panel window |
| `aopc-ui/.../settings/SettingsPanel.kt` | root page, header, Taskbar page |
| `aopc-ui/.../settings/AppearancePage.kt` | accent swatches, style chips, theme chips |
| `aopc-ui/.../settings/TweaksPage.kt` | AOPC-Tweaks rows |
| `aopc-ui/.../settings/Tweaks.kt` | typed facade over the three settings tables |
| `aopc-ui/.../taskbar/DesktopWindows.kt` | snap layouts and window preview card |
| `aopc-ui/.../wm/TaskActions.kt` | `snapTask()` and snap rectangles |

## Traps

- An unknown style name breaks the whole settings blob.
- The legacy keys take precedence over the seed list; writing one without the other is silently overridden.
- `ensureStarted()` is called from a composable. It is idempotent and guarded, but it is a side effect in composition and should also be called from the overlay's startup.
- The panel's height is bounded by the screen. There is no Activity bounding the floating window, so the panel caps itself at screen height minus the window margin.
- The window preview and the context menu belong to the same icon. The preview stays closed while the menu is open to prevent them conflicting.
