package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.InventoryWindowLimits

/** A displayed query prefix and its lookahead observation, never a total. */
internal enum class InventoryWindowPresentation { HIDDEN, MORE, CAP }

internal fun inventoryWindowPresentation(displayed: InventoryUiState): InventoryWindowPresentation {
    if (!displayed.ownsVisibleRows || displayed.loading || displayed.filterLoadFailed ||
        !displayed.hasMoreInStockMatches || displayed.items.size != displayed.requestedWindowLimit ||
        !InventoryWindowLimits.valid(displayed.requestedWindowLimit)) return InventoryWindowPresentation.HIDDEN
    return if (displayed.requestedWindowLimit == InventoryWindowLimits.MAX) InventoryWindowPresentation.CAP
    else InventoryWindowPresentation.MORE
}

/** Main-dispatcher confined; one composed screen instance owns the visible entry.
 * A disposed owner can never submit a callback after a return to the same tab.
 */
internal class InventoryWindowEntryLifetime {
    private var attached = false
    private var disposed = false

    fun attach() {
        if (!disposed) attached = true
    }

    fun dispose() {
        attached = false
        disposed = true
    }

    fun requestMore(
        displayed: InventoryUiState,
        current: InventoryUiState,
        inventoryShowing: Boolean,
        priorityAllows: Boolean,
        request: (InventoryUiState) -> Unit
    ) {
        if (!attached || disposed || !inventoryShowing || !priorityAllows ||
            nextInventoryWindowLimit(displayed, current) == null) return
        request(displayed)
    }
}
