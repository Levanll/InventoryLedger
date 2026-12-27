package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.ExpiryReviewBand
import cn.levanll.inventory.domain.ExpiryReviewEntry
import cn.levanll.inventory.domain.ExpiryReviewTiming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpiryReviewFilterTest {
    private fun entry(id: Long, band: ExpiryReviewBand, timestamp: Long = id): ExpiryReviewEntry =
        ExpiryReviewEntry(id, "Item $id", "", "unit", 100L, ExpiryReviewTiming(timestamp, 0L, band))

    @Test fun allIsExactOriginalListAndCountsAllRows() {
        val rows = listOf(entry(2, ExpiryReviewBand.SOON), entry(1, ExpiryReviewBand.EXPIRED))
        assertSame(rows, expiryReviewVisibleEntries(rows, ExpiryReviewFilter.ALL))
        assertEquals(2, expiryReviewFilterCount(rows, ExpiryReviewFilter.ALL))
    }

    @Test fun eachBandUsesOnlyRecordedBandAndKeepsSourceOrderAndIdentity() {
        val first = entry(7, ExpiryReviewBand.EXPIRED, 10)
        val second = entry(3, ExpiryReviewBand.EXPIRED, 10)
        val urgent = entry(9, ExpiryReviewBand.URGENT, -100)
        val soon = entry(1, ExpiryReviewBand.SOON, -200)
        val rows = listOf(first, urgent, second, soon)
        val expired = expiryReviewVisibleEntries(rows, ExpiryReviewFilter.EXPIRED)
        assertEquals(listOf(first, second), expired)
        assertSame(first, expired[0])
        assertSame(second, expired[1])
        assertEquals(listOf(urgent), expiryReviewVisibleEntries(rows, ExpiryReviewFilter.URGENT))
        assertEquals(listOf(soon), expiryReviewVisibleEntries(rows, ExpiryReviewFilter.SOON))
        assertEquals(2, expiryReviewFilterCount(rows, ExpiryReviewFilter.EXPIRED))
        assertEquals(1, expiryReviewFilterCount(rows, ExpiryReviewFilter.URGENT))
        assertEquals(1, expiryReviewFilterCount(rows, ExpiryReviewFilter.SOON))
    }

    @Test fun noMatchIsNotAClaimThatSourceIsEmpty() {
        val rows = listOf(entry(42, ExpiryReviewBand.URGENT))
        assertEquals(1, expiryReviewFilterCount(rows, ExpiryReviewFilter.ALL))
        assertTrue(expiryReviewVisibleEntries(rows, ExpiryReviewFilter.EXPIRED).isEmpty())
        assertEquals(0, expiryReviewFilterCount(rows, ExpiryReviewFilter.EXPIRED))
        assertSame(rows, expiryReviewVisibleEntries(rows, ExpiryReviewFilter.ALL))
    }

    @Test fun emptySourceHasZeroCountsAndOriginalAllIdentity() {
        val rows = emptyList<ExpiryReviewEntry>()
        assertSame(rows, expiryReviewVisibleEntries(rows, ExpiryReviewFilter.ALL))
        ExpiryReviewFilter.entries.forEach {
            assertEquals(0, expiryReviewFilterCount(rows, it))
            assertTrue(expiryReviewVisibleEntries(rows, it).isEmpty())
        }
    }

    @Test fun unexpectedOutsideWindowIsNotReclassifiedOrDroppedFromAll() {
        // The reader normally excludes this band. Presentation never invents a new classification.
        val outside = entry(11, ExpiryReviewBand.OUTSIDE_WINDOW)
        val rows = listOf(outside)
        assertSame(rows, expiryReviewVisibleEntries(rows, ExpiryReviewFilter.ALL))
        ExpiryReviewFilter.entries.filter { it != ExpiryReviewFilter.ALL }.forEach {
            assertEquals(0, expiryReviewFilterCount(rows, it))
            assertTrue(expiryReviewVisibleEntries(rows, it).isEmpty())
        }
    }
}
