package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.DetailRow
import cn.levanll.inventory.domain.RecType

/** Presentation-only view of the exact records already loaded by StatsDetailController. */
internal enum class StatsDetailTypeFilter(val recordedType: String?) {
    ALL(null), INBOUND(RecType.IN), OUTBOUND(RecType.OUT), ADJUSTMENT(RecType.ADJUST)
}

internal const val STATS_DETAIL_NAME_MAX_CODE_POINTS = 128

private fun boundedStatsDetailName(value: String): Boolean =
    value.length <= STATS_DETAIL_NAME_MAX_CODE_POINTS * 2 &&
        value.codePointCount(0, value.length) <= STATS_DETAIL_NAME_MAX_CODE_POINTS

/** Ephemeral state, owned by one exact StatsDetailRequest in the composable. */
internal data class StatsDetailFilter(
    val type: StatsDetailTypeFilter = StatsDetailTypeFilter.ALL,
    val nameDraft: String = "",
    val appliedName: String = ""
) {
    init {
        require(boundedStatsDetailName(nameDraft) && boundedStatsDetailName(appliedName))
    }

    // Reject an over-limit edit rather than silently truncating a literal query.
    fun editName(value: String): StatsDetailFilter =
        if (boundedStatsDetailName(value)) copy(nameDraft = value) else this

    fun applyName(): StatsDetailFilter = copy(appliedName = nameDraft)

    val hasPendingName: Boolean get() = nameDraft != appliedName
    val isDefault: Boolean get() =
        type == StatsDetailTypeFilter.ALL && nameDraft.isEmpty() && appliedName.isEmpty()
}

/**
 * No queries, aggregation, mutation or classification by reason/note.
 * Unknown types remain visible in All. Reversed entries retain their recorded
 * type. Literal item-name matching applies only in the whole-month view.
 */
internal fun selectStatsDetailRows(
    rows: List<DetailRow>,
    filter: StatsDetailFilter,
    wholeMonth: Boolean
): List<DetailRow> {
    val recordedType = filter.type.recordedType
    val name = if (wholeMonth) filter.appliedName else ""
    if (recordedType == null && name.isEmpty()) return rows
    return rows.filter { row ->
        (recordedType == null || row.type == recordedType) &&
            (name.isEmpty() || row.itemName.contains(name, ignoreCase = true))
    }
}
