package cn.levanll.inventory.ui

internal enum class InventoryEmptyPresentation { SHOW_ROWS, FILTER_HINT, FIRST_ITEM }

internal fun inventoryEmptyPresentation(
    hasInStock: Boolean,
    hasUsedUp: Boolean,
    keyword: String,
    selectedCategory: Long?,
): InventoryEmptyPresentation = when {
    hasInStock || hasUsedUp -> InventoryEmptyPresentation.SHOW_ROWS
    keyword.isNotEmpty() || selectedCategory != null -> InventoryEmptyPresentation.FILTER_HINT
    else -> InventoryEmptyPresentation.FIRST_ITEM
}

/** Count only the current completed filtered read, not a global inventory total.
 * An active-prefix lookahead, stale/loading/failed rows, or an unfiltered view
 * cannot support the retained-only filter message.
 */
internal fun inventoryRetainedOnlyFilterCount(displayed: InventoryUiState): Int? {
    if (!displayed.ownsVisibleRows || displayed.loading || displayed.filterLoadFailed ||
        displayed.hasMoreInStockMatches || displayed.items.isNotEmpty() || displayed.usedUp.isEmpty() ||
        (displayed.keyword.isEmpty() && displayed.selectedCat == null && displayed.hierarchySelection == null)) {
        return null
    }
    return displayed.usedUp.size
}
