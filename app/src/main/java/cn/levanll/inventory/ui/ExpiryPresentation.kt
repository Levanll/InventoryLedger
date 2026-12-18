package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.ExpiryStatus

internal data class ExpiryPresentation(val status: ExpiryStatus, val wholeDays: Int)

/** Determine expired status before truncating a sub-day interval to zero. */
internal fun expiryPresentation(expiryAtMillis: Long?, asOfMillis: Long): ExpiryPresentation {
    if (expiryAtMillis == null) return ExpiryPresentation(ExpiryStatus.NONE, 0)
    val expired = expiryAtMillis < asOfMillis
    val delta = if (expired) asOfMillis - expiryAtMillis else expiryAtMillis - asOfMillis
    val wholeDays = (delta / 86_400_000L).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    return ExpiryPresentation(if (expired) ExpiryStatus.EXPIRED else ExpiryStatus.of(wholeDays), wholeDays)
}
