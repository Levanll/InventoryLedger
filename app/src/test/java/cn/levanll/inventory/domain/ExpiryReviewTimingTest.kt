package cn.levanll.inventory.domain

import org.junit.Assert.*
import org.junit.Test

class ExpiryReviewTimingTest {
    private val now = 1_760_000_000_000L
    private val day = EXPIRY_REVIEW_DAY_MS

    private fun timing(delta: Long): ExpiryReviewTiming =
        requireNotNull(expiryReviewTiming(now + delta - day, 1L, now))

    @Test fun expiredAndEqualityAreDifferentEvenWithinSameWholeDay() {
        assertEquals(ExpiryReviewTiming(now - 1, 0, ExpiryReviewBand.EXPIRED), timing(-1))
        assertEquals(ExpiryReviewTiming(now - day + 1, 0, ExpiryReviewBand.EXPIRED), timing(-day + 1))
        assertEquals(ExpiryReviewTiming(now - day, 1, ExpiryReviewBand.EXPIRED), timing(-day))
        assertEquals(ExpiryReviewTiming(now, 0, ExpiryReviewBand.URGENT), timing(0))
        assertEquals(ExpiryReviewTiming(now + 1, 0, ExpiryReviewBand.URGENT), timing(1))
    }

    @Test fun exactWholeDayBoundariesMatchExistingSevenDayRule() {
        assertEquals(ExpiryReviewBand.URGENT, timing(3 * day).band)
        assertEquals(ExpiryReviewTiming(now + 4 * day - 1, 3, ExpiryReviewBand.URGENT), timing(4 * day - 1))
        assertEquals(ExpiryReviewTiming(now + 4 * day, 4, ExpiryReviewBand.SOON), timing(4 * day))
        assertEquals(ExpiryReviewTiming(now + 7 * day, 7, ExpiryReviewBand.SOON), timing(7 * day))
        assertEquals(ExpiryReviewTiming(now + 8 * day - 1, 7, ExpiryReviewBand.SOON), timing(8 * day - 1))
        assertEquals(ExpiryReviewTiming(now + 8 * day, 8, ExpiryReviewBand.OUTSIDE_WINDOW), timing(8 * day))
    }

    @Test fun candidateMembershipMatchesOriginalSqlIntegerDivisionOnOrdinaryIntervals() {
        // Signed integer division truncates toward zero as SQLite does for
        // valid integer arithmetic. All negative intervals are included;
        // status still checks the actual instant before division.
        for (whole in -20L..20L) {
            for (offset in listOf(-1L, 0L, 1L, day / 2, day - 1)) {
                val delta = whole * day + offset
                val expected = delta / day <= Constants.EXPIRING_SOON_DAYS
                assertEquals("whole-day membership", expected, timing(delta).band != ExpiryReviewBand.OUTSIDE_WINDOW)
                assertEquals(delta < 0, timing(delta).band == ExpiryReviewBand.EXPIRED)
            }
        }
    }

    @Test fun checkedArithmeticNeverConvertsOverflowToAnExpiryStatus() {
        assertNull(expiryReviewTiming(Long.MAX_VALUE - day + 1, 1, 0))
        // Addition fits but future interval subtraction overflows.
        assertNull(expiryReviewTiming(Long.MAX_VALUE - day, 1, -1))
        // Addition fits but elapsed interval subtraction overflows.
        assertNull(expiryReviewTiming(Long.MIN_VALUE, 1, Long.MAX_VALUE))
        assertEquals(ExpiryReviewTiming(Long.MIN_VALUE + day, 1, ExpiryReviewBand.URGENT),
            expiryReviewTiming(Long.MIN_VALUE, 1, Long.MIN_VALUE))
        assertEquals(ExpiryReviewTiming(Long.MAX_VALUE, 0, ExpiryReviewBand.URGENT),
            expiryReviewTiming(Long.MAX_VALUE - day, 1, Long.MAX_VALUE))
    }

    @Test fun shelfLifeUsesExistingBoundAndFixedMillisNotCalendarArithmetic() {
        for (days in listOf(Long.MIN_VALUE, -1L, 0L, 36501L, Long.MAX_VALUE)) {
            assertNull(expiryReviewTiming(now, days, now))
        }
        val max = requireNotNull(expiryReviewTiming(now, 36500, now))
        assertEquals(now + 36500 * day, max.expiryAtMillis)
        assertEquals(36500L, max.wholeDays)
        assertEquals(ExpiryReviewBand.OUTSIDE_WINDOW, max.band)
        // Original DAO calculates production_date + shelf_life_days * 86400000.
        assertEquals(now + 2 * day, requireNotNull(expiryReviewTiming(now, 2, now)).expiryAtMillis)
    }

    @Test fun elapsedWholeDaysAreLongAndNotWrappedToNegativeInt() {
        val elapsed = requireNotNull(expiryReviewTiming(0, 1, Long.MAX_VALUE))
        assertEquals(ExpiryReviewBand.EXPIRED, elapsed.band)
        assertEquals((Long.MAX_VALUE - day) / day, elapsed.wholeDays)
        assertTrue(elapsed.wholeDays > Int.MAX_VALUE.toLong())
    }
}
