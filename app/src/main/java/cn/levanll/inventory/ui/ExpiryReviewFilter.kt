package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.ExpiryReviewBand
import cn.levanll.inventory.domain.ExpiryReviewEntry

/** A view of already-computed snapshot bands, with no date or stock recalculation. */
internal enum class ExpiryReviewFilter(val band: ExpiryReviewBand?) {
    ALL(null), EXPIRED(ExpiryReviewBand.EXPIRED), URGENT(ExpiryReviewBand.URGENT), SOON(ExpiryReviewBand.SOON)
}

internal fun expiryReviewVisibleEntries(
    entries: List<ExpiryReviewEntry>, filter: ExpiryReviewFilter
): List<ExpiryReviewEntry> {
    val band = filter.band ?: return entries
    return entries.filter { it.timing.band == band }
}

internal fun expiryReviewFilterCount(
    entries: List<ExpiryReviewEntry>, filter: ExpiryReviewFilter
): Int {
    val band = filter.band ?: return entries.size
    return entries.count { it.timing.band == band }
}
