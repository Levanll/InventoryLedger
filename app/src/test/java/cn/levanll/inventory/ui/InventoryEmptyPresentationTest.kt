package cn.levanll.inventory.ui

import cn.levanll.inventory.data.dao.ItemWithCategory
import cn.levanll.inventory.domain.HierarchyCategory
import cn.levanll.inventory.domain.HierarchyPathSegment
import cn.levanll.inventory.domain.ObservedHierarchyCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InventoryEmptyPresentationTest {
    @Test
    fun emptyFilteredViewShowsHintNotFirstItemPrompt() {
        assertEquals(InventoryEmptyPresentation.FILTER_HINT,
            inventoryEmptyPresentation(false, false, "milk", null))
        assertEquals(InventoryEmptyPresentation.FILTER_HINT,
            inventoryEmptyPresentation(false, false, "", 9L))
        assertEquals(InventoryEmptyPresentation.FILTER_HINT,
            inventoryEmptyPresentation(false, false, " ", 9L))
    }

    @Test
    fun unfilteredEmptyViewKeepsFirstItemPrompt() {
        assertEquals(InventoryEmptyPresentation.FIRST_ITEM,
            inventoryEmptyPresentation(false, false, "", null))
    }

    @Test
    fun activeAndUsedUpRowsKeepTheirExistingPresentation() {
        assertEquals(InventoryEmptyPresentation.SHOW_ROWS,
            inventoryEmptyPresentation(true, false, "milk", null))
        assertEquals(InventoryEmptyPresentation.SHOW_ROWS,
            inventoryEmptyPresentation(false, true, "", 9L))
        assertEquals(InventoryEmptyPresentation.SHOW_ROWS,
            inventoryEmptyPresentation(false, true, "", null))
    }

    private fun row(id: Long, quantity: Double) = ItemWithCategory(
        id = id, name = "QA", spec = "", unit = "件", barcode = null, categoryId = 7L,
        quantity = quantity, lowThreshold = 0.0, imageUri = null, note = null, createdAt = 0, updatedAt = 0,
        catL1 = null, catL2 = null, catL3 = null, catL1Id = null, catL2Id = null,
        expiryEnabled = false, productionDate = null, shelfLifeDays = null, expiryAt = null, daysLeft = null
    )

    private fun selection() = requireNotNull(HierarchyFilterSelection.from(HierarchyCategory(
        ObservedHierarchyCategory(7L, 1L, 2, 100, "QA-Leaf"),
        listOf(HierarchyPathSegment(1L, "QA-Root"), HierarchyPathSegment(7L, "QA-Leaf"))
    )))

    private fun ready(keyword: String = "", category: Long? = null,
                      hierarchy: HierarchyFilterSelection? = null): InventoryUiState {
        val state = InventoryUiState(keyword = keyword, selectedCat = category,
            hierarchySelection = hierarchy, loading = false,
            usedUp = listOf(row(1L, 0.0), row(2L, 0.0)))
        return state.copy(visibleRowsScope = state.filterScope)
    }

    @Test fun exactRetainedOnlyFilterReportsCurrentVisibleCountForEachFilterKind() {
        for (state in listOf(ready(keyword = "QA %_!"), ready(category = 7L),
                             ready(hierarchy = selection()))) {
            assertEquals(2, inventoryRetainedOnlyFilterCount(state))
            assertEquals(2, inventoryRetainedOnlyFilterCount(state.copy(usedUpExpanded = true)))
            // Global dashboard values are not the filtered observation.
            assertEquals(2, inventoryRetainedOnlyFilterCount(state.copy(totalQty = 999.0, inStockKinds = 42)))
        }
    }

    @Test fun unfilteredTrueEmptyActiveMatchesAndMixedResultsDoNotShowRetainedOnlyHint() {
        assertNull(inventoryRetainedOnlyFilterCount(ready()))
        val filtered = ready(keyword = "QA")
        assertNull(inventoryRetainedOnlyFilterCount(filtered.copy(usedUp = emptyList())))
        assertNull(inventoryRetainedOnlyFilterCount(filtered.copy(items = listOf(row(3L, 1.0)))))
        assertNull(inventoryRetainedOnlyFilterCount(filtered.copy(items = listOf(row(3L, 1.0)), usedUp = emptyList())))
    }

    @Test fun staleUnownedLoadingFailedAndPositiveLookaheadNeverClaimNoInStockMatch() {
        val state = ready(keyword = "QA", category = 7L)
        for (blocked in listOf(state.copy(keyword = "Other"), state.copy(selectedCat = null),
            state.copy(visibleRowsScope = null), state.copy(loading = true), state.copy(filterLoadFailed = true),
            state.copy(hasMoreInStockMatches = true), state.copy(requestedWindowLimit = 0))) {
            assertNull(inventoryRetainedOnlyFilterCount(blocked))
        }
        val hierarchical = ready(hierarchy = selection())
        assertNull(inventoryRetainedOnlyFilterCount(hierarchical.copy(visibleRowsScope = state.visibleRowsScope)))
        assertNull(inventoryRetainedOnlyFilterCount(hierarchical.copy(hierarchyFailure = HierarchyFilterFailure.READ_FAILED)))
    }
}
