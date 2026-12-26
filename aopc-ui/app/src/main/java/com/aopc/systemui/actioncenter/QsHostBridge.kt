package com.aopc.systemui.actioncenter

import kotlinx.coroutines.flow.StateFlow

/**
 * One quick-settings tile, as AOPCUIShared can see it.
 *
 * A deliberately small projection of the stock `QSTile.State`: the plugin cannot hold a real
 * QSTile (AOPCUIShared compiles against `com.android.systemui_api`, not SystemUI's own classes,
 * and SystemUI depends on AOPCUIShared, so the dependency only runs one way). The SystemUI-side
 * adapter flattens the real tile into this, so nothing here is a second source of truth.
 */
data class QsTileInfo(
    /** `QSTile.spec` -- the identity the toggle call is matched on. */
    val spec: String,
    val label: String,
    /** Real `QSTile.State.state` (ACTIVE / INACTIVE / UNAVAILABLE), flattened to a boolean. */
    val isOn: Boolean,
    /**
     * False when the underlying tile reports unavailable. The Action Center renders these dimmed
     * rather than hiding them, so a tile that appears when hardware arrives does not silently
     * change the grid's shape.
     */
    val isAvailable: Boolean,
)

/**
 * Single-slot holder for the static bridges ([QsHostBridge], [ActionCenterBridge]).
 * Both exist because Dagger-built host code and overlay-built windows never share
 * an instance; the holder itself is identical, so it lives here once.
 *
 * The holder lives for the life of the process. The bridges are attached once, when
 * the host publishes them, and are never taken down: the host outlives every window
 * that could tap a tile, and the shell's own overlay is started once and is never
 * torn down.
 */
internal class StaticRef<T : Any> {
    @Volatile private var instance: T? = null
    fun attach(v: T) { instance = v }
    fun get(): T? = instance
}

/**
 * Bridge to the system quick-settings tiles, implemented SystemUI-side against the real
 * [QSHost] and its stock tile classes.
 *
 * This exists so the Action Center drives the genuine AirplaneModeTile / BatterySaverTile /
 * BluetoothTile rather than reimplementing them. Those tiles already handle the privileged
 * device writes and the state propagation, which is the part that cannot be done from the
 * plugin: airplane mode needs the framework change-broadcast in addition to the setting write,
 * and battery saver needs a `PowerManager` path that is not public API. Reimplementing those here
 * is what left them as no-op stubs.
 *
 * Static for the same reason as [ActionCenterBridge]: the SystemUI-side adapter is created by
 * Dagger and the plugin window by the overlay, so they never see each other's instances.
 */
interface QsHostBridge {
    /** Snapshot of the bridged tiles, updated whenever any of them changes. */
    val tiles: StateFlow<List<QsTileInfo>>

    /**
     * Toggle the tile with this spec. A no-op when the spec is not bridged or the tile is
     * unavailable -- never an error, because a tile can go unavailable between the render and
     * the tap (Bluetooth radio off, airplane mode just enabled).
     */
    fun toggle(spec: String)

    companion object {
        private val ref = StaticRef<QsHostBridge>()

        /** Called by the SystemUI-side adapter once the host is available. */
        fun attach(b: QsHostBridge) = ref.attach(b)

        /**
         * The bridge, or null when SystemUI has not published one yet. Null is a normal state,
         * not an error: the Action Center can open before the adapter attaches, and the tiles
         * then render unavailable rather than crashing.
         */
        fun get(): QsHostBridge? = ref.get()
    }
}
