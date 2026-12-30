package cn.levanll.inventory.domain

import org.junit.Assert.*
import org.junit.Test

class PhysicalCountInputTest {
    @Test fun acceptsExactAbsoluteCentsIncludingZeroAndFractions() {
        for ((text, cents) in mapOf(
            "0" to 0L, "0.00" to 0L, "0,01" to 1L, "0.99" to 99L,
            "  1  " to 100L, "001.2" to 120L, "12,34" to 1234L,
            "999998.99" to 99_999_899L, "999999" to COUNT_MAX_CENTS
        )) assertEquals(text, cents, parsePhysicalCountCents(text))
    }

    @Test fun rejectsAmbiguousInvalidOrOverflowingInputWithoutRounding() {
        for (text in listOf(
            "", " ", "-0", "-1", "+1", ".1", "1.", "1,", "1.001", "1,000",
            "1 000", "1,000.00", "1e2", "NaN", "Infinity", "１２", "١٢",
            "999999.01", "1000000", "0000000", "\t1", "1\n", "9".repeat(10000)
        )) assertNull(text.take(40), parsePhysicalCountCents(text))
    }
}
