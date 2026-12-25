package cn.levanll.inventory.domain

import org.junit.Assert.*
import org.junit.Test

class InboundUnitSafetyTest {
    @Test fun exactCanonicalUnitsOnly() {
        assertEquals(9, Constants.UNITS.size)
        for (unit in Constants.UNITS) {
            assertTrue(knownInboundUnit(unit))
            requireKnownInboundUnit(unit)
            requireReadableInboundUnit(1L, unit, 0.0)
        }
        for (unit in listOf("", " ", "克 ", " 克", "g", "ml", "瓶\u202e", "件\u0000", "kg")) {
            assertFalse(knownInboundUnit(unit))
            assertEquals(ErrCode.INBOUND_UNIT_UNVERIFIED,
                (runCatching { requireKnownInboundUnit(unit) }.exceptionOrNull() as AppException).code)
        }
    }

    @Test fun unreadableStoredIdentityOrQuantityFailsClosed() {
        for (id in listOf(0L, -1L)) assertEquals(ErrCode.INBOUND_UNIT_UNVERIFIED,
            (runCatching { requireReadableInboundUnit(id, "克", 1.0) }.exceptionOrNull() as AppException).code)
        for (qty in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            assertEquals(ErrCode.INBOUND_UNIT_UNVERIFIED,
                (runCatching { requireReadableInboundUnit(1L, "克", qty) }.exceptionOrNull() as AppException).code)
        }
        requireReadableInboundUnit(Long.MAX_VALUE, "克", -1.0)
        assertEquals(ErrCode.INBOUND_UNIT_MISMATCH, inboundUnitMismatch().code)
    }
}
