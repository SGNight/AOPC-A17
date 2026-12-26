package com.aopc.keymapper

/**
 * Which of the editor's cards are open.
 *
 * <p>Several cards can be open at once, exactly as in XtMapper: checking the gear does not
 * uncheck the speed dial, and tapping an open button closes its own card. The port's own
 * segmented button is one-or-another and cannot untoggle, so the toggle row is a row of icon
 * buttons and the state lives here.
 *
 * <p>It is a class of its own, and not a field of the panel, so that it can be tested without
 * a Context -- the app's test harness carries no resources and the panel needs them.
 *
 * <p>It is a set of **functions over the mask**, and not a thing that holds one: the mask
 * itself lives in the panel's Compose state, because a composition cannot read a plain Java
 * field, and a second copy of the mask in this class would be a second answer to "which
 * cards are open" -- and two answers drift. So the panel owns the number and asks this
 * file what it means.
 */
internal object EditorCards {

    /** The card the gear opens: the keymapper's own settings. */
    const val GEAR = 0

    /** The card the chevron opens: the game controls. */
    const val CATALOG = 1

    /**
     * How many cards there are.
     *
     * <p>There were four: the options, the tuning, the shortcuts and the game controls.
     * The shortcuts card is gone — a shortcut is a physical key bound to an action, and
     * only the engine can bind one, and it has no shortcut table yet. Five rows that
     * say "None" and cannot be set are five rows that lie.
     *
     * <p>The tuning card is gone as well, and it is gone because its job moved: the
     * mouse's sensitivity belongs to a control and not to the layout, so it is set on
     * the control's own sheet — the sheet the dropdown opens. A card that sets every
     * look's numbers at once is the second way to say the same thing, and two ways to
     * say it is one way too many.
     */
    const val COUNT = 2

    /** Whether the card is open. */
    fun isOpen(mask: Int, card: Int): Boolean {
        return (mask and (1 shl card)) != 0
    }

    /**
     * Opens or closes the card. The new mask is the answer.
     *
     * <p>It never closes anything else: tapping an open button closes its own card and
     * leaves the others as they were.
     */
    fun toggle(mask: Int, card: Int): Int {
        return mask xor (1 shl card)
    }

    /**
     * Opens the card, and leaves an open card open.
     *
     * <p>Unlike {@link #toggle} this never closes anything, so it can be used to open a
     * card without knowing what the state was.
     */
    fun open(mask: Int, card: Int): Int {
        return mask or (1 shl card)
    }
}
