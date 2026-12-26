package com.aopc.setupwizard.model

/**
 * What the five screens collected.
 *
 * An empty string means "leave it alone": a blank device name is not written
 * (the Settings homepage would have nothing to show) and an empty language is
 * not written (an empty locale list over the system's would take the system's
 * own language away).
 *
 * The rest has a default, because the wizard offers a choice in every step and
 * the defaults are the ones the port already has.
 */
data class Choices(
    val languageTag: String = "",
    val deviceName: String = "",
    val theme: Theme = Theme.LIGHT,
    val accent: Accent = Accent.PURPLE,
    val wallpaper: Wallpaper = Wallpaper.DARK,
    val timeZoneId: String = "",
    val keyboard: Keyboard = Keyboard.US,
)

/** Light or dark. The night mode is applied through the service, not by writing the setting. */
enum class Theme { LIGHT, DARK }

/**
 * The accent colour: the seed the platform's palette is built from.
 *
 * The five are the port's own accents -- the desktop's Appearance panel offers
 * these names and these seeds -- so a device set up here wears the same
 * accent a person would pick on the desktop.
 *
 * A seed is not a colour on its own: the platform's Monet engine builds the
 * whole scheme from it, the way Material You builds one from a wallpaper. The
 * circle the wizard draws is the seed itself, so what the person picks is
 * exactly what goes into the platform.
 *
 * The seeds are the **Material 3 dynamic accents**: the tone 80 of each hue's
 * tonal palette. They were the tone 40 before -- the dark half of the
 * palette -- and they read as drab next to the wallpaper; the light half of
 * the palette is what a person recognises as the colour. The values are the
 * platform's own Monet library's, computed from the same hues.
 *
 * The tone does not decide the palette: the platform's Monet engine builds
 * the whole scheme from the seed's *hue*, so the tone 40 and the tone 80 of
 * one hue give the same scheme. What the tone decides is the colour the
 * person is shown -- the circle on the theme screen, the swatch in the
 * shell's panel -- and the tone 80 is the tone the dark scheme's own
 * primary sits in.
 */
enum class Accent(val seed: Int) {
    PURPLE(0xFFCFBCFF.toInt()),
    BLUE(0xFFB0C6FF.toInt()),
    GREEN(0xFF85D98E.toInt()),
    AMBER(0xFFEDC065.toInt()),
    RED(0xFFFFB4AA.toInt()),
}

/**
 * The wallpapers the port ships: the dark one and the light one.
 *
 * There is no "keep the one that is there" any more: the picker offers the
 * two pictures and the first one is the one that is chosen to begin with.
 */
enum class Wallpaper(val assetName: String) {
    DARK("wallpapers/dark.jpg"),
    LIGHT("wallpapers/light.jpg"),
}

/**
 * The keyboard: the physical layout AND the IME's language.
 *
 * The layout is the keyboard's own ("keyboard_layout_english_us" and
 * "keyboard_layout_english_uk" are the names the platform's keyboard layout
 * table carries); the language is the LatinIME subtype that goes with it.
 */
enum class Keyboard { US, GB }
