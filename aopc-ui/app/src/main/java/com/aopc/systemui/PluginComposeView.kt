package com.aopc.systemui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.AbstractComposeView

/**
 * Compose root for windows owned by the plugin.
 *
 * Never use `ComposeView.setContent` here: the host SystemUI bundles its own
 * R8-processed Compose copy in which that method is renamed (`setContent$2`),
 * so calling it from plugin code dies with NoSuchMethodError (and passing
 * strategy objects across the two copies dies with ClassCastException).
 * Overriding `Content()` is the stable subclass API kept under its original
 * name in every Compose version, and everything below it resolves to the
 * plugin's own bundled copy consistently.
 */
open class PluginComposeView(context: Context, private val content: (@Composable () -> Unit)? = null) :
    AbstractComposeView(context) {
    @Composable
    override fun Content() {
        content?.invoke()
    }
}
