package com.aopc.systemui.wm

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.util.Log
import com.android.systemui.shared.recents.ILauncherProxy

/**
 * Shows Launcher3's own recents UI from a SystemUI window.
 *
 * Launcher3's `RecentsActivity` is declared without `android:exported`
 * (`quickstep/AndroidManifest.xml:108`), so this process cannot start it: AMS denies an explicit
 * intent into a non-exported component of another uid with "not exported from uid"
 * (`ActivityTaskSupervisor.getComponentRestrictionForCallingPackage`). The supported way in is the
 * launcher's `TouchInteractionService` (`ACTION_QUICKSTEP_SERVICE`) — the service stock SystemUI
 * binds in `LauncherProxyService` — whose `ILauncherProxy.onOverviewToggle()` runs an
 * `OverviewCommandHelper` TOGGLE *inside* the launcher process and therefore shows the real
 * overview. `TouchInteractionService.onBind` hands every client the same shared binder, so binding
 * alongside SystemUI's own connection is safe.
 *
 * AOPCUIShared may not reference `LauncherProxyService` (SystemUI implementation code), which is
 * why this keeps its own connection instead of reusing the singleton.
 *
 * This is the only recents UI: AOPC's own overview was removed in favour of the stock one.
 *
 * The bind happens on the first [toggle], never at construction: `AopcUiStartable.start()` wraps
 * its whole body in `catch (Throwable)` because anything thrown there kills the entire desktop,
 * and a `DeadObjectException` from a system_server restart is not a `SecurityException`. Binding
 * eagerly would let an off-by-default property brick the taskbar, drawer and overview on every
 * boot.
 */
class Launcher3Recents(private val context: Context) {
    private var proxy: ILauncherProxy? = null

    /**
     * True between the bind request and its answer; keeps [toggle] from binding twice.
     *
     * Deliberately no timeout. A bind that never calls back leaves this latched, and every click
     * then takes the in-flight path — a click that does nothing rather than a button that opens
     * something else. It self-heals the moment the launcher does call back. A watchdog would cost
     * a handler plus its teardown to convert that into the same behaviour.
     */
    private var binding = false

    /**
     * Single slot, not a queue: at most one deferred toggle survives. Armed by the click that
     * starts the bind, so that click opens Launcher3's recents; a click arriving while the bind
     * is in flight cancels the debt, so two clicks can never both show a surface.
     */
    private var pendingToggle = false

    private val connection =
        object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                proxy = ILauncherProxy.Stub.asInterface(service)
                binding = false
                Log.i(TAG, "launcher proxy connected: $name")
                if (pendingToggle) {
                    pendingToggle = false
                    toggle()
                }
            }

            override fun onServiceDisconnected(name: ComponentName) {
                proxy = null
                binding = false
                // Dropped on purpose: onServiceDisconnected fires when the launcher process dies,
                // and the next click re-arms the bind rather than leaving the button dead.
            }
        }

    /**
     * Toggles Launcher3's recents, binding first if this is the first use.
     *
     * @return true when the click is owed a Launcher3 toggle — it was issued on the connected
     *   proxy, or it started the bind and [pendingToggle] will fire the toggle when the connection
     *   lands. @return false when nothing was toggled: a bind is already in flight (that bind
     *   carries the toggle owed to an earlier click), the bind was refused, or `onOverviewToggle`
     *   threw.
     */
    fun toggle(): Boolean {
        val proxy = proxy
        if (proxy != null) {
            return try {
                proxy.onOverviewToggle()
                true
            } catch (e: Exception) {
                // Exception, not RemoteException: a non-oneway AIDL rethrows an unchecked
                // launcher-side throwable, and this runs on the click path in SystemUI.
                Log.w(TAG, "onOverviewToggle failed", e)
                false
            }
        }
        if (binding) {
            // A bind is already carrying a toggle owed to an earlier click, so this click cancels
            // the debt: firing it when the connection lands would toggle recents twice for two
            // clicks, which reads as "nothing happened".
            pendingToggle = false
            return false
        }
        pendingToggle = true
        return connect()
    }

    /**
     * Starts the bind and arms [pendingToggle], so the click that gets here opens Launcher3's
     * recents as soon as the connection lands.
     *
     * @return false when the bind was refused (launcher package absent, or the bind threw), in
     *   which case [pendingToggle] is cleared again and the click does nothing.
     */
    private fun connect(): Boolean {
        binding = true
        val bound =
            try {
                // Plain bindService, i.e. user 0: SystemUI and the launcher both live in the system
                // user on this single-user product. The package is pinned by device.mk
                // (PRODUCT_PACKAGES += Launcher3QuickStep); stock SystemUI derives it from
                // config_recentsComponentName instead.
                context.bindService(
                    Intent(ACTION_QUICKSTEP_SERVICE).setPackage(LAUNCHER_PACKAGE),
                    connection,
                    Context.BIND_AUTO_CREATE,
                )
            } catch (e: Exception) {
                // Exception covers SecurityException and DeadObjectException (system_server
                // restart). Not Throwable: an OOM or a NoClassDefFoundError should surface as a
                // broken SystemUI, not as a quietly dead recents button.
                Log.w(TAG, "cannot bind $LAUNCHER_PACKAGE for recents", e)
                false
            }
        if (!bound) {
            // Nothing was registered, so nothing can call back: clear the guard or every later
            // click would short-circuit on a bind that will never be retried.
            binding = false
            pendingToggle = false
        }
        return bound
    }

    companion object {
        private const val TAG = "Launcher3Recents"
        private const val ACTION_QUICKSTEP_SERVICE = "android.intent.action.QUICKSTEP_SERVICE"
        private const val LAUNCHER_PACKAGE = "com.android.launcher3"
    }
}
