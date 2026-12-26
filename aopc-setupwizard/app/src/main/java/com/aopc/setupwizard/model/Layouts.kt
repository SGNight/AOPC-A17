package com.aopc.setupwizard.model

/**
 * The keyboard layouts the platform knows, and how to pick one.
 *
 * The override the wizard sets takes a DESCRIPTOR, not the layout's name: the
 * platform builds one descriptor per layout, "package/receiver/name", and the
 * name is the last segment of it. The wizard knows the name it wants and the
 * platform tells it the descriptors, so nothing about the receiver is
 * hardcoded here.
 */
object Layouts {

    /**
     * The descriptor of the layout with that name, or null when the platform
     * does not know a layout by that name.
     */
    fun find(descriptors: List<String>, layoutName: String): String? =
        descriptors.firstOrNull { descriptor ->
            descriptor.substringAfterLast('/') == layoutName
        }
}
