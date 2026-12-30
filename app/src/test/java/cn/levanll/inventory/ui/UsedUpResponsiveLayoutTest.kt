package cn.levanll.inventory.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class UsedUpResponsiveLayoutTest {
    private fun assertLayout(width: Float, font: Float, expected: UsedUpResponsiveLayout) {
        assertEquals("innerWidth=$width fontScale=$font", expected, usedUpResponsiveLayout(width, font))
    }

    @Test fun thresholdsUseMeasuredInnerWidthAndActualFontScale() {
        val normal = UsedUpResponsiveLayout.NORMAL
        val compact = UsedUpResponsiveLayout.COMPACT
        val stacked = UsedUpResponsiveLayout.STACKED
        assertLayout(179f, 1f, stacked)
        assertLayout(180f, 1f, compact)
        assertLayout(279f, 1f, compact)
        assertLayout(280f, 1f, normal)
        assertLayout(399f, 1.29f, normal)
        assertLayout(399f, 1.3f, compact)
        assertLayout(400f, 1.3f, normal)
        assertLayout(400f, 1.79f, normal)
        assertLayout(400f, 1.8f, compact)
        assertLayout(500f, 2f, compact)
        // Actual 320dp screen has 32dp list padding, 14dp used-up
        // indent and 24dp card padding, i.e. 250dp inner width.
        assertLayout(250f, 1f, compact)
        assertLayout(250f, 2f, compact)
        assertLayout(360f, 1f, normal)
    }

    @Test fun invalidOrExtremelyNarrowConstraintsFailToStacked() {
        val stacked = UsedUpResponsiveLayout.STACKED
        for (value in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0f, -1f)) {
            assertLayout(value, 1f, stacked)
            assertLayout(320f, value, stacked)
        }
        assertLayout(120f, 2f, stacked)
    }
}
