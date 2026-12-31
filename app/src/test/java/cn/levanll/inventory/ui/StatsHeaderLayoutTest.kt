package cn.levanll.inventory.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StatsHeaderLayoutTest {
    @Test fun normalPhoneAndNarrowWindowStack() {
        assertTrue(statsHeaderStacks(328f, 1f))
        assertTrue(statsHeaderStacks(208f, 1f))
        assertTrue(statsHeaderStacks(379f, 1f))
        assertFalse(statsHeaderStacks(380f, 1f))
        assertFalse(statsHeaderStacks(568f, 1f))
    }

    @Test fun largerFontsRequestMoreRoom() {
        assertTrue(statsHeaderStacks(568f, 1.5f))
        assertTrue(statsHeaderStacks(600f, 2f))
        assertFalse(statsHeaderStacks(760f, 2f))
        assertTrue(statsHeaderStacks(379f, 0.8f))
    }

    @Test fun unknownGeometryUsesStackedLayout() {
        assertTrue(statsHeaderStacks(Float.POSITIVE_INFINITY, 1f))
        assertTrue(statsHeaderStacks(Float.NaN, 1f))
        assertTrue(statsHeaderStacks(0f, 1f))
        assertTrue(statsHeaderStacks(568f, Float.NaN))
        assertTrue(statsHeaderStacks(568f, 0f))
    }
}
