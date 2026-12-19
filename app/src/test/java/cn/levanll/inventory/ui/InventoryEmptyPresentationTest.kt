package cn.levanll.inventory.ui

import org.junit.Assert.assertEquals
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
}
