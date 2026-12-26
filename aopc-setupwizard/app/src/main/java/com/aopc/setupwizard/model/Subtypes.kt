package com.aopc.setupwizard.model

/**
 * An IME subtype, as the wizard needs it: the language it is, and the hash
 * that identifies it in `Settings.Secure.SELECTED_INPUT_METHOD_SUBTYPE`.
 */
data class SubtypeInfo(val languageTag: String, val hash: Int)

/**
 * Which subtype to switch to.
 *
 * The match is on the language tag, exactly. A near miss is worse than
 * nothing: English (US) asked for and English (UK) written would give the user
 * the other keyboard's spelling without saying so.
 */
object SubtypeMatch {

    fun pick(subtypes: List<SubtypeInfo>, wanted: String): SubtypeInfo? =
        subtypes.firstOrNull { it.languageTag.equals(wanted, ignoreCase = true) }
}
