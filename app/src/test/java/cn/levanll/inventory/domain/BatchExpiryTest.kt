package cn.levanll.inventory.domain

import cn.levanll.inventory.data.entity.ItemEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class BatchExpiryTest {
    private val day = 86_400_000L
    private val tracked = BatchExpiry(true, day, 3)
    private val untracked = BatchExpiry(false, null, null)

    private fun item(expiry: BatchExpiry, quantity: Double = 2.0) = ItemEntity(
        name = "Milk", spec = "250 mL", quantity = quantity,
        expiryEnabled = expiry.enabled, productionDate = expiry.productionDate,
        shelfLifeDays = expiry.shelfLifeDays, createdAt = 0, updatedAt = 0
    )

    @Test
    fun equalEffectiveDeadlinePreservesExistingTuple() {
        assertEquals(tracked, expiryForAppend(item(tracked), tracked))
        val alternative = BatchExpiry(true, 2 * day, 2)
        assertEquals(tracked, expiryForAppend(item(tracked), alternative))
    }

    @Test
    fun differentDeadlineOrTrackingRejectsPositiveStock() {
        val cases = listOf(
            tracked to BatchExpiry(true, 2 * day, 3),
            tracked to untracked,
            untracked to tracked
        )
        for ((existing, incoming) in cases) {
            val failure = assertThrows(AppException::class.java) {
                expiryForAppend(item(existing), incoming)
            }
            assertEquals(ErrCode.EXPIRY_BATCH_CONFLICT, failure.code)
            assertEquals("250 mL", failure.payload["existingSpec"])
        }
    }

    @Test
    fun incompleteTrackedExpiryDoesNotMergePositiveStock() {
        val partialDates = listOf(
            tracked.copy(productionDate = null),
            tracked.copy(shelfLifeDays = null),
            tracked.copy(productionDate = null, shelfLifeDays = null)
        )
        for (partial in partialDates) {
            for (incoming in listOf(tracked, untracked, partial)) {
                val failure = assertThrows(AppException::class.java) {
                    expiryForAppend(item(partial), incoming)
                }
                assertEquals(ErrCode.EXPIRY_BATCH_CONFLICT, failure.code)
            }
        }
    }

    @Test
    fun disabledPositiveExpiryPreservesLegacyFieldsAndZeroRefillCanReplaceThem() {
        val legacyDisabled = BatchExpiry(false, day, 3)
        assertEquals(legacyDisabled, expiryForAppend(item(legacyDisabled), untracked))
        assertEquals(tracked, expiryForAppend(item(legacyDisabled, 0.0), tracked))
    }

    @Test
    fun twoUntrackedBatchesCanMerge() {
        assertEquals(untracked, expiryForAppend(item(untracked), untracked))
    }

    @Test
    fun zeroStockTakesIncomingTrackingAndCanClearOldTracking() {
        assertEquals(tracked, expiryForAppend(item(untracked, 0.0), tracked))
        assertEquals(untracked, expiryForAppend(item(tracked, 0.0), untracked))
    }
}
