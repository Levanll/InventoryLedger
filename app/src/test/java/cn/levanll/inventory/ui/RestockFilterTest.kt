package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.RestockLevel
import cn.levanll.inventory.domain.RestockNeed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RestockFilterTest {
    private fun row(id: Long, level: RestockLevel, unit: String = "件"): RestockNeed =
        RestockNeed(id, "Item $id", "", unit, 100L, 100L, 0L, level)

    @Test fun allIsExactOriginalListAndCountsAllRows() {
        val rows = listOf(row(8, RestockLevel.AT_THRESHOLD), row(2, RestockLevel.DEPLETED))
        assertSame(rows, restockVisibleNeeds(rows, RestockFilter.ALL))
        assertEquals(2, restockFilterCount(rows, RestockFilter.ALL))
    }

    @Test fun eachSelectionUsesRecordedLevelAndPreservesOrderAndObjects() {
        // Deliberately identical arithmetic across differently classified
        // rows: presentation must never derive a new level or convert units.
        val first = row(8, RestockLevel.DEPLETED, "g")
        val below = row(2, RestockLevel.BELOW, "ml")
        val second = row(4, RestockLevel.DEPLETED, "件")
        val at = row(1, RestockLevel.AT_THRESHOLD, "瓶")
        val rows = listOf(first, below, second, at)
        val depleted = restockVisibleNeeds(rows, RestockFilter.DEPLETED)
        assertEquals(listOf(first, second), depleted)
        assertSame(first, depleted[0])
        assertSame(second, depleted[1])
        assertSame(below, restockVisibleNeeds(rows, RestockFilter.BELOW).single())
        assertSame(at, restockVisibleNeeds(rows, RestockFilter.AT_THRESHOLD).single())
        assertEquals(2, restockFilterCount(rows, RestockFilter.DEPLETED))
        assertEquals(1, restockFilterCount(rows, RestockFilter.BELOW))
        assertEquals(1, restockFilterCount(rows, RestockFilter.AT_THRESHOLD))
        assertEquals(4, restockFilterCount(rows, RestockFilter.ALL))
        assertEquals(listOf(first, below, second, at), rows)
    }

    @Test fun noMatchIsNotEmptySourceAndAllRestoresExactOrder() {
        val rows = listOf(row(42, RestockLevel.BELOW))
        assertEquals(1, restockFilterCount(rows, RestockFilter.ALL))
        assertTrue(restockVisibleNeeds(rows, RestockFilter.AT_THRESHOLD).isEmpty())
        assertEquals(0, restockFilterCount(rows, RestockFilter.AT_THRESHOLD))
        assertSame(rows, restockVisibleNeeds(rows, RestockFilter.ALL))
    }

    @Test fun emptySourceHasZeroCountsAndOriginalAllIdentity() {
        val rows = emptyList<RestockNeed>()
        assertSame(rows, restockVisibleNeeds(rows, RestockFilter.ALL))
        RestockFilter.entries.forEach {
            assertEquals(0, restockFilterCount(rows, it))
            assertTrue(restockVisibleNeeds(rows, it).isEmpty())
        }
    }
}
