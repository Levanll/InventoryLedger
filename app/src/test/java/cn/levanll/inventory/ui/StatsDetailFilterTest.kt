package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.DetailRow
import cn.levanll.inventory.domain.RecType
import org.junit.Assert.*
import org.junit.Test

class StatsDetailFilterTest {
    private val rows = listOf(
        row(7, "Rice %_!", RecType.OUT, revertedBy = 9),
        row(2, "Tea", RecType.IN),
        row(9, "Rice %_!", RecType.IN, reason = "REVERT"),
        row(3, "Rice plain", RecType.ADJUST, reason = "PHYSICAL_COUNT"),
        row(5, "Tea", RecType.OUT, reason = "REVERT"),
        row(6, "RICE %_!", "out", note = "Tea"),
        row(1, "Salt", "FUTURE_TYPE", note = "Rice %_!"),
        row(4, " Rice", RecType.ADJUST)
    )

    private fun row(
        id: Long, name: String, type: String, reason: String? = null,
        note: String? = null, revertedBy: Long? = null
    ) = DetailRow(id, name, "件", type, 1.0, 0.0, 1.0, note, reason, 100, revertedBy)

    private fun filtered(type: StatsDetailTypeFilter, name: String = "", wholeMonth: Boolean = true) =
        selectStatsDetailRows(rows, StatsDetailFilter(type).editName(name).applyName(), wholeMonth)

    @Test fun allPreservesExactRowsOrderAndIdentityIncludingUnknownTypes() {
        assertSame(rows, selectStatsDetailRows(rows, StatsDetailFilter(), true))
        assertSame(rows, selectStatsDetailRows(rows, StatsDetailFilter(), false))
        assertEquals(listOf(7L, 2L, 9L, 3L, 5L, 6L, 1L, 4L),
            filtered(StatsDetailTypeFilter.ALL).map { it.id })
    }

    @Test fun recordedTypeIsExactAndReversedEntriesRemain() {
        val outbound = filtered(StatsDetailTypeFilter.OUTBOUND)
        assertEquals(listOf(7L, 5L), outbound.map { it.id })
        assertSame(rows[0], outbound[0])
        assertEquals(9L, outbound[0].revertedBy ?: -1L)
        assertEquals("REVERT", outbound[1].reason)
        assertEquals(listOf(2L, 9L), filtered(StatsDetailTypeFilter.INBOUND).map { it.id })
        assertEquals(listOf(3L, 4L), filtered(StatsDetailTypeFilter.ADJUSTMENT).map { it.id })
    }

    @Test fun nameSearchIsLiteralCaseInsensitiveAndDoesNotSearchNotes() {
        assertEquals(listOf(7L, 9L, 6L), filtered(StatsDetailTypeFilter.ALL, "%_!").map { it.id })
        assertEquals(listOf(7L, 9L, 3L, 6L, 4L), filtered(StatsDetailTypeFilter.ALL, "rIcE").map { it.id })
        assertEquals(listOf(2L, 5L), filtered(StatsDetailTypeFilter.ALL, "Tea").map { it.id })
        assertEquals(listOf(4L), filtered(StatsDetailTypeFilter.ALL, " Rice").map { it.id })
        assertEquals(emptyList<DetailRow>(), filtered(StatsDetailTypeFilter.ALL, ".*"))
    }

    @Test fun combinesTypeAndNameWithoutChangingOrderOrRowValues() {
        val found = filtered(StatsDetailTypeFilter.INBOUND, "Rice")
        assertEquals(listOf(rows[2]), found)
        assertSame(rows[2], found.single())
        assertEquals(emptyList<DetailRow>(), filtered(StatsDetailTypeFilter.ADJUSTMENT, "Tea"))
        assertEquals(8, rows.size)
    }

    @Test fun itemDetailAlwaysIgnoresNameWhileRetainingType() {
        assertSame(rows, filtered(StatsDetailTypeFilter.ALL, "absent", wholeMonth = false))
        assertEquals(listOf(7L, 5L),
            filtered(StatsDetailTypeFilter.OUTBOUND, "absent", wholeMonth = false).map { it.id })
    }

    @Test fun nameDraftOnlyChangesResultsOnExplicitApplyAndClearRestoresAll() {
        val initial = StatsDetailFilter()
        val draft = initial.editName("Tea")
        assertTrue(draft.hasPendingName)
        assertFalse(draft.isDefault)
        assertSame(rows, selectStatsDetailRows(rows, draft, true))
        val applied = draft.applyName()
        assertFalse(applied.hasPendingName)
        assertEquals(listOf(2L, 5L), selectStatsDetailRows(rows, applied, true).map { it.id })
        val clearedName = applied.editName("")
        assertTrue(clearedName.hasPendingName)
        assertEquals(listOf(2L, 5L), selectStatsDetailRows(rows, clearedName, true).map { it.id })
        assertSame(rows, selectStatsDetailRows(rows, clearedName.applyName(), true))
        assertTrue(StatsDetailFilter().isDefault)
        assertSame(rows, selectStatsDetailRows(rows, StatsDetailFilter(), true))
    }

    @Test fun queryBoundRejectsOverLimitEditsWithoutTruncationIncludingSupplementaryCharacters() {
        val max = "a".repeat(STATS_DETAIL_NAME_MAX_CODE_POINTS)
        val maxSupplementary = "😀".repeat(STATS_DETAIL_NAME_MAX_CODE_POINTS)
        val initial = StatsDetailFilter()
        assertEquals(max, initial.editName(max).nameDraft)
        assertEquals(maxSupplementary, initial.editName(maxSupplementary).nameDraft)
        val prior = initial.editName("Rice").applyName()
        assertSame(prior, prior.editName(max + "b"))
        assertSame(prior, prior.editName(maxSupplementary + "😀"))
        assertEquals("Rice", prior.appliedName)
    }

    @Test fun emptySourceAndNonemptyFilteredToNoMatchesStayDistinguishable() {
        val empty = emptyList<DetailRow>()
        assertSame(empty, selectStatsDetailRows(empty, StatsDetailFilter(), true))
        val noMatches = filtered(StatsDetailTypeFilter.OUTBOUND, "absent")
        assertTrue(noMatches.isEmpty())
        assertTrue(rows.isNotEmpty())
    }
}
