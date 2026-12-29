# The brightness floor

Brightness sliders on AOPC stopped at about one third of the panel level, and the display would not dim below it. The cause was neither the slider nor the panel: it was the framework's declared brightness minimum, a policy value converted to a backlight value by the HAL's HLG curve.

## Symptom

The AOPC Action Center's brightness slider (bottom of the panel) and the platform's brightness row in the volume panel both refused to go below about 30%, and the display stayed visibly bright. Dragging to the far left moved the slider without darkening the screen.

## What the display reports

    $ adb shell dumpsys display | grep -E 'brightnessMinimum|brightnessMaximum'
      brightnessMinimum 0.035433073, brightnessMaximum 1.0,
      brightnessDefault 0.39763778, brightnessDim 0.05

`0.035433073` is not a hardware value. It is AOSP's `config_screenBrightnessSettingMinimum` (10) read through the framework scale `(value - 1) / 254` for a setting running 1..255: `9/254 = 0.035433073`. It is a policy floor: the smallest brightness the framework will issue.

## HAL conversion

The backlight is the laptop's internal panel, `intel_backlight`, with maximum 400. The HAL writes it in `external/drm_hwcomposer/utils/SysfsBacklightController.cpp`. Because the panel's `scale` file says `unknown`, the HAL treats it as passthrough and applies the HLG OETF itself (`external/drm_hwcomposer/utils/BacklightController.cpp`, `HlgOetf`):

    hlg = linear * 12
    ret = sqrt(hlg) * 0.5            if hlg <= 1
    ret = A * log(hlg - B) + C       otherwise

Measured on the live system 2026-12-01:

| Framework brightness | Backlight (of 400) | Panel level |
|---|---|---|
| 0.0 | 0 | 0% |
| 0.035433073 (the floor) | 130 | 32.6% |
| 0.05 | 154 | 38.5% |
| 0.2 | 277 | 69.3% |
| 1.0 | 400 | 100% |

Every value matches the OETF exactly. The slider's left end (the framework floor) was one third of the panel on every slider.

Two further measurements:

- The panel has no floor of its own. The driver accepts 0, 1, 50, 129, 130, and 200 without complaint, so the backlight can reach zero.
- The framework does not clamp virtual brightness: `cmd display set-brightness 0.0` is accepted and the backlight reaches 0. The slider was the only thing holding the display up.

## Where the floor is set

`DisplayInfo.brightnessMinimum` comes from `DisplayDeviceConfig.getBrightnessMinimum()`, which is `getBrightnessFromBacklight(mBacklightMinimum)`. `mBacklightMinimum` comes from framework resources:

    DisplayDeviceConfig.loadBrightnessConstraintsFromConfigXml()
      min = getFloat(R.dimen.config_screenBrightnessSettingMinimumFloat)
      max = getFloat(R.dimen.config_screenBrightnessSettingMaximumFloat)
      if (min == INVALID || max == INVALID) { ...the int versions... }
      else { mBacklightMinimum = min; mBacklightMaximum = max; }

Both floats must be valid. AOSP's comment on the pair says: "Set this to 0.0 to allow screen to go to minimal brightness".

The AOPC overlay (`device/aopc/aopc/overlay/frameworks/base/core/res/res/values/config.xml`) now sets:

    <item name="config_screenBrightnessSettingMinimumFloat" format="float" type="dimen">0.000833</item>
    <item name="config_screenBrightnessSettingMaximumFloat" format="float" type="dimen">1.0</item>

`0.000833` puts the panel at 5%: the inverse of the OETF's square-root branch, `(2 * 0.05)^2 / 12`. It is the panel's 5%, not the slider's. The slider's left end is the framework minimum by construction, and the HAL converts that minimum into a backlight value.

## Slider and panel alignment

The framework's conversion is the inverted HLG curve, the same function on both sides:

    BrightnessUtils.convertGammaToLinearFloat(gamma, min, max)   // the slider
    BacklightController::HlgOetf(linear)                          // the HAL

With the floor at `0.000833`, the round trip is exact in the dark half, so slider position equals backlight fraction:

| Slider | Panel |
|---|---|
| 0% | 5% |
| 50% | 25% |
| 100% | 100% |

The shell's slider and the platform brightness row both use the framework conversion, so both agree with each other and the panel.

## `BrightnessController.readGamma()` bug

`BrightnessController.readGamma()` clamped the remembered position into the display's linear range (0..1). A remembered gamma of 40000 came back as 1, so the slider started at the far left while the display was at maximum brightness. The remembered value is a gamma and is now clamped into gamma space.

## Traps

- The display's minimum is not the panel's. It is a number in a policy file; the HAL curve determines what it means on the wire.
- The framework floor affects every slider, including the platform's own. Fixing only the shell would leave the volume panel's brightness row unchanged.
- The persisted setting cannot express zero. The setting runs 1..255 and maps to 0..1, so the smallest stored value is 1, which corresponds to brightness 0. The framework constrains the restored value to the floor (`DisplayBrightnessController`, `MathUtils.constrain(brightness, mCurrentMinBrightness, mCurrentMaxBrightness)`), so a system parked at the floor returns at the floor (5% of the panel), not black.
- The dim layer is not needed here. The framework can dim below the panel minimum with a compositor layer, but this panel's backlight reaches zero on its own, so the value itself is enough.
- The curve lives in the HAL, so the overlay value depends on it. If the panel's `scale` file ever reports `linear`, the HAL stops applying the OETF and the floor must be plain `0.0`.

## Not verified

- The image was not rebuilt at the time of writing; the floor is in the source while the running system still uses AOSP's `0.035433073`. Measuring the new floor requires the build.
- The platform volume panel could not be opened over adb on AOPC (the volume key and taskbar sound glyph produced no visible result), so its brightness row was never seen on AOPC. It shares the framework floor with the shell's slider, which is what was measured.
