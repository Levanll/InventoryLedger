package cn.levanll.inventory.ui

import cn.levanll.inventory.data.dao.ItemWithCategory
import org.junit.Assert.*
import org.junit.Test

class InventoryWindowPresentationTest {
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

    @Test fun onlyProvenFullPrefixShowsMoreOrCap() {
        for (limit in listOf(100, 200, 300, 400)) {
            assertEquals(InventoryWindowPresentation.MORE, inventoryWindowPresentation(ready(limit)))
            assertEquals(InventoryWindowPresentation.HIDDEN, inventoryWindowPresentation(ready(limit, false)))
        }
        assertEquals(InventoryWindowPresentation.CAP, inventoryWindowPresentation(ready(500)))
        assertEquals(InventoryWindowPresentation.HIDDEN, inventoryWindowPresentation(ready(500, false)))
        assertEquals(InventoryWindowPresentation.HIDDEN, inventoryWindowPresentation(ready(501)))
        // Exactly 100 matching rows and exhausted 101 rows after expanding have no extra match.
        assertEquals(InventoryWindowPresentation.HIDDEN, inventoryWindowPresentation(ready(100, false)))
        assertEquals(InventoryWindowPresentation.HIDDEN, inventoryWindowPresentation(
            ready(200, false).let { it.copy(items = it.items.take(101)) }
        ))
    }

    @Test fun staleUnownedLoadingFailureAndMalformedPrefixStayHidden() {
        val state = ready()
        val blocked = listOf(
            state.copy(keyword = "B"), state.copy(selectedCat = null),
            state.copy(visibleRowsScope = null), state.copy(loading = true),
            state.copy(filterLoadFailed = true), state.copy(items = state.items.dropLast(1)),
            state.copy(items = state.items + row(101)), ready(50)
        )
        for (candidate in blocked) {
            assertEquals(InventoryWindowPresentation.HIDDEN, inventoryWindowPresentation(candidate))
        }
        // Global totals/used-up are not this filtered active-prefix observation.
        assertEquals(InventoryWindowPresentation.MORE, inventoryWindowPresentation(
            state.copy(inStockKinds = 900, usedUp = listOf(row(999).copy(quantity = 0.0)))
        ))
    }

    @Test fun oneExactRenderedRequestCannotBeRepeatedOrRevivedByEqualFilter() {
        val entry = InventoryWindowEntryLifetime().apply { attach() }
        val first = ready()
        var current = first
        var requests = 0
        fun submit(displayed: InventoryUiState) =
            entry.requestMore(displayed, current, true, true) {
                assertSame(current, it)
                requests += 1
                current = requireNotNull(expandedInventoryWindow(it, current))
            }
        submit(first)
        assertEquals(1, requests)
        assertEquals(200, current.requestedWindowLimit)
        submit(first)
        current = first.copy() // Same filter/contents, different rendered owner after return.
        assertEquals(first, current)
        assertNotSame(first, current)
        submit(first)
        assertEquals(1, requests)
        submit(current)
        assertEquals(2, requests)
        assertEquals(200, current.requestedWindowLimit)
    }

    @Test fun inactiveScreenAndFreshTabOrModalPriorityRejectCallbacks() {
        val state = ready()
        val old = InventoryWindowEntryLifetime()
        val fresh = InventoryWindowEntryLifetime()
        var requests = 0
        fun submit(owner: InventoryWindowEntryLifetime, showing: Boolean, allows: Boolean) =
            owner.requestMore(state, state, showing, allows) { requests += 1 }
        submit(old, true, true) // Not attached.
        old.attach()
        submit(old, false, true) // Tab changed before disposal.
        submit(old, true, false) // Higher priority modal / inbound overlay.
        old.dispose()
        fresh.attach()
        submit(old, true, true) // Return to same tab and same exact VM snapshot.
        old.attach() // Even an accidental late activation cannot revive an old owner.
        submit(old, true, true)
        submit(fresh, true, false)
        assertEquals(0, requests)
        submit(fresh, true, true)
        assertEquals(1, requests)
    }

    @Test fun capAndExhaustionCannotRequestMoreEvenIfCallbackInvoked() {
        val entry = InventoryWindowEntryLifetime().apply { attach() }
        for (state in listOf(ready(500), ready(100, false), ready(100).copy(loading = true))) {
            entry.requestMore(state, state, true, true) { fail("unexpected expansion") }
        }
    }
}
