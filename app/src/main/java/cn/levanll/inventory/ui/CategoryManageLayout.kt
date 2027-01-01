package cn.levanll.inventory.ui

/** Layout decisions use actual measured text and available pixel widths, not font-scale arithmetic. */
internal enum class CategoryManageRowLayout { INLINE, ACTIONS_WRAPPED, ACTIONS_STACKED }

internal fun categoryManageHeaderInline(
    availableWidthPx: Int,
    titleTextWidthPx: Int,
    rootTextWidthPx: Int,
    targetWidthPx: Int,
    gapWidthPx: Int,
    horizontalPaddingPx: Int
): Boolean {
    if (availableWidthPx <= 0 || titleTextWidthPx <= 0 || rootTextWidthPx <= 0 ||
        targetWidthPx <= 0 || gapWidthPx < 0 || horizontalPaddingPx < 0) return false
    val rootWidth = maxOf(targetWidthPx.toLong(), rootTextWidthPx.toLong() + 2L * horizontalPaddingPx)
    val required = targetWidthPx.toLong() + titleTextWidthPx + rootWidth + 2L * gapWidthPx
    return required <= availableWidthPx.toLong()
}

internal fun categoryManageRowLayout(
    availableWidthPx: Int,
    nameTextWidthPx: Int,
    targetWidthPx: Int,
    gapWidthPx: Int,
    horizontalPaddingPx: Int,
    actionCount: Int
): CategoryManageRowLayout {
    if (availableWidthPx <= 0 || nameTextWidthPx <= 0 || targetWidthPx <= 0 ||
        gapWidthPx < 0 || horizontalPaddingPx < 0 || actionCount !in 1..2) {
        return CategoryManageRowLayout.ACTIONS_STACKED
    }
    val renameWidth = maxOf(targetWidthPx.toLong(), nameTextWidthPx.toLong() + 2L * horizontalPaddingPx)
    val actionsWidth = targetWidthPx.toLong() * actionCount + gapWidthPx.toLong() * (actionCount - 1)
    val available = availableWidthPx.toLong()
    return when {
        renameWidth + gapWidthPx + actionsWidth <= available -> CategoryManageRowLayout.INLINE
        actionsWidth <= available -> CategoryManageRowLayout.ACTIONS_WRAPPED
        else -> CategoryManageRowLayout.ACTIONS_STACKED
    }
}
