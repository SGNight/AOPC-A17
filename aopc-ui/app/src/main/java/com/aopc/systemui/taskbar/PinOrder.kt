package com.aopc.systemui.taskbar

/**
 * The dock's reorder, as pure data.
 *
 * The order on disk and the order on screen are not the same list. A package that has no
 * launchable activity right now is dropped from the screen, but it stays in the dock's
 * order on disk, so that it comes back when it is installed again. The reorder therefore
 * has to be applied to the order on disk: writing the order on screen back would erase
 * every package that did not resolve, for good.
 *
 * Nothing here touches Android, so the rule can be checked without a device -- see
 * tools/check-pin-order.sh.
 */
object PinOrder {

    /**
     * The new order on disk after moving the app at [from] to [to].
     *
     * [from] and [to] are indices into [resolved], the order on screen. Returns null when
     * the move cannot be made: an index that is out of range, the same index twice, or a
     * package that is not in the order on disk at all.
     */
    fun movePersisted(
        persisted: List<String>,
        resolved: List<String>,
        from: Int,
        to: Int,
    ): List<String>? {
        if (from !in resolved.indices || to !in resolved.indices || from == to) return null
        val fromIndex = persisted.indexOf(resolved[from])
        val toIndex = persisted.indexOf(resolved[to])
        if (fromIndex < 0 || toIndex < 0) return null
        val reordered = persisted.toMutableList()
        reordered.add(toIndex, reordered.removeAt(fromIndex))
        return reordered
    }

    /**
     * The same move, on the order on screen.
     *
     * [from] and [to] are indices into [items]. The item at [from] lands at [to] and the
     * others keep their order.
     */
    fun <T> reorder(items: List<T>, from: Int, to: Int): List<T> {
        if (from !in items.indices || to !in items.indices || from == to) return items
        val copy = items.toMutableList()
        copy.add(to, copy.removeAt(from))
        return copy
    }
}
