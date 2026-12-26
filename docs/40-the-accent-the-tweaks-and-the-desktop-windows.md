---
title: "40 — The accent, the tweaks and the desktop windows: what the shell gained in this round"
date: 2026-12-12
scope: aopc-ui
---

# 40 — The accent, the tweaks and the desktop windows

*2026-12-12. The ask: put Material You through the shell, give the user more than one
accent, add the desktop features the shell was missing, and surface the system settings
the stock Settings app buries. What follows is what was built, what it rests on, and what
was measured.*

---

## 1. The accent is the platform's, and that is the whole trick

**The shell does not compute a palette.** Android 17 ships a **Theme Service**
(`com.android.server.theming`) that owns the Material You palette: it takes a *seed
colour* and a *palette style*, runs Google's own Monet engine over them, and applies the
result as a runtime resource overlay on the framework. The palette therefore lands on
`android.R.color.system_*` — which is exactly where Compose's `dynamicLightColorScheme()`
and `dynamicDarkColorScheme()` read it from.

So the shell wears Material You because it **asks the platform for the palette**. That is
the difference between this and a hand-rolled theme: there is no second implementation of
HCT, no second palette, and no way for the shell's colours and the system's colours to
disagree.

### 1.1 The contract

The service keeps the user's theme settings as a JSON blob in
`Settings.Secure.THEME_CUSTOMIZATION_OVERLAY_PACKAGES` and **watches that setting**: a
write is picked up, the palette is regenerated, the overlay is re-applied. The shell
writes that setting (SystemUI holds `WRITE_SECURE_SETTINGS`) and observes it back.

The JSON keys are the platform's own — `ThemeSettingsManager.toJson()` writes exactly
these:

