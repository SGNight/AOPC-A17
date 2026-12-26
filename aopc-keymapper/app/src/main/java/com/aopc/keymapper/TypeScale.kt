package com.aopc.keymapper

/*
 * The app's type scale, in one place.
 *
 * The app is two halves: the Compose screens and the canvas-drawn overlay. The first reads
 * MaterialTheme.typography and the second reads the numbers here, and the two have to agree --
 * a card on a Compose screen and a control over the game are the same text, and it is the
 * same size.
 *
 * These four are Material 3's own roles, a step above Material's numbers. The port's
 * screen is wide -- 1920 pixels across -- and Material's 14 sp of body text is a thin line
 * on a panel that size, so the numbers here are a step up. The Compose half gets them from
 * Material's Typography, pinned to them; the canvas half gets them from here. One file
 * holds them, so the two halves cannot drift apart.
 *
 * A number that is not one of these four does not belong here. It belongs in the surface
 * that needs it, named there -- the board's key label says which role it uses.
 */

/**
 * The type scale both halves read.
 *
 * <p>The names are Material's role names, so a reader can look the size up: `titleLarge`
 * is 26 sp, `bodyMedium` is 16 sp, `bodySmall` is 14 sp and `labelLarge` is 16 sp.
 *
 * <p>They are sp and not dp because a size of type follows the player's font scale, and a
 * size of a shape follows the screen's density. The app's own geometry is in dp, and it
 * says so where it is used.
 */
internal object TypeScale {

    /** `titleLarge`: the screen's title and the board's key label. */
    const val TITLE_LARGE_SP = 26f

    /** `bodyMedium`: the body text of the framework half. */
    const val BODY_MEDIUM_SP = 16f

    /** `bodySmall`: the quietest line, under a control. */
    const val BODY_SMALL_SP = 14f

    /** `labelLarge`: a label that names a control or a state. */
    const val LABEL_LARGE_SP = 16f
}
