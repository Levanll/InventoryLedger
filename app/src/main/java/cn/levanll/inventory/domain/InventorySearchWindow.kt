package cn.levanll.inventory.domain

/** A bounded current-query prefix, not an accumulated page or a total count. */
internal object InventoryWindowLimits {
    const val INITIAL = Constants.PAGE_SIZE
    const val MAX = 500

    fun valid(limit: Int): Boolean = limit in INITIAL..MAX && limit % INITIAL == 0

    fun next(limit: Int): Int? =
        if (valid(limit) && limit < MAX) limit + INITIAL else null
}

internal data class InventorySearchWindow<T>(val rows: List<T>, val hasMore: Boolean)

/** The caller must read at most limit + 1 rows in one query, from offset zero.
 * The extra row proves more matches at that read, but is not displayed.
 */
internal fun <T> boundedInventoryWindow(rows: List<T>, limit: Int): InventorySearchWindow<T> {
    require(InventoryWindowLimits.valid(limit))
    require(rows.size <= limit + 1)
    return InventorySearchWindow(rows.take(limit), rows.size > limit)
}
