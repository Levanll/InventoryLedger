package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.InventoryWindowLimits

/** Main-dispatcher confined: snapshot inputs and publish only the most recent request. */
internal class InventoryRefreshGate {
    class Request(val keyword: String, val categoryId: Long?, val windowLimit: Int)

    private var latest: Request? = null

    fun begin(keyword: String, categoryId: Long?, windowLimit: Int = InventoryWindowLimits.INITIAL): Request {
        require(InventoryWindowLimits.valid(windowLimit))
        return Request(keyword, categoryId, windowLimit).also { latest = it }
    }

    fun publishIfCurrent(request: Request, publish: () -> Unit) {
        if (latest === request) publish()
    }
}

/** A rendered callback is single-use by exact state identity, not keyword equality. */
internal fun nextInventoryWindowLimit(displayed: InventoryUiState, current: InventoryUiState): Int? {
    if (displayed !== current || !current.ownsVisibleRows || current.loading || current.filterLoadFailed ||
        !current.hasMoreInStockMatches || current.items.size != current.requestedWindowLimit) return null
    return InventoryWindowLimits.next(current.requestedWindowLimit)
}

/** A different literal filter always returns to its first bounded prefix. */
internal fun changedInventoryFilter(current: InventoryUiState, keyword: String, categoryId: Long?): InventoryUiState? {
    if (current.keyword == keyword && current.selectedCat == categoryId) return null
    return current.copy(
        keyword = keyword, selectedCat = categoryId, requestedWindowLimit = InventoryWindowLimits.INITIAL,
        hasMoreInStockMatches = false, visibleRowsScope = null, loading = true, filterLoadFailed = false
    )
}

/** Enter loading for a larger prefix; old rows no longer own the visible scope. */
internal fun expandedInventoryWindow(displayed: InventoryUiState, current: InventoryUiState): InventoryUiState? {
    val next = nextInventoryWindowLimit(displayed, current) ?: return null
    return current.copy(
        requestedWindowLimit = next, hasMoreInStockMatches = false,
        visibleRowsScope = null, loading = true, filterLoadFailed = false
    )
}
