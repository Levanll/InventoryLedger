package cn.levanll.inventory.ui

import org.junit.Assert.*
import org.junit.Test

class InventoryReviewFooterLayoutTest {
    @Test fun fitsBothMeasuredLabelsWithoutLosingGapOrSlack() {
        assertEquals(InventoryReviewFooterRowWidths(222, 218),
            planInventoryReviewFooterRow(448, 180, 176, 128, 16, 8, 4))
    }

    @Test fun exactFitAndOnePixelShortChooseDifferentLayouts() {
        val exact = planInventoryReviewFooterRow(408, 180, 180, 128, 16, 8, 4)
        assertEquals(InventoryReviewFooterRowWidths(200, 200), exact)
        assertNull(planInventoryReviewFooterRow(407, 180, 180, 128, 16, 8, 4))
    }

    @Test fun minimumButtonWidthAndAsymmetricRemainderArePreserved() {
        assertEquals(InventoryReviewFooterRowWidths(129, 220),
            planInventoryReviewFooterRow(357, 60, 199, 128, 16, 8, 4))
        assertNull(planInventoryReviewFooterRow(263, 1, 1, 128, 16, 8, 0))
        assertEquals(InventoryReviewFooterRowWidths(128, 128),
            planInventoryReviewFooterRow(264, 1, 1, 128, 16, 8, 0))
    }

    @Test fun malformedAndOverflowInputsFailWithoutSqueezing() {
        assertNull(planInventoryReviewFooterRow(0, 1, 1, 1, 0, 0, 0))
        assertNull(planInventoryReviewFooterRow(10, 0, 1, 1, 0, 0, 0))
        assertNull(planInventoryReviewFooterRow(10, 1, 1, -1, 0, 0, 0))
        assertNull(planInventoryReviewFooterRow(10, 1, 1, 1, -1, 0, 0))
        assertNull(planInventoryReviewFooterRow(10, 1, 1, 1, 0, -1, 0))
        assertNull(planInventoryReviewFooterRow(10, 1, 1, 1, 0, 0, -1))
        assertNull(planInventoryReviewFooterRow(Int.MAX_VALUE, Int.MAX_VALUE, 1,
            1, Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE))
        assertEquals(InventoryReviewFooterRowWidths(1_073_741_823, 1_073_741_824),
            planInventoryReviewFooterRow(Int.MAX_VALUE, 1, 1, 1, 0, 0, 0))
    }
}
