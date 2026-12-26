package com.aopc.keymapper

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner

/**
 * A minimal [LifecycleOwner] and [SavedStateRegistryOwner] for the editor's window.
 *
 * The editor is a window of a Service's, so there is no Activity to hand Compose the
 * owners it wants. The port's desktop shell does the same thing for its own windows
 * (`PluginLifecycleOwner`), and this is the same shape: hand-driven, one owner per window,
 * resumed when the window is shown and destroyed when it goes.
 */
class ComposeOwner : LifecycleOwner, SavedStateRegistryOwner {

    private val registry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle
        get() = registry

    override val savedStateRegistry: SavedStateRegistry
        get() = savedState.savedStateRegistry

    /** The window is on screen. */
    fun resume() {
        if (registry.currentState == Lifecycle.State.INITIALIZED) {
            savedState.performRestore(null)
        }
        registry.currentState = Lifecycle.State.RESUMED
    }

    /** The window is gone. */
    fun destroy() {
        if (registry.currentState != Lifecycle.State.DESTROYED) {
            registry.currentState = Lifecycle.State.DESTROYED
        }
    }
}
