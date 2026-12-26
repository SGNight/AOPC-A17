package com.aopc.setupwizard

import com.aopc.setupwizard.model.Layouts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The keyboard layout override takes a DESCRIPTOR, not the layout's name.
 *
 * The descriptor is what the platform builds for every layout it knows:
 * "package/receiver/name". The wizard knows the name it wants ("the UK
 * layout"), and the descriptor is the one whose last segment is that name.
 * Nothing about the receiver is hardcoded: the platform can add layouts, and
 * the wizard reads the list it is given.
 */
class LayoutsTest {

    private val descriptors = listOf(
        "com.android.inputdevices/com.android.inputdevices.InputDeviceReceiver/keyboard_layout_english_ca",
        "com.android.inputdevices/com.android.inputdevices.InputDeviceReceiver/keyboard_layout_english_uk",
        "com.android.inputdevices/com.android.inputdevices.InputDeviceReceiver/keyboard_layout_english_us",
    )

    @Test
    fun theDescriptorIsTheOneThatEndsWithTheName() {
        assertEquals(
            "com.android.inputdevices/com.android.inputdevices.InputDeviceReceiver/keyboard_layout_english_uk",
            Layouts.find(descriptors, "keyboard_layout_english_uk"),
        )
    }

    @Test
    fun anotherLayoutIsNotPicked() {
        assertNull(Layouts.find(descriptors, "keyboard_layout_german"))
    }

    @Test
    fun noLayoutsAtAllIsNoDescriptor() {
        assertNull(Layouts.find(emptyList(), "keyboard_layout_english_us"))
    }

    @Test
    fun aNameThatIsOnlyAPrefixIsNotAMatch() {
        assertNull(Layouts.find(descriptors, "keyboard_layout_english"))
    }
}
