package cn.levanll.inventory.ui

/** Active stock only. Width is the measured INNER card constraint after padding. */
internal enum class ActiveStockResponsiveLayout { NORMAL, COMPACT, STACKED, UNSUPPORTED }

internal const val ACTIVE_STOCK_TARGET_MIN_DP = 48
internal const val ACTIVE_STOCK_PARTIAL_WIDTH_DP = 64
internal const val ACTIVE_STOCK_CONTROL_GAP_DP = 8
internal const val ACTIVE_STOCK_SECTION_GAP_DP = 12
internal const val ACTIVE_STOCK_STRIP_MIN_WIDTH_DP = 220
internal const val ACTIVE_STOCK_NORMAL_MIN_WIDTH_DP = 380

internal fun activeStockResponsiveLayout(innerWidthDp: Float, fontScale: Float): ActiveStockResponsiveLayout {
    // A non-finite or sub-target width, or invalid font scale, cannot
    // establish even a full-width safe target. The UI renders no actions.
    if (!innerWidthDp.isFinite() || !fontScale.isFinite() ||
        innerWidthDp < ACTIVE_STOCK_TARGET_MIN_DP || fontScale <= 0f
    ) {
        return ActiveStockResponsiveLayout.UNSUPPORTED
    }
    return when {
        innerWidthDp >= ACTIVE_STOCK_NORMAL_MIN_WIDTH_DP && fontScale < 1.3f ->
            ActiveStockResponsiveLayout.NORMAL
        innerWidthDp >= ACTIVE_STOCK_STRIP_MIN_WIDTH_DP && fontScale < 1.8f ->
            ActiveStockResponsiveLayout.COMPACT
        else -> ActiveStockResponsiveLayout.STACKED
    }
}
