package com.aopc.systemui

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner

/**
 * Minimal [LifecycleOwner] + [SavedStateRegistryOwner] for plugin-owned windows added via
 * WindowManager (no Activity exists to provide them, so Compose is handed these explicitly).
 * One shared implementation -- was copy-pasted into every window class.
 *
 * Hand-driven: [moveToResumed] on show, [moveToDestroyed] on hide. Owners are single-use:
 * create one per show, because LifecycleRegistry rejects DESTROYED→RESUMED.
 */
class PluginLifecycleOwner : LifecycleOwner, SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle
        get() = registry

    override val savedStateRegistry: SavedStateRegistry
        get() = savedState.savedStateRegistry

    fun moveToResumed() {
        if (registry.currentState == Lifecycle.State.INITIALIZED) {
            savedState.performRestore(null)
        }
        registry.currentState = Lifecycle.State.RESUMED
    }

    fun moveToDestroyed() {
        if (registry.currentState != Lifecycle.State.DESTROYED) {
            registry.currentState = Lifecycle.State.DESTROYED
        }
    }
}
