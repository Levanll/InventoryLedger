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

internal data class EditorExpiryPreview(val expired: Boolean, val days: Int) {
    val warn: Boolean get() = expired || days < 7
}

internal fun editorExpiryPreview(
    expiryAtMillis: Long,
    asOfMillis: Long,
    startOfTodayMillis: Long,
): EditorExpiryPreview {
    val actual = expiryPresentation(expiryAtMillis, asOfMillis)
    if (actual.status == ExpiryStatus.EXPIRED) return EditorExpiryPreview(true, actual.wholeDays)
    // Preserve date-based estimates and warnings for items that have not yet expired.
    val calendarDays = ((expiryAtMillis - startOfTodayMillis) / 86_400_000L).toInt()
    return EditorExpiryPreview(false, calendarDays)
}
