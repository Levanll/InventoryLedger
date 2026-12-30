package cn.levanll.inventory.ui

import cn.levanll.inventory.data.dao.ItemWithCategory
import org.junit.Assert.*
import org.junit.Test

class InventoryWindowOwnershipTest {
    private fun row(id: Long) = ItemWithCategory(
        id = id, name = "Synthetic", spec = "", unit = "件", barcode = null, categoryId = null,
        quantity = 1.0, lowThreshold = 0.0, imageUri = null, note = null, createdAt = 0, updatedAt = 0,
        catL1 = null, catL2 = null, catL3 = null, catL1Id = null, catL2Id = null,
        expiryEnabled = false, productionDate = null, shelfLifeDays = null, expiryAt = null, daysLeft = null
    )
    private fun ready(limit: Int = 100, more: Boolean = true): InventoryUiState =
        InventoryUiState(
            items = (1..limit).map { row(it.toLong()) },
            keyword = "A", selectedCat = 7L, requestedWindowLimit = limit,
            hasMoreInStockMatches = more, loading = false,
            visibleRowsScope = InventoryFilterScope("A", 7L, limit)
        )

    @Test fun onlyExactRenderedReadyWindowCanExpandOnce() {
        val current = ready()
        assertEquals(200, nextInventoryWindowLimit(current, current))
        assertNull(nextInventoryWindowLimit(current, current.copy()))
        val expanding = requireNotNull(expandedInventoryWindow(current, current))
        assertEquals(200, expanding.requestedWindowLimit)
        assertFalse(expanding.hasMoreInStockMatches)
        assertFalse(expanding.ownsVisibleRows)
        assertTrue(expanding.loading)
        assertFalse(expanding.filterLoadFailed)
        assertEquals(current.items, expanding.items)
        assertNull(nextInventoryWindowLimit(current, expanding))
        assertNull(nextInventoryWindowLimit(expanding, expanding))
        val next = ready(200)
        assertNull(nextInventoryWindowLimit(current, next))
        assertEquals(300, nextInventoryWindowLimit(next, next))
    }

    @Test fun wrongScopeLoadingFailureExhaustionAndMalformedRowsCannotExpand() {
        val ready = ready()
        val blocked = listOf(
            ready.copy(keyword = "B"),
            ready.copy(selectedCat = 9L),
            ready.copy(requestedWindowLimit = 200),
            ready.copy(visibleRowsScope = null),
            ready.copy(loading = true),
            ready.copy(filterLoadFailed = true),
            ready.copy(hasMoreInStockMatches = false),
            ready.copy(items = ready.items.dropLast(1)),
            ready.copy(items = ready.items + row(101))
        )
        for (state in blocked) assertNull(nextInventoryWindowLimit(state, state))
        val cap = ready(500)
        assertTrue(cap.ownsVisibleRows)
        assertTrue(cap.hasMoreInStockMatches)
        assertNull(nextInventoryWindowLimit(cap, cap))
    }

    @Test fun exactSameFilterRetainsWindowAndDifferentLiteralFilterResets() {
        val expanded = ready(300).copy(usedUpExpanded = true, totalQty = 41.0)
        assertNull(changedInventoryFilter(expanded, "A", 7L))
        for (changed in listOf(
            requireNotNull(changedInventoryFilter(expanded, " A ", 7L)),
            requireNotNull(changedInventoryFilter(expanded, "A", null))
        )) {
            assertEquals(100, changed.requestedWindowLimit)
            assertFalse(changed.hasMoreInStockMatches)
            assertFalse(changed.ownsVisibleRows)
            assertTrue(changed.loading)
            assertFalse(changed.filterLoadFailed)
            assertEquals(expanded.items, changed.items)
            assertEquals(expanded.totalQty, changed.totalQty, 0.0)
            assertTrue(changed.usedUpExpanded)
            assertNull(expandedInventoryWindow(expanded, changed))
        }
    }

    @Test fun staleSameFilterAndReturningFilterCannotPublishEarlierWindow() {
        val gate = InventoryRefreshGate()
        val first = gate.begin("A", 7L, 100)
        val expanded = gate.begin("A", 7L, 200)
        val different = gate.begin("B", null, 100)
        val returned = gate.begin("A", 7L, 100)
        val newest = gate.begin("A", 7L, 100)
        val published = mutableListOf<Int>()
        for (request in listOf(first, expanded, newest, different, returned)) {
            gate.publishIfCurrent(request) { published += request.windowLimit }
        }
        assertEquals(listOf(100), published)
        assertEquals(200, expanded.windowLimit)
        assertEquals(100, newest.windowLimit)
    }

    @Test fun invalidWindowDoesNotReplaceLatestValidRequest() {
        val gate = InventoryRefreshGate()
        val current = gate.begin("A", 7L, 200)
        try {
            gate.begin("A", 7L, 501)
            fail("invalid window")
        } catch (_: IllegalArgumentException) { }
        var published = false
        gate.publishIfCurrent(current) { published = true }
        assertTrue(published)
    }
}
