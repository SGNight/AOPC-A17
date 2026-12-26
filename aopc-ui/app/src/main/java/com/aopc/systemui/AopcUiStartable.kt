package com.aopc.systemui

import android.content.Context
import android.util.Log
import com.android.systemui.CoreStartable
import javax.inject.Inject

/**
 * Boots the AOPC desktop overlay from inside SystemUI.
 *
 * AOPCUI used to be an `OverlayPlugin` APK started by `PluginActionManager`, which meant a
 * second classloader. AOSP resolves `androidx.compose.*` for every plugin from the *host*
 * (`PluginInstance.FILTERED_PACKAGES`), and the host's compose-ui dex carries no `$stable`
 * markers, so separately-compiled Kotlin Compose code binding to `AbstractComposeView` /
 * `ComposeView` died at runtime with `NoSuchFieldError: $stable` /
 * `NoSuchMethodError: setContent`. Linking the module into SystemUI removes the boundary.
 *
 * Both arguments handed to [SystemUIOverlay.onCreate] are SystemUI's own context now: the
 * old `pluginContext` (the plugin APK's own Context) only existed to reach that APK's
 * resources and package manager, which SystemUI's context already provides.
 */
class AopcUiStartable @Inject constructor(private val context: Context) : CoreStartable {

    override fun start() {
        Log.i(TAG, "starting AOPC desktop overlay")
        // AOPCUI runs on SystemUI's main thread now that it is a linked library rather than a
        // plugin, so anything thrown here kills the SystemUI process: every subsequent
        // KeyguardService start then throws as well and the device comes up black. A broken
        // desktop must never be able to brick the system, so the failure is logged at error
        // level and the overlay is skipped.
        //
        // There is no "the last start crashed" flag behind this: it existed for a recovery
        // receiver that re-enabled a component the SystemUI host had disabled, but the host
        // does not disable library components and the overlay is not a plugin any more, so
        // nothing could ever act on the flag.
        try {
            SystemUIOverlay().onCreate(context, context)
        } catch (t: Throwable) {
            Log.e(TAG, "AOPC overlay failed to start; SystemUI continues without it", t)
        }
    }

    private companion object {
        const val TAG = "AOPCUI"
    }
}
