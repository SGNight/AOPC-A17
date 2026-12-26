package com.aopc.setupwizard

import com.aopc.setupwizard.model.SubtypeInfo
import com.aopc.setupwizard.model.SubtypeMatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The IME's subtype is picked by its language tag, exactly.
 *
 * A near miss is worse than nothing: English (US) asked for and English (UK)
 * written would give the user the other keyboard's spelling without saying so.
 */
class SubtypesTest {

    // The platform's subtype ids, which are ints and read as negative numbers.
    private val subtypes = listOf(
        SubtypeInfo("en-US", 0xc9194f98.toInt()),
        SubtypeInfo("en-GB", 0xb045e755.toInt()),
        SubtypeInfo("fr-FR", 0xeadbb691.toInt()),
    )

    @Test
    fun theSubtypeForTheLanguageIsPicked() {
        assertEquals(
            SubtypeInfo("en-GB", 0xb045e755.toInt()),
            SubtypeMatch.pick(subtypes, "en-GB"),
        )
    }

    @Test
    fun theCaseDoesNotMatter() {
        assertEquals(
            SubtypeInfo("en-US", 0xc9194f98.toInt()),
            SubtypeMatch.pick(subtypes, "en-us"),
        )
    }

    @Test
    fun anotherRegionIsNotAMatch() {
        assertNull(SubtypeMatch.pick(subtypes, "en-AU"))
    }

    @Test
    fun noSubtypeIsNoMatch() {
        assertNull(SubtypeMatch.pick(emptyList(), "en-GB"))
    }
}
