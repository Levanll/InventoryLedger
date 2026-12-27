package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.RestockLevel
import cn.levanll.inventory.domain.RestockNeed

/** View of recorded snapshot levels only; no stock, threshold or unit recalculation. */
internal enum class RestockFilter(val level: RestockLevel?) {
    ALL(null), DEPLETED(RestockLevel.DEPLETED), BELOW(RestockLevel.BELOW),
    AT_THRESHOLD(RestockLevel.AT_THRESHOLD)
}

internal fun restockVisibleNeeds(
    needs: List<RestockNeed>, filter: RestockFilter
): List<RestockNeed> {
    val level = filter.level ?: return needs
    return needs.filter { it.level == level }
}

internal fun restockFilterCount(needs: List<RestockNeed>, filter: RestockFilter): Int {
    val level = filter.level ?: return needs.size
    return needs.count { it.level == level }
}
