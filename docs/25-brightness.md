# 25. The brightness floor

Every brightness slider on this port stopped at **a third of the panel**, and the
display would not dim below it. The cause is not the slider and not the panel:
it is the framework's *declared* brightness minimum, which is a policy number,
turned into a backlight value by the HAL's HLG curve.

## 1. The complaint

The AOPC Action Center's brightness slider (bottom of the panel) and the
platform's own brightness row (in the volume panel) both refused to go below
about 30 %, and the display stayed visibly bright at that point. Dragging to
the far left moved the slider but the screen did not get darker.

## 2. What the display reports

    $ adb shell dumpsys display | grep -E 'brightnessMinimum|brightnessMaximum'
      brightnessMinimum 0.035433073, brightnessMaximum 1.0,
      brightnessDefault 0.39763778, brightnessDim 0.05

0.035433073 is not a hardware number. It is AOSP's own
`config_screenBrightnessSettingMinimum` (10) read through the framework's
scale, which is `(value - 1) / 254` for a setting that runs 1..255 -- so
9/254 = 0.035433073. It is a *policy* floor: the smallest brightness the
framework will hand out.

## 3. The HAL turns that floor into a third of the panel

The display's backlight is the laptop's internal panel, `intel_backlight`,
whose maximum is 400. The HAL writes it in
`external/drm_hwcomposer/utils/SysfsBacklightController.cpp`, and because the
panel's `scale` file says `unknown` the HAL treats it as passthrough and
applies the **HLG OETF** itself
(`external/drm_hwcomposer/utils/BacklightController.cpp`, `HlgOetf`):

    hlg = linear * 12
    ret = sqrt(hlg) * 0.5            if hlg <= 1
    ret = A * log(hlg - B) + C        otherwise

Measured on the live device (2026-12-01), the framework's brightness against
the backlight the driver was given:

| framework's brightness | backlight (of 400) | of the panel |
|---|---|---|
| 0.0 | 0 | 0 % |
| 0.035433073 (the floor) | **130** | **32.6 %** |
| 0.05 | 154 | 38.5 % |
| 0.2 | 277 | 69.3 % |
| 1.0 | 400 | 100 % |

Every number matches the OETF exactly. So the slider's left end -- the
framework's floor -- was a third of the panel, in every slider on the device.

Two things follow, and both matter:

- The panel has **no floor of its own**. The driver stores 0, 1, 50, 129, 130
  and 200 without complaint (measured), so the backlight can go to zero.
- The framework does **not** clamp the virtual brightness: `cmd display
  set-brightness 0.0` is accepted and the backlight goes to 0 (measured). The
  slider was the only thing holding the display up.

## 4. Where the floor is set

`DisplayInfo.brightnessMinimum` comes from
`DisplayDeviceConfig.getBrightnessMinimum()`, which is
`getBrightnessFromBacklight(mBacklightMinimum)`, and `mBacklightMinimum`
comes from the framework's resources:

    DisplayDeviceConfig.loadBrightnessConstraintsFromConfigXml()
      min = getFloat(R.dimen.config_screenBrightnessSettingMinimumFloat)
      max = getFloat(R.dimen.config_screenBrightnessSettingMaximumFloat)
      if (min == INVALID || max == INVALID) { ...the int versions... }
      else { mBacklightMinimum = min; mBacklightMaximum = max; }

Both floats have to be valid, and AOSP's own comment on the pair says *"Set
this to 0.0 to allow screen to go to minimal brightness"*.

The port's overlay
(`device/aopc/aopc/overlay/frameworks/base/core/res/res/values/config.xml`)
now sets them:

    <item name="config_screenBrightnessSettingMinimumFloat" format="float" type="dimen">0.000833</item>
    <item name="config_screenBrightnessSettingMaximumFloat" format="float" type="dimen">1.0</item>

0.000833 is the value that puts the panel at **5 %**: the inverse of the OETF's
square-root branch, `(2 * 0.05)^2 / 12`. It is the panel's 5 %, not the
slider's: the slider's left end is the framework's minimum by construction, and
the framework's minimum is what the HAL turns into a backlight value.

## 5. The slider and the panel agree again

The framework's own maths is the HLG curve inverted, and it is the same
function on both sides:

    BrightnessUtils.convertGammaToLinearFloat(gamma, min, max)   // the slider
    BacklightController::HlgOetf(linear)                          // the HAL

With the floor at 0.000833 the round trip is exact in the dark half, so the
slider's position *is* the backlight fraction:

| slider | panel |
|---|---|
| 0 % | 5 % |
| 50 % | 25 % |
| 100 % | 100 % |

The shell's slider and the platform's own brightness row both use the
framework's conversion, so they agree with each other and with the panel.

## 6. The shell's own bug

`BrightnessController.readGamma()` clamped the *remembered* position into the
display's **linear** range, which is 0..1: a remembered gamma of 40000 came
back as 1, and the slider started at the far left with the display at its
brightest. The remembered value is a gamma and is now clamped into the gamma
space.

## 7. The traps

- **The display's minimum is not the panel's.** It is a number in a policy
  file, and the HAL's curve decides what it means on the wire.
- **The framework's floor is a floor for every slider**, including the
  platform's own: fixing it in the shell alone would have left the volume
  panel's brightness row where it was.
- **The persisted setting cannot express zero.** The setting runs 1..255 and
  maps to 0..1, so the smallest value it can hold is 1, which is the
  brightness 0. The framework constrains the restored value to the floor
  (`DisplayBrightnessController`, `MathUtils.constrain(brightness,
  mCurrentMinBrightness, mCurrentMaxBrightness)`), so a device parked at the
  floor comes back at the floor (5 % of the panel) and not black.
- **The dim layer is not needed here.** The framework can dim below the panel
  minimum with a compositor layer, but this panel's backlight goes to zero on
  its own, so the value itself is enough.
- **The curve lives in the HAL, so the number in the overlay is tied to it.**
  If the panel's `scale` file ever says `linear`, the HAL stops applying the
  OETF and the floor has to be the plain 0.0.

## 8. Not claimed

- The **image is not rebuilt**: the build was stopped on purpose, so the floor
  is in the source and the running port still has AOSP's 0.035433073. The
  measurement of the new floor needs the build.
- The **platform's volume panel could not be opened over adb** on this port
  (the volume key and the taskbar's sound glyph both do nothing visible), so
  its brightness row was never seen on the device. The floor it shares with
  the shell's slider is the framework's, and that is what was measured.
