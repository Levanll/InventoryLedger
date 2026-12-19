package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.ExpiryStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class ExpiryPresentationTest {
    private val now = 1_785_518_400_000L
    private val day = 86_400_000L

    @Test
    fun exactTimestampSeparatesRecentlyExpiredFromZeroDaysLeft() {
        assertEquals(ExpiryPresentation(ExpiryStatus.EXPIRED, 0), expiryPresentation(now - 1, now))
        assertEquals(ExpiryPresentation(ExpiryStatus.URGENT, 0), expiryPresentation(now, now))
        assertEquals(ExpiryPresentation(ExpiryStatus.URGENT, 0), expiryPresentation(now + 1, now))
    }

    @Test
    fun elapsedDisplayKeepsWholeDaySemanticsWithoutLosingExpiredStatus() {
        assertEquals(ExpiryPresentation(ExpiryStatus.EXPIRED, 0), expiryPresentation(now - day + 1, now))
        assertEquals(ExpiryPresentation(ExpiryStatus.EXPIRED, 1), expiryPresentation(now - day, now))
        assertEquals(ExpiryPresentation(ExpiryStatus.NONE, 0), expiryPresentation(null, now))
    }

    @Test
    fun positiveDayThresholdsStayTheSame() {
        for ((days, expected) in listOf(
            3 to ExpiryStatus.URGENT, 4 to ExpiryStatus.SOON, 7 to ExpiryStatus.SOON,
            8 to ExpiryStatus.NEAR, 30 to ExpiryStatus.NEAR, 31 to ExpiryStatus.NORMAL
        )) {
            assertEquals(ExpiryPresentation(expected, days), expiryPresentation(now + day * days, now))
        }
    }
}
