package cn.levanll.inventory.ui

internal enum class ActiveStockRowLayout { NORMAL, COMPACT, STACKED }

internal data class ActiveStockActionWidths(val minus: Int, val count: Int, val plus: Int)
internal data class ActiveStockRowPlan(val layout: ActiveStockRowLayout, val widths: ActiveStockActionWidths?)

/** Pixel-only layout decision; measurements come from the actual Compose styles. */
internal fun planActiveStockRow(
    availablePx: Int?,
    identityPx: Int?,
    minusTextPx: Int?,
    countTextPx: Int?,
    plusTextPx: Int?,
    minTargetPx: Int,
    paddingPx: Int,
    gapPx: Int,
    slackPx: Int
): ActiveStockRowPlan {
    val stacked = ActiveStockRowPlan(ActiveStockRowLayout.STACKED, null)
    if (availablePx == null || availablePx <= 0 || minTargetPx <= 0 ||
        paddingPx < 0 || gapPx < 0 || slackPx < 0) return stacked

    fun action(textPx: Int?): Int? {
        if (textPx == null || textPx <= 0) return null
        val width = maxOf(minTargetPx.toLong(), textPx.toLong() + paddingPx + slackPx)
        return width.takeIf { it <= Int.MAX_VALUE }?.toInt()
    }
    val widths = ActiveStockActionWidths(
        action(minusTextPx) ?: return stacked,
        action(countTextPx) ?: return stacked,
        action(plusTextPx) ?: return stacked
    )
    val actions = widths.minus.toLong() + widths.count + widths.plus + 2L * gapPx
    if (actions + slackPx > availablePx) return stacked
    if (identityPx == null || identityPx <= 0) return ActiveStockRowPlan(ActiveStockRowLayout.COMPACT, widths)
    val identity = maxOf(minTargetPx, identityPx)
    val normal = actions + gapPx + identity + slackPx <= availablePx
    return ActiveStockRowPlan(if (normal) ActiveStockRowLayout.NORMAL else ActiveStockRowLayout.COMPACT, widths)
}
