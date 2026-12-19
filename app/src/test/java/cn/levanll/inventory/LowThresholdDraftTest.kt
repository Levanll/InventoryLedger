package cn.levanll.inventory

import cn.levanll.inventory.ui.formatLowThresholdDefault
import cn.levanll.inventory.ui.parseLowThresholdDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LowThresholdDraftTest {
    @Test
    fun acceptsIncrementalDecimalAndPreservesSupportedNumericFormats() {
        val cases = mapOf(
            "" to 0.0, "  " to 0.0, "0" to 0.0, "0." to 0.0, "0.5" to 0.5,
            "1." to 1.0, "1.5" to 1.5, "1,5" to 1.5, ".5" to 0.5,
            "+1" to 1.0, "1e3" to 1000.0, "1.234" to 1.234,
            "1000000" to 1000000.0, "9.22e16" to 9.22e16,
        )
        for ((text, expected) in cases) assertEquals(text, expected, parseLowThresholdDraft(text)!!, 0.0)
    }

    @Test
    fun rejectsMalformedNegativeNonfiniteAndSaturatingValues() {
        for (text in listOf(".", ",", "1,2,3", "1,2.3", "NaN", "Infinity", "-Infinity",
            "-0.1", "1e308", "9.23e16")) {
            assertNull(text, parseLowThresholdDraft(text))
        }
        assertEquals("", formatLowThresholdDefault(0.0))
        assertEquals("", formatLowThresholdDefault(Double.NaN))
        assertEquals("", formatLowThresholdDefault(9.23e16))
        assertEquals("0.000001", formatLowThresholdDefault(1e-6))
        assertEquals("1.5", formatLowThresholdDefault(1.5))
    }
}
