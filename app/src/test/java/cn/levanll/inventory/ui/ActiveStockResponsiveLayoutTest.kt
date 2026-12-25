package cn.levanll.inventory.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ActiveStockResponsiveLayoutTest {
    @Test
    fun normalRequiresBothMeasuredWidthAndFontBelowBoundary() {
        assertEquals(ActiveStockResponsiveLayout.NORMAL, activeStockResponsiveLayout(380f, 1f))
        assertEquals(ActiveStockResponsiveLayout.NORMAL, activeStockResponsiveLayout(380f, 1.299f))
        assertEquals(ActiveStockResponsiveLayout.COMPACT, activeStockResponsiveLayout(379.999f, 1f))
        assertEquals(ActiveStockResponsiveLayout.COMPACT, activeStockResponsiveLayout(380f, 1.3f))
        assertEquals(ActiveStockResponsiveLayout.STACKED, activeStockResponsiveLayout(1000f, 1.8f))
    }

    @Test
    fun compactIncludesWidthFloorAndExcludesLargeFontBoundary() {
        assertEquals(ActiveStockResponsiveLayout.COMPACT, activeStockResponsiveLayout(220f, 1f))
        assertEquals(ActiveStockResponsiveLayout.COMPACT, activeStockResponsiveLayout(220f, 1.799f))
        assertEquals(ActiveStockResponsiveLayout.STACKED, activeStockResponsiveLayout(219.999f, 1f))
        assertEquals(ActiveStockResponsiveLayout.STACKED, activeStockResponsiveLayout(220f, 1.8f))
        assertEquals(ActiveStockResponsiveLayout.STACKED, activeStockResponsiveLayout(330f, 2f))
    }

    @Test
    fun invalidOrUnboundedMeasurementsCannotAdmitAnyControls() {
        val invalid = listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
        for (value in invalid) {
            assertEquals(ActiveStockResponsiveLayout.UNSUPPORTED, activeStockResponsiveLayout(value, 1f))
            assertEquals(ActiveStockResponsiveLayout.UNSUPPORTED, activeStockResponsiveLayout(480f, value))
        }
    }

    @Test
    fun subTargetWidthIsUnsupportedAndExactTargetWidthCanStack() {
        assertEquals(ActiveStockResponsiveLayout.UNSUPPORTED, activeStockResponsiveLayout(Float.MIN_VALUE, 1f))
        assertEquals(ActiveStockResponsiveLayout.UNSUPPORTED, activeStockResponsiveLayout(47.999f, 1f))
        assertEquals(ActiveStockResponsiveLayout.STACKED, activeStockResponsiveLayout(48f, 1f))
        assertEquals(ActiveStockResponsiveLayout.STACKED, activeStockResponsiveLayout(48f, 2f))
        assertEquals(ActiveStockResponsiveLayout.UNSUPPORTED, activeStockResponsiveLayout(48f, Float.NaN))
    }

    @Test
    fun minimumHorizontalStripBudgetsAllThreeTargetsEvenForPartialMinus() {
        val remainingCountWidth = ACTIVE_STOCK_STRIP_MIN_WIDTH_DP -
            ACTIVE_STOCK_PARTIAL_WIDTH_DP - ACTIVE_STOCK_TARGET_MIN_DP -
            2 * ACTIVE_STOCK_CONTROL_GAP_DP
        assertTrue(ACTIVE_STOCK_PARTIAL_WIDTH_DP >= ACTIVE_STOCK_TARGET_MIN_DP)
        assertTrue(ACTIVE_STOCK_TARGET_MIN_DP >= 48)
        assertEquals(92, remainingCountWidth)
        assertTrue(remainingCountWidth >= ACTIVE_STOCK_TARGET_MIN_DP)
        val remainingIdentityWidth = ACTIVE_STOCK_NORMAL_MIN_WIDTH_DP -
            ACTIVE_STOCK_STRIP_MIN_WIDTH_DP - ACTIVE_STOCK_SECTION_GAP_DP
        assertTrue(remainingIdentityWidth >= ACTIVE_STOCK_TARGET_MIN_DP)
    }

    @Test
    fun representativeInnerWidthsAreNotScreenWidths() {
        assertEquals(ActiveStockResponsiveLayout.STACKED, activeStockResponsiveLayout(170f, 1f))
        assertEquals(ActiveStockResponsiveLayout.STACKED, activeStockResponsiveLayout(250f, 2f))
        assertEquals(ActiveStockResponsiveLayout.COMPACT, activeStockResponsiveLayout(330f, 1f))
        assertEquals(ActiveStockResponsiveLayout.NORMAL, activeStockResponsiveLayout(410f, 1f))
    }
}
