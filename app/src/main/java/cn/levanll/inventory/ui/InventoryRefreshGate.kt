package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.InventoryWindowLimits

/** Main-dispatcher confined: snapshot inputs and publish only the most recent request. */
internal class InventoryRefreshGate {
    class Request(
        val keyword: String, val categoryId: Long?, val windowLimit: Int,
        val hierarchySelection: HierarchyFilterSelection? = null,
        val hierarchyRowsAllowed: Boolean = true
    ) {
        val scope: InventoryFilterScope get() = InventoryFilterScope(keyword, categoryId, windowLimit, hierarchySelection)
    }

    private var latest: Request? = null

    fun begin(
        keyword: String, categoryId: Long?, windowLimit: Int = InventoryWindowLimits.INITIAL,
        hierarchySelection: HierarchyFilterSelection? = null, hierarchyRowsAllowed: Boolean = true
    ): Request {
        require(InventoryWindowLimits.valid(windowLimit) && (hierarchySelection == null || categoryId == null))
        require(hierarchyRowsAllowed || hierarchySelection != null)
        return Request(keyword, categoryId, windowLimit, hierarchySelection, hierarchyRowsAllowed).also { latest = it }
    }

    fun isCurrent(request: Request): Boolean = latest === request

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
    if (current.keyword == keyword && current.selectedCat == categoryId && current.hierarchySelection == null) return null
    return current.copy(
        keyword = keyword, selectedCat = categoryId, requestedWindowLimit = InventoryWindowLimits.INITIAL,
        hasMoreInStockMatches = false, visibleRowsScope = null, loading = true, filterLoadFailed = false,
        hierarchySelection = null, hierarchyFailure = null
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

/** Typing preserves an explicit hierarchy path and its refusal latch. */
internal fun changedInventoryKeyword(current: InventoryUiState, keyword: String): InventoryUiState? {
    if (current.hierarchySelection == null) return changedInventoryFilter(current, keyword, current.selectedCat)
    if (current.selectedCat != null || current.keyword == keyword) return null
    val blocked = !hierarchyRowsAllowed(current)
    return current.copy(
        keyword = keyword, requestedWindowLimit = InventoryWindowLimits.INITIAL,
        hasMoreInStockMatches = false, visibleRowsScope = null, loading = !blocked,
        filterLoadFailed = blocked, hierarchyFailure = if (blocked) current.hierarchyFailure else null
    )
}

/** Only an explicit fresh selection can clear the path-refusal latch. */
internal fun changedHierarchyFilter(
    current: InventoryUiState, selection: HierarchyFilterSelection
): InventoryUiState? {
    if (current.selectedCat == null && current.hierarchySelection == selection &&
        current.ownsVisibleRows && !current.loading && !current.filterLoadFailed) return null
    return current.copy(
        selectedCat = null, hierarchySelection = selection, hierarchyFailure = null,
        requestedWindowLimit = InventoryWindowLimits.INITIAL, hasMoreInStockMatches = false,
        visibleRowsScope = null, loading = true, filterLoadFailed = false
    )
}

/** Structural/path/bound failures require an explicit fresh selection or Clear.
 * READ_FAILED is transient and can be retried by a later ordinary refresh. */
internal fun hierarchyRowsAllowed(state: InventoryUiState): Boolean =
    state.hierarchySelection == null || state.hierarchyFailure == null ||
        state.hierarchyFailure == HierarchyFilterFailure.READ_FAILED

internal fun intendedInventoryRefresh(current: InventoryUiState): InventoryUiState {
    if (current.hierarchySelection != null) {
        if (!hierarchyRowsAllowed(current)) return current
        return current.copy(
            loading = true, filterLoadFailed = false, hierarchyFailure = null,
            hasMoreInStockMatches = false, visibleRowsScope = null
        )
    }
    return if (!current.ownsVisibleRows && (!current.loading || current.filterLoadFailed)) {
        current.copy(loading = true, filterLoadFailed = false)
    } else current
}

/** Mint the intended request BEFORE publishing its snapshot. A synchronous
 * StateFlow observer may supersede B with C (even C then B) before the setter returns.
 * Never begin again from the new live state on behalf of B's callback. */
internal fun admitInventoryRead(
    gate: InventoryRefreshGate,
    expected: InventoryUiState,
    intended: InventoryUiState,
    current: () -> InventoryUiState,
    publish: (InventoryUiState) -> Unit
): InventoryRefreshGate.Request? {
    if (current() !== expected || !intended.filterScope.valid) return null
    // StateFlow conflates equal values; don't require a new identity for a no-op.
    val next = if (intended == expected) expected else intended
    val request = gate.begin(next.keyword, next.selectedCat, next.requestedWindowLimit,
        next.hierarchySelection, hierarchyRowsAllowed(next))
    if (next !== expected) publish(next)
    return request.takeIf { ownsPublishedInventoryState(gate, it, next, current()) }
}

internal fun ownsInventoryRead(
    gate: InventoryRefreshGate, request: InventoryRefreshGate.Request, current: InventoryUiState
): Boolean = gate.isCurrent(request) && current.filterScope.valid && request.scope == current.filterScope

/** A same-token, same-scope copy may change independent expiry, summary or
 * collapse fields synchronously. It must not strand a loading request or
 * convert an already published success into a false count-refresh warning.
 * Conversely, a new owner (even B -> C -> B) or changed row ownership is
 * never accepted on behalf of the original request. */
private fun ownsPublishedInventoryState(
    gate: InventoryRefreshGate, request: InventoryRefreshGate.Request,
    expected: InventoryUiState, live: InventoryUiState
): Boolean = ownsInventoryRead(gate, request, live) &&
    live.visibleRowsScope == expected.visibleRowsScope &&
    live.loading == expected.loading &&
    live.filterLoadFailed == expected.filterLoadFailed &&
    live.hierarchyFailure == expected.hierarchyFailure &&
    hierarchyRowsAllowed(live) == hierarchyRowsAllowed(expected) &&
    live.hasMoreInStockMatches == expected.hasMoreInStockMatches &&
    live.items == expected.items && live.usedUp == expected.usedUp

/** A superseding synchronous observer still prevents the old request from
 * reporting completion. Independent field copies retain its ownership. */
internal fun publishInventoryRead(
    gate: InventoryRefreshGate,
    request: InventoryRefreshGate.Request,
    current: () -> InventoryUiState,
    publish: (InventoryUiState) -> Unit,
    update: (InventoryUiState) -> InventoryUiState
): Boolean {
    val before = current()
    if (!ownsInventoryRead(gate, request, before)) return false
    val intended = update(before)
    if (current() !== before || !ownsInventoryRead(gate, request, before) ||
        !intended.filterScope.valid || intended.filterScope != request.scope) return false
    val next = if (intended == before) before else intended
    if (next !== before) publish(next)
    return ownsPublishedInventoryState(gate, request, next, current())
}

/** A global-only path retains its original typed structural/path/bound refusal. */
internal fun hierarchyFailureState(
    current: InventoryUiState, request: InventoryRefreshGate.Request, reason: HierarchyFilterFailure
): InventoryUiState = current.copy(
    visibleRowsScope = null, hasMoreInStockMatches = false, loading = false, filterLoadFailed = true,
    hierarchyFailure = if (!request.hierarchyRowsAllowed) current.hierarchyFailure else reason
)
