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

    @Test
    fun editorDistinguishesPastExpiryWithoutChangingFutureDateEstimates() {
        assertEquals(EditorExpiryPreview(false, 0), editorExpiryPreview(now, now, now))
        assertEquals(EditorExpiryPreview(true, 0), editorExpiryPreview(now, now + 1, now))
        assertEquals(EditorExpiryPreview(true, 0), editorExpiryPreview(now, now + day - 1, now))
        assertEquals(EditorExpiryPreview(true, 1), editorExpiryPreview(now, now + day, now + day))
        assertEquals(EditorExpiryPreview(true, 7), editorExpiryPreview(now, now + 7 * day, now + 7 * day))
        assertEquals(false, editorExpiryPreview(now + 7 * day, now, now).warn)
        assertEquals(false, editorExpiryPreview(now + 7 * day, now + day / 2, now).warn)
        assertEquals(true, editorExpiryPreview(now + 6 * day, now, now).warn)
    }
}
