package cn.levanll.inventory.ui

/** Pixel widths of two resolved footer controls and their externally reserved gap. */
internal data class InventoryReviewFooterRowWidths(val restockPx: Int, val expiryPx: Int)

/**
 * Pure width allocation after measuring both full labels at the current text
 * style/density. No font changes or ellipsis. The caller falls back to the
 * stacked full-width layout rather than squeezing either control.
 *
 * Inputs are pixel counts; Long arithmetic avoids overflow from extreme
 * constraints. Width slack is applied separately to each text measurement.
 */
internal fun planInventoryReviewFooterRow(
    availablePx: Int,
    restockTextPx: Int,
    expiryTextPx: Int,
    minButtonPx: Int,
    totalPaddingPx: Int,
    gapPx: Int,
    slackPx: Int
): InventoryReviewFooterRowWidths? {
    if (availablePx <= 0 || restockTextPx <= 0 || expiryTextPx <= 0 ||
        minButtonPx <= 0 || totalPaddingPx < 0 || gapPx < 0 || slackPx < 0) return null
    val usable = availablePx.toLong() - gapPx.toLong()
    if (usable <= 0L) return null
    val rMin = maxOf(minButtonPx.toLong(), restockTextPx.toLong() + totalPaddingPx + slackPx)
    val eMin = maxOf(minButtonPx.toLong(), expiryTextPx.toLong() + totalPaddingPx + slackPx)
    val spare = usable - rMin - eMin
    if (spare < 0L) return null
    val restock = rMin + spare / 2L
    val expiry = eMin + spare - spare / 2L
    // Both positive widths sum exactly to the Int-bounded usable width.
    return InventoryReviewFooterRowWidths(restock.toInt(), expiry.toInt())
}
