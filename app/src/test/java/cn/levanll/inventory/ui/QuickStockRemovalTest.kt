package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.Constants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QuickStockRemovalTest {
    @Test
    fun tenUnitStepsOfferOnlyExactlyDisplayablePartialAmounts() {
        for (quantity in listOf(0.01, 0.10, 1.0, 1.23, 9.99)) {
            assertEquals(QuickStockRemoval(quantity, true), planQuickStockRemoval(quantity, 10.0))
        }
        for (quantity in listOf(0.001, 0.009, 1.005, 9.999)) {
            assertNull(planQuickStockRemoval(quantity, 10.0))
        }
    }

    @Test
    fun ordinaryAndOtherStepsNeverEnableThePreviouslyDisabledRemainder() {
        assertNull(planQuickStockRemoval(0.5, 1.0))
        assertNull(planQuickStockRemoval(1.0, 2.0))
        assertNull(planQuickStockRemoval(4.0, 5.0))
        assertEquals(QuickStockRemoval(1.0, false), planQuickStockRemoval(1.0, 1.0))
        assertEquals(QuickStockRemoval(10.0, false), planQuickStockRemoval(10.0, 10.0))
        assertEquals(QuickStockRemoval(10.0, false), planQuickStockRemoval(19.99, 10.0))
        assertEquals(QuickStockRemoval(10.0, false), planQuickStockRemoval(Constants.QTY_MAX, 10.0))
    }

    @Test
    fun noActionForInvalidQuantitiesOrStepsAndNoExtremeRounding() {
        for (quantity in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.MAX_VALUE, -1.0, -0.0, 0.0, Constants.QTY_MAX + 1.0)) {
            assertNull(planQuickStockRemoval(quantity, 10.0))
        }
        for (step in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.MAX_VALUE, -1.0, -0.0, 0.0, Constants.QTY_MAX + 1.0)) {
            assertNull(planQuickStockRemoval(1.0, step))
        }
    }
}
