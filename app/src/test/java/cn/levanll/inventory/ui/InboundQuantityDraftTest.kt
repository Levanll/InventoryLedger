package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.Constants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InboundQuantityDraftTest {
    @Test
    fun parsesExactMidStepAmountsDecimalsAndBounds() {
        for ((input, amount) in mapOf(
            "1" to 1.0, "12" to 12.0, "125" to 125.0, "250" to 250.0, "255" to 255.0,
            " 255,50 " to 255.5, "255.50" to 255.5, "1.01" to 1.01,
            "999998.99" to 999998.99, "999999" to Constants.QTY_MAX
        )) {
            assertEquals(input, amount, requireNotNull(parseInboundQuantity(input)), 0.0)
        }
    }

    @Test
    fun rejectsAmbiguousInvalidOrOutOfRangeAmounts() {
        for (input in listOf(
            "", " ", "0", "0.99", "-1", "+1", "1,", "1.", "1,250", "1.250", "1 250",
            "1,250.00", "1.250,00", "1e2", "NaN", "Infinity", "999999.01", "1000000", "12.123"
        )) {
            assertNull(input, parseInboundQuantity(input))
        }
    }

    @Test
    fun displayedExistingAppQuantityRoundTripsIntoTheDialog() {
        for (quantity in listOf(1.0, 2.0, 10.0, 12.0, 125.0, 255.0, 255.5, 1.01, 999998.99, Constants.QTY_MAX)) {
            val display = fmtQty(quantity)
            assertEquals(display, quantity, requireNotNull(parseInboundQuantity(display)), 0.0)
        }
    }
}
