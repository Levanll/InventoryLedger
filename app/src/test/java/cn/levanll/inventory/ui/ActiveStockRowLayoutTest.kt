package cn.levanll.inventory.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ActiveStockRowLayoutTest {
    private fun plan(w: Int?, identity: Int? = 70, minus: Int? = 15, count: Int? = 60, plus: Int? = 16) =
        planActiveStockRow(w, identity, minus, count, plus, 48, 8, 4, 2)

    @Test fun fullRowUsesMeasuredWidthsAndTouchMinimum() {
        val p = plan(250)
        assertEquals(ActiveStockRowLayout.NORMAL, p.layout)
        assertEquals(ActiveStockActionWidths(48, 70, 48), p.widths)
        assertEquals(ActiveStockRowLayout.COMPACT, plan(249).layout)
    }

    @Test fun actionOnlyBoundaryAndLongQuantityStack() {
        assertEquals(ActiveStockRowLayout.COMPACT, plan(176).layout)
        assertEquals(ActiveStockRowLayout.STACKED, plan(175).layout)
        assertEquals(ActiveStockRowLayout.STACKED, plan(250, count = 200).layout)
        assertEquals(ActiveStockRowLayout.COMPACT, plan(250, identity = 900).layout)
    }

    @Test fun fontAndFractionalLabelWidthsDriveDecision() {
        assertEquals(ActiveStockRowLayout.NORMAL, plan(300).layout)
        val scaled = plan(300, identity = 130, minus = 72, count = 100, plus = 25)
        assertEquals(ActiveStockRowLayout.COMPACT, scaled.layout)
        assertEquals(ActiveStockActionWidths(82, 110, 48), scaled.widths)
        assertEquals(ActiveStockRowLayout.STACKED, plan(249, identity = 130, minus = 72, count = 100).layout)
    }

    @Test fun missingOrInvalidMeasurementsNeverClaimFit() {
        assertEquals(ActiveStockRowLayout.COMPACT, plan(250, identity = null).layout)
        for (value in listOf<Int?>(null, 0, -1, Int.MAX_VALUE)) {
            val p = plan(250, count = value)
            assertEquals(ActiveStockRowLayout.STACKED, p.layout)
            assertNull(p.widths)
        }
        assertEquals(ActiveStockRowLayout.STACKED, plan(null).layout)
        assertEquals(ActiveStockRowLayout.STACKED,
            planActiveStockRow(300, 70, 10, 10, 10, 48, -1, 4, 2).layout)
    }
}
