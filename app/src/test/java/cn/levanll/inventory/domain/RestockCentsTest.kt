package cn.levanll.inventory.domain

import org.junit.Assert.*
import org.junit.Test

class RestockCentsTest {
    @Test fun integerStorageNeverPassesThroughDouble() {
        assertEquals(0L, restockIntegerCents(0L))
        assertEquals(900719925474099300L, restockIntegerCents(9007199254740993L))
        assertEquals(9223372036854775800L, restockIntegerCents(92233720368547758L))
        assertNull(restockIntegerCents(92233720368547759L))
        assertNull(restockIntegerCents(Long.MAX_VALUE))
        assertNull(restockIntegerCents(Long.MIN_VALUE))
        assertNull(restockIntegerCents(-1L))
    }

    @Test fun realStorageUsesShortestObservedDecimalWithoutRounding() {
        assertEquals(0L, restockRealCents(0.0))
        assertEquals(0L, restockRealCents(-0.0))
        assertEquals(1L, restockRealCents(0.01))
        assertEquals(250L, restockRealCents(2.5))
        assertEquals(9000000000000000000L, restockRealCents(9e16))
        for (invalid in listOf(-0.01, 0.001, 1.005, 0.1 + 0.2,
            9.223372036854776e16, Double.MAX_VALUE, Double.MIN_VALUE,
            Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            assertNull(restockRealCents(invalid))
        }
    }
}
