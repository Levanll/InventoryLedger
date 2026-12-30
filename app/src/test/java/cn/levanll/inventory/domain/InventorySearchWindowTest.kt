package cn.levanll.inventory.domain

import org.junit.Assert.*
import org.junit.Test

class InventorySearchWindowTest {
    @Test fun onlyHundredRowStepsThroughFiveHundredAreValid() {
        val allowed = listOf(100, 200, 300, 400, 500)
        assertEquals(100, InventoryWindowLimits.INITIAL)
        assertEquals(500, InventoryWindowLimits.MAX)
        for (limit in allowed) assertTrue(InventoryWindowLimits.valid(limit))
        for (limit in listOf(Int.MIN_VALUE, -100, 0, 1, 99, 101, 199, 499, 501, 600, Int.MAX_VALUE)) {
            assertFalse(InventoryWindowLimits.valid(limit))
            assertNull(InventoryWindowLimits.next(limit))
        }
        assertEquals(listOf(200, 300, 400, 500, null), allowed.map(InventoryWindowLimits::next))
    }

    @Test fun exactBoundaryIsCompleteAndOnlyLookaheadProvesMore() {
        for (limit in listOf(100, 200, 300, 400, 500)) {
            for (count in listOf(0, limit - 1, limit, limit + 1)) {
                val rows = (1..count).toList()
                val result = boundedInventoryWindow(rows, limit)
                assertEquals(rows.take(limit), result.rows)
                assertEquals(count == limit + 1, result.hasMore)
                if (count == limit + 1) assertFalse(result.rows.contains(limit + 1))
            }
        }
    }

    @Test fun invalidLimitOrReaderExceedingLookaheadIsRejected() {
        fun rejected(block: () -> Unit) {
            try {
                block()
                fail("malformed window must not publish")
            } catch (_: IllegalArgumentException) { }
        }
        rejected { boundedInventoryWindow(emptyList<Int>(), 0) }
        rejected { boundedInventoryWindow(emptyList<Int>(), Int.MAX_VALUE) }
        rejected { boundedInventoryWindow((1..102).toList(), 100) }
        rejected { boundedInventoryWindow((1..502).toList(), 500) }
    }
}
