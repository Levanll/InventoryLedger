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