| key | meaning |
|---|---|
| `_applied_timestamp` | when the settings were written |
| `android.theme.customization.theme_style` | the palette style (`TONAL_SPOT`, `VIBRANT`, …) |
| `android.theme.customization.color_source` | `home_wallpaper` or `preset` |
| `android.theme.customization.seed_color_list` | the seed colours, as `RRGGBBAA` strings |
| `android.theme.customization.system_palette` | the primary (the platform's legacy key) |
| `android.theme.customization.accent_color` | the accent (the platform's legacy key) |

**The two legacy keys are not optional.** The platform's parser
(`ThemeSettingsManager.fromJson`) gives `system_palette` precedence over the *first*
entry of `seed_color_list`, and `accent_color` over the second. A write that updated
the list and not the legacy keys would be silently overridden by whatever was there
before. The shell writes all five the way the platform writes them.

**A style name the platform does not know breaks the whole blob.** The style is parsed
with `ThemeStyle.valueOf()`, and the valid list is narrower than the list of style
constants: `SPRITZ`, `CONTENT`, `CLOCK` and `CMF` are **not** accepted for the
style field. The shell offers only `TONAL_SPOT`, `VIBRANT`, `EXPRESSIVE`, `RAINBOW`,
`FRUIT_SALAD` and `MONOCHROMATIC`.

**The wallpaper's colours are the platform's, not the shell's.** When the colour source
is `home_wallpaper`, `ThemeManagerImpl.getEffectiveSeedColors()` uses the platform's own
extraction of the wallpaper's colours and keeps the stored seeds only as a fallback for a
wallpaper it cannot read. So "Wallpaper" in the picker really is Material You, and the
seed the shell stores with it is only a placeholder.

### 1.2 The seeds

A seed is not a colour — it is the **root** of a whole palette. The shell offers
Material's own baseline purple (`#6750A4`), the platform's own fallback blue
(`ColorScheme.GOOGLE_BLUE`, `#1B6EF3`) and six more, chosen to be far apart in hue so
that two of them are never hard to tell apart.

### 1.3 What was measured, on the live port

The mechanism was measured on the port (`192.168.31.182:33445`) **before** any of it was
written, by writing the setting by hand and looking at the pixels:

    adb shell settings put secure theme_customization_overlay_packages       '{"_applied_timestamp":...,"android.theme.customization.theme_style":"TONAL_SPOT",
        "android.theme.customization.color_source":"preset",
        "android.theme.customization.seed_color_list":["FF0061A4"],
        "android.theme.customization.system_palette":"FF0061A4",
        "android.theme.customization.accent_color":"FF0061A4"}'

`dumpsys theme` answered with the new seed within a second, and the **taskbar's own
pixels changed**: the bar's surface went from `(23, 21, 28)` under the purple seed to
`(20, 23, 28)` under the blue one and to `(13, 19, 54)` under the `VIBRANT` style.
The platform's accent reaches the shell, and the shell's theme is the platform's.

*(That measurement was done with the shell's own source unchanged, because the shell
already read `dynamicDarkColorScheme()`; what was missing was the user's **choice** and
the shell's ability to notice that the choice moved.)*

---

## 2. The settings panel: three sections

The shell's settings used to be one flat list of six rows about the dock. It is now a
**drill-down**: a root page that names the three sections, and a page for each.

| page | what it holds |
|---|---|
| **Appearance** | the accent (the wallpaper's colours or one of the seeds), the palette style, and the light/dark choice |
| **Taskbar** | the dock's own rows, unchanged: auto size, the size and icon sliders, auto-hide, the stock shade, restore the default pins |
| **AOPC-Tweaks** | the desktop settings the stock Settings app buries |

The panel measures itself (the window is `WRAP_CONTENT`) and scrolls when it outgrows
the screen, so a short page is not a tall box and the tweaks page is not cut off.

**The light/dark choice is the system's.** It writes `Settings.Secure.UI_NIGHT_MODE`,
so the choice is the whole system's and not the shell's alone: a shell that is dark on a
light system reads as a bug.

---

## 3. AOPC-Tweaks

Every row is a real system setting, and **every one of them was read out of the framework
before it was offered** — a row that writes a key nothing reads does nothing, and a row
that writes a key into the wrong table is rejected outright.

| row | key | table | what it is for on a desktop |
|---|---|---|---|
| Let every app be resized | `force_resizable_activities` | Global | a fixed-layout app becomes resizable, so it can be snapped |
| Show fixed-layout apps in windows | `enable_non_resizable_multi_window` | Global | a portrait-locked app sits in a window, letterboxed rather than refused |
| A desktop on the second display | `force_desktop_mode_on_external_displays` | Global | a desktop on an attached monitor (needs a restart) |
| Mouse pointer speed | `pointer_speed` | **System** | the one pointer control a PC user needs, buried under *Languages* in the stock app |
| Show the pointer position | `pointer_location` | **System** | a debug aid that is a real tool on a desktop |
| Show touches | `show_touches` | **System** | the same |
| Long press duration | `long_press_timeout` | Secure | a desktop wants a *short* hold, not the accessibility-tuned long one |
| Animation speed | `window_animation_scale`, `transition_animation_scale`, `animator_duration_scale` | Global | one control for the three, because the framework reads them separately |
| Freeze background apps | `cached_apps_freezer` | Global | on a PC with memory to spare, freezing buys nothing and costs a cold start |
| Keep the screen on while plugged in | `stay_on_while_plugged_in` | Global | a PC on mains should never blank its screen |
| Do not warn when leaving fullscreen | `immersive_mode_confirmations` | Secure | drops the "swipe down to exit" toast; **no Settings app exposes it at all** |
| Show notification badges | `notification_badging` | Secure | a desktop usually wants no badge clutter |
| Developer options | `development_settings_enabled` | Global | the gate to the Developer options entry |

### 3.1 The traps, and what is deliberately *not* there

- **The table is part of the row.** `pointer_speed`, `show_touches` and
  `pointer_location` are in `Settings.System.PRIVATE_SETTINGS`: the provider throws
  *"You cannot change private secure settings"* if they are written into the Secure
  table, and they are legal in the System table.
- **The animation scales are written as keys, not through the API.** The API
  (`IWindowManager.setAnimationScale()`) needs `SET_ANIMATION_SCALE`, which SystemUI
  does not hold. The Global keys are observed live by WMS, so the key is the way.
- **`low_power` is not written.** The battery-saver state machine owns that key and
  would fight a writer. The API (`PowerManager.setPowerSaveModeEnabled()`) is the way.
- **The desktop-windowing developer options are not offered.** `override_desktop_mode_features`
  and `override_desktop_experience_features` read as if they would work, and they do
  **not**: the aconfig flag behind them (`show_desktop_windowing_dev_option`) is off, so
  the framework never consults the key, and SystemUI cannot write DeviceConfig anyway
  (`WRITE_DEVICE_CONFIG` is `signature|verifier|configurator`). The port already gets
  its desktop behaviour from build-time config and sysprops.
- **`disable_secure_windows` is not offered.** It really works on a `userdebug` build,
  and it would put a password field into every screenshot.
- **`adb_enabled` is not offered, and there is no "USB debugging" row.** The key is
  the framework's USB transport's switch, and the framework watches it: turning it
  off calls `stopAdbd()` (`AdbService.java:407`), which stops adbd itself when the
  WiFi transport is off too. On this port it **is** off -- the port's adb is the TCP
  transport on 33445, and adbd is the process that serves it (measured on the port:
  `adb_enabled` is 1, `adb_wifi_enabled` is 0, and adbd is the owner of the socket
  on 33445). So the switch would stop the port's only way in. The port has no USB
  gadget either, so there is no USB debugging to turn on.
- **`hide_error_dialogs` is not offered as a toggle.** It is the desktop's "do not
  interrupt me", but it is also the only signal that an app died; it wants to be a
  deliberate action, not a switch that stays on.
- **`policy_control` is a dead key** in this tree: its observer is registered and its
  URI is never handled.

---

## 4. The desktop windows

### 4.1 Snapping

The context menu of a running app carries the **snap layouts**: six small pictures of the
display, each with the window's new home filled in. They are the two halves and the four
quarters.

- A snapped window is a **window**: the mode goes to `FREEFORM` in the same transaction
  as the bounds, because a fullscreen task ignores a bounds request. A maximised task
  comes back as a half-screen window.
- The rectangle is the *stable* area — the display without the stock status bar — so a
  snapped window never starts under the status bar.
- The halves split the width and the quarters split both, so a quarter is exactly a half
  of a half: the numbers agree, and a snapped window's own edges line up with the window
  next to it.

### 4.2 The window preview

Resting the pointer on a running app's icon opens a card with that app's windows: each
window's name, its own size, and the two things a user wants to do to a window they
cannot see — bring it forward and close it.

**It is a window switcher, not a picture, and that is deliberate.** The framework does not
hand a SystemUI-hosted process a thumbnail of a running task: there is no
`android.app.ThumbnailManager` in this tree, and AMS does not fill the thumbnail field
of `getRunningTasks()`. So the card shows what the shell *does* know. The card's own
hover keeps it open, because the pointer has to leave the icon to reach the card.

---

## 5. Where the code is

| file | what it holds |
|---|---|
| `aopc-ui/.../theme/SystemAccent.kt` | the accent engine: the seeds, the styles, the JSON contract, the write and the observation |
| `aopc-ui/.../theme/AopcTheme.kt` | the theme, now keyed on the accent so a new palette is *read* and not cached |
| `aopc-ui/.../settings/SettingsWindow.kt` | the panel's window |
| `aopc-ui/.../settings/SettingsPanel.kt` | the root page, the header, the Taskbar page |
| `aopc-ui/.../settings/AppearancePage.kt` | the accent swatches, the style chips, the theme chips |
| `aopc-ui/.../settings/TweaksPage.kt` | the AOPC-Tweaks rows |
| `aopc-ui/.../settings/Tweaks.kt` | the typed façade over the three settings tables |
| `aopc-ui/.../taskbar/DesktopWindows.kt` | the snap layouts and the window preview card |
| `aopc-ui/.../wm/TaskActions.kt` | `snapTask()` and the snap rectangles |

## 6. The traps

- **A style name the platform does not know breaks the whole settings blob** — see §1.1.
- **The legacy keys win over the seed list** — a write that updates one and not the other
  is silently overridden.
- **`ensureStarted()` is called from a composable.** It is idempotent and guarded, but
  it is a side effect in a composition; it belongs in the overlay's startup too.
- **The panel's height is the screen's.** There is no Activity to bound a floating
  window, so the panel caps itself at the screen's height less the window's margin.
- **The window preview and the context menu are both about the same icon.** The preview
  stays closed while the menu is open, or the two fight.
